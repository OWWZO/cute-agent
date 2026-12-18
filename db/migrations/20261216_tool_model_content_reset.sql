-- 工具模型可见内容块迁移：破坏性重置版。
--
-- 本迁移假设旧会话数据已无需保留。它直接删除并重建两张表，
-- 避免在大表上做 ADD COLUMN ... AFTER / 回填 / DROP COLUMN 导致整表多次重建。
-- 执行前请确认 ai_agent_tool_invocation 与 ai_agent_working_memory_message 均可清空。

SET FOREIGN_KEY_CHECKS = 0;

DROP TABLE IF EXISTS ai_agent_working_memory_message;
CREATE TABLE ai_agent_working_memory_message (
    id                   BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id           VARCHAR(128)  NOT NULL COMMENT '会话ID',
    memory_scope         VARCHAR(64)   NOT NULL DEFAULT 'main' COMMENT 'main 或 sub:{agentId}',
    turn_id              BIGINT        NOT NULL COMMENT 'FK -> working_memory_turn.id',
    request_id           VARCHAR(128)  NOT NULL COMMENT '请求ID（含 wm-compact-* 合成 id）',
    origin_message_key   VARCHAR(192)  NOT NULL COMMENT 'unique request_id:seq_no',
    run_id               BIGINT        NULL COMMENT '关联 dialogue_run.id',
    seq_no               INT           NOT NULL COMMENT 'turn 内从 0 递增',
    role                 VARCHAR(16)   NOT NULL COMMENT 'USER/ASSISTANT/TOOL/SYSTEM',
    content              MEDIUMTEXT    NULL COMMENT '消息文本',
    reasoning_content    MEDIUMTEXT    NULL COMMENT '模型原生 CoT / reasoning_content',
    tool_call_id         VARCHAR(128)  NULL COMMENT 'TOOL 关联 id',
    tool_calls_json      JSON          NULL COMMENT 'ASSISTANT.toolCalls',
    content_blocks_json  LONGTEXT      NULL COMMENT '模型可见内容块 JSON（完整媒体）',
    message_kind         VARCHAR(32)   NOT NULL COMMENT 'query/assistant/tool_observation/final_summary/system_note/background_notification',
    visibility           VARCHAR(32)   NOT NULL DEFAULT 'ALL' COMMENT 'ALL=用户与模型可见；MODEL_ONLY=仅模型可见',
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

DROP TABLE IF EXISTS ai_agent_tool_invocation;
CREATE TABLE ai_agent_tool_invocation (
    id                   BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    run_id               BIGINT        NOT NULL COMMENT '所属 run ID',
    llm_invocation_id    BIGINT        NOT NULL COMMENT '来源 LLM invocation ID',
    tool_call_id         VARCHAR(128)  NOT NULL COMMENT '模型返回的 toolCallId',
    parent_tool_call_id  VARCHAR(128)  NULL COMMENT '父 Agent 工具 toolCallId（子 Agent 嵌套）',
    sub_agent_id         VARCHAR(64)   NULL COMMENT '子 Agent 运行时 id',
    sub_agent_type       VARCHAR(64)   NULL COMMENT '子 Agent 类型',
    sub_agent_description VARCHAR(256) NULL COMMENT '子 Agent 任务短描述',
    child_session_id     VARCHAR(128)  NULL COMMENT '子 Agent 子会话 ID（派发开始时写入，回放身份事实）',
    child_request_id     VARCHAR(128)  NULL COMMENT '子 Agent 本轮 run requestId（派发开始时写入）',
    dispatch_index       INT           NOT NULL DEFAULT 0 COMMENT '模型原始分发顺序',
    agent_name           VARCHAR(32)   NOT NULL COMMENT '当前 agent 名称',
    step_no              INT           NULL COMMENT '当前步号',
    tool_name            VARCHAR(128)  NOT NULL COMMENT '工具名称',
    tool_provider        VARCHAR(64)   NULL COMMENT '工具提供方 local / mcp',
    input_json           JSON          NOT NULL COMMENT '工具入参 JSON',
    model_content_json   LONGTEXT      NULL COMMENT '模型可见内容块 JSON（审计投影；二进制以媒体描述代替）',
    tool_result          MEDIUMTEXT    NULL COMMENT '工具完整结果 JSON（历史回放/前端用）',
    status               TINYINT       NOT NULL DEFAULT 0 COMMENT '0=RUNNING,1=SUCCESS,2=FAILED,3=TIMEOUT',
    error_msg            TEXT          NULL COMMENT '错误信息',
    started_at           DATETIME(3)   NOT NULL COMMENT '开始时间',
    finished_at          DATETIME(3)   NULL COMMENT '结束时间',
    duration_ms          BIGINT        NULL COMMENT '耗时毫秒',
    create_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted              TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '软删除',
    PRIMARY KEY (id),
    UNIQUE KEY uk_run_tool_call (run_id, tool_call_id),
    UNIQUE KEY uk_llm_dispatch (llm_invocation_id, dispatch_index),
    KEY idx_tool_run_create (run_id, deleted, create_time DESC),
    KEY idx_tool_name_create (tool_name, deleted, create_time DESC),
    KEY idx_tool_parent_call (run_id, parent_tool_call_id, deleted),
    KEY idx_tool_parent_call_id (parent_tool_call_id, deleted),
    KEY idx_tool_child_session (child_session_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工具调用账本表';

SET FOREIGN_KEY_CHECKS = 1;
