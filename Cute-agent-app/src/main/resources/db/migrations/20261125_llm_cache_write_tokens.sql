-- Responses exposes input_tokens_details.cache_write_tokens. Keep it as an
-- independent usage column so cost accounting can apply the cache-write price
-- without re-counting it inside prompt/total tokens. This migration is idempotent.

DELIMITER $$

DROP PROCEDURE IF EXISTS add_llm_cache_write_tokens$$

CREATE PROCEDURE add_llm_cache_write_tokens()
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'ai_agent_llm_invocation'
          AND COLUMN_NAME = 'cache_write_prompt_tokens'
    ) THEN
        ALTER TABLE ai_agent_llm_invocation
            ADD COLUMN cache_write_prompt_tokens INT NULL
                COMMENT 'cache write tokens; null=not reported, 0=reported zero'
                AFTER cached_prompt_tokens;
    END IF;
END$$

DELIMITER ;

CALL add_llm_cache_write_tokens();
DROP PROCEDURE IF EXISTS add_llm_cache_write_tokens;
