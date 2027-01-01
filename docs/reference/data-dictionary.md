---
title: 数据字段字典
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2027-01-01
verified_commit: 034 审计修复第3阶段
scope: db + trigger + case + domain + ui
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 数据字段字典

## 证据基线

- 代码基线：spec 034 全库对齐后（旧 ai_agent_*/hotspot_* 表已退役）
- 核对日期：2027-01-01
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/db/schema.sql`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionStreamFrame.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
- 关键数据表 / 事件字段：`sessions`、`agent_context_items`、`runtime_messages`、
  `runtime_work_items`、`runtime_llm_calls`、`runtime_tool_calls`、`runtime_events`
- 保护测试：
  - `ui/src/conversation/protocol/rows.test.ts`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/timeline/`
- 已知漂移：字段语义以当前代码与 schema.sql 为准；旧表名仅见历史迁移。

## 字段 / 契约来源

| 字段组 | 来源 | 消费点 |
|---|---|---|
| session / run / llm / tool 表字段 | `Cute-agent-app/src/main/resources/db/schema.sql` 与 `db/migrations/` | Ledger repository、回放服务、评测导出 |
| 工具模型可见内容 | `ToolResultPayload.modelContent`、`ModelContent`、`runtime_tool_outputs`、`runtime_messages.content_blocks_json` | Provider 请求、工作记忆 hydrate、账本审计投影 |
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
| `event_seq` | session | 会话投影序号 SSE 高水位（SessionEventClock 发号，与快照 seq 同值；非 runtime_events.event_seq 账本因果坐标） | 只增；用于断线续接 |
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

## 热点（AIHOT 移植）关键字段

热点域共 49 张 `hotspot_*` 表，字段全量定义见 `docs/reference/database-schema.md` 与
`Cute-agent-app/src/main/resources/db/migrations/2026122*_hotspot_*.sql`。下表只收敛跨表语义最强的字段，
便于排查公开出口、任务队列、回执预算和人工覆盖。

| 字段 | 表 | 语义 | 不变量 |
|---|---|---|---|
| `queue` / `dedupe_key` | `hotspot_job` | 任务队列名与幂等键 | 唯一索引 `uk_hotspot_job_dedupe`；`pending/running` 时重复投递保留原 payload 与锁 |
| `status` | `hotspot_job` | 任务状态 | 终态后再次投递才重置为 `pending`；租约过期由回收线程收敛 |
| `lease_until` / `owner` | `hotspot_job` | 租约到期时间与持有者 | 只有持约者能完成；停机时未完成任务回到可领取 |
| `logical_key` | `hotspot_receipt` | 付费调用逻辑键 | 唯一；`pending` 超 10 分钟收敛 `unknown`，满 30 分钟只自动放行一次 |
| `scope` / `version` | `hotspot_cache_version` | 缓存作用域与版本号 | 只增；进程内缓存按 scope 比对版本失效，不用 Redis；`report_candidates` 行用作发布与报告候选快照的共享/排他行锁，不参与缓存失效 |
| `status` | `hotspot_publication` | 公开可见状态 | `visible` / `summary_only` / `withdrawn`；撤回与仅摘要必须同步到全部出口 |
| `selection_adds_value` / `selection_value_reason` | `hotspot_article` | 精选新增信息判断结论与理由 | 归组完成时写入；`false` 时不占精选席位，人工明确选中可覆盖 |
| `publication_time` | `hotspot_article` | 原始发布时间文本 | 可保存 `YYYY-MM-DD` 或 ISO 时间戳；与 `published_at` 精度分离，公开读取保留原文日期语义 |
| `fields` | `hotspot_editorial_override` | 人工字段覆盖 | 覆盖后重建公开投影与搜索文档；自动分析不得回写被覆盖字段 |
| `fields` | `hotspot_grouping_override` | 人工归组覆盖 | 优先于自动归组；detach 后清理成员关系 |
| `public_id` | `hotspot_story` | 事件对外身份 | 合并后旧 `public_id` 返回 308 指向新事件 |
| `target_key` / `dedupe_key` | `hotspot_delivery` | 通知目标与去重键 | 唯一；发送前抢 `hotspot_delivery_lease` 2 分钟短租约，`unknown` 不自动重发 |
| `source_hash` | `hotspot_feedback` | 反馈来源 HMAC | 24 位；原 IP 不落库 |
| `forwarded_at` / `forward_error` | `hotspot_feedback` | 反馈转发状态 | 提交后异步转发；失败写 `forward_error`，定时任务在 5 分钟~7 天内重试，成功后写 `forwarded_at` 并清空错误 |
| `x_post.authorUserId` / `config.xUserId` | `hotspot_article` / `hotspot_source` | X 账号数字身份 | 采集写入作者数字 id 并从本账号帖子学习 `xUserId`；公开归属优先按数字 id 匹配，缺省回退 handle；改名同步据此校验作者是否同一账号 |
| `prompt_version` | `hotspot_analysis` / `hotspot_selectbench_run` | 多步骤提示词版本拼接 | `LONGTEXT`，改变提示词必须重跑黄金样本 |

保护测试：`HotspotMigrationSqlTest`（表与 ngram 索引）、`JobQueueRecoveryTest`（队列幂等与租约）、
`ReceiptRecoveryTest`（回执收敛与自动放行）、`PublicContractsTest` 与 `PublicOutletsConsistencyTest`（撤回传播）。
