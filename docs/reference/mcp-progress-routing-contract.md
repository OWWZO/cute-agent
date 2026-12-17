---
title: MCP 进度路由与 UI 生命周期契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: infrastructure MCP client + domain tool event + ui tool card
source_zread:
supersedes:
superseded_by:
---

# MCP 进度路由与 UI 生命周期契约

## 适用范围

MCP progress 是工具执行期间的实时展示信号，不写入 ToolInvocation、Working Memory 或回放账本。本文说明 progressToken 如何绑定到具体工具调用，以及前端如何归并和清理进度。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpProgressRouter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/McpProgressEvent.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitter.java`
  - `ui/src/components/Dialogue/tools/McpToolCall.tsx`
  - `ui/src/conversation/render/toolCardModel.ts`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitterProgressTest.java`
  - `ui/src/components/Dialogue/tools/toolRegistry.test.ts`
  - `ui/src/conversation/render/toolCardModel.test.ts`
- 已知漂移：
  - `docs/reference/protocol-contracts.md` 只写一行交付边界，不包含字段和生命周期。

## 路由绑定

`McpProgressRouter` 用 `ConcurrentHashMap<Object, Binding>` 保存 progressToken 到监听器的映射：

- 一个 MCP 服务可以并行执行多个工具，不能把进度挂在 runtime 的单一字段上。
- `register()` 绑定 `mcpId`、`toolCallId`、可选 `toolItemId` 和 listener，返回可关闭的 Registration。
- `onProgress()` 只路由给当前 token 对应的 listener；没有绑定则丢弃。
- listener 抛异常时忽略，因为进度展示失败不能打断 MCP 工具执行。

## 事件字段

`McpProgressEvent` 是瞬时事件：

- `mcpId`
- `toolCallId`
- `progressToken`
- `message`
- `current`
- `total`
- `percent`
- `toolItemId`

`current`、`total`、`percent` 为 null、NaN 或无穷大时会被归一为 null。`percent` 缺失时按 `current / total * 100` 计算，并夹在 0 到 100 之间。

## SSE 事件归并

`ToolCallEventEmitter` 把进度写入 `tool_call` 事件的 payload：

- `toolCallId`、`toolItemId`、`streamToolKey` 用于归并同一张工具卡。
- `progressText`、`progressCurrent`、`progressTotal`、`progressPercent` 是进度字段。
- 事件中的 `toolItemId` / `toolCallId` 与当前 command 不匹配时丢弃，避免并发工具进度串卡。
- 终态事件带 `isFinal`，前端据此清理进度字段。

## 前端生命周期

前端 `chat.ts` 按 `toolCallId` / `streamToolKey` 合并 tool_call 与 tool_result；终态到达后删除 `progressText`、`progressCurrent`、`progressTotal`、`progressPercent`，避免运行期进度残留。

`McpToolCall.tsx` 从 `resultMap` 或嵌套 `resultMap` 读取 `progressText` 与 `progressPercent`，有任一字段时展示进度条。

## 关键不变量

- 进度只是实时 UI，不进账本和回放。
- progressToken 必须绑定到具体 toolCallId，不能全局共享。
- 迟到或不匹配的 progress 必须丢弃。
- 终态必须清理前端进度字段。

## 变更记录

- 2026-11-29：根据第 31 轮只读审计新增。
