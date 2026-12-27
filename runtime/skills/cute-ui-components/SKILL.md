---
name: cute-ui-components
description: 目录、分组与逐组实测 cute-ui 智能界面组件（```cute-ui 围栏 + function Block()）。当用户问「智能界面有哪些组件」「帮我分组」「把这些组件全部展示/测试一下」，或需要用中文交互界面做看板、图表、表单、地图、小游戏时使用。内含 109 个组件的用途分组、参数契约、易错约束和实测演示套路，避免只给纯文字或渲染报错。
---

# cute-ui 组件目录与实测演示

## 1. 先取完整契约，再写界面

- 不要为了验证智能界面代码而运行脚本或 Python，直接输出 ```cute-ui 围栏即可，编译与诊断由宿主负责。
- `get_ui_components` 无参只返回**索引**（名称 + 简要参数），不含事件与枚举限制。
- 用 `get_ui_components({ names: [...] })` 一次批量取齐本块要用到的全部组件完整签名；`query` / `category` 可用于模糊查找。
- 核心 17 个组件的契约在系统提示词里，但批量查询会把它们一并回显，便于核对事件参数形状。

## 2. 组件总览：9 组 109 个（按用途互斥分组）

核心常驻 17 个 + 扩展 92 个（官方 6 组：表单与交互 15、列表与卡片 13、宿主能力 5、图表 1、布局与内容 33、内容与数据展示 25）。核心组件已并入下表对应组，不再单列。

| 组 | 数量 | 组件 |
| --- | --- | --- |
| 1 布局与容器 | 11 | Stack, Row, Grid, Card, Box, Col, Separator, Divider, Spacer, Carousel, Buttons |
| 2 文本与代码 | 15 | Text, Heading, Title, Caption, Label, TextContent, BoldText, Markdown, MarkDownRenderer, Code, CodeBlock, Quote, InlineHeader, CardHeader, Link |
| 3 表单与输入 | 15 | Input, Textarea, Select, Slider, Switch, Checkbox, DatePicker, FormControl, SegmentedControl, RadioGroup, CheckBoxGroup, SwitchGroup, Chips, OptionCards, EditableTable |
| 4 交互与操作 | 8 | Button, IconButton, Pressable, Popover, Modal, Accordion, Steps, Flashcard |
| 5 列表、卡片与指标 | 22 | MetricCard, Table, EntityList, List, ListItem, ListBlock, SnippetCardBlock, OverviewCardBlock, ContextCardBlock, CompositeCardBlock, VisualCardBlock, Tabs, Tag, TagBlock, Badge, Callout, TextCallout, MetricIndicatorInline, MetricIndicatorWithStrikethrough, IconText, ImageText, ImageTextLarge |
| 6 图表 | 16 | Chart, PieChart, BarChart, LineChart, AreaChart, RadarChart, HorizontalBarChart, RadialChart, SingleStackedBarChart, ScatterChart, HeatmapChart, FunnelChart, CalendarHeatmap, MiniBarChart, MiniLineChart, MiniAreaChart |
| 7 图片与媒体 | 6 | Image, ImageBlock, ImageGallery, SearchImage, YouTube, Icon |
| 8 SVG 与数学 | 11 | Svg, G, Circle, Ellipse, Rect, Line, Path, Polyline, Polygon, SvgText, Math |
| 9 宿主能力与游戏 | 5 | Map, MapMarker, HtmlView, Timer, Celebration |

功能相近的双版本：`Heading`/`Title`、`Text`/`TextContent`、`Separator`/`Divider`、`Markdown`/`MarkDownRenderer`、`Code`/`CodeBlock`、`Callout`/`TextCallout`。

## 3. 硬性约束与易错点

来自 `get_ui_components` 的签名约束，违反会导致渲染异常或静默丢数据：

- **数据键与数值**：`Chart`、`HeatmapChart`、`FunnelChart` 的数据对象键必须全部双引号包裹（中文键尤其），值必须是纯数字，单位写进系列名或用 `format`。`x` / `series` 必须与键逐字一致，省略 `series` 可自动取所有数字键。
- **EntityList**：`rows` 是 `[{left, right, rightVariant?}]` 数组；`header` / `footer` 是**单个** `{left, right}` 对象而非数组；有 header/footer 时不可用 `size="small"`；两字段均为字符串。
- **枚举**：`Tag` variant 仅 `neutral|info|success|warning|danger`；`Badge` color 仅 `neutral|info|success|warning|danger|purple|pink`；`Callout`/`TextCallout` variant 均为 `neutral|info|warning|success|danger`；`IconText` iconVariant 另有 `inverted|filled|soft`。
- **对象型参数**：`IconText` 的 `icon` 是 `{ name, category? }`；`MetricIndicatorInline` / `MetricIndicatorWithStrikethrough` 的 `trend` 是 `{ direction: "up"|"down", value: number }`。
- **SVG 家族**：分组必须大写 `<G>`，不能写 `<g>`；所有几何坐标、`strokeWidth`、`opacity`、`size` 必须是数字表达式（`<Circle cx={50} ...>`），不要写字符串。
- **图表结构区分**：首选统一组件 `Chart(type, data, x?, series?, z?, format?, currency?, stacked?, height?)`，所有类型（bar/line/area/horizontalBar/radial/singleStackedBar/pie/donut/scatter）统一用行对象数组 `data=[{ "类别": "A", "数值": 12 }]`，`x` 与 `series` 逐字对应数据键；scatter 用 `z` 指定气泡大小键，堆叠用 `stacked={true}`。独立组件形状不同：`RadarChart` 用 `labels` + `series=[{category, values}]`；`HeatmapChart` 用 `categoryKey` 指定**列**标签，其余键自动成行；`FunnelChart` 用 `categoryKey` + `dataKey`；`CalendarHeatmap` 用 `{date:"YYYY-MM-DD", value}` 数组，未列出日期按 0。旧版专名组件（PieChart/BarChart/LineChart 等）可能与 `Chart` 形状不同，实测以 `get_ui_components` 返回为准。
- **媒体**：`ImageText`/`ImageTextLarge` 的 `src` 必须是真实图片 URL；`SearchImage` 用 2–4 词英文关键词，不需要 URL；`YouTube` 传已知存在的视频 ID/URL。
- **宿主能力**：`Map` 的 `markers` 数组负责实际渲染，`MapMarker` 只是点数据声明；`Celebration` 在 `when` 由 false→true 时触发；`HtmlView` 是隔离沙箱，不能访问宿主页面与网络接口。
- **围栏语法**：不写 import/export，不用 useEffect/定时器/fetch/window/document；JSX 属性拼接用 `{}`；中文文本用单引号且内部引用用「」；列表逐项写 JSX 并给稳定 key，避免最后一次性 map 全部卡片。

## 4. 逐组实测演示套路

用户要求「把这一组组件全部展示/测试一下」时：

1. 先 `get_ui_components({ names: [...] })` 批量核对签名与事件形状。
2. 按每组约 20–22 个组件拆成 2–3 个 ```cute-ui 围栏块，每块开头先写数据常量，紧接着 `function Block()`；Block 内先声明 useState/派生变量再 return，首屏先给标题和一张有具体内容的卡片。
3. 每个组件上方加 `<Text size="xs" weight="semibold">` 编号与名称标注，方便核对覆盖度，遗漏任何一个都不算完成。
4. 有 `onItemClick` / `onAction` / `onSelect` / `onChange` / `onSelect` 的组件全部接上真实回调，在每块顶部放一个 `<Card>` 反馈条显示 `useState` 日志；可切换组件（Tabs、Slider、Celebration、HtmlView）做到可见状态联动。
5. 用真实但中性的示例数据（课程、作业、分数等），图表数据用纯数字；图片用真实 URL；小游戏用 `HtmlView` 内嵌 HTML + 触控按钮与键盘双通道，并带开始/重置与实时分数。
6. 最后在围栏之外用一句话交代覆盖范围与关键约束，不重贴大段代码或组件清单。

## 5. 分组与目录类问题

被问「一共有哪些组件」或「帮我分个组」时，直接按第 2 节的 9 组给结论（109 个），并用 ```cute-ui 输出可筛选/可展开的组件速查界面：数据常量放围栏开头，Block 内用 `useState` 管理筛选词与展开状态，逐组写明名称与用途；输入筛选无结果时给明确的空态卡片。

## 6. 高频界面配方（用户常见短需求）

用户常给一句中文需求要求直接产出单个可运行 `Block()`，典型配方如下：

- **周期切换联动（日/周/月）**：用 `SegmentedControl`（`value` + `options` + `onChange({ value })`，可加 `block={true}`）驱动 `useState`；把各周期明细放在以周期为键的数据对象里，指标卡（总支出 = `items.reduce`、笔数 = `items.length`、笔均、环比）、明细列表与 `Chart` 全部由当前周期明细派生，避免写死汇总值。
- **两列两端对齐账单**：每行一个 `<Row justify="between" align="center">`，左侧名称、右侧金额（`weight="semibold"`），末尾加合计行；不要在行内用 Tab 或空格对齐。
- **手机宽度商品卡**：外层 `<Stack align="center">` 内嵌 `<Box width={360} direction="col" gap={10}>` 约束宽度；图片用 `Image`（`aspectRatio`、`radius`、`fit`），操作按钮放在 `<Box direction="row" wrap={true} gap={8}>` 中，窄屏自动换行；图片先用 `web_search(include_images: true)` 取真实 URL。
- **多选标签逐个取消并计数**：`TAGS` 常量 + `useState(TAGS)`，`Pressable` 带 `selected={selected.includes(tag)}` 和 `padding` / `radius` 做胶囊按钮，点击切换数组；上方实时显示 `selected.length` 与已选列表，附「全部取消」按钮和空态提示。也可用 `CheckBoxGroup` 的 `variant="chips"`（`onChange({ values })`）。
- **分区讲解（首屏一条事实）**：按分区拆成多个独立围栏块，首块只放标题 + 一条核心事实卡片；后续每块自带少量数据与 `Block()`，用 `Button` / `Pressable` 做部件切换或 `Table` / `Card` 列表展示，块之间用正文隔开。
- **单选与多选方案卡**：单选用 `useState` 存单个方案名，遍历方案数组渲染 `Pressable(selected={on}, padding, radius)`，卡内展示说明、价格与「已选中」标记；多选存已选名称数组，点击增删，顶部显示 `已选 N 项` 与组合文本。两种方案可拆成两个独立围栏块。
- **三列指标卡带迷你趋势图**：`<Grid columns={3} gap={8}>` 内每卡放标题、数值+单位、环比，再放 `<Sparkline type="area"|"bar"|"line" data={数字数组} size={64} />`；趋势数据为按时间顺序的纯数字数组。
- **带出处引用 + 图标副标题 + 可点击列表行**：`<Quote text="..." cite="..." />` 给出处；`<IconText icon={{ name: 'layers' }} iconVariant="soft" iconSize="sm" title="..." subtitle="..." bold={true} />` 做带图标副标题；每行用 `Pressable(selected={...})` 包 `Row` + `<Icon name={...} size="sm" />`，选中态联动下方详情卡。
- **同组数据多视图切换**：`const SALES = [{ "月份": "1月", "销量": 420 }, ...]`，`SegmentedControl` 切换 `view`，同一个 `data` 传给 `<Chart type={view === 'bar' ? 'horizontalBar' : 'line'} data={SALES} x="月份" series={["销量"]} />`；汇总指标（总数、峰值）从同一数组派生。
- **商品卡（图片+价格+查看按钮）**：`Image` + 标题 + 价格 + `<Button label={open ? '收起详情' : '查看'} onClick={() => setOpen(!open)} />`，点击后条件渲染详情文本；图片 URL 用 `web_search(include_images: true)` 获取真实直链（如 Pexels）。
- **多系列堆叠 + 单条占比对照**：同一份季度渠道数据先给 `<Chart type="bar" data={RAW} x="季度" series={["线上","门店","分销"]} stacked={true} />`；下方用 `SegmentedControl` 选季度，把该季度各渠道拆成 `[{ "渠道": ..., "销量": ... }]` 传给 `<Chart type="singleStackedBar" ... />`，再按合计算每行百分比。
- **阶段漏斗 + 多维雷达**：`<FunnelChart data={[{ "阶段": "曝光", "人数": 12000 }, ...]} categoryKey="阶段" dataKey="人数" orientation="horizontal" showPercentage={true} />`，数值须为纯数字且按阶段从大到小；`<RadarChart labels={[...]} series={[{ category: '方案A', values: [...] }]} onItemClick={...} />`，点选维度在下方卡片反馈。
- **星期 × 时段热力矩阵**：行对象以 `"时段": "12-14"` 为 `categoryKey`，其余键为星期、值为纯数字；`<HeatmapChart data={MATRIX} categoryKey="时段" rampMode="sequential" showCellLabels={true} legend={true} />`，下方由矩阵派生总客流与最高格。
- **近半年日历热图 + 可暂停实时曲线**：`CalendarHeatmap` 用 `range="6m"` 与 `{date: "YYYY-MM-DD", value}` 数组（可按日期确定性生成示例），派生活跃天数/累计/最高单日；`LiveChart` 用 `running={running}` 配一个 `Button` 切换暂停/继续，`onChange={(e) => ...}` 显示当前值。
- **散点相关性 + 径向占比**：`<Chart type="scatter" data={POINTS} x="投入" series={["销售额"]} z="订单量" onItemClick={...} />`，`z` 控制气泡大小，可在卡片内用 `reduce` 计算 Pearson r；`<Chart type="radial" data={SHARE} x="类别" series={["金额"]} format="currency" currency="¥" />` 配百分比明细行，点击项在下方反馈。

常用扩展组件签名速记：`Box(...)`；`Pressable(...)`；`Image(...)`；`Badge(...)`；`SegmentedControl(...)`；`Sparkline(...)`；`Quote(text?, cite?)`；`IconText(...)`；`Icon(name, size?, color?)`；`ListItem(...)`；`ListBlock(...)`；`FunnelChart(data, categoryKey, dataKey, orientation?, showPercentage?, height?)`；`RadarChart(labels, series, onItemClick?)`；`HeatmapChart(data, categoryKey, rampMode?, showCellLabels?, legend?, height?)`；`CalendarHeatmap(data, range?: "6m"|"12m", height?)`；`LiveChart(initialValues?, min?, max?, intervalMs?, maxPoints?, label?, unit?, height?, running?, onChange?)`。
