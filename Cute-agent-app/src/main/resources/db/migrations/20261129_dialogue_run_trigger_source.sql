-- 为 run 落稳定触发来源，避免回放层继续用 query_text 文案猜 runKind。
-- 旧数据保持 NULL，读取侧保留文案兜底。

SET @schema_name = DATABASE();

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_dialogue_run'
      AND COLUMN_NAME = 'trigger_source'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_dialogue_run ADD COLUMN trigger_source VARCHAR(64) NULL COMMENT ''run 触发来源：background_task / user_inbox / NULL'' AFTER entry_agent',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
