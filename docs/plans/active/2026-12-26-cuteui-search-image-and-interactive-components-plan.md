# Cute UI 搜图链路与交互组件扩展计划

> 日期：2026-12-26
> 状态：实施完成（P0–P4 代码、自动验收与 121 个正式组件的真实 Chrome 全量矩阵均已完成；重复组件已合并，旧名仅作隐藏别名）
> 说明：第 2 节的组件清单是合并前的扩展基线；最终正式组件清单和合并规则见第 11 节。
> 关系：`2026-12-24-cuteui-js-runtime-plan.md`、`2026-12-25-cuteui-hardening-plan.md` 的后续计划；先收口 SearchImage，再分批扩展交互组件。
> 范围：Cute UI JS 链路；SearchImage / Image 的共享媒体实现会同步影响旧 OpenUI 的展示，但不新增旧搜索接口。

---

## 0. 结论摘要

1. **SearchImage 改为纯 URL 展示组件。** 模型先调用已有 `web_search`（`include_images: true`）拿到图片 URL，再把 URL 传给 `<SearchImage src="..." />`。组件本身不请求 `/api/wiki`、`/api/image-search`，也不维护搜索缓存。
2. **不新增图片搜索后端。** 当前仓库没有 `/api/wiki` 和 `/api/image-search` 后端接口，前端也不应该继续依赖这两个不存在的地址。模型通过已有搜索工具拿到真实 URL，浏览器按 `<img>` 正常加载即可。
3. **交互组件统一走“宿主组件 + 受控事件 + 宿主 rAF/Canvas”模型。** 模型传数据、指令和状态；宿主负责 DOM、指针、键盘、Canvas、rAF 和文件/网络等浏览器能力。不让模型代码每帧穿过 QuickJS 沙箱通信。
4. **`useQuery` / `useInterval` 是受控宿主能力，不是普通组件。** `useQuery` 允许外部 HTTP(S) API / URL，但仍由宿主统一处理 URL 校验、超时、取消、响应大小上限、限流和事件来源校验；模型代码仍不能直接调用 `fetch`。
5. **允许按需引入成熟组件依赖。** CodeMirror 6、TipTap/ProseMirror、dnd-kit 等可以由宿主封装后接入，每个能力只保留一套主依赖；仍按“画布/图形 → 数据/实时 → 输入/编辑 → 媒体/结构”分批交付，每批都能独立验收。
6. **`HtmlView` 继续作为完整 HTML 的逃生口。** 不把任意 HTML 改成半截流式；需要高频实时游戏时，优先新增宿主 `Canvas` / `GameCanvas` 类组件，或者继续使用完整 `HtmlView`。

---

## 1. 现状核对

| 事实 | 证据 / 位置 |
|---|---|
| `SearchImage` 当前有页面内存缓存 `searches` | `ui/src/lib/openui/components/media.tsx:29` |
| 每次新查询会请求 `/api/wiki` 和 `/api/image-search` | `ui/src/lib/openui/components/media.tsx:50`、`:51` |
| 查询有 500ms 延迟，失败或空结果会清掉缓存 | `ui/src/lib/openui/components/media.tsx:54`、`:69` |
| `Image` 也复用同一套 `Photo`，失败时会用 `alt` 再走一次自动搜图 | `ui/src/lib/openui/components/media.tsx:129` 附近 |
| `SearchImage` 由 Cute UI 的扩展组件注册表挂入 | `ui/src/lib/cuteui/components/extended.tsx:134`、`:164` |
| 当前目录签名仍是 `SearchImage(query, aspectRatio, radius, fit)` | `ui/src/generated/cuteui/components-index.txt:74` |
| 已有 `web_search` 支持 `include_images`，返回图片 URL | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebSearchTool.java:85`、`:159` |
| 工具投影会把 `images` 输出给模型 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java:1021` |
| 当前 Cute UI 已注册约 110 个组件 | `ui/src/lib/cuteui/component-registry.ts`、`ui/src/generated/cuteui/components-index.txt` |
| 已有 `Map`、`Chart`、`Table`、`EditableTable`、`Tabs`、`Accordion`、`Steps`、`DatePicker`、`Modal`、`Form`、`Code`、`CodeBlock`、`ImageGallery`、`YouTube`、`Timer`、`Svg` 及 SVG 图元 | `ui/src/lib/cuteui/components/*` |
| 已有依赖可复用：`three`、`echarts`、`maplibre-gl`、`@tanstack/react-virtual`、`@pierre/diffs`、`shiki`、`motion` | `ui/package.json:38`、`:40`、`:53`、`:55`、`:70`、`:75` |
| 沙箱代码禁止 `fetch`、定时器、DOM 和浏览器全局对象；事件 payload 上限 8KB | `ui/src/lib/cuteui/runtime/prelude.ts`、`ui/src/lib/cuteui/bridge.ts` |
| 当前 `HtmlView` 仍是完整 `srcDoc` iframe，未闭合时显示骨架 | `ui/src/lib/cuteui/components/host.tsx:198`、`ui/src/components/cuteui/ViewTree.tsx:148` |

### 1.1 用户要的组件里，已经有的

- 图形基础：`Svg`、`G`、`Circle`、`Ellipse`、`Rect`、`Line`、`Path`、`Polyline`、`Polygon`、`SvgText`
- 交互基础：`Button`、`Input`、`Textarea`、`Select`、`Slider`、`Switch`、`Checkbox`、`Tabs`、`Accordion`、`Modal`、`Popover`、`Carousel`
- 数据展示：`Chart`、`BarChart`、`LineChart`、`AreaChart`、`ScatterChart`、`Table`、`EditableTable`、`EntityList`、`List`
- 表单/流程：`Form`、`FormControl`、`Steps`、`DatePicker`、`RadioGroup`、`CheckBoxGroup`、`SwitchGroup`
- 媒体/内容：`Image`、`ImageBlock`、`ImageGallery`、`Code`、`CodeBlock`、`Markdown`、`YouTube`
- 宿主能力：`Map`、`MapMarker`、`HtmlView`、`Timer`、`Celebration`

### 1.2 用户要的组件里，当前没有或只有近似的

- 画布/图形：`Canvas`、`DrawingBoard`、`Scene`、`Dots`、`Motion`、`PointCloud`、`Model3D`
- 地图增强：热力层、路径动画、区域绘制
- 图结构：自动布局流程图/关系图 `GraphView`
- 数据实时：`useQuery`、`useInterval`、`LiveChart`、`VirtualTable`
- 输入编辑：`RichTextEditor`、`CodeEditor`、`ColorPicker`、`DateRangePicker`、`FileUpload`、`Wizard`、`Rating`、`DragSortList`
- 媒体增强：`AudioWaveform`、`VideoChapters`、`ImageAnnotation`、`ImageCompare`
- 结构与导航：`TreeView`、`TimelineView`、`KanbanBoard`、`DiffView`

---

## 2. SearchImage 修复方案

### 2.1 新的组件契约

推荐把 `SearchImage` 改成只负责显示：

```tsx
<SearchImage
  src="https://example.com/photo.jpg"
  alt="上海外滩夜景"
  aspectRatio={16 / 9}
  radius="lg"
  fit="cover"
/>
```

建议 props：

```ts
{
  src?: string;                 // 新契约必填，http/https 图片直链；旧 query-only 消息缺省时显示占位
  query?: string;               // 仅兼容旧消息的展示文案，不触发搜索
  alt?: string;                 // 图片说明，默认空字符串
  aspectRatio?: number;         // 默认 1.5，限制在合理范围
  radius?: Radius;
  fit?: "cover" | "contain";
}
```

原则：

- `src` 必须来自模型本次 `web_search` 结果或用户明确提供的 URL。
- 组件内部不发起搜索请求，不把 query 当作搜索词，不维护搜索 Map。
- 只接受 `http` / `https` 图片 URL；拒绝 `javascript:`、`data:text/html` 等危险协议。
- 加载中、加载失败都显示明确占位；失败不自动改写 URL，不偷偷重试搜索。
- 继续使用 `referrerPolicy="no-referrer"`、`loading="lazy"`、`decoding="async"`，降低外链防盗链和首屏阻塞风险。

### 2.2 模型数据流

1. 用户要求“找一张上海外滩的图片并展示”。
2. 模型先调用已有工具：

   ```json
   {
     "query": "上海外滩 夜景",
     "include_images": true
   }
   ```

3. 工具返回结果里的 `images` 给出真实图片 URL。
4. 模型从结果里选一个最匹配的直链，生成：

   ```tsx
   <SearchImage src="https://..." alt="上海外滩夜景" aspectRatio={16 / 9} />
   ```

5. 浏览器直接加载该 URL；重复显示同一 URL 时由浏览器 HTTP 缓存复用，不需要项目自己再做搜索缓存。
6. 如果搜索没有图片结果，模型不要输出空 `SearchImage`，改用 `Callout` 或文字说明“没有找到合适图片”。

### 2.3 需要删除的旧代码

在 `ui/src/lib/openui/components/media.tsx`：

- 删除 `searches` Map。
- 删除 `getJson`、`safeJson`、`useImageSearch`。
- 删除 `Photo` 里的自动搜索分支。
- 删除 `SearchImage` 的 `query` 搜索逻辑。
- `Image` 的“失败后按 alt 搜图”也同步收口为纯 URL 展示，避免同一个失效接口继续留在代码里。

需要同步调整：

- `ui/src/lib/cuteui/components/extended.tsx`：继续复用共享媒体实现，但确认 `SearchImage` 的目录描述已变成“显示已有图片 URL”。
- `ui/src/lib/cuteui/prompt.ts`：加入工具使用纪律，要求先搜图、再填 URL。
- `ui/src/generated/cuteui/*`：运行 `pnpm cuteui:build` 重新生成。
- `evals/cuteui/cases.json`：现有 `SearchImage` fixture 仍是 `query`，改为 URL 形式，并增加“没有图片结果时不要生成组件”的断言。
- `docs/architecture/cute-ui-runtime.md`：更新 SearchImage 已知漂移说明，删除“依赖后端接口”的旧描述。

### 2.4 提示词与工具纪律

建议在 Cute UI 常驻提示词中加入：

- 需要图片时，先调用 `web_search`，并把 `include_images` 设为 `true`。
- 只能使用搜索结果里真实返回的图片 URL，不能编造 URL，也不能把搜索页面 URL 当图片直链。
- 只有拿到可用 URL 后才生成 `SearchImage`；没有图片结果时改用文字或 `Callout`。
- `SearchImage` 不再接受 `query` 自动搜图；不要写 `<SearchImage query="..." />`。
- 不要把长 HTML 或大段图片说明塞进首块；图片组件放在标题/说明之后。

已有 `web_search` 工具本身不需要新增接口；只需要确认它在 Cute UI 使用的 Agent 工具集合中可用，并让模型按上述顺序调用。

### 2.5 历史消息兼容决策（已确认）

旧会话里可能存有 `<SearchImage query="..." />`。本次不应恢复自动搜索，也不应新增后端接口。

已确认做法：

- 新生成只使用 `src`。
- 旧消息缺少 `src` 时，组件直接显示图片占位，不发起网络请求。
- 不保留 `query` 搜索路径，不做新旧双链路。
- `query` 仅为兼容旧消息校验保留，不参与搜索；`SearchImage` 的 Zod schema 允许旧消息通过校验并进入占位渲染，避免触发无意义的 Autofix。

### 2.6 SearchImage 验收标准

- `rg "/api/wiki|/api/image-search" ui/src` 不再命中搜索实现。
- `SearchImage` 只凭 `src` 就能显示图片，加载失败显示占位，不触发任何搜索请求。
- 真实模型用例中，模型先调用 `web_search(include_images=true)`，再输出带真实 URL 的 `SearchImage`。
- 无图片结果时不生成空组件。
- `pnpm cuteui:check`、相关单测、浏览器冒烟和文档检查通过。

---

## 3. 交互组件共性设计

### 3.1 组件边界

每个新交互组件都遵守：

- **宿主拥有浏览器能力**：Canvas、SVG、指针、键盘、文件选择、音频、视频、rAF、滚动、网络请求都留在宿主 React 组件里。
- **模型只传数据/指令**：例如 `commands`、`entities`、`tracks`、`columns`、`steps`、`strokes`，不传 DOM 操作，不传任意脚本。
- **高频循环不经过 QuickJS**：动画帧、拖拽中的坐标、画板笔迹采样都在宿主本地完成；只把节流后的增量或最终结果发给沙箱。
- **事件有明确语义**：统一使用 `onChange`、`onStroke`、`onDrop`、`onSelect`、`onRangeChange`、`onQueryChange` 等名字，并在注册表 `events` 中声明。
- **用户手势与合成事件分离**：键盘/指针/点击可触发用户手势；rAF 自动 tick、计时器 tick 只能更新本地状态，不能自动触发 `toAssistant` / `openUrl` 等宿主动作。
- **资源有上限**：笔画点数、节点数、表格行数、图表点数、上传文件大小、代码长度都要有硬上限。
- **可访问性与降级**：尊重 `prefers-reduced-motion`；后台标签页暂停 rAF；无 Canvas/WebGL 时显示可读占位。

### 3.2 高频事件方案

当前 `ui/src/lib/cuteui/bridge.ts` 的事件 payload 上限是 8KB。新组件不能每来一个点就穿过沙箱：

- 画板：宿主本地维护当前 stroke，按 50ms 或每 16 个点批量发送 `onStrokeChunk`；`pointerup` 发送最终 `onStrokeEnd`。
- 拖拽：拖动过程中只更新宿主本地预览；`drop` 时发送 `{ id, fromIndex, toIndex }`。
- Canvas/Scene 动画：宿主 rAF 自己播放，模型只传关键帧/轨迹数据；不逐帧回调 QuickJS。
- 实时图表：宿主维护环形缓冲区，按 250ms～1s 节流发布可见数据；完整数据不跨桥。

如果某个组件需要 WASD / 键盘实时输入：

- 宿主组件在获得焦点时监听 `keydown` / `keyup`，维护按键状态；
- 宿主 rAF 循环负责移动、碰撞、绘制；
- 只有开始/结束、得分、用户确认等语义事件回传沙箱；
- 不把 60fps 的按键状态逐帧发送给 QuickJS。

### 3.3 `useQuery` / `useInterval` 的特殊边界（接口范围已确认）

这两个不是普通展示组件：

- **`useInterval`**：可以由宿主时钟驱动，但默认只用于时钟、倒计时、轮播、低频刷新。最小间隔和最大运行时间要限制；隐藏页暂停；tick 标记为合成事件；不能自动提交消息或打开 URL。高频动画一律用宿主 `Motion` / `Canvas` / `Scene`，不要用 `useInterval`。
- **`useQuery`**：允许模型指定外部 HTTP(S) API / URL，但模型代码本身仍不能直接写 `fetch`。宿主必须负责 URL 协议校验（只允许 `http` / `https`）、可选域名策略、超时、取消、响应大小上限、限流、缓存和统一错误结构；默认不带登录凭据（`credentials: "omit"`），不自动读取 Cookie / localStorage，也不允许访问任意本地文件协议。

建议先做 `useInterval` 和 `LiveChart` / `VirtualTable`；`useQuery` 可以按计划接入外部 URL，但网络边界由宿主组件实现，不能把任意网络权限直接交给 QuickJS 沙箱。

### 3.4 依赖策略（已确认可按需引入）

优先复用现有依赖：

- 图表：`echarts`
- 地图：`maplibre-gl`
- 3D：`three`
- 虚拟滚动：`@tanstack/react-virtual`
- Diff：`@pierre/diffs`
- 高亮：`shiki`
- 动画：`motion`

新增依赖按能力引入，每个能力只保留一套主栈：

- 拖拽排序/看板：建议只引入 `@dnd-kit/core` + `@dnd-kit/sortable`，不要同时引入多套拖拽库。
- 代码编辑器：优先 CodeMirror 6，体积小于 Monaco；运行代码仍通过受控宿主动作，不在 iframe 里 `eval`。
- 富文本编辑器：使用 TipTap/ProseMirror 作为唯一富文本栈，不要自研完整 contenteditable 编辑器。
- 图结构：先做确定性分层布局的 SVG `GraphView`；只有在需要自由拖拽、缩放、复杂自动布局时再评估 `@xyflow/react` 或 ELK，避免一开始引入两套图编辑栈。

---

## 4. 组件清单与建议批次

| 类别 | 用户要的能力 | 现有基础 | 计划组件 / 方案 | 批次 |
|---|---|---|---|---|
| 搜图 | 模型搜图后展示 | `SearchImage`、`Image` | **SearchImage 纯 URL 重构**；`Image` 去掉隐式搜图 | P0 |
| 画布 | 任意绘制 + 动画，模型传指令宿主执行 | `Svg` + 图元、`HtmlView` | `Canvas`：声明式场景/命令 + 宿主 rAF；不做任意 JS | P1 |
| 画板 | 用户手写/画给模型看 | 无 | `DrawingBoard`：pointer capture、笔迹批处理、`onStroke` | P1 |
| 图形原语 | 粒子、点阵、流体模拟 | `Svg`、`motion` | `Scene`、`Dots`、`Motion`、`PointCloud` | P1 |
| 3D | 简单模型旋转缩放 | `three` | `Model3D`（或 `Surface3D`）：轨道旋转/缩放/自动旋转 | P2 |
| 地图增强 | 热力层、路径动画、区域绘制 | `Map`、`MapMarker` | 扩展 `Map`：`heatPoints`、`routes`、`regions`、区域点击事件 | P2 |
| 图结构 | 流程图、关系图、自动布局 | `Svg` | `GraphView`：节点/边 + 分层布局 + 拖拽覆盖位置 | P2 |
| 数据查询 | 界面自己拉数据刷新 | 无，当前禁止 `fetch` | `useQuery`：宿主代理外部 HTTP(S) URL、缓存、取消、限流 | P3（宿主安全边界） |
| 定时 | 倒计时、实时时钟、轮播 | `Timer` | `useInterval`：宿主时钟、隐藏页暂停、合成事件隔离 | P1/P3 |
| 实时图表 | 折线图实时追加点 | `LineChart`、`Chart` | `LiveChart`：环形缓冲、节流刷新、暂停/继续 | P2 |
| 大表格 | 万行数据不卡 | `Table`、`EditableTable` | `VirtualTable`：复用 `@tanstack/react-virtual`，固定行高/虚拟滚动 | P2 |
| 富文本 | 富文本编辑器 | `Textarea`、`Markdown` | `RichTextEditor`：TipTap 或受控 Markdown 降级方案 | P3 |
| 代码编辑 | 带高亮、可运行回传 | `Code`、`CodeBlock`、`shiki` | `CodeEditor`：CodeMirror 6 + 高亮；运行通过宿主动作 | P3 |
| 选择器 | 颜色、日期范围 | `DatePicker`、`Input` | `ColorPicker`、`DateRangePicker` | P1 |
| 上传 | 文件上传区 | 无 | `FileUpload`：本地选择/预览/元数据事件；实际上传走宿主动作 | P3 |
| 流程 | 多步向导 | `Steps`、`Tabs` | `Wizard`：步骤数据、当前步、前后切换事件 | P1 |
| 反馈 | 评分、投票 | 无 | `Rating`、`Vote`（或合并为 `Rating` 的 `mode`） | P1 |
| 排序 | 拖拽排序列表 | 无 | `DragSortList`：dnd-kit，drop 时回传顺序 | P2 |
| 看板 | 卡片拖拽看板 | `Grid` + 卡片 | `KanbanBoard`：列/卡片/拖拽，复用 dnd-kit | P2 |
| 媒体 | 音频波形播放器 | 无 | `AudioWaveform`：Web Audio 解码 + Canvas 波形 | P4 |
| 媒体 | 视频章节标记 | `YouTube` | `VideoChapters`：HTML5 video + 章节标记/跳转 | P4 |
| 媒体 | 图片标注 | 无 | `ImageAnnotation`：图上打点/圈选，回传坐标 | P4 |
| 媒体 | 图片前后对比 | `Image` | `ImageCompare`：左右滑杆，前后两张图 | P4 |
| 结构 | 树形视图 | `List`、`Accordion` | `TreeView`：展开/折叠/选择/懒加载 | P4 |
| 结构 | 可缩放时间线 | `List` 的 timeline 展示 | `TimelineView`：时间轴、缩放、事件/区间 | P4 |
| 结构 | Diff 视图 | `@pierre/diffs` | `DiffView`：复用现有 diff 依赖，支持 unified/split | P4 |

---

## 5. 分阶段实施

### 阶段 P0：SearchImage 收口（已完成）

目标：先把失效的搜图链路彻底移除，确保组件只显示模型传入的真实图片 URL。

任务：

1. 修改 `ui/src/lib/openui/components/media.tsx`，删除自动搜索和缓存代码。
2. 调整 `SearchImage` props 和描述；确认 `Image` 的兜底搜索一并移除。
3. 更新 `ui/src/lib/cuteui/prompt.ts` 的搜图工具纪律。
4. 更新 `evals/cuteui/cases.json` 的 SearchImage fixture。
5. 重新生成 `ui/src/generated/cuteui/*` 与 `Cute-agent-domain/src/main/resources/cuteui/*`。
6. 更新 `docs/architecture/cute-ui-runtime.md` 的 SearchImage 已知漂移。

验收：

- 代码里不再出现 `/api/wiki`、`/api/image-search` 搜索调用。
- 真实模型搜图用例先调用 `web_search`，再输出带 URL 的 `SearchImage`。
- 图片加载成功/失败、无搜索结果、非法 URL 都有明确表现。

完成记录（2026-12-26）：`SearchImage` 已改为纯 URL 展示并移除 `/api/wiki`、`/api/image-search` 自动搜索；旧 Cute UI `query` 属性与旧 OpenUI 位置参数均只显示占位。Cute UI/OpenUI 提示词、生成目录、Java resources 与 31 题固定评测已同步，`media.test.tsx` 覆盖合法 URL、旧 query 占位、非法协议和加载失败无搜索请求。

### 阶段 P1：交互基础层 + 低风险组件（已完成）

目标：建立宿主高频交互的公共模式，先交付不涉及网络和任意脚本的组件。

任务：

1. 在 `ui/src/lib/cuteui/components/` 增加宿主组件辅助：焦点管理、pointer capture、rAF 暂停/恢复、事件节流批处理。
2. 实现 `Canvas`：模型传声明式 `commands` / `scene`，宿主 Canvas 2D 绘制；可选宿主 rAF 动画；支持只读展示。
3. 实现 `DrawingBoard`：宿主监听 pointer 事件，本地维护当前笔迹，按块回传 `onStroke` / `onStrokeEnd`。
4. 实现 `Scene`、`Dots`、`Motion`：复用 SVG/Canvas 宿主渲染，支持数据驱动粒子、点阵、关键帧动画。
5. 实现低风险控件：`ColorPicker`、`DateRangePicker`、`Wizard`、`Rating`。
6. 为每个组件补 Zod props、事件声明、注册表注册、目录生成和单测。

验收：

- 画板连续拖动画线不卡顿，事件 payload 不超过上限，最终笔迹可回传沙箱。
- Canvas 动画在宿主 rAF 运行，隐藏页暂停，不产生逐帧 QuickJS 消息。
- 所有组件可被 `get_ui_components` 查询，参数/事件与目录一致。

### 阶段 P2：数据与图形组件（已完成）

目标：补齐实时数据、虚拟列表、地图增强、图结构和 3D。

任务：

1. `LiveChart`：复用 ECharts，宿主维护环形缓冲区，支持追加、暂停、清空、最大点数。
2. `VirtualTable`：复用 `@tanstack/react-virtual`，支持列定义、行点击、固定高度、空态。
3. `Map` 增强：在现有 `MapView` 上增加热力点、路径/路线、区域多边形和区域点击事件。
4. `GraphView`：节点/边数据结构，先做确定性分层布局，支持节点点击、边点击、手动坐标覆盖。
5. `Model3D`：复用 `three`，支持简单模型/几何体旋转、缩放、自动旋转；不开放任意 shader 代码。
6. `useInterval`：先做宿主时钟 + 合成事件隔离，不开放自动宿主动作。
7. `DragSortList`、`KanbanBoard`：引入 dnd-kit，拖动只更新宿主本地预览，drop 时回传顺序。

验收：

- 万行 `VirtualTable` 只渲染视口附近行，滚动无明显掉帧。
- `LiveChart` 追加 1,000+ 点仍流畅，后台页暂停刷新。
- 地图热力/路径/区域能显示并可点击回传。
- 图结构 50 节点以内自动布局正确，点击事件可回传。
- 拖拽排序不会在拖动过程中频繁穿过沙箱。

### 阶段 P3：输入编辑与受控数据（已完成）

目标：补齐输入编辑类组件；`useQuery` 单独做安全评审。

任务：

1. `FileUpload`：只做本地选择、预览、文件元数据事件；实际业务上传通过宿主动作或明确的白名单接口。
2. `RichTextEditor`：评估 TipTap/ProseMirror；若不允许新增依赖，先交付受控 Markdown 编辑器 + 预览，不伪装成完整富文本。
3. `CodeEditor`：CodeMirror 6 + 高亮；运行按钮只通过宿主动作回传代码，不在 iframe 内执行任意脚本。
4. `useQuery`：设计宿主 URL 校验、超时、AbortController、缓存、限流、参数大小限制、响应大小上限和错误返回结构；允许外部 HTTP(S) URL，但禁止模型直接 `fetch`，默认不带凭据。
5. 增加对应提示词、目录描述和测试。

验收：

- 文件选择、代码编辑、富文本编辑都能回传结构化事件。
- 代码运行请求有明确确认和权限边界，不会静默访问网络。
- `useQuery` 可以访问外部 HTTP(S) URL，取消/超时/限流/响应上限生效，非法协议被拒绝。

### 阶段 P4：媒体与结构组件（已完成）

目标：补齐音频/视频、图片标注/对比、树/时间线/Diff。

任务：

1. `AudioWaveform`：Web Audio 解码 + Canvas 波形 + 播放进度；限制文件大小和时长。
2. `VideoChapters`：HTML5 video + 章节列表/标记/跳转。
3. `ImageAnnotation`：宿主 Canvas/SVG 叠加层，支持打点、矩形/圈选、回传归一化坐标。
4. `ImageCompare`：左右滑杆对比前后图片，支持键盘操作。
5. `TreeView`：递归节点、展开/折叠、选择、可选懒加载。
6. `TimelineView`：时间轴、缩放、区间/事件标记。
7. `DiffView`：复用 `@pierre/diffs`，支持 unified/split 和折叠。

验收：

- 标注坐标不依赖屏幕像素，缩放后仍能对应原图。
- 音频/视频播放、暂停、跳转状态正确。
- 树/时间线/Diff 在大量数据下使用虚拟滚动或折叠降级。

### 阶段 P5：提示词、评测与文档收口（已完成，浏览器全量矩阵待补）

每批组件完成后同步：

- `ui/src/lib/cuteui/prompt.ts`：什么时候用哪个组件、必须传什么、禁止什么。
- `ui/src/lib/cuteui/components/*`：Zod schema、events、description、资源上限。
- `ui/src/generated/cuteui/*` 与 `Cute-agent-domain/src/main/resources/cuteui/*`：重新生成。
- `ui/src/lib/cuteui/*.test.ts(x)`、`ui/src/components/cuteui/*.test.tsx`：组件与流式交互测试。
- `evals/cuteui/cases.json`：增加代表题，至少覆盖画板、拖拽、实时图表、虚拟表格、搜图。
- `docs/architecture/cute-ui-runtime.md`、`docs/architecture/frontend-architecture.md`、`docs/reference/test-suite-map.md`。

---

## 6. 安全与性能约束

### SearchImage

- 只允许 `http` / `https` 图片 URL。
- 不在组件内 `fetch`，不在组件内搜索，不把图片 URL 写入新的缓存层。
- 图片加载失败只显示占位，不自动重试不存在的后端接口。
- 浏览器缓存负责重复加载；生成代码本身已经是 Execution Ledger 的内容源。

### 高频交互

- 宿主组件拥有 rAF、Canvas、键盘和指针；QuickJS 不参与逐帧循环。
- 事件按块/按帧合并，遵守 8KB payload 上限。
- 隐藏标签页暂停 rAF/计时；尊重 `prefers-reduced-motion`。
- 画板/标注/表格/图结构都设置最大点数、节点数、行数和深度。

### 受控能力

- `useInterval` 的 tick 是合成事件，不能触发 `toAssistant` / `openUrl`。
- `useQuery` 只允许外部 HTTP(S) URL，由宿主执行 URL 校验、取消、超时、限流和响应大小上限；禁止凭据泄露和无限并发。
- `FileUpload` 只返回受限元数据；真正上传必须走明确的宿主权限。
- 代码编辑器不直接执行任意代码；运行通过受控宿主动作并提示用户确认。

### HtmlView

- 继续作为完整 HTML 的逃生口，不改成半截流式。
- 需要 WASD 等实时游戏时，优先新增宿主 `Canvas` / `GameCanvas` 组件；需要完全自由玩法时继续使用完整 `HtmlView`。
- 不允许把任意 HTML 字符串拆成小块直接替换 `srcDoc`，避免游戏状态重置和半截脚本执行。

---

## 7. 测试与验收总表

| 范围 | 测试 |
|---|---|
| SearchImage | 无网络请求、合法 URL、加载失败占位、非法协议拒绝、提示词要求先 `web_search` |
| 画板 | pointer down/move/up、笔迹批处理、payload 上限、撤销/清空 |
| Canvas / Scene / Motion | 宿主 rAF、隐藏页暂停、reduced motion、命令渲染 |
| 拖拽排序 / 看板 | 拖动预览、drop 回传顺序、键盘可达性 |
| LiveChart / VirtualTable | 追加/滚动性能、点数/行数上限、空态 |
| 地图增强 / GraphView / Model3D | 图层显示、点击事件、节点/模型交互 |
| useInterval | 隐藏页暂停、合成事件不触发宿主动作 |
| useQuery | 外部 HTTP(S) URL、超时、取消、限流、响应上限、错误结构 |
| 编辑器 / 文件上传 | 输入回传、大小限制、无任意脚本执行 |
| 媒体/结构 | 波形/章节/标注坐标/对比滑杆/树/时间线/Diff |
| 目录与文档 | `pnpm cuteui:build`、`pnpm cuteui:check`、文档检查 |

浏览器验收至少覆盖：

- 真实模型生成 SearchImage 并显示外链图片；
- 画板连续绘制不卡顿；
- 拖拽排序和看板拖拽；
- 实时图表追加数据；
- 万行虚拟表格滚动；
- 地图热力/路径和 GraphView；
- 移动端触摸、中文输入法、键盘操作和 `prefers-reduced-motion`。

---

## 8. 已拍板与实施时保留的选择

已拍板：

1. 旧 `SearchImage(query=...)` 历史消息直接显示占位，不恢复自动搜索。
2. `useQuery` 允许外部 HTTP(S) API / URL，由宿主保留协议校验、超时、取消、限流和响应上限。
3. 允许按需新增 CodeMirror 6、TipTap/ProseMirror 和 dnd-kit；每个能力只保留一套主依赖。
4. 常用实时游戏走宿主 `Canvas` / `GameCanvas`；完全自由的一次性玩法继续走完整 `HtmlView`，不在 `HtmlView` 上做半截 HTML 流式。

实施时再定：

1. 图结构先做小型 DAG 的轻量 SVG 分层布局；只有当交互复杂度确实超出 SVG 方案时再引入 React Flow/ELK。
2. `useQuery` 首版优先 GET/JSON 与文本响应，POST、请求体和鉴权方式按具体用例再扩展，仍由宿主统一封装。

---

## 9. 明确不做

- 不新增 `/api/wiki`、`/api/image-search` 或新的图片搜索后端。
- 不在前端保留 SearchImage 自动搜索和搜索缓存。
- 不让模型代码任意 `fetch`、操作 DOM、创建定时器或逐帧调用 QuickJS。
- 不把 `HtmlView` 改成半截 HTML 流式渲染。
- 不为了一个组件引入多套重复依赖。
- 不在组件未验收前一次性修改全部提示词和全部评测用例。

---

## 10. 实施完成记录（2026-12-26）

- 已引入并注册 26 个宿主组件：`Canvas`、`DrawingBoard`、`Scene`（后合并到 `Canvas`，旧名保留为隐藏别名）、`Dots`、`Motion`、`PointCloud`、`Model3D`、`GraphView`、`LiveChart`、`VirtualTable`、`ColorPicker`、`DateRangePicker`、`Wizard`、`Rating`、`FileUpload`、`CodeEditor`、`RichTextEditor`、`DragSortList`、`KanbanBoard`、`AudioWaveform`、`VideoChapters`、`ImageAnnotation`、`ImageCompare`、`TreeView`、`TimelineView`、`DiffView`；`Map` 增加 `heatPoints`、`routes`、`regions` 及对应点击事件。去重合并后注册表总数为 121 个正式组件。
- 新增依赖：CodeMirror 6（`codemirror`、`@codemirror/state`、`@codemirror/view`、`@codemirror/lang-javascript`、`@codemirror/lang-json`）、TipTap（`@tiptap/react`、`@tiptap/starter-kit`）、dnd-kit（`@dnd-kit/core`、`@dnd-kit/sortable`、`@dnd-kit/utilities`）。
- `useQuery` 宿主执行器落在 `ui/src/lib/cuteui/runtime/host-query.ts`：只允许外部公网 http(s) GET，拒绝带凭据/内网地址，默认 `credentials: "omit"`，提供超时、取消、并发与启动间隔限流、32 条缓存、1MB 响应上限；结果通过 `applyLocalShared` 以 `__query:` 前缀回灌当前块。
- `useInterval` 由 `CuteUiBlock` 宿主时钟调度：最小 250ms、最多 8 个、隐藏页暂停，tick 直接派发沙箱但不进入宿主动作桥；`Timer` 与 `useInterval` 的合成事件都不能触发 `toAssistant` / `openUrl` / `copy`。
- 高频交互留在宿主：Canvas/画板/点云/3D 使用宿主 rAF 或 Canvas，DrawingBoard 按帧合并重绘，LiveChart 低频节流回传，VirtualTable 只渲染视口行，编辑器与拖拽使用成熟库封装；`HtmlView` 保持完整 HTML 逃生口，不做半截流式。
- 两个按现有项目约束保留的轻量实现：`DiffView` 使用内联轻量 diff，避免 `@pierre/diffs` 的 Shadow DOM 在聊天内联场景引入额外卡顿（工作区完整 Diff 仍走现有 `PatchViewer`）；`AudioWaveform` 支持模型传入 `samples` 或原生音频 URL，未传 `samples` 时显示确定性占位波形，不在组件内额外抓取音频字节。
- 提示词与目录已同步：`pnpm cuteui:build` 生成三份产物并同步后端 resources；`pnpm cuteui:check` 通过。
- 自动验收：`tsc -b` 通过；Cute UI 定向测试 31 个文件 / 214 个用例通过；固定评测 37/37（编译、渲染、验收全通过）；`pnpm cuteui:accept` 真实 Chrome 通过（light 121/121、dark 121/121、扩展交互矩阵 20/20）。

## 11. 组件去重合并记录（2026-12-26）

- 合并后模型只看到 121 个正式组件；旧名通过 `component-aliases.ts` 注册为隐藏别名，只用于历史消息回放，不进入提示词和 `get_ui_components` 目录。
- 无视觉差异、直接合并：`Scene → Canvas`、`Tag → Badge`、`Divider → Separator`、`PieChart → Chart`、`MetricIndicatorInline / MetricIndicatorWithStrikethrough → MetricIndicator(variant)`、`MapMarker` 删除（地图点继续由 `Map.markers` 声明）。
- 结构相似但保留原视觉：5 个 `*CardBlock` 合并为 `CardGrid(variant)`，`ImageTextLarge` 合并为 `ImageText(size="large")`；每个 `variant` 保留原 JSX 和 CSS。
- 跨体系合并：保留 `CodeBlock`（Prism + 图标复制）、`Callout`（圆角卡片）、`Image`（固定比例 + 错误态）、`Markdown`（底层换成 react-markdown + 官方代码块/表格 + `card`/`sunk` 变体），对应旧名 `Code`、`TextCallout`、`ImageBlock`、`MarkDownRenderer` 仅作隐藏别名。
