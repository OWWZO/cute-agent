---
description: "Task list for AIHOT 全量迁移到 Cute-agent（Java + MySQL）"
---

# Tasks: AIHOT 全量迁移到 Cute-agent（Java + MySQL）

**Input**: Design documents from `/specs/033-aihot-java-port/`

**Prerequisites**: `plan.md`、`spec.md`、`research.md`、`data-model.md`、`contracts/`、`quickstart.md`

**Tests**: 本功能包含验收场景、效果对拍、故障演练和性能门禁，因此包含必要的契约、集成和回归测试任务；测试任务按用户故事和基础设施分组。

**Organization**: 任务按用户故事分组，确保每个故事可独立实现、验证和交付。`[P]` 表示不同文件且无未完成依赖，可并行执行。

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (US1～US6)
- 每个任务描述包含明确的文件路径
- 数据模型约束统一以 `data-model.md` 的 `Entity.field` 形式引用；`T008`～`T010` 覆盖 49 张表的全部受约束字段

## Path Conventions

- Java 后端：`Cute-agent-types`、`Cute-agent-domain`、`Cute-agent-case`、`Cute-agent-infrastructure`、`Cute-agent-trigger`、`Cute-agent-api`、`Cute-agent-app`
- 前端：`ui/src/`
- 数据库迁移：`Cute-agent-app/src/main/resources/db/migrations/`
- 资源与配置：`Cute-agent-app/src/main/resources/hotspot/`
- 测试：各模块 `src/test/java/`、`Cute-agent-app/src/test/resources/hotspot/`
- 对拍与部署脚本：`scripts/hotspot/`、`deploy/hotspot/`

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: 建立模块骨架、依赖、配置入口和测试基础设施。

- [X] T001 在 `pom.xml`、`Cute-agent-app/pom.xml`、`Cute-agent-case/pom.xml`、`Cute-agent-infrastructure/pom.xml`、`Cute-agent-trigger/pom.xml` 增加热点所需依赖：Caffeine、jsoup、Rome、TwelveMonkeys ImageIO、Playwright Java、Testcontainers MySQL；不引入 Redis、PostgreSQL 驱动、Lucene 或 Node sidecar
- [X] T002 创建 `hotspot` 业务域包骨架：`Cute-agent-types/src/main/java/org/wwz/ai/types/hotspot/`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/`、`Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/`、`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/`、`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/`、`Cute-agent-api/src/main/java/org/wwz/ai/api/hotspot/`、`Cute-agent-app/src/main/java/org/wwz/ai/config/hotspot/`
- [X] T003 [P] 在 `ui/src/router/routes.ts` 增加 `/hotspot/**` 与 `/workspace/hotspot/**` 路由常量，并在 `ui/src/router/routes.test.ts` 补充常量与路径生成测试
- [X] T004 [P] 创建 Testcontainers MySQL 8.4 测试基座 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotMySqlTestSupport.java` 和 `Cute-agent-app/src/test/resources/application-hotspot-test.yml`
- [X] T005 [P] 创建 worker 运行配置 `Cute-agent-app/src/main/resources/application-hotspot-worker.yml`，设置 `spring.main.web-application-type=none`、调度器、队列消费者和优雅停机参数
- [X] T006 [P] 在 `Cute-agent-app/src/main/resources/application-dev.yml`、`Cute-agent-app/src/main/resources/application-prod.yml` 增加 `hotspot.datasource`、`hotspot.site-url`、`hotspot.site-name`、`hotspot.ingest-token`、`hotspot.worker.in-api`、`hotspot.cache`、`hotspot.media`、`hotspot.mcp-allowed-hosts` 占位配置

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: 完成所有用户故事共同依赖的 49 张表、领域模型、队列、回执预算、公开读取规则、缓存和鉴权边界。

**⚠️ CRITICAL**: 本阶段完成前不得开始任何用户故事实现。

- [X] T007 [P] 创建 `Cute-agent-app/src/main/resources/db/migrations/20261223_hotspot_core.sql`，按 `data-model.md` 逐字段落地 `hotspot_analysis.article_id`、`hotspot_analysis.category`、`hotspot_analysis.created_at`、`hotspot_analysis.id`、`hotspot_analysis.input_revision`、`hotspot_analysis.model`、`hotspot_analysis.origin`、`hotspot_analysis.output`、`hotspot_analysis.prompt_version`、`hotspot_analysis.reason_zh`、`hotspot_analysis.receipt_ids`、`hotspot_analysis.relevance`、`hotspot_analysis.score`、`hotspot_analysis.selected`、`hotspot_analysis.subjects`、`hotspot_analysis.summary_zh`、`hotspot_analysis.tags`、`hotspot_analysis.title_zh`、`hotspot_article_discovery.article_id`、`hotspot_article_discovery.discovered_at`、`hotspot_article_discovery.source_id`、`hotspot_article_discovery.via`、`hotspot_article_revision.article_id`、`hotspot_article_revision.body_text`、`hotspot_article_revision.content_hash`、`hotspot_article_revision.created_at`、`hotspot_article_revision.revision`、`hotspot_article_revision.title`、`hotspot_article.author`、`hotspot_article.backfill`、`hotspot_article.backfill_reason`、`hotspot_article.body_html`、`hotspot_article.body_status`、`hotspot_article.body_text`、`hotspot_article.content_hash`、`hotspot_article.cover`、`hotspot_article.created_at`、`hotspot_article.discovered_at`、`hotspot_article.excerpt`、`hotspot_article.grouped_at`、`hotspot_article.grouping_error`、`hotspot_article.grouping_receipt_id`、`hotspot_article.grouping_status`、`hotspot_article.id`、`hotspot_article.identity_key`、`hotspot_article.language`、`hotspot_article.media`、`hotspot_article.processing_attempt_tag`、`hotspot_article.processing_attempts`、`hotspot_article.processing_error`、`hotspot_article.processing_queued_at`、`hotspot_article.processing_retry_at`、`hotspot_article.processing_state`、`hotspot_article.publication_time`、`hotspot_article.published_at`、`hotspot_article.published_at_claim`、`hotspot_article.raw`、`hotspot_article.revision`、`hotspot_article.selection_adds_value`、`hotspot_article.selection_value_reason`、`hotspot_article.source_id`、`hotspot_article.source_updated_at`、`hotspot_article.timeline_at`、`hotspot_article.title`、`hotspot_article.updated_at`、`hotspot_article.url`、`hotspot_article.x_article`、`hotspot_article.x_post`、`hotspot_cache_version.scope`、`hotspot_cache_version.updated_at`、`hotspot_cache_version.version`、`hotspot_editorial_override.article_id`、`hotspot_editorial_override.fields`、`hotspot_editorial_override.reason`、`hotspot_editorial_override.updated_at`、`hotspot_editorial_override.updated_by`、`hotspot_editorial_override.version`、`hotspot_editorial_override.visibility`、`hotspot_fetch_run.detail`、`hotspot_fetch_run.error`、`hotspot_fetch_run.finished_at`、`hotspot_fetch_run.found_count`、`hotspot_fetch_run.id`、`hotspot_fetch_run.new_count`、`hotspot_fetch_run.source_id`、`hotspot_fetch_run.started_at`、`hotspot_fetch_run.status`、`hotspot_publication.analysis_id`、`hotspot_publication.article_id`、`hotspot_publication.backfill`、`hotspot_publication.body_mode`、`hotspot_publication.category`、`hotspot_publication.channel`、`hotspot_publication.discovered_at`、`hotspot_publication.eligible`、`hotspot_publication.fact_id`、`hotspot_publication.first_party`、`hotspot_publication.indexable`、`hotspot_publication.original_title`、`hotspot_publication.published_at`、`hotspot_publication.reason`、`hotspot_publication.revision`、`hotspot_publication.score`、`hotspot_publication.search_text`、`hotspot_publication.seat`、`hotspot_publication.selected`、`hotspot_publication.selected_ready_at`、`hotspot_publication.selection_candidate`、`hotspot_publication.seo_excluded_at`、`hotspot_publication.seo_indexed_at`、`hotspot_publication.sort_at`、`hotspot_publication.source_id`、`hotspot_publication.story_id`、`hotspot_publication.stripped_images`、`hotspot_publication.summary`、`hotspot_publication.suppress_original`、`hotspot_publication.syndicate`、`hotspot_publication.tags`、`hotspot_publication.timeline_at`、`hotspot_publication.title`、`hotspot_publication.updated_at`、`hotspot_publication.url`、`hotspot_publication.visibility`、`hotspot_publication.visible_after`、`hotspot_quote_translation.created_at`、`hotspot_quote_translation.origin`、`hotspot_quote_translation.text_hash`、`hotspot_quote_translation.text_zh`、`hotspot_quote_translation.tweet_id`、`hotspot_search_document.article_id`、`hotspot_search_document.body_text`、`hotspot_search_document.search_text`、`hotspot_search_document.summary`、`hotspot_search_document.title`、`hotspot_search_document.updated_at`、`hotspot_selected_ledger.article_id`、`hotspot_selected_ledger.changed_at`、`hotspot_selected_ledger.op`、`hotspot_selected_ledger.payload`、`hotspot_selected_ledger.seq`、`hotspot_selected_state.article_id`、`hotspot_selected_state.in_set`、`hotspot_selected_state.last_seq`、`hotspot_selected_state.payload_hash`、`hotspot_source.config`、`hotspot_source.created_at`、`hotspot_source.cursor`、`hotspot_source.enabled`、`hotspot_source.fail_count`、`hotspot_source.health`、`hotspot_source.icon_checked_at`、`hotspot_source.icon_url`、`hotspot_source.id`、`hotspot_source.interval_minutes`、`hotspot_source.kind`、`hotspot_source.last_error`、`hotspot_source.last_fetch_at`、`hotspot_source.last_ok_at`、`hotspot_source.name`、`hotspot_source.next_fetch_at`、`hotspot_source.owner_entity_id`、`hotspot_source.participation_mode`、`hotspot_source.selection_class`、`hotspot_source.signal_group_id`、`hotspot_source.site_fulltext`、`hotspot_source.syndicate_fulltext`、`hotspot_source.tags`、`hotspot_source.tier`、`hotspot_source.updated_at`、`hotspot_source.uses`、`hotspot_translation_attempt.article_id`、`hotspot_translation_attempt.attempts`、`hotspot_translation_attempt.outcome`、`hotspot_translation_attempt.reason`、`hotspot_translation_attempt.revision`、`hotspot_translation_attempt.updated_at`、`hotspot_translation.article_id`、`hotspot_translation.body_html`、`hotspot_translation.body_text`、`hotspot_translation.complete`、`hotspot_translation.lang`、`hotspot_translation.origin`、`hotspot_translation.revision`、`hotspot_translation.title` 的主键、唯一键、枚举、索引和状态约束
- [X] T008 [P] 创建 `Cute-agent-app/src/main/resources/db/migrations/20261224_hotspot_events_reports.sql`，按 `data-model.md` 逐字段落地 `hotspot_budget.note`、`hotspot_budget.per_day`、`hotspot_budget.per_hour`、`hotspot_budget.per_minute`、`hotspot_budget.service`、`hotspot_budget.updated_at`、`hotspot_delivery_lease.expires_at`、`hotspot_delivery_lease.holder`、`hotspot_delivery_lease.lease_key`、`hotspot_delivery.attempts`、`hotspot_delivery.created_at`、`hotspot_delivery.dedupe_key`、`hotspot_delivery.id`、`hotspot_delivery.payload`、`hotspot_delivery.response`、`hotspot_delivery.sent_at`、`hotspot_delivery.status`、`hotspot_delivery.subject_id`、`hotspot_delivery.subject_kind`、`hotspot_delivery.target_key`、`hotspot_delivery.updated_at`、`hotspot_embedding.created_at`、`hotspot_embedding.kind`、`hotspot_embedding.model`、`hotspot_embedding.ref_id`、`hotspot_embedding.text_hash`、`hotspot_embedding.vec_i8`、`hotspot_fact_article.article_id`、`hotspot_fact_article.created_at`、`hotspot_fact_article.evidence`、`hotspot_fact_article.fact_id`、`hotspot_fact_article.manual`、`hotspot_fact_article.role`、`hotspot_fact.action`、`hotspot_fact.conditions`、`hotspot_fact.created_at`、`hotspot_fact.id`、`hotspot_fact.manual`、`hotspot_fact.object`、`hotspot_fact.occurred_at`、`hotspot_fact.public_id`、`hotspot_fact.story_id`、`hotspot_fact.subject`、`hotspot_fact.title`、`hotspot_fact.updated_at`、`hotspot_grouping_decision.article_id`、`hotspot_grouping_decision.candidates`、`hotspot_grouping_decision.created_at`、`hotspot_grouping_decision.fact_id`、`hotspot_grouping_decision.id`、`hotspot_grouping_decision.receipt_id`、`hotspot_grouping_decision.story_id`、`hotspot_grouping_decision.verdict`、`hotspot_grouping_override.actor`、`hotspot_grouping_override.article_id`、`hotspot_grouping_override.created_at`、`hotspot_grouping_override.mode`、`hotspot_grouping_override.reason`、`hotspot_hot_ranking.computed_at`、`hotspot_hot_ranking.entries`、`hotspot_hot_ranking.evidence`、`hotspot_hot_ranking.id`、`hotspot_hot_ranking.published`、`hotspot_hot_ranking.rule_version`、`hotspot_notify_target.config_ref`、`hotspot_notify_target.enabled`、`hotspot_notify_target.enabled_at`、`hotspot_notify_target.key`、`hotspot_notify_target.kind`、`hotspot_notify_target.note`、`hotspot_notify_target.purpose`、`hotspot_notify_target.updated_at`、`hotspot_receipt_attempt.attempt`、`hotspot_receipt_attempt.auto_released`、`hotspot_receipt_attempt.cost`、`hotspot_receipt_attempt.cost_basis`、`hotspot_receipt_attempt.currency`、`hotspot_receipt_attempt.error`、`hotspot_receipt_attempt.finished_at`、`hotspot_receipt_attempt.id`、`hotspot_receipt_attempt.latency_ms`、`hotspot_receipt_attempt.model`、`hotspot_receipt_attempt.origin`、`hotspot_receipt_attempt.receipt_id`、`hotspot_receipt_attempt.request_id`、`hotspot_receipt_attempt.service`、`hotspot_receipt_attempt.started_at`、`hotspot_receipt_attempt.status`、`hotspot_receipt_attempt.usage`、`hotspot_receipt.attempts`、`hotspot_receipt.completed_at`、`hotspot_receipt.cost`、`hotspot_receipt.cost_basis`、`hotspot_receipt.created_at`、`hotspot_receipt.currency`、`hotspot_receipt.error`、`hotspot_receipt.id`、`hotspot_receipt.logical_key`、`hotspot_receipt.model`、`hotspot_receipt.purpose`、`hotspot_receipt.received_at`、`hotspot_receipt.request`、`hotspot_receipt.request_id`、`hotspot_receipt.response`、`hotspot_receipt.service`、`hotspot_receipt.status`、`hotspot_receipt.subject`、`hotspot_receipt.updated_at`、`hotspot_receipt.usage`、`hotspot_report_revision.content`、`hotspot_report_revision.generated_at`、`hotspot_report_revision.reason`、`hotspot_report_revision.report_id`、`hotspot_report_revision.revision`、`hotspot_report.content`、`hotspot_report.created_at`、`hotspot_report.generated_at`、`hotspot_report.id`、`hotspot_report.issue_number`、`hotspot_report.key`、`hotspot_report.kind`、`hotspot_report.revision`、`hotspot_report.updated_at`、`hotspot_report.window_end`、`hotspot_report.window_start`、`hotspot_story_alias.created_at`、`hotspot_story_alias.public_id`、`hotspot_story_alias.story_id`、`hotspot_story_digest.article_ids`、`hotspot_story_digest.created_at`、`hotspot_story_digest.digest`、`hotspot_story_digest.inputs_hash`、`hotspot_story_digest.receipt_id`、`hotspot_story_digest.story_id`、`hotspot_story_digest.version`、`hotspot_story_heat_hourly.cohort`、`hotspot_story_heat_hourly.complete`、`hotspot_story_heat_hourly.heat`、`hotspot_story_heat_hourly.hour`、`hotspot_story_heat_hourly.participants`、`hotspot_story_heat_hourly.story_id`、`hotspot_story_link.created_at`、`hotspot_story_link.other_id`、`hotspot_story_link.relation`、`hotspot_story_link.story_id`、`hotspot_story_signal.article_id`、`hotspot_story_signal.kind`、`hotspot_story_signal.observed_at`、`hotspot_story_signal.participant_key`、`hotspot_story_signal.source_id`、`hotspot_story_signal.story_id`、`hotspot_story.created_at`、`hotspot_story.digest`、`hotspot_story.digest_updated_at`、`hotspot_story.digest_version`、`hotspot_story.first_report_at`、`hotspot_story.id`、`hotspot_story.latest_at`、`hotspot_story.merged_into`、`hotspot_story.origin`、`hotspot_story.public_id`、`hotspot_story.summary`、`hotspot_story.title`、`hotspot_story.updated_at`、`hotspot_story.version` 的主键、唯一键、枚举、索引和保留策略约束
- [X] T009 [P] 创建 `Cute-agent-app/src/main/resources/db/migrations/20261225_hotspot_admin_infra.sql`，按 `data-model.md` 逐字段落地 `hotspot_audit_log.action`、`hotspot_audit_log.actor`、`hotspot_audit_log.after`、`hotspot_audit_log.before`、`hotspot_audit_log.created_at`、`hotspot_audit_log.id`、`hotspot_audit_log.reason`、`hotspot_audit_log.request_id`、`hotspot_audit_log.subject`、`hotspot_discovery_push_state.key`、`hotspot_discovery_push_state.updated_at`、`hotspot_discovery_push_state.value`、`hotspot_english_copy.en`、`hotspot_english_copy.failures`、`hotspot_english_copy.held_by`、`hotspot_english_copy.kind`、`hotspot_english_copy.original_of`、`hotspot_english_copy.updated_at`、`hotspot_english_copy.zh`、`hotspot_english_copy.zh_hash`、`hotspot_feedback_ban.created_at`、`hotspot_feedback_ban.created_by`、`hotspot_feedback_ban.expires_at`、`hotspot_feedback_ban.reason`、`hotspot_feedback_ban.source_hash`、`hotspot_feedback_submission_state.attempts`、`hotspot_feedback_submission_state.expires_at`、`hotspot_feedback_submission_state.source_hash`、`hotspot_feedback_submission_state.submissions`、`hotspot_feedback.content`、`hotspot_feedback.created_at`、`hotspot_feedback.email`、`hotspot_feedback.forward_error`、`hotspot_feedback.forwarded_at`、`hotspot_feedback.id`、`hotspot_feedback.idea`、`hotspot_feedback.kind`、`hotspot_feedback.note`、`hotspot_feedback.page_url`、`hotspot_feedback.screenshot_key`、`hotspot_feedback.source_hash`、`hotspot_feedback.status`、`hotspot_feedback.surface_id`、`hotspot_feedback.updated_at`、`hotspot_ingest_event.client`、`hotspot_ingest_event.created_at`、`hotspot_ingest_event.error`、`hotspot_ingest_event.id`、`hotspot_ingest_event.kind`、`hotspot_ingest_event.status`、`hotspot_ingest_event.summary`、`hotspot_job_run.detail`、`hotspot_job_run.error`、`hotspot_job_run.finished_at`、`hotspot_job_run.id`、`hotspot_job_run.job`、`hotspot_job_run.started_at`、`hotspot_job_run.status`、`hotspot_job.attempts`、`hotspot_job.available_at`、`hotspot_job.created_at`、`hotspot_job.dedupe_key`、`hotspot_job.finished_at`、`hotspot_job.id`、`hotspot_job.last_error`、`hotspot_job.lease_expires_at`、`hotspot_job.locked_at`、`hotspot_job.locked_by`、`hotspot_job.max_attempts`、`hotspot_job.payload`、`hotspot_job.priority`、`hotspot_job.queue`、`hotspot_job.status`、`hotspot_job.updated_at`、`hotspot_media_display.article_id`、`hotspot_media_display.url`、`hotspot_media_display.url_hash`、`hotspot_media_revocation.expires_at`、`hotspot_media_revocation.url_hash`、`hotspot_selectbench_result.case_id`、`hotspot_selectbench_result.category`、`hotspot_selectbench_result.decision`、`hotspot_selectbench_result.error`、`hotspot_selectbench_result.gold`、`hotspot_selectbench_result.model`、`hotspot_selectbench_result.reason`、`hotspot_selectbench_result.receipt_id`、`hotspot_selectbench_result.relevance`、`hotspot_selectbench_result.run_id`、`hotspot_selectbench_result.score`、`hotspot_selectbench_result.stratum`、`hotspot_selectbench_result.title`、`hotspot_selectbench_run.created_at`、`hotspot_selectbench_run.id`、`hotspot_selectbench_run.imported_by`、`hotspot_selectbench_run.label`、`hotspot_selectbench_run.models`、`hotspot_selectbench_run.prompt_version`、`hotspot_selectbench_run.sample_size`、`hotspot_selectbench_run.seed`、`hotspot_selectbench_run.split`、`hotspot_selectbench_run.summary`、`hotspot_setting.key`、`hotspot_setting.updated_at`、`hotspot_setting.updated_by`、`hotspot_setting.value` 的主键、唯一键、枚举、索引、租约和保留策略约束
- [X] T010 更新 `Cute-agent-app/src/main/resources/db/schema.sql`，把 T007～T009 的 49 张 `hotspot_` 表、FULLTEXT ngram、生成列、多值索引和保留策略快照同步进去，并确认迁移可重复执行
- [X] T011 [P] 在 `Cute-agent-types/src/main/java/org/wwz/ai/types/hotspot/enums/` 创建 SourceKind、Tier、ParticipationMode、SourceHealth、FetchRunStatus、BodyStatus、ProcessingState、GroupingStatus、TranslationOrigin、TranslationOutcome、AnalysisOrigin、Relevance、Visibility、PublicationChannel、BodyMode、LedgerOp、EmbeddingKind、FactRole、StoryOrigin、StoryRelation、StorySignalKind、ReportKind、ReceiptStatus、ReceiptAttemptOrigin、ReceiptAttemptStatus、CostBasis、NotifyPurpose、NotifyKind、DeliveryStatus、FeedbackStatus、FeedbackKind、JobStatus、SelectBenchGold、CacheScope 等枚举，取值与 `data-model.md` 对应字段一致
- [X] T012 [P] 在 `Cute-agent-types/src/main/java/org/wwz/ai/types/hotspot/config/HotspotProperties.java` 和 `Cute-agent-types/src/main/java/org/wwz/ai/types/hotspot/exception/HotspotErrorCode.java` 定义配置、预算默认值、Problem 错误码和失败分类，覆盖 `data-model.md` 的 `hotspot_budget.per_minute/per_hour/per_day` 语义与 `quickstart.md` 的默认值
- [X] T013 [P] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/dao/source/`、`.../dao/content/`、`.../dao/publication/` 创建来源、资料、修订、翻译、分析、人工覆盖、发布投影、账本、搜索文档和缓存版本的 MyBatis PO/Mapper，映射 `data-model.md` 对应字段并配置 JSON TypeHandler
- [X] T014 [P] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/dao/event/`、`.../dao/report/`、`.../dao/receipt/`、`.../dao/notify/` 创建事件、热度、报告、回执、尝试、预算、通知和投递的 MyBatis PO/Mapper
- [X] T015 [P] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/dao/admin/`、`.../dao/feedback/`、`.../dao/operations/`、`.../dao/job/` 创建审计、反馈、设置、运行记录、评测、媒体撤回、任务队列、搜索文档和缓存版本的 MyBatis PO/Mapper
- [X] T016 [P] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/model/` 创建 Source、Article、Analysis、Publication、EditorialOverride、Receipt、Budget、Job、Story、Report 等领域模型，保持枚举与 `data-model.md` 的 `hotspot_source.kind`、`hotspot_article.processing_state`、`hotspot_receipt.status`、`hotspot_job.status` 等状态一致
- [X] T017 [P] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/publication/` 实现唯一公开读取规则：可见性、精选席位、全文许可、撤回、事实证据和渠道规则；明确引用 `data-model.md` 的 `hotspot_publication.visibility/eligible/selected/seat/visible_after/body_mode/suppress_original/syndicate`、`hotspot_fact_article.role`、`hotspot_editorial_override.visibility/version`
- [X] T018 [P] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/policy/` 实现旧文 48 小时、回填、不可信发布时间、北京时间自然日/ISO 周/自然月规则，引用 `data-model.md` 的 `hotspot_article.backfill/backfill_reason/published_at/publication_time/timeline_at`
- [X] T019 [P] 在 `Cute-agent-app/src/main/java/org/wwz/ai/config/hotspot/HotspotDataSourceConfiguration.java` 配置独立 Hikari 连接池、MyBatis 事务管理器和 Mapper 扫描，复用 `spring.datasource.mysql.*` 回落值并遵守 `data-model.md` 的 utf8mb4、UTC `DATETIME(3)` 和无物理外键约定
- [X] T020 [P] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/job/HotspotJobQueue.java` 和 `HotspotJobLeaseRecovery.java` 实现 `FOR UPDATE SKIP LOCKED` 领取、`(queue, dedupe_key)` 幂等、优先级、指数退避、租约回收和优雅停机；引用 `data-model.md` 的 `hotspot_job.queue/dedupe_key/status/attempts/max_attempts/available_at/lease_expires_at`
- [X] T021 [P] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/job/HotspotJobDispatcher.java` 和 `HotspotJobHandler.java` 实现队列名注册与处理分发，覆盖 `data-model.md` 4.3 的 `content.analyze`、`content.extract-body`、`events.group`、`events.digest`、`sources.fetch`、`notify.selected`、`publication.republish-source`、`media.prepare` 等队列
- [X] T022 [P] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/provider/HotspotReceiptService.java` 和 `HotspotBudgetService.java` 实现两层回执、尝试账本、按分钟/小时/天滚动预算、结果不明处理和 30 分钟自动放行一次；引用 `data-model.md` 的 `hotspot_receipt.*`、`hotspot_receipt_attempt.*`、`hotspot_budget.per_minute/per_hour/per_day`
- [X] T023 [P] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/provider/HotspotModelGateway.java` 和 `HotspotEmbeddingGateway.java` 复用 Cute-agent 现有模型配置实现 LLM/embedding 调用，输出绑定模型、提示词版本、token 用量和回执 ID
- [X] T024 [P] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/cache/HotspotReadCache.java` 和 `HotspotCacheVersionPoller.java` 实现 Caffeine fresh/stale-while-revalidate/singleflight、1 秒版本轮询和按 scope 清理；引用 `data-model.md` 的 `hotspot_cache_version.scope/version`
- [X] T025 [P] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAuditService.java` 和 `HotspotSettingService.java` 实现审计、设置、`heartbeat.<role>` 心跳记录；引用 `data-model.md` 的 `hotspot_audit_log.actor/action/subject/reason/before/after/request_id`、`hotspot_setting.key/value/updated_by`
- [X] T026 [P] 更新 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthenticationFilter.java`：放行 `/api/hotspot/**` 非 admin 路径，把 `/api/hotspot/admin/` 纳入管理员路径，保留 ingest/MCP 匿名和控制器内校验；补充 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/auth/HotspotAuthBoundaryTest.java`
- [X] T027 [P] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/support/HotspotProblem.java` 和 `HotspotAdminResponse.java` 实现公开 Problem JSON 与后台 `Response<T>` 包装、HTTP 状态映射和 `Retry-After`
- [X] T028 [P] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotPublicationService.java` 实现从资料、分析、人工覆盖重建 `hotspot_publication`、同步 `hotspot_search_document`、递增 `hotspot_cache_version` 的事务流程；引用 `data-model.md` 的 `hotspot_publication.*`、`hotspot_search_document.article_id`、`hotspot_cache_version.scope`
- [X] T029 [P] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/source/HotspotSeedSourceLoader.java` 实现首次启动导入示范信源且不覆盖已有信源，引用 `data-model.md` 的 `hotspot_source.id/name/kind/config/tier/participation_mode/enabled`
- [X] T030 [P] 在 `Cute-agent-app/src/main/resources/hotspot/` 迁移 AIHOT 行业包配置：`taxonomy.json`、`selection.json`、`sources.json`、`wording.json` 和 `prompts/`；站点名称使用“AI热点”，不复制 AIHOT 品牌、Logo 或线上专属配置
- [X] T031 [P] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotStartupValidator.java` 实现启动校验：迁移表存在、FULLTEXT ngram 可用、worker 配置合法、公开读路径无模型依赖；失败时阻止启动并给出明确错误

**Checkpoint**: 基础设施就绪，US1～US6 可以开始实现；T026 必须先于任何后台或公开 HTTP 接口联调。

## Phase 3: User Story 1 - 读者浏览公开热点内容 (Priority: P1) 🎯 MVP

**Goal**: 匿名读者通过 `/hotspot/**` 页面和站点 API 浏览首页、全部动态、热点、事件、主题、条目和各类报告。

**Independent Test**: 用 `Cute-agent-app/src/test/resources/hotspot/fixtures/` 注入已发布资料，启动 API 后匿名访问首页、全部动态、条目、热点、事件、主题和日报/周报/月报页面，检查内容、排序、分页、搜索和移动端展示。

### Implementation for User Story 1

- [ ] T032 [P] [US1] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotSearchService.java` 实现 MySQL FULLTEXT ngram 搜索：标题 ×3、摘要 ×2、正文 ×1 加权，先过滤公开投影，使用 4 并发 + 8 排队信号量，超限返回 `503` + `Retry-After`
- [ ] T033 [P] [US1] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/search/HotspotSearchRepository.java` 实现 `hotspot_search_document` 的 ngram 查询、相关度/时间排序和公开可见性 JOIN；引用 `data-model.md` 的 `hotspot_search_document.title/summary/body_text/search_text`
- [ ] T034 [P] [US1] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/site/HotspotSiteController.java` 实现 `/api/hotspot/site/**` 的 meta、contact、changelog、stats、timeline、pool、items、original、markdown、hot、stories、story、followups、groups、availability、topics、search suggestions、reports 和反馈读取路由
- [ ] T035 [P] [US1] 在 `Cute-agent-api/src/main/java/org/wwz/ai/api/hotspot/site/` 创建站点 API DTO：TimelineResponse、FeedItemSummary、SiteItemDetail、StoryDetail、ReportView、TopicView、FeedbackRequest/Response 等，字段与 `contracts/site-api-and-feeds.md` 对齐
- [ ] T036 [P] [US1] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotSiteQueryService.java`、`HotspotStoryQueryService.java`、`HotspotReportQueryService.java` 实现时间线聚合、条目详情、事件时间线、报告、阅读组和收藏可用性查询；所有查询只走 `hotspot_publication`
- [ ] T037 [P] [US1] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotTopicService.java` 实现主题目录、主题页和分页，按 `data-model.md` 的 `hotspot_publication.category/tags` 与行业分类映射生成
- [ ] T038 [P] [US1] 在 `ui/src/services/hotspot/publicApi.ts` 和 `ui/src/services/hotspot/types.ts` 实现站点 API 客户端和类型，统一处理 Problem JSON、404/410、ETag 和搜索 503
- [ ] T039 [P] [US1] 在 `ui/src/pages/Hotspot/Public/PublicLayout.tsx` 实现独立公共阅读布局、顶部导航、搜索入口、站点标识“AI热点”和移动端菜单；不套工作台侧栏
- [ ] T040 [P] [US1] 在 `ui/src/pages/Hotspot/Public/Home/index.tsx`、`ui/src/pages/Hotspot/Public/All/index.tsx`、`ui/src/pages/Hotspot/Public/SearchBusy/index.tsx` 实现首页、全部动态、搜索过载页和筛选/分页
- [ ] T041 [P] [US1] 在 `ui/src/pages/Hotspot/Public/ItemDetail/index.tsx` 实现条目详情、原文子视图、正文/摘要模式、来源、发布时间、事件归属和 Markdown 导出入口
- [ ] T042 [P] [US1] 在 `ui/src/pages/Hotspot/Public/Hot/index.tsx`、`ui/src/pages/Hotspot/Public/Stories/index.tsx`、`ui/src/pages/Hotspot/Public/StoryDetail/index.tsx` 实现热点榜、事件归档、事件详情、时间线和关联事件
- [ ] T043 [P] [US1] 在 `ui/src/pages/Hotspot/Public/ReportLatest/index.tsx`、`ui/src/pages/Hotspot/Public/ReportArchive/index.tsx`、`ui/src/pages/Hotspot/Public/ReportDetail/index.tsx` 实现日报/周报/月报最新、归档和指定期次页面
- [ ] T044 [P] [US1] 在 `ui/src/pages/Hotspot/Public/Topics/index.tsx` 和 `ui/src/pages/Hotspot/Public/Topic/index.tsx` 实现主题列表、主题页和分页
- [ ] T045 [P] [US1] 在 `ui/src/pages/Hotspot/Public/StaticPages/` 实现关于、条款、隐私、更新日志和更多页面，文案使用 AI热点站点配置
- [ ] T046 [US1] 在 `ui/src/router/index.tsx` 注册 `/hotspot/**` 公开路由、`/hotspot` 首页、404 和 `/hotspot/items/:id/original` 等子路由；不改动现有工作台路由
- [ ] T047 [P] [US1] 在 `ui/src/pages/Hotspot/Public/seo.ts` 实现页面标题、描述、canonical、Open Graph、Twitter Card 和 JSON-LD 元数据；在 `Cute-agent-app/src/main/resources/hotspot/prerender-routes.json` 固化预渲染路由清单
- [ ] T048 [P] [US1] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/prerender/HotspotPrerenderService.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotPrerenderJob.java` 实现 Playwright Java 预渲染首页、列表、详情、事件、报告和主题页，失败时保留 SPA 回退
- [ ] T049 [P] [US1] 在 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotSiteContractTest.java` 编写站点 API 契约测试：字段、排序、分页、404/410、缓存头和搜索过载
- [ ] T050 [P] [US1] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicReadingFlowTest.java` 使用 Testcontainers MySQL 和夹具验证匿名读者完整阅读流程
- [ ] T051 [P] [US1] 在 `ui/src/pages/Hotspot/Public/` 增加页面测试：`Home.test.tsx`、`All.test.tsx`、`ItemDetail.test.tsx`、`StoryDetail.test.tsx`、`ReportDetail.test.tsx`
- [ ] T052 [P] [US1] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicReadNoModelCallTest.java` 验证公开页面和站点 API 请求期间模型网关调用次数为 0

**Checkpoint**: US1 可独立用夹具验收；无需等待 US2 的真实采集即可验证公开阅读。

### Parallel Example: User Story 1

```text
Task: "T032 HotspotSearchService + T033 HotspotSearchRepository"
Task: "T039 PublicLayout + T040 Home/All/SearchBusy"
Task: "T042 Hot/Stories/StoryDetail + T043 Report pages"
```

## Phase 4: User Story 2 - 运营者配置信源并自动完成内容生产 (Priority: P1)

**Goal**: 配置六类信源后，系统自动完成采集、判重、正文抽取、预筛、双评分、写作、翻译、事件归组、热度和日报/周报/月报。

**Independent Test**: 配置 RSS、网页列表、JSON 和外部推送测试信源，触发采集和处理，检查资料、评分、精选、归组、报告和后台运行记录。

### Implementation for User Story 2

- [ ] T053 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/source/SourceConfigValidator.java` 和 `SourceIdentity.java` 实现六类信源配置键校验、重复身份识别和可替换类型限制；引用 `data-model.md` 的 `hotspot_source.kind/config/tier/participation_mode/interval_minutes`
- [ ] T054 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/source/OutboundUrlGuard.java` 实现 SSRF 防护、代理和私网信源白名单，覆盖信源抓取、详情页和图片访问
- [ ] T055 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/source/RssSourceAdapter.java`、`WebListSourceAdapter.java`、`JsonListSourceAdapter.java` 实现 RSS/Atom、网页列表和 JSON 列表适配器
- [ ] T056 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/source/XSearchSourceAdapter.java` 实现 X 搜索/账号采集，调用 SocialData 时走回执和预算
- [ ] T057 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/source/ExternalIngestSourceAdapter.java` 和 `MpAccountSourceAdapter.java` 实现外部推送和微信公众号适配器
- [ ] T058 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/collect/HotspotSourceCollectService.java` 实现调度、游标推进、失败不推进、健康状态、连续失败计数、抓取记录和按产出调整频率；引用 `data-model.md` 的 `hotspot_fetch_run.source_id/status/found_count/new_count/error/detail` 和 `hotspot_source.cursor/health/fail_count/next_fetch_at`
- [ ] T059 [P] [US2] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/ingest/HotspotIngestController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/ingest/HotspotIngestService.java` 实现 `/api/hotspot/ingest/items`：Bearer 令牌、常量时间比较、占位值拒绝、限流、50 条上限、自动创建 isolated external 信源和事件记录；引用 `data-model.md` 的 `hotspot_ingest_event.client/kind/status/summary/error`
- [ ] T060 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/content/ArticleIdentity.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/content/HotspotArticleUpsertService.java` 实现 URL 规范化、外部 ID、来源标题兜底、身份判重、修订和发现记录；引用 `data-model.md` 的 `hotspot_article.identity_key/revision/backfill`、`hotspot_article_revision.revision`、`hotspot_article_discovery.via`
- [ ] T061 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/content/BodyExtractor.java`、`HtmlSanitizer.java`、`MarkdownConverter.java` 实现正文抽取、清洗和 Markdown 转换；引用 `data-model.md` 的 `hotspot_article.body_status/body_text/body_html/excerpt`
- [ ] T062 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/content/MediaExtractor.java` 实现封面、图片、视频元数据提取和来源归属；引用 `data-model.md` 的 `hotspot_article.media/cover`
- [ ] T063 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/content/HotspotTranslationService.java` 实现翻译、修订绑定、最多 3 次尝试和引用帖共享译文；引用 `data-model.md` 的 `hotspot_translation.article_id/lang/revision/complete/origin`、`hotspot_translation_attempt.outcome/attempts`、`hotspot_quote_translation.text_hash/origin`
- [ ] T064 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/selection/PrefilterPolicy.java` 实现预筛：仅明确排除非行业资料，缺正文原帖不误判；引用 `data-model.md` 的 `hotspot_analysis.relevance`
- [ ] T065 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/selection/ScoringPolicy.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/editorial/HotspotScoringService.java` 实现两次独立评分、信源门槛/类别门槛和精选席位；引用 `data-model.md` 的 `hotspot_analysis.score/selected/relevance`、`hotspot_source.tier/selection_class`、`hotspot_publication.score/selected/seat`
- [ ] T066 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/editorial/HotspotAnalysisService.java` 和 `HotspotWritingService.java` 实现分类、标签、实体、结构化事实、中文标题、答案先行摘要、推荐理由和输入修订绑定；引用 `data-model.md` 的 `hotspot_analysis.input_revision/origin/model/prompt_version/receipt_ids/category/tags/subjects/title_zh/summary_zh/reason_zh/output`
- [ ] T067 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/selection/WordingGuard.java` 实现措辞规则、反幻觉和公司/产品/事实校验
- [ ] T068 [P] [US2] 在 `Cute-agent-app/src/main/java/org/wwz/ai/config/hotspot/HotspotIndustryPackLoader.java` 加载 `taxonomy.json`、`selection.json`、`wording.json` 和 `prompts/`，支持无需改代码调整配置
- [ ] T069 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/events/TextSignature.java` 和 `Int8VectorCodec.java` 实现中英文文字签名、硬冲突特征、256 维 int8 编码/解码和 `invQNorm` 处理；引用 `data-model.md` 的 `hotspot_embedding.vec_i8/text_hash/kind`
- [ ] T070 [P] [US2] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java` 实现 60 天活跃窗口 + 5 天缓冲的内存索引和冷启动解码；引用 `data-model.md` 的 `hotspot_embedding.kind/ref_id/model/vec_i8`
- [ ] T071 [P] [US2] 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/hotspot/events/GroupingPolicy.java` 实现相似度阈值、灰区四分类、硬冲突保护 Union-Find 和人工覆盖优先；引用 `data-model.md` 的 `hotspot_grouping_decision.verdict/candidates/receipt_id`、`hotspot_grouping_override.mode`
- [ ] T072 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java` 实现事实/事件归组、成员关系、人工成员优先、至少两篇有效报道、事件合并和旧 ID 别名；引用 `data-model.md` 的 `hotspot_fact.*`、`hotspot_fact_article.role/manual`、`hotspot_story.merged_into/origin`、`hotspot_story_alias.public_id/story_id`、`hotspot_story_link.relation`
- [ ] T073 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotDigestService.java` 实现事件综述、时间线、输入 hash 变化重写和关联事件；引用 `data-model.md` 的 `hotspot_story.digest/digest_updated_at/digest_version`、`hotspot_story_digest.*`
- [ ] T074 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotHeatService.java` 和 `HotspotHotRankingService.java` 实现 48 小时窗口、24 小时半衰期、独立参与来源去重、讨论信号和预计算热点榜；引用 `data-model.md` 的 `hotspot_story_signal.kind/participant_key/observed_at`、`hotspot_story_heat_hourly.*`、`hotspot_hot_ranking.*`
- [ ] T075 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/reports/HotspotDailyReportService.java` 实现日报规则编排：同一事件只占一条、只有新进展才跟进、不调用模型；引用 `data-model.md` 的 `hotspot_report.kind/key/window_start/window_end/content/issue_number/revision`
- [ ] T076 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/reports/HotspotPeriodReportService.java` 实现周报/月报从日报汇编、总述和栏目导读生成、历史修订；引用 `data-model.md` 的 `hotspot_report_revision.report_id/revision/content/reason`
- [ ] T077 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/reports/HotspotReportScheduler.java` 实现北京时间自然日、ISO 周、自然月、错过出刊时间补齐和空期跳过
- [ ] T078 [P] [US2] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/source/HotspotSeedImporter.java` 和 `Cute-agent-app/src/main/resources/hotspot/sources.json` 落地示范信源导入与不覆盖已有信源
- [ ] T079 [P] [US2] 在 `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/hotspot/source/SourceAdaptersTest.java` 和 `Cute-agent-domain/src/test/java/org/wwz/ai/domain/hotspot/source/SourceConfigValidatorTest.java` 覆盖六类信源、配置键拒绝、SSRF 和重复身份
- [ ] T080 [P] [US2] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ContentPipelineTest.java` 覆盖身份判重、正文抽取、翻译、预筛、双评分、写作和反幻觉
- [ ] T081 [P] [US2] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/GroupingPolicyTest.java` 覆盖文字签名、向量编码、Union-Find、硬冲突、灰区四分类和人工覆盖
- [ ] T082 [P] [US2] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/ContentProductionFlowTest.java` 使用 Testcontainers MySQL 验证采集→处理→归组→报告完整链路
- [ ] T083 [P] [US2] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/SourceBudgetIntegrationTest.java` 验证付费来源、模型失败和预算耗尽时任务重试/跳过且不重复扣费

**Checkpoint**: US2 可独立完成内容生产；公开读取可直接消费其生成的 `hotspot_publication`。

### Parallel Example: User Story 2

```text
Task: "T055 RSS/WebList/JsonList adapters + T056 X adapter + T057 External/MP adapters"
Task: "T069 TextSignature/Int8VectorCodec + T070 ActiveEditorialIndex + T071 GroupingPolicy"
Task: "T075 Daily report + T076 Weekly/Monthly report + T077 ReportScheduler"
```

## Phase 5: User Story 3 - 外部读者和 Agent 通过公开出口获取同一份内容 (Priority: P1)

**Goal**: 公开 API v1、RSS、MCP、Agent Markdown、llms.txt、sitemap、robots、OpenAPI、图片代理和分享图共享同一公开读取层。

**Independent Test**: 对同一批已发布/已撤回内容分别调用公开 API、RSS、MCP、Agent Markdown 和发现文件，比较字段、排序、分页、撤回可见性、ETag/304 和 `no-store` 语义。

### Implementation for User Story 3

- [ ] T084 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/publicapi/HotspotV1Controller.java` 实现 `/api/hotspot/v1/**`：items、hot-topics、stories、dailies、weeklies、monthlies、selected snapshot/changes
- [ ] T085 [P] [US3] 在 `Cute-agent-api/src/main/java/org/wwz/ai/api/hotspot/v1/` 创建公开 API DTO，字段与 `contracts/public-api-v1.md` 对齐
- [ ] T086 [P] [US3] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotV1QueryService.java` 实现严格查询参数、cursor、排序、分页、308/404/409/503 和 ETag 输入计算
- [ ] T087 [P] [US3] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/publication/HotspotSelectedSyncService.java` 实现 `hotspot_selected_ledger` 快照/增量同步；引用 `data-model.md` 的 `hotspot_selected_ledger.seq/article_id/op/payload`、`hotspot_selected_state.article_id/in_set/payload_hash/last_seq`
- [ ] T088 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/feed/HotspotFeedController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/feed/HotspotFeedService.java` 实现精选、全文、全部动态、日报、周报、月报、分类及全文 RSS
- [ ] T089 [P] [US3] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/agent/HotspotAgentAnswerService.java` 实现统一 Markdown 回答生成器：标题、概况、不可信外部资料分隔区、回答提示、HTTP/MCP 下一步提示
- [ ] T090 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/agent/HotspotAgentController.java` 实现 `/api/hotspot/v1/agent`、latest、search、hot、stories、daily、weekly、monthly 和 304/404 语义
- [ ] T091 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/mcp/HotspotMcpController.java` 和 `HotspotMcpProtocolService.java` 实现无状态 Streamable HTTP JSON-RPC：initialize、tools/list、tools/call、server/discover、批量拒绝、subscriptions/listen 404、Host/Origin/256KiB 限制
- [ ] T092 [P] [US3] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/mcp/HotspotMcpToolService.java` 实现 7 个工具：`hotspot_get_latest`、`hotspot_search`、`hotspot_get_hot_topics`、`hotspot_get_story`、`hotspot_get_daily`、`hotspot_get_weekly`、`hotspot_get_monthly`，严格输入 schema 和 `isError` 结果
- [ ] T093 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/site/HotspotDiscoveryController.java` 实现 `/api/hotspot/sitemap.xml`、`llms.txt`、`robots.txt`、`openapi-v1.json` 和 manifest
- [ ] T094 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/media/HotspotImageProxyController.java` 和 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/media/ImageProxyService.java` 实现签名图片代理、模式、撤回、Range、磁盘缓存和 JPEG/PNG/WebP 支持；引用 `data-model.md` 的 `hotspot_media_revocation.url_hash/expires_at`、`hotspot_media_display.url_hash/article_id/url`
- [ ] T095 [P] [US3] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/media/HotspotOgController.java` 和 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/media/OgImageRenderer.java` 实现分享图、海报、ETag 和缓存
- [ ] T096 [P] [US3] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/cache/HotspotResponseCache.java` 和 `HotspotSnapshotStore.java` 实现公开响应缓存、精确剩余 TTL、ETag/304 和 L0 磁盘快照；MCP 始终 `no-store`
- [ ] T097 [P] [US3] 在 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotPublicApiContractTest.java` 覆盖公开 API v1 的字段、排序、分页、错误格式、ETag/304 和 selected 同步
- [ ] T098 [P] [US3] 在 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotPublicOutletsContractTest.java` 覆盖 RSS、Agent Markdown、llms.txt、sitemap、robots 和 OpenAPI 的共享可见性
- [ ] T099 [P] [US3] 在 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotMcpProtocolTest.java` 覆盖 MCP initialize/tools/list/tools/call/server/discover、Host/Origin、批量拒绝、body limit、subscriptions/listen 和 `no-store`
- [ ] T100 [P] [US3] 在 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotMediaContractTest.java` 覆盖图片代理签名、撤回、Range、格式降级、OG 和缓存失效
- [ ] T101 [P] [US3] 在 `ui/src/pages/Hotspot/Public/AgentConnect/index.tsx` 实现 Agent 接入页，展示 MCP、RSS、公开 API 和 Agent Markdown 地址与复制示例
- [ ] T102 [P] [US3] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicOutletsConsistencyTest.java` 验证网页、API、RSS、MCP、Agent Markdown 在撤回/仅摘要/人工覆盖后的结果一致
- [ ] T103 [P] [US3] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicCacheInvalidationTest.java` 验证 `hotspot_cache_version` 变更后 API 缓存秒级失效且不延长绝对过期时间

**Checkpoint**: US3 可在 US1 公开读取层之上独立验证全部机器出口，且不产生模型调用。

### Parallel Example: User Story 3

```text
Task: "T084 Public V1 controller + T086 V1 query service + T087 selected sync"
Task: "T088 RSS feeds + T089 Agent answer service + T091 MCP protocol"
Task: "T094 Image proxy + T095 OG renderer + T096 response cache"
```

## Phase 6: User Story 4 - 运营者在后台诊断、纠错、评测和控制成本 (Priority: P2)

**Goal**: 管理员在后台查看信源、运行、内容全链路和成本，人工纠正/撤回/归组，管理模型、预算、通知目标和评测。

**Independent Test**: 管理员登录后修改评分、归组、可见性和预算，触发一次评测，检查前台效果、审计、版本冲突和费用限制。

### Implementation for User Story 4

- [ ] T104 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminSourceController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminSourceService.java` 实现信源列表、详情、试抓、创建、编辑、启停、立即抓取和删除未使用信源；写操作带 `reason`、`version` 和审计
- [ ] T105 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminRunsController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminRunsService.java` 实现运行总览、任务列表、失败任务重试、批量重排队和 worker 心跳；引用 `data-model.md` 的 `hotspot_job_run.job/status/detail/error`、`hotspot_job.status/attempts/last_error`
- [ ] T106 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminContentController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminContentService.java` 实现内容搜索、全链路、人工字段更正、可见性、SEO 和重跑；引用 `data-model.md` 的 `hotspot_editorial_override.fields/visibility/version`、`hotspot_publication.visibility/indexable`、`hotspot_analysis.*`
- [ ] T107 [P] [US4] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotGroupingCorrectionService.java` 和 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminGroupingController.java` 实现 detach、move、regroup、事件合并和综述重写；引用 `data-model.md` 的 `hotspot_grouping_override.mode/reason/actor`、`hotspot_fact_article.manual/role`、`hotspot_story_alias.public_id`
- [ ] T108 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminSettingsController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminSettingsService.java` 实现设置、预算、通知目标启停和联系二维码；引用 `data-model.md` 的 `hotspot_budget.per_minute/per_hour/per_day`、`hotspot_notify_target.purpose/kind/enabled/enabled_at`
- [ ] T109 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminModelController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminModelService.java` 实现模型/用量总览和切换，复用 Cute-agent 模型配置，只影响新任务
- [ ] T110 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminEvaluationController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotEvaluationService.java` 实现 SelectBench 导入、运行列表、结果查询和评测触发；引用 `data-model.md` 的 `hotspot_selectbench_run.*`、`hotspot_selectbench_result.gold/decision/score`
- [ ] T111 [P] [US4] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminFeedbackController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminFeedbackService.java` 实现反馈列表、状态/类型/备注更新、封禁、截图读取和无痕删除
- [ ] T112 [P] [US4] 在 `ui/src/services/hotspot/adminApi.ts` 实现后台 API 客户端，复用现有登录态、`Response<T>` 解包和 401/403/409 处理
- [ ] T113 [P] [US4] 在 `ui/src/pages/Hotspot/Admin/Sources/index.tsx` 实现信源管理页面：列表、筛选、新建/编辑、启停、试抓、立即抓取和抓取记录
- [ ] T114 [P] [US4] 在 `ui/src/pages/Hotspot/Admin/Runs/index.tsx` 实现运行记录/队列页面：心跳、任务时间线、队列积压、失败重试、归组等待和滞后信源
- [ ] T115 [P] [US4] 在 `ui/src/pages/Hotspot/Admin/Content/index.tsx` 实现内容诊断页面：搜索、全链路抽屉、人工字段更正、可见性、SEO、重跑、归组纠正和事件合并
- [ ] T116 [P] [US4] 在 `ui/src/pages/Hotspot/Admin/Settings/index.tsx` 实现预算、模型、用量、通知目标和联系二维码设置页面
- [ ] T117 [US4] 在 `ui/src/router/RequireAdmin.tsx`、`ui/src/router/index.tsx` 和 `ui/src/pages/Hotspot/Admin/AdminLayout.tsx` 注册 `/workspace/hotspot/**` 路由并校验 `ADMIN` 角色
- [ ] T118 [P] [US4] 在 `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/hotspot/HotspotAdminContractTest.java` 覆盖 4 大块后台接口的请求/响应、版本冲突、分页和错误包装
- [ ] T119 [P] [US4] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAdminSecurityTest.java` 覆盖匿名 401、非管理员 403、管理员写操作审计、版本冲突和禁止越权
- [ ] T120 [P] [US4] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotAdminCorrectionFlowTest.java` 覆盖人工改分/改归组/撤回/重跑后公开投影、搜索、RSS、MCP 和报告引用同步
- [ ] T121 [P] [US4] 在 `ui/src/pages/Hotspot/Admin/` 增加 Sources、Runs、Content、Settings 页面测试，验证只读/编辑状态、冲突提示和权限分支

**Checkpoint**: US4 的 4 个后台页面和全部后台接口可独立操作；人工决定不被自动任务覆盖。

### Parallel Example: User Story 4

```text
Task: "T104 Sources admin + T105 Runs admin + T108 Settings admin"
Task: "T106 Content admin + T107 Grouping corrections + T110 Evaluation API"
Task: "T113 Sources page + T114 Runs page + T116 Settings page"
```

## Phase 7: User Story 5 - 故障、重试和重启后系统保持一致 (Priority: P2)

**Goal**: 进程崩溃、重启、数据库短暂不可用、模型异常和重复投递后，任务不丢、不重复付费、不永久卡住。

**Independent Test**: 处理任务时终止 worker、模拟 MySQL 不可用和模型超时，恢复后检查任务、回执、内容、页面和备份。

### Implementation for User Story 5

- [ ] T122 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/JobQueueRecoveryTest.java` 使用 Testcontainers MySQL 覆盖 SKIP LOCKED、重复领取、指数退避、租约过期回收和 `dead` 状态；引用 `data-model.md` 的 `hotspot_job.status/attempts/max_attempts/lease_expires_at/dedupe_key`
- [ ] T123 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotWorkerLifecycle.java` 和 `HotspotHeartbeatService.java` 实现优雅停机、任务排空、心跳写入和 watchdog；引用 `data-model.md` 的 `hotspot_setting.key/value`
- [ ] T124 [P] [US5] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/provider/ProviderFailureClassifier.java` 和 `ProviderCircuitBreaker.java` 实现 `off/budget/busy/outage/unknown/refused/unusable/other` 分类和服务商暂停/恢复
- [ ] T125 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/provider/HotspotReceiptRecoveryJob.java` 实现结果不明回执：不自动重发、30 分钟后只自动放行一次、再次不明等待人工核对；引用 `data-model.md` 的 `hotspot_receipt.status/attempts`、`hotspot_receipt_attempt.auto_released`
- [ ] T126 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/BudgetConcurrencyTest.java` 覆盖并发预算占位、分钟/小时/天窗口、0 值停用和失败回执计数；引用 `data-model.md` 的 `hotspot_budget.per_minute/per_hour/per_day`
- [ ] T127 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicReadDegradationTest.java` 覆盖 MySQL 短暂不可用时返回 L0 快照/503、恢复后自动恢复且不触发模型调用
- [ ] T128 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/IdempotencyTest.java` 覆盖重复 ingest、重复任务投递和重复归组不产生重复资料、事件或费用
- [ ] T129 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotAlertService.java` 实现信源大面积失败、长时间无内容、心跳异常、队列积压和预算耗尽告警
- [ ] T130 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/notify/HotspotDeliveryService.java` 实现通知投递、`(target_key, dedupe_key)` 幂等和短租约；引用 `data-model.md` 的 `hotspot_delivery.status/attempts/payload`、`hotspot_delivery_lease.lease_key/holder/expires_at`
- [ ] T131 [P] [US5] 在 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/notify/FeishuNotifier.java`、`DingTalkNotifier.java`、`LogNotifier.java` 实现默认关闭的飞书/钉钉/日志通知适配器
- [ ] T132 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotBackupService.java` 和 `HotspotBackupJob.java` 实现每日备份、数据库逻辑备份、上传文件和预渲染清单、本地保留 14 天
- [ ] T133 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotCleanupService.java` 实现 `data-model.md` 第 6 节的全部保留策略：`hotspot_job_run`、`hotspot_fetch_run`、`hotspot_ingest_event`、`hotspot_story_heat_hourly`、`hotspot_grouping_decision`、`hotspot_embedding`、`hotspot_delivery`、`hotspot_delivery_lease`、`hotspot_feedback_ban`、`hotspot_feedback_submission_state`、`hotspot_media_revocation`、`hotspot_receipt.response`
- [ ] T134 [P] [US5] 在 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/operations/HotspotDiscoveryPushService.java` 实现 IndexNow/百度推送开关和去重状态；引用 `data-model.md` 的 `hotspot_discovery_push_state.key/value`
- [ ] T135 [P] [US5] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminOperationsController.java` 实现备份、清理、运维状态和搜索引擎推送开关接口
- [ ] T136 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/OperationsRecoveryTest.java` 覆盖备份恢复、清理保留期、通知幂等和搜索引擎推送状态
- [ ] T137 [P] [US5] 创建 `scripts/hotspot/fake-openai/` 本地假模型服务，支持确定性 chat/embedding、429/500/timeout/accept_then_timeout 故障模式，并记录请求日志
- [ ] T138 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/FaultRecoveryFlowTest.java` 覆盖 worker 被杀、MySQL 短暂不可用、模型 429/500/超时、结果不明回执和重复投递恢复
- [ ] T139 [P] [US5] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/GracefulShutdownTest.java` 验证 worker 停机时排空已领取任务、未完成任务回到可领取状态且不重复副作用

**Checkpoint**: US5 的故障注入和恢复测试通过；系统可在重启后继续运行且不重复付费。

### Parallel Example: User Story 5

```text
Task: "T122 Job recovery test + T126 Budget concurrency test + T128 Idempotency test"
Task: "T124 Failure classifier + T125 Receipt recovery job + T129 Alert service"
Task: "T132 Backup service + T133 Cleanup service + T137 Fake OpenAI harness"
```

## Phase 8: User Story 6 - 读者个性化阅读与反馈 (Priority: P3)

**Goal**: 读者在本地保存收藏、已读、主题、字体、最近搜索和反馈草稿，提交反馈并支持后台处理。

**Independent Test**: 桌面端和移动端收藏条目、切换主题/字体、刷新页面并提交反馈，检查本地状态、后台反馈记录和移动端布局。

### Implementation for User Story 6

- [ ] T140 [P] [US6] 在 `ui/src/pages/Hotspot/Public/readingStore.ts` 实现 Zustand/localStorage 状态：`hotspot:favorites`、`hotspot:read`、`hotspot:theme`、`hotspot:font`、`hotspot:recent-searches`、`hotspot:feedback-draft`
- [ ] T141 [P] [US6] 在 `ui/src/pages/Hotspot/Public/ReadingControls.tsx` 和 `ui/src/styles/hotspot.css` 实现深浅色/字体切换，只影响热点公共页和后台页，沿用 `docs/product/DESIGN.md` 令牌
- [ ] T142 [P] [US6] 在 `ui/src/pages/Hotspot/Public/Starred/index.tsx` 实现收藏页、已读/未读筛选、availability 刷新和 JSON 导入/导出
- [ ] T143 [P] [US6] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/feedback/HotspotFeedbackController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/feedback/HotspotFeedbackService.java` 实现反馈提交、截图上传、HMAC `source_hash`、限流、封禁和高频提交保护；引用 `data-model.md` 的 `hotspot_feedback.kind/status/source_hash`、`hotspot_feedback_ban.*`、`hotspot_feedback_submission_state.*`
- [ ] T144 [P] [US6] 在 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/hotspot/admin/HotspotAdminFeedbackController.java` 和 `Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/admin/HotspotAdminFeedbackService.java` 实现后台反馈列表、更新、封禁、解封、截图读取和无痕删除
- [ ] T145 [P] [US6] 在 `ui/src/pages/Hotspot/Public/Feedback/index.tsx` 实现反馈表单、草稿恢复、截图上传、错误提示和提交成功状态
- [ ] T146 [P] [US6] 在 `ui/src/pages/Hotspot/Public/PublicLayout.tsx` 完善移动端抽屉/底部导航、焦点管理、键盘操作和减少动效支持
- [ ] T147 [P] [US6] 在 `ui/src/pages/Hotspot/Public/readingStore.test.ts` 覆盖收藏、已读、主题、字体、最近搜索、草稿和导入导出校验
- [ ] T148 [P] [US6] 在 `ui/src/pages/Hotspot/Public/Feedback/Feedback.test.tsx` 覆盖表单校验、草稿、提交和限流错误
- [ ] T149 [P] [US6] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/FeedbackFlowTest.java` 覆盖匿名提交、限流、封禁、后台处理和审计
- [ ] T150 [P] [US6] 在 `ui/src/pages/Hotspot/Public/accessibility.test.tsx` 覆盖键盘导航、焦点、aria 属性、深浅色对比和移动端断点
- [ ] T151 [P] [US6] 在 `ui/src/pages/Hotspot/Public/Home/index.tsx` 和 `ui/src/pages/Hotspot/Public/All/index.tsx` 接入已读筛选、最近搜索和收藏状态

**Checkpoint**: US6 的读者本地状态和反馈闭环可独立验证；不要求登录。

### Parallel Example: User Story 6

```text
Task: "T140 readingStore + T141 ReadingControls + T142 Starred"
Task: "T143 Feedback API + T145 Feedback page + T149 Feedback integration test"
Task: "T146 mobile navigation + T150 accessibility tests"
```

## Phase 9: Polish & Cross-Cutting Concerns

**Purpose**: 效果对拍、性能、安全、文档、部署和最终验收。

- [ ] T152 [P] 在 `Cute-agent-app/src/test/resources/hotspot/golden/` 固化黄金样本：精选 100～200 条、关系 100～200 对、热度 Top 20、日报 3～5 期和公开出口样本
- [ ] T153 在 `scripts/hotspot/compare.ps1` 实现 AIHOT Docker 并行对拍脚本，比较精选一致率、关系 macro-F1、热度 Top 20、日报规则和公开出口（依赖 T152 的黄金样本）
- [ ] T154 根据黄金样本校准 `Cute-agent-app/src/main/resources/hotspot/selection.json`、`wording.json` 和归组阈值配置，记录模型/提示词/阈值版本与差异说明（依赖 T153 的对拍结果）
- [ ] T155 [P] 创建 `scripts/hotspot/load-public.js` 压测脚本，覆盖缓存命中、未命中、搜索、50 QPS、错误率和搜索 503
- [ ] T156 [P] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/SecurityHardeningTest.java` 覆盖 SSRF、XSS 清洗、图片签名、ingest 令牌、MCP Host/Origin、后台鉴权和上传限制
- [ ] T157 [P] 在 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/PublicContractsTest.java` 汇总公开 API、站点 API、RSS、Agent Markdown、MCP、ETag/304 和撤回一致性回归
- [ ] T158 [P] 运行 `ui` 的 `pnpm test`、`pnpm lint`、`pnpm build`、`pnpm check:tokens`，并完成桌面/移动端截图验收记录
- [ ] T159 [P] 同步更新 `docs/reference/api-catalog.md`、`docs/reference/data-dictionary.md`、`docs/reference/database-schema.md`、`docs/reference/configuration-catalog.md` 和 `docs/architecture/` 中受影响文档
- [ ] T160 [P] 创建 `deploy/hotspot/docker-compose.yml`、`deploy/hotspot/nginx.conf`、环境变量示例和 Linux 部署说明，包含 API/worker/MySQL、缓存目录、备份目录和 `X-Accel-Redirect`
- [ ] T161 [P] 按 `quickstart.md` 在 Windows 本机验证启动、迁移、API/worker、前端和 AIHOT Docker 对拍，并记录实际命令与结果
- [ ] T162 在 Linux/Docker 环境按 `deploy/hotspot/docker-compose.yml`、`deploy/hotspot/nginx.conf` 和 `specs/033-aihot-java-port/quickstart.md` 验证启动、备份恢复、Nginx 同域代理和预渲染回退（依赖 T160）
- [ ] T163 核对 `spec.md` FR-001～FR-060、SC-001～SC-012 和 `quickstart.md` 上线检查清单，在 `docs/product/feature-matrix.md` 与 `docs/reference/test-suite-map.md` 标注证据（依赖 T159）
- [ ] T164 [P] 审查 `Cute-agent-app/src/main/resources/application-hotspot-worker.yml`、`Cute-agent-app/src/main/resources/application-dev.yml`、`pom.xml` 和 `Cute-agent-app/pom.xml` 是否存在新旧并存链路、AIHOT Node sidecar、Redis/PostgreSQL 依赖或重复模型配置；发现旧链路代码时记录并向用户报告
- [ ] T165 运行 `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`，确保 `failures: 0`、`broken links: 0`、`broken code anchors: 0`（依赖 T163）

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: 无依赖，可立即开始。
- **Foundational (Phase 2)**: 依赖 Setup；阻塞所有用户故事。
- **US1 (Phase 3)**: 依赖 Foundational；可用夹具独立验证，不依赖 US2 的真实采集。
- **US2 (Phase 4)**: 依赖 Foundational；可与 US1 并行，产出的公开投影供 US1/US3 联调。
- **US3 (Phase 5)**: 依赖 Foundational；与 US1 共用公开读取层，联调时可使用 US2 生成的内容或夹具。
- **US4 (Phase 6)**: 依赖 Foundational；后台运行态联调依赖 US2/US5 的队列和回执。
- **US5 (Phase 7)**: 依赖 Foundational；故障演练依赖 US2 的任务/回执和 US4 的后台重试接口。
- **US6 (Phase 8)**: 依赖 US1 的公开页面和 US3 的 availability 接口。
- **Polish (Phase 9)**: 依赖所有目标用户故事完成。

### User Story Dependencies

- **US1 (P1)**: 可在 Foundational 后独立开始；MVP 公开阅读。
- **US2 (P1)**: 可在 Foundational 后独立开始；内容生产与 US1 通过公开投影解耦。
- **US3 (P1)**: 可在 Foundational 后独立开始；复用 US1 的公开读取层和 US2 的内容结果。
- **US4 (P2)**: 可在 Foundational 后开始；后台页面和接口可先用夹具测试，运行态集成依赖 US2/US5。
- **US5 (P2)**: 可在 Foundational 后开始；端到端故障演练依赖 US2/US4。
- **US6 (P3)**: 依赖 US1 页面与 US3 availability 接口。

### Within Each User Story

- 测试任务先于对应实现任务或同批完成，确保先复现再修复。
- 数据模型和领域规则先于服务，服务先于 HTTP/前端入口。
- 契约测试覆盖公开字段、排序、分页、错误和缓存语义。
- 每个故事完成后再进入下一个优先级，或按并行示例分配不同开发者。

### Parallel Opportunities

- Phase 1 的 `[P]` 任务可并行；Phase 2 的迁移文件、枚举、PO/Mapper、领域模型可并行。
- Foundational 完成后，US1、US2、US3 可由不同开发者并行；US4 可在 US2 的队列/回执接口稳定后并行。
- 每个故事内的测试、DTO、页面和独立适配器任务可按 `[P]` 并行。
- 不同故事之间禁止同时修改同一个共享文件（例如 `Cute-agent-app/src/main/resources/db/schema.sql`、`ui/src/router/index.tsx`）。

## Parallel Example: User Story 2

```text
Task: "T053 SourceConfigValidator + T054 OutboundUrlGuard"
Task: "T055 RSS/WebList/JsonList + T056 X + T057 External/MP"
Task: "T061 BodyExtractor + T063 Translation + T065 Scoring"
Task: "T069 TextSignature/Int8VectorCodec + T070 ActiveEditorialIndex"
```

## Parallel Example: User Story 3

```text
Task: "T084 Public V1 controller + T088 RSS feeds"
Task: "T089 Agent answer service + T091 MCP protocol + T092 MCP tools"
Task: "T093 Discovery files + T094 Image proxy + T095 OG renderer"
```

## Parallel Example: User Story 4

```text
Task: "T104 Sources admin + T105 Runs admin"
Task: "T106 Content admin + T107 Grouping corrections"
Task: "T113 Sources page + T114 Runs page + T115 Content page + T116 Settings page"
```

## Implementation Strategy

### MVP First (User Story 1)

1. 完成 Phase 1 Setup 与 Phase 2 Foundational。
2. 完成 Phase 3 US1，用夹具验证公开阅读和站点 API。
3. 运行 `HotspotSiteContractTest`、`PublicReadingFlowTest`、`PublicReadNoModelCallTest`。
4. 停止并验收公开阅读 MVP，再进入内容生产和机器出口。

### Incremental Delivery

1. Foundational + US1 → 公开阅读可用（夹具驱动）。
2. 增加 US2 → 自动采集、评分、归组、报告生成可用。
3. 增加 US3 → API、RSS、MCP、Agent Markdown、发现文件和媒体出口可用。
4. 增加 US4 → 后台诊断、人工纠正、预算、模型和评测可用。
5. 增加 US5 → 故障恢复、告警、备份、清理和搜索推送可用。
6. 增加 US6 → 读者个性化、反馈和移动端体验可用。
7. 完成 Polish → 对拍、压测、安全、文档和上线验收。

### Parallel Team Strategy

1. 团队共同完成 Setup + Foundational。
2. Foundational 完成后：
   - 开发者 A：US1 公开页面与站点 API。
   - 开发者 B：US2 信源、内容处理、归组和报告。
   - 开发者 C：US3 公开 API、RSS、MCP、Agent 和媒体。
3. US2 稳定后，开发者 D 开始 US4 后台；US4/US2 稳定后开始 US5 故障恢复。
4. US1/US3 稳定后完成 US6，最后统一 Polish。

## Notes

- `[P]` 任务必须确认不同文件且无未完成依赖后再并行。
- 测试必须使用真实 MySQL 8.4（Testcontainers），不得用 H2 替代队列、FULLTEXT ngram 或事务测试。
- 公开读取路径不得调用模型、归组、热度计算或报告生成；用 `PublicReadNoModelCallTest` 守住。
- 不引入 Redis、PostgreSQL、Lucene、Elasticsearch 客户端或 Node sidecar。
- 不保留 AIHOT 旧链路或兼容层；新增独立 `hotspot` 域。
- 每个阶段同步更新受影响的 `docs/`，收尾执行 `scripts/check-docs.ps1`。
