---
title: 多智能体协作与后台任务
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
本章聚焦 Cute-agent 中“主 Agent 如何拆派 Worker、子 Agent 如何在独立会话中执行、后台任务如何结算并自动唤醒父会话”这一条运行时主线。为避免陷入实现细节，先提出四个可验证假设：协作模式是普通业务 Agent 与集群协调者的二选一；子 Agent 是协议层真实子会话而非父会话中的临时片段；后台任务是带确认、通知、续跑和终态结算的逻辑任务；数据库 Inbox 是跨 run / 重启恢复的唯一事实源，内存队列只负责即时唤醒提示。下文所有结论均按这些假设逐项对照源码。Sources: [CollaborationMode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/enums/CollaborationMode.java), [SubAgentContextFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java), [SessionInboxPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java)

## 架构总览：从协作模式到后台结算闭环

阅读下图前先约定三条边：实线表示同步调用或对象依赖，虚线表示异步事件或持久化通知；圆形节点是状态或事实源，矩形节点是运行时组件。图中刻意把“后台任务注册表 / Session Inbox / 唤醒适配器”画成独立层，因为这是后台任务能跨 run 回传结果、而不是只在当前 LLM 轮次内阻塞等待的关键。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [SessionInboxPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java)

```mermaid
flowchart LR
    U[用户请求] --> CM{协作模式}
    CM -->|normal| MAIN[业务主 Agent]
    CM -->|cluster| COORD[通用协调者]
    COORD --> CAT[Worker 目录]
    MAIN --> TOOLS[Agent / SendMessage / AgentList / TaskStop]
    COORD --> TOOLS
    TOOLS --> RUNNER[SubAgentRunner]
    RUNNER --> CTX[隔离子 Agent 上下文]
    CTX --> CHILD[(子会话 sub_agentId)]
    TOOLS -->|run_in_background| EXEC[BackgroundSubAgentExecutor]
    EXEC --> REG[(RuntimeBackgroundTaskRegistry)]
    EXEC --> VTH[虚拟线程执行器]
    VTH --> RUNNER
    EXEC --> INBOX[(Session Inbox / DB)]
    EXEC --> UI[background.task.settled 控制帧]
    INBOX --> WAKE[BackgroundTaskWakeAdapter]
    WAKE --> CONT[AutoContinuation 唤醒轮]
    CONT --> DISPATCH[AgentDispatchService]
    REG --> RECON[启动孤儿对账]
```

架构上可以把系统拆成四个闭环：**编排闭环**由协作模式、协调者提示词和 Worker 目录决定谁可以派活；**执行闭环**由 `SubAgentRunner` 在隔离子会话中跑嵌套 ReAct；**后台闭环**由任务注册表、通知入队和自动续跑组成；**恢复闭环**由 Session Inbox 与启动对账器处理进程重启后的孤儿状态。Sources: [PromptAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler.java), [SubAgentRunner.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java), [BackgroundRunReconciler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/reconcile/BackgroundRunReconciler.java)

## 协作模式：normal 与 cluster 的边界

协作模式被建模为互斥的用户可见入口，而不是可任意组合的开关：`normal` 表示由用户选择一个业务 Agent 作为主 Agent，`cluster` 表示由通用协调者接管主会话。迁移脚本将旧的 `deep_think=0/1` 收敛为新字段 `collaboration_mode`，并明确 `cluster` 模式下主 Agent key 应为空，这从数据层确认了“集群模式主 Agent 是协调者而非普通业务 Agent”的语义。Sources: [CollaborationMode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/enums/CollaborationMode.java), [20261121_session_collaboration_mode.sql](db/migrations/20261121_session_collaboration_mode.sql)

提示词装配进一步区分角色：协调者获得 `core + coordinator + workerCatalog`，普通 Agent 获得 `core + agentRole`；Worker 目录只暴露 `agentType` 与适用场景，不携带完整领域提示词，避免协调者上下文被大量 Worker 细节污染。Sources: [PromptAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler.java), [PromptAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler.java)

集群模式的编排策略不是“把所有事情都委派出去”，而是显式规模门控：单点澄清、一两次检索、短答和进度汇报由协调者自己做；多个独立数据源、长检索、复杂分析、多步代码修改、正式文档交付才派 Worker。提示词还规定后台结果自动回传、禁止轮询、Worker 看不到用户对话、prompt 必须自包含，并区分“只读可并行”与“写同一交付物需串行等结果”的边界。Sources: [PlanSolvePrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java)

| 维度 | normal | cluster |
|---|---|---|
| 主会话控制者 | 用户选择的业务 Agent | 通用协调者 |
| 提示词底座 | `core + agentRole` | `core + coordinator + workerCatalog` |
| 适合任务 | 单一职责、边界清晰的任务 | 多主题、多数据源、并行检索/分析/交付 |
| 协调风险 | 低，委派是补充能力 | 高，需要遵守规模门控、路径交接和结果综合 |
| 数据约束 | `main_agent_key` 指向业务 Agent | `main_agent_key` 应为空 |

上述对比来自枚举、提示词装配和迁移 SQL 的共同约束；尤其在 `cluster` 模式下，协调者应把 Worker 结果视为内部信号，而不是对话参与者，最终只向用户输出结论和交付物引用。Sources: [CollaborationMode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/enums/CollaborationMode.java), [20261121_session_collaboration_mode.sql](db/migrations/20261121_session_collaboration_mode.sql), [PlanSolvePrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java)

## 派发与控制工具：Agent、SendMessage、AgentList、TaskStop

`Agent` 工具只负责创建新 Worker：`resume_agent_id` 已被移除，续跑统一交给 `SendMessage`；默认同步阻塞，`run_in_background=true` 时立即返回 `agentId`。工具描述同时把工作区写入边界写进参数说明——并发派发会写文件的子 Agent 时，prompt 必须声明工作目录、只读目录、交付文件和禁止事项，并要求写入路径互不重叠。Sources: [AgentDispatchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java), [AgentDispatchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java)

执行入口在父线程捕获 `parentToolUseId`，因为 `ThreadLocal` 不会自动传递给后台线程；异步派发若不显式传递，子事件会丢失父工具卡片关联并泄漏到主时间线。同步路径直接调用 `SubAgentRunner.run`，后台路径交给 `BackgroundSubAgentExecutor.submit`，随后用 `SubAgentObservationBuilder` 将结果压缩成父 Agent 可见 observation。Sources: [AgentDispatchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java)

| 工具 | 作用 | 关键边界 |
|---|---|---|
| `Agent` | 创建新子 Agent | 可同步或 `run_in_background`；不负责续跑 |
| `SendMessage` | 运行中注入指导，终态后唤醒同一 agentId | 只允许直接子 Agent；WAITING 状态写 Session Inbox |
| `AgentList` | 查询直接子 Agent 摘要 | 只读、不列孙级、不唤醒、不停止 |
| `TaskStop` | 停止运行中后台子 Agent | 默认只停目标，`recursive=true` 才停子树 |

工具边界的设计意图是让模型只有一种稳定句柄 `agentId`，而不是同时理解 taskId、runId 和 childSessionId；后台 ACK 明确不暴露 task_id，只返回 `agentId`、`childSessionId`、状态、描述与操作提示。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [SendMessageTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java)

`SendMessage` 的目标解析先按 `agentId` 找本会话最近一次后台任务，再检查所有权：非直接子 Agent 会返回 `not_owned`，并提示先唤醒其直接父 Agent 转发。运行中目标通过 `SessionAgentMailboxHub` 注入指导；邮箱已关闭但仍 running 时软失败要求重试，邮箱关闭且任务已终态时则回退为后台续跑，避免“返回成功但消息静默丢失”。Sources: [SendMessageTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java), [SendMessageTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java)

WAITING 是容易误用的状态：子 Agent 正在等待自己的后台任务，没有活动线程和可用内存邮箱，指导消息必须写入 `SessionInbox`，并调用唤醒端口重新判活。终态目标续跑前会检查子会话 `(childSessionId, main)` 的工作记忆是否存在；没有记忆时直接拒绝，防止凭空创建一个看似“恢复”的新实例。Sources: [SendMessageTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java), [SubAgentRunner.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java)

## 子 Agent 上下文：隔离身份、共享会话控制面

`SubAgentContextFactory` 创建的子上下文不继承主对话记忆：它使用确定性的 `sub_{agentId}` 作为 `sessionId`，创建全新的 `AgentRunState`，用新的 runId、LLM 序号和 toolCallId 映射避免子 Agent 调用污染父 run 计数；同时共享 runtime 依赖、账本写入服务、产物登记和工作区根目录。Sources: [SubAgentContextFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java), [SubAgentContextFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java)

控制面按生命周期拆分：Todo 列表和后台任务注册表是会话级共享，spawn 时用父 sessionKey eager 物化，避免子 `sub_{agentId}` 首次惰性创建后导致父侧查询 miss；取消令牌、turnClosed 和注入队列是 run 级独占，父取消链只读透传，因此用户 `/stop` 能杀到后代，而任务级 `TaskStop` 不会误伤父 run。计划模式状态单独新建，说明 plan mode 只约束主 Agent，不约束 Worker。Sources: [SubAgentContextFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java), [SubAgentContextFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java)

子 Agent 读取状态也被刻意隔离：工作区读取缓存、OpenUI 目录已加载标记、Skill View 已加载标记都不从父上下文继承，否则父 Agent 的 “unchanged / already loaded” 判断会让子 Agent 跳过必要读取。子 Agent 不参与长期记忆，但保留独立 working memory 投影以支持后续 `SendMessage` 唤醒。Sources: [SubAgentContextFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java)

## 后台执行生命周期

下图按一次 `Agent(run_in_background=true)` 展开：从原子占位和配额检查开始，到虚拟线程执行、结果分类、账本结算、通知入队和 UI 控制帧发布结束。理解这张图的关键是区分三个终态路径：`completed / failed / stopped` 会结算并通知，`waiting` 不释放逻辑任务而等待后台依赖，`lost` 主要由启动对账或持久化恢复路径收敛。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)

```mermaid
sequenceDiagram
    participant P as 父 Agent
    participant D as AgentDispatchTool
    participant B as BackgroundSubAgentExecutor
    participant R as TaskRegistry
    participant X as 虚拟线程
    participant S as SubAgentRunner
    participant I as Session Inbox
    participant W as WakeAdapter
    participant U as 前端投影

    P->>D: Agent(run_in_background=true)
    D->>B: submit(parent, prompt, agentId)
    B->>R: tryClaimAgentRun(agentId)
    B->>R: reserveTreeAgent(root, parent, agentId)
    B->>R: registerLocalAgent(...)
    B->>R: bindAgentId / set parent / depth / phase
    B->>X: submit(runner.run)
    B-->>P: ACK: agentId + childSessionId
    X->>S: run isolated child ReAct
    alt completed / failed / stopped
        S-->>X: SubAgentResult
        X->>R: complete / fail / stop
        X->>I: offer BACKGROUND_NOTIFICATION
        X->>W: onBackgroundTaskCompleted
        X->>U: background.task.settled
    else waiting
        S-->>X: result.isWaiting()
        X->>R: markWaiting
        X->>W: onInboxChanged(childSessionId)
    end
```

提交阶段先执行 `tryClaimAgentRun`，再检查 delegation depth 和 tree quota；这一步解决两个并发 `SendMessage` 同时续跑同一 agentId 并共享 childSessionId / working memory 的竞态。配额被拒或注册失败时必须释放已占用的 agentId 与树名额，否则该子 Agent 将永久无法再次唤醒。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [RuntimeBackgroundTaskRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java)

后台执行器使用 `newThreadPerTaskExecutor` 与虚拟线程，因为子 Agent 主要等待 LLM、网络和文件 I/O；业务并发不依赖线程池容量，而由 `SubAgentConcurrencyGate`、树级配额和 `agentId` 占位共同约束。任务行在提交前就写入确定性 `childSessionId` 与 `childRequestId`，因此运行中投影无需等待子会话行真正落库即可携带身份信息。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)

终态结算包含三类副作用：更新 `RuntimeBackgroundTaskRegistry`、写回父工具调用账本、发布 UI 轻量控制帧。后台 ACK 的 observation 带 `run_in_background=true`，账本管线据此不立即写终态；真正完成时再通过 `persistLedgerSettlement` 用 `ToolInvocationFinishRecord` 覆盖工具调用的 status、observation 和 result。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)

通知路径把结果写入 Session Inbox 的 `BACKGROUND_NOTIFICATION`，同时保留进程内 `SessionNotificationHub` 作为即时唤醒提示；数据库负责跨 run 与重启补投，内存队列只负责“现在去看看”。`notified` 标志由异步结果迁移引入，历史终态任务被置为已通知，避免升级后一次性灌入大量旧通知。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [20261103_async_subagent_result.sql](db/migrations/20261103_async_subagent_result.sql), [20261106_session_inbox.sql](db/migrations/20261106_session_inbox.sql)

## 多层级树与配额：如何避免无界委派

首版树限制是硬编码常量：最大委派深度 3、单树累计 Agent 20、单树同时存活 8、单个 Agent 直接子节点 5、后台唤醒收尾轮 5。源码注释明确这些值刻意不做配置项，目的是避免通过配置组合重新制造无界递归或线程饥饿。Sources: [SubAgentTreeLimits.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentTreeLimits.java)

`reserveTreeAgent` 在创建子会话、child ledger run 和后台任务之前原子预占树名额，分别维护 `knownTreeAgents`、`aliveTreeAgents`、`directChildren` 和 `childParents`。同一 agentId 复活只重新占用存活名额，不重复消耗累计名额；父节点迁移时会回滚旧父子关系，保证拒绝配额后状态不残留。Sources: [RuntimeBackgroundTaskRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java)

数据库层用 `ai_agent_background_task` 的扩展列记录 child session、直接父会话、父请求、父工具调用、直接父 Agent、owner Agent、根会话、深度、phase、execution_mode 和 closing_turn_count，并配套 root/status、parent/agent、owner/status、child/status 索引。迁移明确复用逻辑任务表，不新增 transcript 或 logical-run 表，因此历史调查应围绕这一张任务表展开。Sources: [20261120_multi_level_subagent_tree.sql](db/migrations/20261120_multi_level_subagent_tree.sql)

需要特别注意部署边界：树控状态目前是“首版单实例强一致”，跨实例配额尚未下沉到数据库级；启动对账配置也默认关闭，并要求多实例或滚动发布部署保持关闭，否则新实例可能把老实例正在执行的任务误判为孤儿。Sources: [RuntimeBackgroundTaskRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java), [BackgroundRunReconcileConfiguration.java](Cute-agent-app/src/main/java/org/wwz/ai/config/BackgroundRunReconcileConfiguration.java)

## 自动续跑：三态判活、合并窗口与空 query 唤醒

`BackgroundTaskWakeAdapter` 把后台完成事件分成三态：主 run 仍存活时依赖当前轮下一步边界 drain；HITL yield 打开时依赖 resume 轮第一步 drain；会话空闲时进入按 session 合并的延迟唤醒窗口。STOPPED 任务不会触发自动续跑，但 UI 结算仍会发布确定终态，避免父工具卡永久转圈。Sources: [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java), [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java)

唤醒延迟来自 `cuteConfig.getBackgroundAutoContinuationDelayMs()`，同一 session 的新事件会取消并替换前一个未完成唤醒，从而实现 debounce。run settled 时会释放未 ACK 的 inbox claim；若仍有后台任务在飞或存在用户消息，则不提前关闭投影，否则可能把仍待投递的通知丢失。Sources: [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java), [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java)

真正的续跑由 `BackgroundTaskAutoContinuationApplicationService.dispatchWake` 发起：它查询 session、认领 inbox、开启新的 active run、尝试占用逻辑任务的 closing turn，然后先发布控制帧让前端建占位 chat 并重订阅，再通过 launch gate 和 dispatch executor 启动普通执行链。唤醒轮的 `query` 为空，实际输入由第一步 drain 的 Session Inbox 决定。Sources: [BackgroundTaskAutoContinuationApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java), [BackgroundTaskAutoContinuationApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java)

唤醒轮结束后还会复查是否安静：若子 Agent 仍有后台任务或 inbox 中仍有可投递内容，则不能简单关闭会话投影；如果逻辑任务存在，则执行 `settleSubAgentIfQuiet`，并把本次 requestId 回调给 wake adapter 释放 claim / 再次判活。因此后台续跑不是“一个通知一次回答”，而是一个受 inbox、closing turn 和活跃 run 共同约束的状态机。Sources: [BackgroundTaskAutoContinuationApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java), [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java)

| 场景 | 判活结果 | 处理路径 |
|---|---|---|
| 主 run 正在执行 | A 态 | 不新开 run，由当前轮边界 drain |
| HITL yield 打开 | B 态 | 不新开 run，由 resume 轮 drain |
| 会话空闲 | C 态 | debounce 后 dispatchWake |
| 仍有一个或多个后台任务在飞 | 未安静 | 延迟到最后一个任务完成 |
| 用户 Stop 后用户消息被冻结 | HELD | 不自动开新 Run，等待显式释放 |

三态判活和 HELD 语义在 wake adapter 与 Session Inbox 端口中一致：`holdPendingUserMessages` 用于用户 Stop 后冻结用户消息，`releaseHeldUserMessages` 用于用户显式确认后释放。Sources: [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java), [SessionInboxPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java)

## Session Inbox：后台协作的事实源

Session Inbox 把用户输入和后台通知统一成同一套状态机：`PENDING → CLAIMED → DELIVERED`，异常路径可回到 PENDING 或进入 `HELD`。`kind` 区分 `USER_MESSAGE` 与 `BACKGROUND_NOTIFICATION`，`visibility` 区分 `ALL` 与 `MODEL_ONLY`，后台任务通知和协调者指导消息都是 model-only，避免直接污染用户可见时间线。Sources: [SessionInboxItem.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxItem.java)

持久化实现以数据库为唯一事实源：`offer` 使用 session + idempotencyKey 幂等插入；`claimPending` 在事务中用行锁选出可投递消息，设置 30 秒租约；`ackDelivered` 只接受本次 run 持有的 CLAIMED 行，`releaseClaims` 则处理未成功收口的 run。这样重复唤醒不会重复投递同一后台通知。Sources: [MyBatisSessionInboxPersistence.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java), [MyBatisSessionInboxPersistence.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java)

数据库表 `ai_agent_session_inbox` 的主键 id 同时作为会话内投递顺序，唯一键 `(session_id, idempotency_key, deleted)` 保证幂等，索引按 `session_id + kind + state + id` 支撑 claim。payload 存原始 JSON，因此后台通知的具体结构可以演进，而投递状态机保持稳定。Sources: [20261106_session_inbox.sql](db/migrations/20261106_session_inbox.sql)

## UI 结算与账本结算是两条不同路径

UI 结算只发布会话级轻量控制帧 `background_task_settled`，携带 parentRequestId、parentToolUseId、taskId、status、childSessionId、childRequestId 和 finishedAt，用于更新父工具卡；它不承担把 Worker 结论注入父 Agent 上下文的职责。Sources: [BackgroundTaskUiSettlementAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java)

账本结算则写回父工具调用：它从 `AgentRunState` 解析 parentToolUseId 对应的 toolInvocationId，构造包含 `status`、`agentId`、`agentType`、`childSessionId`、`content`、`totalToolUseCount`、`totalDurationMs` 和 `run_in_background=true` 的 observation / result，并映射完成、失败、停止到不同 ledger status。调试“前端卡片已转圈但父 Agent 没收到结论”时，应分别检查 UI 控制帧和账本 / Inbox 两条链路。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)

`shouldSettleParentStream` 把“没有运行中的后台任务”与“没有其他可投递 inbox 内容”共同作为父流收口条件；这解释了为什么后台任务完成后父轮不一定立即结束——系统还必须确认没有用户消息或通知等待被下一轮消费。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)

## 取消、失败与重启恢复

`TaskStopTool` 只操作 `RuntimeBackgroundTaskRegistry`，不操作 Todo 列表；它要求目标存在、属于当前调用者的直接子节点且状态为 running。`recursive=true` 时通过 `listRunningSubtree` 停止目标及后代，返回实际停止的 agentId 列表；若任务行已被并发清理，则明确失败而不是拿停止前快照谎报成功。Sources: [TaskStopTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskStopTool.java), [TaskStopTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskStopTool.java)

后台执行器对取消和异常分别收敛：用户停止时把任务统一改为 stopped、写回已有输出、结算账本并发布确定终态；非取消异常则 fail，并在 finally 中释放 agentId 占位和树名额。执行器拒绝提交时也会把 RUNNING 任务改为 failed 并释放占位，避免任务永远停在“运行中”。Sources: [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)

启动对账器处理 kill -9、OOM 和滚动发布留下的三类孤儿：根 run、后台工具调用和后台任务登记行。它以启动时刻减宽限窗作为 cutoff，单实例部署下“运行态且早于 cutoff”被视为孤儿；对账依次收敛 run、LLM invocation、tool invocation 和 background task，且重复执行幂等。Sources: [BackgroundRunReconciler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/reconcile/BackgroundRunReconciler.java), [BackgroundRunReconciler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/reconcile/BackgroundRunReconciler.java)

对账默认关闭，启用时需配置宽限窗和分页大小；配置类明确警告多实例 / 滚动发布必须置 false，因为 `SessionBackgroundTaskHub` 本身仍是单实例内存设计。换言之，当前实现的可靠性模型是“单实例 + 持久化事实源 + 可选启动对账”，不是多实例共享调度器。Sources: [BackgroundRunReconcileConfiguration.java](Cute-agent-app/src/main/java/org/wwz/ai/config/BackgroundRunReconcileConfiguration.java)

## 高级开发者排查表

排查后台协作问题时，建议先定位“逻辑任务状态、子会话是否存在、Inbox 是否有可投递项、wake adapter 判活结果、账本工具卡是否结算”这五个点，再决定是否深入 ReAct 内部。下表给出症状到源码事实源的映射。Sources: [RuntimeBackgroundTaskRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java), [SessionInboxPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java), [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java)

| 症状 | 优先检查 | 典型原因 |
|---|---|---|
| 派发后没有 agentId | `AgentDispatchTool.execute` | SubAgentRunner 未注入、父 run 已取消、参数缺 prompt |
| 子事件出现在父主时间线 | `SubAgentContextFactory` | 异步派发未显式传 parentToolUseId |
| SendMessage 报 not_owned | `SubAgentOwnershipResolver` 调用点 | 目标是孙级或他人子 Agent |
| 后台完成但父 Agent 没继续 | Session Inbox 与 wake adapter | 通知未 claim、主 run/yield 未释放、自动续跑关闭 |
| 前端工具卡一直转圈 | UI settlement 与 ledger settlement | 终态未发布或 background ACK 后未补写 finish |
| 重启后仍显示运行中 | BackgroundRunReconciler | reconcile-on-start 未开启或宽限窗未覆盖 |
| 多实例下任务被误停 | 启动对账与树控配置 | 单实例设计与多实例部署冲突 |

## 后续阅读

理解本章后，建议继续阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 以对齐控制帧如何进入前端投影，阅读 [Human-in-the-loop 人机协作](./15-human-in-the-loop-ren-ji-xie-zuo.md) 以理解 yield / resume 与 Stop 的交互边界，并结合 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md) 和 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md) 深入追踪后台通知如何落账本、如何被下一轮工作记忆消费。Sources: [BackgroundTaskUiSettlementAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java), [BackgroundTaskWakeAdapter.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskWakeAdapter.java), [BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java)