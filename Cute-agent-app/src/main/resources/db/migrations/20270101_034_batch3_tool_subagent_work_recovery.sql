-- spec 034 第 3 批：工具拆分、子 Agent、工作项与恢复
-- 建 runtime_tool_calls/outputs/payloads、agent_subagent_spawns、runtime_llm_calls/
-- provider_state/reasoning、agent_token_usage、runtime_work_items、agent_message_mailbox、
-- agent_ancestors、agent_subagent_progress 三张、runtime_agent_todo_snapshots、
-- agent_recovery_owners、agent_restart_checkpoints、runtime_interactions 与 runtime_run_view。
-- 物理取消 ai_agent_dialogue_run / ai_agent_llm_invocation / ai_agent_tool_invocation /
-- ai_agent_background_task / ai_agent_session_inbox / ai_agent_session_todo / session_state /
-- ai_agent_plan_approval / ai_agent_user_question / ai_agent_desktop_control 与六张
-- ai_agent_tool_output_*（canvas_publish、code_interpreter 直接删除不迁移，其余四类迁 typed payload）。
-- 未上生产：历史会话丢弃，不回填。ID 沿现行账本：legacy_id 为数值主键供既有 FK 引用，
-- canonical UUID 列并存；data-model 未覆盖的现行功能字段暂留扩展列（沿第 1 批先例），后续批次迁出。

CREATE TABLE IF NOT EXISTS runtime_tool_calls (
    legacy_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数值主键，既有 tool_invocation_id 引用',
    tool_call_uuid CHAR(36) NOT NULL COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，run 结算时回填',
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL,
    run_id BIGINT NOT NULL COMMENT '所属 run legacy_id',
    run_uid VARCHAR(128) NULL,
    llm_call_id BIGINT NULL COMMENT '来源 LLM legacy_id',
    provider_call_id VARCHAR(128) NOT NULL COMMENT '模型返回 toolCallId',
    parent_tool_call_id VARCHAR(128) NULL,
    sub_agent_id VARCHAR(64) NULL,
    sub_agent_type VARCHAR(64) NULL,
    sub_agent_description VARCHAR(256) NULL,
    child_session_id VARCHAR(128) NULL,
    child_request_id VARCHAR(128) NULL,
    dispatch_index INT NOT NULL DEFAULT 0,
    agent_name VARCHAR(32) NULL,
    step_no INT NULL,
    tool_name VARCHAR(128) NOT NULL,
    tool_provider VARCHAR(64) NULL,
    arguments_json JSON NULL COMMENT '工具入参',
    status VARCHAR(32) NOT NULL DEFAULT 'running' COMMENT 'running/success/failed/timeout',
    status_code TINYINT NOT NULL DEFAULT 0 COMMENT '0=RUNNING,1=SUCCESS,2=FAILED,3=TIMEOUT',
    error_msg TEXT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    duration_ms BIGINT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_tool_calls_uuid (tool_call_uuid),
    UNIQUE KEY uk_tool_calls_run_provider (run_id, provider_call_id),
    UNIQUE KEY uk_tool_calls_llm_dispatch (llm_call_id, dispatch_index),
    KEY idx_tool_calls_owner_agent_started (owner_user_id, agent_id, started_at),
    KEY idx_tool_calls_parent (run_id, parent_tool_call_id, deleted),
    KEY idx_tool_calls_child_session (child_session_id, deleted),
    KEY idx_tool_calls_name (tool_name, deleted, create_time DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具调用 canonical（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_tool_outputs (
    tool_output_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL,
    tool_call_id VARCHAR(128) NOT NULL COMMENT 'provider toolCallId',
    tool_call_legacy_id BIGINT NOT NULL COMMENT 'runtime_tool_calls.legacy_id',
    status VARCHAR(32) NOT NULL DEFAULT 'running',
    status_code TINYINT NOT NULL DEFAULT 0,
    output_text MEDIUMTEXT NULL COMMENT '工具完整结果',
    model_content_json LONGTEXT NULL COMMENT '模型可见内容块 JSON',
    error_text TEXT NULL,
    structured_output_type VARCHAR(32) NULL COMMENT 'data_analysis/deep_search/image_generation/multimodal_agent',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (tool_output_id),
    UNIQUE KEY uk_tool_outputs_call (tool_call_legacy_id),
    KEY idx_tool_outputs_owner (owner_user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具输出 canonical（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_tool_output_payloads (
    payload_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL,
    tool_output_id VARCHAR(128) NULL,
    tool_invocation_id BIGINT NULL COMMENT 'runtime_tool_calls.legacy_id',
    run_id BIGINT NULL,
    request_id VARCHAR(128) NULL,
    session_id VARCHAR(128) NULL,
    tool_call_id VARCHAR(128) NULL,
    payload_type VARCHAR(32) NOT NULL COMMENT 'data_analysis/deep_search/image_generation/multimodal_agent',
    schema_version INT NOT NULL DEFAULT 1,
    payload_json JSON NULL COMMENT 'typed payload 全字段',
    resource_id CHAR(36) NULL,
    status_code TINYINT NOT NULL DEFAULT 0,
    error_msg TEXT NULL,
    request_source VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (payload_id),
    UNIQUE KEY uk_payloads_invocation_type (tool_invocation_id, payload_type),
    KEY idx_payloads_output_type (tool_output_id, payload_type),
    KEY idx_payloads_session (session_id, payload_type, created_at),
    KEY idx_payloads_owner (owner_user_id, payload_type, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='结构化工具输出 typed payload（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_subagent_spawns (
    spawn_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL,
    parent_agent_id VARCHAR(128) NOT NULL,
    child_agent_id VARCHAR(128) NOT NULL,
    parent_session_id VARCHAR(128) NOT NULL,
    child_session_id VARCHAR(128) NOT NULL,
    parent_request_id VARCHAR(128) NULL,
    child_request_id VARCHAR(128) NULL,
    spawn_tool_call_id VARCHAR(128) NULL,
    agent_type VARCHAR(64) NULL,
    prompt_text MEDIUMTEXT NULL COMMENT '任务简报',
    status VARCHAR(32) NOT NULL DEFAULT 'running' COMMENT 'running/completed/failed/cancelled',
    run_no INT NOT NULL DEFAULT 1 COMMENT '唤醒轮次编号，旧报告不可变',
    approval_reuse_from_run_no INT NULL COMMENT '沿用审批的轮次，唤醒不重复弹卡',
    final_response_message_id VARCHAR(128) NULL,
    final_response_text MEDIUMTEXT NULL COMMENT '本轮报告快照',
    handoff_state_json JSON NULL,
    seen_at DATETIME(3) NULL,
    completed_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (spawn_id),
    UNIQUE KEY uk_spawns_child_run (child_agent_id, run_no),
    KEY idx_spawns_owner_parent_status (owner_user_id, parent_agent_id, status),
    KEY idx_spawns_parent_session (parent_session_id, created_at),
    KEY idx_spawns_child_session (child_session_id, run_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='子 Agent 派发与唤醒轮次（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_llm_calls (
    legacy_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数值主键，既有 llm_invocation_id 引用',
    llm_call_uuid CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL,
    work_id VARCHAR(128) NULL,
    run_id BIGINT NOT NULL COMMENT '所属 run legacy_id',
    invocation_seq INT NOT NULL DEFAULT 0,
    retry_attempt INT NOT NULL DEFAULT 1,
    retry_of_llm_call_id BIGINT NULL,
    agent_name VARCHAR(32) NULL,
    step_no INT NULL,
    call_kind VARCHAR(32) NOT NULL DEFAULT 'ask',
    streaming TINYINT(1) NOT NULL DEFAULT 0,
    model_name VARCHAR(128) NULL,
    response_text MEDIUMTEXT NULL,
    response_message_id VARCHAR(128) NULL,
    context_first_seq BIGINT NULL,
    context_last_seq BIGINT NULL,
    tool_call_count INT NOT NULL DEFAULT 0,
    finish_reason VARCHAR(64) NULL,
    failure_code VARCHAR(64) NULL,
    failure_stage VARCHAR(32) NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'running',
    status_code TINYINT NOT NULL DEFAULT 0,
    error_text TEXT NULL,
    started_at DATETIME(3) NULL,
    first_token_at DATETIME(3) NULL,
    last_chunk_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    chunk_count INT NULL,
    stream_completed TINYINT(1) NULL,
    tool_call_started TINYINT(1) NULL,
    partial_arguments_length INT NULL,
    duration_ms BIGINT NULL,
    message_count INT NULL,
    tool_count INT NULL,
    cache_status VARCHAR(32) NULL,
    cache_risk_flags VARCHAR(256) NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_llm_calls_uuid (llm_call_uuid),
    KEY idx_llm_calls_owner_agent_started (owner_user_id, agent_id, started_at),
    KEY idx_llm_calls_run_seq (run_id, invocation_seq),
    KEY idx_llm_calls_run_deleted (run_id, deleted, legacy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM 调用 canonical（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_llm_provider_state (
    llm_call_id BIGINT NOT NULL COMMENT 'runtime_llm_calls.legacy_id，敏感不进通用读面',
    owner_user_id VARCHAR(64) NULL,
    provider_name VARCHAR(64) NULL,
    provider_request_id VARCHAR(128) NULL,
    system_fingerprint VARCHAR(128) NULL,
    provider_state_json JSON NULL,
    expires_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (llm_call_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM provider 续接状态，隔离（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_llm_reasoning (
    llm_call_id BIGINT NOT NULL COMMENT 'runtime_llm_calls.legacy_id，隔离长期存',
    owner_user_id VARCHAR(64) NULL,
    reasoning_text MEDIUMTEXT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (llm_call_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM 推理原文，隔离不进 search/timeline/ledger_sql（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_token_usage (
    usage_id CHAR(36) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL,
    agent_id VARCHAR(128) NULL,
    session_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL,
    run_id BIGINT NULL,
    llm_call_id BIGINT NULL,
    message_id VARCHAR(128) NULL,
    prompt_tokens INT NOT NULL DEFAULT 0,
    completion_tokens INT NOT NULL DEFAULT 0,
    total_tokens INT NOT NULL DEFAULT 0,
    cache_read_tokens INT NOT NULL DEFAULT 0,
    cache_write_tokens INT NULL,
    reasoning_tokens INT NULL,
    audio_tokens INT NOT NULL DEFAULT 0,
    image_tokens INT NOT NULL DEFAULT 0,
    prompt_audio_tokens INT NULL,
    prompt_image_tokens INT NULL,
    completion_audio_tokens INT NULL,
    prompt_text_tokens INT NULL,
    completion_text_tokens INT NULL,
    est_total_tokens INT NULL,
    est_system_tokens INT NULL,
    est_message_tokens INT NULL,
    est_tool_tokens INT NULL,
    context_breakdown_json JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (usage_id),
    UNIQUE KEY uk_token_usage_llm (llm_call_id),
    KEY idx_token_usage_owner_agent_created (owner_user_id, agent_id, created_at),
    KEY idx_token_usage_run (run_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='token 用量（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_work_items (
    work_id VARCHAR(128) NOT NULL COMMENT 'run_uid / task_id 等稳定标识',
    legacy_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数值主键，run 既有 id 引用',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统',
    parent_work_id VARCHAR(128) NULL,
    root_work_id VARCHAR(128) NULL,
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL,
    run_uid VARCHAR(128) NULL,
    source VARCHAR(32) NOT NULL DEFAULT 'web',
    work_class VARCHAR(32) NOT NULL COMMENT 'run/background/memory_capture/delivery/probe/translation/todo/scheduled',
    state VARCHAR(32) NOT NULL DEFAULT 'queued' COMMENT 'queued/running/waiting/completed/failed/cancelled 或后台任务状态',
    phase VARCHAR(64) NULL,
    priority INT NOT NULL DEFAULT 0,
    preemptibility VARCHAR(32) NOT NULL DEFAULT 'none',
    deadline_at DATETIME(3) NULL,
    heartbeat_at DATETIME(3) NULL COMMENT '心跳在 work item，看门狗读此',
    lease_owner VARCHAR(128) NULL,
    lease_until DATETIME(3) NULL,
    retry_policy_json JSON NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NULL,
    terminal_reason VARCHAR(255) NULL,
    terminal_detail TEXT NULL,
    diagnostic_json JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    terminalized_at DATETIME(3) NULL,
    -- run 扩展列（现行功能字段，后续批次迁出）
    turn_id VARCHAR(64) NULL,
    client_command_id VARCHAR(64) NULL,
    entry_agent VARCHAR(32) NULL,
    boot_id VARCHAR(64) NULL,
    trigger_source VARCHAR(64) NULL,
    turn_origin VARCHAR(32) NULL,
    turn_origin_meta_json JSON NULL,
    status_code TINYINT NULL COMMENT 'run 状态码 0..5',
    query_text MEDIUMTEXT NULL,
    final_summary_text MEDIUMTEXT NULL,
    llm_call_count INT NOT NULL DEFAULT 0,
    tool_call_count INT NOT NULL DEFAULT 0,
    artifact_count INT NOT NULL DEFAULT 0,
    prompt_tokens_total INT NOT NULL DEFAULT 0,
    completion_tokens_total INT NOT NULL DEFAULT 0,
    total_tokens_total INT NOT NULL DEFAULT 0,
    error_code VARCHAR(64) NULL,
    error_msg TEXT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    duration_ms BIGINT NULL,
    -- background 扩展列
    task_id VARCHAR(128) NULL,
    task_type VARCHAR(64) NULL,
    description VARCHAR(1024) NULL,
    command TEXT NULL,
    agent_type VARCHAR(64) NULL,
    child_session_id VARCHAR(128) NULL,
    child_request_id VARCHAR(128) NULL,
    parent_session_id VARCHAR(128) NULL,
    parent_request_id VARCHAR(128) NULL,
    parent_tool_use_id VARCHAR(128) NULL,
    parent_agent_id VARCHAR(128) NULL,
    owner_agent_id VARCHAR(128) NULL,
    root_session_id VARCHAR(128) NULL,
    delegation_depth INT NULL,
    execution_mode VARCHAR(32) NULL,
    closing_turn_count INT NULL,
    prompt_text MEDIUMTEXT NULL,
    output_text MEDIUMTEXT NULL,
    total_tool_use_count INT NULL,
    total_duration_ms BIGINT NULL,
    total_tokens INT NULL,
    started_at_ms BIGINT NULL,
    ended_at_ms BIGINT NULL,
    notified TINYINT(1) NOT NULL DEFAULT 0,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (work_id),
    UNIQUE KEY uk_work_items_legacy (legacy_id),
    UNIQUE KEY uk_work_items_run_request (work_class, request_id),
    UNIQUE KEY uk_work_items_session_command (session_id, client_command_id),
    UNIQUE KEY uk_work_items_session_task (session_id, task_id, deleted),
    KEY idx_work_items_owner_state_priority (owner_user_id, state, priority),
    KEY idx_work_items_agent_state (agent_id, state),
    KEY idx_work_items_lease_until (lease_until),
    KEY idx_work_items_root (root_work_id),
    KEY idx_work_items_session_created (session_id, work_class, deleted, created_at, legacy_id),
    KEY idx_work_items_parent_session (parent_session_id, work_class, deleted),
    KEY idx_work_items_child_session (child_session_id, work_class, state, deleted),
    KEY idx_work_items_heartbeat (work_class, state, heartbeat_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='统一工作项 run/background（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_message_mailbox (
    legacy_id BIGINT NOT NULL AUTO_INCREMENT,
    submission_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    session_id VARCHAR(128) NOT NULL,
    agent_id VARCHAR(128) NULL,
    accepted_ordinal BIGINT NOT NULL DEFAULT 0,
    conversation_epoch INT NOT NULL DEFAULT 0,
    submission_kind VARCHAR(32) NOT NULL COMMENT 'user/channel/background_result/scheduled/guidance/cancel 或现行 kind',
    routing_scope VARCHAR(32) NOT NULL DEFAULT 'session' COMMENT '现行 visibility',
    state VARCHAR(32) NOT NULL DEFAULT 'queued',
    idempotency_key VARCHAR(128) NOT NULL,
    payload_json MEDIUMTEXT NULL,
    stream_owner_message_id VARCHAR(128) NULL,
    transcript_event_seq BIGINT NULL,
    accepted_at DATETIME(3) NULL,
    attached_at DATETIME(3) NULL,
    terminalized_at DATETIME(3) NULL,
    source_run_id VARCHAR(128) NULL,
    claimed_by_run_id VARCHAR(128) NULL,
    lease_until_ms BIGINT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at_ms BIGINT NULL,
    last_attempt_at_ms BIGINT NULL,
    last_error_code VARCHAR(64) NULL,
    last_error_msg VARCHAR(1024) NULL,
    created_at_ms BIGINT NULL,
    delivered_at_ms BIGINT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_mailbox_submission (submission_id),
    UNIQUE KEY uk_mailbox_idempotency (session_id, idempotency_key, deleted),
    KEY idx_mailbox_agent_state_ordinal (agent_id, state, accepted_ordinal),
    KEY idx_mailbox_session_state (session_id, state, deleted, created_at_ms, legacy_id),
    KEY idx_mailbox_owner_idem (owner_user_id, idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='入站提交邮箱 inbox/guidance（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_ancestors (
    agent_id VARCHAR(128) NOT NULL COMMENT '后代',
    ancestor_agent_id VARCHAR(128) NOT NULL COMMENT '祖先',
    owner_user_id VARCHAR(64) NULL,
    distance INT NOT NULL COMMENT '父为 1',
    PRIMARY KEY (agent_id, ancestor_agent_id),
    KEY idx_ancestors_ancestor_distance (ancestor_agent_id, distance),
    KEY idx_ancestors_owner_ancestor (owner_user_id, ancestor_agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='子 Agent 祖先闭包，整树取消/子树范围（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_subagent_progress (
    child_agent_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    parent_agent_id VARCHAR(128) NULL,
    parent_session_id VARCHAR(128) NULL,
    child_session_id VARCHAR(128) NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'running',
    current_step VARCHAR(255) NULL,
    last_tool_name VARCHAR(128) NULL,
    last_event_seq BIGINT NOT NULL DEFAULT 0,
    run_no INT NOT NULL DEFAULT 1,
    started_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (child_agent_id),
    KEY idx_progress_parent (parent_agent_id, status),
    KEY idx_progress_owner (owner_user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='子 Agent 进度投影（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_subagent_progress_message_events (
    progress_event_id CHAR(36) NOT NULL,
    child_agent_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    event_seq BIGINT NOT NULL DEFAULT 0,
    message_id VARCHAR(128) NULL,
    summary_text VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (progress_event_id),
    KEY idx_progress_msg_child_seq (child_agent_id, event_seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='子 Agent 进度消息事件（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_subagent_progress_tool_events (
    progress_event_id CHAR(36) NOT NULL,
    child_agent_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    event_seq BIGINT NOT NULL DEFAULT 0,
    tool_call_id VARCHAR(128) NULL,
    tool_name VARCHAR(128) NULL,
    status VARCHAR(32) NULL,
    duration_ms INT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (progress_event_id),
    KEY idx_progress_tool_child_seq (child_agent_id, event_seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='子 Agent 进度工具事件（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_agent_todo_snapshots (
    snapshot_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    agent_id VARCHAR(128) NOT NULL COMMENT '会话 Agent 标识，沿 session_id',
    session_id VARCHAR(128) NOT NULL,
    snapshot_no INT NOT NULL,
    todo_json JSON NOT NULL COMMENT '待办数组快照',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (snapshot_id),
    UNIQUE KEY uk_todo_snapshots_agent_no (agent_id, snapshot_no),
    KEY idx_todo_snapshots_session (session_id, snapshot_no DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='待办快照（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_recovery_owners (
    recovery_owner_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    recovery_class VARCHAR(32) NOT NULL DEFAULT 'run',
    agent_id VARCHAR(128) NOT NULL,
    session_id VARCHAR(128) NULL,
    message_id VARCHAR(128) NULL,
    generation INT NOT NULL DEFAULT 1 COMMENT 'recovery generation，旧代际不接管',
    boot_id VARCHAR(64) NULL,
    active_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    terminal_at DATETIME(3) NULL,
    terminal_status VARCHAR(32) NULL,
    PRIMARY KEY (recovery_owner_id),
    KEY idx_recovery_owner_agent_gen (owner_user_id, agent_id, generation),
    KEY idx_recovery_agent_active (agent_id, terminal_at, generation)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='恢复所有权（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS agent_restart_checkpoints (
    checkpoint_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    agent_id VARCHAR(128) NOT NULL,
    session_id VARCHAR(128) NULL,
    mode VARCHAR(64) NOT NULL COMMENT '检查点种类 / session_state kind',
    payload_json JSON NULL,
    execution_config_json JSON NULL,
    version BIGINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (checkpoint_id),
    UNIQUE KEY uk_restart_checkpoint_session_mode (session_id, mode),
    KEY idx_restart_checkpoint_agent_created (agent_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='重启检查点，承接 session_state（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_interactions (
    legacy_id BIGINT NOT NULL AUTO_INCREMENT,
    interaction_id VARCHAR(128) NOT NULL COMMENT 'approval/question/control 对外 ID',
    owner_user_id VARCHAR(64) NULL,
    session_id VARCHAR(128) NOT NULL,
    agent_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL COMMENT 'source_request_id',
    work_id VARCHAR(128) NULL,
    kind VARCHAR(32) NOT NULL COMMENT 'plan_approval/user_question/desktop_control',
    state VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT '现行状态机原样保留',
    prompt_message_id VARCHAR(128) NULL,
    response_message_id VARCHAR(128) NULL,
    payload_json JSON NULL,
    result_json JSON NULL,
    resume_context_seq BIGINT NULL,
    expires_at DATETIME(3) NULL,
    source_run_id BIGINT NULL,
    tool_invocation_id BIGINT NULL,
    tool_call_id VARCHAR(128) NULL,
    resume_request_id VARCHAR(128) NULL,
    resume_context_json JSON NULL,
    questions_json JSON NULL,
    answers_json JSON NULL,
    plan_content MEDIUMTEXT NULL,
    plan_file_path VARCHAR(1024) NULL,
    decision_json JSON NULL,
    owner_key VARCHAR(128) NULL,
    reason VARCHAR(1024) NULL,
    stream_url VARCHAR(2048) NULL,
    hold_until DOUBLE NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_interactions_id (interaction_id, deleted),
    UNIQUE KEY uk_interactions_resume (resume_request_id, deleted),
    KEY idx_interactions_owner_session_state (owner_user_id, session_id, state),
    KEY idx_interactions_agent_state (agent_id, state),
    KEY idx_interactions_kind_session_state (kind, session_id, state, deleted, create_time DESC),
    KEY idx_interactions_source_request (request_id, deleted),
    UNIQUE KEY uk_interactions_open_only ((CASE WHEN kind = 'user_question' AND deleted = 0 AND state IN ('PENDING', 'RESUME_PENDING', 'RESUMING') THEN CONCAT(kind, ':', session_id) ELSE NULL END))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='HITL 三合一 interactions（spec 034 第3批）';

CREATE OR REPLACE VIEW runtime_run_view AS
SELECT w.legacy_id AS id, w.work_id AS run_uid, w.request_id, w.turn_id,
       w.session_id, w.owner_user_id AS user_id, w.entry_agent, w.boot_id,
       w.heartbeat_at, w.trigger_source, w.turn_origin, w.turn_origin_meta_json,
       w.status_code AS status, w.state, w.query_text, w.final_summary_text,
       w.llm_call_count, w.tool_call_count, w.artifact_count,
       COALESCE(u.prompt_tokens, w.prompt_tokens_total) AS prompt_tokens_total,
       COALESCE(u.completion_tokens, w.completion_tokens_total) AS completion_tokens_total,
       COALESCE(u.total_tokens, w.total_tokens_total) AS total_tokens_total,
       w.error_code, w.error_msg, w.started_at, w.finished_at, w.duration_ms,
       w.created_at AS create_time, w.updated_at AS update_time, w.deleted
FROM runtime_work_items w
LEFT JOIN (
    SELECT run_id, SUM(prompt_tokens) AS prompt_tokens,
           SUM(completion_tokens) AS completion_tokens, SUM(total_tokens) AS total_tokens
    FROM agent_token_usage GROUP BY run_id
) u ON u.run_id = w.legacy_id
WHERE w.work_class = 'run';

DROP TABLE IF EXISTS ai_agent_tool_output_canvas_publish;
DROP TABLE IF EXISTS ai_agent_tool_output_code_interpreter;
DROP TABLE IF EXISTS ai_agent_tool_output_data_analysis;
DROP TABLE IF EXISTS ai_agent_tool_output_deep_search;
DROP TABLE IF EXISTS ai_agent_tool_output_image_generation;
DROP TABLE IF EXISTS ai_agent_tool_output_multimodal_agent;
DROP TABLE IF EXISTS ai_agent_plan_approval;
DROP TABLE IF EXISTS ai_agent_user_question;
DROP TABLE IF EXISTS ai_agent_desktop_control;
DROP TABLE IF EXISTS ai_agent_session_todo;
DROP TABLE IF EXISTS ai_agent_background_task;
DROP TABLE IF EXISTS ai_agent_session_inbox;
DROP TABLE IF EXISTS session_state;
DROP TABLE IF EXISTS ai_agent_tool_invocation;
DROP TABLE IF EXISTS ai_agent_llm_invocation;
DROP TABLE IF EXISTS ai_agent_dialogue_run;
