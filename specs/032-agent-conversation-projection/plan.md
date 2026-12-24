# Implementation Plan: Agent Conversation Projection

**Branch**: `032-agent-conversation-projection` | **Date**: 2026-12-01 | **Spec**: `specs/032-agent-conversation-projection/spec.md`

**Input**: Feature specification from `specs/032-agent-conversation-projection/spec.md`

## Summary

把执行轨迹的所有权从“前端收到事件后自己拼”收敛为“服务端唯一归约、客户端只应用协议”：

1. 服务端 `SessionProjection` 从 Execution Ledger 与实时 canonical facts 归约出独立 wire `ConversationRow` v1；
2. 每个 workspace 一条复用 SSE，按 `conversation` / `files` / `taskIndex` topic 订阅，命令走 HTTP + ACK；
3. 前端每个 session 一个 `ConversationProjectionStore`，只做 snapshot 替换、连续 delta 应用和 gap 重订阅；
4. 子 Agent 一律按独立 session 打开，父会话只保留 `subagent` 摘要行；
5. 文件树使用独立 `WorkspaceFileProjection`，覆盖整个 workspace，不依赖会话转发；
6. 新链路验收后删除 `combineData` / `chat.tasks` / `multiAgent.tasks` / `handleTaskData` / `projectChatWithTimelineSource`，不保留兼容适配器。

本计划是抽象层重构，不是再叠一层前端补丁。Execution Ledger 仍是唯一业务事实源；
`ConversationRow` 是可重建的派生展示结果，不是第二套业务真相。

## Technical Context

**Language/Version**: Java 21（Maven `maven.compiler.release=21`）；TypeScript 5.7；React 19

**Primary Dependencies**:

- 后端：Spring Boot 4.2.0、MyBatis-Plus 3.5.14 / MyBatis Starter 4.0.0、MySQL 8、GraalJS 23.1.12
- 前端：Vite 6、Zustand 4.5.5、`@microsoft/fetch-event-source`、`@tanstack/react-virtual`、`react-resizable-panels`、Motion、Radix/shadcn

**Storage**: MySQL 8（Execution Ledger：`ai_agent_dialogue_session` / `ai_agent_dialogue_run` / `ai_agent_llm_invocation` / `ai_agent_tool_invocation` / `ai_agent_timeline_item` / `ai_agent_background_task` / artifact 表）；首版不新增持久化 row 表

**Testing**: Maven JUnit 5（`mvn test -pl Cute-agent-app -DskipTests=false`、`Cute-agent-domain` 回归）；前端 Vitest 4（`ui: pnpm test`）；协议 fixture 与 live/cold parity 测试

**Target Platform**: Web 应用（桌面浏览器优先，兼容移动端会话视图）；Spring Boot 单实例部署

**Project Type**: DDD 多模块后端 + React SPA 前端

**Performance Goals**:

- 500 行历史会话首屏 ≤ 2s，向上加载更早内容不重复、不跳锚点
- 文件写入完成后 ≤ 2s 出现在左侧文件列表，且可立即预览
- 流式正文 delta 应用保持 60fps 量级，不因每帧全量重排导致可见卡顿
- 单 workspace 空闲期不产生周期性重连；活跃会话 projection 内存有界

**Constraints**:

- 首版单实例；同一 workspace/session 必须路由到同一实例
- 前后端同版本协议；旧客户端收到明确的不支持错误
- Execution Ledger 是唯一业务事实源；projection 可删除、可重建
- 每个 workspace 一条复用 SSE；命令走 HTTP + ACK
- 多标签页/窗口最终收敛到服务端同一事实；刷新后不得分叉
- Windows 环境使用 PowerShell；不裸调 `bash`

**Scale/Scope**:

- 会话：单 workspace 数十个活跃 session，历史 session 按需打开
- 轨迹：单会话 500+ 行、100+ 工具调用、多轮后台唤醒
- 子 Agent：至少 3 层嵌套，允许并发多叉树
- 文件：单 workspace 数千文件，目录 generation 递增

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

`.specify/memory/constitution.md` 仍是模板占位内容，不构成有效项目宪法。本计划按仓库现行规则
`CLAUDE.md`、`AGENTS.md`、`docs/AGENT-DOC-ENTRY.md` 执行等效门禁：

| 门禁 | 结论 | 说明 |
|---|---|---|
| DDD 分层依赖方向 | PASS | 协议 DTO 与归约在 case/domain；SSE 适配留在 trigger；前端不穿透后端模块 |
| Execution Ledger 单一事实源 | PASS | projection 只读 ledger + 实时 canonical facts；不引入 transcript 第二真相 |
| 不新增第二套持久化业务事实 | PASS | R1 默认内存 projection；物化缓存仅在基准不达标时追加，且必须可 drop/rebuild |
| 前端不重建业务事实 | PASS | 前端只应用 snapshot/delta，只乐观展示用户输入 |
| 最小修改与根治 | PASS（有授权） | 用户明确要求大重构并删除旧链路；不保留长期双轨 |
| 测试先行/回归保护 | PASS | R0 先落失败 fixture；每个阶段有契约、parity、入口 e2e |
| 文档同步 | PASS | 实施后更新架构、协议、数据库、测试地图与 known-drift |

### Post-Design Re-check

Phase 1 产物（`research.md`、`data-model.md`、`contracts/`、`quickstart.md`）完成后复核：
协议独立于内部 DTO、projection 可重建、文件投影独立、单实例与同版本约束均落入设计，无新增违反项。

## Project Structure

### Documentation (this feature)

```text
specs/032-agent-conversation-projection/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── conversation-protocol-v1.md
│   ├── conversation-rows-v1.schema.json
│   ├── workspace-files-v1.md
│   └── commands-v1.md
└── checklists/
    └── requirements.md
```

### Source Code (repository root)

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/
├── ledger/timeline/          # 现有 TimelineItemView / 投影入口；内部 DTO 保留
├── ledger/replay/            # 现有 live/cold 事实装配；收敛为同一归约输入
└── conversation/             # 新增：ConversationRow（唯一 wire 模型）与归约规则（不依赖 web）

Cute-agent-case/src/main/java/org/wwz/ai/application/agent/
├── stream/                   # 现有 AgentSessionStreamHub 适配、SessionProjectionRegistry
├── query/                    # RunTimelineQueryService / Snapshot；改造为 session 级
├── conversation/             # 新增：SessionProjection、snapshot/delta 水位、订阅裁决
├── workspace/                # 新增：WorkspaceFileProjection、generation、变更事件
└── subagent/                 # 子 Agent 派发身份落库与子会话绑定

Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/
├── AgentSessionStreamController.java     # 现有按 session SSE；退役或改为 workspace 入口
├── RunTimelineStreamController.java      # 现有按 run SSE；退役或仅保留内部诊断
└── WorkspaceStreamController.java        # 新增：/api/workspace/{id}/stream + 命令/ACK

Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/
├── dao/                      # tool invocation 子会话身份列、文件事件持久适配
└── gateway/                  # workspace watcher / 文件系统事件源

ui/src/
├── conversation/
│   ├── protocol/             # rows.ts / delta.ts / snapshot.ts / apply.ts / validation.ts
│   ├── data/                 # conversationProjectionStore.ts / subscription / pending commands
│   └── render/               # buildTurnRenderUnits.ts / ConversationTimeline / ConversationRowView
├── workspace/
│   ├── connection/           # workspaceConnectionRegistry.ts（单连接、topic 订阅）
│   └── files/                # workspaceFileProjection.ts / useWorkspaceFileTreeData.ts
├── app-shell/                # SessionDataLayer、pane lease、SessionPane
├── components/ChatView/      # 现有入口；改为消费 SessionPane / projection store
└── components/Dialogue/      # 现有叶子渲染器；只接收 typed row

tests
├── Cute-agent-app/src/test/java/...        # projection parity、SSE、命令 ACK
└── ui/src/**/*.test.ts(x)                  # store、apply、row render、入口 e2e
```

> **2026-12-10 实现口径**：上图目录树中的 `case/workspace/`（`WorkspaceFileProjection`、
> `generation`、watcher）、`WorkspaceStreamController`、`ui/src/workspace/connection/`
> 已裁剪。实际实现是 per-session rows SSE + workspace 磁盘事实 + `workspace_file` 事件失效重读；
> `WorkspaceTaskProjection`（FR-036 后半）仍待实现。

**Structure Decision**: 保留现有 DDD 模块边界与前端目录，只在 `domain/conversation`、
`case/conversation`、`case/workspace`、`ui/src/conversation`、`ui/src/workspace` 增加新职责。
现有 `TimelineItemView`、`RunTimelineQueryService`、`AgentSessionStreamHub` 作为迁移输入或适配层，
验收后删除不再使用的旧入口。

**Row 类型映射链**: `TimelineItemView`（Ledger 投影输入）→ `ConversationRow`（唯一 wire 模型）→ JSON。
前端 `ConversationRowView` 是 React 渲染组件，不是后端 DTO；不新增后端 `ConversationRowView` 类型。

## Phase Plan

### Phase 0：研究与冻结（research.md）

- 对齐全量 clarify 决策，解决 7 个 NEEDS CLARIFICATION：
  projection 存储形态、`turnId` 语义、delta 保留窗、传输粒度、文件投影、单实例边界、历史重建。
- 输出 `research.md`，每个决策包含 Decision / Rationale / Alternatives considered。

### Phase 1：设计（data-model.md + contracts/ + quickstart.md）

- 定义 `ConversationRow` / Snapshot / Delta / Frame / Cursor / Epoch 的 wire schema。
- 定义 `SessionProjection`、`WorkspaceFileProjection`、`SubagentLink`、`CommandEnvelope/Ack`、`SessionState`。
- 定义 `conversation` / `files` / `taskIndex` topic 与命令 ACK 语义。
- 定义 live/cold 同源归约、终态单向锁、未知 kind fallback、版本拒绝规则。
- 输出可执行验证场景（不写完整实现）。

### Phase 2：任务拆分（tasks.md，由 `$speckit-tasks` 生成）

按 R0–R9 拆成可独立验收的任务；每个任务包含失败 fixture、实现、验证、文档影响面。

## Implementation Phases

### R0：基线、入口矩阵与协议冻结

- 建立入口矩阵：主会话、左侧会话树、右侧 Agent 面板、子 Agent 目录、会话预览、刷新恢复、后台唤醒、多标签页。
- 冻结 10 种 row kind：`turnHeader`、`userInput`、`assistantText`、`reasoning`、`toolCall`、`artifact`、`plan`、`hitl`、`subagent`、`systemNotice`；`task` 明确不属于 conversation row。`plan` 只是 `SessionState.todoPlan` 的只读展示投影，不是状态源。
- 新增失败 fixture：重复 `assistantText`、工具完成态回退、终答被替换、子会话空轨迹、文件预览竞态、未知 kind。
- 建立协议 golden 文件与兼容性检查脚本。

**验证**：fixture 在旧链路全部失败；协议评审通过；不改生产 UI。

### R1：服务端 `SessionProjection`（内存优先）

- 新增 session 级归约器，输入为 ledger 事实 + 实时 canonical facts，输出 typed rows；完整覆盖 10 种 row kind（reasoning、artifact、plan、systemNotice、userInput 都要有 projector）。
- 引入 `logEpoch`、`seq`、有界 delta 保留窗；订阅时服务端裁决 `resume` 或 `snapshot`。
- `turnId` 与 `runId` 分离：`runId` 表示一次执行，`turnId` 表示用户可见轮次；后台唤醒与子 Agent 回传生成新 run/turn 边界。
- `subagent` 行在派发开始时就带 `childSessionId` / `childRequestId`；父会话不注入子行。
- 复用已落地的 `ai_agent_tool_invocation.child_session_id` / `child_request_id`（迁移 `20261130_tool_invocation_child_identity.sql` 已存在），补齐新投影消费与运行中回归测试；observation JSON 仅作旧数据兜底。
- 旧历史按需 cold replay，不设 cutoff；事实不足时返回明确不可用原因。

**验证**：同一 fixture 的 live/cold 输出逐字段一致；断线重连只产生一次 snapshot 或连续 delta；运行中工具行带身份。

### R2：Workspace transport 与 per-session store

- 新增 `/api/workspace/{workspaceId}/stream`：hello、subscribe/unsubscribe、topic 过滤、心跳、`logEpoch`；v1 中 `workspaceId = rootSessionId`，不新增 workspace 实体。
- 命令走 HTTP：send / stop / queue / guide / resolveInteraction，返回 ACK；前端 pending registry 只对账，不自动重放。
- 前端 `WorkspaceConnectionRegistry`：每 workspace 一条连接，多个 pane 只持 lease。
- `ConversationProjectionStore`：snapshot 整体替换；delta 仅在 `seq` 连续时 apply；gap/epoch 变化时重新 snapshot。
- 退役 `follow_idle` 驱动的 1 秒重连；空闲连接保持，由服务端心跳维持。

**验证**：同一 session 同时开两个入口只有一个订阅；两标签页最终行集合一致；断开 30s 后重连不重复。

### R3：ConversationTimeline 与 row renderer

- `buildTurnRenderUnits` 只做分组/布局，不造事实。
- `ConversationRowView` 按 kind 分发，复用现有工具卡、文件卡、Markdown、HITL 叶子组件。
- 虚拟化只作用于历史行；live tail 独立渲染，避免每帧 remeasure。
- 终态行单向锁；完成工具组不显示扫光；轮次边界有明确间距与 header。

**验证**：重复正文 0、完成态回退 0、轮次边界识别 100%、500 行滚动稳定。

### R4：命令、队列、HITL 与 Composer

- Composer 只提交命令与乐观 `userInput` 行；ACK 返回稳定 `rowId` 后替换临时行，不按文本去重。
- 队列支持编辑、删除、立即发送、暂停、恢复、重排。
- HITL 同时存在 `hitl` row 与 `pendingInteractions` session state，共享 `interactionId`；刷新后一起恢复。

**验证**：重复提交、ACK 丢失、刷新、断网均不产生重复用户行或悬挂交互。

### R5：SessionPane 与多入口统一

- 主会话、左侧会话树、右侧 Agent 面板、预览统一为 `SessionPane(sessionId)`。
- tab 只保存 `sessionId` / `childSessionId`；删除 `renderAgentTab` 对主会话 `chatList` 的扫描。
- 子会话未建立时显示“正在建立”，终态无身份才显示“不可用”；区分加载中与确实没有轨迹。

**验证**：任意入口打开同一子会话，rowId/顺序/状态一致；三层嵌套全部可见。

### R6：子 Agent 独立会话与递归派发

- 父会话 `subagent` 行只带摘要与 `childSessionId`；子会话是独立 `SessionPane`。
- 子 Agent 再派发子 Agent 复用同一逻辑；不复制父级工具树。
- 子 Agent 目录运行态来自 projection，历史态来自 durable index。

**验证**：3 层/4 层嵌套、并发上限拒绝、完成、刷新恢复、空态语义全部正确。

### R7：WorkspaceFileProjection 与实时文件树

- 独立 workspace 文件投影：文件版本、来源 Agent、更新时间、目录 generation。
- 主 Agent、后台 Agent、任意层级子 Agent、用户与外部进程的变更都进入同一投影。
- 工具卡只显示 artifact 引用；文件预览与左侧文件列表指向同一文件事实。
- 删除现有 `WorkspaceFileUiEventAdapter` 的“根会话转发”语义；改由 workspace watcher / 文件事件直接更新投影。

**验证**：文件写入后 ≤ 2s 出现；刚创建即可预览；旧 response 覆盖新 generation 的次数为 0。

### R8：性能、可观测性与诊断

- 指标：projection 行数、首帧耗时、snapshot 次数、gap 次数、delta 丢弃、重连、文件 generation 拒绝。
- 长会话分页、turn navigator、会话内搜索、未读定位。
- 隐藏 pane 保留数据但降低刷新频率；只有可见 pane 高频渲染。

**验证**：500 行首屏 ≤ 2s；100+ 工具行稳定；无持续重连。

### R9：旧链路删除与文档收口

- 删除 `combineData`、`chat.tasks`、`multiAgent.tasks`、`handleTaskData`、`projectChatWithTimelineSource` 的新链路依赖与实现。
- 删除旧 run timeline SSE、按 session 的 follow_idle 重连、预览扫卡路径。
- `resultMap` 信封退役按 `docs/plans/active/2026-12-09-resultmap-retirement-typed-stream-event-plan.md` Phase 6 执行（T120–T130）：新实时链路与回放不得再生产 `resultMap`，清理范围包括 `AgentSessionPrinter`、`BaseAgentStreamEventHandler`、后台控制帧、文件事件和 `ReplayProjector` 系；旧账本读取兼容也已删除，读取端只认扁平字段与显式 `stage`。
- 更新 `docs/architecture/timeline-render-contract.md`、`session-preview-contract.md`、`agent-stream-accumulator-contract.md`、`frontend-architecture.md`、`database-schema.md`、`event-catalog.md`、`api-catalog.md`、`test-suite-map.md`、`known-drift.md`。
- 运行 `scripts\check-docs.ps1`，确保 `failures: 0`、`broken links: 0`。

**验证**：全仓库搜索旧符号无生产引用；新链路生产端无 `resultMap` 写入；入口 e2e、parity、文件实时、HITL 恢复全部通过。

## Migration & Rollout

```text
R0 协议/fixture（不改 UI）
  ↓
R1 shadow SessionProjection（只读对比）
  ↓
R2 shadow store（只读会话）
  ↓
R3/R4 主会话灰度
  ↓
R5/R6/R7 入口、子 Agent、文件树逐项切换
  ↓
R8 性能/可观测性
  ↓
R9 删除 legacy
```

- 开发期使用单一 feature flag（如 `VITE_CONVERSATION_PROJECTION`）做新旧对照；切换默认并验收后删除旧链路。
- 迁移只新增结构化字段与索引，不改写既有业务事实；projection 不落库。
- 若启用物化 row cache，必须先证明内存 projection + cold replay 不达标；缓存必须可 drop/rebuild，并以 ledger 重建为准。

## Test Strategy

| 层 | 用例 |
|---|---|
| 协议 | row schema golden、未知字段忽略、未知 kind fallback、主版本拒绝 |
| 归约 | live/cold parity、重复 delta 幂等、终态不回退、turn/run 边界 |
| 传输 | workspace 单连接、topic 过滤、gap 触发 snapshot、epoch 变化、断线 30s |
| 命令 | send/stop/queue/guide/resolve ACK、重复命令、ACK 丢失对账 |
| 入口 | 主会话/会话树/右侧面板/预览同一 session 行集合一致 |
| 子 Agent | 3 层嵌套、运行中身份、完成态、刷新恢复、空态语义 |
| 文件 | 新建/修改/重命名/删除、刚创建预览、旧 generation 拒绝、外部修改 |
| 性能 | 500 行首屏、100+ 工具行、流式长文本、隐藏 pane |

## Risks & Mitigations

| 风险 | 影响 | 缓解 |
|---|---|---|
| 协议改造与前端切换不同步 | 页面不可用 | 同版本协调升级；feature flag 只用于开发对照；错误版本明确拒绝 |
| 内存 projection 冷启动慢 | 长会话首屏超时 | 分页 + 尾窗 snapshot；基准不达标再启用可重建物化缓存 |
| 子 Agent 身份仍依赖结束态 JSON | 运行中下钻失败 | 派发开始即写结构化 `child_session_id` / `child_request_id` |
| 文件 watcher 抖动/乱序 | 文件树回退 | generation + 最后成功写入生效；旧响应拒绝 |
| 多入口重复订阅 | 连接与内存放大 | 每 workspace 单 transport + session lease 引用计数 |
| 旧链路删除不彻底 | bug 回流 | R9 全仓符号扫描 + 入口 e2e；不保留适配器 |

## Complexity Tracking

| Violation | Why Needed | Simpler Alternative Rejected Because |
|---|---|---|
| 服务端常驻内存 projection + lease | 实时与冷启动必须共用同一归约，且多入口共享同一事实 | 每次请求从 ledger 全量重放会让流式与刷新产生两套语义，重复问题无法根治 |
| workspace 级 SSE 多 topic | 会话、子会话、文件、任务索引需要同一事实通道，且空闲不能周期性重连 | 按 session/按 run 建流会随入口数量放大连接，follow_idle 语义已被证明会诱发 1 秒重连循环 |

## Documentation Impact

实施阶段必须同步更新：

- `docs/architecture/timeline-render-contract.md`：row 所有权、snapshot/delta、终态锁
- `docs/architecture/session-preview-contract.md`：子 Agent 独立会话、身份来源、空态
- `docs/architecture/agent-stream-accumulator-contract.md`：实时/回放同源归约
- `docs/architecture/frontend-architecture.md`：per-session store、workspace transport
- `docs/reference/database-schema.md`：tool invocation 子会话身份列
- `docs/reference/event-catalog.md` / `api-catalog.md`：workspace stream、命令 ACK、topic
- `docs/reference/test-suite-map.md`：新增 fixture、parity、e2e
- `docs/architecture/known-drift.md`：旧链路退役与不可重建历史说明

## Completion Report

- Branch: `032-agent-conversation-projection`
- Plan: `specs/032-agent-conversation-projection/plan.md`
- Generated: `research.md`、`data-model.md`、`contracts/`、`quickstart.md`
