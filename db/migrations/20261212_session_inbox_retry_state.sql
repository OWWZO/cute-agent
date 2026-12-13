-- Session Inbox 重试状态机：尝试次数、退避时间与失败终态。
-- 旧数据默认 attempt_count=0、next_attempt_at_ms=NULL，行为等同于立即可投。

ALTER TABLE ai_agent_session_inbox
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 0
        COMMENT '已尝试投递次数' AFTER lease_until_ms,
    ADD COLUMN next_attempt_at_ms BIGINT NULL
        COMMENT '下一次允许投递的 epoch ms；NULL 表示立即可投' AFTER attempt_count,
    ADD COLUMN last_attempt_at_ms BIGINT NULL
        COMMENT '最近一次 claim 的 epoch ms' AFTER next_attempt_at_ms,
    ADD COLUMN last_error_code VARCHAR(64) NULL
        COMMENT '最近一次失败错误码' AFTER last_attempt_at_ms,
    ADD COLUMN last_error_msg VARCHAR(512) NULL
        COMMENT '最近一次失败摘要' AFTER last_error_code;

ALTER TABLE ai_agent_session_inbox
    ADD KEY idx_session_inbox_retry (session_id, kind, state, next_attempt_at_ms, id, deleted);
