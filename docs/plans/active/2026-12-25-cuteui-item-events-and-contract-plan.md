# Cute UI 组件契约收紧与单项事件开发计划

> 日期：2026-12-25
> 状态：已实施（2026-12-25；`EntityList` 行点击因底层无回调口子未接，`EditableTable.rows` 的 `z.record` 经核实是按列 key 动态取值，保留）
> 关系：`2026-12-24-cuteui-js-runtime-plan.md` 的后续补充计划，只改 JS 链路（`cuteui`），不动旧 OpenUI 链路。

---

## 0. 已拍板结论

1. **不开 Zod 严格模式。** `className`、`style`、拼错的无关字段继续由 Zod 默认行为静默丢弃，不报诊断、不进 Autofix。
2. **只有会影响界面渲染或交互的错误才修。** 编译错误、沙箱运行时异常、未知组件、必填缺失、类型/枚举不合法，继续走现有诊断 → Autofix 链路；其余一律丢弃。
3. **复杂嵌套排版不用开发。** `Card / Stack / Row / Grid / Tabs` 的 children 组合当前已可用，本计划只补会显示错乱的 children 契约校验。
4. **单项事件不新增协议。** 复用现有 `on(name, payload)` → handler id → 沙箱的机制，只给组件开事件口子并统一 payload 形状。

---

## 1. 现状核对（已核实）

| 事实 | 证据 |
|---|---|
| 未知 props 被静默丢弃且校验通过 | `ui/src/lib/cuteui/registry.ts:91` 用 `z.object` + `safeParse`，Zod 默认 strip |
| `key` 不进 props 校验 | `ui/src/lib/cuteui/runtime/prelude.ts:246` 在 `createElement` 阶段提取为 `node.key` |
| 校验失败/未知组件会报诊断并阻止该节点渲染 | `ui/src/components/cuteui/ViewTree.tsx` 的 `checkViewNode` 分支 |
| 数组元素已逐字段校验 | `ui/src/generated/cuteui/components-extended.txt`：`series: array<{ category: string, values: array<number \| null> }>` 等 |
| 图表底层已支持逐项点击 | `@openuidev/react-ui` 类型：Bar/Line/Area/Radar/Radial/Pie `onClick?: (row, index) => void`；Scatter `onClick?: (point, datasetName, datasetIndex, pointIndex) => void` |
| `Map` 已有单项事件 | `ui/src/lib/cuteui/components/host.tsx`：`events: ['onSelect']`，payload `{ label }` |
| 全仓尚无 `onItemClick` / `onPointClick` | `rg "onPointClick" ui/src` 无结果 |
| 事件会随目录自动生成 | 生成产物已包含 `事件: onChange` 等文本，无需手写提示词 |

剩余缺口：

- `Tabs` / `Accordion` 的 `children` 数量与 `items` 不一致时静默错位（`interactive.tsx` 按索引取 panel）。
- `interactive.tsx:579` 的 `rows: z.array(z.record(z.string(), tableCell))` 键不固定，应改成固定字段对象。
- 图表、`Table`、`EntityList` 等集合组件没有单项点击事件。

---

## 2. 目标与非目标

### 目标

- 集合型组件提供统一的单项事件，payload 带身份信息，模型能写“点某一行/某个点后干什么”。
- children 与 items 数量错配时产出诊断并阻止错位渲染，不静默显示错面板。
- 数组元素 props 字段固定、类型明确；未知字段继续静默丢弃。
- 目录产物、提示词、测试、文档同步更新。

### 非目标

- 不开严格模式，不为 `className` / `style` / 拼错的可选字段做诊断或自动修复。
- 不新增视图树协议字段、不新增宿主动作。
- 不改旧 OpenUI 链路、不删除旧链路。
- 不做 `useQuery`、图形原语（Scene / Motion / PointCloud），这些另列批次。

---

## 3. 单项事件约定

统一事件名 **`onItemClick`**（`Map` 保留现有 `onSelect`，不重复开）。

payload 必须 JSON 可序列化，大小沿用现有宿主动作上限，只允许用户真实点击触发：

| 组件类别 | payload |
|---|---|
| 饼图 / 雷达 / 径向图 | `{ index, category?, value }` |
| 柱 / 线 / 面积 / 横向柱 / 雷达 | `{ index, category, row }`（`row` 含该分类下各系列的值） |
| 散点图 | `{ seriesIndex, pointIndex, seriesName, x, y, z? }` |
| `Table` | `{ index, row }`（`row` 为单元格数组） |
| `EntityList` | 未接：底层 `@openuidev/react-ui` 的 `EntityList` 无行点击回调，需重写视觉，本期不做 |
| `Map` | 保持 `onSelect({ label })` |

实现方式：

- 图表：在 `ui/src/lib/cuteui/components/legacy-adapter.tsx` 的 `render` 回调里，把底层 `onClick` 转成 `on('onItemClick', payload)`；`@openuidev/react-ui` 已经提供 `(row, index)` 与散点的 `(point, datasetName, datasetIndex, pointIndex)`，不需要改图表库。
- `Table` / `EntityList`：在现有宿主组件实现里给行加点击回调，调用 `on('onItemClick', …)`。
- 组件在注册表 `events` 里声明 `onItemClick`，`cuteui:build` 会自动写进目录契约。

---

## 4. 阶段与任务

### 阶段 A：契约收紧（约 0.5 天）

1. ~~`interactive.tsx` 的 `rows` 改为固定字段 schema~~：经核实唯一一处 `z.record` 在 `EditableTable`，行字段由 `columns[].key` 动态决定，固定字段会写错，保留 `z.record`。
2. 注册层增加可选的 children 契约，例如 `RegisteredComponent` 增加 `checkChildren?: (childCount: number, props) => string[]`；`ViewTree` 渲染前调用，有问题时输出诊断并渲染占位节点（复用现有 `data-cute-invalid` 形态）。
3. 给 `Tabs`、`Accordion` 声明 children 数量必须等于 `items.length` 的检查。
4. 补测试：数量不匹配出诊断且不渲染错面板；`className` / `style` / 未知可选字段仍被静默丢弃、不产生诊断。

### 阶段 B：图表单项事件（约 1 天）

1. 在 `legacy-adapter.tsx` 增加点击转发的通用能力（按组件提供 payload 映射函数），不逐个复制逻辑。
2. 接入：`PieChart`、`BarChart`、`LineChart`、`AreaChart`、`HorizontalBarChart`、`RadarChart`、`RadialChart`、`ScatterChart`（`Chart` 组合组件按实际类型一并覆盖）。
3. 每个组件在 `events` 声明 `onItemClick`，并在 description 写明 payload 字段。
4. 补测试：沙箱内写 `onItemClick={(e) => setPicked(e.index)}`，点击后状态更新、视图树刷新。

### 阶段 C：表格与列表单项事件（约 0.5 天）

1. `Table` 行点击 → `{ index, row }`。
2. ~~`EntityList` 行点击~~：底层 `@openuidev/react-ui` 的 `EntityList` 没有行点击回调，加事件需重写视觉，本期不做。
3. 核查其它集合型组件（`TagBlock`、`Steps` 等），有可点项的按同一约定接入；纯展示、无“项”概念的组件不接。
4. 补测试：点击某行后 payload 身份正确（行号、内容对得上）。

### 阶段 D：目录、提示词、文档与验收（约 0.5 天）

1. `pnpm --dir ui cuteui:build` 重新生成前后端目录产物，`cuteui:check` 通过。
2. 提示词示例补一个“点图表数据点切换详情”和“点表格行回灌”的例子（只改生成源，不手改产物）。
3. 更新 `docs/architecture/cute-ui-runtime.md` 的事件约定与 children 契约章节。
4. 跑完整验证（见第 5 节）。

---

## 5. 验收标准

- `pnpm --dir ui cuteui:check`、`pnpm --dir ui exec tsc -b`、`pnpm --dir ui exec vitest run` 全通过。
- 新增测试覆盖：
  - 图表（至少柱、饼、散点各一）点击后沙箱收到 `onItemClick`，payload 的索引/分类/数值正确。
  - `Table` 行点击 payload 正确。
  - `Tabs` / `Accordion` children 数量不匹配时出诊断、不渲染错面板。
  - `className` / `style` / 拼错的可选字段仍静默丢弃、无诊断（回归锁定，防止以后误开严格模式）。
- `pnpm --dir ui cuteui:eval` 30 题固定夹具通过。
- `pnpm --dir ui cuteui:gallery --auto` 无头浏览器冒烟通过，无新增诊断。
- 真实模型（`group/hy`）补测 2 个用例：点图表数据点联动、点表格行回灌，人工确认可交互。

---

## 6. 风险与回滚

- 底层图表 `onClick` 只给行索引，若某图表类型拿不到 series 维度的身份，payload 只保证 `index` 与 `value`，不伪造 `seriesIndex`。
- 行点击事件与图表已有的 hover / tooltip 交互可能冲突，优先用点击而不是捕获冒泡；冲突时以不改现有 hover 行为为准。
- 本计划纯增量：不改协议、不动旧链路。回滚按阶段提交逐个 revert 即可。

---

## 7. 涉及文件

| 文件 | 改动 |
|---|---|
| `ui/src/lib/cuteui/registry.ts` | 可选 children 契约 |
| `ui/src/components/cuteui/ViewTree.tsx` | 渲染前 children 校验与诊断 |
| `ui/src/lib/cuteui/components/interactive.tsx` | `rows` 固定 schema；Tabs / Accordion children 契约 |
| `ui/src/lib/cuteui/components/legacy-adapter.tsx` | 图表点击转发 |
| `ui/src/lib/cuteui/components/extended.tsx` | 图表、EntityList 事件声明 |
| `ui/src/lib/cuteui/components/core.tsx` | `Table` 行点击 |
| `ui/src/generated/cuteui/*`、`Cute-agent-domain/src/main/resources/cuteui/*` | 重新生成的目录产物 |
| `docs/architecture/cute-ui-runtime.md` | 事件约定、children 契约同步 |
