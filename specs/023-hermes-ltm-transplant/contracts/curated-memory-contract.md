# Contract: Curated Memory Store & Memory Tool

## CuratedMemoryStore

### 身份

- 主键维度：`(ownerType, ownerId, scope)`  
- `scope`: `user` | `curated`  
- 跨 session 共享同一逻辑集合  

### 操作

| 操作 | 语义 | 结果 |
|------|------|------|
| `add` | 追加条目 | 重复 content → success 无变更；超容量 → fail 需 consolidate |
| `replace` | 按 oldText 定位替换 | 多匹配且不同 → 要求更具体 |
| `remove` | 删除匹配条目 | 不存在 → 明确结果 |
| `list` / `snapshot` | 读取 ACTIVE 条目 | 用于 system 冻结快照 |
| `usage` | 已用/上限 | 百分比可进 prompt 提示 |

### 审批

- `write-approval.enabled=true` 时，变更先 PENDING，批准后 ACTIVE  
- PENDING 不得进入 system 快照  

### 持久化

- 映射见 [data-model.md](../data-model.md)  
- 禁止写入 ledger 作为消息事实  

## Memory Tool Schema（逻辑）

```text
name: memory
parameters:
  action: add | replace | remove
  target: user | curated   # 对应 scope
  content: string
  old_text: string?        # replace/remove 定位
  operations: array?       # batch 原子合并
```

### 调用后

- 成功且非 staged → `LtmManager.notifyMemoryToolWrite`  
- 响应 JSON 含 `success`、`staged`、`usage`、`message`  

## 注入契约

- **System 冻结快照**：仅 ACTIVE curated+user 全文（有界），会话开始加载；中途写不刷新 system 字节（对齐 SessionPromptFreeze）  
- **Tool 响应**：可返回 live 态确认  

## 禁止向量化（对齐 Hermes Builtin）

- curated/user **不得**写入 Qdrant 或任何 embedding 索引  
- 检索模型：全量有界注入，不是 top-k 语义召回  
- 深度 Provider 的向量能力与 curated 存储隔离，失败不得回写 curated  
)
