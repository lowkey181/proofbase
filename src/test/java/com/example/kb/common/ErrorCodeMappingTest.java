package com.example.kb.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** E-05：每个错误码都有固定的 HTTP 状态码和默认的用户可见提示。 */
class ErrorCodeMappingTest {

    @Test
    void baselineErrorCodesMapToSpecStatuses() {
        Map<ErrorCode, HttpStatus> expected = new LinkedHashMap<>();
        expected.put(ErrorCode.INGEST_EMPTY_FILE, HttpStatus.BAD_REQUEST);
        expected.put(ErrorCode.INGEST_TOO_LARGE, HttpStatus.PAYLOAD_TOO_LARGE);
        expected.put(ErrorCode.INGEST_UNSUPPORTED_TYPE, HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        expected.put(ErrorCode.INGEST_TYPE_MISMATCH, HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        expected.put(ErrorCode.CHUNK_VALIDATION_FAILED, HttpStatus.UNPROCESSABLE_ENTITY);
        expected.put(ErrorCode.BUILD_STATE_INVALID, HttpStatus.CONFLICT);
        expected.put(ErrorCode.BUILD_LOCKED, HttpStatus.CONFLICT);
        expected.put(ErrorCode.BUILD_STAGE_FAILED, HttpStatus.INTERNAL_SERVER_ERROR);
        expected.put(ErrorCode.INDEX_MODEL_MISMATCH, HttpStatus.CONFLICT);
        expected.put(ErrorCode.GRAPH_HOPS_EXCEEDED, HttpStatus.BAD_REQUEST);
        expected.put(ErrorCode.RETRIEVAL_FILTER_INVALID, HttpStatus.BAD_REQUEST);
        expected.put(ErrorCode.GENERATION_FORMAT_INVALID, HttpStatus.BAD_GATEWAY);
        expected.put(ErrorCode.EVAL_GATE_FAILED, HttpStatus.UNPROCESSABLE_ENTITY);
        expected.put(ErrorCode.AUTH_UNAUTHENTICATED, HttpStatus.UNAUTHORIZED);
        expected.put(ErrorCode.AUTH_FORBIDDEN, HttpStatus.FORBIDDEN);
        expected.put(ErrorCode.STORAGE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);

        assertThat(expected).hasSizeGreaterThanOrEqualTo(10);
        for (Map.Entry<ErrorCode, HttpStatus> e : expected.entrySet()) {
            assertThat(e.getKey().status()).as(e.getKey().name()).isEqualTo(e.getValue());
            assertThat(e.getKey().defaultMessage()).as(e.getKey().name()).isNotBlank();
        }
    }

    @Test
    void everyErrorCodeHasStatusAndMessage() {
        for (ErrorCode code : ErrorCode.values()) {
            assertThat(code.status()).as(code.name()).isNotNull();
            assertThat(code.defaultMessage()).as(code.name()).isNotBlank();
        }
    }

    @Test
    void exceptionCarriesErrorCodeAndOptionalMessage() {
        KbException withMessage = new KbException(ErrorCode.BUILD_LOCKED, "已有构建进行中");
        assertThat(withMessage.code()).isEqualTo(ErrorCode.BUILD_LOCKED);
        assertThat(withMessage.getMessage()).isEqualTo("已有构建进行中");

        KbException defaultMessage = new KbException(ErrorCode.EVAL_GATE_FAILED);
        assertThat(defaultMessage.getMessage()).isEqualTo(ErrorCode.EVAL_GATE_FAILED.defaultMessage());
    }
}
