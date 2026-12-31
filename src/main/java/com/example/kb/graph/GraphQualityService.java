package com.example.kb.graph;

import com.example.kb.common.Actor;
import com.example.kb.common.TextUtil;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.EntityRecord;
import com.example.kb.domain.RelationRecord;
import com.example.kb.domain.RelationType;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.GraphRepository;
import com.example.kb.security.AclService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.Function;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * K-08 图谱质量评估：最多抽样 kb.graph.eval-sample-size 个实体/关系（默认 100），
 * 报告实体准确率、关系准确率和方向错误率，每项都带分子和分母。
 */
@Service
public class GraphQualityService {

    private final GraphRepository graphRepo;
    private final ContentRepository content;
    private final AclService aclService;
    private final KbProperties props;
    private final GraphQueryService graphQuery;

    public GraphQualityService(GraphRepository graphRepo, ContentRepository content, AclService aclService,
                               KbProperties props, GraphQueryService graphQuery) {
        this.graphRepo = graphRepo;
        this.content = content;
        this.aclService = aclService;
        this.props = props;
        this.graphQuery = graphQuery;
    }

    private List<RelationRecord> scopedRelations(String kbId) {
        String snapshotId = graphQuery.effectiveSnapshotId(kbId);
        if (snapshotId == null) {
            return List.of();
        }
        return graphRepo.listRelationsByKb(kbId, snapshotId);
    }

    /** K-08：确定性抽取实体/关系样本供人工标注（分母为样本数）。 */
    public Map<String, Object> samples(String kbId, Integer sampleSize, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        int requested = sampleSize != null && sampleSize > 0 ? sampleSize : props.getGraph().getEvalSampleSize();
        Map<String, Map<String, Object>> annotations = annotationIndex(kbId);
        List<EntityRecord> entities = stableSample(graphQuery.activeEntities(kbId), requested, kbId, EntityRecord::id);
        List<RelationRecord> relations = stableSample(scopedRelations(kbId), requested, kbId, RelationRecord::id);
        List<Map<String, Object>> entitySamples = new ArrayList<>();
        for (EntityRecord e : entities) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("targetType", "ENTITY");
            m.put("targetId", e.id());
            m.put("canonicalName", e.canonicalName());
            m.put("type", e.type());
            m.put("aliases", e.aliases());
            m.put("annotation", annotations.get("ENTITY:" + e.id()));
            entitySamples.add(m);
        }
        List<Map<String, Object>> relationSamples = new ArrayList<>();
        for (RelationRecord r : relations) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("targetType", "RELATION");
            m.put("targetId", r.id());
            m.put("sourceId", r.sourceId());
            m.put("targetEntityId", r.targetId());
            m.put("sourceName", graphRepo.findEntity(r.sourceId()).map(EntityRecord::canonicalName).orElse(null));
            m.put("targetName", graphRepo.findEntity(r.targetId()).map(EntityRecord::canonicalName).orElse(null));
            m.put("relationType", r.type());
            m.put("confidence", r.confidence());
            m.put("sourceChunkId", r.sourceChunkId());
            m.put("annotation", annotations.get("RELATION:" + r.id()));
            relationSamples.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kbId", kbId);
        out.put("sampleSize", requested);
        out.put("entitySampleSize", entitySamples.size());
        out.put("relationSampleSize", relationSamples.size());
        out.put("entities", entitySamples);
        out.put("relations", relationSamples);
        return out;
    }

    /** K-08：保存人工判定；verdict 为 CORRECT/INCORRECT，关系还额外记录方向是否正确。 */
    public Map<String, Object> annotate(String kbId, List<Map<String, Object>> annotations, Actor actor) {
        aclService.requireWriteKb(kbId, actor);
        int saved = 0;
        List<String> errors = new ArrayList<>();
        for (Map<String, Object> a : annotations == null ? List.<Map<String, Object>>of() : annotations) {
            String targetType = a.get("targetType") == null ? null : String.valueOf(a.get("targetType")).toUpperCase();
            String targetId = a.get("targetId") == null ? null : String.valueOf(a.get("targetId"));
            String verdict = a.get("verdict") == null ? null : String.valueOf(a.get("verdict")).toUpperCase();
            if (targetType == null || targetId == null || targetId.isBlank()
                    || !(targetType.equals("ENTITY") || targetType.equals("RELATION"))) {
                errors.add("无效的标注目标: " + a.get("targetId"));
                continue;
            }
            if (verdict == null || !(verdict.equals("CORRECT") || verdict.equals("INCORRECT"))) {
                errors.add("无效的 verdict: " + a.get("verdict"));
                continue;
            }
            boolean exists = targetType.equals("ENTITY")
                    ? graphRepo.findEntity(targetId).map(e -> e.kbId().equals(kbId)).orElse(false)
                    : graphRepo.findRelation(targetId).map(r -> r.kbId().equals(kbId)).orElse(false);
            if (!exists) {
                errors.add("目标不存在或不属于该知识空间: " + targetId);
                continue;
            }
            Boolean directionCorrect = null;
            if (a.get("directionCorrect") instanceof Boolean b) {
                directionCorrect = b;
            } else if (a.get("directionCorrect") != null && !String.valueOf(a.get("directionCorrect")).isBlank()) {
                directionCorrect = Boolean.parseBoolean(String.valueOf(a.get("directionCorrect")));
            }
            graphRepo.upsertQualityAnnotation(kbId, targetType, targetId, verdict, directionCorrect,
                    actor.userId(), a.get("note") == null ? null : String.valueOf(a.get("note")));
            saved++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", saved);
        out.put("errors", errors);
        return out;
    }

    private Map<String, Map<String, Object>> annotationIndex(String kbId) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Map<String, Object> a : graphRepo.listQualityAnnotations(kbId)) {
            out.put(String.valueOf(a.get("target_type")) + ":" + String.valueOf(a.get("target_id")), a);
        }
        return out;
    }

    public Map<String, Object> evaluate(String kbId, Integer sampleSize, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        int requested = sampleSize != null && sampleSize > 0 ? sampleSize : props.getGraph().getEvalSampleSize();
        List<EntityRecord> entitySample = stableSample(graphQuery.activeEntities(kbId), requested, kbId, EntityRecord::id);
        int entityCorrect = 0;
        for (EntityRecord e : entitySample) {
            boolean found = GraphBuilder.isValidEntityName(e.canonicalName())
                    && content.activeChunkContains(kbId, e.canonicalName());
            if (!found && e.aliases() != null) {
                for (String a : e.aliases()) {
                    if (a != null && a.length() >= 2 && content.activeChunkContains(kbId, a)) {
                        found = true;
                        break;
                    }
                }
            }
            if (found) {
                entityCorrect++;
            }
        }
        List<RelationRecord> relationSample = stableSample(scopedRelations(kbId), requested, kbId, RelationRecord::id);
        int relationCorrect = 0;
        int directionErrors = 0;
        List<String> directionErrorIds = new ArrayList<>();
        for (RelationRecord r : relationSample) {
            String text = content.findChunk(r.sourceChunkId()).map(c -> c.content()).orElse(null);
            if (text == null) {
                continue;
            }
            EntityRecord source = graphRepo.findEntity(r.sourceId()).orElse(null);
            EntityRecord target = graphRepo.findEntity(r.targetId()).orElse(null);
            if (source == null || target == null) {
                continue;
            }
            boolean mentions = text.contains(source.canonicalName()) && text.contains(target.canonicalName());
            if (mentions) {
                relationCorrect++;
            }
            RelationType type = RelationType.valueOf(r.type());
            boolean valid = true;
            for (String sentence : TextUtil.splitSentences(text)) {
                if (!DirectionValidator.valid(sentence, source.canonicalName(), target.canonicalName(), type)) {
                    valid = false;
                    break;
                }
            }
            if (!valid) {
                directionErrors++;
                directionErrorIds.add(r.id());
            }
        }
        Map<String, Map<String, Object>> annotations = annotationIndex(kbId);
        boolean humanAnnotated = false;
        int humanEntityCorrect = 0;
        int humanEntityAnnotated = 0;
        int humanRelationCorrect = 0;
        int humanRelationAnnotated = 0;
        int humanDirectionErrors = 0;
        for (EntityRecord e : entitySample) {
            Map<String, Object> a = annotations.get("ENTITY:" + e.id());
            if (a != null) {
                humanEntityAnnotated++;
                if ("CORRECT".equals(String.valueOf(a.get("verdict")))) {
                    humanEntityCorrect++;
                }
            }
        }
        for (RelationRecord r : relationSample) {
            Map<String, Object> a = annotations.get("RELATION:" + r.id());
            if (a != null) {
                humanRelationAnnotated++;
                if ("CORRECT".equals(String.valueOf(a.get("verdict")))) {
                    humanRelationCorrect++;
                }
                if (Boolean.FALSE.equals(a.get("direction_correct"))) {
                    humanDirectionErrors++;
                }
            }
        }
        humanAnnotated = humanEntityAnnotated > 0 || humanRelationAnnotated > 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sampleSize", requested);
        out.put("entitySampleSize", entitySample.size());
        out.put("relationSampleSize", relationSample.size());
        out.put("source", humanAnnotated ? "human" : "auto");
        out.put("humanAnnotated", humanAnnotated);
        out.put("entityAnnotatedCount", humanEntityAnnotated);
        out.put("relationAnnotatedCount", humanRelationAnnotated);
        out.put("entityCoverage", rate(humanEntityAnnotated, entitySample.size()));
        out.put("relationCoverage", rate(humanRelationAnnotated, relationSample.size()));
        if (humanAnnotated) {
            // 准确率只在已标注的样本上计算；未标注的样本作为覆盖率报告。
            out.put("entityAccuracy", rate(humanEntityCorrect, humanEntityAnnotated));
            out.put("relationAccuracy", rate(humanRelationCorrect, humanRelationAnnotated));
            out.put("directionErrorRate", rate(humanDirectionErrors, humanRelationAnnotated));
            out.put("directionErrorRelationIds", directionErrorIds);
        } else {
            out.put("entityAccuracy", rate(entityCorrect, entitySample.size()));
            out.put("relationAccuracy", rate(relationCorrect, relationSample.size()));
            out.put("directionErrorRate", rate(directionErrors, relationSample.size()));
            out.put("directionErrorRelationIds", directionErrorIds);
        }
        return out;
    }

    /**
     * 确定性伪随机抽样：对 (kbId, id) 做稳定哈希，避免按 id 排序取前 N 行带来的偏差，
     * 同时保证不同调用抽到的样本与人工标注保持一致。
     */
    private static <T> List<T> stableSample(List<T> source, int size, String kbId, Function<T, String> idFn) {
        List<T> copy = new ArrayList<>(source == null ? List.of() : source);
        copy.sort(Comparator
                .comparingLong((T e) -> Math.floorMod((kbId + ":" + idFn.apply(e)).hashCode(), 1_000_003))
                .thenComparing(idFn));
        int limit = Math.min(Math.max(0, size), copy.size());
        return new ArrayList<>(copy.subList(0, limit));
    }

    private Map<String, Object> rate(int numerator, int denominator) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("numerator", numerator);
        m.put("denominator", denominator);
        m.put("rate", denominator == 0 ? null : (double) numerator / denominator);
        return m;
    }
}
