-- spec 034 第 1 批：身份、事件、消息、上下文清单骨架
-- 字段严格按 specs/034-full-db-muse-alignment/data-model.md 对应各节。
-- 未上生产：开发库按新 schema 重建，历史会话丢弃，不做回填。

CREATE TABLE IF NOT EXISTS agent_agents (
    agent_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属用户，未绑定渠道会话可空',
    session_id VARCHAR(128) NOT NULL COMMENT '所属会话',
    root_session_id VARCHAR(128) NOT NULL COMMENT '根会话',
    kind VARCHAR(32) NOT NULL COMMENT 'main/subagent/background/fork/channel/system/unknown',
    parent_agent_id CHAR(36) NULL COMMENT '父 Agent',
    depth INT NOT NULL DEFAULT 0 COMMENT '树深度',
    agent_type VARCHAR(64) NULL COMMENT '子 Agent 类型',
    definition_id CHAR(36) NULL COMMENT 'agent_definitions 引用',
    status VARCHAR(32) NOT NULL COMMENT 'idle/running/waiting/completed/failed/cancelled',
    model_name VARCHAR(128) NULL COMMENT '当前模型',
    prompt_version VARCHAR(64) NULL COMMENT '系统提示版本',
    prompt_hash CHAR(64) NULL COMMENT '系统提示哈希',
    prompt_floor_seq BIGINT NOT NULL DEFAULT 0 COMMENT '装配下限 seq',
    handoff_context_high_water_seq BIGINT NULL COMMENT '继承父上下文水位',
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    terminal_at DATETIME(3) NULL,
    parent_session_id VARCHAR(128) NULL COMMENT '父会话，parent_agent_id 的会话面引用',
    main_agent_key VARCHAR(128) NULL,
    thinking TINYINT(1) NULL,
    thinking_effort VARCHAR(32) NULL,
    collaboration_mode VARCHAR(32) NULL,
    prompt_snapshot MEDIUMTEXT NULL COMMENT '会话级提示词冻结快照，内部字段',
    PRIMARY KEY (agent_id),
    UNIQUE KEY uk_agent_agents_session (session_id),
    KEY idx_agent_agents_owner_session_status (owner_user_id, session_id, status),
    KEY idx_agent_agents_parent_status (parent_agent_id, status),
    KEY idx_agent_agents_root_depth (root_session_id, depth)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 一等身份';

CREATE TABLE IF NOT EXISTS agent_context_items (
    context_item_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL COMMENT '归属',
    session_id VARCHAR(128) NOT NULL COMMENT '会话',
    agent_id CHAR(36) NOT NULL COMMENT 'Agent',
    seq BIGINT NOT NULL COMMENT 'Agent 内顺序',
    item_kind VARCHAR(32) NOT NULL COMMENT 'user_message/assistant_message/tool_call/tool_output/llm_response/compaction_summary/system_note/handoff/variant',
    request_id VARCHAR(128) NULL,
    run_id VARCHAR(128) NULL,
    work_id VARCHAR(128) NULL,
    event_seq BIGINT NULL COMMENT '对应事件',
    message_id VARCHAR(128) NULL,
    tool_call_id VARCHAR(128) NULL,
    tool_output_id VARCHAR(128) NULL,
    llm_call_id VARCHAR(128) NULL,
    resource_id CHAR(36) NULL,
    role VARCHAR(32) NULL,
    tool_name VARCHAR(128) NULL,
    success TINYINT(1) NULL COMMENT '工具成败',
    visibility VARCHAR(32) NOT NULL COMMENT 'visible/hidden/internal',
    message_source VARCHAR(32) NULL,
    variant_json JSON NULL COMMENT 'microcompact 改写、provider 续接变体',
    token_estimate INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (context_item_id),
    UNIQUE KEY uk_context_items_agent_seq (agent_id, seq),
    KEY idx_context_items_owner_session_seq (owner_user_id, session_id, seq),
    KEY idx_context_items_message (message_id),
    KEY idx_context_items_tool_call (tool_call_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='有序上下文引用清单';

CREATE TABLE IF NOT EXISTS agent_runtime_state (
    agent_id CHAR(36) NOT NULL COMMENT 'Agent',
    owner_user_id VARCHAR(64) NOT NULL COMMENT '归属',
    current_context_seq BIGINT NOT NULL DEFAULT 0 COMMENT '当前清单位置',
    last_event_seq BIGINT NOT NULL DEFAULT 0 COMMENT '最后事件',
    active_compaction_id CHAR(36) NULL COMMENT '生效压缩检查点',
    latest_user_message_id VARCHAR(128) NULL COMMENT '最近用户消息',
    timeline_seq BIGINT NOT NULL DEFAULT 0 COMMENT 'committed timeline 分配器',
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (agent_id),
    KEY idx_runtime_state_owner (owner_user_id, agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 当前位置';

CREATE TABLE IF NOT EXISTS sessions (
    seq_no BIGINT NOT NULL AUTO_INCREMENT COMMENT 'keyset 分页 tiebreaker',
    session_id VARCHAR(128) NOT NULL COMMENT '会话 ID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，未绑定渠道会话可空',
    root_agent_id CHAR(36) NULL COMMENT '本会话主 Agent',
    title VARCHAR(256) NULL,
    title_source VARCHAR(32) NULL,
    title_request_id VARCHAR(128) NULL,
    title_generated_at DATETIME(3) NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT 'active/archived/deleted',
    run_status INT NULL COMMENT '最近 run 状态码缓存，权威在 agent_agents.status',
    session_kind VARCHAR(32) NOT NULL DEFAULT 'conversation' COMMENT 'conversation/subagent/unknown，kind 的会话面缓存',
    parent_session_id VARCHAR(128) NULL,
    root_session_id VARCHAR(128) NULL,
    binding_id BIGINT NULL COMMENT '渠道绑定，chat_bindings 落地后迁出',
    channel_chat_type VARCHAR(32) NULL,
    channel_target_id VARCHAR(128) NULL,
    channel_last_msg_id VARCHAR(128) NULL,
    channel_last_received_at DATETIME(3) NULL,
    latest_request_id VARCHAR(128) NULL,
    latest_query_text MEDIUMTEXT NULL,
    latest_summary_text MEDIUMTEXT NULL,
    run_count INT NOT NULL DEFAULT 0,
    finished_run_count INT NOT NULL DEFAULT 0,
    failed_run_count INT NOT NULL DEFAULT 0,
    started_at DATETIME(3) NULL,
    last_active_at DATETIME(3) NULL,
    pinned_at DATETIME(3) NULL,
    cwd_rel VARCHAR(512) NULL COMMENT '工作目录相对路径',
    event_seq BIGINT NOT NULL DEFAULT 0 COMMENT '会话 SSE 水位缓存',
    timeline_seq BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (session_id),
    UNIQUE KEY uk_sessions_seq_no (seq_no),
    KEY idx_sessions_owner_status_updated (owner_user_id, status, updated_at),
    KEY idx_sessions_owner_active (owner_user_id, status, last_active_at),
    KEY idx_sessions_root (root_session_id),
    KEY idx_sessions_parent (parent_session_id),
    KEY idx_sessions_binding (binding_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话表（第1批保留展示与渠道缓存列，后续批次迁出）';

CREATE TABLE IF NOT EXISTS runtime_requests (
    request_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    root_request_id VARCHAR(128) NOT NULL,
    parent_request_id VARCHAR(128) NULL,
    session_id VARCHAR(128) NOT NULL,
    agent_id CHAR(36) NOT NULL,
    request_origin VARCHAR(32) NOT NULL,
    transcript_surface VARCHAR(32) NULL,
    root_work_class VARCHAR(32) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (request_id),
    KEY idx_requests_owner_root (owner_user_id, root_request_id),
    KEY idx_requests_agent_created (agent_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='请求因果链';

CREATE TABLE IF NOT EXISTS runtime_messages (
    message_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL COMMENT '归属',
    session_id VARCHAR(128) NOT NULL,
    agent_id CHAR(36) NOT NULL,
    request_id VARCHAR(128) NULL,
    run_id VARCHAR(128) NULL,
    event_seq BIGINT NULL COMMENT '落账事件',
    role VARCHAR(32) NOT NULL COMMENT 'user/assistant/system/tool',
    message_kind VARCHAR(32) NOT NULL COMMENT 'input/intermediate/final/report/note',
    author_label VARCHAR(128) NULL,
    body_text MEDIUMTEXT NULL COMMENT '正文，只存一份',
    content_blocks_json JSON NULL,
    provider_message_id VARCHAR(128) NULL,
    is_final TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否最终回复',
    visibility VARCHAR(32) NOT NULL COMMENT 'visible/hidden/internal',
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (message_id),
    KEY idx_messages_owner_session_created (owner_user_id, session_id, created_at),
    KEY idx_messages_agent_final (agent_id, is_final),
    KEY idx_messages_run (run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='消息正文 canonical';

CREATE TABLE IF NOT EXISTS runtime_events (
    event_seq BIGINT NOT NULL AUTO_INCREMENT COMMENT '全库水位线',
    event_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统',
    event_kind VARCHAR(32) NOT NULL COMMENT 'message/tool/llm/work/memory/system/audit',
    event_name VARCHAR(128) NOT NULL,
    visibility VARCHAR(32) NOT NULL COMMENT 'visible/hidden/internal',
    transcript_surface VARCHAR(32) NULL,
    session_id VARCHAR(128) NULL,
    agent_id CHAR(36) NULL,
    request_id VARCHAR(128) NULL,
    root_request_id VARCHAR(128) NULL,
    parent_request_id VARCHAR(128) NULL,
    message_id VARCHAR(128) NULL,
    parent_message_id VARCHAR(128) NULL,
    reply_to_message_id VARCHAR(128) NULL,
    source VARCHAR(32) NOT NULL COMMENT 'web/channel/background/scheduler/system',
    role VARCHAR(32) NULL,
    stream_lane VARCHAR(32) NULL,
    idempotency_key VARCHAR(128) NULL,
    payload_json JSON NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (event_seq),
    UNIQUE KEY uk_events_event_id (event_id),
    UNIQUE KEY uk_events_owner_idempotency (owner_user_id, idempotency_key),
    KEY idx_events_owner_session_seq (owner_user_id, session_id, event_seq),
    KEY idx_events_agent_seq (agent_id, event_seq),
    KEY idx_events_request_seq (request_id, event_seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='统一事件账本';

CREATE TABLE IF NOT EXISTS runtime_event_payload_fields (
    event_seq BIGINT NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    field_key VARCHAR(128) NOT NULL,
    field_value VARCHAR(512) NOT NULL,
    PRIMARY KEY (event_seq, field_key),
    KEY idx_event_fields_owner_key_value (owner_user_id, field_key, field_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='事件载荷字段派生投影';

CREATE TABLE IF NOT EXISTS runtime_outbox (
    outbox_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL,
    event_seq BIGINT NOT NULL,
    projection_kind VARCHAR(32) NOT NULL,
    state VARCHAR(32) NOT NULL COMMENT 'pending/delivered/dead',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NULL,
    delivered_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (outbox_id),
    KEY idx_outbox_state_next (state, next_attempt_at),
    KEY idx_outbox_event_seq (event_seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派生投影发件箱';

CREATE TABLE IF NOT EXISTS runtime_derived_backlog (
    backlog_id CHAR(36) NOT NULL COMMENT 'UUID',
    projection_kind VARCHAR(32) NOT NULL,
    watermark_event_seq BIGINT NOT NULL DEFAULT 0,
    lag_count INT NOT NULL DEFAULT 0,
    last_error TEXT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (backlog_id),
    UNIQUE KEY uk_derived_backlog_kind (projection_kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派生投影积压水位';

CREATE TABLE IF NOT EXISTS agent_context_item_fields (
    context_item_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    agent_id CHAR(36) NOT NULL,
    field_key VARCHAR(128) NOT NULL,
    field_value VARCHAR(512) NULL,
    PRIMARY KEY (context_item_id, field_key),
    KEY idx_context_fields_owner_key_value (owner_user_id, field_key, field_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='上下文条目字段派生投影';

CREATE TABLE IF NOT EXISTS agent_context_text_segments (
    segment_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    context_item_id CHAR(36) NOT NULL,
    segment_no INT NOT NULL,
    segment_text TEXT NULL,
    PRIMARY KEY (segment_id),
    UNIQUE KEY uk_context_segments_item_no (context_item_id, segment_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='上下文文本切段派生投影';

CREATE TABLE IF NOT EXISTS agent_context_item_resume_projection (
    agent_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    projection_json JSON NULL,
    last_event_seq BIGINT NOT NULL DEFAULT 0,
    projection_version INT NOT NULL DEFAULT 1,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (agent_id),
    KEY idx_resume_projection_owner (owner_user_id, agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='上下文恢复投影';

CREATE TABLE IF NOT EXISTS runtime_writer_epoch (
    epoch_key VARCHAR(64) NOT NULL,
    epoch_value BIGINT NOT NULL DEFAULT 0,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (epoch_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='写入纪元防旧进程';

CREATE TABLE IF NOT EXISTS runtime_maintenance_markers (
    marker_id CHAR(36) NOT NULL COMMENT 'UUID',
    marker_kind VARCHAR(32) NOT NULL,
    detail_json JSON NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (marker_id),
    KEY idx_maintenance_markers_kind_created (marker_kind, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='维护标记';
