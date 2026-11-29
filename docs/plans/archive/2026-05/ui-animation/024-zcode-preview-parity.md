# 024 — docx / doc / xlsx / 代码高亮：与 ZCode 预览「效果一样」

> 目标：让本仓库这 4 类文件预览与 `D:\zcode\zcode\ZCode-main` 的 web 端**视觉与交互一致**。
> 参照实现：`packages/ui/src/previewPaneOffice*.tsx`、`lib/officeFilePreview.ts`、`components/ui/code-viewer.tsx`、`lib/codeViewer.ts`。

---

## 0. 先把「效果一样」拆开

不拆开就会做成四不像。分三层，每层单独验收：

| 层 | 含义 | 判定方式 |
| --- | --- | --- |
| **L1 引擎** | 同一套库 + 同一份配置 | 依赖表 + 选项逐项对照 |
| **L2 版式视觉** | 纸张尺寸/缩放/阴影/底色/字号/行号 gutter/间距 | CDP 真实渲染 + 关键尺寸断言 |
| **L3 交互** | 适应宽度、多 sheet 切换、换行开关、链接安全、错误态 | CDP 行为矩阵 |

**L1 相同 ⇒ L2/L3 基本自动一致；L1 不同则 L2 永远只能「接近」，且要长期维护一份模仿代码。**

---

## 1. 逐项对照

### 1.1 `.docx` —— 同款库，差距全在「渲染后的收口」

| 项 | ZCode | 本仓库现状 | 差距 |
| --- | --- | --- | --- |
| 库 / 版本 | `docx-preview@^0.4.0` | `docx-preview@^0.4.0` | **无** |
| 选项 | `breakPages / inWrapper / renderHeaders / renderFooters / renderFootnotes / renderEndnotes / useBase64URL / ignoreWidth:false / ignoreHeight:false` + `experimental:true / ignoreFonts:false / ignoreLastRenderedPageBreak:true / renderAltChunks:false / renderChanges:false / renderComments:false` | 只有前 8 项 | 需补齐后 6 项 |
| wrapper 清理 | `background:transparent`、`padding:0`、`width:max-content` | 无 → 保留 docx-preview 默认**灰底 + 30px padding** | **缺** |
| 纸张阴影 | scoped `<style>`：`section.<cls> { box-shadow: 0 2px 10px rgba(15,23,42,.08), 0 1px 2px rgba(15,23,42,.05) }` | docx-preview 默认 50% 黑阴影（过深） | **缺** |
| **响应式适应宽度** | `calculateDocxPreviewFit()`：`scale=min(1, 可用宽/纸宽)`，frame 同步 `width/height`，内容 `transform: scale()` `origin top-left`，`ResizeObserver` 同时观测 viewport + content | **无**（固定原始宽度 → 窄面板横向滚动） | **缺（最大差异）** |
| 容器底色 | `bg-background`（跟随主题） | 固定 `#f3f4f6` | **缺** |
| 链接安全 | `installDocumentLinkSafety()`：净化 `href`、拦控制字符伪装、非 http(s) 降级为不可点、外链交 `onOpenBrowserUrl`；`MutationObserver` 只扫新增子树 | **无** | **缺** |
| 错误边界 | `OfficePreviewErrorBoundary` + `resetKey` | 仅 try/catch → `DocumentFallback` | 部分 |
| 额外文案 | 无 | 「高保真预览（复杂排版仍可能与原件有差异）…」提示条 | 差异（需去掉） |
| 容器高度 | `h-full` 撑满面板 | `max-h-[min(72vh,960px)]` | 差异 |

> **结论：docx 不需要换库，就能做到近乎 1:1。** 只需把 ZCode 的收口逻辑（fit 计算、wrapper 清理、scoped 阴影、link safety、主题底色）移植过来。**风险最低、收益最确定。**

### 1.2 `.doc`（旧版 Word）

| 项 | ZCode | 本仓库现状 |
| --- | --- | --- |
| 引擎 | `@extend-ai/react-docx@^0.8.1`（WASM）：`useDocxModel(buffer)` → `DocxEditorViewer` `mode="read-only"` + `pageVirtualization({zoomScale})` | 无（`DocumentFallback` 下载引导） |
| 视觉 | 编辑器同款画布、只读、`pageGapBackgroundColor="transparent"`、同一套 fit 缩放 | 无 |

> ⚠️ **本节原计划时的判断（已证伪，见「追加实现：`.doc` 预览」）**：起初认为 ZCode 的 `.doc` 分支「并不真的解析 `.doc` 二进制格式」、OOXML 解析器对真 `.doc` 大概率报错。
> **实际验证（2026-10-10）**：`@extend-ai/react-docx@0.8.1` 的 WASM 解析器**同时支持 OOXML 与 OLE2/CFB**（Word 97-2003 `.doc` 复合文档，魔数 `d0 cf 11 e0 a1 b1 1a e1`）。3 个真实 `.doc`（含中文课程任务书）实测均成功解析、无 warning，且 `.doc → parseDocx → packageToArrayBuffer → .docx` 往返文本无损。故「移植 `.doc` 预览」**收益成立**，最终已落地。

### 1.3 `.xlsx / .xlsm / .xls`

| 项 | ZCode | 本仓库现状 |
| --- | --- | --- |
| 引擎 | `@extend-ai/react-xlsx@^0.16.0`（WASM，duke_sheets） | `xlsx@0.18.5`（SheetJS）+ **手写 HTML 表格** |
| 呈现 | `XlsxViewer` 自绘网格、`readOnly`、`showDefaultToolbar:false` + 自定义 toolbar 只放 sheet tabs、`rounded:false` | 手写：名称框 + 编辑栏 + 搜索框 + sticky 行列头 + 单元格选中 + Ctrl+C + 底部 sheet tabs（Excel 绿 `#107c41`） |
| 主题 | `isDark` 跟随应用主题 | **固定浅色**（`#f3f3f3` / `#fff` / `#1f1f1f`） |
| 多 sheet | `XlsxSheetTabs`：`role="tablist"`、`aria-selected`、Home/End/←/→ 键盘导航、active `bg-selected`、`h-7 rounded-md` | 底部按钮，无键盘导航、无 a11y role |
| 错误 / 过大 | `errorState` / `fileTooLargeState` 专用态 | `Alert` / `Empty` |
| 保真度 | WASM 引擎：公式、列宽、合并单元格、冻结窗格、字体边框更接近 Excel | **纯值矩阵**：无列宽 / 合并 / 样式 / 冻结窗格 |

> **结论：ZCode 的「效果」就是 `@extend-ai/react-xlsx` 的渲染结果。** 用 SheetJS + 手写表格**无法复刻**（列宽、合并单元格、边框、冻结窗格都拿不到）。要「一样」就必须换引擎。

### 1.4 代码 / 文本高亮

| 项 | ZCode | 本仓库现状 |
| --- | --- | --- |
| 引擎 | `@pierre/diffs@^1.1.22` 的 `File` 组件（**Shadow DOM** + worker + `shiki-wasm` oniguruma 引擎） | shiki `codeToHtml` 双主题（github-light / github-dark）+ `lineNumberTransformer` |
| 行号 | `disableLineNumbers` 可关；gutter 由 `@pierre/diffs` 在 Shadow DOM 内自绘 | `span.min-w-10` 右对齐灰字 |
| 宽度 | `w-full` **撑满** | `max-w-[920px] mx-auto` **居中限宽** |
| 字号 | `--diffs-font-size: ${fontSizePx}px`，默认 **12px** | 固定 **13px** |
| 字体 | `--diffs-font-family: var(--font-mono)` | 由 CSS 决定 |
| 换行 | `options.overflow: "wrap" \| "scroll"`（设置项 `wrapLongLines`） | 悬浮按钮切换 |
| 主题 | 设置项 `lightTheme/darkTheme`（10 个候选），`colorScheme` 显式指定 | 硬编码 github-light/github-dark |
| 行 hover / 行选择 / gutter 评论 | 有：`lineHoverHighlight`、`enableLineSelection`、`enableGutterUtility`、`lineAnnotations` | 无 |
| mermaid 语言 | 特判 → `@streamdown/mermaid` 的 `MermaidBlock`（渲染成图） | `mermaid/.mmd` → 交给 shiki 高亮（无图形） |
| 大文件 | 由 File 内部处理 | 256KB 阈值停高亮 |
| 设置项 | `CodePreviewSettings{lightTheme,darkTheme,showLineNumbers,wrapLongLines,fontSizePx}` + 设置页 UI | **无设置，全部硬编码** |

> **结论：ZCode 代码预览的视觉几乎全部来自 `@pierre/diffs`。** 换行、行 hover、gutter、字体渲染都封装在 Shadow DOM 内。要做到「一样」只能换引擎；纯抄 CSS 只能「接近」，且行 hover / gutter 交互永远有差。

---

## 2. 需要你拍板的 4 个取舍

| 编号 | 问题 | 选项 |
| --- | --- | --- |
| **Q1** | 引擎策略 | ①全量换 ZCode 引擎 ②只做视觉对齐不换库 ③混合（docx 不换 / xlsx+code 换） |
| **Q2** | `.doc` 要不要做 | ①保持下载引导 ②引入 `@extend-ai/react-docx`（已知可能对真 `.doc` 无效） |
| **Q3** | 代码预览要哪些交互 | ①仅视觉（行号/主题/换行/字号）②再加行 hover ③再加行选择+gutter 评论 |
| **Q4** | 是否要「代码预览设置」页 | ①加（对齐 ZCode 的设置项）②不加，用 ZCode 默认值硬编码 |

---

## 2.1 决策记录（用户已拍板）

| 编号 | 决定 | 对计划的影响 |
| --- | --- | --- |
| **Q1** | **全量换引擎** | xlsx → `@extend-ai/react-xlsx`；代码 → `@pierre/diffs`；docx 引擎本就同款，改为「补齐配置 + 收口逻辑」 |
| **Q2** | **`.doc` 改为 WASM 预览（推翻原「保持下载引导」）** | 引入 `@extend-ai/react-docx@0.8.1`；`WordRenderer` 的 `.doc` 改走 `LegacyDocCanvas`（react-docx 排版引擎），不再走 `DocumentFallback`。用户后续要求实现，原决定被推翻，见「追加实现」小节 |
| **Q3** | **代码预览：视觉 + 行 hover 高亮** | `lineHoverHighlight: "both"`；**不做**行选择 / gutter 评论 / `lineAnnotations` |
| **Q4** | **不加设置页，硬编码 ZCode 默认值** | 不落 localStorage、不动设置 UI；`github-light` / `github-dark` / `showLineNumbers:true` / `wrapLongLines:false` / `fontSizePx:12` |

> 因此实际执行范围 = **Phase 0（docx 收口）+ Phase 1（代码换 `@pierre/diffs`，含行 hover）+ Phase 2（xlsx 换 WASM）+ Phase 4（验证）**。Phase 3 取消。

---

## 3. 三套方案（存档，供后续参考）

### 方案 A：全量引擎对齐（最像，成本最高）

引入 3 个依赖：`@pierre/diffs`、`@extend-ai/react-xlsx`、`@extend-ai/react-docx`。
- 代码预览换成 `@pierre/diffs` 的 `File`（含 Shadow DOM / worker / shiki-wasm）。
- xlsx 换成 `XlsxViewer`（WASM）。
- doc 换成 `useDocxModel` + `DocxEditorViewer`。
- docx 补齐收口逻辑。

- 优点：4 类全部 1:1。
- 代价：新增 ~3 个重依赖（WASM 体积大）；`@pierre/diffs` 是 **diff 库**，为预览引入它会连带 worker/engine 配置；`shiki-wasm` 与现有 `shiki@4` 并存需确认版本冲突。

### 方案 B：纯视觉对齐（不换库，最轻）

保留 `docx-preview` / SheetJS / shiki。
- docx：补齐收口逻辑（可达 ~95%）。
- xlsx：改配色为暗色可跟随、补 sheet tab 键盘导航/a11y（**列宽/合并/冻结永远做不到**）。
- code：抄 ZCode 视觉（全宽、12px、gutter 样式、`--font-mono`）、加 mermaid 特判、加设置项。

- 优点：零新依赖、零体积增长、风险最低。
- 代价：xlsx / code **只能「像」，不能「一样」**；后续要维护一份模仿代码。

### 方案 C：混合（**推荐**）

按「换库收益 / 成本」分别决策：

| 类型 | 做法 | 理由 |
| --- | --- | --- |
| **docx** | 方案 B（不换库，补收口） | 同款库同版本，补逻辑即可 1:1，换库零收益 |
| **code** | 方案 A（换 `@pierre/diffs`） | 视觉差异是结构性的（Shadow DOM gutter），抄 CSS 追不平 |
| **xlsx** | 方案 A（换 `@extend-ai/react-xlsx`） | 手写表格拿不到列宽/合并/冻结，差距肉眼可见 |
| **doc** | 视 Q2 决定 | 已知 ZCode 自己也未必能解析真 `.doc` |

---

## 4. 推荐方案 C 的分阶段计划

> Phase 0 独立交付、独立验证；Phase 1–3 无强依赖，可按价值排序。

### Phase 0：docx 收口（零新依赖，行为对齐 ZCode）

文件：`ui/src/components/ActionPanel/WordRenderer.tsx`，新增 `ui/src/lib/office/previewFit.ts`、`ui/src/lib/office/documentLinkSafety.ts`。

1. **抽公共模块**（从 ZCode `lib/officeFilePreview.ts` 移植）：
   - `calculateDocxPreviewFit({availableWidth, naturalHeight, naturalWidth})` → `{scale,width,height}`，`scale = min(1, availableWidth/naturalWidth)`，非法输入返回 `null`。
   - `sanitizeDocumentHref()` / `installDocumentLinkSafety(root, onOpenBrowserUrl)`：控制字符拒绝、仅 http(s) 与 `#anchor` 放行、`MutationObserver` 只扫新增子树。
2. **`WordRenderer` 重写渲染链路**：
   - 三容器结构：`viewport`（`ResizeObserver` 观测）→ `frame`（`width/height` 同步）→ `content`（`transform: scale()` `origin top-left`）。
   - `renderAsync(buffer, body, style, {...DOCX_RENDER_OPTIONS, className})`，补齐 `experimental/ignoreFonts/ignoreLastRenderedPageBreak/renderAltChunks:false/renderChanges:false/renderComments:false`。
   - 渲染后：wrapper `background:transparent / padding:0 / width:max-content`；追加 scoped `<style>` 覆盖纸张阴影为 `0 2px 10px rgba(15,23,42,.08), 0 1px 2px rgba(15,23,42,.05)`。
   - `useLayoutEffect` + `ResizeObserver`（viewport + content）→ `updateFit`，用 `isSameDocxPreviewFit` 抑制抖动。
   - `installDocumentLinkSafety(renderRoot, onOpenBrowserUrl)`，卸载时 dispose。
   - 底色 `bg-background`（跟随主题），容器 `h-full` 撑满，**去掉「高保真预览…」提示条**。
   - 切换文件时 `active=false` + `replaceChildren()`，旧任务结果只留在游离容器。
3. **错误态**：加 `OfficePreviewErrorBoundary`（`resetKey = ${kind}:${path}:${bytes}`），失败走 `DocumentFallback`（保留本仓库的下载引导，比 ZCode 的纯文字 error 更友好 —— 这是**有意保留的差异**，需在文档里注明）。

**验收**：窄面板（≤600px）下纸张等比缩小、无横向滚动条；纸张阴影为浅灰；底色随主题；文档内 `javascript:` 链接不可点、`https://` 链接走外部浏览器；错误边界可复位。

### Phase 1：代码预览对齐（引入 `@pierre/diffs`）

1. **依赖**：`pnpm add @pierre/diffs`（确认与 `shiki@4` 的 engine 兼容；ZCode 用 `shiki-wasm` oniguruma 规避 V8 code cage OOM，需一并移植该引擎选择）。
2. **新增 `ui/src/lib/lazy/diffs.ts`**：懒加载 `@pierre/diffs/react` 的 `File` + worker 初始化选项（`createDiffsWorkerHighlighterOptions`）。
3. **新增 `ui/src/lib/codePreviewSettings.ts`**：`CodePreviewSettings{lightTheme,darkTheme,showLineNumbers,wrapLongLines,fontSizePx}`，默认值对齐 ZCode（`github-light` / `github-dark` / `true` / `false` / `12`）。若 Q4 选②，则不落 localStorage，仅导出默认值。
4. **重写 `SourceCodeView`**（或新增 `DiffsCodeView`，`SourceCodeView` 保留为兜底）：
   - 用 `File` 组件，`options`：`disableFileHeader:true`、`disableLineNumbers:!showLineNumbers`、`overflow: wrapLongLines?"wrap":"scroll"`、`theme`、`preferredHighlighter`。
   - 样式变量：`--diffs-bg/--diffs-light-bg/--diffs-dark-bg: var(--color-background)`、`--diffs-font-family: var(--font-mono)`、`--diffs-font-size: ${fontSizePx}px`、`colorScheme: resolveCodeViewerColorScheme(theme)`。
   - **去掉 `max-w-[920px] mx-auto`**，改 `w-full`（这是最显眼的视觉差异）。
   - 换行：从「悬浮按钮」改为跟随设置项（若 Q4 选②则保留按钮，只改默认值）。
   - 256KB 阈值：保留（`@pierre/diffs` 未内置同等保护）。
   - 保留 `forceSource` 语义（绕过所有专门预览器、仍取回内容）。
5. **mermaid 特判**：`mermaid/.mmd` 语言 → 走已有 `loadMermaid()` 渲染成图，不再交给 shiki（对齐 ZCode `CodeContent` 的 `isMermaidLanguage` 分支）。
6. **Q3 若含行选择/评论**：移植 `enableLineSelection` / `enableGutterUtility` / `lineAnnotations` 与 `unsafeCSS` gutter 定位；本仓库无评论 store，需先决定评论数据落点（可只做「行选择高亮」不做提交）。

**验收**：同一份样例文件，字号 12px、容器撑满、行号 gutter 宽度与 ZCode 一致（CDP 量 `[data-column-number]`）、行 hover 高亮、主题切换不重分词。

### Phase 2：xlsx 引擎替换（引入 `@extend-ai/react-xlsx`）

1. **依赖**：`pnpm add @extend-ai/react-xlsx`，按 ZCode 方式引 WASM url（`?url`）并 `setWasmSource()`。
2. **重写 `TableRenderer`**（或新增 `XlsxWasmRenderer`）：
   - `<XlsxViewer file={buffer} fileName={path} height="100%" isDark readOnly rounded={false} showDefaultToolbar={false} toolbar={renderSheetTabs} loadingState/errorState/fileTooLargeState />`。
   - `XlsxSheetTabs`：`role="tablist"` + `aria-selected` + Home/End/←/→ 键盘导航，样式 `h-7 rounded-md bg-selected`。
   - `isDark` 来自 `useIsDarkTheme()`。
   - `installDocumentLinkSafety` 复用 Phase 0 的模块。
3. **CSV 怎么办**：`@extend-ai/react-xlsx` 只吃 xlsx 二进制。`.csv` 需先转成 workbook（可用现有 SheetJS 读 csv → `XLSX.write(..., {type:"array"})` 产出 ArrayBuffer 再喂给 XlsxViewer），或 CSV 继续走文本高亮。**这是必须明确的决策点。**
4. **旧 `TableRenderer` 的去留**：`FilePreviewSwitch` / `FileList` 都指向它，替换时保持 props 兼容，避免动路由层。

**验收**：多 sheet 切换 + 键盘导航、暗色跟随、列宽/合并单元格与 ZCode 一致。

### Phase 3：`.doc`（视 Q2 决定）

- 选①：不动，`WordRenderer` 的 `legacyOnly` 继续走 `DocumentFallback`。
- 选②：`pnpm add @extend-ai/react-docx`，移植 `useDocxModel` + `DocxEditorViewer` read-only + `pageVirtualization({zoomScale: fit.scale})` + 同一套 fit。**先做一次真 `.doc` 可行性验证**（ZCode 自己也可能失败），验证不过就回退选①。

### Phase 4：验证（tsc / vitest / build / CDP 对照矩阵）

---

## 5. 验证方法

### 5.1 静态检查
`tsc -b` exit 0；`vitest run src/components/ActionPanel src/components/ActionView src/lib`；production build 确认新依赖正确分包（`@pierre/diffs` / WASM 必须懒加载，不能进主 chunk）。

### 5.2 CDP 真实渲染对照（核心）

**必须用静态构建产物**（`vite build --config vite.harness.config.ts` + 本地静态服务），避免 dev server 被同仓库写盘动作整页重载打断（`plans/021/023` 已验证过这个坑）。

对照组：同一份样例文件分别在 **ZCode** 与本仓库渲染，用同一套探针量同一组指标：

| 类型 | 断言指标 |
| --- | --- |
| docx | 页数、纸张 `offsetWidth/Height`（fit 后）、`scale`、wrapper `background/padding`、`section` `box-shadow`、窄面板 `scrollWidth<=clientWidth+2` |
| xlsx | sheet tab 数量/名称、`isDark` 生效（网格底色）、首行单元格文本、键盘 ←/→ 切表 |
| code | 行数、`font-size`、`--diffs-font-size`、gutter 宽度、`w-full` 生效（容器宽 == 面板宽）、行 hover 高亮、`overflow` 模式 |
| doc | 能渲染 / 错误态（记录 ZCode 在真 `.doc` 上的实际行为作为基线） |

**判定标准（写进计划，避免无限追求像素级）**：结构断言全部通过 + 关键尺寸误差 ≤ 2px + 主题/交互行为一致。**不做逐像素 diff**（两侧外壳、字体回退、antd vs 自有组件不同，逐像素必然有差）。

### 5.3 回归
- `forceSource` 仍绕过所有专门预览器且取回内容。
- 路由层 `resolveFilePreviewKind` / `FilePreviewSwitch` 行为不变（`plans/023` 刚统一，不能回退）。
- 媒体 / Markdown / SVG / PDF / PPTX 不受影响。

---

## 6. 风险与坑

1. **`@pierre/diffs` 是 diff 库**，为「代码预览」引入它会连带 worker 池、`shiki-wasm` oniguruma 引擎配置。ZCode 明确记录了「默认 shiki-js 引擎会把 V8 code space 吃满触发 OOM」——**必须一并移植 `preferredHighlighter: "shiki-wasm"`**，否则长时间运行会 OOM。
2. **`@pierre/diffs` 用 Shadow DOM**：行 hover、gutter、行号都在 shadow root 内，外层 CSS 进不去，只能走 `unsafeCSS`。本仓库的 Tailwind 变量能否穿透 shadow root（`--diffs-*` 自定义属性可以，Tailwind 类不行）需要先验证。
3. **`shiki@4` 与 `@pierre/diffs` 的 shiki 依赖版本**可能冲突（pnpm 会装两份，体积翻倍）。需在 Phase 1 第一步验证。
4. **WASM 体积**：`@extend-ai/react-xlsx` + `react-docx` 各带一份 WASM（数百 KB～MB 级）。必须懒加载，并确认 vite 的 `?url` 资源能正确落盘（参考 `pdfjsStaticAssets` 插件的经验）。
5. **safe-delete 沙箱**：`pnpm install` 需要删旧包时可能被 `state lock timeout` 卡住；构建产物目录无法 `rm -rf`。可行做法见 `plans/023` 第 6 条（`rmdir` 清空锁、`[System.IO.Directory]::Delete($path,$true)` 删目录、每次 build 用新 `--outDir`）。
6. **`.doc` 的收益陷阱**（见 1.2）：ZCode 的 legacy 分支走的是 OOXML 解析器，对真 `.doc` 可能同样失败。
7. **CSV 归属**：换 xlsx 引擎后 CSV 需要单独决策（转 ArrayBuffer 或继续文本高亮）。
8. **本仓库无代码预览设置 store**：`CodePreviewSettings` 需要新建；若要设置页，还要动设置 UI。

---

## 7. 交付物清单（按方案 C）

**新增**
- `ui/src/lib/office/previewFit.ts` — `calculateDocxPreviewFit`
- `ui/src/lib/office/documentLinkSafety.ts` — `sanitizeDocumentHref` / `installDocumentLinkSafety`
- `ui/src/lib/codePreviewSettings.ts` — 设置类型 + 默认值
- `ui/src/lib/lazy/diffs.ts` — `@pierre/diffs` 懒加载 + worker 高亮选项
- `ui/src/lib/lazy/xlsxWasm.ts` — `@extend-ai/react-xlsx` 懒加载 + WASM url
- `ui/src/components/ActionPanel/XlsxSheetTabs.tsx` — sheet tab（含键盘导航）

**修改**
- `ActionPanel/WordRenderer.tsx` — 收口重写（Phase 0）
- `ActionPanel/SourceCodeView.tsx` — 换 `@pierre/diffs`（Phase 1）
- `ActionPanel/TableRenderer.tsx` — 换 WASM 引擎（Phase 2）
- `ActionPanel/FilePreviewSwitch.tsx` / `ActionView/FileList.tsx` — 仅 props 兼容调整
- `package.json` / `pnpm-lock.yaml` — 新增依赖

**验证产物（用完即删）**
- `ui/vite.harness.config.ts`、`ui/__preview_harness.html`、`ui/src/__preview_harness.tsx`、`ui/public/__preview_harness/`、`ui/dist-preview-*`、`%TEMP%/previewprobe/`

---

# 执行结果（已落地）

## 最终范围

| 类型 | 采用 | 引擎 |
| --- | --- | --- |
| **docx** | 补齐配置 + 收口逻辑（引擎本就同款） | `docx-preview@0.4.0`（未变） |
| **doc** | 保持下载引导（Q2 决定） | — |
| **xlsx** | 换引擎 | `@extend-ai/react-xlsx@0.17.2`（WASM） |
| **代码** | 换引擎 + 行 hover | `@pierre/diffs@1.5.2`（`shiki-wasm` 引擎） |
| **设置** | 不建设置页，硬编码 ZCode 默认值（Q4） | — |

## 交付物

### 新增

| 文件 | 作用 |
| --- | --- |
| `src/lib/office/previewFit.ts` | `calculateDocxPreviewFit()` / `isSameDocxPreviewFit()`：`scale = min(1, 可用宽/纸宽)`，只缩不放 |
| `src/lib/office/previewFit.test.ts` | 14 条单测（缩放 / 放大钳制 / 非法输入 / 抖动阈值） |
| `src/lib/office/documentLinkSafety.ts` | **docx / xlsx / pptx 共用的唯一**链接安全实现（`sanitizeDocumentHref` + `installDocumentLinkSafety`，含 `window.open` 兜底） |
| `src/lib/office/documentLinkSafety.test.ts` | 纯函数单测（http/https/锚点放行；javascript/data/file/vbscript/控制字符伪装/相对路径拒绝） |
| `src/lib/codePreviewSettings.ts` | `CodePreviewSettings` + `DEFAULT_CODE_PREVIEW_SETTINGS`（github-light/github-dark、行号开、换行关、12px）+ `resolveCodePreviewTheme()` |
| `src/lib/lazy/xlsxViewer.ts` | 懒加载 `@extend-ai/react-xlsx` + `setWasmSource(wasm url)` |
| `src/components/ActionPanel/PreviewErrorBoundary.tsx` | 预览错误边界（`resetKey` 切换文档自动复位） |
| `src/components/ActionPanel/MermaidBlock.tsx` | 从 `MarkdownRenderer` 抽出的 Mermaid 块，Markdown 预览与代码预览共用 |
| `src/components/ActionPanel/DiffsCodeView.tsx` | `@pierre/diffs` 的 `File` 封装（`React.lazy` 独立分包、双主题、行号、行 hover） |
| `src/components/ActionPanel/XlsxSheetTabs.tsx` | sheet tabs（`role="tablist"` + `aria-selected` + Home/End/←/→ 键盘导航） |

### 修改

| 文件 | 改动 |
| --- | --- |
| `ActionPanel/WordRenderer.tsx` | 重写渲染链路：viewport→frame→content 三层 + `ResizeObserver` 适应页宽；wrapper 抹平灰底/padding；scoped 纸张阴影 `0 2px 10px rgba(15,23,42,.08)`；底色改 `--chat-surface-muted`（跟随主题）；接入 `installDocumentLinkSafety` + `PreviewErrorBoundary`；补齐 `docx-preview` 选项；**去掉「高保真预览…」提示条** |
| `ActionPanel/SourceCodeView.tsx` | 内部换成 `DiffsCodeView`；保留 mermaid 特判与 256KB 阈值；**移除换行悬浮按钮**（对齐 ZCode：换行是设置项，非按钮） |
| `ActionPanel/TableRenderer.tsx` | 重写：`XlsxViewer`（只读 / `rounded=false` / `showDefaultToolbar=false` / 自定义 toolbar 只放 sheet tabs / `isDark` 跟随 / loading+error+fileTooLarge 态）；CSV 先经 SheetJS 转工作簿字节再交给同一查看器；接入链接安全与错误边界 |
| `ActionPanel/MarkdownRenderer.tsx` | 本地 `Mermaid` 组件抽出为 `MermaidBlock` 并改为引用 |
| `ActionPanel/PptxRenderer.tsx` | 链接安全 import 从 `@/lib/pptx/documentLinkSafety` 改为 `@/lib/office/documentLinkSafety` |
| `vite.config.ts` | 新增 `worker: { format: "es", rollupOptions: { treeshake: false } }` |
| `package.json` / `pnpm-lock.yaml` | 新增 `@pierre/diffs`、`@extend-ai/react-xlsx` |

### 删除

| 文件 | 原因 |
| --- | --- |
| `src/lib/pptx/documentLinkSafety.ts` | 与新的 `src/lib/office/documentLinkSafety.ts` 功能重复；按项目「单一入口」约定上移合并 |

## 关键踩坑（新增）

1. **vite 的 `worker.format` 必须改成 `es`**。`@extend-ai/react-xlsx` 内含 web worker，且 worker 入口自身有动态 `import()`；vite 6 默认的 `iife` worker 格式**不支持代码分割**，构建直接失败（`Invalid value "iife" for option "worker.format"`）。ZCode 用 vite 8（默认已是 es）所以没暴露这个问题。同时按 ZCode 关掉 worker 子构建的摇树（`treeshake: false`），否则 worker 入口的副作用会被摇成 0B。
2. **`@pierre/diffs` 与仓库现有 `shiki@4.0.2` 能正确去重**（其 peer 声明 `^3.0.0 || ^4.0.0`），`.pnpm` 里只有一份 shiki。`shiki-wasm` 引擎走 `import("shiki/wasm")`，被 vite 拆成独立 chunk（622 kB / gzip 230 kB）。
3. **不建 worker 池也能工作**。ZCode 在应用根部挂了 `DiffsWorkerPoolProvider`；本仓库没挂，`useWorkerPool()` 返回 `undefined` → `@pierre/diffs` 自动回退到主线程高亮。视觉完全一致，代价只是大文件时高亮在主线程。配合既有的 256KB 阈值可接受。**后续若要处理更大文件再补 worker 池。**
4. **`--diffs-bg` / `colorScheme` 必须显式给**。应用暗色是 `.dark` class 驱动，而 `@pierre/diffs` 的 token 依赖 `light-dark()`；不显式指定 `colorScheme` 时暗色下代码会渲染成浅色主题的深色文字。
5. **CSV 走 SheetJS 转工作簿**。`@extend-ai/react-xlsx` 只吃 xlsx 二进制，CSV 需先 `XLSX.read(text)` → `XLSX.write(wb, {type:"array", bookType:"xlsx"})` 再喂给查看器；这样 CSV 仍是表格（比 ZCode 把 CSV 当纯文本更好），且不必维护第二套表格实现。
6. **单表工作簿不显示 tab 条**是正确行为（`tabs.length <= 1` 返回 `null`），与 ZCode 一致；写断言时不要把「CSV 无 tab」当成失败。
7. **`isDark` 的主题承载元素是 `.react-xlsx-viewer`**，不是外层壳。断言主题要看它（明 `rgb(255,255,255)` / 暗 `rgb(17,17,19)`），外层壳本身是透明背景。

## 验证结果

### 静态检查

| 项 | 结果 |
| --- | --- |
| `tsc -b` | **exit 0** |
| `vitest run src/components src/lib src/utils src/hooks` | **495 passed / 1 failed / 496** |
| `vite build --mode production` | **成功** |

唯一失败是**既有基线失败** `GeneralInput > 输入工具条不再展示输出格式入口`（`plans/021`/`023` 已记录），非本轮引入。

### 构建产物（分包正确）

- `@pierre/diffs` → 独立懒加载 chunk（510.22 kB / gzip 128.27 kB）；`shiki/wasm` 引擎 chunk 622.33 kB。
- `@extend-ai/react-xlsx` → 独立懒加载 chunk（2.34 MB）+ `duke_sheets_wasm_bg-*.wasm` 4.4 MB + `xlsx-worker-*.js`。
- 入口 chunk 中只出现动态 `import()` 引用，无实现代码。
- `pdfjs/{cmaps:169, standard_fonts:16}` 仍正确落盘；无 `dummy-non-existing-folder` 野目录。

### CDP 真实渲染矩阵

用**静态构建产物**驱动真实 Chrome，1400×1000，浅色 + 暗色各跑一遍，样例全部真实（python-docx 生成含表格与安全/危险超链接的 docx；SheetJS 生成 3 表 xlsx；真实源码文件作代码样例）。

| 用例 | 断言 | 结果 |
| --- | --- | --- |
| docx 浅色 / 暗色 | 渲染出页面 | PASS ×2 |
| docx 浅色 / 暗色 | 纸张阴影已换成浅灰 `rgba(15,23,42,0.08)` | PASS ×2 |
| docx 浅色 / 暗色 | wrapper 去掉灰底与 padding（`rgba(0,0,0,0)` / `0px`） | PASS ×2 |
| docx 浅色 / 暗色 | 适应页宽：`frameW <= clientW`（1400 宽下 816=816；**520 宽下缩到 456，scale 0.5588**） | PASS ×2 |
| docx 浅色 / 暗色 | 无横向溢出（`overflowX = 0`） | PASS ×2 |
| docx 浅色 / 暗色 | **危险链接被摘除**（`javascript:` 共 0 个、`aria-disabled` 1 个、安全 https 链接保留 1 个） | PASS ×2 |
| docx 浅色 / 暗色 | 底色跟随主题（浅 `rgb(241,241,243)` / 暗 `oklch(0.25 0.016 75)`） | PASS ×2 |
| code 浅色 / 暗色 | 用 `@pierre/diffs` 渲染 | PASS ×2 |
| code 浅色 / 暗色 | 字号 12px（`--diffs-font-size=12px`） | PASS ×2 |
| code 浅色 / 暗色 | **容器撑满面板**（hostW=1400 == viewportW=1400，不再限宽 920px） | PASS ×2 |
| code 浅色 / 暗色 | 等宽字体已透传（`var(--font-mono)` 实际解析为 JetBrains Mono 链） | PASS ×2 |
| code 浅色 / 暗色 | 行号 gutter 完整（251 行 / maxLine 251） | PASS ×2 |
| code 浅色 / 暗色 | `colorScheme` 跟随主题（light / dark） | PASS ×2 |
| mermaid 浅色 / 暗色 | `.mmd` 渲染成图（svg 333×438）而不是高亮文本 | PASS ×2 |
| xlsx 浅色 / 暗色 | WASM 查看器挂载（canvas 2312×1891） | PASS ×2 |
| xlsx 浅色 / 暗色 | sheet tabs = `["对齐清单","数据","附加"]` | PASS ×2 |
| xlsx 浅色 / 暗色 | **主题跟随**（明 `rgb(255,255,255)` / 暗 `rgb(17,17,19)`） | PASS ×2 |
| xlsx 浅色 / 暗色 | 点击切换工作表（对齐清单 → 数据） | PASS ×2 |
| xlsx 浅色 / 暗色 | **方向键切换工作表**（数据 → 附加） | PASS ×2 |
| csv | WASM 查看器挂载 + 单表不显示 tab 条 + 主题跟随 | PASS ×3 |
| 全部用例 | 无控制台异常 | PASS ×13 |

**合计 68 / 68 PASS。**

## 有意保留的差异

- **`.doc`**：**已落地为 WASM 预览**（见「追加实现：`.doc` 预览」小节）。`WordRenderer` 对 `.doc` 改走 `LegacyDocCanvas`（`@extend-ai/react-docx` 的 `DocxEditorViewer` `mode="read-only"`，主线程预解析 `parseDocx`+`buildDocModel` 后作为 `useDocxEditor({starterModel})` 载入，**完全跳过 worker**）。与 ZCode `previewPaneOfficeLegacyDocContent` 同一套引擎与 API。
- **256KB 阈值**：超过则停用高亮并提示下载。ZCode 没有这个上限；本仓库没挂 worker 池，超大文件在主线程高亮会卡死，保留阈值更安全。
- **换行开关**：改为设置项语义（硬编码 `false`），移除了原来的悬浮按钮 —— 对齐 ZCode（ZCode 的换行是设置页里的开关，不是预览内的按钮）。
- **docx 错误态**：失败走 `DocumentFallback`（带下载按钮），比 ZCode 的纯文字 error 更友好。

## 追加实现：`.doc` 预览（Phase 3 重新开启）

> 用户后续明确要求实现 `.doc` 预览，推翻 Q2 原「保持下载引导」决定。结论先行：**ZCode 能打开 `.doc`**，本仓库已对齐到同一引擎与 API。

### 引擎与调用链

- 依赖：`@extend-ai/react-docx@0.8.1`（与 ZCode 同版本）。
- 懒加载入口：`ui/src/lib/lazy/legacyDocImport.ts`
  - `loadLegacyDocModule()`：`import("@extend-ai/react-docx")` + `import(".../docx_wasm_bg.wasm?url")`，在解析前 `setWasmSource(wasmModule.default)`。
  - `buildLegacyDocModel(buffer)`：`parseDocx(buffer)` → `buildDocModel(pkg)` → `ensureDocModelBlockIds(...)`。
- 渲染：`ui/src/components/ActionPanel/LegacyDocCanvas.tsx`
  - `useDocxEditor({ starterModel: model, initialDocumentTheme: "light" })` + `<DocxEditorViewer mode="read-only" pageVirtualization={{ zoomScale: fit.scale }} pageGapBackgroundColor="transparent" />`。
  - 外层复用与 `.docx` 相同的 viewport→frame→content 三层 + `ResizeObserver` 适应宽度（只缩小不放大），并把 `fit.scale` 同步给 `pageVirtualization.zoomScale`（react-docx 虚拟列表不识别 CSS transform，必须同步否则末页不挂载）。

### 为什么不用 `useDocxModel` / `file` prop

`useDocxModel(buffer)` 与 `<ReactDocxViewer file={...}>` 内部走 `importDocxBuffer()` → 浏览器 `new Worker(new URL("./docx-import-worker.js", import.meta.url))`。
该相对路径被 vite 依赖预打包后会解析到 404，与 `@extend-ai/react-xlsx` 上一轮踩的 worker 坑**完全相同**（见「上线后修复：表格预览」小节）。
而 `DocxEditorViewer` 的 `model` 入口（这里用 `useDocxEditor({ starterModel })` 载入预构建模型）**完全跳过解析与 worker**，所以自己 `parseDocx`+`buildDocModel` 再喂进去，从根上避开 worker。

### 为什么不直接「转 `.docx` 字节 → docx-preview」

最初试过 `parseDocx → packageToArrayBuffer → docx-preview.renderAsync`：文本能全拿到，但**分页信息在转换中丢失**——多页 `.doc` 只渲染出 1 个 `<section>`（1056px、`overflow:hidden`），第 2 页起被裁掉（同内容 `.docx` 是 3 页）。故必须用 react-docx 自己的排版引擎。

### 路由

`resolveFilePreviewKind()` 把 `.doc` 判为 `doc` → `FilePreviewSwitch` 的 `case "docx": case "doc":` → `<WordRenderer legacyDoc={kind === "doc"} />` → `LegacyDocCanvas`。`WordRenderer` 的 `legacyOnly` prop 已移除（不再有下载引导分支）。

### 验证（dev + 静态构建双覆盖）

| 用例 | 模式 | 页数 | worker 请求 | 失败请求 | 控制台错误 | 结果 |
| --- | --- | --- | --- | --- | --- | --- |
| `preview-test.doc` | dev (3400) | 3 | 0 | 0 | 0 | ✅ PASS |
| `preview-test.doc` | 静态构建 (3401) | 3 | 0 | 0 | 0 | ✅ PASS |
| `real-world.doc`（真实中文文档） | dev (3400) | 3 | 0 | 0 | 0 | ✅ PASS |
| `preview-test.docx`（对照，确认未回归） | dev (3400) | 3（`<section>`） | 0 | 0 | 0 | ✅ PASS |

- `tsc -b` 全绿（0 error）。
- 两个模式都验证：因 xlsx worker bug 只在 dev 出现，`.doc` 同样 dev + 静态双跑；本实现根本不碰 worker，两种模式均 0 worker 请求。

## 临时验证产物（已清理）

`.doc` 验证阶段重新启用了同一套 harness：`ui/__preview_harness.html`、`ui/src/__preview_harness.tsx`、`ui/vite.harness.config.ts`、`ui/public/__preview_harness/`（含 `preview-test.doc` / `preview-test.docx` / `real-world.doc` 样例），以及 `%TEMP%/docprobe/` 下的 CDP 探针（`cdp.mjs` / `probe.mjs` / `probe-docx.mjs` / `inspect3.mjs` / `serve.mjs`）与静态服务脚本。验证完成后这些均会被删除，`ui/dist-preview-harness/` 亦删除，3400 / 3401 端口释放，`ui/dist/`（既有产物）不触碰。

---

# 上线后修复：表格预览 `Worker request failed.`

## 现象

用户在项目里打开 `.xlsx` / `.xlsm` / `.xls` 全部报「内容不可读取 · Worker request failed.」。
注意：上面 68/68 的 CDP 矩阵**当时是全绿的** —— 因为矩阵跑在**静态构建产物**上，
而这个 bug 只在 **vite dev server** 下出现。这是「只在静态产物上验证」的一个盲区：
只要存在 dev / build 两条不同的资源解析路径，两类都得覆盖。

## 根因

`@extend-ai/react-xlsx` 用相对 `import.meta.url` 的方式建 worker：

```js
this.worker = new Worker(new URL("./xlsx-worker.js", import.meta.url), { type: "module" });
```

vite dev 会把 `@extend-ai/react-xlsx` **预打包**进 `node_modules/.vite/deps/`，
于是 `import.meta.url` 变成 `/node_modules/.vite/deps/@extend-ai_react-xlsx.js`，
worker 被解析成 `/node_modules/.vite/deps/xlsx-worker.js` —— **该文件不存在（实测 404）**，
而真实文件在 `/node_modules/@extend-ai/react-xlsx/dist/xlsx-worker.js`（实测 200）。

worker 加载失败触发 `error` 事件 → 库统一 `reject(new Error("Worker request failed."))` →
落到我的 `errorState`，显示「内容不可读取」。

vite 自己在日志里也给出了同一结论：

```
The file does not exist at "node_modules/.vite/deps/xlsx-worker.js" which is in the
optimize deps directory. The dependency might be incompatible with the dep optimizer.
Try adding it to `optimizeDeps.exclude`.
```

## 试过的方案与为什么放弃

| 方案 | 结果 |
| --- | --- |
| `optimizeDeps.exclude: ['@extend-ai/react-xlsx']` | worker 路径修好了，但**立刻暴露第二个问题**：排除预打包后，包的裸 ESM 直接引入 CJS 依赖 `regl` → `SyntaxError: ... regl.js does not provide an export named 'default'` |
| 上面 + `optimizeDeps.include: ['regl']` | **无效**。vite 仍把 `regl` 重写成原始路径 `/node_modules/.pnpm/regl@2.1.1/.../regl.js`，没有走预打包的 interop 版本 |

## 最终修复

`ActionPanel/TableRenderer.tsx` 的 `XlsxViewer` 加 **`useWorker={false}`**：

```tsx
<XlsxViewer
  ...
  readOnly
  // 关掉库内置的解析 worker：dev 下依赖预打包会让 ./xlsx-worker.js 解析到不存在的
  // /node_modules/.vite/deps/xlsx-worker.js（404）→ worker error → 库抛
  // `Worker request failed.`。关掉后解析回到主线程（同一个 WASM 模块）。
  useWorker={false}
  ...
/>
```

依据是库内部的分支：

```js
const workerSupported = useWorker && typeof Worker !== "undefined" && canUseConfiguredWasmSourceInWorker();
```

`workerSupported` 为 false 时 `XlsxWorkerClient` 根本不会被实例化，worker 请求完全不发生，
解析走主线程 + `setWasmSource(wasmUrl)` 配好的 WASM 模块。**dev / build 行为一致。**

代价：工作簿解析从 worker 挪到主线程（预览场景通常毫秒级到几十毫秒，可接受）。
ZCode 是开着 worker 的（它用 vite 8，预打包已能正确产出 worker 文件）—— 这里是一个**性能上的**
非对齐，视觉结果不受影响。

顺带：`vite.config.ts` 的 `worker: { format: 'es' }` **必须保留**，那是 build 路径的要求
（见「关键踩坑」第 1 条），与本次 dev 修复是两件事。

## 修复后验证

在 **vite dev server**（不是静态产物）下用 CDP 实测：

| 文件 | canvas | sheet tabs | 控制台错误 |
| --- | --- | --- | --- |
| `sample.xlsx` | ✅ | `["对齐清单","数据"]` | 无 |
| `sample.xlsm` | ✅ | `["Sheet1","附加"]` | 无 |
| `sample.xls` | ✅ | `["Sheet1","附加"]` | 无 |
| `sample.csv` | ✅ | 单表不显示 tab（预期） | 无 |

网络侧确认**没有任何 `xlsx-worker.js` 请求**，失败请求只剩 `favicon.ico` 404。

回归：`tsc -b` exit 0；`vitest run src/components/... src/lib src/utils` **281 passed**；
production build 成功（`xlsx-worker-*.js` 仍被产出但不再被请求；`pdfjs/{cmaps:169, fonts:16}` 正常）。

## 教训（写进方法学）

- **CDP 验证不能只跑静态产物**。dev 与 build 的依赖解析路径不同（预打包 vs 打包），
  任何「依赖内部用 `new URL(..., import.meta.url)` / `new Worker(...)`」的库都可能在两边表现不一致。
  后续引入这类库时，dev 和 build **都要验一遍**。
- 判定「能用」的标准要包含**网络侧的失败请求**（`Network.responseReceived` 的 4xx /
  `Network.loadingFailed`），不能只看 DOM 是否长出元素 —— 本次若不抓网络，
  光看「canvas 没出来」是定位不到根因的。
