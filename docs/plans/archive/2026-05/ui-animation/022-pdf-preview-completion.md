# 022 — PDF 预览面板剩余任务执行计划

## 1. 任务目的

继续完成 PDF 预览面板的重构与交付验证，使工作区中的 PDF 阅读器稳定达到目标效果：

- 顶部工具栏；
- 左侧页面缩略图栏；
- 连续滚动多页；
- 当前页高亮与页码跳转；
- 缩放、适应页宽、旋转；
- 下载、打印、新标签页打开、更多菜单；
- 浅色 / 暗色主题；
- 大型 PDF 按需渲染；
- 旋转后页面不空白、不永久 `visibility: hidden`、不横向溢出。

本计划供其他 Agent 直接执行。实现时不要回退已经完成的 ZCode 工作区、PPTX 预览或 PDF 连续滚动布局。

---

## 2. 当前状态与已完成内容

### 2.1 已完成

以下能力已经在当前工作树中实现，后续只允许修复问题或补强，不要重新设计成单页底部工具条：

1. `react-pdf@11.0.0` 阅读器接入。
2. `PdfRenderer` 负责 URL 获取、ArrayBuffer 转换、加载态和失败态。
3. `PdfViewer` 负责真正的 PDF 阅读体验。
4. 顶部工具栏：
   - 缩略图栏开关；
   - 文件名；
   - 页码输入 / 总页数；
   - 缩小 / 放大；
   - 适应页宽；
   - 旋转；
   - 下载；
   - 打印；
   - 新标签页打开；
   - 更多菜单。
5. 主内容区连续滚动显示多页。
6. 左侧缩略图栏独立渲染。
7. 主区和缩略图区使用两个独立的 `react-pdf <Document>`，避免共享同一个 `PDFPageProxy`。
8. `PageSlot` 使用 `IntersectionObserver`，只挂载可视区及附近页面。
9. `suspense={false}` 已明确设置，避免 React 19 下 react-pdf 默认 Suspense 路径永久挂起。
10. Vite 已配置 pdf.js `cmaps` 与 `standard_fonts` 的 dev / build 资源路径。
11. 普通连续滚动、缩放、页码跳转、缩略图高亮、浅色主题、暗色主题已通过 CDP 验证。
12. PPTX 的动态 tab 与文件 tab 已分别接入真实预览，不能因本任务修改而回退。

### 2.2 已知未完成问题

**最高优先级问题：**

当左侧缩略图栏保持打开时，点击旋转按钮后，主区部分页面可能进入以下状态并永久不恢复：

```text
canvas.style.visibility === "hidden"
canvas.width > 0
页面无可见内容
```

已观察到的失败探针类似：

```json
{
  "canvases": 12,
  "mainW": 1827,
  "mainVisibility": "hidden",
  "pageText": "3",
  "total": "/ 8",
  "zoom": "109%",
  "thumbs": 8,
  "activeThumb": "第 3 页",
  "pageSlots": 8,
  "nonWhiteSamples": 0
}
```

已尝试但仍不足的方案：

- 旋转和 fit-width 同一次 state 更新；
- 主区 / 缩略图使用独立 Document；
- `PageSlot` 发现 hidden canvas 后最多强制重挂载 3 次；
- 关闭缩略图时旋转可以成功；
- 保留缩略图栏但不渲染缩略图页面时旋转可以成功。

因此应重点排查旋转时主 Document、Page 取消任务、PageSlot 懒加载和缩略图 Document 之间的生命周期竞态，而不是继续单纯增加重试次数。

---

## 3. 相关文件范围

### 必须重点检查

- `ui/src/components/ActionPanel/PdfViewer.tsx`
  - 主 / 缩略图 Document；
  - `PageSlot`；
  - `ThumbnailItem`；
  - `rotation`、`scale`、`committedScale`；
  - `pageSizes`；
  - `IntersectionObserver`；
  - 旋转、适应页宽和页面锚点逻辑。
- `ui/src/components/ActionPanel/PdfRenderer.tsx`
  - source 是否稳定；
  - ArrayBuffer / Uint8Array 是否被重复 transfer；
  - lazy import 与外层 Suspense 是否影响重挂载。
- `ui/src/lib/pdf/pdfZoom.ts`
  - `getRotatedSize`、`clampScale`、缩放边界。
- `ui/src/lib/pdf/pdfJsAssets.ts`
  - worker、cMap、standard fonts 路径。
- `ui/vite.config.ts`
  - dev 资源 middleware；
  - production `closeBundle` 只在 build 执行的守卫。
- `ui/src/components/ActionView/FileList.tsx`
  - PDF 文件 tab 的自管滚动外壳；
  - 不得重新出现 `overflow-auto bg-white` 导致暗色主题露白或双滚动条。
- `ui/src/components/ActionPanel/panelResolver.ts`
  - 动态 tab 的 PDF 分发链。

### 可临时使用但不能最终保留

- `ui/__pdf_harness.html`
- `ui/src/__pdf_harness.tsx`
- `ui/vite.harness.config.ts`
- `ui/public/__pdf_harness/`
- `ui/node_modules/.vite-harness/`
- 临时 PDF、截图、CDP 探针脚本

这些文件当前可能仍在工作树中，是验证工具，不是产品代码。验证结束必须清理，除非某个文件被明确转化为正式测试并经过评审。

---

## 4. 执行顺序

## Phase 0：建立稳定复现与基线

### 目标

在修改代码前确认旋转失败仍可复现，并记录成功 / 失败的最小条件。

### 步骤

1. 使用现有 PDF harness 或创建临时 harness，加载真实多页中文 PDF。
2. 保持左侧缩略图栏打开。
3. 等待主区至少有一个可见 canvas，不能使用只等待固定秒数的判定。
4. 依次点击旋转按钮：
   - 90°；
   - 180°；
   - 270°；
   - 360° 回到初始方向。
5. 每次旋转后记录：
   - 主区可见 canvas 数量；
   - 主区第一个 canvas 的 `visibility`；
   - canvas 宽高；
   - 主滚动容器 `clientWidth / scrollWidth`；
   - 页面是否存在非白色像素；
   - 当前页和缩略图高亮是否仍正确。
6. 对比以下场景：
   - 缩略图栏打开并正常渲染缩略图；
   - 缩略图栏打开但暂时不渲染缩略图 Page；
   - 缩略图栏关闭；
   - 不处于适应页宽；
   - 处于适应页宽。

### 基线要求

- 不要用 `--virtual-time-budget` 判断 PDF 是否渲染完成。
- 必须使用真实 Chrome + CDP 或等价的真实浏览器等待逻辑。
- 就绪条件应基于 canvas 已可见、宽高大于 0，并且必要时抽样确认非白色像素。
- 记录修改前结果，便于确认修复没有只是改变了测试时序。

---

## Phase 1：修复旋转时的 React-PDF 取消竞态

### 目标

旋转时让主区使用一个明确的新渲染生命周期，避免旧方向的 Page render task 被取消后留下永久隐藏的 canvas。

### 推荐实现策略

按以下顺序逐项尝试，每一步都要重新执行 Phase 0 的旋转矩阵，不要同时引入多个无法归因的改动。

#### 1. 让主 Document 在旋转时有界重建

在 `PdfViewer.tsx` 中增加只用于主区的渲染 generation，例如：

```tsx
const [mainDocumentGeneration, setMainDocumentGeneration] = useState(0);
```

旋转时：

1. 先计算 `nextRotation`；
2. 如果当前是适应页宽，先计算 `nextScale = computeFitScale(nextRotation)`；
3. 在同一次事件中更新：
   - `rotation`；
   - `scale`；
   - `committedScale`；
   - `mainDocumentGeneration`。
4. 主区 Document 使用稳定且只在旋转时变化的 key：

```tsx
key={`main-document-${mainDocumentGeneration}`}
```

缩略图 Document 不要跟随这个 key 重建，避免再次引入两套文档同时 reload 的竞态。

> 如果直接使用 `key={rotation}`，必须确认连续四次旋转不会与 React state batching 产生不可预测行为；generation 通常更容易表达“重建一次主文档”。

#### 2. 保留当前阅读位置

主 Document 重建会重新创建滚动内容。重建前记录当前页或当前页元素的滚动锚点；主 Document 重新加载并首个页面完成布局后恢复：

- 当前页编号不能跳回第 1 页；
- 当前页输入框和缩略图高亮保持一致；
- 恢复滚动后不得横向溢出；
- 如果当前页尚未完成测量，可在下一帧或首次页面测量后恢复一次，但必须设置有界标记，不能无限滚动修正。

推荐复用已有的 `slotElementsRef`、`currentPage` 与 `pendingZoomAnchorRef`，不要引入第二套页码状态。

#### 3. 防止旧 PageSlot 的取消结果污染新页面

检查 `PageSlot`：

- 页面 key 是否包含主 Document generation；
- `Page` 的 `scale` / `rotate` 是否来自同一批提交；
- 旧 generation 卸载时，IntersectionObserver、计时器和 register callback 是否都清理；
- `attemptRef` 是否在 generation 变化后重置；
- hidden canvas 自愈是否会在故意卸载期间错误触发。

如果需要，给 `PageSlot` 增加 `documentGeneration` prop，并使用：

```tsx
key={`${pageNumber}-${documentGeneration}-${attempt}`}
```

但必须保持重试次数有界，不得改成无限重挂载。

#### 4. 用明确的渲染成功信号替代盲目重试

优先使用 react-pdf 的 `onRenderSuccess` / `onRenderError`（如果当前版本类型和运行时支持）记录页面是否真正完成渲染。

建议状态逻辑：

- Page 挂载后处于 pending；
- `onRenderSuccess` 后标记 ready，并停止该页 timer；
- `AbortException` 或取消错误不应立即展示为用户错误；
- 只有在页面仍在当前 generation、处于可视区、超过合理时间且 canvas 仍 hidden 时，才允许一次有界重挂载。

不要通过直接修改 canvas `style.visibility = "visible"` 伪造修复。那会掩盖 canvas 尚未绘制的问题，最终可能显示空白画布。

#### 5. 检查 source 和 options 的引用稳定性

确认以下值不会在每次旋转时变化：

- `file`；
- `railFile`；
- `DOCUMENT_OPTIONS`；
- worker URL；
- cMap / standard font URL。

旋转只应改变页面显示参数，不应重新复制或 transfer 同一份 source。二进制 source 必须继续保持主文档和缩略图文档各自独立。

#### 6. 如果仍然失败，采用安全降级

若主 Document generation 重建后仍存在无法稳定修复的失败样本，按以下顺序继续排查：

1. 暂时关闭 PageSlot 的远距离懒加载，只在旋转后的短时间内挂载所有已知页面，确认问题是否来自 IntersectionObserver 竞态；
2. 若确认是懒加载竞态，旋转时短暂进入“全部页面挂载”模式，完成一次渲染后恢复按需挂载；
3. 若确认是缩略图 Page 与主 Page 的 pdf.js worker 竞争，旋转时暂时暂停缩略图页面渲染，仅保留缩略图框架，主区完成后恢复；
4. 最后才考虑临时禁用旋转，并在代码中说明原因。禁止交付一个点击旋转后出现空白页面的按钮。

“禁用旋转”只能作为明确的最终降级方案，不能在没有验证其他方案的情况下直接删除功能。

---

## Phase 2：回归检查布局与功能

旋转问题修复后，必须确认修复没有破坏现有目标布局。

### 2.1 视觉布局

- 工具栏位于顶部，不能退回底部；
- 左侧缩略图栏默认打开；
- 缩略图栏开关不触发整份 PDF 不必要的重新解析；
- 主区连续显示多个页面；
- 页面间距、外层背景、页面阴影符合当前 ZCode 语义 token；
- 页面本身保持白底，暗色主题不能把 PDF 页面变成暗色；
- 工作区文件 tab 不出现第二个滚动容器或横向滚动条；
- 不新增硬编码 hex 颜色、任意字号或旧的品牌蓝大面积背景。

### 2.2 页码与缩略图

- 首次加载显示第 1 页；
- 滚动主区时当前页同步更新；
- 当前页缩略图有明确高亮；
- 点击第 3 页缩略图后，主区滚到第 3 页；
- 页码输入支持 Enter 和 blur 提交；
- 输入非法页码时恢复当前页；
- 页码不能小于 1 或大于总页数；
- 旋转后当前页和高亮不丢失。

### 2.3 缩放与适应页宽

- 缩放范围保持 25%–400%；
- 缩放步进保持 25%；
- Ctrl/Cmd + 滚轮可以缩放；
- 缩放提交后当前阅读锚点尽量保持；
- 适应页宽根据旋转后的宽度计算；
- 旋转时处于 fit-width 状态，旋转后的页面仍适配主区宽度；
- 旋转时非 fit-width 状态，缩放比例不被意外重置；
- 不出现页面被裁切或主区横向溢出。

### 2.4 旋转

至少验证：

- 0° → 90°；
- 90° → 180°；
- 180° → 270°；
- 270° → 0°；
- 缩略图栏打开时每一步都可见；
- 连续快速点击旋转不会留下空白页；
- 旋转后点击缩放、适应页宽、页码跳转仍正常；
- 主区 `scrollWidth <= clientWidth + 2`，允许浏览器取整误差；
- 所有进入渲染范围的 canvas 最终 `visibility !== "hidden"`。

### 2.5 工具栏操作

- 下载按钮仍调用现有 `downloadFile`；
- 打印按钮只在有 `fileUrl` 时显示；
- 打印失败时可以回落到新标签页打开；
- 更多菜单可打开，菜单样式遵循语义 token 和 `shadow-md`；
- 新标签页打开使用 `noopener`；
- 没有 URL 时不渲染不可用的打印 / 新标签页入口。

---

## Phase 3：自动化与真实浏览器验证

### 3.1 TypeScript

在 `ui` 目录执行 TypeScript 构建检查：

```text
tsc -b
```

要求：exit 0。

### 3.2 Vitest

执行完整前端测试：

```text
npm run test -- --run
```

当前基线是：

```text
538 passed / 2 failed
```

已知的两个既有失败：

1. `GeneralInput` 中“输入工具条不再展示输出格式入口”；
2. `WorkspaceMRag utils` 中持久化状态回退 / 尾部斜杠测试。

如果失败仍只有这两个，必须在交付说明中明确标注为既有基线失败；如果出现 PDF、ActionPanel、FileList、PPTX、ChatView 等新增失败，不能宣称完成，必须先修复。

### 3.3 Production build

构建时使用新的临时输出目录，不要覆盖已有 `dist`，避免触发大规模删除保护：

```text
tsc -b
vite build --mode production --outDir dist-pdf-final
```

检查：

- 构建 exit 0；
- `PdfViewer` 仍保持独立懒加载 chunk；
- `dist-pdf-final/pdfjs/cmaps` 存在；
- `dist-pdf-final/pdfjs/standard_fonts` 存在；
- 不生成 `dummy-non-existing-folder` 或其他野目录；
- build 后没有新的 TypeScript / Vite 警告导致功能失效。

### 3.4 CDP 真实渲染矩阵

使用真实 Chrome + CDP，不要用固定延迟截图代替渲染就绪判断。

至少覆盖：

| 用例 | 验收内容 |
| --- | --- |
| 浅色初始页 | 工具栏、缩略图、第一页正文可见 |
| 暗色初始页 | 外壳暗色，PDF 页面保持白底 |
| 连续滚动 | 至少 3 个页面正常出现，当前页同步变化 |
| 点击缩略图 | 第 3 页可定位，缩略图高亮正确 |
| 页码输入 | 跳到指定页，输入非法值可恢复 |
| 100% / 150% 缩放 | 页面尺寸变化，正文仍可见 |
| 适应页宽 | 页面不横向溢出 |
| 90° 旋转 | 缩略图打开时主区可见、不空白 |
| 180° 旋转 | 页面可见，宽高和布局正确 |
| 270° 旋转 | 页面可见，宽高和布局正确 |
| 连续四次旋转 | 回到初始方向，不残留 hidden canvas |
| 旋转后缩放 | 不出现取消竞态或空白 |
| 更多菜单 | 打印 / 新标签页菜单可见 |

每个旋转用例至少验证：

```text
主区可见 canvas 数量 > 0
可见 canvas 的 width / height > 0
可见 canvas 的 visibility !== hidden
页面有非白色像素或可识别文本
主区无非预期横向溢出
```

---

## Phase 4：清理临时验证产物

验证完成后只删除明确属于本轮验证的临时文件，不要删除项目的 `.workbuddy-ai` 目录，也不要删除用户个人目录文件。

### 需要清理的候选项

```text
ui/__pdf_harness.html
ui/src/__pdf_harness.tsx
ui/vite.harness.config.ts
ui/public/__pdf_harness/
ui/node_modules/.vite-harness/
ui/dist-pdf-final/
临时 PDF
临时截图
临时 CDP 探针脚本
```

### Windows 清理要求

如果目录内文件数量较多，不要直接对工作区使用大范围 `rm -rf`。先确认目标目录，再使用项目既有的安全清理方式：

1. 创建并确认空目录；
2. 使用 `robocopy <空目录> <目标目录> /MIR` 清空目标；
3. 再删除空目录；
4. 用 `git status --short` 确认没有误删源文件。

如果存在仍在运行的 harness/dev server，先停止对应进程；不要误杀用户其他项目的服务。

---

## Phase 5：更新计划与工作记录

### 5.1 更新 `plans/021-pdf-preview-port.md`

在原计划末尾追加最终状态，至少包括：

- 连续滚动 + 缩略图布局已完成；
- 旋转竞态的最终修复策略；
- `suspense={false}` 的保留原因；
- pdf.js 静态资源插件的 build 守卫；
- TSC、测试、production build 结果；
- CDP 真实渲染矩阵结果；
- 已知但非本轮引入的测试失败；
- 临时 harness 已清理。

不要删除原有踩坑记录，它们是后续维护的重要上下文。

### 5.2 更新当日日志

在：

```text
D:/Java Code/ai-agent/.workbuddy-ai/memory/2026-10-10.md
```

以追加方式记录：

- 旋转问题的根因；
- 最终采用的修复方式；
- 验证结果；
- 未解决的风险（若有）。

日志必须追加，不能覆盖历史内容。

### 5.3 最终工作树检查

执行：

```text
git status --short
git diff --stat
git diff -- ui/src/components/ActionPanel/PdfViewer.tsx
```

确认：

- 计划文件 `plans/022-pdf-preview-completion.md` 被保留；
- PDF 相关源代码、测试和 Vite 配置变更均有明确原因；
- 临时 harness、截图、缓存、构建输出已清理；
- 没有误修改 `.workbuddy-ai` 之外的个人目录；
- 没有回退 PPTX 预览或 ZCode token 迁移。

---

## 5. 交付判定

只有同时满足以下条件，才能向用户报告“剩余 PDF 任务完成”：

- [ ] 旋转按钮在缩略图栏打开时稳定工作；
- [ ] 90° / 180° / 270° / 回到 0° 均无空白；
- [ ] 没有 canvas 永久 `visibility: hidden`；
- [ ] 旋转后没有非预期横向溢出；
- [ ] 连续滚动、缩略图、当前页、高亮、页码跳转均正常；
- [ ] 缩放、适应页宽、旋转组合操作均正常；
- [ ] 浅色和暗色主题均正常；
- [ ] 下载、打印、新标签页入口未回退；
- [ ] `tsc -b` 通过；
- [ ] 完整测试没有新增失败；
- [ ] production build 通过，pdf.js 资源正确落盘；
- [ ] CDP 真实渲染验证通过；
- [ ] 临时 harness 和构建产物已清理；
- [ ] `plans/021-pdf-preview-port.md` 和当日日志已更新。

如果旋转仍失败，必须在交付报告中明确写出：失败复现步骤、失败探针、已经尝试的方案和剩余风险；不能只报告“测试通过”。

---

## 6. 给执行 Agent 的简短指令

> 请在 `D:/Java Code/ai-agent/Reactor-agent` 中执行本计划。优先修复 `ui/src/components/ActionPanel/PdfViewer.tsx` 的旋转竞态：先建立 CDP 稳定复现，再让主 Document 在旋转时有界重建，保持缩略图 Document 稳定，并恢复当前阅读位置。不得回退顶部工具栏、左侧缩略图、连续滚动、浅暗主题和已接通的 PPTX 预览。完成后按本计划执行 TSC、Vitest、production build 和真实 CDP 渲染矩阵，清理临时 harness，更新 `plans/021-pdf-preview-port.md` 与当日日志。最终报告必须区分本轮新增失败和已知基线失败。
