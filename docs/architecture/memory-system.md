---
title: 记忆系统架构
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: working memory + session memory + long-term memory + compaction
source_zread:
supersedes:
superseded_by:
---

# 记忆系统架构

## 它解决什么问题

本文说明项目里“记忆”分成四层：当前请求上下文、session working memory、压缩后的 session memory、长期记忆 LTM。它们不是同一个东西，也不能互相替代。LTM 的策展 store、flush 与后台 review 细节见 [`ltm-curated-memory-and-forks.md`](ltm-curated-memory-and-forks.md)。

## 当前系统怎么做

运行时最短期的上下文由 `AgentContext.messages` 承载。接近预算时，`WorkingMemoryCompactor` 负责估算 token、microcompact、完整压缩、保留 head/tail、保护工具调用对、生成 handoff summary。

session 级工作记忆由 `SessionWorkingMemoryServiceImpl` 负责装载 ready messages、持久化 turn、替换 ready projection。`SessionContextMemoryServiceImpl` 从 ledger 构建历史对话和需要注入的 working messages。`WorkingMemorySessionSearchService` 提供 `session_search` 能力。

长期记忆通过 `MemoryProvider` 抽象接入。`memory.ltm.enabled` 默认 true，`provider: none` 只表示不启用远程 provider；`LtmAutoConfiguration` 仍会装配 `BuiltinMemoryProvider` 和策展 store，因此内置长期记忆是当前主链路的一部分。OpenViking / Holographic 是可选附加 provider。

`SessionContextCompactionServiceImpl` 是大型上下文压缩编排层，定义了 `full-llm`、`local-fallback`、`abort-unchanged`、`drop-oldest` 等策略，并区分启动前压缩和运行中压缩。

## 模块边界

- `Cute-agent-domain/.../agent/memory/WorkingMemoryCompactor.java`：纯领域压缩算法。
- `Cute-agent-infrastructure/.../cute/service/impl/SessionWorkingMemoryServiceImpl.java`：session turn 持久化与 ready projection。
- `Cute-agent-infrastructure/.../cute/service/impl/SessionContextMemoryServiceImpl.java`：从 ledger 构建历史上下文。
- `Cute-agent-infrastructure/.../cute/service/impl/SessionContextCompactionServiceImpl.java`：压缩策略编排。
- `Cute-agent-infrastructure/.../memory/WorkingMemorySessionSearchService.java`：session search。
- `Cute-agent-infrastructure/.../memory/openviking/`、`holographic/`：可选长期记忆 provider。

## 主调用链

1. 请求进入主 Agent，装配当前上下文。
2. `SessionWorkingMemoryServiceImpl.loadReadyMessages` 读取已经 ready 的历史消息。
3. `SessionContextMemoryServiceImpl.hydrateWorkingMessages` 从 ledger / summary 补充必要上下文。
4. 若预算接近上限，`SessionContextCompactionServiceImpl.applyIfNeeded` 决定压缩策略。
5. `WorkingMemoryCompactor` 执行 token 估算、窗口切分、头尾保留、工具对保护、summary 合并。
6. 运行中如果再次超限，走 `applyIfNeededMidRun`。
7. 一轮结束由 `persistTurn` 写入 working memory turn，后续请求才能复用。
8. 如果启用了长期记忆 provider，再由 provider 做 prefetch、syncTurn、session switch 处理。

## 数据流 / 状态流

记忆数据的生命周期是：

- 当前消息列表：请求内有效，最先被压缩。
- ready projection：session 级可复用上下文。
- turn 持久化：请求结束后落库。
- compact summary：替代中段消息的压缩摘要。
- LTM：跨 session 或更长期语义记忆；内置策展 store 默认启用，远程 provider 默认关闭。

关键边界是 session scope 和 LTM owner。子 Agent、父子 session、切换 session 时都必须重新确认 owner，不能把父 session 的记忆误注入子 session。

## 关键不变量

- 工具调用与工具结果不能被压缩边界拆开。
- head/tail 必须保留最近用户意图和必要系统/工具协议。
- 本地 fallback summary 在 LLM 压缩失败时必须可用。
- 可选远程 provider 不可用时主链路不受影响；内置策展 store 缺失 DAO 时会降级为内存 store，但不能再声称写入 MySQL。
- session_search 只能召回同一 session / 授权范围内内容。
- 子 Agent 记忆必须按 child session 和 owner 隔离。

## 已知偏差

- `architecture/runtime/working-memory-hydrate.md` 讲的是一次请求中的 hydration 流程；本文讲完整记忆系统，两者应交叉阅读。
- `memory.ltm.provider: none` 是当前常见配置，因此 OpenViking / Holographic 不应被当作默认主链路；默认主链路是 `BuiltinMemoryProvider`。
- 压缩行为大量依赖测试固化，尤其是工具对保护、head/tail 保留、失败降级。

## 相关决策

- 压缩算法放在 domain，provider 适配放在 infrastructure。
- 长期记忆以 provider 抽象隔离远程服务，但内置策展 store 是默认实现。
- 压缩优先保协议完整性，其次才追求更高压缩率。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextMemoryServiceImpl.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/WorkingMemorySessionSearchService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/openviking/OpenVikingMemoryProvider.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/holographic/HolographicMemoryProvider.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkingMemoryCompactorTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextCompactionOutcomeTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/memory/WorkingMemorySessionSearchTermBatchTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/security/LtmOwnerResolverSecurityTest.java`
- 修改检查清单：
  - 是否改变 token 估算或压缩窗口边界？
  - 是否拆分了 tool_call / tool_result？
  - 是否影响 session 之间或父子 Agent 之间的记忆隔离？
  - 是否保持 provider 不可用时主链路可运行？
  - 是否更新压缩结果相关测试？
