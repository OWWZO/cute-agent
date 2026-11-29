---
title: 排障：模型上下文协议超时
type: runbook
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + infrastructure + cute-tool
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 排障：模型上下文协议超时

## 症状

工具列表为空、工具调用卡住、MCP 客户端反复重连，或调用返回超时 / cooldown。

## 先检查哪里

1. MCP 配置是否存在且启用。
2. `clientScope` 是 `SHARED`、`PER_REQUEST` 还是 `CUSTOM`。
3. ToolSearch / ToolDescribe 是否能发现工具。
4. MCP Registry 是否进入 cooldown。
5. 外部 MCP 服务进程是否可访问。
6. 调用是否产生 `InputRequiredResult`，但被当成普通超时。

## 常见原因

- 配置缺失或端点错误。
- 外部服务未启动。
- 工具发现成功但调用阶段阻塞。
- 会话级能力裁剪把工具隐藏。
- HITL 输入请求没有进入续跑链路。

## 对应代码入口

- `McpRegistry`
- `McpClientScopeResolver`
- `ToolSearch` / `ToolDescribe` / `ToolCall`
- `McpRegistryInputRequiredTest`

## 验证方式

- 分开验证配置、连接、发现、调用四个阶段。
- 检查 Registry 日志中的 cooldown 和重试原因。
- 对 `InputRequiredResult` 走 HITL 路径验证。

## 回滚或降级方式

- 停用有问题的 MCP 配置，不影响内置工具。
- 不把超时工具伪装成成功。
- 恢复后再重新做工具发现。

## 相关文档

- `docs/reference/tools-and-subagents.md`
- `docs/reference/protocol-contracts.md`
- `docs/zread/2026-11-29-111909/16-gong-ju-fa-xian-yu-mcp-ji-cheng.md`
