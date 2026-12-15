-- 会话级子 Agent 名册/目录查询索引：只读直接子会话，不受整树 100 节点上限影响。
ALTER TABLE ai_agent_dialogue_session
    ADD KEY idx_dialogue_session_parent_kind
        (parent_session_id, session_kind, deleted, status, last_active_at);

ALTER TABLE ai_agent_tool_invocation
    ADD KEY idx_tool_child_session (child_session_id, deleted);

ALTER TABLE ai_agent_background_task
    ADD KEY idx_bg_parent_session_status
        (parent_session_id, deleted, status, ended_at_ms);
