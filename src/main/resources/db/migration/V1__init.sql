-- V1：企业知识库问答系统的核心表结构（规范第 3 节）。
-- ID 是不带连字符的 UUID 字符串，保证快照索引名 {kb_id}_{snapshot_id} 是合法的 SQL 标识符。
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS app_user (
    id          VARCHAR(128) PRIMARY KEY,
    name        VARCHAR(255),
    status      VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS user_role (
    user_id VARCHAR(128) NOT NULL,
    role_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE IF NOT EXISTS kb (
    id               VARCHAR(64) PRIMARY KEY,
    name             VARCHAR(255) NOT NULL,
    owner_id         VARCHAR(128) NOT NULL,
    acl              JSONB       NOT NULL DEFAULT '[]'::jsonb,
    default_strategy VARCHAR(64),
    chunk_config     JSONB,
    deleted_at       TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_kb_owner_name ON kb (owner_id, name) WHERE deleted_at IS NULL;

-- ACL 单一事实来源
CREATE TABLE IF NOT EXISTS acl_entry (
    id             VARCHAR(64) PRIMARY KEY,
    resource_type  VARCHAR(32)  NOT NULL,
    resource_id    VARCHAR(64)  NOT NULL,
    principal_type VARCHAR(32)  NOT NULL,
    principal_id   VARCHAR(128) NOT NULL,
    permission     VARCHAR(16)  NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_acl_entry ON acl_entry (resource_type, resource_id, principal_type, principal_id);
CREATE INDEX IF NOT EXISTS idx_acl_resource ON acl_entry (resource_type, resource_id);

CREATE TABLE IF NOT EXISTS document (
    id                  VARCHAR(64) PRIMARY KEY,
    kb_id               VARCHAR(64)  NOT NULL,
    title               VARCHAR(512) NOT NULL,
    source_uri          TEXT,
    source_name         VARCHAR(512),
    file_type           VARCHAR(32),
    tags                JSONB        NOT NULL DEFAULT '[]'::jsonb,
    acl                 JSONB        NOT NULL DEFAULT '[]'::jsonb,
    active_revision_id  VARCHAR(64),
    deleted_at          TIMESTAMPTZ,
    created_by          VARCHAR(128),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    indexed_at          TIMESTAMPTZ,
    index_revision_id   VARCHAR(64),
    index_snapshot_id   VARCHAR(64),
    metadata            JSONB        NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX IF NOT EXISTS idx_document_kb ON document (kb_id) WHERE deleted_at IS NULL;

CREATE TABLE IF NOT EXISTS document_revision (
    id             VARCHAR(64) PRIMARY KEY,
    document_id    VARCHAR(64) NOT NULL REFERENCES document (id),
    version        INT         NOT NULL,
    status         VARCHAR(32) NOT NULL,
    created_by     VARCHAR(128),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    parse_status   VARCHAR(32),
    parse_error    TEXT,
    page_count     INT,
    parse_result   JSONB,
    parse_meta     JSONB
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_doc_revision_version ON document_revision (document_id, version);

CREATE TABLE IF NOT EXISTS chunk (
    id                VARCHAR(64) PRIMARY KEY,
    revision_id       VARCHAR(64)  NOT NULL REFERENCES document_revision (id) ON DELETE CASCADE,
    document_id       VARCHAR(64)  NOT NULL,
    kb_id             VARCHAR(64)  NOT NULL,
    ordinal           INT          NOT NULL,
    content           TEXT         NOT NULL,
    token_count       INT          NOT NULL DEFAULT 0,
    embedding         vector,
    embedding_model   VARCHAR(128),
    embedding_version VARCHAR(128),
    strategy_name     VARCHAR(64),
    strategy_version  VARCHAR(128),
    section_path      TEXT,
    page_no           INT,
    parent_chunk_id   VARCHAR(64),
    acl               JSONB        NOT NULL DEFAULT '[]'::jsonb,
    source_uri        TEXT,
    doc_version       INT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_chunk_revision ON chunk (revision_id, ordinal);
CREATE INDEX IF NOT EXISTS idx_chunk_document ON chunk (document_id);

-- D-10 结构化表
CREATE TABLE IF NOT EXISTS data_table (
    id           VARCHAR(64) PRIMARY KEY,
    document_id  VARCHAR(64) NOT NULL,
    revision_id  VARCHAR(64) NOT NULL,
    sheet_name   VARCHAR(255),
    columns_json JSONB       NOT NULL DEFAULT '[]'::jsonb,
    row_count    INT         NOT NULL DEFAULT 0,
    unit         VARCHAR(128),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_data_table_rev ON data_table (revision_id);

CREATE TABLE IF NOT EXISTS data_row (
    id          VARCHAR(64) PRIMARY KEY,
    table_id    VARCHAR(64) NOT NULL REFERENCES data_table (id) ON DELETE CASCADE,
    row_no      INT         NOT NULL,
    values_json JSONB       NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX IF NOT EXISTS idx_data_row_table ON data_row (table_id, row_no);

CREATE TABLE IF NOT EXISTS build_task (
    id            VARCHAR(64) PRIMARY KEY,
    kb_id         VARCHAR(64) NOT NULL,
    snapshot_id   VARCHAR(64),
    mode          VARCHAR(16) NOT NULL DEFAULT 'INCREMENTAL',
    status        VARCHAR(32) NOT NULL,
    stage         VARCHAR(32),
    checkpoint    JSONB       NOT NULL DEFAULT '{}'::jsonb,
    error_code    VARCHAR(64),
    error_message TEXT,
    created_by    VARCHAR(128),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_build_task_kb ON build_task (kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS snapshot (
    id          VARCHAR(64) PRIMARY KEY,
    kb_id       VARCHAR(64) NOT NULL,
    build_task_id VARCHAR(64),
    status      VARCHAR(32) NOT NULL,
    chunk_count INT         NOT NULL DEFAULT 0,
    doc_count   INT         NOT NULL DEFAULT 0,
    metrics_json JSONB      NOT NULL DEFAULT '{}'::jsonb,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_snapshot_kb ON snapshot (kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS artifact (
    id          VARCHAR(64) PRIMARY KEY,
    snapshot_id VARCHAR(64),
    type        VARCHAR(64) NOT NULL,
    uri         TEXT,
    checksum    VARCHAR(128),
    status      VARCHAR(32) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_artifact_snapshot ON artifact (snapshot_id);

CREATE TABLE IF NOT EXISTS deployment (
    id             VARCHAR(64) PRIMARY KEY,
    kb_id          VARCHAR(64) NOT NULL,
    snapshot_id    VARCHAR(64) NOT NULL,
    version        INT         NOT NULL,
    status         VARCHAR(32) NOT NULL,
    gray_ratio     INT         NOT NULL DEFAULT 100,
    dual_run       BOOLEAN     NOT NULL DEFAULT FALSE,
    operator       VARCHAR(128),
    gray_metrics   JSONB,
    paused_at      TIMESTAMPTZ,
    activated_at   TIMESTAMPTZ,
    rolled_back_at TIMESTAMPTZ,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_deployment_kb ON deployment (kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS index_alias (
    alias        VARCHAR(255) NOT NULL,
    kind         VARCHAR(16)  NOT NULL,
    target_index VARCHAR(255) NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (alias, kind)
);

CREATE TABLE IF NOT EXISTS entity (
    id              VARCHAR(64) PRIMARY KEY,
    kb_id           VARCHAR(64)  NOT NULL,
    canonical_name  VARCHAR(255) NOT NULL,
    normalized_name VARCHAR(255) NOT NULL,
    aliases         JSONB        NOT NULL DEFAULT '[]'::jsonb,
    type            VARCHAR(64)  NOT NULL DEFAULT 'UNKNOWN',
    merged_into_id  VARCHAR(64),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_entity_name_type ON entity (kb_id, normalized_name, type);

CREATE TABLE IF NOT EXISTS entity_alias (
    id         VARCHAR(64) PRIMARY KEY,
    kb_id      VARCHAR(64)  NOT NULL,
    entity_id  VARCHAR(64)  NOT NULL,
    alias      VARCHAR(255) NOT NULL,
    normalized VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_entity_alias ON entity_alias (kb_id, normalized);

CREATE TABLE IF NOT EXISTS entity_merge (
    id               VARCHAR(64) PRIMARY KEY,
    kb_id            VARCHAR(64) NOT NULL,
    source_entity_id VARCHAR(64) NOT NULL,
    target_entity_id VARCHAR(64) NOT NULL,
    operator         VARCHAR(128),
    status           VARCHAR(32) NOT NULL,
    source_aliases   JSONB       NOT NULL DEFAULT '[]'::jsonb,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    rolled_back_at   TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS relation (
    id               VARCHAR(64) PRIMARY KEY,
    kb_id            VARCHAR(64) NOT NULL,
    source_id        VARCHAR(64) NOT NULL,
    target_id        VARCHAR(64) NOT NULL,
    type             VARCHAR(32) NOT NULL,
    direction        VARCHAR(16) NOT NULL DEFAULT 'FORWARD',
    source_chunk_id  VARCHAR(64) NOT NULL,
    confidence       DOUBLE PRECISION NOT NULL DEFAULT 0.5,
    review_status    VARCHAR(32) NOT NULL DEFAULT 'APPROVED',
    extraction_channel VARCHAR(32),
    snapshot_id      VARCHAR(64),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_relation_kb ON relation (kb_id, review_status);
CREATE INDEX IF NOT EXISTS idx_relation_source ON relation (source_id);
CREATE INDEX IF NOT EXISTS idx_relation_target ON relation (target_id);
CREATE INDEX IF NOT EXISTS idx_relation_chunk ON relation (source_chunk_id);

CREATE TABLE IF NOT EXISTS outbox_event (
    id            VARCHAR(64) PRIMARY KEY,
    aggregate_id  VARCHAR(128),
    event_type    VARCHAR(64) NOT NULL,
    payload       JSONB       NOT NULL DEFAULT '{}'::jsonb,
    status        VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    retry_count   INT         NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error    TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at       TIMESTAMPTZ,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_outbox_status ON outbox_event (status, next_retry_at);

CREATE TABLE IF NOT EXISTS dead_letter (
    id          VARCHAR(64) PRIMARY KEY,
    event_id    VARCHAR(64) NOT NULL,
    reason      TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at TIMESTAMPTZ,
    resolution  VARCHAR(255)
);

CREATE TABLE IF NOT EXISTS review_task (
    id          VARCHAR(64) PRIMARY KEY,
    type        VARCHAR(32) NOT NULL,
    target_type VARCHAR(32),
    target_id   VARCHAR(64),
    payload     JSONB       NOT NULL DEFAULT '{}'::jsonb,
    status      VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    decision    VARCHAR(32),
    operator    VARCHAR(128),
    comment     TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_review_status ON review_task (status, type);

CREATE TABLE IF NOT EXISTS eval_question (
    id                 VARCHAR(64) PRIMARY KEY,
    version            VARCHAR(32) NOT NULL DEFAULT 'v1',
    query              TEXT        NOT NULL,
    expected_chunk_ids JSONB       NOT NULL DEFAULT '[]'::jsonb,
    expected_doc_ids   JSONB       NOT NULL DEFAULT '[]'::jsonb,
    expected_snippet   TEXT,
    category           VARCHAR(32) NOT NULL,
    note               TEXT,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS eval_run (
    id                VARCHAR(64) PRIMARY KEY,
    version           VARCHAR(32),
    snapshot_id       VARCHAR(64),
    kb_id             VARCHAR(64),
    eval_set_version  VARCHAR(32),
    git_commit        VARCHAR(64),
    baseline_run_id   VARCHAR(64),
    status            VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    metrics_json      JSONB,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at       TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS eval_case_result (
    id                VARCHAR(64) PRIMARY KEY,
    run_id            VARCHAR(64) NOT NULL,
    question_id       VARCHAR(64) NOT NULL,
    trace_id          VARCHAR(64),
    hit               BOOLEAN,
    rank              INT,
    recall_at_k       DOUBLE PRECISION,
    answer_correct    BOOLEAN,
    faithfulness      DOUBLE PRECISION,
    citation_accuracy DOUBLE PRECISION,
    latency_ms        DOUBLE PRECISION,
    tokens            INT,
    cost              DOUBLE PRECISION,
    auto_correct      BOOLEAN,
    human_verdict     VARCHAR(16),
    detail            JSONB
);
CREATE INDEX IF NOT EXISTS idx_eval_case_run ON eval_case_result (run_id);

CREATE TABLE IF NOT EXISTS audit_log (
    id            VARCHAR(64) PRIMARY KEY,
    doc_id        VARCHAR(64),
    change_type   VARCHAR(32) NOT NULL,
    timestamp     TIMESTAMPTZ NOT NULL DEFAULT now(),
    operator      VARCHAR(128),
    result        VARCHAR(16) NOT NULL,
    error_message TEXT,
    trace_id      VARCHAR(64),
    detail        JSONB
);
CREATE INDEX IF NOT EXISTS idx_audit_doc ON audit_log (doc_id);
CREATE INDEX IF NOT EXISTS idx_audit_trace ON audit_log (trace_id);

CREATE TABLE IF NOT EXISTS query_log (
    trace_id          VARCHAR(64) PRIMARY KEY,
    kb_id             VARCHAR(64),
    actor_id          VARCHAR(128),
    query             TEXT,
    intent            VARCHAR(32),
    stages_json       JSONB,
    prompt_json       JSONB,
    answer_json       JSONB,
    cited_chunk_ids   JSONB,
    model_names       JSONB,
    prompt_tokens     INT,
    completion_tokens INT,
    cost              DOUBLE PRECISION,
    latency_ms        DOUBLE PRECISION,
    first_token_ms    DOUBLE PRECISION,
    degraded          BOOLEAN     NOT NULL DEFAULT FALSE,
    exact_match       BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_query_log_kb ON query_log (kb_id, created_at DESC);

CREATE TABLE IF NOT EXISTS feedback (
    id         VARCHAR(64) PRIMARY KEY,
    trace_id   VARCHAR(64) NOT NULL,
    actor_id   VARCHAR(128),
    rating     VARCHAR(16) NOT NULL,
    comment    TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS conversation (
    id         VARCHAR(64) PRIMARY KEY,
    kb_id      VARCHAR(64),
    actor_id   VARCHAR(128),
    summary    JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS conversation_message (
    id              VARCHAR(64) PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL,
    role            VARCHAR(16) NOT NULL,
    content         TEXT        NOT NULL,
    citations_json  JSONB,
    token_count     INT         NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_conv_msg ON conversation_message (conversation_id, created_at);

CREATE TABLE IF NOT EXISTS reconcile_run (
    id          VARCHAR(64) PRIMARY KEY,
    kb_id       VARCHAR(64),
    status      VARCHAR(16) NOT NULL,
    started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    diff_count  INT         NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS reconcile_diff (
    id           VARCHAR(64) PRIMARY KEY,
    run_id       VARCHAR(64) NOT NULL,
    document_id  VARCHAR(64),
    revision_id  VARCHAR(64),
    store_type   VARCHAR(16) NOT NULL,
    diff_type    VARCHAR(16) NOT NULL,
    status       VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    repaired_at  TIMESTAMPTZ,
    detail       TEXT
);

CREATE TABLE IF NOT EXISTS failed_sample (
    id                    VARCHAR(64) PRIMARY KEY,
    trace_id              VARCHAR(64),
    kb_id                 VARCHAR(64),
    query                 TEXT,
    answer                TEXT,
    citations_json        JSONB,
    reason                TEXT,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    promoted_question_id  VARCHAR(64)
);

CREATE TABLE IF NOT EXISTS dead_letter_patrol (
    id               VARCHAR(64) PRIMARY KEY,
    run_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    unresolved_count INT NOT NULL DEFAULT 0,
    redriven_count   INT NOT NULL DEFAULT 0,
    note             TEXT
);

CREATE TABLE IF NOT EXISTS system_state (
    key        VARCHAR(128) PRIMARY KEY,
    value      TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS processed_event (
    event_id   VARCHAR(64) NOT NULL,
    consumer   VARCHAR(64) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (event_id, consumer)
);
