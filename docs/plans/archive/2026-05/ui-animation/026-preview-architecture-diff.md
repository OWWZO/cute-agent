# 026 — 本仓库预览体系 vs ZCode：完整差异对照

> 对照对象：`D:\zcode\zcode\ZCode-main\packages\ui\src`（Electron 桌面端）
> 对照主体：`ui/src/components/ActionPanel/`、`ui/src/components/ActionView/`、`ui/src/lib/filePreview/`
> 性质：**分析文档，不含待执行改动**。执行项见 `023` / `024`（引擎对齐，已完成）与 `025`（加入聊天，待执行）。

---

## 0. 一句话结论

**两边「预览什么」高度一致（同一批第三方引擎），「怎么组织预览」是两套架构。**

- 相同的是**引擎层**：代码、docx、doc、xlsx、pdf、pptx 用的是同一批库，且本仓库版本普遍更新。
- 不同的是**容器层**：ZCode 是「多 tab 侧边栏 + 19 种 tab 类型」，本仓库是「单面板双态切换」。
- 最大的**结构性缺口**是 HTML：ZCode 里 HTML 根本不进预览面板，走的是内嵌浏览器 tab；本仓库把它当普通预览类型塞进 iframe。

---

## 1. 容器层：面板架构

| 维度 | ZCode | 本仓库 |
| --- | --- | --- |
| 面板形态 | **多 tab 侧边栏**。`WorkspaceSidePaneTab` 联合类型有 **19 种**：`browser` / `git` / `code-viewer` / `treemapping` / `whiteboard` / `model-trajectory` / `developer-tools` / `terminal` / `browser-use` / `subagent-session` / `subagent-directory` / `selection-side-chat` / `plan-detail` / `workflow-run` / `workflow-run-directory` / `workflow-actor-session` / `workflow-workspace` / `workflow-artifact` / `background-bash`<br>（`lib/workspaceSidePane.ts:516-535`） | **单面板双态**。`panelMode: "follow" \| "file"`（`ActionView.tsx:105`），`viewMode: "preview" \| "source"`（`:103`） |
| tab 复用 | 按 workspace 作用域 + `sourceKey` 复用已有 tab，不重复开（`lib/workspaceSidePane.ts:1203+`） | 无 tab 概念，`setFilePreview(file)` 直接替换 |
| 归属隔离 | 每个 tab 带 `ownerTaskId` / `workspaceKey` / `openedAt` | 无（面板跟随当前会话） |
| 默认宽度 | `SIDE_PANE_DEFAULT_EXPANDED_SIZE = "45%"`（`app-shell/sidePaneLayout.ts:1`） | `DEFAULT_LEFT_WIDTH = 50`，`MIN 24%` / `MAX 56%`（`ChatView/useWorkspacePanels.ts:13-15`） |
| 拖拽实现 | `useAnimatedResizablePanel` | 自研 `useWorkspacePanels.ts`（`calculateWorkspaceLeftWidth`） |
| 折叠 | tab 栏 + 折叠态 0px | `closeActionView` 整面板关闭 |
| 头部 | `PreviewPane` 自绘 header：`h-10`（40px）+ `bg-surface/30`，**仅 Office/PDF/PPTX/media 才加 `border-b`**（`PreviewPane.tsx:1529-1533`） | 两层：`ActionViewFrame` header `h-10` + `bg-surface/30` + `border-b`（`ActionViewFrame.tsx:22-34`）；渲染器内部再套 `ViewerPanelShell`（`viewer-panel-shell.tsx`） |
| 关闭入口 | side pane tab 栏 | 面板头部 `onClose` |

> **评价**：本仓库的单面板更简单，但没有 tab 复用 → 来回切换文件会丢滚动位置与状态；ZCode 的多 tab 更重但更耐用。这一层**不建议跟**（成本极高、收益有限），只在需要时补「文件预览历史/多开」即可。

---

## 2. 类型判定与分派

**ZCode：一套。** `CodeViewerSource` 9 种 `type`（`lib/codeViewer.ts:105-114`）：

```
file | code-review | text | patch | multi-file-diff | image | media | pdf | pptx
```

Office 不单独占 `type`，走 `file` + `officePreviewKind`（`excel | docx | doc`，`lib/officeFilePreview.ts:1`）。
分派是 `previewPaneContent.tsx` 里一条**顺序 if 链**（`:168` patch → `:181` multi-file-diff → `:195` text → `:241` image → `:272` media → `:286` pdf → `:311` file+office → `:325` pptx → 兜底 code）。

**本仓库：两套并行。** 因为「动态执行流产物」和「工作区文件树」是两个不同来源：

| 路径 | 入口 | 类型枚举 | 分派点 |
| --- | --- | --- | --- |
| 动态产物 | `ActionPanel.tsx:113` → `resolvePanelView()` | `PanelView` **19 种**：`empty` / `ask_user_question` / `desktop_control` / `search` / `deep-search-chapter` / `html` / `inline-html` / `file` / `image` / `svg` / `excel` / `pdf` / `docx` / `legacy-doc` / `pptx` / `media` / `download-only` / `markdown`（`panelResolver.ts:105-116`） | `ActionPanel.tsx:141-344` 的 `switch` |
| 工作区文件 | `FileList.tsx` / `FilePreviewSwitch.tsx` | `FilePreviewKind` **14 种**：`markdown` `svg` `image` `video` `audio` `html` `pdf` `docx` `doc` `xlsx` `csv` `pptx` `model3d` `diff` `code` `text` `binary` `unknown`（`lib/filePreview/kinds.ts:10-28`） | `FilePreviewSwitch.tsx:59-193` 的 `switch`（`forceSource` 在 `:47` 短路） |

前置推导：`useMsgTypes.ts:95-185` 从 task/消息推导出 `useHtml / useCode / useExcel / usePdf / useDocx / useLegacyDoc / usePpt / useImage / useSvg / useMedia / useFile / useGenUi`，再由 `resolvePanelView` 按**固定优先级**消费（搜索/GenUI 先于文件，markdown 兜底）。

> **评价**：两套分派是本仓库的历史包袱，但已有约束（`resolveFilePreviewKind()` 是唯一类型判定入口，`FilePreviewSwitch` 是唯一 kind→渲染器分派点，见 `MEMORY.md`）。**不建议合并**——产物和文件树的语义本来就不同（产物有 `missingReason`/`isStreaming`，文件树有 `forceSource`/`embedded`）。

---

## 3. HTML 预览：最大的架构分歧

| | ZCode | 本仓库 |
| --- | --- | --- |
| 有没有 html 预览类型 | **没有**。`CodeViewerSource` 里无 `html` | **有**，`html` 是一等 kind |
| HTML 怎么预览 | 走 `browser` side pane tab → `UnifiedBrowserView`（Electron `<webview>`），是一个**完整浏览器**：地址栏、前进后退、响应式视口（自定义宽高 + 缩放）、截图、`userAgent`、元素拾取 | `HTMLRenderer.tsx:136-149` 的 `<iframe sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-popups-to-escape-sandbox">`，`src` 或 `srcDoc` |
| 工具栏 | 完整的浏览器工具栏（含「选择网页元素加入聊天」） | 仅「在新窗口打开」+「下载」，且**只在 `showToolBar && htmlUrl` 且 `isFinal` 时显示**（`HTMLRenderer.tsx:55`） |
| 流式 | 不适用 | 有 `isStreaming`：流式期间隐藏工具栏，`outputCode` 回落 markdown（`:86-93`） |

**这是 `025` 里 HTML 元素拾取必须「自己补工具栏」的根本原因**：ZCode 是白送的（浏览器 pane 本来就有工具栏），本仓库得在 iframe 外面自己搭。

好消息：`utils/fileUrl.ts` 的 `normalizeFileUrlForBrowser()` 把所有文件 URL 统一改写成 `${window.location.origin}/tool/...`，**iframe 与主应用同源** → `contentDocument` 可访问，注入可行。

---

## 4. 引擎对照（逐类型）

| 类型 | ZCode | 本仓库 | 差异 |
| --- | --- | --- | --- |
| 代码 / 文本 | `@pierre/diffs` **^1.1.22** 的 `File`（`components/ui/code-viewer.tsx`，790 行封装） | `@pierre/diffs` **^1.5.2** 的 `File`（`DiffsCodeView.tsx`，133 行极简封装） | **同库，本仓库版本更新**；但封装深度差很多（见 §7） |
| Markdown | `MessageResponse`（`components/ai-elements/message`） | `MarkdownRenderer`（react-markdown + remark-gfm + 按需 katex） | 同引擎族，实现不同 |
| SVG | `SvgPreviewContent`（图形/源码双模） | `SvgFileRenderer`（`PreviewModeToggle` 双模） | 基本一致 |
| 图片 | `ImagePreviewContent`，**data:base64 内联**（`previewPaneContent.tsx:266`） | `ImageRenderer`，**URL 直链** | 数据来源不同 |
| 音视频 | `PreviewPaneMediaContent` | `MediaFileRenderer` | 一致 |
| PDF | `react-pdf` **^10.4.1** + `pdfjs-dist` **5.4.296**（`components/ui/pdf-viewer.tsx`），**range 按需分段加载** | `react-pdf` **^11.0.0** + `pdfjs-dist` **^6.2.108**（`PdfRenderer` + `PdfViewer`） | **同库，本仓库版本更新** |
| `.docx` | `docx-preview` ^0.4.0 | `docx-preview` ^0.4.0 | 一致（`024` 已对齐收口逻辑） |
| `.doc` | `@extend-ai/react-docx` ^0.8.1 | `@extend-ai/react-docx` 0.8.1 | 一致（`024` 已对齐） |
| `.xlsx/.xlsm/.xls` | `@extend-ai/react-xlsx` ^0.16.0 | `@extend-ai/react-xlsx` ^0.17.2 | 一致（`024` 已对齐，本仓库版本更新） |
| `.csv` | 无独立类型 | 转工作簿后喂同一个 `XlsxViewer` | 本仓库独有 |
| `.pptx` | `@aiden0z/pptx-renderer` **1.2.4** | `@aiden0z/pptx-renderer` **^1.3.0** | 一致，本仓库版本更新 |
| diff / patch | `patch` 与 `multi-file-diff` 是**一等类型**，有独立渲染分支（`:168` / `:181`） | `diff` kind → `SourceCodeView` | 本仓库实现较浅 |
| 3D 模型 | 无 | `model3d` kind → `GenUiModel3D`（three ^0.160.0） | **本仓库独有** |

> **结论**：引擎层本仓库不落后，反而普遍更新（`@pierre/diffs`、`react-pdf`、`pdfjs-dist`、`@extend-ai/react-xlsx`、`pptx-renderer` 都更新）。**不存在「换库」需求**，差距全在**容器层与交互层**。

---

## 5. 文件读取与数据来源

| 维度 | ZCode | 本仓库 |
| --- | --- | --- |
| 通道 | **RPC `fileService`**：`readTextFile({path,offset,length})` / `readFileRange` / `readMediaPreview` / `readBinaryPreview` / `stat`（`packages/services/src/file/file.ts:35-42`） | **HTTP `fetch(fileUrl)`**（`MarkdownFileRenderer.tsx:65`）或后端已推送的 file 记录（`utils/taskArtifacts.ts`） |
| 分块读取 | **有**。`readFileRange(offset, length)`，PDF 按 256KB/块拉（`PreviewPane.tsx:241, 1161, 1213, 1369`） | **无**，整文件取 |
| 文本上限 | `MAX_TEXT_READ_BYTES = 256KB`（`fileService.ts:33`），超限返回 `truncated: true` → 专用「文件过大」态 | `FILE_VIEWER_MAX_TEXT_BYTES = 256KB`（`SourceCodeView.tsx:9`），**只用于关掉语法高亮**，内容照常全量渲染 |
| 二进制判定 | **服务端** `isProbablyBinary()` + `FileTextSlice.isBinary`（`fileService.ts:506`） | 无，靠扩展名/MIME 表猜 |
| 媒体上限 | 8MB（`fileService.ts:35`） | 无 |
| 二进制预览上限 | 1MB（binary）/ 25MB（preview）（`fileService.ts:37,39`） | 无 |
| PPTX 上限 | 64MB（`PreviewPane.tsx:244`） | 无 |
| PDF 全量读阈值 | 2MB（`PreviewPane.tsx:243`），超过走 range | 无 |
| 错误语义 | 区分 `ENOENT` → 「文件不存在」/ 「文件过大」/ PPTX 不完整（`PreviewPane.tsx:125-194`） | `missingReason` 字符串 + `DocumentFallback` |

> **评价**：这是本仓库**最实打实的功能缺口**。ZCode 的「大文件不炸、坏文件有准确文案、二进制不误渲染成乱码」是一整套服务端配合的能力。本仓库目前只在代码高亮那一层做了 256KB 降级。

---

## 6. 工具栏能力对照

**ZCode `PreviewPane` header 的完整清单：**

| 控件 | 显示条件 | 位置 |
| --- | --- | --- |
| 「打开源文件预览」 | `canOpenDiffFilePreview`（patch/multi-file-diff 且有 `onOpenCodeViewer`） | `PreviewPane.tsx:1569-1591` |
| 「更多」菜单 | `hasMoreMenu \|\| source.path` | `:1593-1607` |
| ├ Markdown 预览 / 源码 | `canToggleMarkdownView` | `:1608-1633` |
| ├ SVG 图形 / 源码 | `canToggleSvgView` | `:1634-1656` |
| ├ 自动换行 | `canToggleCodeWrap` | `:1657-1670` |
| ├ 复制绝对路径 | `source.path` | `:1674-1679` |
| ├ 复制相对路径 | `source.path` | `:1680-1691` |
| └ 在编辑器中打开 | `canOpenInEditor`（`platform.getInstalledEditors()` + `openInEditor`） | `:1487-1507` |

**本仓库：** 能力分散在各渲染器自己的 `ViewerPanelShell.headerRight` 里：

| 渲染器 | 顶栏能力 |
| --- | --- |
| `MarkdownFileRenderer` | 预览/源码切换 + 下载（`:80-94`） |
| `SvgFileRenderer` | 预览/源码切换 + 下载（`:90+`） |
| `HTMLRenderer` | 新窗口打开 + 下载（`showToolBar && htmlUrl` 且 `isFinal`，`:54-84`） |
| `WordRenderer` / `DocumentFallback` | 下载（+ 引导文案） |
| `PdfRenderer` | 下载（`:130`） |
| `TableRenderer` | sheet tabs（`XlsxSheetTabs`） |
| `DiffsCodeView` | **无** |

**缺失清单（本仓库没有）：**
1. **在编辑器中打开** —— 完全没有 `openInEditor` 概念（桌面端才有意义，Web 端可跳过）
2. **复制绝对/相对路径** —— 只有文件树侧栏 `TaskFileSidebar.tsx:95` 有个 title="复制路径"
3. **统一的「更多」菜单** —— 现在是各渲染器各写各的，没有一个统一入口

> 注意：ZCode **没有下载按钮**（它假设文件本来就在本地磁盘）；本仓库**必须有下载**（Web 端产物只能下载）。这是环境差异导致的合理分歧，不要照搬。

---

## 7. 代码查看器：同库不同封装深度（最值得补的一块）

| 能力 | ZCode `code-viewer.tsx`（790 行） | 本仓库 `DiffsCodeView.tsx`（133 行） |
| --- | --- | --- |
| 语法高亮 | ✅ `shiki-wasm` | ✅ `shiki-wasm`（同样防 OOM） |
| 行号 / 行 hover | ✅ | ✅ `lineHoverHighlight: "both"` |
| 行选择（拖选） | ✅ `enableLineSelection` + `onLineSelectionEnd` | ❌ **刻意关闭**（`:82` 注释：「Q3 决策：要行 hover，但不要行选择 / 评论」） |
| gutter `+` 按钮 | ✅ `enableGutterUtility` + `onGutterUtilityClick` | ❌ |
| 行内评论 | ✅ `lineAnnotations` + `renderAnnotation`（`CommentDraft` / `CodeCommentAnnotation`） | ❌ |
| 指定行高亮 | ✅ `markedLines` → `unsafeCSS` 注入 `[data-column-number="N"]` | ❌ |
| 滚动定位到行 | ✅ `focusedRange` + `focusRequestId` + Shadow DOM 重试 45 帧 | ❌ |
| 代码审查模式 | ✅ `code-review` source + `topComment` / `topCommentNotice` | ❌ |
| 内联编辑 | ❌（只读） | ❌ |

> `@pierre/diffs` **1.5.2 仍然完整支持上述全部 `FileOptions` 键**（已实测核对 `dist/managers/InteractionManager.d.ts:42-59`、`dist/components/CodeView.d.ts:90-105`）。
> → 这块**只差封装**，不需要换库。执行计划见 `025` Phase 1。

---

## 8. 主题 / 懒加载 / 错误处理

### 8.1 主题

| | ZCode | 本仓库 |
| --- | --- | --- |
| 机制 | `.dark` class（`useTheme.ts` 的 `applyTheme`），**无 ThemeProvider** | `.dark` class（`global.css` 变体），**无 ThemeProvider** |
| 取值 | `light` / `dark` / `zai-light` / `zai-dark` / `system`（**4 套配色**） | `light` / `dark` |
| JS 侧读取 | `useTheme()` | `useIsDarkTheme.ts`（MutationObserver 跟随 class） |

**一致**，本仓库少两套主题（`zai-*`）——属于品牌差异，不需要跟。

### 8.2 懒加载

| ZCode | 本仓库 |
| --- | --- |
| 仅 5 处 `lazy()`：Office 三件套（`previewPaneOfficeContent.tsx:7,12,17`）、PDF（`previewPanePdfContent.tsx:6`）、PPTX（`previewPanePptxContent.tsx:6`） | `lib/lazy/` **10 个模块**：`docxPreview` / `echarts` / `katexPlugins` / `legacyDocImport` / `math` / `mermaid` / `shiki` / `three` / `xlsx` / `xlsxViewer`，外加 `DiffsCodeView.tsx:19` 自己 `lazy(@pierre/diffs/react)` |

> **本仓库的懒加载粒度更细、覆盖面更广**（ZCode 的 shiki / three / mermaid / echarts 是静态引入的）。这一项**本仓库更好，不要退回去**。

### 8.3 错误处理

| | ZCode | 本仓库 |
| --- | --- | --- |
| 边界 | `OfficePreviewErrorBoundary`（仅 Office，`previewPaneOfficeContent.tsx`）+ side pane 外层 | `PreviewErrorBoundary.tsx` **统一包所有渲染器** |
| 兜底 | 二进制 → 「无法预览」文案；空文件 → 「空文件」；过大 → 「文件过大」 | `DocumentFallback.tsx`（下载引导 + 原因文案） |
| 原因来源 | RPC 错误码（`ENOENT` 等）精确区分 | `missingReason` 字符串 |

> ZCode 的错误**分类更细**（因为它有服务端错误码）；本仓库边界**覆盖更全**（统一包）。各有优劣。

---

## 9. 性能与边界（ZCode 独有、值得参考）

| 机制 | 位置 | 作用 |
| --- | --- | --- |
| **重内容延迟渲染** | `PreviewPaneDeferredHeavyContent`（`PreviewPane.tsx:250-273`）+ `renderHeavyContent` | 拖拽/折叠 resize 期间，用静态行纹理占位替换千行 Shadow DOM，避免布局抖动 |
| 滚动位置记忆 | `preservedScrollMetricsRef`（`:196-207, 1517-1522`） | 切换 source 时恢复滚动位置 |
| `@pierre/diffs` cacheKey | `code-viewer.tsx:266` | 主题进 cacheKey，避免同文件不同内容命中旧高亮 |
| PDF range 加载 | `:241-243, 1161` | 大 PDF 不全量读，按 256KB 分段 |
| 文件读取上限分层 | `fileService.ts:33-41` | 文本 256KB / 媒体 8MB / binary 1MB / preview 25MB |

**本仓库对应的：**
- `FILE_VIEWER_MAX_TEXT_BYTES = 256KB` → 关高亮（`SourceCodeView.tsx:40-57`）
- `DiffsCodeView` 的 `cacheKey` 含主题（`:67`）
- **没有**：重内容延迟渲染、滚动位置记忆、分块读取

---

## 10. 差距清单（按建议优先级）

| # | 差距 | 影响 | 成本 | 建议 |
| --- | --- | --- | --- | --- |
| 1 | 代码查看器缺行选择 / 评论 / 定位 | 用户无法精准指认要改哪几行 | 中（同库只差封装） | **做**，见 `025` Phase 1 |
| 2 | HTML 无元素拾取 | 用户无法精准指认页面元素 | 中 | **做**，见 `025` Phase 2 |
| 3 | 消息回显无上下文卡片 | 加了 `025` 后必须配套 | 中 | **做**，`025` 必做项 |
| 4 | 大文件无分块 / 无精确错误分类 | 大文件炸、坏文件文案不准 | 中高（要后端配合） | 评估后再定 |
| 5 | 无「更多」统一菜单 | 工具栏能力分散、不一致 | 低 | 可选 |
| 6 | 无复制路径 | 小 | 低 | 可选（Web 端价值有限） |
| 7 | 无「在编辑器中打开」 | 桌面端才有意义 | — | **不跟**（Web 端无此概念） |
| 8 | 无多 tab 侧边栏 | 来回切换丢状态 | 极高 | **不跟** |
| 9 | 无重内容延迟渲染 / 滚动记忆 | 拖拽时轻微抖动 | 低 | 可选 |
| 10 | 主题只有明暗两套 | 品牌差异 | — | **不跟** |

---

## 11. `.doc`（旧版 Word）专项：加载与展示的差异

### 11.1 结论先说

**渲染引擎两边完全相同**——都是 `@extend-ai/react-docx` 的 `DocxEditorViewer`（`mode="read-only"`）+ 同一套 viewport→frame→content 三层适应宽度 + 同一套 `pageVirtualization({ zoomScale })`。这一层在 `024` 已对齐，**不需要再动**。

**差异全在「加载」这一侧**，三处：取数通道与体积上限、解析入口（是否走库的 worker）、失败/加载态的呈现。

### 11.2 加载链路逐项对照

| 环节 | ZCode | 本仓库 |
| --- | --- | --- |
| 取数通道 | RPC `fileService.readBinaryPreview({ path })`（`PreviewPane.tsx:1257`） | `fetch(resolvedUrl).arrayBuffer()`（`WordRenderer.tsx:321-325`） |
| 传输格式 | **base64**（`FileBinaryPreview.dataBase64`）→ 前端 `decodeBase64ToArrayBuffer()` 还原（`previewPaneOfficeContent.tsx:93-96`） | 二进制 `ArrayBuffer` 直传 |
| 体积上限 | **服务端 25MB 硬上限**：`MAX_BINARY_PREVIEW_BYTES = 25 * 1024 * 1024`（`packages/services/src/file/fileService.ts:38`），超限抛 `File is too large to preview` | **无上限、无预检** |
| 读取前检查 | 有。`readBinaryPreview` 内部先 `stat()`，判 `isFile()` 与 `size`（`fileService.ts:567-577`） | 无 |
| 解析入口 | `useDocxModel(buffer)` —— **库的 hook**（`previewPaneOfficeLegacyDocContent.tsx:170`） | **自己解析**：`parseDocx → buildDocModel → ensureDocModelBlockIds`（`lib/lazy/legacyDocImport.ts:59-65`） |
| 为什么不同 | ZCode 的构建下 worker 路径可用 | 本仓库的 `useDocxModel` / `file` prop 会走 `new Worker(new URL("./docx-import-worker.js", import.meta.url))`，被 vite 依赖预打包后解析成 `/node_modules/.vite/deps/docx-import-worker.js`（404）。与 `@extend-ai/react-xlsx` 的坑同源（见 `plans/024`）。传预构建 model 是官方支持的入口，**完全跳过解析与 worker** |
| WASM 源 | 模块顶层 `setWasmSource(docxWasmUrl)`（`:18`），随 lazy chunk 一起执行 | `loadLegacyDocModule()` 内 `setWasmSource(wasmModule.default)`（`legacyDocImport.ts:47`），确保在**任何解析动作之前** |
| 懒加载粒度 | `lazy(() => import("@/previewPaneOfficeLegacyDocContent"))`（`previewPaneOfficeContent.tsx:17-20`）；该 chunk 静态 import 整个 `@extend-ai/react-docx` | `loadLegacyDocModule()` 动态 `import()` 库 + wasm，**promise 记忆化**；不开 `.doc` 就不拉（约 JS 1.03MB + wasm 1.07MB） |
| 外链处理 | `installDocumentLinkSafety(content, onOpenBrowserUrl)` → 交给受控浏览器 pane | `installDocumentLinkSafety(host)` → **不传回调**，走 `window.open(..., "noopener,noreferrer")` |
| 模型 render key | `key={getDocxModelRenderKey(model)}`，WeakMap 给每个 model 分配稳定 key（`:20-31`） | 无，靠 `buffer` 依赖重建 |

### 11.3 展示链路：基本一致，四处细节差异

| 项 | ZCode | 本仓库 |
| --- | --- | --- |
| 引擎 | `DocxEditorViewer` `mode="read-only"` `pageGapBackgroundColor="transparent"` | 同 |
| 适应宽度 | viewport→frame→content 三层 + `calculateDocxPreviewFit` + `ResizeObserver` | 同（`lib/office/previewFit.ts`） |
| 虚拟列表缩放 | `pageVirtualization={{ zoomScale: fit?.scale ?? 1 }}` | `pageVirtualization={{ zoomScale }}` |
| 文档主题 | 外层 `theme-zai-light` + `initialDocumentTheme: "light"` | 同 |
| 面板底色 | `bg-background` | `bg-[var(--chat-surface-muted)]` |
| **加载态** | **纯空白**占位（`<div aria-busy data-office-preview-pending />`） | 794px 占位块 + 居中文案「正在解析旧版 Word 文档…」 |
| **错误态** | 组件内渲染 `errorMessage` 文本（`text-destructive`） | 组件返回 `null`，由 `WordRenderer` 的 `onRenderError` → `DocumentFallback` 下载引导 |
| **错误文案分类** | `ENOENT` → 「文件不存在」；过大 → 「Office 文件过大」（i18n `codeViewer.officeTooLarge`，`PreviewPane.tsx:1273-1276`） | `resolveFetchError()` 只匹配 `Failed to fetch` / `Network response was not ok` → 一律「引用资源不存在或已失效」 |

> 本仓库在加载态上**更好**（有文案 + 有占位块，不是纯白），错误态走 `DocumentFallback` 也比裸文本更可操作。这两项不用改。

### 11.4 发现一处遗留问题

`WordRenderer.tsx:343` 的 `.doc` 失败文案仍然是：

```
（旧版 .doc 需先转换为 .docx 才能在线预览）
```

但 `.doc` 在线预览在 `024` 已经落地（`LegacyDocCanvas`）。这句是移植前的遗留，虽然只在真的失败时才出现，但**措辞是错的**——它暗示 `.doc` 根本不支持预览。建议改成与 `docx` 一致：「文档渲染失败，请下载原件后用本地 Word / WPS 打开。」

### 11.5 `.doc` 上真正该补的三件事

| # | 项 | 说明 |
| --- | --- | --- |
| 1 | **加载体积上限** | ZCode 有 25MB 服务端硬上限，本仓库无。大 `.doc` 会把整个 ArrayBuffer 拉进内存（而且 `@extend-ai/react-docx` 解析时还要再复制一份） |
| 2 | **错误分类** | `ENOENT`（文件不存在）与「文件过大」应分开提示，现在统一成一句话 |
| 3 | **那句过时的失败文案** | 见 §11.4 |

**渲染与适应宽度不需要动**——已与 ZCode 一致。

---

## 附：依赖版本对照

| 库 | ZCode | 本仓库 | 说明 |
| --- | --- | --- | --- |
| `@pierre/diffs` | ^1.1.22 | **^1.5.2** | 本仓库更新；1.5.2 仍支持全部 gutter/selection 选项 |
| `react-pdf` | ^10.4.1 | **^11.0.0** | 本仓库更新 |
| `pdfjs-dist` | 5.4.296 | **^6.2.108** | 本仓库更新 |
| `@extend-ai/react-xlsx` | ^0.16.0 | **^0.17.2** | 本仓库更新 |
| `@aiden0z/pptx-renderer` | 1.2.4 | **^1.3.0** | 本仓库更新 |
| `@extend-ai/react-docx` | ^0.8.1 | 0.8.1 | 一致（本仓库锁死精确版本） |
| `docx-preview` | ^0.4.0 | ^0.4.0 | 一致 |
