---
title: 内置策展长期记忆与后台 Fork
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: curated LTM + flush + background review + fork execution ledger
source_zread:
supersedes:
superseded_by:
---

# 内置策展长期记忆与后台 Fork

## 它解决什么问题

说明当前默认启用的内置长期记忆（LTM）如何初始化、检索、同步，以及压缩前 flush 和周期性后台 review 如何 fork 一个受约束的 Agent 来更新策展记忆。

## 当前系统怎么做

`LtmAutoConfiguration` 在 `memory.ltm.enabled=true` 时装配 LTM，默认值是启用。`LtmProperties` 默认 `provider=none`，但仍会把 `BuiltinMemoryProvider` 作为主 provider 加入 `LtmManager`；OpenViking / Holographic 只是可选附加 provider。

请求启动时，`LtmRuntimeBootstrap` 解析 owner、初始化所有 provider，并把 prefetch 结果写入 `AgentContext.ltmMemoryContext`。身份缺失或 `skipMemory` 时 fail-closed，不注入 LTM 上下文。

成功回合结束时，`LtmTurnSyncSupport` 对所有 provider 做 sync 和 queued prefetch，并在满足条件时调度后台 review。子 Agent、禁用副作用、无身份来源的回合不进入共享 LTM。

长期事实存到 `CuratedMemoryStore`，默认实现是 `MyBatisCuratedMemoryStore`，落 `ai_agent_ltm_curated_entry`。flush 与 background review 的执行记录落到 `ai_agent_ltm_fork_execution`。

## 模块边界

- `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmAutoConfiguration.java`
- `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmProperties.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmRuntimeBootstrap.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BuiltinMemoryProvider.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MemoryFlushServiceImpl.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BackgroundReviewServiceImpl.java`
- `Cute-agent-app/src/main/resources/db/schema.sql`

## 主调用链

1. AgentContext 就绪后，`LtmRuntimeBootstrap.bootstrap` 解析 owner。
2. `LtmManager.initializeAll` 初始化 provider；`prefetchAll` 生成 system prompt 围栏。
3. 用户回合成功后，`LtmTurnSyncSupport.syncSuccessfulTurn` 同步 material 与 messages。
4. 压缩前，`MemoryFlushServiceImpl` 按 minTurns 判断是否 fork。
5. flush fork 使用父 system/tools 和消息窗口，把结果写入 curated store。
6. 周期性 review 由 `BackgroundReviewServiceImpl` 在有界虚拟线程池执行。
7. fork 的开始、跳过、成功、失败、超时和写入数量都记录到 fork execution 表。

## 数据流 / 状态流

用户事实和会话窗口先进入 provider sync；压缩前与周期 review 再把材料交给 fork Agent。fork 不直接改写主会话消息，只写 curated memory，并通过执行表留下审计轨迹。

owner 可能来自用户身份、ERP 或 session；解析失败时写入路径必须跳过，避免把内容写到匿名共享 owner。子 Agent 的 `skipMemory` 保证它不会污染父用户 LTM。

## 关键不变量

- `memory.ltm.enabled` 默认 true；`provider=none` 不代表 LTM 关闭。
- `BuiltinMemoryProvider` 始终存在，OpenViking / Holographic 是附加项。
- owner 为空时不 prefetch、不同步、不调度 review。
- 子 Agent 和禁用副作用的上下文完全跳过 LTM 生命周期。
- flush 与 review fork 必须保持父 system prompt 和 tools 对齐。
- fork 自身不允许再次调度 fork，requestId 带 `-flush` / `-bg-review` 会被过滤。
- 后台 review 每 session 只允许一个 in-flight fork，队列满时记 skip，不阻塞主链路。
- 消息快照排除 `modelOnly`，避免后台任务通知进入长期记忆。

## 已知偏差

- `docs/architecture/memory-system.md` 早期把“provider=none”表述为“长期记忆默认关闭”，这已经不符合当前代码；本文是当前真相源。
- `LtmProperties.backgroundReview.materialMaxChars` 仍保留兼容字段，但当前配置入口主要使用 nudgeInterval、timeout 和 maxSteps。

## 相关决策

- 策展 store 与 fork 执行表分离：前者服务 prompt，后者服务审计和问题定位。
- 后台 review 使用有界虚拟线程池，避免周期任务无限增长。
- fork 以父 system/tools 对齐，避免用另一套 prompt 写出不属于父 Agent 的记忆。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmAutoConfiguration.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmProperties.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmRuntimeBootstrap.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BuiltinMemoryProvider.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MemoryFlushServiceImpl.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BackgroundReviewServiceImpl.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/security/LtmOwnerResolverSecurityTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`
- 修改检查清单：
  - 是否改变 `memory.ltm.enabled` 默认值？
  - 是否让 `provider=none` 跳过 BuiltinMemoryProvider？
  - 是否改变 owner 解析或 fail-closed 行为？
  - 是否改变 fork 的 system/tools parity？
  - 是否同步更新执行表字段？
