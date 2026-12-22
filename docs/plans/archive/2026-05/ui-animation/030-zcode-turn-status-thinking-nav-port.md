# 030 — 移植 ZCode 的「轮次状态条 / 思考块 / 消息导航」

> 2026-12-22 王确认免验收，直接归档。

> **状态：已执行完毕（T1–T7 全部落地）**
>
> 用户未逐条答复 §5 的 4 个决策，按文档内的推荐默认值执行：
> ① 保留状态图标 ② **做**运行中「已工作 X」 ③ 阈值 **720px** ④ 只改轮次状态条。
>
> 验证：`tsc -b` exit 0；受影响模块单测 199/199；全量 574 passed / 3 failed
> （3 个失败全是既有基线，无回归）；production build 成功。
> 新增 `lib/workDuration.ts`、`lib/conversationNavigator.ts`、
> `Dialogue/TurnWorkStatus.tsx`、`Dialogue/ConversationTurnNavigator.tsx`。
>
> **仍待 CDP 实测**（静态分析确认不了）：R1 跳转是否被吸底拉回、
> R3 思考块高度动画是否平滑、R5 双栏窄宽度下导航轨的显隐与冲突。

> **文档性质**：调研已完成、待拍板后照单执行的**任务计划书**。
> 参照实现：`D:\zcode\zcode\ZCode-main\packages\ui\src`
> 目标仓库：`D:\Java Code\ai-agent\Reactor-agent\ui\src`
> 前置文档：`025`（加入聊天）、`026`（预览架构对照）、`029`（换行 + 滚动条）

---

## 0. 三张图 ↔ 六个组件

| 用户给的图 | 是谁的 | 真身 |
|---|---|---|
| 图1「已工作 4 分 24 秒 ›」 | **ZCode** | `v4/ConversationTurnGroup.tsx:565-610` `AssistantHistoryStatus` |
| 图2「✓ 已完成 4m13s ›」 | 本项目 | `components/Dialogue/ReplayDisclosure.tsx`（**不只是状态条，还是回放入口**） |
| 图3「🧠 思考 · 持续了几秒 ⌄」 | **ZCode** | `components/ai-elements/reasoning.tsx`（578 行） |
| 图4「深度思考 0.1s」 | 本项目 | `components/Dialogue/ThinkingBlock.tsx`（169 行） |
| 图5 用户消息快速导航浮层 | **ZCode** | `v4/ConversationTurnNavigator.tsx`（255 行）+ `conversationTurnNavigatorHelpers.ts`（332 行） |
| — | 本项目 | **完全没有** |

**一个必须先说清的前提**：图1 与图2 **不是同一种东西**。

- ZCode 的 `AssistantHistoryStatus` 是**轮次级折叠 trigger**：运行中显示「已工作 X」并每秒 tick，结束后定格为「已工作 X」，中断显示「已停止」。点击展开该轮完整过程。
- 本项目的 `ReplayDisclosure` 是**回放入口**：只在 `!chat.loading && chat.replayAvailable !== false && !chat.replayLoaded` 时渲染，点击触发 `onRequestReplay` 去拉历史回放。

两者**形态同构**（都是一行可点击 trigger + 右侧 chevron），但**职责不同**。移植时的正确处理是：**把 `ReplayDisclosure` 的视觉与文案换成 ZCode 形态，但保留它自己的回放逻辑**——不要顺手把回放能力删掉。

---

## 1. 目标一：轮次状态条

### 1.1 逐项差异

| 维度 | ZCode | 本仓库 |
|---|---|---|
| 文案（运行中） | `chat.history.workingFor`「已工作 {duration}」 | —（运行中走 `RunPresenceBar` + 顶栏 status） |
| 文案（已完成） | `chat.history.workedFor`「已工作 {duration}」 | 「已完成」（`ReplayDisclosure.tsx:24`） |
| 文案（中断） | `chat.history.stopped`「已停止」 | 「已停止」（`:34`） |
| 时长格式 | `lib/workDuration.ts` → `4 分 24 秒`（**中文单位前留空格**、最多两段、秒向最近取整、至少 1 秒） | `formatReplayDuration`（`:107-124`）→ `4m13s`（固定缩写 `XhYmZs`） |
| 图标 | **无** | `CheckCircle2` / `AlertCircle` / `Ban` / `Clock3`，`h-3.5 w-3.5` |
| 布局 | `flex w-full border-b border-border/50 pb-2` | `flex min-h-9 w-full items-center gap-2 rounded-[6px] px-2 py-1.5` |
| chevron 位置 | 紧跟 label（`gap-2`） | `ml-auto` 顶到最右 |
| chevron 动画 | `transition-transform` + `open ? rotate-90 : rotate-0` | 无（静态） |
| hover | 无背景变化 | `hover:bg-[var(--chat-surface-soft)]` |
| 字号/色 | `text-ui-base text-foreground-subtle` | `text-ui-sm text-[var(--chat-text-muted)]` |
| 触发 | `CollapsibleTrigger`（展开该轮过程） | 普通 `button`（拉回放） |

### 1.2 任务 T1：时长格式化层

**新建** `ui/src/lib/workDuration.ts`（移植 `ZCode-main/packages/ui/src/lib/workDuration.ts`，42 行）：

```ts
export function workDurationParts(durationMs, formatMessage): {value, unit}[]
export function workDurationUnitSeparator(locale: string): string  // zh-CN → " "
```

规则（照抄，别自己发明）：秒向最近取整、至少 1 秒；天/时/分/秒**只写非零项**、**最多两段**（`1h 3m`，不写秒）。

**但本仓库没有 i18n 框架**（`026` 已确认无 `IntlProvider`）。所以单位词改成中文常量表直接内联，不做 `formatMessage`：

```ts
const UNITS = { day: "天", hour: "小时", minute: "分", second: "秒" } as const;
```

输出示例：`4 分 24 秒` / `1 小时 3 分` / `42 秒`。

### 1.3 任务 T2：改造 `ReplayDisclosure.tsx`

改动点（**只改视觉与文案，回放逻辑一行不动**）：

1. 时长：`formatReplayDuration` → `formatWorkDuration(chat.runDurationMs)`（新函数）
2. 文案：
   - `SUCCESS` → `已工作 ${duration}`
   - `FAILED` → `执行失败`（保留，ZCode 无此态）
   - `STOPPED` → `已停止`
   - `TIMEOUT` → `已超时`
   - `WAITING_INPUT` → `等待回答`
3. 外层 class：去掉 `rounded-[6px] px-2 py-1.5 hover:bg-...`，改成 ZCode 的 `flex w-full items-center gap-2 border-b border-[var(--chat-border)]/50 pb-2 text-ui-base text-[var(--chat-text-soft)]`
4. chevron：从 `ml-auto` 移到 label 之后，加 `transition-transform duration-200`，`rotate-90` when 展开（需要新增 `open` state 表示"回放已展开"）
5. **保留状态图标**（见 §5 决策 1）

> ⚠️ `ReplayDisclosure.test.tsx` 断言了 `已完成`（`:44`、`:61`）。改文案必须同步改测试。

### 1.4 任务 T3：运行中也显示「已工作 X」（可选，见 §5 决策 2）

ZCode 在**流式运行中**就显示「已工作 4 分 24 秒」并每秒更新（`AssistantHistoryStatus` 的 `state === "running"` 分支）。
本仓库运行中只显示 `RunPresenceBar`（「正在推进任务…」+ `AnimatedOrb`）。

若要完整对齐，需要在 `Dialogue/index.tsx:255-261` 的 `RunStatus` 位置补一个「运行中状态条」，用 `chat.loading` + 起始时间戳驱动每秒 tick。**这是新增行为，不是替换**。

---

## 2. 目标二：思考块

### 2.1 逐项差异

| 维度 | ZCode | 本仓库 |
|---|---|---|
| 组件 | `Reasoning` / `ReasoningTrigger` / `ReasoningContent`（Radix `Collapsible` 三件套） | `ThinkingBlock`（自研，单文件） |
| 图标 | `BrainIcon`（lucide，`size-4`） | **无** |
| 文案（流式） | `chat.reasoning.thinking`「正在思考」+ `animated-gradient-text` 扫光 | `label`（默认「深度思考」）+ `thinking-shimmer` |
| 文案（完成） | 「思考 · 持续了 {seconds} 秒」 | 「深度思考」+ `durationLabel`（`0.1s`） |
| 文案（无时长） | 「思考 · 持续了几秒」 | — |
| 时长算法 | `Math.ceil((Date.now() - start) / 1000)`，展开时 `setInterval` 每秒 tick | 上游 `formatProcessDuration`（`agentProcessModel.ts:187`） |
| 折叠动画 | Radix Collapsible 高度动画 + **收起后延迟 300ms 才卸载 children**（`:194-207`，否则高度动画读不到真实高度） | **无动画**，`{open ? <pre> : null}` 直接挂卸 |
| 内容缩进 | `ml-2 border-border border-l pl-3.5`（**左侧竖线**，图3 里那根） | 无缩进 |
| 内容高度 | `max-h-60 overflow-auto` + 滚动遮罩渐变 | 无上限 |
| 内容渲染 | **纯文本** `whitespace-pre-wrap break-words`（刻意不用 Markdown，`:559-560` 有注释解释性能） | `<pre>` 纯文本 |
| 流式摘要 | 收起态在标题右侧显示**最后一行**，单行 + `mask` 左右渐隐 + 自动滚到末尾 | 无 |
| chevron | `ChevronRightIcon`，展开 `rotate-90 opacity-100`，收起 `rotate-0 opacity-0`，**hover 才显形** | `ChevronDownIcon`，展开 `rotate-180`，常显 |
| 自动收起 | `autoCollapseKey` 变化时自动收起（用户手动操作过就不覆盖） | `useEffect` 监听 `streaming` 翻转 |

### 2.2 任务 T4：改造 `ThinkingBlock.tsx`（推荐路线）

**为什么改造而不是替换**：`ThinkingBlock` 被 `AgentStepTimeline.tsx` 的 **3 处**调用（`:254`、`:503`、`:718`），且已有 `ThinkingBlock.test.ts` + `ThinkingBlock.test.tsx`。保持它的 props 签名（`text` / `streaming` / `durationLabel` / `headerExtra` / `foldable`）不变，只升级内部与视觉，**调用点零改动**。

改动点：

1. **加 BrainIcon**：标题行最左 `<BrainIcon className="size-4 shrink-0 text-[var(--chat-text-faint)]" />`
2. **改默认 label**：`"深度思考"` → `"思考"`（与 ZCode `chat.reasoning.thought` 一致）
3. **改 durationLabel 语义**：不再直接透传 `0.1s`，改为在组件内拼成 `· 持续了 X 秒` / `· 持续了几秒`
   - 保留 prop 兼容：传入数字则走新格式，传入字符串则原样显示（避免破坏 3 个调用点）
4. **加左侧竖线缩进**：`<pre>` 外层包 `ml-2 border-l border-[var(--chat-border)] pl-3.5`
5. **加高度动画**：ZCode 用 Radix Collapsible；本仓库可复用已有的 `@radix-ui/react-collapsible`（`package.json:30` 已装）包一层，或纯 CSS `grid-template-rows: 0fr → 1fr`
   - ⚠️ `global.css:2531` 有注释明确写过「**不用 0fr grid（易被内容 min-size 顶开）**」——这是本项目踩过的坑。所以**走 Radix Collapsible**，不要重试 grid 方案
6. **收起延迟卸载**：照抄 ZCode 的 300ms（`reasoning.tsx:194-207`），否则高度动画读不到内容高度
7. **流式摘要**（图3 的核心观感）：收起 + streaming 时，标题右侧显示最后一行文本，`overflow-hidden whitespace-nowrap` + `mask-image: linear-gradient(to right, transparent 0, black 16px, black calc(100% - 16px), transparent 100%)`
8. **内容高度**：`max-h-60 overflow-auto`
9. **chevron**：换成 `ChevronRightIcon`，展开 `rotate-90`，收起 `opacity-0 group-hover:opacity-100`

### 2.3 备选路线（不推荐）

直接移植 ZCode 的 `components/ai-elements/reasoning.tsx` 覆盖本仓库同名文件（`ui/src/components/ai-elements/reasoning.tsx`，205 行，**当前无任何引用**）。优点是与 ZCode 逐行一致；缺点是它依赖 `@zcode/shared` 的 testId、`QueuedSummaryContent`、`scrollMask` 三个 ZCode 内部模块，需要一并移植或裁剪，且 `ThinkingBlock` 的 3 个调用点仍要改。

---

## 3. 目标三：消息快速导航

### 3.1 逐项差异

| 维度 | ZCode | 本仓库 |
|---|---|---|
| 组件 | `ConversationTurnNavigator.tsx` + `conversationTurnNavigatorHelpers.ts` | **未找到** |
| 位置 | `nav` 绝对定位 `inset-y-0 left-0 z-10 w-12 -translate-x-2`；`rail` 在 `left-3 top-1/2 max-h-[calc(100%-6rem)] w-9` | — |
| 可见性 | container query `@min-[864px]/conversation` 才 `visible + opacity-100`；否则 `invisible opacity-0 pointer-events-none` | — |
| 刻度 | `h-2.5 w-9` 命中区 + 内部 `h-0.5 w-3 origin-left rounded-full` 横线 | — |
| 刻度视觉 | 距焦点越近越粗越长：`peak` scaleX **2.6** / `near` **1.7** / `mid` **1.25** / `idle` **1.0**；opacity `1 / .86 / .72 / .58` | — |
| 过渡 | `transition-[height,opacity,transform,background-color] duration-150 ease-out motion-reduce:transition-none` | — |
| 浮层 | Radix `HoverCard`（`openDelay=120 closeDelay=80`，`side="right"`，`w-80`）：userPreview `line-clamp-2` + assistantPreview `line-clamp-3` | — |
| 预览文本 | `buildPreviewText`：最多 **2 段**、**220 字符**、`...` 截断 | — |
| 活跃项 | `resolveConversationTurnNavigatorActiveUnitIndex` 用 **虚拟列表的 `start/size`** 算 | — |
| 定位 | `onJumpToQuery({unitIndex, rowId}, "smooth")` | — |
| 虚拟列表 | `@tanstack/react-virtual`（rail 自身虚拟化，`estimateSize: 10`） | **无**（消息全量 DOM） |

### 3.2 关键差异：本项目**没有虚拟列表**，反而更简单

ZCode 的活跃项计算依赖虚拟列表给出的 `{start, size}`。本仓库 `ChatView/index.tsx:1221` 是 `deferredChatList.map(...)` **全量渲染 DOM**，所以可以直接用 **DOM 测量**替代：

- 给每条消息根节点加 `data-request-id={chat.requestId}`
- 用 `IntersectionObserver`（`rootMargin` 收窄到视口顶部附近）或 `scroll` + `getBoundingClientRect()` 计算当前活跃项
- **不需要引入 `@tanstack/react-virtual`**（rail 的刻度数远小于消息数，且消息本来就全在 DOM 里）

### 3.3 任务 T5：导航组件

**新建**：
- `ui/src/lib/conversationNavigator.ts` — 纯函数（照抄 helpers 的核心算法，去掉虚拟列表依赖）
  - `buildNavigatorItems(chats)` → `{ key, requestId, userPreview, assistantPreview, isRunning }[]`
  - `resolveBarVisualState(itemIndex, focusIndex)` → `{ colorTone, opacity, scaleX }`（**逐值照抄** `helpers.ts:307-326`）
  - `buildPreviewText`（2 段 / 220 字符）
- `ui/src/components/Dialogue/ConversationTurnNavigator.tsx` — 视图

**挂载点**：`ChatView/index.tsx:1371` 的 `<div className="flex min-h-0 flex-1 flex-col overflow-hidden">` 内，与 `<Conversation>` 同级（`Conversation` 是 `StickToBottom`，自带 `relative`，但 nav 需要相对**外层**定位才能贴住整个对话区高度）。

**滚动容器**：`Conversation` 是 `StickToBottom`（`components/ai-elements/conversation.tsx:12`，底层 `use-stick-to-bottom`）。需要：
- 取滚动元素：`useStickToBottomContext().scrollRef`，或直接 `document.querySelector` 兜底
- 定位：`element.scrollIntoView({ behavior: "smooth", block: "start" })`
  - ⚠️ `StickToBottom` 会拦截滚动做吸底跟随，`scrollIntoView` 后可能被拉回底部 → **需要先解锁吸底**（`use-stick-to-bottom` 暴露 `stopScroll()`）

**可见性**：ZCode 用 container query（`@min-[864px]/conversation`）。本仓库 Tailwind 4 支持 `@container`，但对话区宽度受左侧面板拖拽影响，**建议改用 JS 测量宽度**（`ResizeObserver`）更可控。

### 3.4 任务 T6：消息锚点

`Dialogue/index.tsx` 的根 `<div>` 加 `data-request-id={chat.requestId}`（`chat.requestId` 已存在，`:1223` 已用作 React key）。同时给「用户消息气泡」加 `data-user-message-anchor` 便于 `IntersectionObserver` 只观察用户消息。

---

## 4. 关键技术风险

| # | 风险 | 说明 | 应对 |
|---|---|---|---|
| **R1** | `StickToBottom` 与导航互斥 | 点导航跳转后，`StickToBottom` 的吸底逻辑可能立刻把视口拉回底部 | 跳转前调 `stopScroll()`；跳转后若用户在底部附近再恢复 |
| **R2** | `0fr grid` 折叠动画是本项目踩过的坑 | `global.css:2531` 明确注释「不用 0fr grid（易被内容 min-size 顶开）」 | 走 Radix Collapsible，不重试 grid |
| **R3** | 收起后立即卸载 → 高度动画失效 | ZCode 专门加了 300ms 延迟卸载 | 照抄，不要省 |
| **R4** | `ReplayDisclosure` 改文案破测试 | `ReplayDisclosure.test.tsx:44,61` 断言「已完成」 | 同步改测试 |
| **R5** | 左侧导航轨与左侧工作区面板视觉冲突 | 本仓库是双栏布局（左对话 + 右工作区），nav 贴在对话区左边缘 | 用 `ResizeObserver` 按对话区实际宽度决定显隐（阈值待定，见 §5 决策 3） |
| **R6** | 运行中状态条需要新数据 | 本仓库 `chat` 上没有"本轮开始时间戳"字段 | 见 §5 决策 2；若做，需在前端流式开始时打点 |

---

## 5. 待拍板决策

1. **状态条要不要保留状态图标？**
   ZCode 是纯文字无图标。本仓库有 5 种状态（成功/失败/停止/超时/等待），纯文案区分度低。
   **建议**：保留图标，只换布局与文案。

2. **要不要补「运行中」的「已工作 X 分 X 秒」？**
   这是 ZCode 图1 的原始语义（运行中实时 tick）。本仓库运行中只有 `RunPresenceBar`。
   **建议**：做。否则图1 的"实时增长"观感拿不到，只剩静态完成态。

3. **导航轨的显隐阈值取多少？**
   ZCode 是 864px。本仓库对话区在双栏下可能只有 500-700px。
   **建议**：`720px` 起步，实测后调。

4. **时长格式要不要全站统一？**
   `workDuration` 产出「4 分 24 秒」，而工具卡（`formatProcessDuration`）产出「3s」、思考块产出「0.1s」。
   **建议**：**只改轮次状态条**，工具卡与思考块的短时长保持 `formatProcessDuration`（秒级场景下「0.1s」比「0 秒」更有信息量）。

---

## 6. 任务分解与验收

| # | 任务 | 产出 | 验收 |
|---|---|---|---|
| T1 | 时长格式化层 | `lib/workDuration.ts` | 单测：`264000ms → "4 分 24 秒"`、`3600000ms → "1 小时"`、`42000ms → "42 秒"`、`90000ms → "1 分 30 秒"`、`0ms → "1 秒"` |
| T2 | 改造 `ReplayDisclosure` | 视觉 + 文案 | 图1 形态；`ReplayDisclosure.test.tsx` 同步更新并全绿；回放逻辑回归测试通过 |
| T3 | 运行中状态条（可选） | `Dialogue/index.tsx` | 运行中每秒 tick；结束后定格 |
| T4 | 改造 `ThinkingBlock` | 图标 + 文案 + 竖线 + 高度动画 + 流式摘要 | 图3 形态；`ThinkingBlock.test.ts(x)` 全绿；3 个调用点无改动 |
| T5 | 导航组件 | `ConversationTurnNavigator.tsx` + `lib/conversationNavigator.ts` | 图5 形态；刻度随滚动高亮；hover 出浮层；点击平滑定位 |
| T6 | 消息锚点 | `Dialogue/index.tsx` | 每条消息有 `data-request-id` |
| T7 | 验证 | — | `tsc -b` exit 0；`vitest run` 无新增失败；`vite build` 成功 |

**新增单测**：`lib/workDuration.test.ts`、`lib/conversationNavigator.test.ts`（纯函数，覆盖 preview 截断 / 视觉状态映射 / 活跃项计算）。

**必须 CDP 实测的三点**（静态分析确认不了）：
1. `StickToBottom` 下 `scrollIntoView` 是否被吸底拉回（R1）
2. 思考块高度动画在「内容超长 + 收起延迟卸载」下是否平滑（R3）
3. 导航轨在双栏窄宽度下的显隐与视觉冲突（R5）

---

## 附：依赖核对

| 库 | 需要 | 本仓库现状 |
|---|---|---|
| `@radix-ui/react-collapsible` | 思考块高度动画 | ✅ `^1.1.12` |
| `@radix-ui/react-hover-card` | 导航浮层 | ✅ `^1.1.15`（`components/ui/hover-card.tsx` 已封装） |
| `motion` | 可选动画 | ✅ `^12.38.0` |
| `lucide-react` | `BrainIcon` / `ChevronRightIcon` | ✅ `^0.577.0` |
| `@tanstack/react-virtual` | — | ❌ **不需要**（改用 DOM 测量，见 §3.2） |
