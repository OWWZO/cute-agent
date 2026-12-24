-- Hotspot events, heat, reports, paid receipts/budgets, notifications/deliveries.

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
