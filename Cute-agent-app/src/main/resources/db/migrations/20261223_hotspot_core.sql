-- Hotspot core: sources, articles, editorial results, public projection, search, cache version.
-- MySQL 8.4; UTC DATETIME(3); no physical foreign keys.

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
    publication_time        DATETIME(3)   NULL,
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
    ('all', 0), ('lists', 0), ('stories', 0), ('reports', 0), ('sources', 0), ('settings', 0);
