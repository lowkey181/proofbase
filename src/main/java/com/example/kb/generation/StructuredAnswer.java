package com.example.kb.generation;

import java.util.List;

/** A-03 结构化答案契约。 */
public record StructuredAnswer(String answer, List<Integer> citations, boolean insufficientEvidence) {
}
