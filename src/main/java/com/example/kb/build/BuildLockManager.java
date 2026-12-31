package com.example.kb.build;

/** B-04 构建互斥抽象；生产环境用 PostgreSQL advisory lock 实现。 */
public interface BuildLockManager {

    boolean tryAcquire(String kbId, String taskId);

    void release(String kbId, String taskId);

    boolean isHeld(String kbId);

    boolean isHeldBy(String kbId, String taskId);

    String owner(String kbId);
}
