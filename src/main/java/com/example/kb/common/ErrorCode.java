package com.example.kb.common;

import org.springframework.http.HttpStatus;

/**
 * 错误码基线（规范 11.2）。每个错误码都有固定的 HTTP 状态码和默认的用户可见提示。
 */
public enum ErrorCode {
    INGEST_EMPTY_FILE(HttpStatus.BAD_REQUEST, "文件为空"),
    INGEST_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "文件超过大小或页数限制"),
    INGEST_UNSUPPORTED_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "不支持的文件类型"),
    INGEST_TYPE_MISMATCH(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "文件真实内容与声明格式不符"),
    INGEST_PATH_TRAVERSAL(HttpStatus.BAD_REQUEST, "文件名或路径不合法"),
    INGEST_PARSE_FAILED(HttpStatus.UNPROCESSABLE_ENTITY, "文档解析失败，已转人工复核"),
    INGEST_PARSE_GATE_FAILED(HttpStatus.UNPROCESSABLE_ENTITY, "文档未通过解析校验关卡"),
    CHUNK_VALIDATION_FAILED(HttpStatus.UNPROCESSABLE_ENTITY, "切分结果未通过校验，已转人工复核"),
    BUILD_STATE_INVALID(HttpStatus.CONFLICT, "当前状态不允许该操作"),
    BUILD_LOCKED(HttpStatus.CONFLICT, "该知识空间已有构建进行中"),
    BUILD_STAGE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "构建阶段失败，可从断点重试"),
    INDEX_MODEL_MISMATCH(HttpStatus.CONFLICT, "索引 Embedding 版本与当前配置不匹配"),
    INDEX_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "索引服务暂不可用"),
    GRAPH_HOPS_EXCEEDED(HttpStatus.BAD_REQUEST, "跳数超过上限"),
    GRAPH_ENTITY_NOT_FOUND(HttpStatus.NOT_FOUND, "实体不存在"),
    RETRIEVAL_FILTER_INVALID(HttpStatus.BAD_REQUEST, "过滤条件不合法"),
    GENERATION_FORMAT_INVALID(HttpStatus.BAD_GATEWAY, "生成结果格式不合规"),
    EVAL_GATE_FAILED(HttpStatus.UNPROCESSABLE_ENTITY, "评测指标未达阈值，快照不可发布"),
    EVAL_REPORT_INVALID(HttpStatus.UNPROCESSABLE_ENTITY, "评测报告缺少分子或分母"),
    AUTH_UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "未识别请求身份"),
    AUTH_FORBIDDEN(HttpStatus.FORBIDDEN, "无权访问该资源"),
    STORAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "存储服务暂不可用"),
    MODEL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "模型服务暂不可用"),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "资源不存在"),
    RESOURCE_CONFLICT(HttpStatus.CONFLICT, "资源已存在"),
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "请求参数不合法"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误");

    private final HttpStatus status;
    private final String defaultMessage;

    ErrorCode(HttpStatus status, String defaultMessage) {
        this.status = status;
        this.defaultMessage = defaultMessage;
    }

    public HttpStatus status() {
        return status;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
