/**
 * 旧 openui-lang 组件库 → JS 链路的移植清单补充。
 *
 * 旧库里的子组件（TabItem、Series 之类）在 DSL 里是需要单独声明的节点，
 * 在 JS 链路里只是父组件 props 里的普通对象/数组，因此不注册成标签；
 * 这里逐项登记，避免「没注册」和「不需要注册」混为一谈。
 */
export const SUBCOMPONENT_SHAPES: Record<string, string> = {
  TabItem: 'Tabs.items 的元素形状',
  AccordionItem: 'Accordion.items 的元素形状',
  StepsItem: 'Steps.items 的元素形状',
  Series: 'RadarChart 的 series 元素；常规图表用 Chart 的 data 行和 series 字段名数组',
  ScatterSeries: '旧 ScatterChart 回放别名的 datasets 元素形状',
  Point: 'ScatterSeries.points 的元素形状',
  Slice: 'Chart pie/donut 的 data 行形状',
  SelectItem: 'Select.options 的元素形状',
  CheckBoxItem: 'CheckBoxGroup.options 的元素形状',
  RadioItem: 'RadioGroup.options 的元素形状',
  SwitchItem: '旧 SwitchGroup 回放别名的 options 元素形状',
  ChipItem: '旧 Chips 回放别名的 options 元素形状',
  OptionCard: '旧 OptionCards 回放别名的 options 元素形状',
  SnippetCardItem: 'CardGrid(items, variant=snippet) 的元素形状',
  OverviewCardItem: 'CardGrid(items, variant=overview) 的元素形状',
  ContextCardItem: 'CardGrid(items, variant=context) 的元素形状',
  CompositeCardItem: 'CardGrid(items, variant=composite) 的元素形状',
  VisualCardItem: 'CardGrid(items, variant=visual) 的元素形状',
};

/** 旧库名 → JS 链路注册名；只改名，不是新组件。 */
export const RENAMED_COMPONENTS: Record<string, string> = {
  TextArea: 'Textarea',
};

/** OpenUI 官方组件全集（react-ui 0.20.3 实测 82 个，依赖删除后固化于此作覆盖审计）。 */
export const OFFICIAL_COMPONENT_NAMES: string[] = [
  'Card', 'CardHeader', 'TextContent', 'MarkDownRenderer', 'Callout', 'TextCallout',
  'Image', 'ImageBlock', 'ImageGallery', 'CodeBlock', 'InlineHeader', 'Table',
  'Col', 'EditableTable', 'BarChart', 'LineChart', 'AreaChart', 'RadarChart',
  'HorizontalBarChart', 'Series', 'PieChart', 'RadialChart', 'SingleStackedBarChart', 'Slice',
  'ScatterChart', 'ScatterSeries', 'Point', 'Form', 'FormControl', 'Label',
  'Input', 'TextArea', 'Select', 'SelectItem', 'DatePicker', 'Slider',
  'CheckBoxGroup', 'CheckBoxItem', 'RadioGroup', 'RadioItem', 'SwitchGroup', 'SwitchItem',
  'ChipItem', 'Chips', 'OptionCard', 'OptionCards', 'Button', 'Buttons',
  'IconButton', 'Stack', 'Tabs', 'TabItem', 'Accordion', 'AccordionItem',
  'Steps', 'StepsItem', 'Carousel', 'Separator', 'TagBlock', 'Tag',
  'Icon', 'EntityList', 'ListBlock', 'ListItem', 'Text', 'BoldText',
  'IconText', 'ImageText', 'ImageTextLarge', 'MetricIndicatorInline', 'MetricIndicatorWithStrikethrough', 'SnippetCardItem',
  'SnippetCardBlock', 'OverviewCardItem', 'OverviewCardBlock', 'ContextCardItem', 'ContextCardBlock', 'CompositeCardItem',
  'CompositeCardBlock', 'VisualCardItem', 'VisualCardBlock', 'Modal',
];
