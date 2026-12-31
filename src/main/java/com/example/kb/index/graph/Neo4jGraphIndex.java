package com.example.kb.index.graph;

import com.example.kb.common.Masking;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.EntityRecord;
import com.example.kb.domain.RelationRecord;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Neo4j 图谱镜像（I-03）：实体和关系都做镜像，每条关系的 sourceChunkId 都会带上。
 * PostgreSQL 仍然是事务上的事实来源（带来源约束），Neo4j 负责图查询。
 * Neo4j 不可达时所有调用都优雅降级（健康标记；异常只用于触发 outbox 重试）。
 */
@Component
public class Neo4jGraphIndex {

    private static final Logger log = LoggerFactory.getLogger(Neo4jGraphIndex.class);

    private final KbProperties props;
    private volatile Driver driver;

    public Neo4jGraphIndex(KbProperties props) {
        this.props = props;
    }

    private Driver driver() {
        Driver d = driver;
        if (d == null) {
            synchronized (this) {
                if (driver == null) {
                    KbProperties.Store s = props.getStore();
                    driver = GraphDatabase.driver(s.getNeo4jUri(), AuthTokens.basic(s.getNeo4jUsername(), s.getNeo4jPassword()));
                }
                d = driver;
            }
        }
        return d;
    }

    @PreDestroy
    public void close() {
        if (driver != null) {
            try {
                driver.close();
            } catch (Exception ignored) {
                // 忽略关闭异常
            }
        }
    }

    public boolean healthy() {
        try (Session session = driver().session()) {
            session.run("RETURN 1").consume();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void syncEntity(String kbId, EntityRecord e) {
        try (Session session = driver().session()) {
            session.run("MERGE (n:Entity {kbId: $kbId, id: $id}) SET n.canonicalName = $name, n.type = $type, n.aliases = $aliases",
                    Map.of("kbId", kbId, "id", e.id(), "name", e.canonicalName(), "type", e.type(),
                            "aliases", e.aliases() == null ? List.of() : e.aliases())).consume();
        } catch (Exception ex) {
            throw new IllegalStateException("neo4j syncEntity failed: " + Masking.mask(ex.getMessage()), ex);
        }
    }

    public void syncRelation(String kbId, RelationRecord r) {
        Map<String, Object> params = new HashMap<>();
        params.put("kbId", kbId);
        params.put("id", r.id());
        params.put("source", r.sourceId());
        params.put("target", r.targetId());
        params.put("type", r.type());
        params.put("confidence", r.confidence());
        params.put("sourceChunkId", r.sourceChunkId());
        params.put("reviewStatus", r.reviewStatus());
        try (Session session = driver().session()) {
            session.run("MERGE (s:Entity {kbId: $kbId, id: $source}) MERGE (t:Entity {kbId: $kbId, id: $target}) "
                    + "MERGE (s)-[r:RELATION {id: $id}]->(t) SET r.kbId = $kbId, r.type = $type, r.confidence = $confidence, "
                    + "r.sourceChunkId = $sourceChunkId, r.reviewStatus = $reviewStatus", params).consume();
        } catch (Exception ex) {
            throw new IllegalStateException("neo4j syncRelation failed: " + Masking.mask(ex.getMessage()), ex);
        }
    }

    public void deleteByKb(String kbId) {
        try (Session session = driver().session()) {
            session.run("MATCH (n:Entity {kbId: $kbId}) DETACH DELETE n", Map.of("kbId", kbId)).consume();
        } catch (Exception ex) {
            throw new IllegalStateException("neo4j deleteByKb failed: " + Masking.mask(ex.getMessage()), ex);
        }
    }

    public void deleteByChunkIds(String kbId, List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return;
        }
        try (Session session = driver().session()) {
            session.run("MATCH ()-[r:RELATION {kbId: $kbId}]->() WHERE r.sourceChunkId IN $chunkIds DELETE r",
                    Map.of("kbId", kbId, "chunkIds", chunkIds)).consume();
        } catch (Exception ex) {
            throw new IllegalStateException("neo4j deleteByChunkIds failed: " + Masking.mask(ex.getMessage()), ex);
        }
    }

    public List<Map<String, Object>> neighbors(String kbId, String entityId) {
        try (Session session = driver().session()) {
            List<Record> records = session.run("MATCH (n:Entity {kbId: $kbId, id: $id})-[r:RELATION {kbId: $kbId}]-(m:Entity) "
                            + "RETURN r.id AS relationId, r.type AS type, r.confidence AS confidence, r.sourceChunkId AS sourceChunkId, "
                            + "startNode(r).id AS sourceId, endNode(r).id AS targetId, m.id AS neighborId, m.canonicalName AS neighborName, m.type AS neighborType",
                    Map.of("kbId", kbId, "id", entityId)).list();
            List<Map<String, Object>> out = new ArrayList<>();
            for (Record rec : records) {
                Map<String, Object> m = new HashMap<>();
                m.put("relationId", rec.get("relationId").asString());
                m.put("type", rec.get("type").asString());
                m.put("confidence", rec.get("confidence").asDouble());
                m.put("sourceChunkId", rec.get("sourceChunkId").asString());
                m.put("sourceId", rec.get("sourceId").asString());
                m.put("targetId", rec.get("targetId").asString());
                m.put("neighborId", rec.get("neighborId").asString());
                m.put("neighborName", rec.get("neighborName").asString());
                m.put("neighborType", rec.get("neighborType").asString());
                out.add(m);
            }
            return out;
        } catch (Exception ex) {
            log.debug("neo4j neighbors unavailable: {}", Masking.mask(ex.getMessage()));
            return List.of();
        }
    }
}
