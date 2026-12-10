---
title: Session Inbox Payload 编解码契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain session inbox payload
source_zread:
supersedes:
superseded_by:
---

# Session Inbox Payload 编解码契约

## 适用范围

`SessionInboxPayloads` 定义 session inbox 中用户消息与后台通知的 JSON 字段边界。投递与行锁机制见 `docs/architecture/background-wake-and-session-inbox.md`。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPayloads.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/SessionInboxSupport.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxInjectReliabilityTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
- 已知漂移：
  - 稳定文档此前没有承接字段级 payload。

## 用户消息

用户消息 payload 只含 `text`。不要塞入额外控制字段，避免把 inbox 当通用消息总线。

会话队列展示从该 payload 读取 `text`，服务端截断为最多 80 字的 `preview`；
身份仍只认 `itemId / idempotency_key`，`preview` 不能用于取消或去重。

## 后台通知

后台通知字段：

- `taskId`
- `agentId`
- `childSessionId`
- `agentType`
- `description`
- `status`
- `result`
- `errorMsg`
- `totalToolUseCount`
- `totalDurationMs`
- `parentToolUseId`
- `createdAt`

这些字段用于通知合并、子会话定位、工具卡归属和结算展示。

## 坏消息处理

解码失败返回 null。调用方应将 null 视为可丢弃坏消息，记录告警后继续处理其余 inbox 项，不能因为单条坏 payload 阻塞整个队列。

## 关键不变量

- 用户消息 payload 保持最小。
- 后台通知字段集合固定。
- 坏 payload 可丢弃但不可静默污染上下文。
- 子会话与父工具卡归属字段必须保留。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
