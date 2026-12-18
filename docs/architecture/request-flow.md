---
title: 请求主链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-18
verified_commit: 86e17304
scope: ui + trigger + case + domain + infrastructure
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 请求主链路

> 本文从 zread 与现有代码实证文档整理；当前 HEAD `86e17304` 已核对关键类路径。

## 它解决什么问题

用户点一次发送，系统要同时完成三件不同的事：接收任务、执行 Agent、观察过程。本文把这三件事拆开，说明正常路径、冲突路径、繁忙路径和刷新续接路径。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
- 关键数据表 / 事件字段：`requestId`、`sessionId`、`eventSeq`、`Last-Event-ID`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
- 已知漂移：旧正文中的 `ReactAgentExecuteStrategy` 已合并为 `Cute-agent-case/.../execute/AgentExecuteStrategy.java`。

## 主调用链

```text
浏览器 ui/
  POST /web/api/v1/gpt/queryAgentStreamIncr
    → AiAgentController                  (trigger)
    → AgentIngressCommandMapper
    → 入站应用服务 / GptQueryApplicationService
    → AgentDispatchService.dispatch      (按 AgentType 选策略)
    → AgentExecuteStrategy.execute
    → PrepareAgentContextAssembly        (装配命令、物化附件、展开 asset token)
    → RunReactLoopNode                   (ReAct 主循环)
    → BaseAgent.run / think / act
    → ToolExecutionPipeline              (工具调用与观测回填)
    → ExecutionLedgerRunSupport.finishRun
    → IExecutionLedgerWriteRepository
    → MyBatis Mapper → MySQL

GET /api/agent/session/{id}/stream
    → AgentSessionStreamController       (trigger)
    → AgentSessionStreamHub
    → AgentRunFollowApplicationService.attachSession
    → AgentStreamProjection replay buffer
    → SseEmitterAgentSessionStream
    → React 工作台
```

## 输入附件协议

用户正文保留 `[Image #N]` / `[File #N]` 占位符，`sessionFiles` 通过 `slot` 与正文绑定。
`GptQueryApplicationService` 在准入阶段校验占位符与附件一一对应，
`PrepareAgentContextAssembly.materializeSessionFiles` 物化附件后调用
`AssetPlaceholderExpander.expand` 生成 `[asset:N kind=... path=...]`，
写入 `AgentContext.modelQuery`。`BaseAgent` 直接使用该正文，不再注入平行附件清单，
也不生成图片多模态块。

## 三条关键路径

| 路径 | 触发 | 结果 | 要点 |
|---|---|---|---|
| 成功 | 提交被接受 | POST 返回 `{accepted, sessionId, requestId}`，GET 流输出过程 | POST 不承载业务流 |
| 冲突 | 同一会话存在未完成 run | 返回 409 或进入等待 / 续接语义 | 避免重复执行同一轮 |
| 繁忙 | 并发闸门拒绝 | 返回 429 或排队语义 | 保护后端和工具资源 |

## 会话草稿与提交目标

- “新建任务”只创建本地 `ConversationDraft`，首条消息发送时才提升为已提交会话；空草稿不进入最近会话列表。
- 每次提交携带不可变 `ConversationTarget`（`conversationId` / `sessionId` / `productType` / `collaborationMode` / `mainAgentKey`）。提交路径不再从“当前会话”推导目标。
- `sessionId` 从草稿创建到 POST 保持不变；切换会话时未发送草稿连同附件一起丢弃。
- `clientMessageId` 只用于前端乐观 UI 与去重；`requestId` 以 POST 返回值为唯一真相源。
- 会话行流只在 session 行落库后建立；新会话首条消息必须等 POST 返回，不能用乐观消息提前建流。

## 服务端事件流与展示行流

| 维度 | 会话级 SSE | 会话行流 |
|---|---|---|
| 粒度 | session，包含主 / 子 Agent 的活投影与控制帧 | session，服务端组装好的 canonical rows |
| 游标 | `lastEventSeq` / `Last-Event-ID` | `logEpoch + seq`；重连直接重取完整快照 |
| 数据源 | 投影缓冲 + 事件总线 | `SessionProjectionService` + Execution Ledger |
| 终态 | `follow_idle` / `follow_pending` 表达 attach 状态 | 轮次头 run 状态；终态以 Ledger 为准 |

### 读路径按需加载（2026-12-15）

- 主会话 `/rows` 只返回主会话自己的轮次与行；子 Agent/孙 Agent 面板打开时才通过同一个
  `/rows` + `/rows/stream` 订阅对应会话，不预取子会话轨迹。
- 按轮补齐不再扫描整段 run：`requestId → queryRunSummary → turnId`，再按
  `queryRunsByTurnId(sessionId, turnId)` 一次取整轮（含 resume 续跑段）；只有历史数据
  缺少 `turn_id` 时才走有界兼容回退。
- 直接子 Agent 目录把“运行中名册”和“已结束分页”拆开：已结束页只按 cursor 查当前页，
  按页内 `childSessionId` 批量补派发/后台任务元数据；主快照不再合并全部已结束目录。
- 工作区 `GET /api/agent/workspace/files/tree` 支持 `includeDirectories` 与
  `maxDepth=1`，右侧目录浏览器只在下真正展示时按目录层请求；事件刷新只 `stat`
  已加载目录里的受影响路径。

## 关键不变量

1. POST 只负责创建或注入运行，GET 只负责观察。
2. `eventSeq` 是回放与去重的唯一传输游标。
3. 终态以 Ledger 为准，不以 live terminal 单独为准。
4. 客户端断开只释放观察资源，不改变 Agent 运行状态。
5. 前端展示行的身份来自服务端 `rowId`，不能用数组下标或时间戳猜。

## 失败与排障入口

- 请求已返回但没有流：先看 POST 是否返回 `accepted=true`，再看 GET 是否建立 `text/event-stream`，再看 attach 结果是 `ATTACHED` / `PENDING` / `IDLE`。
- 刷新后缺事件：看 `lastEventSeq` 是否越过服务端可回放范围。
- 时间线终态闪动：看是否把 live terminal 当成账本终态。
- 详细排障见 `docs/guides/runbooks/sse-no-events.md`。

## 证据

- `docs/architecture/README.md` 第二节。
- `docs/architecture/runtime/README.md` 状态所有权与端口表。
- `docs/architecture/timeline-render-contract.md`。
- zread `8-qing-qiu-liu-yu-sse-shi-jian-liu.md`。
