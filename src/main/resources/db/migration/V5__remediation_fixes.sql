-- 整改修复：按知识库隔离的评测问题，以及死信去重。

ALTER TABLE eval_question ADD COLUMN IF NOT EXISTS kb_id VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_eval_question_kb_version ON eval_question (kb_id, version);

ALTER TABLE dead_letter ADD COLUMN IF NOT EXISTS attempt_count INT NOT NULL DEFAULT 1;
ALTER TABLE dead_letter ADD COLUMN IF NOT EXISTS last_attempt_at TIMESTAMPTZ;

-- 每个 outbox 事件只保留一条未解决死信：重投仍然失败的事件更新同一行。
CREATE UNIQUE INDEX IF NOT EXISTS uq_dead_letter_unresolved_event ON dead_letter (event_id) WHERE resolved_at IS NULL;
