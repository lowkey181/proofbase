package com.example.kb.common;

/**
 * 统一响应信封：{code, message, data, traceId}；成功码为 OK。
 */
public record ApiResponse<T>(String code, String message, T data, String traceId) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>("OK", "success", data, TraceContext.traceId());
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>("OK", "success", null, TraceContext.traceId());
    }

    public static <T> ApiResponse<T> fail(ErrorCode code, String message) {
        return new ApiResponse<>(code.name(), message == null ? code.defaultMessage() : message, null, TraceContext.traceId());
    }
}
