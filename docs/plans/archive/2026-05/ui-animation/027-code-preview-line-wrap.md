# 027 — 给文件预览加上「自动换行」（对齐 ZCode）

> 参照实现：`D:\zcode\zcode\ZCode-main\packages\ui\src`
> 前置：`plans/025`（加入聊天移植，已落地）、`plans/026`（预览架构对照）

---

## 一、ZCode 的自动换行全景

ZCode 的换行不是一个开关，而是**一个全局默认 + 三个局部开关**，覆盖 5 处渲染面。

### 1.1 全局默认（唯一的持久化层）

| 项 | 位置 | 值 |
|---|---|---|
| 类型字段 | `lib/codePreviewSettings.ts:14` | `wrapLongLines: boolean` |
| 默认值 | `lib/codePreviewSettings.ts:22` | **`false`（默认不换行）** |
| 持久化 | `store/index.ts:273` `loadCodePreviewSettings()` | 落盘 |
| 设置页 | `settingsCodePreview.tsx:212` | 开关「长行自动换行」/ `settings.wrapLongLinesDescription` |

### 1.2 五处消费点

| # | 渲染面 | 开关形态 | 取值 | 持久化 |
|---|---|---|---|---|
| ① | **代码预览面板** | 「更多」菜单 checkbox | `wrapLongLinesOverride ?? 全局设置` | 否（局部 state） |
| ② | **聊天消息代码块** | `CodeBlock` 顶栏图标按钮 | `forceCodeWrap \|\| 全局设置` | 否（组件 state） |
| ③ | 轻量 diff 预览 | **无开关** | 全局设置 | — |
| ④ | 高亮轻量 diff 预览 | **无开关** | 全局设置 | — |
| ⑤ | （②的例外）Office 模式 | 强制开、且**隐藏按钮** | `forceCodeWrap=true` | — |

### 1.3 关键实现细节（移植时必须照抄的语义）

**① 预览面板的可见条件（`PreviewPane.tsx:415-418`）**

```ts
const canToggleCodeWrap =
  isPlainCodeSource(source) ||                                        // 纯代码文件
  (canToggleMarkdownView && viewModes.markdownViewMode === "code") ||  // markdown 的【源码】模式
  (canToggleSvgView && viewModes.svgViewMode === "code");              // svg 的【源码】模式
```

→ **markdown 预览模式 / svg 预览模式 / 图片 / pdf / office / pptx 一律不显示换行开关**（预览模式下没有「行」的概念，换行无意义）。

**② 覆盖优先级（`PreviewPane.tsx:553 / 631`）**

```ts
const [wrapLongLinesOverride, setWrapLongLinesOverride] = useState<boolean | null>(null);
const wrapLongLines = wrapLongLinesOverride ?? codePreviewSettings.wrapLongLines;
```

→ 局部覆盖一旦被点过就**一直生效**（`null` 才回落到全局），且**不写回全局、不持久化**。

**③ 底层落地（`code-viewer.tsx:684`）**

```ts
overflow: wrapLongLines ? "wrap" : "scroll",   // 传给 @pierre/diffs 的 FileOptions
```

→ 换行不是 CSS 后处理，而是**交给 `@pierre/diffs` 的 `overflow` 选项**。

**④ 聊天代码块（`message.tsx:1333 / 1578`）**

```ts
const wrapLongLines = forceCodeWrap || codePreviewSettings.wrapLongLines;
...
<CodeBlockHeader showWrapButton={!forceCodeWrap} />   // Office 模式藏掉按钮
```

按钮本体在 `components/ai-elements/code-block.tsx:378-400`（`CodeBlockWrapButton`），
经 `CodeBlockContext` 读写 `toggleWrapLongLines / wrapLongLines`，i18n `codeBlock.wrapLines`。

**⑤ 轻量 diff（`lightweight-diff-preview.tsx:131 / 172`）**

```ts
!codePreviewSettings.wrapLongLines && "w-max"                    // 不换行：内容撑宽
codePreviewSettings.wrapLongLines
  ? "whitespace-pre-wrap break-words" : "whitespace-pre"          // 换行：折行
```

---

## 二、本仓库现状：能力已通，但没有任何入口

### 2.1 好消息：`@pierre/diffs` 那条线已经接好了

`components/ActionPanel/codeViewer/CodeViewer.tsx:282`（025 移植时已写入）：

```ts
overflow: resolvedWrapLongLines ? "wrap" : "scroll",
...
const resolvedWrapLongLines = wrapLongLines ?? settings.wrapLongLines;   // :109
```

→ **底层完全就绪**，只是 `wrapLongLines` 永远拿不到 `true`：`SourceCodeView` 不传该 prop，
`settings.wrapLongLines` 硬编码 `false`，也没有任何 UI 能改它。

### 2.2 真正的缺口：**五套硬编码，三种策略**

| 渲染面 | 文件:行 | 当前策略 | 问题 |
|---|---|---|---|
| 代码查看器（文件预览主力） | `codeViewer/CodeViewer.tsx:282` | 跟随 `wrapLongLines`（**永远 false**） | 无入口 |
| 超限降级 `<pre>` | `SourceCodeView.tsx:91` | 硬编码 `whitespace-pre-wrap` | **永远换行**，与上面相反 |
| 聊天代码围栏 | `global.css:1041` `.kimi-code-fence-body > code` | 硬编码 `white-space: pre` | **永远不换行**，无按钮 |
| 聊天 diff 围栏 | `global.css:1058` `.kimi-diff-pre code` | 硬编码 `width: max-content` | 永远不换行 |
| 工具调用代码块 | `ai-elements/code-block.tsx:132,137` | 硬编码 `whitespace-pre-wrap break-words` | **永远换行**（另一套组件） |
| 终端输出 | `ai-elements/terminal-stream.tsx:103` | 硬编码换行 | 永远换行（语义正确，**不动**） |

→ 结论：**同一个应用里，有的地方永远折行、有的永远不折，且一处都不可切换。** 这就是你看到「没有自动换行」的根因。

### 2.3 挂载点盘点（决定开关往哪放）

| 容器 | 有无顶栏 | `headerRight` 现状 |
|---|---|---|
| `MarkdownFileRenderer` | ✅ `ViewerPanelShell` | 预览/源码切换 + 下载 |
| `SvgFileRenderer` | ✅ `ViewerPanelShell` | 预览/源码切换 + 下载 |
| `ActionView` 文件信息条 | ✅ 自定义条（`ActionView.tsx:422-517`） | 预览/源码 + 复制链接/刷新/下载/收藏 |
| **`ActionPanel`** | ❌ **完全没有顶栏** | 纯内容分派器，无 header |
| `FileRenderer` | ❌ 无自己的壳（寄生在上层） | — |

→ **关键约束**：`ActionPanel`（动态执行流产物，含 `html` / `file` / `markdown` 分支）
**没有顶栏可挂按钮**，而它恰恰是代码产物最常见的出现位置。

---

## 三、方案

### 决策点：开关放哪？

| 方案 | 做法 | 优点 | 缺点 |
|---|---|---|---|
| **A（推荐）** | 开关做成 `CodeViewer` **内部右上角浮动按钮** | 一处实现，`ActionPanel` / `ActionView` / 各 Shell 全覆盖；不用层层透传 prop | 视觉上不严格等于 ZCode 的「更多菜单」 |
| B | 在三个有顶栏的容器各加一次 | 与 ZCode 视觉一致 | `ActionPanel` 覆盖不到，需再补浮动按钮 → 变成两套 |
| C | 只挂 `ViewerPanelShell.headerRight` | 改动最小 | `ActionPanel` / `FileRenderer` 完全无入口 |

**推荐 A**：本项目容器比 ZCode 多且不统一，浮动按钮是唯一「一处覆盖全部」的位置；
`CodeViewer` 本来就是 025 建的唯一代码渲染入口，把开关收在这里也符合「唯一入口」的既有约定。

### Phase A — 偏好层（新）

新建 `lib/codePreviewWrap.ts`：

```ts
const STORAGE_KEY = "reactor:code-preview-wrap";

// 外部 store + useSyncExternalStore，跨所有 CodeViewer 实例同步
export function readCodePreviewWrap(): boolean;          // localStorage ?? DEFAULT
export function setCodePreviewWrap(next: boolean): void; // 写 localStorage + 通知订阅者
export function subscribeCodePreviewWrap(fn: () => void): () => void;
```

新建 `hooks/useCodePreviewWrap.ts` → `const [wrap, setWrap] = useCodePreviewWrap();`

> **与 ZCode 的差异**：ZCode 是「全局持久化 + 面板局部覆盖」两层；本项目不做设置页，
> 简化为**一层持久化偏好**（点一次，全局所有代码预览同步，刷新保持）。
> 语义上仍满足 ZCode 的「局部覆盖」意图，且避免了 5 个渲染面各持一份 state 的漂移。

### Phase B — `CodeViewer` 浮动开关

- `CodeViewer.tsx`：`wrapLongLines` prop 保持「显式传入优先」，未传时读偏好
- 右上角渲染 `CodeWrapToggle`（`absolute right-3 top-3 z-10`，`WrapText` 图标，`aria-pressed`）
- 新增 `components/ActionPanel/CodeWrapToggle.tsx`，视觉对齐 `PreviewModeToggle`
- `hideWrapToggle` prop 供特殊场景关掉（如 markdown 预览模式不用）

### Phase C — 修正三处硬编码，统一到偏好

| 文件 | 改动 |
|---|---|
| `SourceCodeView.tsx:91` | 超限降级 `<pre>` 的 `whitespace-pre-wrap` 改为跟随偏好 |
| `global.css:1024-1045` | `.kimi-code-fence-body` / `-fallback` 增加 `[data-wrap="true"]` 变体：`white-space: pre-wrap; overflow-wrap: anywhere; overflow-x: hidden` |
| `global.css:1050-1062` | `.kimi-diff-pre` 同上（`[data-wrap="true"] code` 去掉 `width: max-content`） |
| `KimiCodeFence.tsx` | 在 `.kimi-code-fence-bar` 的复制按钮**左侧**加换行按钮（`DiffCodeFence` 同样） |
| `ai-elements/code-block.tsx:132,137` | 硬编码 `whitespace-pre-wrap` 改为跟随偏好（只被 `tool.tsx` 用） |

### Phase D — 可见性规则（照抄 ZCode `canToggleCodeWrap` 语义）

- **markdown 预览模式 / svg 预览模式**：不显示换行按钮（`hideWrapToggle`）
- **markdown / svg 源码模式**：显示
- **纯代码 / text / diff 文件**：显示
- 图片 / pdf / pptx / office / 3D / 媒体：不适用（本来就没有 `CodeViewer`）
- `terminal-stream.tsx`：**保持永远换行**（终端语义，ZCode 亦如此）

---

## 四、待你拍板

1. **默认值：换行还是不换行？**
   - 对齐 ZCode → `false`（默认不换行，用户自己点）
   - 但你的原话是「我当前的文件预览没有自动换行」，听起来是**希望默认就换行**。
   - 若选「默认换行」，则与 ZCode 默认相反（会偏离参照实现，但更贴合你的实际诉求）。

2. **偏好要不要持久化到 localStorage？**
   - 建议**要**（ZCode 的全局设置就是持久化的）。刷新后保持，符合「偏好」语义。

3. **范围**：
   - 只做文件预览（Phase A/B/C 的 `CodeViewer` 线）？
   - 还是连**聊天消息里的代码围栏**（Phase C 的 `KimiCodeFence` / `kimi-diff-pre` / `ai-elements/code-block`）一起做？

---

## 五、验证计划

- **单测**：`lib/codePreviewWrap.test.ts`（默认值 / 读写 / 订阅通知 / localStorage 异常兜底）；
  `KimiCodeFence.test.tsx` 补 `data-wrap` 断言
- **类型**：`tsc -b`（基线：`GeneralInput`、`WorkspaceMRag utils` 两处既有失败，非回归）
- **构建**：`vite build`（保留 `worker.format: "es"` 与 `worker.rollupOptions.treeshake: false`）
- **手测**：代码预览切开关 → 长行折行且行号不错位；聊天代码围栏按钮 → 折行；
  刷新页面偏好保持；markdown 预览模式下按钮不出现
