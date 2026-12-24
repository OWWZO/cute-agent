---
title: 032 方案 A —— 服务端内存 ConversationRow 投影实施计划
type: plan
status: active
owner: wwz
created: 2026-12-08
last_reviewed: 2026-12-08
scope: specs/032 + ui + case + domain + trigger + infrastructure
---

# 032 方案 A：服务端内存组装 ConversationRow

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

## 当前进度（2026-12-08）

- Phase 0 已完成：`ConversationRow` / `ConversationRowKind` / `ConversationRowStatus`
  与 `ui/src/conversation/protocol/rows.ts` 已落地，含 wire 字段与未知值降级测试。
- Phase 1 已完成（冷路径）：`SessionProjectionService` / `SessionProjection` /
  `ConversationRowMapper` / `ConversationRowNormalizer` / `ConversationSnapshot`，
  端点 `GET /api/agent/conversation/sessions/{sessionId}/rows`。
- 定向验证：domain 4 项、case 13 项、前端协议 6 项通过；`tsc --noEmit` 通过。
- Phase 2 已完成（实时增量）：
  - `ConversationLiveProjector` 把实时帧归约成行增量，与冷回放共用
    `TimelineItemProjection` + `ConversationRowMapper`；
  - `SessionProjection` 支持 upsert / appendText / updateStatus / removeRow 与终态单向锁；
  - `GET /api/agent/conversation/sessions/{sessionId}/rows/stream` 提供
    `hello → snapshot → delta*`；
  - 活投影在 run 启动时由 `SessionProjectionRegistry` 触发建立，避免晚连丢帧；
  - 顺带修掉一个真实缺陷：`TimelineItemProjection` 会 trim 文本，流式增量原本会丢首尾空格。
- Phase 3 已完成（前端消费，先接子会话/右侧面板）：
  - `ui/src/conversation/protocol/`：snapshot/delta wire 校验；
  - `data/`：per-session Zustand store（快照整体替换、`seq+1` 增量、跳号重取）；
  - `data/useConversationProjection.ts`：REST 首屏兜底 + SSE `hello→snapshot→delta*`，
    异常按 1s→15s 退避重连，空闲不轮询；
  - `render/`：`buildTurnRenderUnits` 只按 `turnId` 分组，`ConversationTimeline`
    按 `kind` 分发并复用 `Dialogue/` 叶子组件；
  - `SessionPane` 已接入 `AgentDetailPanel` 与 `SessionTimelinePreview`；
  - 顺带修掉两个真实缺陷：mid-run 连接会覆盖冷快照的轮次头/用户输入；
    run 收口关闭订阅后，下一轮不会重新订阅。
- 2026-12-09 终答身份收口（对齐 ZCode 的“轮次终态 + 最后一行”规则）：
  - 终轮 `agent_stream` 快照（`isFinal=true` 且 `moreRounds=false`）直接标 `FINAL`；
  - `llm:*` 助手行与 `run:*:final` 同文时，保留 `llm:*` 作为唯一终答行，
    `run:*:final` 只作旧数据兼容别名；
  - 前端 `finalAssistantRow` 删除“最后一条 assistantText”兜底，只在轮次结束、
    明确 `FINAL` 且位于最后一行时进入结论区。
- Phase 4 起（主会话切换、文件 workspace 投影、旧链退役）尚未开始。

## 1. 本计划要解决什么

用户当前反复遇到的前端问题，全部指向同一件事：**会话事实有多个来源，前端在渲染时才做归并**。

- 执行轨迹重复出现两次；
- 续跑 run 的终答覆盖上一轮终答；
- 刷新后正文变短、顺序跳变；
- 子 Agent 从左侧树能看，从父会话派发卡点进去是空轨迹；
- 嵌套 Agent 显示“历史身份缺失”；
- 子 Agent 写的文件要等主会话转发才出现；
- 文件刚写完第一次点击提示“该文件不在会话产物中”；
- 已完成的工具卡还会闪“运行中”扫光。

按方案 A 落地后，**同一 session 的展示行只有一个生产者和一个消费者**：

```
Execution Ledger（唯一业务事实）
        ↓  服务端归约（内存，不落库）
ConversationRow[]（自包含展示行）
        ↓  snapshot / delta
前端 ProjectionStore（只替换、只追加，不做业务归并）
        ↓
ConversationTimeline（按 row.kind 分发到叶子组件）
```

明确不做的事：

- 不新建 `ai_agent_conversation_row` 表；
- 不引入 transcript 等第二套业务真相；
- 不在前端新增任何“从旧结构反推事实”的兜底逻辑。

## 2. 现状核对（本轮已逐项验证的真实代码）

制定计划前先确认哪些已经存在，避免重复造和误判工作量。

| 能力 | 状态 | 证据 |
|---|---|---|
| 工具行子 Agent 身份列 | **已有** | `Cute-agent-app/src/main/resources/db/schema.sql:355`、`db/migrations/20261130_tool_invocation_child_identity.sql` |
| 身份实体/视图/Mapper | **已有** | `ledger/entity/ToolInvocation.java`、`ledger/model/ToolInvocationView.java`、`tool_invocation_ledger_mapper.xml:130` |
| 派发开始时写身份 | **已有** | `SubAgentRunner.java:400` → `bindParentChildIdentity` → `bindSubAgentChildIdentity` → `updateToolInvocationChildIdentity` |
| 回放优先读结构化列 | **已有** | `AbstractToolInvocationProjector.java:348`（observation JSON 仅兜底） |
| run 级时间线回放 | **已有** | `RunTimelineQueryService`、`RunTimelineSnapshot`、`TimelineItemView` |
| 实时帧与按 session SSE | **已有** | `AgentSessionStreamFrame`、`AgentSessionEventBus`、`AgentSessionStreamHub`、`GET /api/agent/session/{sessionId}/stream` |
| 子 Agent 文件事件汇聚到根会话 | **已有** | `WorkspaceFileUiEventAdapter.publish(rootSessionId, ...)`、`WorkspaceFileEventPrinter` |
| 前端 canonical 会话时间线 | **部分已有** | `ui/src/hooks/useSessionTimeline.ts`、`sessionTimelineChat.ts` 的 `buildMainSessionChatList` |
| `ConversationRow` 协议与内存投影 | **不存在** | `ui/src/conversation/` 目录不存在；后端无 `application/agent/conversation/` |
| 前端主链 | **仍是旧展示模型** | `ChatView/index.tsx:627` `buildMainSessionChatList -> Dialogue` |
| 旧派生层 | **仍在大面积使用** | `combineData` 228 处、`handleTaskData` 74 处、`multiAgent.tasks` 115 处、`chat.tasks` 63 处 |

结论：**“身份落库”这一段不用重做**，剩下的工作集中在
「服务端 row 归约 → wire 协议 → 前端 store → 主链切换 → 文件 workspace 化 → 旧链退役」。

## 3. 为什么“公用渲染逻辑”还是会出分叉 bug

用户问过：左侧子会话和主会话展开，不该是同一条渲染链路吗？

当前实际是：**公用只到叶子组件为止**。

- 正文、工具卡、Markdown、文件卡这些叶子确实共用 `Dialogue/`；
- 但“这一轮有哪些行、行是什么身份、从哪个会话取”由**每个入口的宿主层**各自决定：
  - 主会话走 `conversation.chatList` + `handleTaskData` 派生；
  - 左侧树 / 右侧面板走 `useSessionTimeline`；
  - Agent tab 打开时再去主会话 `chatList` 里反查 `toolCallId`，查不到就报“历史身份缺失”。
- 于是同一份账本数据被三种宿主各解释一次，任何一处规则不同就出现“同一功能两种表现”。

方案 A 的判据只有一条：**入口只能决定“打开哪个 sessionId”，不能决定“怎么组装行”**。
只要所有入口都调 `SessionPane(sessionId)`，分叉就不可能再出现。

## 4. 目标模型

### 4.1 ConversationRow（wire v1）

沿用 `specs/032-agent-conversation-projection/data-model.md` 已冻结的字段：

`protocolVersion / rowId / entityId / sessionId / runId / turnId / assistantResponseId /
kind / status / orderKey / parentRowId / createdAt / updatedAt / payload`

10 种 kind：`turnHeader`、`userInput`、`assistantText`、`reasoning`、`toolCall`、
`artifact`、`plan`、`hitl`、`subagent`、`systemNotice`。

**关键身份规则（直接对应已发生的 bug）**

| 规则 | 解决的问题 |
|---|---|
| `rowId` 由业务实体决定，不由到达顺序决定 | 重复行 |
| 一条 LLM response 只有一条 `assistantText`；`phase=final` 是同一行的终态标记，不是新增行 | 终答重复 / 终答被替换 |
| `subagent` 行与父 `toolCall` 行同实体互斥：子 Agent 一启动就用 `subagent` 行替换该工具行 | 双卡、扫光残留 |
| 行状态单向迁移，进入终态后拒绝任何 body / status 回写 | 完成又变运行中 |
| `turnId` = 触发该轮的 requestId；`orderKey` 首次分配后不变 | 轮次边界糊在一起、顺序跳变 |
| 子 Agent 只输出身份 + 摘要，不把子行注入父会话 | 三层嵌套重复、越套越乱 |

### 4.2 Snapshot / Delta

- `snapshot`：客户端**整体替换**，不与本地合并；
- `delta`：`upsertRow` / `appendText` / `updateStatus` / `removeRow`，只在 `seq` 连续时应用；
- `logEpoch`：进程启动或投影重建时变化，变化即重新取 snapshot；
- 有界内存：单 session 保留最近 tail 行，`hasOlder` 由“是否还有更早 run”判断，不按行数判断。

## 5. 分阶段实施计划

每一阶段独立可验证、可回退；上一阶段不通过不进入下一阶段。
本次不新增数据库表，也不新增迁移脚本。

### Phase 0：契约与 fixture 冻结（约 0.5 天）

**目标**：先把 wire 说清楚，任何一端都不能自行发挥。

改动：

- 新增 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRow.java`
- 新增 `.../conversation/ConversationRowKind.java`、`ConversationRowStatus.java`
- 新增 `ui/src/conversation/protocol/rows.ts`、`snapshot.ts`、`delta.ts`、`validation.ts`
- 新增 golden fixture：`Cute-agent-app/src/test/resources/conversation-projection/fixtures/*.json`

验证：

- Java 侧 `ConversationRowWireContractTest`：字段名、枚举值、未知 kind 降级为 `systemNotice`；
- TS 侧 `protocol.test.ts`：同 fixture 解析结果一致；
- 反向断言：未知字段被忽略、未知 kind 不抛错。

回退：纯新增文件，删除即可。

### Phase 1：后端内存 SessionProjection（冷路径）

**目标**：给定任意 sessionId，服务端能重建出完整、稳定、去重的 row 列表。

改动：

- 新增 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java`
  （rows、orderKey 分配器、logEpoch、seq、终态锁、tail 界）
- 新增 `ConversationRowMapper.java`：`TimelineItemView` → `ConversationRow`
- 新增 `ConversationSnapshotBuilder.java`：按 sessionId 拉取该会话全部 run 的账本回放，
  归约、排序、切 tail、给 `hasOlder`
- 新增 `SessionProjectionService.java`：per-session 缓存 + 冷建 + 失效
- 新增 `Cute-agent-trigger/.../AgentConversationProjectionController.java`：
  `GET /api/agent/session/{sessionId}/conversation?tail=&before=`

实现要点：

- 复用现有 `RunTimelineQueryService` / replay projector，不另写一套账本读取；
- 身份只读 `ToolInvocationView.childSessionId / childRequestId`，不回退到文本猜测；
- 历史身份为空的行保留，但 `payload.identityUnavailable=true`，由前端显示“历史轨迹不可用”，
  而不是报“历史身份缺失”；
- `hasOlder` 用“是否还有更早 run”判断。

验证：

- `ConversationProjectionCoreTest`：去重、终态锁、final 单行、subagent 替换 toolCall；
- `ConversationSnapshotBuilderTest`：分页不丢 run、不越界；
- 对着本机真实库跑 3 个会话（含一条四层嵌套链），人工核对 row 数与终答唯一性。

回退：新端点未接入前端，删除即回到现状。

### Phase 2：实时 delta 与 live/cold 同源

**目标**：运行中和刷新后看到的是同一份 rows。

改动：

- `SessionProjectionRegistry` 增加 conversation observer 注册能力；
- 新增 `ConversationLiveProjector.java`：订阅 `AgentSessionEventBus` 的 session 帧，
  转成 `upsertRow / appendText / updateStatus`；
- 新增 `ConversationDeltaApplier.java`：服务端 seq 连续性裁决、`logEpoch` 校验；
- 新增 `GET /api/agent/session/{sessionId}/conversation/stream?logEpoch=&seq=`：
  `hello → snapshot → delta*`，断线带游标时由服务端判断补增量还是重发 snapshot。

实现要点：

- live 帧与 cold replay 走**同一个** `ConversationRowMapper`，不允许两套映射；
- 迟到帧：行已终态则只更新 `updatedAt`，正文与状态一律丢弃；
- 客户端游标缺失或 epoch 不一致 → 直接 snapshot，不做“拼接猜测”。

验证：

- `ConversationLiveColdParityTest`：同一 run 的 live 序列与 cold snapshot 逐行等价；
- `ConversationDeltaApplierTest`：乱序、重复、跳号、epoch 变化；
- 手工：跑一个含并行工具 + 子 Agent 的任务，运行中刷新 3 次，rows 完全一致。

回退：新 SSE 端点独立，前端未切换前不影响现网。

### Phase 3：前端 ProjectionStore + ConversationTimeline（先接子会话/右侧面板）

**目标**：最小影响面先验证新渲染，再动主会话。

改动：

- 新增 `ui/src/conversation/data/conversationProjectionStore.ts`（Zustand，per-session）
- 新增 `ui/src/conversation/data/useConversationProjection.ts`（订阅 + gap 重取）
- 新增 `ui/src/conversation/render/buildTurnRenderUnits.ts`（只分组，不造事实）
- 新增 `ui/src/conversation/render/ConversationTimeline.tsx`、`ConversationRowView.tsx`
- 叶子组件复用现有 `Dialogue/` 的 Markdown、工具卡、文件卡、HITL 卡，不重写
- 接入 `Dialogue/AgentDetailPanel.tsx`、`Dialogue/SessionTimelinePreview.tsx`

实现要点：

- 统一入口组件 `SessionPane({ sessionId })`：主会话、左侧树、右侧面板、嵌套 tab 全部用它；
- “历史身份缺失”只保留一个判定：rows 里确实没有可用轨迹且账本无身份；
  运行中一律显示“正在建立子会话…”；
- 乐观 `userInput` 行用 `clientCommandId` 标记，ACK 后按 `rowId` 替换。

验证：

- store 单测：snapshot 替换、delta 连续/跳号、epoch 变化；
- 渲染单测：未知 kind → systemNotice；终态行不显示运行中；
- 三层嵌套子 Agent 从四个入口分别打开，提示词/轨迹/终答完全一致。

回退：feature flag 关闭即回旧面板，主会话未受影响。

### Phase 4：主会话切换到 ConversationTimeline

**目标**：主会话成为最后一个被统一的入口。

改动：

- `ui/src/components/ChatView/index.tsx`：`visibleChatList` 改为直接消费 ProjectionStore rows；
- 删除 `buildMainSessionChatList` / `projectChatDisplayWithTimelineSource` 的运行时职责；
- 轮次导航、子 Agent 名册、Agent tab、文件任务、工作区统一读同一 rows；
- `Dialogue/index.tsx` 只保留给无法重建的旧历史，或直接删除旧分支。

验证：

- 全量前端测试；
- 真实会话：多轮 + 并行工具 + 后台唤醒 + 子 Agent 续跑，检查轮次边界间距、
  终答唯一、刷新不回退；
- 与 Phase 3 的 `SessionPane` 输出做一次同一 session 的对比快照。

回退：保留一个 release 的开关，可切回旧派生层。

### Phase 5：文件树从“会话产物”改为“workspace 投影”

**目标**：谁写的文件都进同一棵树，写完即可预览。

改动：

- 新增 `Cute-agent-case/.../workspace/WorkspaceFileProjection.java`
  （rootSessionId → 文件树、generation、增量合并）
- 复用已存在的 `WorkspaceFileUiEventAdapter` / `WorkspaceFileEventPrinter` 作为写入事件源，
  补首次扫描 readiness（扫描完成前返回 `generation=initializing`，前端显示加载态而不是空树）
- 新增 `GET /api/agent/workspace/{rootSessionId}/files?generation=`
- 前端新增 `ui/src/hooks/useWorkspaceFileTree.ts`，左侧树不再读 `chat.files`
- 预览解析顺序改为：workspace 路径 → 产物目录 → 明确不存在

验证：

- 主 / 后台 / 子 / 孙 Agent 各自写文件，左侧树 2s 内出现；
- 刚写完立即点击预览，连续 20 次无“该文件不在会话产物中”；
- 重命名 / 删除 / 外部编辑器修改，旧响应不覆盖新 generation。

回退：新旧数据源并行一个 release，前端开关切换。

### Phase 6：旧链路退役

**目标**：只剩一套事实重建路径。

改动：

- 删除新链对 `combineData` / `handleTaskData` / `chat.tasks` / `multiAgent.tasks` /
  `projectChatWithTimelineSource` 的依赖；
- 删除旧 run timeline SSE（`/api/agent/runs/{requestId}/timeline/stream`）与
  `follow_idle` 1 秒重连；
- 删除预览扫主会话 `chatList` 找身份的逻辑。

前置条件：Phase 4、Phase 5 在真实会话连续验证通过，且无回退开关触发。

验证：`rg` 断言上述符号只剩历史只读适配或零引用；全量测试 + 文档检查脚本。

### Phase 7：单 workspace SSE 收敛（最后做，只换传输）

**目标**：把每会话一条 SSE 收敛成每 workspace 一条，根治浏览器同源 6 连接上限。

这一步不改变 row 语义，只改变 frame 的承载方式（`topic: conversation/files/taskIndex`）。
放在最后，是因为它风险独立、可单独回退，且前六阶段完成后才有稳定内容可承载。

## 6. 数据流推演：一个子 Agent 任务在新链路上的完整路径

```
用户提交 → HTTP 命令（带 clientCommandId）
  → 后端建 run，写 Ledger
  → row 层立刻产出 userInput 行（行身份由服务端分配）
  → SSE delta: upsertRow(userInput) → 前端用 ACK 的 rowId 替换乐观行

模型输出正文
  → ledger 写 llm_invocation
  → row 层产出/追加 assistantText 行（rowId = llm:{id}）
  → SSE delta: appendText（带 fromSeq/toSeq）
  → 前端只 append，不判断“这是不是重复”

派发子 Agent
  → SubAgentRunner 先写 child_session_id / child_request_id
  → row 层把父 toolCall 行替换为 subagent 行（同一实体，仍是一行）
  → 子 Agent 自己的 session 另有一条 projection，父会话不复制子行

子 Agent 写文件
  → workspace 文件事件 → 根会话文件 topic
  → 文件树 generation+1，前端 upsert

本轮结束
  → 该 run 最后一条 assistantText 标 phase=final（不新增行）
  → 行状态单向收敛为 COMPLETED
  → 下一轮 run 起始时分配新的 orderKey 与 turnId

刷新 / 重连
  → 带 logEpoch + seq
  → 服务端能续则 delta，不能续则 snapshot
  → 前端整体替换，结果与刷新前完全一致
```

每一处历史 bug 在这条链上都有唯一负责的一层，不再存在“前端两个地方各算一次”的可能。

## 7. 风险与对策

| 风险 | 对策 |
|---|---|
| 一次性大改再次失控 | 每阶段独立开关 + 独立回退点；Phase 4 之前主会话完全不受影响 |
| 历史数据身份为空 | 明确区分“不可重建”与“身份缺失”，不猜、不回填假数据 |
| 长会话内存增长 | tail 界 + 按 run 分页 + `hasOlder` 由 run 游标决定 |
| 父子帧竞争导致重复 | 服务端单点归约 + 行终态锁 + 前端只应用 |
| 6 连接上限复现 | Phase 7 收敛为单 workspace 连接；在此之前不新增常驻连接 |
| 文档再次落后于代码 | 每阶段结束同步 `docs/architecture/timeline-render-contract.md`、`docs/architecture/frontend-architecture.md`、`docs/reference/test-suite-map.md`，并跑 `scripts/check-docs.ps1` |

## 8. 验收标准（全部满足才算完成）

1. 任一轮 run 内，同一助手正文、工具卡、子 Agent 卡只出现一次；
2. 续跑 run 不覆盖上一轮终答，两轮之间有清晰边界；
3. 运行中刷新、断线重连、后端重启后，rows 与刷新前一致；
4. 至少三层子 Agent，从主会话卡、左侧树、右侧面板、嵌套卡四个入口打开，
   提示词 / 轨迹 / 终答完全一致；
5. 前台 / 后台 / 任意层级子 Agent 写的文件，左侧树实时可见且可立即预览；
6. 已完成工具卡不再出现运行中或扫光；
7. 空闲会话不产生周期性重连；
8. `combineData` / `handleTaskData` / `multiAgent.tasks` / `chat.tasks` 不再参与新链路；
9. 全量前端测试、后端定向测试、`tsc --noEmit`、`scripts/check-docs.ps1` 全绿。

## 9. 2026-12-08 真实验收记录

### 9.1 验收结论

- 主会话回放：`ROOT_OK` 只出现一次，子 Agent 只保留一张派发卡。
- 子会话面板：提示词、孙 Agent 卡、`CHILD_OK` 正常，重复 `subagent:*:final` 已消失。
- 从子面板点孙 Agent 卡：能打开孙会话并显示提示词与 `GRANDCHILD_FIX_OK`，
  不再出现“历史身份缺失”。
- 实时：`LIVE_PROMPT_FIX_OK` 发送后提示词立即出现，终答只出现一次，
  完成后无“工作中”；刷新后计数一致。

### 9.2 验收中发现并修复的根因

1. 子 run 自己的终答携带父级 `parentToolUseId`，被误投影成 `subagent:*:final` 派发卡；
   现在只有存在 `subAgentId`，或 `parentToolUseId` 存在且 `requestId != runId`
   时才视为嵌套子结果（`TimelineItemProjection`）。
2. `ConversationRowMapper` 的 SUBAGENT payload 优先取 `parentToolUseId` 当
   `toolCallId`，导致孙卡与父卡撞 tab key；改为优先取自己的 `toolCallId`。
3. 实时 `isFinal=true` 末帧带完整快照却被当增量 append，终答成倍拼接；
   `ConversationLiveProjector.isAppend` 对终帧返回 false。
4. run 收口后行仍停在 `RUNNING`；新增 `SessionProjection.finishRun`，
   finished 帧统一收敛该 run 名下残留运行行与 turn header。
5. 连续 follow-up run 的事件帧可能一直不带 query，实时投影因此永远缺 `userInput`，
   而刷新又复用同一份活投影，导致刷新也补不回来。现由
   `ExecutionLedgerQueryService.queryRunPrompt` 按 `runId` 回读账本 `query_text`
   回填，冷/热两链路统一只认账本事实。

### 9.3 验证明细

- `TimelineItemProjectionTest`：26 个全过。
- `ConversationLiveProjectorTest`（12）、`SessionProjectionTest`（10）、
  `SessionProjectionServiceTest`（4）、`ConversationRowMapperTest`（8）、
  `ConversationRowNormalizerTest`（9）：43 个全过。
- 浏览器：`C:\Users\WWZ\ego\cute-accept-20261208\round-49` 至 `round-57` 截图与快照。

### 9.4 尚未完成

- 主会话 `ChatView` 仍走旧链，尚未切到 `SessionPane`（Phase 4）。
- 未新建 `ai_agent_conversation_row` 表（本 feature 采用方案 A：服务端内存组装）。
- 文件树仍是会话产物口径，不是 workspace 投影。

## 10. Phase 4 灰度（2026-12-08）

### 10.1 已完成

- 主会话在“投影完整覆盖已加载历史且当前空闲”时，直接渲染服务端 `ConversationRow`：
  `ChatView` 仍复用 `VirtualizedTurnList` 和流式尾行，单轮改为
  `ConversationTurnView`，不再经过 `Dialogue` 的 `chat.tasks` 组装。
- 首屏 `tailRuns` 固定为 20；`hasOlder=true` 通过“加载更早记录”继续向前分页，
  不再回退旧链。
- 单轮动作补齐：最后一轮撤销、终答复制、按 turn 复盘；撤销用本地
  `undoneTurnId` 隐藏，和旧链“只改前端会话”的语义一致。
- 运行中同样走行渲染：新消息尚未进入投影时短暂回退旧链，投影出现后立即切回；
  运行中的最后一轮仍通过 `liveTail` 常驻挂载，投影没落 `userInput` 时用本地输入兜底。
- `userInput.attachments` 投影用户上传附件；turn header 时间按服务端时区转绝对时间，
  修掉冷/热相差 8 小时的问题。

### 10.2 验收

- 真实浏览器：老会话 2 轮、新会话首轮、完成后切回行渲染、撤销、刷新；
  控制台无“run 不存在 / 当前会话不存在 / 历史身份缺失”。
- `vitest run`：246 文件、2255 测试全过；新增 `ConversationTurnView.test.tsx`。
- `tsc --noEmit`、改动文件 ESLint 全过。
- `SessionProjectionServiceTest` 5 个全过（含附件与时间戳断言）。

### 10.3 仍未完成

- 旧链 `combineData` / `handleTaskData` / `chat.tasks` 尚未删除，下一步单独退役，
  不再保留备用展示链路。

## 11. 按 run 分页（2026-12-08）

### 11.1 已完成

- 后端 `ConversationSnapshot` 增加 `oldestCursor`；`SessionProjectionService`
  用 `(create_time, id)` keyset 读取更早一页 run，并向前补齐到 turn 起点，
  续跑 run 跨页时不会拆出第二个轮次头或重复用户输入。
- 新增 `GET /api/agent/conversation/sessions/{sessionId}/rows/older`；
  鉴权与 `/rows` 一致，游标必须属于当前 session。
- 前端 store 增加 `prependOlderRows`：只按 rowId 合并，不覆盖
  `seq/logEpoch/watermark`，同 rowId 以实时行为准；重连快照仍只覆盖 tail 时，
  本地已加载的更早页会保留。
- 主会话行模式不再因 `hasOlder` 回退旧链；首屏固定 20 个 run，
  更早内容由 `SessionPane` / `VirtualizedTurnList` 的“加载更早记录”补齐。

### 11.2 验收

- `SessionProjectionServiceTest` 8 个全过，覆盖续跑跨页补齐、游标分页不重复、
  跨 session 游标拒绝。
- `conversationProjectionStore.test.ts` 8 个全过，覆盖更早页合并、重连保留
  已加载历史、`hasOlder=false` 时整体收敛。
- `vitest run`：247 文件、2261 测试全过；`tsc --noEmit` 与改动文件 ESLint 通过。

## 12. 普通会话旧展示链退出（2026-12-08）

### 12.1 已完成

- 普通会话（非集群、非 dataAgent）不再按“投影是否 ready / 是否覆盖最后一轮”
  切回旧 `Dialogue`；投影未就绪时用本地“待发送轮”占位，投影接管后自动退场。
- 占位轮去重同时认 `requestId` 和“最新运行轮的提示词相同”：
  requestId 晚于投影到达时，同一句用户消息也不会渲染两轮。
- 普通会话执行轨迹现在始终只有一套事实：服务端 `ConversationRow`。
  旧 `Dialogue` 分支只保留给集群模式。

### 12.2 验收

- 真实浏览器：已有会话 `.chat-dialogue` 始终为 0；新发消息从第一帧起就是行渲染，
  只新增一轮，没有重复用户消息；控制台无“当前会话不存在 / 历史身份缺失”。
- `vitest run`：247 文件、2261 测试全过；`tsc --noEmit`、ESLint 通过。

### 12.3 仍未完成

- `combineData` / `handleTaskData` / `chat.tasks` / `multiAgent.tasks` 仍作为
  HITL、任务列表、工作区选择、子 Agent 名册的控制适配层存在；它们不再参与
  普通主会话执行轨迹渲染，但还没有从控制链路彻底删除。

## 13. HITL dock 迁到 canonical 行（2026-12-08）

### 13.1 已完成

- 新增 `ui/src/components/ChatView/hitlDockFromRows.ts`：
  行 → `CHAT.Task` 的适配只做字段还原，不重新解释交互语义；
  `resolveHitlDockFromRows` 按 desktop > ask > approval 选最新 pending。
- `ConversationRowMapper` 的 HITL payload 补齐卡片自包含字段：
  `questions / controlId / reason / streamUrl / sessionId / approvalId /
  planContent / planFilePath / approved / feedback / hitlStatus / resolved`。
- `ChatView` 的 dock 在普通会话优先消费行；旧 `resolveHitlDockSlot` 只在
  投影还没有任何行（新会话首帧）或集群模式里兜底。
- `PlanComposerBar` / `buildComposerPlanModel` 支持显式 `tasks`，审批条与
  ask/desktop 共用同一份行事实。

### 13.2 状态收敛

- 行状态优先读 `payload.hitlStatus`；`resolved` 与行终态只在卡片没给状态时
  兜底，避免 run 收口把仍待回答的卡误判成已完成。
- 同一交互可能在续跑 run 里再次投影；按 questionId / approvalId / controlId
  去重，后到的行覆盖先到的行。
- 用户提交回答/批准/完成操作后，`SessionProjectionService.settleHitl` 在业务表
  写入成功后把同一 `rowId` 原地刷新成 `COMPLETED`（`resolved=true`）并推送
  `upsertRow`；前端不再保留 `collectSettledHitlKeys` 这类本地已决桥。
- 冷回放仍从 HITL 业务记录还原终态，实时与刷新后的结果来自同一份事实。

### 13.3 验收

- `ui/src/components/ChatView/hitlDockFromRows.test.ts`：desktop 优先、
  resolved 不显示、同身份后到行覆盖、payload 透传、无状态时回落行状态、
  本地已决覆盖。
- `ConversationRowMapperTest`：HITL 行自包含 plan approval / ask / desktop
  payload，`resolved` 与 `hitlStatus` 正确。
- `SessionProjectionServiceTest.settleHitlRefreshesTheLiveRowWithoutANewRunFrame`
  保护实时结算增量；真实浏览器验收见 13.4。

### 13.4 真实验收（2026-12-08）

- `session-1796733097052-1077`：选 A 提交后 dock 在数秒内退场，后端行变为
  `status=COMPLETED / hitlStatus=answered / resolved=true`，resume run 正常
  产出终答；刷新前后时间线一致，无“当前会话不存在 / 历史身份缺失”。
