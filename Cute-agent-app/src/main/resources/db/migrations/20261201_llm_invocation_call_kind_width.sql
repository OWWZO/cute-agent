ALTER TABLE ai_agent_llm_invocation
    MODIFY COLUMN call_kind VARCHAR(64) NOT NULL COMMENT 'ask / askTool / internal*';
