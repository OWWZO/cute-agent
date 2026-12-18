---
title: HITL 卡片字段参考
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-17
verified_commit: 86e17304
scope: ask user + plan approval + desktop control cards
source_zread:
supersedes:
superseded_by:
---

# HITL 卡片字段参考

## 它解决什么问题

本文列出 AskUserQuestion、PlanApproval、DesktopControl 三类 HITL 卡片的字段来源、状态判定和恢复边界。`runtime/hitl-resume.md` 讲状态机，本文讲字段级契约。

## 适用范围

- 实时流中 HITL yield。
- 历史回放中 HITL 卡片恢复。
- 提交答案后的本地标记。
- 前端预览和 ChatView 的一致性。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java`
  - `ui/src/components/Dialogue/AskUserQuestionCard.tsx`
  - `ui/src/components/ChatView/PlanComposerBar.tsx`
  - `ui/src/components/Dialogue/tools/PlanPreviewCard.tsx`
- 保护测试：
  - `ui/src/components/ChatView/hitlDockFromRows.test.ts`
  - `ui/src/utils/hitlResumeIntent.test.ts`
  - `ui/src/conversation/render/hitlCardModel.test.ts`

## 字段 / 契约来源

### AskUserQuestion

- 题目字段按 `nested.questions → resultMap.questions → tool.questions` 三级回退。
- 状态来自 `questionId` / `status`。
- 提交后本地标记 answered，并记录答案。

### PlanApproval

- 审批入口只有底部 `PlanComposerBar` 一处；时间线中的 `plan_approval` HITL 行只渲染只读
  `PlanPreviewCard`，不再重复渲染交互审批卡。
- 批准 payload 只在用户修改计划时附带 `editedPlanContent`。
- 审批字段从多层 `resultMap` 中取。
- 状态兼容 `approved` / `rejected` / `decided` 多种写法。
- 提交后本地标记 decided，并记录是否 approved。
- 批准后时间线计划卡仍然保留，优先展示 `editedPlanContent`，不会因审批卡消失而留白。
- `ExitPlanMode` 工具行被 `plan_approval` 行取代；右侧计划面板只由用户点击
  “查看完整计划”显式打开，流式自动跟随不会弹出空白 tab。

### DesktopControl

- 请求控制后卡片进入等待态。
- 完成接口回写后本地标记 completed。
- 不能把桌面控制卡片当作普通工具结果打开工作区。

## 默认值与不变量

- HITL yield 会把 SSE 信封置为 `finish`，但 run 不一定结束。
- 三类事件都会被包进嵌套 `resultMap`，实时流和历史回放必须同构。
- 本地标记不能修改原始 chat 对象，必须返回新对象。
- ID 取不到时一律跳过，不能误标另一张卡。
- 审批、回答、桌面控制完成都不能改变其它类型卡片。

## 修改检查清单

- 是否新增字段读取层级？
- 是否兼容旧状态写法？
- 是否保持实时流与回放一致？
- 是否补 hitlDockModel / hitlResumeIntent 测试？
- 是否避免覆盖非目标卡片？
