---
title: 会话切换 Bootstrap 恢复协议
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: session bootstrap + replay budget + hitl restore
source_zread:
supersedes:
superseded_by:
---

Todo 的写入与持久化不变量见 `docs/reference/session-todo-contract.md`。

# 会话切换 Bootstrap 恢复协议

## 它解决什么问题

本文说明首屏、切换会话、渠道外部 run 刷新时，前端如何通过 bootstrap 接口一次性恢复历史、文件、Todo、三类 HITL pending 和尾部回放。
普通会话的可见轨迹由 canonical 行投影提供，bootstrap 只建控制壳，不再逐 run 补回放。

## 当前系统怎么做

`ConversationSessionBootstrapApplicationService` 聚合这些状态，并受 256KB 内联预算约束。`AgentConversationHistoryController` 暴露 `/sessions/{sessionId}/bootstrap`，支持 `includeFiles` / `includeReplays` 裁剪。

响应中的 `replaysIncluded` 告诉前端哪些尾部回放已经内联；超预算时前端走补拉。前端 `sessionBootstrap.ts` 合并内联回放，`hitlRestore.ts` 恢复 AskUser、PlanApproval、DesktopControl 三类 pending。

## 模块边界

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionBootstrapRespVO.java`
- `ui/src/pages/Home/sessionBootstrap.ts`
- `ui/src/utils/hitlRestore.ts`

## 主调用链

1. 首屏 / 切会话 / 渠道外部 run 刷新触发 bootstrap。
2. 后端聚合历史、文件、Todo、HITL pending、尾部 replay。
3. 按 256KB 预算裁剪内联内容。
4. 前端建控制壳：普通会话直接用摘要页；集群会话再合并 replay。
5. 恢复 persistent Todo 和三类 HITL pending。
6. `replaysIncluded=false` 的部分由前端补拉。

## 关键不变量

- 256KB 是内联预算，不是总历史上限。
- `includeFiles` / `includeReplays` 是降级开关，不改变业务事实。
- Todo 必须恢复持久化状态，不能只恢复展示文本。
- 三类 HITL pending 都要恢复。
- 尾部 replay 不能覆盖 live stream 已有内容。
- 普通会话打开/翻页不同步等待逐 run replay，轨迹只认 canonical 行；
  集群会话仍按 `replaysIncluded` 补拉缺失部分。

## 已知偏差

- `api-reference.md` 只列接口；本文写恢复协议和预算语义。

## 相关决策

- 首屏恢复用一次 bootstrap 聚合，避免多次往返。
- 大 payload 用预算裁剪 + 补拉，不牺牲完整历史。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionBootstrapRespVO.java`
  - `ui/src/pages/Home/sessionBootstrap.ts`
  - `ui/src/utils/hitlRestore.ts`
- 保护测试：
  - `ui/src/pages/Home/sessionBootstrap.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`
- 修改检查清单：
  - 是否改变 bootstrap 聚合内容？
  - 是否改变 256KB 预算？
  - 是否漏恢复任一 HITL pending？
  - 是否影响前端补拉逻辑？
