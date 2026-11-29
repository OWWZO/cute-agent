---
title: 推理行动运行时循环
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + case
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 推理行动运行时循环

## 它解决什么问题

说明一次 Agent 回合如何从“模型提出意图”走到“系统兑现意图”，再把结果回填给下一轮模型。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/PrepareAgentContextNode.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RunReactLoopNode.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- 关键数据表 / 事件字段：`ai_agent_dialogue_run.status`、`ai_agent_llm_invocation.invocation_seq`、
  `ai_agent_tool_invocation.tool_call_id`、HITL 让出异常、`waitingUserInput`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReactTruncatedToolCallTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineLedgerTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
- 已知漂移：旧架构文档写 `ReactAgentExecuteStrategy`；当前代码已合并为 `AgentExecuteStrategy`。

## 结论

ReAct 主循环不是单独一个类，而是“应用层生命周期 + 领域层节点树 + Agent 内核 + 工具管线”四层协作。
应用层负责 hydrate、注册 run、写终态；领域层节点树按 Prepare → Run → Close / Failed 路由；
内核只负责 `think()` / `act()`；工具管线负责兑现调用并回填 observation。

## 当前系统怎么做

当前入口是 `AgentExecuteStrategy.execute()`：按 `AgentType` 选 ReAct 或 PlanSolve 树，先 hydrate 工作记忆，
再 `begin()` / `bindStream()`，最后调用节点树。ReAct 树由 `DefaultReactAgentExecuteStrategyFactory` 暴露，
 Prepare → Run → Close / Failed。`RunReactLoopNode` 创建 `ReactImplAgent`，调用 `run()`，
再把最终结果交给 `ReactFinalAnswerResolver`，让出类异常则走对应的 `*YieldService`。

```text
GptQueryApplicationService
  → AgentDispatchService.dispatch
  → AgentExecuteStrategy.execute
      → WorkingMemoryHydration.enrich
      → ActiveAgentRunRegistry.begin / bindStream
  → RunReactLoopNode
      → ReactImplAgent
  → BaseAgent.run
      → think()
      → act()
          → ToolExecutionPipeline
      → 下一轮或终态
  → CloseTurnNode / FailedTurnNode
```

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| 应用层统一生命周期 | `Cute-agent-case/.../execute/AgentExecuteStrategy.java` | `execute()` 内先 hydrate，再注册 run，异常路径写 `STOPPED` / `FAILED` |
| ReAct 树入口 | `Cute-agent-domain/.../react/step/factory/DefaultReactAgentExecuteStrategyFactory.java` | `armoryStrategyHandler()` 返回 Prepare 节点，`DynamicContext` 只携带 printer / context / executor / finalAnswer / waitingUserInput |
| 让出信号分派 | `Cute-agent-domain/.../react/step/RunReactLoopNode.java` | 捕获 `UserInputRequiredException`、`DesktopControlRequiredException`、`PlanApprovalRequiredException` |
| 循环骨架 | `Cute-agent-domain/.../runtime/agent/BaseAgent.java` | `run()` 执行 think / act 循环，维护 steps 与 memory |
| 工具执行 | `Cute-agent-domain/.../runtime/agent/ToolExecutionPipeline.java` | 把模型 tool call 转成工具执行、观测回填与 ledger 记录 |

## 主流程图

```text
提交请求
  ↓
选执行树（ReAct / PlanSolve）
  ↓
hydrate 工作记忆
  ↓
注册 active run + 绑定 stream
  ↓
PrepareAgentContextNode 装配 AgentContext
  ↓
RunReactLoopNode 创建 ReactImplAgent
  ↓
BaseAgent.run：think → act → 回填 observation
  ↓
正常终态 → CloseTurnNode
让出 → 对应 YieldService → 跳过 Close
异常 → FailedTurnNode → 应用层写 FAILED / STOPPED
```

## 状态机

| 状态 | 进入条件 | 退出条件 | 写入事实 |
|---|---|---|---|
| `RUNNING` | run 初始化完成 | 成功 / 失败 / 停止 / 等待输入 | `ai_agent_dialogue_run.status=RUNNING` |
| `SUCCESS` | 正常 close | 终态 | `final_summary_text` |
| `FAILED` | 未取消且抛异常 | 终态 | `error_code`，ReAct 默认 `REACT_EXECUTE_ERROR` |
| `STOPPED` | 用户取消优先判定 | 终态 | `error_code=USER_STOP` |
| `WAITING_INPUT` | 三类让出异常 | 用户决策后续跑 | 让出断点，不写 SUCCESS |

## 数据表 / 事件字段

- `ai_agent_dialogue_run.status`：运行终态；终态写入必须幂等。
- `ai_agent_llm_invocation.invocation_seq`：run 内 LLM 调用序号。
- `ai_agent_tool_invocation.tool_call_id`：模型工具调用与执行事实的关联键。
- `waitingUserInput`：节点树内部标记；为 true 时跳过 Close，避免把让出误写成成功。

## 关键分支

1. 未识别 `AgentType`：统一回退 ReAct。
2. `LLM think failed`：先走 `ReactTurnCloseSupport.closeFailedTurn()`，再进入失败终态。
3. HITL 让出：AskUser / DesktopControl / PlanApproval 各有独立让出服务，但都设置 `waitingUserInput`。
4. 用户取消：取消优先于系统失败，先判 `isRunCancelled()`。
5. 输出截断：必须转成可恢复信号，不能伪装成正常工具结果。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 上下文未装配就进入 Run | `agentContext is null` | 检查 Prepare 节点是否执行 |
| 动态上下文串轮 | 上轮 executor / context 泄漏 | `DynamicContext` 每次 execute 新建 |
| 工具调用截断 | observation 不完整 | 查 `ReactTruncatedToolCallTest` 与管线恢复逻辑 |
| HITL 被写成 FAILED | 让出异常冒泡到应用层 | 检查三类 yield service 与 `waitingUserInput` |
| 终态重复回写 | session 计数重复增加 | 依赖 `updateRunFinish` 的终态守卫 |

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReactTruncatedToolCallTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineLedgerTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`

## 排障入口

- 请求没有进入执行：先读 [`request-flow.md`](../request-flow.md)。
- 等待用户输入后续跑失败：读 [`hitl-resume.md`](hitl-resume.md)。
- 工具结果未落账本：读 [`ledger-write.md`](ledger-write.md)。

## 关键不变量

1. `think()` 只产生意图，不直接执行外部副作用。
2. `act()` 负责兑现工具调用，并把 observation 回填上下文。
3. HITL 让出不是失败，而是 `WAITING_INPUT` 或对应 continuation 断点。
4. 输出截断要转成可恢复信号，不能伪装成正常工具结果。

## 已知偏差

`RunReactLoopNode` 当前位于 `domain/agent/service/execute/react`，属于“延期区仍承载主链路”的结构性技术债。
旧文档中的 `ReactAgentExecuteStrategy` 已不存在，当前统一入口是 `Cute-agent-case/.../execute/AgentExecuteStrategy.java`。

## 相关文档

- `docs/architecture/runtime/README.md`
- `docs/reference/tools-and-subagents.md`
- `docs/zread/2026-11-29-111909/10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md`
