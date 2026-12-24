---
title: 会话刷新恢复、控制态单一事实源与子 Agent 入口收敛计划
type: plan
status: active
owner: wwz
created: 2026-12-10
last_reviewed: 2026-12-10
scope: ui + case + trigger + docs
supersedes:
superseded_by:
---

# 会话刷新恢复、控制态单一事实源与子 Agent 入口收敛计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-12-10  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：待实施  
关联文档：

- `docs/plans/active/2026-12-09-conversation-architecture-status.md`
- `docs/plans/active/2026-11-30-subagent-identity-preview-and-run-boundary-root-fix-plan.md`
- `docs/plans/active/2026-12-09-zcode-aligned-conversation-architecture-refactor-plan.md`

本计划只处理 2026-12-10 真实 E2E 发现的 5 个问题，不重写整个会话协议，
也不新建一套 UI 业务真相。它是对现有 canonical 行模型的增量收敛。

---

## 1. 背景与问题

### 1.1 用户可见现象

| 编号 | 现象 | 影响 |
|---|---|---|
| P1 | 已完成会话按 `F5` 刷新后回到“新建任务”空白页 | 用户丢失当前浏览位置，需要重新从侧栏找到会话 |
| P2 | HITL 等待中的会话刷新后，问题卡和选项消失；重新点进会话又出现 | 用户误以为待确认任务已结束 |
| P3 | 长任务中途已有助手正文时，停止按钮可能消失；继续发送后消息进入“待处理消息”队列 | 用户无法明确停止当前 run，控制语义混乱 |
| P4 | 多标签页没有自动跟随主标签页当前会话 | 验收口径不清，容易把“标签页独立”误判成同步失败 |
| P5 | 从右侧子 Agent 面板继续点孙 Agent 卡，历史上曾出现“历史身份缺失”；当前 E2E 又没有稳定点中该卡 | 真实功能与自动化验收都没有形成闭环 |

### 1.2 “已完成会话刷新后不回原会话”的准确含义

这里的“已完成会话”指没有活跃 run 的会话，例如：

- `SUCCESS`
- `FAILED`
- `STOPPED`

用户打开这类会话后按 `F5`，会话数据本身没有丢，左侧列表仍然存在；
丢的是“当前正在看这个会话”的前端选择状态。页面会重新进入欢迎页/新建任务态。

当前代码的恢复门禁是：

`ui/src/pages/Home/sessionBootstrap.ts:14`

```ts
function isRunningSession(session: ConversationSessionItem): boolean {
  return String(session.status).toUpperCase() === "RUNNING";
}
```

因此：

- `SUCCESS / FAILED / STOPPED` 不会恢复；
- `WAITING_INPUT` 也不会恢复，这是 HITL 刷新丢失的直接原因之一。

`ui/src/pages/Home/sessionBootstrap.test.ts:207` 甚至明确保护了
“已完成的本地会话不自动恢复”这条旧行为。本计划需要修改这条产品契约，
而不是绕过测试打补丁。

### 1.3 现有 canonical 行能力并没有缺失

这次修复不是从零开始。当前代码已经具备：

- `ConversationRowKind.SUBAGENT`
- 工具行/子 Agent 行上的 `childSessionId`
- 父工具关联字段 `parentToolCallId` / `parentToolUseId`
- `ConversationSessionState.control.canStop`
- `ConversationSessionState.pendingInteractions`
- `ConversationSessionState.queue`
- snapshot / delta / `logEpoch` / `seq` 的收敛骨架

真正的问题是：这些事实已经存在，但**入口层仍在用旧状态猜**。

---

## 2. 根因模型：三本账没有分开

### 2.1 第一本账：用户正在看哪个会话

当前由 `sessionStorage` 的 `cute.sessionId` 承担，但它同时被当成：

- “用户当前查看的会话”
- “哪个 run 需要断线续跑”

因为一个键承担两个语义，只能用 `RUNNING` 过滤，否则冷启动会跳进旧会话。
这就是“已完成会话刷新不回原会话”的结构性原因。

### 2.2 第二本账：这个 run 现在是什么状态

当前前端至少同时存在这些判断：

- `loading`
- `chat.loading`
- `chat.metrics.status`
- `isParentLoopLive(activeChat)`
- `mainProjection.sessionState.control.canStop`

其中 `index.tsx:653` 的收口逻辑已经使用 `canStop`，但
`index.tsx:1578` 的输入框 busy 仍然是：

```ts
const sessionBusy = loading || isParentLoopLive(activeChat);
```

同一套 UI 里，收口信 `canStop`，停止按钮却信行内容，必然出现
“正文先出现，停止按钮先消失”的竞态。

### 2.3 第三本账：子 Agent 的身份从哪里来

当前 canonical 行已经能带 `childSessionId`，但右侧 Agent tab 入口仍保留了
“扫当前宿主会话 chatList + 打开快照兜底”的历史逻辑。

当从子会话面板继续点孙 Agent 时：

1. 孙 Agent 的派发卡在子会话行里；
2. 主会话 `chatList` 里没有这张卡；
3. 入口先去主会话扫，扫不到；
4. 如果打开快照也没带 `childSessionId`，就落到“身份缺失”空态。

这不是渲染器分叉，而是**身份解析的作用域仍然按宿主入口各算各的**。

### 2.4 为什么修一个地方，另一个地方又坏

因为同一个概念被多个消费者各自推导：

- 会话恢复：`cute.sessionId` + `RUNNING` + `recentSessions`
- 运行态：`loading` + `metrics.status` + `isParentLoopLive` + `control.canStop`
- 子 Agent：canonical 行 + 宿主 chatList 扫描 + 打开快照

只要入口换一个，推导顺序就换一套。根治方向不是继续加 if，而是
**每个概念只保留一个权威源，其他层只读。**

---

## 3. ZCode 的可借鉴设计

本节只列与本计划直接相关的设计，不照搬 ZCode 的全部协议和窗口体系。

### 3.1 刷新恢复：区分 renderer reload 与 app 冷启动

ZCode 的实现：

- `D:\zcode\zcode\ZCode-main\packages\ui\src\lib\rendererNavigation.ts:20`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\usePaneSessionPersistence.ts:48`

核心规则：

```ts
export function isRendererReloadNavigation(...) {
  return entries[0]?.type === "reload";
}
```

只有当：

- 当前是 renderer reload；
- 当前 pane 还没有 active session；
- 用户没有显式新建草稿；

才恢复上次绑定的 session。

恢复条件**不看 run 是否还在跑**。已完成的会话只要用户刷新前正在看，就恢复；
app 冷启动和 workspace-only 入口仍进入草稿。

### 3.2 HITL 是快照的一部分

ZCode 的 `ConversationSnapshot` 直接包含：

- `control`
- `inputRouting`
- `pendingInteractions`
- `queue`
- `rows`
- `subagents`
- `plan`

见：

- `D:\zcode\zcode\ZCode-main\packages\shared\src\zcode-protocol-v4\snapshot.ts:477`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\V4InteractionDialogs.tsx:78`

HITL 不需要“bootstrap 成功后再补一次”的第二条路径。刷新后重新订阅到快照，
`pendingInteractions` 自然就在。

### 3.3 停止和输入路由只读 control / inputRouting

ZCode 的 composer：

- `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\ConversationComposer.tsx:1094`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\ConversationComposer.tsx:1098`
- `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\ConversationComposer.tsx:1136`

```ts
const mode = snapshot?.inputRouting.mode ?? "startNow";
const canStop = Boolean(snapshot?.control.canStop);
const showStopControl = canStop && !hasDraftToSubmit;
```

停止命令执行前还会再校验一次：

- `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\SessionPane.tsx:3552`

```ts
if (!sessionId || !current?.control.canStop) {
  return;
}
```

停止按钮也有稳定测试标识：

- `ConversationComposer.tsx:2071` 的 `data-testid={TID_V4_STOP}`

### 3.4 子 Agent 身份是行字段，子会话用同一个 SessionPane

ZCode 的 subagent row：

- `D:\zcode\zcode\ZCode-main\packages\shared\src\zcode-protocol-v4\rows.ts:249`

```ts
export const subagentRowSchema = z.object({
  kind: z.literal("subagent"),
  parentToolCallId: z.string().optional(),
  subagentType: z.string(),
  status: z.enum(["running", "success", "failed", "cancelled"]),
  summaryText: z.string(),
  childSessionId: z.string().optional(),
  ...
});
```

父会话只渲染摘要卡；点击后：

- `ConversationAgentToolCallRow.tsx:47` 直接读 `item.subagentRow.childSessionId`
- `SubagentSessionSidePane.tsx:41` 用同一个 `SessionPane`，只是
  `sessionId={tab.childSessionId}`

没有“去主会话里找卡”这一步，也不存在嵌套层级导致的身份丢失。

### 3.5 多标签页：ZCode 默认不自动跟随

ZCode 每个窗口有自己的 `activeTaskId`；它只把当前 task 同步给主进程，
用于 CUA PIP 之类的宿主能力，不做跨标签页 UI 选择广播。

因此本计划建议：

- 默认把标签页视为独立工作台；
- 只有产品明确要求“跟随”时，才新增独立的 session-selection 通道；
- 不复用 `conversationProjectionSync` 的 `(logEpoch, seq)` 水位广播冒充选择同步。

---

## 4. 目标与非目标

### 4.1 目标

1. 刷新时恢复“用户正在看的会话”，包括已结束会话和 `WAITING_INPUT` 会话。
2. 冷启动仍进入新建任务，不跳回上次旧会话。
3. HITL pending 从同一份会话快照恢复，不再依赖某一次 bootstrap 是否执行。
4. 停止按钮、busy 态、注入判断统一读 `control.canStop`。
5. 子 Agent 入口不再按宿主 chatList 猜身份，嵌套下钻只用行上的结构化身份。
6. 为 E2E 提供稳定的停止按钮和子 Agent 卡选择器。
7. 明确多标签页语义，不把“未实现自动跟随”当成 bug。

### 4.2 非目标

- 不新建 `ai_agent_conversation_row` 表。
- 不重写 Execution Ledger。
- 不一次性删除全部旧派生层。
- 不实现跨标签页自动切换会话，除非单独立项。
- 不改变现有视觉语言和工具卡样式。
- 不实现外部编辑器 watcher、文件 generation 等 US4 扩展。

---

## 5. 成功标准

### 5.1 会话恢复

- 打开 `SUCCESS` 会话后刷新，仍回到该会话，标题、用户输入、执行轨迹、终答一致。
- 打开 `WAITING_INPUT` 会话后刷新，仍回到该会话，HITL 卡片和选项仍在。
- 新建任务但未发送消息时刷新，不跳到旧会话；最多恢复同一份本地草稿。
- app 冷启动/从项目入口进入时，进入新建任务，不恢复上次旧会话。

### 5.2 控制态

- run 仍在 `canStop=true` 时，即使已经出现中间助手正文，停止按钮仍存在。
- `canStop=false` 时，停止按钮消失，输入框回到可发送态。
- 发送后消息进入队列只在服务端/状态明确为排队时出现，不由前端行内容猜。
- `data-testid="composer-stop"` 在运行中稳定可定位。

### 5.3 子 Agent

- 三层 Agent：主会话 → 子会话 → 孙会话，三条入口都能打开完整提示词、轨迹、终答。
- 从右侧子面板继续点孙 Agent，不再出现“历史身份缺失”。
- 运行中未建立子会话时显示“正在建立子会话…”，终态无身份时显示不可用而不是伪装成 bug。
- 派发卡有稳定 `data-testid` 和身份属性，E2E 不再靠可见文字猜 DOM。

### 5.4 多标签页

- 两个标签页独立打开同一会话时，投影水位能收敛，不出现重复行。
- 不要求第二个标签页自动切到主标签页会话；如果产品后续要求，另立计划。

---

## 6. 实施步骤

### Phase 0：基线与测试保护

1. 在 `ui/src/pages/Home/sessionBootstrap.test.ts` 增加失败用例：
   - `SUCCESS` + reload → 恢复；
   - `WAITING_INPUT` + reload → 恢复；
   - `SUCCESS` + cold start → 不恢复；
   - 已删除会话 → 清理指针并回新建任务。
2. 在 `ui/src/components/ChatView` 增加失败用例：
   - 中间助手正文存在但 `control.canStop=true` → 停止按钮仍渲染；
   - `control.canStop=false` → 停止按钮消失。
3. 在子 Agent 测试中固定：
   - 主会话无父卡、子会话有 `childSessionId` 时，右侧 tab 仍能打开子会话；
   - 无 `childSessionId` 的运行中/终态/被拒绝派发分别渲染正确空态。

### Phase 1：刷新恢复语义

#### 6.1 新增 renderer reload 判定

新增 `ui/src/utils/rendererNavigation.ts`：

```ts
type NavigationEntry = { type?: string };

export function isRendererReloadNavigation(
  entries: readonly NavigationEntry[] = performance.getEntriesByType("navigation")
): boolean {
  return entries[0]?.type === "reload";
}
```

要求：

- 只在浏览器有 `performance.getEntriesByType` 时调用；
- 测试环境允许注入 entries，避免依赖真实导航。

#### 6.2 新增“当前查看会话”持久化

新增 `ui/src/pages/Home/viewedSessionStorage.ts`：

- key 前缀：`cute.viewedSession.v1:`
- 维度：当前应用/产品 key；若当前没有 workspace 概念，用 `default`
- 写入时机：
  - 用户从侧栏选中已有会话；
  - 用户发送首条消息并拿到稳定 sessionId；
  - 会话切换完成；
- 清除时机：
  - 用户点击“新建任务”；
  - 会话被删除；
  - 服务端返回会话不存在。

禁止：

- 不要为“尚未发送消息的空草稿”写入可恢复指针；
- 不要把 `RUNNING` 写进这个 key，它只回答“用户在看哪个会话”。

#### 6.3 改造 `resolveInitialSession`

`ui/src/pages/Home/sessionBootstrap.ts` 增加明确的恢复原因：

```ts
type RestoreReason = "reload" | "cold_start";
```

规则：

- `reload`：读取 viewedSessionId，只要会话仍存在就恢复；
- `cold_start`：没有显式 initialSessionId 时返回 `null`；
- `WAITING_INPUT`、`SUCCESS`、`FAILED`、`STOPPED` 都允许恢复；
- 已删除/无权限会话返回 `null`，并清理本地指针；
- 不在首屏 `recentSessions` 的会话，允许通过详情接口远程补查一次。

删除 `isRunningSession` 作为恢复门禁；它最多只能用于“是否需要续流”的另一个判断，
不能决定“是否恢复 UI 选择”。

#### 6.4 改造 Home bootstrap

`ui/src/pages/Home/index.tsx`：

1. 启动时只计算一次 `restoreReason`。
2. 读取 `viewedSessionId`，传给 `resolveInitialSession`。
3. 恢复成功后写入 `viewedSessionId`。
4. 新建任务时清空 `viewedSessionId`。
5. 恢复失败时清理指针并回新建任务。

#### 6.5 HITL 恢复

分两步：

**P0 立即修复**

- 只要会话被恢复，就必须执行 `getSessionBootstrap`；
- `applySessionHitlPending` 继续作为当前 HITL 适配层；
- 增加测试：`WAITING_INPUT` 刷新后 pending 仍在。

**P1 根治**

- HITL dock 改为优先读 `mainProjection.sessionState.pendingInteractions`；
- bootstrap 里的 `askUser/desktopControl/planApproval` 只作为旧数据兼容；
- 新链路不再依赖“bootstrap 成功后才补 HITL”这一条隐式路径。

### Phase 2：控制态单一事实源

#### 6.6 统一 busy/stop

`ui/src/components/ChatView/index.tsx`：

```ts
const control = mainProjection.sessionState?.control;
const authoritativeCanStop = control?.canStop === true;
const sessionBusy = control ? authoritativeCanStop : loading;
```

要求：

- 停止按钮只在 `authoritativeCanStop` 时渲染；
- `onStop` 只在 `authoritativeCanStop` 时传入；
- `stopActiveRun` 入口再次校验 `canStop`，避免旧闭包误停；
- `isParentLoopLive` 不再参与控制路径，最多保留给展示态。

#### 6.7 发送/排队/指导

如果本轮只修 5 个问题，P0 可以继续使用现有发送接口；但必须保证：

- `canStop=true` 时，输入框不会因为“有结论正文”而退回初始态；
- 消息进入队列时，队列条目的出现由服务端 `state.queue` 驱动；
- 不允许前端用 `isParentLoopLive` 先决定“这是注入还是新 run”。

**P1 可选增强**：按 ZCode 增加 `inputRouting`：

```ts
type InputRouting = {
  mode: "startNow" | "enqueue" | "guide" | "reject";
  reasonCode?: string;
};
```

消费者只读 `state.inputRouting.mode`，不再各自猜。

#### 6.8 E2E 稳定选择器

- Stop 按钮增加 `data-testid="composer-stop"`；
- 保留 `aria-label="停止"`，但 E2E 不依赖文本；
- 停止成功/失败分别用状态属性或 toast 断言。

### Phase 3：子 Agent 入口收敛

#### 6.9 身份只读行字段

当前应沿用已有事实：

- `child_session_id` / `child_request_id`
- `parentToolCallId`
- `ConversationRowKind.SUBAGENT`

不新增数据库迁移，除非真实 E2E 证明某条链路仍没有身份。

#### 6.10 移除入口层的宿主扫描

`ui/src/components/ChatView/index.tsx` 的 `AgentPreviewTab` / `renderAgentTab`：

- 身份优先从 `tab.previewIdentity` 和当前行派生；
- 有 `sourceSessionId` 时订阅对应会话投影；
- 不再把“主会话 chatList 扫不到”解释成“历史身份缺失”；
- 找不到身份时只分三种状态：
  - 运行中：`正在建立子会话…`
  - 终态且确认没有子会话：`本次派发未创建子会话`
  - 终态且旧数据没有身份：`历史轨迹不可用`

#### 6.11 子会话继续使用同一个 SessionPane

`AgentDetailPanel` 打开子会话时，统一走现有会话渲染组件：

- `sessionId = childSessionId`
- 只读/可追问按现有产品规则
- 子会话里再派发孙 Agent，仍走同一条递归路径

禁止：

- 在父对话里内嵌整棵子工具树；
- 从主会话 chatList 反向补子会话身份；
- 用“打开瞬间快照”作为长期身份来源。

#### 6.12 稳定测试标识

`SubAgentToolCall` / 派发卡增加：

- `data-testid="agent-dispatch-card"`
- `data-agent-tool-call-id="..."`
- `data-agent-child-session-id="..."`（有身份时）

E2E 按 `data-agent-tool-call-id` 或 `data-agent-child-session-id` 定位，
不再依赖“Agent”“子智能体”等可见文字。

### Phase 4：多标签页语义

本计划推荐方案 A：

- 每个标签页独立；
- 同一会话手动打开后，投影水位收敛；
- 不自动切换当前会话。

需要补充的测试：

1. 两个标签页都打开同一会话；
2. 标签 A 产生新行；
3. 标签 B 收到水位后重取完整快照；
4. 两边行集合一致、无重复、无旧状态覆盖新状态。

如果产品要求方案 B：

- 新增独立 `cute-session-selection.v1` 广播；
- 只广播 `sessionId`，不广播行内容；
- 接收方只切换视图，仍从服务端重取快照；
- 不复用 `conversationProjectionSync` 的水位协议。

### Phase 5：真实 E2E 验收

至少跑以下矩阵：

| 场景 | 断言 |
|---|---|
| app 冷启动 | 进入新建任务，不恢复上次旧会话 |
| 已完成会话刷新 | 回到原会话，标题/用户输入/轨迹/终答一致 |
| HITL 会话刷新 | 回到原会话，pending 卡片仍在，回答后正常续跑 |
| 运行中会话刷新 | 恢复当前会话，继续接收实时行，无重复/丢失 |
| 长任务中途出现正文 | 停止按钮仍存在，`canStop=false` 后才消失 |
| 消息排队 | 队列条目出现/消失由服务端 state 驱动 |
| 三层 Agent | 主会话、左侧树、右侧面板三条入口都能看到完整轨迹 |
| 右侧面板点孙 Agent | 无“历史身份缺失”，可看到孙 Agent 提示词/轨迹/终答 |
| 多标签页同会话 | 水位收敛，无重复行；不要求自动跟随 |
| 后端重启后打开会话 | 冷回放与实时投影一致，无重复行 |

---

## 7. 文件级改动地图

| 文件 | 动作 | 说明 |
|---|---|---|
| `ui/src/utils/rendererNavigation.ts` | 新增 | 判定 renderer reload |
| `ui/src/pages/Home/viewedSessionStorage.ts` | 新增 | 持久化“当前查看会话” |
| `ui/src/pages/Home/sessionBootstrap.ts` | 修改 | 恢复原因、去掉 RUNNING 门禁 |
| `ui/src/pages/Home/sessionBootstrap.test.ts` | 修改 | 新增 reload/cold start/HITL 用例 |
| `ui/src/pages/Home/index.tsx` | 修改 | 读写 viewedSessionId，接恢复原因 |
| `ui/src/utils/hitlRestore.ts` | 修改/收敛 | HITL pending 与快照恢复对齐 |
| `ui/src/components/ChatView/index.tsx` | 修改 | `sessionBusy` 改读 `control.canStop`；Agent tab 身份收敛 |
| `ui/src/components/ChatView/streamState.ts` | 修改 | `isParentLoopLive` 退出控制路径 |
| `ui/src/components/GeneralInput/ComposerFooter.tsx` | 修改 | 增加 `data-testid="composer-stop"` |
| `ui/src/components/Dialogue/AgentDetailPanel.tsx` | 修改 | 三态空态；子会话统一 SessionPane |
| `ui/src/components/Dialogue/tools/SubAgentToolCall.tsx` | 修改 | 增加稳定测试标识与身份属性 |
| `ui/src/conversation/protocol/rows.ts` | 可选修改 | 若 P1 做 `inputRouting`，补 additive 字段 |
| `Cute-agent-case/.../ConversationSessionState.java` | 可选修改 | 若 P1 做 `inputRouting`，补 mode/reasonCode |
| `ui/src/conversation/data/conversationProjectionSync.ts` | 不改/仅测试 | 多标签页仍只做水位收敛 |
| `docs/architecture/session-bootstrap-recovery-contract.md` | 修改 | 更新恢复语义 |
| `docs/architecture/session-follow-and-live-projection-contract.md` | 修改 | 更新控制态与多标签页口径 |
| `docs/architecture/timeline-render-contract.md` | 修改 | 更新子 Agent 身份与空态 |
| `docs/reference/agent-preview-identity-snapshot-contract.md` | 修改 | 行身份优先，快照仅兜底 |
| `docs/reference/test-suite-map.md` | 修改 | 补新增回归测试 |
| `docs/plans/active/2026-12-09-conversation-architecture-status.md` | 修改 | 修正“刷新恢复已完成”的过宽结论 |

---

## 8. 协议与数据变化

### 8.1 不做的事

- 不新建 `ai_agent_conversation_row` 表。
- 不新增 `child_session_id` 列；该事实已存在。
- 不把前端派生结果写回数据库。

### 8.2 允许的 additive 变化

只有 P1 可选增强才需要：

```json
{
  "inputRouting": {
    "mode": "startNow",
    "reasonCode": null
  }
}
```

要求：

- 旧快照没有该字段时，前端回退到当前发送行为；
- 不改变已有 `control`、`queue`、`pendingInteractions` 的语义；
- 不因缺字段拒绝整帧。

### 8.3 本地存储

- `cute.sessionId`：可继续作为旧的 run 续跑指针，逐步退役；
- `cute.viewedSession.v1:<key>`：新的“当前查看会话”；
- `cute.activeRun`：继续只负责断线续跑；
- 三者语义不得再混用。

---

## 9. 验证方式

### 9.1 前端

```powershell
cd ui
pnpm test
pnpm build
pnpm lint
```

重点测试文件：

- `ui/src/pages/Home/sessionBootstrap.test.ts`
- `ui/src/components/ChatView/layout.test.tsx`
- `ui/src/components/ChatView/SubAgentsPanel.test.tsx`
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
- `ui/src/conversation/data/conversationProjectionStore.test.ts`
- `ui/src/conversation/data/sessionConnection.test.ts`

### 9.2 后端

如果 P1 增加 `inputRouting`，再跑：

```powershell
mvn test -pl Cute-agent-case -am -DskipTests=false
mvn test -pl Cute-agent-app -DskipTests=false
```

如果只做前端 P0，则不需要新增后端迁移。

### 9.3 文档

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：

- `failures: 0`
- `broken links: 0`
- `broken code anchors: 0`

### 9.4 真实 E2E

使用现有 Orca 启动脚本和 Ego 浏览器流程，至少覆盖 Phase 5 的 E2E 矩阵。
每个断言都必须落到可见 UI 或服务端快照字段，不能只看 toast。

---

## 10. 风险与规避

| 风险 | 规避 |
|---|---|
| reload 判定失效，冷启动误恢复旧会话 | 单测覆盖 `navigation.type`；冷启动显式传 `cold_start`；恢复失败清理指针 |
| 本地指针指向已删除会话 | bootstrap 404/空详情时清理指针并回新建任务 |
| HITL 在恢复期间短暂空白 | 先用已有会话壳渲染 loading，不提前显示“无 pending” |
| 停止按钮仍因 state 未到而闪没 | `control` 未就绪时才回退 `loading`；state 到达后只认 `canStop` |
| 子 Agent 旧数据没有 identity | 终态显示“历史轨迹不可用”，不伪装成“身份缺失”；不阻塞其他 Agent |
| 多标签页自动跟随需求被误加进本计划 | 明确方案 A；方案 B 单独立项 |
| 一次改动过大 | 按 Phase 1 → 2 → 3 分批，每批独立测试；P4/P5 不阻塞 P0 |
| 性能回退 | 刷新恢复仍只取摘要壳，不逐 run 拉全量 replay；沿用现有分页/快照策略 |

---

## 11. 验收清单

### P0

- [ ] `SUCCESS` 会话刷新恢复
- [ ] `FAILED` / `STOPPED` 会话刷新恢复
- [ ] `WAITING_INPUT` 会话刷新恢复，HITL pending 仍在
- [ ] 冷启动不恢复旧会话
- [ ] 停止按钮在 `canStop=true` 时稳定存在
- [ ] 停止按钮有 `data-testid="composer-stop"`
- [ ] 队列展示由 `state.queue` 驱动

### P1

- [ ] 三层子 Agent 三条入口均可打开完整轨迹
- [ ] 右侧子面板点孙 Agent 不再出现“历史身份缺失”
- [ ] 派发卡有稳定 `data-testid` / 身份属性
- [ ] HITL dock 优先读 `state.pendingInteractions`

### P2

- [ ] 多标签页同会话水位收敛
- [ ] 明确不自动跟随，或另立计划实现
- [ ] 文档同步完成，状态文档不再过宽声明“已完成”

---

## 12. 文档影响面

代码落地后必须同步：

1. `docs/architecture/session-bootstrap-recovery-contract.md`
   - 增加 renderer reload / cold start 的恢复语义；
   - 删除“只恢复 RUNNING”的旧表述。
2. `docs/architecture/session-follow-and-live-projection-contract.md`
   - 明确 `control.canStop` 是控制态唯一权威；
   - 明确 `cute.viewedSession` 与 `cute.activeRun` 的职责边界。
3. `docs/architecture/timeline-render-contract.md`
   - 子 Agent 行身份优先；
   - 三态空态：建立中 / 未创建 / 历史不可用。
4. `docs/reference/agent-preview-identity-snapshot-contract.md`
   - 快照只做打开兜底，不再作为长期身份来源。
5. `docs/reference/test-suite-map.md`
   - 补刷新恢复、控制态、三层 Agent、E2E 用例。
6. `docs/plans/active/2026-12-09-conversation-architecture-status.md`
   - 修正“刷新恢复已完成”的过宽结论；
   - 增加本次计划链接。
7. `docs/architecture/known-drift.md`
   - 如果状态文档与代码仍冲突，登记为已知漂移。
8. `docs/README.md`
   - 增加本计划索引。

---

## 13. 实施顺序与回退

建议顺序：

1. Phase 1：恢复语义（先写失败测试）
2. Phase 2：控制态单一事实源
3. Phase 3：子 Agent 入口收敛
4. Phase 4：多标签页验收口径
5. Phase 5：完整 E2E 矩阵

回退策略：

- Phase 1/2/3 各自独立提交，任一阶段失败可单独回退；
- 不把文档、测试、行为修改混成一个不可拆的大提交；
- 回退后保留新增测试作为回归保护，除非测试本身依赖被回退的契约。

---

## 14. 证据基线

- 核对日期：2026-12-10
- 当前关键代码入口：
  - `ui/src/pages/Home/sessionBootstrap.ts`
  - `ui/src/pages/Home/index.tsx`
  - `ui/src/utils/hitlRestore.ts`
  - `ui/src/components/ChatView/index.tsx`
  - `ui/src/components/GeneralInput/ComposerFooter.tsx`
  - `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - `ui/src/components/Dialogue/tools/SubAgentToolCall.tsx`
  - `ui/src/conversation/protocol/rows.ts`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationSessionState.java`
- 现有保护测试：
  - `ui/src/pages/Home/sessionBootstrap.test.ts`
  - `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/data/sessionConnection.test.ts`
- 当前结论：
  - canonical 行和结构化子 Agent 身份已经存在；
  - 缺口在“刷新恢复语义”“控制态消费者分散”“入口层身份扫描”三处；
  - 本计划不新建业务表，只收敛事实来源和验收口径。

---

## 15. 结论与遗留项

这次不是“再修一个前端 bug”，而是收口三个边界：

1. 刷新恢复看“用户在看的会话”，不看 run 是否还在跑；
2. 控制态看 `control.canStop`，不看助手正文是否出现；
3. 子 Agent 身份看行字段，不去宿主 chatList 扫卡。

完成 P0/P1 后，旧入口的派生逻辑才可以逐步删除。本计划不承诺一次性删除
所有历史兼容层；先把 5 个真实问题闭环，再用新的 E2E 结果决定下一批退役范围。

---

## 16. 实施记录（2026-12-10）

本轮已完成 Phase 1–3 的代码与自动化验证：

- 刷新恢复：
  - 新增 `ui/src/utils/rendererNavigation.ts`；
  - 新增 `ui/src/pages/Home/viewedSessionStorage.ts`；
  - `resolveInitialSession` 增加 `restoreReason`，删除 `RUNNING` 门禁；
  - `Home/index.tsx` 在 renderer reload 时恢复 viewed session，冷启动清指针进新建任务；
  - `WAITING_INPUT` 刷新后继续走 `getSessionBootstrap` + `applySessionHitlPending`。
- 控制态：
  - `ChatView` 的 `sessionBusy`、`onStop`、`onInject` 统一读
    `mainProjection.sessionState.control.canStop`；
  - `control` 未到达时才回退 `streamLoading`；
  - `ComposerFooter` 停止按钮增加 `data-testid="composer-stop"`。
- 子 Agent 入口：
  - 现有 `AgentPreviewTab` / `AgentDetailPanel` 已经按 `sourceSessionId` 和
    `childSessionId` 递归，不再把“主会话扫不到卡”判成身份缺失；
  - `SubAgentToolCall` / `ToolRow` 增加稳定 DOM 身份属性：
    `data-testid="agent-dispatch-card"`、`data-agent-tool-call-id`、
    `data-agent-child-session-id`。

验证结果：

- `pnpm test`：240 个测试文件、2044 个测试全部通过；
- `pnpm exec tsc -b`：通过；
- 改动文件 ESLint：通过；
- `pnpm build`：通过（仅有既有的大 chunk 警告）；
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、
  `broken code anchors: 0`。

仍未完成：

- 未再做后端重启组合矩阵；本批次真实浏览器验收已覆盖其余核心场景。

真实浏览器验收（Ego + 本机服务，TaskSpace 3）：

- 冷启动：`navigation.type=navigate` 时进入 `Let's build` 新建任务，
  没有误恢复旧会话。
- 已完成会话刷新：打开「E2E 基础轮次测试」后 F5，会话标题、轨迹和
  `基础轮次通过。` 终答都保留，停止按钮不出现。
- 运行中停止按钮：新任务提交后立即出现 `data-testid="composer-stop"`，
  输入框提示为「任务进行中，可发送指导…」；点击停止后按钮消失。
- 运行中刷新：刷新前 `canStop=true` 且停止按钮存在，刷新后恢复同一会话，
  停止按钮仍存在，点击后正常消失。
- HITL 刷新：新建 HITL 会话后底部出现 `hitl-dock-ask`；刷新后标题仍为
  「需要你的帮助」，问题、两个选项和「其他」输入都在。
- 三层 Agent：主会话派发卡有 2 张，属性为
  `data-agent-tool-call-id` / `data-agent-child-session-id`；从子会话面板
  继续点击孙 Agent 卡后打开「返回层级名称」面板，显示孙 Agent 的提示词和
  `孙 Agent 1` 终答，没有「历史身份缺失」。
- 多标签页：两个标签页手动打开同一会话，标题和轮数一致；标签页二切到新建任务
  后，标签页一仍保持原会话，未发生自动跟随或串页。

验收中发现的边界：

- 主会话里的 Agent 派发卡默认在折叠过程内，需要先展开过程再点击；
  E2E 应按 `data-agent-child-session-id` 或可见按钮定位，不能把“折叠态下
  找不到卡”误判成身份链路失败。
- 子会话面板里的孙 Agent 卡同样可能需要展开；点击的是
  `.kimi-tool-row-head-main`，稳定身份属性挂在外层 `.kimi-tool-row` 上。
- 运行中刷新时，标题可能从「正在推进任务…」变成带「复盘」的标题壳，
  但 sessionId 与停止按钮保持，不属于会话恢复失败。

