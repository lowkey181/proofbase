package com.example.kb.retrieval;

import com.example.kb.common.Json;
import com.example.kb.common.TextUtil;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.security.InjectionGuard;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * R-06 上下文组装：筛选、去重、父分块展开、相邻块召回、压缩、截断和引用编号。
 * 完整结果（包括被丢弃/截断的条目）都会返回，供 trace 查看（H-08）。
 */
@Service
public class ContextAssembler {

    private final ContentRepository content;
    private final CatalogRepository catalog;
    private final InjectionGuard injectionGuard;
    private final QueryCache cache;
    private final KbProperties props;

    public ContextAssembler(ContentRepository content, CatalogRepository catalog, InjectionGuard injectionGuard,
                            QueryCache cache, KbProperties props) {
        this.content = content;
        this.catalog = catalog;
        this.injectionGuard = injectionGuard;
        this.cache = cache;
        this.props = props;
    }

    public record AssembledItem(int citationNo, String chunkId, String docId, String title, Integer pageNo,
                                String sectionPath, String content, String quote, double score, boolean exactMatch,
                                boolean truncated, String parentChunkId, String matchedChunkId) {
    }

    public record AssemblyResult(List<AssembledItem> items, List<Map<String, Object>> dropped, int totalTokens,
                                 int budgetTokens) {
    }

    public AssemblyResult assemble(String kbId, List<Candidate> ranked, int maxItems, int budgetTokens) {
        List<AssembledItem> items = new ArrayList<>();
        List<Map<String, Object>> dropped = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        Map<String, List<Chunk>> revisionChunks = new HashMap<>();
        Map<String, Integer> sectionCounts = new HashMap<>();
        int sectionCap = Math.max(1, props.getRetrieval().getMaxChunksPerSection());
        int tokensUsed = 0;
        int citationNo = 0;
        int budget = Math.max(200, budgetTokens);
        for (Candidate c : ranked) {
            if (items.size() >= maxItems) {
                dropped.add(drop(c, "top_k_limit"));
                continue;
            }
            String text = c.content() == null ? "" : c.content();
            String dedupeKey = c.chunkId();
            String parentId = null;
            if (c.parentChunkId() != null) {
                parentId = c.parentChunkId();
                Optional<Chunk> parent = loadChunk(kbId, parentId);
                if (parent.isPresent()) {
                    text = parent.get().content();
                    dedupeKey = parentId;
                }
            }
            if (seenKeys.contains(dedupeKey)) {
                dropped.add(drop(c, "duplicate"));
                continue;
            }
            String sectionKey = c.sectionPath() == null ? "" : c.sectionPath().trim();
            if (!sectionKey.isEmpty() && sectionCounts.getOrDefault(sectionKey, 0) >= sectionCap) {
                dropped.add(drop(c, "section_limit"));
                continue;
            }
            if (parentId == null && props.getChunk().getAdjacentBlocks() > 0) {
                text = withAdjacentBlocks(c, props.getChunk().getAdjacentBlocks(), revisionChunks);
            }
            String matchedQuote = injectionGuard.sanitize(c.content() == null ? "" : c.content());
            String sanitized = injectionGuard.sanitize(text);
            int tokens = TextUtil.estimateTokens(sanitized);
            int remaining = budget - tokensUsed;
            if (remaining < 30) {
                dropped.add(drop(c, "token_budget"));
                continue;
            }
            boolean truncated = false;
            if (tokens > remaining) {
                int maxChars = Math.max(80, remaining * 2);
                sanitized = TextUtil.truncate(sanitized, maxChars);
                tokens = TextUtil.estimateTokens(sanitized);
                truncated = true;
            }
            String title = c.title();
            if (title == null) {
                title = catalog.findDocument(c.documentId(), false).map(DocumentRecord::title).orElse(null);
            }
            seenKeys.add(dedupeKey);
            if (!sectionKey.isEmpty()) {
                sectionCounts.merge(sectionKey, 1, Integer::sum);
            }
            citationNo++;
            items.add(new AssembledItem(citationNo, c.chunkId(), c.documentId(), title, c.pageNo(), c.sectionPath(),
                    sanitized, TextUtil.truncate(matchedQuote, 160), c.sortScore(), c.exactMatch(), truncated, parentId, c.chunkId()));
            tokensUsed += tokens;
        }
        return new AssemblyResult(items, dropped, tokensUsed, budget);
    }

    private String withAdjacentBlocks(Candidate c, int adjacent, Map<String, List<Chunk>> revisionChunks) {
        List<Chunk> chunks = revisionChunks.computeIfAbsent(c.revisionId(), content::findChunksByRevision);
        int idx = -1;
        for (int i = 0; i < chunks.size(); i++) {
            if (chunks.get(i).id().equals(c.chunkId())) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            return c.content() == null ? "" : c.content();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, idx - adjacent); i < idx; i++) {
            sb.append(chunks.get(i).content()).append('\n');
        }
        sb.append(c.content() == null ? "" : c.content());
        for (int i = idx + 1; i <= Math.min(chunks.size() - 1, idx + adjacent); i++) {
            sb.append('\n').append(chunks.get(i).content());
        }
        return sb.toString();
    }

    private Optional<Chunk> loadChunk(String kbId, String chunkId) {
        String key = QueryCache.chunkKey(kbId, chunkId);
        Optional<String> cached = cache.get(key);
        if (cached.isPresent()) {
            try {
                return Optional.of(Json.fromJson(cached.get(), Chunk.class));
            } catch (Exception ignored) {
                // 继续查数据库
            }
        }
        Optional<Chunk> chunk = content.findChunk(chunkId);
        chunk.ifPresent(c -> cache.put(key, Json.toJson(c), props.getCache().getChunkTtl()));
        return chunk;
    }

    private Map<String, Object> drop(Candidate c, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", c.chunkId());
        m.put("docId", c.documentId());
        m.put("reason", reason);
        m.put("exactMatch", c.exactMatch());
        return m;
    }

    @SuppressWarnings("unused")
    private static Duration ttl(KbProperties props) {
        return props.getCache().getChunkTtl();
    }
}
