# 034 审计缺口 14 实证评估（第 3 阶段）

基准：master 7f7f59b9b 的 schema.sql 实测（脚本计数，非估算）。

## 实测数字

- 表 107 张（本阶段删 4 张空壳后 103 张）+ 8 个 v_ledger_* 视图。
- owner_user_id 可空 78 张表、NOT NULL 15 张；其余无 owner 列
  （多为系统/热点全局域，owner 可空是语义而非疏漏）。
- GENERATED canonical 投影列 43 列；`_id VARCHAR(128)` 列 150 处。
- sessions 约 32 列（含 latest_query_text/latest_summary_text 正文缓存、
  channel_* 渠道列、run_status/event_seq/timeline_seq 水位缓存）。
- runtime_work_items 约 119 列（run/background 扩展列未迁出）。

## 本阶段做了什么

- 空壳表删除顺带消掉 feed_prompts/feed_runs 两张 owner 可空表。
- owner fail-closed 收口：context_chain queryAgentIdentity 不再
  COALESCE 落 'unknown'；memory agentIdOf 不再认 owner IS NULL 的行。

## 没做及原因（不假装全做）

1. **owner 全表 NOT NULL**：78 张可空里多数是热点/调度/系统全局数据
   （ingest/feed/scheduler/eval 等 owner 空 = 系统数据），一刀切 NOT NULL
   会打断热点流水线全部写入。用户域表（memory_*/agent_context_items 等）
   已是 NOT NULL。剩余用户域可空表（agent_agents、sessions、
   runtime_messages 相关、memory_metadata、memory_embeddings 等）须先在
   开发库逐表查空值存量、再逐表核写入方是否恒带 owner，fail-closed
   清理后逐表 ALTER；本阶段开发库 SSH 通道中断，未能执行存量核查，
   故未盲改。下一步：逐表 `SELECT COUNT(*) WHERE owner_user_id IS NULL`
   + 写入方 grep，零空值且恒写 owner 的表先行 NOT NULL。
2. **ID 收紧 CHAR(36)**：150 处 VARCHAR(128) id 列中混有 session_id/
   request_id/work_id 等非 UUID 稳定标识（渠道 ID、run_uid、task_id），
   全量收紧会截断存量。memory_claims.claim_id / memory_entries.entry_id /
   runtime_search_documents.search_document_id 代码侧为 UUID 生成，
   是可先行收紧的候选，但须先查开发库 MAX(CHAR_LENGTH) 与导入 claim
   的确定性 ID 长度再 ALTER；同上因通道中断未盲改。
3. **sessions 瘦身**：latest_* 缓存与 channel_* 列仍有列表/渠道读路径，
   迁出需先改读路径再删列，属跨模块改造，不在本阶段安全面内。
4. **扩展列退役**：43 列 GENERATED + work_items 扩展列是 canonical
   双写同步面，退役须逐列核读写方并切单写，大爆炸风险；按审计务实版
   随功能迭代逐批退役，不一次切。

## 判定

缺口 14 本阶段只完成评估 + fail-closed 收口 + 空壳顺带消减；
owner NOT NULL / ID CHAR(36) 的可做子集已明确候选与前置核查，
待开发库通道恢复后按上列顺序落地。
