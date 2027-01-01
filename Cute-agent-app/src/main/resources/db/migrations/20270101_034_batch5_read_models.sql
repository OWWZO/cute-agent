-- spec 034 第 5 批：timeline、附件、widget 与浏览器任务读模型
-- 已有旧表的开发库手动执行本迁移：先搬数据后删旧表。
-- 全新库走 schema.sql + data.sql，不要跑本迁移。
-- 沿前几批先例：legacy_id 数值主键 + canonical UUID 唯一键，
-- data-model 未覆盖的现行功能字段用扩展列承接，后续批次迁出。
-- 文件字节本体仍在 Home，数据库只登记资源与引用。

CREATE TABLE IF NOT EXISTS runtime_resources (
    legacy_id          BIGINT       NOT NULL AUTO_INCREMENT,
    resource_id        CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id      VARCHAR(64)  NULL COMMENT '归属，产物行由 run 回填',
    purpose            VARCHAR(32)  NOT NULL COMMENT 'artifact/attachment/skill/avatar/...',
    session_id         VARCHAR(128) NULL,
    home_path          VARCHAR(1024) NULL COMMENT 'Home 相对逻辑路径，产物行取 storage_key',
    storage_key        VARCHAR(512) NULL COMMENT '稳定资源 key',
    file_name          VARCHAR(512) NULL,
    mime_type          VARCHAR(128) NULL,
    byte_len           BIGINT       NULL,
    sha256             VARCHAR(128) NULL,
    status             VARCHAR(32)  NOT NULL DEFAULT 'ready' COMMENT 'pending/ready/failed/expired',
    metadata_json      JSON         NULL,
    run_id             BIGINT       NULL COMMENT '扩展列：所属 run legacy_id',
    request_id         VARCHAR(128) NULL COMMENT '扩展列：所属请求',
    tool_invocation_id BIGINT       NULL COMMENT '扩展列：所属 tool invocation legacy_id',
    tool_call_id       VARCHAR(128) NULL COMMENT '扩展列：所属 toolCallId',
    artifact_role      VARCHAR(16)  NULL COMMENT '扩展列：input/output，文件登记行为空',
    visibility         VARCHAR(16)  NULL COMMENT '扩展列：visible/internal',
    source_type        VARCHAR(32)  NULL COMMENT '扩展列：user_upload/tool_output',
    source_name        VARCHAR(128) NULL COMMENT '扩展列：来源名称',
    download_url       VARCHAR(1024) NULL COMMENT '扩展列：下载地址',
    preview_url        VARCHAR(1024) NULL COMMENT '扩展列：预览地址',
    deleted            TINYINT(1)   NOT NULL DEFAULT 0,
    created_at         DATETIME(3)  NOT NULL,
    updated_at         DATETIME(3)  NOT NULL,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_resources_resource_id (resource_id),
    UNIQUE KEY uk_resources_request_tool_storage (request_id, tool_call_id, storage_key),
    KEY idx_resources_owner_session (owner_user_id, session_id),
    KEY idx_resources_sha256 (sha256),
    KEY idx_resources_run (run_id, deleted, created_at),
    KEY idx_resources_request_tool (request_id, tool_call_id, deleted, created_at),
    KEY idx_resources_tool (tool_invocation_id, deleted, created_at),
    KEY idx_resources_source_name (source_name, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文件与产物资源登记（字节在 Home）';

CREATE TABLE IF NOT EXISTS runtime_message_attachments (
    attachment_id      CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id      VARCHAR(64)  NULL,
    message_id         VARCHAR(128) NOT NULL COMMENT '消息锚，产物附件取 request_id',
    resource_id        CHAR(36)     NOT NULL,
    resource_legacy_id BIGINT       NULL COMMENT '资源 legacy_id 冗余',
    ordinal            BIGINT       NOT NULL COMMENT '消息内顺序，产物取 legacy_id 保插入序',
    attachment_kind    VARCHAR(32)  NOT NULL COMMENT 'input/output/...',
    caption_text       TEXT         NULL,
    transcription_text MEDIUMTEXT   NULL,
    request_id         VARCHAR(128) NULL,
    run_id             BIGINT       NULL,
    created_at         DATETIME(3)  NOT NULL,
    PRIMARY KEY (attachment_id),
    UNIQUE KEY uk_attachments_message_ordinal (message_id, ordinal),
    KEY idx_attachments_resource (resource_id),
    KEY idx_attachments_request (request_id, ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='消息附件引用';

CREATE TABLE IF NOT EXISTS runtime_widgets (
    widget_id     VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64)  NOT NULL,
    session_id    VARCHAR(128) NOT NULL,
    message_id    VARCHAR(128) NULL,
    kind          VARCHAR(64)  NOT NULL,
    data_json     JSON         NULL,
    state_json    JSON         NULL,
    state_version INT          NOT NULL DEFAULT 1 COMMENT 'CAS 版本',
    created_at    DATETIME(3)  NOT NULL,
    updated_at    DATETIME(3)  NOT NULL,
    PRIMARY KEY (widget_id),
    KEY idx_widgets_owner_session (owner_user_id, session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='widget 数据与交互状态';

CREATE TABLE IF NOT EXISTS runtime_browser_tasks (
    legacy_id           BIGINT       NOT NULL AUTO_INCREMENT,
    browser_task_id     CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id       VARCHAR(128) NOT NULL COMMENT '稳定 userId',
    session_id          VARCHAR(128) NULL,
    agent_id            CHAR(36)     NULL,
    work_id             VARCHAR(128) NULL,
    tool_call_id        VARCHAR(128) NULL,
    owner_kind          VARCHAR(32)  NOT NULL DEFAULT 'user' COMMENT 'user/research/system',
    status              VARCHAR(32)  NOT NULL DEFAULT 'active',
    target_url          VARCHAR(1024) NULL,
    result_message_id   VARCHAR(128) NULL,
    error_text          TEXT         NULL,
    kernel_session_id   VARCHAR(64)  NULL COMMENT '扩展列：Kernel browser session_id',
    kernel_browser_name VARCHAR(255) NULL COMMENT '扩展列：稳定 Agent Browser name',
    last_used_at        DATETIME     NULL COMMENT '扩展列：最近取得 CDP endpoint 时间',
    created_at          DATETIME(3)  NOT NULL,
    updated_at          DATETIME(3)  NOT NULL,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_browser_tasks_task_id (browser_task_id),
    UNIQUE KEY uk_browser_tasks_kernel_session (kernel_session_id),
    UNIQUE KEY uk_browser_tasks_kernel_name (kernel_browser_name),
    KEY idx_browser_tasks_owner_status (owner_user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='浏览器任务读模型';

CREATE TABLE IF NOT EXISTS chat_bindings (
    legacy_id               BIGINT       NOT NULL AUTO_INCREMENT,
    binding_id              CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id           VARCHAR(64)  NOT NULL COMMENT 'bot 行为绑定者，identity 行为内部 ch_* 身份',
    provider                VARCHAR(32)  NOT NULL COMMENT '平台标识',
    binding_kind            VARCHAR(16)  NOT NULL COMMENT 'bot/identity',
    external_chat_id        VARCHAR(128) NULL,
    external_user_id        VARCHAR(128) NULL COMMENT 'identity 行：平台 openid',
    session_id              VARCHAR(128) NULL,
    agent_id                CHAR(36)     NULL,
    last_external_message_id VARCHAR(128) NULL,
    last_received_at        DATETIME(3)  NULL,
    status                  VARCHAR(32)  NOT NULL COMMENT 'PENDING/ACTIVE/ERROR/DISABLED',
    app_id                  VARCHAR(64)  NULL COMMENT '扩展列：bot AppID',
    app_secret              VARCHAR(128) NULL COMMENT '扩展列：bot AppSecret（明文，禁止打印）',
    bot_openid              VARCHAR(128) NULL COMMENT '扩展列：扫码者 openid',
    last_error              VARCHAR(512) NULL COMMENT '扩展列：最近连接错误',
    connected_at            DATETIME(3)  NULL COMMENT '扩展列：最近连接成功时间',
    parent_binding_legacy_id BIGINT      NULL COMMENT 'identity 行所属 bot 行 legacy_id',
    display_name            VARCHAR(128) NULL COMMENT '扩展列：平台昵称',
    first_seen_at           DATETIME(3)  NULL COMMENT '扩展列：identity 首次出现',
    last_seen_at            DATETIME(3)  NULL COMMENT '扩展列：identity 最近出现',
    deleted                 TINYINT(1)   NOT NULL DEFAULT 0,
    created_at              DATETIME(3)  NOT NULL,
    updated_at              DATETIME(3)  NOT NULL,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_chat_bindings_binding_id (binding_id),
    UNIQUE KEY uk_chat_bindings_provider_chat (provider, external_chat_id),
    UNIQUE KEY uk_chat_bindings_provider_app (provider, app_id, deleted),
    UNIQUE KEY uk_chat_bindings_owner_provider_kind (owner_user_id, provider, binding_kind, deleted),
    UNIQUE KEY uk_chat_bindings_identity (parent_binding_legacy_id, provider, external_user_id, deleted),
    KEY idx_chat_bindings_owner_session (owner_user_id, session_id),
    KEY idx_chat_bindings_status (binding_kind, status, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='渠道绑定与平台身份';

CREATE TABLE IF NOT EXISTS chat_event_transports (
    transport_id        CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id       VARCHAR(64)  NULL,
    binding_id          CHAR(36)     NULL,
    binding_legacy_id   BIGINT       NULL,
    direction           VARCHAR(16)  NOT NULL COMMENT 'inbound/outbound',
    external_message_id VARCHAR(128) NULL,
    external_chat_id    VARCHAR(128) NULL,
    session_id          VARCHAR(128) NULL,
    event_seq           BIGINT       NULL,
    status              VARCHAR(32)  NOT NULL COMMENT 'received/sent/failed',
    created_at          DATETIME(3)  NOT NULL,
    PRIMARY KEY (transport_id),
    KEY idx_transports_binding_created (binding_legacy_id, created_at),
    KEY idx_transports_owner_session (owner_user_id, session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='渠道消息投递记录';

CREATE TABLE IF NOT EXISTS agent_definitions (
    legacy_id            BIGINT       NOT NULL AUTO_INCREMENT,
    definition_id        CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id        VARCHAR(64)  NULL COMMENT '系统定义为空',
    agent_key            VARCHAR(64)  NOT NULL COMMENT '扩展列：subagent_type 唯一键',
    name                 VARCHAR(128) NULL COMMENT '展示名',
    description          VARCHAR(512) NOT NULL COMMENT '何时使用',
    prompt_text          MEDIUMTEXT   NOT NULL COMMENT '系统提示词',
    model_name           VARCHAR(128) NULL,
    tools_json           JSON         NULL COMMENT '允许工具名 JSON 数组',
    disallowed_tools_json JSON        NULL COMMENT '扩展列：额外禁止工具',
    tool_policy_mode     VARCHAR(16)  NOT NULL DEFAULT 'inherit' COMMENT '扩展列：inherit|custom',
    deferred_tools_json  JSON         NULL COMMENT '扩展列：延迟加载工具',
    max_steps            INT          NULL COMMENT '扩展列：最大步数',
    status               VARCHAR(32)  NOT NULL DEFAULT 'enabled' COMMENT 'enabled/disabled',
    status_code          TINYINT      NOT NULL DEFAULT 1 COMMENT '扩展列：1=启用,0=禁用',
    version              INT          NOT NULL DEFAULT 1,
    deleted              TINYINT(1)   NOT NULL DEFAULT 0,
    created_at           DATETIME(3)  NOT NULL,
    updated_at           DATETIME(3)  NOT NULL,
    PRIMARY KEY (legacy_id),
    UNIQUE KEY uk_agent_definitions_definition_id (definition_id),
    UNIQUE KEY uk_agent_definitions_owner_name_version (owner_user_id, name, version),
    UNIQUE KEY uk_agent_definitions_agent_key (agent_key, deleted),
    KEY idx_agent_definitions_status (status_code, deleted, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 定义';

CREATE TABLE IF NOT EXISTS agent_capabilities (
    capability_id        CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id        VARCHAR(64)  NULL,
    agent_id             CHAR(36)     NULL,
    session_id           VARCHAR(128) NOT NULL COMMENT '扩展列：能力覆盖锚会话',
    capability_key       VARCHAR(192) NOT NULL COMMENT 'kind:refId',
    kind                 VARCHAR(16)  NOT NULL COMMENT '扩展列：skill|mcp',
    ref_id               VARCHAR(128) NOT NULL COMMENT '扩展列：skill name 或 mcpId',
    enabled              TINYINT      NOT NULL DEFAULT 0 COMMENT '扩展列：0 关 1 开',
    capability_value_json JSON        NULL,
    source               VARCHAR(32)  NOT NULL DEFAULT 'session_override',
    created_at           DATETIME(3)  NOT NULL,
    updated_at           DATETIME(3)  NOT NULL,
    PRIMARY KEY (capability_id),
    UNIQUE KEY uk_capabilities_session_key (session_id, capability_key),
    UNIQUE KEY uk_capabilities_agent_key (agent_id, capability_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 能力覆盖';

CREATE TABLE IF NOT EXISTS agent_volatile_context_pins (
    pin_id         CHAR(36)     NOT NULL COMMENT 'UUID',
    owner_user_id  VARCHAR(64)  NULL,
    agent_id       CHAR(36)     NULL,
    session_id     VARCHAR(128) NOT NULL COMMENT '扩展列：pin 锚会话',
    pin_key        VARCHAR(128) NOT NULL,
    pin_value_json JSON         NULL,
    expires_at     DATETIME(3)  NULL,
    created_at     DATETIME(3)  NOT NULL,
    updated_at     DATETIME(3)  NOT NULL,
    PRIMARY KEY (pin_id),
    UNIQUE KEY uk_pins_session_key (session_id, pin_key),
    UNIQUE KEY uk_pins_agent_key (agent_id, pin_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='易失上下文钉住项';

-- timeline 目录搬进统一事件账本，投影折叠重建（event_seq 排序）
INSERT IGNORE INTO runtime_events (
    event_id, owner_user_id, event_kind, event_name, visibility,
    session_id, request_id, root_request_id, source, idempotency_key,
    payload_json, created_at
)
SELECT UUID(),
       (SELECT s.owner_user_id FROM sessions s WHERE s.session_id = t.session_id LIMIT 1),
       CASE t.source_type WHEN 'LLM' THEN 'llm'
                          WHEN 'TOOL' THEN 'tool'
                          WHEN 'ARTIFACT' THEN 'tool'
                          ELSE 'system' END,
       'timeline_item', 'visible',
       t.session_id, t.run_id, t.run_id, 'system',
       CONCAT('tl:', MD5(CONCAT(t.session_id, ':', t.item_id, ':', t.phase, ':',
                                t.status, ':', t.order_key, ':', t.sub_order))),
       JSON_OBJECT('sessionId', t.session_id, 'runId', t.run_id, 'itemId', t.item_id,
                   'parentItemId', t.parent_item_id, 'agentId', t.agent_id,
                   'kind', t.kind, 'phase', t.phase, 'status', t.status,
                   'orderKey', t.order_key, 'subOrder', t.sub_order,
                   'sourceType', t.source_type, 'llmInvocationId', t.llm_invocation_id,
                   'toolInvocationId', t.tool_invocation_id, 'artifactId', t.artifact_id),
       t.create_time
FROM ai_agent_timeline_item t
WHERE t.deleted = 0
  AND NOT EXISTS (
      SELECT 1 FROM runtime_events e
      WHERE e.event_name = 'timeline_item'
        AND e.idempotency_key = CONCAT('tl:', MD5(CONCAT(t.session_id, ':', t.item_id, ':', t.phase, ':',
                                t.status, ':', t.order_key, ':', t.sub_order)))
  )
ORDER BY t.id;

-- 产物登记搬进 runtime_resources，legacy_id 保留旧 artifact id
INSERT IGNORE INTO runtime_resources (
    legacy_id, resource_id, owner_user_id, purpose, home_path, storage_key,
    file_name, mime_type, byte_len, sha256, status, metadata_json,
    run_id, request_id, tool_invocation_id, tool_call_id, artifact_role,
    visibility, source_type, source_name, download_url, preview_url,
    deleted, created_at, updated_at
)
SELECT a.id, UUID(),
       (SELECT w.owner_user_id FROM runtime_work_items w
         WHERE w.work_class = 'run' AND w.legacy_id = a.run_id LIMIT 1),
       'artifact', a.storage_key, a.storage_key,
       a.file_name, a.mime_type, a.file_size, a.file_hash, 'ready', a.metadata_json,
       a.run_id, a.request_id, a.tool_invocation_id, a.tool_call_id, a.artifact_role,
       a.visibility, a.source_type, a.source_name, a.download_url, a.preview_url,
       a.deleted, a.create_time, a.update_time
FROM ai_agent_artifact a;

-- 产物与消息的附件引用
INSERT IGNORE INTO runtime_message_attachments (
    attachment_id, owner_user_id, message_id, resource_id, resource_legacy_id,
    ordinal, attachment_kind, request_id, run_id, created_at
)
SELECT UUID(), r.owner_user_id, r.request_id, r.resource_id, r.legacy_id,
       r.legacy_id, r.artifact_role, r.request_id, r.run_id, r.created_at
FROM runtime_resources r
WHERE r.artifact_role IS NOT NULL AND r.request_id IS NOT NULL;

-- 文件登记搬进 runtime_resources，resource_id 保留旧文件记录 id
INSERT IGNORE INTO runtime_resources (
    resource_id, owner_user_id, purpose, session_id, home_path,
    file_name, byte_len, sha256, status, metadata_json,
    deleted, created_at, updated_at
)
SELECT f.id, f.owner_id, f.purpose, f.session_id, f.home_path,
       f.name, f.size, f.hash, f.status, f.meta_json,
       0, f.created_at, f.updated_at
FROM file_record f;

-- 浏览器会话迁浏览器任务，legacy_id 保留
INSERT IGNORE INTO runtime_browser_tasks (
    legacy_id, browser_task_id, owner_user_id, owner_kind, status,
    kernel_session_id, kernel_browser_name, last_used_at, created_at, updated_at
)
SELECT b.id, UUID(), b.owner_key, 'user', 'active',
       b.kernel_session_id, b.kernel_browser_name, b.last_used_at,
       b.create_time, b.update_time
FROM ai_agent_kernel_browser_session b;

-- 渠道 bot 绑定迁 chat_bindings（binding_kind=bot），legacy_id 保留
INSERT IGNORE INTO chat_bindings (
    legacy_id, binding_id, owner_user_id, provider, binding_kind, status,
    app_id, app_secret, bot_openid, last_error, connected_at,
    deleted, created_at, updated_at
)
SELECT c.id, UUID(), c.owner_user_id, c.platform, 'bot', c.status,
       c.app_id, c.app_secret, c.bot_openid, c.last_error, c.connected_at,
       c.deleted, c.create_time, c.update_time
FROM ai_agent_channel_binding c;

-- 渠道平台身份迁 chat_bindings（binding_kind=identity）
INSERT IGNORE INTO chat_bindings (
    binding_id, owner_user_id, provider, binding_kind, external_user_id, status,
    parent_binding_legacy_id, display_name, first_seen_at, last_seen_at,
    deleted, created_at, updated_at
)
SELECT UUID(), i.user_id, i.platform, 'identity', i.platform_user_id, 'ACTIVE',
       i.binding_id, i.display_name, i.first_seen_at, i.last_seen_at,
       i.deleted, i.create_time, i.update_time
FROM ai_agent_channel_identity i;

-- 子 Agent 定义迁 agent_definitions，legacy_id 与确定性 UUID 保留种子引用
INSERT IGNORE INTO agent_definitions (
    legacy_id, definition_id, agent_key, name, description, prompt_text,
    tools_json, disallowed_tools_json, tool_policy_mode, deferred_tools_json,
    max_steps, status, status_code, version, deleted, created_at, updated_at
)
SELECT d.id,
       CONCAT('00000000-0000-4000-8000-', LPAD(d.id, 12, '0')),
       d.agent_key, d.display_name, d.when_to_use, d.system_prompt,
       d.allowed_tools_json, d.disallowed_tools_json, d.tool_policy_mode,
       d.deferred_tools_json, d.max_steps,
       CASE WHEN d.status = 1 THEN 'enabled' ELSE 'disabled' END,
       d.status, 1, d.deleted, d.create_time, d.update_time
FROM ai_agent_sub_agent_definition d;

-- 会话能力覆盖迁 agent_capabilities
INSERT IGNORE INTO agent_capabilities (
    capability_id, owner_user_id, agent_id, session_id, capability_key,
    kind, ref_id, enabled, capability_value_json, source, created_at, updated_at
)
SELECT UUID(),
       (SELECT s.owner_user_id FROM sessions s WHERE s.session_id = c.session_id COLLATE utf8mb4_unicode_ci LIMIT 1),
       (SELECT a.agent_id FROM agent_agents a WHERE a.session_id = c.session_id COLLATE utf8mb4_unicode_ci LIMIT 1),
       c.session_id, CONCAT(c.kind, ':', c.ref_id),
       c.kind, c.ref_id, c.enabled,
       JSON_OBJECT('enabled', c.enabled, 'kind', c.kind, 'refId', c.ref_id),
       'session_override', c.update_time, c.update_time
FROM ai_agent_session_capability c;

DROP TABLE IF EXISTS ai_agent_timeline_item;
DROP TABLE IF EXISTS ai_agent_artifact;
DROP TABLE IF EXISTS file_record;
DROP TABLE IF EXISTS ai_agent_kernel_browser_session;
DROP TABLE IF EXISTS ai_agent_channel_binding;
DROP TABLE IF EXISTS ai_agent_channel_identity;
DROP TABLE IF EXISTS ai_agent_sub_agent_definition;
DROP TABLE IF EXISTS ai_agent_session_capability;
