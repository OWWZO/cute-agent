---
title: 工作记忆装载链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: case + domain + infrastructure + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 工作记忆装载链路

## 它解决什么问题

说明下一轮请求如何读到上一轮有效上下文，以及压缩为什么只替换投影、不改写历史事实。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/WorkingMemoryHydration.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`
- 关键数据表 / 事件字段：`ai_agent_working_memory_turn`、`ai_agent_working_memory_message`、
  `ai_agent_working_memory_compaction`、`memoryScope`、`resumeRequestId`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/WorkingMemoryHydrationTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryIntegrationTest.java`
- 已知漂移：`docs/architecture/runtime/c-working-memory-hydrate.*` 图表冻结在旧 commit；正文优先。

## 结论

working memory 是“下一轮 prompt 该带什么”的投影表，不是历史回放本体。hydrate 优先读投影，
必要时回退 Ledger 事实；压缩只替换投影，不改写 Ledger。scope 隔离是正确性要求，不是性能优化。

## 当前系统怎么做

```text
上一轮结束
  → persistTurn
  → working_memory_* 投影表

下一轮开始
  → WorkingMemoryHydration.enrich
  → AgentExecutionCommand.workingMemoryMessages
  → AgentContext
  → BaseAgent.run
```

## 模块边界

- `working_memory_*` 是 prompt 投影。
- Ledger 是历史事实源。
- 压缩只替换投影，不改写 Ledger。
- 子 Agent 使用独立 memory scope，不继承父工作记忆。

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| hydrate 入口 | `WorkingMemoryHydration.java` | `enrich()` 写入 `AgentExecutionCommand.workingMemoryMessages` |
| 装配上下文 | `PrepareAgentContextAssembly.java` | 把 hydrate 结果放进 `AgentContext` |
| 投影生成 | `WorkingMemoryProjector.java` | run 完成后生成 turn / message 投影 |
| 压缩 | `WorkingMemoryCompactor.java` | 压缩 projection，不改写 Ledger |
| scope | `AgentContext.java` | `resolveMemoryScope()` 决定 `main` 或 `sub:<agentId>` |

## 主流程图

```text
上一轮结束
  → WorkingMemoryProjector 写 projection
  → 可选 WorkingMemoryCompactor 压缩 projection

下一轮开始
  → WorkingMemoryHydration.enrich
  → AgentExecutionCommand.workingMemoryMessages
  → PrepareAgentContextAssembly
  → AgentContext
  → BaseAgent.run
```

## 状态机

| 状态 | 进入条件 | 退出条件 | 事实含义 |
|---|---|---|---|
| `BUILDING` | run 完成开始投影 | projection 写完 | 尚未作为下一轮 hydrate 主来源 |
| `READY` | 投影完成 | 被下一轮读取或被压缩 | 可作为 prompt 上下文 |
| `INVALID` | 投影失效 | 回退 Ledger 或重建 | 不参与 hydrate |
| `COMPACTED` | 压缩完成 | 被后续轮次读取 | 只改 projection |

## 数据表 / 事件字段

- `ai_agent_working_memory_turn.turnSeq`：轮次序。
- `ai_agent_working_memory_message.originMessageKey` / `seqNo` / `role` / `content`：消息投影。
- `ai_agent_working_memory_compaction`：压缩记录。
- `memoryScope`：`main` 或 `sub:<agentId>`，不得混用。
- `resumeRequestId`：HITL resume 只装载对应断点上下文。

## 关键分支

1. 普通新轮：按 scope 读取 Ready 投影。
2. HITL resume：按 `resumeRequestId` 装载断点上下文。
3. 子 Agent：使用 `sub:<agentId>` scope，不继承父记忆。
4. 压缩触发：只压缩 projection，不改写 Ledger。
5. 投影缺失：回退 Ledger 事实，不凭空生成上下文。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 父子记忆串用 | 子 Agent 看到父上下文 | 检查 `memoryScope` |
| resume 分支错配 | 续跑装载普通轮记忆 | 检查 `resumeRequestId` 映射 |
| 压缩污染事实 | Ledger 内容被改写 | 检查 projector / compactor 边界 |
| 刷新后从投影做完整回放 | 历史缺事件 | 回放只读 Ledger |

## 保护测试

- `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/WorkingMemoryHydrationTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryIntegrationTest.java`

## 排障入口

- 数据模型：读 [`../data-model.md`](../data-model.md)。
- 运行时状态所有权：读 [`README.md`](README.md)。
- 续跑：读 [`hitl-resume.md`](hitl-resume.md)。

## 关键不变量

1. 刷新前不读 working_memory 做完整回放。
2. HITL resume 只装载对应断点上下文。
3. 压缩不能破坏工具协议和审计轨迹。
4. `main` 与 `sub:<agentId>` scope 不得混用。

## 相关文档

- `docs/architecture/data-model.md`
- `docs/architecture/runtime/README.md`
- `docs/zread/2026-11-29-111909/12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md`
