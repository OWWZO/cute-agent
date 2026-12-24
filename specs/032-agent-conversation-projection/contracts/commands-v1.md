# Commands & ACK v1

**Feature**: `032-agent-conversation-projection`

用户动作必须走命令协议。前端只允许乐观创建 `userInput` 临时行，不得乐观创建助手、
工具、子 Agent 或终答事实。

---

## 1. 命令端点

```http
POST /api/workspace/{workspaceId}/commands
Content-Type: application/json
```

```json
{
  "protocolVersion": "1.0",
  "commandId": "cmd-uuid",
  "clientCommandId": "client-uuid",
  "sessionId": "session-...",
  "type": "send",
  "payload": {
    "text": "帮我分析这个 bug"
  }
}
```

| 字段 | 说明 |
|---|---|
| `commandId` | 客户端生成，幂等键；重复提交返回同一 ACK |
| `clientCommandId` | 关联乐观用户行；ACK 后替换为服务端稳定 row |
| `sessionId` | 目标会话；新建会话可为空，由服务端分配 |
| `type` | `send` / `stop` / `queue` / `guide` / `resolveInteraction` |

---

## 2. 命令类型

### 2.1 send

```json
{
  "text": "请继续",
  "attachments": [],
  "options": {}
}
```

ACK 返回 `rowId`（稳定用户行）和 `runId`（新建或续接的执行）。

### 2.2 stop

```json
{ "runId": "run-..." }
```

ACK 返回 `accepted` 与当前 run 状态。

### 2.3 queue

```json
{ "text": "下一个任务", "position": 0 }
```

### 2.4 guide

```json
{ "runId": "run-...", "text": "先看日志" }
```

### 2.5 resolveInteraction

```json
{ "interactionId": "hitl-...", "decision": "approve", "input": {} }
```

必须与 `hitl` row 的 `interactionId` 一致。

---

## 3. ACK

```json
{
  "protocolVersion": "1.0",
  "commandId": "cmd-uuid",
  "accepted": true,
  "rowId": "user:cmd-uuid",
  "runId": "run-...",
  "state": {
    "runStatus": "RUNNING",
    "queueLength": 0
  },
  "errorCode": null
}
```

**规则**:

- `send` 被接受后，客户端把临时用户行替换为 `rowId` 对应的稳定行。
- 不得按文本内容去重；只认 `clientCommandId` / `commandId`。
- ACK 丢失时前端只对账（查询 session state 或重发同一 `commandId`），不自动创建新命令。
- 重复 `commandId` 必须返回同一结果，不产生重复用户行或重复执行。

---

## 4. 错误码

| 错误码 | 含义 | 客户端行为 |
|---|---|---|
| `SESSION_ACCESS_DENIED` | 会话不存在或不属于当前用户 | 显示 ACK `message`，不重试发送 |
| `SESSION_NOT_INTERACTIVE` | 会话只读，不能续跑 | 显示 ACK `message`，禁用输入 |
| `RUN_CONFLICT` | 已有进行中的 run 或 requestId 冲突 | 显示 ACK `message`，刷新 session state |
| `DUPLICATE_COMMAND` | 幂等重复 | 使用已有 ACK 结果 |
| `COMMAND_REJECTED` | 业务拒绝（模型不可用、Agent 未启用、交互已结束等） | 原样显示 ACK `message` |
| `INVALID_COMMAND` | 参数缺失或未知命令类型 | 显示具体字段错误 |
| `UNSUPPORTED_COMMAND` | 协议已声明但当前版本未实现（如 `queue`） | 隐藏或禁用对应 UI |
| `UNSUPPORTED_PROTOCOL_VERSION` | 版本不匹配 | 提示升级 |
| `INTERNAL_ERROR` | 服务端未预期异常 | 显示通用失败，提示查看后端日志 |

所有拒绝 ACK 都必须带 `message`；`UNSUPPORTED_PROTOCOL_VERSION` 还必须回显客户端
协议版本。前端 `CommandRejectedError` 优先展示 `message`，
只在缺失时回退到 `errorCode`；服务端不得把权限、并发或内部异常降级成
`INVALID_COMMAND`。

---

## 5. 与 HITL / 队列的关系

- HITL 的 `hitl` row 与 `SessionState.pendingInteractions` 共享 `interactionId`。
- 队列命令只改变 `SessionState.queue`，不直接创建助手行。
- 命令 ACK 与 conversation delta 是两条独立通道；客户端不得用 ACK 伪造 assistant/tool 行。
