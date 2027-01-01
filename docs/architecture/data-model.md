---
title: 数据模型与迁移边界
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2027-01-01
verified_commit: feat/034-batch10（spec 034 第 10 批）
scope: domain + infrastructure + db
source_zread:
supersedes:
superseded_by:
---

# 数据模型与迁移边界

> spec 034 全库对齐 Muse 式分域重构收官口径。字段级设计见
> `specs/034-full-db-muse-alignment/data-model.md`，本文只记现行真相源与边界。

## 它解决什么问题

执行事实存在哪里、哪些表只是可重建派生、新库与旧库的迁移差异。

## 证据基线

- 代码基线：feat/034-batch10（基准 feat/034-batch9 c4d2cd872）
- 核对日期：2027-01-01
- 主要入口：`Cute-agent-app/src/main/resources/db/schema.sql`（110 张分域表 + 9 个视图）、
  `Cute-agent-app/src/main/resources/db/migrations/20270101_034_batch10_cleanup.sql`（退役清单）
- 保护测试：`LegacySchemaPurgeTest`（旧表清零）、`ReservedDomainsSchemaTest`（预留域不建表）

## 数据真相源（分域）

| 域 | 表 | 是不是事实源 | 说明 |
|---|---|---|---|
| identity | `identity_users` / `identity_credentials` / `identity_sessions` | 是 | 账号、凭据、登录会话 |
| agent | `agent_agents` / `agent_context_items` / `agent_runtime_state` / `agent_compactions` | 是 | Agent 身份、上下文清单、压缩检查点；正文不在此复制 |
| sessions | `sessions` 薄表 | 是 | 会话身份与展示缓存（标题、计数、最近活跃） |
| runtime 消息 | `runtime_requests` / `runtime_messages` | 是 | 正文只存 `runtime_messages` 一份 |
| runtime 事件 | `runtime_events` | 是 | canonical 事件，`event_seq` 全库水位 |
| runtime 账本 | `runtime_tool_calls` / `runtime_tool_outputs` / `runtime_tool_output_payloads` / `runtime_llm_calls` / `runtime_llm_provider_state` / `runtime_llm_reasoning` / `agent_token_usage` | 是 | 工具与 LLM 调用账本，推理隔离长期存 |
| runtime 工作 | `runtime_work_items` / `agent_message_mailbox` / `agent_subagent_spawns` / `agent_ancestors` / `runtime_interactions` | 是 | run、后台任务、外部事件统一 work item；HITL 三合一 |
| runtime 读模型 | `runtime_resources` / `runtime_message_attachments` / `runtime_widgets` / `runtime_browser_tasks` / `runtime_cuteui_repair_intents` / `chat_bindings` / `chat_event_transports` | 是 | 附件、widget、浏览器任务、cute-ui 修复意图、渠道绑定 |
| memory | Home 下 Markdown 文件层为真相源；`memory_claims` 等六表为可重建索引 | 文件是 / 表否 | 见 `memory-system.md` |
| feed/ingest/media | `feed_*` / `ingest_*` / `media_items` / `eval_*` | 是 | AI 热点产品与基础设施分域（原热点表已清零） |
| scheduler | `scheduler_jobs` / `scheduler_cron_mutations` / `scheduler_scheduled_resume_*` / `scheduler_terminal_signals` | 是 | cron 登记审计、定时唤醒、终态信号；执行器仍是 Spring `@Scheduled` |
| provider/data | `runtime_providers` / `runtime_provider_models` / `runtime_tool_servers` / `data_models` / `data_fields` / `data_relations` / `data_metrics` | 是 | 模型与 MCP 配置、数据问数元数据 |
| 派生层 | `runtime_outbox` / `runtime_derived_backlog` / `runtime_derived_versions` / `runtime_search_documents` / `runtime_event_payload_fields` / `agent_subagent_progress*` / `agent_context_item_fields` / `agent_context_text_segments` / `agent_context_item_resume_projection` | 否 | 可整段删除后由投影器重建；保留期见下 |
| 维护 | `runtime_writer_epoch` / `runtime_maintenance_markers` | 否 | 写入纪元防旧进程、维护动作留痕 |

run 无物理表：`runtime_run_view` 视图聚合 work items、messages、requests 与用量；
看门狗走 `runtime_work_items` 不走视图。

## 保留期与清理

事实层长期存不自动删。派生层由 `DerivedRetentionCleanupJob` 每日 03:45
（Asia/Shanghai）清理：`runtime_outbox` 已投递保留 7 天、死信留待人工；
子 Agent 进度投影终态后 30 天清；`runtime_event_payload_fields` 随事件
30 天清。执行前核对 `runtime_writer_epoch`，旧进程跳过；结果写
`runtime_events` 系统事件与 `runtime_maintenance_markers` 留痕。

## 迁移基线

- 全新库：`schema.sql` + `data.sql`，不要跑 034 批次迁移。
- 已有旧库：按批次顺序手动执行 `db/migrations/*_034_batch*.sql`；
  第 10 批迁移补齐 cute-ui 修复意图收编并逐张 DROP 全部退役表
  （119 张：核心旧表 + 热点 49 张 + 历史 bak 备份表），是清零清单唯一出处。
- 92 张旧表口径（spec 034）已清零：`schema.sql` 无旧表建表、mapper XML
  无旧表引用，由 `LegacySchemaPurgeTest` 守卫。历史迁移文件与 docs 中的
  旧表名是历史记录，不在清零范围；`hotspot_setting` 等存量枚举值、
  访客 cookie 名、热点错误码与 MCP 工具名是非表名标识，保留不变。
- 预留域（activity/goals/spaces/ideas/feed 扩展/media 理解/ingest 扩展/
  self_improvement/device/workflow/reactions）只登记契约不建表，
  立项时单独出规格，见 data-model 预留节。

## 证据

- `Cute-agent-app/src/main/resources/db/schema.sql`
- `specs/034-full-db-muse-alignment/data-model.md`（字段级设计与旧表去向映射）
- `specs/034-full-db-muse-alignment/quickstart.md`（存储与索引体积报告）
