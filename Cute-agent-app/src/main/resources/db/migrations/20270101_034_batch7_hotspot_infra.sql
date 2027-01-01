-- spec 034 第 7 批：热点基础设施抽离
-- 已有旧表的开发库手动执行本迁移：先建通用表/补扩展列，再搬数据后删热点私有基础设施表。
-- 全新库走 schema.sql + data.sql，不要跑本迁移。
-- 热点全局数据 owner 为空表示系统；信源配置保留（hotspot_source 第8批迁 ingest_sources），
-- 文章从切换日起向前抓、不回填。legacy 数值主键 + canonical UUID 并存，现行功能字段用扩展列承接。

-- spec 034 第 7 批：scheduler / preferences / feed 预算与反馈 / 派生版本
-- 热点全局数据 owner 为空表示系统；现行功能字段用扩展列承接（沿前几批先例）。
CREATE TABLE IF NOT EXISTS scheduler_jobs (
    job_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统任务',
    job_name VARCHAR(128) NOT NULL,
    job_kind VARCHAR(32) NOT NULL COMMENT 'queue/cron/manual',
    cron_expr VARCHAR(128) NULL,
    timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai',
    payload_json JSON NULL,
    delivery_target_id CHAR(36) NULL,
    next_run_at DATETIME(3) NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'active',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (job_id),
    UNIQUE KEY uk_scheduler_jobs_owner_name (owner_user_id, job_name),
    KEY idx_scheduler_jobs_status_next (status, next_run_at),
    KEY idx_scheduler_jobs_owner_kind (owner_user_id, job_kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='调度定义（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS scheduler_job_runs (
    job_run_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    job_id CHAR(36) NULL COMMENT 'scheduler_jobs.job_id',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统',
    work_id VARCHAR(128) NULL COMMENT 'runtime_work_items.work_id',
    scheduled_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'running',
    error_text TEXT NULL,
    -- 热点扩展列：job_run 与 fetch_run 共用本表，run_kind 由 source_id 派生
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    job VARCHAR(64) NULL COMMENT '扩展列：定时任务名',
    detail JSON NULL COMMENT '扩展列：运行详情',
    error TEXT NULL COMMENT '扩展列：错误',
    source_id VARCHAR(128) NULL COMMENT '扩展列：抓取信源',
    found_count INT NOT NULL DEFAULT 0 COMMENT '扩展列：发现数',
    new_count INT NOT NULL DEFAULT 0 COMMENT '扩展列：新增数',
    run_kind VARCHAR(16) GENERATED ALWAYS AS (CASE WHEN source_id IS NOT NULL THEN 'fetch' ELSE 'job' END) STORED COMMENT 'job/fetch',
    PRIMARY KEY (job_run_id),
    UNIQUE KEY uk_scheduler_job_runs_legacy (id),
    KEY idx_scheduler_job_runs_job (job, started_at DESC),
    KEY idx_scheduler_job_runs_source (source_id, started_at DESC),
    KEY idx_scheduler_job_runs_kind_started (run_kind, started_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='调度运行记录（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS scheduler_cron_mutations (
    mutation_id CHAR(36) NOT NULL DEFAULT (UUID()),
    job_id CHAR(36) NOT NULL,
    owner_user_id VARCHAR(64) NULL,
    mutation_kind VARCHAR(32) NOT NULL,
    before_json JSON NULL,
    after_json JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (mutation_id),
    KEY idx_scheduler_cron_mutations_job (job_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='cron 变更审计（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS scheduler_scheduled_resume_registrations (
    registration_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NOT NULL,
    agent_id CHAR(36) NOT NULL,
    resume_at DATETIME(3) NOT NULL,
    payload_json JSON NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'pending',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (registration_id),
    KEY idx_scheduler_resume_status_at (status, resume_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='定时唤醒登记（spec 034 第7批，只建结构）';

CREATE TABLE IF NOT EXISTS scheduler_scheduled_resume_state (
    registration_id CHAR(36) NOT NULL,
    state VARCHAR(32) NOT NULL DEFAULT 'pending',
    last_attempt_at DATETIME(3) NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (registration_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='定时唤醒状态（spec 034 第7批，只建结构）';

CREATE TABLE IF NOT EXISTS scheduler_terminal_signals (
    signal_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL,
    work_id VARCHAR(128) NOT NULL COMMENT 'runtime_work_items.work_id 或 legacy 标识',
    signal_kind VARCHAR(32) NOT NULL COMMENT 'completed/failed/dead',
    delivered_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (signal_id),
    UNIQUE KEY uk_scheduler_terminal_work_kind (work_id, signal_kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='终态信号防重复（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS scheduler_delivery_targets (
    target_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统',
    target_kind VARCHAR(32) NOT NULL DEFAULT '',
    target_config_json JSON NULL,
    secret_ref VARCHAR(255) NULL COMMENT '密钥引用，不存明文',
    status VARCHAR(32) NOT NULL DEFAULT 'disabled',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    -- 热点扩展列（原 hotspot_notify_target）
    `key` VARCHAR(64) NULL COMMENT '扩展列：目标键',
    purpose VARCHAR(16) NULL COMMENT '扩展列：用途',
    kind VARCHAR(32) NULL COMMENT '扩展列：渠道类型',
    enabled TINYINT(1) NOT NULL DEFAULT 0 COMMENT '扩展列：启用',
    enabled_at DATETIME(3) NULL COMMENT '扩展列：启用时间',
    config_ref VARCHAR(255) NULL COMMENT '扩展列：配置引用',
    note TEXT NULL COMMENT '扩展列：备注',
    PRIMARY KEY (target_id),
    UNIQUE KEY uk_scheduler_delivery_targets_key (`key`),
    KEY idx_scheduler_delivery_targets_purpose (purpose, kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='投递目标（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS user_preferences (
    preference_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统默认',
    preference_key VARCHAR(128) NOT NULL DEFAULT '',
    preference_value_json JSON NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    -- 热点扩展列（原 hotspot_setting / hotspot_discovery_push_state）
    preference_scope VARCHAR(32) NOT NULL DEFAULT 'hotspot_setting' COMMENT '扩展列：设置域',
    `key` VARCHAR(128) NULL COMMENT '扩展列：设置键',
    `value` JSON NULL COMMENT '扩展列：设置值',
    updated_by VARCHAR(128) NULL COMMENT '扩展列：更新人',
    PRIMARY KEY (preference_id),
    UNIQUE KEY uk_user_preferences_owner_key (owner_user_id, preference_key),
    UNIQUE KEY uk_user_preferences_scope_key (preference_scope, `key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='设置统一落点（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS feed_budgets (
    budget_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统',
    budget_key VARCHAR(128) NOT NULL DEFAULT '',
    limit_amount DECIMAL(12,4) NOT NULL DEFAULT 0,
    used_amount DECIMAL(12,4) NOT NULL DEFAULT 0,
    period_key VARCHAR(32) NOT NULL DEFAULT 'hotspot',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    -- 热点扩展列（原 hotspot_budget）
    service VARCHAR(64) NULL COMMENT '扩展列：服务名',
    per_minute INT NOT NULL DEFAULT 0 COMMENT '扩展列：每分钟上限',
    per_hour INT NOT NULL DEFAULT 0 COMMENT '扩展列：每小时上限',
    per_day INT NOT NULL DEFAULT 0 COMMENT '扩展列：每天上限',
    note TEXT NULL COMMENT '扩展列：备注',
    PRIMARY KEY (budget_id),
    UNIQUE KEY uk_feed_budgets_key_period (budget_key, period_key),
    UNIQUE KEY uk_feed_budgets_service (service)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='feed 预算（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS runtime_derived_versions (
    version_key VARCHAR(128) NOT NULL,
    version_value VARCHAR(64) NOT NULL DEFAULT '0',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    -- 热点扩展列（原 hotspot_cache_version）
    scope VARCHAR(64) NULL COMMENT '扩展列：缓存作用域',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '扩展列：版本号',
    PRIMARY KEY (version_key),
    UNIQUE KEY uk_derived_versions_scope (scope)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派生版本（spec 034 第7批）';

INSERT IGNORE INTO runtime_derived_versions (version_key, version_value, scope, version) VALUES
    ('all', '0', 'all', 0), ('lists', '0', 'lists', 0), ('stories', '0', 'stories', 0),
    ('reports', '0', 'reports', 0), ('sources', '0', 'sources', 0),
    ('settings', '0', 'settings', 0), ('report_candidates', '0', 'report_candidates', 0);

CREATE TABLE IF NOT EXISTS feed_interactions (
    interaction_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL COMMENT '反馈用户，匿名反馈为空',
    target_key VARCHAR(128) NULL,
    interaction_kind VARCHAR(32) NOT NULL DEFAULT 'feedback',
    payload_json JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- 热点扩展列（原 hotspot_feedback）
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    content TEXT NULL COMMENT '扩展列：反馈内容',
    email VARCHAR(255) NULL COMMENT '扩展列：邮箱',
    page_url VARCHAR(2048) NULL COMMENT '扩展列：页面',
    surface_id VARCHAR(128) NULL COMMENT '扩展列：入口',
    kind VARCHAR(32) NULL COMMENT '扩展列：类别',
    idea TEXT NULL COMMENT '扩展列：想法',
    screenshot_key VARCHAR(255) NULL COMMENT '扩展列：截图键',
    source_hash CHAR(64) NULL COMMENT '扩展列：来源摘要',
    status VARCHAR(16) NOT NULL DEFAULT 'new' COMMENT '扩展列：处理状态',
    note TEXT NULL COMMENT '扩展列：备注',
    forwarded_at DATETIME(3) NULL COMMENT '扩展列：转发时间',
    forward_error TEXT NULL COMMENT '扩展列：转发错误',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (interaction_id),
    UNIQUE KEY uk_feed_interactions_legacy (id),
    KEY idx_feed_interactions_target (target_key, created_at),
    KEY idx_feed_interactions_surface (surface_id, status),
    KEY idx_feed_interactions_created (created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='feed 互动与反馈（spec 034 第7批）';

CREATE TABLE IF NOT EXISTS feed_interaction_restrictions (
    restriction_id CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL COMMENT '匿名反馈以 source_hash 为身份，owner 为空',
    restriction_kind VARCHAR(32) NOT NULL DEFAULT 'feedback_ban',
    reason TEXT NULL,
    expires_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- 热点扩展列（原 hotspot_feedback_ban）
    source_hash CHAR(64) NULL COMMENT '扩展列：来源摘要',
    created_by VARCHAR(128) NULL COMMENT '扩展列：创建人',
    PRIMARY KEY (restriction_id),
    UNIQUE KEY uk_feed_interaction_restrictions_source (source_hash),
    KEY idx_feed_interaction_restrictions_owner (owner_user_id, restriction_kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='feed 互动限制（spec 034 第7批）';

-- 已有通用表（全新热点测试库在此建齐；已有库为 no-op 后走下方幂等补列）
CREATE TABLE IF NOT EXISTS runtime_events (
    event_seq BIGINT NOT NULL AUTO_INCREMENT COMMENT '全库水位线',
    event_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统',
    event_kind VARCHAR(32) NOT NULL DEFAULT 'system' COMMENT 'message/tool/llm/work/memory/system/audit',
    event_name VARCHAR(128) NOT NULL DEFAULT '',
    visibility VARCHAR(32) NOT NULL DEFAULT 'internal' COMMENT 'visible/hidden/internal',
    transcript_surface VARCHAR(32) NULL,
    session_id VARCHAR(128) NULL,
    agent_id CHAR(36) NULL,
    request_id VARCHAR(128) NULL,
    root_request_id VARCHAR(128) NULL,
    parent_request_id VARCHAR(128) NULL,
    message_id VARCHAR(128) NULL,
    parent_message_id VARCHAR(128) NULL,
    reply_to_message_id VARCHAR(128) NULL,
    source VARCHAR(32) NOT NULL DEFAULT 'system' COMMENT 'web/channel/background/scheduler/system',
    role VARCHAR(32) NULL,
    stream_lane VARCHAR(32) NULL,
    idempotency_key VARCHAR(128) NULL,
    payload_json JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- spec 034 第7批热点扩展列
    actor VARCHAR(128) NULL COMMENT '扩展列：审计操作者',
    action VARCHAR(64) NULL COMMENT '扩展列：审计动作',
    subject VARCHAR(255) NULL COMMENT '扩展列：审计主题',
    reason TEXT NULL COMMENT '扩展列：审计原因',
    `before` JSON NULL COMMENT '扩展列：变更前',
    `after` JSON NULL COMMENT '扩展列：变更后',
    PRIMARY KEY (event_seq),
    UNIQUE KEY uk_events_event_id (event_id),
    UNIQUE KEY uk_events_owner_idempotency (owner_user_id, idempotency_key),
    KEY idx_events_owner_session_seq (owner_user_id, session_id, event_seq),
    KEY idx_events_agent_seq (agent_id, event_seq),
    KEY idx_events_request_seq (request_id, event_seq),
    KEY idx_events_audit_subject (subject, event_seq DESC),
    KEY idx_events_kind_created (event_kind, created_at DESC, action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='统一事件账本';

CREATE TABLE IF NOT EXISTS runtime_outbox (
    outbox_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL,
    event_seq BIGINT NULL COMMENT '投递类 outbox 无事件序号',
    projection_kind VARCHAR(32) NOT NULL DEFAULT 'projection',
    state VARCHAR(32) NOT NULL DEFAULT 'pending' COMMENT 'pending/delivered/dead',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NULL,
    delivered_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- spec 034 第7批热点扩展列
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    target_key VARCHAR(64) NULL COMMENT '扩展列：投递目标',
    subject_kind VARCHAR(32) NULL COMMENT '扩展列：主题类型',
    subject_id VARCHAR(128) NULL COMMENT '扩展列：主题标识',
    dedupe_key VARCHAR(255) NULL COMMENT '扩展列：去重键',
    status VARCHAR(16) NULL COMMENT '扩展列：投递状态',
    attempts INT NOT NULL DEFAULT 0 COMMENT '扩展列：尝试次数',
    payload JSON NULL COMMENT '扩展列：投递载荷',
    response TEXT NULL COMMENT '扩展列：投递响应',
    sent_at DATETIME(3) NULL COMMENT '扩展列：发送时间',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (outbox_id),
    KEY idx_outbox_state_next (state, next_attempt_at),
    KEY idx_outbox_event_seq (event_seq),
    UNIQUE KEY uk_outbox_legacy (id),
    UNIQUE KEY uk_outbox_delivery_dedupe (target_key, dedupe_key),
    KEY idx_outbox_delivery_status (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派生投影发件箱';

CREATE TABLE IF NOT EXISTS runtime_llm_calls (
    legacy_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数值主键，既有 llm_invocation_id 引用',
    llm_call_uuid CHAR(36) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL,
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL,
    work_id VARCHAR(128) NULL,
    run_id BIGINT NOT NULL DEFAULT 0 COMMENT '所属 run legacy_id，热点回执为 0',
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
    -- spec 034 第7批热点扩展列
    logical_key VARCHAR(255) NULL COMMENT '扩展列：回执逻辑键',
    service VARCHAR(64) NULL COMMENT '扩展列：服务名',
    purpose VARCHAR(64) NULL COMMENT '扩展列：用途',
    subject VARCHAR(255) NULL COMMENT '扩展列：主题',
    request JSON NULL COMMENT '扩展列：请求',
    response JSON NULL COMMENT '扩展列：响应',
    `usage` JSON NULL COMMENT '扩展列：用量',
    cost DECIMAL(14,6) NULL COMMENT '扩展列：成本',
    currency VARCHAR(8) NULL COMMENT '扩展列：币种',
    cost_basis VARCHAR(16) NULL COMMENT '扩展列：成本口径',
    error TEXT NULL COMMENT '扩展列：错误',
    attempts INT NOT NULL DEFAULT 0 COMMENT '扩展列：尝试次数',
    received_at DATETIME(3) NULL COMMENT '扩展列：收到时间',
    completed_at DATETIME(3) NULL COMMENT '扩展列：完成时间',
    created_at DATETIME(3) NULL COMMENT '扩展列：创建时间',
    updated_at DATETIME(3) NULL COMMENT '扩展列：更新时间',
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_llm_calls_uuid (llm_call_uuid),
    KEY idx_llm_calls_owner_agent_started (owner_user_id, agent_id, started_at),
    KEY idx_llm_calls_run_seq (run_id, invocation_seq),
    KEY idx_llm_calls_run_deleted (run_id, deleted, legacy_id),
    UNIQUE KEY uk_llm_calls_logical_key (logical_key),
    KEY idx_llm_calls_service_time (service, created_at),
    KEY idx_llm_calls_subject (subject)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM 调用 canonical（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS runtime_work_items (
    work_id VARCHAR(128) NOT NULL DEFAULT (UUID()) COMMENT 'run_uid / task_id 等稳定标识',
    legacy_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '数值主键，run 既有 id 引用',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统',
    parent_work_id VARCHAR(128) NULL,
    root_work_id VARCHAR(128) NULL,
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    request_id VARCHAR(128) NULL,
    run_uid VARCHAR(128) NULL,
    source VARCHAR(32) NOT NULL DEFAULT 'web',
    work_class VARCHAR(32) NOT NULL DEFAULT 'scheduled' COMMENT 'run/background/memory_capture/delivery/probe/translation/todo/scheduled/receipt_attempt/delivery_lease/feedback_submission',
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
    -- spec 034 第7批热点扩展列
    queue VARCHAR(64) NULL COMMENT '扩展列：热点队列名',
    dedupe_key VARCHAR(255) NULL COMMENT '扩展列：幂等键',
    payload JSON NULL COMMENT '扩展列：任务载荷',
    status VARCHAR(16) NULL COMMENT '扩展列：热点任务/尝试状态',
    attempts INT NOT NULL DEFAULT 0 COMMENT '扩展列：尝试次数',
    max_attempts INT NOT NULL DEFAULT 5 COMMENT '扩展列：最大尝试',
    available_at DATETIME(3) NULL COMMENT '扩展列：可领取时间',
    locked_at DATETIME(3) NULL COMMENT '扩展列：锁定时间',
    locked_by VARCHAR(128) NULL COMMENT '扩展列：锁定者',
    lease_expires_at DATETIME(3) NULL COMMENT '扩展列：租约到期',
    last_error TEXT NULL COMMENT '扩展列：最近错误',
    receipt_id BIGINT NULL COMMENT '扩展列：回执 legacy_id',
    attempt INT NULL COMMENT '扩展列：尝试序号',
    service VARCHAR(64) NULL COMMENT '扩展列：服务名',
    model VARCHAR(128) NULL COMMENT '扩展列：模型',
    origin VARCHAR(16) NULL COMMENT '扩展列：尝试来源',
    `usage` JSON NULL COMMENT '扩展列：用量',
    cost DECIMAL(14,6) NULL COMMENT '扩展列：成本',
    currency VARCHAR(8) NULL COMMENT '扩展列：币种',
    cost_basis VARCHAR(16) NULL COMMENT '扩展列：成本口径',
    latency_ms INT NULL COMMENT '扩展列：延迟',
    error TEXT NULL COMMENT '扩展列：错误',
    auto_released TINYINT(1) NOT NULL DEFAULT 0 COMMENT '扩展列：自动放行',
    article_id VARCHAR(80) NULL COMMENT '扩展列：翻译文章',
    revision INT NULL COMMENT '扩展列：文章修订',
    outcome VARCHAR(16) NULL COMMENT '扩展列：翻译结果',
    reason TEXT NULL COMMENT '扩展列：原因',
    lease_key VARCHAR(128) NULL COMMENT '扩展列：投递租约键',
    holder VARCHAR(128) NULL COMMENT '扩展列：租约持有者',
    expires_at DATETIME(3) NULL COMMENT '扩展列：过期时间',
    source_hash CHAR(64) NULL COMMENT '扩展列：反馈来源摘要',
    submission_attempts JSON NULL COMMENT '扩展列：反馈尝试时间',
    submissions JSON NULL COMMENT '扩展列：反馈提交指纹',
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
    KEY idx_work_items_heartbeat (work_class, state, heartbeat_at),
    UNIQUE KEY uk_work_items_queue_dedupe (queue, dedupe_key),
    KEY idx_work_items_claim (queue, status, priority DESC, available_at ASC, legacy_id ASC),
    KEY idx_work_items_job_lease (status, lease_expires_at),
    UNIQUE KEY uk_work_items_receipt_attempt (receipt_id, attempt),
    KEY idx_work_items_attempt_service (work_class, service, started_at),
    UNIQUE KEY uk_work_items_translation_article (article_id),
    UNIQUE KEY uk_work_items_lease_key (lease_key),
    UNIQUE KEY uk_work_items_source_hash (source_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='统一工作项 run/background（spec 034 第3批）';

CREATE TABLE IF NOT EXISTS memory_embedding_models (
    model_id VARCHAR(128) NOT NULL,
    model_name VARCHAR(128) NOT NULL,
    provider_name VARCHAR(64) NULL,
    dimension INT NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL DEFAULT 'inactive',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (model_id),
    UNIQUE KEY uk_memory_embedding_models_name (model_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='向量模型登记，只建结构（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_embeddings (
    embedding_id VARCHAR(128) NOT NULL DEFAULT (UUID()),
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统/热点全局',
    entry_id VARCHAR(128) NULL,
    claim_id VARCHAR(128) NULL,
    model_id VARCHAR(128) NOT NULL DEFAULT '',
    dimension INT NOT NULL DEFAULT 0,
    vector_blob BLOB NULL COMMENT 'float 数组二进制，不存 JSON',
    content_hash CHAR(64) NOT NULL DEFAULT '',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- spec 034 第7批热点扩展列
    kind VARCHAR(16) NULL COMMENT '扩展列：热点向量类型',
    ref_id VARCHAR(128) NULL COMMENT '扩展列：引用标识',
    model VARCHAR(128) NULL COMMENT '扩展列：模型名',
    text_hash CHAR(64) NULL COMMENT '扩展列：文本哈希',
    vec_i8 VARBINARY(260) NULL COMMENT '扩展列：int8 量化向量',
    PRIMARY KEY (embedding_id),
    KEY idx_memory_embeddings_owner_model (owner_user_id, model_id),
    KEY idx_memory_embeddings_owner_claim (owner_user_id, claim_id),
    KEY idx_memory_embeddings_owner_entry (owner_user_id, entry_id),
    UNIQUE KEY uk_memory_embeddings_kind_ref_model (kind, ref_id, model),
    KEY idx_memory_embeddings_kind_created (kind, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆向量，只建结构不接查询（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS runtime_search_documents (
    search_document_id VARCHAR(128) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统/热点全局',
    owner_type VARCHAR(32) NOT NULL COMMENT 'message/memory_claim/memory_entry/markdown_chunk/feed_article',
    owner_key VARCHAR(128) NOT NULL DEFAULT '' COMMENT '源标识',
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    message_id VARCHAR(128) NULL,
    claim_id VARCHAR(128) NULL,
    kind VARCHAR(32) NULL COMMENT 'user_input/final_reply/claim/chunk 等',
    role VARCHAR(32) NULL,
    title_text VARCHAR(512) NULL,
    search_text MEDIUMTEXT NOT NULL COMMENT '只含提炼结论、用户输入、最终回复、Markdown 切块',
    content_hash CHAR(64) NOT NULL DEFAULT '',
    source_path VARCHAR(512) NULL,
    line_start INT NULL,
    line_end INT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    -- spec 034 第7批热点扩展列
    article_id VARCHAR(80) NULL COMMENT '扩展列：热点文章',
    title VARCHAR(1024) NULL COMMENT '扩展列：标题',
    summary TEXT NULL COMMENT '扩展列：摘要',
    body_text LONGTEXT NULL COMMENT '扩展列：正文',
    PRIMARY KEY (search_document_id),
    UNIQUE KEY uk_search_documents_owner_type_key (owner_type, owner_key),
    KEY idx_search_documents_owner_type (owner_user_id, owner_type),
    KEY idx_search_documents_owner_session (owner_user_id, session_id),
    KEY idx_search_documents_claim (claim_id),
    FULLTEXT KEY ft_search_documents_text (search_text) WITH PARSER ngram,
    UNIQUE KEY uk_search_documents_article (article_id),
    FULLTEXT KEY ft_search_title (title) WITH PARSER ngram,
    FULLTEXT KEY ft_search_summary (summary) WITH PARSER ngram,
    FULLTEXT KEY ft_search_body (body_text) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='瘦搜索索引（spec 034 第4批，工具结果不进）';

-- 已有通用表幂等补扩展列/索引/默认值
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN queue VARCHAR(64) NULL COMMENT ''扩展列：热点队列名'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'queue');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN dedupe_key VARCHAR(255) NULL COMMENT ''扩展列：幂等键'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'dedupe_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN payload JSON NULL COMMENT ''扩展列：任务载荷'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'payload');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN status VARCHAR(16) NULL COMMENT ''扩展列：热点任务/尝试状态'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'status');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN attempts INT NOT NULL DEFAULT 0 COMMENT ''扩展列：尝试次数'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'attempts');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN max_attempts INT NOT NULL DEFAULT 5 COMMENT ''扩展列：最大尝试'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'max_attempts');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN available_at DATETIME(3) NULL COMMENT ''扩展列：可领取时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'available_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN locked_at DATETIME(3) NULL COMMENT ''扩展列：锁定时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'locked_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN locked_by VARCHAR(128) NULL COMMENT ''扩展列：锁定者'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'locked_by');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN lease_expires_at DATETIME(3) NULL COMMENT ''扩展列：租约到期'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'lease_expires_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN last_error TEXT NULL COMMENT ''扩展列：最近错误'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'last_error');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN receipt_id BIGINT NULL COMMENT ''扩展列：回执 legacy_id'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'receipt_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN attempt INT NULL COMMENT ''扩展列：尝试序号'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'attempt');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN service VARCHAR(64) NULL COMMENT ''扩展列：服务名'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'service');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN model VARCHAR(128) NULL COMMENT ''扩展列：模型'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'model');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN origin VARCHAR(16) NULL COMMENT ''扩展列：尝试来源'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'origin');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN `usage` JSON NULL COMMENT ''扩展列：用量'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'usage');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN cost DECIMAL(14,6) NULL COMMENT ''扩展列：成本'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'cost');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN currency VARCHAR(8) NULL COMMENT ''扩展列：币种'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'currency');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN cost_basis VARCHAR(16) NULL COMMENT ''扩展列：成本口径'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'cost_basis');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN latency_ms INT NULL COMMENT ''扩展列：延迟'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'latency_ms');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN error TEXT NULL COMMENT ''扩展列：错误'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'error');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN auto_released TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''扩展列：自动放行'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'auto_released');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN article_id VARCHAR(80) NULL COMMENT ''扩展列：翻译文章'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'article_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN revision INT NULL COMMENT ''扩展列：文章修订'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'revision');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN outcome VARCHAR(16) NULL COMMENT ''扩展列：翻译结果'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'outcome');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN reason TEXT NULL COMMENT ''扩展列：原因'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'reason');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN lease_key VARCHAR(128) NULL COMMENT ''扩展列：投递租约键'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'lease_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN holder VARCHAR(128) NULL COMMENT ''扩展列：租约持有者'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'holder');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN expires_at DATETIME(3) NULL COMMENT ''扩展列：过期时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'expires_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN source_hash CHAR(64) NULL COMMENT ''扩展列：反馈来源摘要'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'source_hash');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN submission_attempts JSON NULL COMMENT ''扩展列：反馈尝试时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'submission_attempts');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD COLUMN submissions JSON NULL COMMENT ''扩展列：反馈提交指纹'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND column_name = 'submissions');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD UNIQUE KEY uk_work_items_queue_dedupe (queue, dedupe_key)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'uk_work_items_queue_dedupe');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD KEY idx_work_items_claim (queue, status, priority DESC, available_at ASC, legacy_id ASC)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'idx_work_items_claim');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD KEY idx_work_items_job_lease (status, lease_expires_at)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'idx_work_items_job_lease');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD UNIQUE KEY uk_work_items_receipt_attempt (receipt_id, attempt)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'uk_work_items_receipt_attempt');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD KEY idx_work_items_attempt_service (work_class, service, started_at)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'idx_work_items_attempt_service');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD UNIQUE KEY uk_work_items_translation_article (article_id)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'uk_work_items_translation_article');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD UNIQUE KEY uk_work_items_lease_key (lease_key)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'uk_work_items_lease_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_work_items ADD UNIQUE KEY uk_work_items_source_hash (source_hash)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_work_items' AND index_name = 'uk_work_items_source_hash');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE runtime_work_items MODIFY COLUMN work_id VARCHAR(128) NOT NULL DEFAULT (UUID()) COMMENT 'run_uid / task_id 等稳定标识';
ALTER TABLE runtime_work_items MODIFY COLUMN work_class VARCHAR(32) NOT NULL DEFAULT 'scheduled' COMMENT 'run/background/memory_capture/delivery/probe/translation/todo/scheduled/receipt_attempt/delivery_lease/feedback_submission';
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT ''legacy 主键'', ADD UNIQUE KEY uk_outbox_legacy (id) ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN target_key VARCHAR(64) NULL COMMENT ''扩展列：投递目标'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'target_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN subject_kind VARCHAR(32) NULL COMMENT ''扩展列：主题类型'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'subject_kind');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN subject_id VARCHAR(128) NULL COMMENT ''扩展列：主题标识'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'subject_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN dedupe_key VARCHAR(255) NULL COMMENT ''扩展列：去重键'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'dedupe_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN status VARCHAR(16) NULL COMMENT ''扩展列：投递状态'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'status');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN attempts INT NOT NULL DEFAULT 0 COMMENT ''扩展列：尝试次数'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'attempts');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN payload JSON NULL COMMENT ''扩展列：投递载荷'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'payload');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN response TEXT NULL COMMENT ''扩展列：投递响应'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'response');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN sent_at DATETIME(3) NULL COMMENT ''扩展列：发送时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'sent_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD COLUMN updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND column_name = 'updated_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD UNIQUE KEY uk_outbox_legacy (id)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND index_name = 'uk_outbox_legacy');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD UNIQUE KEY uk_outbox_delivery_dedupe (target_key, dedupe_key)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND index_name = 'uk_outbox_delivery_dedupe');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_outbox ADD KEY idx_outbox_delivery_status (status, created_at)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_outbox' AND index_name = 'idx_outbox_delivery_status');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE runtime_outbox MODIFY COLUMN outbox_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID';
ALTER TABLE runtime_outbox MODIFY COLUMN event_seq BIGINT NULL COMMENT '投递类 outbox 无事件序号';
ALTER TABLE runtime_outbox MODIFY COLUMN projection_kind VARCHAR(32) NOT NULL DEFAULT 'projection';
ALTER TABLE runtime_outbox MODIFY COLUMN state VARCHAR(32) NOT NULL DEFAULT 'pending' COMMENT 'pending/delivered/dead';
ALTER TABLE runtime_outbox MODIFY COLUMN created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3);
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD COLUMN actor VARCHAR(128) NULL COMMENT ''扩展列：审计操作者'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'actor');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD COLUMN action VARCHAR(64) NULL COMMENT ''扩展列：审计动作'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'action');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD COLUMN subject VARCHAR(255) NULL COMMENT ''扩展列：审计主题'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'subject');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD COLUMN reason TEXT NULL COMMENT ''扩展列：审计原因'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'reason');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD COLUMN `before` JSON NULL COMMENT ''扩展列：变更前'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'before');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD COLUMN `after` JSON NULL COMMENT ''扩展列：变更后'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND column_name = 'after');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD KEY idx_events_audit_subject (subject, event_seq DESC)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND index_name = 'idx_events_audit_subject');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_events ADD KEY idx_events_kind_created (event_kind, created_at DESC, action)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_events' AND index_name = 'idx_events_kind_created');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE runtime_events MODIFY COLUMN event_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID';
ALTER TABLE runtime_events MODIFY COLUMN event_kind VARCHAR(32) NOT NULL DEFAULT 'system' COMMENT 'message/tool/llm/work/memory/system/audit';
ALTER TABLE runtime_events MODIFY COLUMN event_name VARCHAR(128) NOT NULL DEFAULT '';
ALTER TABLE runtime_events MODIFY COLUMN visibility VARCHAR(32) NOT NULL DEFAULT 'internal' COMMENT 'visible/hidden/internal';
ALTER TABLE runtime_events MODIFY COLUMN source VARCHAR(32) NOT NULL DEFAULT 'system' COMMENT 'web/channel/background/scheduler/system';
ALTER TABLE runtime_events MODIFY COLUMN created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3);
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN logical_key VARCHAR(255) NULL COMMENT ''扩展列：回执逻辑键'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'logical_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN service VARCHAR(64) NULL COMMENT ''扩展列：服务名'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'service');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN purpose VARCHAR(64) NULL COMMENT ''扩展列：用途'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'purpose');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN subject VARCHAR(255) NULL COMMENT ''扩展列：主题'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'subject');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN request JSON NULL COMMENT ''扩展列：请求'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'request');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN response JSON NULL COMMENT ''扩展列：响应'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'response');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN `usage` JSON NULL COMMENT ''扩展列：用量'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'usage');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN cost DECIMAL(14,6) NULL COMMENT ''扩展列：成本'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'cost');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN currency VARCHAR(8) NULL COMMENT ''扩展列：币种'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'currency');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN cost_basis VARCHAR(16) NULL COMMENT ''扩展列：成本口径'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'cost_basis');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN error TEXT NULL COMMENT ''扩展列：错误'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'error');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN attempts INT NOT NULL DEFAULT 0 COMMENT ''扩展列：尝试次数'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'attempts');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN received_at DATETIME(3) NULL COMMENT ''扩展列：收到时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'received_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN completed_at DATETIME(3) NULL COMMENT ''扩展列：完成时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'completed_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN created_at DATETIME(3) NULL COMMENT ''扩展列：创建时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'created_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD COLUMN updated_at DATETIME(3) NULL COMMENT ''扩展列：更新时间'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND column_name = 'updated_at');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD UNIQUE KEY uk_llm_calls_logical_key (logical_key)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND index_name = 'uk_llm_calls_logical_key');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD KEY idx_llm_calls_service_time (service, created_at)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND index_name = 'idx_llm_calls_service_time');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_llm_calls ADD KEY idx_llm_calls_subject (subject)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_llm_calls' AND index_name = 'idx_llm_calls_subject');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE runtime_llm_calls MODIFY COLUMN llm_call_uuid CHAR(36) NOT NULL DEFAULT (UUID());
ALTER TABLE runtime_llm_calls MODIFY COLUMN run_id BIGINT NOT NULL DEFAULT 0 COMMENT '所属 run legacy_id，热点回执为 0';
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD COLUMN article_id VARCHAR(80) NULL COMMENT ''扩展列：热点文章'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND column_name = 'article_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD COLUMN title VARCHAR(1024) NULL COMMENT ''扩展列：标题'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND column_name = 'title');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD COLUMN summary TEXT NULL COMMENT ''扩展列：摘要'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND column_name = 'summary');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD COLUMN body_text LONGTEXT NULL COMMENT ''扩展列：正文'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND column_name = 'body_text');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD UNIQUE KEY uk_search_documents_article (article_id)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND index_name = 'uk_search_documents_article');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD FULLTEXT KEY ft_search_title (title) WITH PARSER ngram', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND index_name = 'ft_search_title');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD FULLTEXT KEY ft_search_summary (summary) WITH PARSER ngram', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND index_name = 'ft_search_summary');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE runtime_search_documents ADD FULLTEXT KEY ft_search_body (body_text) WITH PARSER ngram', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'runtime_search_documents' AND index_name = 'ft_search_body');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE runtime_search_documents MODIFY COLUMN search_document_id VARCHAR(128) NOT NULL DEFAULT (UUID()) COMMENT 'UUID';
ALTER TABLE runtime_search_documents MODIFY COLUMN owner_key VARCHAR(128) NOT NULL DEFAULT '' COMMENT '源标识';
ALTER TABLE runtime_search_documents MODIFY COLUMN content_hash CHAR(64) NOT NULL DEFAULT '';
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD COLUMN kind VARCHAR(16) NULL COMMENT ''扩展列：热点向量类型'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'kind');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD COLUMN ref_id VARCHAR(128) NULL COMMENT ''扩展列：引用标识'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'ref_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD COLUMN model VARCHAR(128) NULL COMMENT ''扩展列：模型名'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'model');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD COLUMN text_hash CHAR(64) NULL COMMENT ''扩展列：文本哈希'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'text_hash');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD COLUMN vec_i8 VARBINARY(260) NULL COMMENT ''扩展列：int8 量化向量'' ', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND column_name = 'vec_i8');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD UNIQUE KEY uk_memory_embeddings_kind_ref_model (kind, ref_id, model)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND index_name = 'uk_memory_embeddings_kind_ref_model');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE memory_embeddings ADD KEY idx_memory_embeddings_kind_created (kind, created_at)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'memory_embeddings' AND index_name = 'idx_memory_embeddings_kind_created');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE memory_embeddings MODIFY COLUMN embedding_id VARCHAR(128) NOT NULL DEFAULT (UUID());
ALTER TABLE memory_embeddings MODIFY COLUMN owner_user_id VARCHAR(64) NULL COMMENT '空为系统/热点全局';
ALTER TABLE memory_embeddings MODIFY COLUMN model_id VARCHAR(128) NOT NULL DEFAULT '';
ALTER TABLE memory_embeddings MODIFY COLUMN content_hash CHAR(64) NOT NULL DEFAULT '';

-- 数据搬运：热点全局数据 owner 为空（系统）；信源配置保留在 hotspot_source（第8批迁 ingest），文章不回填。
-- job 旧 id 不保留：legacy_id 是 work_items 全表主键，与既有 run 数值主键会撞
INSERT IGNORE INTO runtime_work_items
    (work_id, owner_user_id, source, work_class, state, phase, priority, attempt_count,
     next_attempt_at, lease_owner, lease_until, terminalized_at, queue, dedupe_key, payload, status,
     attempts, max_attempts, available_at, locked_at, locked_by, lease_expires_at, last_error,
     created_at, updated_at, finished_at)
SELECT UUID(), NULL, 'scheduler', 'scheduled',
       CASE status WHEN 'pending' THEN 'queued' WHEN 'running' THEN 'running'
                   WHEN 'succeeded' THEN 'completed' WHEN 'failed' THEN 'failed'
                   WHEN 'dead' THEN 'failed' ELSE 'queued' END,
       queue, priority, attempts, available_at, locked_by, lease_expires_at, finished_at,
       queue, dedupe_key, payload, status, attempts, max_attempts, available_at, locked_at,
       locked_by, lease_expires_at, last_error, created_at, updated_at, finished_at
FROM hotspot_job;

INSERT IGNORE INTO scheduler_jobs (job_id, owner_user_id, job_name, job_kind, payload_json, status)
SELECT UUID(), NULL, queue, 'queue', JSON_OBJECT('queue', queue), 'active'
FROM (SELECT DISTINCT queue FROM hotspot_job) q;
INSERT IGNORE INTO scheduler_jobs (job_id, owner_user_id, job_name, job_kind, status)
SELECT UUID(), NULL, job, 'cron', 'active' FROM (SELECT DISTINCT job FROM hotspot_job_run) j;

INSERT IGNORE INTO scheduler_job_runs
    (job_run_id, owner_user_id, scheduled_at, started_at, finished_at, status, error_text,
     id, job, detail, error)
SELECT UUID(), NULL, started_at, started_at, finished_at, status, error, id, job, detail, error
FROM hotspot_job_run;

INSERT IGNORE INTO scheduler_job_runs
    (job_run_id, owner_user_id, scheduled_at, started_at, finished_at, status, error_text,
     source_id, found_count, new_count, detail, error)
SELECT UUID(), NULL, started_at, started_at, finished_at, status, error,
       source_id, found_count, new_count, detail, error
FROM hotspot_fetch_run;

INSERT IGNORE INTO runtime_outbox
    (outbox_id, owner_user_id, projection_kind, state, attempt_count, delivered_at, created_at,
     target_key, subject_kind, subject_id, dedupe_key, status, attempts, payload, response,
     sent_at, updated_at)
SELECT UUID(), NULL, 'hotspot_delivery',
       CASE WHEN status IN ('sent', 'skipped') THEN 'delivered'
            WHEN status IN ('failed', 'unknown') THEN 'dead' ELSE 'pending' END,
       attempts, sent_at, created_at, target_key, subject_kind, subject_id, dedupe_key, status,
       attempts, payload, response, sent_at, updated_at
FROM hotspot_delivery;

INSERT IGNORE INTO runtime_work_items
    (work_id, owner_user_id, source, work_class, state, lease_owner, lease_until, deadline_at,
     lease_key, holder, expires_at)
SELECT UUID(), NULL, 'system', 'delivery_lease', 'running', holder, expires_at, expires_at,
       lease_key, holder, expires_at
FROM hotspot_delivery_lease;

-- receipt 旧 id 不保留：legacy_id 是 llm_calls 全表主键，与既有调用数值主键会撞
INSERT IGNORE INTO runtime_llm_calls
    (llm_call_uuid, owner_user_id, run_id, call_kind, model_name, status, status_code, request_id,
     error_text, started_at, finished_at, logical_key, service, purpose, subject, request, response,
     `usage`, cost, currency, cost_basis, error, attempts, received_at, completed_at, created_at, updated_at)
SELECT UUID(), NULL, 0, purpose, model, status, CASE status WHEN 'completed' THEN 1 WHEN 'failed' THEN 2 ELSE 0 END, request_id, error, created_at, completed_at,
       logical_key, service, purpose, subject, request, response, `usage`, cost, currency,
       cost_basis, error, attempts, received_at, completed_at, created_at, updated_at
FROM hotspot_receipt;

-- receipt_attempt 旧 id 不保留：legacy_id 是 work_items 全表主键，与 job 旧 id 会撞
INSERT IGNORE INTO runtime_work_items
    (work_id, owner_user_id, source, work_class, state, attempt_count, request_id,
     started_at, finished_at, terminalized_at, receipt_id, attempt, service, model, origin, status,
     `usage`, cost, currency, cost_basis, latency_ms, error, auto_released)
SELECT UUID(), NULL, 'system', 'receipt_attempt',
       CASE a.status WHEN 'pending' THEN 'queued' WHEN 'unknown' THEN 'waiting'
                   WHEN 'failed' THEN 'failed' ELSE 'completed' END,
       a.attempt, a.request_id, a.started_at, a.finished_at, a.finished_at, c.legacy_id,
       a.attempt, a.service, a.model, a.origin, a.status, a.usage, a.cost, a.currency,
       a.cost_basis, a.latency_ms, a.error, a.auto_released
FROM hotspot_receipt_attempt a
JOIN hotspot_receipt r ON r.id = a.receipt_id
JOIN runtime_llm_calls c ON c.logical_key COLLATE utf8mb4_unicode_ci = r.logical_key;

INSERT IGNORE INTO runtime_work_items
    (work_id, owner_user_id, source, work_class, state, attempt_count, article_id, revision,
     attempts, outcome, reason, created_at, updated_at)
SELECT UUID(), NULL, 'scheduler', 'translation',
       CASE WHEN outcome IN ('succeeded', 'success', 'ok') THEN 'completed'
            WHEN outcome IN ('failed', 'error') THEN 'failed' ELSE 'queued' END,
       attempts, article_id, revision, attempts, outcome, reason, updated_at, updated_at
FROM hotspot_translation_attempt;

INSERT IGNORE INTO runtime_search_documents
    (search_document_id, owner_user_id, owner_type, owner_key, title_text, search_text,
     content_hash, article_id, title, summary, body_text, updated_at)
SELECT UUID(), NULL, 'feed_article', article_id, LEFT(title, 512), search_text,
       SHA2(search_text, 256), article_id, title, summary, body_text, updated_at
FROM hotspot_search_document;

INSERT IGNORE INTO memory_embedding_models (model_id, model_name, provider_name, dimension, status)
SELECT model, model, 'hotspot', 0, 'active' FROM (SELECT DISTINCT model FROM hotspot_embedding) e;
INSERT IGNORE INTO memory_embeddings
    (embedding_id, owner_user_id, model_id, dimension, vector_blob, content_hash,
     kind, ref_id, model, text_hash, vec_i8, created_at)
SELECT UUID(), NULL, model, CASE WHEN vec_i8 IS NULL THEN 0 ELSE OCTET_LENGTH(vec_i8) - 4 END,
       vec_i8, text_hash, kind, ref_id, model, text_hash, vec_i8, created_at
FROM hotspot_embedding;

INSERT IGNORE INTO user_preferences
    (preference_id, owner_user_id, preference_key, preference_value_json, preference_scope,
     `key`, `value`, updated_by, updated_at)
SELECT UUID(), NULL, `key`, `value`, 'hotspot_setting', `key`, `value`, updated_by, updated_at
FROM hotspot_setting;
INSERT IGNORE INTO user_preferences
    (preference_id, owner_user_id, preference_key, preference_value_json, preference_scope,
     `key`, `value`, updated_at)
SELECT UUID(), NULL, `key`, `value`, 'discovery_push', `key`, `value`, updated_at
FROM hotspot_discovery_push_state;

INSERT IGNORE INTO runtime_events
    (event_id, owner_user_id, event_kind, event_name, visibility, request_id, source, payload_json,
     actor, action, subject, reason, `before`, `after`, created_at)
SELECT UUID(), NULL, 'audit', action, 'internal', request_id, 'system',
       JSON_OBJECT('actor', actor, 'action', action, 'subject', subject, 'reason', reason),
       actor, action, subject, reason, `before`, `after`, created_at
FROM hotspot_audit_log;

INSERT IGNORE INTO runtime_derived_versions (version_key, version_value, scope, version, updated_at)
SELECT scope, CAST(version AS CHAR), scope, version, updated_at FROM hotspot_cache_version
ON DUPLICATE KEY UPDATE version = VALUES(version), version_value = VALUES(version_value),
    updated_at = VALUES(updated_at);

INSERT IGNORE INTO feed_budgets
    (budget_id, owner_user_id, budget_key, limit_amount, used_amount, period_key,
     service, per_minute, per_hour, per_day, note, updated_at)
SELECT UUID(), NULL, service, per_day, 0, 'hotspot', service, per_minute, per_hour, per_day,
       note, updated_at
FROM hotspot_budget;

INSERT IGNORE INTO scheduler_delivery_targets
    (target_id, owner_user_id, target_kind, target_config_json, secret_ref, status,
     `key`, purpose, kind, enabled, enabled_at, config_ref, note, updated_at)
SELECT UUID(), NULL, kind, JSON_OBJECT('purpose', purpose, 'configRef', config_ref), config_ref,
       CASE WHEN enabled = 1 THEN 'active' ELSE 'disabled' END,
       `key`, purpose, kind, enabled, enabled_at, config_ref, note, updated_at
FROM hotspot_notify_target;

INSERT IGNORE INTO feed_interactions
    (interaction_id, owner_user_id, target_key, interaction_kind, payload_json, created_at,
     content, email, page_url, surface_id, kind, idea, screenshot_key, source_hash, status, note,
     forwarded_at, forward_error, updated_at)
SELECT UUID(), NULL, surface_id, kind,
       JSON_OBJECT('content', content, 'email', email, 'pageUrl', page_url), created_at,
       content, email, page_url, surface_id, kind, idea, screenshot_key, source_hash, status, note,
       forwarded_at, forward_error, updated_at
FROM hotspot_feedback;

INSERT IGNORE INTO feed_interaction_restrictions
    (restriction_id, owner_user_id, restriction_kind, reason, expires_at, created_at,
     source_hash, created_by)
SELECT UUID(), NULL, 'feedback_ban', reason, expires_at, created_at, source_hash, created_by
FROM hotspot_feedback_ban;

INSERT IGNORE INTO runtime_work_items
    (work_id, owner_user_id, source, work_class, state, deadline_at, source_hash,
     submission_attempts, submissions, expires_at)
SELECT UUID(), NULL, 'system', 'feedback_submission', 'waiting', expires_at, source_hash,
       attempts, submissions, expires_at
FROM hotspot_feedback_submission_state;

DROP TABLE IF EXISTS hotspot_job;
DROP TABLE IF EXISTS hotspot_job_run;
DROP TABLE IF EXISTS hotspot_fetch_run;
DROP TABLE IF EXISTS hotspot_delivery;
DROP TABLE IF EXISTS hotspot_delivery_lease;
DROP TABLE IF EXISTS hotspot_receipt;
DROP TABLE IF EXISTS hotspot_receipt_attempt;
DROP TABLE IF EXISTS hotspot_translation_attempt;
DROP TABLE IF EXISTS hotspot_search_document;
DROP TABLE IF EXISTS hotspot_embedding;
DROP TABLE IF EXISTS hotspot_setting;
DROP TABLE IF EXISTS hotspot_discovery_push_state;
DROP TABLE IF EXISTS hotspot_audit_log;
DROP TABLE IF EXISTS hotspot_cache_version;
DROP TABLE IF EXISTS hotspot_budget;
DROP TABLE IF EXISTS hotspot_notify_target;
DROP TABLE IF EXISTS hotspot_feedback;
DROP TABLE IF EXISTS hotspot_feedback_ban;
DROP TABLE IF EXISTS hotspot_feedback_submission_state;
