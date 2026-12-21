---
title: 数据字段字典
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-21
verified_commit: 86e17304
scope: db + trigger + case + domain + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 数据字段字典

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/db/schema.sql`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
- 关键数据表 / 事件字段：`ai_agent_dialogue_session`、`ai_agent_dialogue_run`、
  `ai_agent_llm_invocation`、`eventSeq`、`eventId`、`itemId`
- 保护测试：
  - `ui/src/conversation/protocol/rows.test.ts`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/timeline/`
- 已知漂移：字段语义以当前代码为准；旧 `ai_agent_message*` / `transcript_block` 已废弃。

## 字段 / 契约来源

| 字段组 | 来源 | 消费点 |
|---|---|---|
| session / run / llm / tool 表字段 | `Cute-agent-app/src/main/resources/db/schema.sql` 与 `db/migrations/` | Ledger repository、回放服务、评测导出 |
| 工具模型可见内容 | `ToolResultPayload.modelContent`、`ModelContent`、`ai_agent_tool_invocation.model_content_json`、`ai_agent_working_memory_message.content_blocks_json` | Provider 请求、工作记忆 hydrate、账本审计投影 |
| SSE 帧字段 | `AgentSessionStreamFrame.java`、`AgentStreamFrameMapper.java` | `AgentSessionStreamHub`、前端 stream hook |
| Timeline 字段 | `TimelineItemProjection.java`、`buildTurnRenderUnits.ts` | React timeline selector |
| 配置字段 | `application.yml`、`cute-tool/.env_template` | 配置参考文档 |

## 默认值来源

- 数据库默认值来自 `schema.sql` 与对应 migration；改字段时同时检查迁移顺序。
- SSE 字段默认值来自 frame mapper；未知 `packageType` 不能中断连接。
- 前端 timeline 默认值来自规范化适配器；缺失字段时用稳定占位，不用当前时间猜身份。

## 影响范围

改一个字段至少检查四处：写入方、Ledger 表、SSE frame、前端消费点。
涉及终态或身份字段时，还要检查历史回放和评测导出。

## 保护测试

- `ui/src/conversation/protocol/rows.test.ts`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/timeline/`

## 修改检查清单

1. 在 `schema.sql` / migration 中确认字段定义。
2. 在 domain / case / trigger 找到所有写入点。
3. 在 `AgentSessionStreamFrame.java` 确认是否进入 SSE。
4. 在 `ui/src/conversation/render/buildTurnRenderUnits.ts` 确认是否进入 timeline。
5. 更新本文、协议契约与 known-drift。

## 适用范围

第一版只覆盖 Execution Ledger 核心字段和 SSE 事件字段，目标是让开发者读事件或查表时知道字段语义。

## 执行账本核心字段

| 字段 | 表 | 语义 | 不变量 |
|---|---|---|---|
| `session_id` | session / run | 会话身份 | 子会话通过 root / parent 字段形成树 |
| `request_id` | run | 单次请求身份 | 唯一；用于 run 与 SSE 对齐 |
| `status` | run | 运行状态 | 终态不可静默回退 |
| `event_seq` | session | SSE 高水位 | 只增；用于断线续接 |
| `timeline_seq` | session | timeline 排序高水位 | 与 committed item 顺序一致 |
| `invocation_seq` | llm_invocation | run 内 LLM 调用序号 | run 内递增 |
| `retry_attempt` | llm_invocation | 重试次数 | 1-based |
| `failure_stage` | llm_invocation | 失败发生阶段 | 只取约定枚举 |
| `provider_state_json` | llm_invocation | Responses 隐藏续接状态 | 只在同协议内使用 |
| `boot_id` | dialogue_run | 所属实例启动身份 | 每次启动唯一；历史行可能为空 |
| `heartbeat_at` | dialogue_run | 所属实例最近一次心跳 | 看门狗只回收本实例 / 历史 NULL / 心跳过期行；多实例不互写终态 |
| `version` | external_event | 事件重试乐观锁版本 | 每次 CAS 抢占递增；并发重试只有一方成功 |
| `superseded_by_event_id` | external_event | 同幂等键下替代本行的新事件 ID | 旧行进入 `SUPERSEDED` 终态，不再永久停在 `RECEIVED` |
| `status` | external_event | 外部事件状态 | `RECEIVED` / `PROCESSING` / `ROUTED` / `IGNORED` / `FAILED` / `REJECTED` / `SUPERSEDED` |

## 服务端事件流字段

| 字段 | 语义 | 不变量 |
|---|---|---|
| `eventSeq` | 传输序号 | 写入 SSE `id:`；用于去重和续接 |
| `eventId` | 事件身份 | 同一事件只应用一次 |
| `itemId` | 时间线卡片身份 | React 身份唯一来源 |
| `parentItemId` | 父子卡片关系 | 不改变 itemId 的稳定性 |
| `kind` / `phase` | 卡片类型与阶段 | 不由 UI 使用文本猜测 |
| `itemStatus` | 卡片状态 | 终态不可回退到 RUNNING |
| `delta` / `response` / `responseAll` | 正文增量与累计文本 | contentMode 决定覆盖或追加 |
| `packageType` | 旧协议兼容事件名 | 未知值不能中断连接 |

## 证据

- `Cute-agent-app/src/main/resources/db/schema.sql`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java`
- `docs/architecture/timeline-render-contract.md`
