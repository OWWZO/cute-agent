# UI 性能问题修复计划（OCR Review 2026-10-28）

> 2026-12-22 王确认免验收，直接归档。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 修复 Open Code Review（ui 会话 `27df2d27`）中已核实的 22 条性能问题，重点是流式输出热路径、资源释放、网络请求取消和大列表滚动；不改变现有视觉、交互和业务行为。

**Architecture:** 按四批推进：① 流式渲染热路径（memo 化重复派生数据）；② 资源释放与网络取消（Three.js 纹理、AbortController）；③ 大列表与滚动（缓存页偏移 + 二分查找）；④ 低风险/潜伏问题。优先复用现有工具与模式，不引入新依赖，不为一次性逻辑造抽象。每项改动都有明确的失败场景和验证方式；能抽成纯函数的先抽纯函数并补 Vitest。

**Tech Stack:** React 19、TypeScript 5.7、Vite 6、Vitest 4、ahooks、Three.js、@extend-ai/react-xlsx、react-pdf

---

## 背景

- 审查来源：`~/.opencodereview/sessions/D_Java Code-ai-agent-Cute-agent-ui/27df2d27-6254-45bf-920b-998b91176566.jsonl`
- 性能类发现共 93 条（4 high / 53 medium / 36 low），本计划覆盖前 30 条中已核实有效的部分。
- 前置修复（本轮之前已完成）：API 配置移除、拖拽 resize 事件逐帧触发、图片编辑器画布同步、workspaceResize 事件判断、图表 findColumn 崩溃、order 误判、setState updater 副作用、useTypeWriter options 依赖。本计划不重复处理。

## 范围

### 本计划修复（22 项）

| # | 位置 | 问题 | 批次 |
|---|------|------|------|
| 1 | `src/components/genui/GenUiModel3D.tsx:279` | 材质纹理未释放，GPU 内存泄漏 | B |
| 2 | `src/components/ActionPanel/MarkdownRenderer.tsx:232` | 每块每帧重新拼接链接定义 | A |
| 3 | `src/components/ActionPanel/useMsgTypes.ts:106-108` | resolver 重复执行 + 重复 JSON.stringify | A |
| 4 | `src/components/Dialogue/tools/EditToolCall.tsx:86,105` | JSON.parse 与 LCS diff 未 memo | A |
| 5 | `src/components/Dialogue/tools/ToolArgStreamPreview.tsx:36-39` | 每帧同步读写 scroll 强制回流 | A |
| 6 | `src/components/ActionPanel/ActionPanel.tsx:494` | context value 每渲染重建 | A |
| 7 | `src/components/ActionPanel/TableRenderer.tsx:78,88` | 无 Abort；CSV 主线程转换早于大小检查 | B |
| 8 | `PdfRenderer.tsx:69` / `FileRenderer.tsx:87` / `SvgFileRenderer.tsx:76` | fetch 无取消 | B |
| 9 | `src/components/ActionPanel/PdfViewer.tsx:560` | 每次 scroll 全页 getBoundingClientRect | C |
| 10 | `src/components/Dialogue/tools/LightweightDiffPreview.tsx:44` | 每帧重新解析最多 800 行 | A |
| 11 | `src/components/Dialogue/tools/ToolOutputBlock.tsx:51` | 错误早退前仍 JSON.parse 大输出 | A |
| 12 | `ChatView/planComposerModel.ts:216` / `hitlDockModel.ts:201` | 每渲染多次 flatten 任务树 | D |
| 13 | `src/hooks/TypeWriterCore.ts:24` | 延迟可能取整到 0 形成忙循环（潜伏） | E |
| 14 | `src/assets/styles/RelayIcon.css:4` | 缺 `font-display` | E |
| 15 | `src/components/ActionPanel/SourceCodeView.tsx:42,130` | 字节/字符混用 | E |
| 16 | `src/components/ActionPanel/WordRenderer.tsx:355` | `legacyDoc` 在 refreshDeps 但请求不用 | E |
| 17 | `src/components/ActionPanel/codeViewer/CodeViewer.tsx:244` | gutter effect 缺 `file.cacheKey` 依赖 | E |
| 18 | `src/components/Dialogue/tools/GenericToolCall.tsx:170` | fallback JSON stringify 未 memo、未防异常 | E |
| 19 | `src/components/Dialogue/tools/QueuedSummaryContent.tsx:169` | `trailingText` 作为 effect 依赖 | E |
| 20 | `src/components/ActionPanel/LegacyDocCanvas.tsx:131` | 滚动条导致 fit 振荡 | E |
| 21 | `src/hooks/useTypeWriter.ts` 调用方 | 当前无调用方；只做 13 的防御 | E |
| 22 | `src/components/ChatView/useWorkspacePanels.ts:81` | 程序化 layout 仍会发一次 START | 暂不修（记录） |

### 明确不修

- **`VirtualizedTurnList.tsx:138` getItemKey**：误报。实际调用方传的是 `useMemoizedFn` 包过的 `getTurnKey`（`ChatView/index.tsx:1615`），引用稳定，不会每帧重建回调链。
- **`MermaidBlock.tsx:41` children 依赖**：大概率误报。当前两个调用点传的是 mermaid 源码字符串，`Object.is` 按值比较；只有 `children` 变成元素/数组时才成立。若未来接入非字符串 children，再改为按文本 memo。
- **`HTMLRenderer.tsx:208` srcDoc 流式分支**：当前所有调用方都走 `htmlUrl`，`htmlContent` 没有调用点，属休眠路径；等真正接入流式 srcDoc 再处理。
- **`useWorkspacePanels.ts:81` 程序化 START**：上一轮已消除每帧 END/重复 START，剩余一次程序化触发没有可见影响，暂不折腾。

## 全局约束

1. 只改性能相关代码；不重构相邻逻辑，不调整视觉 token/动效参数。
2. 不新增依赖；能用现有工具（`useMemo`、`useRef`、`AbortController`、`requestAnimationFrame`）就不引入库。
3. 所有 React 更新保持 StrictMode 安全：不在 state updater 里做副作用。
4. 能抽纯函数的地方先抽纯函数并补 Vitest；DOM/流式行为用 `pnpm build` + 手动场景验证。
5. 每完成一个 Task 跑一次定向测试；全部完成后跑 `pnpm test`、`pnpm exec tsc --noEmit`、`pnpm build`。
6. 不修改 OCR 会话文件；本计划只改源码和测试。

## 文件结构

| 文件 | 动作 | 说明 |
|------|------|------|
| `ui/src/components/ActionPanel/MarkdownRenderer.tsx` | 修改 | 缓存每块最终内容 |
| `ui/src/components/ActionPanel/useMsgTypes.ts` | 修改 | resolver 只跑一次 |
| `ui/src/utils/chat/toolCalls.ts` | 修改 | `resolveTaskToolResultText` 支持复用已解析结果 |
| `ui/src/components/Dialogue/tools/EditToolCall.tsx` | 修改 | memo `inputJson` / `diffStats` |
| `ui/src/components/Dialogue/tools/ToolArgStreamPreview.tsx` | 修改 | rAF 合并滚动读写 |
| `ui/src/components/ActionPanel/ActionPanel.tsx` | 修改 | memo context value |
| `ui/src/components/Dialogue/tools/LightweightDiffPreview.tsx` | 修改 | 缓存解析行 |
| `ui/src/components/Dialogue/tools/ToolOutputBlock.tsx` | 修改 | 错误分支跳过解析 |
| `ui/src/components/genui/GenUiModel3D.tsx` | 修改 | 释放材质纹理 |
| `ui/src/components/genui/disposeThreeMaterialTextures.ts` | 新建 | 可测试的纹理释放工具 |
| `ui/src/components/ActionPanel/TableRenderer.tsx` | 修改 | Abort + 下载前大小检查 |
| `ui/src/components/ActionPanel/PdfRenderer.tsx` | 修改 | Abort |
| `ui/src/components/ActionPanel/FileRenderer.tsx` | 修改 | Abort |
| `ui/src/components/ActionPanel/SvgFileRenderer.tsx` | 修改 | Abort |
| `ui/src/components/ActionPanel/useAbortableRequest.ts` | 新建（可选） | 复用 3 处以上的 Abort 控制器模式 |
| `ui/src/components/ActionPanel/PdfViewer.tsx` | 修改 | 缓存页偏移 + 二分查找 |
| `ui/src/components/ChatView/planComposerModel.ts` | 修改 | flatten 一次 |
| `ui/src/components/ChatView/hitlDockModel.ts` | 修改 | flatten 一次 |
| `ui/src/hooks/TypeWriterCore.ts` | 修改 | 校验间隔、最小 1ms |
| `ui/src/assets/styles/RelayIcon.css` | 修改 | `font-display: swap` |
| `ui/src/components/ActionPanel/SourceCodeView.tsx` | 修改 | 按字节估算/截断 |
| `ui/src/components/ActionPanel/WordRenderer.tsx` | 修改 | 移除无效依赖 |
| `ui/src/components/ActionPanel/codeViewer/CodeViewer.tsx` | 修改 | 补 cacheKey 依赖 |
| `ui/src/components/Dialogue/tools/GenericToolCall.tsx` | 修改 | memo + 安全 stringify |
| `ui/src/components/Dialogue/tools/QueuedSummaryContent.tsx` | 修改 | 移除 ReactNode 依赖 |
| `ui/src/components/ActionPanel/LegacyDocCanvas.tsx` | 修改 | 稳定滚动条占位 |
| `ui/src/components/ChatView/useWorkspacePanels.ts` | 只记录 | 暂不改 |

---

## 批次 A：流式渲染热路径

### Task A1：Markdown 块链接定义只拼一次

**Files:**
- Modify: `ui/src/components/ActionPanel/MarkdownRenderer.tsx`
- Test: `ui/src/components/ActionPanel/markdownBlocks.test.ts`（新建，测纯函数）

**问题：** `blocks.map` 内联调用 `withLinkDefinitions(block, linkDefs)`，每次父组件渲染都会为每个块重新分配字符串；流式输出时父组件每帧重渲染，长回复变成 O(块数 × 长度) 的重复拼接，抵消了 `MarkdownBlock` 的 memo。

- [x] **Step 1: 抽出纯函数**

把“块 + 定义 → 最终内容”抽成可测试函数（放在同文件或 `markdownBlocks.ts`）：

```ts
export function buildMarkdownBlockContents(
  blocks: string[],
  linkDefs: string
): string[] {
  return blocks.map((block) => withLinkDefinitions(block, linkDefs));
}
```

- [x] **Step 2: 组件内 memo**

```ts
const blockContents = useMemo(
  () => buildMarkdownBlockContents(blocks, linkDefs),
  [blocks, linkDefs]
);
```

渲染改为 `content={blockContents[index]}`。

- [x] **Step 3: 测试**

- 空定义：输出与输入块一致。
- 有 `[ref]: url`：每个块都包含定义段。
- 同样的 `(blocks, linkDefs)` 两次调用输出内容一致（不要求数组引用相同，纯函数层只验证内容）。

**验收：** 流式长回复时，已落定块不再参与字符串重拼；`MarkdownBlock` 的 memo 能正常命中。现有 Markdown 渲染无视觉变化。

---

### Task A2：useMsgTypes 只解析一次工具结果

**Files:**
- Modify: `ui/src/components/ActionPanel/useMsgTypes.ts`
- Modify: `ui/src/utils/chat/toolCalls.ts`
- Test: `ui/src/utils/chat.toolCalls.test.ts`（新建或并入现有 chat 测试）

**问题：** `useMsgTypes` 同时调用 `resolveTaskResultMap`、`resolveTaskToolResult`、`resolveTaskToolResultText`；后者内部又调用一次 `resolveTaskToolResult`。`resolveTaskToolResult` 在 `toolResult` 是对象时会 `JSON.stringify`，大结果在流式每帧重复序列化。

- [x] **Step 1: 允许复用已解析结果**

把 `resolveTaskToolResultText` 改为可选接收已解析结果：

```ts
export function resolveTaskToolResultText(
  task,
  result: ResolvedToolResult | undefined = resolveTaskToolResult(task)
) {
  // 其余逻辑不变，使用传入的 result
}
```

保持现有调用方不传第二参数时行为不变。

- [x] **Step 2: useMsgTypes 只调用一次**

```ts
const toolResult = resolveTaskToolResult(taskItem);
const toolResultText = resolveTaskToolResultText(taskItem, toolResult);
```

`resolveTaskResultMap` 保留（它读的是 resultMap 层，不是 toolResult）。

- [x] **Step 3: 测试**

- 同一 fixture 下，`resolveTaskToolResultText(task)` 与 `resolveTaskToolResultText(task, resolveTaskToolResult(task))` 输出一致。
- 嵌套 `resultMap.resultMap.toolResult` 仍能被读到。
- 非对象/空 task 不抛异常。

**验收：** 流式时每个 taskItem 只跑一次 toolResult 解析；`useMsgTypes` 返回结构不变。

---

### Task A3：EditToolCall 缓存 JSON 与 diff 统计

**Files:**
- Modify: `ui/src/components/Dialogue/tools/EditToolCall.tsx`

**问题：** `parseToolJson(arg)` 在每次渲染都执行；`editDiffStats`（内部 LCS）也没有 memo。参数流或父组件重渲染时会重复解析和算 diff。

- [x] **Step 1: memo inputJson**

```ts
const inputJson = useMemo(() => parseToolJson(arg), [arg]);
```

- [x] **Step 2: memo diffStats**

```ts
const diffStats = useMemo(
  () => (showArgStream || isError ? null : editDiffStats(name, arg, backendPatch)),
  [showArgStream, isError, name, arg, backendPatch]
);
```

- [x] **Step 3: 检查依赖**

`fileSummaries`/`totalStats` 已有 memo，保持不变；确认新增 memo 的依赖完整，避免拿到旧 diff。

**验收：** 参数流期间不再每帧解析 JSON/算 LCS；工具卡内容与改动前一致。现有 `toolDiff.test.ts` / `EditInlineDiffContent.test.tsx` 通过。

---

### Task A4：ToolArgStreamPreview 用 rAF 合并滚动

**Files:**
- Modify: `ui/src/components/Dialogue/tools/ToolArgStreamPreview.tsx`

**问题：** effect 依赖 `displayed`，流式期间约每秒几十次同步读 `scrollHeight/clientHeight` 再写 `scrollTop`，每帧强制布局回流。

- [x] **Step 1: 用 rAF 延迟读写**

```ts
const autoScrollFrameRef = useRef(0);

useEffect(() => {
  if (!streaming) return;
  cancelAnimationFrame(autoScrollFrameRef.current);
  autoScrollFrameRef.current = requestAnimationFrame(() => {
    const el = scrollerRef.current;
    if (!el) return;
    const distance = el.scrollHeight - el.scrollTop - el.clientHeight;
    if (distance < AUTO_SCROLL_BOTTOM_THRESHOLD_PX) {
      el.scrollTop = el.scrollHeight;
    }
  });
  return () => cancelAnimationFrame(autoScrollFrameRef.current);
}, [displayed, streaming]);
```

- [x] **Step 2: 常量化阈值**

新增 `const AUTO_SCROLL_BOTTOM_THRESHOLD_PX = 160;`，替换魔法数字。

**验收：** 流式长参数时滚动仍自动跟随，但每帧最多一次布局读写；无视觉跳动。

---

### Task A5：ActionPanel context value memo

**Files:**
- Modify: `ui/src/components/ActionPanel/ActionPanel.tsx`

**问题：** `PanelProvider value={{ wrapRef: ref, scrollToBottom }}` 每次渲染新建对象；流式时 ActionPanel 每帧重渲染，所有消费者跟着重渲染。

- [x] **Step 1: memo value**

```ts
const panelContextValue = useMemo(
  () => ({ wrapRef: ref, scrollToBottom }),
  [ref, scrollToBottom]
);
```

`ref` 是 `useRef` 返回的稳定对象，`scrollToBottom` 是 `useMemoizedFn`，依赖实际稳定。

- [x] **Step 2: 替换 JSX**

`<PanelProvider value={panelContextValue}>`。

**验收：** 流式时消费者不再因 context value 新建而重渲染；面板滚动行为不变。

---

### Task A6：LightweightDiffPreview 缓存解析行

**Files:**
- Modify: `ui/src/components/Dialogue/tools/LightweightDiffPreview.tsx`
- Test: `ui/src/components/Dialogue/tools/lightweightDiffRows.test.ts`（新建，测纯函数）

**问题：** 渲染时对每行执行 `parseTruncatedMarkerOmittedLineCount` + `getLightweightDiffLineParts`；最多 800 行，且上游每帧传新 `renderLineContent` 导致组件重渲染。

- [x] **Step 1: 抽纯函数**

```ts
export type ParsedLightweightDiffRow =
  | { kind: "omitted"; omittedLineCount: number }
  | { kind: "line"; parts: ReturnType<typeof getLightweightDiffLineParts> };

export function parseLightweightDiffRows(lines: string[]): ParsedLightweightDiffRow[] { ... }
```

- [x] **Step 2: memo 后渲染**

```ts
const rows = useMemo(() => parseLightweightDiffRows(lines), [lines]);
```

渲染改为遍历 `rows`，不再在 JSX 里解析。

- [x] **Step 3: 测试**

- 普通行、`+/-` 行、省略标记行的解析结果。
- 800 行 fixture 只解析一次（纯函数测试验证输出长度与内容）。

**验收：** 行内容与改动前一致；组件重渲染时不再重复 regex/分配。

---

### Task A7：ToolOutputBlock 错误分支跳过 JSON 解析

**Files:**
- Modify: `ui/src/components/Dialogue/tools/ToolOutputBlock.tsx`

**问题：** `jsonOutput` 的 `useMemo` 在任何早退之前执行；当 `trimmedError` 命中时，`JSON.parse(windowed.text)` 仍会跑一次，大错误 payload 每帧浪费。

- [x] **Step 1: 条件解析**

```ts
const jsonOutput = useMemo(
  () => (trimmedError ? null : parseToolJson(windowed.text)),
  [trimmedError, windowed.text]
);
```

- [x] **Step 2: 确认下游**

`jsonOutput` 只在非错误分支使用；如果类型不接受 null，补一个局部判断，不改渲染逻辑。

**验收：** 错误卡片不再解析 JSON；正常输出卡片行为不变。

---

## 批次 B：资源释放与网络取消

### Task B1：释放 Three.js 材质纹理

**Files:**
- Modify: `ui/src/components/genui/GenUiModel3D.tsx`
- New: `ui/src/components/genui/disposeThreeMaterialTextures.ts`
- Test: `ui/src/components/genui/disposeThreeMaterialTextures.test.ts`

**问题：** `Material.dispose()` 不释放 `map`、`normalMap`、`roughnessMap` 等纹理；GLTF 模型通常带多张贴图，卸载/重跑 effect 后 GPU 纹理仍被占用。

- [x] **Step 1: 新建释放工具**

```ts
const TEXTURE_SLOTS = [
  "map", "normalMap", "roughnessMap", "metalnessMap", "emissiveMap",
  "aoMap", "alphaMap", "bumpMap", "displacementMap", "envMap",
  "clearcoatMap", "clearcoatNormalMap", "clearcoatRoughnessMap",
  "sheenColorMap", "sheenRoughnessMap", "specularMap",
  "specularColorMap", "specularIntensityMap", "iridescenceMap",
  "iridescenceThicknessMap", "transmissionMap", "thicknessMap",
  "anisotropyMap",
] as const;

export function disposeMaterialTextures(
  material: { [key: string]: unknown } | null | undefined,
  disposed: Set<{ dispose?: () => void }> = new Set()
) {
  if (!material) return;
  for (const slot of TEXTURE_SLOTS) {
    const texture = material[slot] as { dispose?: () => void } | null | undefined;
    if (!texture || disposed.has(texture)) continue;
    disposed.add(texture);
    texture.dispose?.();
  }
}
```

- [x] **Step 2: 在 cleanup 中调用**

`modelRoot.traverse` 里对每个材质调用 `disposeMaterialTextures`，跨材质共享同一个 `Set`，避免同一纹理重复 dispose；材质本身仍保留 `dispose()`。

- [x] **Step 3: 测试**

- 单材质 `map`/`normalMap` 各调用一次 `dispose`。
- 两个材质共享同一纹理时只调用一次。
- 空槽位、null 材质不抛异常。

**验收：** 反复进入/退出 3D 卡片不再累积 GPU 纹理；场景渲染无变化。

---

### Task B2：TableRenderer 取消请求 + 下载前大小检查

**Files:**
- Modify: `ui/src/components/ActionPanel/TableRenderer.tsx`
- Test: `ui/src/components/ActionPanel/tableFileSize.test.ts`（新建，测纯函数）

**问题：** 1）`fetch` 没有 `AbortController`，切换文件/卸载后旧请求继续下载；2）CSV 先在主线程 `xlsx.read + write`，之后才由 `XlsxViewer` 的 `maxFileSizeBytes` 拒绝，大 CSV 会先卡死页面。

- [x] **Step 1: 统一大小常量**

```ts
export const TABLE_MAX_FILE_SIZE_BYTES = 25 * 1024 * 1024; // 与 react-xlsx 默认值一致
```

传给 `XlsxViewer` 的 `maxFileSizeBytes`，避免库默认值变化后前后不一致。

- [x] **Step 2: 下载前检查**

在 `fetch` 之后、读取 body 之前：

```ts
const contentLength = Number(response.headers.get("Content-Length") ?? "");
if (Number.isFinite(contentLength) && contentLength > TABLE_MAX_FILE_SIZE_BYTES) {
  throw new TableFileTooLargeError(contentLength);
}
```

CSV 分支在 `xlsx.read` 之前：

```ts
const text = await response.text();
const textBytes = new TextEncoder().encode(text).length;
if (textBytes > TABLE_MAX_FILE_SIZE_BYTES) {
  throw new TableFileTooLargeError(textBytes);
}
```

- [x] **Step 3: 错误态复用**

渲染层识别 `TableFileTooLargeError`，显示现有的“文件过大”提示，不再进入 `XlsxViewer` 的转换路径。

- [x] **Step 4: AbortController**

在 service 函数开头 abort 上一个 controller，创建新的并传入 `fetch`；组件卸载时 abort。`AbortError` 不转成用户可见错误（参考 `querySSE.ts` 的判断）。

- [x] **Step 5: 测试**

- `isTableFileTooLarge(25MB + 1)` 为 true，`25MB` 为 false。
- `estimateUtf8Bytes` 对 ASCII/CJK/emoji 的估算不低估。
- 纯函数测试不依赖 DOM。

**验收：** 大 CSV 在转换前直接显示“文件过大”；快速切换文件时旧请求被取消；正常表格预览不变。

---

### Task B3：三个预览器统一取消 fetch

**Files:**
- Modify: `ui/src/components/ActionPanel/PdfRenderer.tsx`
- Modify: `ui/src/components/ActionPanel/FileRenderer.tsx`
- Modify: `ui/src/components/ActionPanel/SvgFileRenderer.tsx`
- New（可选，3 处以上才提取）: `ui/src/components/ActionPanel/useAbortableRequest.ts`

**问题：** 三个 `useRequest` 的 service 都用裸 `fetch`；URL 变化或卸载后旧请求继续下载，多份大文件并行占用带宽/内存。

- [x] **Step 1: 选择实现方式**

先按同一模式在三处内联实现；如果重复超过 15 行，再提取 `useAbortableRequest`（返回 `renewSignal()` + 卸载清理）。不为了 DRY 引入复杂封装。

内联模式：

```ts
const abortRef = useRef<AbortController | null>(null);

const request = async () => {
  abortRef.current?.abort();
  const controller = new AbortController();
  abortRef.current = controller;
  const response = await fetch(url, { signal: controller.signal });
  ...
};

useEffect(() => () => abortRef.current?.abort(), []);
```

- [x] **Step 2: AbortError 处理**

复用现有的 AbortError 判断（`DOMException`/`Error` 且 `name === "AbortError"`），不要 toast 报错；ahooks 的 run-count 守卫会忽略过期结果。

- [x] **Step 3: 测试**

无 jsdom，做手动验证：快速切换不同 PDF/SVG/文本文件，Network 面板确认旧请求变为 canceled；页面不闪错误。

**验收：** 切换文件后旧下载被取消；正常预览、错误提示不变。

---

## 批次 C：大列表与滚动

### Task C1：PdfViewer 缓存页偏移，滚动不再 O(n) 读布局

**Files:**
- Modify: `ui/src/components/ActionPanel/PdfViewer.tsx`
- Test: `ui/src/components/ActionPanel/pdfPageOffsets.test.ts`（新建，测纯函数）

**问题：** `syncCurrentPage` 在每次 scroll 时遍历全部页 slot，对每页 `getBoundingClientRect()`；几百上千页时每帧 O(n) 布局读取，明显卡顿。

- [x] **Step 1: 缓存页偏移**

```ts
const pageOffsetsRef = useRef<number[]>([]);

const measurePageOffsets = useCallback(() => {
  const container = scrollEl;
  if (!container) return;
  const containerTop = container.getBoundingClientRect().top;
  const offsets: number[] = [];
  slotElementsRef.current.forEach((element, pageNumber) => {
    offsets[pageNumber] = element.getBoundingClientRect().top - containerTop + container.scrollTop;
  });
  pageOffsetsRef.current = offsets;
}, [scrollEl]);
```

在 `committedScale`、`pageSizes`、`numPages`、容器尺寸变化后，用 rAF 重算一次。

- [x] **Step 2: 纯函数二分查找**

```ts
export function findCurrentPageByOffsets(
  offsets: number[],
  targetTop: number
): number { ... }
```

`syncCurrentPage` 改为：

```ts
const target = container.scrollTop + 24;
const page = findCurrentPageByOffsets(pageOffsetsRef.current, target);
setCurrentPage((current) => (current === page ? current : page));
```

- [x] **Step 3: 滚动节流**

scroll 监听里用 rAF 合并多次事件，最多每帧算一次；卸载取消。

- [x] **Step 4: 测试**

- 偏移 `[0, 800, 1600]`，target `0/500/799/800/1500/2000` 的返回值。
- 空数组/单页边界。
- 目标小于第一页偏移时返回 1。

**验收：** 1000 页 PDF 滚动时不再每 tick 读 1000 次布局；当前页高亮与跳页行为不变。

---

## 批次 D：会话任务树 flatten

### Task D1：planComposerModel 与 hitlDockModel 只 flatten 一次

**Files:**
- Modify: `ui/src/components/ChatView/planComposerModel.ts`
- Modify: `ui/src/components/ChatView/hitlDockModel.ts`
- Test: 现有 `planComposerModel.test.ts` / `hitlDockModel.test.ts` 保持通过，另加等价性用例

**问题：** `findLatestPlanApproval`、`findLatestPendingPlanApproval` 各自 `flattenTasks`；`resolveHitlDockSlot` 的三个 finder 各自 `flattenCandidateTasks`。大对话 + 流式渲染时重复遍历整棵任务树。

- [x] **Step 1: 增加可复用的 flatten 结果入口**

保持现有导出签名不变，新增内部/可选参数版本：

```ts
export function findLatestPendingPlanApproval(
  chat?: CHAT.ChatItem,
  taskList?: CHAT.Task[],
  tasks: CHAT.Task[] = flattenTasks(chat, taskList)
) { ... }
```

`resolveHitlDockSlot` 与 `buildComposerPlanModel` 先 flatten 一次，再把 `tasks` 传给各 finder。

- [x] **Step 2: 单次 pick**

`buildComposerPlanModel` 对同一个 approval task 的 `pickPlanApprovalFields` 结果只算一次，后续复用。

- [x] **Step 3: 测试**

- 现有测试不改断言，全部通过。
- 新增：同一 fixture 下 `findLatest...(...)` 与显式传入 `flattenTasks(...)` 的结果一致。
- 新增：`buildComposerPlanModel` 在“有 pending approval / 只有历史 approval / 无 approval”三种场景输出不变。

**验收：** 每次渲染的 flatten 次数从 2-3 次降到 1 次；Dock 槽位与计划卡展示逻辑不变。

---

## 批次 E：低风险与潜伏问题

### Task E1：TypeWriterCore 防御 0ms 忙循环

**Files:**
- Modify: `ui/src/hooks/TypeWriterCore.ts`
- Test: `ui/src/hooks/TypeWriterCore.test.ts`（新建）

**问题：** `maxStepSeconds` 未校验，`toFixed(0)` 可能把延迟取整到 0；队列很长时形成 0ms 递归 `setTimeout`，页面卡死。当前 `useTypeWriter` 没有调用方，属潜伏问题。

- [x] **Step 1: 构造器校验**

```ts
if (Number.isFinite(maxStepSeconds) && maxStepSeconds > 0) {
  this.maxStepSeconds = maxStepSeconds;
}
```

- [x] **Step 2: 最小延迟 1ms**

```ts
return Math.max(1, Math.round(Math.min(speedQueueNum, this.maxStepSeconds)));
```

- [x] **Step 3: 测试**

- `maxStepSeconds: 0 / -1 / NaN` 时使用默认 50。
- 队列长度 3000 时 `dynamicSpeed() >= 1`。
- 正常队列长度的节奏与改动前一致（可在容差内断言）。

**验收：** 不再可能产生 0ms 递归；默认打字节奏不变。

---

### Task E2：低风险批量修复

#### E2-1 RelayIcon 字体

**Files:** `ui/src/assets/styles/RelayIcon.css`

- [x] 在 `@font-face` 中加 `font-display: swap;`，首屏图标不长时间空白。

#### E2-2 SourceCodeView 字节/字符

**Files:** `ui/src/components/ActionPanel/SourceCodeView.tsx`
**Test:** `ui/src/components/ActionPanel/sourceCodeBytes.test.ts`

- [x] `estimateByteLength` 兜底改为保守估算（`code.length * 3`）或 `new Blob([code]).size`。
- [x] 超限截断改为按 UTF-8 字节：`TextEncoder().encode(code).slice(0, MAX)` 后用 `TextDecoder` 解码（允许边界字符被替换），不再用 `slice` 按字符截断。
- [x] 测试 ASCII / 中文 / emoji 三种输入的字节估算与截断长度。

#### E2-3 WordRenderer 依赖

**Files:** `ui/src/components/ActionPanel/WordRenderer.tsx`

- [x] 从 `refreshDeps` 移除 `legacyDoc`；确认请求闭包不读它（当前只用于 `docLabel`）。

#### E2-4 CodeViewer observer 泄漏

**Files:** `ui/src/components/ActionPanel/codeViewer/CodeViewer.tsx`

- [x] gutter effect 依赖补 `file.cacheKey`，切文件时断开旧 shadow root 的 MutationObserver；cleanup 逻辑不变。

#### E2-5 GenericToolCall 安全 stringify

**Files:** `ui/src/components/Dialogue/tools/GenericToolCall.tsx`
**Test:** `ui/src/components/Dialogue/tools/safeStringify.test.ts`

- [x] 抽 `safeStringify(value)`：`try/catch`，失败返回 `"[无法序列化的结果]"`。
- [x] `rawFallbackJson` 用 `useMemo`，依赖 `[showRawFallback, arg, tool.resultMap]`。
- [x] 测试循环引用 / BigInt 不抛异常。

#### E2-6 QueuedSummaryContent 依赖

**Files:** `ui/src/components/Dialogue/tools/QueuedSummaryContent.tsx`

- [x] 先检查所有调用方：若 `trailingText` 变化必须触发刷新，增加 primitive 版本号 prop（如 `trailingTextVersion`）；否则直接从 effect deps 移除 `trailingText`。
- [x] 保持现有 `eslint-disable-next-line react-hooks/exhaustive-deps` 的语义注释同步更新。

#### E2-7 LegacyDocCanvas 滚动条振荡

**Files:** `ui/src/components/ActionPanel/LegacyDocCanvas.tsx`

- [x] 给 `overflow-auto` 容器加 `[scrollbar-gutter:stable]`（或 `overflow-y-scroll`），让 `clientWidth` 不随滚动条出现/消失变化。
- [ ] 手动验证：需要缩放的 DOC/DOCX 反复滚动，fit 不再来回跳。

---

## 验证计划

### 自动化

```bash
cd ui
pnpm exec vitest run src/components/ActionPanel src/components/Dialogue/tools src/components/genui src/hooks src/utils/chat
pnpm exec tsc --noEmit
pnpm build
```

- 新增测试必须全绿。
- 现有测试基线：`pnpm test` 目前有 4 个与本次无关的失败（ChatView layout ×2、GeneralInput ×1、WorkspaceMRag ×1）；本次不允许新增失败。
- `pnpm lint` 项目基线有大量历史错误；只要求新增/修改文件不新增错误。

### 手动场景

1. **长 Markdown 流式**：发送长回复，边流式边滚动；Profiler 确认已落定块不重复渲染/拼接。
2. **3D 卡片反复进出**：连续打开/关闭 3D 预览 10 次，Chrome Task Manager 的 GPU memory 不持续增长。
3. **大表格**：上传/预览 >25MB CSV，转换前直接显示“文件过大”，主线程不长时间卡死。
4. **快速切换文件**：连续切换 PDF/SVG/文本文件，Network 面板旧请求显示 canceled，不出现错误 toast。
5. **1000 页 PDF**：滚动时当前页更新流畅，无长任务（Performance 面板单帧 < 16ms 为参考）。
6. **大对话**：包含大量工具调用的会话，流式时输入框/Dock 不卡顿；计划卡展示与之前一致。
7. **中文输入**：在流式工具卡/代码评论中按 Esc/Enter，不误触发（本次不改 IME，但回归确认）。

### 回归清单

- [ ] 3D 模型光照/材质/动画正常。
- [ ] Markdown 链接引用、脚注、mermaid 渲染正常。
- [ ] 工具卡折叠/展开、diff 统计、参数流预览正常。
- [ ] 图片/PDF/SVG/表格/Word 预览正常。
- [ ] 计划审批 Dock、桌面控制、提问 Dock 正常。
- [ ] 深色/浅色主题、设计 token 无变化。

## 风险与回滚

| 风险 | 说明 | 缓解 |
|------|------|------|
| memo 依赖漏项 | 新增 `useMemo` 后拿到旧值 | 依赖写全；用现有测试 + 手动流式场景验证 |
| 纹理重复 dispose | 多材质共享纹理 | 跨材质共享 `Set` 去重 |
| AbortError 冒泡 | 取消被当成失败展示 | 统一识别 `AbortError`，不 toast、不写错误态 |
| 大小阈值不一致 | 前端预检与 XlsxViewer 默认值漂移 | 显式传 `maxFileSizeBytes`，单一常量 |
| PDF 偏移缓存过期 | 缩放/图片加载后页高变化 | 在 scale/pageSizes/numPages/容器尺寸变化时重算 |
| 移除 `trailingText` 依赖 | 某些调用方依赖它刷新 | 先审计调用方；必要时用 primitive version 替代 |
| 字体 swap | 图标字体短暂显示替代字形 | 图标字体通常无文本回退，swap 影响可接受；必要时用 `block 100ms` |

回滚粒度：每个 Task 独立 commit；如出现行为回归，只回滚对应 Task。

## 执行顺序与预估

| 批次 | 内容 | 预估 |
|------|------|------|
| A | 流式热路径 7 项 | 1.5-2 天 |
| B | 资源与网络 3 项 | 1 天 |
| C | PDF 滚动 | 0.5 天 |
| D | 任务树 flatten | 0.5 天 |
| E | 低风险 8 项 | 1 天 |
| 验证 | 自动化 + 手动场景 | 0.5-1 天 |

建议按 A → B → C → D → E 推进；A 批收益最直接，B 批风险最低但需要手动验证取消行为。

## 完成标准

- [x] 22 项全部处理（#22 明确记录不修）。
- [x] 新增纯函数测试全绿；现有测试无新增失败。
- [x] `tsc --noEmit`、`pnpm build` 通过。
- [ ] 手动场景 1-6 通过。
- [ ] 无视觉/交互回归，无新增依赖。
