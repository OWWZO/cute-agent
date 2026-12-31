-- =============================================================================
-- Cute-agent database schema snapshot
--
-- The live MySQL ai-agent-station schema is authoritative. This file is a
-- synchronized initialization/reference snapshot and may lag behind it.
--
-- Conversation / history / memory / replay main path = Execution Ledger only:
--   ai_agent_dialogue_session, ai_agent_dialogue_run,
--   ai_agent_llm_invocation, ai_agent_tool_invocation,
--   ai_agent_artifact and the remaining persisted ai_agent_tool_output_* tables,
--   ai_agent_featured_conversation
--
-- Agent assembly config (not execution facts):
--   ai_agent_sub_agent_definition — custom SubAgent definitions for Agent tool
--
-- Session task surfaces (not ledger facts):
--   ai_agent_session_todo — TodoWrite session list
--   ai_agent_background_task — background Agent/shell tasks (TaskOutput/Stop)
-- Agent Browser external resource mapping (not a ledger table): ai_agent_kernel_browser_session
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

CREATE TABLE IF NOT EXISTS ai_agent_session_capability (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '涓婚敭',
    session_id  VARCHAR(128)  NOT NULL COMMENT '浼氳瘽 ID',
    kind        VARCHAR(16)  NOT NULL COMMENT 'skill|mcp',
    ref_id      VARCHAR(128) NOT NULL COMMENT 'skill name 鎴?mcpId',
    enabled     TINYINT      NOT NULL DEFAULT 0 COMMENT '0 鍏?1 寮',
    update_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sess_kind_ref (session_id, kind, ref_id),
    KEY idx_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='浼氳瘽鑳藉姏宸?泦寮?叧';

CREATE TABLE IF NOT EXISTS ai_agent_sub_agent_definition (
    id                      BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    agent_key               VARCHAR(64)    NOT NULL COMMENT 'subagent_type 唯一键，如 code-reviewer',
    display_name            VARCHAR(128)   NULL COMMENT '展示名',
    when_to_use             VARCHAR(512)   NOT NULL COMMENT '何时使用（注入主 Agent 工具描述）',
    system_prompt           MEDIUMTEXT     NOT NULL COMMENT '子 Agent 系统提示词',
    allowed_tools_json      JSON           NULL COMMENT '允许工具名 JSON 数组；NULL 或含 * 表示全部，空数组表示不允许业务工具',
    disallowed_tools_json   JSON           NULL COMMENT '额外禁止工具名 JSON 数组',
    tool_policy_mode        VARCHAR(16)    NOT NULL DEFAULT 'inherit' COMMENT '工具装配策略：inherit|custom',
    deferred_tools_json     JSON           NULL COMMENT 'custom 模式下延迟加载的工具名 JSON 数组',
    max_steps               INT            NULL COMMENT '最大步数；NULL 沿用 React 配置',
    status                  TINYINT        NOT NULL DEFAULT 1 COMMENT '1=启用,0=禁用',
    create_time             DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time             DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted                 TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sub_agent_key (agent_key, deleted),
    KEY idx_sub_agent_status (status, deleted, update_time DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='可配置子 Agent 定义（Agent 工具调度）';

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

CREATE TABLE IF NOT EXISTS ai_agent_dialogue_run (
    id                      BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    run_uid                 VARCHAR(64)    NOT NULL COMMENT '对外稳定运行ID，首期复用\r\n  requestId',
    request_id              VARCHAR(64)    NOT NULL COMMENT '单次请求ID',
    turn_id                 VARCHAR(64)    NULL COMMENT '用户可见轮次ID；续跑 run 共享源轮次',
    client_command_id       VARCHAR(64)    NULL COMMENT '客户端幂等命令ID；同会话唯一',
    session_id              VARCHAR(128)   NOT NULL COMMENT '会话ID',
    user_id                 VARCHAR(64)    NULL COMMENT '用户ID',
    entry_agent             VARCHAR(32)    NOT NULL COMMENT '入口执行链 react /\r\n  plan_solve',
    boot_id                 VARCHAR(64)    NULL COMMENT '创建该 run 的进程启动标识；看门狗区分同进程漏结算与跨进程死亡',
    heartbeat_at            DATETIME(3)    NULL COMMENT '所属实例最近一次心跳；看门狗据此判断实例是否仍存活',
    trigger_source          VARCHAR(64)    NULL COMMENT 'run 触发来源：background_task / user_inbox / NULL',
    turn_origin             VARCHAR(32)    NULL COMMENT '轮次产品语义来源：userInput / backgroundResult',
    turn_origin_meta_json   JSON           NULL COMMENT '后台结果轮的有界来源元数据',
    status                  TINYINT        NOT NULL DEFAULT 0 COMMENT '0=RUNNING,1=SUCCESS,2=FAILED,3=TIMEOUT,4=STOPPED,5=WAITING_INPUT',
    query_text              MEDIUMTEXT     NULL COMMENT '用户原始问题',
    final_summary_text      MEDIUMTEXT     NULL COMMENT '最终总结文本',
    llm_call_count          INT            NOT NULL DEFAULT 0 COMMENT 'LLM 调用次数',
    tool_call_count         INT            NOT NULL DEFAULT 0 COMMENT '工具调用次数',
    artifact_count          INT            NOT NULL DEFAULT 0 COMMENT '产物数量',
    prompt_tokens_total     INT            NOT NULL DEFAULT 0 COMMENT 'LLM 输入 token\r\n  总量',
    completion_tokens_total INT            NOT NULL DEFAULT 0 COMMENT 'LLM 输出 token\r\n  总量',
    total_tokens_total      INT            NOT NULL DEFAULT 0 COMMENT 'LLM token 总\r\n  量',
    error_code              VARCHAR(64)    NULL COMMENT '失败码',
    error_msg               TEXT           NULL COMMENT '失败信息',
    started_at              DATETIME(3)    NOT NULL COMMENT 'run 开始时间',
    finished_at             DATETIME(3)    NULL COMMENT 'run 结束时间',
    duration_ms             BIGINT         NULL COMMENT 'run 耗时毫秒',
    create_time             DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time             DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted                 TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_dialogue_run_uid (run_uid),
    UNIQUE KEY uk_dialogue_request_id (request_id),
    UNIQUE KEY uk_dialogue_session_command (session_id, client_command_id),
    KEY idx_dialogue_session_create (session_id, deleted, create_time DESC),
    KEY idx_dialogue_session_cursor (session_id, deleted, create_time, id),
    KEY idx_dialogue_session_turn (session_id, deleted, turn_id),
    KEY idx_dialogue_run_turn_origin (session_id, deleted, turn_origin),
    KEY idx_dialogue_run_user_create (user_id, deleted, create_time DESC),
    KEY idx_dialogue_entry_status (entry_agent, status, deleted, create_time DESC),
    KEY idx_dialogue_run_status_heartbeat (status, deleted, heartbeat_at),
    KEY idx_dialogue_run_create_cursor (deleted, create_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='对话执行\r\n  总账表';

-- ai_agent_dialogue_session 已退役（spec 034 第 1 批）：拆 sessions + agent_agents，见文末骨架表。

CREATE TABLE IF NOT EXISTS ai_agent_llm_invocation (
    id                BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    run_id            BIGINT         NOT NULL COMMENT '所属 run ID',
    invocation_seq    INT            NOT NULL COMMENT 'run 内递增序号',
    retry_attempt     INT            NOT NULL DEFAULT 1 COMMENT '1-based retry attempt',
    retry_of_invocation_id BIGINT    NULL COMMENT 'failed invocation this attempt retries',
    agent_name        VARCHAR(32)    NOT NULL COMMENT '当前 agent 名称',
    step_no           INT            NULL COMMENT '当前步号',
    call_kind         VARCHAR(16)    NOT NULL COMMENT 'ask / askTool',
    streaming         TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '是否流式',
    model_name        VARCHAR(128)   NULL COMMENT '模型名',
    response_text     MEDIUMTEXT     NULL COMMENT '完整响应文本',
    reasoning_content MEDIUMTEXT     NULL COMMENT '模型原生 CoT / reasoning_content',
      provider_state_json JSON          NULL COMMENT 'Responses 隐藏续接状态',
    tool_call_count   INT            NOT NULL DEFAULT 0 COMMENT '工具调用数量',
    prompt_tokens     INT            NOT NULL DEFAULT 0 COMMENT 'prompt token',
    completion_tokens INT            NOT NULL DEFAULT 0 COMMENT 'completion token',
    total_tokens      INT            NOT NULL DEFAULT 0 COMMENT 'total token',
    system_fingerprint  VARCHAR(64)    NULL COMMENT 'system 指纹',
    provider_request_id VARCHAR(128)  NULL COMMENT 'provider request id',
    est_total_tokens    INT            NULL COMMENT '粗估总 token',
    est_system_tokens   INT            NULL COMMENT '粗估 system token',
    est_message_tokens  INT            NULL COMMENT '粗估 messages token',
    est_tool_tokens     INT            NULL COMMENT '粗估 tools token',
    context_breakdown_json JSON        NULL COMMENT '上下文分项估算（JSON 数组，展示专用）',
    message_count       INT            NULL COMMENT 'messages 条数',
    tool_count          INT            NULL COMMENT 'tools 数量',
    cached_prompt_tokens INT           NULL COMMENT '缓存命中 prompt token',
    cache_write_prompt_tokens INT      NULL COMMENT '缓存写入 prompt token；null=未上报，0=上报为 0',
    prompt_text_tokens   INT           NULL COMMENT 'prompt_tokens_details.text_tokens',
    prompt_audio_tokens  INT           NULL COMMENT 'prompt_tokens_details.audio_tokens',
    prompt_image_tokens  INT           NULL COMMENT 'prompt_tokens_details.image_tokens',
    completion_text_tokens  INT        NULL COMMENT 'completion_tokens_details.text_tokens',
    completion_audio_tokens INT        NULL COMMENT 'completion_tokens_details.audio_tokens',
    reasoning_tokens        INT        NULL COMMENT 'completion_tokens_details.reasoning_tokens',
    cache_status        VARCHAR(32)    NULL COMMENT 'OK/RISK/MISS/UNKNOWN',
    cache_risk_flags    VARCHAR(256)   NULL COMMENT 'systemChanged,toolsChanged,...',
    finish_reason     VARCHAR(32)    NULL COMMENT '完成原因',
    failure_code      VARCHAR(64)    NULL COMMENT 'structured provider failure code',
    failure_stage     VARCHAR(32)    NULL COMMENT 'BEFORE_FIRST_TOKEN/AFTER_FIRST_TOKEN/STREAM_COMPLETED',
    status            TINYINT        NOT NULL DEFAULT 0 COMMENT '0=RUNNING,1=SUCCESS,2=FAILED,3=TIMEOUT',
    error_msg         TEXT           NULL COMMENT '错误信息',
    started_at        DATETIME(3)    NOT NULL COMMENT '开始时间',
    first_token_at    DATETIME(3)    NULL COMMENT '首个有效流式增量到达时间；非流式为空',
    last_chunk_at     DATETIME(3)    NULL COMMENT 'last observed stream chunk time',
    chunk_count       INT            NULL COMMENT 'observed stream chunk count',
    stream_completed  TINYINT(1)     NULL COMMENT '1=stream completion event observed',
    tool_call_started TINYINT(1)     NULL COMMENT '1=tool call delta observed',
    partial_arguments_length INT     NULL COMMENT 'observed partial tool arguments length',
    finished_at       DATETIME(3)    NULL COMMENT '结束时间',
    duration_ms       BIGINT         NULL COMMENT '耗时毫秒',
    create_time       DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建\r\n  时间',
    update_time       DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted           TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_run_invocation_seq (run_id, invocation_seq),
    KEY idx_llm_run_seq (run_id, deleted, invocation_seq),
    KEY idx_llm_inv_retry_of (retry_of_invocation_id),
    KEY idx_llm_model_create (model_name, deleted, create_time DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM 调用\r\n  账本表';

CREATE TABLE IF NOT EXISTS ai_agent_tool_invocation (
    id                BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    run_id            BIGINT         NOT NULL COMMENT '所属 run ID',
    llm_invocation_id BIGINT         NOT NULL COMMENT '来源 LLM invocation ID',
    tool_call_id      VARCHAR(128)   NOT NULL COMMENT '模型返回的 toolCallId',
    parent_tool_call_id VARCHAR(128) NULL COMMENT '父 Agent 工具 toolCallId（子 Agent 嵌套）',
    sub_agent_id      VARCHAR(64)    NULL COMMENT '子 Agent 运行时 id',
    sub_agent_type    VARCHAR(64)    NULL COMMENT '子 Agent 类型',
    sub_agent_description VARCHAR(256) NULL COMMENT '子 Agent 任务短描述',
    child_session_id  VARCHAR(128)   NULL COMMENT '子 Agent 子会话 ID（派发开始时写入，回放身份事实）',
    child_request_id  VARCHAR(128)   NULL COMMENT '子 Agent 本轮 run requestId（派发开始时写入，回放身份事实）',
    dispatch_index    INT            NOT NULL COMMENT '模型原始分发顺序',
    agent_name        VARCHAR(32)    NOT NULL COMMENT '当前 agent 名称',
    step_no           INT            NULL COMMENT '当前步号',
    tool_name         VARCHAR(128)   NOT NULL COMMENT '工具名称',
    tool_provider     VARCHAR(64)    NULL COMMENT '工具提供方 local / mcp',
    input_json        JSON           NOT NULL COMMENT '工具入参 JSON',
    model_content_json LONGTEXT      NULL COMMENT '模型可见内容块 JSON（审计投影；二进制以媒体描述代替）',
    tool_result       MEDIUMTEXT     NULL COMMENT '工具完整结果 JSON（历史回放/前端用）',
    status            TINYINT        NOT NULL DEFAULT 0 COMMENT '0=RUNNING,1=SUCCESS,2=FAILED,3=TIMEOUT',
    error_msg         TEXT           NULL COMMENT '错误信息',
    started_at        DATETIME(3)    NOT NULL COMMENT '开始时间',
    finished_at       DATETIME(3)    NULL COMMENT '结束时间',
    duration_ms       BIGINT         NULL COMMENT '耗时毫秒',
    create_time       DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建\r\n  时间',
    update_time       DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted           TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_run_tool_call (run_id, tool_call_id),
    UNIQUE KEY uk_llm_dispatch (llm_invocation_id, dispatch_index),
    KEY idx_tool_run_create (run_id, deleted, create_time DESC),
    KEY idx_tool_name_create (tool_name, deleted, create_time DESC),
    KEY idx_tool_parent_call (run_id, parent_tool_call_id, deleted),
    KEY idx_tool_parent_call_id (parent_tool_call_id, deleted),
    KEY idx_tool_child_session (child_session_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具调用\r\n  账本表';

CREATE TABLE IF NOT EXISTS ai_agent_user_question (
    id                   BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    question_id          VARCHAR(64)    NOT NULL COMMENT '问题对外ID',
    user_id              VARCHAR(64)    NULL COMMENT '用户ID',
    session_id           VARCHAR(128)   NOT NULL COMMENT '会话ID',
    source_run_id        BIGINT         NULL COMMENT '源 dialogue_run.id',
    source_request_id    VARCHAR(64)    NOT NULL COMMENT '源 requestId',
    tool_invocation_id   BIGINT         NULL COMMENT '源 tool_invocation.id',
    tool_call_id         VARCHAR(128)   NULL COMMENT '模型 toolCallId',
    questions_json       JSON           NOT NULL COMMENT '题目 JSON',
    answers_json         JSON           NULL COMMENT '答案 JSON',
    status               VARCHAR(32)    NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING|RESUME_PENDING|RESUMING|ANSWERED|TIMEOUT|CANCELLED|FAILED',
    expires_at           DATETIME(3)    NULL COMMENT '过期时间',
    resume_request_id    VARCHAR(64)    NULL COMMENT '续跑 requestId',
    resume_context_json  JSON           NULL COMMENT '瘦续跑上下文（agentId/entryAgent/PlanMode）',
    create_time          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted              TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_question_id (question_id, deleted),
    UNIQUE KEY uk_user_question_resume (resume_request_id, deleted),
    UNIQUE KEY uk_user_question_open_only ((
        CASE
            WHEN deleted = 0 AND status IN ('PENDING', 'RESUME_PENDING', 'RESUMING')
            THEN session_id
            ELSE NULL
        END
    )),
    KEY idx_user_question_session_status (session_id, status, deleted, create_time DESC),
    KEY idx_user_question_user (user_id, deleted, create_time DESC),
    KEY idx_user_question_source_request (source_request_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AskUserQuestion 交互附属状态（非第二账本）';

CREATE TABLE IF NOT EXISTS ai_agent_desktop_control (
    id                   BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    control_id           VARCHAR(64)    NOT NULL COMMENT '桌面控制对外ID',
    user_id              VARCHAR(64)    NULL COMMENT '用户ID',
    session_id           VARCHAR(128)   NOT NULL COMMENT '会话ID',
    owner_key            VARCHAR(128)   NULL COMMENT '沙箱 ownerKey',
    source_run_id        BIGINT         NULL COMMENT '源 dialogue_run.id',
    source_request_id    VARCHAR(64)    NOT NULL COMMENT '源 requestId',
    tool_invocation_id   BIGINT         NULL COMMENT '源 tool_invocation.id',
    tool_call_id         VARCHAR(128)   NULL COMMENT '模型 toolCallId',
    reason               VARCHAR(1024)  NULL COMMENT '给用户看的原因',
    stream_url           VARCHAR(2048)  NULL COMMENT 'noVNC URL（仅前端；observation 不用）',
    hold_until           DOUBLE         NULL COMMENT '用户操作 hold 到期 unix 秒',
    status               VARCHAR(32)    NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING|RESUME_PENDING|RESUMING|COMPLETED|CANCELLED|FAILED',
    resume_request_id    VARCHAR(64)    NULL COMMENT '续跑 requestId',
    resume_context_json  JSON           NULL COMMENT '瘦续跑上下文（agentId/entryAgent/PlanMode）',
    create_time          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted              TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_desktop_control_id (control_id, deleted),
    UNIQUE KEY uk_desktop_control_resume (resume_request_id, deleted),
    KEY idx_desktop_control_session_status (session_id, status, deleted, create_time DESC),
    KEY idx_desktop_control_user (user_id, deleted, create_time DESC),
    KEY idx_desktop_control_source_request (source_request_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='RequestDesktopControl 交互附属状态（非第二账本）';

CREATE TABLE IF NOT EXISTS ai_agent_plan_approval (
    id                   BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    approval_id          VARCHAR(64)    NOT NULL COMMENT '审批对外ID',
    user_id              VARCHAR(64)    NULL COMMENT '用户ID',
    session_id           VARCHAR(128)   NOT NULL COMMENT '会话ID',
    source_run_id        BIGINT         NULL COMMENT '源 dialogue_run.id',
    source_request_id    VARCHAR(64)    NOT NULL COMMENT '源 requestId',
    tool_invocation_id   BIGINT         NULL COMMENT '源 tool_invocation.id',
    tool_call_id         VARCHAR(128)   NULL COMMENT '模型 toolCallId',
    plan_content         MEDIUMTEXT     NOT NULL COMMENT '提交审批的计划正文',
    plan_file_path       VARCHAR(512)   NULL COMMENT '计划文件路径',
    decision_json        JSON           NULL COMMENT '决策 JSON（approved/feedback/editedPlanContent）',
    status               VARCHAR(32)    NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING|RESUME_PENDING|RESUMING|ANSWERED|TIMEOUT|CANCELLED|FAILED',
    expires_at           DATETIME(3)    NULL COMMENT '过期时间',
    resume_request_id    VARCHAR(64)    NULL COMMENT '续跑 requestId',
    resume_context_json  JSON           NULL COMMENT '瘦续跑上下文（agentId/entryAgent/PlanMode）',
    create_time          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted              TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_plan_approval_id (approval_id, deleted),
    UNIQUE KEY uk_plan_approval_resume (resume_request_id, deleted),
    KEY idx_plan_approval_session_status (session_id, status, deleted, create_time DESC),
    KEY idx_plan_approval_user (user_id, deleted, create_time DESC),
    KEY idx_plan_approval_source_request (source_request_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ExitPlanMode 计划审批附属状态（非第二账本）';

CREATE TABLE IF NOT EXISTS ai_agent_tool_output_deep_search (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    tool_invocation_id BIGINT         NULL COMMENT '所属 tool invocation ID',
    run_id             BIGINT         NULL COMMENT '所属 run ID',
    request_id         VARCHAR(64)    NOT NULL COMMENT '请求ID',
    session_id         VARCHAR(128)   NULL COMMENT '会话ID',
    tool_call_id       VARCHAR(128)   NOT NULL COMMENT 'toolCallId',
    status             TINYINT        NOT NULL COMMENT '终态状态',
    error_msg          TEXT           NULL COMMENT '错误信息',
    query              VARCHAR(512)   NULL COMMENT '原始查询',
    answer_summary     TEXT           NULL COMMENT '回答摘要',
    stages_json        JSON           NULL COMMENT '阶段结果 JSON',
    created_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_invocation (tool_invocation_id),
    UNIQUE KEY uk_request_tool_call (request_id, tool_call_id),
    KEY idx_run_created (run_id, created_at DESC),
    KEY idx_status_created (status, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='deep_search 输出表';

CREATE TABLE IF NOT EXISTS ai_agent_tool_output_code_interpreter (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    tool_invocation_id BIGINT         NULL COMMENT '所属 tool invocation ID',
    run_id             BIGINT         NULL COMMENT '所属 run ID',
    request_id         VARCHAR(64)    NOT NULL COMMENT '请求ID',
    session_id         VARCHAR(128)   NULL COMMENT '会话ID',
    tool_call_id       VARCHAR(128)   NOT NULL COMMENT 'toolCallId',
    status             TINYINT        NOT NULL COMMENT '终态状态',
    error_msg          TEXT           NULL COMMENT '错误信息',
    code_output        MEDIUMTEXT     NULL COMMENT '代码执行输出',
    content            MEDIUMTEXT     NULL COMMENT '正文内容',
    code               MEDIUMTEXT     NULL COMMENT '执行代码',
    `explain`          MEDIUMTEXT     NULL COMMENT '补充解释',
    created_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_invocation (tool_invocation_id),
    UNIQUE KEY uk_request_tool_call (request_id, tool_call_id),
    KEY idx_run_created (run_id, created_at DESC),
    KEY idx_status_created (status, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='code_interpreter 输出表';

CREATE TABLE IF NOT EXISTS ai_agent_tool_output_data_analysis (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    tool_invocation_id BIGINT         NULL COMMENT '所属 tool invocation ID',
    run_id             BIGINT         NULL COMMENT '所属 run ID',
    request_id         VARCHAR(64)    NOT NULL COMMENT '请求ID',
    session_id         VARCHAR(128)   NULL COMMENT '会话ID',
    tool_call_id       VARCHAR(128)   NOT NULL COMMENT 'toolCallId',
    status             TINYINT        NOT NULL COMMENT '终态状态',
    error_msg          TEXT           NULL COMMENT '错误信息',
    task               TEXT           NULL COMMENT '任务描述',
    summary            TEXT           NULL COMMENT '摘要',
    content            MEDIUMTEXT     NULL COMMENT '分析正文',
    created_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_invocation (tool_invocation_id),
    UNIQUE KEY uk_request_tool_call (request_id, tool_call_id),
    KEY idx_run_created (run_id, created_at DESC),
    KEY idx_status_created (status, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='data_analysis 输出表';

CREATE TABLE IF NOT EXISTS ai_agent_tool_output_multimodal_agent (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    tool_invocation_id BIGINT         NULL COMMENT '所属 tool invocation ID',
    run_id             BIGINT         NULL COMMENT '所属 run ID',
    request_id         VARCHAR(64)    NOT NULL COMMENT '请求ID',
    session_id         VARCHAR(128)   NULL COMMENT '会话ID',
    tool_call_id       VARCHAR(128)   NOT NULL COMMENT 'toolCallId',
    status             TINYINT        NOT NULL COMMENT '终态状态',
    error_msg          TEXT           NULL COMMENT '错误信息',
    summary            TEXT           NULL COMMENT '摘要',
    markdown_content   MEDIUMTEXT     NULL COMMENT 'Markdown 正文',
    created_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_invocation (tool_invocation_id),
    UNIQUE KEY uk_request_tool_call (request_id, tool_call_id),
    KEY idx_run_created (run_id, created_at DESC),
    KEY idx_status_created (status, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='multimodal_agent 输出表';

CREATE TABLE IF NOT EXISTS ai_agent_tool_output_image_generation (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    tool_invocation_id BIGINT         NULL COMMENT '所属 tool invocation ID',
    run_id             BIGINT         NULL COMMENT '所属 run ID',
    request_id         VARCHAR(64)    NOT NULL COMMENT '请求ID',
    request_source     VARCHAR(32)    NOT NULL COMMENT '请求来源 agent/\r\n  workspace',
    session_id         VARCHAR(128)   NULL COMMENT '会话ID',
    owner_user_id      VARCHAR(64)    NULL COMMENT 'owner user id; NULL legacy rows are not shown in history',
    tool_call_id       VARCHAR(128)   NOT NULL COMMENT 'toolCallId',
    status             TINYINT        NOT NULL COMMENT '终态状态',
    error_msg          TEXT           NULL COMMENT '错误信息',
    prompt             TEXT           NULL COMMENT '提示词',
    mode               VARCHAR(32)    NULL COMMENT '模式',
    summary            TEXT           NULL COMMENT '摘要',
    size               VARCHAR(32)    NULL COMMENT '输出尺寸',
    batch_count        INT            NULL COMMENT '批次数量',
    source_image_count INT            NULL COMMENT '参考图数量',
    mask_image_count   INT            NULL COMMENT '蒙版图数量',
    used_fallback      TINYINT(1)     NULL COMMENT '是否走降级路径',
    created_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_invocation (tool_invocation_id),
    UNIQUE KEY uk_request_tool_call (request_id, tool_call_id),
    KEY idx_request_source_created (request_source, created_at DESC),
    KEY idx_image_history_owner (request_source, owner_user_id, created_at DESC),
    KEY idx_run_created (run_id, created_at DESC),
    KEY idx_status_created (status, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='image_generation_tool 输出表';

CREATE TABLE IF NOT EXISTS ai_agent_tool_output_canvas_publish (
    id                   BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    tool_invocation_id   BIGINT         NULL COMMENT '所属 tool invocation ID',
    run_id               BIGINT         NULL COMMENT '所属 run ID',
    request_id           VARCHAR(64)    NOT NULL COMMENT '请求ID',
    session_id           VARCHAR(128)   NULL COMMENT '会话ID',
    tool_call_id         VARCHAR(128)   NOT NULL COMMENT 'toolCallId',
    status               TINYINT        NOT NULL COMMENT '终态状态',
    error_msg            TEXT           NULL COMMENT '错误信息',
    title                VARCHAR(500)   NULL COMMENT '画布标题',
    mode                 VARCHAR(32)    NULL COMMENT '发布模式',
    primary_file_name    VARCHAR(256)   NULL COMMENT '主文件名',
    preview_url          VARCHAR(1024)  NULL COMMENT '预览地址',
    download_url         VARCHAR(1024)  NULL COMMENT '下载地址',
    open_in_panel        TINYINT        NULL COMMENT '是否打开面板',
    salvaged             TINYINT        NULL COMMENT '是否截断恢复',
    created_at           DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at           DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_invocation (tool_invocation_id),
    UNIQUE KEY uk_request_tool_call (request_id, tool_call_id),
    KEY idx_run_created (run_id, created_at DESC),
    KEY idx_status_created (status, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='canvas_publish 输出表';

CREATE TABLE IF NOT EXISTS ai_agent_artifact (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    run_id             BIGINT         NULL COMMENT '所属 run ID',
    request_id         VARCHAR(64)    NULL COMMENT '所属请求ID，兼容非 run 场景',
    tool_invocation_id BIGINT         NULL COMMENT '所属 tool invocation，输入文件为\r\n  空',
    tool_call_id       VARCHAR(128)   NULL COMMENT '所属 toolCallId，输入文件为空',
    artifact_role      VARCHAR(16)    NOT NULL COMMENT 'input / output',
    visibility         VARCHAR(16)    NOT NULL COMMENT 'visible / internal',
    source_type        VARCHAR(32)    NOT NULL COMMENT 'user_upload / tool_output',
    source_name        VARCHAR(128)   NULL COMMENT '来源名称',
    file_name          VARCHAR(256)   NOT NULL COMMENT '文件名',
    storage_key        VARCHAR(512)   NOT NULL DEFAULT '' COMMENT '稳定资源 key',
    download_url       VARCHAR(1024)  NULL COMMENT '下载地址',
    preview_url        VARCHAR(1024)  NULL COMMENT '预览地址',
    mime_type          VARCHAR(128)   NULL COMMENT 'MIME 类型',
    file_size          BIGINT         NULL COMMENT '文件大小',
    file_hash          VARCHAR(128)   NULL COMMENT '文件哈希',
    metadata_json      JSON           NULL COMMENT '扩展元数据',
    create_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创\r\n  建时间',
    update_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted            TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_request_tool_storage (request_id, tool_call_id, storage_key),
    KEY idx_artifact_run_create (run_id, deleted, create_time DESC),
    KEY idx_artifact_request_tool (request_id, tool_call_id, deleted, create_time DESC),
    KEY idx_artifact_tool (tool_invocation_id, deleted, create_time DESC),
    KEY idx_artifact_role (artifact_role, visibility, deleted, create_time DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='执行输入\r\n  输出产物账本表';

CREATE TABLE IF NOT EXISTS ai_agent_timeline_item (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id          VARCHAR(128) NOT NULL COMMENT '所属会话ID',
    run_id              VARCHAR(64)  NOT NULL COMMENT '所属 requestId / runId',
    item_id             VARCHAR(192) NOT NULL COMMENT '稳定时间线项ID',
    parent_item_id      VARCHAR(192) NULL COMMENT '父时间线项ID',
    agent_id            VARCHAR(128) NULL COMMENT 'main 或子 Agent 运行时ID',
    kind                VARCHAR(32)  NOT NULL COMMENT 'ASSISTANT_MESSAGE/REASONING/TOOL_CALL/ARTIFACT/PLAN/HITL/SUBAGENT/SYSTEM_NOTICE',
    phase               VARCHAR(16)  NOT NULL COMMENT 'INTERMEDIATE/SUMMARY/FINAL',
    status              VARCHAR(16)  NOT NULL COMMENT 'RUNNING/WAITING_INPUT/COMPLETED/FAILED/CANCELLED',
    order_key           BIGINT       NOT NULL DEFAULT 0 COMMENT '首次出现后不可变；0 表示待 live seq 分配',
    sub_order           INT          NOT NULL DEFAULT 0 COMMENT '同 order_key 内排序',
    updated_seq         BIGINT       NOT NULL DEFAULT 0 COMMENT '最后更新事件序号',
    source_type         VARCHAR(16)  NOT NULL COMMENT 'LLM/TOOL/ARTIFACT/RUN/SYSTEM',
    llm_invocation_id   BIGINT       NULL COMMENT '来源 LLM invocation ID',
    tool_invocation_id  BIGINT       NULL COMMENT '来源 tool invocation ID',
    artifact_id         BIGINT       NULL COMMENT '来源 artifact ID',
    create_time         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted             TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_timeline_session_item (session_id, item_id, deleted),
    KEY idx_timeline_run_order (run_id, deleted, order_key, sub_order, id),
    KEY idx_timeline_session_order (session_id, deleted, order_key, sub_order, id),
    KEY idx_timeline_parent (session_id, parent_item_id, deleted),
    KEY idx_timeline_artifact (artifact_id),
    KEY idx_timeline_tool (tool_invocation_id),
    KEY idx_timeline_llm (llm_invocation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent 时间线目录（非完整事件账本）';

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

CREATE TABLE IF NOT EXISTS ai_agent_ltm_curated_entry (
    id                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    stream_id           BIGINT       NULL COMMENT '可选 FK -> prompt_memory_stream.id',
    owner_type          VARCHAR(16)  NOT NULL COMMENT 'USER/VISITOR',
    owner_id            VARCHAR(64)  NOT NULL COMMENT '归属键',
    scope               VARCHAR(32)  NOT NULL COMMENT 'curated/user',
    content             TEXT         NOT NULL COMMENT '条目正文',
    status              VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/PENDING_APPROVAL/DELETED',
    source_session_id   VARCHAR(128)  NULL COMMENT '写入来源 session',
    source_request_id   VARCHAR(64)  NULL COMMENT '写入来源 request',
    write_origin        VARCHAR(32)  NULL COMMENT 'tool/background_review/system',
    create_time         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted             TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    KEY idx_ltm_curated_owner_scope (owner_type, owner_id, scope, deleted, status),
    KEY idx_ltm_curated_stream (stream_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户级策展记忆条目（无向量）';

CREATE TABLE IF NOT EXISTS ai_agent_working_memory_turn (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id         VARCHAR(128)  NOT NULL COMMENT '会话ID',
    memory_scope       VARCHAR(64)  NOT NULL DEFAULT 'main' COMMENT 'main 或 sub:{agentId}',
    request_id         VARCHAR(128) NOT NULL COMMENT '请求ID（含 wm-compact-* 合成 id）',
    run_id             BIGINT       NULL COMMENT '关联 dialogue_run.id',
    turn_seq           INT          NOT NULL COMMENT 'session 内从 1 递增',
    entry_agent        VARCHAR(32)  NOT NULL COMMENT 'react / plan_solve',
    status             TINYINT      NOT NULL DEFAULT 1 COMMENT '1=READY,0=BUILDING,2=INVALID',
    schema_version     INT          NOT NULL DEFAULT 1 COMMENT '投影协议版本',
    message_count      INT          NOT NULL DEFAULT 0 COMMENT '消息条数',
    token_estimate     INT          NOT NULL DEFAULT 0 COMMENT 'token 估算',
    started_at         DATETIME(3)  NULL COMMENT '开始时间',
    finished_at        DATETIME(3)  NULL COMMENT '结束时间',
    create_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted            TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wm_turn_request (request_id, deleted),
    UNIQUE KEY uk_wm_turn_session_scope_seq (session_id, memory_scope, turn_seq, deleted),
    KEY idx_wm_turn_session (session_id, deleted, turn_seq DESC),
    KEY idx_wm_turn_session_scope (session_id, memory_scope, deleted, turn_seq DESC),
    KEY idx_wm_turn_run (run_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作记忆轮次头（投影）';

CREATE TABLE IF NOT EXISTS ai_agent_working_memory_message (
    id                   BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id           VARCHAR(128)   NOT NULL COMMENT '会话ID',
    memory_scope         VARCHAR(64)   NOT NULL DEFAULT 'main' COMMENT 'main 或 sub:{agentId}',
    turn_id              BIGINT        NOT NULL COMMENT 'FK -> working_memory_turn.id',
    request_id           VARCHAR(128)  NOT NULL COMMENT '请求ID（含 wm-compact-* 合成 id）',
    origin_message_key   VARCHAR(192)  NOT NULL COMMENT '???????????? request_id:seq_no',
    run_id               BIGINT        NULL COMMENT '关联 dialogue_run.id',
    seq_no               INT           NOT NULL COMMENT 'turn 内从 0 递增',
    role                 VARCHAR(16)   NOT NULL COMMENT 'USER/ASSISTANT/TOOL/SYSTEM',
    content              MEDIUMTEXT    NULL COMMENT '消息文本',
    reasoning_content    MEDIUMTEXT    NULL COMMENT '模型原生 CoT / reasoning_content',
    tool_call_id         VARCHAR(128)  NULL COMMENT 'TOOL 关联 id',
    tool_calls_json      JSON          NULL COMMENT 'ASSISTANT.toolCalls',
    content_blocks_json  LONGTEXT      NULL COMMENT '模型可见内容块 JSON（完整媒体）',
    message_kind         VARCHAR(32)   NOT NULL COMMENT 'query/assistant/tool_observation/final_summary/system_note/background_notification',
    visibility           VARCHAR(32)   NOT NULL DEFAULT 'ALL' COMMENT 'ALL=用户与模型可见；MODEL_ONLY=仅模型可见（后台任务通知、附件清单）',
    token_estimate       INT           NOT NULL DEFAULT 0 COMMENT 'token 估算',
    create_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted              TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wm_msg_turn_seq (turn_id, seq_no, deleted),
    KEY idx_wm_msg_session_seq (session_id, deleted, turn_id, seq_no),
    KEY idx_wm_msg_session_scope (session_id, memory_scope, deleted, turn_id, seq_no),
    KEY idx_wm_msg_request (request_id, deleted, seq_no),
    KEY idx_wm_msg_origin (session_id, origin_message_key, deleted),
    KEY idx_wm_msg_visibility (session_id, visibility, deleted),
    FULLTEXT KEY ft_wm_msg_content (content) WITH PARSER ngram
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作记忆消息行（自包含 hydrate）';

-- 工作记忆压缩事件审计表（记录压缩前后 token、摘要文本、压缩后的投影状态）
CREATE TABLE IF NOT EXISTS ai_agent_working_memory_compaction (
    id                    BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id            VARCHAR(128)   NOT NULL COMMENT '会话ID',
    trigger_request_id    VARCHAR(64)   NOT NULL COMMENT '触发压缩的当前请求ID',
    compact_request_id    VARCHAR(128)  NULL COMMENT '写入 working_memory 的 compact request_id',
    strategy              VARCHAR(32)   NOT NULL COMMENT 'micro-only/session-memory/full-llm/drop-oldest',
    status                TINYINT       NOT NULL DEFAULT 1 COMMENT '1=SUCCESS,2=FAILED',
    before_tokens         INT           NOT NULL DEFAULT 0 COMMENT '压缩前 token 估算',
    after_tokens          INT           NOT NULL DEFAULT 0 COMMENT '压缩后 token 估算',
    before_message_count  INT           NOT NULL DEFAULT 0 COMMENT '压缩前消息条数',
    after_message_count   INT           NOT NULL DEFAULT 0 COMMENT '压缩后消息条数',
    threshold_tokens      INT           NOT NULL DEFAULT 0 COMMENT '触发阈值',
    summary_text          MEDIUMTEXT    NULL COMMENT '注入用 summary 正文（若有）',
    before_messages_json  MEDIUMTEXT    NULL COMMENT '压缩前 Message 列表 JSON（审计）',
    after_messages_json   MEDIUMTEXT    NULL COMMENT '压缩后 Message 列表 JSON（审计/可重建）',
    error_message         VARCHAR(1024) NULL COMMENT '失败原因',
    create_time           DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time           DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted               TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    KEY idx_wm_compaction_session (session_id, deleted, id DESC),
    KEY idx_wm_compaction_trigger (trigger_request_id, deleted),
    KEY idx_wm_compaction_strategy (session_id, strategy, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作记忆压缩事件审计表';

-- LTM memory-only fork 执行观测（压缩前 flush / background review）
CREATE TABLE IF NOT EXISTS ai_agent_ltm_fork_execution (
    id                      BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id              VARCHAR(128)   NOT NULL COMMENT '会话ID',
    trigger_request_id      VARCHAR(64)   NULL COMMENT '触发本 fork 的父 requestId',
    fork_request_id         VARCHAR(128)  NULL COMMENT 'fork 自身 requestId',
    fork_kind               VARCHAR(32)   NOT NULL COMMENT 'flush / bg-review',
    status                  TINYINT       NOT NULL DEFAULT 1 COMMENT '1=SUCCESS 2=FAILED 3=SKIPPED 4=TIMEOUT',
    skip_reason             VARCHAR(64)   NULL COMMENT '跳过原因: disabled/duplicate/min-turns/interval/in-flight/null-owner/...',
    owner_type              VARCHAR(16)   NULL COMMENT 'USER/VISITOR',
    owner_id                VARCHAR(64)   NULL COMMENT '归属键',
    user_turns              INT           NULL COMMENT '触发时 user turn 数（flush）',
    snapshot_message_count  INT           NULL COMMENT '重放消息条数',
    max_steps               INT           NULL COMMENT 'fork 最大步数',
    timeout_seconds         BIGINT        NULL COMMENT 'fork 超时秒数',
    duration_ms             BIGINT        NULL COMMENT '执行耗时毫秒',
    entries_before          INT           NULL COMMENT 'fork 前 curated+user 活跃条数',
    entries_after           INT           NULL COMMENT 'fork 后 curated+user 活跃条数',
    applied_count           INT           NOT NULL DEFAULT 0 COMMENT '估算新增条数 after-before',
    error_message           VARCHAR(1024) NULL COMMENT '失败/超时信息',
    detail_json             MEDIUMTEXT    NULL COMMENT '扩展观测 JSON',
    create_time             DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time             DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted                 TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    KEY idx_ltm_fork_session (session_id, deleted, id DESC),
    KEY idx_ltm_fork_trigger (trigger_request_id, deleted),
    KEY idx_ltm_fork_kind_status (fork_kind, status, deleted),
    KEY idx_ltm_fork_owner (owner_type, owner_id, deleted, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LTM memory-only fork 执行观测';

-- 会话 Todo + 后台运行任务（非 Execution Ledger）
CREATE TABLE IF NOT EXISTS ai_agent_session_todo (
    id              BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id      VARCHAR(128)   NOT NULL COMMENT '会话ID（listId）',
    task_id         VARCHAR(32)    NOT NULL COMMENT 'Todo 任务ID（会话内自增序号）',
    subject         VARCHAR(512)   NOT NULL COMMENT '短标题',
    description     MEDIUMTEXT     NOT NULL COMMENT '任务详情',
    active_form     VARCHAR(256)   NULL COMMENT '进行时文案',
    status          VARCHAR(32)    NOT NULL DEFAULT 'pending' COMMENT 'pending|in_progress|completed',
    seq_no          INT            NOT NULL DEFAULT 0 COMMENT '排序序号（通常=task_id 数值）',
    create_time     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted         TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_todo (session_id, task_id, deleted),
    KEY idx_session_todo_session (session_id, deleted, seq_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话 Todo 任务列表（TodoWrite）';

CREATE TABLE IF NOT EXISTS ai_agent_background_task (
    id                     BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id             VARCHAR(128)   NOT NULL COMMENT '会话ID',
    task_id                VARCHAR(64)    NOT NULL COMMENT '后台任务ID',
    type                   VARCHAR(32)    NOT NULL DEFAULT 'generic' COMMENT 'local_agent|local_shell|generic',
    status                 VARCHAR(32)    NOT NULL DEFAULT 'running' COMMENT 'running|completed|stopped|failed',
    description            VARCHAR(512)   NULL COMMENT '任务描述',
    command                VARCHAR(512)   NULL COMMENT '命令/子类型摘要',
    agent_id               VARCHAR(64)    NULL COMMENT '子 Agent id',
    agent_type             VARCHAR(64)    NULL COMMENT 'subagent_type',
    child_session_id       VARCHAR(128)   NULL COMMENT '子 Agent 子会话 ID',
    child_request_id       VARCHAR(128)   NULL COMMENT '子 Agent 本轮 run requestId',
    parent_session_id      VARCHAR(128)   NULL COMMENT '直接父会话 ID',
    parent_request_id      VARCHAR(128)   NULL COMMENT '发起派发的父 run requestId',
    parent_tool_use_id     VARCHAR(128)   NULL COMMENT '父 Agent/SendMessage 工具调用 ID',
    parent_agent_id        VARCHAR(64)    NULL COMMENT '直接父 Agent 稳定 ID',
    owner_agent_id         VARCHAR(64)    NULL COMMENT '创建该后台任务的当前 Agent ID',
    root_session_id        VARCHAR(128)   NULL COMMENT '整棵子 Agent 树的根会话 ID',
    delegation_depth       INT            NULL COMMENT '根 Agent=0，子 Agent=1',
    phase                  VARCHAR(32)    NULL COMMENT 'running|waiting_background',
    execution_mode         VARCHAR(16)    NULL COMMENT 'inline|pool',
    closing_turn_count     INT            NOT NULL DEFAULT 0 COMMENT '后台唤醒后的收尾轮次数',
    prompt                 MEDIUMTEXT     NULL COMMENT '派发 prompt',
    output                 MEDIUMTEXT     NULL COMMENT '终态输出摘要',
    error_msg              VARCHAR(1024)  NULL COMMENT '错误信息',
    total_tool_use_count   INT            NULL COMMENT '工具调用次数',
    total_duration_ms      BIGINT         NULL COMMENT '耗时毫秒',
    total_tokens           INT            NULL COMMENT '子 Agent 真实 token 用量',
    started_at_ms          BIGINT         NULL COMMENT '开始时间 epoch ms',
    ended_at_ms            BIGINT         NULL COMMENT '结束时间 epoch ms',
    notified               TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '完成通知是否已随工作记忆持久化；0=待补投',
    create_time            DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time            DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted                TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_bg_task (session_id, task_id, deleted),
    KEY idx_session_bg_session (session_id, deleted, update_time DESC),
    KEY idx_session_bg_status (session_id, status, deleted),
    KEY idx_bg_tree_root_status_agent (root_session_id, status, agent_id),
    KEY idx_bg_tree_parent_agent (parent_session_id, agent_id),
    KEY idx_bg_tree_owner_status (owner_agent_id, status),
    KEY idx_bg_tree_child_status (child_session_id, status),
    KEY idx_bg_parent_session_status (parent_session_id, deleted, status, ended_at_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='后台运行任务（Agent run_in_background / TaskOutput）';

-- 用户中途输入与后台任务通知共用同一套会话级投递队列。
-- 数据库是唯一事实源；内存队列只作为唤醒提示，不能承载未落库消息。
CREATE TABLE IF NOT EXISTS ai_agent_session_inbox (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID（同时作为会话内投递顺序）',
    session_id         VARCHAR(128)   NOT NULL COMMENT '会话ID',
    kind               VARCHAR(32)    NOT NULL COMMENT 'USER_MESSAGE|BACKGROUND_NOTIFICATION|EXTERNAL_EVENT',
    visibility         VARCHAR(16)    NOT NULL COMMENT 'ALL|MODEL_ONLY',
    state              VARCHAR(16)    NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING|CLAIMED|DELIVERED|HELD|FAILED|CANCELLED',
    idempotency_key    VARCHAR(160)   NOT NULL COMMENT '幂等键：用户 clientMessageId / background taskId',
    payload_json       MEDIUMTEXT     NOT NULL COMMENT '原始消息载荷 JSON',
    source_run_id      VARCHAR(64)    NULL COMMENT '产生该消息的 run / requestId',
    claimed_by_run_id  VARCHAR(64)    NULL COMMENT '当前认领该消息的 run',
    lease_until_ms     BIGINT         NULL COMMENT '认领租约到期 epoch ms',
    attempt_count      INT            NOT NULL DEFAULT 0 COMMENT '已尝试投递次数',
    next_attempt_at_ms BIGINT         NULL COMMENT '下一次允许投递的 epoch ms；NULL 表示立即可投',
    last_attempt_at_ms BIGINT         NULL COMMENT '最近一次 claim 的 epoch ms',
    last_error_code    VARCHAR(64)    NULL COMMENT '最近一次失败错误码',
    last_error_msg     VARCHAR(512)   NULL COMMENT '最近一次失败摘要',
    created_at_ms      BIGINT         NOT NULL COMMENT '创建时间 epoch ms',
    delivered_at_ms    BIGINT         NULL COMMENT '写入工作记忆并 ACK 的时间 epoch ms',
    create_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted            TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_inbox_key (session_id, idempotency_key, deleted),
    KEY idx_session_inbox_claim (session_id, kind, state, id, deleted),
    KEY idx_session_inbox_state (session_id, state, id, deleted),
    KEY idx_session_inbox_retry (session_id, kind, state, next_attempt_at_ms, id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话级用户输入/后台通知统一投递队列';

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

CREATE TABLE IF NOT EXISTS ai_agent_kernel_browser_session (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_key VARCHAR(128) NOT NULL COMMENT '稳定 userId',
    kernel_session_id VARCHAR(64) NOT NULL COMMENT 'Kernel browser session_id',
    kernel_browser_name VARCHAR(255) NOT NULL COMMENT '稳定 Agent Browser name',
    last_used_at DATETIME NOT NULL COMMENT '最近一次成功取得 CDP endpoint 的时间',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_kernel_browser_owner (owner_key),
    UNIQUE KEY uk_kernel_browser_session (kernel_session_id),
    UNIQUE KEY uk_kernel_browser_name (kernel_browser_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Cute owner 与 Kernel 云端 browser 外部资源映射（非 Execution Ledger）';

-- =============================================================================
-- IM 渠道（specs/027-im-channel-qq）
-- 不属于 Execution Ledger：绑定与平台身份是渠道侧配置，不是执行事实。
-- =============================================================================

CREATE TABLE IF NOT EXISTS ai_agent_channel_binding (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    owner_user_id      VARCHAR(64)  NOT NULL COMMENT '绑定者 user_account.user_id',
    platform           VARCHAR(32)  NOT NULL DEFAULT 'qqbot' COMMENT '平台标识',
    app_id             VARCHAR(64)  NOT NULL COMMENT 'QQ 机器人 AppID',
    -- 明文存储（用户决策）。能读本表即可接管对应 bot，禁止在日志中打印。
    app_secret         VARCHAR(128) NOT NULL COMMENT 'QQ 机器人 AppSecret（明文，禁止打印）',
    bot_openid         VARCHAR(128) NULL COMMENT '扫码者 openid（仅展示，非授权依据）',
    status             VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ACTIVE/ERROR/DISABLED',
    last_error         VARCHAR(512) NULL COMMENT '最近一次连接错误，供前端展示',
    connected_at       DATETIME(3)  NULL COMMENT '最近一次连接成功时间',
    create_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted            TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_channel_binding_app (platform, app_id, deleted),
    UNIQUE KEY uk_channel_binding_owner (owner_user_id, platform, deleted),
    KEY idx_channel_binding_status (status, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='IM 渠道机器人绑定（app_secret 明文）';

CREATE TABLE IF NOT EXISTS ai_agent_channel_identity (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    binding_id         BIGINT       NOT NULL COMMENT '所属 binding',
    platform           VARCHAR(32)  NOT NULL DEFAULT 'qqbot' COMMENT '平台标识',
    platform_user_id   VARCHAR(128) NOT NULL COMMENT 'QQ openid',
    user_id            VARCHAR(64)  NOT NULL COMMENT '内部身份 ch_{bindingId}_{hash}',
    display_name       VARCHAR(128) NULL COMMENT 'QQ 昵称，仅日志与排障',
    first_seen_at      DATETIME(3)  NOT NULL COMMENT '首次出现',
    last_seen_at       DATETIME(3)  NOT NULL COMMENT '最近出现',
    create_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted            TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_channel_identity (binding_id, platform, platform_user_id, deleted),
    KEY idx_channel_identity_user (user_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='IM 平台用户到内部身份的映射';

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
-- file_record 一张表管所有用户文件（purpose 区分场景），
-- status 走 pending -> ready/failed/expired；字节真相在 Python Home。
-- session_state 存已读/CuteUi目录/技能视图/计划四类会话私有记性，
-- 主键 (session_id, kind)，旧磁盘 JSON 状态文件随之删除、不迁移存量。
CREATE TABLE IF NOT EXISTS file_record (
    id         VARCHAR(64)  NOT NULL COMMENT '文件记录ID（UUID）',
    owner_id   VARCHAR(64)  NOT NULL COMMENT '用户ID（Home owner）',
    purpose    VARCHAR(32)  NOT NULL COMMENT 'attachment/skill/avatar/artifact/...',
    session_id VARCHAR(128) NULL COMMENT '绑定会话（可空）',
    name       VARCHAR(512) NULL COMMENT '原始文件名',
    home_path  VARCHAR(1024) NULL COMMENT 'Home相对逻辑路径',
    size       BIGINT       NULL COMMENT '字节数',
    hash       VARCHAR(64)  NULL COMMENT 'sha256 hex',
    status     VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending/ready/failed/expired',
    meta_json  JSON         NULL COMMENT 'Python提取的元数据（页数/工作表数等）',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_file_record_owner_status (owner_id, status, created_at),
    KEY idx_file_record_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通用文件记录（阶段3直连传输记账）';

CREATE TABLE IF NOT EXISTS session_state (
    session_id   VARCHAR(128) NOT NULL COMMENT '会话ID（含子Agent sub_ 前缀）',
    kind         VARCHAR(32)  NOT NULL COMMENT 'workspace_read/cuteui_catalog/skill_view/plan',
    payload_json JSON         NOT NULL COMMENT '状态载荷',
    version      BIGINT       NOT NULL DEFAULT 1 COMMENT '乐观版本，upsert自增',
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (session_id, kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话私有状态（阶段3迁库，替代磁盘JSON）';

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
