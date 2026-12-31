# Contract: 记忆工具组与工具面变更

工具面与 Muse 同形态。删除：`session_search`、专用 memory 读写工具。记忆写入经通用文本文件工具读写 Home 记忆目录，写入规范由 LtmPromptGuidance 铁律约束。子 Agent、cron、flush、review fork 禁止写用户长期画像。

## memory_search

```text
memory_search(queries: string[1..3], maxResults?: int, minScore?: float)
```

- 1 到 3 个 query 并行搜两层，提炼结论在前、对话原文在后。
- 提炼层：memory_claims 与 memory_entries，返回文件路径、行号、claim ID、状态、首次学到时间、结论摘要。默认只出 active 结论，superseded 与 expired 不命中。
- 原文层：只查用户输入与 Agent 最终回复的瘦索引，返回 session、message、日期、说话者、片段。工具结果、中间消息、系统提示、压缩摘要不命中。
- owner 由登录上下文注入，结果只含本账号数据。
- 第一版全文加结构化过滤，向量后置；minScore 语义保留，映射全文相关度。

## memory_get

```text
memory_get(path: string, from?: int, lines?: int)
```

- 只允许读 `MEMORY.md`、`memory/**/*.md` 与侧聊天自己的记忆文件；路径穿越与越界拒绝。
- 返回指定行段原文。

## memory_explain

```text
memory_explain(target: string)  # claim ID、memory:// URI 或 MEMORY.md#L7
```

- 返回谁说的、原话、首次记录、最后强化、置信度、来源是否仍成立、取代链、文件路径行号。

## chat_read_messages

```text
chat_read_messages(message_id?: string, chat_id?: string, before?: int, after?: int)
```

- 按 message_id 读原消息与前后上下文，或按 chat_id 分页翻历史。
- 只含用户与助手可见轮次，不含工具入参、工具结果、子 Agent 私下汇报。
- owner 强制校验，他人会话返回空。

## forget_plan / forget_confirm

```text
forget_plan(query: string) -> plan_id + 清理清单
forget_confirm(plan_id: string) -> 清理报告
```

- 先出计划经用户确认，再全链路清理：记忆文件相关段、claims、entries、search documents、embeddings、原文消息与派生副本。
- 清理写审计 event；报告列明清了什么、保留了什么及原因。
- 未确认不执行；plan 过期作废。

## 写入规范（LtmPromptGuidance）

- 当场写：用户明确记住、纠正、拍板、任务出结果，回复前判断写入。
- 核心层只放身份、偏好、规矩与关键结论，上限 40000 字符，超限细节下沉主题文件。
- 纠正走取代不覆盖；带有效期的 detail 写 valid_until；临时进度、工具流水账不写。
- 后台蒸馏每日凌晨加空闲触发，压缩前 flush 保留；捕获水位线防漏防重。
