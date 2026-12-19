-- 后台任务 ID 加宽：Codex 式 shell session_id 为 sh_ + 32 位十六进制，共 35 字符，
-- 原 VARCHAR(32) 会在 ai_agent_background_task.task_id 上触发 Data truncation。
-- 同步提高 schema.sql 的建表定义，本迁移负责升级已有库。

ALTER TABLE ai_agent_background_task
    MODIFY COLUMN task_id VARCHAR(64) NOT NULL COMMENT '后台任务ID';
