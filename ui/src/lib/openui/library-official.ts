import { createLibrary } from "@openuidev/react-lang";
import { openuiComponentGroups, openuiLibrary } from "@openuidev/react-ui/genui-lib";

import { actions } from "./actions";
import { functions } from "./functions";
import { extraChartComponents } from "./components/charts-extra";
import { Chart } from "./components/chart";
import { Celebration, Flashcard, MathBlock, Popover, YouTube } from "./components/extra";
import { HtmlView } from "./components/html-view";
import { Grid } from "./components/layout";
import { MapMarker, MapView } from "./components/map/map";
import { SearchImage } from "./components/media";
import { Pressable, SegmentedControl, Timer } from "./components/controls";
import { svgComponents } from "./components/svg";

/**
 * 官方 GenUI 库为主体，只补官方没有对应能力、且产品在用的组件。
 *
 * 官方已有的同名组件（Card/Button/Text/Table/...）一律用官方版本；
 * 这里出现的名字都必须是官方库里不存在的。
 */

/**
 * 官方 `Slice` 是旧版饼图的数据占位组件（`component: () => null`），
 * 现行 `PieChart` 已改为 `labels[] + values[]`。它与管道里的 `@Slice` 函数重名，
 * 保留会直接让 createLibrary 抛重名错误，因此从官方库里摘掉。
 */
const DROPPED_OFFICIAL_COMPONENTS = new Set(["Slice"]);

const keptComponents = [
  // 官方 GenUI 只注册了 9 个图表；`Chart` 是保留数值容错的适配器，
  // extraChartComponents 是为官方未注册的 React 图表补的薄包装。
  Chart,
  ...extraChartComponents,
  MapView,
  MapMarker,
  ...svgComponents,
  HtmlView,
  YouTube,
  Flashcard,
  Celebration,
  MathBlock,
  Popover,
  Timer,
  SearchImage,
  Pressable,
  SegmentedControl,
  Grid,
];

const keptGroup = {
  name: "Extended capabilities",
  components: keptComponents.map((component) => component.name),
  notes: [
    "- Map, Svg drawing, HtmlView, YouTube, Flashcards and Timer cover what the official component set does not.",
    "- SearchImage only displays a ready image URL from web_search or the user; it never searches.",
    "- MathBlock renders LaTeX with KaTeX.",
    "- Chart(type, data, x?, series?) is the compact entry for bar | line | area | pie | donut | scatter and cleans messy numbers (\"1,234\", \"45%\", \"12.4万\").",
    "- HeatmapChart, FunnelChart, CalendarHeatmap, MiniBarChart, MiniLineChart, MiniAreaChart cover the chart types the official GenUI library does not register; SingleStackedBarChart already is the official SegmentedBar.",
  ],
};

const officialComponents = Object.values(openuiLibrary.components).filter(
  (component) => !DROPPED_OFFICIAL_COMPONENTS.has(component.name),
);

const officialGroups = openuiComponentGroups
  .map((group) => ({
    ...group,
    components: group.components.filter((name) => !DROPPED_OFFICIAL_COMPONENTS.has(name)),
  }))
  .filter((group) => group.components.length > 0);

export const officialLibrary = createLibrary({
  root: openuiLibrary.root ?? "Stack",
  components: [...officialComponents, ...keptComponents],
  functions,
  actions,
  componentGroups: [...officialGroups, keptGroup],
});
