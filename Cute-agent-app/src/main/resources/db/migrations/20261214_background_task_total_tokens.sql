-- 后台子 Agent 真实 token 用量（来自子 run 的 LLM 账本累计）。
ALTER TABLE ai_agent_background_task
    ADD COLUMN total_tokens INT NULL COMMENT '子 Agent 真实 token 用量' AFTER total_duration_ms;
