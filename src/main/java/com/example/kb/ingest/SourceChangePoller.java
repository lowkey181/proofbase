package com.example.kb.ingest;

import com.example.kb.build.BuildService;
import com.example.kb.common.Actor;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.security.AuditService;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * D-11 轮询兜底：定期检查外部源系统的 updated_at（HTTP Last-Modified 或文件 mtime），
 * 并记录 sourceUpdatedAt，让 stale_docs_count 和索引健康能反映源端变化。
 * 没有外部 sourceUrl / file URI 的上传文档会被跳过；事件驱动的更新仍然走 outbox。
 */
@Component
public class SourceChangePoller {

    private static final Logger log = LoggerFactory.getLogger(SourceChangePoller.class);

    private final CatalogRepository catalog;
    private final KbProperties props;
    private final AuditService audit;
    private final UploadService uploadService;
    private final BuildService buildService;
    private final HttpClient http;

    public SourceChangePoller(CatalogRepository catalog, KbProperties props, AuditService audit,
                              UploadService uploadService, BuildService buildService) {
        this.catalog = catalog;
        this.props = props;
        this.audit = audit;
        this.uploadService = uploadService;
        this.buildService = buildService;
        this.http = HttpClient.newBuilder()
                .connectTimeout(props.getStore().getConnectTimeout() == null ? Duration.ofSeconds(2) : props.getStore().getConnectTimeout())
                .build();
    }

    @Scheduled(fixedDelayString = "${kb.ingest.source-poll-interval-ms:1800000}",
            initialDelayString = "${kb.ingest.source-poll-interval-ms:1800000}")
    public void pollAll() {
        if (!props.getIngest().isSourcePollEnabled()) {
            return;
        }
        for (DocumentRecord doc : catalog.listAllActiveDocuments()) {
            try {
                Actor actor = catalog.findKb(doc.kbId())
                        .map(k -> new Actor(k.ownerId(), java.util.Set.of("admin")))
                        .orElse(new Actor("system", java.util.Set.of()));
                checkDocument(doc, actor);
            } catch (Exception e) {
                log.debug("source poll skipped doc={} error={}", doc.id(), e.getMessage());
            }
        }
    }

    public Map<String, Object> checkDocument(String docId) {
        DocumentRecord doc = catalog.findDocument(docId, false).orElse(null);
        if (doc == null) {
            return Map.of("found", false);
        }
        return checkDocument(doc, TraceContextActor.current());
    }

    public Map<String, Object> checkDocument(DocumentRecord doc, Actor actor) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("documentId", doc.id());
        String source = sourceLocation(doc);
        if (source == null) {
            out.put("checked", false);
            out.put("reason", "no_external_source");
            return out;
        }
        out.put("checked", true);
        out.put("source", source);
        if (isUnsafeExternalUrl(source)) {
            out.put("checked", false);
            out.put("reason", "unsafe_source");
            return out;
        }
        Instant remoteUpdated = fetchRemoteUpdated(source);
        if (remoteUpdated == null) {
            out.put("changed", false);
            out.put("reason", "source_timestamp_unavailable");
            return out;
        }
        Instant known = knownSourceTime(doc);
        boolean changed = known == null || remoteUpdated.isAfter(known);
        out.put("remoteUpdatedAt", remoteUpdated);
        out.put("previousUpdatedAt", known);
        out.put("changed", changed);
        if (changed) {
            byte[] bytes = fetchSourceContent(source);
            if (bytes == null || bytes.length == 0) {
                out.put("contentFetched", false);
                out.put("reason", "source_content_unavailable");
                return out;
            }
            String filename = sourceFileName(doc, source);
            UploadService.UploadResult uploaded = uploadService.uploadNewVersion(doc.id(), filename, bytes, actor);
            out.put("contentFetched", true);
            out.put("revisionId", uploaded.revisionId());
            out.put("version", uploaded.version());
            out.put("parseStatus", uploaded.parseStatus());
            String buildTaskId = null;
            String buildError = null;
            if (!"FAILED".equals(uploaded.parseStatus())) {
                try {
                    buildTaskId = buildService.startBuild(doc.kbId(), "INCREMENTAL", actor);
                } catch (RuntimeException e) {
                    buildError = e.getMessage();
                    log.warn("source change build trigger failed doc={} error={}", doc.id(), e.getMessage());
                }
            }
            out.put("buildTaskId", buildTaskId);
            if (buildError != null) {
                out.put("buildError", buildError);
            }
            Instant now = Instant.now();
            catalog.updateDocumentSourceUpdatedAt(doc.id(), remoteUpdated, now);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("source", source);
            detail.put("sourceUpdatedAt", remoteUpdated.toString());
            detail.put("revisionId", uploaded.revisionId());
            detail.put("buildTaskId", buildTaskId);
            if (buildError != null) {
                detail.put("buildError", buildError);
            }
            audit.success(doc.id(), "SOURCE_CHANGE", detail);
            out.put("recorded", true);
        }
        return out;
    }

    /**
     * 拦截文档元数据中配置的 HTTP(S) 源里的 SSRF 目标（回环、私网、链路本地、组播、
     * IPv6 unique-local 以及 localhost 类主机名）。file:/ 本地路径只按 mtime 检查。
     */
    static boolean isUnsafeExternalUrl(String source) {
        if (source == null || !(source.startsWith("http://") || source.startsWith("https://"))) {
            return false;
        }
        try {
            URI uri = URI.create(source);
            String host = uri.getHost();
            if (host == null || host.isBlank() || uri.getUserInfo() != null) {
                return true;
            }
            String lower = host.toLowerCase(java.util.Locale.ROOT);
            if (lower.equals("localhost") || lower.endsWith(".localhost") || lower.endsWith(".local")) {
                return true;
            }
            for (InetAddress addr : InetAddress.getAllByName(host)) {
                if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress()
                        || addr.isMulticastAddress() || addr.isAnyLocalAddress()) {
                    return true;
                }
                byte[] raw = addr.getAddress();
                if (raw.length == 16) {
                    int first = raw[0] & 0xff;
                    // fc00::/7 IPv6 唯一本地地址
                    if ((first & 0xfe) == 0xfc) {
                        return true;
                    }
                } else if (raw.length == 4) {
                    int a = raw[0] & 0xff;
                    int b = raw[1] & 0xff;
                    // 100.64.0.0/10 运营商级 NAT 和 0.0.0.0/8
                    if (a == 0 || (a == 100 && b >= 64 && b <= 127)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            // 主机名无法解析：不发请求
            return true;
        }
    }

    private static Instant knownSourceTime(DocumentRecord doc) {
        if (doc.metadata() != null && doc.metadata().get("sourceUpdatedAt") != null) {
            try {
                return Instant.parse(String.valueOf(doc.metadata().get("sourceUpdatedAt")));
            } catch (Exception ignored) {
                // 继续往下走
            }
        }
        return doc.updatedAt();
    }

    private static String sourceLocation(DocumentRecord doc) {
        if (doc.metadata() != null) {
            for (String key : new String[]{"sourceUrl", "sourceUri", "sourcePath"}) {
                Object v = doc.metadata().get(key);
                if (v != null && !String.valueOf(v).isBlank()) {
                    String s = String.valueOf(v).trim();
                    if (s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file:") || s.startsWith("/")
                            || s.matches("^[A-Za-z]:[\\\\/].*")) {
                        return s;
                    }
                }
            }
        }
        // 只把远程 http(s) 源 URI 当作外部源。上传文档在对象存储里存的是本地
        // file:// 副本，轮询这个副本的 mtime 永远发现不了源端变化。
        String uri = doc.sourceUri();
        if (uri != null && (uri.startsWith("http://") || uri.startsWith("https://"))) {
            return uri;
        }
        return null;
    }

    private byte[] fetchSourceContent(String source) {
        try {
            if (source.startsWith("http://") || source.startsWith("https://")) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(source))
                        .timeout(Duration.ofSeconds(20))
                        .GET()
                        .build();
                HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    return null;
                }
                return resp.body();
            }
            Path path = source.startsWith("file:") ? Paths.get(URI.create(source)) : Paths.get(source);
            if (Files.isRegularFile(path)) {
                return Files.readAllBytes(path);
            }
        } catch (Exception e) {
            log.debug("source content fetch failed source={} error={}", source, e.getMessage());
        }
        return null;
    }

    private static String sourceFileName(DocumentRecord doc, String source) {
        if (doc.sourceName() != null && !doc.sourceName().isBlank()) {
            return doc.sourceName();
        }
        try {
            String path = URI.create(source).getPath();
            if (path != null && !path.isBlank()) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (!name.isBlank()) {
                    return name;
                }
            }
        } catch (Exception ignored) {
            // 继续往下走
        }
        return doc.id() + ".txt";
    }

    private Instant fetchRemoteUpdated(String source) {
        try {
            if (source.startsWith("http://") || source.startsWith("https://")) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(source))
                        .timeout(Duration.ofSeconds(5))
                        .method("HEAD", HttpRequest.BodyPublishers.noBody())
                        .build();
                HttpResponse<Void> resp = http.send(req, HttpResponse.BodyHandlers.discarding());
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    return null;
                }
                String lastModified = resp.headers().firstValue("Last-Modified").orElse(null);
                if (lastModified == null || lastModified.isBlank()) {
                    return null;
                }
                return ZonedDateTime.parse(lastModified, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            }
            Path path = source.startsWith("file:") ? Paths.get(URI.create(source)) : Paths.get(source);
            if (Files.isRegularFile(path)) {
                return Files.getLastModifiedTime(path).toInstant();
            }
        } catch (Exception e) {
            log.debug("source timestamp fetch failed source={} error={}", source, e.getMessage());
        }
        return null;
    }

    /** 小工具，让轮询器局部使用 TraceContext，不依赖请求过滤器。 */
    private static final class TraceContextActor {
        static Actor current() {
            Actor actor = com.example.kb.common.TraceContext.actor();
            return actor.authenticated() ? actor : new Actor("system", java.util.Set.of());
        }
    }
}
