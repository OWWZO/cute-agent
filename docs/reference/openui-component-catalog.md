# OpenUI 组件目录（自动生成）

由 `ui/src/generated/openui/spec.json` 生成；改库后重跑 `pnpm openui:build` 再生成。

## 分组

| 组 | 组件 |
| --- | --- |
| Layout | Stack, Tabs, TabItem, Accordion, AccordionItem, Steps, StepsItem, Carousel, Separator, Modal |
| Content | Card, CardHeader, TextContent, MarkDownRenderer, Callout, TextCallout, Image, ImageBlock, ImageGallery, CodeBlock, InlineHeader |
| Tables | Table, Col, EditableTable |
| Charts (2D) | BarChart, LineChart, AreaChart, RadarChart, HorizontalBarChart, Series |
| Charts (1D) | PieChart, RadialChart, SingleStackedBarChart |
| Charts (Scatter) | ScatterChart, ScatterSeries, Point |
| Forms | Form, FormControl, Label, Input, TextArea, Select, SelectItem, DatePicker, Slider, CheckBoxGroup, CheckBoxItem, RadioGroup, RadioItem, SwitchGroup, SwitchItem, Chips, ChipItem, OptionCards, OptionCard |
| Buttons | Button, Buttons, IconButton |
| Data Display | TagBlock, Tag, Icon, EntityList, ListBlock, ListItem |
| Cards | SnippetCardBlock, SnippetCardItem, OverviewCardBlock, OverviewCardItem, ContextCardBlock, ContextCardItem, CompositeCardBlock, CompositeCardItem, VisualCardBlock, VisualCardItem, Text, BoldText, IconText, ImageText, ImageTextLarge, MetricIndicatorInline, MetricIndicatorWithStrikethrough |
| Extended capabilities | Chart, HeatmapChart, FunnelChart, CalendarHeatmap, MiniBarChart, MiniLineChart, MiniAreaChart, Map, MapMarker, Svg, Circle, Ellipse, Rect, Line, Path, Polyline, Polygon, G, SvgText, HtmlView, YouTube, Flashcard, Celebration, Math, Popover, Timer, SearchImage, Pressable, SegmentedControl, Grid |

## 签名与说明

### Card

```
Card(children: (TextContent | MarkDownRenderer | CardHeader | Callout | TextCallout | CodeBlock | Image | ImageBlock | ImageGallery | Separator | HorizontalBarChart | RadarChart | PieChart | RadialChart | SingleStackedBarChart | ScatterChart | AreaChart | BarChart | LineChart | Table | TagBlock | Form | Buttons | IconButton | Steps | InlineHeader | EntityList | EditableTable | SnippetCardBlock | OverviewCardBlock | ContextCardBlock | CompositeCardBlock | VisualCardBlock | Tabs | Carousel | Stack)[], variant?: "card" | "sunk" | "clear", direction?: "row" | "column", gap?: "none" | "xs" | "s" | "m" | "l" | "xl" | "2xl", align?: "start" | "center" | "end" | "stretch" | "baseline", justify?: "start" | "center" | "end" | "between" | "around" | "evenly", wrap?: boolean)
```

Styled container. variant: "card" (default, elevated) | "sunk" (recessed) | "clear" (transparent). Always full width. Accepts all Stack flex params (default: direction "column"). Cards flex to share space in row/wrap layouts.

### CardHeader

```
CardHeader(title?: string, subtitle?: string)
```

Header with optional title and subtitle

### TextContent

```
TextContent(text: string, size?: "small" | "default" | "large" | "small-heavy" | "large-heavy")
```

Text block. Supports markdown. Optional size: "small" | "default" | "large" | "small-heavy" | "large-heavy".

### MarkDownRenderer

```
MarkDownRenderer(textMarkdown: string, variant?: "clear" | "card" | "sunk")
```

Renders markdown text with optional container variant

### Callout

```
Callout(variant: "info" | "warning" | "error" | "success" | "neutral", title: string, description: string, visible?: $binding<boolean>)
```

Callout banner. Optional visible is a reactive $boolean — auto-dismisses after 3s by setting $visible to false.

### TextCallout

```
TextCallout(variant?: "neutral" | "info" | "warning" | "success" | "danger", title?: string, description?: string)
```

Text callout with variant, title, and description

### Image

```
Image(alt: string, src?: string)
```

Image with alt text and optional URL

### ImageBlock

```
ImageBlock(src: string, alt?: string)
```

Image block with loading state

### ImageGallery

```
ImageGallery(images: {src: string, alt?: string, details?: string}[])
```

Gallery grid of images with modal preview

### CodeBlock

```
CodeBlock(language: string, codeString: string)
```

Syntax-highlighted code block

### InlineHeader

```
InlineHeader(heading: string, description?: string)
```

Compact section heading with an optional one-line description, for use inside cards.

### Table

```
Table(columns: Col[])
```

Data table — column-oriented. Each Col holds its own data array.

### Col

```
Col(label: string, data: any, type?: "string" | "number" | "action")
```

Column definition — holds label + data array

### EditableTable

```
EditableTable(name?: string, columns?: {type: "text" | "number" | "date-single" | "select" | "url", key?: string, header?: string, width?: number, options?: {value: string, label: string}[]}[], data?: {id: string, values: (string | number)[]}[])
```

Spreadsheet-like table whose cells the user can edit inline (text, number, url, date, select columns); edits are saved back as a form field

### BarChart

```
BarChart(labels: string[], series: Series[], variant?: "grouped" | "stacked", xLabel?: string, yLabel?: string, height?: number)
```

Vertical bars; use for comparing values across categories with one or more series

### LineChart

```
LineChart(labels: string[], series: Series[], variant?: "linear" | "natural" | "step", xLabel?: string, yLabel?: string, height?: number)
```

Lines over categories; use for trends and continuous data over time

### AreaChart

```
AreaChart(labels: string[], series: Series[], variant?: "linear" | "natural" | "step", xLabel?: string, yLabel?: string, height?: number)
```

Filled area under lines; use for cumulative totals or volume trends over time

### RadarChart

```
RadarChart(labels: string[], series: Series[])
```

Spider/web chart; use for comparing multiple variables across one or more entities

### HorizontalBarChart

```
HorizontalBarChart(labels: string[], series: Series[], variant?: "grouped" | "stacked", xLabel?: string, yLabel?: string)
```

Horizontal bars; prefer when category labels are long or for ranked lists

### Series

```
Series(category: string, values: number[])
```

One data series; use null for a missing value

### PieChart

```
PieChart(labels: string[], values: number[], variant?: "pie" | "donut", appearance?: "circular" | "semiCircular")
```

Circular slices; use plucked arrays: PieChart(data.categories, data.values)

### RadialChart

```
RadialChart(labels: string[], values: number[])
```

Radial bars; use plucked arrays: RadialChart(data.categories, data.values)

### SingleStackedBarChart

```
SingleStackedBarChart(labels: string[], values: number[])
```

Single horizontal stacked bar; use plucked arrays: SingleStackedBarChart(data.categories, data.values)

### ScatterChart

```
ScatterChart(datasets: ScatterSeries[], xLabel?: string, yLabel?: string)
```

X/Y scatter plot; use for correlations, distributions, and clustering

### ScatterSeries

```
ScatterSeries(name: string, points: Point[])
```

Named dataset

### Point

```
Point(x: number, y: number, z?: number)
```

Data point with numeric coordinates

### Form

```
Form(name: string, buttons: Buttons, fields?: FormControl[])
```

Form container with fields and explicit action buttons

### FormControl

```
FormControl(label: string, input: Input | TextArea | Select | DatePicker | Slider | CheckBoxGroup | RadioGroup | Chips | OptionCards, hint?: string)
```

Field with label, input component, and optional hint text

### Label

```
Label(text: string)
```

Text label

### Input

```
Input(name: string, placeholder?: string, type?: "text" | "email" | "password" | "number" | "url", rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<string>)
```

### TextArea

```
TextArea(name: string, placeholder?: string, rows?: number, rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<string>)
```

### Select

```
Select(name: string, items: SelectItem[], placeholder?: string, rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<string>, size?: "small" | "medium" | "large")
```

### SelectItem

```
SelectItem(value: string, label: string)
```

Option for Select

### DatePicker

```
DatePicker(name: string, mode?: "single" | "range", rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<any>)
```

### Slider

```
Slider(name: string, variant: "continuous" | "discrete", min: number, max: number, step?: number, defaultValue?: number[], label?: string, rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<number[]>)
```

Numeric slider input; supports continuous and discrete (stepped) variants

### CheckBoxGroup

```
CheckBoxGroup(name: string, items: CheckBoxItem[], rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<Record<string, boolean>>)
```

### CheckBoxItem

```
CheckBoxItem(label: string, description: string, name: string, defaultChecked?: boolean)
```

### RadioGroup

```
RadioGroup(name: string, items: RadioItem[], defaultValue?: string, rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, value?: $binding<string>)
```

### RadioItem

```
RadioItem(label: string, description: string, value: string)
```

### SwitchGroup

```
SwitchGroup(name: string, items: SwitchItem[], variant?: "clear" | "card" | "sunk", value?: $binding<Record<string, boolean>>)
```

Group of switch toggles

### SwitchItem

```
SwitchItem(label?: string, description?: string, name: string, defaultChecked?: boolean)
```

Individual switch toggle

### ChipItem

```
ChipItem(value: string, label: string, icon?: Icon, disabled?: boolean)
```

A single selectable chip inside a Chips group, with a value, label and optional icon.

### Chips

```
Chips(name: string, type?: "single" | "multiple", items?: ChipItem[], rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, defaultValue?: string | string[])
```

A form field of compact selectable chips for choosing one or many short options; the selection is stored under `name`.

### OptionCard

```
OptionCard(value: string, title: string, subtitle?: string, topContent?: Icon | Image, disabled?: boolean)
```

A single selectable card inside an OptionCards group, with a value, title, optional subtitle and an optional Icon or Image on top.

### OptionCards

```
OptionCards(name: string, type?: "single" | "multiple", items?: OptionCard[], rules?: {required?: boolean, email?: boolean, url?: boolean, numeric?: boolean, min?: number, max?: number, minLength?: number, maxLength?: number, pattern?: string}, defaultValue?: string | string[])
```

A form field of selectable cards (title, optional subtitle, optional icon or image) laid out in a responsive grid for choosing one or many options; the selection is stored under `name`.

### Button

```
Button(label: string, action?: ActionExpression, variant?: "primary" | "secondary" | "tertiary", type?: "normal" | "destructive", size?: "extra-small" | "small" | "medium" | "large")
```

Clickable button

### Buttons

```
Buttons(buttons: Button[], direction?: "row" | "column")
```

Group of Button components. direction: "row" (default) | "column".

### IconButton

```
IconButton(name: string, icon: Icon, action?: ActionExpression, variant?: "primary" | "secondary" | "tertiary", size?: "extra-small" | "small" | "medium" | "large", shape?: "square" | "circle")
```

Icon-only button. name is the accessible label and the action label; icon is an Icon; action fires on click.

### Stack

```
Stack(children: any[], direction?: "row" | "column", gap?: "none" | "xs" | "s" | "m" | "l" | "xl" | "2xl", align?: "start" | "center" | "end" | "stretch" | "baseline", justify?: "start" | "center" | "end" | "between" | "around" | "evenly", wrap?: boolean)
```

Flex container. direction: "row"|"column" (default "column"). gap: "none"|"xs"|"s"|"m"|"l"|"xl"|"2xl" (default "m"). align: "start"|"center"|"end"|"stretch"|"baseline". justify: "start"|"center"|"end"|"between"|"around"|"evenly".

### Tabs

```
Tabs(items: TabItem[])
```

Tabbed container

### TabItem

```
TabItem(value: string, trigger: string, content: (TextContent | MarkDownRenderer | CardHeader | Callout | TextCallout | CodeBlock | Image | ImageBlock | ImageGallery | Separator | HorizontalBarChart | RadarChart | PieChart | RadialChart | SingleStackedBarChart | ScatterChart | AreaChart | BarChart | LineChart | Table | TagBlock | Form | Buttons | IconButton | Steps | InlineHeader | EntityList | EditableTable | SnippetCardBlock | OverviewCardBlock | ContextCardBlock | CompositeCardBlock | VisualCardBlock)[])
```

value is unique id, trigger is tab label, content is array of components

### Accordion

```
Accordion(items: AccordionItem[])
```

Collapsible sections

### AccordionItem

```
AccordionItem(value: string, trigger: string, content: (TextContent | MarkDownRenderer | CardHeader | Callout | TextCallout | CodeBlock | Image | ImageBlock | ImageGallery | Separator | HorizontalBarChart | RadarChart | PieChart | RadialChart | SingleStackedBarChart | ScatterChart | AreaChart | BarChart | LineChart | Table | TagBlock | Form | Buttons | IconButton | Steps | InlineHeader | EntityList | EditableTable | SnippetCardBlock | OverviewCardBlock | ContextCardBlock | CompositeCardBlock | VisualCardBlock)[])
```

value is unique id, trigger is section title

### Steps

```
Steps(items: StepsItem[])
```

Step-by-step guide

### StepsItem

```
StepsItem(title: string, details: string)
```

title and details text for one step

### Carousel

```
Carousel(children: (TextContent | MarkDownRenderer | CardHeader | Callout | TextCallout | CodeBlock | Image | ImageBlock | ImageGallery | Separator | HorizontalBarChart | RadarChart | PieChart | RadialChart | SingleStackedBarChart | ScatterChart | AreaChart | BarChart | LineChart | Table | TagBlock | Form | Buttons | IconButton | Steps | InlineHeader | EntityList | EditableTable | SnippetCardBlock | OverviewCardBlock | ContextCardBlock | CompositeCardBlock | VisualCardBlock)[][], variant?: "card" | "sunk")
```

Horizontal scrollable carousel

### Separator

```
Separator(orientation?: "horizontal" | "vertical", decorative?: boolean)
```

Visual divider between content sections

### TagBlock

```
TagBlock(tags: string[], size?: "sm" | "md" | "lg")
```

tags is an array of strings; optional size sm | md | lg

### Tag

```
Tag(text: string, icon?: Icon, size?: "sm" | "md" | "lg", variant?: "neutral" | "info" | "success" | "warning" | "danger")
```

Styled tag/badge with optional Icon and variant

### Icon

```
Icon(name: string, category?: string)
```

A lucide icon by kebab-case name (e.g. 'circle-check'). Optional category picks a topical fallback when the name doesn't resolve.

### EntityList

```
EntityList(rows?: {left: string, right: string, rightVariant?: "text" | "number"}[], size?: "small" | "default", header?: {left: string, right: string, rightVariant?: "text" | "number"}, footer?: {left: string, right: string, rightVariant?: "text" | "number"})
```

Two-column key/value rows (left label, right value). size 'default' supports optional header and footer rows; rightVariant 'number' uses tabular numbers.

### ListBlock

```
ListBlock(items: ListItem[], variant?: "number" | "image", size?: "default" | "small")
```

A list of items with number or image indicators. Each item can optionally have an action. size small renders a compact list.

### ListItem

```
ListItem(title: string, subtitle?: string, image?: {src: string, alt: string}, actionLabel?: string, action?: ActionExpression)
```

Item in a ListBlock — displays a title with an optional subtitle and image. When action is provided, the item becomes clickable.

### Text

```
Text(variant?: "text" | "number", value: string, subtext?: string, subtextVariant?: "text" | "number" | "metric", size?: "xs" | "sm" | "md" | "lg")
```

Plain text line with optional subtext. variant 'number' uses tabular number styling; subtextVariant 'metric' colors a leading +/- subtext green/red.

### BoldText

```
BoldText(variant?: "text" | "number", value: string, subtext?: string, subtextVariant?: "text" | "number" | "metric", size?: "xs" | "sm" | "md" | "lg")
```

Emphasized (bold) text line with optional subtext. variant 'number' uses tabular number styling; subtextVariant 'metric' colors a leading +/- subtext green/red.

### IconText

```
IconText(icon: Icon, iconVariant?: "neutral" | "info" | "success" | "warning" | "danger" | "inverted" | "filled" | "soft", iconSize?: "xs" | "s" | "m" | "l" | "xl" | "sm" | "md" | "lg", title: string, subtitle?: string, bold?: boolean, layout?: "horizontal" | "vertical")
```

An icon badge with a title and optional subtitle, laid out horizontally or vertically. iconVariant sets the badge color.

### ImageText

```
ImageText(src: string, alt?: string, title: string, subtitle?: string, bold?: boolean, layout?: "horizontal" | "vertical", imageSize?: number)
```

A small square image (thumbnail/avatar) with a title and optional subtitle. src must be a real image URL.

### ImageTextLarge

```
ImageTextLarge(src: string, alt?: string, title: string, subtitle?: string, bold?: boolean)
```

A full-width banner image above a bold title and optional subtitle. src must be a real image URL.

### MetricIndicatorInline

```
MetricIndicatorInline(value: string, subtext?: string, trend?: {direction: "up" | "down", value: number})
```

Headline metric value with an optional +/- percentage trend and subtext, all on one line.

### MetricIndicatorWithStrikethrough

```
MetricIndicatorWithStrikethrough(value: string, subtext?: string, previousValue?: string, trend?: {direction: "up" | "down", value: number})
```

Headline metric value with an optional struck-through previousValue, a +/- percentage trend, and subtext below.

### SnippetCardItem

```
SnippetCardItem(id?: string, lhs: IconText | ImageText, rhs?: Text | BoldText)
```

One row-style snippet card: a label on the left (IconText or ImageText) and an optional value on the right (Text or BoldText).

### SnippetCardBlock

```
SnippetCardBlock(items: SnippetCardItem[], layout?: "grid", responsive?: boolean, action?: ActionExpression, gap?: number | string)
```

A responsive grid of compact label/value cards (2 per row) for showing several short facts side by side; optionally clickable with a shared action.

### OverviewCardItem

```
OverviewCardItem(id?: string, top: IconText | ImageText | Text, bottom?: MetricIndicatorInline)
```

One overview card: a heading slot at the top (IconText, ImageText or Text) and an optional MetricIndicatorInline at the bottom.

### OverviewCardBlock

```
OverviewCardBlock(items: OverviewCardItem[], layout?: "grid" | "carousel", responsive?: boolean, action?: ActionExpression, gap?: number | string)
```

A grid or horizontal carousel of compact overview cards, each with a heading (icon/image/text) on top and an inline metric below; optionally clickable with a shared action.

### ContextCardItem

```
ContextCardItem(id?: string, title: string | Tag, body?: string, bgColor?: "gray", bgImageSrc?: string, bgImageAlt?: string)
```

A single card inside a ContextCardBlock: a title (plain string or Tag), an optional markdown body, and an optional gray tint or background image.

### ContextCardBlock

```
ContextCardBlock(items: ContextCardItem[], layout?: "grid" | "carousel", responsive?: boolean, action?: ActionExpression, gap?: number | string)
```

A grid or carousel of compact tinted context cards (title or tag plus a short bold body); an optional action makes every card clickable.

### CompositeCardItem

```
CompositeCardItem(id?: string, header?: IconText | ImageText | ImageTextLarge | Text | Image, body?: (Text | BoldText | MetricIndicatorInline | IconText | Image | AreaChart | BarChart | LineChart | ListBlock | TagBlock | EntityList)[], footer?: {price?: BoldText | MetricIndicatorWithStrikethrough, button?: Button})
```

A single card inside a CompositeCardBlock: an optional header (icon/image/text), a stack of body elements (text, metrics, charts, lists, tags), and an optional price/button footer.

### CompositeCardBlock

```
CompositeCardBlock(items: CompositeCardItem[], layout?: "grid" | "carousel", responsive?: boolean, action?: ActionExpression, gap?: number | string)
```

A two-per-row grid or carousel of rich cards, each with an optional header, stacked body content (text, metrics, charts, lists, tags) and a price/button footer; an optional action makes every card clickable.

### VisualCardItem

```
VisualCardItem(body: BoldText, id?: string, bgImageSrc?: string, tag?: Tag, bgImageAlt?: string)
```

A single photo-first card inside a VisualCardBlock: a BoldText body panel, an optional Tag, and a background image (bgImageSrc must be a real URL; bgImageAlt is its alt text).

### VisualCardBlock

```
VisualCardBlock(items: VisualCardItem[], layout?: "grid" | "carousel", responsive?: boolean, action?: ActionExpression, gap?: number | string)
```

A grid or carousel of photo-first cards: a full-bleed background image with a tag on top and a bold text panel at the bottom; an optional action makes every card clickable.

### Modal

```
Modal(title: string, open?: $binding<boolean>, children: (TextContent | MarkDownRenderer | CardHeader | Callout | TextCallout | CodeBlock | Image | ImageBlock | ImageGallery | Separator | HorizontalBarChart | RadarChart | PieChart | RadialChart | SingleStackedBarChart | ScatterChart | AreaChart | BarChart | LineChart | Table | TagBlock | Form | Buttons | IconButton | Steps | InlineHeader | EntityList | EditableTable | SnippetCardBlock | OverviewCardBlock | ContextCardBlock | CompositeCardBlock | VisualCardBlock)[], size?: "sm" | "md" | "lg")
```

Modal dialog. open is a reactive $boolean binding — set to true to open, X/Escape/backdrop auto-closes. Put Form with buttons inside children.

### Chart

```
Chart(type: "bar" | "line" | "area" | "pie" | "donut" | "scatter", data: Record<string, string | number>[], x?: string, series?: string[], format?: "number" | "currency" | "percent", currency?: string, stacked?: boolean, height?: number)
```

Data rows; every object key MUST be wrapped in double quotes, especially keys containing Chinese, digits, spaces or punctuation, e.g. [{"年": 2016, "出生率(‰)": 12.95}]. Unquoted non-ASCII keys are silently discarded. Every value MUST be a bare number (never "1,234", "45%" or "12.4万" — put units in the series name or pass format:"currency"/"percent" for display). x and series must copy the data keys character for character, or omit series to auto-use every number key (recommended). percent values are like 45; currency is a code like "EUR".

### HeatmapChart

```
HeatmapChart(data: Record<string, string | number>[], categoryKey: string, rampMode?: "sequential" | "diverging", showCellLabels?: boolean, legend?: boolean, height?: number)
```

Grid of values: categoryKey names the COLUMN label, every other key becomes a ROW. Use for hour×day, region×month or any matrix. Every object key MUST be wrapped in double quotes, especially Chinese keys. Every value MUST be a bare number (never "1,234" or "45%").

### FunnelChart

```
FunnelChart(data: Record<string, string | number>[], categoryKey: string, dataKey: string, orientation?: "horizontal" | "vertical", showPercentage?: boolean, height?: number)
```

Funnel stages, widest first: categoryKey is the stage name, dataKey the count. Every object key MUST be wrapped in double quotes, especially Chinese keys. Every value MUST be a bare number (never "1,234" or "45%").

### CalendarHeatmap

```
CalendarHeatmap(data: {date: string, value: string | number | any}[], range?: "6m" | "12m", height?: number)
```

GitHub-style activity calendar. data is one {date: "YYYY-MM-DD", value} per day; days not listed count as 0.

### MiniBarChart

```
MiniBarChart(data: (string | number | any | {value: string | number | any, label?: string})[], size?: number)
```

Tiny bar chart for a KPI card. data is a plain array of numbers in order, e.g. [12, 18, 9].

### MiniLineChart

```
MiniLineChart(data: (string | number | any | {value: string | number | any, label?: string})[], size?: number, variant?: "linear" | "natural" | "step")
```

Tiny trend line for a KPI card. data is a plain array of numbers in order, e.g. [12, 18, 9].

### MiniAreaChart

```
MiniAreaChart(data: (string | number | any | {value: string | number | any, label?: string})[], size?: number, variant?: "linear" | "natural" | "step")
```

Tiny filled trend for a KPI card. data is a plain array of numbers in order, e.g. [12, 18, 9].

### Map

```
Map(markers: MapMarker[], route?: boolean, selected?: $binding<string>, height?: number)
```

Street map fitted to its markers. route draws the road path in marker order; selected holds the clicked marker's label.

### MapMarker

```
MapMarker(label: string, lat: number, lng: number, category?: string, icon?: string)
```

A place on a Map; icon is one emoji, else the pin shows its number.

### Svg

```
Svg(children: Node[], viewBox: string, width?: Length, height?: Length)
```

A drawing for steps, parts, mechanisms, diagrams and layouts. Scales to its width; its shapes take expressions, so state can move them.

### Circle

```
Circle(cx: number, cy: number, r: number, fill?: Color, stroke?: Color, strokeWidth?: number, opacity?: number)
```

### Ellipse

```
Ellipse(cx: number, cy: number, rx: number, ry: number, fill?: Color, stroke?: Color, strokeWidth?: number, opacity?: number)
```

### Rect

```
Rect(x: number, y: number, width: number, height: number, fill?: Color, stroke?: Color, strokeWidth?: number, opacity?: number, rx?: number)
```

### Line

```
Line(x1: number, y1: number, x2: number, y2: number, stroke?: Color, strokeWidth?: number, opacity?: number)
```

### Path

```
Path(d: string, fill?: Color, stroke?: Color, strokeWidth?: number, opacity?: number)
```

### Polyline

```
Polyline(points: string, stroke?: Color, strokeWidth?: number, fill?: Color, opacity?: number)
```

points like "0,0 10,5 20,0".

### Polygon

```
Polygon(points: string, fill?: Color, stroke?: Color, strokeWidth?: number, opacity?: number)
```

### G

```
G(children: Node[], transform?: string, opacity?: number)
```

Group; transform like "rotate(30 50 50)" or "translate(10 0)".

### SvgText

```
SvgText(text: string, x: number, y: number, size?: number, fill?: Color, anchor?: "start" | "middle" | "end", weight?: "normal" | "medium" | "semibold")
```

### HtmlView

```
HtmlView(html: string, height?: number, title?: string)
```

Sandboxed HTML page with inline JS, for games and canvas. No network except script CDNs. Fits its content unless height is set.

### YouTube

```
YouTube(video: string, title?: string)
```

Embedded YouTube video by id or URL. Only a video you know exists.

### Flashcard

```
Flashcard(front: string | Node[], back: string | Node[], hint?: string)
```

Card that flips between front and back when tapped. Put several in a Carousel or Grid.

### Celebration

```
Celebration(when: boolean)
```

Bursts confetti when its condition turns true, e.g. Celebration($score == 5) at the end of a quiz.

### Math

```
Math(tex: string, inline?: boolean)
```

LaTeX formula, e.g. Math("E = mc^2"); inline true to sit in a Text list.

### Popover

```
Popover(trigger: string | Node[], content: string | Node[])
```

Shows content in a small panel when the trigger is clicked: a definition, a source, details behind an Icon("info", "sm").

### Timer

```
Timer(seconds: $binding<number>, label?: string)
```

Countdown with start, pause and reset. It counts the bound seconds down to 0, so other statements can react, e.g. $left == 0.

### SearchImage

```
SearchImage(query: string, aspectRatio?: number, radius?: Radius, fit?: "cover" | "contain")
```

A real photo the app finds for query; it needs no URL and no tool. Name the exact thing in 2 to 4 words: "Belém Tower Lisbon", "iPhone 17", "pastel de nata". Use one for every place, dish, product or thing with a look.

### Pressable

```
Pressable(children: Node[], action?: ActionExpression, selected?: boolean, padding?: number, background?: Color, radius?: Radius)
```

Makes any content clickable, such as a tile or a swatch.

### SegmentedControl

```
SegmentedControl(value: $binding<string>, options: (string | {value: string, label: string})[], block?: boolean)
```

2 to 4 short choices in a row.

### Grid

```
Grid(children: Node[], columns?: number, minChildWidth?: number, gap?: number)
```

Equal columns (default 2). With minChildWidth (px), columns drop on narrow screens.
