---
title: 会话偏好持久化契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: model + thinking + thinkingEffort + collaborationMode
source_zread:
supersedes:
superseded_by:
---

# 会话偏好持久化契约

## 它解决什么问题

说明用户在本轮显式选择的模型、思考开关、思考强度和协作模式怎样持久化到会话，以及为什么 null 不代表清空。

## 适用范围

- `ConversationSessionPreferencesApplicationService.upsertPreferences`。
- `DialogueSession` 的四个偏好字段。
- 后台唤醒轮复用会话偏好。
- `/sessions/{sessionId}/preferences` 类更新入口。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionPreferencesApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/DialogueSession.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationSessionPreferencesTest.java`

## 字段 / 契约来源

偏好字段是 `model`、`thinking`、`thinkingEffort`、`collaborationMode`。它们表示“用户在本轮显式选择的值”，与 sessionId、userId、parentSessionId、rootSessionId、title、status 等身份列完全不同。

服务走 `updateSessionPreferences`，SQL 使用 `COALESCE(VALUES(col), col)`：只有传入非 null 才覆盖已有值。四个参数全 null 或 sessionId 空白时直接返回，不产生 DB 调用。

## 默认值与不变量

- null 表示“本轮没传”，不是“清空”。
- 偏好写入不能重写身份列、title、status 或 runCount。
- 子会话也需要持久化 model，以便父 Agent 回收内存上下文后重建运行时选择。
- 后台唤醒轮必须复用会话已有偏好，不能把渠道外部 run 当成全新默认会话。
- `collaborationMode` 的建行默认值由 SQL 管理，偏好服务只做显式更新。

## 修改检查清单

- 是否把 null 改成清空语义？
- 是否误用 `upsertSession` 整行覆盖？
- 是否新增或删除偏好字段？
- 是否同步数据库字典、API 参考和后台唤醒复用逻辑？
