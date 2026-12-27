---
title: Cute UI 重复组件按外观选择收敛计划
type: plan
status: active
owner: wwz
created: 2026-12-27
last_reviewed: 2026-12-27
scope: Cute UI 组件注册表、展示外观、模型目录、目录生成物、回放别名与验收
---

# Cute UI 重复组件按外观选择收敛计划

本计划落实用户在 `docs/reports/cuteui-component-style-choice.html` 中的 8 组外观选择和两项推荐解释，目标是把「多来源叠出来的重复名字」从模型目录里清掉，外观按用户选择统一，旧名字只保留为历史回放别名。

## 1. 基线与根因

当前前端运行时的真实注册表是 **104 个正式组件 + 17 个历史别名**（`ui/src/lib/cuteui/component-registry.ts`、`component-aliases.ts`），但仓库中的目录生成物 `ui/src/generated/cuteui/`、`Cute-agent-domain/src/main/resources/cuteui/` 仍是 121 个正式名字的旧版本（`cuteui@d127d122d5ed`）。`pnpm cuteui:check` 已验证当前注册表哈希是 `@631bd247c08a`，产物已过期。

这就是 2026-12-27 18:34–18:38 最新会话出现 17 条 Autofix 补丁的直接原因：模型按旧提示词写 `Buttons`、`IconButton`、`Wizard`、`Col`、`SearchImage`、`BarChart` 等名字，而当前运行时没有把这些名字注册进正式目录或完整别名表，宿主判为 `unknown-component`，触发修复。

121 → 104 的账目：提前下架 18 个名字（`Buttons`、`IconButton`、`Chips`、`OptionCards`、`SwitchGroup`、`Wizard`、`Col`、`SearchImage`、7 个独立图表 `BarChart`/`LineChart`/`AreaChart`/`HorizontalBarChart`/`RadialChart`/`SingleStackedBarChart`/`ScatterChart`、Mini 三件套 `MiniBarChart`/`MiniLineChart`/`MiniAreaChart`），新增 `Sparkline` 一个，净减 17。**这 18 个里只有 4 个（`IconButton`、`Chips`、`OptionCards`、`SwitchGroup`）在原计划里安排了别名，其余除 `SearchImage` 本轮注册回正式目录外，`Buttons`、`Wizard`、`Col`、7 个独立图表、Mini 三件套共 13 个目前既不在正式目录、也没有前端渲染别名**——同步目录产物只能让模型以后不再写这些名字，历史消息里已有的仍会判 `unknown-component`。本计划 4.2 必须给这 13 个全部补隐藏别名，后端目录查询重定向不能替代前端渲染别名。

重复名字来自 4 个历史来源：OpenUI 官方 `@openuidev/react-ui/genui-lib`、OpenUI 本地补件 `ui/src/lib/openui/components/`、Cute UI 新宿主组件 `ui/src/lib/cuteui/components/`、历史回放别名。之前「加新不删旧」导致同一概念多个名字并存。

## 2. 用户选择与最终决策

| 组 | 用户选择 | 最终执行方案 |
|---|---|---|
| 1 标题与文字 | `TextContent + BoldText` | **A（推荐）**：保留 `Text`/`Heading` 两个核心名字与 children 写法，套用 `TextContent`/`BoldText` 的排版气质；下架 `Title`、`Caption`、`Label`、`TextContent`、`BoldText`、`CardHeader`、`InlineHeader` 共 7 个名字 |
| 2 按钮 | `Button（含 icon）` | `Button` 已有 `icon` + `label` 承接；`IconButton` 当前已不在正式目录，只需补隐藏别名与后端查询重定向 |
| 3 选择控件 | `RadioGroup(list)` | **A（推荐）**：单选列表默认 `RadioGroup(list)`，下架 `SegmentedControl`；`variant` 定死为**不进公开签名**（目录生成时对 `RadioGroup` 做签名覆盖、描述固定 `list` 为唯一公开写法，内部 props 保留 `variant` 仅供历史别名注入 `pills`/`cards`，生成物里查不到 `variant` 才算数，不留「或在描述里固定」的活口）；`Chips`、`OptionCards`、`SwitchGroup` 当前已不在正式目录，只需补隐藏别名与后端查询重定向；`CheckBoxGroup` 保持多选（值数组 + `{values}`），不构造单选/多选联合类型 |
| 4 提示条 | `Callout（OpenUI 官方风格）` | 保留 `Callout` 一个名字，渲染改为 OpenUI 官方 2px 左竖线、无背景、无圆角（按 `variant` 着色）；`TextCallout` 已是历史别名 |
| 5 图片 | `SearchImage` | `SearchImage` 当前**既不在正式目录、也不是别名**（注册表测试明文断言其不存在），本轮把它**注册回正式目录**作为唯一正式图片名；下架 `Image`、`ImageBlock`（`ImageBlock` 已为别名需改指向，`Image` 新增为别名，共用 `Photo` 渲染器）；提示词中所有 `Image` 改 `SearchImage`；`SearchImage` 描述中「展示 web_search 拿到的真实 URL、query 只渲染占位从不搜索、不得编造 URL」的禁令必须原样保留，防止名字诱导模型传 `query` |
| 6 代码块 | `CodeBlock（Prism + 复制）` | 保持 `CodeBlock` 正式名；`Code` 已是历史别名，不动 |
| 7 标签组 | 一排 `Badge` | 下架 `TagBlock`，一排 `Badge` 承接；`TagBlock` 转历史别名 |
| 8 键值数据 | `Table 两列` | 下架 `EntityList`，两列 `Table` 承接；`EntityList` 转历史别名（旧消息的 `header`/`footer`/`size="small"` 由别名回放承接，新界面不暴露这些参数） |

### 明确不动的组件

- 5 个专用图表：`RadarChart`、`HeatmapChart`、`FunnelChart`、`CalendarHeatmap`、`LiveChart`（数据结构不同，不塞进 `Chart.type`）。
- 26 个高级宿主组件：`Canvas`、`DrawingBoard`、`CodeEditor`、`Model3D`、`VirtualTable` 等（真实能力，不是重复）。
- SVG 图元 9 个、卡片模板 `CardGrid` 的 5 个 `variant`、常驻布局组件 `Stack`/`Row`。
- 已退到隐藏别名的 `Scene`、`Tag`、`Divider`、五张 `*CardBlock`、`TextCallout`、`Code`、`MarkDownRenderer`、`ImageBlock`、`MapMarker` 等继续只回放。

### 本轮不收、明确 deferred 的重复

本计划只落实 8 组外观选择，不是收敛终点。下列重复本轮不动、后续另批处理：`List`/`ListItem`/`ListBlock` 三件套、`Quote`、`IconText`、`MetricIndicator` 与 `MetricCard` 并存、`Pressable` 与可点击 `Card`。最终正式数 94 不代表重复清零，汇报时不得拿总数当收敛完成证据。

## 3. 执行前 / 执行后

- 执行前：正式目录 104（运行时），提示词/生成物 121（过期），`pnpm cuteui:check` 失败。
- 执行后：正式目录 **94**（104 − 11 个实际在册的下架名 + 1 个 `SearchImage` 注册回正式目录），常驻 18 不变，隐藏别名覆盖全部下架名（含提前下架的 13 个无别名名字），所有生成物哈希一致；`pnpm cuteui:check` 通过。

## 4. 实施步骤

### 4.1 止血：同步目录产物（先做）

1. 从当前注册表重新生成：`pnpm cuteui:build`（在 `ui/` 下），生成三份文件并同步 `Cute-agent-domain/src/main/resources/cuteui/`：`prompt-resident.txt`、`components-index.txt`、`components-extended.txt`。
2. 运行 `pnpm cuteui:check`，确认哈希一致。
3. 若后端已经启动，重启 Java 进程以加载新的 classpath 资源，避免旧提示词继续进入会话。

### 4.2 前端注册表与外观

1. `ui/src/lib/cuteui/components/core.tsx`：
   - 保持 `Text`、`Heading` 的 props 与 children 写法不变；按 `TextContent`/`BoldText` 的排版气质调整 `.iui-text` / `.iui-title` 相关视觉（字号、字重、行高在 `ui/src/lib/openui/components/components.css` 中已有 Apple 统一层，尽量只复用现有 token，不新增样式系统）。
   - `Button` 已支持 `icon`/`label`，无需改 props。
2. `ui/src/lib/cuteui/components/interactive.tsx`：
   - `RadioGroup` 内部 props 保留 `variant` 枚举兼容历史输入，但正式目录签名**定死不公布 `variant`**：在目录生成层对 `RadioGroup` 做签名覆盖、描述固定 `list` 为唯一公开写法；验收时查生成物，`RadioGroup` 签名里出现 `variant`/`pills`/`cards` 即不通过。`CheckBoxGroup` 保持多选与 `{values}` 回调。
   - `Callout` 渲染从 `.cute-callout is-*` 改为 `.openui-callout` 风格（左侧 2px 竖线、无背景、无圆角），`variant` 控制边框/标题色；同步修改 `ui/src/lib/cuteui/cuteui.css` 中 `.cute-callout` 规则，避免两处视觉打架。
3. `ui/src/lib/cuteui/components/extended.tsx`：
   - 从 `OFFICIAL_VISUAL_NAMES` 移除 `CardHeader`、`TextContent`、`InlineHeader`、`TagBlock`、`EntityList`、`BoldText`。
   - 从 `legacyLocalComponents` 移除 `Title`、`Caption`、`Label`、`Image`。
   - 把 `SearchImage`（`ui/src/lib/openui/components/media.tsx` 的实现）注册进正式目录（`legacyLocalComponents` 或媒体增强组，二选一并在提交说明里写明）；正式 props 只公布 `src`/`alt`/`aspectRatio`/`radius`/`fit`，`query` 不进签名，历史 query-only 输入由 normalize 把 `query` 降为 `alt` 占位、永不搜索；描述保留「真实 URL、不得编造、query 只占位」禁令。同步改两条现存断言：`component-registry.test.tsx` 的 `not.toContain('SearchImage')` 与提示词测试的 `not.toContain('SearchImage(')`，改为断言其在正式目录且签名无 `query`。
   - `normalizeLegacyEntityListProps` 的调用随 `EntityList` 一起从正式注册移除，但保留在 `legacy-component.ts` 供 `EntityList` 别名回放使用。
4. `ui/src/lib/cuteui/component-aliases.ts`：
   - 新增隐藏别名（承接方式定死，不留「或」；现有别名机制是静态一对一 + `normalizeProps`，凡目标组件承接不了旧 props 形状的，一律用 `registerAlias` 的 `component` 覆盖写自定义回放组件，不许把副标题、标签数组等静默丢掉）：
     - 文字类：`Title → Heading`（自定义组件：`text` 作 children，`size` sm/md/lg/xl/2xl/3xl 映射 `level` 4/3/3/2/1/1）；`Caption → Text`（`size="xs"`，`Text` 新增 `tone?: "default" | "muted"` 承接灰度）；`Label → Text`（`size="sm"` + `weight="medium"`）；`TextContent → Text`（自定义组件：`text` 作 children，`size` small/default/large/small-heavy/large-heavy 映射 sm/md/lg/sm+semibold/lg+semibold）；`BoldText → Text`（自定义组件：主文加粗 + `subtext` 次行，不得丢 `subtext`）；`CardHeader → Heading`、`InlineHeader → Heading`（自定义组件：`title`/`heading` 作 children + `subtitle`/`description` 副行，`Heading` 新增可选 `subtitle` 参数承接，二选一在实现时定死并写进测试）。
     - 选择类：`SegmentedControl → RadioGroup`（normalize 注入 `variant="pills"`，保留历史外观；新生成只教 `list`）；`Chips`、`OptionCards`（自定义回放组件按旧 `multiple` 分流：单选渲染 `RadioGroup`、多选渲染 `CheckBoxGroup`，事件形状与旧组件一致并有测试覆盖；若别名组件拿不到 `on` 事件转发，先扩注册表别名机制再做，不许降级成无事件的静态渲染）；`SwitchGroup → CheckBoxGroup`；`IconButton → Button`（`icon` + `label` 无障碍名）。
     - 图片与标签：`Image → SearchImage`、`ImageBlock → SearchImage`（改现有别名指向）；`TagBlock → Badge`（自定义回放组件：`tags` 数组渲染为一排 `Badge`，`size` 透传，不许只取第一个标签）。
     - 键值表：`EntityList → Table`（`{left,right}` 行转两列数组，`header`/`footer`/`size="small"` 由别名回放承接）。
     - **提前下架的 13 个无别名名字全部补齐**：`Buttons → Box`（`direction`/`gap` 透传、children 不变）；`Col → Box`（注入 `direction="col"`，`gap`/`align` 透传）；`Wizard → Steps`（`items` 字符串数组映射为 `{title}` 数组，`current` 透传）；`BarChart`/`LineChart`/`AreaChart`/`HorizontalBarChart → Chart`（`type` 分别为 `bar`/`line`/`area`/`horizontalBar`，`labels` + `series[{category,values}]` 转 `data` 行数组、`x="category"`、`series` 取 category 名单，`variant="stacked"` 转 `stacked=true`，`height` 透传，轴标题按现有 `unit` 规则处理）；`RadialChart`/`SingleStackedBarChart → Chart`（`type` 为 `radial`/`singleStackedBar`，`labels` + `values` 转 `{category,value}` 行）；`ScatterChart → Chart`（`type="scatter"`，`datasets` 展平为带系列名的点行，`z` 存在时透传）；`MiniBarChart`/`MiniLineChart`/`MiniAreaChart → Sparkline`（`type` 为 `bar`/`line`/`area`，`data`/`size` 透传，旧 `variant` 转 `curve`）。`Chart.type` 现有枚举已覆盖这 7 种，不新增类型。
     - `TextCallout → Callout` 已存在，不动。
   - 保留 `CUTE_UI_RENDER_TAGS = CUTE_UI_TAGS + aliasNames()`，确保旧消息能编译、校验、渲染。
   - 为所有新增别名写「旧属性 → 新属性 / 旧事件 → 新事件」单元测试，覆盖历史回放样本。
5. `ui/src/lib/cuteui/port-manifest.ts`、`ui/src/lib/cuteui/prompt.ts`、`ui/src/lib/cuteui/browser-acceptance.tsx`：
   - 删除下架名字在正式目录、子组件形状清单、常驻提示词、扩展名单中的出现；把图片段落从 `Image` 改成 `SearchImage`。
   - 浏览器验收的正式组件遍历只跑正式名；另加隐藏别名回放用例。

### 4.3 后端目录与别名查询

1. `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/openui/GetUiComponentsTool.java`：
   - `CONCEPT_ALIASES` 与 `buildLegacyAliases()` 中把下架名定向到保留名：`IconButton → Button`、`Image/ImageBlock → SearchImage`、`TagBlock → Badge`、`EntityList → Table`、`SegmentedControl/OptionCards/Chips → RadioGroup/CheckBoxGroup`、`SwitchGroup → CheckBoxGroup`、`Title/Caption/Label/TextContent/BoldText/CardHeader/InlineHeader → Text/Heading`，以及提前下架的 `Buttons/Col → Box`、`Wizard → Steps`、`BarChart/LineChart/AreaChart/HorizontalBarChart/RadialChart/SingleStackedBarChart/ScatterChart → Chart`、`MiniBarChart/MiniLineChart/MiniAreaChart → Sparkline`。前端别名与后端重定向两张表必须同批更新，任一旧名在任一侧查不到都算未完成。
   - 确认 `names` 查询命中旧名时只返回正式签名与正确用法，不把旧名列为可选标签；旧 OpenUI 协议目录不受影响。
2. `runtime/skills/cute-ui-components/SKILL.md`：按新正式目录重写组件总数与分组表，删除下架名字，保留「旧名回放别名只用于历史消息」说明；该文件当前有未提交改动，实施前先确认来源，避免覆盖他人编辑。

### 4.4 重新生成目录并同步文档

1. 在 `ui/` 执行 `pnpm cuteui:build`、`pnpm cuteui:check`、`pnpm openui:check`。
2. 同步 `docs/architecture/cute-ui-runtime.md`、`docs/architecture/frontend-architecture.md`、`docs/product/feature-matrix.md`、`docs/reference/test-suite-map.md`、`docs/architecture/known-drift.md` 中组件数量、正式/别名边界和外观决策。
3. 执行 `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`，要求 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 5. 验证清单

按项目规则，每一处修改直接对应可验证目标：

1. **别名与回放**：`ui/src/lib/cuteui/component-aliases.test.tsx`、`component-registry.test.tsx`、`catalog.test.ts`、`components/advanced.test.tsx`、`runtime/stream-replay.test.ts` 通过；每个下架名（含提前下架的 13 个）不在 `CUTE_UI_TAGS`，在 `CUTE_UI_RENDER_TAGS`，且历史代码能编译、校验、渲染；`Chips`/`OptionCards` 单选与多选两种旧形状的事件都通；`CardHeader` 副标题、`TagBlock` 全部标签、`BoldText` 的 `subtext` 在回放中可见，不许静默丢失。注册表测试新增正式名数量精确断言（94），防止再次无声漂移；生成物中 `RadioGroup` 签名不含 `variant`、`SearchImage` 签名不含 `query`。
2. **外观与交互**：`pnpm cuteui:accept` 通过；`Callout` 2px 左竖线、`Button` 图标态、`RadioGroup` 单选列表、`CheckBoxGroup` 多选、`SearchImage` URL 展示、`Table` 两列、`Badge` 一排、`CodeBlock` 高亮复制逐项截图核对。
3. **固定评测**：`pnpm cuteui:eval`（44 题）编译/渲染/交互全部通过；`pnpm exec tsc -b`、Cute UI 相关 Vitest、`pnpm build` 通过。
4. **后端目录**：`CuteUiProtocolPromptTest`、`GetUiComponentsToolTest` 通过；`names` 查询覆盖全部下架旧名（至少 `IconButton`、`Image`、`EntityList`、`Buttons`、`Col`、`Wizard`、`BarChart`、`ScatterChart`、`MiniLineChart`），返回正式签名而不报 missing。
5. **文档**：`scripts/check-docs.ps1` 通过；`git diff --check` 无空白错误。
6. **真实链路**：重启后端与前端后用 EgoLite 发 3–5 个典型界面请求，观察无 `unknown-component` 导致的 Autofix 风暴；若仍出现，按 `ai_agent_cuteui_repair_intent` 的 `search_text` 逐条归因。

## 6. 精确删除清单（以当前 104 正式名为准）

实测当前 104 个正式名中，下列 **11 个**需要下架并转为隐藏别名：

- 文字与标题（7）：`Title`、`Caption`、`Label`、`TextContent`、`BoldText`、`CardHeader`、`InlineHeader`
- 选择（1）：`SegmentedControl`
- 图片（1）：`Image`
- 标签（1）：`TagBlock`
- 键值表（1）：`EntityList`

下列 17 个已不在 `CUTE_UI_TAGS`（收敛版已提前下架），本轮只补隐藏别名与后端查询重定向，不做重复删除：`IconButton`、`Chips`、`OptionCards`、`SwitchGroup`、`Buttons`、`Col`、`Wizard`、`BarChart`、`LineChart`、`AreaChart`、`HorizontalBarChart`、`RadialChart`、`SingleStackedBarChart`、`ScatterChart`、`MiniBarChart`、`MiniLineChart`、`MiniAreaChart`。

`SearchImage` 当前也不在 `CUTE_UI_TAGS`，本轮注册回正式目录（+1），并改掉断言其不存在的两条现存测试。

保留/回归：`Text`、`Heading`、`Button`、`RadioGroup`、`CheckBoxGroup`、`Callout`、`SearchImage`、`CodeBlock`、`Badge`、`Table`。

最终正式数 = 104 − 11 + 1 = **94**；由 `pnpm cuteui:build` 输出和 `CUTE_UI_TAGS.length` 实测确认并写回本节与相关文档，注册表测试以精确断言钉死该数字。

## 7. 执行地点与分批

- 默认在**主仓库 `master`** 实施：注册表 104 的现状已经在 master 上，目录产物过期导致的 Autofix 风暴也发生在 master 运行时，止血同步只有落到 master 并重启后端才生效；若改走 worktree，4.1 的止血产物必须先单独合回 master，不能等整批做完。开工前先 `git status` 确认 cuteui 相关未提交改动，有则与改动方确认来源、分离提交，不卷入本批。
- 分三批提交、每批门禁绿：第一批止血（4.1 同步产物 + 13 个缺失别名 + 后端重定向），第二批外观与下架（4.2 其余 + `SearchImage` 回归），第三批文档与目录重生成（4.4）。合并与 push 是两件事，push 另等用户点头。
- 本计划文件当前未被 git 跟踪；实施提交时一并入库或明确只作本地计划，避免 worktree 里找不到计划。

## 8. 实施后预期效果（可验收口径）

- **Autofix 风暴归零**：模型按新目录只写 94 个正式名；即便写出旧名，前端别名直接渲染、后端查询返回正式签名，不再因 `unknown-component` 触发修复。验收看真实链路 3–5 个请求无此类 Autofix，`ai_agent_cuteui_repair_intent` 中旧名归因清零。
- **历史消息不破**：全部下架名走隐藏别名回放，副标题、标签组、图表数据等旧形状完整呈现。
- **外观按用户选择统一**：标题文字、按钮、选择控件、提示条、图片、代码块、标签组、键值表 8 组各剩一种长相，模型不再在同义名字之间随机选皮肤。
- **目录更短、选型更稳**：正式名 121（旧产物口径）→ 94，扩展索引与完整目录同步变短；具体 token 变化以重生成前后三份产物字节数实测写回，不预先承诺百分比。
- **不承诺的**：不提升渲染性能（实现本来共用），不新增能力，deferred 的重复（List 三件套、Quote、IconText、Metric 双名等）仍在，94 不是终点。

## 9. 前因统一记录：收敛 worktree、半回退根因与止血补法（2026-12-27 晚定版）

### 9.1 收敛 worktree 做了什么

路径 `D:/Java Code/ai-agent/cute-worktrees/cuteui-consolidation`，分支 `feat/cuteui-component-consolidation`，两个提交：基线快照 `a7621b6f7`（121 个正式名）与收敛提交 `088a5a159`（改 42 个文件）。核心是正式组件 121 → 104：下架 18 个名字转隐藏别名、新增 `Sparkline` 一个，净减 17；另在 `AgentPrompt` 加一条提示词（不要为验证 cute-ui 代码运行脚本或 Python，直接输出围栏）。

- 图表：7 个独立图表（`BarChart`/`LineChart`/`AreaChart`/`HorizontalBarChart`/`RadialChart`/`SingleStackedBarChart`/`ScatterChart`）→ `Chart.type` 行对象 data；3 个 Mini 图 → `Sparkline.type` 一维数字数组。
- 选择控件：`SwitchGroup`/`Chips`/`OptionCards` → `CheckBoxGroup`/`RadioGroup` 的 `variant="switch"/"chips"/"cards"`。
- 布局与按钮：`Buttons` → Box/Row，`IconButton` → Button(icon)，`Col` → Box `direction="col"`，`Wizard` → Steps。
- 图片：`SearchImage` → `Image`（与用户现在选的留 `SearchImage`、下架 `Image` 正好相反，外观批再翻，见 9.3 注意点）。
- 承接增强：Button 补 icon/label，Steps 承接向导，RadioGroup/CheckBoxGroup 扩 variant；别名表 101 → 252 行，`CUTE_UI_RENDER_TAGS` 仍 121，旧消息不丢；后端 `GetUiComponentsTool` 旧名查询重定向；目录生成物、评测用例（37 → 44）、SKILL.md 与架构/产品文档同步。
- 没动：用户本轮选的外观组（Title/Caption/Label/TextContent/BoldText/CardHeader/InlineHeader、SegmentedControl、TagBlock、EntityList、Callout 样式），由本计划 4.2 处理。

### 9.2 组件来源

组件库由三路拼成：OpenUI 官方包 `@openuidev/react-ui`、旧 OpenUI 时期本地实现 `lib/openui/`、cuteui 新链路本地组件 `lib/cuteui/components/`。该 worktree 动的名字按来源分：

- **OpenUI 官方（7 个常规图表）**：官方 `genui-lib` 组件（`OFFICIAL_VISUAL_NAMES`），props 为官方 `labels + series` 形状。保留的 `Chart` 是本地包装层（`lib/openui/chart.tsx` + `chartData.ts` 做数据清洗与契约），底层渲染调官方 Condensed 图表。
- **官方渲染 + 本地包装（3 个 Mini 图）**：渲染组件来自官方包，对外契约由本地 `charts-extra.tsx` 包；收敛到的 `Sparkline` 同为本地包装、底层仍调官方迷你图。
- **cuteui 本地自研**：`SwitchGroup`/`Chips`/`OptionCards`/`RadioGroup`/`CheckBoxGroup`/`Steps`（`interactive.tsx`）、`Buttons`/`IconButton`（`collections.tsx`）、`Col`（`children-components.tsx`）、`Wizard`（`advanced-input.tsx`）。
- **旧本地实现**：`SearchImage`（`lib/openui/media.tsx`，非官方包）；那版保留的 `Image` 反而是官方 genui-lib 组件。

本质：图表块收的是官方塞的重复名字，控件布局块收的是自研重复名字，图片块是拿官方名换本地名。

### 9.3 收益判断

**完整落地是正向收益；当前 master 半截状态是负向，负向来自半回退、不是收敛本身。**

- 正向：图表两种数据形状（官方 `labels+series` 与本地 `data` 行对象）统一为一种，清洗/中文键/数字纠偏走同一条路；选择控件六个同义收成单选/多选两个，选型错误面砍大半；三份目录生成物实测 56015 → 49022 字节（约 −12.5%，常驻提示词仅 −466 字节，节省主要在懒加载的索引与完整目录）。
- 负向/代价：Chips/OptionCards 复杂度搬家成 variant 参数（本计划 4.2 把 variant 藏出公开签名、只教 list 来对冲）；BarChart/Buttons/Col 等直观名下架后模型更依赖查目录，靠别名兜底对冲；`SearchImage` → `Image` 丢语义且与用户选择冲突，外观批翻回。
- 诚实标注：无收敛前后同题首次渲染成功率 / Autofix 率 A/B 实测，收益为机制推导；评测用例扩到 44 条但未做前后对比。后续验收（第 5 节）补真实链路观测。

### 9.4 半回退根因（Autofix 风暴）

`088a5a159` 已通过合并提交 `f6ff6edb7` 进入 master，worktree 本身干净、分支无独有提交、master 领先 11 个提交；只删/回退 worktree 回不到全量 121 版，master 不受影响。副作用来自 master 上两个 revert（`786b5eab8`、`d01051303`）：别名表退回约 101 行、目录产物退回 121 版（`cuteui@d127d122d5ed`）、后端提示词与技能文档回到 121 目录，但注册表下架的名字没恢复。结果「模型看到的目录（121）」与「浏览器实际注册的组件（104 正式 + 旧别名）」错位：模型被显式允许写旧名，前端判 `unknown-component` 触发 Autofix。实证：2026-12-27 18:34–18:38 会话 `session-1798366672852-4197` 落库 17 条修复补丁、集中在 6 个界面块，全部为旧名未知组件（Buttons、IconButton、Wizard、Col、SearchImage 及 7 个独立图表被手写替代，SearchImage 甚至降级成链接按钮）。后台 `Skill not found: cute-ui-components` 是复盘任务写 SKILL.md 的插曲，与此无关。结论：目录与注册表只能选一套对齐，选 104 收敛版（已验收 44/44 评测与 104/104 亮暗渲染），不恢复 121 全量版。

### 9.5 止血补法（第一批，顺序定死）

1. **补前端别名表**：把 `088a5a159` 的 252 行 `component-aliases.ts` 及 `component-aliases.test.tsx` 带回 master，替换当前约 100 行版本；18 个下架名全部重新注册进渲染器，旧名直接别名渲染、历史消息恢复。
2. **重生成目录产物**：在当前 master 跑 `pnpm cuteui:build`，以当前 104 注册表重生成三份产物并同步 Java 资源，`pnpm cuteui:check` 通过、哈希脱离 `d127d122d5ed`。**不直接拷 worktree 产物**（master 已领先 11 提交）。
3. **对齐后端与技能文档**：核对补齐 `GetUiComponentsTool` 精确重定向表（查 Buttons 返回 Box 签名、查 BarChart 返回 Chart 签名，概念别名已在）；`runtime/skills/cute-ui-components/SKILL.md` 改为 104 口径，但它当前有未提交改动且仍在教旧名，动手前先查清改动来源、只动组件名单部分，不覆盖他人未提交工作。
4. **重启后端 + 验证**：目录在 Java 资源内，不重启模型仍看旧提示词。门禁：别名/注册表/目录测试、后端工具测试、评测 44 条全过；真实发 3–5 个用到图表与选择控件的请求，`ai_agent_cuteui_repair_intent` 中 unknown-component 归因清零。提交 master，push 另等用户点头。

注意点：止血批**先不翻 SearchImage 命名**（保持 Image 正式、SearchImage 别名），翻名与 104 → 94 外观收敛同批做，一次只动一个变量。止血完成后再进第二批外观与下架（4.2）、第三批文档与目录重生成（4.4）。

## 10. 终局目标：删除 OpenUI DSL 链路与全部 OpenUI 依赖，组件全保留且无重复（2026-12-27 晚用户拍板）

### 10.1 目标形态

- 旧 OpenUI DSL 链路**直接不用、全部删除**，不做双轨、不保留旧渲染器；JS 链路（cute-ui）为唯一智能界面链路。
- `@openuidev/*` 全部依赖去除：`@openuidev/react-ui`、`@openuidev/react-lang`、`@openuidev/lang-core`、`@openuidev/react-headless`、`@openuidev/cli`（以 `ui/package.json` 实查为准，删除后全仓 grep `openuidev` 必须为零，含 lock 文件重新生成）。
- **OpenUI 的组件全部保留**：最终组件库 = OpenUI 组件 ∪ 自研新组件，能力一个不少；与自研重复的只保留一个正式名，另一个下架为隐藏别名（历史回放不断）。「保留」指能力与契约保留、实现换成自有代码，不指保留官方包。
- 历史消息中的旧 openui DSL 围栏不再执行渲染，降级为代码块/占位呈现且不报错、不白屏；cute-ui 历史消息照常回放。**用户 2026-12-27 19:38 已明确确认：旧链路直接不用、全部删除，不保留只读渲染器，历史 DSL 界面降级后果接受。**

### 10.2 现状依赖面（2026-12-27 实查）

- 自研 cuteui 本地组件（core/interactive/collections/advanced/host，104 正式名中绝大多数）用自有注册表 `defineComponent`，不 import OpenUI 包，删依赖无影响。
- 旧本地实现 `lib/openui/` 渲染代码为自有，但 `defineComponent` import 自 `@openuidev/react-lang`（27 个文件引用该包，多为旧链路）；退役时换源到自有注册表同名函数，属机械适配，不重写视觉。
- 官方包 `@openuidev/react-ui` 被 8 个文件 import，撑两类东西：genui-lib 正式名（当前 10 个：CardHeader、TextContent、ImageGallery、CodeBlock、InlineHeader、RadarChart、TagBlock、EntityList、BoldText、IconText）及 ImageText/Markdown/MetricIndicator 变体；全部图表底层渲染（Chart 的 Condensed/Pie/Scatter/Radial/SingleStacked/Horizontal、Sparkline 三个 Mini、Heatmap/Funnel/CalendarHeatmap/Radar，另 advanced-data/chart-events 直接 import 官方图表）。
- 本计划走到 94 后，官方 10 名中 7 个已下架（CardHeader/TextContent/InlineHeader/TagBlock/EntityList/BoldText/IconText），官方残留面自动缩到 ImageGallery、CodeBlock、RadarChart + 图表渲染 + ImageText/Markdown/MetricIndicator。**顺序定死：先止血（9.5）→ 外观收敛到 94（4.2）→ 本节去依赖**，不在 104 状态下先删依赖。

### 10.3 实施步骤

1. **全量盘点对账**：导出官方 `openuiLibrary`（genui-lib）全部组件名与 cuteui 正式名 + 隐藏别名做并集矩阵，逐项标注：已自研承接 / 官方独有需自写 / 与自研重复保留哪一个。官方独有但当前未进正式目录的组件，默认补自研实现进目录；确无价值不补的，列例外清单经用户批准后才可缺席，不许静默丢弃。
2. **图表渲染换自有**：项目已有 echarts（DataChat 在用），写 echarts 适配层承接 Chart 全部 type、Sparkline 三型与 Heatmap/Funnel/CalendarHeatmap/Radar 专用图；模型侧契约（`Chart(type, data, x, series, ...)` 等）一字不改，chartData 清洗层保留。验收用现有图表测试 + 截图对比官方版外观，差异写明。
3. **官方视觉组件自写替代**：ImageGallery、CodeBlock、ImageText、Markdown、MetricIndicator 及盘点出的官方独有项，逐个自写实现保持原契约与外观（CodeBlock 按用户已选 Prism + 复制按钮，Markdown 复用现有 CuteUiMarkdown 能力）；已下架的官方名只保留别名回放、回放渲染同样走自有实现。
4. **legacy 换源**：`lib/openui/` 中仍被 cuteui 引用的自有组件（SearchImage、Title、Badge、Svg 原语等）`defineComponent` 改自有注册表，legacy-adapter 相应简化；不再被引用的旧文件随旧链路一并删除。
5. **删除旧 DSL 链路**：删 OpenUiMarkdown/OpenUiRender/openUiActionBridge、library/library-legacy/library-official、functions/*、openUiStyles、disableDevtools 等旧链路文件及后端 DSL 提示词/目录残留；历史 openui 围栏降级呈现（10.1）；Autofix 只保留 JS 链路诊断。
6. **删依赖并验证**：`ui/package.json` 移除全部 `@openuidev/*`，重装生成 lock；全仓 grep `openuidev` 为零；tsc、Vitest、cuteui:check、评测 44 条、后端测试全过；真实链路验收图表/选择/图片/代码块各一例且无 unknown-component；构建体积变化实测写回。分批提交 master，push 另等用户点头。

### 10.4 验收口径

- 依赖：`package.json` 与 lock 无 `@openuidev/*`，源码 grep 零引用，构建通过。
- 组件：并集矩阵逐项有归宿，正式目录无同义重复（同粒度同用途只剩一个正式名），下架名全部有隐藏别名回放；正式名总数以盘点后实测写回本节并由注册表测试精确断言钉死。
- 行为：模型只写 cute-ui JS 链路；历史 cute-ui 消息正常回放，历史 openui DSL 块降级呈现不报错；图表与官方版截图对比差异已明示。

## 11. 子项字段缺口处置（2026-12-27 21:15 用户拍板「补一半」）

官方子项组件（ChipItem/OptionCard/CheckBoxItem/SwitchItem 等）由父组件 options 数组承接后，子项字段缺口按以下口径处置，用户已批准：

- **补齐**：选择类 options 每项可选 `disabled`（灰掉不可选，RadioGroup/CheckBoxGroup/Select 及 Chips/OptionCards/SwitchGroup 别名回放均生效）、`icon`（lucide 图标名，标签/选项上显示）；CheckBoxGroup（含 SwitchGroup 别名）每项可选 `name`（透传到 onChange 的 `names` 与表单 name）与 `defaultChecked`（未给 value 时作初始勾选/开关状态）。字段进公开签名，variant 仍藏出签名。
- **登记例外、不补**：OptionCard 的 `topContent` 插槽、ContextCardItem 的 `bgColor`/`bgImage`——用 Card + SearchImage 组合可达同样效果，扩 schema 只会膨胀目录；官方 `Col` 表格列语义不承接，现别名承接自研布局 Col，Table 已是列数组写法。此三项为已批准的能力收缩例外，不再当缺口追。
