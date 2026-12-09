---
title: Agent 统一入站协议
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ingress routing + new run + inject + queued + held
source_zread:
supersedes:
superseded_by:
---

# Agent 统一入站协议

## 它解决什么问题

本文说明用户消息进入 Agent 的统一路由协议：协议版本头、新 run、指导注入、排队、held、注入失败、重复请求识别和旧客户端兼容。

## 当前系统怎么做

`AiAgentController` 是 HTTP 入口，`AgentIngressApplicationService` 和 `AgentIngressRoutingPolicy` 决定一条消息是 `new_run`、`injected`、`queued`、`held` 还是 `inject_failed`。`AgentIngressMode` 固化模式枚举。

前端 `agentIngressProtocol.ts` 定义版本头和响应字段，`agentRun.ts` 处理 409 转指导、503 重试和旧客户端兼容。

重复提交的判定分两层：运行中的重复由 `ActiveAgentRunRegistry` 拦截；已经落库的
`requestId` 由 `GptQueryApplicationService` 查账本拦截。因此「POST 已被接受，但 ACK
在网络上丢了」之后，客户端用同一个 `requestId` 重发只会拿到 `accepted`，不会开第二轮 run。

## 模块边界

- `trigger/.../AiAgentController.java`
- `case/.../ingress/AgentIngressApplicationService.java`
- `case/.../ingress/AgentIngressRoutingPolicy.java`
- `case/.../ingress/AgentIngressMode.java`
- `ui/src/services/agentIngressProtocol.ts`
- `ui/src/services/agentRun.ts`

## 主调用链

1. 前端提交用户消息，带协议版本头、设备 ID、Bearer token。
2. Controller 进入 ingress service。
3. 路由策略检查是否已有 active run。
4. 无 active run 时创建 new run。
5. 有 active run 时根据请求类型和状态决定 injected / queued / held。
6. 409 表示当前 run 冲突，前端把消息改投为指导。
7. 503 表示可重试，前端按退避重试。
8. 旧客户端缺少版本头时走兼容分支。

## 关键不变量

- 协议版本头是显式契约，不是可选装饰。
- 重复请求不能创建两个 active run。
- `requestId` 一旦在 `ai_agent_dialogue_run` 存在，重发一律按幂等命中返回 `accepted`；
  这条判断不依赖进程内存，重启后仍然成立。
- 前端只在「结果未知」时复用同一 `requestId` 重发：没有 HTTP 状态（网络错误）或 5xx；
  4xx 是明确失败，不得自动重发。
- 409 必须携带 activeRequestId / activeSessionId，供前端转指导。
- injected 不等于 new run，不能改变 requestId 归属。
- `clientMessageId` 只服务前端乐观 UI 与去重；`requestId` 以 POST 返回值为准，首条提交目标由不可变 `ConversationTarget` 携带。
- queued / held 要有明确恢复路径。
- inject_failed 不能伪装成接受成功。
- 旧客户端兼容不能破坏新协议语义。

## 已知偏差

- `api-reference.md` 只列接口和状态码，本文补的是统一路由语义。

## 相关决策

- 入站路由集中在 case ingress 包。
- 前端和后端共享版本头协议。
- 冲突优先转成指导，而不是直接拒绝用户消息。

## 变更记录

- 2026-12-08：`requestId` 幂等下沉到账本；前端对结果未知的提交复用同一
  `requestId` 有界重发（最多 2 次），避免 ACK 丢失后被用户手动重发成第二轮 run。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressRoutingPolicy.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressMode.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - `ui/src/services/agentIngressProtocol.ts`
  - `ui/src/services/agentRun.ts`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentIngressHttpContractTest.java`
- 修改检查清单：
  - 是否改变版本头或响应字段？
  - 是否改变 409 / 503 语义？
  - 是否让重复请求创建多个 run？
  -是否保持旧客户端兼容？
