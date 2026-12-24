---
title: 视觉交换类型与实时帧契约强类型化计划
type: plan
status: active
owner: wwz
created: 2026-12-11
last_reviewed: 2026-12-11
scope: ui + case + docs
supersedes:
superseded_by:
---

# 视觉交换类型与实时帧契约强类型化计划

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-12-11

关联文档：

- `docs/plans/active/2026-12-11-tool-card-typed-view-model-plan.md`（Phase 1–5 已完成）
- `docs/plans/active/2026-12-11-wire-payload-typed-contract-plan.md`（协议 2.0 已完成）
- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/frontend-architecture.md`
- `docs/reference/test-suite-map.md`

## 1. 背景与问题

协议 2.0 已经把 `ConversationRow.payload` 收成按 `kind` 判别的封闭 schema，
但还有两处“类型表达落后于实际行为”的边界。

### 1.1 视觉层：`CHAT.Task` 仍是 canonical 行的交换类型

上一轮 Phase 5 删除的是 `Task.resultMap` 这层**嵌套信封**；
现在的 `resultMap` 大多是 `const resultMap = resolveTaskFields(task)` 这种
对扁平任务对象的局部别名，本身不再嵌套。真正剩下的问题是：

- `ui/src/conversation/render/rowsToChatItems.ts:58` 把 canonical 行重新组装成
  `CHAT.Task`，再交给名册、工作区文件、任务预览等消费者。
- `ui/src/conversation/render/ConversationRowView.tsx:141` 为每条工具行构造
  `CHAT.Task`，其中一部分只为“未迁移 renderer / 预览回调”服务。
- `ui/src/components/Dialogue/tools/toolPreviewSource.ts:70` 的
  `OpenToolPreviewHandler` 仍以 `CHAT.Task` 作为预览身份载体。
- `ui/src/components/ChatView/index.tsx:1160` 的 Agent tab 身份、右侧面板输入
  仍从 `CHAT.Task` 上取 `toolCallId / childSessionId / childRequestId`。

结果：canonical 行已经强类型，但一跨出渲染器就又回到“字段袋 + 字符串键”，
新增字段没有编译期约束，预览身份只能靠运行时兜底。

### 1.2 实时帧：`payload` 仍是 `Object` / `unknown`

- 后端 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationFrame.java:44`
  的 `payload` 是 `Object`，靠注释说明“snapshot 是 A、delta 是 B”。
- 前端 `ui/src/conversation/protocol/delta.ts:56` 的 `payload` 是 `unknown`，
  消费方再按 `frameType` 各解析一次（`sessionConnection.ts:370`）。

wire JSON 形状已经稳定，缺的是类型表达和单次解析。

### 1.3 为什么值得做

这两处不是当前 bug 的直接来源，但它们让“字段搬家、字段拼错、预览身份丢失”
继续只能在真实会话里暴露。ZCode 的稳定来自两点：

1. 行/事件 schema 是唯一类型来源，消费方不再猜字段。
2. 预览和渲染只认一个强类型视图对象，不认自由任务袋。

## 2. 目标与非目标

### 2.1 目标

- canonical 渲染路径不再构造 `CHAT.Task`；工具卡、HITL、预览统一走
  `ToolCardModel` 或只含身份的 `ToolPreviewRef`。
- 实时帧 `payload` 在后端是 sealed 类型，在前端是按 `frameType` 判别的联合，
  normalizer 只解析一次。
- 加“黄金样例”契约测试：同一份 JSON fixture 同时约束后端序列化和前端解析。
- 视觉零变化：卡片布局、文案、动效、token 全部不动。

### 2.2 非目标

- 不引入 zod 或其它 schema 库。当前 Java 类型才是业务真相源，前端手写
  normalizer 已经承担运行时校验；再引入一份 schema 不会消除“两份定义”，
  只会增加依赖。防漂移改用共享 fixture 对拍（见 B3）。
- 不做 ZCode 的 wire codec / 二进制分片 / 校验和重组。当前是单机 SSE，
  服务端已截断大输出，分片只会新增状态机和 bug 面。
- 不改协议版本号：B 阶段只收紧类型，wire JSON 不变，仍是 `2.0`。
- 不删除旧 `Timeline` 组件；它仍是浏览器卡、系统通知等视觉实现，
  只改它的输入来源。

## 3. 成功标准

- `rg -n "CHAT\.Task" ui/src/conversation/render` 只剩旧 Timeline 兼容入口，
  canonical 行渲染与预览不再出现。
- `rg -n "resultMap" ui/src` 的代码命中只保留协议解包和测试 fixture；
  视图层不再有 `const resultMap = ...`。
- 后端 `ConversationFrame.payload` 类型不再是 `Object`。
- 前端 `ConversationFrame` 是判别联合，`payload` 不再是 `unknown`。
- `vitest`、`tsc -b`、`eslint`、`mvn compile`、`check-docs.ps1` 全部通过。
- 真实会话验收：工具卡、HITL、子 Agent 预览、刷新恢复的视觉与当前一致。

## 4. 实施步骤

### Phase A：视觉交换类型（按族迁移，每批可回滚）

#### A1 消除重复构造

- `ConversationRowView` 先构造一次 `ToolCardModel`，再按需从同一行派生
  `ToolPreviewRef`；不再同时调用 `toConversationToolTask(row)` 和
  `toToolCardModel(row)`（后者内部会再构造一次任务）。
- 验收：工具行渲染次数不变，`toolCardModel.test.ts` 与
  `ConversationRowView.test.tsx` 通过。

#### A2 未迁移 renderer 收口

- `askuser`、`desktop`、`browser` 三个分支不再把 `legacyTask` 传给组件，
  改由 `toolCardModel` 的 `presentation` 携带强类型视图：
  - `askuser` → `AskUserHitlCardModel`
  - `desktop` → `DesktopHitlCardModel`
  - `browser` → 新增 `BrowserToolCardView`（步骤、streamUrl、状态）
- `GenericToolCall / EditToolCall / ReadToolCall` 的 `previewTask` 改为
  `ToolPreviewRef`。
- 验收：三族卡片视觉零变化，`toolRegistry` 不再需要 `legacyTask` 字段。

#### A3 预览身份收口

- 新增 `ui/src/conversation/render/toolPreviewRef.ts`：
  `ToolPreviewRef = { rowId, toolCallId, childSessionId?, childRequestId?,
  toolName, messageType, status, displayName? }`，只含身份与预览所需字段。
- `OpenToolPreviewHandler`、`changeActiveChat`、`onOpenAgent` 的入参改为
  `ToolPreviewRef`；`ChatView` 的 `AgentPreviewIdentity` 从 ref 构建，
  不再从 `CHAT.Task` 扫描。
- `AgentPreviewSource` 改为 `{ ref, chat }`；`fallbackTool` 改为 `fallbackRef`。
- 验收：主会话、左侧树、右侧面板、嵌套孙 Agent 四入口打开同一子会话，
  身份一致；不再出现“历史身份缺失”。

#### A4 非展示消费者

- `rowsToChatItems.ts` 改为输出强类型摘要（`SessionToolSummary` /
  `SessionFileSummary` / `SessionPlanSummary`），供名册、工作区文件、
  任务预览使用；不再产出 `CHAT.ChatItem`。
- `panelTaskModel.ts` 的输入从 `CHAT.Task` 改为 `ToolCardModel`；
  `ActionPanel` 只读模型字段。
- 验收：右侧预览、Agent 名册、工作区文件列表行为不变。

#### A5 命名清理

- 删除 `resolveTaskFields` 恒等函数，把剩余 `const resultMap = ...` 改为
  直接读任务字段或模型字段。
- 这一步只做命名与死代码清理，不改行为；必须在前四步跑稳后单独提交。

### Phase B：实时帧契约

#### B1 后端 sealed payload

- 新增 `ConversationFramePayload` sealed interface：
  - `HelloPayload(connectionId, heartbeatMillis)`
  - `SnapshotPayload(ConversationSnapshot)`
  - `DeltaPayload(ConversationDelta)`
  - `NoticePayload(Map<String, Object>)`
- `ConversationFrame.payload` 改为该类型；工厂方法（`heartbeat / notice /
  helloFrame / snapshotFrame / broadcast`）只接受对应 payload。
- 用 `@JsonValue` 保证序列化仍是“payload 直接是 snapshot/delta/notice 对象”，
  不出现 `{"snapshot": {...}}` 包一层。
- 验收：`ConversationFrameWireTest` 断言 JSON 形状与升级前逐字节一致。

#### B2 前端判别联合

- `ConversationFrame` 改为按 `frameType` 判别的联合：
  `snapshot → ConversationSnapshot`、`delta → ConversationDelta`、
  `notice → SessionNotice`、`hello → HelloPayload`、
  `heartbeat → null`、`error → { message? }`。
- `normalizeConversationFrame` 在边界完成 payload 解析，返回 typed frame；
  `sessionConnection.applyFrame` 不再二次 `normalizeConversationSnapshot /
  Delta / Notice`。
- 未知 `frameType`、缺关键字段的帧继续丢弃；未知附加字段忽略（向前兼容）。
- 验收：`delta.test.ts`、`conversationProjectionStore.test.ts`、
  `sessionConnection` 相关测试通过。

#### B3 黄金样例对拍

- 新增 `ui/src/conversation/protocol/__fixtures__/frames.json`：
  hello / snapshot / delta / notice / heartbeat / error 六种帧。
- Java 测试读取同一份 fixture，断言后端序列化结果与 fixture 的 `payload`
  形状一致；TS 测试断言 normalizer 能把 fixture 解析成对应联合分支。
- 文档同步：`timeline-render-contract.md` 补帧类型表；
  `frontend-architecture.md` 补“帧边界单次解析”；
  `test-suite-map.md` 登记新测试。

## 5. 验证方式

自动化：

```powershell
cd ui
pnpm exec vitest run
pnpm exec tsc -b
pnpm exec eslint <改动文件>
```

```powershell
mvn -q -DskipTests compile
mvn -pl Cute-agent-case -Dtest=ConversationFrameWireTest,SessionProjectionServiceTest test -DskipTests=false
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

真实会话（Ego）：

1. 新会话首条请求：工具卡首帧出现、参数流式增长、完成后不闪回运行中。
2. 刷新页面：终答、工具卡、文件卡、HITL 与刷新前一致。
3. 三层子 Agent：四个入口打开同一子会话，提示词/轨迹/终答一致。
4. 运行中刷新 + 后端重启：无协议不兼容、无重复行、无旧增量污染。

## 6. 风险与对策

| 风险 | 对策 |
|---|---|
| `@JsonValue` 改变序列化形状 | B1 先写 wire 测试，再改实现；失败即回滚 |
| 联合类型收紧导致大量编译错误 | 按 frameType 分支逐个修，用 `tsc` 暴露全部调用点 |
| 预览回调改签名影响 ChatView | A3 单独一批，先改类型再改实现，四入口回归 |
| 视觉回归 | 每批跑该族组件测试；A2 完成后用真实会话截图对比 |
| 迁移期两套类型并存 | 每 Phase 只允许一个族双轨，A5 前清零 |

## 7. 结论与遗留项

- 本轮先完成 Phase B（协议类型）与 A1；A2–A5 按族分批，不一次性推倒。
- `resultMap` 作为“嵌套信封”已经在协议 2.0 中退役；本计划退役的是它作为
  “视图交换字段袋”的最后用途。
- wire codec / 分片重组明确不做，等远程工作区或多实例需求出现再评估。

## 7.1 实施进度

### 2026-12-11 · Phase B 完成

- 后端 `ConversationFrame.payload` 从 `Object` 改为 sealed
  `ConversationFramePayload`（Hello / Snapshot / Delta / Notice / Error）；
  `@JsonValue` 保证 wire JSON 仍是“payload 直接是业务对象”。
- 前端 `ConversationFrame` 改为按 `frameType` 判别的联合；
  `normalizeConversationFrame` 在边界完成 payload 解析，
  `sessionConnection` 不再二次解析。
- 共享 fixture `ui/src/conversation/protocol/__fixtures__/frames.json`
  同时约束 `ConversationFrameWireTest` 与 `frameContract.test.ts`。

验证：

- `pnpm exec vitest run`：253 文件、2118 用例通过。
- `pnpm exec tsc -b`：通过。
- `eslint`（改动文件）：0 error，仅既有 fast-refresh warning。
- `mvn -q -DskipTests compile`：通过。
- `ConversationFrameWireTest`：4 用例通过（JUnit 手工执行；case 模块 test-compile
  仍被既有的 `WorkspaceFileApplicationServiceTest` 引用缺失 `WorkspaceStore` 挡住）。

真实浏览器（Ego，`localhost:3000` + 重启后的后端）：

- 打开既有会话：历史轮次、终答、文件预览正常，无协议不兼容提示。
- 发送“帧契约验收：只回复四个字：帧验收完成”：新一轮实时出现，
  收到终答“帧验收完成”，输入框回到空闲态，没有重复行。
- 刷新页面：同一会话的四轮内容、终答、文件标签全部恢复，顺序不变。
- Ego TaskSpace `14` 已 `finish({ keep: [] })`。

### 2026-12-11 · Phase A1 完成

- `ConversationRowView` 不再对同一条工具行构造两遍任务对象：
  先构造一次 `CHAT.Task`，再用 `toToolCardModelFromTask` 得到模型。

### 2026-12-11 · Phase A2 完成

- askuser / desktop / browser 三个专用卡不再通过 `legacyTask` 读字段袋：
  `ToolCardModel.presentation` 直接携带 `AskUserHitlCardModel` /
  `DesktopHitlCardModel` / `BrowserToolCardView`。
- 解析逻辑从组件内抽到 `conversation/render/askUserCardModel.ts`、
  `desktopCardModel.ts`、`browserCardModel.ts`，组件与模型共用同一份实现。
- `ConversationRowView` 的 browser 特判删除，浏览器卡与其它工具卡走同一个
  `ToolCallView` 分发。

验证：`vitest` 253 文件、2117 用例通过；`tsc -b`、eslint（改动文件）通过。

### 2026-12-11 · Phase A3 完成

- 新增 `ToolPreviewRef`（rowId / toolCallId / childSessionId /
  childRequestId / agent 元数据），作为所有 Agent 预览入口的唯一身份载体。
- `SubAgentToolCall`、`ToolCallView`、`ConversationRowView`、
  `ConversationTurnView`、`SessionPane`、`SubAgentsPanel` 的 Agent 回调
  全部改为 `(ref, chat, model)`，不再传 `CHAT.Task`。
- `WorkspaceAgentTab` 用 `previewRef + fallbackModel` 取代 `fallbackTool`；
  `AgentDetailPanel` 只吃 `AgentToolCardModel + ToolPreviewRef`，
  `rejectedDispatch / phase / nestedCount` 从模型元数据读取。
- `resolveAgentPreviewIdentity` 不再扫描父会话任务；候选只剩“实时 ref →
  tab ref → 打开快照”，从根上去掉“主会话找不到卡就报历史身份缺失”。

验证：`vitest` 253 文件、2117 用例通过；`tsc -b`、eslint（改动文件）通过。
真实浏览器四入口回归已通过：主会话卡、顶部智能体列表、三层嵌套孙 Agent、
左侧会话树，均未出现“历史身份缺失 / 正在建立子会话（异常）”。

### 2026-12-11 · Phase A4 第一半完成（非展示消费者类型收口）

- 新增 `CHAT.SessionTurnSummary`：只保留轮次身份（sessionId / requestId /
  query）、任务树、文件、加载态、运行指标和消费者实际读取的可选字段。
- `rowsToChatItems` 的 `conversationUnitsToTurnSummaries` 直接产出该摘要，
  `ConversationTurnView` / `ConversationRowView` / `ChatView` 删除
  `as unknown as CHAT.ChatItem`，不再伪造完整会话对象。
- 名册、工作区文件、任务预览、输入框任务条、HITL dock、Agent 预览回调和
  工具卡 `chat` 入参统一改为 `CHAT.SessionTurnSummary`；历史 `ChatItem`
  仍可直接传入（结构兼容），但主链路不再依赖它。
- 新增 `rowsToChatItems.test.ts` 保护“有终答 / 无终答”两条摘要路径。

验证：`vitest` 全量通过；`tsc -b` 通过。

当前边界：A4 第二半（`panelTaskModel` 输入改 `ToolCardModel`）与 A5 未开始。
面板除卡身份/状态外还要读正文、代码、搜索、深搜章节等内容事实，这些事实
不在 `ToolCardModel` 里；直接把输入换成卡模型会迫使卡模型再背一份内容袋，
所以这一步应与 A5 的字段清理一起做，而不是现在硬换类型。

## 8. 文档影响面

- `docs/architecture/timeline-render-contract.md`：帧类型表、视图交换类型。
- `docs/architecture/frontend-architecture.md`：预览身份与帧解析链路。
- `docs/reference/test-suite-map.md`：`ConversationFrameWireTest`、
  `toolPreviewRef` 契约测试。
- 本计划完成后改为 `status: done` 并归档。
