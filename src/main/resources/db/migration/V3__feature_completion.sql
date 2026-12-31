-- 功能补全迁移（2026-12-23）：灰度分组指标、会话标题和图谱质量标注。

ALTER TABLE query_log ADD COLUMN IF NOT EXISTS deployment_id VARCHAR(64);
ALTER TABLE query_log ADD COLUMN IF NOT EXISTS snapshot_id VARCHAR(64);
ALTER TABLE query_log ADD COLUMN IF NOT EXISTS gray_hit BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE query_log ADD COLUMN IF NOT EXISTS dual_run BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE query_log ADD COLUMN IF NOT EXISTS routing_json JSONB;
CREATE INDEX IF NOT EXISTS idx_query_log_deployment ON query_log (deployment_id, created_at DESC);

ALTER TABLE conversation ADD COLUMN IF NOT EXISTS title VARCHAR(255);

CREATE TABLE IF NOT EXISTS graph_quality_annotation (
    id                VARCHAR(64) PRIMARY KEY,
    kb_id             VARCHAR(64)  NOT NULL,
    target_type       VARCHAR(16)  NOT NULL,
    target_id         VARCHAR(64)  NOT NULL,
    verdict           VARCHAR(16)  NOT NULL,
    direction_correct BOOLEAN,
    operator          VARCHAR(128),
    note              TEXT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (kb_id, target_type, target_id)
);
CREATE INDEX IF NOT EXISTS idx_graph_quality_kb ON graph_quality_annotation (kb_id, target_type);
