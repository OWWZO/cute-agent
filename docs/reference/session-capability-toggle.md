---
title: 会话级 Skill / MCP 能力开关
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: session capability diff + skill/mcp toggles
source_zread:
supersedes:
superseded_by:
---

# 会话级 Skill / MCP 能力开关

## 它解决什么问题

本文说明某个 session 如何在全局 Skill / MCP 能力上做差集开关，以及这个差集如何进入 Agent 运行时。

## 适用范围

- session 级启用/禁用 Skill 和 MCP。
- 前端能力开关展示与提交。
- 运行时工具集合装配前的能力裁剪。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionCapabilityController.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/SessionCapabilityRepository.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java`
  - `ui/src/services/sessionCapability.ts`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/mcp/SessionCapabilityServiceMcpTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/capability/SessionCapabilityServiceNormalizationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityServiceNullOverrideTest.java`

## 字段 / 契约来源

会话能力配置保存的是相对全局 catalog 的差集，而不是全量能力列表。前端通过 `ui/src/services/sessionCapability.ts` 读取和提交，后端通过 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionCapabilityController.java` 暴露接口，领域服务负责归一化和差集计算。

`PrepareAgentContextAssembly` 在装配 Agent 上下文时读取能力差集，再影响最终工具集合。

## 默认值与不变量

- 空差集表示沿用全局默认能力，不表示禁用全部。
- 能力开关应按 session 隔离。
- 配置读取有短缓存，缓存失效必须可控。
- 仓库或配置异常时 fail-closed 或回落到安全默认，不能扩大权限。
- 禁用 MCP 不能通过直接 ToolCall 绕过。

## 修改检查清单

- 是否改变差集语义？
- 是否影响缓存时长或刷新？
- 是否影响工具装配？
- 是否补归一化和 null override 测试？
- 前端提交字段是否同步？
