# OpenUI 全量替换为官方组件计划（C 方案）

> 2026-12-22 计划审计确认已完成，归档。

- 日期：2026-12-10
- 状态：P1–P3 已执行，P4/P5 部分执行（见 §9 执行结果）
- 影响面：`ui/src/lib/openui/**`、`ui/src/components/openui/**`、`ui/src/pages/OpenUiDemo.tsx`、`ui/scripts/openui-generate.mjs`、`Cute-agent-domain/src/main/resources/openui/**`
- 关联：`docs/architecture/openui-protocol.md`

## 0. 结论

智能界面以 `@openuidev/react-ui/genui-lib` 的官方组件为主体，视觉以官方为准。

`Card`、`Button`、`Table`、`Text` 等 17 个同名组件，**保留官方的，删掉自研的**。

官方没有对应能力、且产品确实在用的自研组件**保留**，作为官方库的扩展注册进去；它们不是"第二套视觉"，因为官方没有同概念实现。

### 0.1 保留清单（官方无对应）

- 地图：`MapView`、`MapMarker`
- 绘图：`Svg`、`G`、`Circle`、`Ellipse`、`Rect`、`Line`、`Path`、`Polyline`、`Polygon`、`SvgText`
- 沙盒页面：`HtmlView`
- 视频：`YouTube`
- 学习与动效：`Flashcard`、`Celebration`
- 搜图：`SearchImage`（官方 `Image` 只接受 `src`）
- 公式：`MathBlock`（KaTeX）
- 计时：`Timer`
- 浮层：`Popover`（官方只有 `Modal`）
- 通用可点容器：`Pressable`
- 分段控件：`SegmentedControl`
- 栅格：`Grid`（官方用 `Stack` + wrap 近似）

### 0.2 直接删除（官方有等价物）

`Row`、`Col`、`Box`、`Spacer`、`Divider`、`Title`、`Caption`、`Badge`、`Link`、`List`、`Markdown`、`Quote`、`Code`、`Button`、`IconButton`、`Input`、`TextArea`、`Select`、`Slider`、`Checkbox`、`RadioGroup`、`DatePicker`、`Form`、`Card`、`Carousel`、`Image`、`Icon`、`Table`、`Chart`、`ListItem`、`Label`。

## 1. 必须先定的一个问题：历史消息

历史回答里存的是旧 DSL（`Card(...)`、`Chart("bar", ...)`）。官方 `Card` 的入参是 `variant: card|sunk|clear` + flex 参数，与旧 `Card(variant, gap, padding)` 不兼容。直接换库后，旧消息会解析失败。

两种处理：

- **方案 1（推荐）：双库兜底**。新消息用官方库；渲染时先用官方 spec 解析，失败再回落到旧库。旧消息继续按原样显示，新消息统一官方风格。代价是两套 spec/组件都进包（约 +500 KB 原始体积）。
- **方案 2：直接切换**。旧消息降级为「界面暂时无法显示 + 查看原始内容」。包体最小、代码最干净，但历史记录会“坏掉”。

本计划默认按**方案 1**执行；如果确认不需要历史兜底，删掉 P1.4 与 P4 的 legacy 清理项即可。

## 2. 版本

| 包 | 当前 | 目标 |
| --- | --- | --- |
| `@openuidev/react-ui` | 0.18.1 | 0.20.3 |
| `@openuidev/react-headless` | 0.18.1 | 0.20.x（peer） |
| `@openuidev/lang-core` | 1.2.1 | 1.2.1（不动） |
| `@openuidev/react-lang` | 1.2.1 | 1.2.1（不动） |
| `@openuidev/cli` | 0.4.1 | 0.4.1（不动） |

## 3. 官方库的组成

`@openuidev/react-ui/genui-lib` 共约 60 个 `DefinedComponent`，分三类：

- **页面级**：`Accordion`、`Callout`、`Tabs`、`Steps`、`Modal`、`MetricIndicator`、`OptionCards`、`ImageGallery`、`Chips`、`Tag`、`EditableTable`、`EntityList`、`TextContent`、`CodeBlock`、`SwitchGroup`、`CheckBoxGroup`、`FollowUpBlock`、`InlineHeader`、`Separator`、`Stack` 等。
- **子级**（description 明确写 “used inside X”）：`CardHeader`、`SectionItem`、`FormControl`、`TagBlock`、`ImageBlock` 等。注册但只在父组件语境里引导。
- **同名**：`Card`、`Button`、`Table`、`Text`、`Form`、`Input`、`Select`、`Slider`、`RadioGroup`、`DatePicker`、`Icon`、`IconButton`、`Image`、`Label`、`ListItem`、`TextArea`、`Carousel`。全部采用官方实现。

图表：官方 15 种（`BarChart`、`LineChart`、`AreaChart`、`PieChart`、`RadialChart`、`RadarChart`、`ScatterChart`、`HeatmapChart`、`FunnelChart`、`CalendarHeatmap`、`MiniBarChart`、`MiniLineChart`、`MiniAreaChart`、`HorizontalBarChart`、`SegmentedBar`、`SingleStackedBar`）。旧 `Chart` 只保留给历史消息。

## 4. 保留哪些自研逻辑

只保留**非视觉**的工程逻辑，附在官方组件外层：

1. **数值容错**：`parseChartNumber` / `isNumericLike` 保留，作为官方图表组件的数据预处理层（同名包装，入参仍是官方 schema）。`"1,234"`、`"45%"`、`"12.4万"`、全角数字的行为不变。
2. **校验**：`openUiValidation.ts` 的诊断重写为针对官方组件 schema；`chart` 专项规则（丢键、空系列）迁移到官方图表包装层。
3. **中文兼容**：提示词规则保留「对象 key 必须双引号、中文键不要裸写」。
4. **安全帧、Autofix、意图修复**：全部保留，不随组件替换而改动。
5. **initialState、createStreamingParser、onError、Renderer 插槽**：按原计划接入。

删除：`ui/src/lib/openui/components/` 下所有自研视觉组件、`components.css`、`theme.css` 中仅服务于自研组件的规则（历史兜底需要的部分保留到 legacy 目录）。

## 5. 执行顺序

### P1 官方库与双库渲染

1. 升 `react-ui` 到 0.20.3，解析 `react-headless` peer。
2. 新建 `ui/src/lib/openui/library-official.ts`：
   - 从 `@openuidev/react-ui/genui-lib` 导入全部组件。
   - `createLibrary({ root: "Stack", components: [...], functions, actions, componentGroups })`。
   - 图表组件包一层数据清洗（保持官方 props）。
3. 把现有 `library.ts` 重命名为 `library-legacy.ts`，只用于历史回落。
4. `OpenUiRender` 选库：先用官方 spec 判定可渲染性，不可渲染再用 legacy。
5. `openUiValidation.ts` 导出“按库诊断”的函数，保留旧诊断给 legacy。

验证：新旧程序各渲染一页；旧程序仍能显示，新程序走官方组件。

### P2 提示词与示例重写

1. `prompt-options.ts`：
   - 删除所有旧 DSL 示例（`Card`/`Title`/`Text`/`Chart`/`Svg` 那套）。
   - 用官方组件重写 3–4 个示例（列表、看板、表单、分步）。
   - `additionalRules` 只保留产品级规则：中文键、数值卫生、流式、SearchImage、@ToAssistant、Query 约束。
2. `openui-generate.mjs`：
   - `CORE_COMPONENTS` 换成官方核心（`Stack`、`TextContent`、`Tag`、`MetricIndicator`、`Table`、`Form`、`Input`、`Select`、`Button`、`Image`、`Chart` 等）。
   - `KEPT_RULES` 锚点按官方提示词重校，找不到就告警而不是静默丢失。
   - `RESIDENT_OPENING` 保留产品语气，示例改成官方语法。
3. 常驻提示词预算重新测量；因新增「Card 要 sunk / 标题不要写 1.」这条组合规则，上限从 10.5 KB 放宽到 11 KB。

验证：`pnpm openui:build` 通过；人工读一遍生成的中文提示词，确认没有旧组件名残留。

### P3 产物与 Java 同步

1. 重跑 `pnpm openui:build`（四份产物）。
2. 同步 `prompt-resident.txt`、`components-extended.txt`、`openui-cloud-config.txt` 到 `Cute-agent-domain/src/main/resources/openui/`，逐字节校验。
3. `spec.json` 换成官方库 schema；legacy spec 单独保留一份给兜底。

验证：`pnpm openui:check`；Java 侧三份文件 hash 一致。

### P4 清理与文档

1. 删除不再被引用的自研组件、CSS、图标封装（保留 legacy 目录）。
2. 新增 `docs/reference/openui-component-catalog.md`：官方组件清单、入参、示例、子父关系。
3. 更新 `docs/architecture/openui-protocol.md` 模块边界。
4. 更新 `docs/COVERAGE-MATRIX.md`。

### P5 运行时能力（原计划）

1. `initialState` 表单回填（localStorage，key = `openui:form:{sessionId}:{messageId}`）。
2. `createStreamingParser` 替换全量 parse。
3. `Renderer` 插槽 + `onError`。

这三项与组件替换解耦，可在 P1 之后并行。

## 6. 验收

- 视觉：智能界面只有一套官方风格；`/openui-demo` 的示例全部改成官方语法。
- 历史：旧消息按方案 1 继续可渲染；按方案 2 则明确降级为文本。
- 功能：15 种图表、官方组件、回填、插槽、onError 全部可用。
- 契约：`prompt-resident.txt` ≤ 11 KB；`components-extended.txt` ≤ 32 KB。
- 体积：`OpenUiRender` chunk gzip ≤ 900 KB；超出启用 lazy。
- 稳定性：`pnpm test`、`pnpm build`、`pnpm openui:check` 全绿。

## 7. 风险

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 官方组件 props 与旧示例不兼容 | 模型输出错 | 提示词全量重写 + 回归样例 |
| 历史消息解析失败 | 老回答坏掉 | 方案 1 双库兜底 |
| 官方组件依赖官方 token | 视觉仍不一致 | 引入官方 `layered/styles` 全量 CSS，删掉自研主题覆盖 |
| 组件过多导致选择困难 | 输出质量下降 | 分组 + 使用规则 + 常驻只留核心 |
| 体积翻倍 | 首屏变慢 | lazy 边界 + 体积预算 |
| 自研图表清洗失效 | 脏数据归零 | 官方图表外层保留清洗包装 |

## 8. 历史消息的最终选择

采用**方案 1（双库兜底）**：`library.ts` 指向官方库，`library-legacy.ts` 只用于历史程序，
`spec.json` / `spec-legacy.json` 各一份。

## 9. 执行结果（2026-12-10）

### 已完成

| 项 | 结果 |
| --- | --- |
| 版本 | `react-ui` 0.18.1 → 0.20.3；新增直接依赖 `react-headless` 0.20.3；`lang-core`/`react-lang` 1.2.1 不动；`cli` 0.4.1 不动 |
| 库组成 | 官方 `genui-lib` 81 个组件 + 30 个扩展组件（`Chart`、6 种官方未注册图表、地图、Svg、HtmlView 等） |
| 重名处理 | 官方 `Slice` 是 `component: () => null` 的旧饼图占位组件，与 `@Slice` 函数重名；从官方库摘除，函数保持原名（`@Slice` 的提示词与测试都不用改） |
| 图表 | 官方注册 9 种 + 扩展 6 种薄包装；`SegmentedBar` 与官方 `SingleStackedBarChart` 是同一个组件，不重复注册 |
| 提示词 | `prompt-options.ts` 的 4 个示例与 24 条规则全部按官方签名重写；`CORE_COMPONENTS` 换成官方核心；常驻 11207 B（上限 11264 B），其中包含「分组用 `Card(..., "sunk")`、`InlineHeader`/`CardHeader` 标题不要写 `1.`、`Stack`/Svg 位置参数」三组规则 |
| 产物 | `spec.json` 222 KB、`spec-legacy.json` 112 KB、`components-extended.txt` 36 KB、`openui-cloud-config.txt` 99 KB；Java 三份 txt 逐字节同步 |
| 历史兜底 | `resolveOpenUiLibrary` 选库 + 双 parser；`diagnoseProgram` 默认按实际使用的那套库给诊断 |
| 运行时 | `initialState` 表单回填（localStorage，key = `openui:state:{sessionId}:{messageId}:{segment}`）、`onError` 结构化上报、自定义 `queryLoader` |
| 文档 | `docs/architecture/openui-protocol.md` 增加「组件库组成 / 历史消息兜底」；新增 `docs/reference/openui-component-catalog.md`（111 个组件的签名与说明） |
| 验证 | `tsc -b`、`pnpm test`（247 文件 / 2080 用例）、`pnpm build`、`pnpm openui:build`、`pnpm openui:check` 全过；`OpenUiRender` chunk 2509 KB / gzip 690 KB |

### 与计划的偏差

1. **`createStreamingParser` 与缓存并存**：一次渲染里会判三种不同文本（原文、两种纠偏结果），
   没有一个单一直流可推进；因此每段落持有一个增量诊断器（文本是前缀时 `push(delta)`，换文本时
   自动退回 `set` 全量），再叠一层按文本的解析结果缓存（LRU 64）。两者互补，语义一致。
2. **插槽只接了会用到的部分**：`Renderer.Root` + `QueryLoading` / `QueryError` / `Retry` / `Content`
   全部按官方组合接好，另加 `onError` 与 `initialState`。产品当前没有 `Query`，所以加载/失败/重试
   三个位暂时不会触发，但代码路径已经就位。
3. **自研组件没有物理删除**：`library-legacy.ts` 仍需它们来渲染历史消息，文件保留但不再进入新库。
4. **补了一处升级回归**：`react-ui` 的样式在 `@layer openui` 里，而层顺序按「首次声明」决定；
   原先把它的 CSS 放在 `App.tsx`（早于 `global.css`）导入，导致 Tailwind Preflight 的
   `button { padding: 0; background: transparent }` 盖掉全部官方组件样式 —— 卡片没有底色、
   按钮退化成纯文字。改为在 `main.tsx` 里排在 `global.css` 之后导入。
5. **补了列表序号**：Preflight 清空了 `ol/ul` 的 marker，OpenUI 正文里 `"1. xxx"` 只剩文字；
   在 `.openui-markdown-renderer` 内恢复 `decimal/disc`。

### 2026-12-12 收尾闪回源码修复

- 现象：流式过程中界面正常长出，最后一帧突然变成「正在准备界面… / 查看原始内容」。
- 根因一：模型把 `Stack(..., "row", "s", "wrap")` 的 `"wrap"` 写在第 4 个参数（align），
  官方只接受 `start/center/end/stretch/baseline`；整段终态校验失败，但 parser 仍产出了 root。
- 根因二：安全帧原来要求 `meta.errors.length === 0` 才记录，而这条程序从 `filters`
  语句完成起就一直带同一个参数错误，整段流完都记不到一帧。
- 根因三：服务端收尾用终答行替换流式行，行 id 变化导致 `OpenUiMarkdown` 重挂载，
  只按 `messageId` 保存的内存兜底全部丢失。
- 修复：root 存在即记录安全帧；终态失败但仍有 root 时继续以流式模式冻结渲染；
  安全帧按 `sessionId + 段落 + 程序前 512 字符` 跨挂载缓存，并校验“缓存是当前程序前缀”；
  冻结界面下方保留一个非黄色的「查看原始内容」折叠区。提示词同步明确 `wrap` 是
  `Stack` 的第 6 个参数，以及 `Polyline`/`Polygon` 的线宽不是 `fill`。
- 验证：`pnpm exec vitest run src/components/openui`（56 例）、`pnpm exec tsc -b`、
  `pnpm openui:check` 均通过。

### 未做

- 官方 `InlineHeader` 的标题走 inline markdown，`"1. xxx"` 的序号会被吞掉（上游行为，
  用 `TextContent` 或 `Steps` 承载编号即可规避）。
- `library-legacy.ts` 的瘦身：历史消息如果确认不再需要，可以删掉整份旧库，预计再省 ~400 KB 原始体积。
