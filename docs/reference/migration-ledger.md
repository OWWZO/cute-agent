---
title: 数据库迁移链账本
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: db/migrations + app resources migrations + schema drift
source_zread:
supersedes:
superseded_by:
---

# 数据库迁移链账本

## 它解决什么问题

本文列出迁移脚本的两个来源、演进主题和与 `schema.sql` 的关系，避免只看当前 DDL 而忽略历史语义。

## 适用范围

- `db/migrations/`：历史与平台侧迁移。
- `Cute-agent-app/src/main/resources/db/migrations/`：应用内新迁移。
- `docs/reference/database-schema.md`：字段级参考。
- `docs/architecture/data-model.md`：运行事实模型。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `db/migrations/20261123_session_todo_purge_soft_deleted.sql`
  - `db/migrations/20261120_multi_level_subagent_tree.sql`
  - `Cute-agent-app/src/main/resources/db/migrations/20261124_remove_retired_tools.sql`
  - `Cute-agent-app/src/main/resources/db/migrations/20261128_llm_invocation_failure_stage.sql`
  - `Cute-agent-app/src/main/resources/db/migrations/20261126_background_task_child_request_id.sql`
- 保护测试：
  - 迁移主要由集成测试和 schema 比对验证，具体测试见 `docs/reference/test-suite-map.md`

## 迁移主题

- 认证与用户归属：`20261005_auth_account_session.sql`、`20261005_user_id_ownership.sql`。
- 子 Agent：`20261015_subagent_child_session.sql`、`20261120_multi_level_subagent_tree.sql`、`20261123_session_todo_purge_soft_deleted.sql`。
- inbox 与后台任务：`20261106_session_inbox.sql`、`20261126_background_task_child_request_id.sql`。
- timeline / replay：`20261104_agent_timeline_item.sql`、`20261113_timeline_item_run_id_align.sql`、`20261117_agent_timeline_consolidation.sql`。
- LLM 诊断：`20261127_llm_invocation_stream_retry_diagnostics.sql`、`20261128_llm_invocation_failure_stage.sql`。
- MCP / Responses：`20261123_mcp_runtime_columns.sql`、`20261123_default_responses_protocol.sql`。
- 子 Agent 种子前向迁移：`20261124_remove_retired_tools.sql`；新库种子与老库回填的分工见 `docs/reference/subagent-definition-seed-migration-contract.md`。

## 默认值与不变量

- 当前 `schema.sql` 是目标快照，不等于所有历史迁移都还以原样存在。
- 迁移文件按时间顺序演进，不能只看文件名排序，要看两个目录合并后的语义。
- 软删除清理、树层级列、LLM 失败阶段字段都以迁移为准。
- 新增表或列必须同时更新 schema、字段文档和必要的应用映射。

## 修改检查清单

- 是否有两个迁移目录的重复编号或语义冲突？
- 是否同步 `schema.sql`？
- 是否更新 `database-schema.md`？
- 是否有数据回填或软删除清理？
- 是否影响回放和 timeline 读取？
