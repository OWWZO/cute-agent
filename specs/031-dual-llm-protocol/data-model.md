# Phase 1 Data Model: Dual LLM Protocol, MCP Modernization & Live Tool Streaming

**Feature**: `031-dual-llm-protocol`

## Design Rules

- 现有表只做向后兼容的增量扩展；旧行必须能在不执行数据回填的情况下工作。
- Responses opaque 状态、MCP requestState 和工具参数实时流都不能进入公开历史消息契约。
- 实时 delta/progress 是瞬时 UI 数据；历史重建只依赖最终 Ledger / ToolInvocation 事实。
- MCP 冷却和能力快照是运行期状态，不新增持久化账本。

## Persistent Entities

### API Connection (`ai_client_api`)

| Field | Type | Rules |
|---|---|---|
| `api_id` | VARCHAR(64) | 唯一业务键，不变 |
| `base_url` | VARCHAR(255) | 不变 |
| `api_key` | VARCHAR(255) | 继续使用现有敏感字段保护 |
| `completions_path` | VARCHAR(255) | 保留；Chat Completions 使用 |
| `responses_path` | VARCHAR(255), nullable | Responses 使用；Responses 模式下启用前必须非空 |
| `api_mode` | VARCHAR(24), NOT NULL, default `chat_completions` | 枚举：`chat_completions` / `responses` |
| `embeddings_path` | VARCHAR(255) | 不受本次协议切换影响 |
| `status` | TINYINT | 不变 |

**Validation**:

- `api_mode=responses` 时，`responses_path` 必填。
- `api_mode=chat_completions` 时，继续使用 `completions_path`。
- 未使用的路径可为空，不要求删除。
- 历史行没有 `api_mode` 时按 `chat_completions`。

### Model Configuration (`ai_client_model`)

| Field | Type | Rules |
|---|---|---|
| `model_id` | VARCHAR(64) | 唯一模型引用 |
| `api_id` | VARCHAR(64) | 必须指向已存在 API Connection |
| `model_name` | VARCHAR(64) | 上游模型名 |
| `model_usage` | VARCHAR(128) | fallback 语义保持现状 |
| `supports_thinking` | TINYINT | 不改变 reasoning 配置语义 |
| `responses_probe_status` | VARCHAR(24), default `NOT_CHECKED` | `NOT_REQUIRED` / `NOT_CHECKED` / `PASSED` / `FAILED` |
| `responses_probe_at` | DATETIME(3), nullable | 最近一次真实探测时间 |
| `responses_probe_error` | VARCHAR(1024), nullable | 脱敏错误摘要，不含 key/token |
| `status` | TINYINT | 不变 |

**Validation**:

- API 为 `chat_completions` 时，Responses probe 状态为 `NOT_REQUIRED`。
- API 从 `chat_completions` 切换到 `responses` 时，该 API 下模型 probe 状态失效为 `NOT_CHECKED`。
- Responses 模型启用、可被用户选择或允许进入任务前，必须为 `PASSED`。
- 探测失败只阻止该模型，不自动修改 API 协议或切换其他模型。

### Working Memory Message (`ai_agent_working_memory_message`)

| Field | Type | Rules |
|---|---|---|
| `role` | VARCHAR(16) | 不变 |
| `reasoning_content` | MEDIUMTEXT | 继续保存可展示 reasoning 文本 |
| `tool_call_id` | VARCHAR(128) | 不变 |
| `tool_calls_json` | JSON | 保存标准化工具调用 |
| `provider_state_json` | JSON, nullable | 仅 assistant + Responses 可写；隐藏、不可公开 |
| `visibility` | VARCHAR(32) | 现有 `ALL` / `MODEL_ONLY` 不变 |

**`provider_state_json` invariants**:

- 必须包含协议版本、模型引用、API 标识和原始条目顺序。
- 只能由协议适配层读取；普通消息查询、Replay、LTM、Session Search 不读取。
- `model + apiId + protocol` 不匹配时不得使用。
- run 终态后清空；历史 assistant 文本仍保留。
- 损坏或不完整时 fail closed。

### MCP Configuration (`ai_client_tool_mcp`)

| Field | Type | Rules |
|---|---|---|
| `mcp_id` | VARCHAR(64) | 不变 |
| `mcp_name` | VARCHAR(50) | 不变 |
| `transport_type` | VARCHAR(20) | 继续支持 `sse` / `stdio` / `streamable_http` |
| `transport_config` | VARCHAR(1024) | 敏感配置保持隐藏 |
| `client_scope` | VARCHAR(24), default `SHARED` | `SHARED` / `PER_REQUEST` / `CUSTOM` |
| `required_capabilities_json` | JSON, nullable | Tools / Resources / Prompts / Completions 子集 |
| `cooldown_seconds` | INT, default 60 | 服务不可用后的冷却时间 |
| `request_timeout` | INT | 继续保留现有时间语义 |
| `status` | TINYINT | 不变 |

**Validation**:

- `required_capabilities_json` 只接受已知能力枚举。
- 缺失必需能力时服务不可进入可用快照。
- `CUSTOM` 第一版仍由现有 transport/config 字段派生，不新增任意脚本执行能力。
- 旧行默认 `SHARED`，不要求迁移。

### HITL User Question (`ai_agent_user_question`)

不新增列。扩展 `resume_context_json` 的嵌套内容：

```json
{
  "entryAgent": "main",
  "agentType": 1,
  "model": "model-ref",
  "mcpInput": {
    "mcpId": "filesystem",
    "toolName": "write_file",
    "toolCallId": "call_...",
    "requestState": "<opaque MCP state>",
    "requestFingerprint": "<hash>"
  }
}
```

**Validation**:

- `requestState` 只允许 MCP resume 读取，不进入问题正文或公开 API。
- mcpId、toolName、toolCallId 和用户/会话归属必须与 HITL 记录一致。
- 缺失、损坏或不匹配时标记当前调用失败，不重新发起不同工具。

## Runtime Entities

### Protocol Binding

```text
modelRef + apiId + protocol + requestPath + capability
```

每次 LLM 调用解析一次；不冻结 run 级配置。

### Protocol Attempt

```text
requestId + modelRef + apiId + protocol + startedAt + status + error + usage
```

现有 Execution Ledger 仍记录调用事实；不新增第二套持久账本。

### Protocol Continuation State

```text
modelRef + apiId + protocol + orderedProviderItems
```

附着在 assistant 消息；只在匹配上下文中复用。

### MCP Capability Snapshot

```text
mcpId
protocolNegotiated
tools[]
resources[]
prompts[]
completionsSupported
missingRequiredCapabilities[]
generation
loadedAt
```

**Transition rules**:

- `LOADING -> ACTIVE`
- `ACTIVE -> DIRTY -> LOADING -> ACTIVE`（局部通知刷新）
- `ACTIVE -> COOLDOWN -> PROBING -> ACTIVE`
- `COOLDOWN -> DISABLED`（配置停用）
- 在途调用持有创建时的 immutable snapshot reference。

### MCP Cooldown

```text
mcpId + reasonCode + reason + retryAt + failureCount + lastProbeAt
```

运行期内存状态；应用重启后允许重新探测。

### Tool Argument Stream

```text
messageId / streamKey
toolCallId?
toolName?
argumentsTextCumulative
structuredSummary
argsStreaming
truncated
```

仅实时事件，不持久化；完整后转为 ToolInvocation。

### MCP Progress Event

```text
mcpId + toolCallId + progressToken + message + current? + total? + percent?
```

仅实时事件；按 toolCallId 合并。

## Relationships

```text
API Connection 1 --- N Model Configuration
Model Configuration 1 --- N Protocol Attempt
Dialogue Run 1 --- N Conversation Message
Conversation Message 0..1 --- 1 Protocol Continuation State
MCP Configuration 1 --- 1 Runtime Capability Snapshot
MCP Configuration 1 --- 0..1 Runtime Cooldown
Tool Invocation 1 --- N MCP Progress Event (ephemeral)
Tool Invocation 0..1 --- 1 Tool Argument Stream history projection
```

## Migration

Create `db/migrations/20261122_dual_llm_mcp_streaming.sql`:

```sql
ALTER TABLE ai_client_api
  ADD COLUMN api_mode VARCHAR(24) NOT NULL DEFAULT 'chat_completions',
  ADD COLUMN responses_path VARCHAR(255) NULL;

ALTER TABLE ai_client_model
  ADD COLUMN responses_probe_status VARCHAR(24) NOT NULL DEFAULT 'NOT_CHECKED',
  ADD COLUMN responses_probe_at DATETIME(3) NULL,
  ADD COLUMN responses_probe_error VARCHAR(1024) NULL;

ALTER TABLE ai_agent_working_memory_message
  ADD COLUMN provider_state_json JSON NULL;

ALTER TABLE ai_client_tool_mcp
  ADD COLUMN client_scope VARCHAR(24) NOT NULL DEFAULT 'SHARED',
  ADD COLUMN required_capabilities_json JSON NULL,
  ADD COLUMN cooldown_seconds INT NOT NULL DEFAULT 60;
```

No destructive backfill is required. Existing rows preserve prior behavior through defaults.
