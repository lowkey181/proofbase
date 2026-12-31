package com.example.kb.graph;

import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.config.KbChatModel;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.EntityRecord;
import com.example.kb.domain.RelationRecord;
import com.example.kb.domain.RelationType;
import com.example.kb.index.consistency.OutboxService;
import com.example.kb.repository.GraphRepository;
import com.example.kb.repository.OpsRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * K-01/K-04/K-05/K-09 图谱构建：带别名的结构化实体声明、规则 + 模型双通道关系抽取、
 * 按 (source, target, type) 去重保留置信度最高的、方向校验、
 * 低置信度/冲突候选进审核队列（不生效），来源信息始终填写。
 *
 * <p>规则候选要求是完整的类名词实体名（由标点/空格界定、不含句子碎片/虚词），
 * 不会把自然语言子句变成图谱节点。
 * 可选的 Neo4j 镜像同步每次构建只发一个快照批次事件。</p>
 */
@Service
public class GraphBuilder {

    private static final String NAME = "[\\u4e00-\\u9fffA-Za-z0-9_+.#\\-]{2,30}";
    private static final String BOUNDARY = "(?:^|[，,。；;：:！？!?、\\s“”\"'（）()【】\\[\\]|])";
    private static final Pattern NAME_PATTERN = Pattern.compile("^" + NAME + "$");

    private record Rule(String name, Pattern pattern, RelationType type, boolean swap, double confidence, String channel) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule("part_of_is", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*是\\s*(" + NAME + "?)\\s*的(?:一部分|组成部分|子模块|子集|子服务)"), RelationType.PART_OF, false, 0.92, "rule"),
            new Rule("part_of_by", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*由\\s*(" + NAME + "?)\\s*(?:组成|构成)"), RelationType.PART_OF, true, 0.88, "rule"),
            new Rule("part_of_contains", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*(?:包含|包括)\\s*(" + NAME + ")"), RelationType.PART_OF, true, 0.84, "rule"),
            new Rule("belongs_to", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*(?:属于|归属于)\\s*(" + NAME + ")"), RelationType.BELONGS_TO, false, 0.90, "rule"),
            new Rule("depends_on", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*(?:依赖于|依赖)\\s*(" + NAME + ")"), RelationType.DEPENDS_ON, false, 0.88, "rule"),
            new Rule("causes", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*(?:导致|引起|造成)\\s*(" + NAME + ")"), RelationType.CAUSES, false, 0.88, "rule"),
            new Rule("defined_as", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*(?:是指|指的是|被定义为|定义为)\\s*(" + NAME + ")"), RelationType.DEFINED_AS, false, 0.86, "rule"),
            // 模型通道（模拟）：规则更宽松、置信度更低，还专门埋了被动语态的方向坑
            new Rule("model_needs_support", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*需要\\s*(" + NAME + "?)\\s*的?(?:支持|配合|协助)"), RelationType.DEPENDS_ON, false, 0.58, "model"),
            new Rule("model_part_of_passive", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*被\\s*(" + NAME + "?)\\s*(?:包含|包括)"), RelationType.PART_OF, false, 0.66, "model"),
            new Rule("model_causes_passive_correct", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*由\\s*(" + NAME + "?)\\s*(?:导致|引起|造成)"), RelationType.CAUSES, true, 0.64, "model"),
            new Rule("model_causes_passive_wrong", Pattern.compile(BOUNDARY + "(" + NAME + "?)\\s*被\\s*(" + NAME + "?)\\s*(?:导致|引起|造成)"), RelationType.CAUSES, false, 0.57, "model")
    );

    private static final Pattern ENTITY_DECL = Pattern.compile("实体[:：]\\s*([^（(\\n]+)[（(]([^）)]*)[）)]");

    /** 从抓到的名称里去掉的前导连词 / 话语标记。 */
    private static final List<String> LEADING_TRIM = List.of("其中", "并且", "而且", "同时", "但是", "但", "因此", "所以",
            "如果", "当", "对于", "根据", "按照", "在", "由", "而", "并", "且", "则", "即", "也", "还", "又", "再");

    /** Trailing auxiliaries/particles trimmed from a captured clause fragment (e.g. "主键乱序会" -> "主键乱序"). */
    private static final List<String> TRAILING_TRIM = List.of("可能", "已经", "正在", "往往", "通常", "一般", "应该", "必须",
            "需要", "可以", "能够", "会", "将", "要", "能", "就", "才", "都", "也", "还", "又", "再", "更", "最", "很", "太", "的", "了");

    private static final String BAD_START = "的了是在和与或及被把让给对向从到为以于之其它他她这那哪但而并且则即就才都也还又再更最很太不没无可要应需想";
    private static final String BAD_END = "的了是在和与或及被把让给对向从到为以于之其它他她这那吗呢吧啊着过很太更最都也还就又再才只不没会能要应需可后前时中上下去来";
    private static final List<String> BAD_SUBSTRINGS = List.of("的", "之", "其", "反对", "指出", "认为", "强调", "因为", "所以",
            "但是", "而且", "并且", "同时", "因此", "由于", "通过", "根据", "按照", "关于", "对于", "其中", "已经", "正在",
            "可能", "应该", "必须", "需要", "可以", "能够", "往往", "通常", "一般", "比如", "例如", "如果", "不会", "不能",
            "不要", "就能", "就可", "或者", "还是", "就是", "只是", "不是", "没有", "无法", "如何", "为什么", "什么", "怎么",
            "是否", "和", "与", "或");

    private final EntityService entities;
    private final GraphRepository graphRepo;
    private final OpsRepository ops;
    private final OutboxService outbox;
    private final KbProperties props;
    private final KbChatModel chatModel;
    private static final Logger log = LoggerFactory.getLogger(GraphBuilder.class);

    public GraphBuilder(EntityService entities, GraphRepository graphRepo, OpsRepository ops, OutboxService outbox,
                        KbProperties props, ObjectProvider<KbChatModel> chatModelProvider) {
        this.entities = entities;
        this.graphRepo = graphRepo;
        this.ops = ops;
        this.outbox = outbox;
        this.props = props;
        this.chatModel = chatModelProvider == null ? null : chatModelProvider.getIfAvailable();
    }

    public record GraphBuildResult(int entityCount, int relationCount, int pendingRelations, int reviewTasks,
                                   List<String> eventIds) {
    }

    /**
     * 校验抽取出的实体名：是边界完整的名称，不含空白/标点，
     * 首尾没有虚词，也不含句子碎片标记。public 以便测试和质量检查使用。
     */
    public static boolean isValidEntityName(String raw) {
        if (raw == null) {
            return false;
        }
        String name = raw.trim();
        if (name.length() < 2 || name.length() > 30) {
            return false;
        }
        if (!NAME_PATTERN.matcher(name).matches()) {
            return false;
        }
        char first = name.charAt(0);
        char last = name.charAt(name.length() - 1);
        if (BAD_START.indexOf(first) >= 0 || BAD_END.indexOf(last) >= 0) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String bad : BAD_SUBSTRINGS) {
            if (lower.contains(bad)) {
                return false;
            }
        }
        // 纯数字 / 纯标点不是实体名
        return !name.matches("[0-9+.#\\-]+");
    }

    public GraphBuildResult buildForSnapshot(String kbId, String snapshotId, List<Chunk> chunks) {
        graphRepo.deleteRelationsBySnapshot(kbId, snapshotId);
        List<String> eventIds = new ArrayList<>();
        Map<String, EntityRecord> touched = new LinkedHashMap<>();
        int reviews = 0;

        // 1) 带别名的结构化实体声明（K-01）
        for (Chunk chunk : chunks) {
            Matcher m = ENTITY_DECL.matcher(chunk.content());
            while (m.find()) {
                String name = m.group(1).trim();
                String attrs = m.group(2);
                String type = "UNKNOWN";
                List<String> aliases = new ArrayList<>();
                for (String part : attrs.split("[；;]")) {
                    String p = part.trim();
                    if (p.startsWith("类型")) {
                        type = p.replaceFirst("类型[:：]\\s*", "").trim();
                    } else if (p.startsWith("别名")) {
                        String raw = p.replaceFirst("别名[:：]\\s*", "").trim();
                        for (String a : raw.split("[、,，]")) {
                            if (!a.isBlank()) {
                                aliases.add(a.trim());
                            }
                        }
                    }
                }
                EntityRecord e = entities.resolveOrCreate(kbId, name, type);
                entities.refreshType(kbId, e.id(), EntityService.inferType(e.canonicalName()));
                e = graphRepo.findEntity(e.id()).orElse(e);
                touched.put(e.id(), e);
                for (String alias : aliases) {
                    Optional<String> owner = graphRepo.findAliasOwner(kbId, EntityService.normalize(alias));
                    if (owner.isPresent() && !owner.get().equals(e.id())) {
                        if (!ops.hasPendingReviewContaining("ENTITY_MERGE",
                                Map.of("sourceEntityId", e.id(), "targetEntityId", owner.get()))) {
                            ops.insertReview("ENTITY_MERGE", "ENTITY", e.id(),
                                    Map.of("sourceEntityId", e.id(), "targetEntityId", owner.get(), "alias", alias,
                                            "reason", "alias_conflict"));
                            reviews++;
                        }
                    } else {
                        entities.addAlias(kbId, e.id(), alias);
                    }
                }
            }
        }

        // 2) 两个通道产出的关系候选
        Map<String, List<Candidate>> byTriple = new LinkedHashMap<>();
        for (Chunk chunk : chunks) {
            for (String sentence : com.example.kb.common.TextUtil.splitSentences(chunk.content())) {
                for (Rule rule : RULES) {
                    Matcher m = rule.pattern().matcher(sentence);
                    while (m.find()) {
                        // 目标名在长度上限之后还有名称字符时，不要悄悄截断。
                        if (m.end(2) < sentence.length() && isNameChar(sentence.charAt(m.end(2)))
                                && m.end(2) - m.start(2) >= 30) {
                            continue;
                        }
                        String a = cleanName(m.group(1));
                        String b = cleanName(m.group(2));
                        if (!isValidEntityName(a) || !isValidEntityName(b) || a.equalsIgnoreCase(b)) {
                            continue;
                        }
                        String sourceName = rule.swap() ? b : a;
                        String targetName = rule.swap() ? a : b;
                        byTriple.computeIfAbsent(kbId + "|" + EntityService.normalize(sourceName) + "|"
                                        + EntityService.normalize(targetName) + "|" + rule.type().name(), k -> new ArrayList<>())
                                .add(new Candidate(sourceName, targetName, rule.type(), rule.confidence(), rule.channel(), sentence, chunk.id()));
                    }
                }
            }
        }

        // K-04/K-09 模型通道（kb.graph.model-channel-enabled 开启）：让生成模型用 JSON 返回关系；
        // 候选走和规则一样的去重/方向/置信度审核流程。
        if (props.getGraph().isModelChannelEnabled() && chatModel != null) {
            for (Chunk chunk : chunks) {
                for (Candidate c : extractModelCandidates(chunk)) {
                    byTriple.computeIfAbsent(kbId + "|" + EntityService.normalize(c.sourceName()) + "|"
                                    + EntityService.normalize(c.targetName()) + "|" + c.type().name(), k -> new ArrayList<>())
                            .add(c);
                }
            }
        }

        // 检测同一无序对 + 类型的方向冲突
        java.util.Set<String> conflicted = new java.util.HashSet<>();
        for (String key : byTriple.keySet()) {
            String[] parts = key.split("\\|");
            String reverse = parts[0] + "|" + parts[2] + "|" + parts[1] + "|" + parts[3];
            if (byTriple.containsKey(reverse)) {
                conflicted.add(key);
                conflicted.add(reverse);
            }
        }

        int effective = 0;
        int pending = 0;
        for (Map.Entry<String, List<Candidate>> entry : byTriple.entrySet()) {
            List<Candidate> list = entry.getValue();
            Candidate best = list.stream().max(java.util.Comparator.comparingDouble(Candidate::confidence)).orElseThrow();
            EntityRecord source = entities.resolveOrCreate(kbId, best.sourceName(), EntityService.inferType(best.sourceName()));
            EntityRecord target = entities.resolveOrCreate(kbId, best.targetName(), EntityService.inferType(best.targetName()));
            entities.refreshType(kbId, source.id(), EntityService.inferType(source.canonicalName()));
            entities.refreshType(kbId, target.id(), EntityService.inferType(target.canonicalName()));
            source = graphRepo.findEntity(source.id()).orElse(source);
            target = graphRepo.findEntity(target.id()).orElse(target);
            touched.put(source.id(), source);
            touched.put(target.id(), target);
            if (source.id().equals(target.id())) {
                continue;
            }
            boolean directionOk = true;
            for (Candidate c : list) {
                if (!DirectionValidator.valid(c.sentence(), c.sourceName(), c.targetName(), c.type())) {
                    directionOk = false;
                    break;
                }
            }
            boolean conflict = conflicted.contains(entry.getKey());
            boolean lowConfidence = best.confidence() < props.getGraph().getConfidenceThreshold();
            boolean needsReview = conflict || lowConfidence || !directionOk;
            String status = needsReview ? "PENDING" : "APPROVED";

            Optional<RelationRecord> existingOpt = graphRepo.findRelationByTriple(kbId, snapshotId, source.id(), target.id(), best.type().name());
            RelationRecord relation;
            Instant now = Instant.now();
            if (existingOpt.isPresent()) {
                relation = existingOpt.get();
                if ("APPROVED".equals(relation.reviewStatus()) && needsReview) {
                    // 已通过的关系保持不动
                } else if ("APPROVED".equals(relation.reviewStatus()) || !needsReview) {
                    graphRepo.updateRelationForBuild(relation.id(), Math.max(relation.confidence(), best.confidence()),
                            "APPROVED".equals(relation.reviewStatus()) ? "APPROVED" : status, best.channel(), "FORWARD",
                            best.sourceChunkId(), snapshotId, now);
                    relation = graphRepo.findRelation(relation.id()).orElse(relation);
                }
            } else {
                relation = new RelationRecord(Ids.newId(), kbId, source.id(), target.id(), best.type().name(), "FORWARD",
                        best.sourceChunkId(), best.confidence(), status, best.channel(), snapshotId, now, now);
                graphRepo.insertRelation(relation);
            }
            if (needsReview) {
                if (!"APPROVED".equals(relation.reviewStatus())) {
                    String reason = conflict ? "direction_conflict" : (!directionOk ? "direction_error" : "low_confidence");
                    if (!ops.hasPendingReviewContaining("GRAPH_RELATION", Map.of("relationId", relation.id()))) {
                        ops.insertReview("GRAPH_RELATION", "RELATION", relation.id(), Map.of(
                                "relationId", relation.id(), "sourceName", best.sourceName(), "targetName", best.targetName(),
                                "type", best.type().name(), "confidence", best.confidence(), "reason", reason,
                                "sourceChunkId", best.sourceChunkId()));
                        reviews++;
                        pending++;
                    }
                }
            } else if ("APPROVED".equals(relation.reviewStatus())) {
                effective++;
            }
        }

        // 3) 实体镜像 + 合并建议（K-02）；整个快照只发一个批次同步事件，
        //    避免重建时扇出成百上千条按实体/关系拆分的 outbox 事件。
        for (EntityRecord e : touched.values()) {
            entities.refreshType(kbId, e.id(), EntityService.inferType(e.canonicalName()));
        }
        if (!touched.isEmpty()) {
            eventIds.add(outbox.enqueue(snapshotId, "GRAPH_SYNC",
                    Map.of("kbId", kbId, "snapshotId", snapshotId, "kind", "snapshot")));
        }
        reviews += entities.suggestMerges(kbId).size();
        return new GraphBuildResult(touched.size(), effective + pending, pending, reviews, eventIds);
    }

    @SuppressWarnings("unchecked")
    private List<Candidate> extractModelCandidates(Chunk chunk) {
        List<Candidate> out = new ArrayList<>();
        String content = chunk.content() == null ? "" : chunk.content();
        if (content.isBlank()) {
            return out;
        }
        String snippet = content.length() > 1800 ? content.substring(0, 1800) : content;
        String system = "你是知识图谱关系抽取器。只从文本中抽取明确表达的关系，不要编造。"
                + "关系类型只能是 PART_OF、DEPENDS_ON、CAUSES、DEFINED_AS、BELONGS_TO。"
                + "source/target 必须是完整的名词性实体（2-30 字，不能是句子片段、代词、连词或包含“的/了/是/会/可能”的短语）。"
                + "只输出 JSON 对象：{\"relations\":[{\"source\":\"实体A\",\"target\":\"实体B\",\"type\":\"PART_OF\",\"confidence\":0.8,\"sentence\":\"原文依据句子\"}]}。没有关系时返回 {\"relations\":[]}。";
        try {
            ChatResponse resp = chatModel.call(new Prompt(List.of(new SystemMessage(system), new UserMessage(snippet))));
            String text = resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                    ? null : resp.getResult().getOutput().getText();
            if (text == null || text.isBlank()) {
                return out;
            }
            String trimmed = text.trim();
            if (trimmed.startsWith("```")) {
                int first = trimmed.indexOf('\n');
                int last = trimmed.lastIndexOf("```");
                if (first >= 0 && last > first) {
                    trimmed = trimmed.substring(first + 1, last).trim();
                }
            }
            Object relationsObj = null;
            try {
                Map<String, Object> map = Json.toMap(trimmed);
                relationsObj = map.get("relations");
            } catch (Exception parseError) {
                log.debug("graph model channel output is not JSON chunk={}", chunk.id());
            }
            if (relationsObj instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> m)) {
                        continue;
                    }
                    String source = m.get("source") == null ? null : cleanName(String.valueOf(m.get("source")));
                    String target = m.get("target") == null ? null : cleanName(String.valueOf(m.get("target")));
                    String typeName = m.get("type") == null ? null : String.valueOf(m.get("type")).trim().toUpperCase(java.util.Locale.ROOT);
                    if (!isValidEntityName(source) || !isValidEntityName(target) || source.equalsIgnoreCase(target)
                            || typeName == null) {
                        continue;
                    }
                    RelationType type;
                    try {
                        type = RelationType.valueOf(typeName);
                    } catch (IllegalArgumentException ex) {
                        continue;
                    }
                    double confidence = 0.6;
                    if (m.get("confidence") instanceof Number n) {
                        confidence = Math.max(0.0, Math.min(1.0, n.doubleValue()));
                    }
                    String sentence = m.get("sentence") == null || String.valueOf(m.get("sentence")).isBlank()
                            ? content.length() > 200 ? content.substring(0, 200) : content : String.valueOf(m.get("sentence"));
                    out.add(new Candidate(source, target, type, confidence, "model", sentence, chunk.id()));
                }
            }
        } catch (Exception e) {
            log.warn("graph model channel call failed chunk={} error={}", chunk.id(), e.getMessage());
        }
        return out;
    }

    private static boolean isNameChar(char c) {
        return (c >= '\u4e00' && c <= '\u9fff') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == '+' || c == '.' || c == '#' || c == '-';
    }

    static String cleanName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        boolean changed = true;
        while (changed && s.length() > 2) {
            changed = false;
            for (String prefix : LEADING_TRIM) {
                if (s.startsWith(prefix) && s.length() > prefix.length() + 1) {
                    s = s.substring(prefix.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        changed = true;
        while (changed && s.length() > 2) {
            changed = false;
            for (String suffix : TRAILING_TRIM) {
                if (s.endsWith(suffix) && s.length() > suffix.length() + 1) {
                    s = s.substring(0, s.length() - suffix.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        return s;
    }

    static String inferType(String name) {
        return EntityService.inferType(name);
    }

    private record Candidate(String sourceName, String targetName, RelationType type, double confidence,
                             String channel, String sentence, String sourceChunkId) {
    }
}
