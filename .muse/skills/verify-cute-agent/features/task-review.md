# 任务复盘

侧栏「复盘」组：历史任务运行列表与单次运行详情复盘
（执行过程、工具调用、结果回看）。
源码：`ui/src/pages/TaskReview/`（index.tsx、detail.tsx、
historyModel.ts、runSelection.ts、backNavigation.ts）；
路由 `/?view=task-review`，旧地址 `/task-review` 重定向至此，
详情 `/task-review/:jobId` 独立路由（需登录）。

## Sub-features

- `review-list` 历史运行列表（状态、时间、摘要；筛选待核实）。
- `review-detail` 单次运行详情：步骤/工具/结果回放。
- `review-back` 详情返回列表位置与状态保留（backNavigation）。

## How to get to it (user POV)

- 侧栏「复盘」组任务复盘项，或直达 `/?view=task-review`。
- 点列表一条进 `/task-review/:jobId` 详情。

## Driving it with browser

Preconditions: 已登录；至少一条已完成的历史运行
（先在对话跑一条简单任务造数据，占少量模型额度）。

- **列表。** 打开视图，刚跑的任务出现在列表，状态为完成。
- **详情。** 点开，步骤与工具调用与实际执行对得上，终态结果可见。
- **返回。** 返回列表，滚动位置/筛选保留，不跳回顶部丢失上下文。
- **深链。** 直接打开详情 URL，登录后能落到该运行。
- **Proof。** 列表帧 + 详情帧 + 返回后帧。

## Gotchas

- 执行账本（run/LLM/工具调用每步落库）是详情数据源，
  详情缺步先查账本落库，不要只看前端。
- 待验（无证据）：筛选维度、失败运行呈现、与会话的跳转关系。

- 本轮未驱动；ledger 落库已在对话验收侧证（ledger_sql 通过）。
