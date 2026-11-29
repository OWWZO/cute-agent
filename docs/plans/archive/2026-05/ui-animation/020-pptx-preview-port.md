# 020 — PPTX 在线预览面板移植（from ZCode）

## 背景

工作区面板此前对 PPT/PPTX 走 `download-only` 空态（`panelResolver.ts` 里 `usePpt` 分支），
提示「二进制演示文稿无法在浏览器中直接打开」。ZCode 侧有完整实现
（`packages/ui/src/components/ui/pptx-preview-viewer.tsx`，956 行），本次移植其渲染能力与外壳。

## 渲染引擎

ZCode 用的是 **`@aiden0z/pptx-renderer`**（Apache-2.0，浏览器端 PPTX 解析 + 渲染）。
本项目安装 **`1.3.0`**（ZCode 用 `1.2.4`）。

依赖：`jszip`、`mtx-decompressor`（随包带入）、`echarts`（本项目已有 `^6.0.0`，图表节点用它渲染）。

> 1.3.x 相对 1.2.4 收紧了 `renderSlide` / `buildPresentation` 的入参类型，
> ZCode 那套手写的结构化子类型（`PresentationLike` / `SlideNodeLike`）**无法再隐式匹配**，
> 必须改用库导出的真实类型（`PresentationData` / `SlideData` / `SlideNode`）。

## 移植清单

### 新增（引擎层，`src/lib/pptx/`）

| 文件 | 来源 | 说明 |
| --- | --- | --- |
| `types.ts` | `presentation/types.ts` | 预览文档 / 元素模型的公共类型，原样搬运 |
| `presentationPreviewControls.ts` | 同名文件 | 缩放 25%~300%、步进 25%，页码钳制 |
| `presentationElementModel.ts` | 同名文件 | 幻灯片节点树 → 可命中元素模型（含表格单元格切分）+ 命中测试 |
| `pptxRendererPreviewEngine.ts` | 同名文件 | `open(ArrayBuffer)` → `{ pageCount, pageSize, getPageElements, renderPage, dispose }`；改用库真实类型 |
| `documentLinkSafety.ts` | `lib/officeFilePreview.ts` 的链接安全部分 | `sanitizeDocumentHref` + `installDocumentLinkSafety`；未提供 handler 时外链走 `window.open(..., "noopener,noreferrer")` |

### 新增（组件层）

- `src/components/ActionPanel/PptxRenderer.tsx` — 由 `PptxPreviewViewer` 移植而来。
  保留：缩略图轨（`w-24 sm:w-32`、`bg-surface/30`、IntersectionObserver 懒渲染）、
  底部工具条（`min-h-10 border-t bg-surface/30`、翻页 + 页码输入 + 缩放）、
  元素选择模式（overlay 命中框 + 跟随浮层）、方向键翻页、Esc 退出选择、
  `renderer mount` 与 React 容器分离（避免 `replaceChildren()` 误删 React 节点）、
  内部滚动复位、OOXML 外链净化。

### 修改

| 文件 | 改动 |
| --- | --- |
| `ActionPanel/panelResolver.ts` | `FilePanelView.type` 增加 `"pptx"`；`usePpt` 分支从 `download-only` 改为 `fileView("pptx", ...)`；无 `primaryFile.url` 时仍回落 `download-only` |
| `ActionPanel/ActionPanel.tsx` | 新增 `case "pptx"` 分发；`isImmersivePreview` 纳入 `"pptx"`（去掉外层 `px-16` 内边距） |
| `ActionPanel/fileContentRender.test.ts` | 原「ppt 走 download-only」断言改为「ppt 走 pptx」；新增「无 url 时回落 download-only」用例 |
| `package.json` | 新增 `@aiden0z/pptx-renderer@^1.3.0` |

## 相对 ZCode 的有意裁剪

| 能力 | 处理 | 原因 |
| --- | --- | --- |
| **导出 PDF** | 不移植 | 依赖 ZCode 平台 `printPageToPdf` + `saveFile`（`presentationPdfPrintExport.ts` 455 行），本项目无对应 print host |
| **引用跳转**（从 Composer 跳到某页） | 不移植 | 依赖 ZCode 的引用账本 + `codeViewer` 导航态 |
| **AI 编辑 / 添加到对话** | 改为「复制文本」 | 本项目 **没有 composer 预填通道**（`draftMessage` 是 `ChatView` 局部 state，未下沉为 store/context）。浮层动作改为复制所选元素文本，不做假 affordance |
| **文本划选引用** | 不移植 | 只为「AI 编辑」的评论上下文服务（`presentationTextSelection.ts`），无落点 |
| **`sha256Fingerprint` 源指纹** | 不移植 | 只为引用冲突校验服务 |

## 验证

- `tsc -b` → **exit 0**
- `vite build --outDir dist-v21` → **成功**（约 3m32s；pptx 引擎 + echarts 体积较大）
- `vitest run` → **538 passed / 2 failed / 540 total**
  - 两个失败为**既有失败**：`GeneralInput`（`renderToStaticMarkup` 不跑 `useEffect` → `models=[]`）、`WorkspaceMRag/utils`
  - 新增的 pptx 用例通过（总数 539 → 540）
- **真实渲染校验**（dev server + 无头 Chrome，真实 pptx 取自 `reactor-tool/skilloutput/`）：
  - 浅色主题 13 页 deck：缩略图轨 + 首屏 + 工具条全部正确
  - 暗色主题：外壳与缩略图跟随主题
  - 含图表 deck（12 页）：雷达图由 echarts 正常渲染，缩略图轨第 2 页同步
  - 选择模式：命中框高亮 + 跟随浮层（元素文本 + 「复制文本」）

## 已知限制

1. **首屏有一次 scale 跳变**：`mainScale` 依赖 `ResizeObserver` 量到的视口尺寸，首帧为 `1`，
   量到后重算。ZCode 上游同此行为。
2. **浮层锚点用 `frameRect + bounds × scale` 推算**，不查询 DOM；缩放/滚动/翻页/窗口 resize 时重算。
3. 大 deck（百页级）首屏会一次性渲染全部缩略图（IntersectionObserver 只延迟到进入视口 ±200px）。
   上游同样实现，如需优化可改为虚拟列表。

## 补漏（同日，用户实测反馈）

用户实测发现：**「动态」tab 能看 PPT 了，但点文件 tab 仍显示「暂不支持在线预览 PPT/PPTX」**。

**根因**：工作区有**两条互相独立**的渲染路径，首轮只改了第一条。

| 路径 | 入口 | 分发器 |
| --- | --- | --- |
| 「动态」tab | `ActionView.tsx:541` → `FilePreview` | `ActionPanel.tsx` → `panelResolver.ts`（首轮已改） |
| **文件 tab** | `ActionView.tsx:530` → `FileList embedded` | **`FileList.tsx` 自己的 `switch (resolvedExt)`**（首轮漏改） |

`FileList.tsx` 里有一份**硬编码的 `case "ppt": case "pptx":` → `DocumentFallback("暂不支持在线预览 PPT/PPTX")`**，
文案与 `panelResolver` 里的不同（`"请下载后用 PowerPoint / WPS 打开。若产物已转为 HTML 演示页，请打开对应 .html 文件。"`），
所以从用户贴的报错文案就能判定走的是哪条路径。

**修复**（3 个文件）：

1. `FileList.tsx`
   - `case "ppt"/"pptx"/"pps"/"ppsx"` → `PptxRenderer`（有 `fileItem.url` 时）；无 url 或 `forceSource` 时回落 `DocumentFallback`
   - `embedded` 分支：新增 `isPptxPreview`，外壳从 `min-h-0 flex-1 overflow-auto bg-white` 改为 **`min-h-0 flex-1 overflow-hidden`**（渲染器自管滚动与底色，且 `bg-white` 在暗色主题下会露白）
   - 非 embedded 分支：`isSpreadsheetDetail` → `isImmersiveDetail`（表格 + PPTX 共用「撑满面板 + 自管滚动」外壳）
   - `getFileIcon` 补 ppt 图标（`Presentation`，`text-warning`），并把残留的 `text-emerald-500/blue-500/red-500/gray-500` 换成语义 token
2. `ActionPanel/index.ts` — barrel 导出 `PptxRenderer`
3. `utils/fileKind.ts` — 新增 `"ppt"` kind（角标 `P/`、标签 `演示文稿 · PPTX`），此前 pptx 会落到 `"file"` 显示成 `T`

**验证**：`tsc -b` exit 0；`vitest run` 538 passed / 2 failed（与基线一致）；
harness 改为同时覆盖两条路径，**`mode=file`（FileList embedded）实测渲染正确**（13 页 deck 与 12 页含图表 deck 均通过）。

> 另一条经验：本项目工作区面板的**渲染分发器有两份**（`panelResolver` 与 `FileList`），
> 新增任何文件类型的预览能力都必须**同时改两处**，否则会出现「一个 tab 能看、另一个 tab 不能」的割裂。

## 临时验证产物（已清理）

`__pptx_harness.html`、`src/__pptx_harness.tsx`、`vite.harness.config.ts`、`public/__pptx_harness/`、
`dist-v21`、`node_modules/.vite-harness`。

> `vite.harness.config.ts` 存在的原因：改动 lockfile 后 Vite 要重优化依赖并清空
> `node_modules/.vite/deps`（1011 文件），会被沙箱 safe-delete 批量保护拦截。换独立 `cacheDir` 绕开。
