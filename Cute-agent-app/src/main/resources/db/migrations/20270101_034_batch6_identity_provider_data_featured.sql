-- spec 034 第 6 批：identity、provider、data 与精品会话收编
-- 已有旧表的开发库手动执行本迁移：先搬数据后删旧表。
-- 全新库走 schema.sql + data.sql，不要跑本迁移。
-- 主密钥：应用环境变量 CUTE_SECRET_MASTER_KEY；未配置时 provider 密钥以
-- legacy-plain 引用搬运，配置后首次读取自动重加密回写（见 ProviderSecretCipher）。
-- sales_data 示例数据本体见 db/examples/sales_data.sql，迁移后问数演示需手动导入。

-- spec 034 第 6 批：identity / provider / data / 精品会话收编
-- legacy 数值主键 + canonical UUID 唯一键（沿前几批先例）；
-- data-model 未覆盖的现行功能字段用扩展列承接。
CREATE TABLE IF NOT EXISTS identity_users (
    id               BIGINT         NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    user_id          VARCHAR(64)    NOT NULL COMMENT '稳定用户ID，JWT sub 与 ownership 依据',
    login_name       VARCHAR(64)    NULL COMMENT '规范化登录名（trim + lower-case）',
    nickname         VARCHAR(64)    NULL COMMENT '展示昵称',
    role             VARCHAR(32)    NOT NULL DEFAULT 'USER' COMMENT 'USER 或 ADMIN',
    status           TINYINT        NOT NULL DEFAULT 1 COMMENT '1=有效,0=失效',
    first_seen_at    DATETIME(3)    NOT NULL COMMENT '首次访问时间',
    last_seen_at     DATETIME(3)    NOT NULL COMMENT '最近访问时间',
    last_login_at    DATETIME(3)    NULL COMMENT '最近登录时间',
    created_at       DATETIME(3)    NOT NULL COMMENT '创建时间',
    updated_at       DATETIME(3)    NOT NULL COMMENT '更新时间',
    deleted          TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    username         VARCHAR(64)    NULL COMMENT '扩展列：旧访客用户名',
    last_ip          VARCHAR(128)   NULL COMMENT '扩展列：最近访问IP',
    last_user_agent  VARCHAR(512)   NULL COMMENT '扩展列：最近访问UA',
    PRIMARY KEY (id),
    UNIQUE KEY uk_identity_users_user_id (user_id),
    UNIQUE KEY uk_identity_users_login_name (login_name),
    KEY idx_identity_users_last_seen (deleted, last_seen_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='identity 用户';

CREATE TABLE IF NOT EXISTS identity_credentials (
    credential_id   CHAR(36)     NOT NULL COMMENT 'UUID',
    user_id         VARCHAR(64)  NOT NULL COMMENT 'identity_users.user_id',
    credential_kind VARCHAR(32)  NOT NULL COMMENT 'password/token_digest',
    secret_hash     VARCHAR(255) NOT NULL COMMENT 'BCrypt 哈希或 token 摘要，不存原文',
    status          VARCHAR(32)  NOT NULL DEFAULT 'active' COMMENT 'active/revoked',
    created_at      DATETIME(3)  NOT NULL,
    updated_at      DATETIME(3)  NOT NULL,
    PRIMARY KEY (credential_id),
    UNIQUE KEY uk_identity_credentials_user_kind (user_id, credential_kind),
    UNIQUE KEY uk_identity_credentials_kind_hash (credential_kind, secret_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='identity 凭据（敏感，不进通用读面）';

CREATE TABLE IF NOT EXISTS identity_sessions (
    session_id          CHAR(36)     NOT NULL COMMENT 'refresh session UUID',
    user_id             VARCHAR(64)  NOT NULL COMMENT 'identity_users.user_id',
    refresh_token_hash  CHAR(64)     NOT NULL COMMENT 'refresh token SHA-256，不保存原文',
    device_id           CHAR(36)     NULL COMMENT 'device_nodes.device_id',
    device_name         VARCHAR(128) NULL COMMENT '设备名称',
    ip                  VARCHAR(128) NULL COMMENT '登录 IP',
    user_agent          VARCHAR(512) NULL COMMENT '登录 User-Agent',
    expires_at          DATETIME(3)  NOT NULL COMMENT 'refresh 会话过期时间',
    last_seen_at        DATETIME(3)  NOT NULL COMMENT '最近使用时间',
    revoked_at          DATETIME(3)  NULL COMMENT '吊销时间',
    created_at          DATETIME(3)  NOT NULL COMMENT '创建时间',
    PRIMARY KEY (session_id),
    UNIQUE KEY uk_identity_sessions_refresh_hash (refresh_token_hash),
    KEY idx_identity_sessions_user (user_id, revoked_at, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='identity refresh 会话';

CREATE TABLE IF NOT EXISTS device_nodes (
    device_id    CHAR(36)     NOT NULL COMMENT 'UUID',
    user_id      VARCHAR(64)  NOT NULL,
    device_key   VARCHAR(128) NOT NULL COMMENT '用户内设备稳定键（UA/设备名摘要）',
    device_kind  VARCHAR(32)  NOT NULL DEFAULT 'browser' COMMENT 'browser/desktop/mobile/...',
    device_name  VARCHAR(128) NULL,
    last_seen_at DATETIME(3)  NULL,
    status       VARCHAR(32)  NOT NULL DEFAULT 'active' COMMENT 'active/revoked',
    created_at   DATETIME(3)  NOT NULL,
    updated_at   DATETIME(3)  NOT NULL,
    PRIMARY KEY (device_id),
    UNIQUE KEY uk_device_nodes_user_key (user_id, device_key),
    KEY idx_device_nodes_user_status (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户设备节点';

CREATE TABLE IF NOT EXISTS device_client_contexts (
    context_id   CHAR(36)    NOT NULL COMMENT 'UUID',
    user_id      VARCHAR(64) NOT NULL,
    device_id    CHAR(36)    NULL,
    client_kind  VARCHAR(32) NOT NULL COMMENT 'web/desktop/mobile/...',
    context_json JSON        NULL COMMENT '客户端上下文（UA/IP/设备名等）',
    created_at   DATETIME(3) NOT NULL,
    updated_at   DATETIME(3) NOT NULL,
    PRIMARY KEY (context_id),
    UNIQUE KEY uk_device_client_contexts_user_kind (user_id, client_kind),
    KEY idx_device_client_contexts_device (device_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='设备客户端上下文';

CREATE TABLE IF NOT EXISTS runtime_providers (
    id                BIGINT        NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    provider_id       CHAR(36)      NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id     VARCHAR(64)   NULL COMMENT '空为系统级配置',
    provider_name     VARCHAR(128)  NOT NULL COMMENT '供应商名（现行 api_id）',
    base_url          VARCHAR(512)  NOT NULL COMMENT 'API基础URL',
    secret_ref        VARCHAR(255)  NULL COMMENT '密钥引用：aes-gcm:v1/legacy-plain，不存明文',
    secret_ciphertext TEXT          NULL COMMENT '主密钥（环境变量 CUTE_SECRET_MASTER_KEY）加密后的 API Key',
    status            TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：0-禁用，1-启用',
    created_at        DATETIME(3)   NOT NULL,
    updated_at        DATETIME(3)   NOT NULL,
    api_id            VARCHAR(64)   NOT NULL COMMENT '扩展列：全局唯一配置ID',
    completions_path  VARCHAR(255)  NOT NULL COMMENT '扩展列：补全API路径',
    api_mode          VARCHAR(24)   NOT NULL DEFAULT 'responses' COMMENT '扩展列：responses|chat_completions',
    responses_path    VARCHAR(255)  NULL DEFAULT '/responses' COMMENT '扩展列：Responses API路径',
    embeddings_path   VARCHAR(255)  NOT NULL COMMENT '扩展列：嵌入API路径',
    PRIMARY KEY (id),
    UNIQUE KEY uk_runtime_providers_provider_id (provider_id),
    UNIQUE KEY uk_runtime_providers_api_id (api_id),
    KEY idx_runtime_providers_owner_name (owner_user_id, provider_name),
    KEY idx_runtime_providers_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='模型供应商配置（密钥只存引用与密文）';

CREATE TABLE IF NOT EXISTS runtime_provider_models (
    id                 BIGINT        NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    model_uuid         CHAR(36)      NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id      VARCHAR(64)   NULL COMMENT '空为系统级配置',
    provider_id        CHAR(36)      NULL COMMENT 'runtime_providers.provider_id',
    model_name         VARCHAR(128)  NOT NULL COMMENT '模型名称',
    capabilities_json  JSON          NULL COMMENT '能力投影：thinking/image/context_window',
    status             TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：0-禁用，1-启用',
    last_probe_at      DATETIME(3)   NULL COMMENT '最近一次探测时间',
    created_at         DATETIME(3)   NOT NULL,
    updated_at         DATETIME(3)   NOT NULL,
    model_id           VARCHAR(64)   NOT NULL COMMENT '扩展列：全局唯一模型ID',
    api_id             VARCHAR(64)   NOT NULL COMMENT '扩展列：关联的API配置ID',
    model_usage        VARCHAR(128)  NOT NULL DEFAULT '缺省的' COMMENT '扩展列：模型用途',
    supports_thinking  TINYINT       NOT NULL DEFAULT 0 COMMENT '扩展列：support deep thinking',
    supports_image     TINYINT       NOT NULL DEFAULT 0 COMMENT '扩展列：support image input',
    responses_probe_status VARCHAR(24) NOT NULL DEFAULT 'NOT_CHECKED' COMMENT '扩展列：NOT_REQUIRED|NOT_CHECKED|PASSED|FAILED',
    responses_probe_error  VARCHAR(1024) NULL COMMENT '扩展列：脱敏后的探测错误',
    context_window     INT           NULL DEFAULT NULL COMMENT '扩展列：context window tokens',
    model_type         VARCHAR(32)   NOT NULL COMMENT '扩展列：模型类型',
    PRIMARY KEY (id),
    UNIQUE KEY uk_runtime_provider_models_uuid (model_uuid),
    KEY idx_runtime_provider_models_model_id (model_id),
    KEY idx_runtime_provider_models_api_id (api_id),
    KEY idx_runtime_provider_models_provider (provider_id, model_name),
    KEY idx_runtime_provider_models_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='供应商模型配置';

CREATE TABLE IF NOT EXISTS runtime_tool_servers (
    id                 BIGINT        NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    tool_server_id     CHAR(36)      NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id      VARCHAR(64)   NULL COMMENT '空为系统级配置',
    server_name        VARCHAR(128)  NOT NULL COMMENT '工具服务器名',
    transport          VARCHAR(32)   NOT NULL COMMENT '传输类型(sse/stdio)',
    endpoint           VARCHAR(512)  NULL COMMENT '服务端点',
    config_json        JSON          NULL COMMENT '结构化配置投影',
    secret_ref         VARCHAR(255)  NULL COMMENT '密钥引用，不存明文',
    status             TINYINT       NOT NULL DEFAULT 1 COMMENT '状态(0:禁用,1:启用)',
    created_at         DATETIME(3)   NULL,
    updated_at         DATETIME(3)   NULL,
    mcp_id             VARCHAR(64)   NOT NULL COMMENT '扩展列：MCP标识',
    transport_config   VARCHAR(1024) NULL COMMENT '扩展列：传输配置(sse/stdio)',
    client_scope       VARCHAR(24)   NOT NULL DEFAULT 'SHARED' COMMENT '扩展列：SHARED|PER_REQUEST|CUSTOM',
    required_capabilities_json JSON  NULL COMMENT '扩展列：必需能力子集',
    cooldown_seconds   INT           NOT NULL DEFAULT 60 COMMENT '扩展列：服务冷却秒数',
    request_timeout    INT           NULL DEFAULT 180 COMMENT '扩展列：请求超时时间(分钟)',
    PRIMARY KEY (id),
    UNIQUE KEY uk_runtime_tool_servers_uuid (tool_server_id),
    UNIQUE KEY uk_runtime_tool_servers_mcp_id (mcp_id),
    KEY idx_runtime_tool_servers_owner (owner_user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='MCP 工具服务器配置';

CREATE TABLE IF NOT EXISTS data_models (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    model_uuid    CHAR(36)     NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64)  NULL COMMENT '空为系统目录',
    model_name    VARCHAR(128) NULL COMMENT '模型名称投影',
    description   TEXT         NULL COMMENT '模型说明投影',
    source_kind   VARCHAR(32)  NULL COMMENT '来源类型投影（TABLE/SQL）',
    status        TINYINT      NOT NULL DEFAULT 1 COMMENT '是否有效投影',
    created_at    DATETIME(3)  NULL,
    updated_at    DATETIME(3)  NULL,
    code          VARCHAR(50)  NOT NULL COMMENT '扩展列：模型编码',
    type          VARCHAR(10)  NOT NULL COMMENT '扩展列：模型类型TABLE,SQL',
    name          VARCHAR(100) NULL COMMENT '扩展列：模型名称',
    content       TEXT         NOT NULL COMMENT '扩展列：模型内容，表或者sql',
    use_prompt    TEXT         NULL COMMENT '扩展列：模型使用说明',
    business_prompt TEXT       NULL COMMENT '扩展列：模型业务限定提示词',
    yn            TINYINT      NOT NULL DEFAULT 1 COMMENT '扩展列：是否有效',
    PRIMARY KEY (id),
    UNIQUE KEY uk_data_models_uuid (model_uuid),
    KEY idx_data_models_code (code, yn),
    KEY idx_data_models_owner (owner_user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据问数模型目录';

CREATE TABLE IF NOT EXISTS data_fields (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    field_uuid      CHAR(36)      NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    model_id        CHAR(36)      NULL COMMENT 'data_models.model_uuid',
    field_name      VARCHAR(128)  NULL COMMENT '字段名投影',
    field_type      VARCHAR(64)   NULL COMMENT '字段类型投影',
    description     TEXT          NULL COMMENT '字段说明投影',
    synonyms_json   JSON          NULL COMMENT '同义词投影',
    created_at      DATETIME(3)   NULL,
    updated_at      DATETIME(3)   NULL,
    model_code      VARCHAR(200)  NOT NULL COMMENT '扩展列：模型编码',
    column_id       VARCHAR(1000) NOT NULL COMMENT '扩展列：字段唯一ID',
    column_name     VARCHAR(200)  NOT NULL COMMENT '扩展列：字段中文名',
    column_comment  VARCHAR(1000) NOT NULL COMMENT '扩展列：字段描述',
    few_shot        TEXT          NULL COMMENT '扩展列：值枚举逗号分隔',
    data_type       VARCHAR(20)   NULL COMMENT '扩展列：字段值类型',
    synonyms        VARCHAR(300)  NULL COMMENT '扩展列：同义词',
    vector_uuid     VARCHAR(400)  NULL COMMENT '扩展列：向量库数据id',
    default_recall  TINYINT       NOT NULL DEFAULT 0 COMMENT '扩展列：默认召回',
    analyze_suggest TINYINT       NOT NULL DEFAULT 0 COMMENT '扩展列：分析建议',
    metric_formula  VARCHAR(500)  NULL COMMENT '扩展列：口径公式',
    aggregation     VARCHAR(20)   NULL COMMENT '扩展列：默认聚合方式',
    default_filter  VARCHAR(500)  NULL COMMENT '扩展列：默认过滤条件',
    is_time_field   TINYINT       NOT NULL DEFAULT 0 COMMENT '扩展列：是否时间字段',
    yn              TINYINT       NOT NULL DEFAULT 1 COMMENT '扩展列：是否有效',
    PRIMARY KEY (id),
    UNIQUE KEY uk_data_fields_uuid (field_uuid),
    KEY idx_data_fields_model_code (model_code, yn),
    KEY idx_data_fields_model (model_id, field_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据问数字段目录';

CREATE TABLE IF NOT EXISTS data_relations (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    relation_uuid  CHAR(36)     NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    from_model_id  CHAR(36)     NULL COMMENT 'data_models.model_uuid',
    to_model_id    CHAR(36)     NULL COMMENT 'data_models.model_uuid',
    relation_kind  VARCHAR(32)  NULL COMMENT '关系类型投影',
    join_condition VARCHAR(512) NULL COMMENT '连接条件投影',
    created_at     DATETIME(3)  NULL,
    updated_at     DATETIME(3)  NULL,
    from_model     VARCHAR(50)  NOT NULL COMMENT '扩展列：左模型编码',
    from_column    VARCHAR(100) NOT NULL COMMENT '扩展列：左模型列标识',
    to_model       VARCHAR(50)  NOT NULL COMMENT '扩展列：右模型编码',
    to_column      VARCHAR(100) NOT NULL COMMENT '扩展列：右模型列标识',
    join_type      VARCHAR(20)  NOT NULL DEFAULT 'many_to_one' COMMENT '扩展列：关系类型',
    description    VARCHAR(200) NOT NULL DEFAULT '' COMMENT '扩展列：关系说明',
    enabled        TINYINT      NOT NULL DEFAULT 1 COMMENT '扩展列：是否启用',
    PRIMARY KEY (id),
    UNIQUE KEY uk_data_relations_uuid (relation_uuid),
    KEY idx_data_relations_from (from_model, enabled),
    KEY idx_data_relations_to (to_model, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据问数模型关系';

CREATE TABLE IF NOT EXISTS data_metrics (
    id             BIGINT        NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    metric_uuid    CHAR(36)      NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id  VARCHAR(64)   NULL COMMENT '空为系统目录',
    metric_name    VARCHAR(128)  NULL COMMENT '指标名投影',
    definition_sql TEXT          NULL COMMENT '口径表达式投影',
    description    TEXT          NULL COMMENT '指标说明投影',
    status         TINYINT       NOT NULL DEFAULT 1 COMMENT '是否启用',
    created_at     DATETIME(3)   NULL,
    updated_at     DATETIME(3)   NULL,
    metric_code    VARCHAR(100)  NOT NULL COMMENT '扩展列：指标编码',
    display_name   VARCHAR(200)  NOT NULL COMMENT '扩展列：指标中文名',
    synonyms       VARCHAR(500)  NULL COMMENT '扩展列：同义词',
    model_code     VARCHAR(50)   NOT NULL COMMENT '扩展列：归属模型编码',
    formula        VARCHAR(1000) NOT NULL COMMENT '扩展列：口径表达式',
    aggregation    VARCHAR(20)   NULL COMMENT '扩展列：默认聚合方式',
    unit           VARCHAR(20)   NULL COMMENT '扩展列：单位',
    time_column    VARCHAR(100)  NULL COMMENT '扩展列：时间口径列',
    default_filter VARCHAR(500)  NULL COMMENT '扩展列：口径默认过滤条件',
    PRIMARY KEY (id),
    UNIQUE KEY uk_data_metrics_uuid (metric_uuid),
    UNIQUE KEY uk_data_metrics_code (metric_code),
    KEY idx_data_metrics_model (model_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据问数业务指标字典';

-- sales_data 已移出生产 schema（spec 034 第 6 批）：示例数据集见 db/examples/sales_data.sql，
-- 以 runtime_resources purpose=example_dataset 登记，问数演示前手动导入。

CREATE TABLE IF NOT EXISTS feed_units (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT 'legacy 主键',
    unit_id            CHAR(36)       NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id      VARCHAR(64)    NULL COMMENT '发布者',
    unit_kind          VARCHAR(32)    NOT NULL DEFAULT 'featured_conversation' COMMENT 'hotspot_report/featured_conversation',
    title              VARCHAR(512)   NOT NULL COMMENT '展示标题',
    summary_text       TEXT           NULL COMMENT '展示摘要',
    tags_json          JSON           NULL COMMENT '标签数组',
    cover_resource_id  CHAR(36)       NULL COMMENT '封面 runtime_resources.resource_id',
    source_key         VARCHAR(128)   NULL COMMENT '来源键（精品会话为原 session_id）',
    status             VARCHAR(32)    NOT NULL DEFAULT 'OFFLINE' COMMENT 'ONLINE/OFFLINE',
    created_at         DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at         DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '业务更新时间',
    featured_id        VARCHAR(64)    NOT NULL COMMENT '扩展列：公共精品ID',
    session_id         VARCHAR(128)   NOT NULL COMMENT '扩展列：原会话ID',
    cover_resource_key VARCHAR(512)   NULL COMMENT '扩展列：封面资源key',
    cover_url          VARCHAR(1024)  NULL COMMENT '扩展列：封面预览地址',
    sort_order         INT            NOT NULL DEFAULT 0 COMMENT '扩展列：排序值',
    published_by       VARCHAR(64)    NULL COMMENT '扩展列：发布人',
    published_at       DATETIME(3)    NULL COMMENT '扩展列：发布时间',
    updated_by         VARCHAR(64)    NULL COMMENT '扩展列：最后更新人',
    deleted            TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '扩展列：软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_feed_units_unit_id (unit_id),
    UNIQUE KEY uk_feed_units_featured_id (featured_id),
    UNIQUE KEY uk_feed_units_session_id (session_id),
    KEY idx_feed_units_kind_status (unit_kind, status, deleted, sort_order DESC, id DESC),
    KEY idx_feed_units_owner (owner_user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Feed 单元（精品会话迁入）';

CREATE TABLE IF NOT EXISTS spaces_shares (
    share_id      CHAR(36)    NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '分享者',
    unit_id       CHAR(36)    NOT NULL COMMENT 'feed_units.unit_id',
    share_kind    VARCHAR(32) NOT NULL DEFAULT 'featured_conversation' COMMENT '分享类型',
    visibility    VARCHAR(32) NOT NULL DEFAULT 'public' COMMENT 'public/private',
    status        VARCHAR(32) NOT NULL DEFAULT 'OFFLINE' COMMENT 'ONLINE/OFFLINE',
    created_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (share_id),
    UNIQUE KEY uk_spaces_shares_unit_kind (unit_id, share_kind),
    KEY idx_spaces_shares_owner (owner_user_id, status),
    KEY idx_spaces_shares_unit (unit_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='精品会话分享';

CREATE TABLE IF NOT EXISTS feed_surface_state (
    surface_key   VARCHAR(128) NOT NULL COMMENT '展示面键，如 featured_conversations',
    item_key      VARCHAR(128) NOT NULL COMMENT '条目键，如 featured_id',
    owner_user_id VARCHAR(64)  NULL,
    state_json    JSON         NULL COMMENT '展示状态',
    sort_no       INT          NOT NULL DEFAULT 0 COMMENT '排序',
    updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (surface_key, item_key),
    KEY idx_feed_surface_state_owner (owner_user_id, surface_key, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Feed 展示面状态（精品排序与状态）';


-- ===== 数据搬运（账号密码原样迁，BCrypt 哈希不重算）=====
INSERT IGNORE INTO identity_users (id, user_id, login_name, nickname, role, status,
    first_seen_at, last_seen_at, last_login_at, created_at, updated_at, deleted,
    username, last_ip, last_user_agent)
SELECT id, user_id, login_name, nickname, role, status,
    first_seen_at, last_seen_at, last_login_at, create_time, update_time, deleted,
    username, last_ip, last_user_agent
FROM user_account;

INSERT IGNORE INTO identity_credentials (credential_id, user_id, credential_kind, secret_hash, status, created_at, updated_at)
SELECT UUID(), user_id, 'password', password_hash, 'active', create_time, update_time
FROM user_account WHERE password_hash IS NOT NULL AND password_hash <> '';

INSERT IGNORE INTO identity_credentials (credential_id, user_id, credential_kind, secret_hash, status, created_at, updated_at)
SELECT UUID(), user_id, 'token_digest', token_digest, 'active', create_time, update_time
FROM user_account WHERE token_digest IS NOT NULL AND token_digest <> '';

INSERT IGNORE INTO device_nodes (device_id, user_id, device_key, device_kind, device_name, last_seen_at, status, created_at, updated_at)
SELECT UUID(), user_id,
       SHA2(CONCAT_WS('|', COALESCE(device_name,''), COALESCE(user_agent,'')), 256),
       'browser', MAX(device_name), MAX(last_seen_at), 'active', MIN(created_at), MAX(last_seen_at)
FROM user_auth_session
GROUP BY user_id, SHA2(CONCAT_WS('|', COALESCE(device_name,''), COALESCE(user_agent,'')), 256);

INSERT IGNORE INTO identity_sessions (session_id, user_id, refresh_token_hash, device_id, device_name, ip, user_agent,
    expires_at, last_seen_at, revoked_at, created_at)
SELECT s.session_id, s.user_id, s.refresh_token_hash, d.device_id, s.device_name, s.ip, s.user_agent,
    s.expires_at, s.last_seen_at, s.revoked_at, s.created_at
FROM user_auth_session s
LEFT JOIN device_nodes d ON d.user_id = s.user_id
  AND d.device_key = SHA2(CONCAT_WS('|', COALESCE(s.device_name,''), COALESCE(s.user_agent,'')), 256);

INSERT IGNORE INTO device_client_contexts (context_id, user_id, device_id, client_kind, context_json, created_at, updated_at)
SELECT UUID(), user_id, device_id, 'web',
       JSON_OBJECT('deviceName', device_name, 'lastSeenAt', DATE_FORMAT(last_seen_at, '%Y-%m-%d %H:%i:%s')),
       created_at, updated_at
FROM device_nodes;

-- API Key：SQL 层无主密钥，先以 legacy-plain 引用搬运；应用在配置
-- CUTE_SECRET_MASTER_KEY 后首次读取自动重加密为 aes-gcm:v1 并回写。
INSERT IGNORE INTO runtime_providers (id, provider_id, owner_user_id, provider_name, base_url,
    secret_ref, secret_ciphertext, status, created_at, updated_at,
    api_id, completions_path, api_mode, responses_path, embeddings_path)
SELECT id, UUID(), NULL, api_id, base_url,
    'legacy-plain', CONCAT('legacy-plain:', api_key), status, create_time, update_time,
    api_id, completions_path, api_mode, responses_path, embeddings_path
FROM ai_client_api;

INSERT IGNORE INTO runtime_provider_models (id, model_uuid, owner_user_id, provider_id, model_name,
    capabilities_json, status, last_probe_at, created_at, updated_at,
    model_id, api_id, model_usage, supports_thinking, supports_image,
    responses_probe_status, responses_probe_error, context_window, model_type)
SELECT m.id, UUID(), NULL, p.provider_id, m.model_name,
    JSON_OBJECT('supportsThinking', m.supports_thinking, 'supportsImage', m.supports_image,
                'contextWindow', m.context_window),
    m.status, m.responses_probe_at, m.create_time, m.update_time,
    m.model_id, m.api_id, m.model_usage, m.supports_thinking, m.supports_image,
    m.responses_probe_status, m.responses_probe_error, m.context_window, m.model_type
FROM ai_client_model m
LEFT JOIN runtime_providers p ON p.api_id = m.api_id COLLATE utf8mb4_unicode_ci;

INSERT IGNORE INTO runtime_tool_servers (id, tool_server_id, owner_user_id, server_name, transport,
    endpoint, config_json, secret_ref, status, created_at, updated_at,
    mcp_id, transport_config, client_scope, required_capabilities_json, cooldown_seconds, request_timeout)
SELECT id, UUID(), NULL, mcp_name, transport_type,
    NULL, NULL, NULL, COALESCE(status, 1), create_time, update_time,
    mcp_id, transport_config, client_scope, required_capabilities_json, cooldown_seconds, request_timeout
FROM ai_client_tool_mcp;

INSERT IGNORE INTO data_models (id, model_uuid, owner_user_id, model_name, description, source_kind, status,
    code, type, name, content, use_prompt, business_prompt, yn)
SELECT id, UUID(), NULL, name, use_prompt, type, yn,
    code, type, name, content, use_prompt, business_prompt, yn
FROM chat_model_info;

INSERT IGNORE INTO data_fields (id, field_uuid, model_id, field_name, field_type, description, synonyms_json,
    model_code, column_id, column_name, column_comment, few_shot, data_type, synonyms, vector_uuid,
    default_recall, analyze_suggest, metric_formula, aggregation, default_filter, is_time_field, yn)
SELECT s.id, UUID(), dm.model_uuid, s.column_id, s.data_type, s.column_comment,
    CASE WHEN s.synonyms IS NULL THEN NULL ELSE JSON_ARRAY(s.synonyms) END,
    s.model_code, s.column_id, s.column_name, s.column_comment, s.few_shot, s.data_type, s.synonyms,
    s.vector_uuid, s.default_recall, s.analyze_suggest, s.metric_formula, s.aggregation,
    s.default_filter, s.is_time_field, s.yn
FROM chat_model_schema s
LEFT JOIN data_models dm ON dm.code = s.model_code COLLATE utf8mb4_unicode_ci AND dm.yn = 1;

INSERT IGNORE INTO data_relations (id, relation_uuid, from_model_id, to_model_id, relation_kind, join_condition,
    from_model, from_column, to_model, to_column, join_type, description, enabled)
SELECT r.id, UUID(), fm.model_uuid, tm.model_uuid, r.join_type,
    CONCAT(r.from_model, '.', r.from_column, ' = ', r.to_model, '.', r.to_column),
    r.from_model, r.from_column, r.to_model, r.to_column, r.join_type, r.description, r.enabled
FROM chat_model_relation r
LEFT JOIN data_models fm ON fm.code = r.from_model COLLATE utf8mb4_unicode_ci AND fm.yn = 1
LEFT JOIN data_models tm ON tm.code = r.to_model COLLATE utf8mb4_unicode_ci AND tm.yn = 1;

INSERT IGNORE INTO data_metrics (id, metric_uuid, owner_user_id, metric_name, definition_sql, description, status,
    metric_code, display_name, synonyms, model_code, formula, aggregation, unit, time_column, default_filter)
SELECT id, UUID(), NULL, display_name, formula, description, status,
    metric_code, display_name, synonyms, model_code, formula, aggregation, unit, time_column, default_filter
FROM chat_metric;

INSERT IGNORE INTO feed_units (id, unit_id, owner_user_id, unit_kind, title, summary_text, tags_json,
    cover_resource_id, source_key, status, created_at, updated_at,
    featured_id, session_id, cover_resource_key, cover_url, sort_order,
    published_by, published_at, updated_by, deleted)
SELECT f.id, UUID(), f.published_by, 'featured_conversation', f.title, f.summary, f.tags_json,
    (SELECT r.resource_id FROM runtime_resources r WHERE r.storage_key = f.cover_resource_key LIMIT 1),
    f.session_id, f.status, f.create_time, f.updated_at,
    f.featured_id, f.session_id, f.cover_resource_key, f.cover_url, f.sort_order,
    f.published_by, f.published_at, f.updated_by, f.deleted
FROM ai_agent_featured_conversation f;

INSERT IGNORE INTO spaces_shares (share_id, owner_user_id, unit_id, share_kind, visibility, status, created_at, updated_at)
SELECT UUID(), owner_user_id, unit_id, 'featured_conversation', 'public', status, created_at, updated_at
FROM feed_units WHERE unit_kind = 'featured_conversation' AND deleted = 0;

INSERT INTO feed_surface_state (surface_key, item_key, owner_user_id, state_json, sort_no, updated_at)
SELECT 'featured_conversations', featured_id, owner_user_id,
       JSON_OBJECT('status', status, 'sessionId', session_id), sort_order, updated_at
FROM feed_units WHERE unit_kind = 'featured_conversation' AND deleted = 0
ON DUPLICATE KEY UPDATE state_json = VALUES(state_json), sort_no = VALUES(sort_no), updated_at = VALUES(updated_at);

-- sales_data 示例数据集登记为 resource 后移出生产 schema（数据本体见 db/examples/sales_data.sql）
INSERT INTO runtime_resources (resource_id, owner_user_id, purpose, home_path, storage_key, file_name,
    mime_type, status, metadata_json, deleted, created_at, updated_at)
SELECT UUID(), NULL, 'example_dataset', 'db/examples/sales_data.sql', 'examples/sales_data.sql',
    'sales_data.sql', 'application/sql', 'ready',
    JSON_OBJECT('dataset', 'sales_data', 'kind', 'example'), 0, NOW(3), NOW(3)
WHERE NOT EXISTS (SELECT 1 FROM runtime_resources WHERE storage_key = 'examples/sales_data.sql');

-- ===== 旧表退役 =====
DROP TABLE IF EXISTS user_auth_session;
DROP TABLE IF EXISTS user_account;
DROP TABLE IF EXISTS ai_client_model;
DROP TABLE IF EXISTS ai_client_api;
DROP TABLE IF EXISTS ai_client_tool_mcp;
DROP TABLE IF EXISTS chat_model_schema;
DROP TABLE IF EXISTS chat_model_relation;
DROP TABLE IF EXISTS chat_metric;
DROP TABLE IF EXISTS chat_model_info;
DROP TABLE IF EXISTS ai_agent_featured_conversation;
DROP TABLE IF EXISTS sales_data;
