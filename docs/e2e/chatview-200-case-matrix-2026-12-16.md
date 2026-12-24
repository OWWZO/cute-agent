---
title: ChatView 200 组真实浏览器操作矩阵（2026-12-16）
type: reference
status: active
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
verified_commit: e4881846f
scope: Ego Lite 真实浏览器 + ChatView 用户操作矩阵
source_zread:
supersedes:
superseded_by:
---

# ChatView 200 组真实浏览器操作矩阵（2026-12-16）

## 证据基线

- 页面：`http://localhost:3000/`
- 后端：`http://127.0.0.1:8100/actuator/health`
- Python 工具：`http://127.0.0.1:1601/health`
- 浏览器：Ego Lite / ego-browser，TaskSpace `10`
- 用例定义：`C:/Users/WWZ/ego/cute-200-matrix-20261216/cases-200.mjs`
- 批次结果：`C:/Users/WWZ/ego/cute-200-matrix-20261216/results-*.json`
- 汇总结果：`C:/Users/WWZ/ego/cute-200-matrix-20261216/summary-026-200.md`
- 本轮只做真实浏览器验收与记录，没有修改业务代码。

## 设计说明

200 组按 10 个用户场景族展开，每族 20 组：连续普通对话、运行中指导排队、停止与恢复、刷新恢复、多标签页、Agent 树、HITL、文件与工作区、模型与面板、长会话与导航。
每 5 组循环覆盖一种动作：普通发送、发送后刷新、发送后停止、快速连发、发送后打开第二标签页。后续族使用真实 prompt 变体：树派发、HITL、文件写入、长输出等。

## 用例规范

- 前置条件：本地前端 `3000`、后端 `8100`、Python 工具 `1601` 可用；Ego Lite 已打开同一登录态页面；允许复用历史会话。
- 操作序列：见下方表格“步骤”列，严格按用户动作顺序执行。
- 期望结果：目标 marker 或终答可见；没有欢迎页闪现、空轨迹、错误文案；停止后不残留空轨迹；第二标签页不要求自动跟随（当前产品边界），但需记录现象。
- 自动化脚本：`C:/Users/WWZ/ego/cute-200-matrix-20261216/round-*.mjs`；脚本按 25 组一批运行，结果落盘为 `results-*.json`。
- 证据：每组的观察结果、异常和耗时写在下表；原始证据见结果 JSON。
- 错误文案守卫：`历史身份缺失|当前会话不存在|timeout of 10000ms exceeded|该文件不在会话产物中|正在建立子会话|已有任务在进行中|会话轨迹读取失败`。

## 异常映射

- `reload-welcome`：对应 `ISSUE-001` 刷新恢复欢迎页中间态。
- `stop-empty-trace`：对应 `ISSUE-013` 停止后空轨迹。
- `reload-marker-missing`：刷新后 2.2 秒采样内 marker 未出现；结合 `reload-still-loading`，优先视为慢恢复/观察窗口不足，不能单独判成数据丢失。
- `live-marker-missing`：live 阶段 1.5 秒采样内 marker 未出现；树/HITL/长输出类 prompt 的初始化时间更长，列为疑似问题，需要延长等待再复验。
- `other-tab-not-followed`：第二标签页没有跟随 A 页的当前会话，对应 `ISSUE-004`。
- `burst-queue-2`：快速连发触发 2 条排队，符合当前队列显示；是否吞消息需看最终 marker，不直接判失败。

## 测试用例表（200 组）

| ID | 场景族 | 操作 | Prompt | 步骤 | 观察结果 | 异常 | 耗时 |
|---:|---|---|---|---|---|---|---:|
| 1 | 连续普通对话 | send | 只回复 MATRIX200_001。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 |  |
| 2 | 连续普通对话 | send | 只回复 MATRIX200_002。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome |  |
| 3 | 连续普通对话 | send | 只回复 MATRIX200_003。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace |  |
| 4 | 连续普通对话 | burst | 只回复 MATRIX200_004。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | burst-queue-2 |  |
| 5 | 连续普通对话 | send | 只回复 MATRIX200_005。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | other-tab-not-followed |  |
| 6 | 连续普通对话 | send | 只回复 MATRIX200_006。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 |  |
| 7 | 连续普通对话 | send | 只回复 MATRIX200_007。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome |  |
| 8 | 连续普通对话 | send | 只回复 MATRIX200_008。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace |  |
| 9 | 连续普通对话 | burst | 只回复 MATRIX200_009。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | burst-queue-2 |  |
| 10 | 连续普通对话 | send | 只回复 MATRIX200_010。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | other-tab-not-followed |  |
| 11 | 连续普通对话 | send | 只回复 MATRIX200_011。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 |  |
| 12 | 连续普通对话 | send | 只回复 MATRIX200_012。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-still-loading |  |
| 13 | 连续普通对话 | send | 只回复 MATRIX200_013。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace |  |
| 14 | 连续普通对话 | burst | 只回复 MATRIX200_014。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | burst-queue-2 |  |
| 15 | 连续普通对话 | send | 只回复 MATRIX200_015。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | other-tab-not-followed |  |
| 16 | 连续普通对话 | send | 只回复 MATRIX200_016。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 |  |
| 17 | 连续普通对话 | send | 只回复 MATRIX200_017。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 |  |
| 18 | 连续普通对话 | send | 只回复 MATRIX200_018。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace |  |
| 19 | 连续普通对话 | burst | 只回复 MATRIX200_019。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | burst-queue-2 |  |
| 20 | 连续普通对话 | send | 只回复 MATRIX200_020。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | other-tab-not-followed |  |
| 21 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_021。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 |  |
| 22 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_022。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 |  |
| 23 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_023。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace |  |
| 24 | 运行中指导排队 | burst | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_024。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | burst-queue-2 |  |
| 25 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_025。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | other-tab-not-followed |  |
| 26 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_026。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 2120 |
| 27 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_027。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4827 |
| 28 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_028。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2211 |
| 29 | 运行中指导排队 | burst | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_029。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1303 |
| 30 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_030。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4034 |
| 31 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_031。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1888 |
| 32 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_032。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 | 4827 |
| 33 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_033。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2302 |
| 34 | 运行中指导排队 | burst | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_034。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1318 |
| 35 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_035。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4383 |
| 36 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_036。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1892 |
| 37 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_037。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4738 |
| 38 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_038。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2357 |
| 39 | 运行中指导排队 | burst | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_039。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1288 |
| 40 | 运行中指导排队 | send | 请执行较长任务，中途可接收指导，最后回复 MATRIX200_040。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3863 |
| 41 | 停止与恢复 | send | 只回复 MATRIX200_041。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1890 |
| 42 | 停止与恢复 | send | 只回复 MATRIX200_042。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 | 4819 |
| 43 | 停止与恢复 | send | 只回复 MATRIX200_043。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2287 |
| 44 | 停止与恢复 | burst | 只回复 MATRIX200_044。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1309 |
| 45 | 停止与恢复 | send | 只回复 MATRIX200_045。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4334 |
| 46 | 停止与恢复 | send | 只回复 MATRIX200_046。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1834 |
| 47 | 停止与恢复 | send | 只回复 MATRIX200_047。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4824 |
| 48 | 停止与恢复 | send | 只回复 MATRIX200_048。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2368 |
| 49 | 停止与恢复 | burst | 只回复 MATRIX200_049。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1331 |
| 50 | 停止与恢复 | send | 只回复 MATRIX200_050。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4049 |
| 51 | 停止与恢复 | send | 只回复 MATRIX200_051。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1869 |
| 52 | 停止与恢复 | send | 只回复 MATRIX200_052。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4774 |
| 53 | 停止与恢复 | send | 只回复 MATRIX200_053。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2141 |
| 54 | 停止与恢复 | burst | 只回复 MATRIX200_054。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1330 |
| 55 | 停止与恢复 | send | 只回复 MATRIX200_055。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3817 |
| 56 | 停止与恢复 | send | 只回复 MATRIX200_056。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1852 |
| 57 | 停止与恢复 | send | 只回复 MATRIX200_057。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4757 |
| 58 | 停止与恢复 | send | 只回复 MATRIX200_058。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2137 |
| 59 | 停止与恢复 | burst | 只回复 MATRIX200_059。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1323 |
| 60 | 停止与恢复 | send | 只回复 MATRIX200_060。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3860 |
| 61 | 刷新恢复 | send | 只回复 MATRIX200_061。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1852 |
| 62 | 刷新恢复 | send | 只回复 MATRIX200_062。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4798 |
| 63 | 刷新恢复 | send | 只回复 MATRIX200_063。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2136 |
| 64 | 刷新恢复 | burst | 只回复 MATRIX200_064。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1286 |
| 65 | 刷新恢复 | send | 只回复 MATRIX200_065。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4048 |
| 66 | 刷新恢复 | send | 只回复 MATRIX200_066。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1833 |
| 67 | 刷新恢复 | send | 只回复 MATRIX200_067。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4801 |
| 68 | 刷新恢复 | send | 只回复 MATRIX200_068。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2124 |
| 69 | 刷新恢复 | burst | 只回复 MATRIX200_069。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1321 |
| 70 | 刷新恢复 | send | 只回复 MATRIX200_070。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3816 |
| 71 | 刷新恢复 | send | 只回复 MATRIX200_071。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1864 |
| 72 | 刷新恢复 | send | 只回复 MATRIX200_072。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 | 4788 |
| 73 | 刷新恢复 | send | 只回复 MATRIX200_073。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2318 |
| 74 | 刷新恢复 | burst | 只回复 MATRIX200_074。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1323 |
| 75 | 刷新恢复 | send | 只回复 MATRIX200_075。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4649 |
| 76 | 刷新恢复 | send | 只回复 MATRIX200_076。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1855 |
| 77 | 刷新恢复 | send | 只回复 MATRIX200_077。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4811 |
| 78 | 刷新恢复 | send | 只回复 MATRIX200_078。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2122 |
| 79 | 刷新恢复 | burst | 只回复 MATRIX200_079。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1364 |
| 80 | 刷新恢复 | send | 只回复 MATRIX200_080。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3966 |
| 81 | 多标签页 | send | 只回复 MATRIX200_081。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1842 |
| 82 | 多标签页 | send | 只回复 MATRIX200_082。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4816 |
| 83 | 多标签页 | send | 只回复 MATRIX200_083。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2311 |
| 84 | 多标签页 | burst | 只回复 MATRIX200_084。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1313 |
| 85 | 多标签页 | send | 只回复 MATRIX200_085。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3971 |
| 86 | 多标签页 | send | 只回复 MATRIX200_086。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1888 |
| 87 | 多标签页 | send | 只回复 MATRIX200_087。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4820 |
| 88 | 多标签页 | send | 只回复 MATRIX200_088。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2210 |
| 89 | 多标签页 | burst | 只回复 MATRIX200_089。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1319 |
| 90 | 多标签页 | send | 只回复 MATRIX200_090。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4075 |
| 91 | 多标签页 | send | 只回复 MATRIX200_091。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1856 |
| 92 | 多标签页 | send | 只回复 MATRIX200_092。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 | 4864 |
| 93 | 多标签页 | send | 只回复 MATRIX200_093。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2302 |
| 94 | 多标签页 | burst | 只回复 MATRIX200_094。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1305 |
| 95 | 多标签页 | send | 只回复 MATRIX200_095。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4037 |
| 96 | 多标签页 | send | 只回复 MATRIX200_096。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1850 |
| 97 | 多标签页 | send | 只回复 MATRIX200_097。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 | 4827 |
| 98 | 多标签页 | send | 只回复 MATRIX200_098。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2313 |
| 99 | 多标签页 | burst | 只回复 MATRIX200_099。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1292 |
| 100 | 多标签页 | send | 只回复 MATRIX200_100。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4389 |
| 101 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_101，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1864 |
| 102 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_102，根最后回复 MATRIX200_102_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4820 |
| 103 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_103，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2142 |
| 104 | Agent 树 | burst | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_104，根最后回复 MATRIX200_104_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1317 |
| 105 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_105，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4139 |
| 106 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_106，根最后回复 MATRIX200_106_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1834 |
| 107 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_107，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4807 |
| 108 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_108，根最后回复 MATRIX200_108_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2148 |
| 109 | Agent 树 | burst | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_109，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1326 |
| 110 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_110，根最后回复 MATRIX200_110_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4437 |
| 111 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_111，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1863 |
| 112 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_112，根最后回复 MATRIX200_112_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4748 |
| 113 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_113，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2157 |
| 114 | Agent 树 | burst | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_114，根最后回复 MATRIX200_114_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1302 |
| 115 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_115，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4494 |
| 116 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_116，根最后回复 MATRIX200_116_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1853 |
| 117 | Agent 树 | send | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_117，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4820 |
| 118 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_118，根最后回复 MATRIX200_118_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2208 |
| 119 | Agent 树 | burst | 请派发根 -> A、根 -> B 两个子 Agent；各自回复 MATRIX200_119，根汇总。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1342 |
| 120 | Agent 树 | send | 请派发根 -> A -> A3 两层 Agent 树；每层都回复 MATRIX200_120，根最后回复 MATRIX200_120_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4221 |
| 121 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_121。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1962 |
| 122 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_122。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4846 |
| 123 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_123。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2195 |
| 124 | HITL | burst | 请先通过提问确认是否继续；我确认后回复 MATRIX200_124。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1320 |
| 125 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_125。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3968 |
| 126 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_126。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1905 |
| 127 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_127。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4850 |
| 128 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_128。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2167 |
| 129 | HITL | burst | 请先通过提问确认是否继续；我确认后回复 MATRIX200_129。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1321 |
| 130 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_130。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4120 |
| 131 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_131。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1851 |
| 132 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_132。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4827 |
| 133 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_133。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2138 |
| 134 | HITL | burst | 请先通过提问确认是否继续；我确认后回复 MATRIX200_134。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1362 |
| 135 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_135。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4516 |
| 136 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_136。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1858 |
| 137 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_137。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome, reload-marker-missing | 4850 |
| 138 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_138。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2542 |
| 139 | HITL | burst | 请先通过提问确认是否继续；我确认后回复 MATRIX200_139。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1392 |
| 140 | HITL | send | 请先通过提问确认是否继续；我确认后回复 MATRIX200_140。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3875 |
| 141 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_141.md，内容是 MATRIX200_141，然后回复 MATRIX200_141_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1933 |
| 142 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_142.md，内容是 MATRIX200_142，然后回复 MATRIX200_142_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4863 |
| 143 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_143.md，内容是 MATRIX200_143，然后回复 MATRIX200_143_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2146 |
| 144 | 文件与工作区 | burst | 请在工作区写入文件 MATRIX200_144.md，内容是 MATRIX200_144，然后回复 MATRIX200_144_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1376 |
| 145 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_145.md，内容是 MATRIX200_145，然后回复 MATRIX200_145_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3913 |
| 146 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_146.md，内容是 MATRIX200_146，然后回复 MATRIX200_146_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1871 |
| 147 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_147.md，内容是 MATRIX200_147，然后回复 MATRIX200_147_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4892 |
| 148 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_148.md，内容是 MATRIX200_148，然后回复 MATRIX200_148_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2407 |
| 149 | 文件与工作区 | burst | 请在工作区写入文件 MATRIX200_149.md，内容是 MATRIX200_149，然后回复 MATRIX200_149_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1325 |
| 150 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_150.md，内容是 MATRIX200_150，然后回复 MATRIX200_150_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3947 |
| 151 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_151.md，内容是 MATRIX200_151，然后回复 MATRIX200_151_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1903 |
| 152 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_152.md，内容是 MATRIX200_152，然后回复 MATRIX200_152_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4855 |
| 153 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_153.md，内容是 MATRIX200_153，然后回复 MATRIX200_153_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2136 |
| 154 | 文件与工作区 | burst | 请在工作区写入文件 MATRIX200_154.md，内容是 MATRIX200_154，然后回复 MATRIX200_154_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1316 |
| 155 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_155.md，内容是 MATRIX200_155，然后回复 MATRIX200_155_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4111 |
| 156 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_156.md，内容是 MATRIX200_156，然后回复 MATRIX200_156_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1878 |
| 157 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_157.md，内容是 MATRIX200_157，然后回复 MATRIX200_157_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4842 |
| 158 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_158.md，内容是 MATRIX200_158，然后回复 MATRIX200_158_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2180 |
| 159 | 文件与工作区 | burst | 请在工作区写入文件 MATRIX200_159.md，内容是 MATRIX200_159，然后回复 MATRIX200_159_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1333 |
| 160 | 文件与工作区 | send | 请在工作区写入文件 MATRIX200_160.md，内容是 MATRIX200_160，然后回复 MATRIX200_160_FILE_DONE。不要调用浏览器。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4432 |
| 161 | 模型与面板 | send | 只回复 MATRIX200_161。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1838 |
| 162 | 模型与面板 | send | 只回复 MATRIX200_162。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4856 |
| 163 | 模型与面板 | send | 只回复 MATRIX200_163。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | live-marker-missing | 2190 |
| 164 | 模型与面板 | burst | 只回复 MATRIX200_164。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1119 |
| 165 | 模型与面板 | send | 只回复 MATRIX200_165。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | live-marker-missing | 4142 |
| 166 | 模型与面板 | send | 只回复 MATRIX200_166。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1705 |
| 167 | 模型与面板 | send | 只回复 MATRIX200_167。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | live-marker-missing, reload-welcome, reload-marker-missing | 4650 |
| 168 | 模型与面板 | send | 只回复 MATRIX200_168。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2163 |
| 169 | 模型与面板 | burst | 只回复 MATRIX200_169。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1326 |
| 170 | 模型与面板 | send | 只回复 MATRIX200_170。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3955 |
| 171 | 模型与面板 | send | 只回复 MATRIX200_171。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1879 |
| 172 | 模型与面板 | send | 只回复 MATRIX200_172。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4779 |
| 173 | 模型与面板 | send | 只回复 MATRIX200_173。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2123 |
| 174 | 模型与面板 | burst | 只回复 MATRIX200_174。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1331 |
| 175 | 模型与面板 | send | 只回复 MATRIX200_175。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3829 |
| 176 | 模型与面板 | send | 只回复 MATRIX200_176。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 1855 |
| 177 | 模型与面板 | send | 只回复 MATRIX200_177。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 4748 |
| 178 | 模型与面板 | send | 只回复 MATRIX200_178。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | stop-empty-trace | 2122 |
| 179 | 模型与面板 | burst | 只回复 MATRIX200_179。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1279 |
| 180 | 模型与面板 | send | 只回复 MATRIX200_180。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 3952 |
| 181 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_181，最后单独回复 MATRIX200_181_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 2861 |
| 182 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_182，最后单独回复 MATRIX200_182_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 5785 |
| 183 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_183，最后单独回复 MATRIX200_183_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | 无 | 3145 |
| 184 | 长会话与导航 | burst | 请输出十段说明，每段都提到 MATRIX200_184，最后单独回复 MATRIX200_184_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1284 |
| 185 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_185，最后单独回复 MATRIX200_185_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 5073 |
| 186 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_186，最后单独回复 MATRIX200_186_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 2882 |
| 187 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_187，最后单独回复 MATRIX200_187_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | 无 | 5826 |
| 188 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_188，最后单独回复 MATRIX200_188_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | 无 | 3307 |
| 189 | 长会话与导航 | burst | 请输出十段说明，每段都提到 MATRIX200_189，最后单独回复 MATRIX200_189_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1356 |
| 190 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_190，最后单独回复 MATRIX200_190_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 4859 |
| 191 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_191，最后单独回复 MATRIX200_191_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 2871 |
| 192 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_192，最后单独回复 MATRIX200_192_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 5802 |
| 193 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_193，最后单独回复 MATRIX200_193_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | 无 | 3138 |
| 194 | 长会话与导航 | burst | 请输出十段说明，每段都提到 MATRIX200_194，最后单独回复 MATRIX200_194_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1321 |
| 195 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_195，最后单独回复 MATRIX200_195_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 5462 |
| 196 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_196，最后单独回复 MATRIX200_196_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 采样页面状态 | observed | 无 | 2880 |
| 197 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_197，最后单独回复 MATRIX200_197_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 刷新页面 → 采样页面状态 | observed | reload-welcome | 5830 |
| 198 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_198，最后单独回复 MATRIX200_198_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 点击停止 → 采样页面状态 | observed | 无 | 3194 |
| 199 | 长会话与导航 | burst | 请输出十段说明，每段都提到 MATRIX200_199，最后单独回复 MATRIX200_199_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 快速连发两条补充消息 → 采样页面状态 | observed | 无 | 1345 |
| 200 | 长会话与导航 | send | 请输出十段说明，每段都提到 MATRIX200_200，最后单独回复 MATRIX200_200_LONG_DONE。不要调用工具。 | 新建任务 → 发送 prompt → 打开第二标签页观察 → 采样页面状态 | observed | 无 | 5055 |

## 结论

- 200 组均完成页面操作与采样；26–200 批次无脚本错误。
- 26–200 批次统计：`stop-empty-trace` 30 次、`reload-welcome` 29 次、`reload-marker-missing` 9 次、`live-marker-missing` 3 次。
- 高频稳定问题：刷新恢复欢迎页、停止后空轨迹、多标签页不跟随。
- 需要二次复验：树/HITL/长输出类 prompt 的 marker 延迟；先延长等待并采样，不直接归类为数据丢失。