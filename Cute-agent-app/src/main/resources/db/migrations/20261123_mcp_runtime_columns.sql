-- Align existing databases with schema.sql for MCP runtime configuration.
-- This migration is idempotent and can be executed repeatedly.

DELIMITER $$

DROP PROCEDURE IF EXISTS add_column_if_missing$$

CREATE PROCEDURE add_column_if_missing(
    IN target_table VARCHAR(64),
    IN target_column VARCHAR(64),
    IN column_definition TEXT
)
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = target_table
          AND COLUMN_NAME = target_column
    ) THEN
        SET @ddl = CONCAT(
            'ALTER TABLE `', target_table, '` ADD COLUMN `',
            target_column, '` ', column_definition
        );
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$

DELIMITER ;

CALL add_column_if_missing(
    'ai_client_tool_mcp',
    'client_scope',
    'VARCHAR(24) NOT NULL DEFAULT ''SHARED'' COMMENT ''SHARED|PER_REQUEST|CUSTOM'' AFTER `transport_config`'
);

CALL add_column_if_missing(
    'ai_client_tool_mcp',
    'required_capabilities_json',
    'JSON NULL COMMENT ''TOOLS|RESOURCES|PROMPTS|COMPLETIONS subset'' AFTER `client_scope`'
);

CALL add_column_if_missing(
    'ai_client_tool_mcp',
    'cooldown_seconds',
    'INT NOT NULL DEFAULT 60 COMMENT ''服务冷却秒数'' AFTER `required_capabilities_json`'
);

DROP PROCEDURE IF EXISTS add_column_if_missing;
