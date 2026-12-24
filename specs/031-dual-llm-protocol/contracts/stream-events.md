# Contract: Live Tool and MCP Stream Events

**Feature**: `031-dual-llm-protocol`

本契约只覆盖实时 UI 事件。历史回放仍使用最终 ToolInvocation / Execution Ledger 投影，不依赖 delta 或 progress 事件数量。

## `tool_call_delta`

由 Chat Completions 与 Responses 共用。

```text
{
  "messageType": "tool_call_delta",
  "messageId": "stream:call_123",
  "resultMap": {
    "messageType": "tool_call_delta",
    "status": "streaming",
    "toolCallId": "call_123",
    "streamToolKey": "stream:call_123",
    "toolName": "mcp__filesystem__write_file",
    "argumentsText": "{\"path\":\"notes.md\",\"content\":\"hel",
    "argsStreaming": true,
    "truncated": false
  }
}
```

### Rules

- `argumentsText` 始终是累计值，不是单片增量。
- 参数未完整时 `status=streaming`，不得进入 ToolExecutionPipeline。
- `streamToolKey` 在同一次生成内稳定；真实 `toolCallId` 到达后原地重绑。
- 每个并行工具独立发送，不得把所有参数拼进一张卡。
- 发送前执行敏感字段脱敏和长度限制；实际执行保留完整参数。
- 建议按约 50ms 合并，不允许每个 provider chunk 都强行 SSE。

## Final `tool_call`

完整参数到达后发送最终工具卡事件；其字段沿用现有 `tool_call` 语义：

```json
{
  "messageType": "tool_call",
  "messageId": "call_123",
  "resultMap": {
    "messageType": "tool_call",
    "status": "running",
    "toolCallId": "call_123",
    "toolName": "mcp__filesystem__write_file",
    "input": {
      "path": "notes.md",
      "content": "hello"
    },
    "argsStreaming": false
  }
}
```

前端合并时应：

- 优先使用更长的累计参数直到终态。
- 终态后使用格式化 JSON。
- 终态 `input` 也必须经过与 delta 相同的脱敏和大小限制。
- 不因 delta / final 的 messageId 差异创建第二张真实工具卡。

## `tool_call` Progress Extension

不新增顶层事件类型；在既有 `tool_call` payload 上增加可选字段：

```json
{
  "messageType": "tool_call",
  "resultMap": {
    "status": "running",
    "toolCallId": "call_123",
    "progressText": "Processed 3 of 10 files",
    "progressCurrent": 3,
    "progressTotal": 10,
    "progressPercent": 30
  }
}
```

### Rules

- `progressPercent` 仅在 total/percent 可用时提供。
- 相同 toolCallId 的 progress 原位覆盖最新展示。
- progress 不写入 ToolInvocation，不作为历史回放事实。
- 终态结果到达后清空 progress 展示。
- 任务取消后到达的 progress 直接丢弃。

## MCP Input Required

复用现有 AskUserQuestion/HITL 事件，不新增第二套用户输入协议。事件 payload 可增加脱敏元数据：

```json
{
  "sourceType": "MCP_INPUT_REQUIRED",
  "mcpId": "filesystem",
  "toolName": "write_file",
  "toolCallId": "call_123"
}
```

`requestState` 仅保存在隐藏 resume context，不进入 SSE、用户消息或前端状态。

Resume context 的隐藏形状如下，服务端恢复时必须校验 `mcpId`、`toolName`、`toolCallId` 和 `requestState` 与当前挂起调用一致：

```json
{
  "mcpInput": {
    "mcpId": "filesystem",
    "toolName": "write_file",
    "toolCallId": "call_123",
    "arguments": {
      "path": "notes.md"
    },
    "requestState": "<opaque provider state>"
  }
}
```

- 用户回答只用于恢复同一次 MCP 调用，不重新选择工具或猜测默认参数。
- `requestState` 缺失、损坏或与当前服务/工具不匹配时立即失败，不执行新的调用。
- Prompt 只能由用户或 Agent 显式选择；不得自动拼入 system prompt。

## MCP Cooldown Error

当模型明确调用冷却中的工具时，沿用工具失败卡语义：

```json
{
  "messageType": "tool_call",
  "resultMap": {
    "status": "failed",
    "toolName": "mcp__filesystem__write_file",
    "errorCode": "MCP_COOLDOWN",
    "errorMsg": "MCP service filesystem is cooling down; retry after 2026-11-22T12:01:00+08:00"
  }
}
```

工具发现阶段默认不展示冷却服务；不做全局故障横幅。

## Replay

- Replay 只读取最终 ToolInvocation、运行状态和结果。
- 不重放 `tool_call_delta`、MCP progress 或逐帧脱敏预览。
- 历史无 progress 字段时保持旧版工具卡布局。
- 历史有最终工具调用但无 delta 时不得显示“参数仍在生成”。
