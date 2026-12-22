---
title: 子 Agent 运行时不变量
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: working-tree
scope: subagent tree + concurrency + context + tool scope
source_zread:
supersedes:
superseded_by:
---

# 子 Agent 运行时不变量

## 它解决什么问题

本文把子 Agent 的硬上限、并发、取消链、上下文隔离、工具 fail-closed 规则集中成一张总表。它是 `runtime/subagent-spawn.md` 的不变量层补充。

## 当前系统怎么做

子 Agent 树由 `SubAgentTreeLimits` 约束：树深 2、同树同时存活 10、收尾轮 5。累计创建数与直系子节点数不再作为配额；代码注释明确保留的硬上限刻意不配置化，避免运行期放宽造成资源失控。

并发由 `SubAgentConcurrencyGate` 控制：全局并发 4，获取超时 30 秒；同一线程上的父、子、孙嵌套复用最外层许可，避免等待环。

上下文由 `SubAgentContextFactory` 构造：run 级控制面独立，父取消链透传，会话级 Todo / 后台任务共享；清空 OpenUI 已加载标记，子 Agent 跳过长期记忆。

## 模块边界

- `runtime/subagent/SubAgentTreeLimits.java`：树规模硬上限。
- `runtime/subagent/SubAgentConcurrencyGate.java`：并发许可。
- `runtime/subagent/SubAgentContextFactory.java`：上下文构造。
- `runtime/subagent/SubAgentToolFilter.java`：工具过滤。
- `runtime/subagent/SubAgentSessionToolScope.java`：老会话工具 scope 解析。
- `runtime/inbox/SessionInboxItem.java`、`runtime/tasklist/RuntimeBackgroundTaskRegistry.java`：inbox 与后台任务。

## 关键不变量

- 树深、同树同时存活数量、收尾轮数是硬上限。
- 累计创建数和直系子节点数不是配额；派发只受同时存活、树深和并发许可约束。
- 并发许可不能形成父子等待环。
- 父 run 取消必须传到子 Agent。
- 子 Agent 不继承长期记忆自动加载。
- 子 Agent 禁用进入/退出 PlanMode、AskUser、DesktopControl、记忆写入、session_search。
- `agent` 工具描述中的 profile 工具清单与子 Agent 实际工具池共用同一策略：强制剔除 `enter_plan_mode` / `exit_plan_mode`，不展示也不装配。
- 达到深度上限后移除派发工具，防止继续分裂。
- `UNRESOLVABLE` 的 session tool scope 必须 fail-closed，不能因定义被删而扩大权限。
- 子事件必须按 parentToolUseId / toolCallId 精确挂载。
- artifact 归属要保留根 session lineage。
- 后台 `agent` 只有等子会话落库、身份绑定并广播 `subagent_start` 后才返回 `async_launched`；后台 ACK 即父工具调用完成，终态由任务表/Inbox/SSE 独立承载。
- 不创建临时 Agent 产物目录或 `metadata.json` / `output.txt` / `task.output`；模型面不暴露 `outputFile` / `canReadOutputFile`。

## 已知偏差

- 这里讲的是 Agent 树，不是 OS 进程树；项目当前没有把 PlanMode 实现成 `ProcessBuilder` / `subprocess`。
- 一些历史计划写了更大的树或动态配置方案，当前以这些硬编码类和测试为准。

## 相关决策

- 宁可硬编码上限，也不给运行时配置放宽入口。
- 子 Agent 默认最小权限，工具按白名单逐项放行。
- 取消和权限都 fail-closed。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentTreeLimits.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentConcurrencyGate.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentToolFilter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentSessionToolScope.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SubAgentTreeQuotaTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentControlIsolationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentResumeHardeningTest.java`
- 修改检查清单：
  - 是否改变任一硬上限？
  - 是否改变取消链或并发许可？
  - 是否扩大子 Agent 工具范围？
  - 是否让 `UNRESOLVABLE` 变成放行？
  - 是否影响父子事件挂载或 artifact lineage？
