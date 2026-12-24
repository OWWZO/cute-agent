# Data Model: AIHOT 全量迁移到 Cute-agent（Java + MySQL）

**Feature**: `033-aihot-java-port`  
**Date**: 2026-12-22  
**Source baseline**: `D:\aihot\AIHOT-main\database\migrations`（截至 `0303_drop_publications_story_idx.sql`）  
**Related plan**: [plan.md](./plan.md)

## 1. 范围与约定

本数据模型覆盖 AIHOT 开源仓库中实际存在的 **46 张业务表**，以及 Java 版新增的 **3 张基础设施表**，共 **49 张 `hotspot_` 表**。

统一约定：

- 引擎 `InnoDB`，字符集 `utf8mb4`，排序规则默认 `utf8mb4_0900_ai_ci`；需要大小写敏感的业务标识使用 `utf8mb4_bin`。
- 表名统一使用 `hotspot_` 前缀，不与 Cute-agent 现有 `ai_agent_*`、`user_account` 等表混用。
- 时间统一使用 `DATETIME(3)`，存 UTC；Java 使用 `Instant`，展示和报表周期按 `Asia/Shanghai` 计算。
- 主键优先 `BIGINT AUTO_INCREMENT`；对外稳定标识单独保存，例如 `articles.id`、`stories.public_id`、`facts.public_id`。
- 不建物理外键，由应用层事务、唯一索引和删除顺序保证完整性，与 Cute-agent 现有数据库风格一致。
- PostgreSQL `jsonb` → MySQL `JSON`；`text[]` → MySQL `JSON` 数组，常用过滤字段使用 MySQL 8.4 多值索引。
- 布尔 → `TINYINT(1)`；分数/金额 → `DECIMAL`；枚举 → `VARCHAR` + 应用层校验，关键状态另建联合索引。
- PostgreSQL 部分索引 → 生成列 + 联合索引，或按状态拆分的普通联合索引；MySQL 不支持部分索引。
- 迁移脚本放在 `Cute-agent-app/src/main/resources/db/migrations/`，同步维护 `Cute-agent-app/src/main/resources/db/schema.sql` 快照。
- 不迁移历史文章、事件、报告等业务数据；只迁移代码、配置、行业包和示范信源种子。

### 1.1 PostgreSQL → MySQL 字段映射

| AIHOT / PostgreSQL | Java / MySQL | 说明 |
|---|---|---|
| `text` 主键/ID | `VARCHAR(80)` 或 `VARCHAR(128)` | 业务 ID 按原长度上限约束 |
| `uuid` 对外 ID | `CHAR(36)` ASCII | 例如 `hotspot_story.public_id`、`hotspot_story_alias.public_id` |
| `timestamptz` | `DATETIME(3)` | 统一 UTC 写入、UTC 读取 |
| `jsonb` | `JSON` | 通过 MyBatis JSON TypeHandler 映射 `Map`/`List` |
| `text[]` | `JSON` 数组 | 标签/用途等多值过滤使用多值索引 |
| `bytea` 向量 | `VARBINARY(260)` | 256 维 int8：4 字节 `invQNorm` + 256 字节 int8 |
| `bigserial` | `BIGINT AUTO_INCREMENT` | 内部主键 |
| `numeric(5,2)` | `DECIMAL(5,2)` | 评分 |
| `numeric(14,6)` | `DECIMAL(14,6)` | 费用 |
| `boolean` | `TINYINT(1)` | 0/1 |
| `pg-boss` 队列 | `hotspot_job` | `FOR UPDATE SKIP LOCKED` 领取 |
| `LISTEN/NOTIFY` | `hotspot_cache_version` | 1 秒轮询收敛 |
| `node:sqlite` 搜索索引 | `hotspot_search_document` + FULLTEXT ngram | 第一版数据库全文搜索 |

### 1.2 向量编码

`hotspot_embedding.vec_i8` 保存 256 维 int8 向量：

- 第 0～3 字节：`float32` 大端 `invQNorm`；
- 第 4～259 字节：256 个 signed int8 分量；
- 总长度固定 260 字节；
- 不保存 float 数组；内存索引启动时从 `vec_i8` 解码；
- 未配置 embedding 时 `vec_i8` 为 `NULL`，事件归组退回中英文文字签名相似度。

## 2. 表清单

### 2.1 信源与采集（2 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_source` | `sources` | PK `id` | `name`, `kind`, `config` JSON, `tags` JSON, `owner_entity_id`, `tier`, `selection_class`, `participation_mode`, `signal_group_id`, `uses` JSON, `interval_minutes`, `site_fulltext`, `syndicate_fulltext`, `enabled`, `health`, `fail_count`, `last_fetch_at`, `last_ok_at`, `last_error`, `cursor` JSON, `next_fetch_at`, `icon_url`, `icon_checked_at`, `created_at`, `updated_at` | `kind` 六类：`rss` / `web_list` / `json_list` / `x_search` / `mp_account` / `external`；`tier`：`T1` / `T1_5` / `T2` / `EXCLUDE_MP`；`participation_mode`：`editorial` / `hot_signal` / `isolated`；`health`：`ok` / `degraded` / `failing` / `paused` / `unknown` |
| `hotspot_fetch_run` | `fetch_runs` | PK `id`；IDX `(source_id, started_at DESC)` | `source_id`, `started_at`, `finished_at`, `status`, `found_count`, `new_count`, `error`, `detail` JSON | `status`：`running` / `ok` / `failed` / `skipped`；失败不推进 `hotspot_source.cursor`；保留 30 天，至少保留每个信源最新一条 |

### 2.2 资料与内容（6 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_article` | `articles` | PK `id`；UQ `identity_key`；IDX `(source_id, discovered_at DESC)`、`(discovered_at DESC)`、`(source_id, published_at)`、`(processing_state, processing_retry_at)` | `source_id`, `url`, `title`, `author`, `language`, `published_at`, `published_at_claim`, `publication_time`, `discovered_at`, `source_updated_at`, `timeline_at`, `backfill`, `backfill_reason`, `revision`, `content_hash`, `excerpt`, `body_text`, `body_html`, `body_status`, `media` JSON, `x_post` JSON, `x_article` JSON, `raw` JSON, `cover` JSON, `grouped_at`, `processing_state`, `processing_error`, `processing_queued_at`, `processing_attempts`, `processing_retry_at`, `processing_attempt_tag`, `grouping_status`, `grouping_receipt_id`, `grouping_error`, `selection_adds_value`, `selection_value_reason`, `created_at`, `updated_at` | `body_status`：`pending` / `ok` / `unconfirmed` / `none`；`processing_state`：`new` / `analyzed` / `skipped` / `failed` / `blocked`；`grouping_status`：`pending` / `complete` / `failed`；同一 `identity_key` 只保留一条资料，重复发现写入 `hotspot_article_discovery` 并更新修订 |
| `hotspot_article_revision` | `article_revisions` | PK `(article_id, revision)` | `content_hash`, `title`, `body_text`, `created_at` | 分析绑定 `input_revision`；旧修订结果不能覆盖新修订 |
| `hotspot_article_discovery` | `article_discoveries` | PK `(article_id, source_id, via)` | `discovered_at` | 同一资料可由多个入口/信源发现，但只保留一个 `hotspot_article`；保留 90 天 |
| `hotspot_translation` | `translations` | PK `(article_id, lang)` | `revision`, `title`, `body_html`, `body_text`, `complete`, `origin` | `lang` 默认 `zh`；`origin`：`model` / `replay` / `source`；`revision < article.revision` 的翻译不得展示 |
| `hotspot_translation_attempt` | `translation_attempts` | PK `article_id` | `revision`, `attempts`, `outcome`, `reason`, `updated_at` | `outcome`：`translated` / `partial` / `skipped` / `failed`；同一修订最多尝试 3 次，新修订重置 |
| `hotspot_quote_translation` | `quote_translations` | PK `tweet_id` | `text_hash`, `text_zh`, `origin`, `created_at` | `origin`：`model` / `reused`；同一引用帖的多个引用共享译文 |

### 2.3 精选、发布与同步账本（5 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_analysis` | `analyses` | PK `id`；IDX `(article_id, id DESC)`、`(article_id, input_revision, id DESC)` | `article_id`, `input_revision`, `origin`, `model`, `prompt_version`, `receipt_ids` JSON, `relevance`, `category`, `tags` JSON, `subjects` JSON, `title_zh`, `summary_zh`, `reason_zh`, `score`, `selected`, `output` JSON, `created_at` | `origin`：`model` / `replay` / `rule`；`relevance`：`pass` / `block` / `unknown`；分析追加写，不原地覆盖历史 |
| `hotspot_editorial_override` | `editorial_overrides` | PK `article_id` | `fields` JSON, `visibility`, `reason`, `version`, `updated_by`, `updated_at` | `visibility`：`public` / `summary-only` / `withdrawn`；`version` 乐观锁；人工决定优先于自动结果 |
| `hotspot_publication` | `publications` | PK `article_id`；IDX `(timeline_at DESC, article_id)`、`(sort_at DESC, article_id)`、`(visible_after)`、`(story_id)`、`(fact_id)`、多值索引 `tags` | `analysis_id`, `revision`, `visibility`, `eligible`, `selected`, `seat`, `selection_candidate`, `title`, `original_title`, `summary`, `reason`, `category`, `tags` JSON, `score`, `source_id`, `channel`, `first_party`, `url`, `published_at`, `discovered_at`, `timeline_at`, `sort_at`, `backfill`, `selected_ready_at`, `visible_after`, `body_mode`, `suppress_original`, `stripped_images` JSON, `syndicate`, `indexable`, `seo_indexed_at`, `seo_excluded_at`, `story_id`, `fact_id`, `search_text`, `updated_at` | 唯一公开投影，所有公开出口只读此表；`visibility` 三态；`channel`：`news` / `x`；`body_mode`：`full` / `summary`；约束 `suppress_original = 1` 时 `body_mode = 'summary'` 且 `syndicate = 0` |
| `hotspot_selected_ledger` | `selected_ledger` | PK `seq`；IDX `(article_id, seq DESC)`、`(changed_at)` | `article_id`, `op`, `changed_at`, `payload` JSON | `op`：`upsert` / `remove`；`seq` 在短发布事务内按序分配；保存公开精选快照/增量同步所需载荷；保留 90 天 |
| `hotspot_selected_state` | `selected_state` | PK `article_id` | `in_set`, `payload_hash`, `last_seq` | 当前是否在精选集合及最近账本序号，用于增量比较 |

### 2.4 事件归组与热度（12 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_embedding` | `embeddings` | PK `(kind, ref_id, model)`；IDX `(kind, created_at)`、`(text_hash)` | `kind`, `ref_id`, `model`, `text_hash`, `vec_i8` VARBINARY(260), `created_at` | `kind`：`article` / `fact` / `story`；只存 int8 向量；60 天活跃窗口 + 5 天缓冲后清理 |
| `hotspot_grouping_decision` | `grouping_decisions` | PK `id`；IDX `(article_id, id DESC)`、`(fact_id)` | `article_id`, `fact_id`, `story_id`, `verdict`, `candidates` JSON, `receipt_id`, `created_at` | 记录候选集合、规则/模型判定和回执；保留 90 天 |
| `hotspot_grouping_override` | `grouping_overrides` | PK `article_id` | `mode`, `reason`, `actor`, `created_at` | 目前仅 `standalone`；自动归组、重试和新修订不得重新挂接，显式重分组才清除 |
| `hotspot_fact` | `facts` | PK `id`；UQ `public_id`；IDX `(story_id)`、`(created_at DESC)` | `public_id`, `story_id`, `title`, `subject`, `action`, `object`, `conditions`, `occurred_at`, `manual`, `created_at`, `updated_at` | 一个 fact 表示一次具体变化；`manual = 1` 表示人工事实 |
| `hotspot_fact_article` | `fact_articles` | PK `(fact_id, article_id)`；IDX `(article_id)` | `role`, `evidence`, `manual`, `created_at` | `role`：`primary` / `report` / `mention`；只有 `primary` / `report` 计入事件证据 |
| `hotspot_story` | `stories` | PK `id`；UQ `public_id`；IDX `(latest_at DESC)` | `public_id`, `title`, `first_report_at`, `latest_at`, `digest`, `digest_updated_at`, `digest_version`, `summary`, `merged_into`, `version`, `origin`, `created_at`, `updated_at` | 读者看到的事件；`origin`：`model` / `replay` / `manual`；`merged_into` 指向存活事件；`active` / `watching` / `settled` 状态由应用层按最新报道与时间派生，不落库（与 AIHOT 最终迁移一致） |
| `hotspot_story_alias` | `story_aliases` | PK `public_id`；IDX `(story_id)` | `story_id`, `created_at` | 被合并事件的旧公开 ID 永久返回 308 到存活事件 |
| `hotspot_story_link` | `story_links` | PK `(story_id, other_id)` | `relation`, `created_at` | `relation`：`storyline` / `related`；关联证据不足时移除 |
| `hotspot_story_digest` | `story_digests` | PK `(story_id, version)` | `digest`, `receipt_id`, `article_ids` JSON, `inputs_hash`, `created_at` | 保存综述历史；输入 hash 变化时重写综述 |
| `hotspot_story_signal` | `story_signals` | PK `(story_id, article_id)`；IDX `(observed_at DESC)`、`(story_id, observed_at DESC)`、`(article_id)` | `participant_key`, `source_id`, `kind`, `observed_at` | `kind`：`editorial` / `signal`；热度按独立参与来源去重，重复抓取不重复计分 |
| `hotspot_hot_ranking` | `hot_rankings` | PK `id`；IDX `(computed_at DESC)` | `computed_at`, `rule_version`, `entries` JSON, `evidence` JSON, `published` | 预计算热点榜快照；公开接口不现场计算；保留最近 90 天 |
| `hotspot_story_heat_hourly` | `story_heat_hourly` | PK `(story_id, hour)` | `heat`, `participants`, `cohort`, `complete` | 每小时热度快照，用于趋势、徽章和 sparkline；保留 30 天 |

### 2.5 报告（2 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_report` | `reports` | PK `id`；UQ `(kind, key)`；UQ `(kind, issue_number)` | `kind`, `key`, `window_start`, `window_end`, `content` JSON, `generated_at`, `issue_number`, `revision`, `created_at`, `updated_at` | `kind`：`daily` / `weekly` / `monthly`；`key` 为 `YYYY-MM-DD` / `YYYY-Www` / `YYYY-MM`；`content` 保存结构化栏目、头条、引文；报告长期保留 |
| `hotspot_report_revision` | `report_revisions` | PK `(report_id, revision)` | `content` JSON, `generated_at`, `reason` | 重新生成、人工修订保留历史版本 |

### 2.6 付费调用与预算（3 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_receipt` | `receipts` | PK `id`；UQ `logical_key`；IDX `(service, created_at)`、`(subject)`、`(status)` | `logical_key`, `service`, `model`, `purpose`, `subject`, `status`, `request` JSON, `response` JSON, `request_id`, `usage` JSON, `cost`, `currency`, `cost_basis`, `error`, `attempts`, `created_at`, `received_at`, `completed_at`, `updated_at` | `status`：`pending` / `received` / `completed` / `failed` / `unknown`；`cost_basis`：`actual` / `estimated`；`logical_key` 由任务、输入修订、服务商、模型、提示词版本和配置哈希生成；同一逻辑请求复用成功响应 |
| `hotspot_receipt_attempt` | `receipt_attempts` | PK `id`；UQ `(receipt_id, attempt)`；IDX `(service, started_at)`、`(started_at)` | `receipt_id`, `attempt`, `service`, `model`, `origin`, `status`, `request_id`, `usage` JSON, `cost`, `currency`, `cost_basis`, `latency_ms`, `error`, `started_at`, `finished_at`, `auto_released` | 每次真正发出的付费请求记一条；预算按 attempt 计数；`origin`：`live` / `replay` / `imported`；`status`：`pending` / `received` / `failed` / `unknown`；`auto_released` 表示超时后已自动放行一次 |
| `hotspot_budget` | `budgets` | PK `service` | `per_minute`, `per_hour`, `per_day`, `note`, `updated_at` | 0 表示停用该服务；用量按 `hotspot_receipt_attempt.started_at` 在滚动窗口内统计，不在表内保存易失计数 |

### 2.7 通知与投递（3 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_notify_target` | `notify_targets` | PK `key` | `purpose`, `kind`, `enabled`, `enabled_at`, `config_ref`, `note`, `updated_at` | `purpose`：`content` / `alert` / `feedback`；`kind`：`feishu_webhook` / `feishu_chat` / `log` / `dingtalk_webhook`；默认关闭，启用前发布的内容不补推 |
| `hotspot_delivery` | `deliveries` | PK `id`；UQ `(target_key, dedupe_key)`；IDX `(status, created_at)` | `target_key`, `subject_kind`, `subject_id`, `dedupe_key`, `status`, `attempts`, `payload` JSON, `response`, `created_at`, `sent_at`, `updated_at` | `status`：`pending` / `sending` / `sent` / `failed` / `unknown` / `skipped`；60 天后压缩已发送载荷 |
| `hotspot_delivery_lease` | `delivery_leases` | PK `lease_key` | `holder`, `expires_at` | 短租约防止并发重复推送；过期后清理 |

### 2.8 后台、反馈与运维（15 张）

| Java 表 | AIHOT 原表 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_audit_log` | `audit_log` | PK `id`；IDX `(subject, created_at DESC)`、`(created_at DESC, action)` | `actor`, `action`, `subject`, `reason`, `before` JSON, `after` JSON, `request_id`, `created_at` | 所有后台写操作必须写审计；长期保留 |
| `hotspot_feedback` | `feedback` | PK `id`；IDX `(surface_id, status)`、`(created_at DESC)` | `content`, `email`, `page_url`, `surface_id`, `kind`, `idea`, `screenshot_key`, `source_hash`, `status`, `note`, `forwarded_at`, `forward_error`, `created_at`, `updated_at` | `status`：`new` / `triaged` / `replied` / `resolved` / `spam`；`kind`：`bug` / `suggestion` / `question` / `other`；`source_hash` 为 HMAC，不保存原始 IP |
| `hotspot_feedback_ban` | `feedback_bans` | PK `source_hash` | `reason`, `created_by`, `created_at`, `expires_at` | 临时或永久封禁；到期自动清理并审计 |
| `hotspot_feedback_submission_state` | `feedback_submission_state` | PK `source_hash` | `attempts` JSON, `submissions` JSON, `expires_at` | 跨 API 进程串行化重试与限流；过期清理 |
| `hotspot_ingest_event` | `ingest_events` | PK `id`；IDX `(client, created_at DESC)` | `client`, `kind`, `status`, `summary` JSON, `error`, `created_at` | 外部推送报告；保留 90 天 |
| `hotspot_setting` | `settings` | PK `key` | `value` JSON, `updated_by`, `updated_at` | 保存站点文案、提示词覆盖、门槛、模型映射、调度检查点、告警状态等；`key` 在 SQL 中需转义 |
| `hotspot_job_run` | `job_runs` | PK `id`；IDX `(job, started_at DESC)` | `job`, `started_at`, `finished_at`, `status`, `detail` JSON, `error` | `status`：`running` / `ok` / `failed` / `skipped`；预算暂停记 `skipped`；保留 30 天，失败保留 90 天 |
| `hotspot_selectbench_run` | `selectbench_runs` | PK `id` | `label`, `split`, `sample_size`, `seed`, `prompt_version`, `models` JSON, `summary` JSON, `created_at`, `imported_by` | SelectBench 评测运行元数据 |
| `hotspot_selectbench_result` | `selectbench_results` | PK `(run_id, model, case_id)` | `title`, `stratum`, `gold`, `decision`, `score`, `relevance`, `category`, `reason`, `receipt_id`, `error` | `gold`：`select` / `reject` / `either`；逐案例结果 |
| `hotspot_english_copy` | `english_copy` | PK `zh_hash`；IDX `(kind)`、`(updated_at)` | `zh`, `kind`, `en`, `original_of`, `failures`, `held_by`, `updated_at` | 英文版后置；`kind`：`headline` / `text` / `name`；失败 3 次停止；`held_by` 指向结果不明的回执，释放后再试一次 |
| `hotspot_discovery_push_state` | `discovery_push_state` | PK `key` | `value` JSON, `updated_at` | IndexNow/百度推送已接受状态；避免重复提交配额 |
| `hotspot_media_revocation` | `media_revocations` | PK `url_hash`；IDX `(expires_at)` | `expires_at` | 撤回图片的源站拒绝列表；到期清理 |
| `hotspot_media_display` | `media_displays` | PK `(url_hash, article_id)`；IDX `(article_id)` | `url` | 记录公开文章正在展示哪些上游媒体；只有无公开文章展示时才撤回 |

### 2.9 Java 专用基础设施表（3 张）

| Java 表 | 用途 | 主键 / 唯一键 | 主要字段 | 说明 |
|---|---|---|---|---|
| `hotspot_job` | MySQL 任务队列，替代 `pg-boss` | PK `id`；UQ `(queue, dedupe_key)` | `queue`, `dedupe_key`, `payload` JSON, `priority`, `status`, `attempts`, `max_attempts`, `available_at`, `locked_at`, `locked_by`, `lease_expires_at`, `last_error`, `created_at`, `updated_at`, `finished_at` | 状态机 `pending → running → succeeded / failed / dead`；领取使用 `FOR UPDATE SKIP LOCKED`；失败指数退避；`running` 且租约过期由回收任务重置；`dedupe_key` 为 `NULL` 时允许重复任务 |
| `hotspot_search_document` | MySQL FULLTEXT 搜索文档，与 `hotspot_publication` 1:1 | PK `article_id` | `title`, `summary`, `body_text`, `search_text`, `updated_at` | `title`、`summary`、`body_text` 分别建 `FULLTEXT ... WITH PARSER ngram`；查询按 `title × 3 + summary × 2 + body × 1` 加权；写入与发布投影同事务或由发布任务同步 |
| `hotspot_cache_version` | 跨进程缓存失效版本表 | PK `scope` | `version`, `updated_at` | `scope` 至少包括 `all`、`lists`、`stories`、`reports`、`sources`、`settings`；写事务递增对应 scope；API 进程每 1 秒读取版本变化并清本地缓存 |

## 3. 关系与约束

### 3.1 核心关系

```text
hotspot_source 1 ── N hotspot_fetch_run
hotspot_source 1 ── N hotspot_article
hotspot_article 1 ── N hotspot_article_revision
hotspot_article 1 ── N hotspot_article_discovery
hotspot_article 1 ── N hotspot_analysis
hotspot_article 1 ── 0..1 hotspot_editorial_override
hotspot_article 1 ── 0..1 hotspot_publication
hotspot_article 1 ── 0..1 hotspot_translation
hotspot_article 1 ── 0..1 hotspot_translation_attempt
hotspot_article 1 ── 0..1 hotspot_search_document

hotspot_story 1 ── N hotspot_fact
hotspot_fact 1 ── N hotspot_fact_article
hotspot_fact_article N ── 1 hotspot_article
hotspot_story 1 ── N hotspot_story_digest
hotspot_story 1 ── N hotspot_story_signal
hotspot_story 1 ── N hotspot_story_heat_hourly
hotspot_story 1 ── N hotspot_story_alias
hotspot_story 1 ── N hotspot_story_link

hotspot_report 1 ── N hotspot_report_revision
hotspot_receipt 1 ── N hotspot_receipt_attempt
hotspot_notify_target 1 ── N hotspot_delivery
```

### 3.2 关键不变量

1. **唯一公开投影**：网页、API v1、站点 API、RSS、MCP、Agent Markdown、llms.txt、sitemap 和分享图必须经过同一个 `publication` 读取规则；不得各自拼 SQL 可见性条件。
2. **公开可见性**：只有 `visibility = 'public'`、`eligible = 1` 且 `visible_after <= now` 的条目可进入公开列表；`summary-only` 只允许摘要，`withdrawn` 所有出口不可见。
3. **精选席位**：`selected = 1` 且 `seat = 1` 才进入机器同步精选集；同一事实的普通报道只占一个席位，独立展示信源除外。
4. **事件证据**：`fact_articles.role IN ('primary', 'report')` 且非 composite 的报道才计为事件证据；事件至少需要两条有效公开报道支撑，撤回或失去公开资格后同步移除。
5. **人工覆盖优先**：`hotspot_editorial_override`、`hotspot_grouping_override`、`hotspot_fact_article.manual` 的决定不得被自动分析、自动归组或重试覆盖；所有修改递增版本或保留审计。
6. **旧文 48 小时**：发现时已发布超过 48 小时的资料按 `timeline_at` 归档，不进入“今天”、不推送；`backfill = 1` 同样不进入今日流。
7. **付费调用**：每次真正发送前先写 `hotspot_receipt_attempt` 并占用预算；结果先落回执再写业务；`unknown` 不得自动重发，超过 30 分钟只自动放行一次。
8. **任务队列**：同一 `(queue, dedupe_key)` 只能有一个活动任务；`running` 任务必须有 `lease_expires_at`；回收任务不得重复执行业务副作用。
9. **缓存失效**：任何改变公开投影、事件、报告、信源或设置的事务必须递增相关 `hotspot_cache_version.scope`；缓存响应不得延长绝对过期时间。
10. **媒体撤回**：图片代理先验签再查撤回；撤回后返回 `410 no-store` 并清除磁盘/内存缓存；只有 `hotspot_media_display` 中已无公开展示时才保留源站撤回。

## 4. 状态机

### 4.1 资料处理

```text
processing_state:
  new ──分析成功──▶ analyzed
  new ──预筛排除/无正文──▶ skipped
  new/analyzed ──失败且未超限──▶ failed ──退避重试──▶ new
  new/analyzed ──超限或人工阻断──▶ blocked

body_status:
  pending ──抽取成功──▶ ok
  pending ──需要确认──▶ unconfirmed
  pending ──无法获取──▶ none

grouping_status:
  pending ──归组完成──▶ complete
  pending ──失败──▶ failed ──重试/人工释放──▶ pending
```

### 4.2 事件与报告

- 事件合并：`hotspot_story.merged_into` 指向存活事件；旧 `public_id` 写入 `hotspot_story_alias`，公开请求返回 308。
- 事件状态 `active / watching / settled` 由最新报道时间、后续进展和窗口派生；不持久化，避免状态漂移。
- 报告生成：`daily` 规则编排，`weekly` / `monthly` 从日报汇编；重新生成写 `hotspot_report_revision` 并递增 `hotspot_report.revision`。
- 报告缺期：`reports.compose` 按北京时间检查到期未生成的期次；日报齐全且原始条目为空时跳过该期。

### 4.3 任务队列

```text
pending ──领取(SKIP LOCKED)──▶ running
running ──成功──▶ succeeded
running ──可重试失败──▶ pending (attempts+1, 指数退避)
running ──超过 max_attempts──▶ dead
running ──租约过期──▶ pending (attempts+1)
pending/running ──人工取消──▶ dead
```

队列名与 AIHOT 对齐：`content.analyze`、`content.extract-body`、`content.english-demand`、`events.group`、`events.group-signal`、`events.rematch`、`events.digest`、`sources.fetch`、`sources.fetch-x`、`notify.selected`、`publication.republish-source`、`media.prepare`。

### 4.4 付费回执

```text
receipt:
  pending ──收到响应──▶ received ──业务落库成功──▶ completed
  pending ──明确失败/拒绝──▶ failed
  pending/received ──超时/崩溃/结果不明──▶ unknown
  unknown ──30 分钟自动放行一次──▶ pending（attempt.auto_released=1）

attempt:
  pending ──收到响应──▶ received
  pending ──明确失败──▶ failed
  pending ──结果不明──▶ unknown
```

`failed` 分类：`off`、`budget`、`busy`、`outage`、`unknown`、`refused`、`unusable`、`other`。

## 5. 索引与查询约束

- 公开列表主路径：`hotspot_publication (visibility, eligible, selected, seat, visible_after, timeline_at, sort_at, category, source_id)` 组合索引；具体列顺序按 `EXPLAIN` 在真实数据上校准。
- 事件查询：`hotspot_story (merged_into, latest_at DESC)`、`hotspot_fact (story_id)`、`hotspot_fact_article (article_id)`、`hotspot_story_signal (story_id, observed_at DESC)`。
- 报告查询：`hotspot_report (kind, key)`、`hotspot_report (kind, issue_number)`；`content` 内引文通过应用层解析，避免 MySQL JSON 深路径索引。
- 搜索：`hotspot_search_document` 的 `FULLTEXT(title) WITH PARSER ngram`、`FULLTEXT(summary) WITH PARSER ngram`、`FULLTEXT(body_text) WITH PARSER ngram`；搜索前先按 `hotspot_publication` 可见性过滤。
- 队列领取：`hotspot_job (queue, status, priority, available_at)`、`(status, lease_expires_at)`；领取 SQL 使用 `ORDER BY priority DESC, available_at ASC, id ASC LIMIT 1 FOR UPDATE SKIP LOCKED`。
- 预算统计：`hotspot_receipt_attempt (service, started_at)`；按分钟/小时/天滚动窗口 `COUNT(*)`，必要时用 `service + status` 过滤。
- 多值过滤：`hotspot_publication.tags`、`hotspot_source.tags`、`hotspot_source.uses` 建 MySQL 多值索引，避免为每个标签建关联表。

## 6. 保留与清理

沿用 AIHOT `dailyRetention` 口径，并由 `hotspot-worker` 每日执行：

| 数据 | 保留策略 |
|---|---|
| `hotspot_article`、`hotspot_publication`、`hotspot_story`、`hotspot_fact`、`hotspot_report` | 长期保留 |
| `hotspot_job_run` | 成功/跳过 30 天；失败 90 天；运行中不删除 |
| `hotspot_fetch_run` | 30 天；每个信源至少保留最新一条 |
| `hotspot_ingest_event` | 90 天 |
| `hotspot_story_heat_hourly` | 30 天 |
| `hotspot_grouping_decision` | 90 天 |
| `hotspot_embedding` | 60 天活跃窗口 + 5 天缓冲 |
| `hotspot_delivery` | 已发送载荷 60 天后压缩；记录按告警策略清理 |
| `hotspot_delivery_lease` | 过期即删 |
| `hotspot_feedback_ban`、`hotspot_feedback_submission_state` | 过期即删 |
| `hotspot_feedback` 截图 | 转发成功后删除本地文件；未转发最多保留 8 天；确认不再需要后删除 |
| `hotspot_media_revocation` | 到期删除 |
| 图片/OG 磁盘缓存 | 7 天 TTL；总软上限 4 GiB，超限按最旧优先淘汰 |
| 已结算 `hotspot_receipt.response` | 集合类回执 3 天、普通对话回执 30 天后压缩；回执主体、`logical_key`、usage 和 attempt 账本保留 |

## 7. 不移植的表

以下表不进入 Java 版数据模型：

- 线上专属或无开源读写路径：`lb_*`、`monitor_*`、`fx_rates`、`service_prices`、`topics`、`regroup_pending`、`stored_files`、`pool_search`；
- 由 Cute-agent 现有账号体系替代：`admin_users`、`admin_sessions`；
- 搜索：AIHOT 的 `pool_search` 不直接移植，由 `hotspot_search_document` 替代。

