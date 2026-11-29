---
title: 协议契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger + case + domain + infrastructure + specs/031
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 协议契约

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/CuteRuntimeDependencies.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseEmitterAgentSessionStream.java`
- 关键数据表 / 事件字段：`api_mode`、`provider_state_json`、`clientScope`、`eventSeq`、`packageType`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientProtocolMigrationTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryInputRequiredTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/client/McpClientScopeResolverTest.java`
- 已知漂移：协议默认值以当前配置与 `specs/031` 共同决定；不要靠模型名猜协议。

## 字段 / 契约来源

| 契约 | 来源 | 默认值 / fail-closed |
|---|---|---|
| Chat Completions / Responses | `CuteRuntimeDependencies.java`、`LLMSettings.java`、`db/migrations/20261122_dual_llm_mcp_streaming.sql` | 不靠模型名猜；隐藏状态不匹配时 fail closed |
| SSE | `AgentSessionStreamFrame.java`、`SseEmitterAgentSessionStream.java` | `eventSeq` 写入 `id:`，`packageType` 写入 `event:` |
| MCP clientScope | `McpRegistry.java`、`McpServerDescriptor.java` | 缺省 `SHARED` |
| MCP InputRequired | `McpRegistry.java`、`McpToolExecutor.java` | `requestState` 只在隐藏 resume context |

## 默认值来源

- `api_mode`：读取 `llm.default.api_mode`，并结合模型 probe 结果。
- `clientScope`：配置缺失时按 `SHARED` 处理，旧配置无需补字段。
- SSE 未知事件：保持兼容，不中断连接。

## 影响范围

协议改动会影响 LLM 适配器、工具调用、MCP registry、SSE 前端消费与回放隐藏状态。

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientProtocolMigrationTest.java`
- `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryInputRequiredTest.java`
- `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/client/McpClientScopeResolverTest.java`

## 修改检查清单

1. 明确协议选择点，不允许隐式猜测。
2. 检查隐藏状态是否限定同 `apiId + model + protocol`。
3. 检查未知 `packageType` 不中断连接。
4. 检查 MCP `requestState` 不进入公开 SSE / 历史。
5. 同步 `specs/031` 与 [`rfcs/0003-dual-llm-protocol-fail-closed.md`](../rfcs/0003-dual-llm-protocol-fail-closed.md)。

## 适用范围

本文只记录跨模块协议的高层契约。详细验证命令以 `specs/031-dual-llm-protocol/quickstart.md` 为准。

## 对话补全与响应协议

- 协议由 API 连接显式决定，不靠模型名猜测。
- `api_mode` 缺省行为以当前配置和 `specs/031` 为准；代码基线中 `CuteRuntimeDependencies` 读取 `llm.default.api_mode`。
- Responses 的 `provider_state_json` 只用于同一 `apiId + model + protocol` 的隐藏续接。
- 缺失、损坏或不匹配的隐藏状态必须 fail closed，不自动降级到 Chat Completions。

## 服务端事件流

- POST 返回普通 JSON，至少包含 `accepted`、`sessionId`、`requestId`。
- GET 是观察流，不创建 run。
- `eventSeq` 写入 SSE `id:`，`packageType` 写入 `event:`，JSON body 写入 `data:`。
- 未知 `packageType` 保持兼容，不中断连接。

## 模型上下文协议

- `clientScope` 缺省为 `SHARED`，可选 `PER_REQUEST`、`CUSTOM`。
- `InputRequiredResult` 复用 HITL；`requestState` 只保存到隐藏 resume context。

## 交付边界

- 工具参数 delta、MCP progress 和脱敏预览只用于实时 UI。
- 这些内容不进入 ToolInvocation 或 Execution Ledger 的历史事实。
