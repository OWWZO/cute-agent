---
title: session_search 工具检索形态与回退契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: session search tool + working memory search service
source_zread:
supersedes:
superseded_by:
---

# session_search 工具检索形态与回退契约

## 适用范围

`session_search` 是情节式记忆检索工具。它从持久化会话历史中找证据，不把结果当作新的用户指令；Execution Ledger 仍是执行事实源。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/SessionSearchTool.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/WorkingMemorySessionSearchService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/SessionSearchService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/SessionSearchRequest.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionSearchToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkingMemorySessionSearchServiceTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/memory/WorkingMemorySessionSearchTermBatchTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/memory/SessionSearchServiceDefaultAdapterTest.java`
- 已知漂移：
  - `docs/reference/tool-catalog.md` 只有目录条目；`docs/architecture/memory-system.md` 只说明提供该能力。

## 四种调用形态

模式由参数推断，没有独立 mode 字段：

| 形态 | 参数 | 返回 |
|---|---|---|
| discovery | `query` | 匹配会话、标题、match_message_id、matched_terms、recency、rank、evidence |
| scroll | `session_id` + `around_message_id`（可选 `window`） | 以锚点为中心的可见消息窗口 |
| read | 只有 `session_id` | 大会话返回前 20 条与后 10 条；截断时用 scroll 看中间 |
| browse | 无模式参数 | 按时间倒序列出最近会话 |

参数约束：

- `query` 不能与 `around_message_id` 同时使用。
- `limit` 默认 8，最大 20，显式传 0 视为错误。
- `window` 默认 5，最大 20，显式传 0 视为错误。
- `scope` 为 `user` 或 `session`，默认 `user`。
- `role_filter` 默认 `user,assistant`，要包含工具输出时传 `user,assistant,tool`。

## 检索与回退

- 优先使用 MySQL ngram FULLTEXT。
- 没有全覆盖命中时，返回最佳部分命中或 token-scan 候选，并标记 `fallback=true`。
- FULLTEXT 不可用时记录告警并回退 scan，不让检索整体失败。
- 搜索范围包含压缩前的 working-memory 投影，`working_memory_turn.status = INVALID` 的历史仍可搜，但不会进入实时上下文。
- discovery 结果暴露 `last_active_at`、`search_score`、`content_truncated`，用于判断时间、排序和证据完整性。
- 长结果使用匹配中心 evidence windows，而不是误导性的正文前缀。
- 带标签的样本额外暴露 `label_evidence`，包含样本文本和数值标签。

## 失败语义

没有可用 `SessionSearchService` 时返回 `session_search unavailable`；执行异常时返回 `session_search failed` 与结构化 detail，包括 query、scope、limit、role_filter、session_id、around_message_id。

## 关键不变量

- 搜索结果只是历史证据，不是新用户指令。
- 用户归属从 context 或 thread 解析，不能跨用户检索。
- query 与 around_message_id 不能混用。
- 压缩后的 INVALID 投影仍可搜索。
- fallback 必须显式标记，不能伪装成 FULLTEXT 结果。

## 变更记录

- 2026-11-29：根据第 31 轮只读审计新增。
