---
title: 前端 Turn 分组、导航轨与工作时长口径契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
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

- 代码基线：2026-11-30 工作区改动（未提交）
- 核对日期：2026-11-30
- 主要代码入口：
  - `ui/src/lib/turnGroups.ts`
  - `ui/src/lib/conversationNavigator.ts`
  - `ui/src/lib/workDuration.ts`
  - `ui/src/components/Dialogue/ConversationTurnNavigator.tsx`
  - `ui/src/components/Dialogue/TurnWorkStatus.tsx`
- 保护测试：
  - `ui/src/lib/turnGroups.test.ts`
- 已知漂移：
  - 导航逻辑从 ZCode 移植，但本项目不做 i18n，单位词直接内联中文。

## Turn 分组

`isContinuationRun(chat)` 的判断：

- `backgroundWake = true` 一律不是续跑，后台唤醒独立成新 turn。
- `requestId` 以 `resume_` 开头是续跑。
- `runKind === "continuation"` 是显式续跑。
- **空 query 不再是判据**：它可能来自后台唤醒、旧数据或空正文提交；
  无法识别来源时宁可独立成新 turn，也不能合并后让后一轮 conclusion 覆盖上一轮终答。

`groupChatsIntoTurns` 把首个 run 或非续跑 run 作为新 turn 起点；后续续跑归入当前 turn。turn key 是首个 run 的 requestId。末轮可能还在流式更新，因此不做对象复用缓存。

`buildChatTurnView` 合并 turn：

- `query` / `files` 取首个 run。
- `requestId` 取最后一个 run，作为当前状态代表。
- `tasks` / `timeline` / `multiAgent.tasks` 按 run 顺序拼接。
- `thought` 拼接各 run 的非空文本。
- `response` / `metrics` / `tip` / `taskStatus` 取最后一个 run。
- `conclusion` 取**最后一个有结论的 run**：续跑 run 还在执行、或本轮只派发了子 Agent
  时结论为空，空结论不能覆盖上一轮已经展示的终答；新终答到达后再替换。
- `loading` / `forceStop` 取任一为真。
- `runDurationMs` 求和，覆盖整轮。
- `pendingReplayIds` 收集 turn 内所有未加载且未标记不可回放的 run。

`collectPendingReplayIds` 必须按整个 turn 收集，否则 HITL 之前那个 run 的回放永远补不上。

## 导航轨

`buildNavigatorItems` 只给有可见用户 query 的 chat 建导航项。可见 query 会先剥掉 Composer prompt context 尾块，避免浮层显示原始 markdown。

刻度参数：

- 普通行高 24px，粗指针设备 32px。
- 上下 padding 16px，满刻度 24px。
- 静息比例 1/3，当前轮最低 2/3。
- 焦点附近 3 行余弦衰减；窗口默认 120 项，避免 DOM 随轮数线性增长。
- 指针位置保留小数行号，按行取整会造成跨行跳变。

组件优先用虚拟行位置定位；拿不到时才回退 DOM 测量。

## 工作时长

`formatWorkDuration` 把毫秒转成中文文案：秒向最近取整且至少 1 秒；天 / 时 / 分 / 秒只写非零项，最多两段；数字与单位之间留一个空格。非法值返回 undefined，不渲染 `NaN 秒`。

`parseTimestampMs` 同时接受毫秒字符串和 ISO 字符串，兼容历史数据。

运行中状态显示“工作中 {duration}”，完成态才显示“已工作”。

## 关键不变量

- HITL 续跑合并进同一 turn；后台唤醒独立成 turn。
- turn 的稳定 key 是首个 run 的 requestId。
- 终答只允许被“更新的终答”替换，不允许被空结论覆盖。
- 回放补抓按 turn 内所有 pending run，不只看代表 requestId。
- 工作时长是整个 turn 的 run 时长求和。
- 导航只展示用户可见 query，尾块不能泄漏到浮层。
- 刻度渲染只保留焦点窗口。
- 工具是否仍在运行必须跨多层 `resultMap` 取生命周期最靠后的 status：
  外层已 `success/isFinal` 时，内层残留的 `running` 不能把卡片重新点亮（否则已完成的工具会继续扫光）。
- 历史回放帧的 payload 没有显式 status 时，由帧目录的 `itemStatus` 兜底
  （`COMPLETED → success`），且兜底必须在共享事件投影入口写回同一份 payload：
  卡片渲染与结论构建不能读到两份不同状态。
- 后台唤醒轮是独立 turn：它与上一轮终答之间要保留明显的段间距，不能看起来像同一个 run。

## 修改检查清单

- 是否改变续跑判断或 `resume_` 前缀语义？
- 是否让后台唤醒被误并入上一轮？
- 是否改变 turn 合并时首/尾 run 的字段来源？
- 是否漏掉某个 pending replay id？
- 是否改变工作时长舍入或最大段数？
- 是否同步 `turnGroups.test.ts`？

## 相关文档

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/session-trace-merge-contract.md`
- `docs/architecture/runtime/hitl-resume.md`
- `docs/architecture/background-wake-and-session-inbox.md`
