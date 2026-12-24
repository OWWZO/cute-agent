# Conversation Protocol v1

**Feature**: `032-agent-conversation-projection`
**Status**: 设计冻结（实现前需通过 golden fixture）

本协议定义前端唯一允许消费的会话数据面。前端不得从原始 SSE 帧、`eventData`、
`chat.tasks` 或 `multiAgent.tasks` 重建助手、工具、子 Agent 或终答事实。

---

## 1. 端点

### 1.1 观察流

```http
GET /api/workspace/{workspaceId}/stream
Accept: text/event-stream
```

**v1 映射**: `workspaceId` 等于 `rootSessionId`（Agent 树的根会话）。协议保留抽象字段，
但首版不新增 workspace 实体；实际文件根目录仍由服务端 `workspaceRoot` 解析。

查询参数：

| 参数 | 必填 | 说明 |
|---|---|---|
| `clientId` | 是 | 标签页/窗口实例 ID，用于诊断与多标签页收敛 |
| `logEpoch` | 否 | 客户端已知的投影纪元；缺省表示只要 snapshot |
| `seq` | 否 | 客户端已应用的水位；与 `logEpoch` 一起用于 resume 裁决 |

SSE 事件：

- `event: hello`：连接建立，返回 `connectionId`、服务端协议版本、心跳间隔。
- `event: frame`：`ConversationFrame` / `FileFrame` / `TaskIndexFrame`。
- `event: heartbeat`：空闲心跳；客户端不得因心跳重建连接。
- `event: error`：协议错误；带 `code` 与 `retryable`。

### 1.2 订阅

```http
POST /api/workspace/{workspaceId}/subscriptions
Content-Type: application/json

{
  "topics": ["conversation", "files", "taskIndex"],
  "sessionIds": ["session-..."],
  "logEpoch": "epoch-...",
  "seq": 42
}
```

响应为每个 topic 的初始 `snapshot`（通过 SSE 推送，HTTP 只返回订阅 ID）。

**规则**:

- 一个 workspace 一条 SSE；多个 pane/标签页复用连接。
- `sessionIds` 只影响 `conversation` topic；`files` / `taskIndex` 是 workspace 级。
- 取消订阅使用 `DELETE /api/workspace/{workspaceId}/subscriptions/{subscriptionId}`。

### 1.3 命令

见 `commands-v1.md`。命令走 HTTP，不通过 SSE 发送。

---

## 2. Frame Envelope

```json
{
  "protocolVersion": "1.0",
  "frameType": "snapshot",
  "workspaceId": "ws_...",
  "topic": "conversation",
  "sessionId": "session-...",
  "logEpoch": "epoch-uuid",
  "seq": 42,
  "sentAt": "2026-12-01T10:00:00.000Z",
  "payload": {}
}
```

| 字段 | 说明 |
|---|---|
| `protocolVersion` | `MAJOR.MINOR`；主版本不匹配必须拒绝 |
| `frameType` | `hello` / `snapshot` / `delta` / `heartbeat` / `error` |
| `topic` | `conversation` / `files` / `taskIndex` |
| `sessionId` | conversation topic 必填；files/taskIndex 为 null |
| `logEpoch` | 投影纪元；进程重启/重建后变化 |
| `seq` | 该 topic 内的连续水位 |
| `payload` | 按 topic/frameType 定义 |

---

## 3. Conversation Snapshot

```json
{
  "sessionId": "session-...",
  "status": "RUNNING",
  "watermark": 128,
  "hasOlder": true,
  "rows": [],
  "state": {
    "pendingInteractions": [],
    "todoPlan": null,
    "queue": []
  }
}
```

**规则**:

- 客户端整体替换该 session 的 row 集合与 `SessionState`。
- snapshot 必须覆盖到 `seq`；之后只接受 `seq + 1` 的 delta。
- 首屏使用尾窗 snapshot；更早内容通过 `GET /api/agent/sessions/{sessionId}/conversation/older?beforeOrderKey=...` 获取。

---

## 4. Conversation Delta

```json
{
  "sessionId": "session-...",
  "operations": [
    { "op": "appendText", "rowId": "assistant:llm:123", "delta": "Hello", "fromSeq": 43, "toSeq": 43 },
    { "op": "upsertRow", "row": { } },
    { "op": "updateStatus", "rowId": "tool:abc", "status": "COMPLETED" }
  ]
}
```

允许的 `op`：

| op | 必填 | 语义 |
|---|---|---|
| `upsertRow` | `row` | 新增或整行替换 |
| `appendText` | `rowId`, `delta`, `fromSeq`, `toSeq` | 只允许 RUNNING 的文本行 |
| `updateStatus` | `rowId`, `status` | 单向状态迁移 |
| `removeRow` | `rowId`, `reason` | 明确撤销 |
| `snapshotRequired` | `reason` | 客户端必须重新取 snapshot |

**规则**:

- delta 必须连续；`seq` 断裂或 `logEpoch` 变化时客户端丢弃并重新 snapshot。
- 同一 `rowId` 重复 upsert 幂等。
- 终态行收到迟到 `upsertRow` 时只能补元数据，不得回到 RUNNING。
- 服务端不得把 snapshot 内容拆成 delta 重放；结构变化必须整行。

---

## 5. Resume 裁决

服务端根据 `{logEpoch, seq}` 返回：

| 条件 | 响应 |
|---|---|
| `logEpoch` 相同且 `seq` 在保留窗内 | 从 `seq + 1` 连续 delta |
| `logEpoch` 相同但 `seq` 过旧/断裂 | 完整 snapshot |
| `logEpoch` 不同 | 完整 snapshot，并更新客户端 epoch |
| 主版本不支持 | `error{code:"UNSUPPORTED_PROTOCOL_VERSION"}` |

客户端不得自行拼接两段 snapshot，也不得把历史 HTTP 结果与实时 delta 合并。

---

## 6. 轮次边界

- `turnId` 变化表示新用户可见轮次。
- 后台任务完成唤醒会话时，服务端创建新 run，并分配新 `turnId`。
- 子 Agent 回传结果在主会话中表现为新的 `assistantText` / `subagent` 行，不替换上一轮 `final` 行。
- `orderKey` 跨 turn 单调递增；不得因为分组把行移回旧 turn。

---

## 7. 未知内容与错误

| 场景 | 行为 |
|---|---|
| 未知字段 | 忽略，不影响已知字段 |
| 未知 row kind | 通过 envelope 校验后渲染 `systemNotice`，保留原始 kind 与 rowId 供诊断；schema 只对 known kind 校验 payload |
| 未知 topic | 忽略该帧，记录诊断 |
| 不支持主版本 | 拒绝连接/订阅，显示明确升级提示 |
| snapshot 解析失败 | 断开并按退避重试；不得渲染半截数据 |

错误码：

```text
UNSUPPORTED_PROTOCOL_VERSION
SESSION_NOT_FOUND
SESSION_ACCESS_DENIED
SUBSCRIPTION_LIMIT
PROJECTION_UNAVAILABLE
INVALID_COMMAND
```

---

## 8. 兼容与版本

- 首版只保证同版本前后端；旧客户端收到 `UNSUPPORTED_PROTOCOL_VERSION`。
- 次版本升级只允许新增可选字段/新 row kind；旧客户端忽略未知内容。
- 主版本升级必须前后端协调发布。
