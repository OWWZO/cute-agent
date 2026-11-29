---
title: MCP Prompt、Completion 与运行时状态契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: MCP admin prompt catalog + completion + runtime status
source_zread:
supersedes:
superseded_by:
---

# MCP Prompt、Completion 与运行时状态契约

## 它解决什么问题

MCP Prompt 管理面不是 Prompt 自动注入器。本文明确 prompt 只能显式读取、不会自动拼入系统提示词，并记录 completion、runtime-status 和缺参校验边界。

## 适用范围

- `/api/v1/admin/mcp/{mcpId}/prompts`
- `/prompts/get`、`/completions`、`/runtime-status`
- `McpPromptApplicationService` 与 `McpRegistry` 的目录实现。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/McpPromptAdminController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/mcp/McpPromptApplicationService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
- 保护测试：
  - 无独立测试；以 Controller 参数校验和 registry 集成行为为人工验收入口。

## 接口契约

| 接口 | 作用 | 关键参数 / 边界 |
|---|---|---|
| `GET /{mcpId}/prompts` | 列出 prompt | 返回 name、title、description、arguments |
| `POST /{mcpId}/prompts/get` | 显式读取 prompt | `name` 必填；`arguments` 必须是对象或缺失 |
| `POST /{mcpId}/completions` | 请求参数补全 | `promptName`、`argumentName`、`value` 三者都必填 |
| `GET /{mcpId}/runtime-status` | 查看 runtime 状态 | 返回 ACTIVE / INACTIVE 及可用能力信息 |

`toStringOrNull` 对缺失和显式 null 都返回 null，不能把字面量 `"null"` 传给下游。缺参统一返回 `ILLEGAL_PARAMETER`，错误信息列出所有缺失字段。

`McpPromptApplicationService` 在 `McpPromptCatalog` 未装配时返回明确失败，不伪造空结果：

- Prompt 目录未装配。
- Completion 目录未装配。
- 运行时目录未装配。

## 不自动注入

`McpPromptApplicationService` 明确注释：Prompt 只能被显式读取，不自动拼入系统提示词。`SkillPromptIndexBuilder` 负责 skill 短索引；MCP prompt 是管理面按需读取的能力，不会悄悄改变 Agent 的 system prompt。

## Registry 行为

`McpRegistry` 对 prompt / completion 调用复用 runtimeCache 和串行锁：

- listPrompts 支持 cursor 分页，遍历后返回 prompt 元数据和参数定义。
- getPrompt 用 `normalizeArguments` 归一化参数后调用 `GetPromptRequest`。
- complete 构造 `PromptReference` 和 `CompleteArgument` 后调用 completion。
- runtimeStatus 根据 runtimeCache 判断 ACTIVE / INACTIVE，并暴露协商协议和声明 / 缺失能力。

能力检查在连接建立时执行；缺失必需能力时关闭 runtime，不会把半可用连接放进缓存。

## 关键不变量

- Prompt 不自动注入系统提示词。
- 读取 prompt 和 completion 都是显式管理面动作。
- 缺参 fail-closed，不把 null 字面量传给 MCP server。
- 目录未装配时返回明确失败。
- runtime 必须能力检查通过后才进入缓存。
- prompt 参数定义来自 `prompt.arguments()`，不手写推测。

## 修改检查清单

- 是否改变 prompt 自动注入边界？
- 是否新增必填参数或改变错误码？
- 是否改变 arguments 归一化？
- 是否让缺失目录返回空成功？
- 是否改变 runtime ACTIVE / INACTIVE 判定？
- 是否改变能力检查时机？

## 相关文档

- `docs/architecture/mcp-tool-runtime.md`
- `docs/reference/api-catalog.md`
- `docs/reference/deferred-tool-discovery-contract.md`
