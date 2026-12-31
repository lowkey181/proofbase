package com.example.kb.retrieval;

import com.example.kb.common.Masking;
import com.example.kb.config.KbProperties;
import com.example.kb.observability.MetricsService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * R-09 / R-13 查询级和分块级缓存。缓存 key 始终包含 kbId、活跃发布版本和过滤条件摘要。
 * Redis 可达时用 Redis；否则由有容量上限、带 TTL 的进程内 LRU 接管（localMaxEntries）。
 * 发布或回滚会切换 key 里的发布版本，并显式删除受影响的 key。
 */
@Component
public class QueryCache {

    private static final Logger log = LoggerFactory.getLogger(QueryCache.class);

    private final KbProperties props;
    private final StringRedisTemplate redis;
    private final MetricsService metrics;
    private final Map<String, LocalEntry> local;

    private record LocalEntry(String value, long expireAtMillis) {
    }

    public QueryCache(KbProperties props, StringRedisTemplate redis, MetricsService metrics) {
        this.props = props;
        this.redis = redis;
        this.metrics = metrics;
        int max = Math.max(16, props.getCache().getLocalMaxEntries());
        this.local = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, LocalEntry> eldest) {
                return size() > max;
            }
        });
    }

    public Optional<String> get(String key) {
        try {
            String v = redis.opsForValue().get(key);
            if (v != null) {
                metrics.increment(MetricsService.CACHE_HITS, "tier", "redis");
                return Optional.of(v);
            }
            metrics.increment(MetricsService.CACHE_MISSES, "tier", "redis");
            return Optional.empty();
        } catch (Exception e) {
            metrics.increment(MetricsService.CACHE_FALLBACK, "reason", "redis_unavailable");
            LocalEntry entry = local.get(key);
            if (entry == null || entry.expireAtMillis < System.currentTimeMillis()) {
                local.remove(key);
                metrics.increment(MetricsService.CACHE_MISSES, "tier", "local");
                return Optional.empty();
            }
            metrics.increment(MetricsService.CACHE_HITS, "tier", "local");
            return Optional.of(entry.value());
        }
    }

    public void put(String key, String value, Duration ttl) {
        long millis = ttl == null ? 300_000L : ttl.toMillis();
        // L1 始终保留一份兜底副本，之后 Redis 挂掉时最近写入的条目还能用。
        local.put(key, new LocalEntry(value, System.currentTimeMillis() + millis));
        try {
            redis.opsForValue().set(key, value, ttl == null ? Duration.ofMinutes(5) : ttl);
        } catch (Exception e) {
            metrics.increment(MetricsService.CACHE_FALLBACK, "reason", "redis_unavailable");
        }
    }

    public void deleteByPrefix(String prefix) {
        try {
            // 用 SCAN 而不是 KEYS，避免 key 很多时失效操作阻塞 Redis。
            org.springframework.data.redis.core.ScanOptions options = org.springframework.data.redis.core.ScanOptions.scanOptions()
                    .match(prefix + "*").count(500).build();
            List<String> keys = new ArrayList<>();
            try (org.springframework.data.redis.core.Cursor<String> cursor = redis.scan(options)) {
                while (cursor.hasNext()) {
                    keys.add(cursor.next());
                    if (keys.size() >= 1000) {
                        redis.delete(keys);
                        keys.clear();
                    }
                }
            }
            if (!keys.isEmpty()) {
                redis.delete(keys);
            }
        } catch (Exception e) {
            log.debug("redis cache invalidation skipped: {}", Masking.mask(e.getMessage()));
        }
        synchronized (local) {
            List<String> toRemove = new ArrayList<>();
            for (String k : local.keySet()) {
                if (k.startsWith(prefix)) {
                    toRemove.add(k);
                }
            }
            toRemove.forEach(local::remove);
        }
    }

    public void invalidateKb(String kbId) {
        deleteByPrefix("q:" + kbId + ":");
        deleteByPrefix("c:" + kbId + ":");
    }

    public void clearLocal() {
        local.clear();
    }

    public int localSize() {
        return local.size();
    }

    public static String queryKey(String kbId, String deploymentVersion, String filterDigest, String actorDigest,
                                  String query, int topK) {
        return "q:" + kbId + ":" + deploymentVersion + ":" + filterDigest + ":" + actorDigest + ":" + topK + ":"
                + com.example.kb.common.Hashing.sha256Hex(query);
    }

    public static String chunkKey(String kbId, String chunkId) {
        return "c:" + kbId + ":" + chunkId;
    }
}
