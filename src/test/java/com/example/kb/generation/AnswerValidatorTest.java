package com.example.kb.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** A-03：结构化答案解析和格式校验。 */
class AnswerValidatorTest {

    private final AnswerValidator validator = new AnswerValidator();

    @Test
    void parsesValidStructuredAnswer() {
        StructuredAnswer answer = validator.parse(
                "{\"answer\":\"一线城市每晚不超过600元 [1]\",\"citations\":[1],\"insufficientEvidence\":false}", 3);
        assertThat(answer.answer()).contains("600");
        assertThat(answer.citations()).containsExactly(1);
        assertThat(answer.insufficientEvidence()).isFalse();
    }

    @Test
    void acceptsFencedJsonAndInsufficientFlag() {
        String fenced = "```json\n{\"answer\":\"证据不足，无法根据当前知识库回答该问题。\",\"citations\":[],\"insufficientEvidence\":true}\n```";
        StructuredAnswer answer = validator.parse(fenced, 0);
        assertThat(answer.insufficientEvidence()).isTrue();
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    void rejectsMissingFieldsAndOutOfRangeCitations() {
        assertThatThrownBy(() -> validator.parse("not json at all", 1))
                .isInstanceOf(AnswerValidator.FormatInvalidException.class);
        assertThatThrownBy(() -> validator.parse("{\"citations\":[1],\"insufficientEvidence\":false}", 1))
                .isInstanceOf(AnswerValidator.FormatInvalidException.class);
        assertThatThrownBy(() -> validator.parse("{\"answer\":\"x\",\"citations\":\"1\",\"insufficientEvidence\":false}", 1))
                .isInstanceOf(AnswerValidator.FormatInvalidException.class);
        assertThatThrownBy(() -> validator.parse("{\"answer\":\"x\",\"citations\":[2],\"insufficientEvidence\":false}", 1))
                .isInstanceOf(AnswerValidator.FormatInvalidException.class);
        assertThatThrownBy(() -> validator.parse("  ", 1))
                .isInstanceOf(AnswerValidator.FormatInvalidException.class);
    }
}
