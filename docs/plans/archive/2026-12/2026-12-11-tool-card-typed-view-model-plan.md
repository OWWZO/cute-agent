---
title: 工具卡类型化视图模型与 ResultMap 视图层退役计划
type: plan
status: superseded
owner: wwz
created: 2026-12-11
last_reviewed: 2026-12-11
scope: ui + docs
supersedes:
superseded_by: plans/active/2026-12-16-tool-card-display-protocol-and-legacy-removal-plan.md
---

# 工具卡类型化视图模型与 ResultMap 视图层退役计划

日期：2026-12-11  
范围：`D:\Java Code\ai-agent\Cute-agent`  
关联文档：

- `docs/plans/active/2026-12-09-resultmap-retirement-typed-stream-event-plan.md`（wire 层已收官）
- `docs/architecture/timeline-render-contract.md`
- `docs/reference/test-suite-map.md`

## 1. 一句话

把工具卡从“`CHAT.Task + 自由 resultMap 字段袋`”改成 ZCode 式的
“canonical 行 → 唯一适配器 → 强类型 `ToolCardModel`（base + presentation 判别联合）→ renderer 注册表”；
删掉 `resultMap` 这个视图字段袋，而不是给它改名。

## 2. 现状：不是 wire 兼容，是视图层自由袋子

### 2.1 真实数字（2026-12-11 核对）

- `task.resultMap`：90 行匹配，分布在 19 个文件（含 5 个测试文件）。
- `resultMap` 标识符：约 1059 处匹配 / 95 个文件；大头是 helper 形参
  `MESSAGE.ResultMap`、测试 fixture 和 `deepSearchCanonicalizer`。
- 后端生产端 `put("resultMap")` 已是 0；`StreamPayloadResolver` 只读扁平字段。

结论：这层残留**不影响前后端契约**，但它仍然是前端内部唯一没有类型约束的数据通道。

### 2.2 唯一生产点

`ui/src/conversation/render/conversationToolTask.ts:42` 的
`toConversationToolTask(row)` 把 `row.payload` 摊平成三份：

1. 顶层 `CHAT.Task` 字段（`toolName`、`status`、`argumentsText`…）
2. `resultMap`（`...stage`＋同一批字段的副本）
3. `id/taskId/messageId` 三处重复的行身份

HITL 走同文件 `:120` 的 `toConversationHitlTask`，是第二个同类出口。

### 2.3 消费侧靠“猜名字”

- `ui/src/components/Dialogue/tools/toolRegistry.tsx:47` 的
  `resolveToolRendererKind(tool: CHAT.Task)` 读 `toolName` / `messageType` 分流。
- `ui/src/utils/chat/toolCalls.ts:161` 的 `resolveTaskResultMap`、
  `:213` 的 `resolveTaskToolResult` 等 helper 继续从袋子里按字符串键取字段。
- 各工具卡再各取各的：`tool.taskParam`、`resultMap.toolResult`、`resultMap.code`、
  `resultMap.searchResult.docs`、`resultMap.tasks`…

### 2.4 为什么这一定会反复出 bug

1. **类型不是结构，是命名约定**：拼错 `toolRsult`，`tsc` 不报错，运行时静默 `undefined`。
2. **同一语义多份来源**：`output` / `toolResult` / `stage.toolResult` 三处都可能存在，
   优先级靠 if 顺序，改一处就会让另一处回退。
3. **合并语义不设防**：后到的帧可以整包覆盖先到的 `toolName/toolCallId`，
   于是出现“完成又变运行中”“卡片换身份”。
4. **新增字段零成本、删字段零报警**：专用卡的事实不停往袋子里塞，
   没有编译期约束告诉你有几个消费方。

对照上一轮已经修掉的 wire 层 `resultMap.resultMap` 嵌套：根因是同一个，
只是从“协议里猜信封深度”变成了“视图里猜字段存在性”。

## 3. ZCode 参考基线

ZCode 并不是“零适配”，它保留旧 renderer，但把适配收敛成**一层、单向、强类型**。

### 3.1 强类型 row 是唯一事实

`D:\zcode\zcode\ZCode-main\packages\shared\src\zcode-protocol-v4\rows.ts:217`

```ts
ToolCallRow = {
  toolCallId; toolName; status;
  inputText?; input?; output?; error?; progress?; outputPreview?;
  approvalInteractionId?; backgrounded?; workId?; startedAt?; endedAt?;
}
```

没有 `resultMap`，没有“任意附加字段”。

### 3.2 唯一适配边界

`...\packages\ui\src\v4\toolCallRowAdapter.ts:82`

```ts
toolCallRowToLegacyNode(row: ToolCallRow): TaskChatToolCallTreeNode
```

输入强类型、输出强类型（`TaskChatToolCall` 的命名字段 + 类型化 `raw`），
不做多层下钻、不保留自由 map。

### 3.3 renderer 注册表

- `...\packages\ui\src\ToolCallBlocks\resolveRenderer.ts`：只做 tool identity → renderer 的纯分流。
- `...\packages\ui\src\ToolCallBlocks.tsx`：装配 typed render context 后交给 renderer。

**关键判断**：ZCode 的稳定性不来自“没有适配层”，而来自
“适配只有一处、输出有名字、renderer 只认一个类型”。

## 4. 目标模型

新增一个前端视图模型文件，例如
`ui/src/conversation/render/toolCardModel.ts`：

```ts
type ToolCardBase = {
  rowId: string;
  toolCallId: string;
  toolName: string;
  family:
    | "shell" | "read" | "write" | "search" | "mcp"
    | "agent" | "deep_search" | "browser" | "hitl" | "session_tasks";
  status: "running" | "waiting_input" | "success" | "failed" | "cancelled";
  input?: unknown;
  inputText?: string;
  output?: { text: string; truncated?: boolean; display?: ToolOutputDisplay };
  error?: { code?: string; message: string };
  artifacts?: ArtifactRef[];
  startedAt?: number;
  endedAt?: number;
  childRowIds: string[];
};

type ToolPresentation =
  | { kind: "generic" }
  | { kind: "agent"; prompt: string; description: string; agentName: string;
      childSessionId?: string; childRequestId?: string; phase: string;
      progressLines: string[]; liveText?: string; elapsedMs?: number; summary?: string }
  | { kind: "deep_search"; stage: "extend" | "search" | "chapter_summary" | "report";
      queries: string[]; docs: Doc[][]; chapters: ChapterState[]; answer?: string }
  | { kind: "browser"; steps: BrowserStep[]; streamUrl?: string }
  | { kind: "hitl"; interactionType: "ask_user_question" | "plan_approval" | "desktop_control";
      questions?: Question[]; approvalId?: string; planContent?: string; status: string }
  | { kind: "session_tasks"; tasks: TodoItem[]; total: number;
      completed: number; inProgress: number };

type ToolCardModel = ToolCardBase & { presentation: ToolPresentation };
```

### 4.1 硬规则

1. renderer 只接 `ToolCardModel`，不再接 `CHAT.Task`。
2. 状态只有一个 `status`；不再同时判断 `status / isFinal / finish`。
3. 卡片种类只认 `presentation.kind`；阶段只认 `presentation.stage`。
4. 行身份（`rowId / parentRowId / entityId / turnId / assistantResponseId`）留在 row，不进 presentation。
5. 专用事实进 `presentation` 联合类型，不进自由字段袋。
6. 只允许一个边界适配器 `toToolCardModel(row)`；它输出命名字段，不输出 `Record<string, unknown>`。
7. 旧数据不猜、不回退：缺字段就是统一“数据不完整”空态。

### 4.2 与现状的对应关系

| 现在 | 目标 |
|---|---|
| `ConversationRow` | 仍是 canonical 行，不变 |
| `toConversationToolTask`（造 `CHAT.Task`） | 改为 `toToolCardModel`（造 `ToolCardModel`） |
| `resolveToolRendererKind(tool: CHAT.Task)` | `resolveToolRendererKind(model: ToolCardModel)` |
| renderer 内部 `resolveTaskResultMap(task)` | renderer 直接读 `model.output / model.presentation` |
| `CHAT.Task.resultMap` | 删除 |
| `MESSAGE.ResultMap` 上的工具字段 | 删除，只保留仍被非工具卡使用的字段 |

## 5. 迁移顺序

原则：按工具族逐批迁移，每批保持视觉不变、每批可独立回滚；
最后才删类型，用 `tsc` 一次性暴露全部残留。

### Phase 1：generic 工具族（低风险，先拿三分之一）

范围：

- `ui/src/utils/chat/toolCalls.ts`
- `ui/src/utils/taskArtifacts.ts`
- `ui/src/components/Dialogue/tools/toolTaskAdapter.ts`
- `ui/src/components/Dialogue/tools/toolStreamPreview.ts`
- `GenericToolCall / EditToolCall / ReadToolCall / McpToolCall`

改法：

1. 新增 `ToolCardModel` 与 `toToolCardModel`。
2. generic/edit/read/mcp 四个 renderer 改接 `model`，直接读命名
   `input / inputText / output / error / status / artifacts`。
3. `ConversationRowView` 对这几类行改用新适配器；HITL 与专用卡暂时仍走旧出口。

验收：

- Bash / read / write / edit / search / MCP 卡片视觉零变化。
- 流式参数增长、首帧出卡、完成态不闪回、工具卡不再闪扫光。
- `toolCalls.test.ts`、`toolTaskAdapter.test.ts`、`toolRegistry.test.ts` 通过。

### Phase 2：deep_search

范围：`deepSearchCanonicalizer.ts`、`renderTasks.ts`、`deepSearch.ts`（当前最大热点，66 + 53 + 26 处）。

改法：把 `searchResult / queries / docs / chapters / answer` 收进
`presentation: { kind: "deep_search", stage, ... }`；删除
`resultMap.searchResult` 与 `resultMap.code` 兜底。

验收：extend / search / chapter_summary / report 四个阶段各自渲染正确，
阶段推进不丢已展示的 queries/docs。

### Phase 3：Agent / 子 Agent

范围：`ui/src/utils/chat/subagent.ts`、`agentRuntimeProjector.ts`、`SubAgentToolCall`、
`SubAgentDirectoryPanel`、`AgentDetailPanel`。

改法：`childSessionId / childRequestId / prompt / agentName / phase / progressLines /
elapsedMs / summary` 全部进 `presentation: { kind: "agent" }`；
身份只从 row 取，不再从 `resultMap` 或父会话卡片扫描补。

验收：主会话、左侧会话树、右侧面板、嵌套孙 Agent 四个入口打开同一子会话，
提示词/轨迹/终答一致；运行中不再显示“历史身份缺失”。

### Phase 4：HITL 与专用卡

范围：`AskUserQuestionCard`、`PlanApprovalCard`、`DesktopControlCard`、
`hitlDockFromRows.ts`、`hitlDockModel.ts`、`session_tasks` 卡，
以及右侧预览面板：`ActionPanel/ActionPanel.tsx`、`useMsgTypes.ts`、
`panelContent.ts`、`panelResolver.ts`、`dataQueryModel.ts`。

改法：`questions / approvalId / planContent / tasks / total / completed` 进
`presentation: { kind: "hitl" | "session_tasks" }`；`toConversationHitlTask` 删除。
ActionPanel 改为直接读 `ToolCardModel`，不再调用 `resolveTaskResultMap`。

验收：待确认卡刷新可恢复；回答后工具卡与源 run 一起收口；不再出现“工作中”残留。

### Phase 5：删类型

1. 从 `CHAT.Task`（`ui/src/types/chat.ts:146`）和 `MESSAGE.Task`
   （`ui/src/types/message.ts:62`、`:115`）删除 `resultMap`。
2. 跑 `pnpm exec tsc -b`，按报错逐个清掉残留读取。
3. `ConversationRowView` 不再构造 `CHAT.Task`。
4. 判定 `MESSAGE.Answer.resultMap`（`ui/src/types/message.ts:55`）：
   先确认 `Answer` 是否仍有调用方；没有就连同 `Answer` 删除，
   有则保留响应类型但删掉全部工具字段。
5. 全仓 `rg "resultMap"` 在 `ui/src` 归零（文档与历史计划除外）。

验收：`rg -n "resultMap" ui/src` 无代码命中；全量 vitest + tsc + eslint 通过。

## 6. 明确不做

- 不改视觉语言、Tailwind token、卡片布局与动效。
- 不改后端 wire 协议；本轮纯前端视图层。
- 不为旧历史会话保留 `resultMap` 兼容路径；缺字段统一空态。
- 不顺手重构无关组件或删除 HEAD 既有 lint 问题（如 `ui/src/utils/chat.ts` 的 `findRoundInsertIndex`）。

## 7. 验收标准

自动化：

- `pnpm exec vitest run` 全量通过。
- `pnpm exec tsc -b` 通过。
- `pnpm exec eslint`（改动文件）通过。
- `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`：
  `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

真实会话：

1. 派发后第一帧就出现工具卡，参数流式增长。
2. 工具完成后不再闪回运行中、不再闪扫光。
3. 三层子 Agent 从任意入口打开，提示词/轨迹/终答一致。
4. HITL 刷新后仍在，回答后与源 run 一起收口。
5. 完成态卡片、历史回放、刷新后三种视图完全一致。

## 8. 风险与对策

| 风险 | 对策 |
|---|---|
| 一次改太多导致视觉回归 | 按族分批，每批跑该族测试 + 截图对比 |
| 专用卡字段遗漏 | 以 `presentation` 联合类型为清单，缺字段 `tsc` 直接报错 |
| 旧测试大量 fixture 依赖 `resultMap` | 按 Phase 同步改 fixture，不保留双写 |
| 迁移期间两套模型并存 | 每 Phase 只允许一个族双轨，Phase 5 前必须清零 |

## 9. 文档影响面

实施时同步：

- `docs/architecture/timeline-render-contract.md`：补“工具卡视图模型”一层。
- `docs/architecture/frontend-architecture.md`：更新工具卡渲染链路。
- `docs/reference/test-suite-map.md`：新增 `toolCardModel` 契约测试条目。
- 本计划状态：全部 Phase 完成后改为 `status: done` 并归档。

## 10. 与 ZCode 的完整对齐差距（本计划之外）

本计划只把**前端工具卡视图层**对齐到 ZCode。要整条协议一致，还差三层，
每一层都是独立批次，不能混在工具卡迁移里做：

| 层 | ZCode | 当前项目 | 差距 |
|---|---|---|---|
| 行协议 | `conversationRowSchema = z.discriminatedUnion("kind", …)`（`zcode-protocol-v4/rows.ts:418`） | `ConversationRow.payload: Record<string, unknown>`（`ui/src/conversation/protocol/rows.ts:68`）+ 后端 `Map<String, Object>` | 最大差距：payload 无结构约束 |
| 工具行 | `toolCallRowSchema` 强类型（`rows.ts:191`） | 同一 `payload` map，前端适配后才强类型 | 本计划后仅前端对齐 |
| 实时事件 | `ZCodeStreamEvent` 类型化 union（`zcode-task-types-core.ts:432`） | 扁平 `eventData` + `messageType` 字符串分流 | 未对齐 |
| 持久化 | message part strict union | timeline item + 行投影，payload 仍是 map | 未对齐 |
| 命令 | commandId + ACK + 幂等 | 已完成同类收口 | 基本对齐 |

### 10.1 下一批（Phase 6）：wire payload 判别联合

做法：

1. 后端为每个 `ConversationRowKind` 定义 payload schema，投影时只写这些字段。
2. 前端 `ConversationRow` 改为按 `kind` 收窄的联合类型，
   `payload` 不再是 `Record<string, unknown>`。
3. `toToolCardModel` 的输入因此天然强类型，Phase 1–5 的适配器可以进一步变薄。
4. `CONVERSATION_PROTOCOL_VERSION` 升主版本（1.0 → 2.0），旧行直接拒绝。

为什么放后面：这是前后端同时改的 breaking change，必须等工具卡迁移稳定、
视觉验收通过后再动；否则前端一改协议，历史回放和实时流会同时回归。

**判断标准**：只有做完 Phase 6，才能说“前后端协议和 ZCode 一致”；
Phase 1–5 完成时，准确说法是“前端工具卡视图层和 ZCode 一致，wire 协议仍是自由 map”。

> **2026-12-11 更新**：Phase 6 已完成。行 payload 现在是按 kind 判别的封闭
> schema（后端 `ConversationRowPayload`，前端判别联合），协议主版本升到 2.0。
> 详见 `2026-12-11-wire-payload-typed-contract-plan.md`。

## 11. 实施进度

### 2026-12-11 · Phase 1 完成

已落地：

- 新增 `ui/src/conversation/render/toolCardModel.ts`：唯一适配边界
  `ConversationRow → ToolCardModel`，分流规则从 `toolRegistry` 收口到
  `buildToolCardModel`；模型按 `presentation.kind` 组成判别联合。
- `GenericToolCall` / `EditToolCall` / `ReadToolCall` / `McpToolCall` 只读模型字段，
  不再直接调用 `resolveTaskResultMap` / `resolveTaskToolOutput` 等旧解析器。
- `toolRegistry` 只按 `model.presentation.kind` 分流；未迁移的 Agent / AskUser /
  Desktop 卡通过显式 `legacyTask` 透传，右侧预览回调同样只透传。
- `Timeline`（旧 Home 入口）通过 `toToolCardModelFromTask(task)` 进入同一模型；
  canonical 行通过 `toToolCardModel(row)` 进入。
- 新增契约测试 `ui/src/conversation/render/toolCardModel.test.ts`。

当前边界：

- `toToolCardModel(row)` 内部仍调用 `toConversationToolTask(row)`，
  `resultMap` 读取已集中到适配器和尚未迁移的族（Agent / HITL / ActionPanel），
  不再散落在 generic 渲染器里。
- `legacyTask` 只用于尚未迁移的回调与预览面板，Phase 3–4 删除。

验证：

- `pnpm exec vitest run`：249 文件、2101 用例全部通过。
- `pnpm exec tsc -b`：通过。
- `pnpm exec eslint`（改动文件）：0 error，仅既有 fast-refresh warning。
- `scripts\check-docs.ps1`：failures 0、broken links 0、broken code anchors 0。

只读子 Agent 审计后补的两处修正：

- raw JSON 兜底不再丢原始结果：`ToolCardModel` 增加 `rawResult`，
  空卡仍能展示工具结果对象，而不是退化成空数组。
- 按 kind 懒解析：只有 edit/generic 才读 patch，只有 MCP 才读进度，
  未迁移的 Agent/AskUser/Desktop 不再做无用的输出解析；Timeline 的嵌套模型改为 memo。

### 2026-12-11 · Phase 2 完成（deep_search）

已落地：

- `ToolCardModel` 增加 `presentation: { kind: "deep_search"; view }`，
  `view` 类型为既有的 `DeepSearchTimelineCardModel`。
- `DeepSearchPreviewItem` 不再接收 `CHAT.Task` 自行解析，改为接收
  `view + previewTask + rowId`；展示字段全部来自模型，`previewTask` 只用于点击打开右侧面板。
- `ConversationRowView` 与 `Timeline` 的 deep_search 分支都先走
  `toToolCardModel(row)` / `toToolCardModelFromTask(task)`，再渲染 `presentation.view`。
- 嵌套工具列表新增 `NestedToolNode` 包装，按 `tool` 引用 memo 化 deep_search 视图，
  避免长会话每帧重建 docs/chapters。

当前边界：

- `deepSearch.ts` 的 `buildDeepSearchTimelineCardModel` 仍是“任务 → 视图”的内部归一化，
  组件层已不再直接读 `resultMap`；该函数会随 Phase 5 删除 `CHAT.Task` 一起收口。
- `renderTasks.ts` / `deepSearchCanonicalizer.ts` 仍服务于旧的 Home 派生链路，
  属于 Phase 5 的旧链路退役范围。

验证：

- `pnpm exec vitest run`：249 文件、2103 用例全部通过。
- `pnpm exec tsc -b`：通过。
- `pnpm exec eslint`（改动文件）：0 error。

### 2026-12-11 · Phase 2 真实 E2E 与补强

真实浏览器（Orca 启动后端 + Ego 操作 `localhost:3000`）验证了
`deep_search` 的实时与刷新链路，并发现两处缺口：

1. canonical 目录行只有 `tool_call` / `tool_result` 时，卡片类型仍是
   `tool_result`，专用卡会退化成普通工具行。现在 `ConversationRowMapper`
   在 `toolName=deep_search` 且没有阶段帧时，从工具入参补一张最小阶段卡：
   运行中为 `extend`，终态为 `report`；不复制报告正文。
2. replay 的 `report` 阶段只带顶层 `query`、不带 `searchResult.query`，
   富卡标题会退化成“研究报告”。`buildDeepSearchTimelineCardModel` 与
   `buildDeepSearchPreviewModel` 现在按
   `chapterTitle → searchResult.query → query → 默认文案` 回退。

同时收口停止态：`extend` 阶段遇到 `cancelled/failed` 不再保持
`loading=true`，卡片显示“已停止”，避免停下来的搜索继续转圈。

真实结果：

- 实时：工具调用一出现即为“查询方向 / 正在搜索 / 已完成查询分解…”，
  不再出现 `deep_search {"reportFileName"...}` 普通工具行。
- 刷新：已完成的 run 显示“报告完成”，点击可打开 Markdown 报告；
  被停止的 run 显示“搜索完成/已停止”，来源数正确。
- 验证：`vitest` 249 文件、2105 用例通过；`tsc -b`、eslint 通过；
  `ConversationRowMapperTest` 与 `SessionProjectionServiceTest` 通过。

### 2026-12-11 · Phase 3 第一步（Agent 卡）

已落地：

- `ToolCardModel` 的 `agent` 分支增加
  `presentation: { kind: "agent"; view: SubAgentDisplay }`；
  `childSessionId / childRequestId / prompt / agentType / phase / progressLines /
  elapsedMs / summary` 由唯一适配器一次解析，渲染器不再自己调
  `resolveSubAgentDisplay(task)`。
- `SubAgentToolCall` 改为只读 `model.presentation.view` 与 `model.status`；
  `legacyTask` 只保留给 `onOpenAgent / changeActiveChat` 回调。
- 新增 `toAgentToolCardModel(model)` 收口嵌套判别联合的收窄，
  `toolRegistry` 不再手写 `as Extract<...>`。
- `AgentDetailPanel` 增加可选 `model`，右侧 tab 由 `ChatView` 用同一适配器
  构建一次后传入；面板不再自己调用 `resolveSubAgentDisplay(task)`。

当前边界：

- 四入口（主会话、左侧树、右侧面板、嵌套孙 Agent）已完成真实浏览器验收。

真实浏览器（Ego）已验证主会话派发链路：

- 主会话出现 `Agent general-purpose` 单行摘要卡，带
  `data-agent-child-session-id=sub_...` 与稳定 `toolCallId`。
- 点击卡片右侧面板显示同一轮的提示词、思考、终答「子代理完成」；
  没有出现「历史身份缺失」「正在建立子会话」「没有可用的独立会话轨迹」。
- 嵌套孙 Agent：在第一个子 Agent 的右侧面板里再点它的派发卡，第二个
  `general-purpose` tab 正常打开，提示词与终答「孙代理完成。」一致，
  同样没有身份缺失。
- 左侧会话树：展开主任务的子会话列表并点进 `121-v2-b` 子会话，主区
  显示完整提示词、思考、Write/Read 工具卡、终答和文件卡；
  轨迹可展开，没有「没有可用的独立会话轨迹」。

验证：

- `pnpm exec vitest run`：249 文件、2107 用例通过。
- `pnpm exec tsc -b`：通过。
- `pnpm exec eslint`（改动文件）：0 error，仅既有 fast-refresh warning。

### 2026-12-11 · Phase 4 第一步（HITL 卡）

已落地：

- 新增 `conversation/render/hitlCardModel.ts`：把 `hitl` 行按
  `interactionType` 解析成三种只读模型：
  `ask_user`（问题/回答/状态）、`plan_approval`（审批字段/终态）、
  `desktop_control`（controlId/streamUrl/完成态）。
- `ConversationRowView` 的 `hitl` 分支不再构造 `CHAT.Task` 走 `ToolItem`，
  而是直接渲染 `AskUserToolCall / PlanApprovalCard / DesktopControlCard`，
  输入就是模型。
- 三个卡片组件都支持 `model`；旧 Timeline 仍可传 `tool`，组件内部只保留
  一条 legacy 兜底解析，canonical 行不再走它。

当前边界：

- `ChatView/hitlDockFromRows.ts` 已同时返回 `models / desktopModel /
  askModel / approvalModel`，dock 选槽与“是否还在等用户”直接读模型；
  `tasks` 只保留给 `PlanComposerBar` 复用。
- `AskUserQuestionCard` 支持 `model`，questionId/status/questions/sessionId
  都从 `AskUserHitlCardModel` 读取；桌面 dock 直接用 `DesktopHitlCardModel`。
- 新增 `sessionTaskCardModel.ts`：`session_tasks` 行直接产出当前/上一份
  Todo 快照，`SessionTaskList` 用模型算“完成/开始”增量，不再经过
  `ToolItem`。
- `ActionPanel` 已在 Phase 4 第二步迁移到 `PanelTaskModel`，见下节。

验证：

- `pnpm exec vitest run`：251 文件、2112 用例通过。
- `pnpm exec tsc -b`：通过。
- HITL 相关：`hitlCardModel.test.ts`、`AskUserQuestionCard.test.ts`、
  `PlanApprovalCard.test.ts`、`ConversationRowView.test.tsx`、
  `hitlDockFromRows.test.ts`、`hitlDockModel.test.ts` 全部通过。

### 2026-12-11 · Phase 4 第二步（右侧预览面板）

已落地：

- 新增 `components/ActionPanel/panelTaskModel.ts`：
  `toPanelTaskModel(task)` 是面板唯一适配边界，把 `resultMap` 里的
  `toolName / summary / answer / code / codeOutput / reasoningContent /
  searchResult / refList / streamUrl` 等字段解析成扁平 `PanelTaskModel`。
- `useMsgTypes`、`panelContent`、`panelResolver`、`dataQueryModel`、`ActionPanel`
  全部改为只读模型字段；`ActionPanel` 内的桌面控制面板也直接用
  `model.desktop`，不再读 `task.resultMap`。
- 状态改读 `resolveEffectiveToolStatus`：终态 rank 高于 running，
  迟到的运行帧不会把已完成的面板改回运行中。
- 删除 `ActionPanel` 目录对 `getSearchList / ParsedTaskResult` 的对外导出，
  搜索结果列表统一由 `PanelTaskModel.searchList` 提供。
- 新增 `panelTaskModel.test.ts`：终态抗迟到 running、桌面控制字段、
  知识引用列表、deep_search extend 文案。

当前边界：

- `PanelTaskModel` 的输入仍是旧 `CHAT.Task | MESSAGE.Task`；Phase 5 删除
  `CHAT.Task.resultMap` 时只替换这个适配器的输入来源，面板渲染器不用动。
- `dataQueryModel` 的 peers 也逐个走 `toPanelTaskModel`，不再单独解析信封。

验证：

- `pnpm exec vitest run`：252 文件、2116 用例通过。
- `pnpm exec tsc -b`：通过。
- `pnpm exec eslint`（改动文件）：0 error。
- 全量并行下 `AgentDetailPanel.test.tsx` 的 resetModules 用例会超过默认 5s，
  已在该文件内把 testTimeout 调到 20s；单跑该文件 12 用例通过。

### 2026-12-11 · Phase 5（删除 `Task.resultMap`）

已落地：

- `MESSAGE.Task` 改为 `extends ResultMap`，`CHAT.Task` 直接包含
  `searchResult / id / children`，两者都不再有 `resultMap` 字段。
- `resolveTaskResultMap` 改名为 `resolveTaskFields`：现在是恒等函数，
  只做类型收窄；`readResultMapLayers` 与多层信封遍历删除。
- 工具/子 Agent/文件/面板的所有生产读取改为顶层字段：
  `resolveToolCallStreamKey / resolveTaskToolCallId / resolveTaskToolResult /
  resolveToolCallActionText / isImageGenerationFileTask / taskArtifacts /
  taskIdentity / agentPreviewIdentity / subagent / hitlDock* / streamState`。
- `deep_search` 阶段统一走 `resolveTaskDeepSearchStage(task)`：
  行 `messageType` 是 `deep_search`，阶段在 `stage.messageType`；
  旧卡片把阶段直接写在 `messageType` 上的形状仍可识别。
- 实时/回放事件不再二次补 `resultMap`：`buildTaskFromEventData`、
  `mergeToolCallStreamingTask`、`mergeResultMetadataIntoStreamed`、
  `conversationToolTask`、`renderTasks`、`deepSearchCanonicalizer` 全部扁平输出。
- `mergeToolCallStreamingTask` 的终态清理改为在最终对象上删除
  `progressText/progressCurrent/progressTotal/progressPercent`，
  避免扁平 spread 把旧进度重新带回来。
- summary 首屏 + 终态轮默认展开时，`ConversationTurnView` 自动调用
  `onLoadTrajectory` 补拉该轮完整轨迹；停止/失败轮不再出现“过程区
  已展开但永远空白”。

当前边界：

- `MESSAGE.Answer.resultMap` 与 SSE 顶层信封仍是 wire 协议的一部分，
  本轮不动；`useConversationStream` 读 `data.resultMap` 是协议解包，不是任务字段。
- `ConversationReplayFrame.resultMap` 是历史 replay 的传输壳，保留。

验证：

- `pnpm exec vitest run`：252 文件、2116 用例通过。
- `pnpm exec tsc -b`：通过。
- `pnpm exec eslint`（改动文件）：0 error，仅既有 fast-refresh warning。
