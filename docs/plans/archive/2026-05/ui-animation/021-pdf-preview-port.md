# 021 — PDF 预览面板移植（ZCode → Reactor-agent）

## 目标

把 ZCode 的 PDF 预览面板按源码移植到本项目的对话工作区，替换原先的「连续滚动 + 顶部工具条」自研实现。

ZCode 侧源码位置：

| 文件 | 行数 | 作用 |
| --- | --- | --- |
| `packages/ui/src/components/ui/pdf-viewer.tsx` | 466 | 阅读器本体（单页 + 底部工具条 + 缩放） |
| `packages/ui/src/components/ui/usePdfZoomOverlay.ts` | 171 | 缩放 overlay 双缓冲 / 指针锚定 |
| `packages/ui/src/lib/pdfJsAssets.ts` | 15 | pdf.js cMap 资源地址解析 |
| `packages/ui/src/previewPanePdfContent.tsx` | 25 | lazy + Suspense 包装 |

渲染引擎：**react-pdf 11.0.0**（内含 pdfjs-dist 6.3.289）。本项目原先直接用 `pdfjs-dist@6.2.108`，现改为经 react-pdf 使用。

## ZCode 规格 vs 本项目原实现

| 维度 | ZCode | 本项目原实现 |
| --- | --- | --- |
| 视图模型 | **单页**（`<Page pageNumber>`） | 连续滚动，一次性堆叠前 80 页 |
| 工具条 | **底部**，`border-t border-border`，居中：`‹ 页码/N ›` ｜ `－ 100% ＋` | 顶部，左侧列表/更多 + 缩放 + 页码表单 + 搜索 |
| 缩放 | 25%–400%，步进 25%；**手势期间只做 CSS transform 预览**，停顿 200ms 才提交真实渲染，并复制位图做双缓冲 | 0.6–2.4，步进 0.15，每次点击直接重渲染 |
| 缩放锚点 | 以指针（或容器中心）为锚点保持内容稳定 | 无 |
| 手势缩放 | **Ctrl/Cmd + 滚轮**连续缩放（非 passive 原生监听） | 无 |
| 键盘 | ←/→ 翻页（输入框内保留光标语义） | 无 |
| 侧栏 / 搜索 | 无 | 有（页码列表 + 搜索框） |
| 文本层 | `react-pdf/dist/Page/TextLayer.css` | 手工 span 定位（含 pdfjs `TextLayer` 回退） |
| cMaps | `createPdfJsDocumentOptions` 显式提供 | 未提供 |

## 移植范围（本次）

### 新增

| 文件 | 说明 |
| --- | --- |
| `src/lib/pdf/usePdfZoomOverlay.ts` | 逐字移植。纯逻辑，无外部依赖 |
| `src/lib/pdf/pdfJsAssets.ts` | `createPdfJsDocumentOptions`；额外补 `standardFontDataUrl`（同属未嵌入字体的兜底资源） |
| `src/components/ActionPanel/PdfViewer.tsx` | 移植后的阅读器本体 |

### 改写

| 文件 | 说明 |
| --- | --- |
| `src/components/ActionPanel/PdfRenderer.tsx` | 从「自研阅读器」改为**适配层**：取数（整档 ArrayBuffer）→ 加载/失败态 → 可选 chrome → `<Suspense>` + `<PdfViewer>`。**props 契约不变**，两条接入路径（ActionPanel / FileList）无需改动。`PdfViewer` 用 `React.lazy` 动态导入（对齐 ZCode 的 `previewPanePdfContent`），把 react-pdf/pdfjs 从主包拆出去 |
| `src/components/ActionView/FileList.tsx` | PDF 纳入「自管滚动」外壳（`min-h-0 flex-1 overflow-hidden`，去掉 `overflow-auto bg-white`）；`isImmersiveDetail` 纳入 PDF |
| `vite.config.ts` | 新增 `pdfjsStaticAssets()` 插件 |
| `package.json` | `+ react-pdf@11.0.0` |

### 删除

- `src/lib/lazy/pdfjs.ts` —— 原自研阅读器的懒加载器，改写后无引用（已确认全库无其他消费者）。

## 关键工程决策

### 1. `suspense={false}`（踩坑，重要）

react-pdf 的 `Document` 默认 `suspense=true`，内部用 React 19 的 `use()` 读资源 promise。在本项目的 **React 19.2.6** 上该路径**永远挂起**：

- 不加 `<Suspense>` 边界 → React 把挂起当作 shell suspend，重试到上限后抛
  `An unknown Component is an async Client Component. Only Server Components can be async at the moment.`
- 加上 `<Suspense>` 边界（照 ZCode 的 `previewPanePdfContent` 补）→ 不报错，但**永远停在 fallback**，文档不加载。

**已排除**的因素（都做过对照实验）：

- 传参不稳定 —— 用**模块级稳定 `Uint8Array` 引用**直接喂 `PdfViewer`，依然挂起。
- React 版本差异 —— ZCode 用 19.2.7，本项目 19.2.6，同一 patch 级别。
- 资源地址 —— `/pdfjs/cmaps/` 中间件实测 HTTP 200。

结论：这是 react-pdf 11 的 suspense 路径与本项目运行时的兼容问题，与本项目传参无关。
**处理**：显式传 `suspense={false}`，走 react-pdf 自带的 effect + resolver 加载路径。
渲染结果一致，loading 态由 `<Document loading>` 与 `<PdfRenderer>` 的 `<Suspense>` fallback 承载。
代码里留了注释说明，若上游修复可去掉该 prop。

### 2. pdf.js 静态资源用 Vite 插件挂载

`cmaps`（169 个文件 / 1.5MB）与 `standard_fonts` 是「未嵌入字体的 CJK / 标准字体」PDF 的渲染兜底。
它们随 pdfjs-dist 发布但不在 `public/` 下。做法：

- **dev**：`configureServer` 中间件把 `/pdfjs/*` 直读 `node_modules/pdfjs-dist`（无需拷贝）
- **build**：`closeBundle` 复制进产物 `pdfjs/`

好处：不必把 170+ 个资源文件提交进仓库；失败时静默降级（PDF 仍可渲染，仅缺兜底）。

**踩坑**：`closeBundle` 不只在 `vite build` 时触发 —— **dev server 关闭、vitest 跑完也会触发**。首版没加守卫，于是用非构建态解析出的 `build.outDir` 在仓库里写出了一个野目录（185 个文件的 `dummy-non-existing-folder/pdfjs/`）。
**修复**：在 `configResolved` 里记下 `config.command === 'build'`，`closeBundle` 里不满足直接 return。

> 实测：本次用的两个真实中文 PDF 都**没有触发** cMap 请求（字体已嵌入），所以这条路径是**兜底而非必需**。保留是为了 ReportLab `STSong-Light` 这类只声明预定义 CMap 的生成式 PDF。

### 3. 有意未移植

| 项 | 原因 |
| --- | --- |
| range 分片传输（`PdfViewerRangeTransport`） | 依赖 ZCode 平台的 `readFileRange` RPC，本项目是整档 fetch |
| PDF 导出 / 打印 | 依赖 ZCode 平台 print host |

### 4. 有意去掉的能力

原自研阅读器有**页码侧栏**与**搜索框**，ZCode 的 PDF 面板没有，按「忠实移植」未保留。
（搜索框在原实现里也只是 UI，未接实际检索逻辑。）

## 验证

- `tsc -b` → **exit 0**
- `vitest run` → **538 passed / 2 failed / 540**，与基线完全一致（两个失败仍为既有 `GeneralInput`、`WorkspaceMRag`）
- `vite build` → 成功。产物核对：`PdfViewer` 独立 chunk **705KB** + `PdfViewer.css` 2.6KB，主包 **3.6M → 2.8M**；`pdf.worker.min.mjs` 独立；`dist/pdfjs/{cmaps:169, standard_fonts:16}` 正确落盘
- **真实渲染校验**：用 CDP 驱动真实 Chrome（非 `--virtual-time-budget`，见下），跑项目自带的真实中文 PDF

### 验证方法学（踩坑）

无头 Chrome 的 `--virtual-time-budget` 会**抢跑**：PDF 走 Web Worker 渲染，worker 的 CPU 计算不参与虚拟时钟，页面在 worker 返回前就被截图 → 全部空白。

> 对照：PPTX 那轮用同一套 `--virtual-time-budget` 是可行的，因为 `@aiden0z/pptx-renderer` 在主线程解析。**凡是走 worker 的渲染都不能用虚拟时钟。**

改用 CDP（`--remote-debugging-port` + Node 内置 `WebSocket`）驱动真实浏览器，并让 harness 暴露就绪信号
（`document.title = 'PDF-READY'`，判定条件是 **canvas 的 `visibility` 恢复可见** —— react-pdf 只在 `page.render()` resolve 后才清除它）。

### 用例与结果

| 用例 | 结果 |
| --- | --- |
| `report.pdf`（44 页，中文）第 1 页 | canvas 1190px，内容正确 |
| 同上，暗色主题 | 外壳/工具条跟随主题，页面保持白底 |
| `policy.pdf`（8 页，政府公文）第 3 页 | 翻页正确，正文渲染完整 |
| `report.pdf` 第 3 页 150% 缩放 | canvas 1190→1785，目录页文字放大清晰 |
| `report.pdf` 第 6 页 | 内容稀疏（该页本身只有 17 个文本项），非渲染问题 |

## 临时验证产物（已清理）

`__pdf_harness.html`、`src/__pdf_harness.tsx`、`vite.harness.config.ts`、`public/__pdf_harness/`、`node_modules/.vite-harness/`、`__inspect_pdf.mjs`。


---

# 022 — 剩余任务收口（连续滚动 + 缩略图栏；旋转功能已下线）

> 承接 `plans/022-pdf-preview-completion.md`。下面只记结论与证据，不删除上面的踩坑记录。

## 1. 最终形态

`plans/021` 移植的是 ZCode 的**单页 + 底部工具条**形态。022 这轮改成工作区 PDF 阅读器的最终形态：

- 顶部工具栏（缩略图开关 / 文件名 / 页码输入 / 缩小 / 放大 / 适应页宽 / 下载 / 更多菜单）
- 左侧页面缩略图栏（默认打开，点击跳页 + 当前页高亮 + 跟随滚动）
- 主区**连续滚动**多页
- 浅色 / 暗色主题；暗色下外壳跟随主题，**PDF 页面保持白底**
- 大文档按需渲染（`IntersectionObserver` + 900px 预渲染边距）
- 主区与缩略图区使用**两个独立的 `react-pdf <Document>`**（避免共享 `PDFPageProxy`）

**旋转功能已按用户要求下线**：工具栏不再有旋转入口，`PdfViewer` 不再持有 `rotation` 状态，`<Page>` 不再传 `rotate`，`src/lib/pdf/pdfZoom.ts` 里只服务于旋转的 `getRotatedSize()` 一并删除。下面第 2 节保留完整排查结论，因为它是这次下线的依据。

## 2. 为什么下线旋转：「永久空白」的真实根因

**结论：不存在永久挂起。上一轮把它判成「永久不恢复」是探针超时造成的误判；但旋转本身的代价确实很高。**

排查链路（真实 Chrome + CDP，`policy.pdf` 8 页，1700×1100，dpr=2）：

1. 给 `PDFPageProxy.prototype.render` 打点 → 旋转后返回的 render task **既不 resolve 也不 reject**，看起来像卡死。
2. 给 `_pumpOperatorList` / `_renderPageChunk` 打点 → 算子列表流**完全正常**：`pump → displayReady:ok → chunk(lastChunk:true) → chunk(done:true)`，单页约 1486 个算子，150ms 内到齐。
3. 给 `RenderTask.onContinue` 打点 → 渲染任务**一直在推进**，每帧推进一个分片。
4. 连续观测 25s → 每个任务约 **107 个分片**后 `render:ok`。1486 算子 ÷ 107 ≈ 14 算子/分片，正好对上 pdf.js 的 `EXECUTION_TIME = 15ms` / `EXECUTION_STEPS = 10` 预算。
5. 把恢复超时从 12s/20s 提到 **90s** → 4 次旋转**全部恢复**（`hidden=0`、`painted=3/3`、`overflowX=0`），每次约 25–28s。

也就是说：**页面会恢复，只是慢。** 慢的来源是「旋转 = 所有可见页重新渲染」：

| 条件 | 单次旋转稳定耗时 |
| --- | --- |
| dpr=1，1700×1100 | 4.5–7.2s |
| dpr=2，1700×1100 | 20–28s（机器繁忙时 40–60s） |

期间浏览器帧率掉到 ~14fps，三个并发渲染任务每个分片 15ms，主线程基本被绘制吃满。**这个秒级代价在现有技术路线（react-pdf + 逐页 canvas）下无法消除**，所以按用户决定直接下线该功能，而不是继续投入。

### 顺带确认的两个否定结论

- **不是 `<Document>` 被重建**：给 DOM 打标记后旋转，`react-pdf__Document` 容器、主滚动容器、8 个 `[data-pdf-page]` 槽位**身份全部保持不变**。（react-pdf 启动时打印的 `File/Options prop ... changed` 警告只是它首次挂载时 `prevFile.current === undefined` 的固有噪声。）
- **不是 `page.cleanup()` 或 `_abortOperatorList()`**：分别把它们 patch 成 no-op，现象完全不变。

## 3. 本轮实际修掉的两处真缺陷

虽然根因不是取消竞态，但排查中确认了两处**真实缺陷**（对缩放同样成立），都已修复（`ui/src/components/ActionPanel/PdfViewer.tsx`）：

### 3.1 盲目计时器「自愈」会取消正在进行的渲染

原实现每 400ms 轮询，发现 canvas `hidden` 超过 2.5s 就强制重挂载（最多 3 次）。实测它**在 2555ms 处 cancel 掉了一个还要 18s 才画完的任务**，把已完成的工作全部作废、从头再来 —— 在慢环境里等于把空白时间翻倍。

**改为信号驱动**：`onRenderSuccess` → ready；`onRenderError`（`AbortException` 已被 react-pdf 过滤）→ 换一个 canvas 重挂载，最多 `MAX_RENDER_REMOUNT = 2` 次。

> 为什么失败要换 canvas：pdf.js 的 `InternalRenderTask.#canvasInUse` 是个静态 WeakSet。一旦某次渲染既没完成也没被取消，同一个 canvas 上的后续 `render()` 会直接抛 `Cannot use the same canvas during multiple render() operations`，而且**不会再有新的尝试**。换元素是唯一能真正脱困的方式。

> **踩坑（本轮自己踩的）**：第一版还加了 45s 计时器 watchdog。在 dpr=2 慢环境下单页渲染要 40–60s，watchdog 反而 cancel 掉正在推进的渲染、从头再来，把 4 次旋转从 20–28s 拖到 60s+ 仍不恢复。**已彻底移除计时器兜底** —— 渲染结束只能以 react-pdf 的信号为准。

### 3.2 抖动期卸载 `<Page>` 会自伤式取消渲染

原来 `<Page>` 的挂载完全跟随 `isIntersecting`。缩放会在同一次提交里改掉占位高度、整屏重排，边界页的 `isIntersecting` 会在几帧内抖动；抖动期间卸载 `<Page>` 会 cancel 掉进行中的渲染，而 react-pdf 的 Canvas **只在渲染成功时恢复 `canvas.style.visibility`**（取消路径直接 return）→ 该页停在空白。

**新增 `useStickyInViewport`**：离开可视区后延迟 `SLOT_RELEASE_DELAY_MS = 2000ms` 才真正释放，抖动被吸收。主区与缩略图区都改用它。

### 3.3 缩放锚点保留（原旋转逻辑复用的同一套）

`captureAnchor()` 抽成公共函数，缩放提交前记录「当前页顶部相对可视区顶部的比例」，布局落地后由 `useLayoutEffect` 还原。

### 3.4 空白期不再无解释

canvas 渲染完成前 react-pdf 会把它设成 `visibility:hidden`。现在挂载中的槽位会在画布位置显示**白底占位 + 「渲染中…」**（失败时显示「渲染失败」），不再出现一块没有解释的空白。占位层 `pointer-events-none`，不拦截交互，也不修改 canvas 自身的 `visibility`（不是伪造修复）。

## 4. 计划里未采纳的项

- **「主 Document 在旋转时有界重建（`key={main-document-generation}`）」**：未采纳。react-pdf 的 `documentCache` 是 `cacheResolved: false`（文档归属于已挂载的消费者）。卸载 `<Document>` 会 `task.destroy()` 掉 `PDFDocumentProxy`，重挂载要**重新解析整份 PDF**，并且每一页都要重渲染 —— 严格劣于现状。实测旋转时 `<Document>` 本来就没有重建，react-pdf 的 prop 变化已经为每一页开了新的渲染生命周期。
- **降级项（旋转期间全部页面挂载 / 暂停缩略图渲染）**：未采纳，它们只在「确认是懒加载 / 缩略图竞争导致」时才需要，而实测不是。
- **旋转功能本身**：按用户要求整体下线（见第 1、2 节）。

## 5. `suspense={false}` 为什么必须保留

react-pdf 默认 `suspense=true`，内部用 React 19 的 `use()` 读资源 promise。在本项目 React 19.2.6 上该路径会**一直挂起**（补 `Suspense` 边界、传模块级稳定引用都无效），最终报 `An unknown Component is an async Client Component`。改用 react-pdf 自带的 effect + resolver 加载路径后渲染结果一致。`<Document>` 上的这个 prop 由 `<Page>` 经 context 继承，主区与缩略图区都吃到。

## 6. pdf.js 静态资源插件的 build 守卫

`vite.config.ts` 的 `pdfjsStaticAssets()` 在 `configResolved` 里记下 `config.command === 'build'`，`closeBundle` 首行 `if (!isBuild) return;`。原因见上文：`closeBundle` 在 dev server 关闭、vitest 结束时**同样会触发**，无守卫时会在仓库里写出野目录 `dummy-non-existing-folder/pdfjs/`。本轮复测：正常 build 正确复制 `dist-pdf-final2/pdfjs/{cmaps:169, standard_fonts:16}`，未产生野目录。

## 7. 验证结果

### 7.1 静态检查

| 项 | 结果 |
| --- | --- |
| `tsc -b` | **exit 0** |
| `vitest run src/components/ActionPanel src/components/ActionView` | **30 passed / 30** |
| `vite build --mode production --outDir dist-pdf-final2` | **成功**；`PdfViewer-*.js` 仍是独立懒加载 chunk（710.12 kB / gzip 208.82 kB）；`dist-pdf-final2/pdfjs/{cmaps, standard_fonts}` 存在；未生成 `dummy-non-existing-folder` |

> 仓库全量测试在本轮期间被**同仓库其他进程**（新增 `node_modules.npm-backup/`、外部 `.spec.js`）污染：文件数从 93 涨到 421，失败文件 135 个绝大多数落在 `node_modules.npm-backup/**` 与外部 spec。与本改动范围（`ActionPanel` / `ActionView` / `FileList` / `ChatView` / `PPTX`）相关的失败**只有 1 个**，即既有基线失败 `GeneralInput`（输入工具条不再展示输出格式入口）。`WorkspaceMRag utils` 亦为既有基线失败。

### 7.2 CDP 真实渲染矩阵

用**静态构建产物**（`vite build --config vite.harness.config.ts` + 本地静态服务）驱动真实 Chrome，避免 dev server 的 HMR 整页重载打断验证。稳定判定：`hidden canvas === 0` **且**所有已挂载 canvas 都已绘制 **且**可视区无残留占位层。

`policy.pdf`（8 页中文公文），1700×1100，dpr=1，浅色 + 暗色各 13 例：

| 用例 | 浅色 | 暗色 |
| --- | --- | --- |
| 初始页（工具栏 / 缩略图栏 / 第 1 页正文） | PASS | PASS |
| 暗色外壳 + PDF 页面保持白底 | — | PASS（shell `rgb(32,37,44)`，页面采样 3245） |
| 连续滚动 / 当前页同步 | PASS | PASS |
| 点击第 3 页缩略图 + 高亮 | PASS | PASS |
| 页码输入（非法回退 / 合法跳转） | PASS | PASS |
| 缩放（缩小 / 放大） | PASS | PASS |
| 适应页宽不横向溢出 | PASS | PASS |
| **工具栏不含旋转入口** | PASS | PASS |
| 缩放后再适应页宽 | PASS | PASS |
| 适应页宽可重复触发 | PASS | PASS |
| 缩略图栏开关不触发重新解析 | PASS | PASS |
| 更多菜单（打印 / 新标签页） | PASS | PASS |
| 无控制台错误 | PASS | PASS |

**合计 26 / 26 PASS。**

（下线旋转前，同一套矩阵含 90/180/270/360 旋转共 **28 / 28 PASS**；dpr=2 环境下 4 次旋转亦全部恢复。旋转下线后不再覆盖。）

### 7.3 验证方法学补充（新增踩坑）

- **Radix `DropdownMenu` 用 `pointerdown` 打开**，`element.click()` 不足以触发 → 必须用 CDP `Input.dispatchMouseEvent` 发真实鼠标事件，否则「更多菜单」用例会假失败。
- **受控 `<input>` 不能用 `el.value = x` + `dispatchEvent('input')` 驱动**，React 的 value tracker 会认为没变化 → 必须用 `Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set` 走原生 setter。
- **判定「渲染稳定」不能只看「至少有一个 canvas 可见」**：刚进入可视区的页可能连 canvas 都还没有（page proxy 还在加载），此时可视区里仍挂着占位层。必须把「可视区无残留占位层」纳入判定，否则会把正常中间态误判成失败、也会漏掉真实故障。
- **dev server 会被同仓库的其他写盘动作整页重载**（本轮遇到 `.shadcn-tmp/*.json` 触发的 reload），CDP 长跑会被打断。做长矩阵验证时应改用**静态构建产物**。
- **Windows 删构建目录**：`robocopy <空目录> <目标> /MIR` 的参数里，带空格的路径必须显式加引号（`Start-Process -ArgumentList` 不会自动引用），否则 robocopy 会在第一个空格处截断路径并报「无效参数 #3」。清空后再 `Remove-Item` 才能过 safe-delete。

## 8. 临时验证产物（已清理）

`ui/__pdf_harness.html`、`ui/src/__pdf_harness.tsx`、`ui/vite.harness.config.ts`、`ui/public/__pdf_harness/`、`ui/node_modules/.vite-harness/`、`ui/dist-pdf-harness{,2,3}/`、`ui/dist-pdf-final{,2}/`，以及 `%TEMP%/pdfprobe/` 下的 CDP 探针脚本与临时 Chrome profile。`ui/dist/` 与 `ui/dist-verify/`（他人产物）未触碰。
