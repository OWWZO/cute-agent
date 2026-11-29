---
title: 双协议失败即关闭
type: decision
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + infrastructure + specs/031
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 双协议失败即关闭

- ADR 编号：`0003`
- 决策状态：`accepted`
- 复审日期：`2026-11-29`

## 背景

系统同时支持 Chat Completions 与 Responses。Responses 需要保存隐藏续接状态，错误回传可能造成协议串线或模型状态污染。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/CuteRuntimeDependencies.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
  - `db/migrations/20261122_dual_llm_mcp_streaming.sql`
- 关键数据表 / 事件字段：`api_mode`、`provider_state_json`、`clientScope`、`requestState`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientProtocolMigrationTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryInputRequiredTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/client/McpClientScopeResolverTest.java`
- 已知漂移：协议默认值以当前配置与 `specs/031` 共同决定。

## 决策

协议由 API 连接显式选择。Responses 的 `provider_state_json` 只在同协议、同模型、同连接内续接；缺失、损坏、不匹配时 fail closed，不自动降级到 Chat Completions。

## 备选方案

1. 根据模型名猜测协议。
2. 隐藏状态缺失时自动切回 Chat Completions。
3. 跨协议复用 provider state。

## 为什么选它

显式协议避免猜测错误；fail closed 避免把不可信状态带入另一个协议；跨协议隔离防止供应商状态污染。

## 否决了什么，为什么

- 模型名不能可靠代表连接协议。
- 自动降级会掩盖配置错误，并产生不可解释的行为。
- 跨协议复用隐藏状态会破坏续接语义。

## 后果与代价

- 配置错误会更早暴露为失败，而不是静默降级。
- 需要 probe、schema 和迁移共同支撑。
- 排障时要同时看 `api_mode`、probe 结果和 `provider_state_json`。

## 验证证据

- `specs/031-dual-llm-protocol/quickstart.md`
- `Cute-agent-app/src/main/resources/db/migrations/20261123_default_responses_protocol.sql`
- `Cute-agent-app/src/main/resources/db/migrations/20261123_llm_invocation_provider_state.sql`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientProtocolMigrationTest.java`

## 关联代码路径

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/CuteRuntimeDependencies.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLMSettings.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`

## 关联计划

- `specs/031-dual-llm-protocol/quickstart.md`
