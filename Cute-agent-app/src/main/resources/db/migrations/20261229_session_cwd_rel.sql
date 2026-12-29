-- 共享 Home 阶段1：会话 cwd 指针。cwd_rel 是相对用户 Home 的逻辑 POSIX 路径
-- （如 workspace、workspace/projects/demo）；NULL 表示未设置，装配时默认 workspace，
-- 子会话继承父/root 会话。只由专用 updateSessionCwdRel 写入，upsert 不覆盖。
-- 部署顺序：先执行本迁移再发新代码；新代码的 cwd_rel 走专用容错查询，
-- 未迁移时回退默认 cwd，不拖垮会话主查询。
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN cwd_rel VARCHAR(512) NULL
        COMMENT '会话当前目录指针：相对用户Home的逻辑POSIX路径；NULL=默认workspace，子会话继承父/root' AFTER pinned_at;
