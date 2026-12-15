-- 会话标题来源：区分首轮截断、AI 生成、父 Agent 派发与用户手动标题。
-- 写入守卫依赖该列，后续 run 与 AI 都只能覆盖 default/first_input。
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN title_source VARCHAR(16) NOT NULL DEFAULT 'first_input'
        COMMENT '标题来源：default/first_input/generated/delegated/custom' AFTER title,
    ADD COLUMN title_request_id VARCHAR(64) NULL
        COMMENT 'AI 标题对应的首轮 requestId；delegated 为空' AFTER title_source,
    ADD COLUMN title_generated_at DATETIME(3) NULL
        COMMENT 'AI 标题生成时间' AFTER title_request_id;

-- 空标题或旧占位标题回填为 default，其余按首轮截断兼容。
UPDATE ai_agent_dialogue_session
SET title_source = CASE
    WHEN title IS NULL OR TRIM(title) = '' OR TRIM(title) = '新对话' THEN 'default'
    ELSE 'first_input'
END
WHERE deleted = 0;
