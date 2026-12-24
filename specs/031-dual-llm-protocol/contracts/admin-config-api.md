# Contract: Admin Configuration API

**Feature**: `031-dual-llm-protocol`

本契约描述管理台配置接口应保持的向后兼容形状。实现可继续使用现有 DTO 命名，但字段含义如下。

## API Connection

### Create / Update Request

```json
{
  "id": 1,
  "apiId": "openai-main",
  "baseUrl": "https://api.example.com",
  "apiKey": "<redacted>",
  "apiMode": "chat_completions",
  "completionsPath": "/v1/chat/completions",
  "responsesPath": "/v1/responses",
  "embeddingsPath": "/v1/embeddings",
  "status": 1
}
```

**Rules**:

- `apiMode` 缺省为 `chat_completions`。
- `apiMode=chat_completions` 时使用 `completionsPath`。
- `apiMode=responses` 时 `responsesPath` 必须非空。
- 更新 `apiMode` 后，该 API 下 Responses probe 状态失效。
- 响应不得以更宽范围回显 `apiKey`。

### Response

除现有字段外增加：

```json
{
  "apiMode": "responses",
  "responsesPath": "/v1/responses"
}
```

## Model Probe

### Probe Request

```http
POST /api/v1/admin/ai-client-model/{modelId}/probe-responses
```

无请求体或仅包含管理员确认参数。

### Probe Result

```json
{
  "modelId": "gpt-main",
  "apiId": "openai-main",
  "status": "PASSED",
  "probedAt": "2026-11-22T12:00:00+08:00",
  "error": null
}
```

**Rules**:

- 使用该模型发出极小输出上限、无工具、非持久化的真实 Responses 请求。
- 成功必须同时证明路径、鉴权、模型名和响应格式。
- `error` 必须脱敏，不包含 API key、Authorization、opaque payload。
- 探测失败不自动切换 API 协议。

## MCP Configuration

### Create / Update Request

```json
{
  "id": 10,
  "mcpId": "filesystem",
  "mcpName": "Filesystem",
  "transportType": "streamable_http",
  "transportConfig": "<existing sensitive config>",
  "clientScope": "SHARED",
  "requiredCapabilities": ["TOOLS", "RESOURCES"],
  "cooldownSeconds": 60,
  "requestTimeout": 180,
  "status": 1
}
```

**Rules**:

- `clientScope`: `SHARED` / `PER_REQUEST` / `CUSTOM`，缺省 `SHARED`。
- `requiredCapabilities`: `TOOLS` / `RESOURCES` / `PROMPTS` / `COMPLETIONS` 子集。
- 旧客户端无需提交新字段。
- 配置写入后触发对应服务的局部 reload，不执行全局 reload。

### Runtime Status Response

```json
{
  "mcpId": "filesystem",
  "state": "ACTIVE",
  "negotiatedProtocol": "MODERN",
  "capabilities": ["TOOLS", "RESOURCES"],
  "missingRequiredCapabilities": [],
  "cooldownRetryAt": null
}
```

冷却状态：

```json
{
  "mcpId": "filesystem",
  "state": "COOLDOWN",
  "reasonCode": "CONNECT_FAILED",
  "reason": "connection refused",
  "cooldownRetryAt": "2026-11-22T12:01:00+08:00"
}
```

## MCP Prompts and Completions

### List

```http
GET /api/v1/admin/mcp/{mcpId}/prompts
```

```json
[
  {
    "name": "summarize",
    "title": "Summarize",
    "description": "Summarize selected content",
    "arguments": [
      {
        "name": "style",
        "description": "Summary style",
        "required": false
      }
    ]
  }
]
```

### Get

```http
POST /api/v1/admin/mcp/{mcpId}/prompts/get
```

```json
{
  "name": "summarize",
  "arguments": {
    "style": "brief"
  }
}
```

### Complete

```http
POST /api/v1/admin/mcp/{mcpId}/completions
```

```json
{
  "promptName": "summarize",
  "argumentName": "style",
  "value": "br"
}
```

**Rules**:

- Prompt 必须由用户或 Agent 显式选择。
- 返回值可用于管理台预览或显式会话动作，不自动拼入 system prompt。
- 审计只记录选择身份、prompt name 和参数摘要，不记录敏感参数原文。
