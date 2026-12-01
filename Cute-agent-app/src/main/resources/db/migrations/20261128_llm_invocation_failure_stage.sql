-- LLM invocation 失败阶段：区分“请求发出后无响应”和“已有首 token 后断流”。Idempotent.

SET @schema_name = DATABASE();

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'failure_stage'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN failure_stage VARCHAR(32) NULL COMMENT ''BEFORE_FIRST_TOKEN/AFTER_FIRST_TOKEN/STREAM_COMPLETED'' AFTER failure_code',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
