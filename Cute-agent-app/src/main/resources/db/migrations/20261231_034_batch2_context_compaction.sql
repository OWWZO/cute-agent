-- spec 034 第 2 批：上下文装配与压缩切读
-- 建 agent_compactions 检查点；删除 Working Memory 三表。
-- 未上生产：历史会话丢弃，不回填；装配改读 agent_context_items + active compaction。

CREATE TABLE IF NOT EXISTS agent_compactions (
    compaction_id VARCHAR(128) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL COMMENT '归属',
    session_id VARCHAR(128) NOT NULL COMMENT '会话',
    agent_id CHAR(36) NOT NULL COMMENT 'Agent',
    summary_text MEDIUMTEXT NOT NULL COMMENT '摘要，只存一份',
    strategy VARCHAR(32) NOT NULL COMMENT 'micro-only/session-memory/full-llm/drop-oldest/local-fallback/abort-unchanged',
    status VARCHAR(32) NOT NULL COMMENT 'running/completed/failed',
    replaced_first_seq BIGINT NOT NULL COMMENT '被替代范围起',
    replaced_last_seq BIGINT NOT NULL COMMENT '被替代范围止（空范围时小于起）',
    first_kept_seq BIGINT NOT NULL COMMENT '保留起点',
    checkpoint_context_item_id CHAR(36) NULL COMMENT '摘要条目（本批不建副本条目，留空）',
    previous_compaction_id VARCHAR(128) NULL COMMENT '上一检查点',
    tokens_before INT NOT NULL DEFAULT 0,
    tokens_after INT NOT NULL DEFAULT 0,
    threshold_tokens INT NOT NULL DEFAULT 0,
    trigger_request_id VARCHAR(128) NULL COMMENT '触发请求',
    compact_request_id VARCHAR(128) NULL COMMENT '压缩执行请求，幂等键',
    model_name VARCHAR(128) NULL COMMENT '摘要模型',
    error_message TEXT NULL COMMENT '失败原因',
    created_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3) NULL,
    PRIMARY KEY (compaction_id),
    UNIQUE KEY uk_compactions_compact_request (compact_request_id),
    KEY idx_compactions_owner_agent_status (owner_user_id, agent_id, status),
    KEY idx_compactions_agent_created (agent_id, created_at),
    KEY idx_compactions_trigger (trigger_request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='压缩检查点（spec 034 第2批）';

DROP TABLE IF EXISTS ai_agent_working_memory_compaction;
DROP TABLE IF EXISTS ai_agent_working_memory_message;
DROP TABLE IF EXISTS ai_agent_working_memory_turn;
