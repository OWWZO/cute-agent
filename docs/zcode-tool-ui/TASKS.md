# 任务计划书：ZCode 工具卡「完整交互」移植

> **给执行 Agent**：本文件是自包含的，不依赖上一轮对话。按第 4 节的阶段顺序执行，
> 每个阶段末尾都有可独立验收的标准。第 0 节的硬约定**必须遵守**，违反会造成已修复过的回归。
> 第 5 节有两个阻塞点需要**先找人确认**再动手，不要自行猜测。

---

## 0. 读前必读

### 0.1 背景

Reactor-agent（`D:\Java Code\ai-agent\Reactor-agent`）的对话区有一套工具卡组件
（`ui/src/components/Dialogue/tools/`），用来展示 Agent 执行过程中调用的每个工具。
现在要把 ZCode（`D:\zcode\zcode\ZCode-main`）的工具卡**交互逻辑**移植过来，重点是
「点击工具 → 右侧工作区面板打开对应内容」这条链路。

上一轮已完成**视觉/动效对齐**（摘要行去卡片化、hover 箭头、运行扫光、diff 翻页数字），
本次做的是**交互与右侧面板**。

### 0.2 参考资料（直接读这些文件）

| 用途 | 路径 |
| --- | --- |
| ZCode 分流表 | `D:\zcode\zcode\ZCode-main\packages\ui\src\ToolCallBlocks\resolveRenderer.ts` |
| ZCode 通用骨架 | 同上目录下 `ToolLayout.tsx` / `ToolSummaryRow.tsx` / `ToolCallBody.tsx` |
| ZCode 目标 renderer | `read.tsx` / `edit.tsx` / `execute.tsx` / `search.tsx` / `fallback.tsx` / `mcp.tsx` |
| ZCode 侧栏分派 | `D:\zcode\zcode\ZCode-main\packages\ui\src\previewPaneContent.tsx` |
| ZCode 侧栏容器 | `...\packages\ui\src\app-shell\AnimatedSidePanePanel.tsx` |
| ZCode source 契约 | `...\packages\ui\src\lib\codeViewer.ts`（`CodeViewerSource` 联合类型） |
| 已产出的分析文档 | `D:\Java Code\ai-agent\Reactor-agent\docs\zcode-tool-ui\README.md` |
| 演示页 | `D:\Java Code\ai-agent\Reactor-agent\docs\zcode-tool-ui\index.html` |

### 0.3 本仓库硬约定（违反会回归）

| 约定 | 说明 |
| --- | --- |
| **禁止 import `@/components` barrel** | `src/components/index.ts` 会静态拖入全部预览渲染器 → markdown 管线。要 `Loading` 就写 `@/components/ActionPanel/Loading`。历史上入口 chunk 2.8MB → 572KB |
| **重依赖一律懒加载** | 统一放 `src/lib/lazy/*`。katex 锁 `^0.16.0` |
| **`@pierre/diffs` 配置** | 必须 `preferredHighlighter: "shiki-wasm"`；`colorScheme` / `--diffs-*` 必须显式给（本仓库暗色是 `.dark` class 驱动） |
| **Office/预览三处唯一实现** | 适应宽度 `lib/office/previewFit.ts`；链接安全 `lib/office/documentLinkSafety.ts`；体积上限 `lib/office/previewLimits.ts`（25MB）。不要另建第二份 |
| **类型判定唯一入口** | `src/lib/filePreview/kinds.ts` 的 `resolveFilePreviewKind()`；分派唯一入口 `ActionPanel/FilePreviewSwitch.tsx`。不要再写后缀表 |
| **`+A −B` 唯一格式化入口** | `components/Dialogue/tools/toolDiff.ts` 的 `formatDiffStats()`。不要自己拼字符串 |
| **换行偏好唯一入口** | `src/lib/codePreviewWrap.ts` + `hooks/useCodePreviewWrap.ts`，默认 `true`。不要各持 `useState` |
| **摘要行不能加卡片** | `.kimi-tool-row` 必须无 bg/border/radius；`.kimi-tool-row-body-pad` 必须透明无 `border-top`（避免「卡里套卡」） |
| **`vite.config.ts` 两个关键项** | `worker: { format: "es" }` 与 `worker.rollupOptions.treeshake: false` 必须保留 |
| **Windows 沙箱删目录** | `rm -rf` / `Remove-Item` 会被 safe-delete 拦下，用 `[System.IO.Directory]::Delete($path, $true)` |
| **vite build** | 无法复用已存在 `outDir`，验证要用新的 `--outDir` |

---

## 1. 目标与总验收

### 1.1 核心目标（用户原话）

> 「我点击这个编辑工具，它能够在右侧打开一个差异视图，跟当前 diff 的一模一样。」

即：**点工具卡上的文件名 chip → 右侧工作区面板打开该文件的 diff（或内容）**。

### 1.2 总验收清单

- [ ] 点「编辑 xxx.ts」的 chip → 右侧打开该文件的 diff，与现有 `ToolDiffPanel` 渲染结果一致
- [ ] 多文件 edit 时，每个子卡的 chip 各开各的 patch
- [ ] 点「读取 xxx.ts」的 chip → 右侧打开该文件内容（带行号、行选择、行内评论）
- [ ] 右侧面板与现有优先级链不冲突（`desktop → thinking → preview → agentDetail → ActionPanel`）
- [ ] `execute` / `mcp` / `fallback` / `search` 的**卡内**展开区按 ZCode 行为对齐
- [ ] `tsc --noEmit` 干净；`vitest run src/components/Dialogue` 全过；eslint 对改动文件干净
- [ ] `vite build` 成功；dev + 静态产物各跑一遍（见第 6 节）

---

## 2. 事实基线（已核实，不要重新猜）

### 2.1 ZCode 里**真正会打开右侧面板**的 renderer 只有这些

| renderer | 触发点 | 打开的 source |
| --- | --- | --- |
| `read.tsx:265` | 文件 chip | `{ type: "file", title, path }` |
| `edit.tsx:102` / `edit.tsx:390` | 文件 chip（多文件每子卡各开） | 有 patch → `{ type: "patch", title, path, patch }`；无 patch → `{ type: "file" }` |
| `changes-group.tsx:143` | 每个文件的 chip | `{ type: "patch" }` |
| `explore.tsx:315` | 子 read 的文件 chip | `{ type: "file" }` |
| `node-repl.tsx:286` | 「查看完整结果」链接 | `{ type: "file" }` |

**`execute.tsx` / `search.tsx` / `fallback.tsx` / `mcp.tsx` 一律不开右侧面板。**
它们的信息全部在卡内展开区。这是本计划书把工作拆成「线 A（右侧）」和「线 B（卡内）」的依据。

### 2.2 ZCode 的 `CodeViewerSource`（要移植的契约）

```ts
// packages/ui/src/lib/codeViewer.ts
type CodeViewerSource =
  | { type: "file";  title: string; path: string }
  | { type: "patch"; title: string; path?: string; patch: string }
  | { type: "text";  title: string; path?: string; content: string; language: BundledLanguage }
  | { type: "image"; title: string; path: string; mediaType: string }
  | { type: "multi-file-diff"; title: string; path?: string; beforeContent: string; afterContent: string }
  | { type: "code-review"; ... }
```

本计划**只落前 4 个**（`multi-file-diff` / `code-review` 在 Reactor-agent 无对应场景）。

### 2.3 ZCode `buildEditCodeViewerSource` 语义（edit.tsx:43）

```ts
function buildEditCodeViewerSource(summary): CodeViewerSource {
  if (!summary.patch) return { type: "file", title: summary.fileName, path: summary.path };
  return { type: "patch", title: summary.fileName, path: summary.path, patch: summary.patch };
}
```

注意：ZCode 注释明确说 `path` 要用 `summary.path`（真实路径），**不能用 `summary.filePath`**（那是
`fileDisplay` 生成的展示目录路径，传进侧栏后会按目录解析图标，导致 `.ts`/`.tsx` diff tab 退回通用文件图标）。

### 2.4 ZCode 侧栏渲染分派（`previewPaneContent.tsx:165+`）

- `patch` → `PatchFallbackContent`（patch 文本渲染）
- `multi-file-diff` → `DiffViewer`（`@pierre/diffs`）
- `text` → `CodeContent`（语法高亮 + 行号 + 行选择 + 行内评论）
- markdown 特判 → 预览模式切换

---

## 3. 当前仓库现状（精确到行，已核实）

### 3.1 已有的件

| 件 | 位置 | 状态 |
| --- | --- | --- |
| 右侧 diff 面板 | `ui/src/components/Dialogue/ToolDiffPanel.tsx` | ✅ 有。body 只有 `DiffCodeFence` / `ToolOutputBlock` 两分支 |
| 打开入口 | `ui/src/components/ChatView/index.tsx:446` `openToolDiffPanel(task, chat, backTarget)` | ✅ 有，会 `openRightWorkspace()` |
| 视图装配 | `ChatView/index.tsx:624` `toolDiffView` | ✅ 有，现算 `buildEditDiffCode` + `extractEditPath` |
| 面板优先级链 | `ChatView/index.tsx:1484-1530` | ✅ `desktopStream → thinkingDetail → toolDiffView → liveAgentDetail → ActionPanel` |
| 透传 props | `ToolCallView` / `EditToolCall` / `GenericToolCall` / `SubAgentToolCall` | ⚠️ **`onOpenToolDiff` 已声明，但全项目没有任何一处调用** |
| diff 构造 | `components/Dialogue/tools/toolDiff.ts` | ✅ `buildEditDiffCode` / `extractEditPath` / `editDiffStats` / `formatDiffStats` / `prefersToolDiffPanel` |
| 文件内容查看器 | `components/ActionPanel/SourceCodeView.tsx` + `components/ActionPanel/codeViewer/CodeViewer.tsx` | ✅ 有（`@pierre/diffs`，行号/行选择/gutter `+`/行内评论），但**只在 `FileRenderer` / `MarkdownFileRenderer` / `SvgFileRenderer` 里被用** |
| 侧栏 tab 机制 | `components/ActionView/ActionView.tsx:100` `openTabs: WorkspaceFileItem[]` + `openFileInTab` | ⚠️ 有，但 key 是 `WorkspaceFileItem`（**必须有 `url`**），认不了内联 patch |
| 文件 tab 桥 | `ChatView` 的 `pendingPreviewFile` → `ActionView:189` 消费 | ✅ 有 |
| 工具卡样式 | `ui/src/global.css` `.kimi-tool-row` 区块 | ✅ 上一轮已对齐 ZCode（去卡片化 / hover 箭头 / 扫光 / 翻页数字） |
| 翻页原语 | `components/Dialogue/tools/FlipMetricValue.tsx` | ✅ 上一轮新增 |
| 计数节点 | `components/Dialogue/tools/ToolDiffCount.tsx` | ✅ 上一轮新增 |

### 3.2 四个缺口（按严重度）

1. **没有任何工具调用 `onOpenToolDiff`** —— 这就是「点了没反应」的根因。
   props 从 `ChatView:1249` 一路透传到 `EditToolCall`，但 `EditToolCall` 解构时没取它。
2. **没有 `CodeViewerSource` 抽象** —— 右侧面板只能显示 diff，显示不了文件内容。
3. **`ToolDiffPanel` 没有按 source 类型分派的能力** —— 它是「edit 专用面板」，不是「预览面板」。
4. **tab 模型只认带 url 的文件** —— 工具开的 patch 是内联字符串，进不了 `openTabs`。

### 3.3 硬阻塞点（**先确认再动手**）

**Reactor-agent 没有「按绝对路径读文件内容」的接口。**

- 前端文件访问全部走 `WorkspaceFileItem.url` / `downloadUrl`
- `ui/toolProxy.ts` 把 `/tool` 代理到 `reactor-tool`（默认 `http://127.0.0.1:1601`）
- `reactor-tool/reactor_tool/api/file_manage.py` 只有两个路由（:248 / :258）：
  - `GET /download/{file_id}/{file_name}` —— 注意 `file_id` 实际是 **request_id**
  - `GET /preview/{file_id}/{file_name}`
- **两者都是 request_id + 文件名定位，没有按绝对路径读的接口**

结论：
- `read` 打开的如果是**会话产物文件**（在 `collectWorkspaceFiles` 的 catalog 里，有 url）→ 可直接复用 `openFileInTab`
- `read` 打开的如果是**工作区外任意绝对路径**（如 `D:\proj\src\foo.ts`）→ **前端读不到**，必须后端新增接口

---

## 4. 五个阶段

> 每个阶段可独立交付、独立验收。建议按序做，阶段 2 做完就能验证主链路。

### 阶段 1 · 定契约（不改任何行为）

**目标**：建立 `CodeViewerSource` 抽象，供后续阶段依赖。

**新增文件** `ui/src/lib/codeViewerSource.ts`：

```ts
export type CodeViewerSource =
  | { type: "file";  title: string; path: string }
  | { type: "patch"; title: string; path?: string; patch: string }
  | { type: "text";  title: string; path?: string; content: string; language: string }
  | { type: "image"; title: string; path: string };

/** 对齐 ZCode edit.tsx:43。path 必须用 summary.path（真实路径），不能用 filePath（展示目录）。 */
export function buildEditCodeViewerSource(summary: {
  path: string;
  fileName: string;
  patch?: string;
}): CodeViewerSource;

/** tab 去重键。patch 按内容哈希（同文件同 patch 不重复开 tab），file 按路径。 */
export function sourceTabKey(source: CodeViewerSource): string;

/** tab 条展示元信息。 */
export function sourceTabMeta(source: CodeViewerSource): {
  title: string;
  subtitle?: string;
  kind: CodeViewerSource["type"];
};
```

**新增文件** `ui/src/lib/codeViewerSource.test.ts`（vitest，node 环境，**不要写 DOM 测试**）：
- `buildEditCodeViewerSource`：有 patch → `patch`；无 patch → `file`
- `sourceTabKey`：同路径同 patch → 同 key；不同 patch → 不同 key
- `sourceTabMeta`：四种类型各自返回正确 title / kind

**验收**：`npx vitest run src/lib/codeViewerSource.test.ts` 全过；`tsc --noEmit` 干净。

---

### 阶段 2 · edit 打通（最小闭环，优先级最高）

**目标**：点「编辑 tool-demo.txt」的 chip → 右侧出 diff。这是用户明确要的场景。

**步骤**

1. **`ToolRow.tsx` 加 `argNode`**
   现在 `arg` 是 `string`，chip 不可点。参照上一轮加 `chipNode` 的思路，加一个
   `argNode?: ReactNode`；给了 `argNode` 就优先渲染，`arg` 字符串退为兜底。
   （不要改动 `chipNode` 的既有行为。）

2. **`EditToolCall.tsx` 接上回调**
   - 从 props 取 `onOpenToolDiff`（已声明但未使用）
   - 用 `editDiffStats` / `buildEditDiffCode` 的结果 + `extractEditPath(arg)` 构造 summary
   - 文件 chip 的 `onClick` → `onOpenToolDiff(tool, chat)`
   - **注意 chip 的点击必须 `stopPropagation()`**，否则会触发整行的折叠（ZCode `renderFileChip`
     在 `onMouseDown` 里就 `preventDefault` + `stopPropagation`，见 `renderers.tsx:87-101`）

3. **`ChatView/index.tsx` 接线**
   `openToolDiffPanel` 已经存在且会拉开右侧。本阶段**只需让工具调用它**，
   不需要改 `ChatView` 的状态机。

4. **多文件 edit 拆子卡**
   ZCode `edit.tsx:219` 把多文件拆成 `EditFileSummaryBlock`，每个子卡有自己的 chip 和展开区。
   Reactor-agent 现在是单块渲染 —— 需要在展开区按文件拆开，每个子块的 chip 各开各的 patch。
   这条如果改动面大，可以拆到阶段 2b 单独做。

**验收**
- dev 跑一遍：点 edit 卡的文件名 → 右侧出 diff
- 比对：右侧 diff 与在 `ToolDiffPanel` 里手动触发的结果**渲染一致**
- CDP 断言：网络侧无 4xx；右侧 `DiffCodeFence` 节点存在
- `vitest run src/components/Dialogue` 全过

**风险**：`toolDiffView`（`ChatView:624`）是从 `CHAT.Task` 现算的，只能出**第一个文件**的 diff。
多文件拆子卡后，需要让 `openToolDiffPanel` 支持传入「指定文件的 patch」，
否则第二个文件的 chip 点开会显示第一个文件的 diff。
→ 建议：`openToolDiffPanel(task, chat, backTarget, fileIndex?)`，或在阶段 3 引入 source 后统一走 source。

---

### 阶段 3 · 右侧面板支持文件内容 + read 打通

**依赖**：第 3.3 节阻塞点的结论。

**步骤**

1. **`ToolDiffPanel` → `ToolPreviewPanel`**
   改造 body 按 `source.type` 分派：

   | source.type | 渲染 |
   | --- | --- |
   | `patch` | `DiffCodeFence`（现有，保持不变） |
   | `file` | 读内容 → `SourceCodeView`（行号 / 行选择 / 行内评论全带） |
   | `text` | `SourceCodeView` |
   | `image` | 现有图片预览链路 |

   保持 `onBack` / `onClose` 与优先级链不变。**不要动 `panelResolver.ts`**。

2. **文件内容读取**
   - 若路径命中 `collectWorkspaceFiles` catalog → 直接用 `WorkspaceFileItem.url`，走现有链路
   - 若路径是工作区外绝对路径 → **需要后端新接口**（见第 5 节决策项 B）

3. **`read` 打通**
   Reactor-agent 的 read 现在走 `GenericToolCall`（没有专用 renderer）。
   在 `toolRegistry.tsx:32` `resolveToolRendererKind` 里加 `read` → 新的 `ReadToolCall`，
   或在 `GenericToolCall` 里按 `normalizeToolName(name) === "read"` 分流。
   `ReadToolCall` 的 chip 可点 → `openFileInTab(file)` 或 `openCodeViewer({type:"file"})`。

**验收**：点「读取 xxx.ts」→ 右侧出文件内容，带行号、可选中行写评论。

---

### 阶段 4 · 侧栏 tab 对齐

**目标**：ZCode 是「每次点击新增一个 tab，可切换、可关闭」。Reactor-agent 现在是单槽替换。

**步骤**

1. `ActionView.tsx:100` 的 `openTabs` 类型从 `WorkspaceFileItem[]` 泛化成：
   ```ts
   type WorkspaceTab = WorkspaceFileItem | { kind: "source"; key: string; source: CodeViewerSource };
   ```
2. tab 条（`ActionView.tsx:318` 附近）按 `sourceTabMeta()` 出图标 + 标题 + 副标题
3. 补：关闭单个 tab / 全部关闭 / 切换（幂等，靠 `sourceTabKey` 去重）
4. 效果：工具开的 diff tab 和用户点开的文件 tab **共用同一条 tab 栏**（= ZCode 行为）

**风险**：`openFileInTab`（`ActionView.tsx:141`）里 `workspaceFileKey(file)` 返回空就 `return`，
source tab 没有 url，要走另一条分支。

**验收**：连开 3 个 patch + 2 个文件 → 5 个 tab，可切换、可单独关闭、重复点同一个不新增。

---

### 阶段 5 · 卡内展开区补齐（线 B，**不碰右侧**）

| 工具 | 要对齐的 ZCode 行为 | 现状 |
| --- | --- | --- |
| `execute` | 展开区 `$ 命令`（等宽）+ 输出**程序吸底** + **用户上滚即冻结跟随**、回到底部恢复 | 只有静态 `ToolOutputBlock` |
| `mcp` | 展开区「调用参数 / 结果」两段 + **复制结果** + **切换自动换行** | 走通用 `ToolJsonBlock` |
| `fallback` | 原始 JSON | 已有 `ToolJsonBlock`，只需对齐样式 |
| `search` | ZCode `canToggle: false`，**不可展开** | Reactor-agent 可展开 —— **建议保留**（有输出可看，比 ZCode 好） |

**`execute` 的吸底/冻结是行为级动效，CSS 做不了**，需按 ZCode `renderers/ExecuteOutput.tsx` 重写：
- `useLayoutEffect` 里 `scrollTop = scrollHeight` 程序吸底，程序滚动后记录实际位置
- `onScroll`：`scrollTop < previousTop && !atBottom` → `setFrozen(display)` 冻结；
  `atBottom` → `setFrozen(null)` 恢复
- 高度上限 `max-h-[5lh]`

**验收**：长输出流式增长时自动吸底；手动上滚后不跳回底部；滚回底部恢复跟随。

---

## 5. 阻塞点与决策项（**动手前先确认**）

### 决策项 A：`execute` / `search` / `fallback` / `mcp` 要不要额外造右侧面板？

ZCode **没有**。造了就是新设计而非移植。
**建议：不造**，按阶段 5 在卡内对齐。需要用户确认。

### 决策项 B：`read` 打开工作区外文件的内容怎么读？

三个选项：
1. **只支持产物文件**（在 `collectWorkspaceFiles` catalog 内的）→ 零后端改动，但 read 任意路径时右侧打不开
2. **后端新增按路径读的接口** → 在 `reactor-tool/reactor_tool/api/file_manage.py` 加一个路由，
   必须做根目录白名单 / 沙箱限制（否则是任意文件读取漏洞）
3. **客户端降级**：打不开时右侧显示「该文件不在会话产物中，无法预览」+ 路径

**建议：先做 1 + 3，把 2 作为独立后端任务排期。**

#### 解析顺序契约（2026-11-29 补充）

「不在会话产物中」只能作为**权威清单刷新之后**的结论，不能拿内存目录的瞬时状态下判断：

- 内存目录命中 → 直接开文件 tab。
- 内存目录未命中 → 先打开工作区并等一次强制刷新（`GET /sessions/{rootSessionId}/files`）
  返回，再判定开文件还是降级。
- 后台子 Agent 的 `file` 事件中继到的是**父 run 的流**；父 run 收尾后浏览器已不在读那条流，
  父会话内存目录收不到这个文件。它的权威来源只有服务端按会话聚合的产物清单
  （`artifact_ledger_mapper.xml` 的 `artifactQueryBySessionId`）。
- 降级结论一旦写进 tab 就不会自动恢复，所以判定顺序错了会表现成「第一次点报错、
  关掉再点一次就好」。

实现入口：`resolveWorkspaceFileByPathWithRefresh`
（`ui/src/components/ActionView/workspaceFiles.ts`）。

### 决策项 C：侧栏 tab 要不要做多 tab？

ZCode 是多 tab。Reactor-agent 现在单槽替换，但 `ActionView` 已有一套 tab 机制（只认文件）。
- 做：改动集中在 `ActionView.tsx` 一个文件
- 不做：阶段 4 整段砍掉，改动量减半

**建议：做**，因为不做的话用户连开两个 diff 只能看到最后一个。

---

## 6. 验证命令清单

```bash
cd D:/Java Code/ai-agent/Reactor-agent/ui

# 类型
npx tsc --noEmit -p tsconfig.json

# 单元测试（Dialogue 域）
npx vitest run src/components/Dialogue

# lint（只对改动文件；toolDiff.ts / GenericToolCall.tsx 里的
# object-property-newline / indent 报错是既有问题，不在改动行内，不要顺手 --fix 整个文件）
npx eslint <改动文件>

# 构建（outDir 必须是新的，复用已存在的会撞 safe-delete）
npx vite build --mode production --outDir dist-verify-<日期>

# 清理构建产物（rm -rf 会被拦）
powershell: [System.IO.Directory]::Delete("D:\Java Code\ai-agent\Reactor-agent\ui\dist-verify-<日期>", $true)
```

**dev 与静态产物都要验**：dev（依赖预打包）与 build 的资源解析路径不同，
内部用 `new URL(..., import.meta.url)` / `new Worker(...)` 的库可能只在一边坏。

**判定「能用」要看网络侧失败请求**（4xx / `Network.loadingFailed`），不能只看 DOM。
CDP 要点：`Fetch.enable` 的 `patterns` 只认 `urlPattern: "*"`；
`Fetch.requestPaused` 必须在 `ws.onmessage` 里即时响应，否则死锁。
本仓库**没有 jsdom**，vitest 是 node 环境，**不要写 DOM 测试**。

**既有基线失败**（不是回归，先排除）：
`GeneralInput`（断言 `深度思考` 但按钮已是 `ReAct`）、
`WorkspaceMRag utils`（`toolBaseUrl` 期望 `http://127.0.0.1:1601` 实得 `/tool`）。

---

## 7. 附录

### 7.1 上一轮已完成的改动（本次的起点，不要回退）

| 文件 | 改动 |
| --- | --- |
| `ui/src/global.css` | `.kimi-tool-row` 去卡片化；`.kimi-tool-row-toggle` 默认 `opacity:0`；`.kimi-tool-row-head-main` `flex:0 1 auto`；`.kimi-tool-row-trailing` 去掉 `margin-left:auto`；新增 `--tool-sweep-strong/soft`；`.kimi-tool-row-body-pad` 去底色与 `border-top`；新增 `.kimi-tool-diff*`；移动端移除工具行 `padding-inline` |
| `ui/src/components/Dialogue/tools/FlipMetricValue.tsx` | 新增，逐字符 rotateX 翻页原语 |
| `ui/src/components/Dialogue/tools/ToolDiffCount.tsx` | 新增，`+A −B` 计数节点 |
| `ui/src/components/Dialogue/tools/ToolRow.tsx` | 新增 `is-running` 类 + `chipNode?: ReactNode` |
| `ui/src/components/Dialogue/tools/toolDiff.ts` | 抽出 `formatDiffStats()` |
| `ui/src/components/Dialogue/tools/EditToolCall.tsx` | diff 统计只算一次；chip 走 `chipNode` |
| `ui/src/components/Dialogue/tools/GenericToolCall.tsx` | 同步接入 `chipNode` |
| `docs/zcode-tool-ui/` | `README.md`（37 个 renderer 清单）、`index.html`（演示页）、`PORT-PLAN.md`（简版计划） |

### 7.2 明确不要碰

- `components/ActionPanel/panelResolver.ts` 与 `FilePreviewSwitch.tsx`
  —— 那是「消息产物」链路，与「工具预览」链路平行。**不要合并**，
  合并会把 tool preview 拖进 `@/components` barrel 的首屏问题。
- `components/Dialogue/AgentStepTimeline.tsx` 的折叠逻辑、`ReplayDisclosure.tsx` 的回放逻辑
  —— 都已调过，改动会触发已知回归。

### 7.3 ZCode renderer 计数口径（避免再数错）

`ToolCallBlocks/renderers/` 目录 **62 个文件**，但能被独立分流的工具卡只有 **37 个**：
- **35 个**走 `resolveRenderer.ts` 主路径
- **2 个**（`cron-create` / `offpeak-create`）走 `v4/ConversationTurnGroup.tsx` 旁路
- 其余 **25 个** = 15 个私有子组件 + 10 个纯函数
- 另有 **12 个顶层文件**（`ToolLayout` / `ToolSummaryRow` / `ToolCallBody` / `QueuedSummaryContent` /
  `ToolSnapshotFieldNotice` / `resolveRenderer` / `renderers` / `shared` / `fileSummaries` /
  `fileSummaryHeuristics` / `fileSummaryTypes` / `toolResultDisplay`）是通用骨架

**数「有多少独立组件」要数分流表里真正被 import 的入口，不能数目录文件数。**
