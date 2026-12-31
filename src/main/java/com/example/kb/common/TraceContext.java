package com.example.kb.common;

import java.util.UUID;

/**
 * 请求级上下文：traceId 和解析出的操作人。由入口过滤器写入，finally 中清理。
 */
public final class TraceContext {

    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();
    private static final ThreadLocal<Actor> ACTOR = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void setTraceId(String traceId) {
        TRACE_ID.set(traceId);
    }

    public static String traceId() {
        String id = TRACE_ID.get();
        return id == null ? "no-trace" : id;
    }

    public static void setActor(Actor actor) {
        ACTOR.set(actor);
    }

    public static Actor actor() {
        Actor actor = ACTOR.get();
        return actor == null ? new Actor(null, java.util.Set.of()) : actor;
    }

    public static Actor requireActor() {
        Actor actor = actor();
        if (!actor.authenticated()) {
            throw new KbException(ErrorCode.AUTH_UNAUTHENTICATED);
        }
        return actor;
    }

    public static void clear() {
        TRACE_ID.remove();
        ACTOR.remove();
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
