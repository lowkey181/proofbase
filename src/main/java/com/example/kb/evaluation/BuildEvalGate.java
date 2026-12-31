package com.example.kb.evaluation;

import java.util.Map;

/** B-05 评测门禁，由 EVAL 构建阶段调用，实现类是 EvalService。 */
public interface BuildEvalGate {

    record Result(boolean passed, String reason, Map<String, Object> metrics) {
    }

    Result evaluateForGate(String kbId, String snapshotId, String evalSetVersion, String gitCommit);
}
