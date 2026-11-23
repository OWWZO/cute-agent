-- Align existing databases with schema.sql for Responses API protocol and probe state.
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
    'ai_client_api',
    'api_mode',
    'VARCHAR(24) NOT NULL DEFAULT ''responses'' COMMENT ''responses|chat_completions'' AFTER `completions_path`'
);

CALL add_column_if_missing(
    'ai_client_api',
    'responses_path',
    'VARCHAR(255) NULL DEFAULT ''/responses'' COMMENT ''Responses API路径'' AFTER `api_mode`'
);

CALL add_column_if_missing(
    'ai_client_model',
    'responses_probe_status',
    'VARCHAR(24) NOT NULL DEFAULT ''NOT_CHECKED'' COMMENT ''NOT_REQUIRED|NOT_CHECKED|PASSED|FAILED'' AFTER `supports_thinking`'
);

CALL add_column_if_missing(
    'ai_client_model',
    'responses_probe_at',
    'DATETIME(3) NULL COMMENT ''最近一次真实 Responses 探测时间'' AFTER `responses_probe_status`'
);

CALL add_column_if_missing(
    'ai_client_model',
    'responses_probe_error',
    'VARCHAR(1024) NULL COMMENT ''脱敏后的探测错误'' AFTER `responses_probe_at`'
);

DROP PROCEDURE IF EXISTS add_column_if_missing;
