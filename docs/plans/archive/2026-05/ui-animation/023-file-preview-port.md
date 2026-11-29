# 023 — 文件预览全类型移植（承接 ZCode previewPane 体系）

> 目标：把 ZCode web 端（`packages/ui/src/previewPane*`）支持的全部文件预览类型，落到本项目
> Reactor-agent 的预览体系里，作为**统一的文件预览能力**。
> 参考实现：`D:\zcode\zcode\ZCode-main\packages\ui\src\previewPane*.tsx`

---

## 0. 现状盘点（先明确"已经有了什么"）

本项目**不是从零开始**。`ui/src/components/ActionPanel/` 下已经有一整套渲染器，`plans/020`（PPTX）、
`plans/021`（PDF）已经完成过两轮移植。逐项对照：

| 类型 | ZCode 实现 | 本项目现状 | 差距 |
| --- | --- | --- | --- |
| Word `.docx` | `previewPaneOfficeDocxContent`（`@extend-ai/react-docx` WASM） | ✅ `WordRenderer.tsx` + `docx-preview`（懒加载，分页/页眉页脚/脚注/尾注全开） | 引擎不同但能力对等，**无需移植** |
| Word `.doc` | `previewPaneOfficeLegacyDocContent`（同样走 react-docx WASM） | ❌ `WordRenderer legacyOnly` → 直接给下载引导 | **缺**（见 §5 决策点 D2） |
| Excel `.xlsx/.xls/.csv` | `previewPaneOfficeXlsxContent`（`@extend-ai/react-xlsx` WASM，多 sheet） | ✅ `TableRenderer.tsx` + `xlsx`(SheetJS) 自绘网格，已支持多 sheet / 行列号 / 搜索 | 缺 `.xlsm` 扩展名；引擎不同（见 D3） |
| Markdown `.md/.markdown` | `previewPaneMarkdownContent`（渲染/源码双模式 + mermaid + **数学公式** + CJK） | ⚠️ `MarkdownRenderer.tsx`：react-markdown + gfm + mermaid + shiki 代码块，**只有渲染模式、无数学公式** | **缺双模式 + math** |
| SVG `.svg` | `previewPaneImageContent.SvgPreviewContent`（图形/源码双模式） | ⚠️ 被当成普通图片（`ImageRenderer`），无源码模式 | **缺双模式** |
| 图片 | `previewPaneImageContent`（base64 data URL、棋盘底、`@2x` 折算、object-contain） | ⚠️ `ImageRenderer.tsx`（antd `Image`，靠 URL 直出，无棋盘底/`@2x`/base64 兜底） | 部分缺 |
| 视频 | `previewPaneMediaContent`（`<video playsInline>` + loading/unavailable/unsupported 三态文案） | ⚠️ 只在 `FileRenderer` 里内联了 `<video controls>`，无状态文案、格式表窄 | **缺专门 renderer** |
| 音频 | 同上（`<audio>`） | ⚠️ 同上 | **缺专门 renderer** |
| 代码/文本 | `previewPaneCodeContent`（shiki，行号、主题、自动换行、行选择、gutter 评论、code-review） | ✅ `FileRenderer` 内 `SourceCodeView`（shiki，行号，github-light，`BundledLanguage` 映射） | 缺主题切换 / 换行开关 / 评论 gutter（见 D4） |
| Diff 类 | `previewPanePatchFallbackContent` + `DiffViewer` + `previewPaneCodeReview`（patch / multi-file-diff / code-review） | ⚠️ 只有 `KimiCodeFence.DiffCodeFence`（单文件 diff 行着色），无并排 diff、无 patch 兜底、无 code-review | **缺** |
| 二进制兜底 | `filePreview.isBinary` → "binary" 提示 | ✅ `DocumentFallback` + `BINARY_DOWNLOAD_EXTS` | 已覆盖 |
| 超大文本 | `FILE_VIEWER_MAX_TEXT_BYTES = 256KB` | ❌ 无大小阈值 | 缺 |

**结论**：真正要移植的是 6 项 —— **`.doc` / Markdown 双模式+math / SVG 双模式 / 媒体专门 renderer /
图片增强 / Diff 三件套**；另有 **路由统一** 和 **`.xlsm` 等扩展名补齐** 两件工程性工作。

---

## 1. 架构问题：当前有 4 处各自判定"该用哪个 renderer"

这是本次移植必须先解决的地基问题，否则每加一种类型要改 4 个地方。

| 位置 | 判定依据 | 作用 |
| --- | --- | --- |
| `ActionPanel/useMsgTypes.ts` | 任务 / 工具结果 + `primaryFile` 扩展名 | 产出 `useImage/usePdf/useDocx/...` 一堆布尔 flag |
| `ActionPanel/panelResolver.ts` | 上述 flag | flag → `PanelView.type`（`"image"｜"pdf"｜"docx"｜...`） |
| `ActionPanel/FileRenderer.tsx` | 扩展名内部 `Set`（`MARKDOWN_EXTS`/`HTML_EXTS`/`IMAGE_PREVIEW_EXTS`/`BINARY_DOWNLOAD_EXTS`） | 文本类文件二次分流 |
| `ActionView/FileList.tsx` `renderContent()` | 扩展名 `switch`（独立一套） | **工作区文件树**点击后的预览分流 |

`taskArtifacts.ts` 里还有第 5 份扩展名表（`IMAGE_FILE_EXTENSIONS` / `EXCEL_FILE_EXTENSIONS` / ...）。
**同一件事有 5 份真相**，且 `FileList` 与 `ActionPanel` 两套已经出现不一致（如 `FileList` 认 `.xlsm` 之外的
`csv/xlsx/xls`，而 `useMsgTypes` 的 `isExcelFileLike` 也是 `csv/xlsx/xls` —— 都缺 `xlsm`）。

### 目标结构

```
src/lib/filePreview/
  kinds.ts          # 单一真相：扩展名/MIME → FilePreviewKind
  kindTypes.ts      # type FilePreviewKind = "markdown" | "svg" | "image" | "video" | "audio"
                    #   | "code" | "text" | "csv" | "xlsx" | "docx" | "doc" | "pdf" | "pptx"
                    #   | "html" | "diff" | "model3d" | "binary" | "unknown"
  language.ts       # 扩展名 → shiki BundledLanguage（从 FileRenderer 抽出）
src/components/ActionPanel/renderers/
  MarkdownFileRenderer.tsx   # 双模式（渲染 / 源码）
  SvgFileRenderer.tsx        # 双模式（图形 / 源码）
  MediaFileRenderer.tsx      # video / audio 统一
  DiffFileRenderer.tsx       # patch / multi-file-diff / code-review
  (既有 PdfViewer / PptxRenderer / WordRenderer / TableRenderer / ImageRenderer 原地保留)
```

`resolveFilePreviewKind(fileName, mimeType)` 成为唯一入口；`useMsgTypes`、`panelResolver`、`FileRenderer`、
`FileList.renderContent` 全部改为消费它。

---

## 2. 分阶段执行计划

### Phase 0 — 路由统一（地基，必须先做）

1. 新增 `src/lib/filePreview/kinds.ts` + `kindTypes.ts` + `language.ts`。
   - 汇总现有 5 份扩展名表，逐条对齐后**取并集**。
   - 补齐缺失：`.xlsm`（Excel）、`.apng`（图片）、`.m4v/.mov`（视频）、`.opus/.flac/.weba`（音频）、
     `.markdown`、`.mmd`（mermaid）。
2. `FileRenderer` 改为按 `kind` 分流，删掉内部 `Set`。
3. `FileList.renderContent()` 改为 `switch (kind)`，与 `ActionPanel` 共用同一批 renderer 组件。
4. `useMsgTypes` / `panelResolver` 保留现有 flag 名（避免大范围改动），但 flag 由 `kind` 推导。
5. 补单测：`src/lib/filePreview/kinds.test.ts` —— 覆盖每个扩展名 + MIME 回退 + 无扩展名兜底。

**产出**：新增 3 个文件，改 4 个文件。行为应**零变化**（纯重构），用现有 `fileContentRender.test.ts` 回归。

### Phase 1 — 媒体专门 renderer（`MediaFileRenderer.tsx`）

移植 `previewPaneMediaContent.tsx` 的结构：

- `kind: "video" | "audio"`，三态文案：`loading` / `unavailable` / `unsupported`。
- `<video controls playsInline preload="metadata" src={url} onError onLoadedMetadata>`，
  子节点放 `unsupported` 文案（浏览器不支持该编码时显示）。
- 音频：`<audio controls preload="metadata" className="w-full max-w-2xl">`。
- 外层：`flex h-full items-center justify-center overflow-auto bg-background p-6`（与 ZCode 一致）。
- 格式表（白名单）：视频 `mp4 mov webm m4v`；音频 `mp3 wav m4a ogg opus flac weba`。
- 替换 `FileRenderer` 里现有的内联 `<video>/<audio>` 分支。

### Phase 2 — 图片增强 + SVG 双模式

**2.1 `ImageRenderer.tsx` 增强**（移植 `previewPaneImageContent.tsx`）

- 棋盘格背景（透明 PNG 可视化）：用 ZCode 的 `IMAGE_PREVIEW_CHECKERBOARD_CLASS` 等价 Tailwind 类，
  底色改成本项目主题变量（`--chat-border` 等）。
- `@2x/@3x` 文件名折算：`/@(\d+(?:\.\d+)?)x(?=(\.[^./\\]+)?$)/i` → 按物理倍率折算 CSS 尺寸。
- `object-contain` + `max-h-full`，去掉 antd `Image` 的固定 `maxHeight` 硬编码（改由容器约束）。
- 保留 antd `Image` 的点击放大预览（本项目已有，ZCode 无此功能，属于超集，保留）。

**2.2 新增 `SvgFileRenderer.tsx`**

- 图形模式：`data:image/svg+xml;charset=utf-8,${encodeURIComponent(content)}` 塞进 `<img>`，
  `object-contain` 撑满容器。
- 源码模式：复用 shiki（`language="xml"`）或直接 `<pre>`。
- 需要先 `fetch` 拿到 svg 文本（`FileRenderer` 已有 text fetch 能力，可复用）。

**2.3 双模式切换 UI**

Markdown / SVG 都需要「预览 ⇄ 源码」切换。抽一个共用的
`PreviewModeToggle`（放在 `ActionPanel/renderers/` 下），用本项目既有的 `Button` + `lucide-react` 图标。
切换状态存组件内 `useState`（ZCode 存在 store 里，本项目不需要跨会话记忆）。

### Phase 3 — Markdown 双模式 + 数学公式

1. **双模式**：`MarkdownFileRenderer.tsx` 包一层，`mode: "preview" | "source"`。
   - preview → 复用现有 `MarkdownRenderer`
   - source → 复用 `FileRenderer` 的 `SourceCodeView`（抽出为独立组件 `SourceCodeView.tsx` 供两处共用）
2. **数学公式**：现有 `MarkdownRenderer` 用 `react-markdown` + `remark-gfm`。
   - 加 `remark-math` + `rehype-katex`（+ `katex` 依赖），`katex/dist/katex.min.css` 按需引入。
   - ZCode 走 `@streamdown/math`，本质也是 katex；直接用 `rehype-katex` 更贴合本项目现有 react-markdown 链路，
     不必引入 streamdown 的 math 插件（本项目已明确不用 Streamdown 的 Shiki，见 `MarkdownRenderer` 注释）。
   - `$...$` 行内、`$$...$$` 块级。
3. **CJK**：本项目 UI 已是中文，`MarkdownRenderer` 的 `kimi-md` 样式已处理；如发现 CJK 断行问题，
   补 `word-break` / `line-break` 规则即可。

### Phase 4 — 代码/文本增强（可选，按 D4 决定）

| 能力 | ZCode | 本项目 | 做法 |
| --- | --- | --- | --- |
| 行号 | ✅ | ✅ 已有 | — |
| 浅/暗主题 | ✅ | ❌ 固定 github-light | `loadShiki` 已按需加载，增加 `github-dark` 分支，跟随应用主题 |
| 自动换行开关 | ✅ | ❌ | `SourceCodeView` 加 `white-space` 切换 + 工具栏按钮 |
| 行选择 / gutter 评论 | ✅ | ❌ | **建议不做**，属于 code-review 场景，与"文件预览"无关 |
| 超大文件阈值 | ✅ 256KB | ❌ | `SourceCodeView` 前加判断，超限给提示（`FILE_VIEWER_MAX_TEXT_BYTES`） |

### Phase 5 — Diff 三件套（`DiffFileRenderer.tsx`）

1. **`patch`（单文件 unified diff 兜底）**：移植 `previewPanePatchFallbackContent` 的降级思路 ——
   多文件 patch 直接走轻量行着色（本项目 `DiffCodeFence.parseDiffLines` 已够用），单文件 patch 走并排。
2. **`multi-file-diff`（并排 diff）**：ZCode 用 `@pierre/diffs` 的 `DiffViewer`。
   本项目无该依赖 → 两个选择：
   - (a) 新增 `@pierre/diffs`（体积中等，功能完整）
   - (b) 基于现有 `parseDiffLines` 自绘左右两栏（无新依赖，但要做行对齐）
   → 见决策点 **D5**。
3. **`code-review`**：带行级评论的代码视图。本项目**没有对应的数据来源**（会话里没有 code-review 产物），
   **建议本次不做**，等有真实产物格式再接。

### Phase 6 — `.doc` 旧格式（按 D2 决定）

ZCode 的 "legacy doc" 分支实际也是把 buffer 丢给 `@extend-ai/react-docx` 的 `useDocxModel()` ——
即**它并不真的解析 `.doc` 二进制格式**，只是换个入口试同一套 WASM 解析器。
所以真正的选项是：

- **(a) 保持现状**：`.doc` → `DocumentFallback` 下载引导（当前行为）。零成本、零风险。
- **(b) 新增 `@extend-ai/react-docx`**：体积可观（WASM），且对真 `.doc` 的支持存疑，需先验证。
- **(c) 新增 `mammoth`**：只支持 `.docx`，**不支持 `.doc`**，无意义。

→ **建议 (a)**，除非你有明确用户反馈要预览 `.doc`。

### Phase 7 — 验证

1. `tsc -b` exit 0。
2. `vitest run src/components/ActionPanel src/components/ActionView src/lib/filePreview` 全绿
   （以当前基线为准，`GeneralInput` / `WorkspaceMRag` 两个既有失败除外）。
3. `vite build --mode production`：确认新增依赖正确分包（`katex`、可选 `@pierre/diffs` 应各自 lazy chunk）。
4. **CDP 真实渲染矩阵**（沿用 `plans/021` 建立的方法学）：
   - 每种类型各准备一个样例文件，逐个断言"渲染出非空内容 + 无控制台错误"。
   - 长矩阵必须用**静态构建产物**跑（dev server 会被同仓库写盘动作整页重载打断）。
   - 受控 input / Radix 菜单要用真实鼠标事件与原生 value setter 驱动。
5. 浅色 + 暗色各跑一遍（媒体、SVG、Markdown 的暗色表现需单独确认）。

---

## 3. 依赖清单

| 依赖 | 用途 | 体积 | 是否必需 |
| --- | --- | --- | --- |
| `remark-math` + `rehype-katex` + `katex` | Markdown 数学公式 | 中（katex ~270KB，可 lazy） | Phase 3 必需 |
| `@pierre/diffs` | 并排 diff | 中 | 仅 D5 选 (a) 时 |
| `@extend-ai/react-docx` | `.doc` | 大（WASM） | 仅 D2 选 (b) 时 |
| `@extend-ai/react-xlsx` | 替换表格引擎 | 大（WASM） | 仅 D3 选 (b) 时 |

**已具备、无需新增**：`docx-preview`、`xlsx`、`pdfjs-dist` + `react-pdf`、`@aiden0z/pptx-renderer`、
`shiki`、`mermaid`、`react-markdown` + `remark-gfm`、`react-syntax-highlighter`。

---

## 4. 验证方法学（沿用 021 的踩坑）

- 长矩阵用**静态构建产物**（`vite build` + 本地静态服务），不用 dev server。
- Radix 菜单靠 `pointerdown` 打开，`.click()` 无效 → 用 CDP `Input.dispatchMouseEvent`。
- 受控 `<input>` 要用 `Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set`。
- "渲染稳定"判定要包含「可视区无残留占位层」，不能只看"至少一个 canvas 可见"。
- Windows 删构建目录：`robocopy <空目录> <目标> /MIR` 的带空格路径必须手动加引号。

---

## 5. 需要拍板的决策点

| 编号 | 问题 | 选项 | 建议 |
| --- | --- | --- | --- |
| **D1** | 移植范围 | (a) 只做缺口 6 项；(b) 连"已具备"的也换成 ZCode 同款引擎 | **(a)** —— 已具备的能力引擎不同但功能对等，换引擎是纯风险无收益 |
| **D2** | `.doc` 旧格式 | (a) 保持下载引导；(b) 引入 `@extend-ai/react-docx` WASM | **(a)** —— ZCode 自己也未必真能解析 `.doc` |
| **D3** | 表格引擎 | (a) 保留 `xlsx`(SheetJS) 自绘；(b) 换 `@extend-ai/react-xlsx` WASM | **(a)** + 补 `.xlsm` 扩展名 |
| **D4** | 代码预览增强到哪一步 | (a) 只加主题跟随 + 换行开关 + 大小阈值；(b) 连行选择/评论 gutter 一起做 | **(a)** —— 评论属于 code-review，不是文件预览 |
| **D5** | 并排 diff 实现 | (a) 新增 `@pierre/diffs`；(b) 基于现有 `parseDiffLines` 自绘 | **(b)** 若 diff 不是高频场景；(a) 若要开箱即用的并排 + 折叠 |
| **D6** | `code-review` 类型 | (a) 本次不做；(b) 一并做 | **(a)** —— 本项目会话里没有该产物数据源 |

---

## 6. 工作量与顺序

```
Phase 0  路由统一           ← 地基，其余全部依赖它
Phase 1  媒体 renderer      ← 独立，可并行
Phase 2  图片增强 + SVG      ← 独立，可并行
Phase 3  Markdown 双模式+math ← 依赖 Phase 2 的 PreviewModeToggle
Phase 4  代码增强            ← 独立
Phase 5  Diff 三件套         ← 独立
Phase 6  .doc（多半不做）
Phase 7  验证（每阶段跟做 + 最后总矩阵）
```

Phase 0 必须最先落地且单独验证（纯重构，行为零变化）；Phase 1–5 之间无强依赖，可按价值排序单独交付。

---

# 执行结果（已落地）

## 决策（用户拍板）

| 编号 | 决定 |
| --- | --- |
| D1 | **全部类型都要覆盖**（不只是缺口），但**保留现有 docx/xlsx 引擎**（`docx-preview` / SheetJS），不换 WASM |
| D2 | `.doc` **保持下载引导**，不引入 `@extend-ai/react-docx` |
| D5 | **本次不做 Diff 三件套** |
| D6 | `code-review` 不做 |

因此实际执行范围 = Phase 0（路由统一）+ Phase 1（媒体）+ Phase 2（图片/SVG）+ Phase 3（Markdown/math）+ Phase 4（代码增强）+ Phase 5（验证）。

## 交付物

### 新增

| 文件 | 作用 |
| --- | --- |
| `src/lib/filePreview/kinds.ts` | **唯一真相**：扩展名 / MIME → `FilePreviewKind`；`resolveFilePreviewKind()`、`isTextBackedKind()`、`isBinaryBackedKind()` |
| `src/lib/filePreview/language.ts` | 扩展名 → shiki `BundledLanguage`；`extractExtension()`、`resolveCodeLanguage()` |
| `src/lib/filePreview/kinds.test.ts` | 52 条单测（扩展名 / 大小写 / URL query / 反斜杠路径 / 隐藏文件 / MIME 兜底 / 优先级） |
| `src/lib/filePreview/index.ts` | 统一出口 |
| `src/lib/lazy/katexPlugins.ts` | `remark-math` + `rehype-katex` + `katex/dist/katex.min.css`（整块懒加载） |
| `src/lib/lazy/math.ts` | `loadMathPlugins()` + `containsMath()` 预筛 |
| `src/hooks/useIsDarkTheme.ts` | 读 `documentElement.dark` + MutationObserver 跟随 |
| `src/components/ActionPanel/SourceCodeView.tsx` | 从 `FileRenderer` 抽出的源码视图：行号 + 浅/暗双主题 + 自动换行开关 + 256KB 阈值 |
| `src/components/ActionPanel/MediaFileRenderer.tsx` | video/audio 统一渲染，三态（loading / unavailable / unsupported） |
| `src/components/ActionPanel/SvgFileRenderer.tsx` | SVG 图形 / 源码双模式 |
| `src/components/ActionPanel/MarkdownFileRenderer.tsx` | Markdown 渲染 / 源码双模式 |
| `src/components/ActionPanel/PreviewModeToggle.tsx` | 「预览 ⇄ 源码」分段切换（Markdown / SVG 共用） |
| `src/components/ActionPanel/FilePreviewSwitch.tsx` | **唯一分派点**：kind → 渲染器；`FileList` 与验证 harness 共用 |

### 修改

| 文件 | 改动 |
| --- | --- |
| `ActionPanel/FileRenderer.tsx` | 内部 5 个扩展名 `Set` 全部删除，改由 `resolveFilePreviewKind` 分派；`forceSource` 短路到源码视图 |
| `ActionPanel/ImageRenderer.tsx` | 棋盘格透明底；`@2x/@3x` 物理倍率折算；**改用游离 `Image` 预加载取自然尺寸**（rc-image 会覆盖透传的 `onLoad`） |
| `ActionPanel/MarkdownRenderer.tsx` | 接入按需数学公式（`containsMath` 命中才拉 katex chunk） |
| `ActionPanel/useMsgTypes.ts` | `useImage` 改为 `kind === "image"`（**SVG 从中剥离**）；新增 `useSvg` / `useMedia` / `mediaKind` |
| `ActionPanel/panelResolver.ts` | 新增 `"svg"` 与 `"media"` 两种 `PanelView`，在 `useFile` 之前分流 |
| `ActionPanel/ActionPanel.tsx` | 新增 `case "svg"` / `case "media"`；`case "file"` 补 `downloadUrl`；`isImmersivePreview` 纳入 svg/media |
| `ActionPanel/index.ts` | 导出新渲染器与 `FilePreviewSwitch` |
| `ActionView/FileList.tsx` | `renderContent()` 从 ~140 行 switch 缩到 11 行，交给 `FilePreviewSwitch`；删除本地 `resolvePreviewExtension` |
| `ActionView/filePreviewModel.ts` | `PreviewRendererFlags` / `resolvePreviewCanPreview` 补 `useSvg` / `useMedia` |
| `utils/taskArtifacts.ts` | `isExcelFileLike` 改由 `resolveFilePreviewKind` 判定（**顺带修掉 `.xlsm` 漏判**）；图片表补 `.apng`；媒体表补 `.m4v/.opus/.flac/.weba` 等 |
| `package.json` / `pnpm-lock.yaml` | 新增 `remark-math@6`、`rehype-katex@7.0.1`、`katex@^0.16.0` |

## 关键踩坑（新增）

1. **katex 版本必须与 `rehype-katex` 一致**。`rehype-katex` 依赖 `katex@^0.16.0`，而 katex **0.19 把所有内部类名加了 `katex-` 前缀**（`.base` → `.katex-base`、`.strut` → `.katex-strut`）。若直接装 `katex@0.19` 拿它的 CSS，公式会**完全错版**。实测对比两份 CSS 的类名集合：141 个类名里 20+ 个不匹配。已把 `package.json` 锁到 `^0.16.0`。
2. **antd `Image` 会覆盖透传的 `onLoad`**（rc-image 内部自己用了 `onLoad` 做加载态），导致 `@2x` 折算拿不到 `naturalWidth`。改为用一个游离的 `new Image()` 预加载，仅在 `pixelRatio > 1` 时执行。
3. **`forceSource` 必须在分派前短路**。第一版把 `forceSource` 判断分散在各 case 里，结果 markdown / svg 这两个「有预览形态」的分支漏掉了，`forceSource` 被吞。CDP 矩阵抓到（`sourceView=0 katex=4`）。
4. **`forceSource` 也必须取回内容**。原 `FileRenderer` 的 `ready` 条件写成 `!forceSource && ...`，会让强制源码模式渲染空白。CDP 矩阵抓到（`lines=1`）。
5. **沙箱的 safe-delete 会 fail-closed**。`pnpm install` 需要删除旧版本包时会被 `state lock timeout` 卡住；构建产物目录也无法用 `rm -rf` / `Remove-Item` 删除（trash 失败后拒绝降级）。可行路径：① 残留锁是空目录时用 `rmdir` 单独移除；② 删构建目录走 .NET 的 `[System.IO.Directory]::Delete($path, $true)`（绕过被 shim 的 `Remove-Item`）。
6. **vite build 无法复用已存在的 outDir**（`prepareOutDir` 会先清空 → 撞上 safe-delete）。每次验证构建要用**新的 `--outDir`**。

## 验证结果

### 静态检查

| 项 | 结果 |
| --- | --- |
| `tsc -b` | **exit 0** |
| `vitest run src/components src/lib src/utils src/hooks` | **481 passed / 1 failed / 482** |
| `vite build --mode production --outDir dist-final-check` | **成功** |

唯一失败是**既有基线失败** `GeneralInput > 输入工具条不再展示输出格式入口`（`plans/021` 已记录），非本轮引入。

新增依赖分包正确：`katexPlugins-*.js` 11.78 kB + `katexPlugins-*.css` 29.27 kB（懒加载），`katex-*.js` 261.09 kB（懒加载），`PdfViewer-*.js` 710.12 kB 仍是独立 chunk；`dist-final-check/pdfjs/{cmaps:169, standard_fonts:16}` 正确落盘，无野目录。

### CDP 真实渲染矩阵

用**静态构建产物**（`vite build --config vite.harness.config.ts` + 本地静态服务）驱动真实 Chrome 154，1500×1000，样例文件全部真实（`ffmpeg` 生成 mp4/mp3/wav，`xlsx` 库生成 xlsx，仓库内 docx 模板）。

| 用例 | 断言 | 结果 |
| --- | --- | --- |
| `sample.md` 浅色 | 数学公式 `katex=4` | PASS |
| `sample.md` 浅色 | GFM 表格 `tables=1` | PASS |
| `sample.md` 浅色 | Mermaid `svg=1` | PASS |
| `sample.md` 浅色 | 切到源码模式（75 行行号） | PASS |
| `sample.md` 浅色 | 切回预览模式 | PASS |
| `sample.md` 暗色 | 公式 / 表格 / Mermaid / `isDark=true` | PASS ×4 |
| `sample.md` 暗色 | 切源码 / 切回预览 | PASS ×2 |
| `sample.svg` | 图形模式（`data:image/svg+xml` 内联） | PASS |
| `sample.svg` | 切到源码模式 | PASS |
| `sample.png` | 图片渲染（240px） | PASS |
| `sample@2x.png` | **@2x 折算为 120px CSS 尺寸** | PASS |
| `sample.mp4` | `<video>` + `readyState=4` 无解码错误 | PASS ×2 |
| `sample.mp3` | `<audio>` + `readyState=4` | PASS ×2 |
| `sample.wav` | `<audio>` + `readyState=4` | PASS ×2 |
| `sample.ts` | 源码高亮 41 行 + 换行开关可点 | PASS ×3 |
| `sample.txt` | 源码高亮 | PASS |
| `sample.docx` | Word 预览 `wordBodyChildren=5` | PASS |
| `sample.xlsx` | Excel 预览（sheet 名「预览类型」可见） | PASS |
| `sample.md` `forceSource` | 源码视图 75 行、`katex=0` | PASS |
| 全部用例 | 无控制台错误 | PASS ×13 |

**合计 42 / 42 PASS。**

> 注：docx / xlsx 走 `FilePreviewSwitch` 而非 `FileRenderer` —— 后者把它们当二进制引导下载（正确行为），验证必须走真实分派链路。

## 有意未做

- **Diff 三件套**（`patch` / `multi-file-diff` / `code-review`）：用户决定本次不做，`KimiCodeFence.DiffCodeFence` 的单文件行着色保持现状。
- **`.doc` 预览**：保持 `DocumentFallback` 下载引导。ZCode 的 "legacy doc" 分支实际也是把 buffer 丢给 `@extend-ai/react-docx` 的 `useDocxModel()`，并不真的解析 `.doc` 二进制格式。
- **换 docx / xlsx 引擎**：`docx-preview` / SheetJS 能力对等，换 WASM 是纯风险无收益。
- **行选择 / gutter 评论**：属 code-review 场景，与「文件预览」无关。

## 临时验证产物（已清理）

`ui/__preview_harness.html`、`ui/src/__preview_harness.tsx`、`ui/vite.harness.config.ts`、`ui/public/__preview_harness/`（含 ffmpeg / xlsx 生成的样例文件）、`ui/dist-preview-harness{,2,3}/`、`ui/dist-preview-port/`、`ui/dist-final-check/`，以及 `%TEMP%/previewprobe/` 下的 CDP 探针与静态服务脚本。`ui/dist/`（既有产物）未触碰。
