# ZCode 工具卡「完整交互」移植计划

目标：把 ZCode 的**点击工具 → 右侧面板**整条链路移植过来，行为一致。
参考源码：`D:\zcode\zcode\ZCode-main\packages\ui\src\ToolCallBlocks` + `app-shell/AnimatedSidePanePanel.tsx`

---

## 0. 先纠正一个前提

你列了 6 个工具要移植「右侧展示逻辑」。实测 ZCode 源码后，**只有 4 个 renderer 会调用 `onOpenCodeViewer`**：

| renderer | 点哪里 | 开什么 |
| --- | --- | --- |
| `read.tsx` | 文件 chip | `{ type: "file", title, path }` |
| `edit.tsx` | 文件 chip（多文件时每个子卡各开各的） | 有 patch → `{ type: "patch", title, path, patch }`；无 patch → `{ type: "file" }` |
| `changes-group.tsx` | 每个文件的 chip | `{ type: "patch" }` |
| `explore.tsx` | 子 read 的文件 chip | `{ type: "file" }` |
| `node-repl.tsx` | 「查看完整结果」链接 | `{ type: "file" }` |

**`execute.tsx` / `search.tsx` / `fallback.tsx` / `mcp.tsx` 一律不开右侧面板。**
它们的信息全部在卡内的展开区：终端是 `$ 命令 + 吸底输出`，MCP 是 `参数 + 结果（可折叠/复制/换行）`，
兜底是原始 JSON，搜索则是 `canToggle: false` 压根不可展开。

所以本计划把工作拆成两条线：
- **线 A（右侧面板）**：`read` + `edit` —— 这才是「点击工具 → 右侧 diff / 文件内容」
- **线 B（卡内展开区）**：`execute` + `mcp` + `fallback` + `search` —— 不碰右侧

---

## 1. 现状盘点

### 已经有的（比预期多）

| 件 | 位置 | 状态 |
| --- | --- | --- |
| 右侧 diff 面板 | `Dialogue/ToolDiffPanel.tsx` | ✅ 有。但 body 只有 `DiffCodeFence` / `ToolOutputBlock` 两个分支 |
| 打开入口 | `ChatView/index.tsx:446` `openToolDiffPanel(task, chat, backTarget)` | ✅ 有。会 `openRightWorkspace()` 并设置回退目标 |
| 视图装配 | `ChatView/index.tsx:624` `toolDiffView` | ✅ 有。现算 `buildEditDiffCode` + `extractEditPath` |
| 面板优先级链 | `ChatView/index.tsx:1484` | ✅ `desktopStream → thinkingDetail → toolDiffView → agentDetail → ActionPanel` |
| 透传 props | `ToolCallView` / `EditToolCall` / `GenericToolCall` / `SubAgentToolCall` | ⚠️ **`onOpenToolDiff` 声明了，但没有任何一处调用** |
| diff 构造 | `tools/toolDiff.ts` `buildEditDiffCode` / `extractEditPath` / `editDiffStats` | ✅ 有 |
| 文件内容查看器 | `ActionPanel/SourceCodeView.tsx` + `ActionPanel/codeViewer/CodeViewer`（`@pierre/diffs`） | ✅ 有。行号 / 行 hover / 行选择 / gutter `+` / 行内评论全在 |
| 侧栏 tab 机制 | `ActionView/ActionView.tsx:100` `openTabs` + `openFileInTab` | ⚠️ 有，但 key 是 `WorkspaceFileItem`（必须有 `url`），认不了「内联 patch」 |
| 文件 tab 桥 | `ChatView` 的 `pendingPreviewFile` → `ActionView` 消费 | ✅ 有 |

### 缺口（4 条，按严重度）

1. **没有任何工具调用 `onOpenToolDiff`** —— 这就是「点了没反应」的根因。props 一路从 `ChatView`
   透传到 `EditToolCall`，但 `EditToolCall` 解构时没取它，更没绑到 chip 上。
2. **没有 `CodeViewerSource` 抽象** —— 右侧面板只能显示 diff，**不能显示文件内容**。
   而 `read` 要的正是文件内容。ZCode 用一个 `file | patch | text | image | multi-file-diff | code-review`
   联合类型统一了这件事。
3. **`ToolDiffPanel` 没有按 source 类型分派的能力** —— 它是「edit 专用面板」，不是「预览面板」。
4. **tab 模型只认带 url 的文件** —— 工具开的 patch 是内联字符串，没有 url，进不了 `openTabs`。

---

## 2. 移植计划

### 阶段 1 · 定契约（不改任何行为，可独立验收）

新建 `ui/src/lib/codeViewerSource.ts`：

```ts
export type CodeViewerSource =
  | { type: "file";  title: string; path: string }
  | { type: "patch"; title: string; path?: string; patch: string }
  | { type: "text";  title: string; path?: string; content: string; language: string }
  | { type: "image"; title: string; path: string };

/** 对齐 ZCode 同名函数：有 patch 走 patch，否则退回 file。 */
export function buildEditCodeViewerSource(summary: {
  path: string; fileName: string; patch?: string;
}): CodeViewerSource;

/** tab 去重键：patch 按内容哈希，file 按路径。 */
export function sourceTabKey(source: CodeViewerSource): string;

/** tab 条要展示的元信息（标题 / 副标题 / 图标种类）。 */
export function sourceTabMeta(source: CodeViewerSource): {
  title: string; subtitle?: string; kind: CodeViewerSource["type"];
};
```

**验收**：`codeViewerSource.test.ts` 覆盖 `buildEditCodeViewerSource` 的 patch / file 两分支、
`sourceTabKey` 的同文件去重、`sourceTabMeta` 四种类型的标题。

---

### 阶段 2 · edit 打通（最小闭环，先验证整条链路）

这是你要的那个场景：**点「编辑 tool-demo.txt」→ 右侧出 diff**。

1. `ToolRow` 的 `arg` 目前是纯字符串，chip 不可点。需要像上一轮加 `chipNode` 那样，
   再加一个 `argNode?: ReactNode`（或把 `arg` 放宽成 `ReactNode`），让 `EditToolCall`
   能把文件名包成一个可点元素。
2. `EditToolCall` 从 props 取 `onOpenToolDiff`，构造 summary → 点 chip 时调
   `onOpenCodeViewer(buildEditCodeViewerSource(summary))`。
3. **多文件 edit**：现在 `EditToolCall` 只渲染单块，多文件时要在展开区把每个文件拆成子卡
   （对齐 ZCode `EditFileSummaryBlock`），每个子卡的 chip 各开各的 patch。
4. `ToolCallView` 增加 `onOpenCodeViewer` prop，`ChatView` 里实现：

```ts
const openCodeViewer = useMemoizedFn((source: CodeViewerSource) => {
  setPreviewSource(source);
  setThinkingDetail(null);
  setToolDiffTask(null);
  setAgentDetail(null);
  setPendingPreviewFile(undefined);
  openRightWorkspace();
});
```

**验收**：dev + 静态产物各跑一遍；点 chip 右侧出 diff；再点另一个文件能切换；
CDP 断言网络侧无 4xx、右侧 `DiffCodeFence` 节点存在。

---

### 阶段 3 · 右侧面板支持文件内容 + read 打通

1. `ToolDiffPanel` → 改造为 `ToolPreviewPanel`，body 按 `source.type` 分派：

| source.type | 渲染 |
| --- | --- |
| `patch` | `DiffCodeFence`（现有，保持不变） |
| `file` | 读文件内容 → `SourceCodeView`（行号 / 行选择 / 行内评论全带） |
| `text` | `SourceCodeView` |
| `image` | 现有图片预览链路 |

2. **文件内容读取**：需要确认走哪条路 —— `fileService` 还是 workspace 文件树已有的读取链路
   （`ActionView/workspaceFiles.ts` + `useContent.ts`）。**这一点需要你确认能力边界**，
   因为 `read` 打开的可能是**工作区外的任意路径**，而 workspace 文件树只覆盖产物文件。

3. `read` 打通：Reactor-agent 的 read 现在走 `GenericToolCall`（没有专用 renderer）。
   要给它加「点文件名 → 打开文件内容」，需要在 `GenericToolCall` 里按 `normalizeToolName(name) === "read"`
   分流，或者新建 `ReadToolCall`。

**验收**：点 `读取 tool-demo.txt` → 右侧出文件内容，带行号、可选中行写评论。

---

### 阶段 4 · 侧栏 tab 对齐

ZCode 的行为是「每次点击**新增一个 tab**，可切换、可关闭」；Reactor-agent 现在是单槽替换。

1. `ActionView.openTabs` 的类型从 `WorkspaceFileItem[]` 泛化成
   `(WorkspaceFileItem | SourceTab)[]`，`SourceTab = { kind: "source"; source: CodeViewerSource; key: string }`。
2. tab 条按 `sourceTabMeta()` 出图标 + 标题 + 副标题。
3. 补：关闭单个 tab / 全部关闭 / 切换到已存在的 tab（幂等，靠 `sourceTabKey` 去重）。
4. 效果：**工具开的 diff tab 和用户点开的文件 tab 共用同一条 tab 栏**（= ZCode 行为）。

**验收**：连开 3 个 patch + 2 个文件 → 5 个 tab，可切换、可单独关闭。

---

### 阶段 5 · 卡内展开区补齐（线 B，**不涉及右侧**）

| 工具 | 要对齐的交互 | 现状 |
| --- | --- | --- |
| `execute` | 展开区 `$ 命令`（等宽）+ 输出**程序吸底** + **用户上滚即冻结跟随**、回到底部恢复 | 现在只有静态 `ToolOutputBlock`，没有吸底/冻结 |
| `mcp` | 展开区「调用参数 / 结果」两段 + **复制结果** + **切换自动换行** | 现在走通用 `ToolJsonBlock`，无复制/换行开关 |
| `fallback` | 原始 JSON | 已有 `ToolJsonBlock`，只需对齐样式 |
| `search` | ZCode **不可展开** | Reactor-agent 可展开 —— 建议**保留**（有输出可看，比 ZCode 更好） |

> `execute` 的吸底/冻结是**行为级动效**，CSS 移植不了，需要按 ZCode `ExecuteOutput`
> 重写一个组件：`useLayoutEffect` 里判断 `scrollTop < previousTop && !atBottom` → 冻结，
> `atBottom` → 恢复跟随。

---

## 3. 需要你拍板的 3 件事

**① `execute` / `search` / `fallback` / `mcp` 要不要额外造右侧面板？**
ZCode 没有。造了就是**新设计**而非移植。我的建议：不造，按阶段 5 在卡内对齐。

**② 侧栏 tab 要不要做多 tab？**
ZCode 是。Reactor-agent 现在是单槽替换，但 `ActionView` 里已经有一套 tab 机制（只认文件）。
做多 tab 改动集中在 `ActionView.tsx` 一个文件；不做则阶段 4 整段砍掉，改动量减半。

**③ `read` 打开的文件内容从哪读？**
`read` 可能是**工作区外的任意路径**（如 `D:\proj\src\foo.ts`），而 workspace 文件树只覆盖产物文件。
需要确认 `fileService` 有没有「按绝对路径读文本」的能力。如果没有，阶段 3 的 `file` 分支要先补这个接口。

---

## 4. 改动文件清单（预估）

| 文件 | 阶段 | 改动性质 |
| --- | --- | --- |
| `ui/src/lib/codeViewerSource.ts` | 1 | **新增** |
| `ui/src/lib/codeViewerSource.test.ts` | 1 | **新增** |
| `ui/src/components/Dialogue/tools/ToolRow.tsx` | 2 | 加 `argNode?: ReactNode` |
| `ui/src/components/Dialogue/tools/EditToolCall.tsx` | 2 | chip 可点 + 多文件拆子卡 |
| `ui/src/components/Dialogue/tools/toolRegistry.tsx` | 2/3 | 透传 `onOpenCodeViewer` |
| `ui/src/components/Dialogue/tools/GenericToolCall.tsx` | 3 | read 分流 / 或新建 `ReadToolCall.tsx` |
| `ui/src/components/Dialogue/ToolDiffPanel.tsx` | 3 | → `ToolPreviewPanel`，按 source 分派 |
| `ui/src/components/ChatView/index.tsx` | 2 | `previewSource` 状态 + `openCodeViewer` |
| `ui/src/components/ActionView/ActionView.tsx` | 4 | `openTabs` 泛化 |
| `ui/src/components/Dialogue/tools/ToolOutputBlock.tsx` | 5 | 或新增 `ExecuteOutput.tsx` |
| `ui/src/components/Dialogue/tools/ToolJsonBlock.tsx` | 5 | 复制 / 换行开关 |

**不动**：`panelResolver.ts` / `FilePreviewSwitch.tsx`（那是「消息产物」链路，与「工具预览」链路平行，
不要合并 —— 合并会把 tool preview 拖进 `@/components` barrel 的首屏问题）。
