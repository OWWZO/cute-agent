-- Hotspot admin, feedback, eval, operations and Java-only infrastructure tables.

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
