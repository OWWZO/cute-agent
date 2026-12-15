---
title: MCP 冷却探测调度器契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: mcp cooldown state + scheduled recovery probe lifecycle
source_zread:
supersedes:
superseded_by:
---

# MCP 冷却探测调度器契约

## 它解决什么问题

MCP 总览写到失败服务会进入冷却或探测，但没有说明调度器如何保证同一服务只有一个待执行任务、重复调度如何处理、异常任务如何吞掉、关闭时如何清理。这些规则决定“故障 MCP 为什么恢复或不恢复”，适合独立排障。

## 适用范围

- `McpCooldownManager` 的单服务冷却状态。
- `McpCooldownProbeScheduler` 的单任务调度与生命周期。
- `McpRegistry` 在冷却到期后重新创建 runtime 的恢复行为。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpCooldownProbeScheduler.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpCooldownManager.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
- 保护测试：
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpCooldownProbeSchedulerTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryCooldownProbeTest.java`

## 冷却状态

`McpCooldownManager` 按 `mcpId` 保存 `CooldownState(reasonCode, reason, retryAt)`：

- 冷却只影响故障服务，不阻断本地工具或其它 MCP。
- `markFailure` 的 `cooldownSeconds` 为空或负数时按 `60` 秒处理；`0` 表示不进入冷却。
- `reasonCode` 缺省 `CONNECT_FAILED`，`reason` 缺省空串。
- `state(mcpId)` 在 `retryAt` 已到时移除状态并返回 `null`，表示冷却到期。
- `clear(mcpId)` 显式清除状态。

## 调度器规则

- 调度器是单线程守护线程池，线程名 `mcp-cooldown-probe`。
- `schedule(mcpId, retryAt, probe)` 计算 `max(0, retryAt - now)` 作为延迟。
- 同一个 `mcpId` 只保留一个 `ScheduledFuture`；重复调度会取消尚未执行的旧任务。
- 任务执行前先从 `probes` 移除自己，避免重复清理。
- `probe.run()` 抛出 `RuntimeException` 时只写 warn 日志，不会打断线程池。
- `cancel(mcpId)` 移除并取消未完成的探测任务。
- `close()` 置 closed、取消所有未完成任务、清空 map，并 `shutdownNow`。

## 注册中心恢复语义

- 被动预热（`reload()`、缓存缺失触发的 `ensureMcpsLoaded()`）遇到仍在冷却期的服务直接跳过，不重连、不重新调度，避免每次 Agent 派发或工具列表刷新都重连故障服务。
- 成功探测：只刷新当前故障服务，清除该服务冷却状态，runtime 状态回到 `ACTIVE`，不重建其它 MCP。
- 失败探测：重新标记冷却并安排下一个单服务探测；测试确认同一时刻仍只有一个待执行任务。

## 关键不变量

- 同一 `mcpId` 同时最多一个待执行探测。
- 重复调度必须取消旧任务。
- 探测异常不能泄漏并终止调度线程。
- 关闭时必须清理所有 pending 任务。
- 探测成功只影响目标服务。
- 冷却中的服务只能由到期探测主动重试，不能被被动预热反复重连。

## 修改检查清单

- 是否改变冷却默认值或到期判断？
- 是否改变单任务 map 或取消语义？
- 是否改变异常吞噬和日志？
- 是否改变 close 清理？
- 是否同步两个 MCP 冷却测试？

## 相关文档

- `docs/architecture/mcp-tool-runtime.md`
- `docs/reference/mcp-prompt-and-completion-contract.md`
- `docs/guides/runbooks/mcp-timeout.md`
