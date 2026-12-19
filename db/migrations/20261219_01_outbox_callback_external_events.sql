-- 事件网关：外部事件审计表 + 订阅表；Inbox 新增 EXTERNAL_EVENT 类型。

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

ALTER TABLE ai_agent_session_inbox
    MODIFY COLUMN kind VARCHAR(32) NOT NULL COMMENT 'USER_MESSAGE|BACKGROUND_NOTIFICATION|EXTERNAL_EVENT';
