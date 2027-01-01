# Data Model: 全库数据骨架对齐 Muse 式分域重构

Phase 1 产物。字段级设计：每张新表给字段、类型、索引、owner 规则、写入方、读取方、验收用例。旧表去向见文末映射表。

## 通用约定

- 主键：实体表 `CHAR(36)` UUID；`runtime_events.event_seq` 为 `BIGINT AUTO_INCREMENT` 全库自增因果坐标（账本排序与归属追溯，不是 SSE 续传水位——续传水位为会话投影序号，SessionEventClock 发号、与快照 seq 同值），另有 `event_id CHAR(36)` 唯一。
- owner：业务表冗余 `owner_user_id VARCHAR(64)`，复合索引以 owner 打头；服务端从登录上下文注入，不接受模型传参。热点全局表 owner 为空表示系统数据。归属不明默认不可见。
- 时间：`DATETIME(3)` 存 UTC，展示层转 Asia/Shanghai。`created_at`、`updated_at` 由应用写入，不依赖数据库默认值做业务判断。
- 枚举：`VARCHAR(32)` 存小写蛇形字符串，应用层枚举校验，不用 MySQL ENUM。
- JSON：`JSON` 类型存结构化载荷；需要按字段查询的走派生字段表，不在 JSON 上建条件索引。
- 正文：`MEDIUMTEXT`；大工具结果与文件本体走 Home 资源登记，数据库不存文件字节、不存 base64。
- 软删除：事实表不软删除，状态字段表达终态；forget 物理清理并留审计 event。
- 字符集：InnoDB、utf8mb4、utf8mb4_unicode_ci；全文索引 `WITH PARSER ngram`。
- 外键：不建数据库外键，应用层保证引用完整性，靠唯一键与复合索引约束；删除走应用编排加审计。
- 保留期：事实层长期存不自动删；派生层可重建，outbox 已投递 7 天清、死信留待人工，progress 与 event payload fields 跟随 run；清理走 scheduler 每日凌晨并写 event。

## Agent 域

### agent_agents

Agent 一等身份。owner 规则：owner_user_id 必填，系统 Agent 归属触发用户。

| 字段 | 类型 | 说明 |
|---|---|---|
| agent_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属用户 |
| session_id | CHAR(36) NOT NULL | 所属会话 |
| root_session_id | CHAR(36) NOT NULL | 根会话 |
| kind | VARCHAR(32) NOT NULL | main、subagent、background、fork、channel、system |
| parent_agent_id | CHAR(36) NULL | 父 Agent |
| depth | INT NOT NULL DEFAULT 0 | 树深度 |
| agent_type | VARCHAR(64) NULL | 子 Agent 类型 |
| definition_id | CHAR(36) NULL | agent_definitions 引用 |
| status | VARCHAR(32) NOT NULL | idle、running、waiting、completed、failed、cancelled |
| model_name | VARCHAR(128) NULL | 当前模型 |
| prompt_version | VARCHAR(64) NULL | 系统提示版本 |
| prompt_hash | CHAR(64) NULL | 系统提示哈希 |
| prompt_floor_seq | BIGINT NOT NULL DEFAULT 0 | 装配下限 seq |
| handoff_context_high_water_seq | BIGINT NULL | 继承父上下文水位 |
| created_at / updated_at / terminal_at | DATETIME(3) | 时间 |

索引：`(owner_user_id, session_id, status)`、`(parent_agent_id, status)`、`(root_session_id, depth)`。
写入方：会话创建、子 Agent 派发、后台任务创建。读取方：上下文装配、子 Agent 树、权限判定、前端状态。
验收：派发子 Agent 后身份、父子、深度正确；第二账号查不到第一账号 Agent。

### agent_ancestors

子 Agent 祖先闭包。owner 规则：随 agent。

| 字段 | 类型 | 说明 |
|---|---|---|
| agent_id | CHAR(36) NOT NULL | 后代 |
| ancestor_agent_id | CHAR(36) NOT NULL | 祖先 |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| distance | INT NOT NULL | 距离，父为 1 |

主键 `(agent_id, ancestor_agent_id)`；索引 `(ancestor_agent_id, distance)`、`(owner_user_id, ancestor_agent_id)`。
写入方：子 Agent 派发事务。读取方：整树取消、ledger_sql 子树范围、权限继承。
验收：三层树取消根任务整棵停止；子 Agent ledger_sql 查兄弟被拒。

### agent_context_items

有序上下文引用清单，替代 Working Memory 正文投影。owner 规则：owner 必填。

| 字段 | 类型 | 说明 |
|---|---|---|
| context_item_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| session_id | CHAR(36) NOT NULL | 会话 |
| agent_id | CHAR(36) NOT NULL | Agent |
| seq | BIGINT NOT NULL | Agent 内顺序 |
| item_kind | VARCHAR(32) NOT NULL | user_message、assistant_message、tool_call、tool_output、llm_response、compaction_summary、system_note、handoff、variant |
| request_id / run_id / work_id | CHAR(36) NULL | 因果引用 |
| event_seq | BIGINT NULL | 对应事件 |
| message_id / tool_call_id / tool_output_id / llm_call_id / resource_id | CHAR(36) NULL | canonical 引用，按 item_kind 恰好命中一种，variant 例外 |
| role | VARCHAR(32) NULL | 角色 |
| tool_name | VARCHAR(128) NULL | 工具名 |
| success | TINYINT(1) NULL | 工具成败 |
| visibility | VARCHAR(32) NOT NULL | visible、hidden、internal |
| message_source | VARCHAR(32) NULL | 来源 |
| variant_json | JSON NULL | microcompact 改写、provider 续接变体 |
| token_estimate | INT NOT NULL DEFAULT 0 | token 估算 |
| created_at | DATETIME(3) NOT NULL | 时间 |

唯一键 `(agent_id, seq)`；索引 `(owner_user_id, session_id, seq)`、`(message_id)`、`(tool_call_id)`。
写入方：执行链路与 canonical 同事务。读取方：上下文装配、历史回放、压缩切分。
验收：刷新后顺序完整不重不漏；装配结果与可见历史一致。

### agent_runtime_state

Agent 当前位置。owner 规则：随 agent。

| 字段 | 类型 | 说明 |
|---|---|---|
| agent_id | CHAR(36) PK | Agent |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| current_context_seq | BIGINT NOT NULL DEFAULT 0 | 当前清单位置 |
| last_event_seq | BIGINT NOT NULL DEFAULT 0 | 最后事件 |
| active_compaction_id | CHAR(36) NULL | 生效压缩检查点 |
| latest_user_message_id | CHAR(36) NULL | 最近用户消息 |
| updated_at | DATETIME(3) NOT NULL | 时间 |

写入方：执行链路事务。读取方：装配、恢复、前端状态。
验收：重启后位置恢复正确，不重复执行已完成副作用。

### agent_compactions

压缩检查点。owner 规则：owner 必填。事实层长期存。

| 字段 | 类型 | 说明 |
|---|---|---|
| compaction_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| session_id / agent_id | CHAR(36) NOT NULL | 会话与 Agent |
| summary_text | MEDIUMTEXT NOT NULL | 摘要 |
| strategy | VARCHAR(32) NOT NULL | 压缩策略 |
| status | VARCHAR(32) NOT NULL | running、completed、failed |
| replaced_first_seq / replaced_last_seq | BIGINT NOT NULL | 被替代范围 |
| first_kept_seq | BIGINT NOT NULL | 保留起点 |
| checkpoint_context_item_id | CHAR(36) NULL | 摘要条目 |
| previous_compaction_id | CHAR(36) NULL | 上一检查点 |
| tokens_before / tokens_after / threshold_tokens | INT NOT NULL | token 账 |
| trigger_request_id / compact_request_id | CHAR(36) NULL | 触发与执行请求 |
| model_name | VARCHAR(128) NULL | 摘要模型 |
| error_message | TEXT NULL | 失败原因 |
| created_at / completed_at | DATETIME(3) | 时间 |

索引：`(owner_user_id, agent_id, status)`、`(agent_id, created_at)`。
写入方：压缩服务。读取方：装配、审计回查。
验收：多次压缩无正文副本代际；失败后按原状态继续。

### agent_subagent_spawns

子 Agent 派发与每轮交接。owner 规则：owner 必填。

| 字段 | 类型 | 说明 |
|---|---|---|
| spawn_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| parent_agent_id / child_agent_id | CHAR(36) NOT NULL | 父子 Agent |
| parent_session_id / child_session_id | CHAR(36) NOT NULL | 父子会话 |
| parent_request_id / child_request_id | CHAR(36) NULL | 请求 |
| spawn_tool_call_id | CHAR(36) NULL | 派发工具调用 |
| agent_type | VARCHAR(64) NULL | 类型 |
| prompt_text | MEDIUMTEXT NOT NULL | 任务简报 |
| status | VARCHAR(32) NOT NULL | running、completed、failed、cancelled |
| run_no | INT NOT NULL DEFAULT 1 | 唤醒轮次编号 |
| approval_reuse_from_run_no | INT NULL | 沿用审批的轮次 |
| final_response_message_id | CHAR(36) NULL | 报告消息 |
| final_response_text | MEDIUMTEXT NULL | 报告正文快照引用文本 |
| handoff_state_json | JSON NULL | 交接状态 |
| seen_at / completed_at | DATETIME(3) NULL | 时间 |
| created_at / updated_at | DATETIME(3) NOT NULL | 时间 |

索引：`(owner_user_id, parent_agent_id, status)`、`(child_agent_id, run_no)`。
写入方：派发、唤醒、完成结算。读取方：父 Agent 回传、前端子 Agent 面板。
验收：唤醒后 run_no 递增、旧报告不变、沿用审批不重复弹卡。

### agent_message_mailbox

入站提交邮箱。owner 规则：owner 必填。

| 字段 | 类型 | 说明 |
|---|---|---|
| submission_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| session_id / agent_id | CHAR(36) NOT NULL | 目标 |
| accepted_ordinal | BIGINT NOT NULL | 接受顺序 |
| conversation_epoch | INT NOT NULL DEFAULT 0 | 会话纪元 |
| submission_kind | VARCHAR(32) NOT NULL | user、channel、background_result、scheduled、guidance、cancel |
| routing_scope | VARCHAR(32) NOT NULL | 路由范围 |
| state | VARCHAR(32) NOT NULL | queued、attached、running、terminal |
| idempotency_key | VARCHAR(128) NOT NULL | 幂等键 |
| payload_json | JSON NOT NULL | 提交载荷 |
| stream_owner_message_id | CHAR(36) NULL | 流归属消息 |
| transcript_event_seq | BIGINT NULL | 落账事件 |
| accepted_at / attached_at / terminalized_at | DATETIME(3) | 时间 |

唯一键 `(owner_user_id, idempotency_key)`；索引 `(agent_id, state, accepted_ordinal)`。
写入方：用户提交、渠道、后台回传、定时触发、指导追加。读取方：路由与执行调度。
验收：并发两条指导按序排队合并；重复提交幂等不双跑。

### agent_recovery_owners / agent_restart_checkpoints

恢复所有权与重启检查点。owner 规则：随 agent。

agent_recovery_owners：`recovery_owner_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`recovery_class VARCHAR(32)`、`agent_id CHAR(36)`、`message_id CHAR(36) NULL`、`generation INT`、`active_at DATETIME(3)`、`terminal_at DATETIME(3) NULL`、`terminal_status VARCHAR(32) NULL`。索引 `(owner_user_id, agent_id, generation)`。
agent_restart_checkpoints：`checkpoint_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`agent_id CHAR(36)`、`mode VARCHAR(32)`、`payload_json JSON`、`execution_config_json JSON`、`created_at DATETIME(3)`。索引 `(agent_id, created_at)`。
写入方：执行启动、重启恢复。读取方：恢复判定、看门狗。
验收：执行中重启后任务判定为继续或终态，不永久转圈、不重复副作用。

### agent_token_usage

token 用量聚合。owner 规则：owner 必填。

| 字段 | 类型 | 说明 |
|---|---|---|
| usage_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| agent_id / request_id / run_id | CHAR(36) NULL | 归因 |
| llm_call_id | CHAR(36) NULL | 明细调用 |
| message_id | CHAR(36) NULL | 消息归因 |
| prompt_tokens / completion_tokens / cache_read_tokens / cache_write_tokens / reasoning_tokens | INT NOT NULL DEFAULT 0 | 用量 |
| audio_tokens / image_tokens | INT NOT NULL DEFAULT 0 | 多模态用量 |
| context_breakdown_json | JSON NULL | 上下文构成估算 |
| created_at | DATETIME(3) NOT NULL | 时间 |

索引：`(owner_user_id, agent_id, created_at)`、`(llm_call_id)`、`(run_id)`。
写入方：LLM 调用结算。读取方：用量统计、run 视图。
验收：单轮用量与供应商返回一致。

### agent_definitions / agent_capabilities / agent_volatile_context_pins

agent_definitions（由 ai_agent_sub_agent_definition 改名）：`definition_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`name VARCHAR(128)`、`description TEXT`、`prompt_text MEDIUMTEXT`、`model_name VARCHAR(128) NULL`、`tools_json JSON`、`version INT`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。唯一键 `(owner_user_id, name, version)`。
agent_capabilities：`capability_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`agent_id CHAR(36)`、`capability_key VARCHAR(128)`、`capability_value_json JSON`、`source VARCHAR(32)`、`created_at DATETIME(3)`。唯一键 `(agent_id, capability_key)`。
agent_volatile_context_pins：`pin_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`agent_id CHAR(36)`、`pin_key VARCHAR(128)`、`pin_value_json JSON`、`expires_at DATETIME(3) NULL`、`created_at DATETIME(3)`。唯一键 `(agent_id, pin_key)`。
写入方：定义管理、会话装配。读取方：子 Agent 派发、能力判定。
验收：自定义子 Agent 定义派发可用，版本引用正确。

### agent_subagent_progress / agent_subagent_progress_message_events / agent_subagent_progress_tool_events

子 Agent 进度派生投影，可重建。owner 规则：随 agent。

agent_subagent_progress：`child_agent_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`parent_agent_id CHAR(36)`、`status VARCHAR(32)`、`current_step VARCHAR(255) NULL`、`last_tool_name VARCHAR(128) NULL`、`last_event_seq BIGINT`、`started_at DATETIME(3)`、`updated_at DATETIME(3)`。
message_events：`progress_event_id CHAR(36) PK`、`child_agent_id CHAR(36)`、`owner_user_id VARCHAR(64)`、`event_seq BIGINT`、`message_id CHAR(36)`、`summary_text VARCHAR(512)`、`created_at DATETIME(3)`。索引 `(child_agent_id, event_seq)`。
tool_events：同构，`tool_call_id CHAR(36)`、`tool_name VARCHAR(128)`、`status VARCHAR(32)`、`duration_ms INT NULL`。
写入方：outbox 投影器。读取方：前端子 Agent 进度面板。
验收：子 Agent 执行中可见当前步骤、最近工具与耗时；投影删除后可重建。

### agent_session_memory_capture_deadlines

记忆捕获水位线。owner 规则：owner 必填。

| 字段 | 类型 | 说明 |
|---|---|---|
| deadline_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| session_id / agent_id | CHAR(36) NOT NULL | 会话与 Agent |
| capture_kind | VARCHAR(32) NOT NULL | flush、distill、review |
| watermark_event_seq | BIGINT NOT NULL | 已处理水位 |
| deadline_at | DATETIME(3) NOT NULL | 截止时间 |
| state | VARCHAR(32) NOT NULL | pending、done、skipped |
| last_work_id | CHAR(36) NULL | 执行工作项 |
| updated_at | DATETIME(3) NOT NULL | 时间 |

唯一键 `(session_id, capture_kind)`；索引 `(owner_user_id, state, deadline_at)`。
写入方：蒸馏与 flush 调度。读取方：捕获执行、防漏防重判定。
验收：蒸馏不重复处理同一段对话，不漏未处理段。

### agent_context_item_fields / agent_context_text_segments / agent_context_item_resume_projection

上下文派生投影，可重建。owner 规则：随 agent。

agent_context_item_fields：`context_item_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`agent_id CHAR(36)`、`field_key VARCHAR(128)`、`field_value VARCHAR(512)`。索引 `(owner_user_id, field_key, field_value)`。
agent_context_text_segments：`segment_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`context_item_id CHAR(36)`、`segment_no INT`、`segment_text TEXT`。唯一键 `(context_item_id, segment_no)`。
agent_context_item_resume_projection：`agent_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`projection_json JSON`、`last_event_seq BIGINT`、`projection_version INT`、`updated_at DATETIME(3)`。
写入方：outbox 投影器。读取方：刷新恢复、统计查询。
验收：硬刷新后界面秒开且内容一致；投影损坏重建期间对话不受影响。


## Runtime 域

### sessions（薄会话表）

由 ai_agent_dialogue_session 拆分后的薄表。owner 规则：owner 必填。

| 字段 | 类型 | 说明 |
|---|---|---|
| session_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| root_agent_id | CHAR(36) NOT NULL | 主 Agent |
| title | VARCHAR(255) NULL | 标题 |
| status | VARCHAR(32) NOT NULL | active、archived、deleted |
| cwd_rel | VARCHAR(512) NULL | 工作目录相对路径 |
| created_at / updated_at | DATETIME(3) NOT NULL | 时间 |

索引：`(owner_user_id, status, updated_at)`。
写入方：会话创建与改名。读取方：会话列表、装配入口。
验收：旧会话链接给出已失效提示，不报错不串数据。

### runtime_events

统一事件账本。owner 规则：业务事件 owner 必填；系统事件 owner 为空表示系统。

| 字段 | 类型 | 说明 |
|---|---|---|
| event_seq | BIGINT PK AUTO_INCREMENT | 全库自增因果坐标（账本排序/追溯，非 SSE 续传水位） |
| event_id | CHAR(36) NOT NULL UNIQUE | UUID |
| owner_user_id | VARCHAR(64) NULL | 归属，空为系统 |
| event_kind | VARCHAR(32) NOT NULL | message、tool、llm、work、memory、system、audit |
| event_name | VARCHAR(128) NOT NULL | 事件名 |
| visibility | VARCHAR(32) NOT NULL | visible、hidden、internal |
| transcript_surface | VARCHAR(32) NULL | 呈现面 |
| session_id / agent_id | CHAR(36) NULL | 会话与 Agent |
| request_id / root_request_id / parent_request_id | CHAR(36) NULL | 因果链 |
| message_id / parent_message_id / reply_to_message_id | CHAR(36) NULL | 消息引用 |
| source | VARCHAR(32) NOT NULL | web、channel、background、scheduler、system |
| role | VARCHAR(32) NULL | 角色 |
| stream_lane | VARCHAR(32) NULL | 流通道 |
| idempotency_key | VARCHAR(128) NULL | 幂等键 |
| payload_json | JSON NULL | 载荷 |
| created_at | DATETIME(3) NOT NULL | 时间 |

索引：`(owner_user_id, session_id, event_seq)`、`(agent_id, event_seq)`、`(request_id, event_seq)`；唯一键 `(owner_user_id, idempotency_key)`（空值不约束由应用保证）。
写入方：执行链路与 canonical 同事务；审计与清理任务。读取方：timeline 投影、ledger_sql 视图、审计（SSE 续传不读本表水位，续传水位为会话投影序号 SessionEventClock）。
验收：断线重连按会话投影序号续传不重不漏；event_seq 跨入口因果顺序一致。

### runtime_event_payload_fields（已删除，2027-01-02 审计修复）

原设计为事件载荷字段派生投影，但自建表以来无生产写入方（outbox 投影器未接线），
只有保留期清理在删空表。已删表（迁移 `20270102_034_drop_payload_fields.sql`），
事件字段查询走 `runtime_events.payload_json`。需要按字段高频查事件时再立项重建。

### runtime_requests

请求因果链。owner 规则：owner 必填。

`request_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`root_request_id CHAR(36)`、`parent_request_id CHAR(36) NULL`、`session_id CHAR(36)`、`agent_id CHAR(36)`、`request_origin VARCHAR(32)`、`transcript_surface VARCHAR(32) NULL`、`root_work_class VARCHAR(32) NULL`、`created_at DATETIME(3)`。索引 `(owner_user_id, root_request_id)`、`(agent_id, created_at)`。
写入方：mailbox 路由。读取方：因果追溯、run 视图。
验收：子 Agent 与后台回传可追溯到根请求。

### runtime_messages

消息正文 canonical。owner 规则：owner 必填。事实层长期存。

| 字段 | 类型 | 说明 |
|---|---|---|
| message_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| session_id / agent_id | CHAR(36) NOT NULL | 会话与 Agent |
| request_id / run_id | CHAR(36) NULL | 因果 |
| event_seq | BIGINT NULL | 落账事件 |
| role | VARCHAR(32) NOT NULL | user、assistant、system、tool |
| message_kind | VARCHAR(32) NOT NULL | input、intermediate、final、report、note |
| author_label | VARCHAR(128) NULL | 作者标记 |
| body_text | MEDIUMTEXT NULL | 正文 |
| content_blocks_json | JSON NULL | 内容块 |
| provider_message_id | VARCHAR(128) NULL | 供应商消息 ID |
| is_final | TINYINT(1) NOT NULL DEFAULT 0 | 是否最终回复 |
| visibility | VARCHAR(32) NOT NULL | visible、hidden、internal |
| created_at | DATETIME(3) NOT NULL | 时间 |

索引：`(owner_user_id, session_id, created_at)`、`(agent_id, is_final)`、`(run_id)`。
写入方：执行链路。读取方：装配、回放、memory_search 原文层、chat_read_messages。
验收：正文只存一份；搜索只命中用户输入与最终回复。

### runtime_llm_calls / runtime_llm_provider_state / runtime_llm_reasoning

由 ai_agent_llm_invocation 拆分。owner 规则：owner 必填。

runtime_llm_calls：`llm_call_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`session_id/agent_id CHAR(36)`、`request_id/work_id/run_id CHAR(36) NULL`、`invocation_seq INT`、`retry_attempt INT`、`retry_of_llm_call_id CHAR(36) NULL`、`step_no INT`、`call_kind VARCHAR(32)`、`streaming TINYINT(1)`、`model_name VARCHAR(128)`、`response_message_id CHAR(36) NULL`、`context_first_seq/context_last_seq BIGINT NULL`、`tool_call_count INT`、`finish_reason VARCHAR(64) NULL`、`failure_code VARCHAR(64) NULL`、`failure_stage VARCHAR(32) NULL`、`status VARCHAR(32)`、`error_text TEXT NULL`、`started_at/first_token_at/last_chunk_at/finished_at DATETIME(3)`、`chunk_count INT`、`stream_completed TINYINT(1)`、`duration_ms INT NULL`。索引 `(owner_user_id, agent_id, started_at)`、`(run_id, invocation_seq)`。
runtime_llm_provider_state（敏感，不进通用读面）：`llm_call_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`provider_name VARCHAR(64)`、`provider_request_id VARCHAR(128) NULL`、`system_fingerprint VARCHAR(128) NULL`、`provider_state_json JSON`、`expires_at DATETIME(3) NULL`。
runtime_llm_reasoning（隔离长期存）：`llm_call_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`reasoning_text MEDIUMTEXT`、`created_at DATETIME(3)`。
写入方：LLM 调用链路。读取方：诊断、排障；provider state 与 reasoning 只走受控诊断入口。
验收：重试、缓存、流式失败阶段可按单次调用定位；推理不出现在搜索与导出。

### runtime_tool_calls / runtime_tool_outputs / runtime_tool_output_payloads

由 ai_agent_tool_invocation 拆分。owner 规则：owner 必填。

runtime_tool_calls：`tool_call_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`session_id/agent_id CHAR(36)`、`request_id/run_id/llm_call_id CHAR(36) NULL`、`provider_call_id VARCHAR(128) NULL`、`parent_tool_call_id CHAR(36) NULL`、`tool_name VARCHAR(128)`、`tool_provider VARCHAR(64) NULL`、`arguments_json JSON`、`dispatch_index INT`、`status VARCHAR(32)`、`started_at/finished_at DATETIME(3)`。索引 `(owner_user_id, agent_id, started_at)`、`(llm_call_id, dispatch_index)`。
runtime_tool_outputs：`tool_output_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`tool_call_id CHAR(36)`、`status VARCHAR(32)`、`output_text MEDIUMTEXT NULL`、`model_content_json JSON NULL`、`error_text TEXT NULL`、`structured_output_type VARCHAR(32) NULL`、`created_at DATETIME(3)`。唯一键 `(tool_call_id)`。
runtime_tool_output_payloads：`payload_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`tool_output_id CHAR(36)`、`payload_type VARCHAR(32)`（data_analysis、deep_search、image_generation、multimodal_agent）、`schema_version INT`、`payload_json JSON`、`resource_id CHAR(36) NULL`、`created_at DATETIME(3)`。索引 `(tool_output_id, payload_type)`。
canvas_publish、code_interpreter 两类直接删除，不建 payload 类型。
写入方：工具执行管线。读取方：装配、前端工具卡 projector、排障。
验收：四类结构化输出渲染正常；canvas 与 code_interpreter 入口与表消失。

### runtime_work_items

统一工作项。owner 规则：owner 必填；系统任务 owner 为空。

| 字段 | 类型 | 说明 |
|---|---|---|
| work_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NULL | 归属，空为系统 |
| parent_work_id / root_work_id | CHAR(36) NULL | 工作树 |
| session_id / agent_id | CHAR(36) NULL | 会话与 Agent |
| request_id / run_id | CHAR(36) NULL | 因果 |
| source | VARCHAR(32) NOT NULL | 来源 |
| work_class | VARCHAR(32) NOT NULL | run、background、memory_capture、delivery、probe、translation、todo、scheduled |
| state | VARCHAR(32) NOT NULL | queued、running、waiting、completed、failed、cancelled |
| phase | VARCHAR(64) NULL | 阶段 |
| priority | INT NOT NULL DEFAULT 0 | 优先级 |
| preemptibility | VARCHAR(32) NOT NULL | 可抢占性 |
| deadline_at | DATETIME(3) NULL | 截止 |
| heartbeat_at | DATETIME(3) NULL | 心跳 |
| lease_owner | VARCHAR(128) NULL | 租约持有者 |
| lease_until | DATETIME(3) NULL | 租约到期 |
| retry_policy_json | JSON NULL | 重试策略 |
| attempt_count | INT NOT NULL DEFAULT 0 | 尝试次数 |
| next_attempt_at | DATETIME(3) NULL | 下次尝试 |
| terminal_reason / terminal_detail | VARCHAR(255) NULL / TEXT NULL | 终态 |
| diagnostic_json | JSON NULL | 诊断 |
| created_at / updated_at / terminalized_at | DATETIME(3) | 时间 |

索引：`(owner_user_id, state, priority)`、`(agent_id, state)`、`(lease_until)`、`(root_work_id)`。
写入方：调度、执行、投递、捕获、探测。读取方：看门狗、恢复、前端任务视图。
验收：重启后租约过期任务被判定接管或终态；重试与死信可见。

### runtime_outbox / runtime_derived_backlog / runtime_derived_versions

派生投影管线。owner 规则：随事件 owner。

runtime_outbox：`outbox_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`event_seq BIGINT`、`projection_kind VARCHAR(32)`、`state VARCHAR(32)`（pending、delivered、dead）、`attempt_count INT`、`next_attempt_at DATETIME(3) NULL`、`delivered_at DATETIME(3) NULL`、`created_at DATETIME(3)`。索引 `(state, next_attempt_at)`、`(event_seq)`。已投递保留 7 天清，死信留待人工。
runtime_derived_backlog：`backlog_id CHAR(36) PK`、`projection_kind VARCHAR(32)`、`watermark_event_seq BIGINT`、`lag_count INT`、`last_error TEXT NULL`、`updated_at DATETIME(3)`。唯一键 `(projection_kind)`。
runtime_derived_versions：`version_key VARCHAR(128) PK`、`version_value VARCHAR(64)`、`updated_at DATETIME(3)`。
写入方：事务内写 outbox，投影器更新 backlog。读取方：投影器、运维视图。
验收：投影失败重试、死信可见；派生全量重建后水位线追平。

### runtime_search_documents

瘦搜索索引。owner 规则：owner 必填；热点全局文档 owner 为空。

| 字段 | 类型 | 说明 |
|---|---|---|
| search_document_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NULL | 归属，空为系统 |
| owner_type | VARCHAR(32) NOT NULL | message、memory_claim、memory_entry、markdown_chunk、feed_article |
| owner_key | VARCHAR(128) NOT NULL | 源标识 |
| session_id / agent_id / message_id / claim_id | CHAR(36) NULL | 引用 |
| kind / role | VARCHAR(32) NULL | 类别与角色 |
| title_text | VARCHAR(512) NULL | 标题 |
| search_text | MEDIUMTEXT NOT NULL | 全文文本 |
| content_hash | CHAR(64) NOT NULL | 幂等哈希 |
| source_path | VARCHAR(512) NULL | 文件路径 |
| line_start / line_end | INT NULL | 行号 |
| updated_at | DATETIME(3) NOT NULL | 时间 |

唯一键 `(owner_type, owner_key)`；索引 `(owner_user_id, owner_type)`；全文索引 `FULLTEXT KEY ft_search_text (search_text) WITH PARSER ngram`。
只索引提炼结论、用户输入、Agent 最终回复、沉淀 Markdown 切块与热点文章；工具结果、中间消息、系统提示、压缩摘要不进。
写入方：outbox 投影器。读取方：memory_search、热点搜索。
验收：工具结果关键词误命中数为 0；跨账号不串。

### runtime_resources / runtime_message_attachments / runtime_widgets

文件与产物登记。owner 规则：owner 必填。

runtime_resources：`resource_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`purpose VARCHAR(32)`、`session_id CHAR(36) NULL`、`home_path VARCHAR(1024)`、`storage_key VARCHAR(512) NULL`、`file_name VARCHAR(255)`、`mime_type VARCHAR(128)`、`byte_len BIGINT`、`sha256 CHAR(64)`、`status VARCHAR(32)`、`metadata_json JSON NULL`、`created_at DATETIME(3)`。索引 `(owner_user_id, session_id)`、`(sha256)`。
runtime_message_attachments：`attachment_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`message_id CHAR(36)`、`resource_id CHAR(36)`、`ordinal INT`、`attachment_kind VARCHAR(32)`、`caption_text TEXT NULL`、`transcription_text MEDIUMTEXT NULL`。唯一键 `(message_id, ordinal)`。
runtime_widgets：`widget_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`session_id/message_id CHAR(36)`、`kind VARCHAR(32)`、`data_json JSON`、`state_json JSON`、`state_version INT`、`updated_at DATETIME(3)`。索引 `(owner_user_id, session_id)`。
写入方：文件服务登记、产物生成、widget 状态更新。读取方：预览、回放、前端渲染。
验收：附件预览与签名票正常；widget 状态刷新后一致。

### runtime_interactions

HITL 三表合一。owner 规则：owner 必填。

`interaction_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`session_id/agent_id CHAR(36)`、`request_id/work_id CHAR(36) NULL`、`kind VARCHAR(32)`（plan_approval、user_question、desktop_control）、`state VARCHAR(32)`（pending、approved、rejected、answered、expired、cancelled）、`prompt_message_id CHAR(36) NULL`、`response_message_id CHAR(36) NULL`、`payload_json JSON`、`result_json JSON NULL`、`resume_context_seq BIGINT NULL`、`expires_at DATETIME(3) NULL`、`created_at/updated_at DATETIME(3)`。索引 `(owner_user_id, session_id, state)`、`(agent_id, state)`。
请求进 mailbox，等待进 work item，答复是 message，审批结果是 event；审批期间不插话。
写入方：HITL 触发与答复。读取方：resume 分发、前端审批界面。
验收：三种 interaction 断点续跑、过期、取消语义各自正确。

### runtime_browser_tasks

浏览器任务。owner 规则：owner 必填。

`browser_task_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`session_id/agent_id CHAR(36)`、`work_id/tool_call_id CHAR(36) NULL`、`owner_kind VARCHAR(32)`（user、research、system）、`status VARCHAR(32)`、`target_url VARCHAR(1024) NULL`、`result_message_id CHAR(36) NULL`、`error_text TEXT NULL`、`created_at/updated_at DATETIME(3)`。索引 `(owner_user_id, status)`。
写入方：浏览器工具。读取方：前端任务视图、排障。
验收：浏览器任务状态可回放，失败原因可见。

### runtime_summaries / runtime_agent_todo_snapshots

runtime_summaries：`summary_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`summary_kind VARCHAR(32)`（session、report、memory）、`source_key VARCHAR(128)`、`summary_text MEDIUMTEXT`、`status VARCHAR(32)`、`invalidated_at DATETIME(3) NULL`、`created_at DATETIME(3)`。唯一键 `(owner_user_id, summary_kind, source_key)`。
runtime_agent_todo_snapshots：`snapshot_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`agent_id CHAR(36)`、`snapshot_no INT`、`todo_json JSON`、`created_at DATETIME(3)`。唯一键 `(agent_id, snapshot_no)`。
写入方：摘要生成、待办更新。读取方：会话列表、计划回看。
验收：摘要失效后重新生成；待办快照可对比。

### runtime_writer_epoch / runtime_maintenance_markers

runtime_writer_epoch：`epoch_key VARCHAR(64) PK`、`epoch_value BIGINT`、`updated_at DATETIME(3)`。防旧进程写坏新数据。
runtime_maintenance_markers：`marker_id CHAR(36) PK`、`marker_kind VARCHAR(32)`、`detail_json JSON NULL`、`created_at DATETIME(3)`。
写入方：启动与维护任务。读取方：写入守卫、运维。
验收：旧纪元进程写入被拒。

### run 排障读法（无物理表、无聚合视图）

ai_agent_dialogue_run 物理表取消后不建聚合视图（原 runtime_run_view 生产零引用，审计修复第 1 阶段删除）：单轮审计读 runtime_work_items（work_class=run）状态心跳错误耗时与用量汇总、runtime_messages 输入与终答、runtime_requests 因果；安全投影走 v_ledger_run。看门狗走 work items。


## Memory 域

文件层为真相源：每用户 Home 下 `MEMORY.md` 核心层常驻注入，上限 40000 字符，超限细节下沉；`memory/topics/` 主题文件；`memory/people/`、`memory/groups/` 人物与群组页；`memory/YYYY-MM-DD.md` 每日蒸馏笔记；侧聊天独立记忆文件与主记忆隔离。以下六表为可重建索引。owner 规则：全部 owner 必填。

### memory_claims

结构化记忆结论。

| 字段 | 类型 | 说明 |
|---|---|---|
| claim_id | CHAR(36) PK | UUID |
| owner_user_id | VARCHAR(64) NOT NULL | 归属 |
| tier | VARCHAR(32) NOT NULL | core、detail |
| kind | VARCHAR(32) NOT NULL | preference、decision、fact、commitment、correction |
| subject_key | VARCHAR(255) NOT NULL | 主题键 |
| claim_text | TEXT NOT NULL | 结论 |
| quote_text | TEXT NULL | 原话 |
| speaker | VARCHAR(32) NULL | 说话者 |
| salience | DECIMAL(4,3) NOT NULL DEFAULT 0.500 | 显著度 |
| confidence | DECIMAL(4,3) NOT NULL DEFAULT 0.500 | 置信度 |
| status | VARCHAR(32) NOT NULL | active、superseded、expired、deleted、pending_review |
| source_session_id / source_request_id / source_message_id | CHAR(36) NULL | 来源 |
| source_path | VARCHAR(512) NULL | 记忆文件路径 |
| source_line | INT NULL | 文件行号 |
| evidence_json | JSON NULL | 证据 |
| supersedes_claim_id | CHAR(36) NULL | 取代链 |
| first_seen_at / last_reinforced_at | DATETIME(3) NOT NULL | 首次与强化 |
| valid_until | DATETIME(3) NULL | 有效期 |
| content_hash | CHAR(64) NOT NULL | 幂等哈希 |
| write_origin | VARCHAR(32) NOT NULL | inline、flush、distill、import、manual |
| created_at / updated_at | DATETIME(3) NOT NULL | 时间 |

唯一键 `(owner_user_id, content_hash)`；索引 `(owner_user_id, status, tier)`、`(owner_user_id, subject_key, status)`。
纠正走取代：插入新 claim，旧 claim 标 superseded，不覆盖历史。文件改坏格式时 claim 标 pending_review，不自动删改用户内容。
写入方：outbox 投影器（文件事件）、导入脚本。读取方：memory_search、memory_explain、core 注入校验。
验收：纠正后旧说法命中数为 0；溯源给出原话、时间与取代链。

### memory_entries / memory_entry_attributes

memory_entries（Markdown 切块）：`entry_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`memory_uri VARCHAR(512)`、`chunk_id VARCHAR(128)`、`source_type VARCHAR(32)`、`source_path VARCHAR(512)`、`line_start/line_end INT`、`title_text VARCHAR(512) NULL`、`body_text MEDIUMTEXT`、`content_hash CHAR(64)`、`privacy_class VARCHAR(32)`、`status VARCHAR(32)`、`updated_at DATETIME(3)`。唯一键 `(owner_user_id, memory_uri, chunk_id)`。
memory_entry_attributes：`entry_id CHAR(36) NOT NULL`、`owner_user_id VARCHAR(64)`、`attr_key VARCHAR(128) NOT NULL`、`attr_value VARCHAR(512) NOT NULL`。主键 `(entry_id, attr_key)`。
写入方：投影器切块。读取方：memory_search 提炼层。
验收：手动改文件后搜索反映新内容；只重建变化段。

### memory_embeddings / memory_embedding_models / memory_metadata

向量后置：第一版只建结构，不接查询。
memory_embeddings：`embedding_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`entry_id CHAR(36) NULL`、`claim_id CHAR(36) NULL`、`model_id CHAR(36)`、`dimension INT`、`vector_blob BLOB`（float 数组二进制，不存 JSON）、`content_hash CHAR(64)`、`created_at DATETIME(3)`。索引 `(owner_user_id, model_id)`。
memory_embedding_models：`model_id CHAR(36) PK`、`model_name VARCHAR(128)`、`provider_name VARCHAR(64)`、`dimension INT`、`status VARCHAR(32)`、`created_at DATETIME(3)`。
memory_metadata：`metadata_key VARCHAR(128) PK`、`owner_user_id VARCHAR(64) NULL`、`metadata_value_json JSON`、`updated_at DATETIME(3)`。存索引水位、重建状态等系统元数据。
验收：结构可建可清；第一版搜索不依赖向量。

## Chat 域

### chat_bindings / chat_event_transports

由渠道表改名拆分。owner 规则：owner 必填。
chat_bindings：`binding_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`provider VARCHAR(32)`、`external_chat_id VARCHAR(255)`、`external_user_id VARCHAR(255) NULL`、`session_id CHAR(36)`、`agent_id CHAR(36)`、`last_external_message_id VARCHAR(255) NULL`、`last_received_at DATETIME(3) NULL`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。唯一键 `(provider, external_chat_id)`；索引 `(owner_user_id, session_id)`。
chat_event_transports：`transport_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`binding_id CHAR(36)`、`direction VARCHAR(32)`、`external_message_id VARCHAR(255) NULL`、`event_seq BIGINT NULL`、`status VARCHAR(32)`、`created_at DATETIME(3)`。索引 `(binding_id, created_at)`。
写入方：渠道收发。读取方：渠道路由、回放。
验收：渠道消息进 mailbox 并落事件，回复可达外部平台。

## Identity 域

### identity_users / identity_credentials / identity_sessions / device_nodes / device_client_contexts

由 user_account、user_auth_session 拆分。账号密码原样迁，BCrypt 哈希不重算。
identity_users：`user_id VARCHAR(64) PK`（沿用稳定用户 ID，JWT sub 与 ownership 依据）、`login_name VARCHAR(64) NULL UNIQUE`、`nickname VARCHAR(64) NULL`、`role VARCHAR(32)`（USER、ADMIN）、`status TINYINT`、`first_seen_at/last_seen_at/last_login_at DATETIME(3)`、`created_at/updated_at DATETIME(3)`、`deleted TINYINT(1)`。
identity_credentials（敏感）：`credential_id CHAR(36) PK`、`user_id VARCHAR(64)`、`credential_kind VARCHAR(32)`（password、token_digest）、`secret_hash VARCHAR(255)`、`status VARCHAR(32)`、`updated_at DATETIME(3)`。唯一键 `(user_id, credential_kind)`。
identity_sessions：`session_id CHAR(36) PK`、`user_id VARCHAR(64)`、`refresh_token_hash CHAR(64)`、`device_name VARCHAR(128) NULL`、`ip VARCHAR(128) NULL`、`user_agent VARCHAR(512) NULL`、`expires_at DATETIME(3)`、`last_seen_at DATETIME(3)`、`revoked_at DATETIME(3) NULL`。索引 `(user_id, revoked_at)`。
device_nodes：`device_id CHAR(36) PK`、`user_id VARCHAR(64)`、`device_kind VARCHAR(32)`、`device_name VARCHAR(128) NULL`、`last_seen_at DATETIME(3) NULL`、`status VARCHAR(32)`、`created_at DATETIME(3)`。索引 `(user_id, status)`。
device_client_contexts：`context_id CHAR(36) PK`、`user_id VARCHAR(64)`、`device_id CHAR(36) NULL`、`client_kind VARCHAR(32)`、`context_json JSON`、`updated_at DATETIME(3)`。
写入方：注册、登录、吊销、设备上报；登录与吊销写 events。读取方：鉴权、owner 注入。
验收：旧账号原密码可登录；吊销后 refresh 失效；凭据不进通用读面。

## Provider 与 Data 域

### runtime_providers / runtime_provider_models / runtime_tool_servers

由 ai_client_api、ai_client_model、ai_client_tool_mcp 改名。owner 规则：owner 必填，系统级配置 owner 为空。
runtime_providers：`provider_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`provider_name VARCHAR(128)`、`base_url VARCHAR(512)`、`secret_ref VARCHAR(255) NULL`（密钥引用，不存明文）、`secret_ciphertext TEXT NULL`（主密钥加密，主密钥来自环境变量）、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。索引 `(owner_user_id, provider_name)`。
runtime_provider_models：`model_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`provider_id CHAR(36)`、`model_name VARCHAR(128)`、`capabilities_json JSON NULL`、`status VARCHAR(32)`、`last_probe_at DATETIME(3) NULL`、`created_at/updated_at DATETIME(3)`。唯一键 `(provider_id, model_name)`。探测状态变化写 events，探测执行走 work item。
runtime_tool_servers：`tool_server_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`server_name VARCHAR(128)`、`transport VARCHAR(32)`、`endpoint VARCHAR(512) NULL`、`config_json JSON`、`secret_ref VARCHAR(255) NULL`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。
写入方：配置管理。读取方：模型路由、MCP 工具装配。
验收：落盘无明文密钥；模型探测状态在统一任务视图可见。

### data_models / data_fields / data_relations / data_metrics

由 chat_model_info、chat_model_schema、chat_model_relation、chat_metric 改名。owner 规则：系统目录 owner 为空，用户目录 owner 必填。
data_models：`model_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`model_name VARCHAR(128)`、`description TEXT NULL`、`source_kind VARCHAR(32)`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。
data_fields：`field_id CHAR(36) PK`、`model_id CHAR(36)`、`field_name VARCHAR(128)`、`field_type VARCHAR(64)`、`description TEXT NULL`、`synonyms_json JSON NULL`。唯一键 `(model_id, field_name)`。字段说明与同义词进 runtime_search_documents。
data_relations：`relation_id CHAR(36) PK`、`from_model_id/to_model_id CHAR(36)`、`relation_kind VARCHAR(32)`、`join_condition VARCHAR(512)`。
data_metrics：`metric_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`metric_name VARCHAR(128)`、`definition_sql TEXT`、`description TEXT NULL`、`status VARCHAR(32)`。
sales_data 移出生产 schema，变 resource 示例数据集。
写入方：数据目录管理。读取方：数据问数。
验收：数据问数查询结果与重构前一致。

### user_preferences

设置统一落点。`preference_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`（空为系统默认）、`preference_key VARCHAR(128)`、`preference_value_json JSON`、`updated_at DATETIME(3)`。唯一键 `(owner_user_id, preference_key)`（空 owner 由应用保证单行）。
写入方：设置界面、热点 setting 导入。读取方：各域配置读取。
验收：热点设置迁移后行为一致。

## Scheduler 域

owner 规则：用户任务 owner 必填，系统任务 owner 为空。

### scheduler_jobs / scheduler_job_runs

scheduler_jobs：`job_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`job_name VARCHAR(128)`、`job_kind VARCHAR(32)`、`cron_expr VARCHAR(128) NULL`、`timezone VARCHAR(64)`、`payload_json JSON`、`delivery_target_id CHAR(36) NULL`、`next_run_at DATETIME(3) NULL`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。索引 `(status, next_run_at)`、`(owner_user_id, job_kind)`。触发时写 mailbox 与 work item，不直接开 run。
scheduler_job_runs：`job_run_id CHAR(36) PK`、`job_id CHAR(36)`、`owner_user_id VARCHAR(64) NULL`、`work_id CHAR(36) NULL`、`scheduled_at DATETIME(3)`、`started_at/finished_at DATETIME(3) NULL`、`status VARCHAR(32)`、`error_text TEXT NULL`。索引 `(job_id, scheduled_at)`。
写入方：定时定义与触发。读取方：调度器、任务视图。
验收：蒸馏、清理、热点抓取定时触发准确，运行记录可查。

### scheduler_cron_mutations / scheduler_scheduled_resume_registrations / scheduler_scheduled_resume_state / scheduler_terminal_signals / scheduler_delivery_targets

scheduler_cron_mutations：`mutation_id CHAR(36) PK`、`job_id CHAR(36)`、`owner_user_id VARCHAR(64) NULL`、`mutation_kind VARCHAR(32)`、`before_json/after_json JSON NULL`、`created_at DATETIME(3)`。
scheduler_scheduled_resume_registrations：`registration_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`agent_id CHAR(36)`、`resume_at DATETIME(3)`、`payload_json JSON`、`status VARCHAR(32)`、`created_at DATETIME(3)`。索引 `(status, resume_at)`。
scheduler_scheduled_resume_state：`registration_id CHAR(36) PK`、`state VARCHAR(32)`、`last_attempt_at DATETIME(3) NULL`、`attempt_count INT`、`updated_at DATETIME(3)`。
scheduler_terminal_signals：`signal_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`work_id CHAR(36)`、`signal_kind VARCHAR(32)`、`delivered_at DATETIME(3) NULL`、`created_at DATETIME(3)`。唯一键 `(work_id, signal_kind)`，防终态重复通知。
scheduler_delivery_targets：`target_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`target_kind VARCHAR(32)`、`target_config_json JSON`、`secret_ref VARCHAR(255) NULL`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。
写入方：调度与投递。读取方：唤醒、通知、防重复判定。
验收：终态通知不重复；定时唤醒准时且只触发一次。

## Feed / Ingest / Media / Eval 域（热点收编）

owner 规则：热点为全局数据，owner 为空表示系统；用户反馈类记录 owner 为反馈用户。信源配置导入，文章从切换日起向前抓不回填。产品语义保留，不压扁。

### ingest_sources / ingest_events / ingest_discoveries

ingest_sources：`source_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`source_name VARCHAR(255)`、`source_kind VARCHAR(32)`、`feed_url VARCHAR(1024) NULL`、`config_json JSON`、`status VARCHAR(32)`、`last_fetch_at DATETIME(3) NULL`、`created_at/updated_at DATETIME(3)`。
ingest_events：`ingest_event_id CHAR(36) PK`、`source_id CHAR(36)`、`event_kind VARCHAR(32)`、`payload_json JSON NULL`、`created_at DATETIME(3)`。索引 `(source_id, created_at)`。
ingest_discoveries：`discovery_id CHAR(36) PK`、`source_id CHAR(36)`、`article_id CHAR(36) NULL`、`discovered_url VARCHAR(1024)`、`discovered_at DATETIME(3)`、`status VARCHAR(32)`。唯一键 `(source_id, discovered_url)`。
写入方：抓取管线。读取方：分析管线、信源管理。
验收：信源导入后抓取正常，重复发现幂等。

### feed_articles / feed_article_revisions / feed_stories / feed_story_aliases / feed_story_digests / feed_story_heat_hourly / feed_story_links / feed_story_signals

feed_articles：`article_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`source_id CHAR(36)`、`canonical_url VARCHAR(1024)`、`title VARCHAR(512)`、`body_text MEDIUMTEXT NULL`、`author VARCHAR(255) NULL`、`published_at DATETIME(3) NULL`、`fetched_at DATETIME(3)`、`content_hash CHAR(64)`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。唯一键 `(canonical_url)`；索引 `(source_id, published_at)`、`(status, fetched_at)`。
feed_article_revisions：`revision_id CHAR(36) PK`、`article_id CHAR(36)`、`revision_no INT`、`title VARCHAR(512)`、`body_text MEDIUMTEXT NULL`、`content_hash CHAR(64)`、`created_at DATETIME(3)`。唯一键 `(article_id, revision_no)`。
feed_stories：`story_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`title VARCHAR(512)`、`summary_text TEXT NULL`、`status VARCHAR(32)`、`first_seen_at/last_seen_at DATETIME(3)`、`created_at/updated_at DATETIME(3)`。
feed_story_aliases：`alias_id CHAR(36) PK`、`story_id CHAR(36)`、`alias_text VARCHAR(512)`。索引 `(alias_text)`。
feed_story_digests：`digest_id CHAR(36) PK`、`story_id CHAR(36)`、`digest_text MEDIUMTEXT`、`model_name VARCHAR(128) NULL`、`created_at DATETIME(3)`。
feed_story_heat_hourly：`story_id CHAR(36) NOT NULL`、`hour_bucket DATETIME NOT NULL`、`heat_score DECIMAL(10,3)`、`article_count INT`。主键 `(story_id, hour_bucket)`。
feed_story_links：`link_id CHAR(36) PK`、`story_id CHAR(36)`、`article_id CHAR(36)`、`link_kind VARCHAR(32)`、`created_at DATETIME(3)`。唯一键 `(story_id, article_id)`。
feed_story_signals：`signal_id CHAR(36) PK`、`story_id CHAR(36)`、`signal_kind VARCHAR(32)`、`signal_value DECIMAL(10,3)`、`created_at DATETIME(3)`。索引 `(story_id, signal_kind, created_at)`。
写入方：抓取与分析管线。读取方：精选、报告、热点页面。
验收：文章、故事、热度生成正常，多账号可见一致。

### feed_facts / feed_fact_articles / feed_analyses

feed_facts：`fact_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`fact_text TEXT`、`confidence DECIMAL(4,3)`、`status VARCHAR(32)`、`created_at DATETIME(3)`。
feed_fact_articles：`fact_id CHAR(36) NOT NULL`、`article_id CHAR(36) NOT NULL`、`evidence_text TEXT NULL`。主键 `(fact_id, article_id)`。
feed_analyses：`analysis_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`article_id/story_id CHAR(36) NULL`、`analysis_kind VARCHAR(32)`、`result_json JSON`、`model_name VARCHAR(128) NULL`、`created_at DATETIME(3)`。索引 `(article_id)`、`(story_id)`。
写入方：分析管线。读取方：精选与报告生成。
验收：事实与分析可追溯到文章证据。

### feed_selection_events / feed_surface_state / feed_editorial_overrides / feed_grouping_decisions / feed_grouping_overrides / feed_rankings

feed_selection_events：`selection_event_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`story_id/article_id CHAR(36) NULL`、`decision VARCHAR(32)`、`reason_text TEXT NULL`、`actor VARCHAR(64)`、`created_at DATETIME(3)`。索引 `(story_id, created_at)`。
feed_surface_state：`surface_key VARCHAR(128) NOT NULL`、`item_key VARCHAR(128) NOT NULL`、`owner_user_id VARCHAR(64) NULL`、`state_json JSON`、`sort_no INT`、`updated_at DATETIME(3)`。主键 `(surface_key, item_key)`。精品会话排序与状态、热点精选面状态共用。
feed_editorial_overrides：`override_id CHAR(36) PK`、`target_key VARCHAR(128)`、`override_json JSON`、`actor VARCHAR(64)`、`created_at DATETIME(3)`。
feed_grouping_decisions：`decision_id CHAR(36) PK`、`story_id CHAR(36)`、`group_key VARCHAR(128)`、`decision VARCHAR(32)`、`reason_text TEXT NULL`、`created_at DATETIME(3)`。
feed_grouping_overrides：`override_id CHAR(36) PK`、`story_id CHAR(36)`、`group_key VARCHAR(128)`、`actor VARCHAR(64)`、`created_at DATETIME(3)`。
feed_rankings：`ranking_id CHAR(36) PK`、`ranking_kind VARCHAR(32)`、`item_key VARCHAR(128)`、`rank_no INT`、`score DECIMAL(10,3)`、`computed_at DATETIME(3)`。索引 `(ranking_kind, computed_at, rank_no)`。
写入方：精选与编辑管线。读取方：热点页面、发布。
验收：精选列表、排序、编辑覆盖行为与重构前一致。

### feed_reports / feed_report_revisions / feed_publications / feed_units / feed_prompts / feed_runs / feed_run_steps

feed_reports：`report_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`report_kind VARCHAR(32)`、`title VARCHAR(512)`、`body_text MEDIUMTEXT`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。
feed_report_revisions：`revision_id CHAR(36) PK`、`report_id CHAR(36)`、`revision_no INT`、`body_text MEDIUMTEXT`、`created_at DATETIME(3)`。唯一键 `(report_id, revision_no)`。
feed_publications：`publication_id CHAR(36) PK`、`report_id CHAR(36) NULL`、`unit_id CHAR(36) NULL`、`channel VARCHAR(32)`、`status VARCHAR(32)`、`published_at DATETIME(3) NULL`、`created_at DATETIME(3)`。
feed_units：`unit_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`unit_kind VARCHAR(32)`（hotspot_report、featured_conversation）、`title VARCHAR(512)`、`summary_text TEXT NULL`、`tags_json JSON NULL`、`cover_resource_id CHAR(36) NULL`、`source_key VARCHAR(128)`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。精品会话迁入此表加 spaces_shares 与 feed_surface_state。
feed_prompts：`prompt_id CHAR(36) PK`、`prompt_key VARCHAR(128)`、`prompt_text MEDIUMTEXT`、`version INT`、`status VARCHAR(32)`、`created_at DATETIME(3)`。唯一键 `(prompt_key, version)`。
feed_runs：`feed_run_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`run_kind VARCHAR(32)`、`work_id CHAR(36) NULL`、`status VARCHAR(32)`、`started_at/finished_at DATETIME(3)`、`error_text TEXT NULL`。
feed_run_steps：`step_id CHAR(36) PK`、`feed_run_id CHAR(36)`、`step_no INT`、`step_kind VARCHAR(32)`、`input_json/output_json JSON NULL`、`status VARCHAR(32)`、`duration_ms INT NULL`。唯一键 `(feed_run_id, step_no)`。
写入方：报告与发布管线。读取方：热点页面、精品会话、审计。
验收：报告生成、发布、精品分享全流程可用，生成过程可复现。

### feed_content_variants / feed_interactions / feed_interaction_restrictions / feed_budgets / feed_media_state / media_items / eval_runs / eval_results

feed_content_variants：`variant_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`source_kind VARCHAR(32)`、`source_key VARCHAR(128)`、`locale VARCHAR(16)`、`variant_kind VARCHAR(32)`（translation、english_copy、quote_translation）、`variant_text MEDIUMTEXT`、`status VARCHAR(32)`、`created_at DATETIME(3)`。唯一键 `(source_kind, source_key, locale, variant_kind)`。翻译执行走 work item。
feed_interactions：`interaction_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`（反馈用户）、`target_key VARCHAR(128)`、`interaction_kind VARCHAR(32)`、`payload_json JSON NULL`、`created_at DATETIME(3)`。索引 `(target_key, created_at)`。
feed_interaction_restrictions：`restriction_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`restriction_kind VARCHAR(32)`、`reason_text TEXT NULL`、`expires_at DATETIME(3) NULL`、`created_at DATETIME(3)`。
feed_budgets：`budget_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`budget_key VARCHAR(128)`、`limit_amount DECIMAL(12,4)`、`used_amount DECIMAL(12,4)`、`period_key VARCHAR(32)`、`updated_at DATETIME(3)`。唯一键 `(budget_key, period_key)`。
media_items：`media_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`resource_id CHAR(36)`、`media_kind VARCHAR(32)`、`display_json JSON NULL`、`status VARCHAR(32)`、`created_at DATETIME(3)`。
feed_media_state：`media_id CHAR(36) PK`、`state VARCHAR(32)`（visible、revoked）、`reason_text TEXT NULL`、`updated_at DATETIME(3)`。
eval_runs：`eval_run_id CHAR(36) PK`、`owner_user_id VARCHAR(64) NULL`、`eval_kind VARCHAR(32)`、`config_json JSON`、`status VARCHAR(32)`、`started_at/finished_at DATETIME(3)`。
eval_results：`eval_result_id CHAR(36) PK`、`eval_run_id CHAR(36)`、`item_key VARCHAR(128)`、`score DECIMAL(10,4) NULL`、`result_json JSON`、`created_at DATETIME(3)`。索引 `(eval_run_id)`。
写入方：翻译、反馈、预算、媒体、评测管线。读取方：热点页面与运营。
验收：翻译、反馈、预算、媒体撤回、selectbench 评测行为一致。

### spaces_shares

精品会话分享。owner 规则：owner 为分享者。
`share_id CHAR(36) PK`、`owner_user_id VARCHAR(64)`、`unit_id CHAR(36)`、`share_kind VARCHAR(32)`、`visibility VARCHAR(32)`、`status VARCHAR(32)`、`created_at/updated_at DATETIME(3)`。索引 `(owner_user_id, status)`、`(unit_id)`。
写入方：精品会话分享。读取方：精品列表与详情。
验收：分享、取消分享、封面展示正常。

## 预留域契约（不建表）

功能立项前不建表，只登记分域与接入点（第 9 批核对：schema.sql 无下列预留表，守卫测试 ReservedDomainsSchemaTest）。每域立项时单独出 speckit 规格（模板 contracts/reserved-domain-spec-template.md），接入 runtime_events、runtime_work_items、runtime_resources、runtime_search_documents，不自带 job/lease/retry/search/setting/audit；定时走 scheduler_jobs + mailbox，终态通知走 scheduler_terminal_signals。

| 预留域 | 预留表 | 立项触发 | 接入点 |
|---|---|---|---|
| activity | activity 八张 | 活动中心立项 | events、work items、search |
| goals | goals_goals/updates/associations/briefings/suggestions | 目标立项 | events、work items、scheduler 唤醒 |
| spaces | spaces_spaces/action_invocations/proposals/user_state/file_artifact_identities（spaces_shares 已建） | 空间协作扩展 | resources、events、search |
| ideas | ideas | 想法立项 | events、search |
| feed | feed 扩展（feed_* 已建，见 Feed 域） | Feed 产品立项 | ingest、scheduler、search |
| media | media_descriptions/locations/exif_values（media_items 已建） | 图片理解立项 | resources、work items |
| ingest | ingest 扩展（ingest_* 已建） | 新信源类型立项 | scheduler、work items |
| self_improvement | self_improvement 四张 | 主动推送立项 | scheduler 唤醒、mailbox、events |
| device | device_contacts/calendar_events/call_log/upload_sessions/data_sync_state（device_nodes 已建） | 设备数据立项 | events、resources、search |
| workflow | runtime_workflow 五张 | 复杂编排立项 | work items、events、scheduler |
| reactions | runtime_message_reactions/client_rendering_capabilities | 反馈标记或多端适配需要 | events |

health、podcasts、checkout、stripe 不移植。

第 9 批接线注记：scheduler_cron_mutations 由 cron 登记/变更/停用写入（SchedulerPort.registerCronJob/disableCronJob，启动登记现行 @Scheduled cron）；scheduler_scheduled_resume_* 由 registerScheduledResume 登记、ScheduledResumeWakeJob 认领到期后写 mailbox 并判活（CAS 只触发一次）；scheduler_terminal_signals 由后台任务终态落库写入、notified 后回填 delivered_at。ai_agent_external_event 收编 runtime_work_items（work_class=external_event，ext_* 扩展列）+ runtime_events 审计 + mailbox 投递；ai_agent_event_subscription 收编 scheduler_jobs（job_kind=event_subscription，payload_json 含 source/filterJson/targetSessionId/deliveryMode/legacyId）。

## 旧表去向映射（92 张清零）

| 旧表 | 去向 |
|---|---|
| ai_agent_dialogue_session | sessions 薄表 + agent_agents + chat_bindings |
| ai_agent_dialogue_run | 物理表取消，读 work items 与 v_ledger_run |
| ai_agent_llm_invocation | runtime_llm_calls + provider_state + reasoning + agent_token_usage |
| ai_agent_tool_invocation | runtime_tool_calls + runtime_tool_outputs + agent_subagent_spawns |
| ai_agent_tool_output_canvas_publish、code_interpreter | 直接删除 |
| 其余四张 ai_agent_tool_output_* | runtime_tool_output_payloads |
| ai_agent_working_memory_turn/message/compaction | agent_context_items + agent_runtime_state + agent_compactions |
| ai_agent_timeline_item | events 派生读模型，默认删除 |
| ai_agent_ltm_curated_entry | 导入 Markdown 加 memory_claims |
| ai_agent_ltm_fork_execution | 取消，记忆捕获进 work tree |
| ai_agent_session_inbox | agent_message_mailbox |
| ai_agent_background_task | runtime_work_items + agent_subagent_spawns |
| ai_agent_session_todo | runtime_agent_todo_snapshots + work items |
| ai_agent_event_subscription、ai_agent_external_event | scheduler + runtime_events + mailbox |
| ai_agent_artifact、file_record | runtime_resources + runtime_message_attachments |
| session_state | 取消，拆 runtime state、restart checkpoint 与各域表 |
| ai_agent_kernel_browser_session | runtime_browser_tasks |
| ai_agent_channel_binding、ai_agent_channel_identity | chat_bindings + chat_event_transports |
| ai_agent_session_capability | agent_capabilities + agent_volatile_context_pins |
| ai_agent_sub_agent_definition | agent_definitions |
| ai_agent_plan_approval、ai_agent_user_question、ai_agent_desktop_control | runtime_interactions |
| ai_agent_featured_conversation | feed_units + spaces_shares + feed_surface_state |
| ai_client_api / ai_client_model / ai_client_tool_mcp | runtime_providers / runtime_provider_models / runtime_tool_servers |
| chat_model_info/schema/relation、chat_metric | data_models / data_fields / data_relations / data_metrics |
| sales_data | 移出生产 schema，resource 示例数据集 |
| user_account、user_auth_session | identity 五表 |
| hotspot_* 49 张 | feed、ingest、media、scheduler、runtime、eval 分域，逐表见上文各节 |
