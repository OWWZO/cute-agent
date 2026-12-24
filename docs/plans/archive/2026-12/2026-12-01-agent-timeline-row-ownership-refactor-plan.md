---
title: Agent 执行轨迹行模型与单一投影重构计划（对齐 ZCode）
type: plan
status: draft
owner: wwz
created: 2026-12-01
last_reviewed: 2026-12-01
scope: ui + trigger + case + domain + app + docs
---

# Agent 执行轨迹行模型与单一投影重构计划（对齐 ZCode）

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-12-01  
范围：`D:\Java Code\ai-agent\Cute-agent`  
参考仓库：`D:\zcode\zcode\ZCode-main`（只读参考，不引入依赖）  
状态：待确认；确认后把 frontmatter 改为 `active` 并按 P0 → P1 开始实施

关联文档：

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/session-trace-merge-contract.md`
- `docs/architecture/agent-stream-accumulator-contract.md`
- `docs/architecture/session-preview-contract.md`
- `docs/architecture/frontend-architecture.md`
- `docs/reference/test-suite-map.md`

---

## 0.1 与既有计划的关系

本计划不是另起一套修复，而是把
`docs/plans/active/2026-11-30-subagent-identity-preview-and-run-boundary-root-fix-plan.md`
已经确定的“子 Agent 身份、预览状态机、run 边界、终态锁”收敛到同一个行模型上。

边界如下：

- **11-30 计划继续负责事实来源与状态语义**：结构化 `childSessionId` / `childRequestId`、
  `IDENTITY_PENDING` 等预览五态、run 触发来源、终态单向锁，不在本计划重复实现。
- **本计划负责渲染事实的所有权**：canonical timeline row 是唯一过程事实；
  主会话、右侧 Agent 面板、左侧会话树、会话预览统一消费同一份行数据。
- **已落地的 11-30 P0/P1/P2 直接复用**：本计划只消费稳定的子会话身份，不再新增第二套身份字段，
  也不重新引入“扫描父会话 chatList 补身份”的路径。
- **11-30 P4/P6 与本计划 P2/P4 的交界**：
  - 如果 11-30 的 run 分组和子会话轨迹投影已经稳定，本计划直接以它为上游；
  - 如果尚未稳定，先由 11-30 计划完成事实层修复，再执行本计划 P2/P4；
  - 本计划只在其上做 run timeline-only 渲染和入口统一，不并行维护两套 run/turn 真相。
- **重复施工禁令**：实施本计划前先核对 11-30 计划第 14 节“实施记录”；
  同一项能力只能有一个 owner，后执行的一方只允许引用、验证或删除旧路径，不能重新造一套。

---

## 0. 一句话目标

把 Cute-agent 的执行轨迹从前端“收到事件后自己拼对话”，改成 ZCode 式的“服务端归约成自包含行，前端只存行、只画行”；先在主会话落地，再统一子 Agent 面板、会话预览和左侧会话树，最后删除 legacy 双投影链路。

---

## 1. 背景与问题

### 1.1 用户可见现象

当前前端反复出现下面几类问题：

1. 同一段助手正文在一条执行轨迹里出现两次。
2. 子 Agent 完成后，右侧预览面板计时仍在走。
3. 已经完成的工具组仍然有扫光；单个工具卡也可能停在运行态。
4. 从子 Agent 面板点孙 Agent 卡，进入新 tab 后显示“历史身份缺失”。
5. 从左侧会话树进入子会话，能看到提示词和最终回复，但中间执行轨迹为空。
6. 同一轮 run 在子 Agent 结果回传/续跑后，上一轮最终回复被替换，看起来只剩一轮。
7. 主会话、左侧会话树、右侧 Agent 面板对同一段轨迹的展示不一致。

这些现象不是同一个 React 组件的样式问题，而是同一条数据链路的多个入口在各自重建事实。

### 1.2 当前链路

```text
Agent 运行时事件
   │
   ├─ legacy SSE eventData
   │      ↓
   │   combineData（前端状态机）
   │      ├→ chat.multiAgent.tasks
   │      ├→ chat.conclusion
   │      └→ handleTaskData → chat.tasks / taskList
   │
   └─ TimelineItemView（canonical 时间线）
          ↓
      useSessionTimeline / TimelineStore
          ↓
      projectChatWithTimelineSource / buildSessionTimelineChat
          ↓
      chat.tasks
          ↓
   deriveAgentProcessTaskModel（合并所有组）
          ↓
   segmentProcessSteps
          ↓
   AgentStepTimeline
```

关键点：

- 同一帧实时数据同时被补成 timeline 信封，但 legacy `resultMap.eventData` 仍然保留：  
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentTimelineFrameEnricher.java:11`
- 前端仍在用 `combineData` 重建任务、子 Agent 和结论：  
  `ui/src/utils/chat.ts:86`
- `agent_stream` 仍然在前端按 `moreRounds` 封口到任务组：  
  `ui/src/utils/chat.ts:993`
- 分组身份 `taskId` 是每个投影实例随机生成的 UUID：  
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/stream/AgentStreamAccumulator.java:80`
- 实时投影和账本回放各自创建一个 accumulator：  
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java:76`  
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ReplayProjector.java:35`
- 前端按 `taskId` 找组，`agent_stream` 去重只在目标组内进行：  
  `ui/src/utils/chat.ts:1183`  
  `ui/src/utils/chat.ts:1067`
- 派生层再把所有组的 children 合并：  
  `ui/src/components/Dialogue/agentProcessModel.ts:1216`
- 运行中续绑时，seedChat 可能已有账本轨迹，但实时流又从 0 全量回放：  
  `ui/src/components/ChatView/useConversationStream.ts:1288`
- 子 Agent 预览仍要回主会话 `chatList` 里扫描父卡：  
  `ui/src/components/ChatView/index.tsx:450`  
  `ui/src/components/ChatView/index.tsx:1725`

### 1.3 根因

#### 根因一：事实所有者不唯一

同一份运行事实，同时存在至少三套消费形态：

1. legacy `eventData` → `combineData` → `chat.multiAgent.tasks/conclusion`
2. canonical `TimelineItemView` → `TimelineStore` → `chat.tasks`
3. 派生层 `handleTaskData` → `taskList` / `chat.tasks`

每套形态都有自己的身份、顺序和状态合并规则。React 组件只是最后照着一份已经被重复写入的数据画图。

#### 根因二：身份不是协议事实

- `agent_stream` 的助手段身份依赖 `llmInvocationId`、provider `messageId`、`react:<round>`、正文文本等多种回退。
- 任务组身份依赖随机 `taskId`，实时和回放必然不同。
- 子 Agent 身份依赖父会话 `chatList` 扫描和打开瞬间快照。

身份一旦不是协议里的稳定字段，去重就只能靠“同组 + 同文案 + 同轮次”这类启发式，边界一多就会重复或误合并。

#### 根因三：客户端在合并两个投影

ZCode 的重连由服务端裁决 `resume` 或 `snapshot`；Cute-agent 目前在客户端合并：

- `mergeTimelineItems(history, live)`
- seedChat + 全量 replay
- `projectChatWithTimelineSource` 覆盖 `chat.tasks`

客户端的合并规则越多，越容易在“历史晚到、实时重复、断线重连、切换入口”时产生重复或半截状态。

#### 根因四：入口层各自解析身份

主会话、右侧 Agent 面板、左侧会话树、会话预览各自决定“从哪里找这张卡”。叶子渲染是公用的，但宿主层的身份来源和空态判断没有统一。

### 1.4 ZCode 参考实现

ZCode 的相关链路如下：

```text
SessionEvent（append-only 事件日志）
        ↓
ProductProjection（CLI/runtime 侧唯一 reducer）
        ↓
ConversationDelta[]（5 种操作）
        ↓
TopicPublisher（同一份 delta 日志，按端过滤）
        ↓
ConversationProjectionStore（每 session 一个只读 store）
        ↓
ConversationRow[]（rowId / entityId / turnId / kind / state）
        ↓
buildConversationTurnRenderUnits（纯函数）
        ↓
ConversationRowView（按 kind 分发）
```

可借鉴的关键实现：

| 能力 | ZCode 位置 | 可借鉴点 |
|---|---|---|
| 行自包含 | `packages/shared/src/zcode-protocol-v4/rows.ts:1` | 渲染一行不需要看别的行 |
| 稳定行身份 | `packages/shared/src/zcode-protocol-v4/rows.ts:9` | `rowId` 是事件日志的确定性纯函数 |
| 助手正文行 | `packages/shared/src/zcode-protocol-v4/rows.ts:152` | 一条模型 response 一条正文行 |
| 工具行 | `packages/shared/src/zcode-protocol-v4/rows.ts:191` | 工具状态是封闭枚举 |
| 子 Agent 行 | `packages/shared/src/zcode-protocol-v4/rows.ts:248` | 只带 `childSessionId`，不塞子行 |
| 5 种 delta | `packages/shared/src/zcode-protocol-v4/delta.ts:53` | 结构变化换整行或 snapshot，不做字段级 patch |
| 客户端 apply | `packages/shared/src/zcode-protocol-v4/apply.ts:36` | 纯函数语义，客户端不得加分支 |
| 单一 reducer | `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/product-projection.ts:2488` | 流式正文只 append 到当前行 |
| 客户端 store | `packages/ui/src/v4/conversationProjectionStore.ts:1` | snapshot 替换；delta 只在 seq 连续时 apply |
| 冷启动复用 | `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/transcript-hydration.ts:1` | 实时和冷恢复共用同一归约器 |
| 纯渲染派生 | `packages/ui/src/v4/conversationTurnRenderUnits.ts:32` | 只分组，不产生对话事实 |
| 按 kind 分发 | `packages/ui/src/v4/ConversationRowView.tsx:2068` | 一个 switch 渲染所有行 |
| 每 session store | `packages/ui/src/v4/sessionDataLayer.ts:1` | 引用计数租约；多 pane 共享同一 store |
| 子会话入口 | `packages/ui/src/app-shell/SubagentSessionSidePane.tsx:41` | 子 Agent 就是另一个 `SessionPane` |

### 1.5 为什么 ZCode 的结构不容易出重复 bug

1. 助手正文从第一帧起就是一条 `assistantText` 行，流式只 append 到同一个 `rowId`。
2. 新模型回复必然新 `rowId`，不存在“把同一段正文封口到另一个容器”的步骤。
3. 重连时客户端携带 `{logEpoch, seq}`；服务端决定 resume 或 snapshot，客户端不把历史帧重新灌进已有状态。
4. 行身份不依赖 provider messageId，也不依赖随机 taskId。
5. `turnId` 只是行标签，不是容器；不会因为换组把同一行复制到两个数组。
6. 子 Agent 是独立 session，父会话只保留一行摘要；不存在父卡扫描失败就丢身份。

ZCode 也有大量历史补丁和复杂注释，它不是“没有 bug”，而是**同一类 bug 只需要在一个 reducer 里修**。

---

## 2. 目标与非目标

### 2.1 目标

1. **单一事实源**：当前 run 的执行轨迹只从 canonical run timeline 渲染。
2. **单一写入方**：服务端投影负责产生行；前端只产生 optimistic 用户输入，不产生助手/工具/子 Agent 事实。
3. **稳定身份**：助手正文用 `llmInvocationId`/`assistantResponseId`，工具用 `toolCallId`，子 Agent 用 `childSessionId`。
4. **轮次是标签**：turn/run 只作为行上的标签，不再作为前端移动事实的容器。
5. **入口统一**：主会话、右侧 Agent 面板、左侧会话树、会话预览使用同一个 run timeline 视图和同一套身份解析。
6. **状态有锁**：完成、失败、取消是单向终态，UI 不因迟到帧重新回到运行态。
7. **可验证、最终单轨**：开发期可以用 feature flag 切换验证，但新链路验收后直接删除旧链路；
   不保留长期双轨或前端兼容适配器。

### 2.2 非目标

- 不重写 `ProcessSegmentView`、`ToolCallBlocks`、文件预览等视觉组件。
- 不复制 ZCode 的 Electron/CLI/RPC/工作流行模型。
- 不改变 Execution Ledger 作为持久事实源的定位。
- 不保留旧前端链路和兼容适配器；旧历史 run 也必须由新的 session projection
  从 Execution Ledger 重建。无法重建的旧数据明确显示不可用，不引入旧渲染路径。
- 不改变认证、会话权限、文件产物协议。
- 不在 P0/P1 阶段动数据库结构。
- 不为了“看起来统一”而删除现有可用的 deep research、PlanSolve、HITL 展示。

---

## 3. 成功标准

### 3.1 架构不变量

- 一条 run 的执行轨迹只能有一个 render store。
- 同一 `llmInvocationId` 的助手正文在所有入口只能出现一次。
- 同一 `toolCallId` 的工具卡在所有入口只能出现一次。
- 子 Agent 只能通过 `childSessionId` 打开子会话轨迹，不允许扫其他会话的 `chatList` 找身份。
- `taskId` 不再作为助手段去重身份；它只允许作为排序/分组提示。
- 终态 item 不允许回退到 `RUNNING`。
- 旧数据也必须在新 projection 中重建；不得用前端文本匹配或旧 chat 状态机兜底。

### 3.2 用户可见

- 新会话首请求、刷新、断线重连、子 Agent 续跑后，执行轨迹里的助手正文不重复。
- 子 Agent 面板、左侧会话树、主会话 Agent 列表打开同一子会话，看到相同数量的轨迹项。
- 子 Agent 完成后，计时停止；工具组和工具卡不再扫光。
- 已完成的 run 不会因为迟到帧重新出现“工作中”状态。
- 从子 Agent 面板点孙 Agent，不再误报“历史身份缺失”；没有子会话时显示“本次派发没有创建子会话”。

### 3.3 测试

- 新增失败用例先红后绿：
  - 不同 `taskId`、相同 `llmInvocationId` 的两次 `isFinal` 只保留一条助手正文。
  - 两个 task group 包含同一助手段身份，派生后只出现一段。
  - 同一 `toolCallId` 在 seed 与 live replay 中各出现一次，只保留一张工具卡。
- live vs replay 契约测试：同一 fixture run 的 `itemId`、`kind`、`orderKey`、`status`、`turnId`、`assistantResponseId` 语义一致。
- 现有 UI 全量测试基线不回退。
- 目标 Java 测试通过。

### 3.4 稳定性与性能

- 运行中刷新/重连不允许触发“全量 replay 再叠一遍”的重复请求。
- 500 条 item 的 run 滚动和展开不出现明显卡顿。
- 重连恢复只允许一次 snapshot 或一次连续 resume，不允许前端自行拼接两套完整轨迹。

---

## 4. 目标架构

### 4.1 目标链路

```text
Execution Ledger / live runtime events
        ↓
RunTimelineProjection（唯一 reducer，实时与冷启动共用语义）
        ↓
ConversationRow[]（对外 wire 行；服务端由 TimelineItemView 映射）
        ↓
RunTimelineSnapshot（全量替换）
        +
TimelineDelta（item upsert / append / status / remove）
        ↓
RunTimelineStore（每个 session/run 一个，可共享）
        ↓
buildRunRenderUnits(items)（纯函数，只分组）
        ↓
RunTimelineView（按 kind 分发，复用现有视觉组件）
```

### 4.2 行契约

对外定义独立 wire `ConversationRow` v1；`TimelineItemView` 只作为内部投影 DTO 映射到它，不直接决定协议形状。

目标字段：

| 字段 | 用途 | 当前状态 |
|---|---|---|
| `rowId` | session 内稳定展示身份；同一实体只允许一个 row | 待加 |
| `entityId` | 业务实体身份（`llm:<id>` / `tool:<id>` / `artifact:<id>` / `subagent:<sessionId>`） | 待加 |
| `itemId` | 内部投影项身份；映射到 `rowId` 或作为兼容锚点 | 已有 |
| `runId` | 所属 run | 已有 |
| `turnId` | 轮次标签，默认 `requestId`；后续可拆分 product turn | 待加 |
| `assistantResponseId` | 同一模型 response 的正文/思考/工具共享 | 待加 |
| `kind` | `assistantText` / `reasoning` / `toolCall` / `artifact` / `plan` / `hitl` / `subagent` / `systemNotice` | 已有内部枚举，需映射 |
| `status` | 行状态，封闭枚举 | 已有 |
| `payload` | 自包含渲染数据 | 已有，需保证 live/cold 同构 |
| `orderKey` | 稳定顺序 | 已有 |
| `parentRowId` | 嵌套关系，仅用于工具/产物，不用于子 Agent 注入 | 待加 |

### 4.3 与 ZCode 的映射

| ZCode | Cute-agent 目标 | 说明 |
|---|---|---|
| `ConversationRow` | `ConversationRow`（wire v1） | 独立协议类型；内部 `TimelineItemView` 只做映射 |
| `rowId` | `rowId` | 稳定展示身份；`orderKey` 只排序，不参与身份 |
| `turnHeader` | `runId` + run snapshot metadata | 先以 run 为 turn；需要时再加 turn header |
| `assistantText` | `ASSISTANT_MESSAGE` | 一条模型 response 一条 item |
| `reasoning` | `REASONING` | 已有 |
| `toolCall` | `TOOL_CALL` | 已有 |
| `artifact` | `ARTIFACT` | 已有 |
| `subagent` | `SUBAGENT` | 只带 `childSessionId` |
| `ConversationDelta` | `TimelineItem` upsert/batch | 先复用现有 item 流，后续加 `fromSeq/toSeq` |
| `ConversationProjectionStore` | `RunTimelineStore`（新） | 以 `TimelineStore` 为基础 |
| `SessionDataLayer` | `SessionTimelineLease`（新） | 每 session 共享一个 store |
| `ConversationRowView` | `RunTimelineView`（新） | 复用 `ProcessSegmentView` / `ToolCallBlocks` |

### 4.4 当前实现与目标的差距

| 能力 | 当前 | 目标 | 差距 |
|---|---|---|---|
| 单一 render store | `combineData` + `TimelineStore` 两套 | 只有 run timeline store | 需要 UI 收口 |
| 助手正文身份 | `llmInvocationId` / `messageId` / 文本回退 | 只认 `llmInvocationId` 或显式 `assistantResponseId` | 需要协议字段 |
| 任务分组 | 随机 `taskId` + `multiAgent.tasks` | `turnId` 标签 + rows | 需要后端补字段 |
| 实时/历史 | 两套 projector | 一套语义，两个输入适配器 | 需要后端 unification |
| 子 Agent | 父会话嵌套 + 面板扫描 | `subagent` 行 + 子 session | 需要入口改造 |
| 状态 | `chat.loading` + 工具状态合并 | row status + run snapshot state | 需要状态收口 |
| 入口 | ChatView / AgentDetailPanel / Preview 各自投影 | 同一个 RunTimelineView | 需要组件统一 |

---

## 5. 设计决策

### D1：对外 `ConversationRow` 是唯一 wire 行，内部 DTO 只做映射

对外协议单独定义 `ConversationRow` v1 schema，包含稳定 `rowId`、`entityId`、`turnId`、`runId`、`kind`、`status`、`orderKey` 和自包含 `payload`。
`TimelineItemView` 仍可作为服务端内部投影 DTO，但不得直接决定 wire 形状，也不得把内部字段名、旧 `phase` 语义或 `eventSeq` 泄漏成前端事实模型。
前端执行轨迹只消费 typed row，不再读 `chat.tasks` / `multiAgent.tasks` 作为过程事实。

理由：wire schema 一旦与内部 item 同构，后续任何内部重构都会变成协议破坏；独立 schema 才能让未知字段忽略、未知 kind fallback 和主版本拒绝有明确落点。

### D2：事实由服务端归约，前端不造行

前端只允许产生 optimistic 用户输入和本地 UI 偏好（展开/折叠、选中 tab、滚动位置）。助手正文、工具状态、子 Agent 生命周期、结论都必须由服务端投影产生。

### D3：身份必须来自协议字段

- 助手正文：`llmInvocationId` / `assistantResponseId`
- 工具：`toolCallId`
- 子 Agent：`childSessionId`
- 产物：`artifactId`

禁止用正文文本相等作为常规去重手段。新链路不使用文本回退；
旧历史 run 也由新的 session projection 从 ledger 重建，不保留旧兼容适配器。

### D4：`taskId` 降级为排序提示

`taskId` 不再参与“这条助手正文是否已经存在”的判断。它可以继续用于同一 run 内的展示分组，但不能作为跨实时/回放的稳定身份。

### D5：turn/run 是标签，不是容器

前端不允许为了展示轮次把行从 A 组移动到 B 组。轮次通过 `runId`/`turnId` 排序和分组；行的 `itemId` 和顺序不变。

### D6：子 Agent 是独立会话

父会话只保留一条 `SUBAGENT` 行和 `childSessionId`。子轨迹通过子 session 的 run timeline 读取；父会话不注入子 item，也不通过父卡扫描推导身份。

### D7：snapshot 替换，delta 接续

首屏、刷新、断档恢复使用完整 run snapshot；实时更新只接受与当前水位连续的 delta。断档时清空/重订阅，不允许在前端把两段完整轨迹拼接。

### D8：终态是单向锁

`ASSISTANT_MESSAGE` / `TOOL_CALL` / `SUBAGENT` 的 `COMPLETED`、`FAILED`、`CANCELLED` 不允许回退到 `RUNNING`。迟到帧只能补元数据，不能重开运行态。

### D9：legacy 直接删除，不做长期适配器

`combineData`、`handleTaskData`、`projectChatWithTimelineSource` 不保留双轨兼容。
新链路完成后直接删除这些前端事实重建路径；历史 run 由新的 session projection 从 Execution Ledger 重建。

### D10：入口统一，不做会话扫描

Agent tab 只存 `childSessionId` / `sourceSessionId` 这类稳定身份；打开时直接读对应 session 的 timeline。禁止 `renderAgentTab` 扫描主会话 `chatList` 来补身份。

### D11：每个 workspace 一条复用 SSE，按 topic 订阅

传输层不再按 session 建多条流。每个 workspace 维持一条复用 SSE 连接，通过订阅命令选择
`conversation`、`files`、`taskIndex` 三个 topic；命令仍走 HTTP + ACK。
`follow_idle`、1 秒重连和“收到帧后关闭”不作为正常空闲语义保留。

理由：会话、子会话、文件树、任务索引共享同一条事实通道后，入口数量不再放大连接数，
空闲期也不会形成建连循环。

### D12：文件树是独立 `WorkspaceFileProjection`

文件树不复用 conversation snapshot/delta，也不靠工具卡或主会话转发。
它代表整个 workspace，拥有独立 generation、snapshot/delta 和 topic；Agent、用户与外部进程的变更都进入同一投影。
并发写入以最后一次成功写入生效，用 generation 拒绝陈旧列表和预览响应，不做自动合并。

### D13：首版单实例、同版本协议

首版只支持单实例部署；同一 workspace/session 必须路由到同一实例，不承诺跨实例共享投影。
前后端只保证同版本协议；旧客户端收到明确的不支持错误，不做生产双协议兼容。

### D14：多标签页最终收敛

同一 workspace 下的多个标签页/窗口共享服务端事实；允许短暂延迟，但刷新后必须收敛到同一行集合。
任一标签页的旧快照或迟到 delta 不得覆盖另一标签页已应用的新状态。

---

## 6. 实施步骤

### P0：基线与失败用例（先做，不改可见行为）

目标：把“重复”和“身份漂移”固化成测试，避免后面边改边猜。

修改点：

- `ui/src/utils/chat.test.ts`
  - 新增：同 `requestId`、同 `llmInvocationId`、不同 `taskId` 的两次 `isFinal`，期望只保留一条 `agent_stream`。
  - 新增：同一 `toolCallId` 在 seed 与 live replay 中各出现一次，期望只保留一张工具卡。
- `ui/src/utils/timeline/timelineStore.test.ts`
  - 新增：snapshot 替换、append 增量、重复 `itemId` 幂等、终态不回退。
- `ui/src/utils/chat/sessionTimelineChat.test.ts`
  - 新增：canonical 投影不会被 legacy chat 的重复任务污染。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReplayAgentStreamRowModelTest.java`
  - 新增：live 与 replay 的助手正文 `itemId` / `kind` / `status` 语义一致。

验收：

- 至少一个用例在修复前失败，修复后通过。
- 记录当前 UI 全量测试基线；不把基线数字写死到文档。
- 不改生产代码，不改数据库。

回滚：只新增测试，无回滚风险。

---

### P1：止血，助手正文与工具卡跨组去重

目标：在不大改 UI 的前提下，先消掉最明显的重复展示。

修改点：

- `ui/src/utils/chat.ts`
  - 新增 `readLlmInvocationId()` / `resolveAssistantSegmentIdentity()`。
  - `handleAgentStreamMessage` 封口前先扫描**所有组**：
    - 命中同 `llmInvocationId` 的 `agent_stream`：原位更新正文和元数据，不新建第二段。
    - 没有 `llmInvocationId` 时才回退 `messageId`；再回退“同轮次 + 正文完全一致”（仅旧数据）。
  - `handleToolCallMessage` / `mergeToolCallStreamingTask` 增加跨组 `toolCallId` / `streamToolKey` 解析。
- `ui/src/utils/chat.test.ts`
  - 覆盖 P0 新增用例。

验收：

- 重复助手正文用例通过。
- 现有工具卡、子 Agent、PlanSolve 测试不回退。
- P0 阶段没有改变 `taskId` 的生成逻辑，也没有新增数据库字段；子会话身份列已在 11-30 落地，R1 直接复用。

回滚：单文件开关回退；如果跨组工具解析风险大，可先只上助手正文，工具卡放到 P3 一起做。

说明：P1 是止血，不是最终架构。P2 之后新 UI 不再依赖这段逻辑。

---

### P2：主会话改为 run timeline-only 渲染

目标：当前 run 的执行轨迹只从 canonical run timeline 渲染；legacy `chat.tasks` 不再参与主过程展示。

新增：

- `ui/src/utils/timeline/runProcessModel.ts`（名称可调整）
  - 输入：`AgentTimelineItem[]`、run status、now。
  - 输出：与 `AgentStepTimeline` 兼容的 `ProcessSegment[]` / `ProcessStepRow[]`。
  - 规则：
    - 只按 `itemId`、`kind`、`orderKey`、`status`、`contentMode` 派生。
    - 助手正文只取 `ASSISTANT_MESSAGE` item。
    - 工具只取 `TOOL_CALL` item。
    - 子 Agent 只取 `SUBAGENT` item，不合并子 item。
    - 不做正文文本去重。
- `ui/src/components/Dialogue/RunTimelineView.tsx`（或复用 `AgentStepTimeline` 增加 `items` prop）
  - 复用现有 `ProcessSegmentView` / `ToolCallBlocks`，只替换数据入口。

修改：

- `ui/src/components/ChatView/index.tsx`
  - `canonicalMainSource` 存在时，最后一个 run 的过程区只使用 canonical items。
  - 不再因为“canonical 比 legacy 少”而回退到 legacy 重复数据。
  - canonical 尚未到时显示 `轨迹加载中`，不允许把 legacy 重复 chat 当成 fallback。
- `ui/src/components/Dialogue/index.tsx`
  - 接收 `runTimelineItems` / `runStatus`；有 items 时使用新模型，不再调用 `buildConversationTaskData` 补过程。
- `ui/src/components/Dialogue/AgentStepTimeline.tsx`
  - 增加 `model` 入参或拆分出纯展示组件，避免组件内部再读 `chat.tasks`。

开关：

- 新增 `VITE_RUN_TIMELINE_ROWS`，默认 `0`。
- 先开发环境开启验证；P2 验收通过后默认 `1`。
- P4 删除开关和 legacy 分支。

验收：

- 主会话重复正文用例通过，即使底层 chat 仍有重复任务。
- 中间轮正文、工具卡、PlanSolve、deep research、HITL 展示不回退。
- 刷新/断线重连后过程区不再出现两份相同助手正文。
- 现有 `AgentStepTimeline` 静态渲染测试保持。

回滚：`VITE_RUN_TIMELINE_ROWS=0` 回到旧渲染；后端不改，随时可回。

---

### P3：补齐行元数据，统一 live / cold 语义

目标：让实时投影和账本回放产出同一组稳定行身份；为入口统一和 legacy 退役提供协议基础。

后端字段：

- `TimelineItemView` / `AgentSessionStreamFrame` 增加：
  - `turnId`：默认 `runId`，后续可扩展 product turn。
  - `assistantResponseId`：默认 `llmInvocationId`，用于把同一次模型回复的正文、思考、工具归组。
- `ai_agent_timeline_item` 增加可空列：
  - `turn_id varchar(128) NULL`
  - `assistant_response_id varchar(128) NULL`
- 同步：
  - `Cute-agent-app/src/main/resources/db/schema.sql`
  - 新增 migration SQL
  - `timeline_item_mapper.xml`
  - `TimelineItem` 实体
  - `TimelineItemView`

投影：

- `TimelineItemProjection.projectEvent`
  - `turnId` 从 eventData 或 runId 取。
  - `assistantResponseId` 从显式字段或 `llmInvocationId` 取。
  - 助手正文 itemId 固定为 `llm:<llmInvocationId>`；不要因为 provider messageId 改变。
- `ReplayProjector.buildLlmReplayEvent`
  - 输出相同的 `turnId` / `assistantResponseId`。
  - 助手正文 itemId 与 live 一致。
- `TimelineFactAssembler.enrich`
  - 不覆盖投影身份，只补展示数据。

契约测试：

- 新增 `TimelineLiveReplayParityTest`（名称可调整）：
  - 同一 fixture run 分别走 live enrich 与 history replay。
  - 比较 `itemId`、`kind`、`turnId`、`assistantResponseId`、`orderKey`、`status`、`contentMode`、助手正文文本。
  - 允许 `eventSeq`、传输字段不同。

验收：

- 新字段只增不改，旧 run 不报错。
- live / replay 契约测试通过。
- P2 的 render model 可以直接使用 `turnId` / `assistantResponseId`，不再从 payload 猜。

回滚：字段可空；代码回退不影响旧数据。

---

### P4：入口统一，子 Agent 走独立会话

目标：主会话、右侧 Agent 面板、左侧会话树、会话预览使用同一个 `RunTimelineView` 和同一套身份解析。

新增：

- `ui/src/components/Dialogue/SessionTimelineView.tsx`（或 `RunTimelineView`）
  - props：`sessionId`、`requestId`、`runStatus`、`items`、`onOpenAgent`、`onOpenFile`。
  - 内部只调用 `runProcessModel`，不读 `chat.tasks`。
- `ui/src/hooks/useSessionTimelineLease.ts`（可选）
  - 每 session 共享一个 timeline controller/store，引用计数。
  - 同一子会话从左侧、右侧、预览打开时复用同一份 items。

修改：

- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - 不再自己拼 `chat` / 扫父卡；只负责拿到 `childSessionId` 并渲染 `SessionTimelineView`。
  - 空态区分：
    - 正在建立子会话
    - 没有创建子会话（派发失败/并发上限）
    - 有子会话但轨迹加载中
    - 有子会话但没有可见轨迹
    - 读取失败
- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
  - 使用 `SessionTimelineView`。
- `ui/src/components/ChatView/index.tsx`
  - `renderAgentTab` 只使用 `tab.childSessionId` / `previewIdentity.sourceSessionId`。
  - 删除对 `conversation.chatList` 的父卡扫描。
  - 删除“主会话扫不到 = 历史身份缺失”的短路。
- 左侧会话树/Agent 列表
  - 只传 `sessionId` / `requestId`，不传易变父卡快照。

验收：

- 同一个子 run 从主会话、右侧面板、左侧会话树打开，render item 数量和 itemId 集合一致。
- 三层嵌套子 Agent 可逐级打开，不再出现“历史身份缺失”。
- 没有子会话的失败派发显示明确空态，不伪装成历史丢失。

回滚：保留旧 `AgentDetailPanel` 分支，按 `VITE_SUBAGENT_CHILD_SESSION` 或新开关切换；P5 再删除。

---

### P5：删除 legacy 双投影

目标：新链路验收后直接删除前端重建事实的旧路径，不保留旧数据适配器。

删除/降级：

- `ui/src/utils/chat.ts`
  - 删除 `handleAgentStreamMessage` 的 `moreRounds` 封口逻辑。
- 删除 `handleTaskData` 及旧 `taskList` 重建路径；会话内 todo/plan 改由 `SessionState` 提供，工作区任务索引改由独立 `WorkspaceTaskProjection` 提供，不以 `task` row 进入会话轨迹。
  - `combineData` 在新链路验收后直接删除；用户输入/ACK 由 command 协议接管。
- `ui/src/utils/chat/sessionTimelineChat.ts`
  - `projectChatWithTimelineSource`、`buildSessionTimelineChat` 直接删除，不保留旧 run / 旧预览路径。
- `ui/src/components/ChatView/index.tsx`
  - 删除 `visibleChatList` 里“canonical 少就回退 legacy”的分支。
- `ui/src/components/Dialogue/index.tsx`
  - 删除 `buildConversationTaskData` 补过程的分支。
- `ui/src/components/Dialogue/AgentStepTimeline.tsx`
  - 删除 `deriveAgentProcessTaskModel` 对 `chat.tasks` 的依赖。

删除：

- `combineData` 不再保留旧事件状态机。
- `handleTaskData`、`buildConversationTaskData` 不再保留前端任务重建。
- `projectChatWithTimelineSource`、`buildSessionTimelineChat` 不再保留旧预览投影。
- 旧 run 由新的 session projection 从 Execution Ledger 重建；不保留独立的前端旧渲染链路。

验收：

- 全量 UI 测试通过。
- 目标 Java 测试通过。
- 手动矩阵全部通过。
- 代码中新增代码不再引用 `chat.tasks` / `multiAgent.tasks` 作为过程事实。
- 文档已同步。

回滚：P5 是删除阶段，必须在 P2-P4 稳定一个版本后再执行；必要时用分支回滚，不保留运行时开关。

---

## 7. 验证方式

### 7.1 自动化测试

前端定向：

```powershell
cd ui
pnpm exec vitest run src/utils/chat.test.ts src/utils/timeline/timelineStore.test.ts src/utils/timelineItems.test.ts src/hooks/useRunTimeline.test.ts src/hooks/useSessionTimeline.pages.test.ts src/utils/chat/sessionTimelineChat.test.ts src/utils/conversationHistory.test.ts src/components/Dialogue/AgentStepTimeline.test.tsx src/components/Dialogue/agentProcessModel.test.ts
```

前端类型与全量：

```powershell
cd ui
pnpm exec tsc -b --pretty false
pnpm test
```

后端定向：

```powershell
mvn test -pl Cute-agent-app -DskipTests=false -Dtest=ReplayAgentStreamRowModelTest,ReplayProjectorTest,AgentTimelineFrameEnricherTest,ConversationHistoryRunningReplayControllerTest
mvn test -pl Cute-agent-case -DskipTests=false -Dtest=RunTimelineQueryServiceTest
```

后端编译：

```powershell
mvn -pl Cute-agent-domain -am compile -DskipTests
mvn -pl Cute-agent-case -am compile -DskipTests
```

### 7.2 手工验收矩阵

| 场景 | 操作 | 期望 |
|---|---|---|
| 新会话首请求 | 新建会话，发送提示词 | 首帧不闪空；不出现“run 不存在” |
| 运行中刷新 | 运行到一半刷新 | 轨迹不重复；从当前水位恢复 |
| 断网重连 | 运行中断网 5 秒再恢复 | 只补缺失项；不重复正文/工具 |
| 子 Agent | 派发子 Agent 并打开右侧面板 | 能看到提示词、过程、终答 |
| 三层子 Agent | 子 Agent 再派发孙 Agent | 逐级能打开；不报历史身份缺失 |
| 左侧/右侧/顶部 | 同一子会话从三个入口打开 | 轨迹项数量和 itemId 集合一致 |
| 子 Agent 完成 | 等待子 Agent 结束 | 计时停止；扫光消失 |
| 后台任务 | 后台任务完成唤醒 | 新一轮 run 边界清晰；不覆盖上一轮终答 |
| HITL | 触发 AskUserQuestion | 等待态不闪；恢复后轨迹连续 |
| Stop/Failed | 中途停止或失败 | 终态锁生效；不回到运行态 |
| PlanSolve | 运行 PlanSolve 会话 | 计划分组和现状一致 |
| Deep Research | 运行多阶段 Deep Research | 阶段卡顺序正确；刷新后仍在 |
| 旧会话 | 打开改动前的历史 run | 新 projection 从 ledger 重建；不依赖旧前端链路 |
| 长 run | 200+ 轨迹项 | 滚动/展开无明显卡顿 |

### 7.3 文档检查

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

---

## 8. 风险与回滚

### 8.1 风险：P2 改变主会话渲染，可能影响现有布局

规避：

- `VITE_RUN_TIMELINE_ROWS` 开关。
- 先只迁移最后一个 active run；历史 run 暂走旧路径。
- 每次只迁移一种 item kind（助手正文 → 工具 → 子 Agent → HITL）。

### 8.2 风险：跨组工具去重可能误合并

规避：

- 只用 `toolCallId` / `streamToolKey`，不用文本。
- 子 Agent 内部工具不参与父会话跨组解析。
- 先上助手正文，工具卡在 P3 单独验证。

### 8.3 风险：后端加字段影响旧客户端

规避：

- 所有新字段可空，additive。
- 旧客户端忽略未知字段。
- live/cold 契约测试先通过，再开启 UI。

### 8.4 风险：旧 run 没有新字段

规避：

- 新 projection 直接使用 ledger 中的 run / llm / tool / artifact 主键和关联字段重建行。
- 不保留旧前端兼容推导器，也不把推导值写回事实层。
- 无法重建的旧 run 明确显示不可用，不引入旧链路兜底。

### 8.5 风险：入口统一后子 Agent 空态语义变化

规避：

- 五态空态显式区分：建立中 / 无子会话 / 加载中 / 无轨迹 / 失败。
- 不用“历史身份缺失”兜底所有异常。
- 保留旧面板分支直到 P4 验收。

### 8.6 回滚策略

- P0/P1：代码回退即可。
- P2：关闭 `VITE_RUN_TIMELINE_ROWS`。
- P3：字段可空，代码回退不丢数据。
- P4：保留旧 `AgentDetailPanel` 分支，按开关切回。
- P5：只在前面阶段稳定后执行；通过分支回滚。

---

## 9. 任务拆分与依赖

| ID | 任务 | 依赖 | 规模 | 产物 |
|---|---|---|---|---|
| T0 | 基线、失败用例、ADR 草案 | 无 | S | 测试 + `docs/rfcs/0005-*`（可选） |
| T1 | 助手正文/工具卡跨组去重（P1） | T0 | S | `chat.ts` + 测试 |
| T2 | run timeline render model（P2） | T0 | M | `runProcessModel.ts` + 测试 |
| T3 | 主会话接入新渲染（P2） | T1、T2 | M | `ChatView` / `Dialogue` |
| T4 | 后端行元数据（P3） | T0 | M | 实体、migration、projector |
| T5 | live/cold 契约测试（P3） | T4 | M | Java 测试 |
| T6 | 共享 SessionTimelineView（P4） | T3、T5 | M | 新组件 + 三个入口迁移 |
| T7 | 子 Agent 空态与身份收口（P4） | T6 | M | `AgentDetailPanel` / `renderAgentTab` |
| T8 | legacy 退役与文档（P5） | T6、T7 | L | 删除 + 文档 + 全量验证 |

建议排期：

- 第一迭代：T0 → T1 → T2 → T3，先让主会话不再重复。
- 第二迭代：T4 → T5，补协议字段和 live/cold 契约。
- 第三迭代：T6 → T7，统一入口。
- 第四迭代：T8，删旧链路。

---

## 10. 文档影响

实施过程中必须同步更新：

| 文档 | 更新内容 |
|---|---|
| `docs/architecture/timeline-render-contract.md` | 明确 `ConversationRow` 是唯一 wire 行，`TimelineItemView` 只做内部映射；`chat.tasks` 不再是事实源 |
| `docs/architecture/session-trace-merge-contract.md` | 删除“客户端 merge 历史/实时”的描述，改为 snapshot/resume 语义 |
| `docs/architecture/agent-stream-accumulator-contract.md` | 明确 `taskId` 只是分组提示，不是事件身份 |
| `docs/architecture/session-preview-contract.md` | 主会话/子 Agent/预览统一使用 `SessionTimelineView` |
| `docs/architecture/frontend-architecture.md` | 更新前端链路图 |
| `docs/reference/event-catalog.md` | 新增 `turnId` / `assistantResponseId` / delta 语义 |
| `docs/reference/api-catalog.md` | run timeline snapshot/delta 契约 |
| `docs/reference/database-schema.md` | `ai_agent_timeline_item` 新列；`ai_agent_tool_invocation` 的 `child_session_id` / `child_request_id` |
| `docs/reference/test-suite-map.md` | 新增契约测试和回归测试 |
| `docs/architecture/known-drift.md` | 登记 legacy `combineData` / `projectChatWithTimelineSource` 退役状态 |

如果最终新增 ADR，建议放在：

- `docs/rfcs/0005-agent-timeline-row-ownership.md`

---

## 11. 结论与遗留项

### 11.1 结论

- 现有问题的主因不是渲染组件，而是事实所有权分裂：legacy 事件状态机和 canonical timeline 同时写同一个会话。
- ZCode 的可借鉴点不是具体 UI，而是“服务端唯一归约 + 自包含行 + 客户端只存行”。
- Cute-agent 已经具备 `TimelineItemView`、`TimelineStore`、`RunTimelineSnapshot` 等基础，适合做渐进式收口，不需要推倒重来。
- 推荐先做 P0/P1 止血，再做 P2 主会话收口，最后统一入口和删除 legacy。

### 11.2 遗留项

- 是否要把完整 row payload 持久化，作为后续 P6 讨论；本计划先用现有 ledger + projector。
- 是否要引入 `turnHeader` 之外的 product turn 语义，等主会话迁移稳定后再评估。
- 旧历史 run 不保留 `chat.tasks` 兼容适配器；由新的 session projection 从 ledger 重建。
- `VITE_RUN_TIMELINE_ROWS` 的最终删除时间由 P5 验收决定。

---

## 12. 完成定义（DoD）

满足以下全部条件才算完成：

1. 主会话执行轨迹只从 run timeline items 渲染，重复正文用例通过。
2. 实时与账本回放的助手正文 `itemId` / `turnId` / `assistantResponseId` 语义一致。
3. 子 Agent 面板、左侧会话树、主会话 Agent 列表打开同一子会话，轨迹项一致。
4. 子 Agent 完成、工具完成、run 完成后不再出现扫光/计时/运行态残留。
5. 旧 run 仍可打开，不出现历史身份缺失或空轨迹误报。
6. 前端定向测试、全量测试、类型检查通过。
7. 目标 Java 测试通过。
8. 手动验收矩阵全部通过。
9. `scripts/check-docs.ps1` 通过，相关契约文档已更新。
10. 代码中不再新增“按文本去重”“扫其他会话 chatList 补身份”“前端 merge 两套完整轨迹”的路径。

---

## 13. ZCode 完整模型差距与第二阶段计划

本节回答一个容易混淆的问题：**完成 P0–P5 之后，Cute-agent 会不会就等于 ZCode 的前端架构？**

答案是：**不会完全相同；会做到“同构”，但不是“同一套协议”。**

更准确地说，P0–P5 解决的是“渲染行归谁所有”，而 ZCode 的完整模型还包括
“服务端如何归约出会话快照和增量”“客户端如何按序号应用”“会话状态、命令和子会话如何进入同一份投影”。
前者是 UI 数据归属重构，后者是会话产品协议重构。

### 13.1 对齐等级

| 等级 | 能力 | 当前状态 | P0–P5 后 |
|---|---|---|---|
| L0 | 叶子组件复用，工具卡/文件卡不改视觉实现 | 已有 | 保持 |
| L1 | canonical `TimelineItemView` 有稳定 `itemId` | 已有基础 | 强化 |
| L2 | 一条 run 的执行轨迹只有一个 render model | 部分分裂 | **达到** |
| L3 | 一个 session 的 conversation 由服务端归约，客户端只存 snapshot/delta | 未达到 | 仍需新增 |
| L4 | turn/command/HITL/queue/active work/usage/file projection 进入同一状态模型 | 未达到 | 仍需新增 |
| L5 | live/cold/断线/刷新/服务重启/多入口都使用同一份事实 | 部分达到 | 仍需验证和补齐 |

因此，**P0–P5 完成后大约是 L2 到 L2.5**，不是 ZCode 的完整 L4/L5。
但方向是正确的：先把“前端自己造对话事实”这条根切掉，再补服务端产品投影。

### 13.2 当前链路与 ZCode 链路的本质差异

当前 Cute-agent：

```text
Execution Ledger（run / llm / tool / artifact / timeline directory）
        +
live AgentSessionStreamFrame（legacy eventData + canonical item 信封）
        ↓
RunTimelineQueryService 每次查询组装 committed items
        ↓
RunTimelineStreamService 逐条发送 item
        ↓
useRunTimeline（每个 hook 一个 TimelineStore）
        ↓
useSessionTimeline（history + live 再 merge）
        ↓
projectChatWithTimelineSource / chat.tasks
        ↓
agentProcessModel / Dialogue
```

ZCode：

```text
append-only SessionEvent（带 sequenceNumber）
        ↓
ProductProjection（每个 session 唯一 reducer）
        ↓
ConversationDelta（5 种封闭操作）
        ↓
TopicPublisher（同一份日志按投递档过滤）
        ↓
ConversationProjectionStore（每个 session 一个只读 store）
        ↓
ConversationSnapshot / ConversationRow[]
        ↓
buildConversationTurnRenderUnits（纯分组）
        ↓
ConversationRowView（按 kind 分发）
```

差异不在 React，而在**事实是否在服务端已经归约成行、客户端是否只做 snapshot/delta**。

### 13.3 当前数据源能支撑什么

结论：**Execution Ledger 足以支撑对话主体，但还不能原样支撑 ZCode 的整套 ConversationRow 协议。**

| 数据源 | 可支撑的行/状态 | 当前缺口 |
|---|---|---|
| `ai_agent_dialogue_run` | `turnHeader`、`userInput` 的来源、run 状态、开始/结束时间 | 没有独立 `turnId` / product turn；`trigger_source` 只能表达粗粒度来源 |
| `ai_agent_llm_invocation` | `assistantText`、`reasoning`、token/usage | 只有完成后的 `response_text` / `reasoning_content`，没有持久化逐帧文本 |
| `ai_agent_tool_invocation` | `toolCall`、父工具卡、子会话身份、最终输入/结果 | 没有统一的结构化 `display`；部分运行中输入/进度只在实时帧 |
| `ai_agent_artifact` | `artifact` 行及文件元数据 | 需要稳定 artifact row 投影和版本/可见性语义 |
| `ai_agent_timeline_item` | 稳定 `itemId`、`order_key`、父子关系、状态目录 | 目录不是完整行载荷；没有 `rowId`、`logEpoch`、`turnId`、完整 typed payload |
| `ai_agent_user_question` / `desktop_control` / `plan_approval` | HITL 行和等待态 | 目前由多个恢复接口分别读取，不是统一 `pendingInteractions` state |
| `ai_agent_session` / 子会话表 / background task | 子会话树、后台任务、active work 候选 | 父会话时间线没有持久化的 canonical `SUBAGENT` 行 |
| `AgentSessionStreamFrame` + `eventSeq` | live 增量、断线续流的实时游标 | 不是 session snapshot/delta 协议；history 的 `eventSeq` 被置为 0 |

几个关键代码事实：

- `TimelineItemView` 目前是“目录字段 + 通用 `payload`”，不是完全自包含行：  
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemView.java:18`
- `TimelineItemProjection` 从 legacy `eventData` 反推 `itemId`、`kind`、`status`，仍带有适配器性质：  
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java:40`
- `TimelineItemKey` 已禁止用 `messageId`、临时 UUID、SSE 序号做持久身份，这是正确基础：  
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemKey.java:6`
- 但 `ai_agent_timeline_item` 只是“时间线目录（非完整事件账本）”：  
  `Cute-agent-app/src/main/resources/db/schema.sql:634`
- `RunTimelineQueryService` 每次 attach 都从 run replay 组装完整 items，`afterSeq` 不改变 committed 快照的全量读取：  
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/RunTimelineQueryService.java:32`
- `RunTimelineStreamService` 发送的是 committed item + live item，不是带 `fromSeq` 的 snapshot/delta frame：  
  `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java:39`
- `SessionEventClock` 只维护 SSE 高水位；它不是可重建会话的产品 projection sequence：  
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SessionEventClock.java:26`
- 前端 `TimelineStore` 仍是每个 hook 一个实例，`useSessionTimeline` 仍在客户端 merge history/live：  
  `ui/src/utils/timeline/timelineStore.ts:14`  
  `ui/src/hooks/useSessionTimeline.ts:212`

### 13.4 后端还需要补发什么

要真正对齐 ZCode，不建议继续通过“run timeline item + 前端 merge”扩展。建议新增一个
**session conversation projection**，它只做展示投影，不取代 Execution Ledger 作为业务事实源。

建议的 wire 契约：

```ts
type ConversationRow = {
  rowId: number;              // session 内单调、永不复用
  entityId: string;           // llm:123 / tool:abc / artifact:9 / subagent:sub_x
  turnId: string;             // 产品轮次，不等于 runId
  runId?: string;             // 本次执行段
  kind:
    | "turnHeader"
    | "userInput"
    | "assistantText"
    | "reasoning"
    | "toolCall"
    | "artifact"
    | "subagent"
    | "plan"
    | "hitl"
    | "systemNotice";
  createdAt: number;
  createdAtSeq: number;
  // 其余字段必须按 kind 自包含；例如 toolCall 带 status/input/output/display，
  // subagent 带 parentToolCallId/childSessionId/status/summaryText。
};

type ConversationSnapshot = {
  protocolVersion: "conversation.v1";
  sessionId: string;
  logEpoch: string;           // projection 重建代际；服务重启/重建后变化
  seq: number;                // snapshot 水位
  phase: "running" | "completed" | "failed" | "waitingInput";
  rows: {
    window: ConversationRow[];
    firstRowId: number | null;
    totalCount: number;
  };
  state: {
    activeRuns: unknown[];
    pendingInteractions: unknown[];
    queue: unknown[];
    backgroundWorks: unknown[];
    usage?: unknown;
  };
};

type ConversationDelta =
  | { op: "row.appended"; row: ConversationRow }
  | { op: "row.upserted"; row: ConversationRow }
  | { op: "row.removed"; fromRowId: number }
  | {
      op: "row.delta";
      rowId: number;
      path: "text" | "inputText" | "output.text" | "summaryText";
      append: string;
    }
  | { op: "state.updated"; patch: Partial<ConversationSnapshot["state"]> };

type ConversationFrame = {
  topic: "conversation";
  fromSeq: number | null;
  seq: number;
  payload:
    | { kind: "snapshot"; snapshot: ConversationSnapshot }
    | { kind: "deltas"; deltas: ConversationDelta[] }
    | { kind: "ack"; accepted: true; mode: "snapshot" | "resume" };
};
```

这不是要求逐字复制 ZCode，而是复制它的**封闭语义**：

- `snapshot` 整体替换，不 merge。
- `row.delta` 只能追加到流式行；结构变化必须发整行 `row.upserted`。
- 不提供中间插入、移动、字段级 patch；表达不了就发 snapshot resync。
- `fromSeq` 不连续时客户端不猜、不缓存补偿，直接要求服务端重发 snapshot。
- `logEpoch` 变化时，即使 seq 看起来连续也不能 resume，必须 snapshot。

后端必须新增或补齐的事实：

1. **session projection sequence**：不是当前 SSE `eventSeq`，而是可持久化、可重建的行水位。
2. **row identity**：`rowId` + `entityId`，与现有 `itemId` 建立一一映射；不能把随机 `taskId` 继续作为行身份。
3. **product turn**：明确 `turnId` 与 `runId` 的关系；不要把“每轮 requestId”直接当成产品轮次。
4. **typed row payload**：尤其 `toolCall.display`、`artifact` 元数据、`subagent` 生命周期。
5. **subagent canonical row**：父会话持久化 `SUBAGENT` 行，至少包含 `parentToolCallId`、`childSessionId`、状态和摘要；子行不注入父会话。
6. **live/cold 单 reducer**：同一份 ledger/event fixture 分别走 live 和 cold，输出必须逐字段一致。
7. **snapshot 分页**：尾窗 `firstRowId/totalCount` 和 `loadOlder` 语义；不能每次重新组装整轮 run。
8. **session state**：active run、pending interactions、queue、background works、usage 统一进入 snapshot/state。
9. **命令准入**：`clientCommandId` -> accepted ACK -> `userInput` 行确认；前端只保留 optimistic 用户输入，
   不再本地生成助手/工具事实。
10. **文件树独立投影**：左侧文件树不是 ConversationRow 的职责，建议单独做
    `WorkspaceFileProjection`（sessionId + writerAgentId + file version + snapshot/delta），
    否则会重新把文件状态塞回聊天行，形成第二个耦合点。

### 13.5 前端需要怎样重写

建议按模块重写数据层，但保留现有工具卡、文件卡、Markdown、HITL 视觉组件作为叶子适配器：

```text
ui/src/protocol/conversation/
  rows.ts               # 行 schema / type guards
  delta.ts              # 5 种操作 + apply 纯函数
  snapshot.ts           # snapshot/state schema

ui/src/data/
  conversationTransport.ts       # subscribe/ack/frame decode
  conversationProjectionStore.ts # 每 session 一个只读 store
  sessionDataLayer.ts            # 引用计数 + keep-warm + 多 pane 共享

ui/src/hooks/
  useConversation.ts             # session 级 selector
  useConversationCommands.ts     # optimistic command / ack

ui/src/rendering/
  buildTurnRenderUnits.ts        # 只分组，不造事实
  ConversationRowView.tsx        # 按 kind 分发

ui/src/stores/
  workspaceFileProjection.ts     # 独立文件树投影
```

核心原则：

- 主会话、右侧 Agent 面板、左侧会话树、会话预览只接收 `sessionId`，不接收父卡快照。
- 所有入口共享同一个 `SessionDataLayer.acquire(sessionId)`，而不是每个组件自己 `useRunTimeline`。
- `ConversationRowView` 只读 row；禁止在组件里读 `chat.tasks`、`multiAgent.tasks` 或扫父会话 `chatList`。
- `combineData`、`handleTaskData`、`projectChatWithTimelineSource` 在新链路验收后直接删除，
  不保留旧数据适配器；历史 run 由新的 session projection 重建。
- 子 Agent 必须是独立 `SessionPane`；父会话只保留一行 subagent 摘要，不把子工具树复制到父行。
- 组件层只保留 optimistic 用户输入，不保留 optimistic 助手正文或工具卡。

### 13.6 必须补的计划

当前 P0–P5 之外，至少还需要五份子计划。下面先按 P6–P10 分组，具体执行粒度在第 14 节展开为 R0–R9；
两处是同一批工作的两级视图，不是重复施工。

| 子计划 | 目标 | 主要产物 |
|---|---|---|
| P6 Conversation protocol v1 | 冻结 row/snapshot/delta/ack schema 和版本规则 | `rows.ts`、`delta.ts`、fixture、黄金测试 |
| P7 Server session projection | 服务端唯一 reducer、snapshot/delta、原子写、logEpoch | Java projector + endpoint + 内存投影；物化缓存按基准测试决定 |
| P8 Client session store | transport、每 session store、引用计数、snapshot 替换、gap recovery | `conversationProjectionStore` + `SessionDataLayer` |
| P9 Product state & commands | turn/命令/HITL/queue/active work/usage/subagent/file projection | state schema + optimistic command + 状态恢复 |
| P10 Legacy retirement & parity | 全入口迁移、live/cold 对齐、旧链路删除、观测和性能 | 回归测试、删除清单、文档 |

其中 P6/P7 是前置条件。**没有 P6/P7，只做 P8/P9 的前端重写，仍然会把问题从“React 重复”变成“store 重复”。**

### 13.7 最终判断

- 能做到：Cute-agent 的业务事实足够，Java/Spring 后端和 React 前端都具备实现条件。
- 不建议说“完全照 ZCode 重写”：应复用它的**协议不变量**，复用现有 Cute-agent 的视觉组件和业务语义。
- 不能只改前端：当前真正的缺口是 session 级服务端产品投影和 snapshot/delta 传输。
- 推荐路径：P0–P5 先把现有双投影止血并收口；随后以 P6/P7 建立 shadow conversation protocol；
  最后用 P8–P10 逐入口切换并删除 legacy。这样每一步都可回滚，不会一次性把整个前端推倒重来。

---

## 14. ZCode 前端全量设计对齐与大重构执行计划

### 14.1 结论与边界

ZCode 前端值得借鉴的，不是一个更大的 ChatView，而是**一整套围绕 Session 的工程边界**：

1. 会话协议是封闭的、可校验的、可恢复的。
2. 每个 session 只有一个权威 projection。
3. 每个 workspace 只有一个 transport；每个 pane 只是 session lease 的使用者。
4. 命令、队列、HITL、子 Agent、文件树都有各自的所有者，不能互相猜测。
5. 渲染只消费自包含行，滚动和虚拟化只处理显示，不重算对话事实。

因此本计划采用四层对齐：

| 决策 | 含义 |
|---|---|
| **Adopt** | 直接采用 ZCode 的协议不变量和前端分层，不复制 Electron/CLI 进程模型 |
| **Adapt** | 保留 Cute-agent 的 HITL、任务、文件、子 Agent 业务语义，映射到同一套 session 模型 |
| **Defer** | Workflows、分享、远控、插件市场、CUA、浏览器工作台等后续产品面 |
| **Reject** | 不照搬 ZCode 的所有视觉组件和所有桌面功能；不做无业务价值的“架构表演” |

目标不是把 Cute-agent 变成 ZCode 的复制品，而是让它达到同样的**稳定性等级**：
同一份事实只有一个 writer，任何入口、刷新、断线、重启和子会话下钻都不能产生第二份事实。

### 14.2 ZCode 前端设计全量盘点

#### A. Workspace 与数据面

| ZCode 设计 | 代码位置 | Cute-agent 决策 |
|---|---|---|
| workspace 级 host connection，按 endpoint + workspaceKey 引用计数复用 | `packages/ui/src/v4/V4ConversationContext.tsx:1` | Adopt：项目已有 workspace/服务解析，建立 workspace 级 transport registry |
| `SessionDataLayer`：每个 session 一个 store，引用计数 + keep-warm | `packages/ui/src/v4/sessionDataLayer.ts:1` | Adopt：替换每个 hook 自己 `useRunTimeline` |
| 多 pane 共享同一数据面，pane 只持有 session lease | `packages/ui/src/v4/V4WorkspaceChatArea.tsx:1`、`paneLayoutStore.ts:1` | Adopt：先统一数据面，再逐步支持分屏 |
| pane 恢复时用 sessions-index 验证 session 是否还存在 | `packages/ui/src/v4/WorkbenchPane.tsx:1` | Adopt：删除“扫主会话 chatList 补身份”的替代路径 |
| session index 按 workspace 独立订阅和分页 | `packages/ui/src/v4/sessionsIndexStore.ts:1` | Adapt：接入 Cute-agent 会话树、子会话目录 |

#### B. Conversation 协议与 projection

| ZCode 设计 | 代码位置 | Cute-agent 决策 |
|---|---|---|
| `hello` / `subscribe` / `ack`，明确 snapshot 或 resume | `packages/shared/src/zcode-protocol-v4/transport.ts:1` | Adopt：新增 workspace transport + conversation topic subscribe |
| `logEpoch + seq + (fromSeq, toSeq]`，断档不能猜 | `transport.ts`、`conversation-topic-publisher.ts` | Adopt：必须补齐，不可继续用客户端 merge |
| 服务端唯一 `ProductProjection` 产出 5 种 delta | `product-projection.ts:1` | Adapt：复用 Execution Ledger 作为事实源，新增 Cute-agent ProductProjection |
| `ConversationRow` 自包含，rowId/entityId/turnId 稳定 | `packages/shared/src/zcode-protocol-v4/rows.ts:1` | Adopt：新增独立 wire `ConversationRow` v1；`TimelineItemView` 只做内部映射 |
| `ConversationProjectionStore`：snapshot 替换、delta 连续才 apply | `packages/ui/src/v4/conversationProjectionStore.ts:1` | Adopt：每 session 一个只读 store |
| cold transcript hydration 与 live 共用 reducer | `transcript-hydration.ts:1` | Adapt：用 ledger replay + live fixture 做同一 reducer |
| 投递档位 `continuous / replayable` | `packages/shared/src/zcode-protocol-v4/core.ts:1` | Defer：Cute-agent 先单一 Web profile，保留未来移动端扩展 |

#### C. SessionPane 与命令

| ZCode 设计 | 代码位置 | Cute-agent 决策 |
|---|---|---|
| `SessionPane` 是单会话竖切：订阅、发送、停止、fork/edit/retry、queue、slash 的编排收口 | `packages/ui/src/v4/SessionPane.tsx:1` | Adopt：Cute-agent 的 ChatView 拆成 `SessionPane + ConversationView` |
| 命令信封有 `commandId/clientId/sessionId/workspaceKey` 和 ACK | `packages/shared/src/zcode-protocol-v4/command.ts:1`、`commandFactory.ts:1` | Adopt：现有提交逻辑升级为命令协议 |
| pending command registry 只保存恢复线索，绝不自动重放 | `packages/ui/src/v4/pendingCommandRegistry.ts:1` | Adopt：解决刷新/ACK 丢失/重复提交 |
| queue、send now、pause queue、drag reorder | `packages/ui/src/v4/ConversationQueuePanel.tsx:1` | Adapt：接到 Cute-agent 现有排队能力 |
| interaction resolve 统一走 command，不在组件里直调 API | `packages/ui/src/v4/V4InteractionDialogs.tsx:1` | Adopt：HITL、提问、审批全部命令化 |

#### D. Conversation 渲染

| ZCode 设计 | 代码位置 | Cute-agent 决策 |
|---|---|---|
| `ConversationTimeline`：虚拟化历史、流式 live tail 不参与虚拟化 | `packages/ui/src/v4/ConversationTimeline.tsx:1` | 已有 `VirtualizedTurnList` 基础，保留并纳入统一渲染层 |
| 纯函数 `buildConversationTurnRenderUnits` 只分组不造事实 | `packages/ui/src/v4/conversationTurnRenderUnits.ts:32` | Adopt：替换 `agentProcessModel` 的过程事实 |
| 按 `row.kind` switch 分发 | `packages/ui/src/v4/ConversationRowView.tsx:2068` | Adopt：一个 `ConversationRowView`，工具卡/文件卡作为叶子适配器 |
| turn header、user input、assistant、reasoning、tool、artifact、subagent 分类型 | `rows.ts` | Adapt：增加 Cute-agent 的 plan、HITL、system notice、task surface |
| 滚动锚定、行高缓存、load older、turn navigator、find | `conversationTimelineLiveTail.ts:1`、`timelineScrollAnchor.ts:1`、`timelineRowHeightCache.ts:1` | Adopt：长会话、流式更新和大子树的稳定性基础 |

#### E. 子 Agent、文件与侧栏

| ZCode 设计 | 代码位置 | Cute-agent 决策 |
|---|---|---|
| subagent 是独立 session，不是父会话内嵌子行 | `packages/shared/src/zcode-protocol-v4/rows.ts:1` | Adopt：父会话只留 subagent row，子行永不下钻复制 |
| 右侧子会话复用同一个 `SessionPane` | `packages/ui/src/app-shell/SubagentSessionSidePane.tsx:41` | Adopt：主会话/子 Agent/预览统一组件 |
| 子 Agent 目录区分 running/ended，并分页 | `SubagentDirectorySidePane.tsx:1` | Adapt：接入 Cute-agent 会话树 |
| 左侧文件树用目录 watcher、按目录 generation 防旧响应覆盖 | `packages/ui/src/workspace-file-tree/useWorkspaceFileTreeData.ts:1`、`useWorkspaceFileTreeWatchers.ts:1` | Adopt：文件树独立投影，不从工具卡反推文件 |
| 文件搜索、Git 状态、preview、资源管理独立于 ConversationRow | `workspace-file-search/`、`GitPane/` | Adapt：按 Cute-agent 现有文件工作区能力接入 |

#### F. 运行、恢复与可观测性

| ZCode 设计 | 代码位置 | Cute-agent 决策 |
|---|---|---|
| runtime restart / subscription error / keep-warm / retry | `conversationProjectionStore.ts`、`staleAuthorityRecovery.ts` | Adopt：统一 session connect 状态和错误 UI |
| 订阅首帧 timing、命令 ACK observability | `v4/telemetry/`、`commandAckObservability.ts` | Adapt：先做首帧、snapshot、ACK、resync 四个指标 |
| row window、totalCount、load older、snapshot 尾窗 | `conversationProjectionStore.ts`、`ConversationTimeline.tsx` | Adopt：长会话不能全量回放 |
| 恢复顺序和 stale owner 防护 | `staleAuthorityRecovery.ts` | Adopt：runtime 换代不能把旧 snapshot 写回 |

### 14.3 Cute-agent 当前实现与目标差距

| 当前实现 | 问题 | 目标 |
|---|---|---|
| `ChatView` 直接消费 SSE eventData | 前端重建事实，重复和状态漂移 | `SessionPane` 只消费 conversation projection |
| `useConversationStream` 持有大量 legacy 分支 | 入口越多，规则越分裂 | 新链路验收后直接删除 |
| `combineData`、`chat.tasks`、`multiAgent.tasks` | 事实有多个写入方 | 新链路验收后直接删除 |
| 每个入口自己 `useSessionTimelineView` | 同 session 多份 store、重复请求、身份扫描 | `SessionDataLayer.acquire(sessionId)` |
| `renderAgentTab` 扫 `conversation.chatList` | 孙 Agent 父卡不在主会话时误报身份缺失 | tab 只带 `childSessionId`，直接打开 session |
| `AgentDetailPanel` 自己组 chat | 子会话轨迹与主会话不同源 | 统一 `SessionPane` 只读模式 |
| `VirtualizedTurnList` 已有 ZCode 结构 | 渲染层基础可用 | 保留，接入纯 render units 和 typed rows |
| 文件树/工具卡各自推导文件 | 文件事件和聊天事件耦合 | 独立 `WorkspaceFileProjection` |

### 14.4 目标架构

```text
┌──────────────────────────── Workspace Shell ────────────────────────────┐
│  WorkspaceConnectionRegistry                                           │
│    └─ one transport per endpoint + workspaceKey                        │
│  SessionDataLayer (per workspace)                                      │
│    ├─ conversation session A lease ── ConversationProjectionStore A     │
│    ├─ conversation session B lease ── ConversationProjectionStore B     │
│    └─ workspace files lease ───────── WorkspaceFileProjection           │
│  PaneLayoutStore / WorkbenchPane                                      │
│    ├─ primary SessionPane                                             │
│    ├─ split SessionPane                                               │
│    ├─ SubagentSessionSidePane                                         │
│    └─ File/Artifact/Tool side panes                                   │
└─────────────────────────────────────────────────────────────────────────┘
                                  │
                                  ▼
┌──────────────────────────── Cute Session ───────────────────────────────┐
│  Compose command -> CommandEnvelope -> ACK -> pending registry         │
│  Conversation subscribe -> snapshot/delta -> projection store          │
│  Projection store -> render units -> ConversationRowView              │
│  Interaction / queue / subagent / tasks -> state + rows                │
└─────────────────────────────────────────────────────────────────────────┘
```

核心不变量：

1. **一个 session 只有一个 projection store**。
2. **一个 workspace 只有一个 transport**，pane 只持有 lease。
3. **一条 row 只有一个 rowId/entityId**，随机 `taskId` 不得成为事实身份。
4. **一条 run 只有一个 render unit 来源**，不能在 React 中重建事实。
5. **snapshot 只能整体替换**，不能 merge。
6. **delta 只能连续 apply**，断档必须 snapshot。
7. **命令 ACK 和 userInput row 是事实**，optimistic 只展示 pending。
8. **子 Agent 是独立 session**，父会话只显示摘要行。
9. **HITL 是 session state**，不由多个恢复接口分别拼装。
10. **文件树是独立 workspace projection**，不从工具卡反推。

### 14.5 Cute-agent 目标模块树

```text
ui/src/app-shell/
  workspaceConnectionRegistry.ts
  sessionDataLayer.ts
  paneLayoutStore.ts
  SessionPane.tsx
  SessionIndexStore.ts

ui/src/conversation/protocol/
  rows.ts
  delta.ts
  snapshot.ts
  apply.ts
  transport.ts
  command.ts
  validation.ts

ui/src/conversation/data/
  conversationProjectionStore.ts
  conversationSubscription.ts
  pendingCommandRegistry.ts
  projectionDiagnostics.ts

ui/src/conversation/render/
  buildTurnRenderUnits.ts
  ConversationTimeline.tsx
  ConversationRowView.tsx
  ConversationRowContext.tsx
  toolCallRowAdapter.ts
  scrollAnchor.ts
  rowHeightCache.ts
  turnNavigator.ts
  conversationFind.ts

ui/src/conversation/features/
  composer/
  queue/
  interactions/
  subagents/
  tasks/
  artifacts/

ui/src/workspace/files/
  workspaceFileProjection.ts
  useWorkspaceFileTreeData.ts
  useWorkspaceFileTreeWatchers.ts
  workspaceFileSearch.ts
  filePreview.ts
```

说明：

- 不新增第二套 HTTP 客户端、状态库或拖拽库；沿用项目现有 Zustand、`react-resizable-panels`、`@tanstack/react-virtual`、`dnd-kit`。
- 工具卡、文件卡、Markdown、HITL 的视觉实现可以保留，但必须从 typed row 映射，不能反向读 `chat.tasks`。
- `ConversationTimeline`、`VirtualizedTurnList`、`use-stick-to-bottom` 三者必须有且只有一个滚动所有者。

### 14.6 大重构阶段 R0–R9

#### R0：基线、入口清单和协议冻结

目标：先知道要改多少，不先动组件。

- 建立 Cute-agent 所有会话入口矩阵：主会话、左侧会话树、右侧 Agent 面板、子 Agent 目录、会话预览、刷新恢复、后台唤醒。
- 建立当前 row kind 清单：assistant、reasoning、tool、subagent、artifact、plan、HITL、system notice。
- 明确 `task` 不是 conversation row：会话内 todo/plan 属于 session state，工作区任务索引属于独立 workspace 投影。
- 冻结 `ConversationRow/Snapshot/Delta/Frame` v1 schema。
- 增加失败 fixture：live/cold、重复 delta、snapshot 覆盖、子会话下钻、工具完成态。

验收：协议文档、fixture、入口清单全部评审通过；不改生产 UI。

#### R1：服务端 session product projection

目标：服务端先把事实归约成自包含行；R1 默认不新增 row projection 表。

- 新增 `SessionProjection`，从 Execution Ledger 和实时 canonical facts 归约。
- 增加 `logEpoch`、projection `seq`、有界 delta 保留窗。
- 实现 subscribe 裁决：base 有效则 resume，否则 snapshot。
- 实现 snapshot 尾窗和 `loadOlder`。
- 在 projection 中维护 `SUBAGENT` 行、typed tool display、artifact 元数据、turn header。
- 明确 `turnId` 与 `runId` 的关系。
- 默认采用内存 projection + cold replay；不把 `ai_agent_conversation_row` 当作 R1 的前置条件。
- 只有在首帧、分页、重启恢复或多入口基准测试不达标时，才追加可重建的物化缓存。

验收：同一 fixture 的 live/cold 输出逐字段一致；断线重连只产生 snapshot 或连续 delta。

回滚：shadow endpoint，独立开关；切换默认并验收后删除旧 run timeline。

#### R2：Conversation transport 与 per-session store

目标：前端不再自己 merge 历史与实时。

- 实现 `ConversationTransport`：hello、subscribe、ack、snapshot/delta decode。
- 实现 `SessionDataLayer`：workspace transport、session lease、keep-warm。
- 实现 `ConversationProjectionStore`：snapshot 替换、delta 连续性、gap recovery。
- 引入 `useConversationProjection` 和 selector；组件不直接读全局 chat。
- 先只在只读会话上验证。

验收：同一 session 同时开主会话和右侧面板，只有一个 subscribe；行集合完全一致。

#### R3：SessionPane、ConversationTimeline 与 row renderer

目标：当前 run 的显示切到新数据面。

- `SessionPane` 负责订阅、发送、停止、恢复和 session 级 UI。
- `ConversationTimeline` 只消费 render units。
- `buildTurnRenderUnits` 只做分组和布局，不造事实。
- `ConversationRowView` 按 kind 分发，叶子组件适配旧视觉。
- 历史行虚拟化、live tail 独立、滚动锚定、load older。

验收：重复正文、工具完成态、终答替换、turn 边界、长会话滚动全部稳定。

#### R4：命令、队列、HITL 与 Composer

目标：所有用户动作都走命令协议。

- 建立 `CommandEnvelope` 和 ACK 语义：send、stop、queue、guide、resolveInteraction。
- 建立 pending command registry；ACK 丢失只对账，不自动重放。
- Composer 只提交命令和乐观用户行；助手/工具事实只来自 projection。
- Queue 支持编辑、删除、立即发送、暂停、恢复、重排。
- HITL 统一从 `pendingInteractions` 渲染并提交 `resolveInteraction`。

验收：刷新、断网、ACK 丢失、重复提交、HITL 恢复均不产生重复用户行或悬挂任务。

#### R5：Workspace shell、session index 与多入口统一

目标：主会话、左侧会话树、右侧面板、预览共用同一 session 视图。

- 接入 workspace/session index，按 workspace 隔离。
- tab 只保存 `sessionId` / `childSessionId`，不保存父卡快照。
- 删除 `renderAgentTab` 对主会话 `chatList` 的身份扫描。
- 统一主会话、侧栏、预览的 `SessionPane` 入口。
- 如启用了分屏，按 pane layout + restored session guard 接入；不做一次性全开。

验收：同一子会话从任意入口打开，行数量、rowId、状态一致；刷新后仍能恢复。

#### R6：子 Agent 独立会话

目标：父会话只显示 subagent 摘要行，子会话是独立 pane。

- 父 session 持久化 `SUBAGENT` row，带 `parentToolCallId`、`childSessionId`、状态、摘要。
- 子 Agent 侧栏直接 `SessionPane(childSessionId, readOnly)`。
- 子 Agent 目录按 running/ended 分页，运行态来自 projection，历史态来自 durable index。
- 子 Agent 再派发子 Agent 时递归使用同一逻辑，不复制父级工具树。
- 删除父卡扫描、`previewIdentity` 猜测和“历史身份缺失”的宿主层门禁。

验收：三层/四层嵌套、并发上限拒绝、子会话完成、刷新恢复全部正确；空态语义区分“未创建子会话”和“加载中”。

#### R7：文件树、Artifact 与工作区文件预览

目标：文件实时性和对话轨迹彻底解耦。

- 文件树使用目录 generation + watcher refresh，旧响应不能覆盖新目录。
- 文件搜索、Git 状态、文件预览、artifact 打开走独立 workspace service。
- 工具卡只显示 artifact 引用；不能把工具卡当文件数据库。
- 增加 `WorkspaceFileProjection` 或等价 workspace store：文件版本、来源 Agent、更新时间。
- 所有子 Agent 写入的文件通过 workspace 事件进入同一文件投影，而不是靠主会话转发。

验收：后台 Agent、前台 Agent、三层子 Agent 新建/修改文件都能实时出现在左侧文件列表，并可直接预览。

#### R8：导航、搜索、滚动与性能

目标：长会话和多 Agent 树不会因 UI 计算失控。

- turn navigator、conversation find、未读定位。
- 稳定 row key、行高缓存、snapshot 尾窗、load older。
- live tail 不进虚拟列表，避免流式每帧 remeasure。
- 只有可见 pane 做高频渲染；隐藏 pane 保留数据但降低刷新。
- 增加 projection memory、row count、first frame、resync 指标。

验收：长会话、流式长文本、100+ 工具行、100+ 子 Agent 目录下不明显卡顿。

#### R9：Legacy 删除、单轨验收与文档收口

目标：新模型成为唯一事实链路。

- 删除 `combineData`、`chat.tasks`、`multiAgent.tasks`、`agentProcessModel` 的全部新链路依赖。
- 旧历史 run 也只通过新的 session projection 从 ledger 重建，不保留旧 adapter。
- 删除旧 run timeline stream、旧 preview 扫卡、旧 chat 合并逻辑。
- 在测试环境做 live/cold/fixture/e2e 对比；切换默认后删除旧代码，不保留运行时双轨。
- 更新架构、协议、数据库、测试地图和已知漂移文档。

验收：所有入口只读新 projection；旧链路代码不再被调用；`failures: 0`，关键 e2e 通过。

### 14.7 迁移与发布策略

不采用一次性 big-bang 重写。采用 shadow path：

```text
P0/P1 先止血
  ↓
R0 协议与 fixture
  ↓
R1 shadow projection
  ↓
R2 shadow store（只读）
  ↓
R3/R4 主会话灰度
  ↓
R5/R6/R7 入口、子 Agent、文件树逐项切换
  ↓
R8 性能与可观测性
  ↓
R9 删除 legacy
```

每一阶段必须有：

- 独立 feature flag（例如 `VITE_CONVERSATION_PROJECTION`），只用于开发/验收期。
- 切换默认并验收后直接删除旧链路，不保留长期回退路径。
- 新旧渲染结果可对比的 diagnostics。
- 只新增、不改旧事实表的 migration 策略。

### 14.8 测试与验收矩阵

必须覆盖：

| 场景 | 验收 |
|---|---|
| 新会话首请求 | 不再出现“requestId 对应 run 不存在”的误判 |
| 刷新/重连 | snapshot 或连续 delta 恢复，不重复正文/工具 |
| 服务重启 | `logEpoch` 变化时强制 snapshot，不把旧流写回 |
| 同一 session 多入口 | 主会话、会话树、右侧面板、预览行集合一致 |
| 三层子 Agent | 逐级打开，父会话不注入子行，子会话轨迹不空 |
| 子 Agent 完成 | 计时冻结、工具组去扫光、终态不回退 |
| 后台 Agent | 文件写入实时进入左侧文件投影 |
| 长会话 | 虚拟滚动稳定，不被流式更新打断 |
| HITL/队列 | 刷新和 ACK 丢失后不重复、不悬挂 |

自动化至少包括：

- protocol schema golden tests
- live/cold parity tests
- projection store snapshot/delta/gap tests
- command ACK/pending recovery tests
- render unit/row view tests
- session entry e2e
- file watcher generation tests

### 14.9 风险与边界

1. **协议改造成本最高**：没有 R1，R2–R9 都只是前端换皮。
2. **不要把所有 ZCode 功能塞进第一版**：workflow、share、remote、CUA、plugin、terminal、Git 工作台属于 Defer。
3. **不要复制 Electron/CLI 进程模型**：Cute-agent 保留 Spring/HTTP 现有部署；只借协议与职责边界。
4. **不要删除现有视觉组件**：先做 row adapter，确保工具、文件、HITL 的可用交互不回退。
5. **不要以 `rowId` 代替 `entityId`**：显示顺序和业务实体必须分开。
6. **不要用文本去重解决协议缺陷**：新链路直接禁止该做法，不保留旧数据兼容路径。

### 14.10 最终 DoD

大重构完成必须同时满足：

1. conversation 只有一个服务端 projection 和一个前端 session store。
2. snapshot/delta/logEpoch 的恢复语义有契约测试。
3. 主会话、会话树、右侧面板、预览只按 sessionId 打开。
4. 子 Agent 是独立 session，父会话只显示摘要行。
5. HITL、queue、commands 均走命令协议和 ACK。
6. 文件树独立于 conversation row，并由 workspace 投影实时更新。
7. `combineData`/`chat.tasks`/`multiAgent.tasks` 等旧前端链路已删除，不再保留适配器。
8. live/cold/刷新/重连/服务重启/多入口全部通过验收矩阵。
9. 长会话虚拟化和流式性能达标。
10. 相关文档、迁移、feature flag 和回滚方案齐全。
11. 默认不依赖持久化 row projection；若启用物化缓存，必须具备 drop/rebuild 和与内存投影的一致性测试。

### 14.11 R0 前必须拍板的决策

以下决策不能在实现中途由某个组件自行决定，必须在 R0 的协议评审中一次定清：

| 决策 | 选项 | 建议 | 影响 |
|---|---|---|---|
| 事实日志形态 | 只用现有 Execution Ledger / 新增 append-only session event log | 先用 ledger + 确定性 projection；若服务重启后要恢复逐帧运行态，再补事件日志 | 决定 live/cold 恢复上限 |
| `turnId` 语义 | 等于 requestId / 独立产品轮次 | 独立产品轮次；`runId` 仍表示一次执行 | 决定后台唤醒和子 Agent 续跑的展示边界 |
| row payload | 内存 projection / 物化 row projection | R1 默认内存 projection；仅当首帧、分页、重启恢复或多入口指标不达标，才物化可重建 cache；ledger 仍是唯一事实源 | 决定首帧性能和历史分页 |
| delta 保留窗 | 仅内存 / 持久化 / 两者 | 运行期内存 + snapshot 兜底；跨重启依赖 snapshot | 决定 resume 与 resync 的成本 |
| 多 pane | 第一阶段就做 / 只预留接口 | 先完成单 session 数据面，再做 pane layout | 决定 R5 范围 |
| 文件投影 | watcher-only / 独立持久化 | 文件树用 watcher + generation；跨设备/刷新再加持久化 | 决定“所有子 Agent 文件实时可见”的范围 |
| 最新运行态 | 只依赖 SSE / 服务端保留 live projection | 服务端必须能在订阅时决定 snapshot 或 resume | 决定断线和重启体验 |

这七项确认后，R0 才能冻结协议；未确认前不应开始大规模删除 legacy 代码。

### 14.12 ZCode 风格下“持久化投影”到底要不要建表

ZCode 的默认模型不是“业务事实 + 持久化展示行”双表：

- 事实侧：`SessionEvent` / transcript 持久化；
- 展示侧：`ProductProjection` 在 CLI/runtime 内存中归约成 `ConversationRow`；
- 传输侧：发送 snapshot + delta；
- 客户端：`conversationProjectionStore` 只应用 snapshot/delta；
- 冷启动：从 transcript 重新水化，复用同一套 projection。

因此 ZCode 默认没有一张 `conversation_row` 表。展示行是派生结果，不是第二套业务事实。

Cute-agent 的 R1 应先对齐这个抽象模型：

- 服务端 `SessionProjection` 从 Execution Ledger 和 canonical facts 归约；
- 同一个 projector 同时服务 live 和 cold；
- 前端只消费 typed row snapshot/delta，不重新拼事实；
- `ai_agent_conversation_row` 不是 R1 的必需项。

“持久化投影”是可选的物化缓存：只有当内存 projection + cold replay 不能满足首帧、分页、重启恢复或多入口性能时，才把已经归约好的 row 物化到表中。它可以 drop/rebuild，不能成为第二个业务真相，也不能让前端重新读旧链路。

| 方案 | 是否需要新表 | 优点 | 缺点 | 建议 |
|---|---|---|---|---|
| A. 服务端内存 projection + cold replay | 否 | 最贴近 ZCode；schema 变更少；ledger 单一事实源 | 长会话冷启动和分页需要性能验证 | **R1 默认** |
| B. 扩展 `ai_agent_timeline_item` | 否，改现有表 | 不增加新实体，order/item 已存在 | 目录和完整行载荷混合，payload 大，职责变重 | 只作过渡，不推荐长期 |
| C. 新建 conversation row projection 表 | 是 | 读写边界清晰，稳定 `rowId`/payload，可分页、可重建 | 需要 migration、重建和一致性任务 | **仅当基准测试不达标时启用** |

如果最终选 C，建议字段至少包括：

```text
ai_agent_conversation_row
  id / row_id              -- session 内稳定顺序
  session_id
  entity_id                -- llm:123 / tool:abc / artifact:9 / subagent:sub_x
  turn_id
  run_id
  kind
  status
  order_key
  payload_json             -- 自包含的 typed payload
  created_at / updated_seq
  deleted
```

这张表只负责“给 UI 读的投影”，不是第二套业务真相：

- Execution Ledger 仍是业务事实源；
- projection 可以 drop / rebuild；
- projection 与 ledger 不一致时，以 ledger 重建为准；
- live delta 可以只在内存保留，snapshot 从 projection/ledger 读取；
- 旧历史 run 由新 projector 重建，不再需要旧前端兼容链路。

一句话：**先做 ZCode 式的单一内存投影和协议，不要为了“持久化”先造第二份数据；物化表是性能优化，不是架构起点。**

### 14.13 职责边界与协议所有权（ZCode 对齐）

这部分是抽象层约束，不随具体存储实现变化：

| 层 | 所有者 | 必须做什么 | 禁止做什么 |
|---|---|---|---|
| 业务事实 | 服务端 | 持久化 Execution Ledger / transcript | 让前端把 UI 状态写回事实层 |
| 语义归约 | 服务端 `SessionProjection` | 用同一个 reducer 把事实归约为 typed rows；live 和 cold 同源 | 实时一套 reducer、历史另一套 reducer |
| 传输协议 | 服务端定义、前端消费 | `row / snapshot / delta / ack / logEpoch / seq`；服务端裁决 resume 或 snapshot | 前端自行 merge 历史与实时，或按文本猜身份 |
| 会话数据面 | 前端 per-session store | snapshot 整体替换；delta 仅在 seq 连续时 apply；断档重订阅 | 把多段 snapshot 拼成一份，或让每个组件各自订阅、各自归约 |
| 渲染 | 前端 | 按 `kind` 分发组件；只做布局、样式、滚动和本地 UI 偏好 | 从 `eventData` / `chat.tasks` / `multiAgent.tasks` 重建助手、工具、子 Agent 事实 |
| 用户动作 | 前端发起、服务端裁决 | optimistic 用户输入 + command ACK | 乐观创建助手正文、工具结果或子 Agent 生命周期 |

一句话：**后端归约事实并输出协议行，前端应用协议并渲染；不是后端返回最终 UI，也不是前端自己解析原始事件。**
