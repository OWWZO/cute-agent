-- Image-generation workspace history owner isolation.
-- Adds owner_user_id to the image tool-output ledger; history queries
-- filter by it. Legacy rows keep NULL and are not shown to anyone
-- (no admin gallery, no inferred ownership). Idempotent.

SET @col_exists := (
    SELECT COUNT(1) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'ai_agent_tool_output_image_generation'
      AND COLUMN_NAME = 'owner_user_id'
);
SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE ai_agent_tool_output_image_generation ADD COLUMN owner_user_id VARCHAR(64) NULL COMMENT ''owner user id; NULL legacy rows are not shown in history'' AFTER session_id',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @idx_exists := (
    SELECT COUNT(1) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'ai_agent_tool_output_image_generation'
      AND INDEX_NAME = 'idx_image_history_owner'
);
SET @ddl := IF(@idx_exists = 0,
    'ALTER TABLE ai_agent_tool_output_image_generation ADD INDEX idx_image_history_owner (request_source, owner_user_id, created_at DESC)',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
