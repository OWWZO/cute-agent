# Data Model: Hermes-Style Full Context Compaction

> 执行事实仍以 Execution Ledger 为准。本模型描述压缩作用的 working-memory 投影与审计实体，**不是**第二套对话账本。本期无 schema 变更。

## 1. 分层关系

```text
Execution Ledger (dialogue_session/run/llm/tool/artifact/tool_output_*)
        │  不变（只读真相源）
        ▼
Working Memory Projection (working_memory_turn/message)
        │  压缩可改写 READY → INVALID，写入新 compaction turn
        ▼
Compaction Audit (working_memory_compaction)
        │  记录策略与前后规模
        ▼
Next-turn hydrate: handoff summary + recent tail (+ new user)
```

## 2. Working Memory Message (projection row)

### 2.1 职责

一行对应一条可 hydrate 的 `Message`，供下一轮 LLM 使用。

### 2.2 与压缩相关的语义

| 概念 | 含义 | 约束 |
|------|------|------|
| Handoff summary message | 压缩后的结构化 checkpoint | 内容含 reference-only 前缀与 END marker（或 merge 形态分隔符）；角色可为 USER 或 ASSISTANT |
| Protected head messages | 首次压缩保留的早期 verbatim 消息 | 非 system；二次压缩后不再额外保护 |
| Recent tail messages | 阈值比例选尾 + 强制锚点后的 verbatim 后缀 | 保持 tool-call/result 成对 |
| Legacy continuation summary | 旧版 “This session is being continued…” 前缀 | 必须仍能识别并参与迭代更新 |

### 2.3 识别规则

- 新：内容包含 `[CONTEXT COMPACTION — REFERENCE ONLY]` 或 END marker / merge delimiter
- 旧：内容包含 `This session is being continued from a previous conversation`
- 不再要求 handoff 只能是 USER

## 3. Compaction Window (ephemeral)

内存中的切窗结果，不单独落库。

| 字段 | 含义 |
|------|------|
| `headEnd` | protected head 结束下标（不含 middle） |
| `tailStart` | recent tail 起始下标 |
| `middle` | `[headEnd, tailStart)` 送摘要或本地 fallback |
| `previousSummary` | 若存在旧 handoff，剥前缀后的正文 |

### 规则

- `middle` 为空则不做 full compact
- 切边界必须 tool-safe（不拆 assistant tool_calls 与对应 tool results）
- 最新可行动 user、最新可见 assistant（有文本、非 handoff）必须落入 tail（若存在于 head 之外）

## 4. Compaction Handoff Summary (value object)

| 字段 | 含义 |
|------|------|
| `body` | 结构化 checkpoint 正文（sections） |
| `historicalTaskSnapshot` | grounding 后的最新未完成用户输入 |
| `wrappedContent` | 加 prefix + END（或 merge 形态）后的最终文本 |
| `role` | USER / ASSISTANT（standalone）或 merge 进 tail |

### Sections（最小集合）

1. Historical Task Snapshot  
2. Goal  
3. Constraints & Preferences  
4. Completed Actions  
5. Active State  
6. Blocked  
7. Key Decisions  
8. Resolved Questions  
9. Relevant Files  
10. Critical Context  

## 5. Compaction Outcome (audit)

复用表 `ai_agent_working_memory_compaction`。

| 字段 | 本期约束 |
|------|----------|
| `strategy` | 必须为以下之一：`full-llm` / `local-fallback` / `abort-unchanged` / `drop-oldest`（micro 路径若触发仍可用既有 `micro-only`，但本期不改） |
| `status` | SUCCESS / FAILED（abort 记为未改写成功中止，可用 FAILED 或专用 status；实现选一种并在测试锁死） |
| `before_tokens` / `after_tokens` | abort 时 after≈before |
| `summary_text` | handoff 正文（abort 可空） |
| `error_message` | 超时/永久失败原因摘要 |

### 状态流转（一次 applyIfNeeded）

```text
over threshold
  ├─ permanent summarizer failure → abort-unchanged (stop)
  ├─ circuit open OR transient/timeout → local-fallback
  │     └─ still over threshold → drop-oldest
  ├─ LLM success → full-llm
  │     └─ still over threshold → drop-oldest
  └─ under threshold → no-op
```

## 6. CompactionBudget (config-backed value)

| 字段 | 默认 | 用途 |
|------|------|------|
| `summaryTargetRatio` | 0.20 | tail token 预算 = threshold * ratio |
| `protectFirstN` | 3 | 首次 head 保护 |
| `protectLastN` | 8 | 尾部消息地板（硬顶） |
| `contentMaxChars` | 6000 | 摘要序列化单条上限 |
| `contentHeadChars` | 4000 | 单条保留头 |
| `contentTailChars` | 1500 | 单条保留尾 |
| `summaryInputMaxChars` | 160000 | 摘要输入总上限 |
| `summarizerTimeoutSeconds` | 120 | 业务超时 |
| `sessionMemoryEnabled` | false | 默认关闭快路径 |
| 既有 threshold 字段 | 不变 | `window - min(out,reserve) - buffer` |

## 7. Persistence mapping（无 DDL 变更）

| 领域概念 | 表 |
|----------|----|
| READY / INVALID turns | `ai_agent_working_memory_turn` |
| Message rows | `ai_agent_working_memory_message` |
| Audit | `ai_agent_working_memory_compaction` |

压缩成功（`full-llm` / `local-fallback` / `drop-oldest`）时：旧 READY → INVALID，写入新 turn+messages。  
`abort-unchanged`：不改 turn/message；仍应留下可观测记录（审计行或等价日志+审计约定）。
