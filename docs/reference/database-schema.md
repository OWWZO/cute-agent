---
title: 数据库表结构参考
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-26
verified_commit: working-tree
scope: db + domain + infrastructure
source_zread:
supersedes:
superseded_by:
---

# 数据库表结构参考

## 它解决什么问题

本文给出 `schema.sql` 中的表分组和核心字段说明。完整 DDL 以
`Cute-agent-app/src/main/resources/db/schema.sql` 和 `db/migrations/` 为准。

## 证据基线

- 代码基线：2026-12-26 热点对齐工作区（分支 `hotspot/parity-fix`）
- 核对日期：2026-12-26
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/db/schema.sql`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml`
  - `Cute-agent-app/src/main/resources/db/migrations/`
- 关键数据表 / 事件字段：`ai_agent_dialogue_session`、`ai_agent_dialogue_run`、
  `ai_agent_llm_invocation`、`ai_agent_tool_invocation`、`event_seq`、`timeline_seq`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotMigrationSqlTest.java`
- 已知漂移：zread 第 28 页未生成；本文由 schema、迁移和 Mapper 人工核验。

## 字段 / 契约来源

- 表结构：`Cute-agent-app/src/main/resources/db/schema.sql`
- 增量变更：`db/migrations/*.sql`
- Mapper 绑定：`Cute-agent-app/src/main/resources/mybatis/mapper/*.xml`

## 默认值来源

- 默认值直接来自 `schema.sql`。
- 同一字段在 schema 与 migration 不一致时，以迁移链最终状态为准。
- 终态枚举以字段注释和测试共同确认。

## 影响范围

表结构改动会影响 Ledger 写入、历史回放、前端时间线、Session Inbox 和评测导出。

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`

## 修改检查清单

1. 新增迁移，不直接改历史 migration。
2. 同步 `schema.sql`。
3. 更新 Mapper XML 与 DAO。
4. 更新本文、数据字典和 data-model。
5. 检查回放和前端消费点。

## 表分组

| 分组 | 表 | 职责 |
|---|---|---|
| 账号与模型配置 | `user_account`、`user_auth_session`、`ai_client_api`、`ai_client_model`、`ai_client_tool_mcp` | 登录、模型连接、MCP 配置 |
| Agent 定义 | `ai_agent_session_capability`、`ai_agent_sub_agent_definition` | 能力与子 Agent 定义 |
| 会话与运行 | `ai_agent_dialogue_session`、`ai_agent_dialogue_run` | 会话骨架、run 状态与计数 |
| LLM / 工具账本 | `ai_agent_llm_invocation`、`ai_agent_tool_invocation` | 调用事实、重试、工具输出 |
| 工具输出 | `ai_agent_tool_output_*` | DeepSearch、代码、数据分析、多模态、图片、canvas 结构化输出 |
| HITL | `ai_agent_user_question`、`ai_agent_desktop_control`、`ai_agent_plan_approval` | 人工介入请求与决策 |
| 产物与时间线 | `ai_agent_artifact`、`ai_agent_timeline_item` | 文件登记与 committed 时间线目录 |
| 投影 | `ai_agent_working_memory_*` | 下一轮 prompt 投影，不是历史事实源 |
| 长期记忆 | `ai_agent_ltm_curated_entry`、`ai_agent_ltm_fork_execution` | 跨会话稳定事实与 fork 执行记录 |
| 后台协作 | `ai_agent_background_task`、`ai_agent_session_inbox` | 后台任务与跨 run 结果投递 |
| 事件网关 | `ai_agent_external_event`、`ai_agent_event_subscription` | 内部/外部事件审计、幂等与订阅路由 |
| 浏览器与渠道 | `ai_agent_kernel_browser_session`、`ai_agent_channel_binding`、`ai_agent_channel_identity` | 浏览器映射与 IM 渠道身份 |
| 问数元数据 | `chat_model_info`、`chat_model_schema`、`chat_model_relation`、`chat_metric` | 模型目录、字段口径、JOIN 关系与指标字典 |
| 热点（AIHOT 移植） | 49 张 `hotspot_*` 表 | 信源抓取、资料分析、公开投影、事件归组、报告、回执预算、后台审计与任务队列 |

`ai_client_model` 于 2026-12-21 增加 `supports_image TINYINT NOT NULL DEFAULT 0`（迁移 `20261221_ai_client_model_supports_image.sql`，同步 `schema.sql`）；它只门控 `workspace_read` 的图片媒体块，默认 0/false，不按模型名猜测。管理台、DTO 与 Mapper 同名字段一并透传。

## 热点（AIHOT 移植）基础表

2026-12-23 的 B1 基础批次在 `db/migrations/` 新增三条热点迁移，共 49 张 `hotspot_*` 表，并已同步到 `schema.sql`；B2 内容生产与 B3 公开出口沿用这些表结构并完成迁移验证：

| 迁移 | 表数 | 内容 |
|---|---:|---|
| `20261223_hotspot_core.sql` | 15 | 信源、抓取记录、资料/修订/发现、翻译、分析、人工覆盖、公开投影、精选账本、搜索文档、缓存版本 |
| `20261224_hotspot_events_reports.sql` | 20 | 向量、归组决策/人工覆盖、事实/成员、事件/别名/关联/综述/信号/热度、热点榜、报告与修订、回执/尝试/预算、通知/投递/租约 |
| `20261225_hotspot_admin_infra.sql` | 14 | 审计、反馈与封禁/限流、外部推送事件、设置、运行记录、SelectBench、英文文案、发现推送状态、媒体撤回/展示、MySQL 任务队列 |
| `20261226_hotspot_publication_time.sql` | 0 | 将 `hotspot_article.publication_time` 从 `DATETIME` 改为 `VARCHAR(40)`，保留“只有日期”或完整时间戳的原始语义 |
| `20261227_hotspot_report_candidates_lock.sql` | 0 | 向 `hotspot_cache_version` 写入 `report_candidates` 锁行，供发布共享锁与报告候选排他锁串行化 |

- 迁移统一使用 `CREATE TABLE IF NOT EXISTS`，支持重复执行。
- `hotspot_search_document` 保留 3 条 `FULLTEXT ... WITH PARSER ngram` 索引（标题、摘要、正文），供 MySQL 中文全文检索使用。
- `hotspot_article.publication_time` 保存原始发布时间文本（`YYYY-MM-DD` 或 ISO 时间戳），公开详情与 Markdown 导出优先使用其日期精度；`published_at` 仍是规范化时间列。
- JSON 字段由 `JsonValueTypeHandler` 统一读写；时间列使用 UTC `DATETIME(3)`；表之间不建物理外键，由应用层保证一致性。
- `hotspot_job` 是 MySQL 任务队列表，支持 `(queue, dedupe_key)` 幂等、优先级、租约和指数退避；`hotspot_cache_version` 用于进程内缓存版本失效，其中 `report_candidates` 行同时作为发布/报告候选快照的共享-排他行锁。
- `hotspot_job` 的唯一索引 `uk_hotspot_job_dedupe (queue, dedupe_key)` 由 `enqueue` 的 `ON DUPLICATE KEY UPDATE` 配合：任务仍在 `pending/running` 时保留原 payload、priority、attempts 和锁；任务进入终态后再次投递才重置为 `pending`，因此重复投递不会并发产生两条任务。
- `hotspot_budget.lockRow` 用单条 `INSERT ... ON DUPLICATE KEY UPDATE per_minute = per_minute` 同时补默认预算行并取得排他行锁，避免 `INSERT IGNORE` 后升级排他锁造成并发死锁；回执、尝试和预算共用同一个热点事务。
- `hotspot_receipt` 以 `logical_key` 唯一；`pending` 超过 10 分钟会收敛为 `unknown`，`unknown` 满 30 分钟后只通过 `hotspot_receipt_attempt.auto_released` 自动放行一次，再次不明必须人工核对，不会自动重发付费请求。自定义查询通过 MyBatis-Plus 结果映射读取 `response` JSON，保证回执重放不二次包装内容。
- `hotspot_delivery` 以 `(target_key, dedupe_key)` 唯一，发送前在 `hotspot_delivery_lease` 抢 2 分钟短租约；15 分钟仍处于 `pending` 的任务收敛为 `failed`，仍处于 `sending` 的任务收敛为 `unknown`，`unknown` 不自动重发。
- `hotspot_setting` 额外保存运行态键：`alerts.state`（告警首次发生时间与级别）、`backup.last`、`cleanup.last`、`heartbeat.api/worker/scheduler`、`model.circuit.*`、`provider.stop.*` 以及 `discovery.push.indexNowEnabled` / `discovery.push.baiduPushEnabled` 后台覆盖；`hotspot_discovery_push_state` 保存 `indexnow.watermark` 与 `baidu-push.state`（`known`、`day`、`remain`）。
- `hotspot_quote_translation` 保存引用帖中文翻译：`tweet_id` 唯一、`text_hash` 校验原文变化、`text_zh` 存译文、`origin` 标记来源；原文 hash 变化会失效重译。
- `hotspot_selectbench_run` / `hotspot_selectbench_result` 保存导入的评测运行与逐案例结果；`HotspotEvaluationImportRunner` 通过 `hotspot.evaluation.import-report` 在启动时导入 AIHOT/Java 评测报告并写审计。
- B3/B4 公开出口与公开阅读站不新增表：HTTP API、站点 API、RSS、Agent Markdown、MCP、sitemap 与媒体出口统一读取 `hotspot_publication` 等公开投影；`hotspot_selected_ledger` / `hotspot_selected_state` 提供精选快照和增量同步；`hotspot_cache_version` 驱动 `HotspotReadCache` 和 `HotspotResponseCache` 按 scope 失效。
- B5 后台管理不新增表：信源编辑复用 `hotspot_source`，运行诊断复用 `hotspot_job` / `hotspot_job_run`，人工纠正写 `hotspot_editorial_override` / `hotspot_grouping_override` / `hotspot_fact_article`，预算、模型、通知和审计分别复用 `hotspot_budget`、`hotspot_setting`、`hotspot_notify_target` 与 `hotspot_audit_log`。
- B6 读者个性化与反馈沿用 B5 的表：`hotspot_feedback` 存反馈、`status`（`new/triaged/replied/resolved/spam`）、`kind` 与 `screenshot_key`（指向 `hotspot.media.cache-dir/feedback/` 文件名）；`hotspot_feedback_ban` 存临时/永久封禁；`hotspot_feedback_submission_state` 的 `attempts`/`submissions` JSON 列在行锁事务内维护每小时尝试次数、已保存条目指纹和重试去重，`expires_at` 供过期清理。
- 站点搜索与 API v1 共用 `hotspot_search_document` 的 3 条 ngram FULLTEXT 索引，按标题 ×3、摘要 ×2、正文 ×1 加权；预渲染 HTML 快照写文件系统，不落库。
- 公开响应缓存的绝对过期时间保存在响应条目和 L0 磁盘快照中，读取只计算剩余 TTL，不会因命中缓存而顺延；L0 快照不是数据库表。
- `hotspot_analysis.prompt_version` 与 `hotspot_selectbench_run.prompt_version` 使用 `LONGTEXT`，保存多步骤提示词版本拼接值，与上游 `text` 语义对齐。
- 静态完整性由 `Cute-agent-app/src/test/java/org/wwz/ai/hotspot/HotspotMigrationSqlTest.java` 保护；真实 MySQL 迁移执行使用 `HotspotMySqlTestSupport`（Testcontainers MySQL 8.4）。

## 核心表字段速查

### `ai_agent_dialogue_session`

| 字段 | 含义 |
|---|---|
| `session_id` | 会话稳定 ID |
| `user_id` | 所属用户 |
| `session_kind` | `conversation` / `subagent` |
| `parent_session_id` / `root_session_id` | 子会话树关系 |
| `title` / `title_source` | 会话标题与来源：`default` / `first_input` / `generated` / `delegated` / `custom` |
| `title_request_id` / `title_generated_at` | AI 标题对应的首轮 `requestId` 与生成时间；`delegated` 为空 |
| `main_agent_key` / `collaboration_mode` | 主 Agent 与运行模式 |
| `model` / `thinking` / `thinkingEffort` | 用户显式选择的模型、思考开关与思考强度；null 表示本轮未传，不清空旧值 |
| `event_seq` | 会话级 SSE 高水位 |
| `timeline_seq` | committed timeline 排序高水位 |
| `run_count` / `finished_run_count` / `failed_run_count` | 会话轮次统计 |

标题来源优先级为 `custom > delegated > generated > first_input > default`：

- 首轮 `upsertSessionOnRunStart` 只在 `run_count = 0` 且来源为 `default/first_input` 时写入 `first_input`；
- 后台 AI 标题由 `updateSessionGeneratedTitle` 写回，只覆盖 `default/first_input`，且要求
  `latest_request_id` 仍等于首轮 `requestId`；
- 子会话建行时由父 Agent 派发的任务短描述写入 `delegated`，后续 run 与 AI 都不覆盖；
- 用户手动重命名由 `updateSessionCustomTitle` 写入 `custom`，优先级最高。

对应迁移：`Cute-agent-app/src/main/resources/db/migrations/20261214_session_title_source.sql`。

2026-12-21 补丁：`Cute-agent-app/src/main/resources/db/migrations/20261221_session_title_source_backfill_fix.sql`
修正 20261214 迁移把「用户手改标题」误标为 `first_input` 的问题——`first_input` 且标题不等于首轮
非空 query 前 30 字符的行回填为 `custom`（可重复执行）。`upsertSession` 的标题覆盖同时增加
`last_active_at` 守卫：迟到的旧写入不能盖掉更新后的标题。

### `ai_agent_dialogue_run`

| 字段 | 含义 |
|---|---|
| `request_id` | 单次请求 ID，唯一 |
| `turn_id` | 用户可见轮次 ID；主 run 等于自己的 `request_id`，HITL / Plan / DesktopControl 续跑继承源 run |
| `client_command_id` | 客户端幂等命令 ID；同一会话内唯一，重复提交命中同一 run |
| `session_id` | 所属会话 |
| `entry_agent` | `react` / `plan_solve` |
| `trigger_source` | run 触发来源（统计/诊断字段）；`background_task` 表示后台任务触发，不代表最终展示语义 |
| `boot_id` | 所属实例启动身份（`db/migrations/20261206_run_boot_id.sql`），每次启动唯一 |
| `heartbeat_at` | 所属实例最近一次心跳（`db/migrations/20261221_dialogue_run_heartbeat.sql`）；看门狗据此判断实例是否仍存活 |
| `turn_origin` | 轮次产品语义来源：`userInput` / `backgroundResult`；可空，旧历史读取时做最小归一化 |
| `turn_origin_meta_json` | 后台结果轮的有界展示元数据 JSON：`{ backgroundSource, workId, title }`，不保存任务正文/prompt |
| `status` | `0=RUNNING,1=SUCCESS,2=FAILED,3=TIMEOUT,4=STOPPED,5=WAITING_INPUT` |
| `final_summary_text` | 最终结论 |
| `error_code` / `error_msg` | 失败原因 |
| `llm_call_count` / `tool_call_count` / `artifact_count` | 执行统计 |

`turn_id` 由 `Cute-agent-app/src/main/resources/db/migrations/20261209_dialogue_run_turn_id.sql`
增加并回填，索引为 `(session_id, deleted, turn_id)`：

- 历史主 run 回填为自己的 `request_id`；
- 历史续跑 run 通过 `ai_agent_user_question` / `ai_agent_plan_approval` /
  `ai_agent_desktop_control` 的 `resume_request_id → source_request_id` 关系继承源轮次；
- 无法追溯源 run 的旧续跑才退化为自身 `request_id`。

轮次边界从此读结构化 `turn_id`，不再依赖 `resume_` 前缀猜测。

轮次来源类型化由
`Cute-agent-app/src/main/resources/db/migrations/20261214_dialogue_run_turn_origin.sql`
增加两列（均为 nullable，不回填历史），并补索引
`idx_dialogue_run_turn_origin (session_id, deleted, turn_origin)`。
空闲后台完成仍创建独立 turn（`turn_id = request_id`），但落
`turn_origin=backgroundResult` 与 `turn_origin_meta_json`；活跃父 run 的后台通知
不新开 turn；HITL resume 继承原 `turnId` 且保持原来源语义。

直接子 Agent 名册/目录查询索引由
`Cute-agent-app/src/main/resources/db/migrations/20261214_subagent_roster_indexes.sql`
补充（不删除旧索引）：

- `ai_agent_dialogue_session.idx_dialogue_session_parent_kind
  (parent_session_id, session_kind, deleted, status, last_active_at)`
- `ai_agent_tool_invocation.idx_tool_child_session (child_session_id, deleted)`
- `ai_agent_background_task.idx_bg_parent_session_status
  (parent_session_id, deleted, status, ended_at_ms)`

`ai_agent_background_task.total_tokens` 由
`Cute-agent-app/src/main/resources/db/migrations/20261214_background_task_total_tokens.sql`
增加（`INT NULL`），记录子 Agent 真实 token 用量（来自子 run 的 LLM 账本累计）。
没有真实数据时保持 `NULL`，不填 0；迁移不回填历史行。

`ai_agent_background_task.task_id` 由
`db/migrations/20261219_background_task_shell_id.sql`
从 `VARCHAR(32)` 扩到 `VARCHAR(64)`，并同步更新 `schema.sql`。Codex 式 shell
session_id 形如 `sh_` + 32 位十六进制（共 35 字符），原 32 长度会导致
`MysqlDataTruncation: Data too long for column 'task_id'`；扩宽后 shell session
可以直接作为后台任务 ID 落库，不需要截断或另建映射。

`client_command_id` 由
`Cute-agent-app/src/main/resources/db/migrations/20261209_dialogue_run_client_command_id.sql`
增加，唯一键为 `(session_id, client_command_id)`。同一 commandId 重复提交时，
`AgentIngressApplicationService` 返回原 requestId（`duplicate=true`），不会产生第二轮 run。

### `ai_agent_llm_invocation`

| 字段 | 含义 |
|---|---|
| `run_id` | 所属 run |
| `invocation_seq` | run 内调用序号 |
| `retry_attempt` | 1-based 重试次数 |
| `model_name` | 实际模型 |
| `provider_state_json` | Responses 隐藏续接状态 |
| `prompt_tokens` / `completion_tokens` / `total_tokens` | token 统计 |
| `context_breakdown_json` | 输入侧上下文分项估算（展示专用；非压缩预算） |
| `failure_stage` | 失败阶段诊断字段 |

### `ai_agent_tool_invocation`

| 字段 | 含义 |
|---|---|
| `tool_call_id` | 模型工具调用 ID |
| `parent_tool_call_id` | 子 Agent 嵌套父调用 ID |
| `child_session_id` | 子 Agent 子会话 ID（派发开始时写入，回放身份事实） |
| `child_request_id` | 子 Agent 本轮 run requestId（派发开始时写入） |
| `tool_name` / `tool_provider` | 工具名与来源 |
| `input_json` | 工具入参；MySQL JSON 列，写入前必须经 `LedgerJson.ensureJsonObject` 归一化 |
| `model_content_json` | 回传模型的有序内容块 JSON；账本只存审计投影，图片/视频等二进制以文本占位代替 |
| `tool_result` | 完整工具结果（业务事实源，保留业务字段与媒体描述） |
| `status` | 工具 Invocation 状态 |

`model_content_json` 通过 `db/migrations/20261216_tool_model_content_reset.sql` 替代旧列
`llm_oberserve`。该迁移采用破坏性重建：历史会话数据不保留，旧列直接删除，
不做大表回填。工作记忆侧的对应列为
`ai_agent_working_memory_message.content_blocks_json`，保存完整媒体；账本侧只保存
`ModelContent.withoutBinary()` 投影，二者不能混用。

`child_session_id` / `child_request_id` 由
`db/migrations/20261130_tool_invocation_child_identity.sql` 增加，均为 nullable：

- 只在**派发开始时**写入，不等待 `tool_result`；
- 旧数据不回填，读取方继续用 observation JSON 兜底；
- 派发在创建子会话前就被拒绝时，两列保持 `NULL`，UI 显示「本次派发未创建子会话」，
  不能据此伪造空子会话。

工作区五工具的旧 `tool_result` 结构（`path` / `startLine` / `lineCount` / `matches` / `diff` 等）
不做迁移、不做运行时兼容读。新运行直接写入 `filePath` / `structuredPatch` / `filenames` 等新字段；
旧会话里的旧工具结果与旧 diff 不保证按新结构完整展示，这是已接受的产品取舍。
不再存在 `ai_agent_tool_invocation_ws_contract_backup_20261221` 备份表或历史迁移脚本。

工具名统一（2026-12-22）：`ai_agent_tool_invocation.tool_name` 与
`ai_agent_sub_agent_definition` 的 `allowed_tools_json` / `disallowed_tools_json` /
`deferred_tools_json` 中的已知原生工具旧名（PascalCase 与 `image_generation_tool` /
`multimodalagent_tool`）由 `20261222_tool_name_snake_case.sql` 迁移为 canonical snake_case；
未知工具名（含 `mcp__server__tool`）保持原样。运行时读取边界仍通过 `ToolNameAliases`
兼容历史旧名，但新账本只写 canonical 名称。

### `ai_agent_artifact`

| 字段 | 含义 |
|---|---|
| `run_id` / `request_id` | 所属执行 |
| `tool_invocation_id` / `tool_call_id` | 来源工具调用 |
| `artifact_role` | `input` / `output` |
| `visibility` | `visible` / `internal` |
| `storage_key` | 稳定资源 key |
| `download_url` / `preview_url` | 下载与预览地址 |

### `ai_agent_timeline_item`

| 字段 | 含义 |
|---|---|
| `item_id` | 稳定时间线身份 |
| `parent_item_id` | 父子卡片关系 |
| `kind` / `phase` / `status` | 卡片类型、阶段、状态 |
| `order_key` / `sub_order` | 排序 |
| `updated_seq` | 最后更新事件序号 |

### `ai_agent_session_inbox`

| 字段 | 含义 |
|---|---|
| `session_id` | 所属会话 |
| `kind` | `USER_MESSAGE` / `BACKGROUND_NOTIFICATION` / `EXTERNAL_EVENT` |
| `state` | `PENDING` / `CLAIMED` / `DELIVERED` / `HELD` / `FAILED` / `CANCELLED` |
| `idempotency_key` | 幂等键 |
| `payload_json` | 原始载荷 |
| `claimed_by_run_id` | 当前认领 run |
| `attempt_count` | 已尝试投递次数 |
| `next_attempt_at_ms` | 下一次允许投递时间；`NULL` 表示立即可投 |
| `last_attempt_at_ms` | 最近一次 claim 时间 |
| `last_error_code` / `last_error_msg` | 最近一次失败原因 |

会话队列展示只读取 `kind=USER_MESSAGE`、`deleted=0`、
`state IN (PENDING, HELD, FAILED)` 的行，按 `id ASC` 排序，最多 50 条。
`CANCELLED` 只用于取消审计，不再进入队列。

历史 `FAILED` 但消息已写入工作记忆的行，由
`db/migrations/20261213_session_inbox_reconcile_delivered_failures.sql` 收口为
`DELIVERED`；新写入的 ACK 同时支持 `CLAIMED`、`FAILED` 与重复 `DELIVERED`。

投递预算：用户消息默认最多 3 次，后台通知默认最多 5 次；失败后按
`3s / 10s / 30s` 退避，超过上限进入 `FAILED`，不再自动唤醒。用户显式重试
`FAILED` 或对 `HELD` 点“继续”时，会清零 `attempt_count`、清空
`next_attempt_at_ms` 与错误摘要后重新排队。

### `ai_agent_external_event`

内部回调与外部 WebHook 的统一审计/幂等表，迁移文件
`db/migrations/20261219_01_outbox_callback_external_events.sql`。

2026-12-21 迁移 `db/migrations/20261221_external_event_version_and_processing.sql` 增加
`version`（重试 CAS 乐观锁）、`superseded_by_event_id`，并把 `status` 扩展为
`RECEIVED` / `PROCESSING` / `ROUTED` / `IGNORED` / `FAILED` / `REJECTED` / `SUPERSEDED`。

| 字段 | 含义 |
|---|---|
| `event_id` | 事件唯一 ID（重放定位），`uk_external_event_id` |
| `source` | `shell` / `github` / `generic` |
| `event_type` | 如 `shell.completed`、`github.push`、`ci.failed` |
| `idempotency_key` | 幂等键，`uk_external_event_idem(source, idempotency_key, deleted)` |
| `version` | 乐观锁版本号；`claimForRetry` 以 CAS 把 `FAILED`/`RECEIVED` 抢占为 `PROCESSING` |
| `superseded_by_event_id` | 同幂等键下替代本行的新 `event_id`；旧行进入 `SUPERSEDED` 终态 |
| `target_session_id` | 路由到的首个目标会话 |
| `delivery_mode` | `WAKE_NOW` / `INBOX_ONLY` |
| `trust_level` | `INTERNAL` / `UNTRUSTED_EXTERNAL`（`VARCHAR(32)`） |
| `summary` / `payload_json` | 摘要（`VARCHAR(1024)`）与字段白名单载荷（内部上限 1 MiB，外部上限 64 KiB） |
| `status` | `RECEIVED` / `PROCESSING` / `ROUTED` / `IGNORED` / `FAILED` / `REJECTED` / `SUPERSEDED` |
| `replay_count` | 手动重放次数，用于生成 `:r{n}` 幂等后缀 |

### `ai_agent_event_subscription`

外部事件订阅路由表：

| 字段 | 含义 |
|---|---|
| `source` | `github` / `generic` |
| `filter_json` | 扁平 JSON 过滤条件，按 key=value 匹配 `eventType` 与 payload 字段；空表示匹配该来源全部事件 |
| `target_session_id` | 目标会话 ID |
| `delivery_mode` | 订阅级唤醒策略 `WAKE_NOW` / `INBOX_ONLY`（默认 `INBOX_ONLY`） |
| `enabled` | 1 启用 / 0 停用 |

### `chat_metric`

业务指标字典；空表时 `get_model_schema` 不返回 `metrics`，旧行为不变。

| 字段 | 含义 |
|---|---|
| `metric_code` | 全局唯一指标编码，SQL 中以 `metric:<code>` 引用 |
| `model_code` | 归属模型；展开时校验 SQL 是否真的使用了该模型 |
| `formula` | 口径表达式，例如 `pay_amount - refund_amount` |
| `aggregation` / `unit` / `time_column` | 聚合方式、单位、时间口径列 |
| `default_filter` | 口径默认过滤；SQL 缺失时 `run_sql` 返回 `metricWarnings` |
| `status` | 1 启用 / 0 停用；仓储只返回启用项 |

### `chat_model_schema`（口径字段）

| 字段 | 含义 |
|---|---|
| `metric_formula` | 列级口径公式，作为 `formula` 返回给模型 |
| `aggregation` | 默认聚合方式 `sum/count/avg/min/max` |
| `default_filter` | 列级默认过滤 |
| `is_time_field` | 是否时间字段，值采样会跳过 |

### `chat_model_relation`

| 字段 | 含义 |
|---|---|
| `from_model` / `from_column` | 关系左侧模型与列 |
| `to_model` / `to_column` | 关系右侧模型与列 |
| `join_type` | `many_to_one` / `one_to_many` / `one_to_one` |
| `enabled` | 1 启用；`get_model_schema` 与 `run_sql` JOIN 白名单共用 |

## 相关文档

- [`data-dictionary.md`](data-dictionary.md)
- [`../architecture/data-model.md`](../architecture/data-model.md)
- [`../architecture/runtime/ledger-write.md`](../architecture/runtime/ledger-write.md)
