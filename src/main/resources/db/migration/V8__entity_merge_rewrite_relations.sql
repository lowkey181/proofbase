-- V8：实体合并回滚会记录被改写的关系端点。
ALTER TABLE entity_merge ADD COLUMN IF NOT EXISTS rewritten_relation_ids JSONB NOT NULL DEFAULT '[]'::jsonb;
