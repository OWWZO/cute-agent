---
title: 数据模型与迁移边界
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + infrastructure + db
source_zread:
supersedes:
superseded_by:
---

# 数据模型与迁移边界

> zread 的“数据库 Schema 与迁移”页未生成成功；本文直接从 `schema.sql`、`db/migrations/`、Mapper XML 和现有架构文档人工核验。

## 它解决什么问题

这张图回答三个问题：执行事实存在哪里、哪些表只是投影、新库与旧库之间有哪些迁移差异。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/db/schema.sql`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
- 关键数据表 / 事件字段：`ai_agent_dialogue_session`、`ai_agent_dialogue_run`、
  `ai_agent_llm_invocation`、`ai_agent_tool_invocation`、`event_seq`、`timeline_seq`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
- 已知漂移：zread 第 28 页未生成，本文由 schema、迁移与 Mapper 人工核验。

## 数据真相源

| 分类 | 表 / 存储 | 是不是事实源 | 说明 |
|---|---|---|---|
| 会话骨架 | `ai_agent_dialogue_session` | 是 | 会话、用户、树关系、标题来源、事件高水位、timeline 高水位 |
| 运行骨架 | `ai_agent_dialogue_run` | 是 | 单次 run 的状态、输入、结论、计数、耗时 |
| LLM 调用 | `ai_agent_llm_invocation` | 是 | 每次模型调用、重试、token、失败阶段、响应续接状态 |
| 工具调用 | `ai_agent_tool_invocation` | 是 | 工具调用与终态 |
| 工具输出 | `ai_agent_tool_output_*` | 是 | DeepSearch、代码执行、数据分析等结构化输出 |
| 产物 | `ai_agent_artifact` | 是 | 文件与产物登记 |
| 时间线 | `ai_agent_timeline_item` | 是（投影事实） | committed timeline item，由账本投影产生 |
| 工作记忆 | `ai_agent_working_memory_turn` / `_message` / `_compaction` | 否 | 下一轮 prompt 投影；刷新前不读它做完整回放 |
| 长期记忆 | LTM Store | 是（跨会话事实） | 稳定偏好和项目事实，不是对话日志 |
| Session Inbox | `ai_agent_session_inbox` 及相关后台任务表 | 是（后台协作事实） | 跨 run、跨重启回传结果 |
| 已废弃表 | `ai_agent_message*` / `turn` / `transcript_block` / `display_event` / `session_memory` | 否 | 无 Mapper、无 DAO、无生产引用 |

## 核心表关系

```text
ai_agent_dialogue_session (session_id)
  └── ai_agent_dialogue_run (request_id, session_id)
        ├── ai_agent_llm_invocation
        ├── ai_agent_tool_invocation
        │     └── ai_agent_tool_output_*
        ├── ai_agent_artifact
        └── ai_agent_timeline_item

ai_agent_working_memory_*  ← run 完成后投影，供下一轮 hydrate
ai_agent_session_inbox     ← 后台任务唤醒与结算
```

## 关键字段语义

| 字段 | 所在表 | 语义 |
|---|---|---|
| `request_id` | run | 单次请求唯一键 |
| `run_uid` | run | 对外稳定运行 ID，首期复用 requestId |
| `status` | run | 0 RUNNING / 1 SUCCESS / 2 FAILED / 3 TIMEOUT / 4 STOPPED / 5 WAITING_INPUT |
| `event_seq` | session | 会话 SSE 高水位 |
| `timeline_seq` | session | committed timeline 排序高水位 |
| `root_session_id` | session | 会话树根节点，用于取整棵会话树 |
| `provider_state_json` | llm_invocation | Responses 隐藏续接状态，仅同协议内使用 |
| `failure_stage` | llm_invocation | BEFORE_FIRST_TOKEN / AFTER_FIRST_TOKEN / STREAM_COMPLETED |
| `retry_attempt` | llm_invocation | 1-based 重试序号 |

## 迁移基线

`schema.sql` 是当前建库脚本，但旧库必须靠迁移补齐。已核验的迁移文件包括：

| 文件 | 主要作用 |
|---|---|
| `20261117_agent_timeline_consolidation.sql` | session 增 `timeline_seq`，timeline item 增加索引 |
| `20261123_default_responses_protocol.sql` | `ai_client_api` 增 `api_mode` |
| `20261123_llm_invocation_provider_state.sql` | LLM 调用增 `provider_state_json` |
| `20261123_llm_responses_probe_schema.sql` | Responses probe 相关字段 |
| `20261123_mcp_runtime_columns.sql` | MCP 运行时列 |
| `20261124_remove_retired_tools.sql` | 清理已退役工具 |
| `20261125_llm_cache_write_tokens.sql` | LLM 调用增 `cache_write_prompt_tokens` |
| `20261126_background_task_child_request_id.sql` | 后台任务增 `child_request_id` |
| `20261127_llm_invocation_stream_retry_diagnostics.sql` | 流式重试诊断字段 |
| `20261128_llm_invocation_failure_stage.sql` | LLM 调用增 `failure_stage` |
| `20261208_data_query_atomic_tools.sql` | `chat_model_schema` 增口径字段（`metric_formula` / `aggregation` / `default_filter` / `is_time_field`），新建 `chat_model_relation` |
| `20261224_cuteui_repair_intent.sql` | 新建 `ai_agent_cuteui_repair_intent`，保存 JS 修复意图供重放 |

## 已知差异

- `ai_agent_openui_repair_intent`：旧 openui 链路遗留，无代码引用，删表迁移 `db/migrations/20261228_drop_openui_repair_intent.sql`（2026-12-28 已执行，24 行数据已备份后删表）。
- `ai_agent_cuteui_repair_intent`：有 Mapper，`schema.sql` 无 DDL，依赖迁移 `db/migrations/20261224_cuteui_repair_intent.sql`。
- `ai_agent_visitor_identity`：已 RENAME 为 `user_account`。
- `chat_model_info` / `chat_model_schema` / `chat_model_relation`：注解式 Mapper 覆盖，无 XML。
- `sales_data`：仅 `data.sql` 灌数，无 Mapper。
- `docs/architecture/*.html/json` 图表冻结在旧基线，不能替代本表的当前核验。

## 证据

- `Cute-agent-app/src/main/resources/db/schema.sql`
- `Cute-agent-app/src/main/resources/db/migrations/`
- `Cute-agent-app/src/main/resources/mybatis/mapper/`
- `docs/architecture/README.md` 第三节与已知差异表
