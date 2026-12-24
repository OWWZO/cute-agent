# Data Model: Hermes 长期记忆机制移植

> 执行事实仍以 Execution Ledger 为准。本模型描述 LTM 领域实体与持久化映射，**不是**第二套对话账本。

## 1. 分层关系

```text
Execution Ledger (session/run/tool/artifact)     ← 唯一事实/UI 回放源
        │
        │ 写投影
        ▼
Working Memory (session 级, working_memory_*)   ← 跨轮 LLM hydrate
        │
        │ 协作（不替代）
        ▼
LTM Curated (user 级, prompt_memory curated/user) ← 有界策展
        │
        │ 可选镜像 / prefetch
        ▼
LTM Deep Provider (Holographic | OpenViking)    ← 运行时至多一个
```

## 2. Curated Memory Entry

### 2.1 职责

用户级长期条目：用户画像/偏好 或 环境与约定事实。

### 2.2 属性

| 字段 | 含义 | 约束 |
|------|------|------|
| `ownerType` | USER / VISITOR | 必填 |
| `ownerId` | 用户或访客稳定 ID | 必填，隔离键 |
| `scope` | `user` / `curated` | 对应 Hermes USER.md / MEMORY.md |
| `content` | 条目正文 | 非空；精确去重 |
| `sourceSessionId` | 写入来源 session | 元数据，可空 |
| `sourceRequestId` | 写入来源 request | 元数据，可空 |
| `writeOrigin` | tool / background_review / system | 观测 |
| `status` | ACTIVE / PENDING_APPROVAL / DELETED | 审批开启时 PENDING 不可注入 |
| `createdAt` / `updatedAt` | 时间 | |

### 2.3 规则

- 同 owner + scope 下 content 精确重复 → 幂等成功
- 字符总量 ≤ 配置上限；超限拒绝新增（返回需 consolidate）
- 跨 owner 读写禁止

## 3. Memory Stream（持久化映射）

### 3.1 表：`ai_agent_prompt_memory_stream`（演进）

| 变更 | 说明 |
|------|------|
| 新增 `owner_type` VARCHAR(16) | USER/VISITOR；兼容旧行可默认 SESSION |
| 新增 `owner_id` VARCHAR(64) | 用户级键；SESSION 模式下可等于 session_id |
| `session_id` | 保留；curated/user 流可填最后写入 session 或空策略见迁移 |
| `memory_scope` | 扩展枚举值：`curated`、`user`（及既有 REACT 等） |
| 唯一键 | 演进为 `(owner_type, owner_id, memory_scope, prompt_contract_id, tool_contract_id)` |

### 3.2 表：`ai_agent_prompt_memory_turn` / `message`

- 继续用 turn/message 表达策展条目的发布版本，**或**
- 简化路径：curated 流用单 turn 承载全量条目列表（实现可选，tasks 中选定一种并测试锁死）

**推荐简化（实现友好）**：  
curated/user 不走多 turn 增量消息语义，而用 stream 头 + **条目表**（见下）更清晰。

### 3.3 表：`ai_agent_ltm_curated_entry`（推荐新增）

若 prompt_memory_message 行模型不适配「条目列表」，新增：

| 字段 | 类型 | 说明 |
|------|------|------|
| id | BIGINT PK | |
| stream_id | BIGINT | FK stream |
| owner_type / owner_id | | 冗余便于隔离查询 |
| scope | VARCHAR(32) | curated/user |
| content | TEXT | |
| status | VARCHAR(32) | ACTIVE/PENDING/... |
| source_session_id | VARCHAR(64) | |
| source_request_id | VARCHAR(64) | |
| write_origin | VARCHAR(32) | |
| deleted | TINYINT | |
| create_time / update_time | DATETIME | |
| UNIQUE | (stream_id, content hash 或 content 前缀) | 去重 |

> 计划允许二选一：纯 prompt_memory 消息行 **或** curated_entry 表；实现阶段在 tasks 中固定一种。

## 4. Memory Provider

### 4.1 领域对象（非表）

| 属性 | 含义 |
|------|------|
| `name` | builtin / holographic / openviking |
| `external` | 是否占用「唯一外部」槽位 |
| lifecycle | initialize, prefetch, syncTurn, onSessionEnd, onSessionSwitch, onPreCompress, onMemoryWrite, shutdown |

### 4.2 运行时约束

- Manager 内最多 1 个 `external=true` 且 active
- builtin 始终可注册

## 5. Prefetch Block

| 属性 | 含义 |
|------|------|
| `rawText` | Provider 返回 |
| `fencedText` | 加 `<memory-context>` 与 system note 后 |
| `sanitized` | 剥离伪造围栏后 |

不持久化为对话消息事实；可日志观测。

## 6. Write Pending（可选，审批开启时）

### 表：`ai_agent_ltm_write_pending`

| 字段 | 含义 |
|------|------|
| id | PK |
| owner_type/id | |
| action | add/replace/remove |
| target_scope | user/curated |
| content / old_text | |
| status | PENDING/APPROVED/REJECTED |
| created_at | |

默认审批关闭时可不写此表。

## 7. Working Memory / Ledger（既有，不改语义）

- `ai_agent_working_memory_*`：session 级 hydrate，LTM 只协作
- `ai_agent_dialogue_*`：执行事实，LTM 不复制

## 8. 状态转换

### Curated Entry

```text
(new) --add--> ACTIVE
ACTIVE --replace--> ACTIVE (content 变更)
ACTIVE --remove--> DELETED
(new) --add+approval--> PENDING_APPROVAL --approve--> ACTIVE
PENDING_APPROVAL --reject--> REJECTED
```

### Session Boundary（深度 Provider）

```text
onSessionEnd(old) → onSessionSwitch(new, reset?)
```

用户级 curated **不**因 switch 清空。

## 9. 验证要点

- 同 owner 跨 session 读一致
- 异 owner 交叉读为 0
- 容量满拒绝
- 审批未通过不注入
)
