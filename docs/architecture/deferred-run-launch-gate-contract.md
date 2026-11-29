---
title: 延迟启动闸门契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: case run launch gate
source_zread:
supersedes:
superseded_by:
---

# 延迟启动闸门契约

## 结论

`AgentRunLaunchGate` 把“提交 run”和“真正启动执行”拆开：submit 只登记，等观察者 attach 或超时后再 launch。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunLaunchGate.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunInjectApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/AgentRunLaunchGateTest.java`
- 已知漂移：
  - `docs/architecture/runtime/README.md` 只有一行说明。

## 状态机

- submit：登记 run，但不立即 launch。
- `launchBySession`：同一 session 只触发一次启动。
- immediate gate：在 `defer` 模式下仍可立即启动特定场景。
- cancel：取消后不允许再 launch。
- timeout：等待观察者超时后启动，避免无人订阅时 run 永久挂起。

## 使用场景

- HITL resume：先恢复卡片上下文，再启动后续 run。
- 后台唤醒：先确认 session 能接住投影，再启动。
- AskUser 续跑：避免用户提交答案时重复启动多个 run。

## 关键不变量

- 登记不等于启动。
- 同 session launch 只能成功一次。
- cancel 优先于 launch。
- 超时兜底不能绕过取消判断。
- 前端先订阅流再启动更稳，因为 launch gate 会等待观察者。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
