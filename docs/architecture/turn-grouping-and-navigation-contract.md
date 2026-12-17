---
title: 前端 Turn 分组、导航轨与工作时长口径契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
verified_commit:
scope: ui turn grouping + navigator + work duration
source_zread:
supersedes:
superseded_by:
---

# 前端 Turn 分组、导航轨与工作时长口径契约

## 它解决什么问题

一个用户可见轮次不一定只对应一个 run：HITL 续跑会生成 `resume_` 前缀的新 run，后台唤醒会生成没有用户正文的新 run。本文说明前端如何把续跑归入同一 turn、如何收集所有待回放 run、如何做导航定位，以及如何计算“已工作 X”。

## 适用范围

- `ChatView` 的对话轮次分组与渲染。
- `ConversationTurnNavigator` 的刻度、焦点和跳转。
- `TurnWorkStatus` 的工作时长展示。

## 证据基线

- 代码基线：2026-12-12 工作区改动（未提交，父提交 `ec64d0195`）
- 核对日期：2026-12-12
- 主要代码入口：
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `ui/src/lib/conversationNavigator.ts`
  - `ui/src/lib/workDuration.ts`
  - `ui/src/components/Dialogue/ConversationTurnNavigator.tsx`
  - `ui/src/components/Dialogue/TurnNavigatorMarks.tsx`
  - `ui/src/components/Dialogue/TurnWorkStatus.tsx`
- 保护测试：
  - `ui/src/conversation/render/buildTurnRenderUnits.test.ts`
  - `ui/src/lib/conversationNavigator.test.ts`
  - 真实 E2E：`docs/reference/chatview-refactor-e2e-2026-12-11.md`
- 已知漂移：
  - 导航逻辑从 ZCode 移植，但本项目不做 i18n，单位词直接内联中文。

## Turn 分组

轮次边界由服务端 canonical 行给出：同一 turn 的 `userInput`、`agentText`、`tool`、
`hitl`、`assistantText(final)` 共享同一个 `turnId`；前端 `buildTurnRenderUnits`
只按 `turnId` 聚合；`CHAT.ChatItem` 已从展示链路删除。

- HITL 续跑由账本归入原 turn，前端不需要猜 `resume_` 前缀来合并。
- 后台唤醒 run 有自己的 `turnId`，独立成轮，不覆盖上一轮终答。
- 终答只认 `assistantText.payload.phase === "final"` 的行；中间轮正文仍是普通
  `agentText` 行，留在原位置。
- 终答是轮次级事实：轮头下发 `closed` 与 `conclusionRowId`，只有该行保留
  `phase = "final"`；其余 run 的终答降级为 `intermediate`，不会画成第二个结论区。
- `closed = false`（运行中 / 等待确认 / 续跑中）时任何正文都不进结论区；
  终答不是本轮最后一行时原位渲染，行位置只由服务端 `orderKey` 决定。
- `isContinuationRequestId` 只用于一个地方：续跑刚开始、投影还没带出新 turn 时，
  不生成“待发送轮”占位，避免同一句提示词渲染两轮。
- 终轮轨迹按需补齐：`TurnRenderUnit` 的 `hasTrajectory` 为真但行里还没有工具 /
  思考行时，展开走 `loadTurnRows(turnId)`，不再按 run 收集 pending replay。

## 导航轨

`buildNavigatorItems` 只给有可见用户 query 的 turn 建导航项。可见 query 会先剥掉 Composer prompt context 尾块，避免浮层显示原始 markdown。

刻度参数：

- 普通行高 24px，粗指针设备 32px。
- 上下 padding 16px，满刻度 24px。
- 静息比例 1/3，当前轮最低 2/3。
- 焦点附近 3 行余弦衰减。
- 指针位置保留小数行号，按行取整会造成跨行跳变。

刻度轨使用 `@tanstack/react-virtual` 做全量虚拟化：轨道总高度覆盖全部轮次，
DOM 只渲染视口附近的刻度；任意轮次都可以通过滚动、`Home/End` 或直接点击到达，
不再维护 120 条手写窗口。每个真实刻度带 `data-turn-index`，用于测试和跳转定位。

指针定位一律按 `resolvePointerRow` / `resolveTickCenter` 的内容坐标计算，
不做单个刻度的 DOM 测量回退。
跟随模式下当前轮滚出轨道视口时，按 `resolveTickCenter` 算出的内容坐标
滚动到视口中央（首次挂载直接跳转，之后平滑），与旧窗口实现保持同一观感。

## 工作时长

`formatWorkDuration` 把毫秒转成中文文案：秒向最近取整且至少 1 秒；天 / 时 / 分 / 秒只写非零项，最多两段；数字与单位之间留一个空格。非法值返回 undefined，不渲染 `NaN 秒`。

`parseTimestampMs` 同时接受毫秒字符串和 ISO 字符串，兼容历史数据。

运行中状态显示“工作中 {duration}”，完成态才显示“已工作”。

## 关键不变量

- HITL 续跑由账本归入同一 turn；后台唤醒独立成 turn。
- turn 的稳定 key 是 canonical 行的 `turnId`。
- 终答只允许被“更新的终答”替换，不允许被空结论覆盖。
- 轨迹补齐按 `turnId` 走 `loadTurnRows`，不按 run 列表猜 pending。
- 工作时长从 turn header 的 `startedAt/finishedAt` 计算，覆盖整轮。
- 导航只展示用户可见 query，尾块不能泄漏到浮层。
- 刻度渲染只保留视口附近的虚拟行，但轨道总高度覆盖全部轮次，不能把“DOM 中
  只有几十个刻度”误判成轮次缺失。
- 工具行状态只由 canonical 行的 `status` 决定；迟到的运行态更新不能把终态
  改回 `RUNNING`。
- 后台唤醒轮是独立 turn：它与上一轮终答之间要保留明显的段间距，不能看起来像同一个 run。

## 修改检查清单

- 是否改变续跑判断或 `resume_` 前缀语义？
- 是否让后台唤醒被误并入上一轮？
- 是否改变 `buildTurnRenderUnits` 的 `turnId` 聚合语义？
- 是否改变按 `turnId` 补齐轨迹的语义？
- 是否改变工作时长舍入或最大段数？
- 是否同步 `conversation/render/buildTurnRenderUnits.test.ts` 与
  `lib/conversationNavigator.test.ts`？

## 相关文档

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/session-trace-merge-contract.md`
- `docs/architecture/runtime/hitl-resume.md`
- `docs/architecture/background-wake-and-session-inbox.md`
