---
title: 执行账本与历史回放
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
当前页位于文档目录的 **深入理解 › Agent 运行时核心 › 执行账本与历史回放**（`[You are currently here]`）。本页只讨论 Agent 执行事实如何被持久化、结算、投影为时间线目录，以及如何被历史查询与回放链路重建；实时 SSE 事件流、ReAct 主循环、工作记忆压缩和前端渲染只在必要处作为边界引用，不展开其实现。

Sources: [package-info.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/package-info.java) [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

## 架构假设与验证结论

第一个架构假设是：**执行账本不是若干日志表的松散集合，而是以 Session 与 Run 为骨架、以 LLM 调用、工具调用、产物为子事实的持久化事实图**。领域包明确将执行账本、历史回放、tool-output 聚合归为同一个 ledger 子域；写入契约围绕 `createRun`、`createLlmInvocation`、`createToolInvocations`、`finish*`、`recordArtifacts` 组织，说明写入侧以生命周期事件为单位记录事实，而不是简单记录聊天文本。

Sources: [package-info.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/package-info.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java)

第二个架构假设是：**历史回放的关键不是“重新播放一次请求流”，而是从账本读模型中批量恢复 Run 明细，再按工具类型和产物引用重建可消费的事件序列**。查询服务专门为历史回放提供 `queryRunDetails(List<DialogueRunView>)`，契约要求返回列表与输入 run 顺序和数量一一对应，目的就是避免按 run 重复查询账本事实；同时还提供会话产物、上下文用量、最近工具调用、会话树等聚合查询能力。

Sources: [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java) [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

第三个架构假设是：**时间线目录是账本的可丢失投影，而不是唯一事实源**。写入契约允许多组 `...WithoutTimeline` 补偿方法；注释明确说明目录缺失仍可由历史投影按 Ledger 重建，因此不能让整条 run 永久停在 `RUNNING`。这使账本成为一致性的根，时间线则承担排序、卡片化、前端友好的目录视图职责。

Sources: [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java)

## 领域对象与事实层级

执行账本的事实层级可以理解为一个有明确挂载点的聚合：**Session 是历史容器，Run 是一次执行的根事实，LLM/Tool/Artifact 是 Run 下的行为事实，ToolOutput 是工具事实的专用结构化扩展，TimelineItem 是面向回放和展示的索引投影**。下面的概念图展示的是领域对象之间的依赖方向，而不是数据库外键图；箭头表示“谁依赖谁完成写入或重建”，不是 Java 类继承关系。

Sources: [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

```mermaid
flowchart LR
    Caller[Agent Runtime / Service Caller] --> Recorder[AgentExecutionRecorder]
    Recorder --> Impl[AgentExecutionRecorderImpl]
    Impl --> WritePort[IExecutionLedgerWriteRepository]
    Impl --> ToolOutput[ToolOutputWriter]
    Impl --> Timeline[TimelineProjectionWriter]

    WritePort --> Session[(DialogueSession)]
    WritePort --> Run[(DialogueRun)]
    WritePort --> Llm[(LlmInvocation)]
    WritePort --> Tool[(ToolInvocation)]
    WritePort --> Artifact[(ArtifactRecord)]

    ToolOutput --> Rich[(Tool-specific Output Tables)]
    Timeline --> Items[(TimelineItem)]

    Query[ExecutionLedgerQueryService] --> ReadPort[IExecutionLedgerReadRepository]
    ReadPort --> Session
    ReadPort --> Run
    ReadPort --> Llm
    ReadPort --> Tool
    ReadPort --> Artifact
    ReadPort --> Rich

    Items -.可重建视图.-> Query
```

各层事实的职责可以通过写入行为反推：`createRun` 先解析会话头，再插入 `DialogueRun` 并通过 `upsertSessionOnRunStart` 原子累加会话 `run_count`；`finishRun` 重新读取 LLM、工具、产物子事实，汇总调用次数、token 和耗时，再通过带终态守卫的 `updateRunFinish` 写回 run，并原子累加会话的 finished/failed 计数。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

| 层级 | 领域对象 | 写入入口 | 回放价值 |
|---|---|---|---|
| 会话 | `DialogueSession` | `upsertSessionOnRunStart`、`updateSessionRunFinish`、`insertSessionIfAbsent` | 提供历史列表标题、最新 query、显示状态和树根关系 |
| Run | `DialogueRun` | `createRun`、`finishRun` | 一次执行的根事实，承载 query、终态、耗时和汇总计数器 |
| LLM 调用 | `LlmInvocation` | `createLlmInvocation`、`finishLlmInvocation` | 恢复模型、token、响应、推理内容、失败阶段和首 token 时间 |
| 工具调用 | `ToolInvocation` | `createToolInvocations`、`finishToolInvocation` | 恢复工具名、参数、父子调用、观察结果、结构化输出引用 |
| 产物 | `ArtifactRecord` | `recordArtifacts`、`recordArtifactsOrThrow` | 提供 file/canvas/report 等可展示产物的稳定引用 |
| 时间线目录 | `TimelineItem` | `TimelineProjectionWriter` | 为前端提供按会话排序的事件索引，可由账本重建 |

Sources: [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

## 写入生命周期与事务边界

写入链路的设计原则是：**普通账本异常 fail-open，时间线目录异常 fail-fast**。这样做的原因很直接：账本写入不应反噬主执行流程，但时间线目录写失败必须让事务调用方回滚，因为目录 OrderKey 分配与账本事实写入属于同一事务语义；补偿方法则允许在不写目录的情况下把 run、LLM、tool 结算为终态。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java)

下面的时序图采用“调用方 → Recorder → 写端口/专用输出/时间线”的层次划分；它描述的是正常路径，`...WithoutTimeline` 是目录失败后的补偿旁路，不会在图中展开为并行分支。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

```mermaid
sequenceDiagram
    participant C as Agent Runtime
    participant R as AgentExecutionRecorder
    participant W as IExecutionLedgerWriteRepository
    participant T as TimelineProjectionWriter
    participant O as ToolOutputWriter

    C->>R: createRun
    R->>W: insertRun + upsertSessionOnRunStart

    C->>R: createLlmInvocation
    R->>W: insertLlmInvocation
    R->>T: writeLlmStarted

    C->>R: createToolInvocations
    R->>W: batchInsertToolInvocations
    R->>T: writeToolStarted

    C->>R: finishToolInvocation
    R->>W: updateToolInvocationFinish
    R->>O: persistStructuredOutput
    R->>T: writeToolFinished

    C->>R: finishLlmInvocation
    R->>W: updateLlmInvocationFinish
    R->>T: writeLlmFinished

    C->>R: recordArtifacts
    R->>W: batchInsertArtifacts
    R->>T: writeArtifacts

    C->>R: finishRun
    R->>W: recount children + guarded updateRunFinish + session counters
    R->>T: writeRunFinal
```

Run 创建阶段的失败补偿是一个关键边界：如果 `createRun` 在插入 run 后失败，实现会把可能已写入的行补偿为 `FAILED`，错误码为 `LEDGER_INIT_FAILED`，避免调用方因为拿到 `null` 而永远不结算，最终留下永久 `RUNNING` 的孤儿 run。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

Run 结束阶段不会依赖创建时的计数器快照，而是重新读取所有子事实再汇总 `llmCallCount`、`toolCallCount`、`artifactCount` 和 token 总量；`updateRunFinish` 的受影响行数充当终态守卫，返回 `0` 表示已被并发或更早回调结算，此时直接返回，避免陈旧状态覆盖和重复累加会话计数。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

工具调用写入有两个容易忽略的高级语义。第一，批量创建以 `toolCallId → toolInvocationId` 的 Map 返回，允许空 id 跳过和单条失败，调用方必须判空，不能假设每个 toolCallId 都有账本 id；第二，工具结算允许 `finishedAt == null`，用于后台派发的 provisional ACK，此时行仍保持 `RUNNING`，不能视为终态。

Sources: [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

结构化工具输出与主账本刻意分离：主表只保存通用状态、observation 和 tool result，rich output 按工具类型写入专用表，并通过同一个 `toolInvocationId` 关联。这是历史回放能够按工具类型恢复复杂卡片的前提，也意味着回放侧不能只读取 `ToolInvocation` 主表。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

产物写入存在两种语义：`recordArtifacts` 会捕获普通异常并 fail-open，适合请求收尾；`recordArtifactsOrThrow` 会校验实际插入行数，不足时抛出 `IllegalStateException`，适合必须保证产物可回放的场景。批量插入行数校验不是性能优化，而是防止“执行成功但历史缺文件”的完整性约束。

Sources: [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

## 一致性与幂等模式

执行账本的一致性不是通过单一大事务覆盖所有执行完成的，而是通过**终态守卫、原子计数、批量写入、补偿方法和输出分层**组合实现。高级开发者在扩展账本字段或新增事实类型时，需要识别自己落在哪一种模式上，否则很容易破坏回放的幂等性。

Sources: [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java)

| 模式 | 代码契约 | 解决的问题 | 失败/重复时行为 |
|---|---|---|---|
| Run 终态守卫 | `updateRunFinish` 返回受影响行数 | 防止并发回调覆盖终态和重复计数 | 返回 `0` 时跳过后续结算 |
| 会话原子计数 | `upsertSessionOnRunStart`、`updateSessionRunFinish` | 防止并发 run 读-改-写覆盖 `run_count` | 由数据库原子更新收敛 |
| 工具终态守卫 | 仅更新 `status=RUNNING AND finished_at IS NULL` | 防止迟到 ACK 或重复 finish 重排结果 | 返回 `0` 表示已结算或不存在 |
| 时间线 fail-fast | `TimelineItemWriteException` 向上抛出 | 保证目录写入失败时调用方可回滚 | 使用 `...WithoutTimeline` 补偿终态 |
| 严格产物校验 | `batchInsertArtifacts` 后比较实际插入数 | 防止重复键或部分失败造成历史缺产物 | 少于期望行数即抛异常 |
| 批量读约束 | `runIds` 单条 `IN` 查询，最大 100 | 避免历史回放 N+1 查询 | 空入参返回空列表而非 `null` |

Sources: [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [IExecutionLedgerReadRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerReadRepository.java)

时间线状态映射同样体现“账本为事实源”的原则：账本的 `SUCCESS` 映射为 `COMPLETED`，`STOPPED` 映射为 `CANCELLED`，`WAITING_INPUT` 映射为 `WAITING_INPUT`，其余非 `RUNNING` 状态归为 `FAILED`；run 最终目录项只在终态写入，`RUNNING` 与 `WAITING_INPUT` 不写 run-final item。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

## 读模型：归属、分页与批量恢复

账本读路径把归属校验视为契约的一部分。带 `userId` 的重载会在实现层校验会话本人或绑定 IM 渠道 owner；不带 `userId` 的重载只供已经在上层完成归属校验的内部调用方使用。读仓储端口也重复强调：只按 `sessionId/requestId` 的读方法不做归属校验，调用方必须先通过 `querySessionOwnership` 或上层授权服务确认归属。

Sources: [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java) [IExecutionLedgerReadRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerReadRepository.java)

分页与批量上限是读模型的硬性边界：会话 run 默认页大小为 50、硬上限 100；最近会话默认 10、上限 100；会话树最多返回 100 个节点；单次会话 artifact 最多 500 行；最近工具调用最多 100 行。这些常量不是展示层建议，而是查询服务和仓储实现对内存与查询成本的共同约束。

Sources: [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java) [IExecutionLedgerReadRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerReadRepository.java)

| 查询能力 | 主要方法 | 高级语义 |
|---|---|---|
| Run 明细批量恢复 | `queryRunDetails(List<DialogueRunView>)` | 返回顺序与入参一一对应，null 元素返回空明细，避免回放 N+1 |
| 上下文用量 | `queryRunContextUsage(List<Long>)` | 只读 usage 列，实测优先，缺失时回退估算并标记 `source=estimate` |
| 会话产物 | `querySessionArtifacts(sessionId, limit)` | 只读 `visibility=visible`，limit 收敛到安全上限 |
| 最近工具调用 | `queryRecentToolInvocations(userId, toolName, limit)` | 用户条件必须下推 SQL，空 userId 返回空列表 |
| Run 分页 | `querySessionRuns(sessionId, RunCursor, limit)` | 按 `create_time/id` keyset 正序读取，适合长历史逐页回放 |
| 会话树 | `querySessionTree(userId, sessionId, limit)` | 根优先、总量截断；不做父链遍历，避免畸形数据导致无界递归 |
| 显示状态补充 | `queryLatestRunStatusBySessionIds` 等 | 用最新 run 的真实状态修正会话级历史状态污染 |

Sources: [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java) [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

`queryRunsByTimeRange` 是明确的运维/测试专用全局读：时间范围为左闭右开，返回项不带 artifact 摘要，并且注释禁止直接暴露到 HTTP、trigger 或任何用户可调用入口。面向用户的历史能力必须使用带 `userId/sessionId` 过滤并完成归属校验的重载。

Sources: [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

## 历史回放的重建路径

历史回放应按“授权定位 → run 批量明细 → 工具输出展开 → 产物与上下文补充 → 时间线排序/校验”的顺序构建。这样做的第一原则是减少查询次数，第二原则是让账本事实承担真实性与幂等性，让时间线目录只承担顺序与展示索引。

Sources: [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java)

```mermaid
flowchart TD
    A[已鉴权 sessionId] --> B[querySessionRuns / keyset 分页]
    B --> C[queryRunDetails 批量恢复 run 事实]
    C --> D{事实类型}
    D -->|LLM| E[响应 / 推理 / token / 失败阶段]
    D -->|Tool| F[按 toolInvocationId 读取专用输出]
    D -->|Artifact| G[querySessionArtifacts 可见产物]
    D -->|Context| H[queryRunContextUsage 用量快照]
    E --> I[重建事件序列]
    F --> I
    G --> I
    H --> I
    I --> J[前端历史视图 / 导出 / 调试]
```

时间线目录项与账本事实之间存在稳定的键关系：LLM 使用 `LlmInvocation` id，工具使用 `toolCallId`，产物使用 `ArtifactRecord` id，run final 使用 `requestId`；工具目录项还会通过 `parentToolCallId` 建立父子关系，产物目录项必须同时具备可见 output 角色、visible 可见性和工具身份才会写入。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

回放侧应把 `ArtifactRecord` 视为稳定引用，而不是把预览 URL 或文件路径当成事实本体。产物记录包含 `runId`、`requestId`、`toolInvocationId`、`toolCallId`、`artifactRole`、`visibility`、`storageKey`、`downloadUrl`、`previewUrl`、mime/size/hash 和 metadata；`recordArtifactsOrThrow` 的严格模式正是为了保证这些引用完整落库。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

## 故障定位表

| 现象 | 优先检查点 | 账本语义 | 处置方向 |
|---|---|---|---|
| run 长期 `RUNNING` | `createRun` 是否返回 `null`；是否发生时间线写失败 | 初始化失败会补偿为 `LEDGER_INIT_FAILED`；目录失败会抛 `TimelineItemWriteException` | 检查补偿逻辑和 `finishRunWithoutTimeline` 调用路径 |
| 工具回放缺卡片 | `toolCallId → toolInvocationId` Map 是否完整 | 空 toolCallId 跳过，单条失败允许部分成功 | 调用方按键判空，检查批量插入与逐条补偿日志 |
| 后台工具仍显示运行中 | `finishedAt` 是否为 `null` | provisional ACK 保持 `RUNNING`，等待真正结算 | 不要将 ACK 视为终态，检查后续 finish 回调 |
| 产物未出现在历史 | 是否调用 `recordArtifactsOrThrow` | fail-open 版本可能吞掉普通异常 | 对必须回放的产物使用严格模式 |
| 历史列表很慢 | 是否逐 run 查询明细 | `queryRunDetails` 和批量仓储契约用于消除 N+1 | 改为 session run 分页 + 批量明细 |
| 会话节点显示旧状态 | 是否使用最新 run 状态映射 | 会话级 status 可能被旧的 `STOPPED` 污染 | 使用 `queryLatestRunStatusBySessionIds` 补充显示状态 |
| 跨用户读取风险 | 是否使用不带 `userId` 的重载 | 无归属重载仅供已鉴权内部调用方 | 切换到带 `userId` 重载或先做 ownership 校验 |

Sources: [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java) [ExecutionLedgerQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java)

## 扩展规则

新增执行事实时，最小闭环不是“加一张表”，而是同时补齐四层契约：写端口负责领域级写操作，Recorder 负责事务边界、fail-open、指标和 timeline 投影，读仓储负责批量与归属过滤，查询服务负责面向回放的聚合语义。任何一层缺失都会造成局部可用但历史不可恢复。

Sources: [AgentExecutionRecorder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/AgentExecutionRecorder.java) [IExecutionLedgerWriteRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java) [IExecutionLedgerReadRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerReadRepository.java)

结构化输出扩展应坚持“主表只存通用状态，专用表存工具结构”的边界；新增工具类型时，让主 `ToolInvocation` 保持稳定的调用、父子关系、状态和 observation 语义，把复杂结果放到专用输出表，并通过 `toolInvocationId` 关联。这能避免历史回放被单一工具的 JSON 结构绑架。

Sources: [AgentExecutionRecorderImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java)

如果要继续沿调用链阅读，建议先回到 [请求流与 SSE 事件流](8-qing-qiu-li-yu-sse-shi-jian-liu) 理解实时事件如何产生，再结合 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md) 对齐工具调用发生点；若关注上下文恢复，请继续阅读 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)；若关注页面如何消费回放结果，请转到 [文件预览与历史回放前端](./27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md)；若关注表结构与索引演进，请阅读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)。