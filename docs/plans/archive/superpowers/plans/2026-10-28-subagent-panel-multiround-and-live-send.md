# 子 Agent 预览面板：多轮历史 + 发送即时反馈

> 状态：**已实施**（2026-10-28）
> 关联：`2026-10-26-subagent-first-class-session-plan.md`（已实施，本计划建立在它之上）
> 涉及范围：仅前端 `ui/`。**后端不改。**

---

## 0. 问题

用户在子 Agent 预览面板里遇到两件事：

### P1 — 通过面板底部输入框发消息，界面完全没有反应

- 看不到自己刚发的那条文本
- 看不到 Agent 的回复
- 看不到任何执行过程
- 也没有 loading / 报错提示

### P2 — 面板只能看到最后一轮对话

- 派发那一轮的提问与结论摘要还在
- 之后通过输入框续聊的轮次，只能看到最新一轮
- 之前的轮次即使账本里有，界面也从不展示

---

## 1. 根因

### 1.1 P1：提交后没人订阅，也没人刷新

后端 `GptQueryApplicationService.submitSessionQuery()` 的真实语义是**只登记、不启动**：

```java
activeAgentRunRegistry.begin(requestId, sessionId, userId);
scheduleDispatch(agentRequest, userId);   // → agentRunLaunchGate.defer(...)
```

`AgentRunLaunchGate.defer()` 把启动挂起，等两件事之一：

1. 有观察者连接会话流 → `AgentRunFollowApplicationService.attachSession()` 里
   `agentRunLaunchGate.launchBySession(sessionId)` 立即放行
2. 兜底超时 `AUTO_LAUNCH_MS = 2000L` 后自动放行

而前端提交后只做了两件事：

```ts
// SubAgentSessionComposer.tsx:76-83
.then(() => {
  setQuery("");        // 清空输入框
  onSubmitted?.();     // 通知外部
})
```

但 `AgentDetailPanel` 渲染 composer 时**没有传 `onSubmitted`**：

```tsx
<SubAgentSessionComposer
  sessionId={childSessionId}
  sessionModel={childSession.history?.model ?? null}
/>
```

于是：

| 环节 | 实际发生 |
|---|---|
| 观察流 | 不重开 → 只能等 2 秒兜底 |
| 历史 | 不重拉 → `history` 仍是旧数据 |
| 实时帧 | 无人接收 → 新 run 的帧全部丢失 |

**结果：run 在后台确实跑了，但界面从头到尾不知道它的存在。**

### 1.2 P2：投影层只取最新一轮

```ts
// subAgentChildSession.ts:399
const run = replay || pickChildSessionRun(history);
```

`pickChildSessionRun()`（同文件 108 行）返回 `latestRequestId` 对应的那一条 run，其余 run
虽然完整躺在 `history.runs` 里，但**从未进入渲染**。

不能简单改成「全部 autoload」——后端已明确记录过代价
（`ConversationSessionBootstrapApplicationService#loadTailTurnReplays` 注释）：

> 实测 20 个 run 全内联平均 117MB，而末尾 turn 平均只有 97KB。

---

## 2. 核心设计判断

**主会话已经实现了「多轮 + 折叠 + 点开补回放」的完整链路。子 Agent 面板不另写一套，
只把数据形状对齐成 `CHAT.ChatItem[]`，渲染层直接复用。**

### 2.1 复用清单（一行不改）

| 现成件 | 位置 | 作用 |
|---|---|---|
| `groupChatsIntoTurns` | `ui/src/lib/turnGroups.ts:43` | 把 run 列表切成 turn |
| `mergeTurnChats` | `ui/src/lib/turnGroups.ts:93` | 同 turn 多 run 合并成一条 |
| `collectPendingReplayIds` | `ui/src/lib/turnGroups.ts:68` | 找出还没补回放的 run |
| `ReplayDisclosure` | `ui/src/components/Dialogue/ReplayDisclosure.tsx` | 「已工作 X 秒」折叠条、点开补拉、同轮只补一次 |
| `Dialogue.onRequestReplay` / `replayLoading` | `ui/src/components/Dialogue/index.tsx:262` | 懒加载回放的现成接口 |
| `buildChildSessionChat` 的「replay 打底 + 实时补差」 | `ui/src/utils/chat/subAgentChildSession.ts:409-438` | 合并逻辑 |

**不新建组件、不新建渲染链路。**

### 2.2 渲染结构（改造后）

```
AgentDetailPanel
├── kimi-detail-panel-head
├── kimi-detail-panel-body            ← 滚动区
│   ├── <Dialogue chat={turn[0]} />   ← 折叠态：提问 + 结论摘要
│   ├── <Dialogue chat={turn[1]} />
│   └── <Dialogue chat={turn[2]} />   ← 最新轮：loading / 实时帧 / 折叠条
└── kimi-detail-panel-composer        ← 固定底部（上一轮已修）
```

### 2.3 加载策略

| 数据 | 来源 | 时机 | 体积 |
|---|---|---|---|
| 各轮提问 + 结论摘要 + 状态 | `history.runs[]` | 面板打开即得 | 轻 |
| 最新一轮完整过程 | `getRunReplay(latestRequestId)` | 面板打开即拉 | 中 |
| 历史轮完整过程 | `getRunReplay(requestId)` | 用户点开折叠条时 | 按需 |
| 最新一轮实时增量 | SSE `/api/agent/session/{id}/stream` | 运行中订阅 | 增量 |

---

## 3. 改造设计

### 3.1 数据层：`buildChildSessionRounds`

`ui/src/utils/chat/subAgentChildSession.ts`

新增：

```ts
export type BuildChildSessionRoundsInput = {
  childSessionId: string;
  history?: ConversationHistoryPage | null;
  /** 按 requestId 索引的回放；未拉取的 run 不在 map 里 */
  replays?: Record<string, ConversationRunReplay>;
  /** 仅属于 liveRequestId 的实时帧 */
  frames?: unknown[];
  liveRequestId?: string;
  fallbackQuery?: string;
};

/** 每个 run 一个 ChatItem，顺序与 history.runs 一致（旧 → 新）。 */
export function buildChildSessionRounds(
  input: BuildChildSessionRoundsInput
): CHAT.ChatItem[];
```

实现要点：

- 遍历 `history.runs`，对每个 run 复用现有 `buildChildSessionChat` 的合并逻辑，
  但必须**显式传入 run**（改造其签名，去掉内部 `pickChildSessionRun`）
- 有 `replays[requestId]` → 走 replay 打底 + live 补差（仅 live run）
- 无 replay → 只产出轻量壳：
  - `query` = `run.queryPreview`
  - `conclusion` = `run.finalSummaryText || run.finalSummaryPreview`（复用 `applyFallbackConclusion`）
  - `replayAvailable` = `run.hasReplay`
  - `replayLoaded` = `false`
  - `loading` = `status === "RUNNING"`
  - `metrics.status` = run 状态
- 保留 `pickChildSessionRun()` 供旧调用方使用，但不再作为唯一入口

### 3.2 订阅层：`useSubAgentSession`

`ui/src/components/Dialogue/useSubAgentSession.ts`

| 变化 | 说明 |
|---|---|
| `replay: ConversationRunReplay \| null` → `replays: Record<string, ConversationRunReplay>` | 支持多轮 |
| 新增 `loadReplay(requestId): Promise<void>` | 幂等；同一 requestId 只拉一次；失败不重试 |
| 新增 `reload(): void` | 重拉 history 并重开实时流；供提交后调用 |
| 新增 `pendingRequestId` 入参 | 有 pending run 时**强制开流** |

**为什么必须强制开流**：现有逻辑在拉完 history 后会判断最后一轮是否终态：

```ts
// useSubAgentSession.ts:358-366
if (shouldFetchChildSessionReplay(run)) {
  loadReplay(run?.requestId);
  return;              // ← 终态 run 直接 return，不开流
}
openLiveStream();
```

刚提交时新 run 尚未落库，`pickChildSessionRun` 拿到的仍是**上一条已完成的 run**，
判定为终态 → 直接 return → `launchBySession` 永远不触发 → 只能干等 2 秒兜底。
因此 `pendingRequestId` 非空时必须跳过这段短路。

### 3.3 渲染层：`AgentDetailPanel`

`ui/src/components/Dialogue/AgentDetailPanel.tsx`

1. 用 `buildChildSessionRounds()` 替换单条 `buildChildSessionChat()`
2. `groupChatsIntoTurns()` → `mergeTurnChats()` → 每 turn 一个 `<Dialogue>`
3. 透传 `onRequestReplay={childSession.loadReplay}` 与 `replayLoading`
4. 接入 `onSubmitted`：
   - 立即插入**乐观轮**（`query` + `loading: true` + `startedAt: now`）
   - 调用 `childSession.reload()`
   - 历史返回后按 `requestId` 去重，乐观轮自动消失
5. 自动滚动到底部的 effect 依赖补充 `rounds.length`

### 3.4 输入层：`SubAgentSessionComposer`

`ui/src/components/Dialogue/SubAgentSessionComposer.tsx`

`onSubmitted?: () => void` → `onSubmitted?: (submitted: { query: string; requestId: string }) => void`

`submitSessionQuery` 已经返回 `requestId`，直接透传即可。

---

## 4. 任务拆解

| # | 任务 | 文件 | 验证 |
|---|---|---|---|
| T1 | `buildChildSessionChat` 改为接受显式 run | `subAgentChildSession.ts` | 现有 `subAgentChildSession.test.ts` 全绿 |
| T2 | 新增 `buildChildSessionRounds` + 多轮单测 | `subAgentChildSession.ts` / `.test.ts` | ≥3 用例：单轮、三轮、缺 replay 的轮 |
| T3 | `useSubAgentSession` 支持多 replay + `loadReplay` + `reload` + `pendingRequestId` | `useSubAgentSession.ts` | `useSubAgentSession.test.ts` 补：强制开流、幂等补拉 |
| T4 | `AgentDetailPanel` 多轮渲染 + 乐观轮 + `onSubmitted` | `AgentDetailPanel.tsx` | 手动 + 组件测试 |
| T5 | `SubAgentSessionComposer` 回传 `{query, requestId}` | `SubAgentSessionComposer.tsx` | 组件测试 |
| T6 | 全量回归 | — | `tsc --noEmit`、`pnpm lint`、`pnpm test` |

---

## 5. 验收标准

| 场景 | 期望 |
|---|---|
| 面板发一条消息 | 用户文本**立即**出现，「已工作 X」开始跳动 |
| 执行中 | 点开折叠条能看到实时工具过程 |
| 执行结束 | 折叠条变「已工作 12.9s」，展开是完整过程 |
| 刷新页面 | 之前所有轮都在，每轮为「提问 + 结论摘要」折叠态 |
| 点开历史轮 | 才发一次 `getRunReplay`，展开历史执行过程 |
| 同一轮反复展开/收起 | 不重复请求 |
| 发送失败（409 / 403） | composer 下方显示错误，乐观轮回滚 |

---

## 6. 明确不做

- **不改后端**：`GET /sessions/{id}` 已返回全部 runs；`GET /runs/{requestId}/replay`
  已支持按 run 拉取；前端一连流后端即 `launchBySession`，2 秒兜底自然失效。
- **不新建渲染组件**：不复刻 `Dialogue` / `ReplayDisclosure` / `AgentStepTimeline`。
- **不改主会话链路**：`ChatView` 的 turn 分组与虚拟列表保持原样。
- **不做历史分页**：`limit: 50` 内全部渲染；超出部分后续再议（子会话通常 1–3 轮）。

---

## 7. 风险与边界

| 风险 | 说明 | 处置 |
|---|---|---|
| `hydrateSessionWithRunningReplay` 无关 | 本计划不复用主会话 bootstrap，只按 run 拉 | — |
| 乐观轮与真实轮重复 | 提交后历史尚未落库时两轮同时存在 | 按 `requestId` 去重；历史未含该 id 前保留乐观轮 |
| 历史轮 `hasReplay=false` | 后端无回放数据 | `ReplayDisclosure` 已有 `replayAvailable === false` 短路，不白打请求 |
| 子会话内再派子 Agent | 嵌套工具卡挂在子会话自己的 `parentToolUseId` 下 | `detachExternalParentTags` 已处理，不改 |
| 轮次过多导致 DOM 膨胀 | 面板未虚拟化 | 现阶段子会话 run 数少；超过 20 轮再评估虚拟列表 |

---

## 8. 关键代码位置索引

| 位置 | 作用 |
|---|---|
| `ui/src/utils/chat/subAgentChildSession.ts:399` | **Bug 2 根因**：只取最新 run |
| `ui/src/components/Dialogue/useSubAgentSession.ts:358-366` | **Bug 1 根因**：终态 run 不开流 |
| `ui/src/components/Dialogue/AgentDetailPanel.tsx:275-282` | 未传 `onSubmitted` |
| `ui/src/components/Dialogue/SubAgentSessionComposer.tsx:76-83` | 提交后仅清空输入框 |
| `ui/src/lib/turnGroups.ts` | 复用的 turn 分组 |
| `ui/src/components/Dialogue/ReplayDisclosure.tsx` | 复用的折叠条 |
| `Cute-agent-case/.../AgentRunLaunchGate.java` | `defer` / `launchBySession` / 2000ms 兜底 |
| `Cute-agent-case/.../AgentRunFollowApplicationService.java:70` | 连流即放行 launch |

---

## 9. 实施记录（与原计划的差异）

| 原计划 | 实际实现 | 原因 |
|---|---|---|
| `buildChildSessionChat` 去掉内部 `pickChildSessionRun` | 改为**可选** `run` 入参，缺省仍按 `replay` / `latestRequestId` 推导 | 旧调用方与既有单测无需改动，多轮入口显式传 run |
| `pendingRequestId` 作为 hook 入参 | 改为 `reload(pendingRequestId)` 的实参 | 拆成两个 state 会让 effect 先跑一次旧的 pending 值 |
| 面板 effect 监听收口后调 `reload()` | `subscribeSubAgentSession` 内收到 `finished` 业务帧时重拉一次 history | 终态摘要与耗时只在账本里；放在订阅侧只需一个 flag，且不会因 `history` 变化触发 effect 重跑 |
| 实时帧「仅属于 liveRequestId」 | 先按帧上的 `reqId` 归属，无 `reqId` 的帧才归给 live run | 会话级流重订时会带回旧轮增量，按 reqId 过滤才能不串轮 |
| 乐观轮去重 | 按 `requestId` 在 `buildChildSessionRounds` 内去重 | 落库后真实 run 自动顶替，无需面板显式清理 |
