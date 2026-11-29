---
title: SSE 生命周期与断连检测契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger SSE emitter lifecycle
source_zread:
supersedes:
superseded_by:
---

# SSE 生命周期与断连检测契约

## 适用范围

本文覆盖 trigger 侧 SSE emitter 的长连接、心跳、abort、断连识别和 UTF-8 写出适配，不重复讲业务事件字段。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseLifecycleSupport.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseEmitterUtf8.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseClientDisconnectDetector.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/SseClientDisconnectExceptionResolver.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SseEmitterAgentSessionStreamTest.java`
- 已知漂移：
  - `docs/architecture/runtime/sse-stream.md` 负责业务流，不展开 emitter 生命周期。

## 长连接与心跳

- SSE emitter 使用 7 天长连接超时，避免长任务被空闲超时掐断。
- 心跳是结构化事件，必须经 `AgentSessionStream` 串行发送，保证与业务帧顺序一致。
- 心跳不能输出裸文本，否则前端 JSON.parse 会失败。

## Abort 与断连

- `stream.onAbort()` 触发时关闭 emitter 并清理资源。
- `SseClientDisconnectDetector` 识别客户端断开异常。
- `SseClientDisconnectExceptionResolver` 把断连异常归一为无需告警的结果。
- 三类生命周期回调统一取消 heartbeat，避免 emitter 关闭后继续发送。

## UTF-8 输出

`SseEmitterUtf8` 是唯一 UTF-8 写出适配器，保证中文、emoji 和代理对不会被中间层拆坏。

## 关键不变量

- 心跳与业务帧共用同一串行通道。
- abort 必须关闭 emitter 和 heartbeat。
- 客户端断连不是系统错误。
- UTF-8 写出只能通过统一适配器。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
