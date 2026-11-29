# 025 — 把 ZCode 的「预览区选中 → 一键加入聊天」移植过来

> **状态：已执行（2026-10-10）**。用户拍板：① 上下文块**不参与**正文 8000 截断（照 ZCode）
> ② 评论框**内联**（照 ZCode）③ Phase 3（Markdown 选中）**做** ④ 顺带补 `.doc` 三件事。
> 实际交付与踩坑记录见 `.workbuddy-ai/memory/2026-10-10.md` 的「025 执行」章节。
>
> 参照实现：`D:\zcode\zcode\ZCode-main\packages\ui\src`
> 目标：让右侧预览面板具备 ZCode 那套「点选/选中 → 加入聊天输入框 → 让模型精准定位修改」的能力。
> 前置：`023-file-preview-port.md`、`024-zcode-preview-parity.md`（预览引擎对齐，已完成，本次不涉及）。

---

## 0. 这次要移植的能力

| # | 能力 | ZCode 入口 | 本项目现状 |
| --- | --- | --- | --- |
| **A** | HTML 预览里**点选网页元素** → 加入聊天 | 浏览器 pane 工具栏「选择网页元素加入聊天」 | 无 |
| **B** | 代码 / 文本预览里**选中行 → 写评论** → 加入聊天 → 定位 | `PreviewPane` 的 code gutter 评论 | 无，且 `DiffsCodeView.tsx:82` 注释里明确写了「不要行选择 / 评论」 |
| **C** | Markdown 正文选中 → 加入聊天 | `MarkdownSelectionTooltip` + `SelectionActionMenu` | 无（可选，放最后） |

**三个能力在 ZCode 里共用同一套「prompt 尾块协议」。** 所以正确顺序是：先把协议做出来（Phase 0），再逐个接 UI。反过来先做 UI 会做三遍重复劳动。

---

## 1. ZCode 是怎么做的

### 1.1 三条链路，一个出口

```
发送端（预览区）                                     消费端（composer）
─────────────────────────────────────────────      ─────────────────────────────
A useWebElementPicker
    └ dispatchWebElementContextAddToChat ─┐
B PreviewPane.handleSubmitCodeComment     │  window CustomEvent    ┌─ useWebElementContexts
    └ dispatchCodeCommentAddToChat      ─┤  (zcode:xxx)           ├─ useCodeCommentContexts
C MarkdownSelectionTooltip                │                        └─ useConversationSelectionReferences
    └ dispatchConversationSelectionAdd  ─┘                              ↓ 各自一个 chip 数组
                                                                       ↓
                                              v4/composer/composerPromptContexts.ts  ← 唯一汇合点
                                                serializeComposerPromptContexts(text, contexts)
                                                parseComposerPromptContexts(content, workspace)
```

- **通道**：全部是 `window.dispatchEvent(new CustomEvent("zcode:xxx", { detail }))`。没有全局 store、没有 Context Provider。
- **汇合点**：`v4/composer/composerPromptContexts.ts`（80 行，整个协议的宪法）。
  - `serialize` 按固定顺序把 4 类上下文拼成 markdown 尾块；
  - `parse` 按**严格相反**顺序剥回来（源码注释原话：*「四类 context parser 都只识别 prompt 尾块，因此序列化顺序和解析顺序必须严格相反」*）。

尾块长这样（这就是全部「协议」，没有别的）：

```
# Web page elements:

## Element 1
URL: http://localhost:3000/index.html
Title: 首页
Tag: button
Selector: #submit
Color: #FFFFFF
Background: #2563EB
Font: 14px Inter, sans-serif
Rect: x=120, y=340, width=88, height=32

Text:
```
提交订单
```

HTML excerpt:
```html
<button id="submit" class="btn btn-primary">提交订单</button>
```

# Code comments:

## Comment 1
File: src/components/A.tsx
Side: R
Lines: 12-15
Selected text:
```
const total = items.reduce(...)
```
Comment:
这里没处理空数组

# userselect:
```userselect
[{"path":"README.md","text":"选中一段正文"}]
```
```

> **关键结论**：payload 是**纯文本 markdown 拼进 prompt** 的，没有任何结构化字段，ZCode 后端完全不知道这些上下文存在。
> → **移植到 Reactor 不需要动后端一行代码。**

### 1.2 网页元素选择脚本（A 的核心）

`lib/webElementPickerScript.ts` —— 一个**自包含 IIFE 字符串**（`(${fn.toString()})(${JSON.stringify(options)})`），注入目标页面执行，返回 Promise：

| 环节 | 实现 |
| --- | --- |
| 高亮 | 固定定位 overlay：`rgba(37,99,235,.12)` 填充 + `2px solid #2563eb` 边框 + `box-shadow: 0 0 0 9999px rgba(15,23,42,.10)` 挖空 |
| 信息浮窗 | 深色毛玻璃卡片，显示 `tagName` + `宽x高` + Color / Background / Font；四个候选位置择优 + 视口夹取（`getPopoverPosition`） |
| 事件 | `mousemove` / `click` / `keydown` 全部**捕获阶段**；`click` 里 `preventDefault + stopPropagation + stopImmediatePropagation` |
| 取消 | `Escape`，或宿主调 `window.__zcodeWebElementPicker.cancel()` |
| 采集 | `pageUrl / pageTitle / tagName / role / accessibleName / selector / xpath / text / nearbyText / htmlExcerpt / attributes / rect / style / capturedAt` |
| 隐私 | 密码框 → `[masked password input]`；`htmlExcerpt` 先删 `script/style/noscript/template`，再清 `input.value` 与 `textarea` 文本 |
| 截断 | text 4000 / html 6000 / attribute 500 字符 |

宿主侧 `hooks/useWebElementPicker.ts`（182 行）只做三件事：`executeJs(script)` → 校验返回值 → `dispatchWebElementContextAddToChat(payload)`。**它把「怎么执行脚本」抽象成注入的 `executeJs` 回调** —— 这正是移植的接缝（见 §3 Phase 2）。

### 1.3 代码评论（B 的核心）

`components/ui/code-viewer.tsx`（790 行）封装 `@pierre/diffs` 的 `File`：

| 能力 | 实现 |
| --- | --- |
| 拖选行 | `options.enableLineSelection` + `onLineSelectionEnd` → `activeDraftRange` |
| 行号旁 `+` 按钮 | `options.enableGutterUtility` + `onGutterUtilityClick` → 同样得到 range（点选/拖拽同一套 range 计算） |
| 评论草稿框 | `lineAnnotations` 在 range 末行挂 `renderAnnotation` → `CommentDraft`（textarea + 提交/取消） |
| 已提交评论 | 渲染成 `CodeCommentAnnotation` 卡片，可删 |
| 定位 | `focusedRange` + `focusRequestId` 变化时滚动到目标行 |
| 视觉微调 | `unsafeCSS` 注入两条：把 gutter `+` 挪到右边缘 + hover tooltip；给指定行号染色 |

> ⚠️ **定位有个非直觉的实现**：`@pierre/diffs` 的真实代码行在**异步创建的 Shadow DOM** 里。只传 `selectedLines` 会高亮但**不会滚动**。ZCode 的做法是 `requestAnimationFrame` 递归重试最多 45 帧，每帧用 `findCodeViewerLineElement()` 穿透 shadow root 找 `[data-column-number="N"]`。这段必须一起移植，否则「定位」功能看着有高亮、实际不动。

### 1.4 版本对照（重要）

| | ZCode | 本项目 |
| --- | --- | --- |
| `@pierre/diffs` | `^1.1.22` | `^1.5.2` |

**已实测核实**：本项目 `node_modules/@pierre/diffs@1.5.2` 的 `FileOptions` 仍完整包含
`enableGutterUtility` / `onGutterUtilityClick` / `enableLineSelection` / `onLineSelectionEnd` /
`lineHoverHighlight` / `controlledSelection`（见 `dist/managers/InteractionManager.d.ts:42-59`、
`dist/components/CodeView.d.ts:90-105`）。

→ **不用换库、不用降版本、不用改 vite 配置。** 但 `unsafeCSS` 里的选择器
（`[data-gutter-utility-slot]`、`[data-utility-button]`）是 1.1.22 时代的 DOM 契约，
必须在 1.5.2 的真实 Shadow DOM 上**重新核对**（列入 L2 验证项）。

---

## 2. 本项目现状 vs ZCode —— 差异对照

### 2.1 已经一致的部分（不用动）

| 维度 | 结论 |
| --- | --- |
| **代码高亮引擎** | **同一个库**。本项目 `DiffsCodeView.tsx` 顶部注释就写着「与 ZCode `CodeViewer` 同一套渲染引擎」，且两边都用 `preferredHighlighter: "shiki-wasm"` |
| **预览架构** | 两边同构：ZCode = `PreviewPane` + `previewPane*Content`；本项目 = `ActionPanel`/`ActionView` + `FilePreviewSwitch`（`resolveFilePreviewKind()` 单入口分派） |
| **doc / docx / xlsx / pdf / pptx** | 已在 023 / 024 对齐，本次不涉及 |
| **发送载荷** | 两边最终都是**纯字符串 `message`**（本项目 `GeneralInput/inputMode.ts:36`）→ 尾块协议可直接复用 |

### 2.2 真正的差距（本次要补的）

| 维度 | ZCode | 本项目 | 差距性质 |
| --- | --- | --- | --- |
| **预览载体** | Electron `<webview>` guest + 主进程 `guest.executeJavaScript()` | 浏览器 `<iframe sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-popups-to-escape-sandbox">`（`HTMLRenderer.tsx:136-149`） | **要换注入方式** |
| **能否访问预览内容 DOM** | 主进程天然可注入任意源 | 同源才可访问。**已核实可行**：`utils/fileUrl.ts` 的 `normalizeFileUrlForBrowser()` 把文件 URL 统一改写成 `${window.location.origin}/tool/...`，dev 走 vite `/tool` 代理（`vite.config.ts:103-109`）、生产走 www 反代 → **iframe 与主应用同源** | 可行，但要写跨源兜底 |
| **加入聊天的通道** | `window` CustomEvent + composer hook + chip 数组 | **完全不存在** | 全新建设 |
| **prompt 组装** | `serializeComposerPromptContexts` 四类上下文按序拼尾块 | `buildSubmitPayload({ message })` 单字符串，无上下文概念 | 需接入 |
| **消息回显** | `parseComposerPromptContexts` 剥尾块 → chip 卡片 | `Dialogue/index.tsx:237` 是 `<MessageContent>{chat.query}</MessageContent>`，`MessageContent` 只是个 `<div>`（`ai-elements/message.tsx:44`）→ **纯文本渲染** | **必须补** |
| **代码行选中/评论** | `CodeViewer` 全量封装 | `DiffsCodeView.tsx:82`：`lineHoverHighlight: "both"`，注释「*Q3 决策：要行 hover，但不要行选择 / 评论*」 | **要解封这个历史决策** |
| **Markdown 选中** | `MarkdownSelectionTooltip` + `SelectionActionMenu` 浮层 | 无 | 可选 |
| **输入框** | Lexical 富文本编辑器 + 独立 chip 行 | 原生 `<textarea>` + `MAX_QUERY_CHARS = 8000` 硬截断 | **有截断风险** |

### 2.3 ⚠️ 三个必须先拍板的坑

**坑 1 —— `MAX_QUERY_CHARS = 8000` 会在尾部截断上下文**

`GeneralInput/index.tsx:388`：`text.trim().slice(0, MAX_QUERY_CHARS)`。
ZCode 单个网页元素上下文最坏情况 ≈ text 4000 + html 6000 + 其他 ≈ **11k 字符，一条就超**。
而截断发生在**末尾** —— 正好把尾块切掉，模型只会看到半截 markdown。

三个选项：
- (a) 提高上限（改动小，但正文上限也一起放了）；
- (b) **上下文块不参与正文配额**，提交时在截断之后拼接（推荐）；
- (c) 收紧采集体积（同时做）。

> 推荐 **(b) + (c)**：正文仍守 8000，上下文块单独设一个总配额（如 24000），并在 chip 行上显示用量。

**坑 2 —— 用户消息是纯文本渲染，回显不是可选项**

`chat.query` 直接塞进 `<div>`。加了尾块后如果不做 parse-back，用户会看到一大坨原始 markdown 糊在气泡里。
→ **回显（`parseComposerPromptContexts` + chip 渲染）是 Phase 1 的必做项，不能推到后面。**

**坑 3 —— iframe 注入的时机与 SPA 页面**

- `onLoad` 之后 `contentDocument` 才可写；
- 页面若自身 `document.write` / 改 `location`，会冲掉注入 → 需要监听 `load` 事件**重注入**；
- 若将来 HTML 来源变成跨域第三方站，`contentDocument` 会抛安全错误 → **必须有 `postMessage` 兜底路径**。

---

## 3. 实施计划

### Phase 0 — 基建：prompt 上下文协议（无 UI 变化，可独立验收）

新建 `ui/src/lib/promptContexts/`：

| 文件 | 内容 |
| --- | --- |
| `types.ts` | `ComposerPromptContext` 联合类型；`ContextScope`（本项目的 `sessionId` + `filePath`，替代 ZCode 的 `workspacePath/workspaceIdentity`） |
| `codeCommentContext.ts` | `CodeCommentPayload` / `CodeCommentAttachment` + `buildPromptWithCodeComments` / `parsePromptCodeComments` |
| `webElementContext.ts` | 同上（web element 版） |
| `serialize.ts` | `serializeComposerPromptContexts` / `parseComposerPromptContexts` —— **序列化顺序与解析顺序严格相反** |
| `events.ts` | 事件名常量 + `dispatch*` + 类型守卫，前缀统一 `reactor:`（如 `reactor:code-comment-add-to-chat`） |

新建 `ui/src/hooks/useComposerPromptContexts.ts`：
监听事件 → 按 `sessionId` 分桶的 chip 数组 → `add / remove / clear / getContexts` + 去重（同文件同行段去重）+ 条数/体积限额。

**验收**：vitest 单测覆盖 `serialize → parse` 往返 —— 中文、正文含 ``` 围栏、正文为空、多上下文混排、超长截断。

### Phase 1 — 代码 / 文本「选中 → 评论 → 加入聊天 → 定位」（先做 B，收益最高）

1. **移植 `CodeViewer`** → `ui/src/components/ActionPanel/codeViewer/`
   - `CodeViewer.tsx`（源：ZCode `components/ui/code-viewer.tsx`，790 行）
   - `CommentDraft.tsx` / `CodeCommentAnnotation.tsx`
   - `domQuery.ts`（`findCodeViewerLineElement` / `findCodeViewerCommentElement`，穿透 shadow root）
   - `CODE_VIEWER_UNSAFE_CSS` + `codeViewerMarkedLinesCss`
2. **`DiffsCodeView` 改造**：新增 `enableLineSelection / enableGutterUtility / comments / focusedRange / focusRequestId / markedLines / onSubmitCodeComment / onDeleteCodeComment`。
   把 `lineHoverHighlight` 从「仅 hover」放开成「可选评论」；`React.lazy` 分包保持不变。
3. **`SourceCodeView` → `FilePreviewSwitch` 透传**：code 分支把当前文件路径与「加入聊天」回调传下去。
4. **右侧 → 输入框**：`dispatchCodeCommentAddToChat`。
5. **输入框 chip 行**：`GeneralInput` 在 textarea 上方渲染 chips（视觉参考 ZCode `CodeCommentAttachmentChip` + 本项目现有 `UploadAttachmentChip`）。
6. **提交**：`handleSubmit` 里改成 `serializeComposerPromptContexts(trimmed, contexts)`，并按坑 1 的决策处理配额。
7. **回显**：`Dialogue/index.tsx` 用户消息块先 `parseComposerPromptContexts(chat.query)`，正文只渲染 `visibleContent`，chips 单独渲染成卡片。
8. **定位**：点 chip → 事件 → 打开右侧对应文件 + 传 `focusedRange` / `focusRequestId` → `CodeViewer` 滚动定位（含 Shadow DOM 重试）。

### Phase 2 — HTML 预览「选择网页元素加入聊天」

1. **移植脚本** → `ui/src/lib/webElementPicker/pickerScript.ts`
   - `__zcodeWebElementPicker` → `__reactorWebElementPicker`
   - labels 中文化（「背景」「颜色」「字体」）
   - 常量提取到 `DEFAULT_OPTIONS`
2. **`useHtmlElementPicker`**：`executeJs` 的两个实现路径
   - **主路径（同源，当前必然成立）**：`iframe.contentDocument` 注入 `<script>`，脚本通过 `iframe.contentWindow.__reactorPickerResolve` 回传
   - **兜底（跨源）**：注入后走 `postMessage`，父窗口监听 `message` 并用 nonce + `event.source === iframe.contentWindow` 校验
3. **`HTMLRenderer` 改造**：暴露 `frameRef`、新增工具栏按钮（`active` 时文案切「取消网页元素选择」）、`onLoad` 后按需重注入、SPA 场景 `load` 重注入。
4. **事件 → chip → 提交 → 回显**：复用 Phase 0/1 的通道；chip 展示 `tagName` + 尺寸 + 颜色色块。
5. 把 `sandbox` 与注入安全性写进注释（picker 会读页面 DOM，但已做密码框掩码与脚本清理）。

### Phase 3（可选）— Markdown 正文选中

移植 `useTextSelection` + `SelectionActionMenu` + `MarkdownSelectionTooltip`，挂在 `MarkdownFileRenderer` 的**渲染分支**（`MarkdownFileRenderer.tsx:113-119`）上，走第三条链路（`userselect` JSON 块）。

---

## 4. 验收方式

沿用 024 的三层法：

| 层 | 判据 |
| --- | --- |
| **L1 引擎** | 依赖表 + `FileOptions` 键逐项对照（已核实齐全） |
| **L2 视觉** | CDP 真实渲染截图 + 关键尺寸断言：gutter `+` 位置、浮窗定位、评论卡片缩进、chip 行高度 |
| **L3 交互** | CDP 行为矩阵：拖选多行 / 点 `+` / 提交评论 / chip 出现 / 发送后 prompt 尾块格式正确 / 回显剥块无残留 / 点 chip 定位滚动 |

**必须 dev + 静态产物各跑一遍** —— 024 的教训：xlsx 的 `Worker request failed.` 只在 dev 出现，静态产物矩阵全绿却漏掉。
判定「能用」要看**网络侧失败请求**（4xx / `Network.loadingFailed`），不能只看 DOM 长没长出元素。

---

## 5. 需要先拍板的 3 件事

1. **`MAX_QUERY_CHARS` 怎么处理？** 推荐：上下文块单独配额，不参与正文 8000 截断。
2. **代码评论框的形态？** 推荐：内联（ZCode 那样挂在代码行下方），保证与参照实现一致。
3. **Phase 3（Markdown 选中）这次做不做？** 不做也可以，A + B 已经覆盖你提的两个诉求。
