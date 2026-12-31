-- V7：上线加固（编号排在已回退的 V6 加固一致性实验之后）。
-- 真实的本地认证（PBKDF2 凭据 + 不透明会话 token）、outbox 多实例租约、
-- 评测用例结果补全人工审核字段，以及对账差异按快照隔离。

CREATE TABLE IF NOT EXISTS user_credential (
    user_id       VARCHAR(128) PRIMARY KEY,
    password_hash TEXT         NOT NULL,
    salt          TEXT         NOT NULL,
    iterations    INT          NOT NULL DEFAULT 210000,
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS user_session (
    token_hash   VARCHAR(64) PRIMARY KEY,
    user_id      VARCHAR(128) NOT NULL,
    expires_at   TIMESTAMPTZ  NOT NULL,
    revoked_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_user_session_user ON user_session (user_id, expires_at);

ALTER TABLE outbox_event ADD COLUMN IF NOT EXISTS locked_by VARCHAR(64);
ALTER TABLE outbox_event ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ;

ALTER TABLE eval_case_result ADD COLUMN IF NOT EXISTS human_answer_correct BOOLEAN;
ALTER TABLE eval_case_result ADD COLUMN IF NOT EXISTS human_citation_correct BOOLEAN;
ALTER TABLE eval_case_result ADD COLUMN IF NOT EXISTS human_reviewer VARCHAR(128);
ALTER TABLE eval_case_result ADD COLUMN IF NOT EXISTS human_comment TEXT;
ALTER TABLE eval_case_result ADD COLUMN IF NOT EXISTS human_reviewed_at TIMESTAMPTZ;

ALTER TABLE reconcile_diff ADD COLUMN IF NOT EXISTS snapshot_id VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_reconcile_diff_snapshot ON reconcile_diff (snapshot_id);

CREATE INDEX IF NOT EXISTS idx_outbox_claim ON outbox_event (status, locked_until, next_retry_at);
