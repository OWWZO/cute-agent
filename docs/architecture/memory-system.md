---
title: 记忆系统架构
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2027-01-01
verified_commit: feat/034-batch10（spec 034 第 10 批）
scope: working memory + compaction + long-term memory
source_zread:
supersedes:
superseded_by:
---

# 记忆系统架构

> spec 034 第 2、4 批收官口径：工作记忆与长期记忆都已切到 Muse 式分层，
> 旧 Working Memory 三表、策展记忆表、专用 memory 工具与 `session_search`
> 均已退役。

## 它解决什么问题

“记忆”分三层：当前请求上下文、会话上下文清单与压缩、跨会话长期记忆。
三层不是同一个东西，不能互相替代。

## 当前系统怎么做

- **请求上下文**：`AgentContext.messages` 承载当前轮消息；接近预算时压缩，
  工具调用与工具结果不能被压缩边界拆开。
- **会话上下文**：`agent_context_items` 是上下文清单（顺序与种类），正文只存
  `runtime_messages` 一份；`agent_compactions` 只记摘要与被替代范围，
  不复制 HEAD/TAIL、不保留失效代际。装配读清单加 active compaction，
  HITL resume 按 request 与 context seq 范围装配。
- **长期记忆**：每用户 Home 下 Markdown 文件层为真相源——`MEMORY.md`
  核心层常驻注入（上限 40000 字符，超限细节下沉）、`memory/topics/` 主题、
  `memory/people/` 与 `memory/groups/` 人物群组页、`memory/YYYY-MM-DD.md`
  每日蒸馏笔记。MySQL 六表（`memory_claims` / `memory_entries` /
  `memory_entry_attributes` / `memory_metadata` / `memory_embedding_models` /
  `memory_embeddings`）只是可重建索引：文件写入发事件进 `runtime_outbox`，
  投影器 upsert claim 与 `runtime_search_documents`，手动改文件靠监听 diff 重建。
- **搜索分工**：`runtime_search_documents` 只索引提炼结论、用户输入、
  Agent 最终回复、沉淀 Markdown 切块与热点文章；工具结果、中间消息、
  系统提示、压缩摘要不进。工具面为 `memory_search` / `memory_get` /
  `memory_explain` / `chat_read_messages` / `forget_plan` / `forget_confirm`
  与受限 `ledger_sql`（安全视图 + owner 注入）。
- **蒸馏**：每日凌晨加空闲触发，压缩前 flush 保留，
  `agent_session_memory_capture_deadlines` 防漏防重；记忆捕获并入 work tree
  （`runtime_work_items` work_class=memory_capture）。

## 关键不变量

- 文件层是真相源，索引表删了能重建；纠正后旧说法搜索命中数为 0。
- 核心层只留结论与指针，细节下沉主题文件。
- 子 Agent 记忆按 child session 与 owner 隔离；跨账号搜索不串。
- 旧策展记忆只经 `scripts/import_legacy_curated_memory.py` 一次性导入
  （读外部旧库），生产链路不再读写旧表。

## 证据

- `specs/034-full-db-muse-alignment/data-model.md` Memory 域一节
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/file/`
  （`JdbcMemoryIndexService` 投影、`MemoryDistillScheduler` 蒸馏调度）
