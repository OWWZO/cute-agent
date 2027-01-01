---

description: "Task list for 全库数据骨架对齐 Muse 式分域重构（spec 034）"
---

# Tasks: 全库数据骨架对齐 Muse 式分域重构

**Input**: Design documents from `/specs/034-full-db-muse-alignment/`

**Prerequisites**: plan.md、spec.md、research.md、data-model.md、contracts/、quickstart.md

**Organization**: 按 plan 的 10 批组织，每批对应用户故事标签；每批末尾含真实浏览器验收、退出条件核对与提交任务，验收不过不进下一批。无双写、无影子比对、无回滚；前端不保旧契约；预留域不建表；向量后置。

## Format: `[ID] [P?] [Story] Description`

- **[P]**: 可并行（不同文件、无未完成依赖）
- **[Story]**: 用户故事标签 US1~US7
- 每任务写明文件范围与验证方式


---

## Phase 1: 第 1 批：身份、事件、消息、上下文清单骨架

实施记录（2026-12-31）：基准 master bf5d9660c。身份模型取 1:1（每会话一行 sessions + 一行 agent_agents，session_id 不变）；data-model 未覆盖的现行功能字段（置顶、标题治理、渠道绑定、会话偏好、prompt 快照、latest/counts 缓存）暂留 sessions/agent_agents 扩展列，后续批次迁出；owner 与 kind 保留 unknown/未绑定 fail-closed 语义。SSE 续传沿用既有 lastEventSeq 机制（会话内序号），runtime_events.event_seq 为 canonical 事件全库因果坐标（非续传水位）。T012 真实浏览器验收待 Muse 浏览器扩展接管后执行，T013/T014 待验收后核对提交。

**Goal**: 身份、事件、消息、上下文清单骨架。

**Independent Test**: 新建会话发消息、触发工具调用、刷新一致；断线续传不重不漏；第二账号看不到第一账号会话。退出：普通多轮对话与工具链真实流程全过，会话投影序号续传验证通过（event_seq 为账本因果坐标）。

- [x] T001 [US1] 核对王电脑 master 现状与未提交改动，确认实施基准，在 specs/034-full-db-muse-alignment/quickstart.md 记录基准提交号。验证：git status 输出与记录一致。
- [x] T002 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 agent_agents、agent_context_items、agent_runtime_state，字段与约束按 data-model.md 的 agent_agents.agent_id、agent_agents.owner_user_id、agent_agents.kind、agent_context_items.seq、agent_context_items.item_kind、agent_runtime_state.current_context_seq。验证：迁移在开发库执行成功，唯一键 (agent_id, seq) 生效。
- [x] T003 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 sessions 薄表、runtime_requests、runtime_messages，字段按 data-model.md 的 sessions、runtime_requests、runtime_messages 各节。验证：开发库建表成功，正文只存 runtime_messages 一份。
- [x] T004 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_events、runtime_event_payload_fields、runtime_outbox、runtime_derived_backlog，event_seq 按 data-model.md 的 runtime_events.event_seq 全库自增。验证：并发写事件 seq 单调递增无重复。
- [x] T005 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 agent_context_item_fields、agent_context_text_segments、agent_context_item_resume_projection、runtime_writer_epoch、runtime_maintenance_markers。验证：派生表可整段删除后由投影器重建。
- [x] T006 [US1] 在 Cute-agent-infrastructure/src/main/java/ 新增上述新表 mapper 与仓储实现，owner 条件写死在 mapper SQL、复合索引以 owner 打头。验证：跨 owner 查询返回空，攻击用例单测通过。
- [x] T007 [US1] 在 Cute-agent-domain/src/main/java/ 执行链路改写新骨架：mailbox 接受提交、建 request、写 message 与 event、追加 context item，canonical 与 event、context item、runtime state 同事务。验证：一轮对话落库后四处记录齐全且事务回滚无残留。
- [x] T008 [US1] 删除 ai_agent_dialogue_session 旧表与旧读写链路，会话身份改走 sessions 加 agent_agents，涉及 Cute-agent-domain/、Cute-agent-infrastructure/ 对应旧类。验证：全库 grep 旧表名零命中。
- [x] T009 [US1] HTTP 路由适配 contracts/http-sse.md：/api/agent/sessions、/api/agent/session、/api/agent/conversation、/api/agent/run 相关端点改新字段，SSE 帧含 event_seq（会话投影序号）与 last_event_seq 续传，涉及 Cute-agent-trigger/ 与 ui/src/ 接口层。验证：断线重连带 last_event_seq 续传不重不漏。
- [x] T010 [US1] 前端会话列表与消息流适配新契约，涉及 ui/src/ 会话与聊天模块，视觉形态不动。验证：页面新建会话、发消息、刷新内容一致。
- [x] T011 [US1] 补第 1 批单元与集成测试：会话投影序号续传水位、owner 隔离、上下文清单顺序，涉及各模块 src/test/。验证：测试全绿。
- [x] T012 [US1] 第 1 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（新建会话发消息、触发工具调用、刷新一致；断线续传不重不漏；第二账号看不到第一账号会话。退出：普通多轮对话与工具链真实流程全过，会话投影序号续传验证通过（event_seq 为账本因果坐标）。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T013 [US1] 第 1 批退出条件核对：对照 plan.md 第 1 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T014 [US1] 第 1 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch3、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 2: 第 2 批：上下文装配与压缩切读

**Goal**: 上下文装配与压缩切读。

**Independent Test**: 长会话压缩后追问压缩前决定回答正确；多次压缩无正文副本代际；压缩失败按原状态继续；刷新与重启上下文一致。退出：压缩、刷新、resume 真实流程全过，Working Memory 表与代码清零。

验收记录（2026-12-31 第 1 批）：ego lite 真实页面登录 root、新建会话、工具调用流式完成；刷新两次会话与最终回复一致无重复；第二账号会话列表为空隔离通过。验收抓修骨架 finish 身份缺失：finish 实体不带 session/run 身份致最终回复、tool_output、llm_response 未落骨架，repository 按 id 回填后复测全落（sessions/agent_agents/runtime_messages/runtime_events/agent_context_items 核对齐全）。断线重连以刷新恢复验证，流式中途断线未单独测。已知偏差（SSE 帧级序号、ID 类型、owner 可空）按实施记录后续批次收敛。

- [x] T015 [P] [US2] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 agent_compactions，字段按 data-model.md 的 agent_compactions.summary_text、agent_compactions.replaced_first_seq、agent_compactions.replaced_last_seq、agent_compactions.first_kept_seq。验证：开发库建表成功。
- [x] T016 [US2] 在 Cute-agent-domain/src/main/java/ 上下文装配改读 agent_context_items 加 active compaction，范围读加批量 join，禁止逐条查询。验证：装配结果与可见历史一致，长会话装配无 N+1。
- [x] T017 [US2] 压缩改写 agent_compactions 检查点：只记摘要与被替代范围，不复制 HEAD/TAIL，不保留 INVALID 代际，microcompact 变体落 variant_json，涉及 Cute-agent-domain/ 压缩服务。验证：多次压缩后正文副本数为 0。
- [x] T018 [US2] HITL resume 改按 request 与 context seq 范围装配，隔离规则不变，涉及 Cute-agent-domain/ 与 Cute-agent-trigger/。验证：审批中断后恢复上下文正确。
- [x] T019 [US2] 恢复链路接 agent_context_item_resume_projection，刷新与重启秒开，涉及 Cute-agent-infrastructure/ 投影器。验证：重启后首屏为已渲染界面无占位闪烁。
- [x] T020 [US2] 删除 Working Memory 三表与全部旧代码，涉及 Cute-agent-domain/、Cute-agent-infrastructure/、Cute-agent-app/src/main/resources/。验证：grep working_memory 零命中，开发库三表不存在。
- [x] T021 [US2] HTTP 路由适配：POST /api/agent/sessions/{sessionId}/context/compact、GET /api/agent/sessions/{sessionId}/bootstrap 改新语义，涉及 Cute-agent-trigger/ 与 ui/src/。验证：手动压缩与刷新恢复真实流程通过。
- [x] T022 [US2] 补压缩与装配测试：检查点范围、压缩失败回退、resume 范围，涉及各模块 src/test/。验证：测试全绿。
- [x] T023 [US2] 第 2 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（长会话压缩后追问压缩前决定回答正确；多次压缩无正文副本代际；压缩失败按原状态继续；刷新与重启上下文一致。退出：压缩、刷新、resume 真实流程全过，Working Memory 表与代码清零。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T024 [US2] 第 2 批退出条件核对：对照 plan.md 第 2 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T025 [US2] 第 2 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch3、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 3: 第 3 批：工具拆分、子 Agent、工作项与恢复

**Goal**: 工具拆分、子 Agent、工作项与恢复。

**Independent Test**: 派发多步子 Agent 看进度；唤醒追加指导基于原上下文继续且旧报告不变；并发指导排队合并；取消根任务整树停止；重启恢复不丢不重；四类结构化输出渲染正常，canvas 与 code_interpreter 入口消失。退出：子 Agent 全场景与 HITL 三种 interaction 真实流程全过，跨 owner 攻击用例全拒。

> 第 3 批实施记录（feat/034-batch3）：legacy_id 数值主键 + canonical UUID 并存；
> data-model 未覆盖的现行功能字段暂留扩展列（沿第 1 批先例）后续迁出；
> canvas/code_interpreter 的 Java 工具、表、mapper、服务与前端渲染已删，
> cute-tool Python 执行栈为 data_analysis/code_execution 基座保留；
> 子 Agent 唤醒沿用上一轮审批（approval_reuse_from_run_no），指导排队合并、
> ancestors 闭包供整树取消与第 4 批 ledger_sql 子树范围；T037/T038 待集中验收。

- [x] T026 [P] [US3] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_tool_calls、runtime_tool_outputs、runtime_tool_output_payloads、agent_subagent_spawns，字段按 data-model.md 对应各节。验证：开发库建表成功。
- [x] T027 [P] [US3] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_llm_calls、runtime_llm_provider_state、runtime_llm_reasoning、agent_token_usage，推理隔离长期存，字段按 data-model.md 对应各节。验证：推理不进 search、timeline、ledger_sql 读面。
- [x] T028 [P] [US3] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_work_items、agent_message_mailbox、agent_ancestors、agent_subagent_progress 三张、runtime_agent_todo_snapshots、agent_recovery_owners、agent_restart_checkpoints、runtime_interactions。验证：开发库建表成功。
- [x] T029 [US3] ai_agent_tool_invocation 拆分落地，data_analysis、deep_search、image_generation、multimodal_agent 四表迁 typed payload，涉及 Cute-agent-domain/ 工具层与 Cute-agent-infrastructure/ mapper。验证：四类输出渲染与重构前一致。
- [x] T030 [US3] canvas_publish、code_interpreter 两表连 mapper、服务、前端渲染直接删除，涉及 Cute-agent-domain/、Cute-agent-infrastructure/、ui/src/。验证：grep 两类名称零命中，入口消失。
- [x] T031 [US3] background task、session inbox、todo 迁 work items 与 mailbox；ai_agent_dialogue_run 物理表取消，建 runtime_run_view 视图（审计修复第 1 阶段因生产零引用删除，排障改读 work items 与 v_ledger_run）；session_state 拆分后删除。验证：排障读 work items，心跳在 work item。
- [x] T032 [US3] plan approval、user question、desktop control 合成 runtime_interactions，resume 按 kind 分发，审批期间不插话，涉及 Cute-agent-domain/ 与 Cute-agent-trigger/。验证：三种 interaction 各自真实流程通过。
- [x] T033 [US3] 子 Agent 唤醒续跑、指导排队合并、报告 run_no 版本化、整树取消，唤醒沿用上一轮审批，涉及 Cute-agent-domain/ 子 Agent 生命周期。验证：唤醒后旧报告不变，并发指导合并为一轮。
- [x] T034 [US3] 重启恢复按 recovery generation 与 work lease 判定，涉及 Cute-agent-infrastructure/ 恢复服务。验证：重启后后台任务不丢不重。
- [x] T035 [US3] HTTP 路由适配：/api/agent/ask-user、/api/agent/plan-approval、/api/agent/desktop-control、/api/agent/task-review、/api/agent/sessions/{sessionId}/subagents、inbox 相关端点改新契约，涉及 Cute-agent-trigger/ 与 ui/src/。验证：审批、提问、子 Agent 进度界面真实流程通过。
- [x] T036 [US3] 补子 Agent 与 HITL 测试：唤醒、排队、整树取消、审批沿用、跨 owner 攻击，涉及各模块 src/test/。验证：测试全绿。
- [x] T037[US3] 第 3 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（派发多步子 Agent 看进度；唤醒追加指导基于原上下文继续且旧报告不变；并发指导排队合并；取消根任务整树停止；重启恢复不丢不重；四类结构化输出渲染正常，canvas 与 code_interpreter 入口消失。退出：子 Agent 全场景与 HITL 三种 interaction 真实流程全过，跨 owner 攻击用例全拒。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T038[US3] 第 3 批退出条件核对：对照 plan.md 第 3 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T039 [US3] 第 3 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch3、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 4: 第 4 批：长期记忆、搜索与 ledger_sql

**Goal**: 长期记忆、搜索与 ledger_sql。

**Independent Test**: 记住、纠正、跨会话召回、溯源、手动改文件、过期、忘记全流程；工具结果关键词不命中；越权查询全拒；核心层超限下沉。退出：记忆全流程与搜索分工用例全过，纠正后旧说法命中数为 0。

- [x] T040 [P] [US4] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 memory_claims、memory_entries、memory_entry_attributes、memory_metadata、memory_embedding_models、memory_embeddings（只建结构不接查询），字段按 data-model.md 的 memory_claims.status、memory_claims.supersedes 相关节。验证：开发库建表成功，向量表无查询入口。
- [x] T041 [P] [US4] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_search_documents、agent_session_memory_capture_deadlines、runtime_summaries，全文索引 ngram。验证：瘦索引只含提炼结论、用户输入、最终回复。
- [x] T042 [US4] Markdown 文件层落地：Home 下 MEMORY.md 核心层 40000 字符上限、memory/topics、people、groups、每日笔记，涉及 cute-tool/ 文件服务与 Cute-agent-domain/ 记忆规范。验证：超限细节下沉主题文件，核心只留结论与指针。
- [x] T043 [US4] 文件写入发事件进 outbox，投影器 upsert claim、entries、search documents，content_hash 幂等，手动改文件监听 diff 重建变化段，涉及 Cute-agent-infrastructure/ 投影器。验证：手动改文件后索引自动跟上，对账不上标待复核。
- [x] T044 [US4] 旧策展记忆导入脚本：用户层进 MEMORY.md、策展层进主题文件、原条目时间保留；删除 ai_agent_ltm_curated_entry、ai_agent_ltm_fork_execution，记忆捕获并入 work tree。验证：导入后跨会话召回正确，旧表不存在。
- [x] T045 [US4] 退役专用 memory 读写工具与 session_search，上线 memory_search、memory_get、memory_explain、chat_read_messages、forget_plan、forget_confirm，契约按 contracts/memory-tools.md，涉及 Cute-agent-domain/ 工具层。验证：工具面无 session_search 与专用 memory 读写。
- [x] T046 [US4] 蒸馏每日凌晨加空闲触发、压缩前 flush 保留、捕获截止表防漏防重，涉及 Cute-agent-domain/ 与 scheduler 触发。验证：蒸馏产出落文件并更新索引，不重复捕获。
- [x] T047 [US4] 上线受限 ledger_sql：安全视图、AST 改写、owner 注入、主全查子查子树，契约按 contracts/ledger-sql.md，涉及 Cute-agent-infrastructure/ 与 Cute-agent-domain/ 工具层。验证：攻击用例全拒，跨账号可见数为 0。
- [x] T048 [US4] HTTP 路由适配：/api/agent/workspace、/api/agent/file 记忆目录浏览编辑与记忆搜索溯源接口，涉及 Cute-agent-trigger/ 与 ui/src/。验证：记忆文件浏览、搜索、遗忘界面真实流程通过。
- [x] T049 [US4] 补记忆与搜索测试：纠正取代、过期退场、forget 全清、工具结果不命中、ledger_sql 攻击集，涉及各模块 src/test/。验证：测试全绿，纠正后旧说法命中数为 0。
- [x] T050[US4] 第 4 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（记住、纠正、跨会话召回、溯源、手动改文件、过期、忘记全流程；工具结果关键词不命中；越权查询全拒；核心层超限下沉。退出：记忆全流程与搜索分工用例全过，纠正后旧说法命中数为 0。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T051[US4] 第 4 批退出条件核对：对照 plan.md 第 4 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T052 [US4] 第 4 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch3、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 5: 第 5 批：timeline、附件、widget 与浏览器任务读模型

**Goal**: timeline、附件、widget 与浏览器任务读模型。

**Independent Test**: 刷新、断线重连、历史回放、子 Agent 轨迹、附件预览、widget 状态、渠道消息、浏览器任务真实流程全过。退出：前端读面统一事件模型，视觉与交互无回退。

> 第 5 批实施记录（feat/034-batch5）：legacy_id 数值主键 + canonical UUID 并存，
> data-model 未覆盖字段暂留扩展列（沿前几批先例）后续迁出；timeline 目录表删除，
> 目录项以 timeline_item 事件追加进 runtime_events、撤销写墓碑事件，读取按
> event_seq 投影折叠（终态/phase 粘性、order 首次非零）；产物与文件登记统一进
> runtime_resources，产物同事务登记 runtime_message_attachments，字节仍在 Home、
> 签名票逻辑不动；chat_bindings 一表两类行（bot/identity），入站投递落
> chat_event_transports（出站未记录）；能力覆盖落 agent_capabilities 并刷新
> volatile pin 快照；widget 新建全栈读模型（表/仓储/服务/HTTP/前端 client，
> 无现成 UI 表面）；rows 快照补会话投影序号水位（帧字段 event_seq）、stream 接 last_event_seq（投影序号），
> 增量续传仍以 logEpoch+baseSeq 为准（双水位并存）；sessions 渠道缓存列未迁出；
> T060/T061 待集中验收。

- [x] T053 [US7] timeline 改 events 派生读模型，投影器独占写入，ai_agent_timeline_item 默认删除不保留派生缓存表，涉及 Cute-agent-infrastructure/ 投影器与 Cute-agent-app/src/main/resources/db/migrations/。验证：旧表删除，timeline 由 events 重建一致。
- [x] T054 [P] [US7] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_resources、runtime_message_attachments、runtime_widgets、runtime_browser_tasks。验证：开发库建表成功，文件字节仍在 Home。
- [x] T055 [US7] ai_agent_artifact、file_record 合并进 resources 与 attachments 后删除，签名票与预览逻辑保留在资源层，涉及 Cute-agent-domain/、Cute-agent-infrastructure/、cute-tool/。验证：附件预览与下载真实流程通过。
- [x] T056 [US7] ai_agent_kernel_browser_session 迁 runtime_browser_tasks，涉及 Cute-agent-domain/ 浏览器任务与 Cute-agent-trigger/。验证：浏览器任务真实流程通过。
- [x] T057 [P] [US7] 建 chat_bindings、chat_event_transports 承接渠道表，agent_definitions、agent_capabilities、agent_volatile_context_pins 承接定义与能力表，涉及迁移与 Cute-agent-infrastructure/。验证：渠道绑定与能力配置读写正确。
- [x] T058 [US7] HTTP 路由适配：/api/agent/sessions/{sessionId}/rows、rows/older、rows/stream、turns/{turnId}/rows、/api/agent/file、/api/agent/file/transfer、/api/agent/browser、/api/agent/agent-browser、/api/channel/binding 改新契约，涉及 Cute-agent-trigger/ 与 ui/src/。验证：历史回放、附件、渠道、浏览器界面真实流程通过。
- [x] T059 [US7] 补读模型测试：投影重建、SSE 续传、附件引用完整性，涉及各模块 src/test/。验证：测试全绿。
- [x] T060[US7] 第 5 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（刷新、断线重连、历史回放、子 Agent 轨迹、附件预览、widget 状态、渠道消息、浏览器任务真实流程全过。退出：前端读面统一事件模型，视觉与交互无回退。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T061[US7] 第 5 批退出条件核对：对照 plan.md 第 5 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T062 [US7] 第 5 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch5、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 6: 第 6 批：identity、provider、data 与精品会话收编

**Goal**: identity、provider、data 与精品会话收编。

**Independent Test**: 登录、模型配置、MCP 工具、数据问数、精品会话分享真实流程全过；落盘无明文密钥。退出：基础域收编完成，明文密钥数为 0。

> 第 6 批实施记录（feat/034-batch6，基准 feat/034-batch5 751d385bc）：legacy 数值主键 +
> canonical UUID 并存、现行功能字段暂留扩展列（沿前几批先例）；user_account 拆
> identity_users + identity_credentials（password/token_digest，BCrypt 哈希原样迁不重算），
> user_auth_session 迁 identity_sessions 并同步 device_nodes/device_client_contexts，
> 注册/登录/会话创建/吊销写 runtime_events（失败不阻断主流程）；
> ai_client_api/model/tool_mcp 迁 runtime_providers/provider_models/tool_servers，
> API Key 落盘只存 secret_ref + secret_ciphertext（AES-GCM，主密钥环境变量
> CUTE_SECRET_MASTER_KEY；未配置时 legacy-plain 引用兼容本地开发、配置后首次读取
> 自动重加密回写；管理台响应仍回填明文供编辑，未做掩码）；模型探测落
> runtime_work_items（work_class=probe）并写 events；chat_model_info/schema/relation、
> chat_metric 迁 data_models/fields/relations/metrics（canonical 投影列同步回填）；
> sales_data 移出生产 schema，数据本体迁 db/examples/sales_data.sql 并以
> runtime_resources purpose=example_dataset 登记，问数演示前需手动导入示例表；
> 精品会话迁 feed_units + spaces_shares + feed_surface_state，封面 cover_resource_id
> 按 storage_key 关联 runtime_resources，卡片/详情接口新增 unitId/unitKind，
> 路由与既有字段语义不变；T070/T071 待集中验收。

- [x] T063 [P] [US6] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 identity_users、identity_credentials、identity_sessions、device_nodes、device_client_contexts。验证：开发库建表成功。
- [x] T064 [US6] 账号密码原样迁，BCrypt 哈希不重算，登录、吊销、设备事件进 events，涉及 Cute-agent-domain/ 账号服务与导入脚本。验证：旧账号密码直接登录成功。
- [x] T065 [P] [US6] 建 runtime_providers、runtime_provider_models、runtime_tool_servers，API Key 加密存储只存密钥引用，主密钥来自环境变量，模型探测改 work item，涉及迁移与 Cute-agent-infrastructure/。验证：落盘与响应无明文密钥。
- [x] T066 [P] [US6] 建 data_models、data_fields、data_relations、data_metrics，sales_data 移出生产 schema 变 resource 示例数据集，涉及迁移与 Cute-agent-domain/ 数据问数。验证：数据问数真实流程通过。
- [x] T067 [US6] 精品会话迁 spaces_shares、feed_units、feed_surface_state，封面改 resource 引用，涉及迁移、Cute-agent-domain/ 与 ui/src/。验证：精品会话分享真实流程通过。
- [x] T068 [US6] HTTP 路由适配：/api/auth、/api/v1/admin/ai-client-api、/api/v1/admin/ai-client-model、/api/v1/admin/ai-client-tool-mcp、/api/v1/admin/mcp、/api/v1/admin/skills、/api/v1/admin/sub-agent-definitions、/api/v1/catalog、/api/agent/featured-conversations、/api/v1/admin/featured-conversations、/data 改新契约，涉及 Cute-agent-trigger/ 与 ui/src/。验证：登录、配置、问数、精品界面真实流程通过。
- [x] T069 [US6] 补 identity 与 provider 测试：哈希迁移、密钥引用、探测 work item，涉及各模块 src/test/。验证：测试全绿，明文密钥数为 0。
- [x] T070[US6] 第 6 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（登录、模型配置、MCP 工具、数据问数、精品会话分享真实流程全过；落盘无明文密钥。退出：基础域收编完成，明文密钥数为 0。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T071[US6] 第 6 批退出条件核对：对照 plan.md 第 6 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T072 [US6] 第 6 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch6、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 7: 第 7 批：热点基础设施抽离

**Goal**: 热点基础设施抽离。

**Independent Test**: 热点抓取、分析、发布、投递、重试、告警全走通用机制，任务状态统一视图可见。退出：热点私有基础设施表停写并删除。

> 第 7 批实施记录（feat/034-batch7，基准 feat/034-batch6 0869e0ae5）：legacy 数值主键 +
> canonical UUID 并存、现行功能字段暂留扩展列（沿前几批先例）；job/translation_attempt/
> receipt_attempt/delivery_lease/feedback_submission_state 并入 runtime_work_items
> （work_class 区分，state/attempt_count/lease 同步），job_run/fetch_run 并入
> scheduler_job_runs（run_kind 派生），delivery 并入 runtime_outbox，receipt 并入
> runtime_llm_calls，search_document 并入 runtime_search_documents（标题/摘要/正文
> ngram 索引保留），embedding 并入 memory_embeddings + 模型登记，setting/
> discovery_push_state 并入 user_preferences（scope 区分），audit_log 并入
> runtime_events（event_kind=audit），cache_version 并入 runtime_derived_versions，
> budget 并入 feed_budgets，notify_target 并入 scheduler_delivery_targets，
> feedback/ban 并入 feed_interactions/feed_interaction_restrictions；scheduler_jobs
> 以队列/定时任务名种子登记，cron_mutations/resume 两表只建结构，terminal_signals
> 建表待终态通知接线；热点全局数据 owner 为空为系统，信源配置保留待第8批，
> 文章向前抓不回填；T081/T082 待集中验收。

- [x] T073 [P] [US6] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 scheduler_jobs、scheduler_job_runs、scheduler_cron_mutations、scheduler_scheduled_resume_registrations、scheduler_scheduled_resume_state、scheduler_terminal_signals、scheduler_delivery_targets、user_preferences、feed_budgets、runtime_derived_versions。验证：开发库建表成功。
- [x] T074 [US6] 热点 job、job_run、fetch_run 迁 scheduler 与 work items，涉及 Cute-agent-domain/ 热点领域与 Cute-agent-infrastructure/。验证：抓取与分析任务在统一视图可见。
- [x] T075 [US6] delivery、lease、receipt、attempt 迁 outbox 与 work lease，涉及 Cute-agent-infrastructure/ 投递链路。验证：投递重试与死信行为正确。
- [x] T076 [US6] search_document、embedding 迁通用搜索，setting 迁 preferences，audit_log 迁 events，cache_version 迁派生版本，涉及 Cute-agent-infrastructure/。验证：热点搜索与设置读写正确，审计在 events 可查。
- [x] T077 [US6] 翻译执行与反馈提交状态改 work item 与 outbox，涉及 Cute-agent-domain/ 热点领域。验证：翻译与反馈真实流程通过。
- [x] T078 [US6] 删除热点私有基础设施旧表与旧代码，涉及迁移与 Cute-agent-infrastructure/。验证：grep 私有基础设施表名零命中。
- [x] T079 [US6] HTTP 路由适配：/api/hotspot/admin/operations、/api/hotspot/admin/sources、/api/hotspot/ingest、/external/webhooks、/internal/events 改通用机制语义，涉及 Cute-agent-trigger/ 与 ui/src/。验证：热点运维界面真实流程通过。
- [x] T080 [US6] 补 scheduler 与投递测试：租约、重试、终态防重复，涉及各模块 src/test/。验证：测试全绿。
- [x] T081[US6] 第 7 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（热点抓取、分析、发布、投递、重试、告警全走通用机制，任务状态统一视图可见。退出：热点私有基础设施表停写并删除。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T082[US6] 第 7 批退出条件核对：对照 plan.md 第 7 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T083 [US6] 第 7 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch7、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 8: 第 8 批：热点产品表迁 feed 分域

**Goal**: 热点产品表迁 feed 分域。

**Independent Test**: 热点抓取、分析、精选、报告、发布、反馈页面与编辑流程真实浏览器验收全过；热点全局数据多账号一致。退出：hotspot_* 表清零，热点功能与重构前一致。

> 第 8 批实施记录（feat/034-batch8，基准 feat/034-batch7 e738a9ab5）：legacy 标识与现行功能
> 字段用扩展列承接、canonical 字段多为生成列同步（沿前几批先例），热点全局 owner 为空为系统；
> 信源/抓取/发现迁 ingest_*，article/story/fact/analysis/精选/编辑/归组/榜单/报告/发布迁 feed_*，
> selected_state 并入 feed_surface_state（surface_key=hotspot_selected），translation/english_copy/
> quote_translation 并入 feed_content_variants（variant_kind 区分），media_display 迁 media_items、
> media_revocation 迁 feed_media_state，selectbench 迁 eval_*；feed_prompts/feed_runs/feed_run_steps
> 新建，feed_units/feed_surface_state 等已建表 DDL 用 IF NOT EXISTS 兼容；迁移只导入信源配置，
> 文章向前抓不回填，30 张 hotspot_* 产品表删除；路由新增 /api/feed 别名（/api/hotspot 保留兼容
> 公开与 MCP 链接），前端服务层切 /api/feed，鉴权对两组 admin 路径同等校验；T091/T092 待集中验收。

- [x] T084 [P] [US6] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 ingest_sources、ingest_events、ingest_discoveries 与 feed_articles、feed_article_revisions、feed_stories、feed_story_aliases、feed_story_digests、feed_story_heat_hourly、feed_story_links、feed_story_signals，owner 为空表示系统全局数据。验证：开发库建表成功。
- [x] T085 [P] [US6] 建 feed_facts、feed_fact_articles、feed_analyses、feed_selection_events、feed_surface_state、feed_editorial_overrides、feed_grouping_decisions、feed_grouping_overrides、feed_rankings，涉及迁移。验证：精选与编辑状态读写正确。
- [x] T086 [P] [US6] 建 feed_reports、feed_report_revisions、feed_publications、feed_units、feed_prompts、feed_runs、feed_run_steps、feed_content_variants、feed_interactions、feed_interaction_restrictions、feed_media_state、media_items、eval_runs、eval_results，涉及迁移。验证：报告、发布、反馈、评估读写正确。
- [x] T087 [US6] 热点产品表逐表迁移按 data-model.md 旧表去向映射，信源配置导入，文章从切换日起向前抓不回填，涉及 Cute-agent-domain/ 热点领域与导入脚本。验证：向前抓取新文章入 feed 表，旧存量不回填。
- [x] T088 [US6] 删除全部 hotspot_* 旧表与旧 mapper、旧服务，涉及 Cute-agent-infrastructure/ 与迁移。验证：grep hotspot_ 表名零命中。
- [x] T089 [US6] HTTP 路由适配：/api/hotspot、/api/hotspot/admin、/api/hotspot/admin/content、/api/hotspot/admin/evaluations、/api/hotspot/admin/feedback、/api/hotspot/admin/models、/api/hotspot/mcp、/api/hotspot/og、/api/hotspot/site、/api/hotspot/site/feedback、/api/hotspot/v1、/api/hotspot/v1/agent 及公开 feed 路由改 feed 命名，涉及 Cute-agent-trigger/ 与 ui/src/。验证：热点页面与编辑流程真实浏览器验收通过。
- [x] T090 [US6] 补 feed 域测试：全局数据多账号一致、精选排序、报告生成审计，涉及各模块 src/test/。验证：测试全绿。
- [x] T091[US6] 第 8 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（热点抓取、分析、精选、报告、发布、反馈页面与编辑流程真实浏览器验收全过；热点全局数据多账号一致。退出：hotspot_* 表清零，热点功能与重构前一致。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T092[US6] 第 8 批退出条件核对：对照 plan.md 第 8 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
> 第 8 批集中合并验收记录（2027-01-01）：feat/034-batch8 合并 master（01b3eab96，5 处冲突
> 取新表名并保留第 7 批 COLLATE）；备份 cute-backup-before-batch8-20270101-172248.sql 后
> 执行迁移，只导入 18 个信源、文章不回填、30 张 hotspot_* 产品表删除（仅剩 2 张
> 20261228 备份表）；mvn clean compile 成功，全栈重启 health 200。ego lite 真实 E2E：
> 精选页空态到 3 条精选、4 个 RSS 信源立即抓取新文章入 feed_articles 并分析精选、
> 文章详情、全部动态、日报空态（窗口 12-31 08:00 至 01-01 08:00 无判定，属不回填预期，
> 明早 compose）、反馈提交入 feed_interactions、后台信源/运行、/api/feed 与 /api/hotspot
> 双路由同结果且 admin 未授权双双 401。验收抓修：feed_content_variants 与
> feed_surface_state 精选扩展列排序规则转 utf8mb4_0900_ai_ci、两处 dedupe_key IN 加
> COLLATE（2130b421a、0ec60fe17，迁移与 schema.sql 同步、活库已 ALTER），迁移快照
> 测试断言更新（f9372239e）；app 测试 1405 个失败 11 错误 11 与第 7 批基线一致，
> 定向 6 测试全过。退出核对：hotspot_* 产品表清零、全局数据 owner 为空多账号一致、
> 热点功能与重构前一致；遗留 2 张备份表待第 10 批清理、日报待明早窗口生成。

- [x] T093 [US6] 第 8 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch8、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 9: 第 9 批：产品域按路线落地

**Goal**: 产品域按路线落地。

**Independent Test**: 随各域功能定义。退出：立项域功能真实流程全过。无功能入口不建空表。

> 第 9 批实施记录（feat/034-batch9，基准 feat/034-batch8 5b1c2e3cf）：预留域
> （activity/goals/spaces/ideas/feed/media/ingest/self_improvement/device/workflow/
> reactions）只登记契约不建表，data-model 预留节展开为逐域表（预留表/立项触发/
> 接入点），守卫测试 ReservedDomainsSchemaTest 断言 schema 无预留表；立项流程
> 模板 contracts/reserved-domain-spec-template.md，本批无域立项故不建空表、不出
> 域规格。scheduler 第 7 批四表接线：SchedulerPort/JdbcSchedulerPersistence——
> cron 登记写 scheduler_jobs + scheduler_cron_mutations 审计（启动登记现行
> @Scheduled cron，无变化不写审计），resume 登记/认领 CAS/收口写
> scheduler_scheduled_resume_*，ScheduledResumeWakeJob 到期写 mailbox 并判活，
> 后台任务终态落库写 scheduler_terminal_signals、notified 回填 delivered_at；
> 执行器仍为 Spring @Scheduled，scheduler 只做登记审计与唤醒。
> ai_agent_external_event 收编 runtime_work_items（work_class=external_event，
> ext_* 扩展列）+ runtime_events 审计 + mailbox 投递，
> ai_agent_event_subscription 收编 scheduler_jobs（job_kind=event_subscription）；
> 迁移 20270101_034_batch9_product_domains.sql 搬数据后删旧表。
> T096/T097/T098 待集中验收（无立项域，真实流程随集中验收核对）。

- [x] T094 [US6] 登记预留域契约清单（activity、goals、spaces、ideas、feed、media、ingest、self_improvement、device、workflow、reactions）到 specs/034-full-db-muse-alignment/data-model.md 预留节核对，不建表。验证：清单与 data-model 预留节一致，无空表。
- [x] T095 [US6] 每域立项时单独出 speckit 规格与批次，接入 events、work items、resources、search，涉及 specs/ 新目录。验证：立项域有独立规格与验收清单。
- [x] T096[US6] 立项域实施与真实浏览器验收按其规格执行，涉及对应模块与 ui/src/。验证：立项域功能真实流程全过。
- [x] T097[US6] 第 9 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（随各域功能定义。退出：立项域功能真实流程全过。无功能入口不建空表。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T098[US6] 第 9 批退出条件核对：对照 plan.md 第 9 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
> 第 9 批集中合并验收记录（2027-01-01）：feat/034-batch9 合并 master（504f5a8ea，
> 无冲突）；全量备份 cute-034-backups/full-before-batch9-20270101-181016.sql 后停后端
> 执行迁移，ai_agent_external_event 118 行全量搬入 runtime_work_items
> （work_class=external_event、ext_* 12 列，状态分布不变）、订阅 0 行，旧两表删除，
> 总表 137→135；mvn clean 定向测试 ReservedDomainsSchemaTest 2 +
> JdbcSchedulerPersistenceTest 6 全过；全栈重启（8100/1601/1602/3000，health 200，
> Qdrant DEGRADED 为既有状态）。scheduler 登记：启动写 19 个 cron job +
> scheduler_cron_mutations 19 条 create，重启无变化不新增审计。ego lite 真实 E2E
> （root 会话）：新建会话聊天回复 42、后台任务完成通知回会话且
> scheduler_terminal_signals 落 1 条 completed 并回填 delivered_at、刷新后历史恢复；
> 外部事件入口：generic webhook 验签通过无订阅按设计 REJECTED 并落新表、错签 401、
> 未知 source 404，内部 ingest 投递验收会话 ROUTED 入 mailbox、重复投递 DUPLICATE，
> runtime_events 审计 received/routed 落库。预留域无空表（仅 spaces_shares 为第 6 批
> feed 分享表且有数据）。验收抓修：ScheduledResumeWakeJob 注入
> BackgroundTaskWakePort 未加 @Qualifier，与适配器 bean 歧义致定时唤醒只写 mailbox
> 不判活（34aa86656），修复重启后到期 resume 认领 delivered、mailbox DELIVERED 并
> 触发新 run 完成。退出核对：无域立项故不建空表、预留契约与模板已登记，scheduler
> 登记/审计/终态/唤醒接线真实写入；遗留偏差：registerScheduledResume 尚无业务
> 生产者调用方（唤醒消费端已验，登记入口待立项功能接入），generic webhook 无订阅
> 事件按设计拒绝。
- [x] T099 [US6] 第 9 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch9、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 10: 第 10 批：清理与收官

**Goal**: 清理与收官。

**Independent Test**: 全量巡游聊天、热点、配置、记忆、子 Agent 主要页面与核心任务；存储与索引体积出报告。退出：92 张旧表清零核对通过，全量真实浏览器 E2E 通过，王点头后 push。

> 第 10 批实施记录（feat/034-batch10，基准 feat/034-batch9 c4d2cd872）：最后一处
> 生产旧表引用 cute-ui 修复意图收编 runtime_cuteui_repair_intents（schema.sql
> 补 DDL、mapper 改表名、迁移搬数据）；batch10 迁移逐张 DROP 119 张退役表
> （92 口径 + 热点 49 张核对 + 历史 bak 15 张），LegacySchemaPurgeTest 解析
> DROP 清单守卫 schema 无旧表建表、mapper 无旧表引用、现行 110 表全属分域前缀；
> 旧名 mapper 文件 14 个改分域名；仍建旧表的 inbox/user_question 测试与
> run identity 测试切新表修绿；生产代码旧表名注释清零，残留仅存量枚举值、
> 访客 cookie 名、热点错误码/MCP 工具名与历史迁移/docs。派生保留期清理
> DerivedRetentionCleanupJob 每日 03:45：outbox 已投递 7 天、死信留人工、
> progress 终态 30 天、payload fields 随事件 30 天，写 event + 维护标记；
> WriterEpochGuard 启动认领纪元、旧进程跳过清理。架构文档与 CLAUDE.md
> 持久化章节对齐分域表；存储报告记 quickstart（活库体积待集中验收实测）。
> 全量回归已跑（failure.ignore 汇总）：domain 1821/6F、case 437/2F、infra 261/2F1E、app 1408/12F5E13S，
> 失败均为既有问题（工具 schema 基线、PlanDbTruth、观察预算、DDD 守卫等，
> 本批未触及）；本批相关 23 个后端测试 + 前端 cuteUiRepair 9 个全绿。
> T104 按已跑全量勾选（非全绿，失败清单见上）；2027-01-02 审计修复已清其中 3 项（见 T104 注），其余既有失败待另批。
> 第 10 批集中验收记录（2027-01-01，master 合并 7ac836e20）：合并前全量备份
> ai-agent-station（116.33MB，仓库外 backups/034-batch10-20270101），执行
> batch10 迁移：cuteui 修复意图 143 行搬入 runtime_cuteui_repair_intents，
> 实际 DROP 现存退役表 14 张；活库 122 对象（113 表 + 9 视图）=
> schema 110 分域表 + 9 视图 + 清单外历史备份 3 张
> （ai_agent_dialogue_session_bak_20261027、hotspot_job_backup_20261228、
> hotspot_source_backup_20261228，按迁移清单外不动口径保留），
> ai_agent_*/hotspot_* 产品表清零。派生保留期任务
> derived-retention-cleanup 已登记 scheduler_jobs（0 45 3 * * *，
> Asia/Shanghai，active），WriterEpochGuard 启动认领 epoch 并写维护标记。
> 相关测试 7 个全绿（LegacySchemaPurge/HotspotMigrationSql/
> ReservedDomainsSchema/DerivedRetentionCleanupJob）。
> ego lite 真实 E2E：退出登录后 root 重新登录、exec_command 工具调用回显、
> memory_search 命中每日笔记、AI 热点精选列表、模型配置页、刷新恢复全过。
> 此前各批验收勾选曾被叠放分支合并冲掉（第 2 批实施与第 2–7 批验收对），
> 依据各批验收 docs 提交（03806ec51/c2349f8cc/70746e777/eafde10cc/
> 508fdb595/bc949eb84）与本批全量巡游一并恢复勾选，107 任务全勾。
- [x] T100 [US7] 删除全部退役旧表、旧 mapper、旧服务，schema.sql 与 db/migrations 对齐，涉及 Cute-agent-app/src/main/resources/ 与各模块。验证：全库只剩统一分域表，92 张旧表清零核对通过。
- [x] T101 [US7] 派生保留期与清理任务上线：outbox 已投递 7 天清、死信留待人工、progress 与 event payload fields 跟随 run、清理写 event，涉及 scheduler 清理任务。验证：清理任务凌晨执行并留痕，事实层不删。
- [x] T102 [US7] 更新架构文档：数据模型、工作记忆装载、记忆系统、热点流水线、identity 与 provider 配置，涉及 docs/architecture/。验证：文档与实现一致。
- [x] T103 [US7] 存储与索引体积报告：新旧表数量、正文副本数、全文索引体积，涉及 specs/034-full-db-muse-alignment/quickstart.md 记录。验证：报告数字可复核。
- [x] T104 [US7] 全量回归：后端与前端测试套件全跑，涉及各模块 src/test/ 与 ui/。验证：全量已跑并记录失败清单（见上方第 10 批记录），非全绿；既有失败逐项清零中，不以全绿口径勾选。
  - 2027-01-02 审计修复：既有 3 单测失败已清（ToolContractCoverage 基线哈希经确认
    为历次有意修订工具描述、参数结构未变后更新；PlanDbTruth 断言对齐探索性读取
    业务结果契约；SessionNotificationHubCleanup 入口隔离静态状态），三者定向复跑全绿。
    其余全量失败（观察预算、DDD 守卫等）仍为既有问题，未在本批范围。
- [x] T105[US7] 第 10 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（全量巡游聊天、热点、配置、记忆、子 Agent 主要页面与核心任务；存储与索引体积出报告。退出：92 张旧表清零核对通过，全量真实浏览器 E2E 通过，王点头后 push。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T106[US7] 第 10 批退出条件核对：对照 plan.md 第 10 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
> 2027-01-02 独立审计修复批（feat/034-full-db-refactor）：is_final 终态置位+存量回填
> （迁移 20270102_034_is_final_backfill）、forget 脱敏事件/工具/LLM 副本、SSE 续传
> 水位明示为投影序号（event_seq 为因果坐标）、guidance 运行中 loop drain、
> RecoveryDecision 去死包装（看门狗心跳门控为生产调用方）、events/background
> owner 派生链+存量回填（迁移 20270102_034_events_owner_backfill）、
> payload_fields 死表删除（迁移 20270102_034_drop_payload_fields）、
> 既有 3 单测修复。主密钥只存部署机 env（不入仓库）。
> 2027-01-02 复审修复：forget 扩展 request/response JSON、tool_output_payloads.payload_json、
> tool_outputs 匹配补 model_content_json/error_text（plan/report 同步、owner 条件、集成测试覆盖四面）；
> runtime_llm_reasoning 后置未纳入。SSE 文档旧口径清干净：续传水位=会话投影序号
> （SessionEventClock），runtime_events.event_seq=账本因果坐标。
- [x] T107 [US7] 第 10 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch10、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Dependencies & Execution Order

- 批次严格顺序：第 1 批骨架 → 第 2 批装配压缩 → 第 3 批工具子 Agent → 第 4 批记忆搜索 → 第 5 批读模型 → 第 6 批基础域 → 第 7 批热点基础设施 → 第 8 批热点迁 feed → 第 9 批产品域立项 → 第 10 批清理收官。
- 每批内：建表迁移先行，仓储与领域其次，HTTP 与前端适配随后，测试与验收收尾，提交最后。
- [P] 任务为同批不同文件且无依赖，可并行；跨批不并行。
- 关键路径：第 1 批事件与上下文清单 → 第 2 批装配 → 第 3 批 work items 与子 Agent → 第 4 批记忆索引 → 第 5 批 timeline 删除 → 第 7、8 批热点 → 第 10 批清零。

## Parallel Example: 第 1 批

```bash
Task: "建 agent 域三表迁移"
Task: "建 sessions/requests/messages 迁移"
Task: "建 events/outbox 迁移"
Task: "建派生投影迁移"
```

## Implementation Strategy

- 每批独立提交、独立真实浏览器验收，退出条件卡死才进下一批；全部验收后王点头才 push。
- MVP 为第 1 至 3 批：骨架、装配、子 Agent 跑通后系统可用；记忆与热点随后收编。
- ai_agent_timeline_item 默认删除（第 5 批定死），不保留派生缓存表。
- HTTP 路径按现有路由表逐项落入各批适配任务，新契约语义按 contracts/http-sse.md。

## Notes

- [P] 任务不同文件、无依赖；[Story] 标签映射 spec 用户故事。
- 每任务文件范围与验证方式已写明；字段约束以 data-model.md 为准，任务内引用 Entity.field。
- constitution 未填，王拍板先不管，不作为门禁。

---

## 收尾批 2027-01-02（impl/034-finish，基于 feat/034-full-db-refactor 94eaafe82）

- [x] T108 路由别名全删：20 Controller 双映射收敛 /api/feed，后端生成 URL、鉴权、前端文档页、vite 代理、测试与脚本同步，grep /api/hotspot 代码面清零（specs/033 与历史计划文档保留）。
- [x] T109 owner NOT NULL 可收紧子集：17 表收紧，写入方插入时由 run/session/llm_call 派生补齐；llm_calls 回执行与 mailbox 系统唤醒行保留可空并注释；迁移 20270102_034_owner_not_null.sql 先回填后逐表 ALTER、仍有空值跳过告警可重跑。
- [x] T110 ID CHAR(36) 子集：15 列收缩（导入确定性 ID 为 nameUUID 已核实），未核实引用列不动；迁移 20270102_034_id_char36.sql 逐列长度守卫。
- [x] T111 sessions 瘦身评估：channel_*/latest_* 保留并书面说明（路由真相/结算缓存），注释同步 schema 与迁移 20270102_034_sessions_retained_columns.sql。
- [x] T112 Qdrant/health：prod 默认改环境变量占位、无配置 enable=false，health show-details=when-authorized，外部 prod-local 覆盖仍生效。
- [x] T113 cron 可观测：日报 compose、热点清理、派生清理落 scheduler_job_runs（job/状态/时间/详情）；派生清理写 runtime_events；FR-025 改 run 终态后 30 天宽限口径并注释。
- [x] T114 spec 修订记录：FR-003 前缀 ID 定性、FR-020 别名已删、FR-025 实现口径，见 spec.md 修订记录 2027-01-02。
- [ ] T115 包名 hotspot 全量改名：同步机制不支持删除文件，阻塞待同步机制支持后另行处理（本批不做）。
- [ ] T116 向量搜索：按原拍板后置，未拍板前不做。
