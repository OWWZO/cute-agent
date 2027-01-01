-- =============================================================================
-- Cute-agent database schema snapshot
--
-- The live MySQL ai-agent-station schema is authoritative. This file is a
-- synchronized initialization/reference snapshot and may lag behind it.
--
-- spec 034 第 3 批：工具/子 Agent/恢复 canonical 表
--   runtime_tool_calls / runtime_tool_outputs / runtime_tool_output_payloads
--   runtime_llm_calls / runtime_llm_provider_state / runtime_llm_reasoning / agent_token_usage
--   runtime_work_items（run + background，runtime_run_view 为 run 视图）
--   agent_subagent_spawns / agent_ancestors / agent_subagent_progress*
--   agent_message_mailbox / runtime_agent_todo_snapshots / runtime_interactions
--   agent_recovery_owners / agent_restart_checkpoints
-- canvas_publish / code_interpreter 工具与表已删除；四类结构化输出走 typed payload。
--
-- Agent assembly config (not execution facts):
--   agent_definitions — custom SubAgent definitions for Agent tool
--
-- Agent Browser external resource mapping (not a ledger table): runtime_browser_tasks
--
-- Do NOT add as a second main path:
--   ai_agent_message*, ai_agent_turn, ai_agent_transcript_block,
--   ai_agent_display_event, ai_agent_session_memory
-- =============================================================================

CREATE TABLE IF NOT EXISTS user_account (
    id               BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    user_id          VARCHAR(64)    NOT NULL COMMENT '稳定用户ID，供 JWT sub 和业务 ownership 使用',
    token_digest     VARCHAR(128)   NOT NULL COMMENT 'Cookie token 摘要',
    status           TINYINT        NOT NULL DEFAULT 1 COMMENT '1=有效,0=失效',
    first_seen_at    DATETIME(3)    NOT NULL COMMENT '首次访问时间',
    last_seen_at     DATETIME(3)    NOT NULL COMMENT '最近访问时间',
    last_ip          VARCHAR(128)   NULL COMMENT '最近访问IP',
    last_user_agent  VARCHAR(512)   NULL COMMENT '最近访问UA',
    username         VARCHAR(64)    NULL COMMENT '旧访客用户名，迁移后继续保留',
    create_time      DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time      DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted          TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    login_name       VARCHAR(64)    NULL COMMENT '规范化登录名（trim + lower-case）',
    password_hash    VARCHAR(255)   NULL COMMENT 'BCrypt 密文；legacy 回填前允许为空',
    nickname         VARCHAR(64)    NULL COMMENT '展示昵称',
    role             VARCHAR(32)    NOT NULL DEFAULT 'USER' COMMENT 'USER 或 ADMIN',
    last_login_at    DATETIME       NULL COMMENT '最近登录时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_account_user_id (user_id),
    UNIQUE KEY uk_user_account_token_digest (token_digest),
    UNIQUE KEY uk_user_account_login_name (login_name),
    KEY idx_user_account_last_seen (deleted, last_seen_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='账号表';

CREATE TABLE IF NOT EXISTS user_auth_session (
    session_id          CHAR(36)     NOT NULL COMMENT 'refresh session UUID',
    user_id             VARCHAR(64)  NOT NULL COMMENT 'user_account.user_id',
    refresh_token_hash  CHAR(64)     NOT NULL COMMENT 'refresh token SHA-256，不保存原文',
    device_name         VARCHAR(128) NULL COMMENT '设备名称',
    ip                  VARCHAR(128) NULL COMMENT '登录 IP',
    user_agent          VARCHAR(512) NULL COMMENT '登录 User-Agent',
    expires_at          DATETIME     NOT NULL COMMENT 'refresh 会话过期时间',
    last_seen_at        DATETIME     NOT NULL COMMENT '最近使用时间',
    revoked_at          DATETIME     NULL COMMENT '吊销时间',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (session_id),
    UNIQUE KEY uk_user_auth_session_refresh_hash (refresh_token_hash),
    KEY idx_user_auth_session_user (user_id, revoked_at, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='账号 refresh 会话';

CREATE TABLE IF NOT EXISTS ai_client_api (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '自增主键ID',
    api_id           VARCHAR(64)   NOT NULL COMMENT '全局唯一配置ID',
    base_url         VARCHAR(255)  NOT NULL COMMENT 'API基础URL',
    api_key          VARCHAR(255)  NOT NULL COMMENT 'API密钥',
    completions_path VARCHAR(255)  NOT NULL COMMENT '补全API路径',
    api_mode         VARCHAR(24)   NOT NULL DEFAULT 'responses' COMMENT 'responses|chat_completions',
    responses_path   VARCHAR(255)  NULL DEFAULT '/responses' COMMENT 'Responses API路径',
    embeddings_path  VARCHAR(255)  NOT NULL COMMENT '嵌入API路径',
    status           TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：0-禁用，1-启用',
    create_time      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_api_id (api_id),
    KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='OpenAI API配置表';

CREATE TABLE IF NOT EXISTS ai_client_model (
    id          BIGINT        NOT NULL AUTO_INCREMENT COMMENT '自增主键ID',
    model_id    VARCHAR(64)   NOT NULL COMMENT '全局唯一模型ID',
    api_id      VARCHAR(64)   NOT NULL COMMENT '关联的API配置ID',
    model_usage VARCHAR(128)  NOT NULL DEFAULT '缺省的' COMMENT '模型用途',
    supports_thinking TINYINT NOT NULL DEFAULT 0 COMMENT 'support deep thinking',
    supports_image TINYINT NOT NULL DEFAULT 0 COMMENT 'support image input',
    responses_probe_status VARCHAR(24) NOT NULL DEFAULT 'NOT_CHECKED' COMMENT 'NOT_REQUIRED|NOT_CHECKED|PASSED|FAILED',
    responses_probe_at DATETIME(3) NULL COMMENT '最近一次真实 Responses 探测时间',
    responses_probe_error VARCHAR(1024) NULL COMMENT '脱敏后的探测错误',
    context_window INT       NULL DEFAULT NULL COMMENT 'context window tokens',
    model_name  VARCHAR(64)   NOT NULL COMMENT '模型名称',
    model_type  VARCHAR(32)   NOT NULL COMMENT '模型类型：openai、deepseek、claude',
    status      TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：0-禁用，1-启用',
    create_time DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_model_id (model_id),
    KEY idx_api_config_id (api_id),
    KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='聊天模型配置表';

CREATE TABLE IF NOT EXISTS ai_client_tool_mcp (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    mcp_id           VARCHAR(64)   NOT NULL COMMENT 'MCP名称',
    mcp_name         VARCHAR(50)   NOT NULL COMMENT 'MCP名称',
    transport_type   VARCHAR(20)   NOT NULL COMMENT '传输类型(sse/stdio)',
    transport_config VARCHAR(1024) NULL COMMENT '传输配置(sse/stdio)',
    client_scope     VARCHAR(24)   NOT NULL DEFAULT 'SHARED' COMMENT 'SHARED|PER_REQUEST|CUSTOM',
    required_capabilities_json JSON NULL COMMENT '必需能力子集',
    cooldown_seconds INT           NOT NULL DEFAULT 60 COMMENT '服务冷却秒数',
    request_timeout  INT           NULL DEFAULT 180 COMMENT '请求超时时间(分钟)',
    status           TINYINT(1)    NULL DEFAULT 1 COMMENT '状态(0:禁用,1:启用)',
    create_time      DATETIME      NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time      DATETIME      NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_mcp_id (mcp_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='MCP客户端配置表';

-- ai_agent_session_capability 已退役（spec 034 第 5 批，见文末读模型表）

-- ai_agent_sub_agent_definition 已退役（spec 034 第 5 批，见文末读模型表）

CREATE TABLE IF NOT EXISTS chat_model_info (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  code varchar(50) NOT NULL COMMENT '模型编码',
  type varchar(10) NOT NULL COMMENT '模型类型TABLE,SQL',
  name varchar(100) DEFAULT NULL COMMENT '模型名称',
  content text NOT NULL COMMENT '模型内容，表或者sql',
  use_prompt text COMMENT '模型使用说明',
  business_prompt text COMMENT '模型业务限定提示词',
  yn tinyint NOT NULL DEFAULT '1' COMMENT '是否有效',
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS chat_model_schema (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  model_code varchar(200) NOT NULL COMMENT '模型编码',
  column_id varchar(1000) NOT NULL COMMENT '字段唯一ID',
  column_name varchar(200) NOT NULL COMMENT '字段中文名',
  column_comment varchar(1000) NOT NULL COMMENT '字段描述',
  few_shot text COMMENT '值枚举逗号分隔',
  data_type varchar(20) DEFAULT NULL COMMENT '字段值类型',
  synonyms varchar(300) DEFAULT NULL COMMENT '同义词',
  vector_uuid varchar(400) DEFAULT NULL COMMENT '向量库数据id',
  default_recall tinyint NOT NULL DEFAULT '0' COMMENT '默认召回',
  analyze_suggest tinyint NOT NULL DEFAULT '0' COMMENT '分析建议0可选，-1禁止用于分析维度，1建议',
  metric_formula varchar(500) DEFAULT NULL COMMENT '口径公式，例如 pay_amount - refund_amount',
  aggregation varchar(20) DEFAULT NULL COMMENT '默认聚合方式 sum/count/avg/min/max',
  default_filter varchar(500) DEFAULT NULL COMMENT '默认过滤条件，例如 status <> ''cancelled''',
  is_time_field tinyint NOT NULL DEFAULT '0' COMMENT '是否时间字段：0否/1是',
  yn tinyint NOT NULL DEFAULT '1' COMMENT '是否有效',
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS chat_model_relation (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  from_model varchar(50) NOT NULL COMMENT '左模型编码',
  from_column varchar(100) NOT NULL COMMENT '左模型列标识',
  to_model varchar(50) NOT NULL COMMENT '右模型编码',
  to_column varchar(100) NOT NULL COMMENT '右模型列标识',
  join_type varchar(20) NOT NULL DEFAULT 'many_to_one' COMMENT '关系类型：many_to_one/one_to_many/one_to_one',
  description varchar(200) NOT NULL DEFAULT '' COMMENT '关系说明，例如 下单客户',
  enabled tinyint NOT NULL DEFAULT '1' COMMENT '是否启用：1是/0否',
  PRIMARY KEY (id),
  KEY idx_from_model (from_model, enabled),
  KEY idx_to_model (to_model, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='问数模型关系（JOIN 提示与白名单）';

CREATE TABLE IF NOT EXISTS chat_metric (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  metric_code varchar(100) NOT NULL COMMENT '指标编码，SQL 中以 metric:<code> 引用',
  display_name varchar(200) NOT NULL COMMENT '指标中文名',
  synonyms varchar(500) DEFAULT NULL COMMENT '同义词，逗号分隔',
  model_code varchar(50) NOT NULL COMMENT '归属模型编码',
  formula varchar(1000) NOT NULL COMMENT '口径表达式，例如 pay_amount - refund_amount',
  aggregation varchar(20) DEFAULT NULL COMMENT '默认聚合方式 sum/count/avg/min/max',
  unit varchar(20) DEFAULT NULL COMMENT '单位',
  time_column varchar(100) DEFAULT NULL COMMENT '时间口径列',
  default_filter varchar(500) DEFAULT NULL COMMENT '口径默认过滤条件',
  description varchar(500) DEFAULT NULL COMMENT '指标说明',
  status tinyint NOT NULL DEFAULT '1' COMMENT '是否启用：1是/0否',
  PRIMARY KEY (id),
  UNIQUE KEY uk_chat_metric_code (metric_code),
  KEY idx_chat_metric_model (model_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='问数业务指标字典';

CREATE TABLE IF NOT EXISTS sales_data (
    row_id INT PRIMARY KEY COMMENT '行 ID',
    order_id VARCHAR(50) DEFAULT NULL COMMENT '订单 ID',
    order_date DATE  COMMENT '订单日期',
    ship_date DATE COMMENT '发货日期',
    ship_mode VARCHAR(50) DEFAULT NULL COMMENT '邮寄方式',
    customer_id VARCHAR(50) DEFAULT NULL COMMENT '客户 ID',
    customer_name VARCHAR(100) DEFAULT NULL COMMENT '客户名称',
    segment VARCHAR(50) DEFAULT NULL COMMENT '细分',
    city VARCHAR(100) DEFAULT NULL COMMENT '城市',
    state_province VARCHAR(100) DEFAULT NULL COMMENT '省/自治区',
    country VARCHAR(100) DEFAULT NULL COMMENT '国家',
    region VARCHAR(50) DEFAULT NULL COMMENT '地区',
    product_id VARCHAR(50) DEFAULT NULL COMMENT '产品 ID',
    category VARCHAR(50) DEFAULT NULL COMMENT '产品类别',
    sub_category VARCHAR(50) DEFAULT NULL COMMENT '产品子类别',
    product_name VARCHAR(255) DEFAULT NULL COMMENT '产品名称',
    sales DECIMAL(10, 4) DEFAULT NULL COMMENT '销售额',
    quantity INT DEFAULT NULL COMMENT '销售数量',
    discount DECIMAL(10, 4) DEFAULT NULL COMMENT '折扣',
    profit DECIMAL(10, 4) DEFAULT NULL COMMENT '利润'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


-- ai_agent_dialogue_session 已退役（spec 034 第 1 批）：拆 sessions + agent_agents，见文末骨架表。












-- ai_agent_artifact 已退役（spec 034 第 5 批，见文末读模型表）

-- ai_agent_timeline_item 已退役（spec 034 第 5 批，见文末读模型表）

CREATE TABLE IF NOT EXISTS ai_agent_featured_conversation (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    featured_id        VARCHAR(64)    NOT NULL COMMENT '公共精品ID',
    session_id         VARCHAR(128)   NOT NULL COMMENT '原会话ID',
    title              VARCHAR(256)   NOT NULL COMMENT '展示标题',
    summary            TEXT           NULL COMMENT '展示摘要',
    cover_resource_key VARCHAR(512)   NULL COMMENT '封面资源key',
    cover_url          VARCHAR(1024)  NULL COMMENT '封面预览地址',
    tags_json          JSON           NULL COMMENT '标签数组',
    sort_order         INT            NOT NULL DEFAULT 0 COMMENT '排序值',
    status             VARCHAR(16)    NOT NULL DEFAULT 'OFFLINE' COMMENT 'ONLINE/OFFLINE',
    published_by       VARCHAR(64)    NULL COMMENT '发布人',
    published_at       DATETIME(3)    NULL COMMENT '发布时间',
    updated_by         VARCHAR(64)    NULL COMMENT '最后更新人',
    updated_at         DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '业务更新时间',
    create_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted            TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_featured_conversation_featured_id (featured_id),
    UNIQUE KEY uk_featured_conversation_session_id (session_id),
    KEY idx_featured_conversation_status_sort (status, deleted, sort_order DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='精品会话发布表';






-- 会话 Todo + 后台运行任务（非 Execution Ledger）


-- 用户中途输入与后台任务通知共用同一套会话级投递队列。
-- 数据库是唯一事实源；内存队列只作为唤醒提示，不能承载未落库消息。

CREATE TABLE IF NOT EXISTS ai_agent_external_event (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    event_id           VARCHAR(64)    NOT NULL COMMENT '事件唯一ID（幂等/重放定位）',
    source             VARCHAR(32)    NOT NULL COMMENT '来源：shell|github|generic',
    event_type         VARCHAR(64)    NOT NULL COMMENT '事件类型：shell.completed|github.push|...',
    idempotency_key    VARCHAR(160)   NOT NULL COMMENT '幂等键',
    target_session_id  VARCHAR(128)   NULL COMMENT '路由到的目标会话',
    delivery_mode      VARCHAR(16)    NOT NULL COMMENT 'WAKE_NOW|INBOX_ONLY',
    trust_level        VARCHAR(32)    NOT NULL COMMENT 'INTERNAL|UNTRUSTED_EXTERNAL',
    summary            VARCHAR(1024)  NULL COMMENT '给模型/审计看的摘要',
    payload_json       MEDIUMTEXT     NULL COMMENT '受限字段载荷',
    occurred_at_ms     BIGINT         NOT NULL COMMENT '事件发生时间 epoch ms',
    received_at_ms     BIGINT         NOT NULL COMMENT 'Java 接收时间 epoch ms',
    status             VARCHAR(16)    NOT NULL COMMENT 'RECEIVED|ROUTED|IGNORED|FAILED|REJECTED',
    error_msg          VARCHAR(512)   NULL COMMENT '失败/忽略原因',
    replay_count       INT            NOT NULL DEFAULT 0 COMMENT '手动重放次数',
    create_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted            TINYINT(1)     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_external_event_idem (source, idempotency_key, deleted),
    UNIQUE KEY uk_external_event_id (event_id, deleted),
    KEY idx_external_event_session (target_session_id, received_at_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='内部/外部事件审计与路由记录';

CREATE TABLE IF NOT EXISTS ai_agent_event_subscription (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    source             VARCHAR(32)    NOT NULL COMMENT '来源：github|generic',
    filter_json        VARCHAR(1024)  NULL COMMENT '扁平 JSON 过滤条件，按 key=value 匹配',
    target_session_id  VARCHAR(128)   NOT NULL COMMENT '目标会话ID',
    delivery_mode      VARCHAR(16)    NOT NULL DEFAULT 'INBOX_ONLY' COMMENT 'WAKE_NOW|INBOX_ONLY',
    enabled            TINYINT(1)     NOT NULL DEFAULT 1,
    create_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted            TINYINT(1)     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_event_sub_source (source, enabled, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='外部事件订阅规则';

-- ai_agent_kernel_browser_session 已退役（spec 034 第 5 批，见文末读模型表）

-- =============================================================================
-- IM 渠道（specs/027-im-channel-qq）
-- 不属于 Execution Ledger：绑定与平台身份是渠道侧配置，不是执行事实。
-- =============================================================================

-- ai_agent_channel_binding 已退役（spec 034 第 5 批，见文末读模型表）

-- ai_agent_channel_identity 已退役（spec 034 第 5 批，见文末读模型表）

-- =============================================================================
-- Hotspot (AI热点) schema snapshot — mirrors db/migrations/2026122*_hotspot_*.sql
-- =============================================================================

CREATE TABLE IF NOT EXISTS hotspot_source (
    id                  VARCHAR(128)  NOT NULL,
    name                VARCHAR(255)  NOT NULL,
    kind                VARCHAR(32)   NOT NULL,
    config              JSON          NOT NULL,
    tags                JSON          NOT NULL,
    owner_entity_id     VARCHAR(128)  NULL,
    tier                VARCHAR(16)   NOT NULL DEFAULT 'T2',
    selection_class     VARCHAR(64)   NULL,
    participation_mode  VARCHAR(32)   NOT NULL DEFAULT 'editorial',
    signal_group_id     VARCHAR(128)  NULL,
    uses                JSON          NULL,
    interval_minutes    INT           NOT NULL DEFAULT 30,
    site_fulltext       TINYINT(1)    NOT NULL DEFAULT 1,
    syndicate_fulltext  TINYINT(1)    NOT NULL DEFAULT 0,
    enabled             TINYINT(1)    NOT NULL DEFAULT 1,
    health              VARCHAR(16)   NOT NULL DEFAULT 'unknown',
    fail_count          INT           NOT NULL DEFAULT 0,
    last_fetch_at       DATETIME(3)   NULL,
    last_ok_at          DATETIME(3)   NULL,
    last_error          TEXT          NULL,
    `cursor`            JSON          NULL,
    next_fetch_at       DATETIME(3)   NULL,
    icon_url            VARCHAR(2048) NULL,
    icon_checked_at     DATETIME(3)   NULL,
    created_at          DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at          DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_hotspot_source_due (enabled, next_fetch_at),
    KEY idx_hotspot_source_kind (kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='热点信源';

CREATE TABLE IF NOT EXISTS hotspot_fetch_run (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    source_id     VARCHAR(128)  NOT NULL,
    started_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at   DATETIME(3)   NULL,
    status        VARCHAR(16)   NOT NULL DEFAULT 'running',
    found_count   INT           NOT NULL DEFAULT 0,
    new_count     INT           NOT NULL DEFAULT 0,
    error         TEXT          NULL,
    detail        JSON          NULL,
    PRIMARY KEY (id),
    KEY idx_hotspot_fetch_run_source (source_id, started_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='热点抓取记录';

CREATE TABLE IF NOT EXISTS hotspot_article (
    id                      VARCHAR(80)   NOT NULL,
    source_id               VARCHAR(128)  NOT NULL,
    identity_key            VARCHAR(255)  NOT NULL,
    url                     VARCHAR(2048) NOT NULL,
    title                   VARCHAR(1024) NOT NULL,
    author                  VARCHAR(255)  NULL,
    language                VARCHAR(16)   NULL,
    published_at            DATETIME(3)   NULL,
    published_at_claim      DATETIME(3)   NULL,
    publication_time        VARCHAR(40)   NULL,
    discovered_at           DATETIME(3)   NOT NULL,
    source_updated_at       DATETIME(3)   NULL,
    timeline_at             DATETIME(3)   NOT NULL,
    backfill                TINYINT(1)    NOT NULL DEFAULT 0,
    backfill_reason         VARCHAR(255)  NULL,
    revision                INT           NOT NULL DEFAULT 1,
    content_hash            CHAR(64)      NULL,
    excerpt                 TEXT          NULL,
    body_text               LONGTEXT      NULL,
    body_html               LONGTEXT      NULL,
    body_status             VARCHAR(16)   NOT NULL DEFAULT 'pending',
    media                   JSON          NOT NULL,
    x_post                  JSON          NULL,
    x_article               JSON          NULL,
    raw                     JSON          NULL,
    cover                   JSON          NULL,
    grouped_at              DATETIME(3)   NULL,
    processing_state        VARCHAR(16)   NOT NULL DEFAULT 'new',
    processing_error        TEXT          NULL,
    processing_queued_at    DATETIME(3)   NULL,
    processing_attempts     INT           NOT NULL DEFAULT 0,
    processing_retry_at     DATETIME(3)   NULL,
    processing_attempt_tag  VARCHAR(64)   NULL,
    grouping_status         VARCHAR(16)   NOT NULL DEFAULT 'pending',
    grouping_receipt_id     BIGINT        NULL,
    grouping_error          TEXT          NULL,
    selection_adds_value    TINYINT(1)    NULL,
    selection_value_reason  TEXT          NULL,
    created_at              DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at              DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_article_identity (identity_key),
    KEY idx_hotspot_article_source_discovered (source_id, discovered_at DESC),
    KEY idx_hotspot_article_discovered (discovered_at DESC),
    KEY idx_hotspot_article_source_published (source_id, published_at),
    KEY idx_hotspot_article_processing (processing_state, processing_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='热点资料';

CREATE TABLE IF NOT EXISTS hotspot_article_revision (
    article_id    VARCHAR(80)   NOT NULL,
    revision      INT           NOT NULL,
    content_hash  CHAR(64)      NULL,
    title         VARCHAR(1024) NOT NULL,
    body_text     LONGTEXT      NULL,
    created_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料修订';

CREATE TABLE IF NOT EXISTS hotspot_article_discovery (
    article_id    VARCHAR(80)   NOT NULL,
    source_id     VARCHAR(128)  NOT NULL,
    via           VARCHAR(64)   NOT NULL,
    discovered_at DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id, source_id, via)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料发现记录';

CREATE TABLE IF NOT EXISTS hotspot_translation (
    article_id  VARCHAR(80)  NOT NULL,
    lang        VARCHAR(16)  NOT NULL DEFAULT 'zh',
    revision    INT          NOT NULL,
    title       VARCHAR(1024) NULL,
    body_html   LONGTEXT     NULL,
    body_text   LONGTEXT     NULL,
    complete    TINYINT(1)   NOT NULL DEFAULT 1,
    origin      VARCHAR(16)  NOT NULL DEFAULT 'model',
    PRIMARY KEY (article_id, lang)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料翻译';

CREATE TABLE IF NOT EXISTS hotspot_translation_attempt (
    article_id  VARCHAR(80)  NOT NULL,
    revision    INT          NOT NULL,
    attempts    INT          NOT NULL DEFAULT 0,
    outcome     VARCHAR(16)  NOT NULL,
    reason      TEXT         NULL,
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='翻译尝试';

CREATE TABLE IF NOT EXISTS hotspot_quote_translation (
    tweet_id    VARCHAR(128) NOT NULL,
    text_hash   CHAR(64)     NOT NULL,
    text_zh     LONGTEXT     NULL,
    origin      VARCHAR(16)  NOT NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (tweet_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='引用帖共享译文';

CREATE TABLE IF NOT EXISTS hotspot_analysis (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    article_id      VARCHAR(80)   NOT NULL,
    input_revision  INT           NOT NULL,
    origin          VARCHAR(16)   NOT NULL,
    model           VARCHAR(128)  NULL,
    prompt_version  LONGTEXT      NULL,
    receipt_ids     JSON          NULL,
    relevance       VARCHAR(16)   NULL,
    category        VARCHAR(64)   NULL,
    tags            JSON          NOT NULL,
    subjects        JSON          NOT NULL,
    title_zh        VARCHAR(1024) NULL,
    summary_zh      TEXT          NULL,
    reason_zh       TEXT          NULL,
    score           DECIMAL(5,2)  NULL,
    selected        TINYINT(1)    NULL,
    output          JSON          NULL,
    created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_hotspot_analysis_article (article_id, id DESC),
    KEY idx_hotspot_analysis_revision (article_id, input_revision, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料分析';

CREATE TABLE IF NOT EXISTS hotspot_editorial_override (
    article_id  VARCHAR(80)  NOT NULL,
    fields      JSON         NOT NULL,
    visibility  VARCHAR(16)  NULL,
    reason      TEXT         NULL,
    version     INT          NOT NULL DEFAULT 1,
    updated_by  VARCHAR(128) NULL,
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='人工编辑覆盖';

CREATE TABLE IF NOT EXISTS hotspot_publication (
    article_id          VARCHAR(80)   NOT NULL,
    analysis_id         BIGINT        NULL,
    revision            INT           NOT NULL DEFAULT 1,
    visibility          VARCHAR(16)   NOT NULL DEFAULT 'public',
    eligible            TINYINT(1)    NOT NULL DEFAULT 0,
    selected            TINYINT(1)    NOT NULL DEFAULT 0,
    seat                TINYINT(1)    NOT NULL DEFAULT 0,
    selection_candidate TINYINT(1)    NOT NULL DEFAULT 0,
    title               VARCHAR(1024) NOT NULL,
    original_title      VARCHAR(1024) NULL,
    summary             TEXT          NULL,
    reason              TEXT          NULL,
    category            VARCHAR(64)   NULL,
    tags                JSON          NOT NULL,
    score               DECIMAL(5,2)  NULL,
    source_id           VARCHAR(128)  NOT NULL,
    channel             VARCHAR(16)   NOT NULL,
    first_party         TINYINT(1)    NOT NULL DEFAULT 0,
    url                 VARCHAR(2048) NOT NULL,
    published_at        DATETIME(3)   NULL,
    discovered_at       DATETIME(3)   NOT NULL,
    timeline_at         DATETIME(3)   NOT NULL,
    sort_at             DATETIME(3)   NOT NULL,
    backfill            TINYINT(1)    NOT NULL DEFAULT 0,
    selected_ready_at   DATETIME(3)   NULL,
    visible_after       DATETIME(3)   NULL,
    body_mode           VARCHAR(16)   NOT NULL DEFAULT 'summary',
    suppress_original   TINYINT(1)    NOT NULL DEFAULT 0,
    stripped_images     JSON          NULL,
    syndicate           TINYINT(1)    NOT NULL DEFAULT 0,
    indexable           TINYINT(1)    NOT NULL DEFAULT 0,
    seo_indexed_at      DATETIME(3)   NULL,
    seo_excluded_at     DATETIME(3)   NULL,
    story_id            BIGINT        NULL,
    fact_id             BIGINT        NULL,
    search_text         TEXT          NOT NULL,
    updated_at          DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id),
    KEY idx_hotspot_publication_timeline (timeline_at DESC, article_id),
    KEY idx_hotspot_publication_sort (sort_at DESC, article_id),
    KEY idx_hotspot_publication_visible (visible_after),
    KEY idx_hotspot_publication_story (story_id),
    KEY idx_hotspot_publication_fact (fact_id),
    KEY idx_hotspot_publication_tags ((CAST(tags AS CHAR(64) ARRAY)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='唯一公开投影';

CREATE TABLE IF NOT EXISTS hotspot_selected_ledger (
    seq         BIGINT       NOT NULL,
    article_id  VARCHAR(80)  NOT NULL,
    op          VARCHAR(16)  NOT NULL,
    changed_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    payload     JSON         NULL,
    PRIMARY KEY (seq),
    KEY idx_hotspot_selected_ledger_article (article_id, seq DESC),
    KEY idx_hotspot_selected_ledger_changed (changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='精选同步账本';

CREATE TABLE IF NOT EXISTS hotspot_selected_state (
    article_id    VARCHAR(80) NOT NULL,
    in_set        TINYINT(1)  NOT NULL,
    payload_hash  CHAR(64)    NULL,
    last_seq      BIGINT      NOT NULL,
    PRIMARY KEY (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='精选当前状态';

CREATE TABLE IF NOT EXISTS hotspot_search_document (
    article_id   VARCHAR(80)   NOT NULL,
    title        VARCHAR(1024) NOT NULL,
    summary      TEXT          NULL,
    body_text    LONGTEXT      NULL,
    search_text  TEXT          NOT NULL,
    updated_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id),
    FULLTEXT KEY ft_hotspot_search_title (title) WITH PARSER ngram,
    FULLTEXT KEY ft_hotspot_search_summary (summary) WITH PARSER ngram,
    FULLTEXT KEY ft_hotspot_search_body (body_text) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='热点搜索文档';

CREATE TABLE IF NOT EXISTS hotspot_cache_version (
    scope       VARCHAR(64) NOT NULL,
    version     BIGINT      NOT NULL DEFAULT 0,
    updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (scope)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='跨进程缓存失效版本';

INSERT IGNORE INTO hotspot_cache_version (scope, version) VALUES
    ('all', 0), ('lists', 0), ('stories', 0), ('reports', 0), ('sources', 0), ('settings', 0),
    ('report_candidates', 0);

CREATE TABLE IF NOT EXISTS hotspot_embedding (
    kind        VARCHAR(16)   NOT NULL,
    ref_id      VARCHAR(128)  NOT NULL,
    model       VARCHAR(128)  NOT NULL,
    text_hash   CHAR(64)      NOT NULL,
    vec_i8      VARBINARY(260) NULL,
    created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (kind, ref_id, model),
    KEY idx_hotspot_embedding_created (kind, created_at),
    KEY idx_hotspot_embedding_hash (text_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='256维int8向量';

CREATE TABLE IF NOT EXISTS hotspot_grouping_decision (
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    article_id  VARCHAR(80)   NOT NULL,
    fact_id     BIGINT        NULL,
    story_id    BIGINT        NULL,
    verdict     VARCHAR(32)   NOT NULL,
    candidates  JSON          NULL,
    receipt_id  BIGINT        NULL,
    created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_hotspot_grouping_decision_article (article_id, id DESC),
    KEY idx_hotspot_grouping_decision_fact (fact_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='归组判定';

CREATE TABLE IF NOT EXISTS hotspot_grouping_override (
    article_id  VARCHAR(80)  NOT NULL,
    mode        VARCHAR(32)  NOT NULL,
    reason      TEXT         NULL,
    actor       VARCHAR(128) NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='人工归组覆盖';

CREATE TABLE IF NOT EXISTS hotspot_fact (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    public_id    CHAR(36)      NOT NULL,
    story_id     BIGINT        NULL,
    title        VARCHAR(1024) NOT NULL,
    subject      VARCHAR(512)  NULL,
    action       VARCHAR(512)  NULL,
    object       VARCHAR(512)  NULL,
    conditions   TEXT          NULL,
    occurred_at  DATETIME(3)   NULL,
    manual       TINYINT(1)    NOT NULL DEFAULT 0,
    created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_fact_public_id (public_id),
    KEY idx_hotspot_fact_story (story_id),
    KEY idx_hotspot_fact_created (created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事实';

CREATE TABLE IF NOT EXISTS hotspot_fact_article (
    fact_id     BIGINT       NOT NULL,
    article_id  VARCHAR(80)  NOT NULL,
    role        VARCHAR(16)  NOT NULL,
    evidence    JSON         NULL,
    manual      TINYINT(1)   NOT NULL DEFAULT 0,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (fact_id, article_id),
    KEY idx_hotspot_fact_article_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事实与资料关系';

CREATE TABLE IF NOT EXISTS hotspot_story (
    id                 BIGINT        NOT NULL AUTO_INCREMENT,
    public_id          CHAR(36)      NOT NULL,
    title              VARCHAR(1024) NOT NULL,
    first_report_at    DATETIME(3)   NULL,
    latest_at          DATETIME(3)   NOT NULL,
    digest             LONGTEXT      NULL,
    digest_updated_at  DATETIME(3)   NULL,
    digest_version     INT           NOT NULL DEFAULT 0,
    summary            TEXT          NULL,
    merged_into        BIGINT        NULL,
    version            INT           NOT NULL DEFAULT 1,
    origin             VARCHAR(16)   NOT NULL,
    created_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_story_public_id (public_id),
    KEY idx_hotspot_story_latest (latest_at DESC),
    KEY idx_hotspot_story_merged (merged_into, latest_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件';

CREATE TABLE IF NOT EXISTS hotspot_story_alias (
    public_id   CHAR(36)     NOT NULL,
    story_id    BIGINT       NOT NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (public_id),
    KEY idx_hotspot_story_alias_story (story_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件旧公开ID别名';

CREATE TABLE IF NOT EXISTS hotspot_story_link (
    story_id    BIGINT       NOT NULL,
    other_id    BIGINT       NOT NULL,
    relation    VARCHAR(16)  NOT NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (story_id, other_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件关联';

CREATE TABLE IF NOT EXISTS hotspot_story_digest (
    story_id    BIGINT       NOT NULL,
    version     INT          NOT NULL,
    digest      LONGTEXT     NULL,
    receipt_id  BIGINT       NULL,
    article_ids JSON         NULL,
    inputs_hash CHAR(64)     NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (story_id, version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件综述历史';

CREATE TABLE IF NOT EXISTS hotspot_story_signal (
    story_id        BIGINT       NOT NULL,
    article_id      VARCHAR(80)  NOT NULL,
    participant_key VARCHAR(255) NOT NULL,
    source_id       VARCHAR(128) NULL,
    kind            VARCHAR(16)  NOT NULL,
    observed_at     DATETIME(3)  NOT NULL,
    PRIMARY KEY (story_id, article_id),
    KEY idx_hotspot_story_signal_observed (observed_at DESC),
    KEY idx_hotspot_story_signal_story_observed (story_id, observed_at DESC),
    KEY idx_hotspot_story_signal_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件热度信号';

CREATE TABLE IF NOT EXISTS hotspot_hot_ranking (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    computed_at   DATETIME(3)  NOT NULL,
    rule_version  VARCHAR(64)  NOT NULL,
    entries       JSON         NOT NULL,
    evidence      JSON         NULL,
    published     TINYINT(1)   NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_hotspot_hot_ranking_computed (computed_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='预计算热点榜';

CREATE TABLE IF NOT EXISTS hotspot_story_heat_hourly (
    story_id      BIGINT        NOT NULL,
    `hour`        DATETIME(3)   NOT NULL,
    heat          DECIMAL(18,4) NOT NULL DEFAULT 0,
    participants  INT           NOT NULL DEFAULT 0,
    cohort        VARCHAR(64)   NULL,
    complete      TINYINT(1)    NOT NULL DEFAULT 0,
    PRIMARY KEY (story_id, `hour`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件每小时热度';

CREATE TABLE IF NOT EXISTS hotspot_report (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    kind          VARCHAR(16)  NOT NULL,
    `key`         VARCHAR(32)  NOT NULL,
    window_start  DATETIME(3)  NOT NULL,
    window_end    DATETIME(3)  NOT NULL,
    content       JSON         NOT NULL,
    generated_at  DATETIME(3)  NULL,
    issue_number  INT          NULL,
    revision      INT          NOT NULL DEFAULT 1,
    created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_report_kind_key (kind, `key`),
    UNIQUE KEY uk_hotspot_report_kind_issue (kind, issue_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='日报/周报/月报';

CREATE TABLE IF NOT EXISTS hotspot_report_revision (
    report_id     BIGINT       NOT NULL,
    revision      INT          NOT NULL,
    content       JSON         NOT NULL,
    generated_at  DATETIME(3)  NULL,
    reason        TEXT         NULL,
    PRIMARY KEY (report_id, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='报告修订';

CREATE TABLE IF NOT EXISTS hotspot_receipt (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    logical_key  VARCHAR(255)  NOT NULL,
    service      VARCHAR(64)   NOT NULL,
    model        VARCHAR(128)  NULL,
    purpose      VARCHAR(64)   NOT NULL,
    subject      VARCHAR(255)  NULL,
    status       VARCHAR(16)   NOT NULL,
    request      JSON          NULL,
    response     JSON          NULL,
    request_id   VARCHAR(128)  NULL,
    `usage`      JSON          NULL,
    cost         DECIMAL(14,6) NULL,
    currency     VARCHAR(8)    NULL,
    cost_basis   VARCHAR(16)   NULL,
    error        TEXT          NULL,
    attempts     INT           NOT NULL DEFAULT 0,
    created_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    received_at  DATETIME(3)   NULL,
    completed_at DATETIME(3)   NULL,
    updated_at   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_receipt_logical_key (logical_key),
    KEY idx_hotspot_receipt_service_time (service, created_at),
    KEY idx_hotspot_receipt_subject (subject),
    KEY idx_hotspot_receipt_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='付费调用回执';

CREATE TABLE IF NOT EXISTS hotspot_receipt_attempt (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    receipt_id     BIGINT        NOT NULL,
    attempt        INT           NOT NULL,
    service        VARCHAR(64)   NOT NULL,
    model          VARCHAR(128)  NULL,
    origin         VARCHAR(16)   NOT NULL DEFAULT 'live',
    status         VARCHAR(16)   NOT NULL DEFAULT 'pending',
    request_id     VARCHAR(128)  NULL,
    `usage`        JSON          NULL,
    cost           DECIMAL(14,6) NULL,
    currency       VARCHAR(8)    NULL,
    cost_basis     VARCHAR(16)   NULL,
    latency_ms     INT           NULL,
    error          TEXT          NULL,
    started_at     DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at    DATETIME(3)   NULL,
    auto_released  TINYINT(1)    NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_receipt_attempt (receipt_id, attempt),
    KEY idx_hotspot_receipt_attempt_service (service, started_at),
    KEY idx_hotspot_receipt_attempt_started (started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='付费调用尝试账本';

CREATE TABLE IF NOT EXISTS hotspot_budget (
    service     VARCHAR(64)  NOT NULL,
    per_minute  INT          NOT NULL,
    per_hour    INT          NOT NULL,
    per_day     INT          NOT NULL,
    note        TEXT         NULL,
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (service)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='服务预算';

CREATE TABLE IF NOT EXISTS hotspot_notify_target (
    `key`        VARCHAR(64)  NOT NULL,
    purpose      VARCHAR(16)  NOT NULL,
    kind         VARCHAR(32)  NOT NULL,
    enabled      TINYINT(1)   NOT NULL DEFAULT 0,
    enabled_at   DATETIME(3)  NULL,
    config_ref   VARCHAR(255) NULL,
    note         TEXT         NULL,
    updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='通知目标';

CREATE TABLE IF NOT EXISTS hotspot_delivery (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    target_key    VARCHAR(64)   NOT NULL,
    subject_kind  VARCHAR(32)   NOT NULL,
    subject_id    VARCHAR(128)  NOT NULL,
    dedupe_key    VARCHAR(255)  NOT NULL,
    status        VARCHAR(16)   NOT NULL,
    attempts      INT           NOT NULL DEFAULT 0,
    payload       JSON          NULL,
    response      TEXT          NULL,
    created_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    sent_at       DATETIME(3)   NULL,
    updated_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_delivery_dedupe (target_key, dedupe_key),
    KEY idx_hotspot_delivery_status (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='通知投递';

CREATE TABLE IF NOT EXISTS hotspot_delivery_lease (
    lease_key   VARCHAR(128) NOT NULL,
    holder      VARCHAR(128) NOT NULL,
    expires_at  DATETIME(3)  NOT NULL,
    PRIMARY KEY (lease_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='通知投递短租约';

CREATE TABLE IF NOT EXISTS hotspot_audit_log (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    actor       VARCHAR(128) NOT NULL,
    action      VARCHAR(64)  NOT NULL,
    subject     VARCHAR(255) NOT NULL,
    reason      TEXT         NULL,
    `before`    JSON         NULL,
    `after`     JSON         NULL,
    request_id  VARCHAR(128) NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_hotspot_audit_subject (subject, created_at DESC),
    KEY idx_hotspot_audit_created (created_at DESC, action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='后台审计';

CREATE TABLE IF NOT EXISTS hotspot_feedback (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    content         TEXT          NOT NULL,
    email           VARCHAR(255)  NULL,
    page_url        VARCHAR(2048) NULL,
    surface_id      VARCHAR(128)  NULL,
    kind            VARCHAR(32)   NOT NULL,
    idea            TEXT          NULL,
    screenshot_key  VARCHAR(255)  NULL,
    source_hash     CHAR(64)      NOT NULL,
    status          VARCHAR(16)   NOT NULL DEFAULT 'new',
    note            TEXT          NULL,
    forwarded_at    DATETIME(3)   NULL,
    forward_error   TEXT          NULL,
    created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_hotspot_feedback_surface (surface_id, status),
    KEY idx_hotspot_feedback_created (created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='读者反馈';

CREATE TABLE IF NOT EXISTS hotspot_feedback_ban (
    source_hash  CHAR(64)     NOT NULL,
    reason       TEXT         NULL,
    created_by   VARCHAR(128) NULL,
    created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    expires_at   DATETIME(3)  NULL,
    PRIMARY KEY (source_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='反馈封禁';

CREATE TABLE IF NOT EXISTS hotspot_feedback_submission_state (
    source_hash  CHAR(64)     NOT NULL,
    attempts     JSON         NULL,
    submissions  JSON         NULL,
    expires_at   DATETIME(3)  NOT NULL,
    PRIMARY KEY (source_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='反馈提交限流状态';

CREATE TABLE IF NOT EXISTS hotspot_ingest_event (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    client      VARCHAR(128) NOT NULL,
    kind        VARCHAR(64)  NOT NULL,
    status      VARCHAR(32)  NOT NULL,
    summary     JSON         NULL,
    error       TEXT         NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_hotspot_ingest_event_client (client, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外部推送事件';

CREATE TABLE IF NOT EXISTS hotspot_setting (
    `key`       VARCHAR(128) NOT NULL,
    `value`     JSON         NOT NULL,
    updated_by  VARCHAR(128) NULL,
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站点设置';

CREATE TABLE IF NOT EXISTS hotspot_job_run (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    job          VARCHAR(64)  NOT NULL,
    started_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at  DATETIME(3)  NULL,
    status       VARCHAR(16)  NOT NULL,
    detail       JSON         NULL,
    error        TEXT         NULL,
    PRIMARY KEY (id),
    KEY idx_hotspot_job_run_job (job, started_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='定时任务运行记录';

CREATE TABLE IF NOT EXISTS hotspot_selectbench_run (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    label           VARCHAR(255) NULL,
    `split`         VARCHAR(64)  NULL,
    sample_size     INT          NULL,
    seed            BIGINT       NULL,
    prompt_version  LONGTEXT     NULL,
    models          JSON         NULL,
    summary         JSON         NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    imported_by     VARCHAR(128) NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SelectBench运行';

CREATE TABLE IF NOT EXISTS hotspot_selectbench_result (
    run_id      BIGINT       NOT NULL,
    model       VARCHAR(128) NOT NULL,
    case_id     VARCHAR(128) NOT NULL,
    title       VARCHAR(1024) NULL,
    stratum     VARCHAR(64)  NULL,
    gold        VARCHAR(16)  NOT NULL,
    decision    VARCHAR(32)  NULL,
    score       DECIMAL(5,2) NULL,
    relevance   VARCHAR(16)  NULL,
    category    VARCHAR(64)  NULL,
    reason      TEXT         NULL,
    receipt_id  BIGINT       NULL,
    error       TEXT         NULL,
    PRIMARY KEY (run_id, model, case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SelectBench逐案例结果';

CREATE TABLE IF NOT EXISTS hotspot_english_copy (
    zh_hash     CHAR(64)   NOT NULL,
    zh          TEXT       NOT NULL,
    kind        VARCHAR(16) NOT NULL,
    en          LONGTEXT   NULL,
    original_of CHAR(64)   NULL,
    failures    INT        NOT NULL DEFAULT 0,
    held_by     BIGINT     NULL,
    updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (zh_hash),
    KEY idx_hotspot_english_copy_kind (kind),
    KEY idx_hotspot_english_copy_updated (updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='英文文案缓存';

CREATE TABLE IF NOT EXISTS hotspot_discovery_push_state (
    `key`       VARCHAR(128) NOT NULL,
    `value`     JSON         NOT NULL,
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='发现文件推送状态';

CREATE TABLE IF NOT EXISTS hotspot_media_revocation (
    url_hash    CHAR(64)    NOT NULL,
    expires_at  DATETIME(3) NOT NULL,
    PRIMARY KEY (url_hash),
    KEY idx_hotspot_media_revocation_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='图片撤回拒绝列表';

CREATE TABLE IF NOT EXISTS hotspot_media_display (
    url_hash    CHAR(64)     NOT NULL,
    article_id  VARCHAR(80)  NOT NULL,
    url         TEXT         NOT NULL,
    PRIMARY KEY (url_hash, article_id),
    KEY idx_hotspot_media_display_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='公开文章展示的媒体';

CREATE TABLE IF NOT EXISTS hotspot_job (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    queue             VARCHAR(64)  NOT NULL,
    dedupe_key        VARCHAR(255) NULL,
    payload           JSON         NULL,
    priority          INT          NOT NULL DEFAULT 0,
    status            VARCHAR(16)  NOT NULL DEFAULT 'pending',
    attempts          INT          NOT NULL DEFAULT 0,
    max_attempts      INT          NOT NULL DEFAULT 5,
    available_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    locked_at         DATETIME(3)  NULL,
    locked_by         VARCHAR(128) NULL,
    lease_expires_at  DATETIME(3)  NULL,
    last_error        TEXT         NULL,
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    finished_at       DATETIME(3)  NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_hotspot_job_dedupe (queue, dedupe_key),
    KEY idx_hotspot_job_claim (queue, status, priority DESC, available_at ASC, id ASC),
    KEY idx_hotspot_job_lease (status, lease_expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='MySQL任务队列';

-- 共享 Home 阶段3：通用文件记录 + 会话状态迁库（计划 5.8/5.11）。
-- runtime_resources 一张表管所有用户文件（purpose 区分场景），
-- status 走 pending -> ready/failed/expired；字节真相在 Python Home。
-- session_state 存已读/CuteUi目录/技能视图/计划四类会话私有记性，
-- 主键 (session_id, kind)，旧磁盘 JSON 状态文件随之删除、不迁移存量。
-- file_record 已退役（spec 034 第 5 批，见文末读模型表）


-- spec 034 第 1 批骨架表（与 migrations/20261231_034_batch1_skeleton.sql 一致）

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

-- ===== spec 034 第 3 批 canonical 表（与 20270101 迁移同构） =====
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

CREATE TABLE IF NOT EXISTS memory_claims (
    claim_id VARCHAR(128) NOT NULL COMMENT 'UUID 或导入确定性 ID',
    owner_user_id VARCHAR(64) NOT NULL COMMENT '归属，必填',
    tier VARCHAR(32) NOT NULL COMMENT 'core/detail',
    kind VARCHAR(32) NOT NULL DEFAULT 'fact' COMMENT 'preference/decision/fact/commitment/correction',
    subject_key VARCHAR(255) NOT NULL COMMENT '主题键：路径+标题+条目标签派生，纠正取代按此匹配',
    claim_text TEXT NOT NULL COMMENT '结论',
    quote_text TEXT NULL COMMENT '原话',
    speaker VARCHAR(32) NULL COMMENT '说话者',
    salience DECIMAL(4,3) NOT NULL DEFAULT 0.500,
    confidence DECIMAL(4,3) NOT NULL DEFAULT 0.500,
    status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT 'active/superseded/expired/deleted/pending_review',
    source_session_id VARCHAR(128) NULL,
    source_request_id VARCHAR(128) NULL,
    source_message_id VARCHAR(128) NULL,
    source_path VARCHAR(512) NULL COMMENT '记忆文件 Home 相对路径',
    source_line INT NULL COMMENT '文件行号',
    evidence_json JSON NULL,
    supersedes_claim_id VARCHAR(128) NULL COMMENT '取代链',
    first_seen_at DATETIME(3) NOT NULL,
    last_reinforced_at DATETIME(3) NOT NULL,
    valid_until DATETIME(3) NULL COMMENT '有效期，过期退场',
    content_hash CHAR(64) NOT NULL COMMENT '幂等哈希',
    write_origin VARCHAR(32) NOT NULL DEFAULT 'inline' COMMENT 'inline/flush/distill/import/manual',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (claim_id),
    UNIQUE KEY uk_memory_claims_owner_hash (owner_user_id, content_hash),
    KEY idx_memory_claims_owner_status_tier (owner_user_id, status, tier),
    KEY idx_memory_claims_owner_subject_status (owner_user_id, subject_key, status),
    KEY idx_memory_claims_owner_path (owner_user_id, source_path, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='结构化记忆结论索引（spec 034 第4批，文件层为真相源）';

CREATE TABLE IF NOT EXISTS memory_entries (
    entry_id VARCHAR(128) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    memory_uri VARCHAR(512) NOT NULL COMMENT 'memory://<path>#<chunk>',
    chunk_id VARCHAR(128) NOT NULL COMMENT '切块标识（标题路径派生）',
    source_type VARCHAR(32) NOT NULL DEFAULT 'markdown' COMMENT 'markdown/import',
    source_path VARCHAR(512) NOT NULL,
    line_start INT NOT NULL DEFAULT 1,
    line_end INT NOT NULL DEFAULT 1,
    title_text VARCHAR(512) NULL,
    body_text MEDIUMTEXT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    privacy_class VARCHAR(32) NOT NULL DEFAULT 'private',
    status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT 'active/deleted/pending_review',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (entry_id),
    UNIQUE KEY uk_memory_entries_owner_uri_chunk (owner_user_id, memory_uri, chunk_id),
    KEY idx_memory_entries_owner_path (owner_user_id, source_path, status),
    KEY idx_memory_entries_owner_hash (owner_user_id, content_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Markdown 切块索引（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_entry_attributes (
    entry_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    attr_key VARCHAR(128) NOT NULL,
    attr_value VARCHAR(512) NOT NULL,
    PRIMARY KEY (entry_id, attr_key),
    KEY idx_memory_entry_attrs_owner_key_value (owner_user_id, attr_key, attr_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆切块属性（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS memory_metadata (
    metadata_key VARCHAR(128) NOT NULL COMMENT '含 owner 前缀的系统元数据键',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统级',
    metadata_value_json JSON NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (metadata_key),
    KEY idx_memory_metadata_owner (owner_user_id, metadata_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆索引水位/重建状态/forget 计划（spec 034 第4批）';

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
    embedding_id VARCHAR(128) NOT NULL,
    owner_user_id VARCHAR(64) NOT NULL,
    entry_id VARCHAR(128) NULL,
    claim_id VARCHAR(128) NULL,
    model_id VARCHAR(128) NOT NULL,
    dimension INT NOT NULL DEFAULT 0,
    vector_blob BLOB NULL COMMENT 'float 数组二进制，不存 JSON',
    content_hash CHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (embedding_id),
    KEY idx_memory_embeddings_owner_model (owner_user_id, model_id),
    KEY idx_memory_embeddings_owner_claim (owner_user_id, claim_id),
    KEY idx_memory_embeddings_owner_entry (owner_user_id, entry_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆向量，只建结构不接查询（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS runtime_search_documents (
    search_document_id VARCHAR(128) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '归属，空为系统/热点全局',
    owner_type VARCHAR(32) NOT NULL COMMENT 'message/memory_claim/memory_entry/markdown_chunk/feed_article',
    owner_key VARCHAR(128) NOT NULL COMMENT '源标识',
    session_id VARCHAR(128) NULL,
    agent_id VARCHAR(128) NULL,
    message_id VARCHAR(128) NULL,
    claim_id VARCHAR(128) NULL,
    kind VARCHAR(32) NULL COMMENT 'user_input/final_reply/claim/chunk 等',
    role VARCHAR(32) NULL,
    title_text VARCHAR(512) NULL,
    search_text MEDIUMTEXT NOT NULL COMMENT '只含提炼结论、用户输入、最终回复、Markdown 切块',
    content_hash CHAR(64) NOT NULL,
    source_path VARCHAR(512) NULL,
    line_start INT NULL,
    line_end INT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (search_document_id),
    UNIQUE KEY uk_search_documents_owner_type_key (owner_type, owner_key),
    KEY idx_search_documents_owner_type (owner_user_id, owner_type),
    KEY idx_search_documents_owner_session (owner_user_id, session_id),
    KEY idx_search_documents_claim (claim_id),
    FULLTEXT KEY ft_search_documents_text (search_text) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='瘦搜索索引（spec 034 第4批，工具结果不进）';

CREATE TABLE IF NOT EXISTS agent_session_memory_capture_deadlines (
    deadline_id VARCHAR(128) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    session_id VARCHAR(128) NOT NULL,
    agent_id VARCHAR(128) NOT NULL,
    capture_kind VARCHAR(32) NOT NULL COMMENT 'flush/distill/review',
    watermark_event_seq BIGINT NOT NULL DEFAULT 0 COMMENT '已处理水位',
    deadline_at DATETIME(3) NOT NULL,
    state VARCHAR(32) NOT NULL DEFAULT 'pending' COMMENT 'pending/done/skipped',
    last_work_id VARCHAR(128) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (deadline_id),
    UNIQUE KEY uk_capture_deadlines_session_kind (session_id, capture_kind),
    KEY idx_capture_deadlines_owner_state_deadline (owner_user_id, state, deadline_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='记忆捕获水位线，防漏防重（spec 034 第4批）';

CREATE TABLE IF NOT EXISTS runtime_summaries (
    summary_id VARCHAR(128) NOT NULL COMMENT 'UUID',
    owner_user_id VARCHAR(64) NOT NULL,
    summary_kind VARCHAR(32) NOT NULL COMMENT 'session/report/memory',
    source_key VARCHAR(128) NOT NULL,
    summary_text MEDIUMTEXT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'active',
    invalidated_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (summary_id),
    UNIQUE KEY uk_runtime_summaries_owner_kind_key (owner_user_id, summary_kind, source_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='摘要登记（spec 034 第4批）';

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

-- spec 034 第 5 批读模型表（与 migrations/20270101_034_batch5_read_models.sql 同构）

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
