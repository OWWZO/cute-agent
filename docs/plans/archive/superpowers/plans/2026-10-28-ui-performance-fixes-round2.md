# UI 性能问题修复计划（第二轮，OCR Review 2026-10-28）

> 2026-12-22 王确认免验收，直接归档。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 修复 OCR ui 会话中剩余 68 条性能发现里已核实的 20 条：流式解析与追字热路径、Diff/高亮重复计算、动画滤镜、批量请求并发、任务树/表格数据模型；不改变现有视觉与业务行为。

**Architecture:** 按四批推进：① 流式与交互热路径（解析一次、追字提速、context/memo 稳定）；② Diff、高亮与网络资源（扁平 LCS、raw token 缓存、并发池、请求去重）；③ CSS 动画与字体加载；④ 数据模型复杂度（前缀和、滑动窗口、反向遍历、场景重建收敛）。优先抽纯函数补 Vitest，DOM/动画用 `tsc`、`build` 和手动场景验证。

**Tech Stack:** React 19、TypeScript 5.7、Vite 6、Vitest 4、ahooks、Three.js、CSS（Tailwind 4 + 组件样式）

---

## 背景

- 审查来源：`~/.opencodereview/sessions/D_Java Code-ai-agent-Cute-agent-ui/27df2d27-6254-45bf-920b-998b91176566.jsonl`
- 上一轮已修复并从结果中删除 14 + 25 条；当前会话剩余 68 条性能发现（2 high / 30 medium / 36 low）。
- 本计划覆盖其中已核实的 20 条；其余 48 条保留在审查结果里，本轮不动。

## 范围

### 本计划修复（20 项）

| # | 位置 | 问题 | 批次 |
|---|------|------|------|
| 1 | `src/utils/jsonStreamField.ts:87` / `toolStreamPreview.ts:151` | 每个候选 key 都 `JSON.parse` 整段流式参数 | A |
| 2 | `src/hooks/useStreamingText.ts:72` | 追字速度上限约 143 字/秒，积压到结束才跳变 | A |
| 3 | `src/components/ai-elements/prompt-input/index.tsx:183` | `providerAttachments` 新对象导致 `attachments`/`controller` memo 失效 | A |
| 4 | `src/components/ai-elements/reasoning.tsx:179` | `normalizeThinkingText` 每次渲染都跑 | A |
| 5 | `src/components/Dialogue/tools/ToolRow.tsx:166` | `pinScroll` 的 rAF 未取消、未判 `isConnected` | A |
| 6 | `src/components/Dialogue/tools/toolDiff.ts:69` | LCS 用 `number[][]`；同一份 diff 算两次 | B |
| 7 | `src/lib/shikiTokens.ts:132` | 纯文本 token 完全绕过缓存/去重 | B |
| 8 | `src/pages/WorkspaceImageGeneration/batch.ts:76` | 批量生图无并发上限 | B |
| 9 | `src/pages/WorkspaceImageGeneration/useImageEditor.ts:347` | 蒙版合成串行 `await` | B |
| 10 | `src/pages/WorkspaceMRag/useMragHistory.ts:82` | effect 依赖 `activeSessionId`，反复拉历史 | B |
| 11 | `src/components/chat/chat-shell.css:92` / `AnimatedOrb.tsx` | 滤镜动画每帧重算 blur | C |
| 12 | `src/pages/Auth/liquid-glass/liquid-glass.css:105` | 水波纹动画 `width`/`height` | C |
| 13 | `src/pages/Auth/liquid-glass/liquid-glass.css:116` | `backdrop-filter` 无降级 | C |
| 14 | `src/components/ai-elements/ai-chat-surface.tsx:5` | 常量模块连带整包 Geist 字体与 surface CSS | C |
| 15 | `src/lib/pptx/presentationElementModel.ts:70` | 前缀和每次 `slice` 重算，O(n²) | D |
| 16 | `src/lib/openui/functions/data.ts:167` | `MovingAvg` 每行 `slice + reduce`，O(n × window) | D |
| 17 | `src/lib/openui/functions/shared.ts:62` | `Math.min/max(...values)` 大数组会爆栈 | D |
| 18 | `src/components/Dialogue/agentProcessModel.ts:677` | 每个 step 都 `slice + find`，O(n²) | D |
| 19 | `src/components/Dialogue/tools/useToolEntranceAnimation.ts:23` | 到 800 上限后每次记录都全量排序 | D |
| 20 | `src/components/genui/GenUiModel3D.tsx:303` | `caption`/`height` 变化也重建整个 WebGL 场景 | D |

### 明确不修 / 不在本轮

- **误报（上一轮已核实）**：`VirtualizedTurnList` 的 `getItemKey`、`MermaidBlock` 的 children 依赖。
- **休眠路径**：`HTMLRenderer` 的 `htmlContent` 流式分支（无调用方）。
- **已判定暂不修**：`useWorkspacePanels` 程序化 layout 的 START 事件。
- **其余 48 条性能发现**：大多为 low（脚本 mtime、`App.tsx` 选择器、个别 memo 失效等），保留在 OCR 结果中，后续按需再取。

## 全局约束

1. 只改性能相关代码；不重构相邻逻辑，不调整视觉 token。
2. 不新增依赖；并发池、缓存、前缀和都用语言原生能力实现。
3. React 更新保持 StrictMode 安全：不在 state updater 里做副作用。
4. 纯逻辑先抽函数并补 Vitest；动画/布局类用 `tsc`、`pnpm build` + 手动场景验证。
5. 每完成一个 Task 跑一次定向测试；全部完成后跑 `pnpm test`、`pnpm exec tsc --noEmit`、`pnpm build`。
6. 不修改 OCR 会话文件；本计划只改源码和测试。

## 文件结构

| 文件 | 动作 | 说明 |
|------|------|------|
| `ui/src/utils/jsonStreamField.ts` | 修改 | 解析一次，key 读取复用 |
| `ui/src/utils/jsonStreamField.test.ts` | 修改 | 加解析次数与行为回归 |
| `ui/src/hooks/useStreamingText.ts` | 修改 | 抽 `resolveStreamingChunkSize` + 积压跳转 |
| `ui/src/hooks/useStreamingText.test.ts` | 新建 | 纯函数测试 |
| `ui/src/components/ai-elements/prompt-input/index.tsx` | 修改 | memo 依赖改为稳定成员 |
| `ui/src/components/ai-elements/reasoning.tsx` | 修改 | `useMemo` 归一化文本 |
| `ui/src/components/Dialogue/tools/ToolRow.tsx` | 修改 | rAF 句柄 + 清理 |
| `ui/src/components/Dialogue/tools/toolDiff.ts` | 修改 | 扁平 `Int32Array` LCS |
| `ui/src/components/Dialogue/tools/EditToolCall.tsx` | 修改 | 复用 `fileSummaries` 的统计 |
| `ui/src/lib/shikiTokens.ts` | 修改 | raw token LRU |
| `ui/src/lib/shikiTokens.test.ts` | 修改 | 加缓存命中用例 |
| `ui/src/pages/WorkspaceImageGeneration/batch.ts` | 修改 | 并发池 |
| `ui/src/pages/WorkspaceImageGeneration/batch.test.ts` | 修改 | 并发上限与顺序 |
| `ui/src/pages/WorkspaceImageGeneration/useImageEditor.ts` | 修改 | `Promise.all` + 单条容错 |
| `ui/src/pages/WorkspaceMRag/useMragHistory.ts` | 修改 | 用 ref 读 active id |
| `ui/src/components/chat/AnimatedOrb.tsx` | 修改 | 静态 blur 层 + 动画类 |
| `ui/src/components/chat/chat-shell.css` | 修改 | keyframes 去掉 blur |
| `ui/src/pages/Auth/liquid-glass/liquid-glass.css` | 修改 | transform 波纹 + 降级 |
| `ui/src/components/ai-elements/aiChatSurfaceClass.ts` | 新建 | 无副作用的类名常量 |
| `ui/src/components/ai-elements/ai-chat-surface.tsx` | 修改 | 不再被常量导入拖 CSS |
| `ui/src/components/ai-elements/ai-chat-surface.css` | 修改 | 移除字体与 floating 规则 |
| `ui/src/global.css` | 修改 | 接管 Geist 与 `.ai-chat-floating` |
| `ui/src/lib/pptx/presentationElementModel.ts` | 修改 | 前缀和 |
| `ui/src/lib/openui/functions/data.ts` | 修改 | 滑动窗口 |
| `ui/src/lib/openui/functions/shared.ts` | 修改 | reduce 求 min/max |
| `ui/src/lib/openui/functions/__tests__/dates-data.test.ts` | 修改 | 加窗口用例 |
| `ui/src/components/Dialogue/agentProcessModel.ts` | 修改 | 反向单遍 |
| `ui/src/components/Dialogue/tools/useToolEntranceAnimation.ts` | 修改 | 低水位淘汰 |
| `ui/src/components/genui/GenUiModel3D.tsx` | 修改 | 场景参数与展示参数拆开 |

---

## 批次 A：流式与交互热路径

### Task A1：流式参数解析只做一次

**Files:**
- Modify: `ui/src/utils/jsonStreamField.ts`
- Test: `ui/src/utils/jsonStreamField.test.ts`

**问题：** `pickJsonStringFieldAny` 对每个候选 key 调用一次 `pickJsonStringField`，后者每次都 `JSON.parse(raw)`；JSON 未闭合时每次解析还会抛异常并扫描整段文本。`resolveToolStreamPreview` 每帧要跑 path ~9 个 key + body 最多 13 个 key。

- [x] **Step 1: 拆出「解析一次」和「纯扫描」**

```ts
function parseJsonRecord(raw: string): Record<string, unknown> | null {
  try {
    const parsed = JSON.parse(raw) as unknown;
    return parsed && typeof parsed === "object" && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

/** 只在 JSON 未闭合时使用的字符串扫描，不再尝试 JSON.parse。 */
function scanStringField(key: string, raw: string): string {
  // 现有 pickJsonStringField 的 indexOf + 反转义逻辑原样搬到这里
}
```

- [x] **Step 2: `pickJsonStringField` 复用解析结果**

保持导出签名不变：

```ts
export function pickJsonStringField(key, raw, partialArgs?) {
  const fromPartial = partialArgs?.[key];
  if (typeof fromPartial === "string" && fromPartial.length > 0) return fromPartial;

  const source = typeof raw === "string" ? raw : "";
  if (!source) return "";

  const parsed = parseJsonRecord(source);
  if (parsed) {
    const value = parsed[key];
    return typeof value === "string" ? value : "";
  }
  return scanStringField(key, source);
}
```

- [x] **Step 3: `pickJsonStringFieldAny` 只解析一次**

```ts
export function pickJsonStringFieldAny(keys, raw, partialArgs?) {
  for (const key of keys) {
    const value = partialArgs?.[key];
    if (typeof value === "string" && value.length > 0) return value;
  }

  const source = typeof raw === "string" ? raw : "";
  if (!source) return "";

  const parsed = parseJsonRecord(source);
  if (parsed) {
    for (const key of keys) {
      const value = parsed[key];
      if (typeof value === "string" && value.length > 0) return value;
    }
    return "";
  }

  for (const key of keys) {
    const value = scanStringField(key, source);
    if (value) return value;
  }
  return "";
}
```

> 注意：完整 JSON 但 key 不是 string 时返回空串；与旧实现最终结果一致（旧实现在扫描分支同样要求冒号后是 `"`）。

- [x] **Step 4: 测试**

- 现有 6 个用例全部通过（尤其是未闭合 JSON 的 `content` 提取）。
- 新增：对未闭合 JSON 调用 `pickJsonStringFieldAny`，数组含 13 个 key 时 `JSON.parse` 只被调用 1 次（`vi.spyOn(JSON, "parse")` 计数）。
- 新增：完整 JSON 含非 string 字段时返回空串，不误取。

**验收：** 流式参数每帧最多解析一次；预览内容与改动前一致。

---

### Task A2：追字动画按积压量提速并设上限

**Files:**
- Modify: `ui/src/hooks/useStreamingText.ts`
- Test: `ui/src/hooks/useStreamingText.test.ts`（新建）

**问题：** 每 28ms 最多追 4 个字符，约 143 字/秒；后端更快时显示持续落后，直到 `isStreaming` 变 false 才整段跳变。

- [x] **Step 1: 抽速度函数**

```ts
const STREAM_TEXT_FRAME_INTERVAL_MS = 28;
const STREAM_TEXT_MAX_CHUNK = 24;
const STREAM_TEXT_BACKLOG_SNAP_CHARS = 2000;

export function resolveStreamingChunkSize(readyChars: number): number {
  return Math.min(STREAM_TEXT_MAX_CHUNK, Math.max(1, Math.ceil(readyChars / 6)));
}
```

- [x] **Step 2: 积压过大时直接对齐**

在 tick 里计算 `remaining` 后：

```ts
if (remaining > STREAM_TEXT_BACKLOG_SNAP_CHARS) {
  displayedRef.current = targetValue;
  setDisplayedText(targetValue);
  lastUpdateRef.current = timestamp;
  frameRef.current = requestAnimationFrame(tick);
  return;
}
```

保留现有的 `keepBuffer` 平滑逻辑，只把 `chunkSize` 换成 `resolveStreamingChunkSize(readyChars)`。

- [x] **Step 3: 测试**

- `resolveStreamingChunkSize(0) === 1`、`(6) === 1`、`(7) === 2`、`(240) === 24`、`(9999) === 24`。
- 单调不减：`readyChars` 增大时返回值不减。

**验收：** 长回答追字不再持续落后；正常节奏下仍是逐字追赶，流结束不突兀跳变。

---

### Task A3：PromptInputProvider 依赖稳定成员

**Files:**
- Modify: `ui/src/components/ai-elements/prompt-input/index.tsx`

**问题：** `usePromptInputAttachmentState({})` 返回的对象每次渲染都是新的，`attachments` / `controller` 两个 `useMemo` 因此每帧重算，所有 context 消费者（输入框工具条、附件 chips）每次按键都重渲染。

- [x] **Step 1: 拆依赖**

```ts
const attachments = useMemo<AttachmentsContext>(
  () => ({
    files: providerAttachments.items,
    add: providerAttachments.add,
    remove: providerAttachments.remove,
    clear: providerAttachments.clear,
    openFileDialog,
    fileInputRef,
  }),
  [
    fileInputRef,
    openFileDialog,
    providerAttachments.items,
    providerAttachments.add,
    providerAttachments.remove,
    providerAttachments.clear,
  ]
);
```

`items` 是 state 数组、`add/remove/clear` 都是 `useCallback`，引用稳定。

- [x] **Step 2: 确认 controller memo 未被牵连**

`controller` 依赖 `attachments`，`attachments` 稳定后它才真正只在文本/附件变化时重建。

**验收：** 在输入框连续打字时，Profiler 中附件 chips 与工具条不再每键重渲染；上传/删除附件行为不变。

---

### Task A4：Reasoning 文本归一化 memo

**Files:**
- Modify: `ui/src/components/ai-elements/reasoning.tsx`

**问题：** `normalizeThinkingText(children)` 每次渲染都对整段思考文本做多次正则替换；折叠状态下组件仍会渲染，长思考记录持续被重复处理。

- [x] **Step 1: 加 memo**

```ts
const normalizedChildren = useMemo(
  () => normalizeThinkingText(children),
  [children]
);
```

- [x] **Step 2: 检查 import**

补齐 `useMemo`；`children` 类型已是 `string`，按值比较。

**验收：** 折叠/展开思考块不改变展示；流式思考时只在文本变化时归一化一次。

---

### Task A5：ToolRow pinScroll 取消 rAF

**Files:**
- Modify: `ui/src/components/Dialogue/tools/ToolRow.tsx`

**问题：** `pinScroll` 里的 `requestAnimationFrame` 没有保存句柄，组件卸载或快速切换后回调仍执行；节点已脱离文档时 `getBoundingClientRect()` 返回 0，可能把外层滚动容器拉到错误位置。

- [x] **Step 1: 保存句柄并在回调内校验**

```ts
const pinScrollFrameRef = useRef<number | null>(null);

const pinScroll = useCallback(() => {
  const el = headRef.current;
  if (!el) return;
  if (pinScrollFrameRef.current !== null) {
    cancelAnimationFrame(pinScrollFrameRef.current);
  }
  const top = el.getBoundingClientRect().top;
  pinScrollFrameRef.current = requestAnimationFrame(() => {
    pinScrollFrameRef.current = null;
    if (!el.isConnected) return;
    // 原逻辑不变
  });
}, []);
```

- [x] **Step 2: 卸载清理**

```ts
useEffect(() => {
  return () => {
    if (pinScrollFrameRef.current !== null) {
      cancelAnimationFrame(pinScrollFrameRef.current);
    }
  };
}, []);
```

**验收：** 工具卡快速展开/折叠、切换会话时不再出现滚动跳动；正常展开的吸顶行为不变。

---

## 批次 B：Diff、高亮与网络资源

### Task B1：Diff LCS 改扁平数组并复用统计

**Files:**
- Modify: `ui/src/components/Dialogue/tools/toolDiff.ts`
- Modify: `ui/src/components/Dialogue/tools/EditToolCall.tsx`
- Test: 现有 `toolDiff.test.ts` 保持通过

**问题：** 1）`number[][]` 在 1e6 cell 上限下产生上百万个元素与大量小数组；2）`extractEditFileSummaries` 与 `editDiffStats` 各自调用 `buildEditDiffCode`，同一份 old/new 被算两次；3）多文件分支的 `diffStats` 根本没被使用。

- [x] **Step 1: LCS 改 `Int32Array`**

```ts
const width = m + 1;
const dp = new Int32Array((n + 1) * width);
const at = (i: number, j: number) => dp[i * width + j];

for (let i = 1; i <= n; i++) {
  for (let j = 1; j <= m; j++) {
    dp[i * width + j] =
      oldLines[i - 1] === newLines[j - 1]
        ? at(i - 1, j - 1) + 1
        : Math.max(at(i - 1, j), at(i, j - 1));
  }
}
```

回溯处同步改成索引访问。

- [x] **Step 2: EditToolCall 复用单文件摘要**

```ts
const diffStats = useMemo(() => {
  if (showArgStream || isError) return null;
  const first = fileSummaries[0];
  // 只有真的产出了 patch / 统计时才复用；replace_all 这类空摘要要继续走 editDiffStats 的 null 分支。
  if (first && (first.patch || first.added || first.removed)) {
    return { added: first.added, removed: first.removed };
  }
  if (fileSummaries.length <= 1) {
    return editDiffStats(name, arg, backendPatch);
  }
  return null;
}, [showArgStream, isError, fileSummaries, name, arg, backendPatch]);
```

多文件分支只用 `totalStats`，不再白算一份 LCS。

- [x] **Step 3: 测试**

- 现有 `toolDiff.test.ts` 全绿（输出与统计不变）。
- 新增：同一组 old/new 的 `buildEditDiffCode` 输出与改动前逐字符一致（用固定 fixture 断言）。
- 新增：大矩阵（接近 `MAX_DIFF_CELLS`）不抛异常。

**验收：** 单文件 edit 卡只算一次 diff；多文件不再计算未使用统计；`+A −B` 数字不变。

---

### Task B2：纯文本 token 走缓存

**Files:**
- Modify: `ui/src/lib/shikiTokens.ts`
- Test: `ui/src/lib/shikiTokens.test.ts`

**问题：** `!shouldUseSyntaxHighlighting(language)` 时直接 `createRawTokens(code)`，完全绕过 `tokenCache` 与 `pendingTokens`；`log` / `output` / `text` 正是大文本、频繁重渲染的场景。

- [x] **Step 1: 增加 raw token LRU**

```ts
const rawTokenCache = new Map<string, TokenizedCode>();
const MAX_RAW_TOKEN_CACHE_ENTRIES = 64;

function createRawTokenCacheKey(code: string): string {
  return `${code.length}:${hashContent(code)}`;
}

function readRawTokenCache(key: string) {
  const cached = rawTokenCache.get(key);
  if (cached) {
    rawTokenCache.delete(key);
    rawTokenCache.set(key, cached);
  }
  return cached;
}

function writeRawTokenCache(key: string, value: TokenizedCode) {
  rawTokenCache.delete(key);
  rawTokenCache.set(key, value);
  while (rawTokenCache.size > MAX_RAW_TOKEN_CACHE_ENTRIES) {
    const oldest = rawTokenCache.keys().next();
    if (oldest.done) break;
    rawTokenCache.delete(oldest.value);
  }
}
```

- [x] **Step 2: 接入 `tokenizeCode`**

```ts
if (!shouldUseSyntaxHighlighting(language)) {
  const key = createRawTokenCacheKey(code);
  const cached = readRawTokenCache(key);
  if (cached) return Promise.resolve(cached);
  const value = { tokens: createRawTokens(code) };
  writeRawTokenCache(key, value);
  return Promise.resolve(value);
}
```

- [x] **Step 3: 测试**

- 同一段 `text` 代码连续调用两次，返回同一个 `TokenizedCode` 对象引用。
- 内容变化后返回新对象，且 token 内容正确。
- 超过 64 条后最旧条目被淘汰（可选，按现有缓存测试风格）。

**验收：** 日志/纯文本代码块重复渲染不再重建 token；高亮路径行为不变。

---

### Task B3：批量生图限制并发

**Files:**
- Modify: `ui/src/pages/WorkspaceImageGeneration/batch.ts`
- Test: `ui/src/pages/WorkspaceImageGeneration/batch.test.ts`

**问题：** `Promise.all(input.plans.map(...))` 一次性发出全部请求；单请求最长约 330 秒，选图多时打满浏览器连接池和后端并发放大失败率。

- [x] **Step 1: 并发池**

```ts
const IMAGE_BATCH_CONCURRENCY = 2;

export async function runImageBatchRequests(input: ...) {
  const results: ImageBatchExecutionResult[] = new Array(input.plans.length);
  let nextIndex = 0;

  const runOne = async (index: number) => {
    const plan = input.plans[index];
    if (!plan) return;
    try {
      const response = await input.request({ /* 原参数 */ });
      results[index] = { success: true, index, plan, response };
    } catch (error) {
      results[index] = { success: false, index, plan, error };
    }
  };

  const workerCount = Math.min(IMAGE_BATCH_CONCURRENCY, input.plans.length);
  await Promise.all(
    Array.from({ length: workerCount }, async () => {
      while (nextIndex < input.plans.length) {
        const index = nextIndex;
        nextIndex += 1;
        await runOne(index);
      }
    })
  );

  return results;
}
```

- [x] **Step 2: 测试**

- 构造 5 个 plan、`request` 手动 resolve：最大同时在飞数量 ≤ 2。
- 返回顺序仍按 `index` 升序，部分失败不影响其他项。
- 空 plans 返回空数组。

**验收：** 批量生图最多 2 个请求并行；每项成功/失败结果与顺序不变。

---

### Task B4：蒙版合成并行化

**Files:**
- Modify: `ui/src/pages/WorkspaceImageGeneration/useImageEditor.ts`
- Test: `ui/src/pages/WorkspaceImageGeneration/useImageEditor.test.ts`（已有则补用例）

**问题：** `buildMaskCompositeDataUrls` 用 `for` + `await` 串行处理每张图，总耗时是各张之和；任意一张失败会中断整批。

- [x] **Step 1: `Promise.all` + 单条容错**

```ts
const buildMaskCompositeDataUrls = useCallback(async (
  effectiveImages: EditorImageItem[],
  sourceImageDataUrls: string[]
) => {
  return Promise.all(
    effectiveImages.map(async (currentImage, index) => {
      if (!currentImage.maskDataUrl) return "";
      try {
        return await buildMaskedComposite({
          imageSrc: sourceImageDataUrls[index],
          maskDataUrl: currentImage.maskDataUrl,
          width: currentImage.naturalWidth,
          height: currentImage.naturalHeight,
        });
      } catch (error) {
        console.error("[useImageEditor] 蒙版合成失败", error);
        return "";
      }
    })
  );
}, []);
```

- [x] **Step 2: 确认调用方语义**

`maskFileNames` 仍与图片顺序一一对应；无蒙版的项是空串，失败项也退化为空串（与“没有蒙版”一致，不再整批失败）。

**验收：** 多张蒙版合成总耗时接近最慢一张；单张损坏不再阻断整次生成。

---

### Task B5：MRag 历史 effect 不再依赖 activeSessionId

**Files:**
- Modify: `ui/src/pages/WorkspaceMRag/useMragHistory.ts`

**问题：** 自动打开最新会话的 effect 依赖 `activeSessionId`；而 `loadSessionDetail` / `createSession` 都会更新它，导致切会话、建会话后重复请求历史列表，晚到的列表响应还可能覆盖乐观插入的新会话。

- [x] **Step 1: 用 ref 读取当前 active id**

```ts
const activeSessionIdRef = useRef(activeSessionId);
useEffect(() => {
  activeSessionIdRef.current = activeSessionId;
}, [activeSessionId]);

useEffect(() => {
  void refreshSessions().then((nextSessions) => {
    if (!activeSessionIdRef.current && nextSessions[0]?.sessionId) {
      void loadSessionDetail(nextSessions[0].sessionId);
    }
  });
}, [refreshSessions, loadSessionDetail]);
```

`refreshSessions` / `loadSessionDetail` 只依赖 `toolBaseUrl`，effect 因此只在切换工具地址时重跑。

- [ ] **Step 2: 手动验证**

- 首次进入自动打开最新会话。
- 手动切换历史会话：Network 面板不出现重复的 `listMragSessions`。
- 新建会话后历史列表仍置顶，不被晚到响应覆盖。

**验收：** 历史列表只在工具地址变化时重新拉取；自动打开与新建行为不变。

---

## 批次 C：动画与样式

### Task C1：AnimatedOrb 去掉每帧 blur

**Files:**
- Modify: `ui/src/components/chat/AnimatedOrb.tsx`
- Modify: `ui/src/components/chat/chat-shell.css`

**问题：** `orb-hue-rotate-blur` 每帧都计算 `filter: blur(...)`；滤镜不是合成器加速属性，内部还叠 5 个圆，Loading / 运行条 / 欢迎页多处常驻。blur 值本来就是常量，没有逐帧变化的必要。

- [x] **Step 1: 拆出静态模糊层**

结构改为：外层 hue 动画 → 内层反向 hue 动画 → 静态模糊层 → 5 个圆。

```tsx
<div className="cute-orb-hue" style={{ width: size, height: size, backgroundColor: colors.bg }}>
  <div className="cute-orb-hue-inner absolute inset-0 flex items-center justify-center">
    <div className="absolute inset-0" style={{ filter: `blur(${blurAmount}px)` }}>
      {/* circle 1-5 原样 */}
    </div>
  </div>
  {/* 高光层不变 */}
</div>
```

两个动画类放进 `chat-shell.css`：

```css
.cute-orb-hue {
  animation: orb-hue-rotate 8s linear infinite;
}

.cute-orb-hue-inner {
  animation: orb-hue-rotate 6s linear infinite reverse;
}
```

`orb-hue-rotate-blur` keyframes 删除；`orb-hue-rotate` 保持不变。

- [x] **Step 2: reduced-motion**

```css
@media (prefers-reduced-motion: reduce) {
  .cute-orb-hue,
  .cute-orb-hue-inner {
    animation: none;
  }
}
```

- [ ] **Step 3: 手动验证**

- Loading、运行状态条、欢迎页三处视觉与之前一致（颜色缓慢流转、边缘模糊）。
- Performance 面板录制 5 秒：不再出现每帧 blur 的 `Paint`/`Raster` 开销。

**验收：** 动画观感不变，逐帧滤镜只剩 hue-rotate；低端设备/后台标签页 CPU 占用下降。

---

### Task C2：水波纹改用 transform

**Files:**
- Modify: `ui/src/pages/Auth/liquid-glass/liquid-glass.css`

**问题：** `width` / `height` 从 0 到 300px 的过渡每帧触发布局与重绘；`::before` 也没有 `pointer-events: none`。

- [x] **Step 1: 改 scale**

```css
.liquid-glass-scope .ripple-effect::before {
  content: "";
  position: absolute;
  top: 50%;
  left: 50%;
  width: 300px;
  height: 300px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.3);
  transform: translate(-50%, -50%) scale(0);
  transition: transform 0.6s;
  pointer-events: none;
}

.liquid-glass-scope .ripple-effect:active::before {
  transform: translate(-50%, -50%) scale(1);
}
```

- [x] **Step 2: reduced-motion**

```css
@media (prefers-reduced-motion: reduce) {
  .liquid-glass-scope .ripple-effect::before {
    transition: none;
  }
}
```

**验收：** 按下按钮的水波纹扩散效果与之前一致；过渡不再触发布局。

---

### Task C3：backdrop-filter 降级

**Files:**
- Modify: `ui/src/pages/Auth/liquid-glass/liquid-glass.css`

**问题：** 不支持 `backdrop-filter` 的浏览器/GPU 上，玻璃球只剩半透明白底，叠加在图片上时文字与图标可读性差。

- [x] **Step 1: 加 @supports 兜底**

```css
@supports not ((backdrop-filter: blur(1px)) or (-webkit-backdrop-filter: blur(1px))) {
  .liquid-glass-scope .liquid-glass-orb {
    background: rgba(255, 255, 255, 0.88);
  }

  .liquid-glass-scope .glass-effect {
    background: rgba(255, 255, 255, 0.92);
  }
}
```

> 兜底只提高不透明度，不改变支持浏览器的视觉。

**验收：** Chrome/Edge 观感不变；模拟禁用 backdrop-filter 时不再出现“看不清”的半透明块。

---

### Task C4：Geist 字体与常量解耦

**Files:**
- New: `ui/src/components/ai-elements/aiChatSurfaceClass.ts`
- Modify: `ui/src/components/ai-elements/ai-chat-surface.tsx`
- Modify: `ui/src/components/ai-elements/ai-chat-surface.css`
- Modify: `ui/src/global.css`
- Modify: `ui/src/components/GeneralInput/index.tsx`（改 import 路径）

**问题：** `GeneralInput` 只需要一个类名字符串，却从 `ai-chat-surface.tsx` 导入；该模块顶部的 `import "./ai-chat-surface.css"` 又带着整包 Geist 可变字体，导致每个使用输入框的页面都被迫加载聊天 surface 的字体与样式。`AiChatSurface` 组件目前没有任何调用方。

- [x] **Step 1: 常量独立成无副作用模块**

```ts
// aiChatSurfaceClass.ts
export const AI_CHAT_FLOATING_CLASS = "ai-chat-floating";
```

`ai-chat-surface.tsx` 改为从该模块导入并继续 re-export（避免其他潜在引用断裂），但仍保留 `import "./ai-chat-surface.css"`。

- [x] **Step 2: 字体与 floating 规则移到 global.css**

- 在 `global.css` 字体导入区加 `@import "@fontsource-variable/geist";`。
- 把 `.ai-chat-floating { font-family/color }` 规则移到 `global.css`。
- 从 `ai-chat-surface.css` 删除这两块，只保留 `.ai-chat-surface` 自身规则。

- [x] **Step 3: GeneralInput 改从常量模块导入**

```ts
import { AI_CHAT_FLOATING_CLASS } from "@/components/ai-elements/aiChatSurfaceClass";
```

- [x] **Step 4: 验证**

- Tooltip 字体与之前一致（Geist 仍在全局字体链里）。
- `pnpm build` 后确认 `ai-chat-surface.css` 不再被打进入口 chunk（或至少不含字体导入）。
- 全局字体链只包含一次 Geist。

**验收：** 输入框不再因为一个类名常量而加载整个聊天 surface 样式；视觉不变。

---

## 批次 D：数据模型复杂度

### Task D1：PPTX 表格前缀和

**Files:**
- Modify: `ui/src/lib/pptx/presentationElementModel.ts`

**问题：** `columnOffsets` / `rowOffsets` 每项都 `slice + sum`；`cellWidth` / `cellHeight` 又在嵌套循环里重复 `slice + sum`，大表格是 O(n²) 且分配大量临时数组。

- [x] **Step 1: 一次前缀和**

```ts
const columnPrefix = [0];
for (const width of node.columns) {
  columnPrefix.push(columnPrefix[columnPrefix.length - 1] + Math.max(0, width));
}
const rowPrefix = [0];
for (const row of node.rows) {
  rowPrefix.push(rowPrefix[rowPrefix.length - 1] + Math.max(0, row.height));
}

const columnOffsets = node.columns.map((_, index) => columnPrefix[index]);
const rowOffsets = node.rows.map((_, index) => rowPrefix[index]);
```

`cellWidth = columnPrefix[startColumnIndex + gridSpan] - columnPrefix[startColumnIndex]`，`cellHeight` 同理。

- [ ] **Step 2: 验证**

- 现有 PPTX 渲染相关测试通过（若有）。
- 手动打开含表格的 PPT：单元格位置、合并单元格与改动前一致。

**验收：** 表格构建从 O(n²) 降为 O(n)；输出几何不变。

---

### Task D2：MovingAvg 滑动窗口

**Files:**
- Modify: `ui/src/lib/openui/functions/data.ts`
- Test: `ui/src/lib/openui/functions/__tests__/dates-data.test.ts`

**问题：** 每行都 `values.slice(...)` 再 `reduce`，复杂度 O(n × window)，且 `window` 没有上限。

- [x] **Step 1: 单遍累加**

```ts
const averages: number[] = [];
let windowSum = 0;
for (let i = 0; i < values.length; i += 1) {
  windowSum += values[i];
  if (i >= w) windowSum -= values[i - w];
  averages.push(windowSum / Math.min(i + 1, w));
}
```

- [x] **Step 2: 测试**

- `[1,2,3,4]`、window 2 → `[1, 1.5, 2.5, 3.5]`。
- window 大于行数 → 前缀平均。
- 空数组返回空数组。

**验收：** 结果与旧实现一致；大数据量下耗时从 O(n×w) 降为 O(n)。

---

### Task D3：aggregate 的 min/max 改 reduce

**Files:**
- Modify: `ui/src/lib/openui/functions/shared.ts`
- Test: 现有 openui `__tests__` 通过

**问题：** `Math.min(...values)` / `Math.max(...values)` 把整个数组摊开成参数，超大行集会 `RangeError`。

- [x] **Step 1: 扫描求值**

```ts
case "min":
  return values.reduce((a, b) => Math.min(a, b));
case "max":
  return values.reduce((a, b) => Math.max(a, b));
```

**验收：** 大数据量不再抛错；`min`/`max` 结果不变。

---

### Task D4：时间线时长估算单遍

**Files:**
- Modify: `ui/src/components/Dialogue/agentProcessModel.ts`

**问题：** `estimateDurations` 对每个 step 都 `steps.slice(index + 1).find(...)`，O(n²) 且每次分配子数组；该函数在流式期间每帧执行。

- [x] **Step 1: 反向单遍记录下一个 startedAt**

```ts
function estimateDurations(steps, options) {
  const nextStartedAt: Array<number | undefined> = new Array(steps.length);
  let next: number | undefined;
  for (let index = steps.length - 1; index >= 0; index -= 1) {
    nextStartedAt[index] = next;
    if (steps[index].startedAtMs != null) {
      next = steps[index].startedAtMs;
    }
  }
  return steps.map((step, index) =>
    resolveSingleToolDuration(step, nextStartedAt[index], options)
  );
}
```

- [x] 现有时间线模型测试保持通过；新增一个 fixture 断言各 step 的 duration 与旧实现一致。

**验收：** 步骤多时每帧不再做 O(n²) 扫描；时长显示不变。

---

### Task D5：工具卡动画去重表低水位淘汰

**Files:**
- Modify: `ui/src/components/Dialogue/tools/useToolEntranceAnimation.ts`

**问题：** 表达到 800 条后每条新记录都触发一次全量 `entries → sort → slice`；下次记录又刚好超 1 条，再次全量排序，长会话里持续付费。

- [x] **Step 1: 一次多淘汰一些**

```ts
const MAX_TOOL_ENTRANCE_ANIMATION_KEYS = 800;
const TOOL_ENTRANCE_ANIMATION_PRUNE_TARGET = 600;

function pruneToolEntranceAnimationKeys() {
  if (toolEntranceAnimationKeys.size <= MAX_TOOL_ENTRANCE_ANIMATION_KEYS) {
    return;
  }
  const removeCount =
    toolEntranceAnimationKeys.size - TOOL_ENTRANCE_ANIMATION_PRUNE_TARGET;
  const staleKeys = Array.from(toolEntranceAnimationKeys.entries())
    .sort(([, left], [, right]) => left - right)
    .slice(0, removeCount)
    .map(([key]) => key);
  for (const key of staleKeys) {
    toolEntranceAnimationKeys.delete(key);
  }
}
```

- [ ] **Step 2: 验证**

- 连续记录 900 个 key：只在 801 时排序一次，后续 99 次不再排序（可用临时日志/断点确认，或导出 prune 计数用于测试）。
- 工具卡进场动画仍只播放一次；历史重放不闪。

**验收：** 长会话里排序次数从“每次挂载”降为“每 200 条一次”。

---

### Task D6：GenUiModel3D 拆分场景参数与展示参数

**Files:**
- Modify: `ui/src/components/genui/GenUiModel3D.tsx`

**问题：** `options` 同时包含 `background`/`wireframe`（场景）与 `caption`/`height`/`autoRotate`/`rotateSpeed`（展示/控制），而 effect 依赖整个 `options`。改标题或高度也会销毁场景、重建 renderer、重新下载 GLB。

- [x] **Step 1: 拆成三组**

```ts
const sceneOptions = useMemo(
  () => ({
    background: parseBackground(background),
    wireframe: Boolean(wireframe),
  }),
  [background, wireframe]
);

const controlOptions = useMemo(
  () => ({
    autoRotate: autoRotate !== false,
    rotateSpeed: parseNumber(rotateSpeed, 1, 0, 3),
  }),
  [autoRotate, rotateSpeed]
);
const controlOptionsRef = useRef(controlOptions);
controlOptionsRef.current = controlOptions;

const heightPx = useMemo(() => parseHeight(height), [height]);
const captionText = typeof caption === "string" ? caption : "";
```

- [x] **Step 2: effect 只依赖场景参数**

```ts
useEffect(() => {
  // 初始化时使用 sceneOptions.background / wireframe
  // controls 初始值读取 controlOptionsRef.current
}, [modelUrl, sceneOptions]);
```

- [x] **Step 3: 控制器参数变化时增量更新**

```ts
useEffect(() => {
  const controls = controlsRef.current;
  if (!controls) return;
  controls.autoRotate = controlOptions.autoRotate;
  controls.autoRotateSpeed = controlOptions.rotateSpeed * 2;
}, [controlOptions]);
```

`controlsRef.current` 在 effect 初始化成功后赋值，cleanup 时置空。

- [x] **Step 4: 渲染只用 heightPx / captionText**

样式与 aria-label 改用拆分后的值；`options.height` / `options.caption` 不再存在。

- [ ] **Step 5: 手动验证**

- 改 `caption` / `height` 时模型不重新加载（Network 无 GLB 请求），镜头不重置。
- 改 `autoRotate` / `rotateSpeed` 立即生效，不重建场景。
- 改 `background` / `wireframe` 仍按预期重建。

**验收：** 展示参数变化不再触发 WebGL 场景重建与 GLB 重新下载。

---

## 验证计划

### 自动化

```bash
cd ui
pnpm exec vitest run src/utils/jsonStreamField.test.ts \
  src/hooks \
  src/lib/shikiTokens.test.ts \
  src/lib/openui \
  src/lib/pptx \
  src/components/Dialogue/tools \
  src/pages/WorkspaceImageGeneration \
  src/components/ai-elements/prompt-input
pnpm exec tsc --noEmit
pnpm build
pnpm test
```

- 新增纯函数测试全绿。
- 现有测试基线：`pnpm test` 目前有 2 个与本轮无关的失败（GeneralInput 思考按钮、WorkspaceMRag 默认地址）；不允许新增失败。

### 手动场景

1. **流式参数**：让模型生成大段 `write` 内容，观察预览滚动与输入响应；Performance 面板确认无每帧多次 `JSON.parse`。
2. **长回答追字**：发送长回复，确认显示不再长时间落后，结束时不突兀跳变。
3. **输入框**：连续打字时 Profiler 中附件 chips/工具条不重渲染；上传、删除、清空正常。
4. **思考块**：长思考流式时折叠/展开，内容正确、无卡顿。
5. **批量生图**：一次选 5 张图，Network 面板最多 2 个请求同时在飞；部分失败仍回显其余结果。
6. **MRag 历史**：切换会话不重复请求列表；新建会话置顶不被覆盖。
7. **动画**：Loading / 运行条 / 欢迎页 orb 观感一致；录制时逐帧 Paint 开销下降；登录页水波纹正常。
8. **字体**：Tooltip 字体仍为 Geist；构建产物中入口不再包含 `ai-chat-surface.css`。
9. **表格**：打开含大表格的 PPT，单元格位置/合并单元格正确。
10. **3D**：改 caption/height 不重新下载 GLB；改 background/wireframe 正常重建。

### 回归清单

- [ ] 工具卡 diff 数字、折叠/展开、参数流预览正常。
- [ ] 流式终答、思考块、SubAgent 消息渲染正常。
- [ ] 批量生图、图片编辑器蒙版合成正常。
- [ ] MRag 历史、会话切换、新建会话正常。
- [ ] 登录页、欢迎页、Loading 动效与深色/浅色主题正常。
- [ ] 3D 模型光照/材质/控制正常。

## 风险与回滚

| 风险 | 说明 | 缓解 |
|------|------|------|
| 流式扫描语义变化 | 完整 JSON 但字段非 string 时不再走扫描 | 现有 6 个 `jsonStreamField` 用例覆盖；新增非 string 用例 |
| 追字跳变阈值 | 2000 字可能造成一次明显跳变 | 阈值可调；先按 2000 试，长回答实测再微调 |
| 并发池改变时序 | 生图完成顺序变化 | 结果按 index 回填，UI 顺序不变 |
| 蒙版失败静默 | 单张失败退化为空串 | 控制台记录错误；与“无蒙版”行为一致 |
| 动画结构变化 | AnimatedOrb 多一层 DOM | 视觉对比三处挂载点；保动画观感 |
| 字体迁移 | Geist 改由 global.css 加载 | Tooltip 字体检查；构建产物确认 |
| `Int32Array` 上限 | 差值超过 2^31 溢出 | 差异行数上限 `MAX_DIFF_ROWS` 远小于该值 |
| 3D ref 更新时机 | init 完成前参数变化 | 初始化读取最新 ref；增量 effect 兜底 |

回滚粒度：每个 Task 独立 commit；出现行为回归只回滚对应 Task。

## 执行顺序与预估

| 批次 | 内容 | 预估 |
|------|------|------|
| A | 流式与交互热路径 5 项 | 1 天 |
| B | Diff、高亮与网络资源 5 项 | 1 天 |
| C | 动画与样式 4 项 | 0.5 天 |
| D | 数据模型 6 项 | 1 天 |
| 验证 | 自动化 + 手动场景 | 0.5 天 |

建议按 A → B → C → D 推进；A 批收益最直接，B 批需要重点验证部分失败与顺序，C 批需要视觉确认。

## 完成标准

- [x] 20 项全部处理。
- [x] 新增/更新测试全绿；现有测试无新增失败。
- [x] `tsc --noEmit`、`pnpm build` 通过。
- [ ] 手动场景 1-10 通过。
- [ ] 无视觉/交互回归，无新增依赖。
