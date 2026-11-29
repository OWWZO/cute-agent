---
title: Human-in-the-loop 人机协作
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
本文聚焦 Cute-agent 中可验证的人机协作机制：Agent 在执行中遇到需要用户补充信息、批准计划或接管桌面的节点时，如何**让出控制权、持久化断点、接收用户决策，并通过 continuation run 恢复执行**。这里的 HITL 不是普通聊天追问，而是一套“工具触发 → Run A 收口 → 用户决策落库 → Run B 续跑 → 会话级 SSE 观察”的 continuation 协议。Sources: [AgentAskUserController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java) [AgentPlanApprovalController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentPlanApprovalController.java) [UserQuestionYieldService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionYieldService.java)

## 架构假设与结论

从代码结构可以先形成三个架构假设，并逐一由实现验证：第一，HITL 是**非阻塞的 continuation 流程**，因为让出类工具抛出异常后由上层持久化断点，而不是在工具线程上 `Future.get` 等待；第二，用户决策与续跑被拆成两个动作，决策接口只 CAS 写库并返回 `resumeRequestId`，`/resume` 才领取并派发续跑；第三，前端必须把持久化状态压扁为少量卡片状态，并额外保留 `persistenceStatus`，否则刷新恢复时容易把“正在续跑”误判为“尚未续跑”。这三点分别由工具定义、应用服务、恢复工具链直接验证。Sources: [AskUserQuestionTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/AskUserQuestionTool.java) [AskUserQuestionApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserQuestionApplicationService.java) [AskUserResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java) [hitlResumeIntent.ts](ui/src/utils/hitlResumeIntent.ts)

## 核心概念关系

阅读下图前，先统一三个概念：**让出类工具**是会中断当前 ReAct 轮的工具；**决策记录**是用户回答、计划审批或桌面接管完成后的持久化事实；**续跑**是以 `resumeRequestId` 为 Claim 凭据派发的新一次 Agent 执行。三者共同构成 HITL 的最小闭环，而不是简单的“前端弹窗 + 后端等待”。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) [AskUserQuestionApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserQuestionApplicationService.java) [AskUserResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java)

```mermaid
flowchart LR
    LLM[LLM tool_call] --> P[ToolExecutionPipeline]
    P --> YT{让出类工具?}
    YT -- AskUserQuestion --> A[UserInputRequiredException]
    YT -- ExitPlanMode --> B[PlanApprovalRequiredException]
    YT -- RequestDesktopControl --> C[DesktopControlRequiredException]
    A --> YS[YieldService 事务收口]
    B --> YS
    C --> YS
    YS --> DB[(HITL 决策表)]
    YS --> WAIT[Run A = WAITING_INPUT]
    YS --> SSE[提交后发送 HITL 卡片]
    SSE --> UI[React 卡片作答]
    UI --> DEC[决策 API CAS 落库]
    DEC --> RID[resumeRequestId]
    RID --> RES[/resume Claim/]
    RES --> RB[continuation Run B]
    RB --> OBS[tool observation 回填]
    OBS --> SSE2[会话流继续输出]
```

图中关键边界是 `AfterCommitCardSender`：三类让出服务都在事务内落库，但卡片必须等事务提交后再推给前端，避免前端针对一条已回滚记录发起续跑；无活动事务时则立即发送，保证后台执行和测试路径不丢卡片。Sources: [AfterCommitCardSender.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yieldcard/AfterCommitCardSender.java)

## 让出类工具：触发与约束

三类工具的职责边界写在协议描述里：`AskUserQuestion` 用于 1–4 道选择题澄清需求或偏好，并明确要求不要用其询问“计划可以吗”；`ExitPlanMode` 专门负责提交计划审批；`RequestDesktopControl` 则由工具执行管线识别为让出类工具，必须单独成轮。Sources: [AskUserQuestionTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/AskUserQuestionTool.java) [ExitPlanModeTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/ExitPlanModeTool.java) [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

| 模式 | 触发工具 | 工具侧校验 | 抛出的信号 | 主要用途 |
|---|---|---|---|---|
| 问答澄清 | `AskUserQuestion` | 1–4 题、每题 2–4 个选项、仅主 Agent | `UserInputRequiredException` | 补需求、偏好、方案选择 |
| 计划审批 | `ExitPlanMode` | 必须处于 plan mode，计划正文非空 | `PlanApprovalRequiredException` | 批准、拒绝或修订计划 |
| 桌面接管 | `RequestDesktopControl` | 管线要求必须为本轮唯一 tool call | `DesktopControlRequiredException` | 用户接管桌面会话后继续 |

三类工具都被视为“让出类工具”，因此不能与普通工具并行混跑；管线在批量执行前检测混用，并返回 `ASK_USER_QUESTION_MUST_BE_SOLE`、`EXIT_PLAN_MODE_MUST_BE_SOLE` 或 `DESKTOP_CONTROL_MUST_BE_SOLE`，避免用户答复与其他工具结果在同一轮模型上下文中混合。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

`AskUserQuestionTool` 的参数 schema 明确限制每题 2–4 个选项，并提示不要写 “Other”，因为自定义输入由前端卡片补充；执行阶段还会拒绝包含 `:sub:` 的子 Agent requestId，防止子 Agent 抢占用户交互入口。Sources: [AskUserQuestionTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/AskUserQuestionTool.java) [AskUserQuestionTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/AskUserQuestionTool.java)

`ExitPlanModeTool` 会先确认 plan mode、读取或写入 `.cute/plan.md`、更新 `PlanModeState`，全部可能失败的步骤完成后才抛出 `PlanApprovalRequiredException`，避免异常路径留下“已请求退出”的假状态。Sources: [ExitPlanModeTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/ExitPlanModeTool.java)

## 从工具异常到可续跑断点

工具异常在 `ToolExecutionPipeline` 中不是普通失败，而是被显式透传的中断信号：单工具执行路径直接 rethrow，批量路径通过 `yieldSignal` 收集后抛出，确保上层让出服务统一收口。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java)

让出前必须补齐 tool result 占位。因为 yield 时 memory 里只有 `assistant.tool_calls`、尚无对应 `tool` 消息，若不补 waiting observation，下一轮请求会因 tool_call 配对不完整而被 OpenAI-compatible 网关拒绝；`PendingYieldToolCalls.appendWaitingToolResult` 负责在缺少结果时插入包含 `waiting_user_input` 标记的占位消息。Sources: [PendingYieldToolCalls.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yield/PendingYieldToolCalls.java) [AskUserQuestionObservationSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/AskUserQuestionObservationSupport.java)

三类 YieldService 的共同事务步骤高度一致：生成业务 id，解析 toolCallId，追加 waiting observation，记录 `sourceRunId/sourceRequestId/toolInvocationId`，序列化续跑瘦快照，写入 HITL 记录，持久化工作记忆，把 tool invocation 与 run 标记为 `WAITING_INPUT`，最后提交后发送卡片。Sources: [UserQuestionYieldService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionYieldService.java) [PlanApprovalYieldService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanApprovalYieldService.java) [DesktopControlYieldService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/desktopcontrol/DesktopControlYieldService.java)

续跑上下文刻意是“瘦快照”：`UserQuestionResumeContext` 保存 entryAgent、agentType、model、thinking、plan mode 状态以及可选 MCP 输入，但不序列化运行时对象；恢复时逐字段回退到 AgentContext 的实际值，避免续跑意外换模型或 Agent 类型。Sources: [UserQuestionResumeContext.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionResumeContext.java) [UserQuestionResumeContext.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionResumeContext.java)

```mermaid
sequenceDiagram
    participant L as LLM/ReAct
    participant T as 让出类工具
    participant P as ToolExecutionPipeline
    participant Y as YieldService
    participant DB as HITL 表/账本
    participant C as AfterCommitCardSender
    participant U as 前端卡片
    participant R as ResumeApplicationService

    L->>T: tool_call
    T-->>P: throw RequiredException
    P-->>Y: 透传让出信号
    Y->>DB: 事务写入记录 + WAITING_INPUT
    Y->>C: 注册 afterCommit 发送
    C->>U: ask_user_question / plan_approval / desktop_control
    U->>DB: 决策 API CAS + resumeRequestId
    U->>R: /resume(resumeRequestId)
    R->>DB: 校验状态并 CAS claim
    R->>L: 派发 continuation Run B + tool observation
```

这条时序图解释了一个容易误读的点：`/answer`、`/approve`、`/reject`、`/complete` 只完成“用户事实落库”，真正启动续跑的是 `/resume`；因此前端拿到 `resumeRequestId` 后必须继续提交 resume，而不是把决策接口视为执行恢复。Sources: [AskUserQuestionApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserQuestionApplicationService.java) [PlanApprovalApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalApplicationService.java) [DesktopControlApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlApplicationService.java)

## 状态机与幂等语义

AskUserQuestion 的持久化状态包括 `PENDING`、`RESUME_PENDING`、`RESUMING`、`ANSWERED`、`TIMEOUT`、`CANCELLED`、`FAILED`，其中 `OPEN` 覆盖前三种，`CANCELABLE` 覆盖 `PENDING` 与 `RESUME_PENDING`，`RESUME_OUTCOMES` 允许写回 `ANSWERED`、`FAILED` 或 `RESUME_PENDING`。Sources: [UserQuestionStatuses.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/UserQuestionStatuses.java)

| 持久化状态 | 含义 | 客户端状态 | 续跑意图 |
|---|---|---|---|
| `PENDING` | 等待用户 | `pending` | 无需 resume |
| `RESUME_PENDING` | 决策已落库，resume 待领取 | `answered` | `submit` |
| `RESUMING` | 续跑已认领且正在执行 | `answered` | `observe` |
| `ANSWERED` | 续跑已收口 | `answered` | `none` |
| `TIMEOUT` / `CANCELLED` / `FAILED` | 终态 | `timeout` / `cancelled` / `failed` | `none` |

客户端只关心“还在等”与“已结束”，因此 `AskUserQuestionObservationSupport.toClientPayload` 会同时输出压扁后的 `status` 和原始 `persistenceStatus`；前端刷新恢复时再用 `resolveHitlResumeIntent` 判断应补发 resume、只观察续跑，还是什么都不做。Sources: [AskUserQuestionObservationSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/AskUserQuestionObservationSupport.java) [hitlResumeIntent.ts](ui/src/utils/hitlResumeIntent.ts)

重复提交决策是幂等的：`answer` 与 `approve/reject` 在发现 `RESUME_PENDING`、`RESUMING`、`ANSWERED` 时返回 `accepted=true` 与 `idempotent=true`，并复用已有 `resumeRequestId`；CAS 竞争失败后也会重新读取最新记录，避免给客户端返回虚假的失败。Sources: [AskUserQuestionApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserQuestionApplicationService.java) [PlanApprovalApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalApplicationService.java)

同一会话同时只允许一条未结束的 AskUserQuestion：迁移脚本通过表达式唯一索引把 `deleted=0` 且状态属于 `PENDING/RESUME_PENDING/RESUMING` 的 `session_id` 设为唯一，终态和软删记录不参与互斥；该脚本只校验并创建索引，不清理历史数据。Sources: [20261112_user_question_open_unique.sql](db/migrations/20261112_user_question_open_unique.sql)

## 决策与续跑 API

后端控制器为三类 HITL 暴露了相似但语义不同的接口：问答用 `/answer`，计划审批拆成 `/approve` 与 `/reject`，桌面接管用 `/complete`；三者都提供 `/resume` 与 `/pending`，问答和计划审批还提供 `/cancel`。这类接口返回业务 id、`accepted`、`idempotent`、`resumeRequestId`、`status` 与 `sessionId`，供前端决定后续 resume 或恢复状态。Sources: [AgentAskUserController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java) [AgentPlanApprovalController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentPlanApprovalController.java) [AgentDesktopControlController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentDesktopControlController.java)

| HITL 类型 | 决策接口 | 续跑接口 | 查询接口 | 恢复服务 |
|---|---|---|---|---|
| AskUserQuestion | `POST /api/agent/ask-user/answer` | `POST /api/agent/ask-user/resume` | `GET /pending` | `AskUserResumeApplicationService` |
| PlanApproval | `POST /api/agent/plan-approval/approve`、`/reject` | `POST /api/agent/plan-approval/resume` | `GET /pending` | `PlanApprovalResumeApplicationService` |
| DesktopControl | `POST /api/agent/desktop-control/complete` | `POST /api/agent/desktop-control/resume` | `GET /pending` | `DesktopControlResumeApplicationService` |

`/resume` 的并发保护是显式的：状态为 `RESUMING` 时抛出 `AgentConcurrentRunException`，控制器映射为 409；执行器忙时映射为 429；参数或状态非法时映射为 400。前端因此必须区分“提交一次 resume”和“续跑已在飞，只观察会话流”。Sources: [AskUserResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java) [AgentAskUserController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java)

Resume 服务在真正派发前会校验用户身份、记录归属和会话可访问性，然后 `casClaimResume` 领取记录，`ActiveAgentRunRegistry.begin` 注册活跃 run，释放被滞留的用户消息，最后通过 `AgentRunLaunchGate.defer` 与 dispatch executor 派发 continuation run。Sources: [AskUserResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java) [PlanApprovalResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/planmode/PlanApprovalResumeApplicationService.java) [DesktopControlResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlResumeApplicationService.java)

## 前端卡片与刷新恢复

前端服务层把三类 HITL 的 API 和自定义 resume 事件封装为同一形态：决策成功后拿到 `resumeRequestId`，通过 `dispatchAskUserResume`、`dispatchPlanApprovalResume` 或 `dispatchDesktopControlResume` 派发 `CustomEvent`，再由统一的 `submitAcceptedCommand` 提交对应 resume URL。Sources: [askUser.ts](ui/src/services/askUser.ts) [planApproval.ts](ui/src/services/planApproval.ts) [desktopControl.ts](ui/src/services/desktopControl.ts)

`AskUserQuestionCard` 从 `tool.resultMap` 的多层结构中解析题目、questionId 与 status；支持单选、多选和自定义输入；提交时调用 `askUserApi.answer`，若响应包含 `resumeRequestId` 则派发 resume 事件并提示“正在继续执行”。Sources: [AskUserQuestionCard.tsx](ui/src/components/Dialogue/AskUserQuestionCard.tsx) [AskUserQuestionCard.tsx](ui/src/components/Dialogue/AskUserQuestionCard.tsx) [AskUserQuestionCard.tsx](ui/src/components/Dialogue/AskUserQuestionCard.tsx)

`PlanApprovalCard` 把拒绝文案同时作为 `feedback` 和前端 spinner 标识，支持编辑计划正文；批准或拒绝后调用 `planApprovalApi.approve/reject`，拿到 `resumeRequestId` 后派发续跑事件，分别提示“计划已批准，正在继续执行”或“已拒绝，正在继续修订”。Sources: [PlanApprovalCard.tsx](ui/src/components/Dialogue/PlanApprovalCard.tsx) [PlanApprovalCard.tsx](ui/src/components/Dialogue/PlanApprovalCard.tsx)

刷新恢复由 `applySessionHitlPending` 统一编排：一次 bootstrap 取回 askUser、desktopControl、planApproval 三类 pending，并按 ask → desktop → plan 的顺序合并进会话；问答和计划审批在合并后通过 `scheduleHitlResumeDispatch` 自动补发自上次刷新以来“已决策但未续跑”的 resume。Sources: [hitlRestore.ts](ui/src/utils/hitlRestore.ts)

`askUserRestore` 与 `planApprovalRestore` 会把 pending payload 重建为与 live SSE 一致的 `ask_user_question` 或 `plan_approval` 任务卡片，若卡片已存在则同步 status、answers、approved、editedPlanContent 等字段；`desktopControlRestore` 刻意不同，只认最后一轮，不重建派生层，因为桌面控制卡片不参与主时间线分组。Sources: [askUserRestore.ts](ui/src/utils/askUserRestore.ts) [planApprovalRestore.ts](ui/src/utils/planApprovalRestore.ts) [desktopControlRestore.ts](ui/src/utils/desktopControlRestore.ts)

`resolveHitlResumeIntent` 是刷新恢复的关键防重放闸门：`RESUME_PENDING` 或空状态表示需要补发 resume，`RESUMING` 表示只观察，其他终态不处理；`claimHitlResumeDispatch` 再用 15 秒窗口按 `resumeRequestId` 去重，避免 StrictMode 双调用或快速切会话重复 POST。Sources: [hitlResumeIntent.ts](ui/src/utils/hitlResumeIntent.ts) [hitlResumeIntent.ts](ui/src/utils/hitlResumeIntent.ts)

HITL Dock 使用槽位模型决定输入区呈现什么：pending 的桌面控制、问答或计划审批会互斥替换 composer，优先级为 `desktop > ask > approval > composer`；判断 pending 时会沿 `multiAgent.tasks`、`chat.tasks.children` 和 `taskList` 展平任务树，并用同一 id 保留最新状态。Sources: [hitlDockModel.ts](ui/src/components/ChatView/hitlDockModel.ts) [hitlDockModel.ts](ui/src/components/ChatView/hitlDockModel.ts) [hitlDockModel.ts](ui/src/components/ChatView/hitlDockModel.ts)

## 故障与边界排查

| 现象 | 代码语义 | 排查点 |
|---|---|---|
| 409 `续跑已在进行中` | resume 记录处于 `RESUMING` 或 Claim 失败 | 前端是否应走 `observe` 而非重复提交 |
| 429 执行器忙 | dispatch executor 拒绝执行 | 检查 resume defer 路径与活跃 run 注册 |
| 网关 400 tool_call 缺 tool result | yield 时未补 waiting observation | 检查 `PendingYieldToolCalls.appendWaitingToolResult` 与 toolCallId 解析 |
| 刷新后卡片可点但服务端已结束 | pending 合并未同步 status | 检查 `mergePendingAskUserQuestions` / `mergePendingPlanApprovals` |
| 同一会话出现多个待回答问题 | 唯一索引或 CAS 约束未生效 | 检查 `uk_user_question_open_only` 与 `insertIfAbsent` |

409 和 429 是控制器对并发与容量保护的标准映射，不应被前端直接改写成普通用户失败；真正需要用户重试的是参数非法或记录不存在。Sources: [AgentAskUserController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java) [AskUserResumeApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java)

刷新恢复若只看压扁后的 `answered`，会把 `RESUMING` 当成“还没续跑”，从而重复 POST resume 并触发 409；这也是 HITL 卡片同时携带 `persistenceStatus` 的根本原因。Sources: [hitlResumeIntent.ts](ui/src/utils/hitlResumeIntent.ts) [AskUserQuestionObservationSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/AskUserQuestionObservationSupport.java)

## 实现新 HITL 场景的抽象骨架

从三类现有实现可以抽象出一致骨架：定义让出异常和持久化记录，工具校验参数后抛异常，执行管线把异常作为中断信号透传，YieldService 在事务内完成记录、工作记忆、tool invocation、run 状态和提交后卡片，应用服务提供决策 CAS 与 resume Claim，前端提供卡片、pending 合并和去重续跑。新增场景时应优先复用 `AfterCommitCardSender`、`PendingYieldToolCalls` 与 `resolveHitlResumeIntent`，而不是重建一套等待线程。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) [AfterCommitCardSender.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yieldcard/AfterCommitCardSender.java) [hitlResumeIntent.ts](ui/src/utils/hitlResumeIntent.ts)

桌面接管还额外要求身份归属：YieldService 解析 `LtmOwner`，缺少身份来源时拒绝落库，避免 `ownerKey` 退化为共享匿名键；决策完成后应用服务还会静默关闭桌面远端会话。Sources: [DesktopControlYieldService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/desktopcontrol/DesktopControlYieldService.java) [DesktopControlApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/desktopcontrol/DesktopControlApplicationService.java)

## 继续阅读

理解 HITL 后，建议沿三条线继续阅读：先看 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md) 理清让出异常如何穿过工具批处理；再看 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 与 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md) 理解卡片事件如何进入前端；最后结合 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md) 和 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi) 追踪 `WAITING_INPUT`、pending 记录与续跑历史。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) [AfterCommitCardSender.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/yieldcard/AfterCommitCardSender.java) [20261112_user_question_open_unique.sql](db/migrations/20261112_user_question_open_unique.sql)