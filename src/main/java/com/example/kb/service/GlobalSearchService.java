package com.example.kb.service;

import com.example.kb.common.Actor;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.security.AclService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 跨知识库全局搜索：匹配查询的文档标题/来源名，以及内容包含查询的活跃分块，
 * 知识库和文档两级都按调用方的读 ACL 过滤。
 */
@Service
public class GlobalSearchService {

    private final CatalogRepository catalog;
    private final ContentRepository content;
    private final AclService aclService;

    public GlobalSearchService(CatalogRepository catalog, ContentRepository content, AclService aclService) {
        this.catalog = catalog;
        this.content = content;
        this.aclService = aclService;
    }

    public Map<String, Object> search(String q, Actor actor, int limit) {
        String keyword = q == null ? "" : q.trim();
        int capped = Math.max(1, Math.min(limit, 20));
        List<Map<String, Object>> documents = new ArrayList<>();
        List<Map<String, Object>> chunks = new ArrayList<>();
        if (keyword.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("query", "");
            empty.put("documents", documents);
            empty.put("chunks", chunks);
            return empty;
        }
        String lower = keyword.toLowerCase(Locale.ROOT);
        for (Kb kb : catalog.listKbs()) {
            if (!aclService.canRead(kb, null, actor)) {
                continue;
            }
            List<DocumentRecord> docs = catalog.listDocumentsByKb(kb.id(), false);
            Map<String, DocumentRecord> readableDocs = new HashMap<>();
            for (DocumentRecord doc : docs) {
                if (!aclService.canRead(kb, doc, actor)) {
                    continue;
                }
                readableDocs.put(doc.id(), doc);
                if (documents.size() < capped) {
                    String title = doc.title() == null ? "" : doc.title();
                    String source = doc.sourceName() == null ? "" : doc.sourceName();
                    if (title.toLowerCase(Locale.ROOT).contains(lower) || source.toLowerCase(Locale.ROOT).contains(lower)) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("kbId", kb.id());
                        m.put("kbName", kb.name());
                        m.put("docId", doc.id());
                        m.put("title", title);
                        m.put("fileType", doc.fileType());
                        m.put("sourceName", doc.sourceName());
                        documents.add(m);
                    }
                }
            }
            if (chunks.size() < capped) {
                for (Chunk c : content.searchActiveChunksByKb(kb.id(), keyword, capped)) {
                    if (chunks.size() >= capped) {
                        break;
                    }
                    DocumentRecord doc = readableDocs.get(c.documentId());
                    if (doc == null) {
                        continue;
                    }
                    String text = c.content() == null ? "" : c.content();
                    int idx = text.toLowerCase(Locale.ROOT).indexOf(lower);
                    String snippet = idx >= 0
                            ? text.substring(Math.max(0, idx - 40), Math.min(text.length(), idx + keyword.length() + 120))
                            : text.substring(0, Math.min(text.length(), 160));
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("kbId", kb.id());
                    m.put("kbName", kb.name());
                    m.put("docId", doc.id());
                    m.put("docTitle", doc.title());
                    m.put("chunkId", c.id());
                    m.put("ordinal", c.ordinal());
                    m.put("sectionPath", c.sectionPath());
                    m.put("snippet", snippet);
                    chunks.add(m);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", keyword);
        out.put("documents", documents);
        out.put("chunks", chunks);
        return out;
    }
}
