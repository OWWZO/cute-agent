-- LLM stream/retry diagnostics for provider connection resets. Idempotent.

SET @schema_name = DATABASE();

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'retry_attempt'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN retry_attempt INT NOT NULL DEFAULT 1 COMMENT ''1-based retry attempt'' AFTER invocation_seq',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'retry_of_invocation_id'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN retry_of_invocation_id BIGINT NULL COMMENT ''failed invocation this attempt retries'' AFTER retry_attempt',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'provider_request_id'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN provider_request_id VARCHAR(128) NULL COMMENT ''provider request id'' AFTER system_fingerprint',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'failure_code'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN failure_code VARCHAR(64) NULL COMMENT ''structured provider failure code'' AFTER finish_reason',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'last_chunk_at'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN last_chunk_at DATETIME(3) NULL COMMENT ''last observed stream chunk time'' AFTER first_token_at',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'chunk_count'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN chunk_count INT NULL COMMENT ''observed stream chunk count'' AFTER last_chunk_at',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'stream_completed'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN stream_completed TINYINT(1) NULL COMMENT ''1=stream completion event observed'' AFTER chunk_count',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'tool_call_started'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN tool_call_started TINYINT(1) NULL COMMENT ''1=tool call delta observed'' AFTER stream_completed',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND COLUMN_NAME = 'partial_arguments_length'
);
SET @sql = IF(@column_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD COLUMN partial_arguments_length INT NULL COMMENT ''observed partial tool arguments length'' AFTER tool_call_started',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @index_exists = (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = @schema_name
      AND TABLE_NAME = 'ai_agent_llm_invocation'
      AND INDEX_NAME = 'idx_llm_inv_retry_of'
);
SET @sql = IF(@index_exists = 0,
    'ALTER TABLE ai_agent_llm_invocation ADD INDEX idx_llm_inv_retry_of (retry_of_invocation_id)',
    'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
