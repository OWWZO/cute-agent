# Agent 入站网关与统一调度实施计划

> 2026-12-22 王确认免验收，直接归档。

> 状态：Implemented（自动验证完成；待真实联调与最终视觉验收）
>
> 日期：2026-11-16
>
> 范围：统一 Agent 消息入口，保留现有执行链、Session Inbox、SSE 与 Execution Ledger 语义

**Goal:** 在 `Cute-agent-case` 增加一个统一入站应用服务，首期先让全部 Web Agent 入口通过同一套命令校验、并发判断和调度规则进入 Agent；同时保留“新 run 直接启动、已有会话消息可靠投递”的双路径，不把正常 prompt 强制写入 Session Inbox。IM 和真实定时 Job 在后续阶段接入。

**Architecture:** 新增 `AgentIngressApplicationService` 作为应用编排层统一入口。该服务只负责命令规范化、来源识别、幂等键、统一路由和结果映射，具体工作继续委托给现有 `GptQueryApplicationService`、`AgentRunInjectApplicationService` 和 `BackgroundTaskAutoContinuationApplicationService`。首期不新增独立网关微服务、不引入外部 MQ、不更换 SSE 协议、不修改 Execution Ledger 主链。

**Tech Stack:** Java 21、Spring Boot 3.4.3、Spring AI 1.1.4、MyBatis-Plus、JUnit 4、Mockito、React 19、TypeScript、Vitest

---

## 1. 背景

当前项目的 Agent 消息入口分散在多个应用服务中：

- 正常新消息：`GptQueryApplicationService.submitAgentQuery(...)`
- 中途指导：`AgentRunInjectApplicationService.inject(...)`
- 后台子 Agent 完成后的空闲唤醒：`BackgroundTaskAutoContinuationApplicationService.dispatchWake(...)`
- 后台通知落库：`BackgroundSubAgentExecutor.notifyCompletion(...)`

这些入口各自解决了局部问题，但调度决策没有收口：

- 新消息入口需要先尝试创建 run，遇到同会话活跃 run 时由前端执行 409 到 inject 的降级。
- 指导入口负责 Session Inbox 入队、held 判断和唤醒安排。
- 唤醒入口负责判活、500ms 合并窗口和 `run_wake` 控制帧。
- 未来定时任务如果直接调用 `GptQueryApplicationService` 或 `BaseAgent`，容易绕开统一规则。

本次目标不是再写一套执行引擎，而是在现有主链前增加一个薄的“入站命令层”。

### 1.1 术语约定

本文中的“网关”指 **应用层入站网关**，不是网络网关、API Gateway 或浏览器自动化中的 `BskHandshakeGateway`。

为避免和 `infrastructure/gateway` 混淆，代码命名优先使用：

- `AgentIngressApplicationService`
- `AgentIngressCommand`
- `AgentIngressResult`

“Session Inbox”专指数据库表 `ai_agent_session_inbox` 及其投递状态机，不是通用消息中间件。

---

## 2. 核心结论

### 2.1 推荐架构

采用“统一入口，双路径执行”：

```text
主聊天 / 子会话 query / inject
          |
          v
AgentIngressApplicationService
  - 来源识别
  - 命令类型识别
  - 协议版本识别
  - 基础参数校验
  - 幂等键规范化
  - 统一路由
          |
          +--> 新 run
          |      GptQueryApplicationService
          |      -> ActiveAgentRunRegistry
          |      -> AgentRunLaunchGate
          |      -> dispatchExecutor
          |      -> BaseAgent.run()
          |
          +--> 已有会话的可靠消息
                 AgentRunInjectApplicationService
                 -> ai_agent_session_inbox
                 -> BaseAgent 步进边界 drain
                 -> 或 idle wake
```

IM、Job 和 OpenAPI 是后续预留来源，不在首期实现。

### 2.2 不建议的架构

不推荐以下方案：

- 所有正常 prompt 先写 Session Inbox，再统一消费。
- 新增一个独立部署的网关服务，为当前单体增加网络跳转和故障面。
- 把 Session Inbox 扩展成全局调度队列。
- 让入站网关直接执行 LLM、工具或子 Agent。
- 定时任务直接调用 `BaseAgent.run()`。

### 2.3 一句话原则

**所有 Web 来源统一进入 Agent 入站服务；新 run 直接调度；已有会话的可靠投递才进入 Session Inbox。**

---

## 3. 当前实现事实

### 3.1 正常新消息

前端当前调用：

```text
POST /web/api/v1/gpt/queryAgentStreamIncr
```

链路：

```text
AiAgentController
  -> GptQueryApplicationService.submitAgentQuery(...)
  -> ActiveAgentRunRegistry.begin(...)
  -> AgentRunLaunchGate.defer(...)
  -> AgentExecutorSupport.execute(...)
  -> AgentDispatchService.dispatch(...)
  -> BaseAgent.run(...)
```

相关文件：

- `ui/src/services/agentRun.ts:26`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java:50`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java:106`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunLaunchGate.java:41`

正常新消息不经过 Session Inbox。

### 3.1.1 子会话新消息

前端子会话输入框调用：

```text
POST /api/agent/session/{sessionId}/query
```

它复用 `GptQueryApplicationService.submitSessionQuery(...)`，从会话元数据恢复模型和思考档位，同样不经过 Session Inbox。当前子会话请求体没有 `requestId`，这是首期必须补齐的协议字段。

### 3.2 SSE 观察流

前端通过以下接口观察执行过程：

```text
GET /api/agent/session/{sessionId}/stream
```

它只负责后端向前端推送事件，不负责接收 prompt。

相关文件：

- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java:31`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionEventBus.java:4`

### 3.3 中途用户指导

当前前端在父循环仍活跃时调用：

```text
POST /api/agent/run/inject
```

消息写入 `ai_agent_session_inbox`，类型为 `USER_MESSAGE`。

相关文件：

- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java:79`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunInjectApplicationService.java:45`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxItem.java:14`

### 3.4 后台子 Agent 结果

后台子 Agent 完成时：

```text
BackgroundSubAgentExecutor.notifyCompletion(...)
  -> SessionInboxPort.offer(BACKGROUND_NOTIFICATION)
  -> SessionNotificationHub.offer(...)
  -> BackgroundTaskWakePort.onBackgroundTaskCompleted(...)
```

相关文件：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java:321`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java:343`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java:360`

同步子 Agent 不走 Session Inbox，结果直接作为当前工具调用的返回值，见：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java:165`

### 3.5 当前没有业务定时调度器

当前 `trigger/job` 只有包说明，没有真正的任务实现；项目内也没有 `@Scheduled`、Quartz、XXL-Job 的主链实现。

相关文件：

- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/job/package-info.java`

`BackgroundTaskWakeAdapter` 中的单线程调度器只用于会话唤醒合并，不可直接充当业务 cron。

---

## 4. 目标与非目标

### 4.1 目标

- 首期统一全部 Web 入口：主聊天、子会话 query、inject。
- 正常消息继续直接启动 run，不增加 Session Inbox 延迟。
- 同会话已有活跃 run 时，统一由服务端转换为中途指导并写入 Session Inbox。
- 通过 `X-Agent-Ingress-Version: 1` 区分新旧客户端协议。
- 后台子 Agent 通知继续通过现有 Inbox 和唤醒链路。
- 统一 `requestId` 作为自动转指导的幂等键。
- 统一返回状态、错误语义和日志字段。
- 保持现有 URL；新客户端新增可选协议头和子会话 `requestId` 字段。
- 为未来 IM 和定时任务保留统一入站 seam，但本期不实现真实 Job。

### 4.2 非目标

- 不新增独立网关微服务。
- 不引入 Kafka、RabbitMQ、RocketMQ。
- 不把 `ai_agent_session_inbox` 改成全局任务表。
- 不改 Execution Ledger 作为内容事实源的地位。
- 不更换 `AgentRunLaunchGate`、`dispatchExecutor` 或 `BaseAgent` 主循环。
- 不在首期重构 AskUser、PlanApproval、DesktopControl 的所有 resume 路径。
- 不把同步子 Agent 改成 Inbox 投递。
- 不在首期接入 IM。
- 不在首期实现 Spring `@Scheduled`、Quartz 或 XXL-Job。
- 不在首期新增 `ai_agent_ingress_command` 命令收据表。
- 不在首期删除前端现有 409 兜底；至少保留一个稳定发布周期。

---

## 5. 锁定决策

### 5.1 入口与执行分层

- Trigger 只做 HTTP 协议适配、Header/参数提取和响应映射。
- Case 负责入站命令、路由和现有应用服务委托。
- Domain 继续负责 Session Inbox 状态机、活跃 run 和唤醒语义。
- Infrastructure 继续负责数据库、SSE 适配和远端能力。

### 5.2 新消息不走 Inbox

`NEW_TURN` 不先写 Session Inbox。

原因：

- 没有中途插入语义。
- 不需要等待已有 run 释放。
- 不应该承担默认 500ms 合并窗口。
- 不应该多一层数据库状态机和 ACK 失败路径。

### 5.3 同会话并发转换

当任一首期 Web 新 run 入口遇到同会话活跃 run 时：

1. 优先使用 `AgentConcurrentRunException` 返回的 `activeRequestId`。
2. 仅当 `activeSessionId` 与目标会话一致时转换为 `USER_GUIDANCE`。
3. 通过 `AgentRunInjectApplicationService` 写入 Inbox。
4. 自动转换成功时返回 `200 + mode=injected|queued|held`。
5. 自动转换失败时返回 `503 + mode=inject_failed`，并带上 `activeRequestId`。

不同会话的冲突仍返回原 409；鉴权失败仍返回 403。服务端与前端都不得无限重试转换。

首期 Web 新 run 入口包括：

- `POST /web/api/v1/gpt/queryAgentStreamIncr`
- `POST /api/agent/session/{sessionId}/query`

`POST /api/agent/run/inject` 本身继续执行指导投递。

### 5.3.1 新旧客户端协议

- 新前端发送请求头 `X-Agent-Ingress-Version: 1`。
- 不带该请求头的旧客户端继续得到原 409 行为。
- 带协议头时，主聊天和子会话 query 的 `requestId` 必须非空；否则返回 400。
- 子会话 query 请求体新增可选 `requestId`；新前端必须发送，旧客户端可以继续不传。
- 主聊天请求体不新增 `clientMessageId`，服务端自动转指导直接使用 `requestId`。
- 自动转指导使用该次请求的 `requestId` 作为 Session Inbox 幂等键。
- 新前端旧的 409 兜底也发送 `clientMessageId=requestId`，与自动转换保持一致。

### 5.3.2 重复 requestId

- 入站服务发现同 `requestId` 且已有活跃 run 时，直接返回已接受结果，不再次 schedule dispatch。
- 该幂等只在当前进程内成立。
- 进程重启后的跨进程幂等不在首期范围内，作为已知限制记录。

### 5.4 Session Inbox 只负责会话投递

Session Inbox 继续只处理：

- `USER_MESSAGE`
- `BACKGROUND_NOTIFICATION`
- 后续明确新增的定时触发消息类型

不承担：

- 全局任务分片
- 跨会话广播
- 通用死信队列
- Agent 运行历史

### 5.5 入站网关不执行 Agent

`AgentIngressApplicationService` 不能：

- 直接调用 `BaseAgent.run(...)`
- 直接执行业务工具
- 直接操作 Mapper
- 直接持有 `SseEmitter`
- 直接决定具体 LLM 模型实现

它只负责编排现有应用服务和返回统一结果。

### 5.6 首期不做网络网关

当前是模块化单体。统一入口放在 `Cute-agent-case`，通过普通 Spring Bean 调用即可。

只有在未来出现以下条件时，才考虑拆独立网关：

- 多协议接入需要独立扩缩容。
- 网关侧要做统一限流、鉴权、审计和租户隔离。
- 单体部署已无法单独扩展入口层。

### 5.7 首期不实现定时任务

首期不新增 `source=JOB` 或 `SCHEDULED_RUN` 的代码分支；只保留未来接入边界的设计说明，不创建真实 Job、调度器、任务表或任务管理接口。

### 5.8 不做运行时开关

- 不新增 `autobots.agent.ingress.enabled`。
- 不新增服务端并发降级开关。
- 新旧协议通过请求头兼容，不通过配置开关兼容。
- 发布顺序必须是前端先行、后端后发。
- 回滚单位是前后端同一发布批次；后端回滚后，新前端继续通过 409 兜底工作。

---

## 6. 目标架构

### 6.1 逻辑分层

```text
┌──────────────────────────────────────────────┐
│ Trigger                                      │
│ AiAgentController / AgentSessionQueryController│
│ AgentRunController                           │
│ 只做协议转换、Header/参数提取、响应映射       │
└──────────────────────┬───────────────────────┘
                       │ AgentIngressCommand
┌──────────────────────▼───────────────────────┐
│ Case                                         │
│ AgentIngressApplicationService                │
│ AgentIngressRoutingPolicy                     │
│ 统一路由、幂等、来源、命令类型、结果          │
└──────────────┬───────────────────────────────┘
               │
       ┌───────┴──────────────────────┐
       │                              │
┌──────▼──────────────┐      ┌────────▼─────────────────┐
│ GptQueryApplication │      │ AgentRunInjectApplication│
│ Service             │      │ Service                  │
│ 新 run              │      │ Inbox 投递/唤醒          │
└──────┬──────────────┘      └────────┬─────────────────┘
       │                              │
┌──────▼──────────────┐      ┌────────▼─────────────────┐
│ ActiveRun/LaunchGate│      │ ai_agent_session_inbox   │
│ dispatchExecutor    │      │ BaseAgent drain / wake   │
└─────────────────────┘      └──────────────────────────┘
```

### 6.2 路由矩阵

| 命令类型 | 客户端协议 | 当前会话状态 | 路由 | HTTP 结果 |
|---|---|---|---|
| `NEW_TURN` | 旧客户端，无协议头 | 无活跃 run | 直接创建新 run | 200，原响应 |
| `NEW_TURN` | 旧客户端，无协议头 | 同会话有活跃 run | 返回原并发冲突 | 409 |
| `NEW_TURN` | 新客户端，协议头 v1 | 无活跃 run | 直接创建新 run | 200，原响应 |
| `NEW_TURN` | 新客户端，协议头 v1 | 同会话有活跃 run | 转换为 `USER_GUIDANCE` | 200 + `mode` |
| `NEW_TURN` | 新客户端，协议头 v1 | 其他会话有活跃 run | 拒绝，不串会话 | 409/403 |
| `USER_GUIDANCE` | 任意 | run 尚未收尾 | 写 Inbox，步进边界 drain | 200 queued |
| `USER_GUIDANCE` | 任意 | run 已收尾/空闲 | 写 Inbox，安排 wake | 200 queued |
| `USER_GUIDANCE` | 任意 | 会话已停止 | `HELD` | 200 held |

首期不接收外部 `SCHEDULED_RUN` 请求。

后台子 Agent 通知和 HITL/审批 resume 继续走现有路径，不经过 `AgentIngressApplicationService`。

### 6.3 新消息流程

```text
POST /web/api/v1/gpt/queryAgentStreamIncr
  -> AiAgentController
  -> AgentIngressApplicationService.submit(NEW_TURN)
  -> GptQueryApplicationService.submitAgentQuery(...)
  -> ActiveAgentRunRegistry.begin(...)
  -> AgentRunLaunchGate.defer(...)
  -> dispatchExecutor
  -> BaseAgent.run(...)
```

调用方收到 `accepted` 只表示命令已接受，并不表示 Agent 执行完成。子会话入口复用同一链路，但命令来源仍标记为 `WEB`，入口类型标记为 `SESSION_QUERY` 或通过 `commandOrigin` 区分。

### 6.4 并发降级流程

```text
新客户端请求
  -> X-Agent-Ingress-Version: 1
  -> AgentIngressApplicationService.submit(NEW_TURN)
  -> 同 requestId 已有活跃 run？
       |
       +-- 是：返回 DUPLICATE / accepted，不再 dispatch
       |
       +-- 否：submitAgentQuery(...)
       |
       +-- 成功：返回 NEW_RUN_ACCEPTED
       |
       +-- AgentConcurrentRunException
              |
              +-- activeSessionId == command.sessionId
              |      -> inject(activeRequestId, idempotencyKey=requestId)
              |      -> 成功：200 + INJECTED / QUEUED / HELD
              |      -> 失败：503 + inject_failed
              |
              +-- 其他会话
                     -> 原 409/403
```

旧客户端不带协议头时，继续走原 409 路径，由现有前端兜底调用 inject。

新前端收到 `503 + inject_failed` 时，只允许使用同一个 `requestId` 自动重试一次；再次失败后提示用户。

### 6.5 已有会话投递流程

```text
AgentIngressApplicationService.submit(USER_GUIDANCE)
  -> AgentRunInjectApplicationService.inject(...)
  -> SessionInboxPort.offer(USER_MESSAGE)
  -> 判活
       |
       +-- active run 未收尾：BaseAgent 下一步 drain
       +-- idle：BackgroundTaskWakeAdapter 合并后 wake
       +-- stopped/held：等待用户确认
```

### 6.6 前端收到 `200 + mode` 的处理

主聊天：

- `mode=injected`：回滚乐观消息壳，不再打开新 SSE，提示“已作为指导发送”。
- `mode=queued`：回滚乐观消息壳，不再创建新 run；如果有 `activeRequestId` 且当前未观察该流，则绑定到活跃流。
- `mode=held`：回滚乐观消息壳，提示需要用户确认后继续。
- `mode=new_run` 或没有 `mode`：保持现有新 run 流程。

子会话 query：

- `mode=injected/queued`：清空输入，不创建新的子会话消息壳，把 `activeRequestId` 交给父组件绑定已有流。
- `mode=held`：清空输入并提示等待确认。
- 普通新 run：继续使用响应中的 `requestId`。

前端旧 409 兜底：

- 收到 409 时继续调用 inject。
- 兜底调用必须发送 `clientMessageId=requestId`，不能重新生成幂等键。
- 该兜底至少保留一个稳定发布周期。

---

## 7. 命令模型

### 7.1 `AgentIngressCommand`

建议新增应用层命令对象，不直接把 Trigger VO 传入 Case：

```java
public class AgentIngressCommand {
    private String source;
    private String type;
    private String commandOrigin;
    private Integer protocolVersion;
    private String userId;
    private String sessionId;
    private String requestId;
    private String clientMessageId;
    private String idempotencyKey;
    private String query;
    private String model;
    private Boolean thinking;
    private String thinkingEffort;
    private Integer deepThink;
    private Boolean forcePlanMode;
    private String traceId;
    private GptQueryCommand gptQueryCommand;
    private SessionPreferences preferences;
}
```

### 7.2 来源枚举

首期建议值：

- `WEB`

来源只用于路由和观测，不直接改变 Agent 执行策略。

首期预留但不实现的来源：`CHANNEL`、`JOB`、`OPEN_API`、`SYSTEM`。只有在对应适配器真正落地时才加入可构造值，避免产生未使用分支。

### 7.3 命令类型枚举

首期建议值：

- `NEW_TURN`
- `USER_GUIDANCE`

后台子 Agent 的 `BACKGROUND_NOTIFICATION` 继续由 Domain 内部通知链路写入 Session Inbox，不进入 Web 入站命令枚举。

首期不实现 `SCHEDULED_RUN` 和 `SCHEDULED_MESSAGE`；未来接入定时任务时再新增。

### 7.4 命令复用原则

- `NEW_TURN` 最终转换为现有 `GptQueryCommand`。
- `USER_GUIDANCE` 继续调用现有 `AgentRunInjectApplicationService`。
- 主聊天和子会话 query 都通过 `NEW_TURN` 进入，但保留 `commandOrigin=MAIN_CHAT|SESSION_QUERY` 供日志和测试区分。
- 自动转指导时使用 `requestId` 作为 `idempotencyKey`。
- 不复制一套新的 `AgentExecutionCommand` 字段语义。

---

## 8. 返回模型

### 8.1 `AgentIngressResult`

```java
public class AgentIngressResult {
    private String status;
    private String mode;
    private String sessionId;
    private String requestId;
    private String clientMessageId;
    private String activeRequestId;
    private boolean accepted;
    private boolean queued;
    private boolean held;
    private boolean wakeScheduled;
    private boolean retryable;
    private boolean duplicate;
    private String message;
}
```

### 8.2 状态枚举

- `NEW_RUN_ACCEPTED`
- `INJECTED`
- `QUEUED`
- `HELD`
- `DUPLICATE`
- `REJECTED`
- `INVALID_REQUEST`
- `INJECT_FAILED`

### 8.3 `mode` 枚举

- `new_run`
- `injected`
- `queued`
- `held`
- `inject_failed`

`status` 用于服务端内部语义，`mode` 用于新旧 Web 客户端兼容处理。两者不能混用。
自动转指导失败时，服务端返回 `status=INJECT_FAILED`、`mode=inject_failed` 和
`retryable=true`；客户端只能在复用原 `requestId` 的前提下自动重试一次。

`inject` 应用服务必须返回稳定的 `mode`，网关不得通过解析 `message` 文案判断投递状态：

- 直接送入活跃 run 的下一步：`injected`
- 已持久化并等待下一步或唤醒：`queued`
- 自动唤醒暂停或 run 已停止：`held`
- 旧兼容路径的“父 run 已结束，请改发新消息”：`new_run`

### 8.4 兼容原则

旧客户端不带 `X-Agent-Ingress-Version` 时保持原响应：

- 新消息接口继续返回 `accepted/sessionId/requestId`。
- inject 接口继续返回 `accepted/queued/held/wakeScheduled/message`。

新客户端带 `X-Agent-Ingress-Version: 1` 时，在保留原字段的基础上增加：

- `mode`
- `activeRequestId`
- `clientMessageId`
- `retryable`，用于 `503 inject_failed` 判断是否允许一次重试

`AgentIngressResult` 在 Case 内部使用，由 Controller 映射为带版本的响应。不得通过删除旧字段的方式实现新协议。

---

## 9. 组件设计

### 9.1 `AgentIngressApplicationService`

职责：

- 接收统一命令。
- 校验命令类型、来源、协议版本和必要字段。
- 规范化 `clientMessageId`/`idempotencyKey`，新 run 自动转指导时固定使用 `requestId`。
- 识别新 run 和中途指导。
- 检测同 `requestId` 的活跃 run，避免重复 dispatch。
- 调用现有应用服务。
- 把异常和返回结果映射为 `AgentIngressResult`。

建议接口：

```java
public interface IAgentIngressApplicationService {
    AgentIngressResult submit(AgentIngressCommand command);
}
```

### 9.2 `AgentIngressRoutingPolicy`

建议先做纯函数或轻量 Bean，不直接依赖数据库：

```text
resolve(command) -> NEW_RUN / GUIDANCE / DUPLICATE / REJECT
```

好处：

- 路由规则可独立单测。
- 不在 Controller 里堆 if/else。
- 不把网关做成 god service。

### 9.3 与现有服务的关系

- `AgentIngressApplicationService`
  - 首期面向全部 Web 来源的统一入口。
- `GptQueryApplicationService`
  - 继续负责新 run 的鉴权、偏好、ActiveRun、LaunchGate 和投影。
- `AgentRunInjectApplicationService`
  - 继续负责 Inbox 投递、held 和唤醒。
- `BackgroundTaskAutoContinuationApplicationService`
  - 继续负责空闲唤醒和 `run_wake`。
- `BackgroundSubAgentExecutor`
  - 继续负责后台子 Agent 完成通知。

### 9.4 鉴权策略

第一阶段：

- Web Controller 保留现有鉴权；网关只接收已鉴权请求。
- `GptQueryApplicationService` 和 `AgentRunInjectApplicationService` 保留现有会话校验。
- 入站网关只做命令级基本校验，不复制领域鉴权。
- 新协议头存在但 `requestId` 缺失时返回 400，不进入鉴权后的业务链路。

第二阶段：

- 把统一来源鉴权下沉到 `AgentIngressApplicationService` 或其协作者。
- 现有应用服务只接收已确认的命令。
- 每次迁移一个入口，必须补齐回归测试。

---

## 10. 定时任务后续边界

首期不实现定时任务代码，只保留以下后续设计约束：

- 定时任务是新的 Trigger 来源，不是新的 Agent 执行引擎。
- Trigger/Job 只构造 `AgentIngressCommand`，不直接调用 `BaseAgent`。
- 定时任务必须显式设置任务 owner 或系统任务用户，不能依赖 HTTP 请求遗留的 `UserRequestContext`。
- 默认忙时策略必须为 `SKIP_IF_BUSY`，避免打断用户当前会话。
- 多实例调度必须使用带抢占能力的调度器或数据库锁。
- 任务幂等键至少包含 `scheduledJobId + scheduledFireAtMs`。
- 当前 `BackgroundTaskWakeAdapter` 的单 JVM 调度器不能替代业务 cron。

只有在定时任务需求正式进入排期后，才新增 `SCHEDULED_RUN` 或 `SCHEDULED_MESSAGE` 命令类型、任务适配器和持久化任务表。

---

## 11. 文件变更地图

### 11.1 首期创建

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/IAgentIngressApplicationService.java`
  - 统一入站应用服务接口。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java`
  - 实现命令路由和现有服务委托。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java`
  - 应用层入站命令。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressResult.java`
  - 统一结果。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressSource.java`
  - 来源枚举。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressType.java`
  - 类型枚举。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressProtocol.java`
  - 协议头和版本常量。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressRoutingPolicy.java`
  - 路由规则。
- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationServiceTest.java`
  - 路由和委托测试。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/ingress/AgentIngressHttpContractTest.java`
  - 新旧客户端协议、HTTP 响应和幂等测试。
- `ui/src/components/ChatView/agentIngressResult.ts`
  - 新协议 `mode`、`activeRequestId`、`retryable` 的解析和类型守卫。
- `ui/src/components/ChatView/agentIngressResult.test.ts`
  - 新旧响应兼容测试。

### 11.2 首期修改

- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - 新消息入口改为调用入站服务。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionQueryController.java`
  - 子会话 query 改为调用入站服务，并读取可选 `requestId`。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java`
  - inject 入口改为调用入站服务。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/AgentSessionQueryReqVO.java`
  - 新增可选 `requestId`。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
  - 增加同 `requestId` 活跃 run 的重复 dispatch 防护和测试 seam，不改变主链语义。
- `ui/src/services/agentRun.ts`
  - 发送 `X-Agent-Ingress-Version: 1`，解析 `mode/activeRequestId/retryable`。
- `ui/src/services/agentConversation.ts`
  - 子会话 query 发送 `requestId` 和协议头。
- `ui/src/components/ChatView/useConversationStream.ts`
  - 处理 `200 + mode`、`503 inject_failed` 一次重试，并保留 409 兜底。
- `ui/src/components/Dialogue/SubAgentSessionComposer.tsx`
  - 处理子会话 `mode=injected/queued/held`，不再伪造新 run。

### 11.3 定时任务阶段创建

- 首期不创建任何 Job、调度器、任务表或任务管理接口。
- 未来新增文件必须等待定时任务需求正式确认后，再单独补充文件地图。

---

## 12. 实施任务

### Task 0：锁定当前行为

**目的：** 在重构入口前固定现有响应、Inbox 和并发语义。

**Files:**

- Create: `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationServiceTest.java`
- Modify: `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxInjectReliabilityTest.java`
- Modify: `Cute-agent-app/src/test/java/org/wwz/ai/test/stream/BackgroundStreamSettleTest.java`

**Steps:**

- [ ] 为新消息增加“成功时只调用新 run 服务、不写 Inbox”的特征测试。
- [ ] 为同会话 409 增加“能够转换到 inject”的特征测试。
- [ ] 为不同会话 409 增加“不得串会话注入”的测试。
- [ ] 为 `USER_GUIDANCE` 增加 active、idle、stopped 三种状态测试。
- [ ] 为后台通知增加 `BACKGROUND_NOTIFICATION` 写入与 wake 测试。
- [ ] 为主聊天、子会话 query、inject 三个 HTTP 入口各增加至少一条现有响应测试。
- [ ] 运行测试并确认全部通过，且未改业务代码。

**Verify:**

```powershell
mvn -pl Cute-agent-case test -Dskip.tests=false
mvn -pl Cute-agent-app test -DskipTests=false -Dtest=SessionInboxInjectReliabilityTest,BackgroundStreamSettleTest
```

### Task 1：新增命令与结果模型

**Files:**

- Create: `AgentIngressCommand.java`
- Create: `AgentIngressResult.java`
- Create: `AgentIngressSource.java`
- Create: `AgentIngressType.java`
- Create: `IAgentIngressApplicationService.java`
- Create: `AgentIngressProtocol.java`

**Steps:**

- [ ] 命令对象只承载入站信息，不放入 `SseEmitter`、Mapper、`AgentContext`。
- [ ] 结果对象统一表达 `status/mode/accepted/queued/held/wakeScheduled/retryable`。
- [ ] 枚举使用字符串值，避免把运行时枚举和 HTTP 状态混用。
- [ ] 新增协议版本常量 `X-Agent-Ingress-Version: 1`。
- [ ] 主聊天和子会话 query 共用 `NEW_TURN`，通过 `commandOrigin` 区分来源。
- [ ] 自动转指导固定使用 `requestId` 作为幂等键。
- [ ] 为缺失字段和非法类型增加单元测试。

**Verify:**

- [ ] `mvn -pl Cute-agent-case test -Dskip.tests=false`
- [ ] 新模型不依赖 `trigger` 或 `infrastructure`。

### Task 2：实现入站路由服务

**Files:**

- Create: `AgentIngressRoutingPolicy.java`
- Create: `AgentIngressApplicationService.java`

**Steps:**

- [ ] `NEW_TURN` 调用 `GptQueryApplicationService.submitAgentQuery(...)` 或 `submitSessionQuery(...)`。
- [ ] `USER_GUIDANCE` 调用 `AgentRunInjectApplicationService.inject(...)`。
- [ ] `NEW_TURN` 捕获 `AgentConcurrentRunException` 后按 session 校验转换。
- [ ] 所有委托结果映射为 `AgentIngressResult`。
- [ ] 路由服务不直接访问 Mapper、`BaseAgent`、`SseEmitter`。
- [ ] 增加同 `requestId` 活跃 run 检测，重复请求不再 dispatch。
- [ ] 增加协议头判断：旧客户端返回原 409，新客户端返回 200 模式。
- [ ] 增加自动转指导成功和 `503 inject_failed` 的测试。
- [ ] 增加参数化测试覆盖 6.2 的路由矩阵。

**关键约束：**

- 服务端并发降级只转换同一会话的活跃 run。
- 转换后的 `idempotencyKey` 必须使用原请求 `requestId`。
- 转换失败不得吞掉原始异常语义。
- 不把 `NEW_TURN` 无条件下沉到 Session Inbox。
- 协议头存在但 `requestId` 为空时返回 400。
- 不实现任何定时任务分支。

**Verify:**

```powershell
mvn -pl Cute-agent-case test -Dskip.tests=false -Dtest=AgentIngressApplicationServiceTest
```

### Task 3：迁移 Web 新消息入口

**Files:**

- Modify: `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`

**Steps:**

- [ ] Controller 只做 VO 到 `AgentIngressCommand` 的转换。
- [ ] 继续保留现有 URL、HTTP 方法和旧客户端 JSON 响应结构。
- [ ] 将 `source` 设置为 `WEB`，将 `type` 设置为 `NEW_TURN`。
- [ ] 读取 `X-Agent-Ingress-Version`，写入 `protocolVersion`。
- [ ] 旧客户端不带协议头时保留现有 409 异常映射。
- [ ] 新客户端自动转指导时映射为 `200 + mode`。
- [ ] 新客户端转换失败时映射为 `503 + mode=inject_failed`。
- [ ] 将 `AgentExecutorBusyException` 映射保持不变。
- [ ] 新增 HTTP 兼容测试，验证旧、新客户端分别走不同分支。

**Verify:**

```powershell
mvn -pl Cute-agent-trigger test -Dskip.tests=false
mvn -pl Cute-agent-app test -DskipTests=false -Dtest=AgentIngressHttpContractTest
```

### Task 4：迁移子会话 query 入口

**Files:**

- Modify: `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionQueryController.java`
- Modify: `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/AgentSessionQueryReqVO.java`
- Modify: `ui/src/services/agentConversation.ts`
- Modify: `ui/src/components/Dialogue/SubAgentSessionComposer.tsx`

**Steps:**

- [ ] `AgentSessionQueryReqVO` 新增可选 `requestId`。
- [ ] 新前端生成并发送 `requestId` 和 `X-Agent-Ingress-Version: 1`。
- [ ] 旧客户端不传 `requestId`、不带协议头时继续走原 409。
- [ ] 新客户端同会话冲突时自动转指导并返回 `200 + mode`。
- [ ] 子会话输入框收到 `mode=injected/queued` 时清空输入，不创建新消息壳。
- [ ] 子会话输入框将 `activeRequestId` 交给父组件绑定已有流。
- [ ] 增加主聊天和子会话行为对称性测试。

**Verify:**

```powershell
mvn -pl Cute-agent-trigger test -Dskip.tests=false
pnpm --dir ui test -- SubAgentSessionComposer
```

### Task 5：迁移 inject 入口

**Files:**

- Modify: `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java`

**Steps:**

- [ ] 保留 `sessionId`、`requestId`、`text`、`clientMessageId` 的现有校验。
- [ ] 将命令类型设置为 `USER_GUIDANCE`。
- [ ] 继续返回现有 `accepted/queued/held/wakeScheduled/message` 字段。
- [ ] 明确 `new_run` 兼容路径：只用于旧客户端，不改变新客户端自动转指导语义。
- [ ] 增加 stopped、held、idle、active 四种 HTTP 测试。

**Verify:**

```powershell
mvn -pl Cute-agent-trigger test -Dskip.tests=false
mvn -pl Cute-agent-app test -DskipTests=false -Dtest=SessionInboxInjectReliabilityTest
```

### Task 6：前端新协议和一次重试

**Files:**

- Modify: `ui/src/services/agentRun.ts`
- Modify: `ui/src/services/agentConversation.ts`
- Modify: `ui/src/components/ChatView/useConversationStream.ts`
- Modify: `ui/src/components/ChatView/agentIngressResult.ts`
- Modify: `ui/src/components/ChatView/agentIngressResult.test.ts`

**Steps:**

- [ ] 所有新前端请求发送 `X-Agent-Ingress-Version: 1`。
- [ ] 主聊天和子会话 query 都解析 `mode/activeRequestId/retryable`。
- [ ] `mode=injected` 时回滚乐观消息壳，不打开新 SSE。
- [ ] `mode=queued` 时回滚乐观消息壳，必要时绑定 `activeRequestId` 的已有流。
- [ ] `mode=held` 时回滚并提示等待确认。
- [ ] `503 inject_failed` 只自动重试一次，复用同一个 `requestId`。
- [ ] 旧 409 兜底继续保留，发送 `clientMessageId=requestId`。
- [ ] 增加新后端/旧后端、成功/503/409 四种组合测试。

**Verify:**

```powershell
pnpm --dir ui test -- useConversationStream agentIngressResult
pnpm --dir ui lint
```

### Task 7：前端子会话界面

**Files:**

- Modify: `ui/src/components/Dialogue/SubAgentSessionComposer.tsx`
- Modify: `ui/src/components/Dialogue/useSubAgentSession.ts`

**Steps:**

- [ ] `mode=injected/queued` 时清空输入，不创建新子会话消息。
- [ ] 把 `activeRequestId` 交给父组件绑定已有流。
- [ ] `mode=held` 显示等待确认提示。
- [ ] 普通新 run 继续使用响应 `requestId`。
- [ ] 覆盖“已有活跃 run”与“没有活跃 run”两种 UI 测试。

**Verify:**

```powershell
pnpm --dir ui test -- SubAgentSessionComposer useSubAgentSession
pnpm --dir ui build
```

### Task 8：可观测性、文档和验收

**Files:**

- Modify: `docs/superpowers/plans/2026-11-16-agent-ingress-gateway-plan.md`
- Modify: `Cute-agent-case/CLAUDE.md`
- Modify: `Cute-agent-trigger/CLAUDE.md`

**Steps:**

- [ ] 在日志中统一输出 `ingress.command`、`ingress.source`、`ingress.result`。
- [ ] 记录命令进入、路由决定、执行委托和最终状态。
- [ ] 不在日志中打印完整 query、token 或附件内容。
- [ ] 更新模块文档的入口说明，避免继续把 Controller 当唯一应用入口。
- [ ] 标明 Session Inbox 仍然只是投递队列。
- [ ] 记录新旧协议命中量、自动转指导成功量、503 量和 409 兜底量。
- [ ] 确认三个 Web 入口均通过 `AgentIngressApplicationService`。
- [ ] 确认 IM、Job、resume 未在首期发生行为变化。
- [ ] 生成发布检查清单和回滚检查清单。

---

## 13. 测试计划

### 13.1 单元测试

- [ ] 入站命令字段校验。
- [ ] 来源和类型映射。
- [ ] 协议头版本映射。
- [ ] 新协议头存在但 `requestId` 为空时返回 400。
- [ ] 新 run 不写 Inbox。
- [ ] 同会话活跃 run 转换为指导。
- [ ] 不同会话活跃 run 不转换。
- [ ] 自动转指导使用 `requestId` 作为 Inbox 幂等键。
- [ ] 同 `requestId` 不重复 dispatch。
- [ ] `503 inject_failed` 带 `retryable=true`。
- [ ] `HELD` 状态不被 wake。
- [ ] 网关异常映射为明确结果。

### 13.2 集成测试

- [ ] `POST /web/api/v1/gpt/queryAgentStreamIncr` 旧客户端无协议头时保持 409。
- [ ] `POST /web/api/v1/gpt/queryAgentStreamIncr` 新客户端同会话冲突返回 200 模式。
- [ ] `POST /api/agent/session/{sessionId}/query` 新旧协议行为与主聊天一致。
- [ ] `POST /api/agent/run/inject` 响应兼容。
- [ ] 跨会话冲突始终返回 409/403，不发生注入。
- [ ] `inject_failed` 返回 503 并允许一次重试。
- [ ] 活跃 run 下一步 drain。
- [ ] idle run 500ms 合并窗口唤醒。
- [ ] 后台通知先持久化再 wake。
- [ ] 进程内存 Hub 不替代数据库 Inbox。
- [ ] 同一会话不产生两个并行主 run。

### 13.3 前端测试

- [ ] `useConversationStream` 仍能处理 409。
- [ ] 新前端发送 `X-Agent-Ingress-Version: 1`。
- [ ] 主聊天收到 `mode=injected/queued/held` 时回滚乐观消息壳。
- [ ] `mode=injected/queued` 不打开新 SSE，必要时绑定 `activeRequestId`。
- [ ] `503 inject_failed` 只自动重试一次，并复用同一个 `requestId`。
- [ ] 子会话输入框不会把 `mode=injected` 当成新 run。
- [ ] 新消息正常打开 SSE 观察流。
- [ ] inject 成功、held、new_run 三种状态保持现有 UI 行为。
- [ ] 不改变 TimelineItem 的显示语义。

### 13.4 验证命令

```powershell
mvn -pl Cute-agent-case test -Dskip.tests=false
mvn -pl Cute-agent-trigger test -Dskip.tests=false
mvn -pl Cute-agent-app test -DskipTests=false
pnpm --dir ui test
pnpm --dir ui lint
pnpm --dir ui build
```

如果只验证本次最小闭环，先执行：

```powershell
mvn -pl Cute-agent-case test -Dskip.tests=false -Dtest=AgentIngressApplicationServiceTest
mvn -pl Cute-agent-app test -DskipTests=false -Dtest=SessionInboxInjectReliabilityTest,AgentRunControllerTest
pnpm --dir ui test -- useConversationStream agentIngressResult SubAgentSessionComposer
```

---

## 14. 可观测性

### 14.1 必须记录

- `ingress.source`
- `ingress.type`
- `ingress.commandOrigin`
- `ingress.protocolVersion`
- `ingress.sessionId`
- `ingress.requestId`
- `ingress.clientMessageId`
- `ingress.activeRequestId`
- `ingress.result`
- `ingress.mode`
- `ingress.queued`
- `ingress.held`
- `ingress.wakeScheduled`
- `ingress.retryable`
- `ingress.duplicate`
- `ingress.elapsedMs`

### 14.2 禁止记录

- 完整用户 prompt 原文
- Access Token、Cookie、设备密钥
- 附件二进制或完整路径
- 未经脱敏的工具输出

### 14.3 推荐日志事件

```text
agent.ingress.received
agent.ingress.routed
agent.ingress.delegated
agent.ingress.accepted
agent.ingress.queued
agent.ingress.held
agent.ingress.rejected
```

---

## 15. 发布与回滚

### 15.1 发布顺序

1. 先发布新前端。
   - 发送 `X-Agent-Ingress-Version: 1`。
   - 同时兼容新后端 200 模式和旧后端 409。
   - 保留旧 409 inject 兜底。
2. 再发布后端。
   - 新协议客户端启用服务端自动转指导。
   - 无协议头旧客户端继续返回 409。
3. 观察一个稳定发布周期。
4. 用独立变更删除旧 409 兜底。

### 15.2 开关策略

- 不新增运行时 ingress 开关。
- 新旧行为通过请求头区分，不通过配置区分。
- 不新增服务端并发降级开关。

### 15.3 回滚策略

- 前端回滚：恢复旧前端，旧前端不带协议头，后端继续返回原 409。
- 后端回滚：恢复旧后端，新前端继续通过 409 兜底调用 inject。
- 回滚不得删除已保存到 Inbox 的消息。
- 回滚不得改变 `ai_agent_session_inbox` 的状态含义。
- 前后端发布必须可分别回滚，但不要求配置开关。

---

## 16. 风险与缓解

### 风险 1：网关变成 god service

**缓解：** 保持 `AgentIngressApplicationService` 只做路由和委托；复杂规则放到 `AgentIngressRoutingPolicy`，执行继续由现有服务负责。

### 风险 2：正常消息被错误写入 Inbox

**缓解：** 为 `NEW_TURN idle` 增加显式测试和 mock 验证，断言没有调用 `SessionInboxPort.offer(...)`。

### 风险 3：服务端和前端重复降级

**缓解：** 新后端只在请求带协议头时自动转换；新前端保留旧 409 兜底兼容旧后端；自动转换和兜底统一使用 `requestId` 作为幂等键。

### 风险 4：不同会话被错误注入

**缓解：** 转换前必须比较 `activeSessionId` 和 `command.sessionId`，并使用现有会话鉴权。

### 风险 5：新旧前端版本并存

**缓解：** 新前端先发布并兼容 200/409；旧前端不带协议头时后端继续返回 409。必须按第 15 节顺序发布，不做后端先行。

### 风险 6：同 requestId 跨进程重复

**缓解：** 首期只保证单进程内不会重复 dispatch；进程重启后的重复提交作为已知限制。接入外部 API 或定时任务前必须新增持久化命令收据。

### 风险 7：Session Inbox 语义被泛化

**缓解：** 保持 Inbox 只负责会话投递；新增类型必须同时定义状态、可见性、wake 和补投语义。

### 风险 8：子会话 requestId 缺失

**缓解：** 新协议头存在时 `requestId` 必须非空并返回 400；旧客户端不带协议头时继续使用原服务端生成逻辑。

### 风险 9：自动转指导后前端误开新 SSE

**缓解：** 新前端必须解析 `mode`；`injected/queued` 不创建新 run，不打开新 SSE，只在没有绑定活跃流时绑定 `activeRequestId`。

---

## 17. 验收标准

- [ ] 正常首条 prompt 仍然不写 Session Inbox。
- [ ] 主聊天、子会话 query、inject 三个 Web 入口都经过 `AgentIngressApplicationService`。
- [ ] 旧客户端不带 `X-Agent-Ingress-Version` 时继续得到原 409 行为。
- [ ] 新客户端带协议头时，同会话活跃 run 自动转换为指导并返回 `200 + mode`。
- [ ] 新客户端协议头存在但 `requestId` 为空时返回 400。
- [ ] 主聊天和子会话 query 自动转指导都使用原 `requestId` 作为幂等键。
- [ ] 同 `requestId` 已活跃时不会重复 dispatch。
- [ ] 不同会话的活跃 run 永远不会被误注入。
- [ ] 跨会话冲突继续返回 409/403。
- [ ] `inject_failed` 返回 503、`mode=inject_failed` 和 `retryable=true`。
- [ ] 新前端对 503 只重试一次，并复用同一个 `requestId`。
- [ ] 新前端收到 `mode=injected/queued/held` 时不会打开新的 SSE。
- [ ] 子会话输入框不会把自动转指导误认为新 run。
- [ ] 旧 409 兜底至少保留一个稳定发布周期。
- [ ] 中途指导仍支持 active、idle、stopped 三种状态。
- [ ] 后台子 Agent 结果仍能唤醒空闲会话。
- [ ] 入站服务不直接调用 `BaseAgent`、Mapper 或 `SseEmitter`。
- [ ] Execution Ledger 仍是执行内容唯一事实源。
- [ ] Session Inbox 仍是消息投递事实源，而不是第二套对话历史。
- [ ] 所有新增路径有单元测试和至少一条集成测试。
- [ ] 前端先发、后端后发的发布顺序完成，前后端可分别回滚。
- [ ] 首期没有新增定时任务、IM 接入、命令收据表或运行时 ingress 开关。

---

## 18. 已收敛决策

1. 首期统一全部 Web 入口，不接 IM。
2. 网关是 Case 层薄应用服务，不拆独立微服务。
3. 新 run 直接启动，只有中途指导走 Session Inbox。
4. 同会话冲突统一由服务端自动转指导。
5. 新客户端通过 `X-Agent-Ingress-Version: 1` 启用新协议。
6. 旧客户端不带协议头时继续返回 409。
7. 自动转指导使用 `requestId` 作为 Inbox 幂等键。
8. 子会话 query 新增可选 `requestId`。
9. 自动转指导成功返回 `200 + mode`，失败返回 `503 + inject_failed`。
10. 新前端对 503 只自动重试一次。
11. 同 `requestId` 已活跃时不重复 dispatch。
12. 不新增运行时 ingress 开关。
13. 发布顺序为前端先行、后端后发。
14. 旧 409 兜底至少保留一个稳定发布周期。
15. 首期不实现定时任务、不新增命令收据表。

---

## 19. 推荐实施顺序

```text
Task 0 固定现状
  -> Task 1 命令模型
  -> Task 2 路由服务
  -> Task 3 主聊天入口迁移
  -> Task 4 子会话 query 迁移
  -> Task 5 inject 入口迁移
  -> Task 6 前端新协议和一次重试
  -> Task 7 前端子会话界面
  -> Task 8 观测、文档和验收
```

实现完成后再按以下顺序发布：

1. 发布新前端并保留 409 兜底。
2. 发布新后端并启用协议头分支。
3. 观察新旧协议、自动转指导、503 和 409 兜底指标。
4. 一个稳定发布周期后，另开变更删除旧 409 兜底。

首期完成后应得到：

- 三个 Web 入口统一经过入站服务。
- 新客户端同会话忙碌时自动转指导。
- 旧客户端继续按原 409 语义工作。
- 新 run 仍直接启动，不增加 Inbox 延迟。
- 旧 409 兜底仍可在后端回滚时保护前端。
- IM、定时任务、命令收据表和运行时开关均未引入。

---

## 20. 实施记录（2026-11-16）

### 20.1 已落地

- 新增 Case 层 `AgentIngressApplicationService`，主聊天、子会话 query、inject 三个 Web 入口统一经过该服务。
- 新 run 继续直接 dispatch，不写 Session Inbox。
- 新客户端带 `X-Agent-Ingress-Version: 1`，同会话活跃 run 自动转 `USER_GUIDANCE`。
- 自动转指导使用原 `requestId` 作为 Inbox 幂等键；`inject` 返回稳定 `mode`，不再依赖 message 文案。
- 子会话 query 新增 `requestId`，并保证重复 `requestId` 不重复 dispatch。
- `inject_failed` 返回 HTTP 503、`mode=inject_failed`、`retryable=true`。
- 前端主聊天、子会话 query 和 inject 均发送新协议头；主聊天与子会话接入 `mode` 处理和 503 单次重试，旧 409 兜底保留。
- 主聊天与子会话的并发冲突响应统一携带 `activeRequestId` 和 `activeSessionId`。
- 未新增运行时开关、定时任务、IM 接入、命令收据表或外部 MQ。

### 20.2 验证结果

- `mvn -pl Cute-agent-case test -Dskip.tests=false`：76 项通过，1 项跳过。
- `mvn -pl Cute-agent-trigger test -Dskip.tests=false`：161 项通过。
- App 针对性测试：入站 HTTP 契约、run 控制、Inbox 可靠性、子会话 requestId、后台结算、用户绑定、会话授权共 61 项通过。
- App 的 267 个测试源文件完成 `testCompile`；未执行 App 全量测试集。
- `pnpm --dir ui test -- agentRun agentConversation agentIngressResult`：23 项通过。
- `pnpm --dir ui build`：通过。
- `pnpm --dir ui exec tsc -b --pretty false`：通过。
- 变更文件定向 ESLint：0 error；仅保留 `useConversationStream.ts` 既有 3 条 hook warning。

### 20.3 已知验证限制

- App 全量测试集未执行；本次只运行了与入站网关、Inbox、run 控制、子会话和授权相关的 61 项测试。
- Domain 全量测试存在 2 个与本次改动无关的既有失败：`WorkingMemoryCompactionEventTest`、`SubAgentRunnerLifecycleTest`。
- UI 全量 `pnpm lint` 被已提交的 `ui/dist-doc/**` 产物和既有源码问题阻断；本次按变更文件定向执行 ESLint。
- 尚未启动真实前后端做浏览器联调与用户最终视觉验收。
