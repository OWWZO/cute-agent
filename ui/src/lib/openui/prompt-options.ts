import type { PromptOptions } from "@openuidev/react-lang";
import { demoToolSpecs } from "./demo-data";

/**
 * Prompt options that teach the model to answer with working tools: the page
 * holds its inputs and lists in $variables and computes with @functions, so
 * it works without sending anything back to the assistant.
 *
 * 组件名以官方 GenUI 库为准（Stack / Card / CardHeader / TextContent / Tag / Form ...），
 * 官方没有的能力（SearchImage / Chart / Svg / Map / Grid / Pressable ...）来自扩展组。
 */

export const exampleShoppingList = `root = Stack([head, guests, items, copy], "column", "m")
$guests = 4
$got = []
head = CardHeader("Pasta night for " + @Plural($guests, "guest"), "Change the number and every amount follows.")
guests = Stack([IconButton("Fewer", Icon("minus"), @Set($guests, @Clamp($guests - 1, 1, 20))), TextContent($guests + "", "large-heavy"), IconButton("More", Icon("plus"), @Set($guests, @Clamp($guests + 1, 1, 20)))], "row", "s", "center")
amounts = @Each(base, "i", {"name": i.name, "qty": @Round(i.qty * $guests / 4) + i.unit})
items = Stack(@Each(amounts, "a", Pressable([Stack([Icon(@Includes($got, a.name) ? "circle-check" : "circle", "sm"), TextContent(a.qty + " " + a.name)], "row", "s")], @Set($got, @Toggle($got, a.name)), @Includes($got, a.name))), "column", "xs")
copy = Button("Copy list", @CopyToClipboard(@Join(@Each(amounts, "a", a.qty + " " + a.name), "\\n")), "secondary", "normal", "small")
base = [{"name": "spaghetti", "qty": 400, "unit": " g"}, {"name": "tomatoes", "qty": 6, "unit": ""}, {"name": "parmesan", "qty": 80, "unit": " g"}]`;

export const exampleTrip = `root = Stack([head, photos, facts, days, prefs], "column", "l")
$pace = "relaxed"
head = CardHeader("Three days in Lisbon", "Hills, tiled facades and the Tagus: start in Alfama, give a day to Belém, then take the train to Sintra.")
photos = Grid([SearchImage("Alfama Lisbon", 1.2), SearchImage("Belém Tower", 1.2), SearchImage("Pena Palace", 1.2)], 3, 140, 2)
facts = Stack([Tag("Best in April to June"), Tag("Tram 28", null, "md", "info"), Tag("About €120 a day", null, "md", "success")], "row", "xs", "start", "start", true)
days = Stack(@Each(plan, "d", Card([Stack([SearchImage(d.place, 1), Stack([TextContent("Day " + d.day + " · " + d.title, "small-heavy"), TextContent(d.text, "small")], "column", "xs")], "row", "m", "start")])), "column", "s")
prefs = Card([CardHeader("Make it yours"), Form("trip", Buttons([Button("Plan my trip", @ToAssistant("Tailor my Lisbon trip"))]), [FormControl("Pace", RadioGroup("pace", [RadioItem("Relaxed", "Two sights a day", "relaxed"), RadioItem("Packed", "See everything", "packed")], "relaxed"))])], "sunk")
plan = [{"day": 1, "title": "Alfama", "place": "São Jorge Castle", "text": "Climb to the castle, then lunch on grilled sardines."}, {"day": 2, "title": "Belém", "place": "Jerónimos Monastery", "text": "The monastery, the tower and pastéis de Belém."}, {"day": 3, "title": "Sintra", "place": "Pena Palace", "text": "Train from Rossio; book the palace for 9 AM."}]`;

export const exampleSteps = `root = Stack([head, guide, viewer], "column", "m")
$step = 0
head = CardHeader("Build a small bookcase", "Four steps and about 30 minutes. You need the Allen key from the box and a hammer.")
steps = [{"title": "Lay out the parts", "text": "Two sides, the top, one shelf and the bottom. Tap the 12 wooden dowels into the holes on the sides."}, {"title": "Fix the boards to one side", "text": "Push the top, shelf and bottom onto one side's dowels, then turn each cam lock clockwise until it pulls tight."}, {"title": "Add the other side", "text": "Fit the second side onto the free dowels and tighten its cam locks the same way."}, {"title": "Nail on the back", "text": "Lay it face down, check the corners are square, then nail the back panel about every 10 cm."}]
guide = Steps(@Each(steps, "s", StepsItem(s.title, s.text)))
viewer = Card([Stack([Tag("Step " + ($step + 1) + " of 4", null, "sm", "info"), Separator(), TextContent(@Percent($step + 1, 4) + "% done", "small")], "row", "s", "center", "between"), Svg([Rect(16, 20, 22, 120, "surface", "ink", 2), Rect(48, 20, 22, 120, "surface", "ink", 2), Rect(100, 28, 120, 16, "surface", "ink", 2), Rect(100, 68, 120, 16, "surface", "ink", 2), Rect(100, 108, 120, 16, "surface", "ink", 2), SvgText("Sides", 43, 154, 11, "muted", "middle"), SvgText("Top", 160, 22, 11, "muted", "middle"), SvgText("Shelf", 160, 62, 11, "muted", "middle"), SvgText("Bottom", 160, 102, 11, "muted", "middle")], "0 0 240 160"), TextContent(steps[$step].title, "small-heavy"), TextContent(steps[$step].text, "small"), Stack([Button("Back", @Set($step, @Clamp($step - 1, 0, 3)), "secondary", "normal", "small"), Button("Next step", @Set($step, @Clamp($step + 1, 0, 3)), "primary", "normal", "small")], "row", "s", "center", "end")], "sunk")
`;

export const exampleDashboard = `root = Stack([head, kpis, charts, top], "column", "m")
$region = "All"
orders = Query("get_orders", {"days": 90}, {"rows": []})
rows = $region == "All" ? orders.rows : @Filter(orders.rows, "region", "==", $region)
head = Stack([CardHeader("Sales, last 90 days"), SegmentedControl($region, ["All", "North", "South", "East", "West"])], "row", "m", "center", "between")
kpis = Grid([Card([TextContent("Revenue", "small"), TextContent(@Format(@Sum(rows.amount), "compact", 1, "USD"), "large-heavy")]), Card([TextContent("Orders", "small"), TextContent(@Format(@Count(rows)), "large-heavy")])], 2, 160, 3)
charts = Grid([Card([CardHeader("Revenue by week"), Chart("line", @Bucket(rows, "date", "week", "amount"), "key", ["value"], "currency")]), Card([CardHeader("By region"), Chart("donut", @GroupBy(orders.rows, "region", "amount"), "key", ["value"], "currency")])], 2, 260, 3)
top = Table([Col("Product", @Each(@Top(@GroupBy(rows, "product", "amount"), "value", 5), "p", p.key)), Col("Revenue", @Each(@Top(@GroupBy(rows, "product", "amount"), "value", 5), "p", p.value), "number")])`;

const rules = [
  "Compose the answer like a page, not a form letter: a CardHeader, a short TextContent, then blocks that show the content. SearchImage for every place, dish, product or thing that has a look (the app finds the photo, so never say you cannot show photos); Stack with direction \"row\" or Grid to set things side by side; Tag rows for quick facts; Card only to group a block; Popover for an aside.",
  "Layout is Stack (flex): Stack(children, direction, gap, align, justify, wrap). A wrapping row is Stack([...], \"row\", \"s\", \"start\", \"start\", true) — \"wrap\" is the 6th argument, never align. Use Card instead of Stack when the block needs a surface. Never nest a Card inside a Card to fake spacing.",
  "Positional args: wrap is Stack's 6th arg (Stack([...], \"row\", \"s\", \"start\", \"start\", true)); Polyline(points,stroke,width,fill,opacity); Polygon(points,fill,stroke,width,opacity); width is never fill.",
  "Text at page level is CardHeader (title, subtitle) or TextContent (text, size: small | default | large | small-heavy | large-heavy). Text, BoldText, IconText and MetricIndicatorInline are inline pieces that belong inside card items, not directly in root.",
  "A photo beside text is a media row: Stack([SearchImage(query, 1.33), Stack([TextContent(title, \"small-heavy\"), Stack([Tag(...)], \"row\", \"xs\", \"start\", \"start\", true), TextContent(body, \"small\")], \"column\", \"xs\")], \"row\", \"m\", \"start\"). The app keeps the photo to a third of the row and top-aligns the text. Facts are Tags, never Buttons or boxed pills.",
  "Every SearchImage query names the exact subject the user will recognise (\"flat-pack bookshelf assembly\", \"Sonoma Plaza\"), never a generic scene. If no photo would show the subject, use no image.",
  "Keep cards compact and scannable: CardHeader inside a Card, TextContent \"small\" for the body, at most one short paragraph, then facts as Tags or EntityList rows. Don't write bold-lead paragraphs like \"**Weekend rhythm:** ...\" or long prose in a card. Cards side by side in a Grid share the same blocks in the same order and the same SearchImage aspect ratio, so they line up.",
  "Write Card([...], \"sunk\") when a block should read as a card — a plain Card draws no surface, so its content looks like loose text on the page. Never start an InlineHeader or CardHeader title with \"1. \": markdown eats the number; number with TextContent or Steps.",
  "Answer with a working tool whenever the request involves numbers, choices, lists, steps, a game or something to explore: keep inputs and lists in $variables, compute everything shown from them with expressions and @functions, and change them with @Set. The page must work on its own, without another message.",
  "Use @ToAssistant only for what the page cannot compute: a Form's submit Button, or a new request (\"Plan another day\"). Its message is short and first person, like the user typing it (\"Help me choose a bike\"); the form values travel with it, so never repeat them in the message.",
  "A Form is Form(name, Buttons([Button(...)]), [FormControl(label, input, hint?)]). Its fields are Input, TextArea, Select, DatePicker, Slider, CheckBoxGroup, RadioGroup, Chips and OptionCards — every one stores its value under its own name, so read it in the button's @ToAssistant message or bind a $variable.",
  "$variable defaults are literals (numbers, strings, lists, objects), never expressions or @calls. Edit lists with @Append, @Remove, @RemoveAt and @Update; track selections with @Toggle and @Includes.",
  "cond ? a : b also picks between components; there is no @If. Use only the listed @functions; you cannot define your own.",
  "Derive rows once in a statement with @Each(list, \"x\", {...}), then reuse them in @Each, Table, Chart, @Sum(rows.field) and @Join. @Each(@Range(0, n), \"i\", ...) builds a series or repeats a step.",
  "Two chart families, both fine: the compact Chart(type, data, x?, series?) for bar | line | area | pie | donut | scatter, and the official column-array charts BarChart(labels, [Series(\"Name\", values)]), LineChart, AreaChart, PieChart(labels, values), RadarChart, HorizontalBarChart, ScatterChart([ScatterSeries(\"Name\", [Point(x, y)])]). HeatmapChart, FunnelChart, CalendarHeatmap, MiniBarChart, MiniLineChart, MiniAreaChart and SingleStackedBarChart cover the rest.",
  "Chart data values must be bare numbers — never \"1,234\", \"45%\" or \"12.4万\"; units go in the series name or format. Copy x/series names character for character from the data keys, or omit series to auto-use every number key.",
  "@Random, @Pick and @Shuffle give a new value on every evaluation: call them inside @Set, so a click draws once and the page stays still.",
  "Pick the medium that shows the idea: Chart for numbers across time or categories; Svg drawings for shapes, parts and movement; Map with MapMarker for places and routes; Table for comparisons; Flashcard and Celebration for learning and games; HtmlView only for a game or animation that needs a loop.",
  "Draw with Svg whenever the user would otherwise have to picture it: assembly and how-to steps (a simple drawing for each step, like an instruction leaflet), knots and folds, how a machine, mechanism or the body works, geometry and science diagrams, the layout of a room, garden or board, chord and clock faces. A photo shows what a thing looks like; a drawing shows how it goes together or works, so a how-to or how-it-works answer has drawings even when it also has a photo. Keep it simple: viewBox about 240 wide, a dozen shapes, SvgText labels, $variables drive it. Shape args are positional: Line(x1,y1,x2,y2,stroke,width), Polyline(points,stroke,width,fill,opacity), Polygon(points,fill,stroke,width,opacity), Circle(cx,cy,r,fill,stroke,width); width is never fill.",
  "Format money, percentages and big numbers with @Format, counts with @Plural and dates with @FormatDate.",
  "Dates relative to now (today, this week, next month) start from @Today(), never a fixed date. <, >, <= and >= compare numbers only, so order two dates with @DaysBetween(a, b) > 0.",
  "To change a page from an earlier answer, keep its $variable names and start them from that answer's \"context and form values\", so what the user typed, added or ticked carries over.",
  "Read a number input for a count or amount through @Default and @Clamp with a sensible minimum, e.g. @Clamp(@Default($people, 1), 1, 50), so 0, empty or negative cannot divide by zero or zero out the page.",
  "Answer a plain knowledge or safety question with Markdown text, adding a SearchImage or a Popover only where it helps.",
];

/** The chat prompt: no tools, $variables and functions. */
export const promptOptions: PromptOptions = {
  bindings: true,
  additionalRules: rules,
  examples: [
    `Example 1: A guest stepper that rescales a shopping list, with a checklist and a copy button:\n\n${exampleShoppingList}`,
    `Example 2: A composed trip answer: photos, facts, day rows and a short form:\n\n${exampleTrip}`,
    `Example 3: Step-by-step instructions with a drawing for each step, driven by $step:\n\n${exampleSteps}`,
  ],
};

/** For dashboards over the demo data tools: Query rows, shaped with the data functions. */
export const dashboardPromptOptions: PromptOptions = {
  ...promptOptions,
  tools: demoToolSpecs,
  toolExamples: [`Example 4: A live dashboard over Query rows:\n\n${exampleDashboard}`],
  additionalRules: [
    ...rules,
    "Fetch rows with Query and compute every number, group and series from them with @Sum, @Count, @GroupBy, @Bucket, @Top, @Stats and @Change. A filter is a $variable (from Select or SegmentedControl) applied with @Filter; select dates and ranges with @Between, since @Filter's < and > compare numbers only.",
  ],
};
