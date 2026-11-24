-- Responses provider continuation state is per LLM invocation, not per working-memory row.
-- Keep this on the small invocation ledger so existing large working-memory tables do not
-- need a FULLTEXT-indexed COPY rebuild. This migration is idempotent.

DELIMITER $$

DROP PROCEDURE IF EXISTS add_llm_invocation_provider_state$$

CREATE PROCEDURE add_llm_invocation_provider_state()
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'ai_agent_llm_invocation'
          AND COLUMN_NAME = 'provider_state_json'
    ) THEN
        ALTER TABLE ai_agent_llm_invocation
            ADD COLUMN provider_state_json JSON NULL
                COMMENT 'hidden Responses continuation state';
    END IF;
END$$

DELIMITER ;

CALL add_llm_invocation_provider_state();
DROP PROCEDURE IF EXISTS add_llm_invocation_provider_state;
