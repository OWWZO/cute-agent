# Cute UI JS 链路验收

## 44 题题目集

`cases.json` 当前包含 44 道题，覆盖：

- 表单回灌、数据看板、滑杆模拟、计算器
- 卡片列表、图表、地图/找图
- 跨块 `useValue`、表格、小游戏、宿主组件

每道题包含模型提示词、验收点、固定夹具代码、期望断言和可选交互断言。

## 断言口径

`cases.json` 的 `expect` / `interaction` 只描述题面真正要求的东西，不抄固定夹具的具体写法：

- `tags` / `tagsAny`：必须包含的组件；`tagsAny` 是“每组至少一个”，用于等价组件（如 `Tag` 或 `TagBlock`、`Chart` 或 `ScatterChart`）。
- `props` / `propsAny` / `propValues` / `minCounts`：属性存在、任一属性存在、属性值正确、组件数量下限。
- `text` / `textPatterns`：文本次子串或正则匹配；用于数字格式、中文措辞（如“5 字”/“字数：5”）这类题面未规定的表述。
- `interaction`：单步 `{ event, payload, text|textPattern }`；多步用 `{ steps: [{ tag?, block?, event, payload }], text|textPattern }`，可按组件标签定位事件。
- 跨块题用 `expect.blocks` 逐块断言，`interaction.targetBlock` 验证 `useValue` 同步。

## 固定夹具验收

```powershell
cd ui
pnpm cuteui:eval
```

报告写入 `.eval-runs/cuteui/report.json`。固定夹具只验证题目集和验收器本身，
不代表真实模型指标。

## 真实模型输出验收

把模型输出按题目 id 保存为 JSON：

```json
{
  "form-basic": "function Block() { ... }",
  "cross-block-counter": {
    "blocks": [
      "function Block() { ... }",
      "function Block() { ... }"
    ]
  }
}
```

然后运行：

```powershell
cd ui
pnpm cuteui:eval --outputs D:\path\model-outputs.json
```

传了 `--outputs` 后，题目集里每题都必须在文件中有非空字符串或非空 `blocks`；
缺题不会回退到固定夹具，而是直接记为失败，避免把夹具成绩误报成真实模型成绩。

评测器除了沙箱渲染，还会用 `collectViewDiagnostics` 跑真实组件注册表的 Zod 校验；
未知组件、props 类型/枚举/嵌套形状不合法都算验收失败，不再出现“沙箱能跑但宿主组件被静默丢弃”的假通过。

真实模型评测至少跑 3 次，报告里对比首次编译通过率、渲染通过率、交互验收通过率；
失败样本原文保留在输出 JSON 中，不自动覆盖题目集。

## 真实浏览器人工验收

```powershell
cd ui
pnpm cuteui:gallery
```

启动本地验收页并打开 Chrome，题目集逐题展示题目、验收点和模型生成的界面，
走生产同款 `CuteUiMarkdown` 链路（编译 Worker → QuickJS 沙箱 → 宿主真组件），可直接点击交互。
支持亮/暗切换、分类筛选和展开模型源码。

```powershell
cd ui
pnpm cuteui:gallery --auto
```

无头 Chrome 冒烟：逐题检查块是否渲染、有无诊断/无效节点、是否横向溢出，
报告写入 `.eval-runs/cuteui/model-gallery-report.json`，逐题截图写入
`.eval-runs/cuteui/model-screens/`。

## 已记录结果（2026-12-24，magpie `group/hy`）

- 固定夹具：编译 30/30、渲染 30/30、交互验收 30/30（`report-fixture.json`）。
- 真实模型首轮（旧验收器，严格夹具口径）：编译 30/30、渲染 30/30、验收 14/30。
  16 个失败中 14 个来自验收器把夹具文本/默认值/组件选择写死（例如要求 `48,200`、
  `22.9`、`Tag` 而非 `TagBlock`），另 2 个跨块题是评测生成 Schema 强制单块输出。
- 修正验收口径、并让跨块题输出允许 `{ "blocks": [...] }` 后，两题用同一模型 `group/hy`
  重新生成，其余 28 题复用首轮输出：编译 30/30、渲染 30/30、交互验收 30/30
  （`report-group-hy.json`）。
- 接入真实浏览器人工验收后，又用组件注册表校验复核了同一批输出：27/30。
  3 个失败都是真问题：`chart-scatter` 的 `ScatterChart.datasets` 形状不对（校验失败被静默吞掉、
  只剩空白），`game-guess` / `timer-host` 的 `Text size='small'` 不在 JS 链路枚举里。
  根因是目录生成器把 Zod 的 `enum` 和嵌套对象压成了 `string`/`array`；修复后目录会输出
  `size?: "xs" | "sm" | "md" | "lg"` 和 `datasets: array<{ name: string, points: array<{ x: number, y: number }> }>`。
- 用新目录重新生成受影响的 6 题（4 个图表 + 猜数字 + 倒计时），其余 24 题复用原输出：
  评测 30/30、无头 Chrome 真实渲染 30/30、无无效节点/诊断/横向溢出
  （`report-group-hy.json`、`model-gallery-report.json`）。
- 该结果是**单轮**确定性断言 + 无头浏览器冒烟，不等于人工在浏览器里逐题体验过；
  3 轮重复评测、人工视觉/输入法验收仍需补做。

## 2026-12-25 十类代表界面（magpie `group/hy`）

- 输出文件：`.eval-runs/cuteui/model-outputs-group-hy.json`；原始回复、工具调用与用量在
  `.eval-runs/cuteui/model-outputs-group-hy.meta.json`。
- 题目：表单回灌、嵌套数据看板、滑杆月供、计算器、折叠卡片、图表、地图、
  跨块 `useValue`、可编辑表格、小游戏，共 10 题。
- 模型通过 `get_ui_components` 工具查询扩展组件；`cards-accordion` 与 `map-place`
  实际调用了工具，其余题直接使用常驻组件或自建等价布局。
- 结果：10 题编译 10/10、沙箱渲染 10/10、真实组件校验渲染 10/10；
  `pnpm cuteui:gallery --auto` 真实 Chrome 10/10、无诊断、无横向溢出，截图写入
  `.eval-runs/cuteui/model-screens/`。
- 逐张截图检查：表单、嵌套看板、滑杆计算、计算器、折叠卡片、图表、地图、
  跨块联动、表格和小游戏均正常显示，未出现仿冒登录/支付界面或错误降级。
- 模型选型差异：`table-editable` 选择了 `Grid + Input` 自建表格，而不是
  `EditableTable`；`slider-loan` 的固定交互断言因文案/默认值口径未命中。
  这两项不是渲染或交互崩溃。
- 仍需人工确认：Windows 微软拼音在真实 Chrome/Edge 中对 `Input`、`Textarea`、
  `EditableTable` 的组字、候选词、删除、粘贴与提交。验收页：
  `/accept-cuteui.html?suite=ime`。

## 2026-12-27 组件收敛固定验收

- `pnpm cuteui:eval`：44 题编译 44/44、渲染 44/44、验收 44/44。
- `pnpm cuteui:accept`：CDP 输入法与核心交互通过，扩展交互 34/34；Chrome 亮色和暗色各渲染 104/104 个正式组件。
- 这是固定夹具和本地 Chrome 组件矩阵结果，不代表真实模型对照实验或 EgoLite 聊天链路验收。ORCA 启动时最初缺少 `cute-tool/.venv`，执行 `uv sync` 后 Python :1601/:1602 已就绪；Java 因 `HotspotAdminRepository` Bean 缺失未启动，前端 `localhost:3000` 不可达。18 题真实生成 A/B 对照和 3 轮统计尚未执行，详细记录在 `.eval-runs/cuteui/ego-acceptance-2026-12-27.md`。
