package com.example.kb.chunk;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.KbException;
import com.example.kb.common.Json;
import com.example.kb.common.TextUtil;
import com.example.kb.domain.AclEntry;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.DocumentRevision;
import com.example.kb.domain.Kb;
import com.example.kb.ingest.validate.ChunkGate;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.OpsRepository;
import com.example.kb.security.AclService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 运行选定的切分策略，经分块校验后连同完整元数据持久化。 */
@Service
public class Chunker {

    private final ChunkStrategyRegistry registry;
    private final ChunkGate gate;
    private final ContentRepository content;
    private final CatalogRepository catalog;
    private final OpsRepository ops;
    private final AclService aclService;

    public Chunker(ChunkStrategyRegistry registry, ChunkGate gate, ContentRepository content,
                   CatalogRepository catalog, OpsRepository ops, AclService aclService) {
        this.registry = registry;
        this.gate = gate;
        this.content = content;
        this.catalog = catalog;
        this.ops = ops;
        this.aclService = aclService;
    }

    public record ChunkResult(String strategyName, String strategyVersion, List<Chunk> chunks, List<ChunkDraft> drafts,
                              String degradeAction) {
    }

    public List<ChunkDraft> draft(DocumentRevision revision, ChunkParams params) {
        ChunkStrategy strategy = registry.get(params.strategy());
        return strategy.chunk(revision.parsed(), params);
    }

    public ChunkResult chunkAndPersist(DocumentRecord doc, DocumentRevision revision, Kb kb, ChunkParams params) {
        if (revision.parsed() == null) {
            throw new KbException(ErrorCode.INGEST_PARSE_FAILED, "revision 尚未解析");
        }
        List<ChunkDraft> drafts = draft(revision, params);
        ChunkGate.GateResult gateResult = gate.validate(drafts, params);
        String degradeAction = null;
        ChunkParams effectiveParams = params;
        if (!gateResult.passed()) {
            // D-08 降级分支：先合并悬空/过短的碎片，再退到带章节前缀的递归字符切分，
            // 仍不行则转人工审核。
            List<ChunkDraft> merged = mergeFragments(drafts, params);
            ChunkGate.GateResult mergedGate = merged.isEmpty() ? null : gate.validate(merged, params);
            if (mergedGate != null && mergedGate.passed()) {
                drafts = merged;
                gateResult = mergedGate;
                degradeAction = "chunk_merged_fragments";
            } else {
                ChunkParams fallbackParams = new ChunkParams(RecursiveSectionStrategy.NAME, params.windowTokens(),
                        params.overlapRatio(), params.maxTokens(), false, params.semanticThreshold(), params.minChars());
                List<ChunkDraft> fallbackDrafts = registry.get(RecursiveSectionStrategy.NAME)
                        .chunk(revision.parsed(), fallbackParams);
                List<ChunkDraft> repaired = mergeFragments(fallbackDrafts, fallbackParams);
                ChunkGate.GateResult fallbackGate = gate.validate(repaired, fallbackParams);
                if (fallbackGate.passed()) {
                    drafts = repaired;
                    effectiveParams = fallbackParams;
                    gateResult = fallbackGate;
                    degradeAction = "chunk_fallback_recursive";
                }
            }
        }
        if (!gateResult.passed()) {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("kind", "CHUNK_VALIDATION");
            payload.put("revisionId", revision.id());
            payload.put("documentId", doc.id());
            payload.put("reason", gateResult.reason());
            payload.put("problems", gateResult.problems());
            String reviewId = ops.insertReview("PARSE_FAIL", "REVISION", revision.id(), payload);
            throw new KbException(ErrorCode.CHUNK_VALIDATION_FAILED,
                    ErrorCode.CHUNK_VALIDATION_FAILED.defaultMessage() + " (" + gateResult.reason() + ", reviewTaskId=" + reviewId + ")");
        }
        String strategyVersion = registry.versionOf(effectiveParams);
        List<AclEntry> effectiveAcl = aclService.effectiveDocumentAcl(kb, doc);
        List<Chunk> chunks = persist(doc, revision, effectiveAcl, drafts, effectiveParams, strategyVersion);
        return new ChunkResult(effectiveParams.strategy(), strategyVersion, chunks, drafts, degradeAction);
    }

    /**
     * 把不满足独立可读启发式规则的分块（过短，或以悬空标点结尾）合并到后面或前面的相邻分块，
     * 同时不超过 maxTokens。存在父子关联时返回空列表（重排 ordinal 会让关联失效），
     * 碎片修不好时也返回空列表。
     */
    List<ChunkDraft> mergeFragments(List<ChunkDraft> drafts, ChunkParams params) {
        if (drafts == null || drafts.isEmpty()) {
            return List.of();
        }
        for (ChunkDraft d : drafts) {
            if (d.parentOrdinal() != null) {
                return List.of();
            }
        }
        List<ChunkDraft> out = new ArrayList<>();
        int i = 0;
        while (i < drafts.size()) {
            ChunkDraft cur = drafts.get(i);
            while (!gate.isStandalone(cur.content(), params.minChars()) && i + 1 < drafts.size()) {
                ChunkDraft next = drafts.get(i + 1);
                String joined = (cur.content() + " " + next.content()).trim();
                int tokens = TextUtil.estimateTokens(joined);
                if (tokens > params.maxTokens()) {
                    break;
                }
                cur = new ChunkDraft(cur.ordinal(), joined,
                        cur.sectionPath() != null && !cur.sectionPath().isBlank() ? cur.sectionPath() : next.sectionPath(),
                        cur.pageNo() != null ? cur.pageNo() : next.pageNo(), null, tokens);
                i++;
            }
            out.add(cur);
            i++;
        }
        // 第二轮：把剩下的坏片段向前合并，最后再兜底去掉末尾悬空的标点
        List<ChunkDraft> fixed = new ArrayList<>();
        for (ChunkDraft d : out) {
            String content = d.content();
            if (!gate.isStandalone(content, params.minChars()) && !fixed.isEmpty()) {
                ChunkDraft prev = fixed.get(fixed.size() - 1);
                String joined = (prev.content() + " " + content).trim();
                int tokens = TextUtil.estimateTokens(joined);
                if (tokens <= params.maxTokens() && gate.isStandalone(joined, params.minChars())) {
                    fixed.set(fixed.size() - 1, new ChunkDraft(prev.ordinal(), joined, prev.sectionPath(),
                            prev.pageNo() != null ? prev.pageNo() : d.pageNo(), null, tokens));
                    continue;
                }
            }
            if (!gate.isStandalone(content, params.minChars())) {
                content = trimDangling(content);
                if (gate.isStandalone(content, params.minChars())) {
                    d = new ChunkDraft(d.ordinal(), content, d.sectionPath(), d.pageNo(), null, TextUtil.estimateTokens(content));
                }
            }
            fixed.add(d);
        }
        List<ChunkDraft> renumbered = new ArrayList<>();
        int ordinal = 0;
        for (ChunkDraft d : fixed) {
            renumbered.add(new ChunkDraft(ordinal++, d.content(), d.sectionPath(), d.pageNo(), null, d.tokenCount()));
        }
        return renumbered;
    }

    private static String trimDangling(String content) {
        String c = content == null ? "" : content.trim();
        while (c.length() > 1) {
            char last = c.charAt(c.length() - 1);
            if (last == ':' || last == '：' || last == ',' || last == '，' || last == '、') {
                c = c.substring(0, c.length() - 1).trim();
            } else {
                break;
            }
        }
        return c;
    }

    public List<Chunk> persist(DocumentRecord doc, DocumentRevision revision, List<AclEntry> effectiveAcl,
                               List<ChunkDraft> drafts, ChunkParams params, String strategyVersion) {
        content.deleteChunksByRevision(revision.id());
        Map<Integer, String> idByOrdinal = new HashMap<>();
        for (ChunkDraft d : drafts) {
            idByOrdinal.put(d.ordinal(), Ids.newId());
        }
        List<Chunk> chunks = new ArrayList<>();
        Instant now = Instant.now();
        for (ChunkDraft d : drafts) {
            String id = idByOrdinal.get(d.ordinal());
            String parentId = d.parentOrdinal() == null ? null : idByOrdinal.get(d.parentOrdinal());
            Chunk chunk = new Chunk(id, revision.id(), doc.id(), doc.kbId(), d.ordinal(), d.content(), d.tokenCount(),
                    null, null, params.strategy(), strategyVersion, d.sectionPath(), d.pageNo(), parentId,
                    effectiveAcl, doc.sourceUri(), revision.version(), now);
            chunks.add(chunk);
        }
        content.insertChunks(chunks);
        catalog.updateRevisionStatus(revision.id(), "CHUNKED", now);
        return chunks;
    }

    /** 被其他草稿当作父分块的 ordinal。父分块不直接建索引，索引的是子分块。 */
    public static Set<Integer> parentOrdinals(List<ChunkDraft> drafts) {
        Set<Integer> parents = new HashSet<>();
        for (ChunkDraft d : drafts) {
            if (d.parentOrdinal() != null) {
                parents.add(d.parentOrdinal());
            }
        }
        return parents;
    }

    public static boolean hasParentChild(List<Chunk> chunks) {
        return chunks.stream().anyMatch(c -> c.parentChunkId() != null);
    }

    public static String summarize(List<ChunkDraft> drafts) {
        return Json.toJson(Map.of("drafts", drafts.size()));
    }
}
