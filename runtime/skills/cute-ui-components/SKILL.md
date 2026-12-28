---
name: cute-ui-components
description: 目录、分组与逐组实测 cute-ui 智能界面组件（```cute-ui 围栏 + function Block()）。当用户问「智能界面有哪些组件」「帮我分组」「把这些组件全部展示/测试一下」，或需要用中文交互界面做看板、图表、表单、地图、小游戏时使用。内含当前正式目录 93 个组件的用途分组、参数契约、易错约束和实测演示套路，避免只给纯文字或渲染报错。
---

# cute-ui 组件目录与实测演示

## 1. 先取完整契约，再写界面

- **界面代码直接在正式回复里流式输出，不要在思考里打草稿**：思考只做简短规划，不要在思考中写完整或大段 cute-ui 代码；规划完立刻在正式回复中开始输出围栏，宿主随流式逐块渲染。
- 不要为了验证智能界面代码而运行脚本或 Python，直接输出 ```cute-ui 围栏即可，编译与诊断由宿主负责。
- `get_ui_components` 无参返回扩展组件索引（名称 + 简要参数），**不含核心 18 个**；核心组件契约在系统提示词里。
- 用 `get_ui_components({ names: [...] })` 一次批量取齐本块要用到的全部组件完整签名；一次超过约 40 条会被截断（提示「命中过多，只显示前 40 条」），分组实测时按块分批查。
- `query` / `category` 可用于模糊查找；查不到时用核心组件或现有扩展组件拼装，不要臆造组件名。

## 2. 组件总览：正式目录 93 个

核心常驻 18 个：`Stack Row Grid Card Text Heading Button Input Textarea Select Slider Switch Checkbox MetricCard Table Tabs Chart Form`。
扩展 75 个，按索引分为 11 组：

| 扩展组 | 数量 | 组件 |
| --- | --- | --- |
| 表单与交互 | 10 | FormControl, RadioGroup, CheckBoxGroup, DatePicker, Accordion, Steps, Modal, EditableTable, Callout, Separator |
| 列表与卡片 | 5 | Pressable, Carousel, Popover, List, CardGrid |
| 宿主能力 | 4 | Map, HtmlView, Timer, Celebration |
| 图形与画布 | 7 | Canvas, DrawingBoard, Dots, Motion, PointCloud, Model3D, GraphView |
| 数据与实时 | 2 | LiveChart, VirtualTable |
| 输入与编辑 | 8 | ColorPicker, DateRangePicker, Rating, FileUpload, CodeEditor, RichTextEditor, DragSortList, KanbanBoard |
| 媒体增强 | 4 | AudioWaveform, VideoChapters, ImageAnnotation, ImageCompare |
| 结构与导航 | 3 | TreeView, TimelineView, DiffView |
| 布局与内容 | 23 | Box, Svg, G, Flashcard, Markdown, Spacer, Badge, Link, Circle, Ellipse, Rect, Line, Path, Polyline, Polygon, SvgText, Icon, SearchImage, Math, YouTube, HeatmapChart, FunnelChart, CalendarHeatmap, Sparkline |
| 内容与数据展示 | 4 | ImageText, ImageGallery, CodeBlock, RadarChart |
| 反馈与状态 | 4 | Progress, EmptyState, Alert, Avatar |

对外回答「一共有哪些」时，按核心常驻 18 + 扩展 75 = 93 给结论。
注意：`Buttons`、`IconButton`、`Col`、`Wizard`、`SearchImage`、`Chips`、`OptionCards`、`SwitchGroup`、独立图表名（`BarChart` 等）与 Mini 三件套已下架为历史回放别名，新界面不要使用，分别用 Box/Row、Button(icon)、Box direction="col"、Steps、SearchImage、RadioGroup/CheckBoxGroup variant、Chart type、Sparkline type。Title/Caption/Label/TextContent/BoldText/CardHeader/InlineHeader/SegmentedControl/Image/TagBlock/EntityList 同样已下架为别名，分别用 Heading/Text/RadioGroup(list)/SearchImage/Badge 一排/Table 两列。ListItem/ListBlock/Quote/IconText/MetricIndicator 亦已下架为别名，分别用 List（items 带 actionLabel 触发 onAction）、Callout variant="quote"、ImageText icon、MetricCard。`Divider`、`MarkDownRenderer`、`Code`、`TextCallout`、`Tag`、`MapMarker` 等同样只是别名。

## 3. 硬性约束与易错点（含已实测的渲染坑）

- **Button 文字放子节点，不要传 `label`**：核心签名 `Button(variant?, color?, size?, disabled?)` 没有 `label`。传 `label="再加 1 张"` 时宿主不渲染文字，按钮塌成约 50×50 的实心深色圆（截图实测 `#1D1D1F`、内部零文字像素）。正确写法 `<Button onClick={...}>再加 1 张</Button>`。图标按钮用 `Button` 的 `icon` + `label`（无障碍名）。
- **SearchImage 必须传真实 URL**：先用 `web_search(include_images: true)` 拿真实直链再传 `src`，不要编造 URL、不要传搜索关键词。
- **数据键与数值**：`Chart`、`HeatmapChart`、`FunnelChart` 的数据对象键必须全部双引号包裹（中文键尤其），值必须是纯数字，单位写进系列名或用 `format`。`x` / `series` 必须与键逐字一致，省略 `series` 可自动取所有数字键。
- **键值数据**：用两列 `Table`（columns + rows 二维数组）。
- **枚举**：`Badge` color 仅 `neutral|info|success|warning|danger|purple|pink`；`Callout` variant 仅 `neutral|info|warning|success|danger|quote`（quote 引用原文，cite 标出处）；`ImageText` 给 `icon={{name, category?}}` 显示图标徽标（iconVariant 另有 `inverted|filled|soft`），给 `src` 显示图片；`MetricCard` 的 `trend` 是 `{direction:"up"|"down", value:number}`。
- **步骤序号**：`Steps` 的 `current` 从 **1** 开始。
- **SVG 家族**：分组必须大写 `<G>`，不能写 `<g>`；所有几何坐标、`strokeWidth`、`opacity`、`size` 必须是数字表达式（`<Circle cx={50} ...>`），不要写字符串。
- **图表结构区分**：统一用 `Chart(type, data, x?, series?, z?, format?, currency?, stacked?, height?)`，type 取 bar/line/area/horizontalBar/singleStackedBar/radial/pie/donut/scatter，data 为行对象数组；迷你图用 `Sparkline(type, data)` 纯数字数组；`RadarChart` 用 `labels` + `series=[{category, values}]`；`HeatmapChart` 用 `categoryKey` 指定列标签；`FunnelChart` 用 `categoryKey` + `dataKey`；`CalendarHeatmap` 用 `{date:"YYYY-MM-DD", value}` 数组，未列出日期按 0。
- **媒体**：`ImageText`/`ImageTextLarge` 与 `Image`/`ImageGallery`/`ImageAnnotation`/`ImageCompare` 的 `src`/`before`/`after` 必须是真实图片 URL；`YouTube` 传已知存在的视频 ID。音频视频可用 MDN CC0 示例 `https://interactive-examples.mdn.mozilla.net/media/cc0-audio/t-rex-roar.mp3` 与 `.../cc0-videos/flower.mp4`。
- **宿主能力**：`Map` 的 `markers` 数组负责实际渲染，`Celebration` 在 `when` 由 false→true 时触发；`HtmlView` 是隔离沙箱，不能访问宿主页面与网络接口；`FileUpload` 只在宿主本地预览并回传 `{files:[{name,size,type}]}`，不上传服务器；`CodeEditor` 不自动执行代码。
- **回调形状速查**：`RadioGroup` 单选 `onChange({value})`；`CheckBoxGroup` 多选 `onChange({values})`；`EditableTable` `onChange({rows})`；`DateRangePicker` `onChange({start,end})`；`RichTextEditor` `onChange({html})`；`DragSortList` `onChange({items})`；`KanbanBoard` `onChange({columns})`；`DrawingBoard` `onChange({strokes})`；`ImageAnnotation` `onChange({annotations})`；`ImageCompare` `onChange({value})`；`Timer` `onChange({seconds})`；`List`（带 actionLabel 的行）/`CardGrid` `onAction({id,index})`；`TreeView`/`GraphView`/`Map` `onSelect`；`TimelineView` `onItemClick({id,event})`；`VideoChapters` `onChapterChange({index,time})`。
- **围栏语法**：不写 import/export，不用 useEffect/定时器/fetch/window/document；JSX 属性拼接用 `{}`；中文文本用单引号且内部引用用「」；列表逐项写 JSX 并给稳定 key，避免最后一次性 map 全部卡片。所有回调日志用 `useState` 放在每块顶部卡片里。

## 4. 逐组实测演示套路

用户要求「把这一组/这些组件全部展示、全方位测试一下」时：

1. 先 `get_ui_components({ names: [...] })` 批量核对签名与事件形状；超过 40 个时分批查。
2. 按 6～9 个组件一块拆成多个独立 ```cute-ui 围栏块（一条消息最多 8 块），每块开头先写数据常量，紧接着 `function Block()`；Block 内先声明 useState/派生变量再 return，首屏先给标题和一张带实时日志的反馈卡片。
3. 每个组件上方加 `<Text size="xs" weight="semibold">` 编号与名称标注，并在块标题写明本块覆盖数量（如「A1. 表单与输入扩展（1/3 · 9 个）」），方便核对覆盖度，遗漏任何一个都不算完成。
4. 有 `onItemClick` / `onAction` / `onSelect` / `onChange` / `onChapterChange` 的组件全部接上真实回调，写进顶部 `useState` 日志条；可切换组件（Tabs、SegmentedControl、Slider、Celebration、HtmlView、Model3D、ImageCompare）做到可见状态联动。
5. 用真实但中性的示例数据（课程、作业、分数等），图表数据用纯数字；图片先用 `web_search(include_images: true)` 取 Pexels 等真实直链；小游戏用 `HtmlView` 内嵌 HTML + 触控按钮与键盘双通道，并带开始/重置与实时分数。
6. 最后在围栏之外用一句话交代覆盖范围与关键约束，不重贴大段代码或组件清单。

## 5. 分组与目录类问题

被问「一共有哪些组件」或「帮我分个组」时，直接按第 2 节给结论（104 个 = 核心 18 + 扩展 86），并用 ```cute-ui 输出可筛选速查界面：数据常量放围栏开头，Block 内用 `useState` 管理筛选词，每组一块独立围栏、块内 `Table` 列出组件与用途；输入筛选无结果时给明确的空态提示。

被问「计算上图灵完备吗」时，区分两层：`Block()` 里是完整 JS（循环/递归/条件/useState/useInterval），计算能力等价通用计算，只受沙箱资源限制；界面上只用现成组件是有限组合，配合 `HtmlView`/`Canvas`/`Svg` 三块空白底板才接近无上限，且 HtmlView 不能联网、不能碰宿主页面或存盘。

## 6. 高频界面配方（用户常见短需求）

- **周期切换联动（日/周/月）**：用 `SegmentedControl`（`value` + `options` + `onChange({ value })`，可加 `block={true}`）驱动 `useState`；把各周期明细放在以周期为键的数据对象里，指标卡、明细列表与 `Chart` 全部由当前周期明细派生。
- **两列两端对齐账单**：每行一个 `<Row justify="between" align="center">`，左侧名称、右侧金额（`weight="semibold"`），末尾加合计行；不要用 Tab 或空格对齐。
- **手机宽度商品卡**：外层 `<Stack align="center">` 内嵌 `<Box width={360} direction="col" gap={10}>` 约束宽度；操作按钮放在 `<Box direction="row" wrap={true} gap={8}>` 中，窄屏自动换行；图片用 `web_search(include_images: true)` 取真实 URL。
- **多选标签逐个取消并计数**：`TAGS` 常量 + `useState(TAGS)`，`Pressable` 带 `selected={selected.includes(tag)}` 和 `padding` / `radius` 做胶囊按钮，点击切换数组；上方实时显示已选数与列表，附「全部取消」按钮和空态提示。也可用 `CheckBoxGroup`（`onChange({ values })`）。
- **分区讲解（首屏一条事实）**：按分区拆成多个独立围栏块，首块只放标题 + 一条核心事实卡片；后续每块自带少量数据与 `Block()`，用 `Button` / `Pressable` 做部件切换或 `Table` / `Card` 列表展示，块之间用正文隔开。
- **单选与多选方案卡**：单选用 `useState` 存单个方案名，遍历方案数组渲染 `Pressable(selected={on}, padding, radius)`；多选存已选名称数组，点击增删，顶部显示已选数量与组合文本。两种方案可拆成两个独立围栏块。
- **三列指标卡带迷你趋势图**：`<Grid columns={3} gap={8}>` 内每卡放标题、数值+单位、环比，再放 `<Sparkline type="bar" data={[12,18,9]} size={64} />`（type 可换 line/area）。
- **带出处引用 + 图标副标题 + 可点击列表行**：`<Callout variant="quote" description="..." cite="..." />`；`<ImageText icon={{ name: 'layers' }} iconVariant="soft" iconSize="md" title="..." subtitle="..." bold={true} />`；每行用 `Pressable(selected={...})` 包 `Row` + `<Icon name={...} size="sm" />`，选中态联动下方详情卡。
- **按钮文字**：始终写子节点 `<Button onClick={...}>文字</Button>`，**绝不用 `label` 属性**（见第 3 节黑圆坑）。
- **同组数据多视图切换**：`const SALES = [{ "月份": "1月", "销量": 420 }, ...]`，`SegmentedControl` 切换 `view`，把同一 `data` 传给 `<Chart type={view === 'bar' ? 'horizontalBar' : 'line'} data={SALES} x="月份" series={["销量"]} />`；汇总指标从同一数组派生。
- **阶段漏斗 + 多维雷达**：`<FunnelChart data={[{ "阶段": "曝光", "人数": 12000 }, ...]} categoryKey="阶段" dataKey="人数" orientation="horizontal" showPercentage={true} />`（数值从大到小）；`<RadarChart labels={[...]} series={[{ category: '方案A', values: [...] }]} onItemClick={...} />`。
- **星期 × 时段热力矩阵**：行对象以 `"时段": "12-14"` 为 `categoryKey`，其余键为星期、值为纯数字；`<HeatmapChart data={MATRIX} categoryKey="时段" rampMode="sequential" showCellLabels={true} legend={true} />`，下方派生总客流与最高格。
- **近半年日历热图 + 可暂停实时曲线**：`CalendarHeatmap` 用 `range="6m"` 与 `{date: "YYYY-MM-DD", value}` 数组；`LiveChart` 用 `running={running}` 配 `Button` 切换暂停/继续，`onChange={(e) => ...}` 显示当前值。
- **散点相关性 + 径向占比**：散点用 `<Chart type="scatter" data={[{x:8,y:92,z:12,series:'A'}]} series={['A']} z="z" />`；径向用 `<Chart type="radial" data={[{category:'维度',value:92}]} x="category" series={["value"]} />` 配百分比明细行。
