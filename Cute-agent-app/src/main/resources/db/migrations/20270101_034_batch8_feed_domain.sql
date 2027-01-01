-- spec 034 第 8 批：热点产品表迁 feed / ingest / media / eval 分域
-- 已有旧表的开发库手动执行本迁移：先建分域表（IF NOT EXISTS 兼容第 6/7 批已建表），
-- 只导入信源配置到 ingest_sources，文章与产品存量不回填、从切换日起向前抓，
-- 最后删除全部 hotspot_* 产品表。全新库走 schema.sql + data.sql，不要跑本迁移。
-- 热点全局数据 owner 为空表示系统；legacy 标识与现行功能字段用扩展列承接，
-- canonical 字段多为生成列与 legacy 同步（沿前几批先例）。
-- selected_state 并入 feed_surface_state（surface_key='hotspot_selected'），
-- translation / english_copy / quote_translation 并入 feed_content_variants（variant_kind 区分）。

CREATE TABLE IF NOT EXISTS ingest_sources (
    source_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    source_name VARCHAR(255) GENERATED ALWAYS AS (name) STORED COMMENT 'canonical',
    source_kind VARCHAR(32) GENERATED ALWAYS AS (kind) STORED COMMENT 'canonical',
    feed_url VARCHAR(1024) NULL COMMENT 'canonical',
    config_json JSON GENERATED ALWAYS AS (config) STORED COMMENT 'canonical',
    status VARCHAR(32) GENERATED ALWAYS AS (CASE WHEN enabled = 1 THEN 'active' ELSE 'disabled' END) STORED COMMENT 'canonical',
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
    UNIQUE KEY uk_ingest_sources_source_id (source_id),
    PRIMARY KEY (id),
    KEY idx_ingest_sources_source_due (enabled, next_fetch_at),
    KEY idx_ingest_sources_source_kind (kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='热点信源';


CREATE TABLE IF NOT EXISTS ingest_events (
    ingest_event_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    source_id VARCHAR(128) NULL COMMENT 'canonical',
    event_kind VARCHAR(64) GENERATED ALWAYS AS (kind) STORED COMMENT 'canonical',
    payload_json JSON GENERATED ALWAYS AS (summary) STORED COMMENT 'canonical',
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    client      VARCHAR(128) NOT NULL,
    kind        VARCHAR(64)  NOT NULL,
    status      VARCHAR(32)  NOT NULL,
    summary     JSON         NULL,
    error       TEXT         NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_ingest_events_ingest_event_id (ingest_event_id),
    KEY idx_ingest_events_source_created (source_id, created_at),
    PRIMARY KEY (id),
    KEY idx_ingest_events_ingest_event_client (client, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外部推送事件';


CREATE TABLE IF NOT EXISTS ingest_discoveries (
    discovery_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    discovered_url VARCHAR(1024) NULL COMMENT 'canonical',
    status VARCHAR(32) NOT NULL DEFAULT 'discovered' COMMENT 'canonical',
    article_id    VARCHAR(80)   NOT NULL,
    source_id     VARCHAR(128)  NOT NULL,
    via           VARCHAR(64)   NOT NULL,
    discovered_at DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_ingest_discoveries_discovery_id (discovery_id),
    PRIMARY KEY (article_id, source_id, via)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料发现记录';


CREATE TABLE IF NOT EXISTS feed_articles (
    article_uuid CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    canonical_url VARCHAR(2048) GENERATED ALWAYS AS (url) STORED COMMENT 'canonical',
    fetched_at DATETIME(3) GENERATED ALWAYS AS (discovered_at) STORED COMMENT 'canonical',
    status VARCHAR(32) GENERATED ALWAYS AS (processing_state) STORED COMMENT 'canonical',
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
    UNIQUE KEY uk_feed_articles_article_uuid (article_uuid),
    PRIMARY KEY (id),
    UNIQUE KEY uk_feed_articles_article_identity (identity_key),
    KEY idx_feed_articles_article_source_discovered (source_id, discovered_at DESC),
    KEY idx_feed_articles_article_discovered (discovered_at DESC),
    KEY idx_feed_articles_article_source_published (source_id, published_at),
    KEY idx_feed_articles_article_processing (processing_state, processing_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='热点资料';


CREATE TABLE IF NOT EXISTS feed_article_revisions (
    revision_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    revision_no INT GENERATED ALWAYS AS (revision) STORED COMMENT 'canonical',
    article_id    VARCHAR(80)   NOT NULL,
    revision      INT           NOT NULL,
    content_hash  CHAR(64)      NULL,
    title         VARCHAR(1024) NOT NULL,
    body_text     LONGTEXT      NULL,
    created_at    DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_article_revisions_revision_id (revision_id),
    PRIMARY KEY (article_id, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料修订';


CREATE TABLE IF NOT EXISTS feed_stories (
    story_uuid CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    summary_text TEXT GENERATED ALWAYS AS (summary) STORED COMMENT 'canonical',
    status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT 'canonical',
    first_seen_at DATETIME(3) GENERATED ALWAYS AS (first_report_at) STORED COMMENT 'canonical',
    last_seen_at DATETIME(3) GENERATED ALWAYS AS (latest_at) STORED COMMENT 'canonical',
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
    UNIQUE KEY uk_feed_stories_story_uuid (story_uuid),
    PRIMARY KEY (id),
    UNIQUE KEY uk_feed_stories_story_public_id (public_id),
    KEY idx_feed_stories_story_latest (latest_at DESC),
    KEY idx_feed_stories_story_merged (merged_into, latest_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件';


CREATE TABLE IF NOT EXISTS feed_story_aliases (
    alias_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    alias_text VARCHAR(512) GENERATED ALWAYS AS (public_id) STORED COMMENT 'canonical',
    public_id   CHAR(36)     NOT NULL,
    story_id    BIGINT       NOT NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_story_aliases_alias_id (alias_id),
    KEY idx_feed_story_aliases_alias_text (alias_text),
    PRIMARY KEY (public_id),
    KEY idx_feed_story_aliases_story_alias_story (story_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件旧公开ID别名';


CREATE TABLE IF NOT EXISTS feed_story_digests (
    digest_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    digest_text LONGTEXT GENERATED ALWAYS AS (digest) STORED COMMENT 'canonical',
    model_name VARCHAR(128) NULL COMMENT 'canonical',
    story_id    BIGINT       NOT NULL,
    version     INT          NOT NULL,
    digest      LONGTEXT     NULL,
    receipt_id  BIGINT       NULL,
    article_ids JSON         NULL,
    inputs_hash CHAR(64)     NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_story_digests_digest_id (digest_id),
    PRIMARY KEY (story_id, version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件综述历史';


CREATE TABLE IF NOT EXISTS feed_story_heat_hourly (
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    hour_bucket DATETIME(3) GENERATED ALWAYS AS (`hour`) STORED COMMENT 'canonical',
    heat_score DECIMAL(18,4) GENERATED ALWAYS AS (heat) STORED COMMENT 'canonical',
    article_count INT GENERATED ALWAYS AS (participants) STORED COMMENT 'canonical',
    story_id      BIGINT        NOT NULL,
    `hour`        DATETIME(3)   NOT NULL,
    heat          DECIMAL(18,4) NOT NULL DEFAULT 0,
    participants  INT           NOT NULL DEFAULT 0,
    cohort        VARCHAR(64)   NULL,
    complete      TINYINT(1)    NOT NULL DEFAULT 0,
    PRIMARY KEY (story_id, `hour`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件每小时热度';


CREATE TABLE IF NOT EXISTS feed_story_links (
    link_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    article_id VARCHAR(80) NULL COMMENT 'canonical',
    link_kind VARCHAR(32) GENERATED ALWAYS AS (relation) STORED COMMENT 'canonical',
    story_id    BIGINT       NOT NULL,
    other_id    BIGINT       NOT NULL,
    relation    VARCHAR(16)  NOT NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_story_links_link_id (link_id),
    PRIMARY KEY (story_id, other_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件关联';


CREATE TABLE IF NOT EXISTS feed_story_signals (
    signal_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    signal_kind VARCHAR(32) GENERATED ALWAYS AS (kind) STORED COMMENT 'canonical',
    signal_value DECIMAL(18,4) NULL COMMENT 'canonical',
    created_at DATETIME(3) GENERATED ALWAYS AS (observed_at) STORED COMMENT 'canonical',
    story_id        BIGINT       NOT NULL,
    article_id      VARCHAR(80)  NOT NULL,
    participant_key VARCHAR(255) NOT NULL,
    source_id       VARCHAR(128) NULL,
    kind            VARCHAR(16)  NOT NULL,
    observed_at     DATETIME(3)  NOT NULL,
    UNIQUE KEY uk_feed_story_signals_signal_id (signal_id),
    KEY idx_feed_story_signals_kind_created (story_id, signal_kind, created_at),
    PRIMARY KEY (story_id, article_id),
    KEY idx_feed_story_signals_story_signal_observed (observed_at DESC),
    KEY idx_feed_story_signals_story_signal_story_observed (story_id, observed_at DESC),
    KEY idx_feed_story_signals_story_signal_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事件热度信号';


CREATE TABLE IF NOT EXISTS feed_facts (
    fact_uuid CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    fact_text VARCHAR(1024) GENERATED ALWAYS AS (title) STORED COMMENT 'canonical',
    confidence DECIMAL(4,3) NULL COMMENT 'canonical',
    status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT 'canonical',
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
    UNIQUE KEY uk_feed_facts_fact_uuid (fact_uuid),
    PRIMARY KEY (id),
    UNIQUE KEY uk_feed_facts_fact_public_id (public_id),
    KEY idx_feed_facts_fact_story (story_id),
    KEY idx_feed_facts_fact_created (created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事实';


CREATE TABLE IF NOT EXISTS feed_fact_articles (
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    evidence_text JSON GENERATED ALWAYS AS (evidence) STORED COMMENT 'canonical',
    fact_id     BIGINT       NOT NULL,
    article_id  VARCHAR(80)  NOT NULL,
    role        VARCHAR(16)  NOT NULL,
    evidence    JSON         NULL,
    manual      TINYINT(1)   NOT NULL DEFAULT 0,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (fact_id, article_id),
    KEY idx_feed_fact_articles_fact_article_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='事实与资料关系';


CREATE TABLE IF NOT EXISTS feed_analyses (
    analysis_uuid CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    story_id BIGINT NULL COMMENT 'canonical',
    analysis_kind VARCHAR(32) NOT NULL DEFAULT 'article_analysis' COMMENT 'canonical',
    result_json JSON GENERATED ALWAYS AS (output) STORED COMMENT 'canonical',
    model_name VARCHAR(128) GENERATED ALWAYS AS (model) STORED COMMENT 'canonical',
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
    UNIQUE KEY uk_feed_analyses_analysis_uuid (analysis_uuid),
    KEY idx_feed_analyses_story (story_id),
    PRIMARY KEY (id),
    KEY idx_feed_analyses_analysis_article (article_id, id DESC),
    KEY idx_feed_analyses_analysis_revision (article_id, input_revision, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资料分析';


CREATE TABLE IF NOT EXISTS feed_selection_events (
    selection_event_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    story_id BIGINT NULL COMMENT 'canonical',
    decision VARCHAR(32) GENERATED ALWAYS AS (op) STORED COMMENT 'canonical',
    reason_text TEXT NULL COMMENT 'canonical',
    actor VARCHAR(64) NOT NULL DEFAULT 'system' COMMENT 'canonical',
    created_at DATETIME(3) GENERATED ALWAYS AS (changed_at) STORED COMMENT 'canonical',
    seq         BIGINT       NOT NULL,
    article_id  VARCHAR(80)  NOT NULL,
    op          VARCHAR(16)  NOT NULL,
    changed_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    payload     JSON         NULL,
    UNIQUE KEY uk_feed_selection_events_selection_event_id (selection_event_id),
    PRIMARY KEY (seq),
    KEY idx_feed_selection_events_selected_ledger_article (article_id, seq DESC),
    KEY idx_feed_selection_events_selected_ledger_changed (changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='精选同步账本';


CREATE TABLE IF NOT EXISTS feed_editorial_overrides (
    override_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    target_key VARCHAR(128) GENERATED ALWAYS AS (article_id) STORED COMMENT 'canonical',
    override_json JSON GENERATED ALWAYS AS (fields) STORED COMMENT 'canonical',
    actor VARCHAR(128) GENERATED ALWAYS AS (updated_by) STORED COMMENT 'canonical',
    created_at DATETIME(3) GENERATED ALWAYS AS (updated_at) STORED COMMENT 'canonical',
    article_id  VARCHAR(80)  NOT NULL,
    fields      JSON         NOT NULL,
    visibility  VARCHAR(16)  NULL,
    reason      TEXT         NULL,
    version     INT          NOT NULL DEFAULT 1,
    updated_by  VARCHAR(128) NULL,
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_editorial_overrides_override_id (override_id),
    PRIMARY KEY (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='人工编辑覆盖';


CREATE TABLE IF NOT EXISTS feed_grouping_decisions (
    decision_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    group_key VARCHAR(128) NULL COMMENT 'canonical',
    decision VARCHAR(32) GENERATED ALWAYS AS (verdict) STORED COMMENT 'canonical',
    reason_text TEXT NULL COMMENT 'canonical',
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    article_id  VARCHAR(80)   NOT NULL,
    fact_id     BIGINT        NULL,
    story_id    BIGINT        NULL,
    verdict     VARCHAR(32)   NOT NULL,
    candidates  JSON          NULL,
    receipt_id  BIGINT        NULL,
    created_at  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_grouping_decisions_decision_id (decision_id),
    PRIMARY KEY (id),
    KEY idx_feed_grouping_decisions_grouping_decision_article (article_id, id DESC),
    KEY idx_feed_grouping_decisions_grouping_decision_fact (fact_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='归组判定';


CREATE TABLE IF NOT EXISTS feed_grouping_overrides (
    override_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    story_id BIGINT NULL COMMENT 'canonical',
    group_key VARCHAR(128) GENERATED ALWAYS AS (article_id) STORED COMMENT 'canonical',
    article_id  VARCHAR(80)  NOT NULL,
    mode        VARCHAR(32)  NOT NULL,
    reason      TEXT         NULL,
    actor       VARCHAR(128) NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feed_grouping_overrides_override_id (override_id),
    PRIMARY KEY (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='人工归组覆盖';


CREATE TABLE IF NOT EXISTS feed_rankings (
    ranking_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    ranking_kind VARCHAR(32) NOT NULL DEFAULT 'hot' COMMENT 'canonical',
    item_key VARCHAR(128) NULL COMMENT 'canonical',
    rank_no INT NULL COMMENT 'canonical',
    score DECIMAL(18,4) NULL COMMENT 'canonical',
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    computed_at   DATETIME(3)  NOT NULL,
    rule_version  VARCHAR(64)  NOT NULL,
    entries       JSON         NOT NULL,
    evidence      JSON         NULL,
    published     TINYINT(1)   NOT NULL DEFAULT 0,
    UNIQUE KEY uk_feed_rankings_ranking_id (ranking_id),
    KEY idx_feed_rankings_kind_computed (ranking_kind, computed_at, rank_no),
    PRIMARY KEY (id),
    KEY idx_feed_rankings_hot_ranking_computed (computed_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='预计算热点榜';


CREATE TABLE IF NOT EXISTS feed_reports (
    report_uuid CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    report_kind VARCHAR(32) GENERATED ALWAYS AS (kind) STORED COMMENT 'canonical',
    title VARCHAR(512) NULL COMMENT 'canonical',
    body_text LONGTEXT NULL COMMENT 'canonical',
    status VARCHAR(32) NOT NULL DEFAULT 'published' COMMENT 'canonical',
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
    UNIQUE KEY uk_feed_reports_report_uuid (report_uuid),
    PRIMARY KEY (id),
    UNIQUE KEY uk_feed_reports_report_kind_key (kind, `key`),
    UNIQUE KEY uk_feed_reports_report_kind_issue (kind, issue_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='日报/周报/月报';


CREATE TABLE IF NOT EXISTS feed_report_revisions (
    revision_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    revision_no INT GENERATED ALWAYS AS (revision) STORED COMMENT 'canonical',
    body_text LONGTEXT NULL COMMENT 'canonical',
    report_id     BIGINT       NOT NULL,
    revision      INT          NOT NULL,
    content       JSON         NOT NULL,
    generated_at  DATETIME(3)  NULL,
    reason        TEXT         NULL,
    UNIQUE KEY uk_feed_report_revisions_revision_id (revision_id),
    PRIMARY KEY (report_id, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='报告修订';


CREATE TABLE IF NOT EXISTS feed_publications (
    publication_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    report_id BIGINT NULL COMMENT 'canonical',
    unit_id CHAR(36) NULL COMMENT 'canonical',
    status VARCHAR(32) GENERATED ALWAYS AS (visibility) STORED COMMENT 'canonical',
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
    UNIQUE KEY uk_feed_publications_publication_id (publication_id),
    PRIMARY KEY (article_id),
    KEY idx_feed_publications_publication_timeline (timeline_at DESC, article_id),
    KEY idx_feed_publications_publication_sort (sort_at DESC, article_id),
    KEY idx_feed_publications_publication_visible (visible_after),
    KEY idx_feed_publications_publication_story (story_id),
    KEY idx_feed_publications_publication_fact (fact_id),
    KEY idx_feed_publications_publication_tags ((CAST(tags AS CHAR(64) ARRAY)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='唯一公开投影';


CREATE TABLE IF NOT EXISTS media_items (
    media_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    resource_id CHAR(36) NULL COMMENT 'canonical',
    media_kind VARCHAR(32) NOT NULL DEFAULT 'image' COMMENT 'canonical',
    display_json JSON NULL COMMENT 'canonical',
    status VARCHAR(32) NOT NULL DEFAULT 'visible' COMMENT 'canonical',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    url_hash    CHAR(64)     NOT NULL,
    article_id  VARCHAR(80)  NOT NULL,
    url         TEXT         NOT NULL,
    UNIQUE KEY uk_media_items_media_id (media_id),
    PRIMARY KEY (url_hash, article_id),
    KEY idx_media_items_media_display_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='公开文章展示的媒体';


CREATE TABLE IF NOT EXISTS feed_media_state (
    media_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    state VARCHAR(32) NOT NULL DEFAULT 'revoked' COMMENT 'canonical',
    reason_text TEXT NULL COMMENT 'canonical',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    url_hash    CHAR(64)    NOT NULL,
    expires_at  DATETIME(3) NOT NULL,
    UNIQUE KEY uk_feed_media_state_media_id (media_id),
    PRIMARY KEY (url_hash),
    KEY idx_feed_media_state_media_revocation_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='图片撤回拒绝列表';


CREATE TABLE IF NOT EXISTS eval_runs (
    eval_run_uuid CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    eval_kind VARCHAR(32) NOT NULL DEFAULT 'selectbench' COMMENT 'canonical',
    config_json JSON NULL COMMENT 'canonical',
    status VARCHAR(32) NOT NULL DEFAULT 'completed' COMMENT 'canonical',
    started_at DATETIME(3) GENERATED ALWAYS AS (created_at) STORED COMMENT 'canonical',
    finished_at DATETIME(3) NULL COMMENT 'canonical',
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
    UNIQUE KEY uk_eval_runs_eval_run_uuid (eval_run_uuid),
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SelectBench运行';


CREATE TABLE IF NOT EXISTS eval_results (
    eval_result_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    eval_run_id BIGINT GENERATED ALWAYS AS (run_id) STORED COMMENT 'canonical',
    item_key VARCHAR(128) GENERATED ALWAYS AS (case_id) STORED COMMENT 'canonical',
    result_json JSON NULL COMMENT 'canonical',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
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
    UNIQUE KEY uk_eval_results_eval_result_id (eval_result_id),
    KEY idx_eval_results_run (eval_run_id),
    PRIMARY KEY (run_id, model, case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SelectBench逐案例结果';


CREATE TABLE IF NOT EXISTS feed_content_variants (
    variant_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'canonical UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    source_kind VARCHAR(32) NULL COMMENT 'canonical 来源类型 article/tweet/text',
    source_key VARCHAR(255) NULL COMMENT 'canonical 来源键',
    locale VARCHAR(16) NULL COMMENT 'canonical 语言',
    variant_kind VARCHAR(32) NULL COMMENT 'canonical 变体类型 translation/english_copy/quote_translation',
    variant_text LONGTEXT NULL COMMENT 'canonical 变体正文',
    status VARCHAR(32) NOT NULL DEFAULT 'ready' COMMENT 'canonical 状态',
    article_id VARCHAR(80) NULL COMMENT '扩展列：翻译文章',
    lang VARCHAR(16) NULL COMMENT '扩展列：翻译语言',
    revision INT NULL COMMENT '扩展列：翻译修订',
    title VARCHAR(1024) NULL COMMENT '扩展列：译题',
    body_html LONGTEXT NULL COMMENT '扩展列：译文 HTML',
    body_text LONGTEXT NULL COMMENT '扩展列：译文正文',
    complete TINYINT(1) NOT NULL DEFAULT 1 COMMENT '扩展列：翻译完整',
    origin VARCHAR(16) NULL COMMENT '扩展列：翻译来源',
    zh_hash CHAR(64) NULL COMMENT '扩展列：英文文案中文摘要',
    zh TEXT NULL COMMENT '扩展列：英文文案中文原文',
    kind VARCHAR(16) NULL COMMENT '扩展列：英文文案类型',
    en LONGTEXT NULL COMMENT '扩展列：英文文案',
    original_of CHAR(64) NULL COMMENT '扩展列：英文文案原文摘要',
    failures INT NOT NULL DEFAULT 0 COMMENT '扩展列：英文文案失败次数',
    held_by BIGINT NULL COMMENT '扩展列：英文文案占用者',
    tweet_id VARCHAR(128) NULL COMMENT '扩展列：引用帖标识',
    text_hash CHAR(64) NULL COMMENT '扩展列：引用帖文本摘要',
    text_zh LONGTEXT NULL COMMENT '扩展列：引用帖译文',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (variant_id),
    UNIQUE KEY uk_feed_content_variants_translation (article_id, lang),
    UNIQUE KEY uk_feed_content_variants_zh_hash (zh_hash),
    UNIQUE KEY uk_feed_content_variants_tweet (tweet_id),
    KEY idx_feed_content_variants_kind_updated (variant_kind, updated_at),
    KEY idx_feed_content_variants_source (source_kind, source_key, locale, variant_kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='内容变体：翻译/英文文案/引用帖译文（spec 034 第8批）';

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


CREATE TABLE IF NOT EXISTS feed_surface_state (
    surface_key   VARCHAR(128) NOT NULL COMMENT '展示面键，如 featured_conversations',
    item_key      VARCHAR(128) NOT NULL COMMENT '条目键，如 featured_id',
    owner_user_id VARCHAR(64)  NULL,
    state_json    JSON         NULL COMMENT '展示状态',
    sort_no       INT          NOT NULL DEFAULT 0 COMMENT '排序',
    updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    article_id   VARCHAR(80)  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT '扩展列：热点精选文章',
    in_set       TINYINT(1)   NULL COMMENT '扩展列：热点精选是否在集',
    payload_hash CHAR(64)     CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT '扩展列：热点精选载荷摘要',
    last_seq     BIGINT       NULL COMMENT '扩展列：热点精选账本序号',
    UNIQUE KEY uk_feed_surface_state_article (article_id),
    KEY idx_feed_surface_state_selected (surface_key, in_set, article_id),
    PRIMARY KEY (surface_key, item_key),
    KEY idx_feed_surface_state_owner (owner_user_id, surface_key, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Feed 展示面状态（精品排序与状态）';



CREATE TABLE IF NOT EXISTS feed_prompts (
    prompt_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    prompt_key VARCHAR(128) NOT NULL COMMENT '提示词键',
    prompt_text MEDIUMTEXT NOT NULL COMMENT '提示词正文',
    version INT NOT NULL DEFAULT 1 COMMENT '版本',
    status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (prompt_id),
    UNIQUE KEY uk_feed_prompts_key_version (prompt_key, version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Feed 提示词（spec 034 第8批）';

CREATE TABLE IF NOT EXISTS feed_runs (
    feed_run_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    owner_user_id VARCHAR(64) NULL COMMENT '空为系统全局数据',
    run_kind VARCHAR(32) NOT NULL COMMENT '运行类型 fetch/analysis/selection/report',
    work_id VARCHAR(128) NULL COMMENT 'runtime_work_items.work_id',
    status VARCHAR(32) NOT NULL DEFAULT 'running' COMMENT '状态',
    started_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at DATETIME(3) NULL COMMENT '结束时间',
    error_text TEXT NULL COMMENT '错误',
    PRIMARY KEY (feed_run_id),
    KEY idx_feed_runs_kind_started (run_kind, started_at DESC),
    KEY idx_feed_runs_status_started (status, started_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Feed 管线运行（spec 034 第8批）';

CREATE TABLE IF NOT EXISTS feed_run_steps (
    step_id CHAR(36) NOT NULL DEFAULT (UUID()) COMMENT 'UUID',
    feed_run_id CHAR(36) NOT NULL COMMENT 'feed_runs.feed_run_id',
    step_no INT NOT NULL COMMENT '步骤序号',
    step_kind VARCHAR(32) NOT NULL COMMENT '步骤类型',
    input_json JSON NULL COMMENT '输入',
    output_json JSON NULL COMMENT '输出',
    status VARCHAR(32) NOT NULL DEFAULT 'running' COMMENT '状态',
    duration_ms INT NULL COMMENT '耗时毫秒',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (step_id),
    UNIQUE KEY uk_feed_run_steps_run_step (feed_run_id, step_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Feed 管线运行步骤（spec 034 第8批）';

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE feed_surface_state ADD COLUMN article_id VARCHAR(80) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT ''扩展列：热点精选文章''', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'feed_surface_state' AND column_name = 'article_id');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE feed_surface_state ADD COLUMN in_set TINYINT(1) NULL COMMENT ''扩展列：热点精选是否在集''', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'feed_surface_state' AND column_name = 'in_set');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE feed_surface_state ADD COLUMN payload_hash CHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT ''扩展列：热点精选载荷摘要''', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'feed_surface_state' AND column_name = 'payload_hash');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE feed_surface_state ADD COLUMN last_seq BIGINT NULL COMMENT ''扩展列：热点精选账本序号''', 'SELECT 1') FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'feed_surface_state' AND column_name = 'last_seq');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE feed_surface_state ADD UNIQUE KEY uk_feed_surface_state_article (article_id)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'feed_surface_state' AND index_name = 'uk_feed_surface_state_article');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE feed_surface_state ADD KEY idx_feed_surface_state_selected (surface_key, in_set, article_id)', 'SELECT 1') FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'feed_surface_state' AND index_name = 'idx_feed_surface_state_selected');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 只迁信源配置：文章与产品存量不回填，向前抓取入新表。
INSERT INTO ingest_sources
    (id, name, kind, config, tags, owner_entity_id, tier, selection_class, participation_mode,
     signal_group_id, uses, interval_minutes, site_fulltext, syndicate_fulltext, enabled, health,
     fail_count, last_fetch_at, last_ok_at, last_error, `cursor`, next_fetch_at, icon_url,
     icon_checked_at, created_at, updated_at)
SELECT id, name, kind, config, tags, owner_entity_id, tier, selection_class, participation_mode,
       signal_group_id, uses, interval_minutes, site_fulltext, syndicate_fulltext, enabled, health,
       fail_count, last_fetch_at, last_ok_at, last_error, `cursor`, next_fetch_at, icon_url,
       icon_checked_at, created_at, updated_at
FROM hotspot_source
ON DUPLICATE KEY UPDATE name = VALUES(name), kind = VALUES(kind), config = VALUES(config),
    tags = VALUES(tags), owner_entity_id = VALUES(owner_entity_id), tier = VALUES(tier),
    selection_class = VALUES(selection_class), participation_mode = VALUES(participation_mode),
    signal_group_id = VALUES(signal_group_id), uses = VALUES(uses),
    interval_minutes = VALUES(interval_minutes), site_fulltext = VALUES(site_fulltext),
    syndicate_fulltext = VALUES(syndicate_fulltext), enabled = VALUES(enabled),
    health = VALUES(health), fail_count = VALUES(fail_count),
    next_fetch_at = VALUES(next_fetch_at), icon_url = VALUES(icon_url),
    icon_checked_at = VALUES(icon_checked_at), updated_at = VALUES(updated_at);

DROP TABLE IF EXISTS hotspot_source;
DROP TABLE IF EXISTS hotspot_ingest_event;
DROP TABLE IF EXISTS hotspot_article_discovery;
DROP TABLE IF EXISTS hotspot_article_revision;
DROP TABLE IF EXISTS hotspot_article;
DROP TABLE IF EXISTS hotspot_story_alias;
DROP TABLE IF EXISTS hotspot_story_digest;
DROP TABLE IF EXISTS hotspot_story_heat_hourly;
DROP TABLE IF EXISTS hotspot_story_link;
DROP TABLE IF EXISTS hotspot_story_signal;
DROP TABLE IF EXISTS hotspot_story;
DROP TABLE IF EXISTS hotspot_fact_article;
DROP TABLE IF EXISTS hotspot_fact;
DROP TABLE IF EXISTS hotspot_analysis;
DROP TABLE IF EXISTS hotspot_selected_ledger;
DROP TABLE IF EXISTS hotspot_selected_state;
DROP TABLE IF EXISTS hotspot_editorial_override;
DROP TABLE IF EXISTS hotspot_grouping_decision;
DROP TABLE IF EXISTS hotspot_grouping_override;
DROP TABLE IF EXISTS hotspot_hot_ranking;
DROP TABLE IF EXISTS hotspot_report_revision;
DROP TABLE IF EXISTS hotspot_report;
DROP TABLE IF EXISTS hotspot_publication;
DROP TABLE IF EXISTS hotspot_translation;
DROP TABLE IF EXISTS hotspot_english_copy;
DROP TABLE IF EXISTS hotspot_quote_translation;
DROP TABLE IF EXISTS hotspot_media_display;
DROP TABLE IF EXISTS hotspot_media_revocation;
DROP TABLE IF EXISTS hotspot_selectbench_run;
DROP TABLE IF EXISTS hotspot_selectbench_result;
