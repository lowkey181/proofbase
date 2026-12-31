package com.example.kb.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** E-08：统一响应信封和分页约定。 */
class ApiContractTest {

    @AfterEach
    void clearTrace() {
        TraceContext.clear();
    }

    @Test
    void successEnvelopeHasOkCodeAndTraceId() {
        TraceContext.setTraceId("trace-123");
        ApiResponse<PageResult<String>> response = ApiResponse.ok(PageResult.of(List.of("a"), PageQuery.of(0, 20), 1));
        assertThat(response.code()).isEqualTo("OK");
        assertThat(response.traceId()).isEqualTo("trace-123");
        assertThat(response.data().items()).containsExactly("a");
        assertThat(response.data().page()).isZero();
        assertThat(response.data().size()).isEqualTo(20);
        assertThat(response.data().total()).isEqualTo(1);
    }

    @Test
    void failureEnvelopeCarriesErrorCodeAndMessage() {
        ApiResponse<Void> response = ApiResponse.fail(ErrorCode.AUTH_FORBIDDEN, null);
        assertThat(response.code()).isEqualTo("AUTH_FORBIDDEN");
        assertThat(response.message()).isEqualTo(ErrorCode.AUTH_FORBIDDEN.defaultMessage());
        assertThat(response.data()).isNull();
    }

    @Test
    void pageQueryDefaultsAndCapsSize() {
        PageQuery defaults = PageQuery.of(null, null);
        assertThat(defaults.page()).isZero();
        assertThat(defaults.size()).isEqualTo(PageQuery.DEFAULT_SIZE);
        assertThat(PageQuery.of(2, 500).size()).isEqualTo(PageQuery.MAX_SIZE);
        assertThat(PageQuery.of(2, 10).offset()).isEqualTo(20);
        assertThat(PageResult.empty(PageQuery.of(1, 10)).total()).isZero();
    }

    @Test
    void pageQueryRejectsInvalidValues() {
        assertThatThrownBy(() -> PageQuery.of(-1, 10))
                .isInstanceOf(KbException.class)
                .extracting(e -> ((KbException) e).code())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> PageQuery.of(0, 0))
                .isInstanceOf(KbException.class)
                .extracting(e -> ((KbException) e).code())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }
}
