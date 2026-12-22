# 修复子会话流式卡住：复用主会话观察流语义

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

> 状态：**待实施**（2026-10-26）
> 执行者：由其他 agent 实施。所有改动点均经代码核实，含文件路径、行号、现状代码、目标代码、验收命令。
>
> **方案已定（2026-10-26）**：按 §2.2 方案 C 实施——抽出「观察语义」核心模块，子会话调用它。§1.3 的实测采集与 prod 环境辨析**本次不做**，降级为后续项（见 §8）。因此**只改前端，不动后端**。

---

## 0. 先读：本文修正了两个流传中的错误结论

本文档基于对代码的完整核实，**推翻了此前口头分析中的两处判断**。若你从别处看到过旧结论，以本文为准。

### 错误 1：「投影在工具执行期间会被注销」

**错。** `SubAgentRunner.java:228` 调 `openIsolatedChildStream` 创建投影，`:408` 在 `finally` 里调 `closeIsolatedChildStream` 注销。这中间是整个子 Agent 的执行体（`:294` `new ReactImplAgent` → 循环 → 终答）。**投影贯穿子 Agent 完整执行区间，工具执行期间不会被注销。**

因此「`listLive` 返回空」不能归因于「工具执行时投影没了」。

### 错误 2：「子会话的 run 不在 ActiveAgentRunRegistry 里」

**未证实。** `BackgroundSubAgentExecutor.java:63` 只看到 `registry.registerLocalAgent(...)`（那是 `RuntimeBackgroundTaskRegistry`，另一套），**没有** `activeAgentRunRegistry.begin(...)`。

但这不等于「确认不在」。静态读码无法确定，**必须实测**（见 §1.3）。

### 保留有效的结论

| 结论 | 依据 |
|---|---|
| 帧确实产生并进了投影回放缓冲 | `AgentStreamProjection.java:163-165` 的 `offerReplayBuffer` 与 `forwardIfLive` 相邻调用 |
| `publish` 被调用且 sessionId 正确 | 同上（能进缓冲就能 publish；重订能补到说明 sessionId 对） |
| 前端子会话流缺 `follow_pending` 退避重连 | `useSubAgentSession.ts:172-177` 只判 `isFollowIdleFrame`，其余控制帧一律 `return` |
| 前端子会话流缺 `follow_idle` 的 resync | `:172-177` 只调 `loadReplayIfNoLiveFrames()`，且 `frameCount > 0` 时直接 return |
| 后端 IDLE 会立刻关流 | `AgentSessionStreamHub.java:117-121`：`completeIdle` + `conn.close(false)` |

---

## 1. 根因定位

### 1.1 症状

子 Agent 详情面板的流式展示停止推进；切换到其他工作区 tab 再切回，或整页刷新，轨迹立刻同步到最新。

### 1.2 两个候选根因

| | 候选 A：后端提前关流 | 候选 B：前端收到 PENDING 后不重试 |
|---|---|---|
| 触发条件 | `authorizeAndAttach` 返回 `IDLE` | 返回 `PENDING` |
| 后端行为 | `completeIdle` → 发 `follow_idle` 帧 → `conn.close(false)`（`Hub:117-121`） | `parkAttach` 轮询 10s（`FOLLOW_PARK_MAX_TICKS=50` × 200ms），超时后 `completePending` 关流（`Hub:157-164`） |
| 前端行为 | `:172` 判为控制帧 → `loadReplayIfNoLiveFrames()` → `frameCount > 0` 时 return → **连接结束，永不重订** | 同上，`follow_pending` 也被 `return` 掉 → **不重试，等后端 10s 秒后关流** |
| 观察到的现象 | 卡住 | 卡住 10 秒后断开 |

**两种候选都会导致用户看到「卡住」**，区别在卡住前的时间窗和日志特征。

### 1.3 实测数据采集（**本次不做，降级为后续项**）

以下方法用于判定候选 A / B，从而决定是否动后端。**本次已决策只改前端**（见文档头），故本节内容**不必执行**，保留供后续排查后端时使用。

**方式 1（推荐）：后端日志**

复现卡住时，抓 `observe` 开头的日志行：

| 日志 | 含义 | 结论 |
|---|---|---|
| `observe attached sessionId=... liveProjections=N` | 挂上了 | 不是 A 也不是 B → 问题在帧投递或前端渲染，另行排查 |
| `observe idle, no live projection sessionId=...` | 投影不在 registry | 候选 A → 查投影注册时序 |
| `observe rejected sessionId=...` | 鉴权失败 | 候选 A 变体 → 查 `ensureExistingSessionAccessible` |
| `observe pending, printer not ready sessionId=...` | printer 未就绪 | 候选 B → 走 PENDING 路径 |

**方式 2：DevTools Network**

看 `session/{childSessionId}/stream` 请求：
- `finished` / `canceled` 且**响应体里有 `follow_idle` 帧** → 候选 A
- `finished` 且**响应体里有 `follow_pending` 帧** → 候选 B
- 仍 `pending`（挂着） → 两者皆非，转查帧投递

**方式 3：前端临时日志**

在 `useSubAgentSession.ts:172` 的 `isControlFrame` 分支内打印 `frame.packageType`，观察是否出现 `follow_idle` / `follow_pending`。

### 1.4 无论哪种候选，前端都缺同一组能力

**这是本计划的核心判断**：候选 A 和 B 的后端行为差异只影响「何时断」，但**前端在两种情况下都不会自愈**。所以前端补齐重订语义是必做项，且对两种候选都有效。

后端是否需要同步修改，取决于 §1.3 的结论（见 §6）——**本次不改后端**。

### 1.5 熔断后用户看到什么（实现必须保证的行为）

由于本次不采集实测数据，**无法预知是候选 A 还是 B**。因此前端必须在两种情况下都给出明确定论，不能让用户看一个永远转的圈：

| 场景 | 用户应看到 |
|---|---|
| 候选 B（`follow_pending`） | 重订成功 → 面板继续推进，无感知 |
| 候选 A 且投影随后注册成功 | 重订成功 → 面板继续推进，无感知 |
| 候选 A 且后端持续 IDLE | 20 次熔断后：显示「重连失败」提示（C-7）+ **保留已收到的进度**（不是空白、不是永远 loading） |
| `frameCount === 0` 且熔断 | 已拉 ledger replay 兜底，显示账本轨迹 |
| `frameCount > 0` 且熔断 | 保留实时轨迹，**不拉 replay**（见 §3.3 ④ 的理由） |

**最低验收线**：即使在最坏情况（候选 A 且后端持续 IDLE），用户看到的也是「最后一次进度 + 一句明确的失败提示」，而不是静默卡住。这比当前行为（连接断了但 UI 停在原地、无任何说明）是明确改进。

---

## 2. 设计：复用主会话观察流语义

### 2.1 用户决策

> 复用主 Agent 的前端展示逻辑——两者本质是两个不同会话，复用同一套逻辑。

**这个判断正确**，且与后端已有的设计一致：`AgentSessionStreamController` 的 javadoc 明说「主对话与子会话共用这个端点，靠 sessionId 区分」；`SubAgentSessionStreamPortAdapter` 也让子会话投影复用同一份 `handlerMap`。**后端已复用，前端没有——这是不一致的来源。**

### 2.2 为什么不是「复制」也不是「直接调用 hook」

| 方案 | 问题 |
|---|---|
| A. 把 `useConversationStream` 整套搬到子面板 | 3365 行，含 HITL resume / plan approval / askuser / 桌面控制 / 提交新 query / 会话管理——**子会话一个都不需要**，且 hook 强依赖 `conversation` 对象与大量宿主回调 |
| B. 抽出共享 hook，两边都调 | 需要改主会话调用方（正在工作的链路），回归面大 |
| **C. 抽出「观察语义」核心模块，子会话调它** | **采用**。不碰主会话代码路径，子会话获得对等语义 |

**关键事实（已核实）**：`useConversationStream` 的重连状态机本身**不依赖主会话特有语义**：

- `FollowReconnectContext`（`:277-284`）只有 6 个字段，其中 `productType` / `deepThink` / `seedChat` 三项是主会话特有
- `followReconnectTimersRef` / `followReconnectAttemptsRef` / `followReconnectContextsRef`（`:587-591`）是纯 `Map`，无业务耦合
- `lastEventSeqRef`（`:605`）同理
- 常量（`:259-267`）：`FOLLOW_RECONNECT_BASE_DELAY=800`、`FOLLOW_RECONNECT_MAX_DELAY=15000`、`FOLLOW_RECONNECT_ATTEMPT_CAP=20`

所以「复用」= 把这套已在线验证过的机制抽成独立模块，**不是复制粘贴，也不是让子会话去调那个 3365 行的 hook**。

### 2.3 抽出的边界

| 抽到共享模块 | 留在主会话 |
|---|---|
| 退避定时器管理（schedule / clear / attempts） | HITL / plan approval / askuser / desktop control resume |
| `lastEventSeq` 游标跟踪 | 提交新 query（`submitAgentQuery`） |
| `follow_pending` / `follow_idle` 分流 | 会话切换 / `conversation` 状态管理 |
| 上限熔断（attempts 达 cap 时收口） | `activeRunStorage` 检查点读写（主会话多轮恢复用） |
| SSE 观察流的建立与取消 | 前端渲染 / `patchChatByRequestId` |

### 2.4 状态机

```
订阅开始
  ├─ 拉 getSessionDetail
  │    ├─ run 是终态 → loadReplay → 结束（现有逻辑，不动）
  │    └─ run 运行中 → openObservation
  │         ├─ 收到业务帧 → append frames，attempts 归零
  │         ├─ 收到 follow_pending(retryMs) → 退避 retryMs 后重订（attempts+1）
  │         ├─ 收到 follow_idle
  │         │    ├─ frameCount === 0 → loadReplay（现有兜底）
  │         │    └─ frameCount > 0  → 退避后重订（attempts+1）      ← 新增
  │         ├─ handleClose / handleError（非 abort）
  │         │    └─ 退避后重订（attempts+1）                        ← 新增
  │         └─ attempts >= CAP → 熔断收口                            ← 新增
  └─ 组件卸载 / enabled=false → abort + 清定时器（现有逻辑，保留）
```

**注意**：`abort`（组件卸载、`enabled` 变 false）**不得**触发重订——那是正常的生命周期清理。现有 `:190`、`:197` 已用 `controller.signal.aborted` 判断，保留。

### 2.5 与主会话的数值对齐

抽出的模块**直接复用主会话常量**，不另立一套：

| 常量 | 值 | 来源 |
|---|---|---|
| 基础退避 | 800ms | `useConversationStream.ts:259` |
| 最大退避 | 15s | `:261` |
| 重订上限 | 20 次 | `:267` |

**理由**：两套逻辑用同一套参数，避免「主会话 20 次、子会话 5 次」这种难以解释的差异。子会话的 abort 语义比主会话更明确（组件卸载即终断），所以 20 次上限在子会话场景下更安全而非更危险。

---

## 3. 改动清单

### 3.1 新增共享模块

**文件**：`ui/src/components/ChatView/followObservation.ts`

**为什么放 `ChatView/`**：被复用的源码在 `useConversationStream.ts`，放同目录让「共享」这个事实在文件系统上可见。若后续 trigger 侧也要用，再上移到 `src/hooks/` 或 `src/utils/`。

**导出**：

```typescript
/**
 * 会话观察流的退避重订状态机。
 * <p>
 * 从 {@link useConversationStream} 抽出：主会话与子会话详情面板共用同一套
 * 观察语义（`AgentSessionStreamController` 本来就是按 sessionId 寻址的单端点）。
 * 这里只含「何时重订、退避多久、何时熔断」，不含任何主会话特有的
 * HITL resume / 提交 query / 会话切换逻辑。</p>
 */

/** 主会话退避参数（useConversationStream.ts:259-267），两套观察流共用。 */
export const FOLLOW_BASE_DELAY_MS = 800;
export const FOLLOW_MAX_DELAY_MS = 15_000;
export const FOLLOW_ATTEMPT_CAP = 20;

export type FollowController = {
  /** 排一次重订；delayMs 为空时按指数退避。 */
  scheduleReconnect: (delayMs?: number) => void;
  /** 收到业务帧时调用：重置退避计数。 */
  noteProgress: () => void;
  /** 熔断时调用一次（attempts 达上限）。 */
  onExhausted: (handler: () => void) => void;
  /** 已用次数；供 UI 展示。 */
  readonly attempts: () => number;
  /** 是否已熔断。 */
  readonly exhausted: () => boolean;
  /** 清理定时器；组件卸载时必须调用。 */
  dispose: () => void;
};
```

**实现要点**（对齐 `useConversationStream.ts:1875-1934` 的 `scheduleFollowReconnect`）：

- `attempt >= FOLLOW_ATTEMPT_CAP` 时触发 `onExhausted` 处理器，不再排新定时器
- `retryDelay = delay ?? Math.min(FOLLOW_BASE_DELAY_MS * 2 ** Math.min(attempt, 6), FOLLOW_MAX_DELAY_MS)`
- `attempts` 单调递增到 cap，`noteProgress()` 归零
- `dispose()` 清定时器 + 清 handler

**用闭包而非 class**：项目现有风格（`useConversationStream` 里的 `followReconnect*Ref` 都是闭包 + ref），保持一致性。

### 3.2 `ui/src/components/Dialogue/useSubAgentSession.ts` 改用共享模块

#### C-1｜`SubAgentSessionState` 增加重订状态

```typescript
export type SubAgentSessionState = {
  ready: boolean;
  loading: boolean;
  error: string;
  frames: unknown[];
  history: ConversationHistoryPage | null;
  replay: ConversationRunReplay | null;
  source: "idle" | "history" | "live";
  /** 已用重订次数。 */
  reconnectAttempts: number;
  /** 重订耗尽（熔断）后的标记。 */
  reconnectExhausted: boolean;
};
```

`IDLE_STATE` 补 `reconnectAttempts: 0`、`reconnectExhausted: false`。

`mergePatch`（`:260-276`）**不需要改**——新字段走默认的 `{...prev, ...patch}` 合并，不碰 `source` 那个特例分支。

#### C-2｜`subscribeSubAgentSession` 接入 `FollowController`

在 `:106` 的 `controller` 之后新增：

```typescript
const follow = createFollowController(() => {
  onState({ reconnectExhausted: true, loading: false });
});
let latestFrames: unknown[] = [];
```

#### C-3｜`openLiveStream` 改为可重入 + 增量续订

现状 `:159-208`。改动四处：

**① URL 的 `lastEventSeq` 改为增量**（现状固定 0，见 `:205`）

```typescript
buildAgentSessionStreamUrl({
  sessionId: childSessionId,
  lastEventSeq: maxEventSeq(latestFrames),
})
```

**为什么必须改**：若固定 0，每次重订都拿全量回放，与已有 `frames` 叠加。虽有 `eventSeq` 去重（`subAgentChildSession.ts` 的 `readLiveFrameEvents`）不会重复渲染，但每帧要重新 `combineData`，重订 20 次是 O(n²)。

**② `handleMessage` 的控制帧分流**

```typescript
handleMessage: (frame) => {
  if (isControlFrame(frame)) {
    if (isFollowIdleFrame(frame)) {
      if (frameCount === 0) {
        loadReplayIfNoLiveFrames();        // 现有兜底：一帧没有，退账本
      } else {
        follow.scheduleReconnect(1000);    // 新增：有帧但投影不在，重订
      }
      return;
    }
    if (isFollowPendingFrame(frame)) {
      follow.scheduleReconnect(pendingRetryMs(frame));   // 新增
      return;
    }
    return;
  }
  frameCount += 1;
  if (frameCount > MAX_BUFFERED_FRAMES) {
    return;
  }
  latestFrames = [...latestFrames, frame];
  follow.noteProgress();                   // 新增：重置退避
  onState({
    ready: true,
    source: "live",
    frames: [frame],
    reconnectAttempts: follow.attempts(),
  });
},
```

**③ `handleError` / `handleClose` 改为重订**（现状 `:189-201` 调 `loadReplayIfNoLiveFrames`）

```typescript
handleError: (error) => {
  if (controller.signal.aborted) return;
  onState({ error: toMessage(error) });
  follow.scheduleReconnect();              // 改为重订
},
handleClose: () => {
  if (controller.signal.aborted) return;
  follow.scheduleReconnect();              // 改为重订
},
```

**语义变化说明**：`loadReplayIfNoLiveFrames` 原意是「彻底失败的账本兜底」。改为重订后，账本兜底只在两种情况下触发——`follow_idle` 且无帧、以及熔断后（见 ④）。这是更正确的顺序：先尝试恢复实时流，恢复不了才退账本。

**④ 熔断后补账本兜底**

`createFollowController` 的 exhausted handler 里：

```typescript
const follow = createFollowController(() => {
  onState({ reconnectExhausted: true, loading: false });
  // 重订耗尽：账本回放是最后一条路，与主会话的 settle 兜底同构。
  if (frameCount === 0) {
    loadReplay(run?.requestId);
  }
});
```

**注意**：`frameCount > 0` 时**不**拉 replay——面板已有部分轨迹，拉全量 replay 会把 `source` 从 `live` 改成 `history`，与 `buildChildSessionChat` 的「replay 优先、frames 被忽略」逻辑叠加导致**已有轨迹被替换**（`subAgentChildSession.ts`：`replayFrames.length > 0` 时不吃 `frames`）。

#### C-4｜新增辅助函数

```typescript
function isFollowPendingFrame(frame: unknown): boolean {
  if (!frame || typeof frame !== "object") return false;
  return String((frame as { packageType?: unknown }).packageType || "") === "follow_pending";
}

/** follow_pending 携带的 retryMs；无效时返回 undefined 走指数退避。 */
function pendingRetryMs(frame: unknown): number | undefined {
  if (!frame || typeof frame !== "object") return undefined;
  const raw = Number((frame as { retryMs?: unknown }).retryMs);
  return Number.isFinite(raw) && raw > 0 ? raw : undefined;
}

/** 已收到帧里的最大 eventSeq；无帧时返回 0（全量回放）。 */
function maxEventSeq(frames: unknown[]): number {
  let max = 0;
  for (const frame of frames) {
    if (!frame || typeof frame !== "object") continue;
    const seq = Number((frame as { eventSeq?: unknown }).eventSeq || 0);
    if (Number.isFinite(seq) && seq > max) max = seq;
  }
  return max;
}
```

#### C-5｜清理函数补定时器

现状 `:241` 的 `return () => controller.abort()` 改为：

```typescript
return () => {
  follow.dispose();
  controller.abort();
};
```

**必须**：`abort` 前 dispose，否则卸载后定时器仍会触发一次 `openLiveStream`。

#### C-6｜`latestFrames` 与 `frames` 的关系

`latestFrames` 是 `subscribeSubAgentSession` 内的局部变量，**不**进 `onState`（避免每帧多一次 state 拷贝）。`onState` 仍传 `frames: [frame]`，由 `mergePatch` 追加到 `state.frames`。两者用途不同：

| 变量 | 用途 |
|---|---|
| `latestFrames`（局部） | 算 `maxEventSeq`，供重订时续游标 |
| `state.frames`（React state） | 供 `buildChildSessionChat` 渲染 |

**容量注意**：`latestFrames` 无上限增长，与 `MAX_BUFFERED_FRAMES`（512）不对称。但 `maxEventSeq` 只关心最大值，可在 `frameCount > MAX_BUFFERED_FRAMES` 时只更新一个标量而不追加数组——**实现时优化为标量跟踪**，避免内存增长：

```typescript
let maxSeqSeen = 0;
// 业务帧分支里：
const seq = Number((frame as { eventSeq?: unknown }).eventSeq || 0);
if (Number.isFinite(seq) && seq > maxSeqSeen) {
  maxSeqSeen = seq;
}
```

这样不需要 `latestFrames` 数组，也不需要 `maxEventSeq()` 函数。**若采用此优化，删除 C-4 里的 `maxEventSeq` 与 C-2 的 `latestFrames`。**

### 3.3 `ui/src/components/Dialogue/AgentDetailPanel.tsx`

#### C-7｜展示熔断提示

现状 `:229-233` 显示 `childSession.error`。新增并列提示：

```tsx
{childSession.reconnectExhausted ? (
  <div className="mb-2 rounded-lg border border-[var(--color-warning-bd)] bg-[var(--color-warning-soft)] px-3 py-2 text-ui-caption text-[var(--color-warning)]">
    子会话流已断开且重连失败，当前显示最后一次收到的进度。切换到其他标签页或刷新可重新加载。
  </div>
) : null}
```

**样式复用现有 token**（`--color-warning-bd` / `--color-warning-soft` / `--color-warning`），与 `:229-233` 一致。**不要引入新 token**——项目规范要求颜色只来自语义 token，`pnpm check:tokens` 会拦截。

#### C-8｜`realSessionReady` 准入条件

现状 `:83-91`。**不需要改**——重订期间 `ready` 保持已有值（`mergePatch` 不改 `ready`），面板不会闪回骨架。

**需验证**：`onState({loading: true})` 不含 `ready`，`mergePatch` 的 `{...prev, ...patch}` 不会动它。**安全**。

### 3.4 测试

#### C-9｜`ui/src/components/ChatView/followObservation.test.ts`（新增）

| 用例 | 断言 |
|---|---|
| 无调用时 | 不排定时器 |
| `scheduleReconnect()` 一次 | 800ms 后触发 |
| 连续 6 次 | 退避序列 800 → 1600 → 3200 → 6400 → 12800 → 15000（封顶） |
| `scheduleReconnect(300)` | 300ms 后触发（显式延迟优先） |
| 达 cap（20 次） | 触发 exhausted handler，不再排定时器 |
| `noteProgress()` 后 | attempts 归零，下次从 800ms 开始 |
| `dispose()` | 定时器清掉，推进 fake timers 不触发 |

#### C-10｜`ui/src/components/Dialogue/useSubAgentSession.test.ts`（追加）

| 用例 | 断言 |
|---|---|
| 收到 `follow_pending(retryMs=800)` | 800ms 后重新调用 `querySSE` |
| 收到 `follow_idle` 且 `frameCount > 0` | 触发重订，而非立即结束 |
| 收到 `follow_idle` 且 `frameCount === 0` | 调 `getRunReplay`（现有行为不回归） |
| 连续 20 次重订失败 | `reconnectExhausted === true`，不再发起第 21 次 |
| 熔断且 `frameCount === 0` | 调 `getRunReplay` |
| 熔断且 `frameCount > 0` | **不**调 `getRunReplay`（防轨迹被 replay 替换） |
| 重订时 URL 带 `lastEventSeq` | URL 含已收最大 seq，不是 0 |
| 收到业务帧后 attempts 归零 | 下一次断线从 800ms 开始 |
| 组件卸载时清理 | 卸载后推进 fake timers 不再触发 `querySSE` |

#### C-11｜`AgentDetailPanel.test.tsx`（追加）

`reconnectExhausted` 为 true 时渲染提示文案。

### 3.5 不改动的部分（明确边界）

| 项 | 理由 |
|---|---|
| `useConversationStream.ts` | **本次不改**。抽出的参数已与它逐值对齐；后续若要消除重复，另开 change 统一常量来源 |
| `subAgentChildSession.ts` 的 `readLiveFrameEvents` 去重 | 已按 `eventSeq` 去重，重订后天然安全 |
| `querySSE.ts` | 通用传输层，无子会话特化需求 |
| 后端任何文件 | 除非 §6 判定需要 |
| `buildChildSessionChat` 的 replay / frames 互斥 | `replayFrames.length > 0` 时不消费 `frames`；这也是 C-3 ④ 必须在 `frameCount > 0` 时禁止拉 replay 的原因 |

---

## 4. 关于「为什么不动 `useConversationStream`」

这是本计划与「直接复制」方案的关键区别。

`useConversationStream.ts` 是 3365 行、承载主会话全部交互逻辑的 hook。改它的风险：
- 主会话链路正在工作，任何回归都直接影响用户可见的对话
- 它强依赖 `conversation` 对象、`onConversationChange` / `onTurnSettled` 等宿主回调，抽参数要改所有调用方

而抽出的 `followObservation.ts` 只有「退避 + 熔断」语义，约 60 行，零依赖。子会话调它即可获得与主会话对等的重订能力。

**代价**：常量重复定义（`FOLLOW_BASE_DELAY_MS` 等在三处出现）。已在 §3.5 记录为后续 change，不混在本次 bug 修复里。

---

## 5. 验收标准

1. `pnpm test` 全绿；`pnpm lint` 无新增告警；`pnpm check:tokens` 通过
2. **C-9 全部 7 条用例通过**
3. **C-10 全部 9 条用例通过**
4. 手工验证：子 Agent 执行中打开详情面板 → 面板持续推进，不卡住
5. 手工验证：子 Agent 执行中切到 file tab 再切回 → 无重复轨迹（`eventSeq` 去重生效）
6. 手工验证：子 Agent 结束后打开详情面板 → 走 replay 路径（现有行为不回归）
7. 手工验证：主会话对话流式正常（确认没碰坏）
8. **§1.5 最低验收线**：最坏情况下用户看到「最后一次进度 + 明确失败提示」，而非静默卡住或永远 loading
9. `git diff` 只含 `followObservation.ts`（新增）、`useSubAgentSession.ts`、`AgentDetailPanel.tsx` 及三个测试文件——**不含** `useConversationStream.ts`、`querySSE.ts`、任何后端文件

---

## 6. 后端是否同步修改（**本次不改后端**）

已决策只改前端。本节保留为后续项，供实测数据到手后使用。

| §1.3 结论 | 后端改动 | 说明 |
|---|---|---|
| `observe attached` | **不改后端** | 前端重订已足够；卡住另因（帧投递或渲染）需单独排查 |
| `observe pending` | **不改后端** | 前端补 `follow_pending` 重试即可 |
| `observe idle` / `rejected` | **考虑改后端**（见 6.1） | 前端重订会在 20 次后熔断；若后端持续 IDLE，重订只是延迟失败 |

### 6.1 若后续确认是 `observe idle`（候选 A）

`attachSession` 第一分支（`AgentRunFollowApplicationService.java:71-82`）已经是「从 `sessionProjectionRegistry.listLive(sessionId)` 找活投影」，命中则 `replayLiveProjections` + `ATTACHED`。**若日志显示 `observe idle`，说明 `listLive(childSessionId)` 真的为空**，此时要查的是投影注册时序，而不是改 attach 逻辑：

1. `SubAgentRunner:228` 的 `openIsolatedChildStream` 是否真的被调用——`isSubAgentIsolatedSessionEnabled()` 为 false 时会跳过
2. `openChildSessionStream` 是否因 `StringUtils.isAnyBlank(childSessionId, requestId)` 提前返回 null（`SubAgentSessionStreamPortAdapter:47-49`）
3. `sessionProjectionRegistry.register` 是否执行

**明确不推荐的两个修法**（记录理由，避免后人重提）：

- **IDLE 前查 ledger 改返 PENDING**：`isLedgerRunStillRunning(requestId)` 需要 requestId，而 `found` 为空时拿不到；要多查一次库，且把「进程内无投影」和「ledger 说在跑」两个真相源拼成第三种语义。`PENDING` 触发 `parkAttach` 轮询 10 秒后仍 `completePending` 关流——**只是把卡住从 0 秒延后到 10 秒**。
- **让子会话在 `ActiveAgentRunRegistry` 登记**：`BackgroundSubAgentExecutor` 目前只登记 `RuntimeBackgroundTaskRegistry`（另一套，用于 `TaskOutput` / `SendMessage`）。往 `ActiveAgentRunRegistry` 加登记会牵动 `/stop` 的取消语义（`findBySessionId` 现在只返回主 run），回归面远超一个 UI bug。

---

## 7. 实施顺序

```
3.1  新增 followObservation.ts
   ↓
3.2  改 useSubAgentSession.ts
   ↓
3.3  改 AgentDetailPanel.tsx
   ↓
3.4  补测试（C-9 / C-10 / C-11）
   ↓
§5  验收（含 §1.5 的最低验收线）
```

**无阻塞前置**。不依赖任何实测数据、不依赖后端改动。

---

## 8. 决策记录与后续项

### 8.1 已决策（2026-10-26）

| # | 决策 | 结论 |
|---|---|---|
| 1 | 采用哪个方案？ | **方案 C**（§2.2）：抽「观察语义」核心模块，子会话调用它 |
| 2 | 退避参数 | **复用主会话数值**（800ms / 15s / 20 次），不另立一套 |
| 3 | 是否动 `useConversationStream.ts`？ | **不动**（代价是常量重复三处，记为后续项） |
| 4 | 是否动后端？ | **不动** |

### 8.2 后续项（本次不做）

| # | 项 | 为什么留到后续 |
|---|---|---|
| 1 | §1.3 实测数据采集（判定候选 A / B） | 需要复现环境 + 日志；只影响「要不要动后端」，不影响本次前端改动的正确性 |
| 2 | prod 环境辨析 | `application-prod.yml:155` 的 `subagent-isolated-session: false`，prod 不走隔离子会话流。**若该 bug 在 prod 也复现，根因不同，需单独排查** |
| 3 | 统一 `FOLLOW_*` 常量来源（消除三处重复） | 属于重构，不应混在 bug 修复里 |
| 4 | §6.1 的后端投影注册时序排查 | 仅在实测确认为候选 A 时才有意义 |
