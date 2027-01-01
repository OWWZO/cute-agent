---
title: 数据库表结构参考
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2027-01-01
verified_commit: 034 审计修复第3阶段
scope: db + domain + infrastructure
source_zread:
supersedes:
superseded_by:
---

# 数据库表结构参考

> spec 034 全库对齐后口径：旧 `ai_agent_*` / `hotspot_*` 92 张表已全部
> 改名/合并/拆分/退役，本文按现行 `schema.sql` 分域前缀重写。完整 DDL 以
> `Cute-agent-app/src/main/resources/db/schema.sql` 与 `db/migrations/` 为准；
> 表结构变更必须同步 schema.sql + 增量迁移（王 2027-01-01 规矩）。

## 表分组

现行 103 张表、8 个视图（`v_ledger_events`, `v_ledger_messages`, `v_ledger_tool_calls`, `v_ledger_tool_outputs`, `v_ledger_llm_calls`, `v_ledger_work_items`, `v_ledger_agents`, `v_ledger_run）。

### 其他/基础（6）

`identity_users`、`identity_credentials`、`identity_sessions`、`device_nodes`、`device_client_contexts`、`sessions`

### 运行时账本/事件/搜索（27）

`runtime_providers`、`runtime_provider_models`、`runtime_tool_servers`、`runtime_derived_versions`、`runtime_requests`、`runtime_messages`、`runtime_events`、`runtime_event_payload_fields`、`runtime_outbox`、`runtime_writer_epoch`、`runtime_maintenance_markers`、`runtime_tool_calls`、`runtime_tool_outputs`、`runtime_tool_output_payloads`、`runtime_llm_calls`、`runtime_llm_provider_state`、`runtime_llm_reasoning`、`runtime_work_items`、`runtime_agent_todo_snapshots`、`runtime_interactions`、`runtime_search_documents`、`runtime_summaries`、`runtime_resources`、`runtime_message_attachments`、`runtime_widgets`、`runtime_browser_tasks`、`runtime_cuteui_repair_intents`

### 问数（4）

`data_models`、`data_fields`、`data_relations`、`data_metrics`

### 热点 Feed（26）

`feed_units`、`feed_surface_state`、`feed_budgets`、`feed_interactions`、`feed_interaction_restrictions`、`feed_articles`、`feed_article_revisions`、`feed_content_variants`、`feed_analyses`、`feed_editorial_overrides`、`feed_publications`、`feed_selection_events`、`feed_grouping_decisions`、`feed_grouping_overrides`、`feed_facts`、`feed_fact_articles`、`feed_stories`、`feed_story_aliases`、`feed_story_links`、`feed_story_digests`、`feed_story_signals`、`feed_rankings`、`feed_story_heat_hourly`、`feed_reports`、`feed_report_revisions`、`feed_media_state`

### 空间（1）

`spaces_shares`

### 调度（7）

`scheduler_jobs`、`scheduler_job_runs`、`scheduler_cron_mutations`、`scheduler_scheduled_resume_registrations`、`scheduler_scheduled_resume_state`、`scheduler_terminal_signals`、`scheduler_delivery_targets`

### 账号（1）

`user_preferences`

### 热点摄取（3）

`ingest_sources`、`ingest_discoveries`、`ingest_events`

### 评测（2）

`eval_runs`、`eval_results`

### 媒体（1）

`media_items`

### Agent 身份/上下文/子Agent（18）

`agent_agents`、`agent_context_items`、`agent_runtime_state`、`agent_compactions`、`agent_context_item_resume_projection`、`agent_subagent_spawns`、`agent_token_usage`、`agent_message_mailbox`、`agent_ancestors`、`agent_subagent_progress`、`agent_subagent_progress_message_events`、`agent_subagent_progress_tool_events`、`agent_recovery_owners`、`agent_restart_checkpoints`、`agent_session_memory_capture_deadlines`、`agent_definitions`、`agent_capabilities`、`agent_volatile_context_pins`

### 长期记忆索引（5）

`memory_claims`、`memory_entries`、`memory_metadata`、`memory_embedding_models`、`memory_embeddings`

### 渠道（2）

`chat_bindings`、`chat_event_transports`

## 关键口径

- 上下文：`agent_context_items` 清单 + `runtime_messages` 正文一份，`agent_compactions` 只记检查点。
- 长期记忆：Markdown 文件层为真相源，`memory_claims`/`memory_entries` 等为可重建投影；搜索 ngram MATCH + 转义 LIKE 回退。
- 空壳退役（审计第3阶段）：`memory_entry_attributes`、`feed_prompts`、`feed_runs`、`feed_run_steps` 已删。
- owner：用户域表服务端注入；系统/热点全局数据 owner 可空，归属不明 fail-closed 不落 unknown。
- 修改检查清单：新增迁移、同步 schema.sql、更新 Mapper/DAO、更新本文与 data-model、跑定向测试并在开发库执行迁移验证。
