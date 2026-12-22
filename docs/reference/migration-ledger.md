---
title: 数据库迁移链账本
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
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
  - `Cute-agent-app/src/main/resources/db/migrations/20261221_ai_client_model_supports_image.sql`
  - `Cute-agent-app/src/main/resources/db/migrations/20261222_tool_name_snake_case.sql`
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
- 原生工具名统一：`20261222_tool_name_snake_case.sql` 把 `ai_agent_tool_invocation.tool_name` 与 `ai_agent_sub_agent_definition` 的 `allowed_tools_json` / `disallowed_tools_json` / `deferred_tools_json` 中的已知旧名迁移为 canonical snake_case；未知工具名和 `mcp__server__tool` 不动，重复执行为 no-op。
- 工作区五工具契约：旧历史工具结果不迁移、不做兼容读；仅保留 `20261221_ai_client_model_supports_image.sql` 增加图片输入能力列（默认 0）。

## 2026-12-22 工作区五工具历史结果处置

工作区五工具（`workspace_read / workspace_write / workspace_edit / workspace_glob / workspace_grep`）
的旧历史工具结果**不做迁移**，不再维护迁移 SQL、备份表、回滚 SQL 或迁移测试。新运行直接写入
`filePath` / `originalFile` / `structuredPatch` / `filenames` 等新结构；旧会话的旧 diff 与旧图片结果
不保证按新结构完整展示。该取舍由用户明确确认。

`20261221_ai_client_model_supports_image.sql` 为 `ai_client_model` 增加
`supports_image TINYINT NOT NULL DEFAULT 0`，同步更新 `schema.sql` 与管理台/DTO/Mapper；
旧模型默认不支持图片输入，需要人工开启后再使用 `workspace_read` 读图。

### 2026-12-22 原生工具名统一为 snake_case

`Cute-agent-app/src/main/resources/db/migrations/20261222_tool_name_snake_case.sql`
只迁移 `ToolNameAliases` 中登记的已知旧名（包括 `image_generation_tool` → `image_generation`、
`multimodalagent_tool` → `multimodal_agent`）：

- `ai_agent_tool_invocation.tool_name` 直接按映射更新；
- `ai_agent_sub_agent_definition` 的 `allowed_tools_json`、`disallowed_tools_json`、
  `deferred_tools_json` 仅替换数组中精确匹配旧名的字符串，未知值不猜、不改；
- 外部 MCP 名称保持 `mcp__server__tool` 原样；
- 脚本幂等，重复执行不产生额外变化。运行时读取边界仍保留 `ToolNameAliases` 兼容历史旧行，
  新写入统一使用 canonical 名称。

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
