-- spec 034 第 4 批：长期记忆、搜索与 ledger_sql
-- Markdown 文件层为真相源（Home 下 MEMORY.md / memory/**），本迁移只建可重建索引：
-- memory_claims / memory_entries / memory_entry_attributes / memory_metadata /
-- memory_embedding_models / memory_embeddings（向量只建结构不接查询）、
-- runtime_search_documents（瘦索引：提炼结论、用户输入、Agent 最终回复、Markdown 切块）、
-- agent_session_memory_capture_deadlines（捕获水位线）、runtime_summaries。
-- ledger_sql 安全视图 v_ledger_* 只投影安全列，owner 由服务端改写注入，不暴露原表。
-- 删除旧策展表 ai_agent_ltm_curated_entry / ai_agent_ltm_fork_execution（导入脚本先行落文件）。

CREATE TABLE IF NOT EXISTS memory_claims (
    claim_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL COMMENT '归属',
    tier VARCHAR(32) NOT NULL COMMENT 'core/detail',
    kind VARCHAR(32) NOT NULL COMMENT 'preference/decision/fact/commitment/correction',
    subject_key VARCHAR(255) NOT NULL COMMENT '主题键',
    claim_text TEXT NOT NULL COMMENT '结论',
    quote_text TEXT NULL COMMENT '原话',
    speaker VARCHAR(32) NULL COMMENT '说话者',
    salience DECIMAL(4,3) NOT NULL DEFAULT 0.500,
    confidence DECIMAL(4,3) NOT NULL DEFAULT 0.500,
    status VARCHAR(32) NOT NULL COMMENT 'active/superseded/expired/deleted/pending_review',
    source_session_id VARCHAR(128) NULL,
    source_request_id VARCHAR(128) NULL,
    source_message_id VARCHAR(128) NULL,
    source_path VARCHAR(512) NULL COMMENT '记忆文件路径',
    source_line INT NULL COMMENT '文件行号',
    evidence_json JSON NULL,
    supersedes_claim_id CHAR(36) NULL COMMENT '取代链',
    first_seen_at DATETIME(3) NOT NULL,
    last_reinforced_at DATETIME(3) NOT NULL,
    valid_until DATETIME(3) NULL COMMENT '有效期',
    content_hash CHAR(64) NOT NULL COMMENT '幂等哈希',
    write_origin VARCHAR(32) NOT NULL COMMENT 'inline/flush/distill/import/manual',
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (claim_id),
    UNIQUE KEY uk_claims_owner_hash (owner_user_id, content_hash),
    KEY idx_claims_owner_status_tier (owner_user_id, status, tier),
    KEY idx_claims_owner_subject_status (owner_user_id, subject_key, status),
    KEY idx_claims_owner_path (owner_user_id, source_path),
    KEY idx_claims_valid_until (status, valid_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='结构化记忆结论索引（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_entries (
    entry_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    memory_uri VARCHAR(512) NOT NULL COMMENT 'memory:// 定位',
    chunk_id VARCHAR(128) NOT NULL,
    source_type VARCHAR(32) NOT NULL COMMENT 'core/topic/people/groups/daily/side',
    source_path VARCHAR(512) NOT NULL,
    line_start INT NOT NULL,
    line_end INT NOT NULL,
    title_text VARCHAR(512) NULL,
    body_text MEDIUMTEXT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    privacy_class VARCHAR(32) NOT NULL DEFAULT 'owner',
    status VARCHAR(32) NOT NULL COMMENT 'active/pending_review/deleted',
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (entry_id),
    UNIQUE KEY uk_entries_owner_uri_chunk (owner_user_id, memory_uri, chunk_id),
    KEY idx_entries_owner_path (owner_user_id, source_path),
    KEY idx_entries_owner_hash (owner_user_id, content_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Markdown 切块索引（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_entry_attributes (
    entry_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    attr_key VARCHAR(128) NOT NULL,
    attr_value VARCHAR(512) NOT NULL,
    PRIMARY KEY (entry_id, attr_key),
    KEY idx_entry_attrs_owner_key (owner_user_id, attr_key, attr_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆切块属性（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_metadata (
    metadata_key VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    metadata_value_json JSON NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (metadata_key),
    KEY idx_memory_metadata_owner (owner_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆索引元数据：水位/重建/遗忘计划（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_embedding_models (
    model_id CHAR(36) NOT NULL,
    model_name VARCHAR(128) NOT NULL,
    provider_name VARCHAR(64) NOT NULL,
    dimension INT NOT NULL,
    status VARCHAR(32) NOT NULL COMMENT 'reserved/active/retired',
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (model_id),
    UNIQUE KEY uk_embedding_models_name (provider_name, model_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='向量模型登记，向量后置只建结构（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_embeddings (
    embedding_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    entry_id CHAR(36) NULL,
    claim_id CHAR(36) NULL,
    model_id CHAR(36) NOT NULL,
    dimension INT NOT NULL,
    vector_blob BLOB NOT NULL COMMENT 'float 数组二进制，不存 JSON',
    content_hash CHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (embedding_id),
    KEY idx_embeddings_owner_model (owner_user_id, model_id),
    KEY idx_embeddings_entry (entry_id),
    KEY idx_embeddings_claim (claim_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='向量预留，第一版不接查询（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS runtime_search_documents (
    search_document_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统全局',
    owner_type VARCHAR(32) NOT NULL COMMENT 'message/memory_claim/memory_entry/markdown_chunk/feed_article',
    owner_key VARCHAR(128) NOT NULL COMMENT '源标识',
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    message_id VARCHAR(128) NULL,
    claim_id CHAR(36) NULL,
    kind VARCHAR(32) NULL,
    role VARCHAR(32) NULL,
    title_text VARCHAR(512) NULL,
    search_text MEDIUMTEXT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    source_path VARCHAR(512) NULL,
    line_start INT NULL,
    line_end INT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (search_document_id),
    UNIQUE KEY uk_search_docs_type_key (owner_type, owner_key),
    KEY idx_search_docs_owner_type (owner_user_id, owner_type),
    KEY idx_search_docs_owner_session (owner_user_id, session_id),
    FULLTEXT KEY ft_search_text (search_text) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='瘦搜索索引：只含提炼结论/用户输入/最终回复/切块（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS agent_session_memory_capture_deadlines (
    deadline_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    session_id VARCHAR(128) NOT NULL,
    agent_id VARCHAR(128) NOT NULL,
    capture_kind VARCHAR(32) NOT NULL COMMENT 'flush/distill/review',
    watermark_event_seq BIGINT NOT NULL DEFAULT 0 COMMENT '已处理水位',
    deadline_at DATETIME(3) NOT NULL,
    state VARCHAR(32) NOT NULL COMMENT 'pending/done/skipped',
    last_work_id VARCHAR(128) NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (deadline_id),
    UNIQUE KEY uk_capture_session_kind (session_id, capture_kind),
    KEY idx_capture_owner_state_deadline (owner_user_id, state, deadline_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆捕获水位线防漏防重（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS runtime_summaries (
    summary_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    summary_kind VARCHAR(32) NOT NULL COMMENT 'session/report/memory',
    source_key VARCHAR(128) NOT NULL,
    summary_text MEDIUMTEXT NOT NULL,
    status VARCHAR(32) NOT NULL COMMENT 'active/invalidated',
    invalidated_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (summary_id),
    UNIQUE KEY uk_summaries_owner_kind_key (owner_user_id, summary_kind, source_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='摘要派生（spec 034 第4批）';

CREATE OR REPLACE VIEW v_ledger_events AS
SELECT event_seq, event_id, owner_user_id, event_kind, event_name, visibility,
       session_id, agent_id, request_id, root_request_id, message_id, source,
       role, created_at
FROM runtime_events
WHERE owner_user_id IS NOT NULL;

CREATE OR REPLACE VIEW v_ledger_messages AS
SELECT message_id, owner_user_id, session_id, agent_id, request_id, run_id,
       role, message_kind, is_final, visibility,
       LEFT(body_text, 1000) AS body_text, created_at
FROM runtime_messages
WHERE owner_user_id IS NOT NULL AND role <> 'system';

CREATE OR REPLACE VIEW v_ledger_tool_calls AS
SELECT legacy_id AS tool_call_legacy_id, tool_call_uuid AS tool_call_id,
       owner_user_id, session_id, agent_id, request_id, run_uid, tool_name,
       tool_provider, status, error_msg,
       LEFT(REGEXP_REPLACE(CAST(arguments_json AS CHAR),
            '(?i)("(api[_-]?key|password|secret|token|authorization)"[[:space:]]*:[[:space:]]*")[^"]*(")',
            '$1***$3'), 1000) AS arguments_text,
       started_at, finished_at, duration_ms, create_time AS created_at
FROM runtime_tool_calls
WHERE owner_user_id IS NOT NULL AND deleted = 0;

CREATE OR REPLACE VIEW v_ledger_tool_outputs AS
SELECT o.tool_output_id, o.owner_user_id, c.session_id, c.agent_id,
       o.tool_call_id, o.status, LEFT(o.output_text, 1000) AS output_text,
       LEFT(o.error_text, 500) AS error_text, o.structured_output_type,
       o.created_at
FROM runtime_tool_outputs o
JOIN runtime_tool_calls c ON c.legacy_id = o.tool_call_legacy_id
WHERE o.owner_user_id IS NOT NULL;

CREATE OR REPLACE VIEW v_ledger_llm_calls AS
SELECT legacy_id AS llm_call_legacy_id, llm_call_uuid AS llm_call_id,
       owner_user_id, session_id, agent_id, request_id, run_id, invocation_seq,
       retry_attempt, step_no, call_kind, streaming, model_name, tool_call_count,
       finish_reason, failure_code, failure_stage, status,
       LEFT(error_text, 500) AS error_text,
       started_at, first_token_at, finished_at, duration_ms,
       create_time AS created_at
FROM runtime_llm_calls
WHERE owner_user_id IS NOT NULL AND deleted = 0;

CREATE OR REPLACE VIEW v_ledger_work_items AS
SELECT work_id, owner_user_id, parent_work_id, root_work_id, session_id,
       agent_id, request_id, source, work_class, state, phase, priority,
       deadline_at, heartbeat_at, attempt_count, terminal_reason,
       LEFT(terminal_detail, 500) AS terminal_detail,
       created_at, updated_at, terminalized_at
FROM runtime_work_items
WHERE owner_user_id IS NOT NULL AND deleted = 0;

CREATE OR REPLACE VIEW v_ledger_agents AS
SELECT agent_id, owner_user_id, session_id, root_session_id, kind,
       parent_agent_id, depth, agent_type, status, model_name,
       created_at, updated_at, terminal_at
FROM agent_agents
WHERE owner_user_id IS NOT NULL;

CREATE OR REPLACE VIEW v_ledger_run AS
SELECT work_id AS run_id, owner_user_id, session_id, agent_id, request_id,
       turn_id, entry_agent, trigger_source, state, status_code AS status,
       LEFT(query_text, 1000) AS query_text,
       LEFT(final_summary_text, 1000) AS final_summary_text,
       llm_call_count, tool_call_count, artifact_count,
       prompt_tokens_total, completion_tokens_total, total_tokens_total,
       error_code, LEFT(error_msg, 500) AS error_msg,
       started_at, finished_at, duration_ms, created_at, updated_at
FROM runtime_work_items
WHERE owner_user_id IS NOT NULL AND work_class = 'run' AND deleted = 0;

DROP TABLE IF EXISTS ai_agent_ltm_curated_entry;
DROP TABLE IF EXISTS ai_agent_ltm_fork_execution;
