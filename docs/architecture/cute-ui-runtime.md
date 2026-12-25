---
title: Cute UI JS 运行时契约
type: explanation
status: active
owner: wwz
created: 2026-12-24
last_reviewed: 2026-12-25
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

同一消息的多个块由 `MessageRuntime` 协调 `useValue` 状态；块身份由“消息作用域 + 块顺序号”组成，流式增长期间保持不变。交互事件进入对应块的 Worker，新版本先试跑，成功后才替换最后有效视图。

编译 Worker 仍是正常路径，首次出现 UI 块时才创建；Worker 创建失败或运行报错时，才动态加载主线程编译兜底并重试当前请求。该传输实例记住失败状态，同一会话后续块不再重复创建 Worker；只有兜底也失败时才产出 `infrastructure` 诊断并显示“界面暂时无法显示”，不会把基础设施故障伪装成语法错误送去 Autofix。主线程只负责编译，模型代码仍只在 QuickJS 沙箱执行。

## 组件注册与目录生成

- 组件用 `ui/src/lib/cuteui/registry.ts` 的 `defineComponent` 注册：名称、描述、Zod props、事件和宿主组件实现是唯一数据源。
- `componentRegistry` 当前注册 110 个组件；旧 OpenUI 生成物里的 111 个顶层名称由注册组件、`TextArea → Textarea` 改名和 `port-manifest.ts` 的子组件形状清单共同覆盖。
- JS 链路适配器不再提供 `renderNode`。`Box`、`Col`、`Svg`、`G` 直接使用 JSX children；`Flashcard` 使用明确的字符串 `front` / `back` props。依赖 `renderNode` 的旧组件必须先改成显式 children 或数据 props，适配层不再用“忽略参数、返回全部 children”兜底。
- `BarChart` / `LineChart` / `AreaChart` / `RadarChart` / `HorizontalBarChart` 的旧实现仍读取 OpenUI DSL 的 `type: "element"` 节点；适配层会把 JS 链路传入的普通 `series` JSON 对象包装成该形状，避免图表只剩坐标轴。
- 旧官方组件读取 `--openui-*` 变量；`applyTheme` 现在同时写 `data-openui-theme`，手动切暗色时 `CardHeader`、`TextCallout`、图表坐标等旧组件不会继续使用亮色文字。
- 核心 15 个组件，加上高频嵌套使用的 `Tabs`、`Form`、`Chart`，共 18 个常驻提示词；其余组件进入索引与扩展契约，由 `get_ui_components` 按需查询。
- 改组件或提示词后运行 `pnpm cuteui:build`，会同步生成并写入：
  - `ui/src/generated/cuteui/prompt-resident.txt`
  - `ui/src/generated/cuteui/components-index.txt`
  - `ui/src/generated/cuteui/components-extended.txt`
  - `Cute-agent-domain/src/main/resources/cuteui/` 下同名文件
- `pnpm cuteui:check` 用于校验产物是否落后于注册表。
- 单项事件约定：集合型组件统一用 `onItemClick`（`Map` 保留 `onSelect`）。分类图 payload 为 `{ index, category, row }`，饼图/径向图为 `{ index, category, value }`，散点为 `{ seriesIndex, pointIndex, seriesName, x, y, z? }`，`Table` 为 `{ index, row }`。已接入 `Chart`、`PieChart`、`BarChart`、`LineChart`、`AreaChart`、`HorizontalBarChart`、`RadarChart`、`RadialChart`、`ScatterChart`、`Table`；`EntityList` 底层无行点击口子，暂未接。
- 结构校验：`defineComponent` 支持可选 `checkChildren`，`ViewTree` 渲染前校验 children 数量；`Tabs` / `Accordion` 要求 children 数量等于 `items.length`，不匹配时产出诊断并渲染占位节点，不再静默错位。
- 未知 props（如 `className`、`style`、拼错的可选字段）由 Zod 默认 strip 静默丢弃，不报诊断、不进 Autofix；`className` 也不再在编译期拦截。只有编译/运行时错误、未知组件、必填缺失与类型/枚举错误进入修复。

## 施工期协议切换

默认配置仍是 `openui`，旧链路不删除。设置 `CUTE_UI_PROTOCOL=cuteui` 后：

1. 主 Agent 提示词改为注入 `CUTEUI_PROTOCOL_V1`，不再注入 OpenUI 协议；
2. `get_ui_components` 根据会话提示词里的协议标记返回对应目录，避免旧会话串到新目录；
3. 已有会话若保存的是旧协议快照，下一次提交会按新配置重建提示词快照并更新会话绑定；
4. 新消息可走 `cute-ui` 围栏；旧消息仍由原渲染器处理。

单次会话只选择一种协议；切换不是双轨并行。

## 安全与预算

- 单块源码 ≤ 32768 字符；单消息 ≤ 8 个界面块，超出部分不执行并显示可见提示。
- QuickJS 堆 ≤ 32MiB、栈 ≤ 512KiB、单次求值 ≤ 500ms；视图树节点 ≤ 2000。
- 同一页面活跃块 Worker ≤ 6，超限按最久未用淘汰并保存状态快照；快照池最多保留 32 条。块或消息卸载时 `MessageRuntime` 会释放对应 Worker 与快照，同一块的加载/事件/释放操作串行执行，避免并发重复创建 Worker。
- 宿主事件区分用户手势与组件合成事件：DOM 点击、输入等事件可触发 `toAssistant` / `openUrl` / `copy`，`Timer` 自动 tick 标记为合成事件，只更新倒计时，不授予手势，也不会发送消息或打开 URL。payload ≤ 8KB，URL 仅允许 http/https。
- 模型子组件的 hooks 身份优先使用最近祖先的 JSX `key`，无 `key` 才退回顺序索引；列表重排时输入等本地状态跟随 `key`，不会串到另一行。
- 模型代码不能调用 `useEffect`、网络、定时器、DOM、`import`、`eval` 等能力，命中时生成结构化诊断。
- 组件标签在进入沙箱前被改写成字符串标签，避免 `Math`、`Map` 这类同名组件覆盖 JS 内置对象。

## JS Autofix

- 入口：`POST /api/agent/cuteui/repair`，与旧 OpenUI 修复接口隔离。
- 开关：`CUTE_UI_REPAIR_ENABLED`（默认开启，cute-ui 是默认主链路；关闭设 `false`，关闭时前端显式呈现「自动修复未启用」而不是静默吞掉失败）。
- 前端只对可修复的编译/校验/运行时诊断发请求；单轮请求有超时，前端修复总预算 45 秒，最多 2 轮。
- `infrastructure`（编译服务不可用）与 `limit`（源码超限）不进入 Autofix；前者只提示界面暂时无法显示，后者要求拆分界面或缩短数据。
- 后端对相同源码、诊断和反馈的内容做最多 128 条的 LRU 缓存，只缓存成功的修复结果；同一修复 key 的并发请求共享一个 in-flight 结果，模型调用最多同时 4 路，超出直接返回“修复服务繁忙”而不是继续堆积 35 秒请求。修复模型调用必须走流式 `LlmCompletionPort.stream`：服务端订阅增量事件、累积正文后解析 SEARCH/REPLACE，不向浏览器转发增量，也不允许回退到非流式 `complete`；35 秒服务端硬超时会取消底层流并返回 `status=error`。模型输出和解析不再限制补丁块数，提示词按修复需要生成全部 SEARCH/REPLACE 块；`/repair` 限制源码 32768 字符、诊断 32 条、反馈 1000 字符，意图落库仍保留 16 块安全上限且每块不超过 32768 字符，查询重放最多返回 32 块，超限直接返回 400。
- 前端修复请求按“源码哈希 + 诊断 + 反馈”做全局 single-flight，相同请求共享一个网络调用；不同修复最多同时 2 路，其余排队。Worker 每次 `load` 都把最新 `CUTE_UI_TAGS` 重新声明进沙箱，避免页面热更新后旧 Worker 缺少新组件标签；流式围栏未闭合时只显示“正在准备界面”，等代码定版后再展示运行时黄色错误。
- 前端验收通过后把 SEARCH/REPLACE 意图写入 `ai_agent_cuteui_repair_intent`：
  - `POST /api/agent/cuteui/repair/intents`
  - `GET /api/agent/cuteui/repair/intents?sessionId=&messageId=&programHash=`
  - key 为 `sessionId + messageId + 原始 JS 的 SHA-256`；重新打开同一消息时先重放，不再调用模型。
- 建表脚本为 `db/migrations/20261224_cuteui_repair_intent.sql`；本地 MySQL 已验证幂等建表、写入、按 key 查询与测试数据清理。
- 修不好保留最后有效视图；没有有效视图时显示诊断与原始源码，不白屏。

## 验收工具

- 30 题题目集：`evals/cuteui/cases.json`，覆盖表单回灌、看板、滑杆模拟、计算器、卡片、图表、地图/找图、跨块 `useValue`、表格、小游戏和宿主组件。
- 固定夹具验收：`pnpm cuteui:eval`。当前结果：编译 30/30、渲染 30/30、交互验收 30/30。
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
- 浏览器组件与输入法验收：`pnpm cuteui:accept`。当前本机 Chrome 结果：CDP 中文组字通过；7 个核心控件真实浏览器交互通过；20 个扩展交互组件矩阵通过；110 个组件在亮色/暗色下均渲染成功。报告写入 `.eval-runs/cuteui/browser-acceptance.json`，组件截图写入 `.eval-runs/cuteui/component-screens/`。

## 诊断与排查

| errorType | 含义 | 处理 |
|---|---|---|
| `incomplete` | 最终代码仍未写完 | 提示模型补全或由 Autofix 修复 |
| `syntax` | JS/JSX 语法错误 | 看行列与 snippet，修语法或补闭合 |
| `banned-api` | 使用了禁用 API | 改为同步本地逻辑或组件事件 |
| `unknown-component` | 标签未注册 | 查 `get_ui_components` 后用已注册组件 |
| `limit` | 单块源码超限 | 拆分界面或缩短数据 |
| `infrastructure` | 编译 Worker 与主线程兜底都不可用 | 刷新页面或检查前端编译资源；不进入 Autofix |
| `budget` | 沙箱超时/内存超限 | 减少循环、递归、数据量 |
| `collision` | `useValue` key 冲突 | 改名，避免初始值不一致 |
| `tree-limit` | 视图树节点超限 | 减少列表项或拆成多块 |

## 证据基线

- 代码基线：`working-tree`（基于本地 `master` `00e58a0df`）
- 核对日期：2026-12-25
- 主要代码入口：
  - `ui/src/components/cuteui/CuteUiMarkdown.tsx`
  - `ui/src/lib/cuteui/compile.ts`
  - `ui/src/lib/cuteui/runtime/sandbox.ts`
  - `ui/src/lib/cuteui/component-registry.ts`
  - `ui/src/lib/cuteui/catalog.ts`
  - `ui/scripts/cuteui-generate.mjs`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cuteui/CuteUiAutofixService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/UiProtocolMode.java`
- 保护测试：
  - `ui/src/lib/cuteui/component-port.test.ts`
  - `ui/src/lib/cuteui/component-smoke.test.tsx`
  - `ui/src/lib/cuteui/components/legacy-chart.test.ts`
  - `ui/src/lib/cuteui/components/children-components.test.tsx`
  - `ui/src/lib/cuteui/compile-client.test.ts`
  - `ui/src/lib/cuteui/catalog.test.ts`
  - `ui/src/components/cuteui/CuteUiMarkdown.test.tsx`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cuteui/CuteUiProtocolPromptTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/cuteui/CuteUiComponentToolTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/CuteUiRepairControllerTest.java`
  - `ui/src/services/cuteUiRepair.test.ts`
  - `ui/scripts/cuteui-browser-acceptance.mjs`
- 已知漂移：110 个组件的亮色/暗色视觉渲染和 27/28 个事件组件的浏览器交互已覆盖，`Map` 标记点击仍依赖底图加载留人工宿主验收；CDP 中文组字通过不等于 Windows 实际输入法人工确认；真实模型 `group/hy` 30 题单轮评测与无头浏览器冒烟已通过，2026-12-25 另完成 10 类代表界面的真实浏览器验收，但 3 轮重复评测、Windows 微软拼音真实人工确认仍待补做（`SearchImage` 依赖后端图片搜索接口，本地验收页无后端时显示占位）。旧 OpenUI 链路按约定暂不删除。
