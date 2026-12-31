package com.example.kb.build;

import com.example.kb.common.Masking;
import com.example.kb.config.KbProperties;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 每个知识库一把 PostgreSQL advisory lock（11.7）：每把已持有的锁独占一个连接，
 * 进程挂掉后锁会自动释放。不依赖 Redis。归属按 taskId 记录，
 * 过期的 worker 无法释放新任务的锁；同时限制了并发持有的连接数，
 * 避免多知识库同时构建时耗尽 Hikari 连接池。
 */
@Component
public class PgBuildLockManager implements BuildLockManager {

    private static final Logger log = LoggerFactory.getLogger(PgBuildLockManager.class);

    private final DataSource dataSource;
    private final KbProperties props;
    private final Map<String, HeldLock> held = new ConcurrentHashMap<>();

    private record HeldLock(Connection connection, String taskId) {
    }

    public PgBuildLockManager(DataSource dataSource, KbProperties props) {
        this.dataSource = dataSource;
        this.props = props;
    }

    private String lockKey(String kbId) {
        return "kb-build:" + kbId;
    }

    @Override
    public synchronized boolean tryAcquire(String kbId, String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId required");
        }
        if (held.containsKey(kbId)) {
            return false;
        }
        int maxConnections = props.getBuild().getMaxLockConnections();
        if (maxConnections > 0 && held.size() >= maxConnections) {
            log.warn("build lock connection limit reached ({})", maxConnections);
            return false;
        }
        Connection conn = null;
        try {
            conn = dataSource.getConnection();
            try (PreparedStatement ps = conn.prepareStatement("SELECT pg_try_advisory_lock(CAST(hashtext(?) AS bigint))")) {
                ps.setString(1, lockKey(kbId));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getBoolean(1)) {
                        held.put(kbId, new HeldLock(conn, taskId));
                        return true;
                    }
                }
            }
            conn.close();
            return false;
        } catch (Exception e) {
            log.warn("advisory lock acquire failed kb={} error={}", kbId, Masking.mask(e.getMessage()));
            if (conn != null) {
                try {
                    conn.close();
                } catch (Exception ignored) {
                    // 忽略
                }
            }
            throw new IllegalStateException("cannot acquire build lock: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized void release(String kbId, String taskId) {
        HeldLock lock = held.get(kbId);
        if (lock == null) {
            return;
        }
        if (taskId != null && !taskId.equals(lock.taskId())) {
            log.warn("ignoring lock release for kb={} by task={} (owner={})", kbId, taskId, lock.taskId());
            return;
        }
        held.remove(kbId);
        Connection conn = lock.connection();
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_advisory_unlock(CAST(hashtext(?) AS bigint))")) {
            ps.setString(1, lockKey(kbId));
            ps.execute();
        } catch (Exception e) {
            log.debug("advisory unlock failed: {}", Masking.mask(e.getMessage()));
        } finally {
            try {
                conn.close();
            } catch (Exception ignored) {
                // 忽略
            }
        }
    }

    @Override
    public boolean isHeld(String kbId) {
        return held.containsKey(kbId);
    }

    @Override
    public boolean isHeldBy(String kbId, String taskId) {
        HeldLock lock = held.get(kbId);
        return lock != null && taskId != null && taskId.equals(lock.taskId());
    }

    @Override
    public String owner(String kbId) {
        HeldLock lock = held.get(kbId);
        return lock == null ? null : lock.taskId();
    }
}
