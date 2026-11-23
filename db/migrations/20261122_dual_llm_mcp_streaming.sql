-- Dual LLM protocol, continuation state and MCP runtime configuration.
-- Existing rows keep their previous behavior through the column defaults.

ALTER TABLE ai_client_api
    ADD COLUMN api_mode VARCHAR(24) NOT NULL DEFAULT 'chat_completions'
        COMMENT 'chat_completions|responses' AFTER completions_path,
    ADD COLUMN responses_path VARCHAR(255) NULL
        COMMENT 'Responses API path' AFTER api_mode;

ALTER TABLE ai_client_model
    ADD COLUMN responses_probe_status VARCHAR(24) NOT NULL DEFAULT 'NOT_CHECKED'
        COMMENT 'NOT_REQUIRED|NOT_CHECKED|PASSED|FAILED' AFTER supports_thinking,
    ADD COLUMN responses_probe_at DATETIME(3) NULL
        COMMENT 'last real Responses probe time' AFTER responses_probe_status,
    ADD COLUMN responses_probe_error VARCHAR(1024) NULL
        COMMENT 'redacted probe error' AFTER responses_probe_at;

ALTER TABLE ai_agent_working_memory_message
    ADD COLUMN provider_state_json JSON NULL
        COMMENT 'hidden Responses continuation state' AFTER tool_calls_json;

ALTER TABLE ai_client_tool_mcp
    ADD COLUMN client_scope VARCHAR(24) NOT NULL DEFAULT 'SHARED'
        COMMENT 'SHARED|PER_REQUEST|CUSTOM' AFTER transport_config,
    ADD COLUMN required_capabilities_json JSON NULL
        COMMENT 'TOOLS|RESOURCES|PROMPTS|COMPLETIONS subset' AFTER client_scope,
    ADD COLUMN cooldown_seconds INT NOT NULL DEFAULT 60
        COMMENT 'service cooldown after failure' AFTER required_capabilities_json;
