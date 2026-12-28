---
title: OpenUI 与 GenUI 协议
type: explanation
status: superseded
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-26
verified_commit: working-tree
scope: openui + genui + autofix + repair api
source_zread:
supersedes:
superseded_by:
---

# OpenUI 与 GenUI 协议

> **历史文档（2026-12-28 标注）**：OpenUI DSL 链路已退役，智能界面现行链路为 cuteui
> （前端 Worker 编译 + QuickJS 沙箱 + 宿主组件渲染，入口 `ui/src/lib/cuteui/` 与
> `ui/src/components/cuteui/CuteUiMarkdown.tsx`，后端 `runtime/cuteui/`）。
> 下文保留为历史协议记录，证据基线锚点已指向现行等价文件；正文中的旧路径为当时口径。


## 它解决什么问题

本文说明 OpenUI/GenUI 不是普通前端组件，而是一套“模型生成 UI 程序 → 前端解析渲染 → 失败诊断 → 后端修复”的协议。

## 当前系统怎么做

前端在 `ui/src/lib/openui/` 解析 segments、组件、functions 和资源；`ui/src/components/openui/OpenUiMarkdown.tsx` 负责把 OpenUI 混排到 Markdown 渲染中；`genUiActionBus.ts` 负责 GenUI 动作事件总线。

后端通过 `get_ui_components` 工具提供组件目录，通过 `OpenUiAutofixService` 做修复。Autofix 有两条链路：整段修复（Thesys，默认作为回退）和意图修复（SEARCH/REPLACE 块，灰度开关，前端执行与验收）。校验在前端，因为只有浏览器端有真实 parser；密钥和修复模型调用在服务端。

## 模块边界

- `ui/src/lib/openui/`：协议解析、组件、函数、map、资源。
- `ui/src/lib/openui/library.ts`：智能界面默认库，转发 `library-official.ts`。
- `ui/src/lib/openui/library-official.ts`：官方 GenUI 组件 + 官方没有的扩展组件。
- `ui/src/lib/openui/library-legacy.ts`：2026-10 版自研库，只给历史消息兜底。
- `ui/src/components/openui/`：OpenUI 渲染。
- `ui/src/components/genui/`：GenUI 组件与动作总线。
- `domain/.../runtime/openui/OpenUiAutofixService.java`：后端修复。
- `runtime/tool/common/openui/GetUiComponentsTool.java`：组件目录工具。
- `OpenUiRepairController.java`：修复接口。

## 主调用链

1. 模型输出包含 OpenUI 程序的内容。
2. 前端解析 segments 并决定混排渲染；`resolveOpenUiLibrary` 决定这段程序用官方库还是历史库。
3. 如果 parser 判定不可渲染，前端收集诊断。
4. 如果 intent fix 开启，走意图修复；否则可回退整段 Thesys 修复。
5. 后端 `OpenUiAutofixService` 检查程序长度、上下文轮数和字符数上限。
6. 后端返回修复结果或 SEARCH/REPLACE 块，前端执行并再次验收。

## 组件库组成（2026-12-10 起）

智能界面只有一套面向模型的组件契约，官方优先：

| 来源 | 内容 | 说明 |
| --- | --- | --- |
| 官方 `@openuidev/react-ui/genui-lib` | 81 个组件（`Stack`、`Card`、`CardHeader`、`TextContent`、`Table`、`Form`、`Tag`、`BarChart` … `Modal`） | `library-official.ts` 直接导入，不 fork |
| 官方库摘除 | `Slice` | 旧版饼图占位组件（`component: () => null`），与管道 `@Slice` 函数重名，且新 `PieChart` 已改为 `labels[] + values[]` |
| 扩展组件 | `Chart`、`HeatmapChart`、`FunnelChart`、`CalendarHeatmap`、`MiniBarChart`、`MiniLineChart`、`MiniAreaChart`、`MapView`/`MapMarker`、Svg 10 个、`HtmlView`、`YouTube`、`Flashcard`、`Celebration`、`SearchImage`、`Math`、`Popover`、`Timer`、`Pressable`、`SegmentedControl`、`Grid` | 官方没有等价能力，或官方只有 React 组件、没有注册进 GenUI |

说明：

- 官方 `genui-lib` 只注册 9 个图表（`BarChart`/`LineChart`/`AreaChart`/`RadarChart`/`HorizontalBarChart`/`PieChart`/`RadialChart`/`SingleStackedBarChart`/`ScatterChart`）。热力图、漏斗、日历热力图和三种迷你图只有 React 组件，扩展组按官方 props 写了薄包装；`SegmentedBar` 与官方 `SingleStackedBarChart` 是同一个组件，不重复注册。
- `Chart(type, data, x?, series?)` 保留数值容错（`"1,234"`、`"45%"`、`"12.4万"`、全角数字）、series 纠偏和中文键兜底，内部渲染交给官方图表组件。
- `SearchImage` 只展示已有 http(s) 图片 URL，不自动搜图；旧历史程序继续由 `spec-legacy.json` 的 query 签名解析，但只渲染占位。
- 逐组件签名与说明见 `docs/reference/openui-component-catalog.md`，由 `spec.json` 生成。

### 历史消息兜底

历史回答里存的是旧 DSL（`Card(variant, gap)`、`Chart("bar", ...)`），与官方同名组件入参不兼容。渲染时：

1. 先用官方 `spec.json` 判定；能渲染就用官方库。
2. 官方判定失败、旧 `spec-legacy.json` 能渲染时，用 `library-legacy.ts` 渲染。
3. 两套都不行时，按官方诊断进入原有修复链路。

`diagnoseProgram` 默认按“实际会用的那套库”给诊断，所以报错里的组件名与渲染一致，意图修复不会照另一套库去改。`isRenderableProgram` 两套任一可渲染即为真，避免历史程序被当成错误送去付费修复。

### 样式层顺序（升级 0.20.3 时踩过的坑）

官方组件样式全部在 `@layer openui` 里，而 CSS 层顺序由「首次声明」决定：

1. `@openuidev/react-ui/layered/styles/index.css` 必须在 `global.css`（Tailwind）**之后**导入。
   排到前面时 `openui` 层会先声明，Preflight 的 `button { padding: 0; background: transparent }`
   会盖掉所有官方组件样式 —— 表现为卡片没有底色、按钮退化成纯文字。当前在 `ui/src/main.tsx`
   里排在 `global.css` 与各组件皮肤 CSS 之后导入。
2. 自研组件（`.iui-*`）的 CSS 不分层，天然优先于任何 `@layer`，不受这条影响。
3. Preflight 会清空 `ol/ul` 的 marker，OpenUI 正文里的 `"1. xxx"` 会只剩文字；
   `.openui-markdown-renderer` 内的 `decimal/disc` 由 `components.css` 恢复。
4. 官方 `Card` 默认 variant 是**无底色、无内边距**的布局容器；需要可见卡片时用 `variant="sunk"`。
   常驻提示词已要求模型「要卡片观感就写 `Card(..., "sunk")`」，并禁止在 `InlineHeader` /
   `CardHeader` 标题里写 `"1. "`（行内 markdown 会把序号吃掉，编号改用 `TextContent` 或 `Steps`）。

### 单一正文入口

`assistantText` 行只有一个渲染入口：`OpenUiMarkdown`。`phase` 只决定它落在过程区还是结论区、
是否带结论卡外框，不能决定用不用 OpenUI 渲染器。否则带工具调用的轮次
（`moreRounds=true` → `INTERMEDIATE`）在流式期间会退回普通 Markdown，
OpenUI 永远等不到挂载时机，表现为“以前能流式、现在不流式”。

### 安全帧与失败显示

`OpenUiMarkdown` 将安全帧按 `sessionId + messageId` 隔离，并在 Renderer 的成功解析回调中记录最近一次可用程序：

1. 流式阶段继续把当前程序交给 Renderer 渐进解析；前向引用和未闭合语句是正常状态，不能因此拦截首屏。
2. 只要 parser 产出 root 就记录为安全帧，不论当前帧是否还带 `incomplete` 或个别参数错误：
   root 存在说明 Renderer 已经画出了这棵树；`orphaned`（游离语句）和未解析引用
   不影响已经画出的部分。要求 `errors.length === 0` 会错过流式中几乎所有帧。
3. 最终帧校验失败时，有安全帧就冻结最近一次安全帧并在后台执行修复；没有安全帧但终态
   仍产出 root，就继续以流式模式渲染当前程序（冻结，不展示错误 DSL）；只有连 root
   都没有时才显示「正在准备界面…」。
4. 修复后的程序必须再次通过完整 parser 校验，验收成功后才切换到修复版界面。
5. 校验分两级：`error` 才阻止渲染（截断、无 root、悬空引用、组件参数错误、字面量系列无法成图）；
   `warning` 只记录（稀疏系列、运行时才求值的系列、游离语句）。
6. 修复链有界：单次请求 30s，整条链路 45s；超时/失败后保留安全帧并给出「查看原始内容」，
   不能永久停在等待态。
7. 程序“还在路上”时既不修复也不退化：`parser` 判 `incomplete`，或这一帧文本刚变长，
   都按流式处理继续渐进渲染；只有文本已经稳定、结构确实损坏时才退回源码并进入修复。
   否则上游 `streaming` 标记一旦没跟上，用户会先看到一整屏源码，还会对半截程序反复发起付费修复。
8. 服务端收尾会用终答行替换流式行（`removeDuplicatedFinalAnswer`），行 id 变化会让
   `OpenUiMarkdown` 整体重挂载。安全帧因此按 `sessionId + 段落序号 + 程序前 512 字符`
   另存一份；恢复时只接受「缓存程序是当前程序前缀」的候选，避免误用别的轮次。

## 关键不变量

- 程序长度上限 100000 字符。
- 上下文最多 20 轮、8000 字符。
- 只接受 user/assistant/system/developer 角色上下文。
- 工具轮和非文本 part 文档明确丢弃。
- 前端负责可渲染性判断，后端负责修复模型调用。
- intent fix 默认关闭，不能假设所有部署都启用。
- 流式阶段按 Renderer 渐进解析；错误或未验收的最终 OpenUI 程序不能覆盖安全帧；
  没有安全帧但仍有 root 时继续渐进渲染，不能整块退回占位。
- 正文渲染器不按 `phase` 分叉；`warning` 级诊断不阻止渲染。
- `@openuidev/react-ui` 的 CSS 必须晚于 `global.css` 导入，保证 `openui` 层排在 Tailwind 之后。

## 已知偏差

- `docs/zcode-tool-ui/`、`docs/plans/` 中有大量历史设计，当前行为以代码和测试为准。
- `OpenUiDemo` 路由只在开发环境注册，不应出现在生产路由假设中。

## 相关决策

- 校验放前端，修复放后端。
- 整段修复作为回退，意图修复是灰度方向。
- 复用主 Agent 模型目录进行意图修复，减少额外模型配置。

## 证据基线

- 代码基线：`6368f7ef`
- 核对日期：2026-12-10
- 主要代码入口：
  - `ui/src/lib/cuteui/fence.ts`
  - `ui/src/lib/cuteui/component-registry.ts`
  - `ui/src/lib/cuteui/registry.ts`
  - `ui/src/lib/cuteui/legacy/charts-extra.tsx`
  - `ui/src/components/cuteui/CuteUiMarkdown.tsx`
  - `ui/src/lib/cuteui/validate-cache.test.ts`
  - `ui/src/components/cuteui/CuteUiBlock.tsx`
  - `ui/src/components/genui/genUiActionBus.ts`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cuteui/CuteUiAutofixService.java`
- 保护测试：
  - `ui/src/lib/cuteui/catalog.test.ts`（示例必须能被官方 spec 解析）
  - `ui/src/lib/cuteui/component-registry.test.tsx`（双库判定 + 诊断一致）
  - `ui/src/lib/cuteui/repair.test.ts`
  - `ui/src/components/genui/genUiActionBus.test.ts`
  - `ui/src/lib/markdownBlocks.test.ts`
  - `ui/src/components/cuteui/CuteUiMarkdown.test.tsx`
- 修改检查清单：
  - 是否改变 segments 解析或混排边界？
  - 是否改变 autofix 长度/上下文上限？
  - 是否影响 intent fix 灰度开关？
  - 是否保持前端验收、后端修复的职责边界？
