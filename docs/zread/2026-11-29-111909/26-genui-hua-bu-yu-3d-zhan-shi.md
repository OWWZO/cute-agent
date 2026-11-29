---
title: GenUI 画布与 3D 展示
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
本页聚焦两条前端交付链路：一条是 **OpenUI 程序段驱动的可交互画布**，另一条是 **GLB/GLTF 资产驱动的 WebGL 3D 展示**。前者把模型输出中的 openui-lang 程序解析、校验、修复并渲染为组件界面；后者把工作区或任务产物中的 3D 文件分派给 Three.js 渲染器，并完成资源解析、相机自适应和 GPU 资源回收。Sources: [OpenUiRender.tsx](ui/src/components/openui/OpenUiRender.tsx); [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

## 架构假设与验证结论

先给出两个第一性假设，再用代码边界验证。假设一是“画布”不是传统拖拽设计器，而是由 DSL 程序、共享组件库、渲染器与宿主动作适配器组成的可交互界面管线；假设二是“3D 展示”是文件预览体系中的一种特殊 renderer，重点关注资源 URL、懒加载、渲染循环与资源释放。两假设分别由 `OpenUiRender` 的 props 契约和 `FilePreviewSwitch` 的 `model3d` 分派得到验证。Sources: [OpenUiRender.tsx](ui/src/components/openui/OpenUiRender.tsx); [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

验证后的结论是：画布路径以 `OpenUiMarkdown` 为入口，完成消息分段、程序修复和渲染；交互动作通过 `openUiActionBridge` 转接到 `genUiActionBus`，渲染层自身不持有会话状态。3D 路径以文件类型判定为入口，命中 `model3d` 后由 `GenUiModel3D` 加载 Three.js、GLTFLoader、OrbitControls 与 RoomEnvironment，并按容器可见性和工作区尺寸变化控制渲染循环。Sources: [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [openUiActionBridge.ts](ui/src/components/openui/openUiActionBridge.ts); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

## 组件地图：两条渲染路径

读图约定：下图描述的是**代码级模块依赖与事件流**，不是 UI 设计稿；`Action Bus` 表示宿主侧动作适配层，`Renderer` 表示 `@openuidev/react-lang` 的渲染器，`Model3D` 表示 Three.js 场景组件。Sources: [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

```mermaid
flowchart LR
    A[Assistant 消息文本] --> B[OpenUiMarkdown]
    B --> C[splitOpenUiSegments]
    C -->|markdown| D[MarkdownRenderer]
    C -->|openui program| E[OpenUiSegment 校验与修复]
    E --> F[OpenUiRender]
    F --> G[openuidev Renderer]
    G --> H[library 组件与函数]
    G --> I[openUiActionBridge]
    I --> J[genUiActionBus]
    J --> K[宿主 sendMessage / openUrl / navigate 适配器]

    L[任务产物或工作区文件] --> M[resolveFilePreviewKind]
    M -->|model3d| N[FilePreviewSwitch]
    N --> O[GenUiModel3D]
    O --> P[resolveGenUiAssetUrl]
    O --> Q[lazy three 模块]
    O --> R[THREE 场景与渲染循环]
```

两条路径共享“**渲染组件保持薄、宿主决定副作用**”的架构风格，但输入模型和生命周期完全不同。画布处理的是流式文本中的程序段，核心难点是解析、修复冻结帧和动作安全；3D 处理的是二进制资产，核心难点是 URL 归一化、场景参数拆分和 WebGL 资源释放。Sources: [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

| 维度 | GenUI 画布 | 3D 展示 |
| --- | --- | --- |
| 输入 | 混合 Markdown 与 openui-lang 的消息文本 | `.glb` / `.gltf` 文件或 URL |
| 入口 | `OpenUiMarkdown` 按 marker 分段 | `FilePreviewSwitch` 按文件 kind 分派 |
| 渲染核心 | `Renderer` + 共享 `library` | Three.js `Scene` + `GLTFLoader` |
| 状态边界 | 渲染器无业务 store，动作交给宿主适配 | 组件内部持有场景、控制器与 loading/error 状态 |
| 关键风险 | 程序不可解析、动作越权、流式闪烁 | 资源 URL 失效、显存泄漏、无意义渲染帧 |
| 主要恢复策略 | normalize、意图修复、Autofix、冻结上一帧 | URL 归一、错误态展示、卸载时逆序清理 |

Sources: [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [openUiDisplay.ts](ui/src/components/openui/openUiDisplay.ts); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

## 画布路径：程序段如何变成界面

openui-lang 的线协议是 marker 包裹的程序块，典型形态为 `]]>openui:content` 开始、`]]>openui:end` 结束；一个回复最多保留一个程序块，第二个程序块会原样留在 Markdown 中，`context` 段当前跳过。流式期间，尚未完整到可判定 marker 的尾行会被暂存，避免半截 marker 闪烁成正文；未闭合程序块会吞掉后续文本，因为半写程序中的行不应被误判为 Markdown。Sources: [segments.ts](ui/src/lib/openui/segments.ts)

为了抵抗模型输出偏差，`splitOpenUiSegments` 会先执行两层规范化：把 ```` ```openui ```` 围栏转换为 marker 协议，并把同行粘连或括号形态错误的 marker 规范化为独占一行的 canonical marker。该设计的关键点是：规范化发生在分段前，否则程序段不会被识别，后续校验与 Autofix 都不会触发。Sources: [segments.ts](ui/src/lib/openui/segments.ts); [segments.ts](ui/src/lib/openui/segments.ts); [segments.ts](ui/src/lib/openui/segments.ts)

`OpenUiMarkdown` 将 Markdown 段交给既有 `MarkdownRenderer`，将 openui 段交给 `OpenUiSegment`；默认动作处理器是 `dispatchOpenUiAction`，但调用方可以通过 `onAction` 覆盖。程序段的身份由 `sessionId` 与 `messageId` 共同构成，组件复用或消息正文不再以前缀方式增长时会清空冻结帧，避免上一条消息的渲染结果污染当前消息。Sources: [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx)

程序进入渲染前会经过“本地纠偏 → 意图修复 → 整段 Autofix”的分层处置。本地纠偏优先处理纯语法形态错误；流结束后若仍不可渲染，先尝试基于 `SEARCH/REPLACE` 块的意图修复，最多三轮；后端禁用或网络/鉴权失败时回退整段修复；所有修复成功后都必须再次通过全量 parse 验收。Sources: [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx); [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx)

修复状态机的核心原则是**不把错误最终帧直接暴露给用户**。当最终程序无效但此前已有可渲染帧时，`resolveOpenUiDisplay` 保留最后一帧并继续以流式模式渲染，等待修复结果；只有完全没有历史帧时才显示“正在准备界面”或失败态。Sources: [openUiDisplay.ts](ui/src/components/openui/openUiDisplay.ts); [OpenUiMarkdown.tsx](ui/src/components/openui/OpenUiMarkdown.tsx)

可渲染性判断由 `openUiValidation` 承担，它使用 `scripts/openui-generate.mjs` 生成的 `spec.json` 创建 parser；判断语义对齐 openui 的 `isValid`，要求没有截断、未知组件/参数错误、悬空引用，并存在 root。图表还有专门诊断：空数据、中文键被 parser 丢弃、缺失 x 字段、缺少数值 series 都会在渲染前被拦截。Sources: [openUiValidation.ts](ui/src/components/openui/openUiValidation.ts); [openUiValidation.ts](ui/src/components/openui/openUiValidation.ts); [openUiValidation.ts](ui/src/components/openui/openUiValidation.ts)

```mermaid
flowchart TD
    S[openui 程序段] --> N[Unicode / marker / fence normalize]
    N --> V{流结束且可渲染?}
    V -->|是| R[OpenUiRender]
    V -->|否| C[修复缓存或已存意图]
    C --> I[意图修复 SEARCH/REPLACE]
    I --> A{全量 parse 通过?}
    A -->|是| U[采用修复程序并缓存]
    A -->|否| F[整段 Autofix 回退]
    U --> R
    F --> O{回退程序可渲染?}
    O -->|是| R
    O -->|否| K[保留最后一帧或显示失败态]
```

共享 `library` 定义了画布可用原语：根组件是 `Col`，组件包含布局、文本、输入、媒体数据、绘图和互动模块，并暴露通用函数与自定义 action。设计约束是“布局不固定”，模型自行编排原语；输入框要么改变当前页面状态，要么位于 `Form` 中并通过 `@ToAssistant` 把表单值带回对话。Sources: [library.ts](ui/src/lib/openui/library.ts); [library.ts](ui/src/lib/openui/library.ts)

`OpenUiRender` 对 `@openuidev/react-lang` 的 `Renderer` 做了薄封装：库级自定义动作如 `CopyToClipboard` 在渲染组件内部消费，其余内置动作上抛给 `onAction`；同时关闭 observability 事件，避免每次 settle 都执行额外的 JSON 序列化。Sources: [OpenUiRender.tsx](ui/src/components/openui/OpenUiRender.tsx); [OpenUiRender.tsx](ui/src/components/openui/OpenUiRender.tsx); [actions.ts](ui/src/lib/openui/actions.ts)

## 交互动作：Action Bus 的边界与安全模型

`genUiActionBus` 明确把渲染器与 store 解耦：模块内维护一组全局适配器，组件只发出规范化后的 action。默认交互保持在 UI 内，只有显式 `send_message` 才回到对话链路；这种边界避免任何程序段都能随手触发消息发送。Sources: [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts)

| Action | 规范化条件 | 执行路径 |
| --- | --- | --- |
| `send_message` | `payload.content` 或 `content` 必须为非空字符串；裸 `actionId` / 字符串不会降级成消息 | 调用 `sendMessage` 适配器 |
| `open_url` | URL 必须通过 `http:` / `https:` / `mailto:` 白名单校验 | 优先调用 `openUrl`；否则 `window.open` |
| `navigate` | 相对路径或 http(s) 绝对地址；解析后协议必须为 http(s)，并拒绝协议相对地址 | 优先调用 `navigate`；否则 `window.location.href` |
| `patch_ui` | `patches` 必须是非空数组，且每项包含 `op` 与 `path` | 调用 `patchUi`，无适配器时静默无操作 |
| `submit_form` | 合并上下文表单值与 action inline values | 调用并等待 `submitForm` 适配器 |

Sources: [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts)

`navigate` 的校验没有采用简单前缀匹配，而是先构造基准 URL 再解析目标，检查最终协议，并在未显式写 scheme 时要求同源路径。这是针对 `java\nscript:` 这类浏览器解析绕过的安全约束；`open_url` 的协议校验同样复用 `isSafeBrowserUrl`，其底层是规范化后用 `URL` 判断协议。Sources: [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [fileUrl.ts](ui/src/utils/fileUrl.ts)

OpenUI 的桥接层只处理两类内置动作：`ContinueConversation` 被组合成继续消息，`OpenUrl` 转成 `open_url`。继续消息会把表单状态追加到正文，过滤 `$` 开头的响应式绑定字段；发送动作通过 `registerOpenUiSendMessageHandler` 注册到当前会话输入框，输入框仍保留忙碌判断、模型参数与发送后清理职责。Sources: [openUiActionBridge.ts](ui/src/components/openui/openUiActionBridge.ts); [openUiActionBridge.ts](ui/src/components/openui/openUiActionBridge.ts); [openUiActionBridge.ts](ui/src/components/openui/openUiActionBridge.ts)

动作执行结果使用 `GenUiDispatchResult` 表达：无效 action 返回 `invalid`，适配器异常会被记录并返回 `error`。这使画布交互失败可观测，同时不把异常直接抛回渲染树。Sources: [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts)

## 3D 展示：从文件到 Three.js 场景

3D 入口首先依赖统一的文件类型判定：`.glb`、`.gltf` 映射到 `model3d`，`model/gltf` MIME 作为兜底；`FilePreviewSwitch` 命中 `model3d` 后渲染 `GenUiModel3D`，固定使用 520px 高度并把文件名作为 caption。Sources: [kinds.ts](ui/src/lib/filePreview/kinds.ts); [kinds.ts](ui/src/lib/filePreview/kinds.ts); [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

`resolveGenUiAssetUrl` 负责把模型输出中的 `src` 转为浏览器可请求地址：允许 `http:`、`https:`、`blob:`、`data:`；blob/data 直接透传；浏览器可达 URL 与工具文件路径走浏览器 URL 归一；若只有文件名且存在 `requestId`，则构造当前 origin 下的 file_tool preview URL。Sources: [assetUrl.ts](ui/src/components/genui/assetUrl.ts); [fileUrl.ts](ui/src/utils/fileUrl.ts); [fileUrl.ts](ui/src/utils/fileUrl.ts)

预览 URL 构造会对文件名按路径段逐段 `encodeURIComponent`，避免空格和路径分隔符导致请求失败；归一化逻辑还负责把历史 `127.0.0.1:1601`、旧域名或当前 `/tool` 路径统一迁移到当前页面 origin。Sources: [fileUrl.ts](ui/src/utils/fileUrl.ts); [fileUrl.ts](ui/src/utils/fileUrl.ts)

```mermaid
sequenceDiagram
    participant Host as FilePreviewSwitch
    participant C as GenUiModel3D
    participant L as lazy three loaders
    participant S as Three.js Scene
    participant G as GLTFLoader
    participant R as Render Loop

    Host->>C: src / caption / height
    C->>C: resolveGenUiAssetUrl(src, requestId)
    C->>L: Promise.all(loadThree, Controls, GLTF, RoomEnvironment)
    L-->>C: modules
    C->>S: Scene + Camera + Renderer + PMREM + Lights
    C->>G: load(modelUrl)
    G-->>C: gltf.scene
    C->>S: bbox 居中 + 相机距离自适应
    C->>R: requestAnimationFrame tick
    R->>S: controls.update + renderer.render
```

Three.js 相关模块全部通过 `Promise.all` 动态加载，并封装为 memoized import；同一个模块 promise 只创建一次，避免多个 3D 卡片重复触发同一动态 import。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [three.ts](ui/src/lib/lazy/three.ts)

| 参数 | 类型 | 解析规则 | 工程含义 |
| --- | --- | --- | --- |
| `src` | `string` | 经 `resolveGenUiAssetUrl` 处理，空值不初始化场景 | 防止无效模型地址进入 GLTFLoader |
| `height` | `number \| string` | 限制在 160–2000px，默认 360px | 避免异常高度撑破工作区 |
| `background` | `string` | 仅接受 hex / rgb / hsl，默认 `#0f172a` | 防止任意 CSS 串进入场景背景 |
| `autoRotate` | `boolean` | 默认开启，显式 `false` 关闭 | 不改变场景即可同步控制器 |
| `rotateSpeed` | `number \| string` | 默认 1，限制 0–3，最终映射到 `autoRotateSpeed * 2` | 约束动画速度范围 |
| `wireframe` | `boolean` | 加载后遍历材质设置 `wireframe` | 仅 `background` / `wireframe` 变化才重建场景 |
| `caption` | `string` | 作为 figure host 的 `aria-label` | 兼顾可读性与无障碍语义 |

Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

场景初始化会创建 `Scene`、`PerspectiveCamera(50, 1, 0.01, 5000)`、`WebGLRenderer`，像素比上限为 2，色彩空间为 sRGB，色调映射为 ACES Filmic；环境光照来自 PMREM + RoomEnvironment，并叠加 Ambient、Hemisphere、两盏 Directional Light。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

模型加载完成后，组件用 `Box3` 计算包围盒，把模型中心移到原点，再按最大边长和 FOV 推算相机距离，同时更新 `near` / `far` 与 OrbitControls target。这让不同尺度的 GLB 在首次进入时都能完整入镜，而不需要模型作者统一导出尺寸。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

## 生命周期、性能与资源释放

渲染循环采用多层门控：`IntersectionObserver` 控制离屏暂停，`document.visibilityState` 控制后台标签页暂停，工作区 resize 事件开始时会取消动画帧和待执行 resize，结束后重新计算尺寸并恢复；尺寸计算使用宿主容器而非 window，以兼容侧栏展开和响应式布局。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

`ResizeObserver` 通过 `requestAnimationFrame` 合并连续尺寸变化，`frameId` 与 `resizeFrameId` 在清理阶段都会被取消。该模式把高频布局事件压缩到每帧一次，避免拖拽工作区分隔条时反复触发 `renderer.setSize`。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

清理使用栈式步骤并逆序执行，且单步失败会被捕获并记录，确保某个资源释放异常不阻断其余清理。Finally 阶段的 effect cleanup 先设置 `disposed`，即使动态依赖尚未加载完成，也会阻止后续初始化继续写入 DOM。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

资源释放覆盖 renderer DOM、renderer、PMREMGenerator、环境纹理、OrbitControls、模型 geometry、材质和纹理、动画帧、监听器以及两个 Observer。纹理释放没有依赖 `Material.dispose()` 的隐式行为，而是显式遍历常见纹理槽位，并用跨材质共享的 `Set` 防止同一纹理被重复 dispose。Sources: [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx); [disposeThreeMaterialTextures.ts](ui/src/components/genui/disposeThreeMaterialTextures.ts)

## 扩展点与排障

扩展画布能力时，优先修改共享 `library` 并保持组件原语的稳定性；新增宿主副作用时，优先扩展 `GenUiActionType`、`GenUiActionAdapters` 与 `normalizeAction` 的安全校验，而不是在渲染组件中直接访问全局 store。Sources: [library.ts](ui/src/lib/openui/library.ts); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts)

| 现象 | 首要检查点 | 原因定位 |
| --- | --- | --- |
| 3D 区域一直 loading 或进入 error | `resolveGenUiAssetUrl` 与文件 preview URL | 非白名单协议、空 `requestId`、历史 localhost/旧域名地址 |
| 3D 文件被当成文本打开 | `resolveFilePreviewKind` | 扩展名不是 `glb`/`gltf`，MIME 也不是 `model/gltf` 前缀 |
| OpenUI 程序显示为源码 | marker / fence 规范化 | marker 未独占一行、`openui` fence 未被转换、程序块未在分段器中识别 |
| 程序最终不渲染但界面不闪错 | 上一帧冻结策略 | `resolveOpenUiDisplay` 正在保留最后可渲染帧并等待修复 |
| 点击按钮无对话消息 | action normalize 与适配器注册 | 裸字符串不会触发 `send_message`；需注册 `sendMessage` 适配器 |
| 旋转速度变化导致重下模型 | 参数 memo 分组 | `background`/`wireframe` 属于 scene 参数，`autoRotate`/`rotateSpeed` 属于控制参数 |

Sources: [assetUrl.ts](ui/src/components/genui/assetUrl.ts); [kinds.ts](ui/src/lib/filePreview/kinds.ts); [segments.ts](ui/src/lib/openui/segments.ts); [openUiDisplay.ts](ui/src/components/openui/openUiDisplay.ts); [genUiActionBus.ts](ui/src/components/genui/genUiActionBus.ts); [GenUiModel3D.tsx](ui/src/components/genui/GenUiModel3D.tsx)

## 阅读边界与下一步

本页只解释 GenUI 画布与 3D 展示本身：流式 SSE 如何进入前端、React 工作台如何搭建、文件预览体系如何覆盖 Office/PDF 等类型，属于相邻页面主题。继续阅读时可先回看 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md)，再进入 [文件预览与历史回放前端](./27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md)；若需要理解动作最终如何回到 Agent 请求，可转到 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)。Sources: [openUiActionBridge.ts](ui/src/components/openui/openUiActionBridge.ts); [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)