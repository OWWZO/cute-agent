---
title: 排障：人机协作决策后续跑失败
type: runbook
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger + case + domain + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 排障：人机协作决策后续跑失败

## 症状

用户已经回答、批准或交还桌面控制，但页面没有继续，或续跑返回冲突、找不到断点。

## 先检查哪里

1. 决策接口是否成功落库并返回 `resumeRequestId`。
2. `/resume` 是否领取到同一个断点。
3. 原 run 是否为 `WAITING_INPUT`，而不是已经终态。
4. 前端是否把持久化状态压扁后丢失 `persistenceStatus`。
5. 用户上下文与会话归属是否一致。

## 常见原因

- 把“保存决策”和“派发续跑”当成同一步。
- 刷新后只恢复卡片外观，没有恢复持久化状态。
- 重复领取同一个 resume 请求。
- 用 live 帧判断 HITL 是否结束，而不是看账本。

## 对应代码入口

- `AgentAskUserController` 与 HITL 让出异常。
- `WorkingMemoryHydration` 的 resume 分支。
- `domain/agent/service/execute/react` 的让出与续跑节点。
- `ui/src/components/ChatView` 的 HITL 卡片处理。

## 验证方式

- 用最小 HITL case 验证：让出 → 决策落库 → `/resume` → 新 run → SSE 观察 → 账本终态。
- 刷新页面后重复验证恢复路径。

## 回滚或降级方式

- 不重复提交决策；先查 `resumeRequestId` 的状态。
- 续跑失败时保留原会话状态，不伪造成功终态。

## 相关文档

- `docs/architecture/request-flow.md`
- `docs/architecture/data-model.md`
- `docs/architecture/timeline-render-contract.md`
