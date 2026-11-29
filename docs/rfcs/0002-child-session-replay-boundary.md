---
title: 子会话回放边界
type: decision
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain + case + trigger + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 子会话回放边界

- ADR 编号：`0002`
- 决策状态：`accepted`
- 复审日期：`2026-11-29`

## 背景

多 Agent 协作会产生子会话和后台任务。父会话需要看到子任务状态，但不应把子会话完整上下文当成自己的事实。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskUiSettlementAdapter.java`
- 关键数据表 / 事件字段：`session_inbox`、`childSessionId`、`childRequestId`、`root / parent scope`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
- 已知漂移：UI 结算与账本结算必须分开判断。

## 决策

子 Agent 是协议层真实子会话；子会话通过 root / parent 形成树，但子会话不继承父工作记忆。用户可按子会话独立回放，父会话只消费结算summary 与必要审计字段。

## 备选方案

1. 子 Agent 只是父会话中的临时消息片段。
2. 子会话完全继承父 working memory。
3. 父会话直接读取子会话完整历史并合并展示。

## 为什么选它

真实子会话能隔离工具池、状态和生命周期；独立回放能诊断后台任务；父会话只取结算结果可以避免上下文污染。

## 否决了什么，为什么

- 临时片段无法表达跨 run 和后台结算。
- 继承 working memory 会把父轮次压缩结果错误带入子会话。
- 合并完整历史会放大上下文且破坏归属边界。

## 后果与代价

- 前端需要区分 starting、loading_trace、live、completed_empty、failed 等状态。
- Session Inbox 必须承担跨 run 回传。
- 回放接口需要支持按子会话独立读取。

## 验证证据

- `schema.sql` 的 `session_kind` / `parent_session_id` / `root_session_id`
- `docs/architecture/timeline-render-contract.md`
- zread `14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md`、`27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md`

## 关联代码路径

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/`

## 关联计划

- `docs/plans/active/2026-11-29-documentation-depth-and-evidence-plan.md`
