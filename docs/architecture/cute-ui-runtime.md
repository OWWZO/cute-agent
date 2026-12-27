---
title: Cute UI JS 运行时契约
type: explanation
status: active
owner: wwz
created: 2026-12-24
last_reviewed: 2026-12-27
verified_commit: working-tree
scope: ui/src/lib/cuteui + components/cuteui + cuteui repair api
source_zread:
supersedes:
superseded_by:
---

# Cute UI JS 运行时契约

## 它解决什么问题

Cute UI 让模型在回答里输出 `cute-ui` 围栏中的同步 JavaScript + JSX，由浏览器编译、沙箱执行并渲染成宿主 React 组件。它不执行模型代码于后端，也不依赖服务端编译服务。

## 当前系统怎么做

主链路固定为：

`Markdown 围栏扫描 → 编译 Worker（Sucrase；失败时懒加载主线程同源编译器兜底）→ QuickJS Worker → ViewNode 视图树 → 注册表 Zod 校验 → React 宿主组件`

流式发布与自动修复以“代码块是否定版”为硬边界：未闭合的 `cute-ui` 围栏可以按闭合节点 / 默认 30ms 尾随节流节奏进入编译队列，发布 `complete` 或只含最后完整子树的 `partial` 视图；`incomplete` 或坏的中间片断保留上一版有效视图，不显示编译 / 运行时诊断，也不触发自动修复。围栏闭合（或消息进入非流式渲染）后才做终版编译、展示诊断并按需进入 Autofix。`CompileScheduler` 的 waiter 绑定 `source + final`，旧请求的在途结果不会解析新请求；同一内容的后续增量不会反复重置修复次数和预算。
- 定版编译区分“真正没写完”和“行内语法错误”：字符串未闭合但后面还有代码行时按真实 `syntax` 诊断定位到行号，并翻译成“字符串没有闭合 / 检查引号与 JSX 属性括号”的可执行提示；定版前还会用引号状态扫描预检 `level={2">` 这类“JSX 属性花括号里多写引号/漏 `}`”，直接报属性所在行，避免 Sucrase 的引号吞到几十行之后造成误导，同时不误伤 `fill={boxFill("input")}`、三元字符串等合法表达式。只有错误确实落在源码尾部、无法补全时才报“代码未写完”。自动修复预算耗尽后，不再继续显示旧的预览骨架，而是展示明确的失败卡片与诊断。

流式补全与沙箱状态的不变量：

- 补全器只替“已经写完的调用”补括号：`useState(`、`useMemo(` 等 hook 调用，以及实参为空或尾部还悬空操作符的调用，都不会被补成 `useState()` / `foo(a)`，避免把错误初始值永久写进持久 hook 槽位；`cond ? (<Grid>…)` 尚未写出 `: null` 时按三元栈补 `: null`，让已闭合的 JSX 子树在分支收尾前先渲染（`?.`、`??`、字符串/模板/注释/正则中的 `?` 不参与）。
- 每次 `SandboxSession.load` 都把本次编译产物包进独立函数作用域再执行，顶层 `const/let/var/function` 不会写入 QuickJS 全局词法环境；`render()` 只调用本次写入的 `globalThis.__cuteBlock`。因此同一块连续加载 partial、最终版或失败候选都不会出现 `redeclaration`，每次加载前仍先快照（包括首次加载），空视图或异常时恢复快照并用上一版代码重建 handler，不覆盖宿主最后有效视图。
- 流式 `preview` 只允许在未定版时对缺失的数据标识符注入 `__cute.previewValue()` 占位：占位对象支持属性/调用/空数组操作，但 `toJson` / `serialize` / `pushChild` 会丢弃它，不进入 props、文本或共享值；缺失标识符最多补 8 个，每轮重试前恢复快照。预览期间创建的 hook/shared 槽位带 `preview` 标记，用户 setter 会清掉标记，真实数据第一次严格渲染时只重建仍带标记的槽位。定版 `preview: false` 永远不注入占位，真实 `ReferenceError` 继续进入诊断与 Autofix。
- 视图树新挂载节点在根元素上带 `.cute-node-enter` 入场动画（`--cute-enter-index` 错峰，最多 6 档，每档 28ms，走 `--stagger-step`；`prefers-reduced-motion: reduce` 关闭），已有节点更新不重挂载、不重放动画；动画通过克隆组件根元素加 class 实现，不插 DOM 包裹层，避免破坏 flex/grid 的直接子选择器。
- 常驻提示词要求每个围栏是独立界面（变量、函数、Block 不能跨围栏引用，不能把数据放一个围栏、把 Block 放另一个围栏），并先交付一个只含标题和第一张卡片的小首块，再逐张补充；长列表、大量卡片按少量条目拆成多个独立围栏块，单条消息最多 8 块。围栏开头先写本块少量 `const` 数据再写 `function Block()`，Block 开头先声明 useState / useValue 和派生变量再 return；优先用宿主组件，`HtmlView` 只用于独立游戏、画布或必须完整 HTML 的嵌入页，且不放在首块长字符串中。常驻组件能完成时直接写；用到扩展组件时先按名字批量查 `get_ui_components`，再按返回的签名和限制逐项写，不能只凭名字猜参数。扩展查询保留无描述的图元签名，并明确返回批量未命中的名字；JSX 属性里的表达式必须用 `{}`；`history`、`location`、`navigator`、`globalThis` 等浏览器全局名不能用作变量名。交付前自检放在提示词最末尾，覆盖函数作用域（Block 外函数不能直接引用 Block 局部状态如 sel/scene/part，需放到 Block 内 return 前或显式传参）、调用名与定义名一致、`const`/`let` 必须与 Block 在同一围栏并写在 Block 前且不能漏写（附 BUILDS/FLOW/PARTS 反例）、字符串内不能裸插与定界符相同的 ASCII 引号（单引号串内不出现 `'`、双引号串内不出现 `"`）、数组/对象混用、JSX 属性拼接（附 `text="前缀" + name` 反例与 `text={"前缀" + name}` 正例）、嵌套 `map` 括号、模板字符串闭合，以及禁止 `<b>` 等小写 HTML 标签和 SVG 小写 `<g>`（分组用大写 `<G>`，加粗用 `<Text weight="semibold">`）等常见 JS 写法错误；`EntityList.rows` 必须是 `[{left, right}]` 数组，header/footer 是单个 `{left, right}` 对象。诊断文案同步给出 JSX 属性拼接的 `{}` 修复提示与浏览器全局名的改名建议。
- 严格校验把“根节点为空且无诊断”的渲染视为合法空界面：记录 `validatedSourceHash`、清掉之前的预览空壳，不再把依赖共享状态、初始返回 `null` 的块永久留在 `checking`；只有真正带诊断的失败才保留上一版视图。
- 严格源码载入失败后，控制器拒绝后续 `applyShared` 覆盖诊断：沙箱仍保留上一版预览供流式阶段交互，但失败态不会被旧代码重渲染“洗白”，自动修复能持续看到并处理当前源码的诊断。

同一消息的多个块由 `MessageRuntime` 协调 `useValue` 状态；块身份由“消息作用域 + 块顺序号”组成，流式增长期间保持不变。交互事件进入对应块的 Worker，新版本先试跑，成功后才替换最后有效视图。宿主 `useQuery` 结果走 `applyLocalShared` 只回灌当前块，不混入 `useValue` 的跨块广播。

流式与回放的沙箱发布都按“最新代码优先、同一块单飞”调度：前一次发布未完成时只保留最新版本，旧版本不排队、不阻塞界面刷新；每次发布完成立即同步视图。围栏一出现就预热该块的运行时（创建 Worker 与 QuickJS 会话），不等首个可编译版本；首个视图出来前保持“正在准备界面…”占位。发布去重键包含 `preview`（由 `CuteUiBlock` 的 `!final` 得出），同一份编译产物从流式预览切换到定版时一定会再以 `preview: false` 严格执行一次。实时生成与回放都将末尾含智能界面的助手行放在与结论相同的挂载位置，以回答 ID 复用同一棵树；历史首次打开时先直接编译并渲染原始回复，只有原始回复确实产生编译/运行时诊断时才查修复意图，查到补丁后在展示层重放，不再让有效历史界面卡在查询等待里。最新一轮在收尾前后继续留在 `VirtualizedTurnList` 的尾部常驻区，下一轮提交时才转为历史虚拟行，避免智能界面整块重挂闪回。流式源码只追加时，已开始的编译可先展示，尚未开始的中间请求合并到最新版；改写、切换、卸载和定版会使旧请求失效。

流式预览的 Stack、Grid、Row 在一次收到大量子节点时先显示 6 项，再按动画帧推进，定版直接显示全部。已挂载节点保留稳定 key，分类由用户选择。部分编译结果中的 `HtmlView` 只显示局部占位，完整程序才交给隔离 iframe。新文档加载后再淡入，周边已显示内容继续保留。

编译 Worker 仍是正常路径，首次出现 UI 块时才创建；Worker 创建失败或运行报错时，才动态加载主线程编译兜底并重试当前请求。该传输实例记住失败状态，同一会话后续块不再重复创建 Worker；只有兜底也失败时才产出 `infrastructure` 诊断并显示“界面暂时无法显示”，不会把基础设施故障伪装成语法错误送去 Autofix。主线程只负责编译，模型代码仍只在 QuickJS 沙箱执行。

运行时 Worker 与传输层统一用 `formatRuntimeError` 提取 `Error` / QuickJS 错误对象的 `name + message`，普通对象也优先取 `message` 或序列化正文；初始化或传输异常不再显示 `[object Object]`，修复模型能拿到真实错误继续定位。

## 组件注册与目录生成

- 组件用 `ui/src/lib/cuteui/registry.ts` 的 `defineComponent` 注册：名称、描述、Zod props、事件和宿主组件实现是唯一数据源。
- `componentRegistry` 当前注册 94 个正式组件；旧名只在历史解析入口映射到正式实现，不进入模型目录和提示词。普通图表统一使用 `Chart` 的行对象 `data`、`x`、`series` 与 `type`；`Sparkline` 用一维 `data` 与 `type`。雷达、热力、漏斗、日历热图和实时图保留独立组件及数据契约。`RadioGroup` 与 `CheckBoxGroup` 保持单选/多选各自固定的 `value` 和事件载荷，通过 `variant` 保留原样式。`Steps` 同时支持步骤导航和面板 children；`Button` 承接图标按钮外观。模型找图使用搜索返回的真实 URL 并写入 `SearchImage.src`，旧 `Image` 只作历史别名回放。
- JS 链路适配器不再提供 `renderNode`。`Box`、`Col`、`Svg`、`G` 直接使用 JSX children；`Flashcard` 使用明确的字符串 `front` / `back` props。依赖 `renderNode` 的旧组件必须先改成显式 children 或数据 props，适配层不再用“忽略参数、返回全部 children”兜底。
- 普通 Cute UI 图表不再通过 OpenUI `type: "element"` 适配层传递数据；`Chart` 直接接收稳定的行对象数据，历史分开的 `labels + series` 图表名只在回放时归一化到该契约。专用图表继续使用各自实现与数据结构。
- 旧官方组件读取 `--openui-*` 变量；`applyTheme` 现在同时写 `data-openui-theme`，手动切暗色时 `CardHeader`、图表坐标等旧组件不会继续使用亮色文字。
- 核心 15 个组件，加上高频嵌套使用的 `Tabs`、`Form`、`Chart`，共 18 个常驻提示词；其余组件进入索引与扩展契约，由 `get_ui_components` 按需查询。
- 改组件或提示词后运行 `pnpm cuteui:build`，会同步生成并写入：
  - `ui/src/generated/cuteui/prompt-resident.txt`
  - `ui/src/generated/cuteui/components-index.txt`
  - `ui/src/generated/cuteui/components-extended.txt`
  - `Cute-agent-domain/src/main/resources/cuteui/` 下同名文件
- `pnpm cuteui:check` 用于校验产物是否落后于注册表。
- 单项事件约定：集合型组件统一用 `onItemClick`（`Map` 保留 `onSelect`）。分类图 payload 为 `{ index, category, row }`，饼图/径向图为 `{ index, category, value }`，散点为 `{ seriesIndex, pointIndex, seriesName, x, y, z? }`，`Table` 为 `{ index, row }`。已接入 `Chart` 的普通图表和散点、独立 `RadarChart`、`Table`；`EntityList` 底层无行点击口子，暂未接。
- 结构校验：`defineComponent` 支持可选 `checkChildren`，`ViewTree` 渲染前校验 children 数量；`Tabs` / `Accordion` 要求 children 数量等于 `items.length`，不匹配时产出诊断并渲染占位节点，不再静默错位。
- SVG 图元的数值属性（`Circle.cx/cy/r`、`SvgText.size`、`Rect`/`Line`/`Ellipse` 几何参数、`Path`/`Polyline`/`Polygon` 的 `strokeWidth`/`opacity` 等）在 Zod 校验前做有限数字字符串归一化：模型写 `"50"` 会按 `50` 校验和渲染，带单位的 `"50%"` 保持原样交给严格校验拒绝。组件目录同时明确这些属性必须是数字表达式，减少模型写字符串触发修复。
- 三类高频组件参数也在校验前做安全收敛：`Badge.color` 与旧 `Tag.variant` 隐藏别名把常见颜色名（如 `orange → warning`、`blue → info`、`purple → info`）映射到允许的枚举；`EntityList` 同时出现 `size="small"` 与 `header`/`footer` 时按 `size="default"` 渲染。未知颜色、带单位数值和真正缺失的必填字段仍交给严格校验与 Autofix，避免把语义错误静默吞掉。
- 未知 props（如 `className`、`style`、拼错的可选字段）由 Zod 默认 strip 静默丢弃，不报诊断、不进 Autofix；`className` 也不再在编译期拦截。只有编译/运行时错误、未知组件、必填缺失与类型/枚举错误进入修复。
- `SearchImage` 是纯 URL 展示组件：模型先调用 `web_search(include_images: true)`，只把搜索结果里的真实 http(s) 图片直链写入 `src`；组件不请求 `/api/wiki` 或 `/api/image-search`，也不维护查询缓存。旧 Cute UI `Image` 的 `src` 映射到 `SearchImage`，旧 `SearchImage query` 仅显示占位；旧 OpenUI 位置参数由 `LegacySearchImage` 解析，两者都不触发搜索。
- `useQuery(url, options?)` 是宿主网络能力，不是普通组件：模型只声明外部公网 http(s) URL，宿主统一执行 GET、协议/内网地址/凭据校验、默认 `credentials: "omit"`、超时（默认 10 秒、最大 30 秒）、取消、最多 4 路并发与最小启动间隔、32 条内存缓存和 1MB 响应上限；结果以 `__query:` 前缀只回灌当前块，默认按 JSON/文本返回 `{ status, data/error, httpStatus }`。模型代码仍禁止 `fetch` / XHR / WebSocket；`refetch()` 只能在用户事件中触发，图片仍走 `web_search + Image`。
- `useInterval(callback, delayMs, enabled?)` 由宿主时钟调度：最小 250ms、最多同时 8 个、隐藏页暂停；tick 作为合成事件执行，只能更新本地界面状态，宿主动作桥会拒绝其 `toAssistant` / `openUrl` / `copy`。高频动画不经过该 hook，直接使用宿主 `Canvas` / `Motion`。
- 新增宿主组件按能力分组：`Canvas`、`DrawingBoard`、`Dots`、`Motion`、`PointCloud`、`Model3D`、`GraphView`；`LiveChart`、`VirtualTable`；`ColorPicker`、`DateRangePicker`、`Wizard`、`Rating`、`FileUpload`、`CodeEditor`、`RichTextEditor`、`DragSortList`、`KanbanBoard`；`AudioWaveform`、`VideoChapters`、`ImageAnnotation`、`ImageCompare`；`TreeView`、`TimelineView`、`DiffView`。`Scene` 已合并到 `Canvas`，旧名只作为隐藏别名回放。`Map` 同时支持 `heatPoints`、`routes`、`regions` 与对应点击事件。Canvas/画板/3D 使用宿主 rAF 或 Canvas，编辑器使用 CodeMirror 6 / TipTap，拖拽使用 dnd-kit，实时图表按低频节流回传，虚拟表格只渲染视口行；这些浏览器能力都不逐帧穿过 QuickJS。`HtmlView` 仍是完整 HTML 的逃生口，不做半截 HTML 流式。

## 施工期协议切换

默认配置仍是 `openui`，旧链路不删除。设置 `CUTE_UI_PROTOCOL=cuteui` 后：

1. 主 Agent 提示词改为注入 `CUTEUI_PROTOCOL_V1`，不再注入 OpenUI 协议；
   - 常驻提示词、`AGENT_CORE_RULES` 与 `cute-ui-components` 技能统一只约束一件事：不要为了验证 cute-ui 智能界面代码而运行脚本或 Python，直接输出 `cute-ui` 围栏即可；编译与诊断由宿主负责。真实数据分析、图片检索等工作不受此约束。
2. `get_ui_components` 根据会话提示词里的协议标记返回对应目录，避免旧会话串到新目录；
3. 已有会话若保存的是旧协议快照，下一次提交会按新配置重建提示词快照并更新会话绑定；
4. 新消息可走 `cute-ui` 围栏；旧消息仍由原渲染器处理。

单次会话只选择一种协议；切换不是双轨并行。

## 安全与预算

- 单块源码不设字符上限；单消息 ≤ 8 个界面块，超出部分不执行并显示可见提示。
- QuickJS 堆 ≤ 32MiB、栈 ≤ 512KiB、单次求值 ≤ 500ms；视图树节点 ≤ 2000。
- 同一页面活跃块 Worker ≤ 6，超限按最久未用淘汰并保存状态快照；快照池最多保留 32 条。块或消息卸载时 `MessageRuntime` 会释放对应 Worker 与快照，同一块的加载/事件/释放操作串行执行，避免并发重复创建 Worker。
- 宿主事件区分用户手势与组件合成事件：DOM 点击、输入等事件可触发 `toAssistant` / `openUrl` / `copy`，`Timer` 与 `useInterval` 自动 tick 标记为合成事件，只更新本地状态，不授予手势，也不会发送消息或打开 URL。payload ≤ 8KB，URL 仅允许 http/https。
- 模型子组件的 hooks 身份优先使用最近祖先的 JSX `key`，无 `key` 才退回顺序索引；列表重排时输入等本地状态跟随 `key`，不会串到另一行。
- 模型代码不能调用 `useEffect`、网络、定时器、DOM、`import`、`eval` 等能力，命中时生成结构化诊断。
- 组件标签在进入沙箱前被改写成字符串标签，避免 `Math`、`Map` 这类同名组件覆盖 JS 内置对象。

## JS Autofix

- 入口：`POST /api/agent/cuteui/repair`，与旧 OpenUI 修复接口隔离。
- 开关：`CUTE_UI_REPAIR_ENABLED`（默认开启，cute-ui 是默认主链路；关闭设 `false`，关闭时前端显式呈现「自动修复未启用」而不是静默吞掉失败）。
- 前端只对可修复的编译/校验/运行时诊断发请求；单次修复请求等待 70 秒，前端修复总预算 135 秒，最多 2 轮。单次请求超时高于后端 60 秒硬超时，确保前端能收到后端的明确错误而不是提前取消在途修复。
- `infrastructure`（编译服务不可用）不进入 Autofix，只提示界面暂时无法显示。
- 后端对相同源码、诊断和反馈的内容做最多 128 条的 LRU 缓存，只缓存成功的修复结果；同一修复 key 的并发请求共享一个 in-flight 结果，模型调用最多同时 4 路，超出直接返回“修复服务繁忙”而不是继续堆积请求。修复模型调用必须走流式 `LlmCompletionPort.stream`：服务端订阅增量事件、累积正文后解析 SEARCH/REPLACE，不向浏览器转发增量，也不允许回退到非流式 `complete`；60 秒服务端硬超时会取消底层流并返回 `status=error`。模型输出和解析不再限制补丁块数，提示词按修复需要生成全部 SEARCH/REPLACE 块；`/repair` 不限制源码和补丁文本字符数，只限制诊断 32 条、反馈 1000 字符；意图落库与查询重放统一保留最多 64 块，覆盖最多两轮修复的合并补丁链。
- 前端修复请求按“源码哈希 + 诊断 + 反馈”做全局 single-flight，相同请求共享一个网络调用；发送前按 `phase + errorType + message` 合并重复诊断并限制为 32 条，避免重复项挤占后端修复上下文或触发 400；不同修复最多同时 2 路，其余排队。Worker 每次 `load` 都把最新 `CUTE_UI_TAGS` 重新声明进沙箱，避免页面热更新后旧 Worker 缺少新组件标签；流式围栏未闭合时可发布已完整子树，但不展示诊断也不修复，等代码定版后再展示运行时错误并按需触发 Autofix。
- 以最终源码哈希关联编译、沙箱执行和宿主校验。校验期间及失败时保留上一版，未通过的候选禁止操作。只有当前定版三项通过后，按顺序把两轮内成功应用的 SEARCH/REPLACE 意图写入 `ai_agent_cuteui_repair_intent`；修复意图身份由 `sessionId + runId(requestId) + 原始 JS 的 SHA-256` 组成，不再依赖会随流式行/合成终答变化的 `assistantResponseId`。Execution Ledger 中的最终回复始终保持原始执行文本，修复结果只作为独立意图在展示层重放：
  - `POST /api/agent/cuteui/repair/intents`
  - `GET /api/agent/cuteui/repair/intents?sessionId=&messageId=&programHash=`
  - 接口字段沿用 `messageId` 名称承载稳定的 `runId/requestId`；key 语义为 `sessionId + runId + 原始 JS 的 SHA-256`。意图查询单次超时 5 秒，只在原回复确有可修复诊断时发起；查到补丁按顺序重放并通过校验后跳过模型修复，未查到或重放失败再按本次诊断进入 Autofix。
- 建表脚本为 `db/migrations/20261224_cuteui_repair_intent.sql`；本地 MySQL 已验证幂等建表、写入、按 key 查询与测试数据清理。
- 修不好保留最后有效视图；没有有效视图时显示诊断与原始源码，不白屏。

## 验收工具

- 44 题题目集：`evals/cuteui/cases.json`，覆盖表单回灌、看板、滑杆模拟、计算器、卡片、图表、地图/找图、SearchImage URL/旧 query 占位、跨块 `useValue`、表格、小游戏、宿主组件，以及 Canvas、DrawingBoard、LiveChart、VirtualTable、DragSortList、useQuery 与组件收敛代表题。
- 固定夹具验收：`pnpm cuteui:eval`。2026-12-27 本轮结果：编译 44/44、渲染 44/44、验收 44/44。
- 验收断言只写题面要求：支持 `tagsAny`、`propsAny`、`propValues`、`minCounts`、`textPatterns`，以及可按组件标签定位的多步交互 `steps`；避免把夹具的默认值、数字格式或等价组件写成唯一答案。
- 评测器同时用 `collectViewDiagnostics` 跑真实组件注册表 Zod 校验：未知组件、props 类型/枚举/嵌套形状不合法都记失败，不再让“沙箱视图树能出、宿主组件被静默丢弃”的样本假通过。
- 真实模型输出验收：把模型输出保存为 `id -> code` 或 `id -> { blocks: [...] }` 的 JSON，再运行 `pnpm cuteui:eval --outputs <path>`。多界面题必须用 `blocks` 返回全部块。
- 传 `--outputs` 后缺题会直接失败，不回退固定夹具，防止把夹具成绩误报成真实模型成绩。
- 真实模型记录（2026-12-24，单轮，magpie `group/hy`）：旧严格夹具口径 14/30（16 个失败里 14 个是验收器写死夹具表述、2 个是评测输出 Schema 只允许单块）；修正验收口径并开放多块输出后 30/30。随后接入真实组件校验，同一批输出暴露 3 个真问题（`chart-scatter` 的 `ScatterChart` 数据形状不对且校验诊断被吞掉，`game-guess`/`timer-host` 的 `Text size='small'` 不在 JS 枚举里）→ 27/30。根因修复：目录生成器输出 Zod 枚举与嵌套对象形状、`ViewTree` 校验诊断经 `CuteUiBlock` 上报并展示、评测器接入真实组件校验；用新目录重生成受影响的 6 题后，评测 30/30、无头 Chrome 真实渲染 30/30。该结果是单轮确定性断言 + 浏览器冒烟，不是人工逐题体验，也不是 3 轮统计。
- 真实浏览器人工验收页：`pnpm cuteui:gallery` 启动本地页面并打开 Chrome，展示本次模型输出里实际有代码的题目、验收点与界面，走生产同款 `CuteUiMarkdown` 链路（编译 Worker → QuickJS 沙箱 → 宿主组件），可亮/暗切换、分类筛选、查看模型源码；`pnpm cuteui:gallery --auto` 无头冒烟输出 `model-gallery-report.json` 与 `model-screens/*.png`。
- 真实模型 10 类代表界面（2026-12-25，magpie `group/hy`，带 `get_ui_components` 工具调用）：编译 10/10、渲染 10/10、无头 Chrome 10/10、无诊断与横向溢出；截图逐张检查，表单、嵌套看板、滑杆计算、计算器、折叠卡片、图表、地图、跨块联动、表格和小游戏均正常显示。`table-editable` 模型选择了 `Grid + Input` 自建表格而非 `EditableTable`，`slider-loan` 的固定交互断言因文案/默认值口径未命中；二者都是模型选型或验收口径差异，不是渲染故障。
- 宿主侧校验诊断：`ViewTree` 的 `checkViewNode` / `collectViewDiagnostics` 统一产出 `props` / `unknown-component` 诊断；`CuteUiBlock` 收集后显示在“界面诊断”并上报 `phase: 'validate'`，可进入既有 Autofix 回路。
- 目录契约生成：`formatComponentSignature` 递归输出 Zod `enum` 字面量、嵌套对象与 `array<T>` 形状（深度受限），模型不再需要猜 `Text.size` 或 `ScatterChart.datasets` 字段；目录产物已通过 `pnpm cuteui:build` 同步到后端资源。
- 真实浏览器基准：`pnpm cuteui:bench`。本机 Chrome 无头实测（2026-12-24 复测）：编译 Worker 冷启动约 121ms，运行 Worker 冷启动约 155ms，交互中位 0.5ms、P95 1.2ms。
- 浏览器组件与输入法验收：`pnpm cuteui:accept`。2026-12-27 本轮复跑通过：CDP 中文组字通过；核心控件交互通过；34 个扩展交互矩阵通过；104 个正式组件在亮色/暗色下均渲染成功。报告写入 `.eval-runs/cuteui/browser-acceptance.json`，组件截图写入 `.eval-runs/cuteui/component-screens/`。

## 诊断与排查

| errorType | 含义 | 处理 |
|---|---|---|
| `incomplete` | 最终代码仍未写完 | 提示模型补全或由 Autofix 修复 |
| `syntax` | JS/JSX 语法错误 | 看行列与 snippet，修语法或补闭合 |
| `banned-api` | 使用了禁用 API | 改为同步本地逻辑或组件事件 |
| `unknown-component` | 标签未注册 | 查 `get_ui_components` 后用已注册组件 |
| `infrastructure` | 编译 Worker 与主线程兜底都不可用 | 刷新页面或检查前端编译资源；不进入 Autofix |
| `budget` | 沙箱超时/内存超限 | 减少循环、递归、数据量 |
| `collision` | `useValue` key 冲突 | 改名，避免初始值不一致 |
| `tree-limit` | 视图树节点超限 | 减少列表项或拆成多块 |

## 证据基线

- 代码基线：`working-tree`（基于本地 `master` `00e58a0df`）
- 核对日期：2026-12-26
- 主要代码入口：
  - `ui/src/components/cuteui/CuteUiMarkdown.tsx`
  - `ui/src/lib/cuteui/compile-client.ts`
  - `ui/src/lib/cuteui/components/host.tsx`
  - `ui/src/lib/cuteui/compile.ts`
- `ui/src/lib/cuteui/runtime/prelude.ts`
  - `ui/src/lib/cuteui/runtime/sandbox.ts`
  - `ui/src/lib/cuteui/runtime/host-query.ts`
  - `ui/src/lib/cuteui/component-registry.ts`
  - `ui/src/lib/cuteui/catalog.ts`
  - `ui/scripts/cuteui-generate.mjs`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cuteui/CuteUiAutofixService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/UiProtocolMode.java`
- 保护测试：
  - `ui/src/lib/cuteui/component-port.test.ts`
  - `ui/src/lib/cuteui/component-smoke.test.tsx`
  - `ui/src/lib/cuteui/components/chart-events.test.tsx`
  - `ui/src/lib/cuteui/components/children-components.test.tsx`
  - `ui/src/lib/cuteui/components/media.test.tsx`
  - `ui/src/lib/cuteui/components/advanced.test.tsx`
  - `ui/src/lib/cuteui/compile-client.test.ts`
  - `ui/src/lib/cuteui/components/interactive.test.tsx`
  - `ui/src/lib/cuteui/catalog.test.ts`
  - `ui/src/components/cuteui/CuteUiMarkdown.test.tsx`
  - `ui/src/lib/cuteui/runtime/sandbox.test.ts`
  - `ui/src/lib/cuteui/runtime/host-query.test.ts`
  - `ui/src/lib/cuteui/runtime/stream-replay.test.ts`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cuteui/CuteUiProtocolPromptTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cuteui/CuteUiComponentToolTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/CuteUiRepairControllerTest.java`
  - `ui/src/services/cuteUiRepair.test.ts`
  - `ui/scripts/cuteui-browser-acceptance.mjs`
- 已知漂移：2026-12-27 固定夹具 44/44、Chrome 亮暗主题 104/104、扩展交互 34/34；这些结果不代表 EgoLite 聊天链路或真实模型对照已完成。ORCA 一键启动已通过：worktree 缺少被忽略的 `ui/.env` 与 `application-dev.yml`，启动时加载主工作区配置目录后 Java :8100 健康，补齐 `ui/vite.config.ts` 的 `/api` 代理后 EgoLite 登录请求可到达后端并返回 `Invalid credentials`；18 题真实生成 A/B 对照与 3 轮统计仍待登录凭据后运行。真实模型 `group/hy` 的 30 题单轮评测和 2026-12-25 十类代表界面记录是历史结果，不能当作本轮目录变更的对照证据。Windows 微软拼音实机确认与地图底图交互验收也仍待补做。
