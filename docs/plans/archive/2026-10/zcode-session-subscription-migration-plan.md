# ZCode 式父子 Agent 会话订阅迁移任务书

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

> 文档用途：本文件是交给其他 Agent 直接执行的实施任务书，不是概念说明。执行 Agent 不应假设自己拥有本次对话上下文；开始前必须完整阅读本文件、列出的现状代码和验收标准。
>
> 目标项目：`D:\Java Code\ai-agent\Reactor-agent`
>
> 参考项目：`D:\zcode\zcode\ZCode-main`
>
> 日期：2026-10-16
>
> 状态：**待执行**。本文件只定义迁移计划；除本文明确列出的现有改动外，不要擅自扩大范围。

---

## 0. 给执行 Agent 的第一句话

你要做的不是简单地把 `stream_settle` 删除，也不是把父 SSE 提前关闭后增加轮询。

你要把 Reactor-agent 从下面的模型：

```text
父 run 的 SSE 连接同时承担：
1. 本轮 Agent 的流式输出
2. 后台子 Agent 完成后的父卡结算投递

因此后台子 Agent 未完成时，父投影不 complete，父 SSE 不能关闭。
```

迁移成 ZCode 对齐模型：

```text
run/turn stream：只负责当前这一轮，root result 到达即可结束
session subscription：负责整个父会话的持续观察
ledger / durable session event：负责最终正确性和离线恢复
child session stream：负责子 Agent 自己的完整细节
```

最终必须同时满足：

- 父 Agent 的业务 loading 不等待后台子 Agent；
- 父 run 在 root result 后可以结束；
- 后台子 Agent 完成后，在线父会话仍能秒级更新父卡；
- 父会话订阅断开时，后台结果不能丢；
- 重新连接时通过 delta replay 或 snapshot 自动恢复；
- 子 Agent 仍然是独立 `childSessionId`、独立 SSE、独立投影；
- `stream_settle` 在迁移期间保持兼容，但不能再是后台结果正确性的唯一入口。

如果某一阶段发现当前代码没有可持久化的 session delta/event store，不得用内存 Map 或临时轮询冒充完成；必须先补持久化能力，或者停在该阶段报告阻塞原因。

---

## 1. 背景与前因后果

### 1.1 用户可见问题

项目之前出现过以下问题：

```text
后台派发子 Agent（run_in_background=true）
→ 父 Agent 已生成最终回复
→ UI 仍显示工作中 / spinner 一直转
→ 父 SSE 要等数分钟后才收到 stream_settle
```

根因不是子 Agent 的详细流混进了父流，而是父流的**连接收口时机**依赖后台任务：

- 父子 session、父子投影、父子 SSE 内容已经隔离；
- 但是后台任务在飞时，`AgentSessionPrinter` 不给 root result 打 `finish`，或者 `GptQueryApplicationService` 延后 projection complete；
- 后台结束后，`BackgroundSubAgentExecutor` 通过父 printer 发 `tool_result` 和 `stream_settle`；
- 因为父 SSE 是后台结算结果的主要投递通道，后端不敢提前关闭它。

因此当前系统存在一个容易混淆的事实：

> **父子流在内容和订阅层面独立，但后台父卡的结算投递在连接收口层面仍耦合。**

### 1.2 已经完成的相关改造

执行 Agent 必须先知道以下提交已存在，不能重复实现或回退：

```text
3aeba09f fix(chat): resume 链路收到根 result 即收口 loading，不再等后台子 Agent
4dcf1bc5 fix(agent): 后台子 Agent 结算不再阻塞父 SSE 流收口
5c7d2b4d feat(chat): 流收口后有界轮询 replay 刷新后台子 Agent 父卡
f49b4231 refactor(agent): 父流收口改为业务态/传输层两层分离，默认推送优先
66ad02b0 refactor(chat): 移除后台父卡轮询，改由活连接推送刷新
```

当前定稿的行为是两层分离：

#### 业务态层

- root result 对前端表示主业务回复已完成；
- `planRootResultLoading()` 让 UI 立即结束 loading；
- 不因为后台 Agent 仍在执行而让主对话继续显示工作中。

#### 传输层

- `autobots.autoagent.stream.defer-background-settle` 默认保持 `true`；
- 后台任务在飞时，父投影暂不 complete；
- 父 SSE 继续存活；
- 后台完成后推送父 `tool_result`；
- 最后由 `stream_settle` 收口父流。

这解决了 spinner bug，但仍不是 ZCode 模型，因为父 run stream 仍被后台结算牵住。

### 1.3 已完成的重启僵尸收敛改造

最近提交：

```text
eaa4835a feat(agent): 启动对账收敛重启遗留后台任务
```

已存在：

- `BackgroundRunReconciler`
- 启动时扫描孤儿 `dialogue_run`
- 扫描父 run 已终态但仍 running 的 `tool_invocation`
- 扫描 `ai_agent_background_task.status='running'`
- root/tool 收敛为 `STOPPED`
- background task 收敛为 `lost`
- `TaskOutput` 能返回 lost 语义
- 对账索引迁移：`db/migrations/20261016_orphan_run_reconcile_index.sql`

这套对账器是本迁移计划的冷路径基础，不能删除。

### 1.4 参照项目 ZCode 的真实模型

参考路径：

```text
D:\zcode\zcode\ZCode-main
```

关键事实：

- 主 Agent 和子 Agent 都是一等 session；
- 子 Agent 通过 `parentID` / `parentToolCallId` / `childSessionId` 与父关联；
- 主子详情使用同一类 `SessionPane`，子 pane 只读；
- UI 的活渲染通过 `subscribeConversationV4` 按 session topic 订阅；
- `SessionDataLayer` 按 topic 管理订阅和引用计数，并有 keep-warm；
- `ConversationProjectionStore` 使用 snapshot + delta：连续 delta 直接 apply，断档自动 resync；
- `readSubagents`、`readSubagentTranscript` 等是冷读查账，不是逐帧渲染的唯一机制；
- 父 turn 可以完成，后台任务通过父 session 的投影和账本继续可观察；
- `lost` 是一等后台任务终态。

本项目要迁移的是这套**生命周期和数据权威模型**，不是照抄 ZCode 的 TypeScript 文件名。

---

## 2. 当前 Reactor-agent 的事实基线

开始编码前，执行 Agent 必须重新打开并核对这些文件；行号可能随提交变化，不要只依赖本文行号。

### 2.1 后端父/子 session 与 SSE

重点文件：

```text
Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java
Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/reactor/support/AgentSessionStreamHub.java
Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java
Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java
Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SessionProjectionRegistry.java
Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SubAgentSessionStreamPortAdapter.java
```

已知事实：

- 端点是 `GET /api/agent/session/{sessionId}/stream?lastEventSeq=N`；
- 主会话与子会话共用端点，靠 `sessionId` 区分；
- Hub 按 sessionId 广播；
- 子会话可以独立注册 `AgentStreamProjection`；
- `lastEventSeq` / `Last-Event-ID` 支持断线续传；
- 子会话详情只在打开时订阅；
- 当前父 projection 的 complete 仍与后台 settle 逻辑存在耦合。

### 2.2 后台派发和结算

重点文件：

```text
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/SessionBackgroundTaskHub.java
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTask.java
```

已知事实：

- `run_in_background=true` 立即返回后台任务信息；
- 后台任务有 `taskId`、`agentId`、`childSessionId` 等字段；
- 后台完成路径会调用父 `ExecutionRecorder` 写工具终态；
- `persistLedgerSettlement` 已经是账本权威的可复用路径；
- 当前 `emitBackgroundSettlement` 还负责通过父流发送晚到结算帧；
- `stream_settle` 现在仍参与父流关闭时机。

### 2.3 账本与 session event sequence

重点文件：

```text
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/DialogueRun.java
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/ToolInvocation.java
Reactor-agent-domain/src/main/java/org/wwz/ai/domain/ledger/IExecutionLedgerWriteRepository.java
Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerWriteRepository.java
Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/reactor/IDialogueSessionLedgerDao.java
Reactor-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml
Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationHistoryReplayService.java
```

执行 Agent 必须确认：

1. 现有 `event_seq` 是否只保存高水位，还是有可查询事件内容；
2. `ConversationHistoryReplayService` 是否能从账本重建后台父卡终态；
3. 是否存在可按 `sessionId + eventSeq` 查询的持久事件表；
4. 如果只有高水位，没有事件内容，必须在 P1 增加持久 session event/delta 表，不能只 bump 水位。

### 2.4 前端父流和子流

重点文件：

```text
ui/src/components/ChatView/useConversationStream.ts
ui/src/components/Dialogue/useSubAgentSession.ts
ui/src/utils/chat/subAgentChildSession.ts
ui/src/utils/chat/agentRuntimeProjector.ts
ui/src/utils/chat/subagent.ts
ui/src/components/Dialogue/AgentDetailPanel.tsx
ui/src/components/Dialogue/SubAgentToolCall.tsx
ui/src/utils/conversationHistory.ts
```

已知事实：

- `useConversationStream` 目前负责父流；
- `useSubAgentSession` 负责 childSessionId 的详情流；
- 子 session 使用独立投影并复用 Dialogue 渲染；
- root result 帧有 eventData 时，前端会收口 loading，但当前连接是否继续由后端 defer/settle 影响；
- 曾经试过 `5s × 24` 的父卡 replay 轮询，但在推送优先定稿后已删除生产消费；
- `planBackgroundCardRefresh` 可作为全解耦 fallback 积木，但不能把它当作 ZCode 主路径。

---

## 3. 目标、非目标和不可违反的设计原则

### 3.1 目标

1. 父 run 在 root result 后可以结束，不再等待后台子 Agent。
2. 父会话的持续观察由独立 session subscription 负责。
3. 后台子 Agent 完成时，有活跃父订阅就实时推送父卡 delta。
4. 没有活跃父订阅时，结果进入持久账本/事件日志，重新打开自动恢复。
5. 子 Agent 详情仍通过独立 child session SSE 展示完整细节。
6. 服务重启后的 `STOPPED` / `LOST` 结果能进入父会话 snapshot/replay。
7. `stream_settle` 保持旧客户端兼容，但不再是正确性的唯一入口。
8. 不增加前端定时轮询作为正常路径。

### 3.2 非目标

本次不要做：

- 不重写子 Agent 独立 session 已完成的基础改造；
- 不把子 Agent 内部所有工具帧复制到父时间线；
- 不改变同步前台子 Agent 的业务等待语义；
- 不引入第二套 Execution Ledger；
- 不做跨实例后台任务接管；
- 不在没有事件持久化的情况下直接关闭旧 defer；
- 不删除 `stream_settle`，除非兼容灰度完成并有明确版本策略；
- 不修改 `adapter-host`、`browser-extension` 等工作树里的无关改动；
- 不改个人目录文件；
- 不用 `rm -rf` 清理项目或个人目录。

### 3.3 不可违反的原则

#### 原则 A：账本先于推送

后台完成顺序必须是：

```text
1. Execution Ledger 写入终态
2. 写入持久 parent session event/delta
3. 推送在线 session subscriber
4. 发送旧协议兼容帧（如仍需要）
```

反过来会导致断线丢结果。

#### 原则 B：run 完成不等于 session 订阅完成

禁止用以下任意一个条件代表整个父 session 结束：

- root result 到达；
- 当前 run projection complete；
- 某个后台 Agent 结束；
- `stream_settle` 到达。

#### 原则 C：单调 eventSeq

同一父 session 的事件序列必须单调递增。每个订阅者独立维护自己的消费游标，但事件源不能为每个连接分别编号。

#### 原则 D：实时和回放必须幂等

同一 settlement 可能经过：

```text
live delta
reconnect replay
history snapshot
```

重复到达不能重复创建父卡、重复累加计数或重复写终态。

#### 原则 E：子 session 继续独立

本迁移不改变：

```text
childSessionId
独立 child projection
独立 child SSE
子详情按需订阅
```

---

## 4. 目标架构

### 4.1 目标数据流

```text
用户请求
  ↓
父 run stream（scope=run）
  ├─ thought/tool_call/tool_result
  ├─ root result
  └─ 当前 run 结束

父 session subscription（scope=session）
  ├─ 父会话 snapshot
  ├─ background_task_started
  ├─ background_task_updated
  ├─ background_task_completed
  ├─ background_task_lost
  └─ durable eventSeq replay

后台子 Agent
  ├─ 自己的 child session
  ├─ 自己的 run
  ├─ 自己的 child SSE
  └─ 完成后写父 session delta
```

### 4.2 父子关系

```text
父 session
  ├─ parentToolUseId / parentToolCallId
  ├─ childSessionId
  └─ taskId

子 session
  ├─ session_kind=subagent
  ├─ parent_session_id=父 session
  └─ 独立 eventSeq
```

父卡合并优先级：

```text
parentToolUseId
  > toolCallId
  > taskId
```

具体优先级若与现有 projector 冲突，以现有稳定 ID 规则为准；执行 Agent 必须写测试证明不会重复建卡。

### 4.3 事件类型建议

可以沿用现有消息协议，也可以新增明确的 session event type。推荐至少支持：

```text
background_task_started
background_task_updated
background_task_completed
background_task_failed
background_task_stopped
background_task_lost
```

事件 envelope 建议：

```json
{
  "eventSeq": 12345,
  "sessionId": "parent-session-id",
  "requestId": "parent-request-id",
  "runId": "parent-run-id",
  "messageType": "background_task_completed",
  "taskId": "task-id",
  "parentToolUseId": "tool-call-id",
  "childSessionId": "sub_agent-id",
  "status": "completed",
  "summary": "后台子 Agent 已完成",
  "errorMsg": null,
  "createdAt": "2026-10-16T13:00:00+08:00"
}
```

要求：

- `eventSeq` 来自父 session 全局序列；
- `taskId`、`parentToolUseId`、`childSessionId` 至少保留能定位父卡的一组；
- `status=lost` 必须可表达服务重启导致的未知结果；
- event 内容必须能被 snapshot/replay 重新投影，不得只有日志文案。

---

## 5. 分阶段执行任务

所有阶段按顺序执行。每一阶段完成后先跑该阶段验收，再进入下一阶段。每阶段建议一个独立提交。不要把所有阶段堆进一个无法回滚的提交。

---

### P0：勘察、契约冻结和基线测试

#### 目的

在改代码前确认当前 session event sequence 的真实能力，避免基于错误假设实现“伪持久 delta”。

#### 必须读取和记录

- `AgentSessionStreamController`
- `AgentSessionStreamHub`
- `AgentStreamProjection`
- `SessionProjectionRegistry`
- `SubAgentSessionStreamPortAdapter`
- `AgentSessionPrinter`
- `BackgroundSubAgentExecutor`
- `ConversationHistoryReplayService`
- `dialogue_session_ledger_mapper.xml`
- `useConversationStream.ts`
- `useSubAgentSession.ts`

#### 必须回答的问题

1. 当前 `event_seq` 是否只保存 high-water mark？
2. 当前 replay buffer 是否进程重启即丢？
3. 是否已经有可按 `(session_id, event_seq)` 读取事件内容的表？
4. 父卡后台结算能否只靠 `getRunReplay` 从账本重建？
5. `AgentStreamProjection.complete()` 关闭的是 run 流、session 流，还是两者混在一起？
6. 父流 `tool_result` 的唯一消费者有哪些？
7. 子流实时帧与终态 `getRunReplay` 是否仍然严格互斥？

#### 产出

新增或更新一个勘察记录，至少包含：

```text
当前代码路径 → 目标职责
当前 eventSeq 能力
需要新增的持久化能力
旧客户端依赖清单
测试基线命令及结果
```

#### P0 出口

- 如果已经有 durable event store：写出复用方案；
- 如果没有：确认 P1 新增 migration 和 DAO；
- 明确旧客户端兼容方式；
- 不得在此阶段改变生产行为。

---

### P1：建立 durable parent session event/delta

#### 目的

后台完成结果不再押在父 SSE 连接上。

#### 推荐实现

如果 P0 证明现有系统没有事件内容持久化，则新增一张轻量 session event 表。字段至少包含：

```text
id
session_id
event_seq
event_type
request_id
run_id
task_id
parent_tool_use_id
child_session_id
payload_json
created_at
```

约束建议：

```text
UNIQUE(session_id, event_seq)
INDEX(session_id, event_seq)
INDEX(session_id, event_type, event_seq)
```

不要直接修改 `schema.sql` 作为唯一实现；本项目没有 Flyway/Liquibase，必须：

1. 新增 `db/migrations/YYYYMMDD_*.sql`；
2. 先核对 `information_schema`；
3. 手工执行到本地 MySQL；
4. 记录迁移执行结果；
5. 必要时同步滞后 schema 快照，但以线上库为准。

#### DAO / mapper

新增专用端口或 DAO，职责至少包括：

```text
append(sessionId, event)
queryAfter(sessionId, eventSeq, limit)
queryLatest(sessionId)
```

append 必须幂等：相同 `sessionId + eventSeq` 或相同稳定事件 ID 重试不能生成重复事件。

#### eventSeq 分配

必须使用数据库或已有 session sequence 的原子递增方式，禁止：

```java
long seq = localAtomicLong.incrementAndGet();
```

因为服务重启和多连接会造成序列冲突或倒退。

#### P1 验收

- 同一 session 事件序列严格递增；
- 进程重启后事件仍可 query；
- append 重试不重复；
- 分页 query 能从任意 `lastEventSeq` 继续；
- 不影响当前父/子 SSE 流。

---

### P2：拆分 run stream 与 session subscription

#### 目的

让 root result 只结束当前 run，不再决定后台结算通道是否存在。

#### 后端建议

优先复用现有 controller/hub，增加 scope，而不是立刻新建第二套完全独立基础设施：

```text
GET /api/agent/session/{sessionId}/stream?scope=run&lastEventSeq=N
GET /api/agent/session/{sessionId}/stream?scope=session&lastEventSeq=N
```

如果现有 SSE endpoint 的语义无法安全兼容，再新增：

```text
GET /api/agent/session/{sessionId}/subscription
```

不管采用哪种路径，必须保证协议层明确区分：

```text
run stream complete
session subscription close
```

#### 投影和 Hub 改造要求

- `AgentStreamProjection` 不再隐式同时代表 run 和 session；
- session subscriber 可以在 root result 后继续接收 parent session delta；
- `stream_settle` 不得强制关闭 session subscription；
- child session projection 继续按 childSessionId 隔离；
- `lastEventSeq` 对 session 事件使用持久 event store，不依赖内存 replay buffer；
- 内存 replay buffer 只能优化在线体验，不能作为正确性来源。

#### 兼容策略

迁移期间保留旧客户端路径：

```text
旧客户端：旧父 stream + stream_settle
新客户端：run stream + session subscription
```

通过配置开关或协议版本选择，不允许靠客户端 UA 猜测。

#### P2 验收

- root result 到达后，run stream 可以结束；
- session subscription 仍能收到之后的后台完成 delta；
- session subscription 关闭后，事件仍进入 durable store；
- 子会话独立 SSE 测试继续通过；
- 旧客户端仍能走旧路径。

---

### P3：后台结算接入父 session delta

#### 目的

将后台子 Agent 完成、失败、停止、丢失统一写成父 session 事件。

#### 修改重点

```text
BackgroundSubAgentExecutor
AgentDispatchTool
SessionBackgroundTaskHub
BackgroundRunReconciler
AgentSessionPrinter（只保留兼容输出职责）
```

#### 完成顺序

必须是：

```text
settle child run / tool invocation
  ↓
persist Execution Ledger
  ↓
append parent session delta
  ↓
notify live session subscribers
  ↓
optional legacy stream_settle/tool_result
```

#### 事件覆盖

至少覆盖：

- 正常 completed；
- failed；
- stopped / TaskStop；
- 服务重启后的 lost；
- SendMessage 续跑产生的新 task；
- 多个后台 Agent 并行完成，顺序与 eventSeq 一致。

#### 重要语义

`stream_settle` 可以继续发送，但新路径必须即使没有父 run SSE 也能完成：

```text
父 run 已关闭 ≠ 后台结算失败
```

#### P3 验收

- 后台完成后账本、session event、在线 delta 三者内容一致；
- 没有在线 subscriber 时，事件仍可 query；
- 同一后台任务重复结算不重复写父事件；
- `parentToolUseId` 能定位到同一父卡；
- `lost` 事件能在父卡显示明确的服务重启语义。

---

### P4：前端新增父 session observer

#### 目的

把当前 `useConversationStream` 中“本轮 run 展示”和“后台父卡观察”职责拆开。

#### 建议新增

文件名可按现有风格调整，建议：

```text
ui/src/components/ChatView/useSessionSubscription.ts
ui/src/utils/chat/sessionDeltaReducer.ts
ui/src/utils/chat/sessionSnapshotProjector.ts
```

#### `useConversationStream` 保留职责

- 当前用户消息对应的 run；
- 当前 run 的 thought/tool/result；
- root result 到达后 loading 收口；
- 当前 run 的错误、HITL 和 follow。

#### `useSessionSubscription` 新职责

- 以父 `sessionId` 订阅 session scope；
- 维护 `lastEventSeq`；
- 消费 parent background delta；
- 重连后先 delta replay，断档后 snapshot；
- 不创建子 Agent 内部工具卡；
- 只更新已有父 Agent 摘要卡。

#### 前端 reducer 规则

事件处理必须是纯函数，建议单测输入输出：

```text
applySessionDelta(conversation, delta)
applySessionSnapshot(conversation, snapshot)
mergeBackgroundTaskSettlement(chat, delta)
```

合并键顺序：

```text
parentToolUseId → toolCallId → taskId
```

如果找不到对应父卡：

- 不要静默丢弃；
- 记录待合并 pending delta；
- history hydrate 或 snapshot 到达后再合并；
- 最终仍找不到时记录可诊断日志，不重复造匿名卡。

#### 前端订阅生命周期

目标行为参考 ZCode：

- 父聊天 pane 打开时订阅；
- run 结束不等于 session subscription 关闭；
- pane 关闭可以按 refCount/keep-warm 策略释放；
- 断线自动带 `lastEventSeq` 重连；
- 断档由服务端返回 snapshot 或显式 resync；
- 不增加固定 5 秒轮询作为正常机制。

#### P4 验收

- root result 后 UI loading 立即结束；
- 后台完成 delta 秒级更新父卡；
- 父 run 已关闭仍能更新父卡；
- 子 Agent 详情继续使用 `useSubAgentSession`，没有重复订阅；
- live delta + replay 不重复；
- 订阅重连不重复追加时间线。

---

### P5：snapshot/replay/resync 与重启对账整合

#### 目的

实现“在线推送、离线恢复、重启收敛”三条路径最终一致。

#### 连接重建策略

```text
带 lastEventSeq 订阅
  ↓
如果 eventSeq 连续：返回 delta
  ↓
如果 eventSeq 断档/过期：返回 session snapshot
  ↓
snapshot 以账本和任务表为权威重新投影
```

禁止：

- 只依赖内存 replay buffer；
- 断档时静默从当前序列继续；
- 前端猜测缺失 delta；
- 用轮询掩盖没有 durable event 的问题。

#### BackgroundRunReconciler 接入

现有对账器完成 Z1/Z2/Z3 后，追加父 session event：

```text
background_task_lost
```

如果父 run 本身被对账为 STOPPED，也要确保：

- session snapshot 能展示 STOPPED；
- 父卡中 running tool invocation 能根据账本重建为 stopped；
- session 计数不重复累加。

#### P5 验收

覆盖：

1. 父 session 在线，后台正常完成；
2. 父 run 已结束，session subscription 在线；
3. 父 subscription 断开后后台完成，再重连；
4. 事件序列发生断档，返回 snapshot；
5. 服务 kill -9 后重启，对账成 STOPPED/LOST；
6. 重连、snapshot、live delta 三路重复到达。

---

### P6：灰度、兼容和开关

#### 推荐开关

名称可以沿用项目风格，但必须统一且有默认值。例如：

```properties
autobots.autoagent.session-subscription.enabled=false
autobots.autoagent.stream.defer-background-settle=true
```

含义：

| 配置 | 旧模式 | 新模式 |
|---|---|---|
| `session-subscription.enabled` | false | true |
| `stream.defer-background-settle` | true | false，灰度后切换 |

#### 旧模式

```text
父 run stream 保留到 stream_settle
父卡依赖旧兼容帧
```

#### 新模式

```text
父 run root result 即结束
父 session subscription 接收后台 delta
账本 / durable event 负责恢复
stream_settle 仅兼容
```

#### 灰度指标

至少记录：

- root result 到 run stream close 的延迟；
- 后台完成到父卡更新的延迟；
- session delta append 失败数；
- replay/snapshot fallback 次数；
- eventSeq 断档次数；
- duplicate settlement 被去重次数；
- 父卡找不到合并目标次数；
- lost 对账数量；
- 旧 `stream_settle` 兼容路径命中次数。

#### 回滚

任何以下情况都可以把新客户端和新 stream scope 切回旧模式：

- 父卡重复创建；
- replay 造成重复工具帧；
- eventSeq 倒退或冲突；
- session event append 失败；
- 子 Agent 详情流受到影响；
- 老客户端兼容失败。

回滚不能删除已写入账本/事件，旧路径必须能忽略未知新事件类型。

---

### P7：最终验证与清理

#### 必跑后端验证

至少执行：

```bash
mvn -pl Reactor-agent-app -am -DskipTests compile
mvn -pl Reactor-agent-domain -am \
  -DskipTests=false \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=<新增对账/事件测试> test
mvn -pl Reactor-agent-app -am \
  -DskipTests=false \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=<SSE/回放/后台结算相关测试> test
```

项目约定：后端显式使用 `-DskipTests=false` 和 `-Dsurefire.failIfNoSpecifiedTests=false`。

#### 必跑前端验证

```bash
cd ui
<managed-node> node_modules/.bin/tsc -b
<managed-node> node_modules/.bin/vitest run src/components/ChatView src/components/Dialogue src/utils
```

对改动文件做 eslint 与 HEAD 基线逐规则比较，不能把仓库既有 lint 基线错误误报为本次新增问题。

#### 必做真实演练

```text
1. 派发一个前台同步子 Agent
2. 派发一个 run_in_background=true 的后台子 Agent
3. 验证父 root result 后 loading 立即结束
4. 验证后台完成时父卡在线更新
5. 在后台执行中关闭父 pane / 断开父订阅
6. 等后台完成
7. 重新打开父会话
8. 验证 snapshot/replay 自动把父卡更新到 completed
9. 服务端 kill -9
10. 重启服务
11. 验证 run/tool/task 分别收敛到 STOPPED/LOST
12. 验证 TaskOutput、会话列表、父卡三者一致
```

#### 最终清理条件

只有以下条件全部满足后才能清理旧分支：

- 新 session subscription 已灰度稳定；
- 离线完成和断线 replay 经过真机验证；
- 重启对账路径通过；
- 旧客户端迁移或已明确淘汰；
- `stream_settle` 不再是任何正确性路径的唯一入口。

清理内容：

- 删除父卡固定轮询 fallback（如果仍无消费方）；
- 移除 `hasRunning()` 对 run projection complete 的旧绑定；
- 删除仅服务旧模式的 defer 分支；
- 更新 `docs/subagent-child-session-plan.md`；
- 更新 `.workbuddy-ai/memory/MEMORY.md` 的硬约定；
- 保留必要的兼容解析和旧事件忽略逻辑。

---

## 6. 建议的文件级任务拆分

交给多个 Agent 时，按下面边界拆分，避免同时编辑同一核心文件。

### Agent A：协议与持久化事件

负责：

- P0 eventSeq 能力勘察；
- P1 migration；
- session event entity/DAO/mapper/repository；
- append/queryAfter/snapshot 数据契约；
- 后端持久化单测。

禁止：

- 不改前端；
- 不改 `useConversationStream`；
- 不直接改后台执行语义。

### Agent B：后端 session subscription

负责：

- P2 scope 或 subscription endpoint；
- Hub / projection 生命周期拆分；
- lastEventSeq、snapshot、delta、resync；
- SSE 合同测试。

依赖：Agent A 完成 durable event contract 后再开始。

### Agent C：后台结算接入

负责：

- P3 `BackgroundSubAgentExecutor`；
- 父 session delta 生成；
- completed/failed/stopped/lost；
- `stream_settle` 兼容桥；
- 后端集成测试。

依赖：Agent A、Agent B 的接口契约完成。

### Agent D：前端 session observer

负责：

- P4 `useSessionSubscription`；
- delta reducer；
- snapshot/replay merge；
- 父卡按稳定键幂等更新；
- 前端单测、tsc、eslint 基线比较。

依赖：Agent B、Agent C 的事件 envelope 固定。

### Agent E：验收和灰度

负责：

- P5/P6/P7；
- 真机断线、重连、kill -9、TaskOutput 验证；
- 指标和开关验证；
- 文档和 handover 更新。

依赖：A-D 全部完成。

如果只能派一个 Agent，则按 P0 → P1 → P2 → P3 → P4 → P5 → P6 → P7 顺序执行，不要跳过 P0。

---

## 7. 测试矩阵

| 场景 | 父 run stream | 父 session subscription | 子 session stream | 期望 |
|---|---|---|---|---|
| 前台同步子 Agent | 等子 Agent 后完成 | 可观察 | 独立实时 | 父业务等待语义不变 |
| 后台子 Agent，全部在线 | root result 即结束 | 收到 completed delta | 独立实时 | 父 loading 立即结束，父卡秒级完成 |
| 父 run 结束后后台完成 | 已关闭 | 仍可收 delta | 可选 | 父卡更新不依赖 run stream |
| 父 subscription 断开后完成 | 已关闭 | 无连接 | 可选 | event 持久化，重连恢复 |
| delta 断档 | 无 | resync snapshot | 可选 | 不重复、不丢父卡 |
| 子详情未打开 | 正常 | 正常 | 不建立 | 父卡仍能完成 |
| 服务 kill -9 | 中断 | 中断 | 中断 | 重启对账，STOPPED/LOST |
| 重复 live + replay | 任意 | 任意 | 任意 | 单卡、单终态、单计数 |
| 多后台并行 | 任意 | 多 delta | 多 child stream | 按稳定关联键独立合并 |
| 旧客户端 | 旧路径 | 不使用新路径 | 不变 | 仍可依赖兼容 `stream_settle` |

---

## 8. 代码审查清单

提交前必须逐项确认：

- [ ] 没有用内存 `AtomicLong` 作为跨重启 eventSeq；
- [ ] 没有把 `event_seq` 高水位误当事件内容存储；
- [ ] 后台结算先写账本，再写 session event，再推送；
- [ ] 父 run complete 不会关闭独立 session subscription；
- [ ] `stream_settle` 不是新客户端获得最终状态的唯一方式；
- [ ] 子 Agent 仍是独立 child session 和独立 SSE；
- [ ] 子 Agent 内部工具帧不会重复进入父时间线；
- [ ] live delta/replay/snapshot 三路幂等；
- [ ] parentToolUseId/taskId 找不到时有 pending 或可诊断路径；
- [ ] `lost` 的 UI、TaskOutput、账本状态语义一致；
- [ ] 对账器重复执行不会重复累加 session 计数；
- [ ] 多实例风险和开关行为有文档；
- [ ] 数据库迁移已核对并执行到本地库；
- [ ] 所有新增测试通过；
- [ ] 与 HEAD 的 lint 基线无新增违规；
- [ ] 没有修改工作树中与本任务无关的 adapter-host/browser-extension 改动。

---

## 9. 交付物清单

最终实现 Agent 必须交付：

1. 后端 durable session event/delta 实现；
2. run stream / session subscription 拆分实现；
3. 后台结算事件接入；
4. 前端 session observer 和幂等 reducer；
5. snapshot/replay/resync 逻辑；
6. `BackgroundRunReconciler` lost 事件接入；
7. 配置开关和灰度说明；
8. 后端、前端、SSE、断线、重启测试；
9. 数据库 migration（如 P0 判定需要）；
10. 更新后的 `docs/subagent-child-session-plan.md`；
11. 本计划的执行记录：每个 Phase 的提交号、验证命令、结果、未解决风险；
12. 最终 handover：新客户端如何订阅、旧客户端如何兼容、如何回滚。

---

## 10. 不能宣称完成的条件

出现以下任意一项时，任务只能报告“部分完成”：

- 只完成父 SSE 提前关闭，没有 durable session event；
- 只增加轮询，没有 session subscription；
- 只写账本，没有 live delta 或 snapshot 恢复；
- 只有在线推送，没有离线 replay；
- 父卡通过创建第二张匿名卡更新；
- 子 Agent 详情流被父流复用或被迫常驻；
- 全量测试失败且无法区分既有基线；
- 没有真实断线/重连验证；
- 没有 kill -9 / 重启后的 STOPPED/LOST 验证；
- 没有记录数据库迁移执行结果；
- 改动覆盖了工作树中与本任务无关的文件。

---

## 11. 最终一句话

这次迁移的本质不是“让父 SSE 更早关闭”，而是：

> **让父 run 可以结束，让父 session 继续可观察，让后台子 Agent 的终态先进入账本和持久 session event，再由在线订阅推送、由 snapshot/replay 在离线或断线时恢复。**
