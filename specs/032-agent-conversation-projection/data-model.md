# Data Model: Agent Conversation Projection

**Feature**: `032-agent-conversation-projection`
**Date**: 2026-12-01

> **2026-12-10 口径更新**：以下方案已裁剪，不再作为验收项：
> 物化展示行表 `ai_agent_conversation_row`（改为服务端内存 `SessionProjection`）；
> workspace 单连接 + topic 订阅（`WorkspaceStreamController` / `workspaceConnectionRegistry`，
> 改为 per-session rows SSE）；独立 `WorkspaceFileProjection` + watcher + 目录 `generation`
> （改为 workspace 磁盘事实 + `workspace_file` 事件失效重读）；命令信封端点
> `WorkspaceCommandController`（改为 `/api/agent/commands`）。
> 仍待实现：`WorkspaceTaskProjection`（FR-036 后半）。

本文件定义协议与运行时模型。`Execution Ledger` 是唯一业务事实源；
`SessionProjection` / `WorkspaceFileProjection` 都是可丢弃、可重建的派生模型。

Row 映射链固定为：`TimelineItemView`（Ledger 投影输入）→ `ConversationRow`（唯一 wire 模型）→ JSON。
不新增后端 `ConversationRowView` 类型；前端的 `ConversationRowView` 只是 React 渲染组件。

---

## 1. 所有权总览

| 模型 | 所有者 | 是否持久化 | 作用 |
|---|---|---|---|
| Execution Ledger 行 | 服务端业务事实 | 是（MySQL） | 唯一业务真相 |
| ConversationRow | 服务端 projection | 否（首版内存） | 前端可渲染的 typed row |
| ConversationSnapshot / Delta | 服务端 projection | 否（有界内存） | 传输给客户端 |
| SessionState | 服务端 projection | 由 ledger 派生 | HITL、todo/plan、队列等会话状态 |
| WorkspaceFileProjection | 服务端 workspace 投影 | 否 | 已裁剪（改为磁盘事实 + 事件失效重读） |
| WorkspaceTaskProjection | 服务端 workspace 投影 | 否 | 工作区任务索引（FR-036 后半，未实现） |
| 客户端 ConversationProjectionStore | 前端 | 否（内存） | 只应用 snapshot/delta |
| 客户端 PendingCommandRegistry | 前端 | 否（内存） | 命令 ACK 对账 |

---

## 2. ConversationRow（wire v1）

### 2.1 公共字段

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `protocolVersion` | string | 是 | 主.次版本，例如 `1.0` |
| `rowId` | string | 是 | session 内稳定展示身份；同一实体只允许一个 row |
| `entityId` | string | 是 | 业务实体身份：`llm:*` / `tool:*` / `artifact:*` / `subagent:*` / `hitl:*` / `plan:*` / `notice:*` |
| `sessionId` | string | 是 | 所属会话 |
| `runId` | string | 是 | 一次实际执行 |
| `turnId` | string | 是 | 用户可见轮次标签；默认等于触发该 turn 的 requestId |
| `assistantResponseId` | string? | 否 | 同一模型 response 的正文/思考/工具共享 |
| `kind` | enum | 是 | 见 2.2 |
| `status` | enum | 是 | `RUNNING` / `WAITING_INPUT` / `COMPLETED` / `FAILED` / `CANCELLED` |
| `orderKey` | number | 是 | 稳定排序键；首次分配后不变 |
| `parentRowId` | string? | 否 | 工具/产物的嵌套父行；子 Agent 不使用 |
| `createdAt` | string (ISO-8601) | 是 | 行首次出现时间 |
| `updatedAt` | string (ISO-8601) | 是 | 最后一次事实更新时间 |
| `payload` | object | 是 | 自包含渲染数据，按 kind 定义 |

### 2.2 Row kinds（首版冻结 10 种）

| kind | 实体身份 | payload 必需字段 | 说明 |
|---|---|---|---|
| `turnHeader` | `turnId` | `title`, `startedAt`, `status` | 用户可见轮次边界；只做标签，不移动行 |
| `userInput` | `clientCommandId` | `text`, `attachments`, `accepted` | ACK 后由服务端稳定行替换乐观临时行 |
| `assistantText` | `assistantResponseId` | `text`, `phase`(`intermediate`/`final`) | 一条模型 response 一条 row；流式 append 到同一 row |
| `reasoning` | `assistantResponseId` + 序号 | `text` | 思考内容；可与正文同 response |
| `toolCall` | `toolCallId` | `toolName`, `displayName`, `input`, `output?`, `error?`, `artifacts?` | 工具状态封闭；完成后不回到 RUNNING |
| `artifact` | `artifactId` | `path`, `title`, `mime`, `previewKind`, `size?` | 产物引用；文件事实仍以 workspace 投影为准 |
| `plan` | `planId` | `title`, `steps[]`, `currentStep?` | `SessionState.todoPlan` 的只读展示投影；不是 workspace task，也不是状态源 |
| `hitl` | `interactionId` | `interactionType`, `prompt`, `options?`, `resolved?` | 与 `SessionState.pendingInteractions` 共享身份 |
| `subagent` | `childSessionId` | `childSessionId`, `childRequestId?`, `agentName`, `summary`, `state` | 父会话只保留摘要，不注入子行 |
| `systemNotice` | `eventId` | `level`, `message`, `code?` | 未知 kind 的安全 fallback |

**明确排除**: `task` 不是 conversation row。会话内 todo/plan 属于 `SessionState`；
工作区任务索引属于 `WorkspaceTaskProjection`。

**userInput 规则**: 乐观行只存在于客户端，用 `clientCommandId` 标识；服务端 ACK 返回稳定
`rowId` 后替换，不按文本去重。服务端 snapshot/delta 中的 `userInput` 是已接受事实。

### 2.3 行自包含规则

- 渲染一行不得要求读取另一行的正文来补事实。
- 工具行的 `artifacts` 只能携带展示引用；文件是否存在、版本、可预览性由 workspace 投影回答。
- 子 Agent 行只带身份与摘要；子轨迹必须通过 `childSessionId` 独立订阅。
- `payload` 中禁止出现原始 SSE 帧、`resultMap`、`eventData` 或前端需要二次解析的自由 JSON 字符串。

---

## 3. ConversationSnapshot / Delta

### 3.1 Frame envelope

```json
{
  "protocolVersion": "1.0",
  "frameType": "hello | ack | snapshot | delta | heartbeat | error",
  "workspaceId": "ws_...",
  "topic": "conversation | files | taskIndex",
  "sessionId": "session-...",
  "logEpoch": "epoch-uuid",
  "seq": 42,
  "sentAt": "2026-12-01T10:00:00.000Z",
  "payload": {}
}
```

### 3.2 ConversationSnapshot

| 字段 | 说明 |
|---|---|
| `sessionId` | 会话 |
| `logEpoch` | 投影纪元；服务重启或重建后变化 |
| `seq` | 快照覆盖到的水位 |
| `watermark` | 已提交事实的最大序号 |
| `status` | `RUNNING` / `WAITING_INPUT` / `TERMINAL` |
| `rows` | `ConversationRow[]`，按 `orderKey` 升序 |
| `hasOlder` | 是否还有更早行 |
| `state` | `SessionState` 摘要（pendingInteractions、todo/plan、queue） |

**规则**: 客户端收到 snapshot 时整体替换当前 session store，不合并。

### 3.3 ConversationDelta

| 操作 | 语义 | 规则 |
|---|---|---|
| `upsertRow` | 新增或整行替换 | 以 `rowId` 为键；终态不可回退 |
| `appendText` | 向 `assistantText` / `reasoning` 追加增量 | 只允许目标 row 处于 RUNNING；带 `fromSeq/toSeq` |
| `updateStatus` | 更新行状态 | 只允许单向状态迁移 |
| `removeRow` | 移除行 | 只用于事实被撤销的明确场景，不用于“换组” |
| `snapshotRequired` | 要求客户端重新取快照 | 水位断裂、epoch 变化、保留窗不足 |

**规则**:

- delta 必须满足 `seq === localSeq + 1`；否则丢弃并请求 snapshot。
- 同一 `rowId` 的重复 upsert 幂等。
- 不允许字段级 patch；结构变化一律整行替换。

---

## 4. SessionProjection（服务端运行时）

| 字段 | 类型 | 说明 |
|---|---|---|
| `sessionId` | string | 会话 |
| `workspaceId` | string | 工作区；v1 映射为 `rootSessionId` |
| `logEpoch` | string | 每次进程启动/重建生成 |
| `seq` | long | 已发布 delta 水位 |
| `rows` | `Map<rowId, ConversationRow>` | 当前行集合 |
| `order` | `List<rowId>` | 稳定顺序 |
| `turnIndex` | `Map<turnId, TurnMeta>` | 轮次边界与状态 |
| `state` | `SessionState` | HITL、todo/plan、队列 |
| `deltaWindow` | ring buffer | 有界 delta 保留窗 |
| `leases` | int | 前端 pane 引用计数；0 时可淘汰 |

### 4.1 生命周期

```text
打开会话 / 收到实时事实
  → ensureProjection(sessionId)
  → cold replay（若内存不存在）
  → warm（保留 delta 窗）
  → 所有 lease 释放且空闲超过 TTL
  → evict（可从 ledger 重建）
```

### 4.2 订阅裁决

```text
client hello { logEpoch, seq }
  ├─ logEpoch 不同 → snapshot
  ├─ seq 在保留窗内 → resume(delta from seq+1)
  └─ seq 过旧/断裂 → snapshot
```

客户端不得自行决定合并方式。

---

## 5. SessionState

`SessionState` 是会话级状态，不是 conversation row 的替代容器。

| 字段 | 说明 |
|---|---|
| `pendingInteractions[]` | 待确认交互；与 `hitl` row 共享 `interactionId` |
| `todoPlan` | 当前会话的 todo/plan；可投影为只读 `plan` row，但状态本身独立且为唯一事实 |
| `queue[]` | 排队中的用户命令 |
| `runStatus` | 当前 run 状态 |
| `lastError?` | 最近一次明确失败 |

**规则**: `pendingInteractions` 与 `hitl` row 必须同时恢复；不允许一个有一个没有。

---

## 6. SubagentLink 与 Ledger 映射

### 6.1 结构化事实

`ai_agent_tool_invocation` 已有（迁移 `20261130_tool_invocation_child_identity.sql`）：

| 列 | 类型 | 说明 |
|---|---|---|
| `child_session_id` | VARCHAR(128) NULL | 派发生成的子会话 |
| `child_request_id` | VARCHAR(64) NULL | 子会话首个 run |

写入时机：`SubAgentRunner` 完成子会话持久化之后、子 run 启动之前；
以父 `runId` + 父 `parentToolUseId` 幂等更新。失败 fail-open，不影响主流程。

### 6.2 映射

| ConversationRow | Ledger 来源 |
|---|---|
| `assistantText` | `ai_agent_llm_invocation` + response 文本 |
| `reasoning` | LLM invocation reasoning |
| `toolCall` | `ai_agent_tool_invocation` + tool output |
| `artifact` | artifact 表 |
| `subagent` | tool invocation 的 `child_session_id` / `child_request_id` |
| `plan` | run/plan 事实 |
| `hitl` | interaction 事实 |
| `systemNotice` | run/system 事件 |

`ai_agent_timeline_item` 继续作为时间线目录与顺序锚点，不承载完整 payload。

---

## 7. CommandEnvelope / Acknowledgement

### 7.1 CommandEnvelope

| 字段 | 说明 |
|---|---|
| `commandId` | 客户端生成，幂等键 |
| `clientCommandId` | 乐观用户行关联 |
| `type` | `send` / `stop` / `queue` / `guide` / `resolveInteraction` |
| `sessionId` | 目标会话 |
| `payload` | 命令参数 |

### 7.2 Ack

| 字段 | 说明 |
|---|---|
| `commandId` | 回显 |
| `accepted` | 是否接受 |
| `rowId?` | `send` 被接受后返回的稳定用户行 rowId |
| `errorCode?` | 拒绝原因 |
| `state` | 命令执行后的 session 状态摘要 |

**规则**: ACK 丢失时前端只对账，不自动重放；重复 `commandId` 必须幂等。

---

## 8. WorkspaceFileProjection

### 8.1 FileEntry

| 字段 | 说明 |
|---|---|
| `path` | workspace 相对路径 |
| `name` | 文件名 |
| `type` | `file` / `directory` |
| `size` | 字节数 |
| `mtime` | 最后修改时间 |
| `contentVersion` | 内容版本（hash 或单调版本） |
| `origin` | `agent` / `user` / `external` / `unknown` |
| `writerAgentId?` | 写入来源 Agent |
| `deleted` | 软删除标记 |

### 8.2 Projection 状态

| 字段 | 说明 |
|---|---|
| `workspaceId` | 工作区；v1 映射为 `rootSessionId`，不新增 workspace 实体 |
| `generation` | 目录代次，每次有效变更递增 |
| `seq` | delta 序号 |
| `entries` | 当前文件集合 |
| `lastFullScanAt` | 最近全量扫描时间 |

### 8.3 文件 delta

| 操作 | 语义 |
|---|---|
| `fileUpsert` | 新增或更新文件 |
| `fileRemove` | 删除或重命名移除 |
| `dirGeneration` | 目录代次变化，客户端应丢弃旧列表响应 |

**规则**:

- 同一路径并发写入以最后一次成功写入为准，不自动合并。
- 预览响应必须带 `generation` / `contentVersion`；客户端拒绝比当前更旧的响应。
- 文件树不复用 conversation snapshot/delta。

---

## 9. WorkspaceTaskProjection

| 字段 | 说明 |
|---|---|
| `taskId` | 工作区任务身份 |
| `title` | 标题 |
| `status` | 任务状态 |
| `sessionId?` | 来源会话 |
| `updatedAt` | 更新时间 |

**规则**: 任务索引可投影为 UI 的 workspace 任务面板，但不得以 `task` row 进入 conversation 轨迹。

---

## 10. 状态迁移

### 10.1 Row 状态

```text
RUNNING → WAITING_INPUT → RUNNING
RUNNING → COMPLETED
RUNNING → FAILED
RUNNING → CANCELLED
WAITING_INPUT → CANCELLED
```

禁止：`COMPLETED` / `FAILED` / `CANCELLED` → `RUNNING`。
迟到帧只能补充元数据（output、error、summary），不能重开运行态。

### 10.2 Run 状态

```text
PENDING → RUNNING → SUCCESS / FAILED / STOPPED / TIMEOUT
PENDING → WAITING_INPUT → RUNNING
```

后台唤醒和子 Agent 回传必须创建新的 run，而不是复活旧 run。

### 10.3 文件状态

- 写入成功 → `fileUpsert` + `generation++`
- 删除成功 → `fileRemove` + `generation++`
- 外部变更 → watcher 检测后 `fileUpsert` / `fileRemove` + `generation++`

---

## 11. 验证规则

1. `rowId` 在 session 内唯一；同一实体重复 upsert 必须幂等。
2. `orderKey` 首次分配后不可变；不得为了轮次分组重新排序。
3. `assistantText` 同一 `assistantResponseId` 只能有一个 row。
4. `toolCall` 同一 `toolCallId` 只能有一个 row；终态不可回退。
5. `subagent` 必须有 `childSessionId`；没有子会话的派发不得伪造身份。
6. `hitl` 与 `pendingInteractions` 的 `interactionId` 必须一致。
7. snapshot 与 delta 的 `logEpoch` 必须一致；不一致拒绝 delta。
8. 未知字段忽略；未知 kind 通过 envelope 校验后渲染 `systemNotice`，known kind 才校验 payload；不支持主版本 → 明确错误。
9. 文件预览响应必须匹配当前 `generation` / `contentVersion`。
10. 任何 projection 都可从 ledger 重建；不得要求用户迁移会话。

---

## 12. 不持久化的内容

- 客户端滚动位置、展开状态、选中 tab 等 UI 偏好：只存本地。
- `ConversationRow` 本身：首版内存派生，不建表。
- 临时 optimistic 用户行：服务端 ACK 后由稳定 row 替换。
- delta 保留窗：运行时内存，跨重启由 snapshot/cold replay 兜底。
