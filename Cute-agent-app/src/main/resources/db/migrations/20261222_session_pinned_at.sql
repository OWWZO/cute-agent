-- 会话置顶：侧栏「置顶」接通真功能。pinned_at 为空表示未置顶，
-- 列表排序置顶段在前（段内按 pinned_at 倒序），普通段仍按 last_active_at 倒序。
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN pinned_at DATETIME(3) NULL
        COMMENT '用户置顶时间；NULL=未置顶，列表置顶段按此倒序' AFTER last_active_at,
    ADD KEY idx_dialogue_session_user_pinned (user_id, deleted, pinned_at DESC, last_active_at DESC);
