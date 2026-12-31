-- V4：知识库描述（知识库列表/编辑器和审计详情使用）。
ALTER TABLE kb ADD COLUMN IF NOT EXISTS description TEXT;
