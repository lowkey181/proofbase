package com.example.kb.graph;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.Ids;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.domain.EntityRecord;
import com.example.kb.repository.GraphRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * K-01/K-02/K-03 实体归一化、别名表、可回滚的合并记录。
 * 归一化后同名但类型不同的实体各自保留（同形异义不合并）。
 */
@Service
public class EntityService {

    private final GraphRepository graphRepo;
    private final com.example.kb.repository.OpsRepository ops;

    public EntityService(GraphRepository graphRepo, com.example.kb.repository.OpsRepository ops) {
        this.graphRepo = graphRepo;
        this.ops = ops;
    }

    /** 归一化：全角转半角、转小写、去掉空格和引号类标点。 */
    public static String normalize(String name) {
        if (name == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : name.trim().toCharArray()) {
            if (c == '\u3000') {
                continue;
            }
            if (c >= '\uFF01' && c <= '\uFF5E') {
                c = (char) (c - 0xFEE0);
            }
            if (Character.isWhitespace(c)) {
                continue;
            }
            char lower = Character.toLowerCase(c);
            if ("\"'“”‘’《》()（）[]【】,，.。;；:：".indexOf(lower) >= 0) {
                continue;
            }
            sb.append(lower);
        }
        return sb.toString();
    }

    public Optional<EntityRecord> lookup(String kbId, String text) {
        String norm = normalize(text);
        if (norm.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> owner = graphRepo.findAliasOwner(kbId, norm);
        if (owner.isPresent()) {
            return followMerge(owner.get());
        }
        Optional<EntityRecord> direct = graphRepo.findEntityByNormalizedNameAnyType(kbId, norm);
        if (direct.isPresent()) {
            return followMerge(direct.get().id());
        }
        return Optional.empty();
    }

    public Optional<EntityRecord> followMerge(String entityId) {
        String current = entityId;
        for (int i = 0; i < 10; i++) {
            EntityRecord e = graphRepo.findEntity(current).orElse(null);
            if (e == null) {
                return Optional.empty();
            }
            if (e.mergedIntoId() == null) {
                return Optional.of(e);
            }
            current = e.mergedIntoId();
        }
        return graphRepo.findEntity(current);
    }

    public EntityRecord resolveOrCreate(String kbId, String name, String typeHint) {
        String display = name == null ? "" : name.trim();
        String norm = normalize(display);
        if (norm.isEmpty()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "实体名称不能为空");
        }
        String type = normalizeType(typeHint);
        if ("UNKNOWN".equals(type)) {
            type = inferType(display);
        }
        Optional<EntityRecord> existing = lookup(kbId, display);
        if (existing.isPresent()) {
            EntityRecord e = existing.get();
            // K-03：同名但显式类型不同视为同形异义，保留为不同实体
            if (!"UNKNOWN".equals(type) && !"UNKNOWN".equals(e.type()) && !type.equals(e.type())) {
                Optional<EntityRecord> typed = graphRepo.findEntityByNormalizedName(kbId, norm, type);
                if (typed.isPresent()) {
                    return followMerge(typed.get().id()).orElse(typed.get());
                }
                return create(kbId, display, norm, type);
            }
            if ("UNKNOWN".equals(e.type()) && !"UNKNOWN".equals(type)) {
                graphRepo.updateEntityType(e.id(), type, Instant.now());
                e = graphRepo.findEntity(e.id()).orElse(e);
            }
            if (!display.equals(e.canonicalName())) {
                addAlias(kbId, e.id(), display);
            }
            return graphRepo.findEntity(e.id()).orElse(e);
        }
        return create(kbId, display, norm, type);
    }

    /** 有更具体的推断时，把泛泛的 CONCEPT/UNKNOWN 类型提升上去。 */
    public void refreshType(String kbId, String entityId, String inferred) {
        if (inferred == null || inferred.isBlank() || "UNKNOWN".equalsIgnoreCase(inferred)) {
            return;
        }
        EntityRecord e = graphRepo.findEntity(entityId).orElse(null);
        if (e == null) {
            return;
        }
        String current = e.type() == null ? "UNKNOWN" : e.type();
        if (("UNKNOWN".equalsIgnoreCase(current) || "CONCEPT".equalsIgnoreCase(current))
                && !current.equalsIgnoreCase(inferred)) {
            graphRepo.updateEntityType(entityId, inferred, Instant.now());
        }
    }

    private EntityRecord create(String kbId, String display, String norm, String type) {
        Instant now = Instant.now();
        EntityRecord e = new EntityRecord(Ids.newId(), kbId, display, norm, List.of(display), type, null, now, now);
        graphRepo.insertEntity(e);
        graphRepo.addAlias(kbId, e.id(), display, norm);
        return e;
    }

    public void addAlias(String kbId, String entityId, String alias) {
        String norm = normalize(alias);
        if (norm.isEmpty()) {
            return;
        }
        Optional<String> owner = graphRepo.findAliasOwner(kbId, norm);
        if (owner.isPresent() && !owner.get().equals(entityId)) {
            return; // 别名已属于另一个实体；合并需要走审核（K-02）
        }
        graphRepo.addAlias(kbId, entityId, alias.trim(), norm);
        EntityRecord e = graphRepo.findEntity(entityId).orElse(null);
        if (e != null) {
            Set<String> aliases = new LinkedHashSet<>(e.aliases() == null ? List.of() : e.aliases());
            aliases.add(alias.trim());
            graphRepo.updateEntityAliases(entityId, new ArrayList<>(aliases), Instant.now());
        }
    }

    public void addAliasAndKeepCanonical(String kbId, String entityId, String alias) {
        addAlias(kbId, entityId, alias);
    }

    @Transactional
    public String merge(String kbId, String sourceEntityId, String targetEntityId, String operator) {
        if (sourceEntityId.equals(targetEntityId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "不能合并到自身");
        }
        EntityRecord source = graphRepo.findEntity(sourceEntityId).orElseThrow(() -> new KbException(ErrorCode.GRAPH_ENTITY_NOT_FOUND));
        EntityRecord target = graphRepo.findEntity(targetEntityId).orElseThrow(() -> new KbException(ErrorCode.GRAPH_ENTITY_NOT_FOUND));
        if (!source.kbId().equals(kbId) || !target.kbId().equals(kbId)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "实体不属于该知识空间");
        }
        if (target.mergedIntoId() != null) {
            target = followMerge(target.id()).orElse(target);
        }
        List<String> sourceAliases = new ArrayList<>(source.aliases() == null ? List.of() : source.aliases());
        String mergeId = graphRepo.insertMerge(kbId, source.id(), target.id(), operator, "MERGED");
        graphRepo.updateMergeSourceAliases(mergeId, sourceAliases);
        Instant now = Instant.now();
        graphRepo.setMergedInto(source.id(), target.id(), now);
        graphRepo.reassignAliases(source.id(), target.id());
        Set<String> mergedAliases = new LinkedHashSet<>(target.aliases() == null ? List.of() : target.aliases());
        mergedAliases.addAll(sourceAliases);
        graphRepo.updateEntityAliases(target.id(), new ArrayList<>(mergedAliases), now);
        graphRepo.updateRelationEndpoints(source.id(), target.id());
        return mergeId;
    }

    @Transactional
    public Map<String, Object> rollbackMerge(String mergeId, String operator) {
        Map<String, Object> merge = graphRepo.findMerge(mergeId).orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "合并记录不存在"));
        if ("ROLLED_BACK".equals(merge.get("status"))) {
            throw new KbException(ErrorCode.BUILD_STATE_INVALID, "合并记录已回滚");
        }
        String sourceId = String.valueOf(merge.get("source_entity_id"));
        String targetId = String.valueOf(merge.get("target_entity_id"));
        Instant now = Instant.now();
        graphRepo.clearMergedInto(sourceId, now);
        graphRepo.rollbackMerge(mergeId, now);
        List<String> sourceAliases = Json.toStringList(Json.toJson(merge.get("source_aliases") == null ? List.of() : merge.get("source_aliases")));
        EntityRecord source = graphRepo.findEntity(sourceId).orElse(null);
        if (source != null) {
            for (String alias : sourceAliases) {
                graphRepo.addAlias(source.kbId(), sourceId, alias, normalize(alias));
            }
            graphRepo.updateEntityAliases(sourceId, sourceAliases, now);
        }
        return Map.of("mergeId", mergeId, "sourceEntityId", sourceId, "targetEntityId", targetId, "status", "ROLLED_BACK");
    }

    public List<EntityRecord> listEntities(String kbId) {
        return graphRepo.listEntitiesByKb(kbId);
    }

    /** 为高度相似的实体推荐合并（包含关系 / 编辑距离 <= 1），并入审核队列。 */
    public List<String> suggestMerges(String kbId) {
        List<EntityRecord> entities = graphRepo.listEntitiesByKb(kbId);
        Map<String, List<EntityRecord>> byType = new LinkedHashMap<>();
        for (EntityRecord e : entities) {
            byType.computeIfAbsent(e.type() == null ? "UNKNOWN" : e.type(), k -> new ArrayList<>()).add(e);
        }
        List<String> created = new ArrayList<>();
        Set<String> queuedPairs = new LinkedHashSet<>();
        for (List<EntityRecord> group : byType.values()) {
            Map<String, EntityRecord> byNorm = new LinkedHashMap<>();
            Map<Integer, List<EntityRecord>> byLength = new LinkedHashMap<>();
            for (EntityRecord e : group) {
                if (e.normalizedName() == null || e.normalizedName().isEmpty()) {
                    continue;
                }
                byNorm.putIfAbsent(e.normalizedName(), e);
                byLength.computeIfAbsent(e.normalizedName().length(), k -> new ArrayList<>()).add(e);
            }
            for (EntityRecord e : group) {
                String norm = e.normalizedName();
                if (norm == null || norm.length() < 2) {
                    continue;
                }
                // 包含关系：其他实体名是本归一化名子串的
                if (norm.length() <= 64) {
                    for (int i = 0; i < norm.length(); i++) {
                        for (int j = i + 2; j <= norm.length(); j++) {
                            if (i == 0 && j == norm.length()) {
                                continue;
                            }
                            EntityRecord other = byNorm.get(norm.substring(i, j));
                            if (other != null && !other.id().equals(e.id())) {
                                maybeQueue(kbId, e, other, queuedPairs, created);
                            }
                        }
                    }
                }
                // 编辑距离 <= 1 只和长度相同或相邻的名字比较
                for (int len = Math.max(1, norm.length() - 1); len <= norm.length() + 1; len++) {
                    for (EntityRecord other : byLength.getOrDefault(len, List.of())) {
                        if (other.id().equals(e.id())) {
                            continue;
                        }
                        if (levenshtein(norm, other.normalizedName()) <= 1) {
                            maybeQueue(kbId, e, other, queuedPairs, created);
                        }
                    }
                }
            }
        }
        return created;
    }

    private void maybeQueue(String kbId, EntityRecord a, EntityRecord b, Set<String> queuedPairs, List<String> created) {
        String first = a.id().compareTo(b.id()) <= 0 ? a.id() : b.id();
        String second = first.equals(a.id()) ? b.id() : a.id();
        EntityRecord src = first.equals(a.id()) ? a : b;
        EntityRecord dst = first.equals(a.id()) ? b : a;
        String pairKey = first + "|" + second;
        if (!queuedPairs.add(pairKey)) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sourceEntityId", src.id());
        payload.put("targetEntityId", dst.id());
        payload.put("sourceName", src.canonicalName());
        payload.put("targetName", dst.canonicalName());
        payload.put("reason", "similar_name");
        if (ops.hasPendingReviewContaining("ENTITY_MERGE", Map.of("sourceEntityId", src.id(), "targetEntityId", dst.id()))) {
            return;
        }
        created.add(ops.insertReview("ENTITY_MERGE", "ENTITY", src.id(), payload));
    }

    private static int levenshtein(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            dp[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            dp[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                dp[i][j] = Math.min(Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost);
            }
        }
        return dp[a.length()][b.length()];
    }

    /** 轻量类型启发式，让图谱图例/类型筛选开箱就有有意义的分类。 */
    public static String inferType(String name) {
        if (name == null || name.isBlank()) {
            return "UNKNOWN";
        }
        String n = name.toLowerCase(Locale.ROOT);
        if (containsAny(n, "数据库", "mysql", "postgres", "redis", "mongodb", "elasticsearch", "kafka", "rabbitmq", "db")) {
            return "DATABASE";
        }
        if (containsAny(n, "服务", "系统", "网关", "平台", "service", "server", "gateway")) {
            return "SERVICE";
        }
        if (containsAny(n, "接口", "api", "协议", "endpoint")) {
            return "API";
        }
        if (containsAny(n, "框架", "工具", "组件", "maven", "docker", "git", "linux", "spring", "java", "python", "react", "vue")) {
            return "TECHNOLOGY";
        }
        if (containsAny(n, "模块", "控制器", "类库", "基类", "子类", "包", "目录", "module", "controller")) {
            return "MODULE";
        }
        if (containsAny(n, "公司", "团队", "部门", "组织", "集团", "中心")) {
            return "ORG";
        }
        if (containsAny(n, "经理", "工程师", "负责人", "管理员", "角色", "用户")) {
            return "ROLE";
        }
        if (containsAny(n, "文档", "制度", "手册", "规范", "流程", "报告", "方案", "面经", "指南")) {
            return "DOCUMENT";
        }
        if (containsAny(n, "算法", "协议", "模式", "原则", "机制", "索引", "缓存", "事务", "线程", "概念", "原理", "面试", "问题")) {
            return "CONCEPT";
        }
        // 没有更具体后缀的中文名词短语归为通用概念；ASCII 编码保持 UNKNOWN。
        return name.codePoints().anyMatch(cp -> cp >= 0x4e00 && cp <= 0x9fff) ? "CONCEPT" : "UNKNOWN";
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeType(String typeHint) {
        if (typeHint == null || typeHint.isBlank()) {
            return "UNKNOWN";
        }
        String t = typeHint.trim().toUpperCase(Locale.ROOT);
        return t.length() > 32 ? t.substring(0, 32) : t;
    }
}
