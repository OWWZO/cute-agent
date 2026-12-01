SET @schema_name = DATABASE();

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_tool_invocation'
      AND COLUMN_NAME = 'child_session_id'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_tool_invocation ADD COLUMN child_session_id VARCHAR(128) NULL COMMENT ''子 Agent 子会话 ID'' AFTER sub_agent_description',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_tool_invocation'
      AND COLUMN_NAME = 'child_request_id'
);

SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_tool_invocation ADD COLUMN child_request_id VARCHAR(128) NULL COMMENT ''子 Agent 本轮 run requestId'' AFTER child_session_id',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
