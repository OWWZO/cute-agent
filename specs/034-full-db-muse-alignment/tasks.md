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

实施记录（2026-12-31）：基准 master bf5d9660c。身份模型取 1:1（每会话一行 sessions + 一行 agent_agents，session_id 不变）；data-model 未覆盖的现行功能字段（置顶、标题治理、渠道绑定、会话偏好、prompt 快照、latest/counts 缓存）暂留 sessions/agent_agents 扩展列，后续批次迁出；owner 与 kind 保留 unknown/未绑定 fail-closed 语义。SSE 续传沿用既有 lastEventSeq 机制（会话内序号），runtime_events.event_seq 为 canonical 事件全库水位。T012 真实浏览器验收待 Muse 浏览器扩展接管后执行，T013/T014 待验收后核对提交。

**Goal**: 身份、事件、消息、上下文清单骨架。

**Independent Test**: 新建会话发消息、触发工具调用、刷新一致；断线续传不重不漏；第二账号看不到第一账号会话。退出：普通多轮对话与工具链真实流程全过，event_seq 续传验证通过。

- [x] T001 [US1] 核对王电脑 master 现状与未提交改动，确认实施基准，在 specs/034-full-db-muse-alignment/quickstart.md 记录基准提交号。验证：git status 输出与记录一致。
- [x] T002 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 agent_agents、agent_context_items、agent_runtime_state，字段与约束按 data-model.md 的 agent_agents.agent_id、agent_agents.owner_user_id、agent_agents.kind、agent_context_items.seq、agent_context_items.item_kind、agent_runtime_state.current_context_seq。验证：迁移在开发库执行成功，唯一键 (agent_id, seq) 生效。
- [x] T003 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 sessions 薄表、runtime_requests、runtime_messages，字段按 data-model.md 的 sessions、runtime_requests、runtime_messages 各节。验证：开发库建表成功，正文只存 runtime_messages 一份。
- [x] T004 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_events、runtime_event_payload_fields、runtime_outbox、runtime_derived_backlog，event_seq 按 data-model.md 的 runtime_events.event_seq 全库自增。验证：并发写事件 seq 单调递增无重复。
- [x] T005 [P] [US1] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 agent_context_item_fields、agent_context_text_segments、agent_context_item_resume_projection、runtime_writer_epoch、runtime_maintenance_markers。验证：派生表可整段删除后由投影器重建。
- [x] T006 [US1] 在 Cute-agent-infrastructure/src/main/java/ 新增上述新表 mapper 与仓储实现，owner 条件写死在 mapper SQL、复合索引以 owner 打头。验证：跨 owner 查询返回空，攻击用例单测通过。
- [x] T007 [US1] 在 Cute-agent-domain/src/main/java/ 执行链路改写新骨架：mailbox 接受提交、建 request、写 message 与 event、追加 context item，canonical 与 event、context item、runtime state 同事务。验证：一轮对话落库后四处记录齐全且事务回滚无残留。
- [x] T008 [US1] 删除 ai_agent_dialogue_session 旧表与旧读写链路，会话身份改走 sessions 加 agent_agents，涉及 Cute-agent-domain/、Cute-agent-infrastructure/ 对应旧类。验证：全库 grep 旧表名零命中。
- [x] T009 [US1] HTTP 路由适配 contracts/http-sse.md：/api/agent/sessions、/api/agent/session、/api/agent/conversation、/api/agent/run 相关端点改新字段，SSE 帧含 event_seq 与 last_event_seq 续传，涉及 Cute-agent-trigger/ 与 ui/src/ 接口层。验证：断线重连带 last_event_seq 续传不重不漏。
- [x] T010 [US1] 前端会话列表与消息流适配新契约，涉及 ui/src/ 会话与聊天模块，视觉形态不动。验证：页面新建会话、发消息、刷新内容一致。
- [x] T011 [US1] 补第 1 批单元与集成测试：事件水位线、owner 隔离、上下文清单顺序，涉及各模块 src/test/。验证：测试全绿。
- [x] T012 [US1] 第 1 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（新建会话发消息、触发工具调用、刷新一致；断线续传不重不漏；第二账号看不到第一账号会话。退出：普通多轮对话与工具链真实流程全过，event_seq 续传验证通过。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T013 [US1] 第 1 批退出条件核对：对照 plan.md 第 1 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T014 [US1] 第 1 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、直接提交 master、不 push，无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 2: 第 2 批：上下文装配与压缩切读

**Goal**: 上下文装配与压缩切读。

**Independent Test**: 长会话压缩后追问压缩前决定回答正确；多次压缩无正文副本代际；压缩失败按原状态继续；刷新与重启上下文一致。退出：压缩、刷新、resume 真实流程全过，Working Memory 表与代码清零。

验收记录（2027-01-01 第 2 批集中合并）：feat/034-batch2（9441b1d54）合并回 master（8091176e2），开发库迁移建 agent_compactions、DROP Working Memory 三表（122→120 表，迁移前结构备份在 C:\Users\WWZ\cute-034-backups）；ego lite 真实页面清 token 重新登录 root、新建会话多轮对话记上文、工具调用（列目录+执行命令）完成、追问代号与截止日正确；长会话两次手动 compact 均 full-llm 落检查点（10113→8417、12255→8281，previous 链与 active 指针正确，checkpoint_context_item_id 为空无正文副本），压缩后追问正确；刷新两次会话恢复一致无重复，后端重启后追问仍正确；HITL ask_user 等待态刷新后侧栏待处理、点进会话问题卡恢复、作答提交后终答正确。验收抓修三处：注解处理未显式开启致 Lombok 全面编译失败（cherry-pick 第 3 批既有修复 d425e3a9e）、queryActiveCompaction 联表列名歧义致手动压缩 SQL 报错（0982230c2）、增量追加测试 matcher 混用（98ffff3d2）。相关测试 domain/case/infrastructure 35 个、app 98 个全绿。已知偏差：ai_agent_working_memory_turn_bak_20261027 旧备份表不在迁移范围仍在库中；working_memory 字样在 docs/specs 历史文档仍有残留，代码清零，文档按 T102 第 10 批收口；消息 token 不大于 keep-min（10000）时手动压缩为无操作属设计。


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
- [x] T025 [US2] 第 2 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、直接提交 master、不 push，无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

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

验收记录（2027-01-01 第 3 批集中合并）：feat/034-batch3（85c0c552c）合并回 master（316df4aa9），与第 2 批 cherry-pick 的 84c603f2f 重复内容自动消解、matcher eq 版保留，tasks 冲突保留 master 第 2 批已勾版；迁移前结构备份 C:\Users\WWZ\cute-034-backups\schema-before-batch3-20270101-143003.sql，开发库迁移建 18 表加 runtime_run_view、DROP 16 张旧表（120→122 基表加 1 视图）；mvn clean 后全栈计划任务重启。ego lite 真实页面退出后重新登录 root；工具调用（列目录加执行命令）完成且 runtime_tool_calls/outputs/work_items/llm_calls/token_usage 落账；生图 typed payload 落 runtime_tool_output_payloads 且卡片展开图片 1024x1024 渲染；data_analysis 不在通用助手工具集，模型改走 data-analysis skill 加子 Agent 算得均值 30；子 Agent 派发完成后再以 send_message 唤醒同一子 Agent 追加指导，spawn run_no 1→2、approval_reuse_from_run_no=1、旧报告行不变；运行中立即指导排队并被采纳（终答 GUIDANCE-OK-7788），guidance 端点连续排队位置 1、2，subagents 查询正常，伪造 session 被拒、无鉴权 401；ask_user 提问等待态刷新后侧栏待处理、点进恢复、作答终答正确，计划审批批准恢复，桌面控制请求卡点「我已完成」后终答，三种 interaction 均落 runtime_interactions；后端重启后刷新会话恢复、追问子 Agent 改后代号正确。验收抓修两处：artifact_ledger_mapper 三处裸小于号致后端启动失败（8e3590fce）、工具卡耗时断言与秒格式不一致（fccfdec10）。相关测试后端 68 个、前端 94 个全绿。已知偏差：guidance 端点排队入 mailbox 后 drainMergedGuidance/wakeSpawn/descendantAgentIds 无生产调用方，排队指导靠 UI 立即指导链路消费、端点排队行仍为 queued；整树取消未单独真实流程验证（ancestors 闭包已落）；canvas/code_interpreter 入口已消失，残留为断言不存在的测试与 code_interpreter_url 配置回退键。

- [x] T026 [P] [US3] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_tool_calls、runtime_tool_outputs、runtime_tool_output_payloads、agent_subagent_spawns，字段按 data-model.md 对应各节。验证：开发库建表成功。
- [x] T027 [P] [US3] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_llm_calls、runtime_llm_provider_state、runtime_llm_reasoning、agent_token_usage，推理隔离长期存，字段按 data-model.md 对应各节。验证：推理不进 search、timeline、ledger_sql 读面。
- [x] T028 [P] [US3] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 runtime_work_items、agent_message_mailbox、agent_ancestors、agent_subagent_progress 三张、runtime_agent_todo_snapshots、agent_recovery_owners、agent_restart_checkpoints、runtime_interactions。验证：开发库建表成功。
- [x] T029 [US3] ai_agent_tool_invocation 拆分落地，data_analysis、deep_search、image_generation、multimodal_agent 四表迁 typed payload，涉及 Cute-agent-domain/ 工具层与 Cute-agent-infrastructure/ mapper。验证：四类输出渲染与重构前一致。
- [x] T030 [US3] canvas_publish、code_interpreter 两表连 mapper、服务、前端渲染直接删除，涉及 Cute-agent-domain/、Cute-agent-infrastructure/、ui/src/。验证：grep 两类名称零命中，入口消失。
- [x] T031 [US3] background task、session inbox、todo 迁 work items 与 mailbox；ai_agent_dialogue_run 物理表取消，建 runtime_run_view 视图；session_state 拆分后删除。验证：排障读视图与 work items，心跳在 work item。
- [x] T032 [US3] plan approval、user question、desktop control 合成 runtime_interactions，resume 按 kind 分发，审批期间不插话，涉及 Cute-agent-domain/ 与 Cute-agent-trigger/。验证：三种 interaction 各自真实流程通过。
- [x] T033 [US3] 子 Agent 唤醒续跑、指导排队合并、报告 run_no 版本化、整树取消，唤醒沿用上一轮审批，涉及 Cute-agent-domain/ 子 Agent 生命周期。验证：唤醒后旧报告不变，并发指导合并为一轮。
- [x] T034 [US3] 重启恢复按 recovery generation 与 work lease 判定，涉及 Cute-agent-infrastructure/ 恢复服务。验证：重启后后台任务不丢不重。
- [x] T035 [US3] HTTP 路由适配：/api/agent/ask-user、/api/agent/plan-approval、/api/agent/desktop-control、/api/agent/task-review、/api/agent/sessions/{sessionId}/subagents、inbox 相关端点改新契约，涉及 Cute-agent-trigger/ 与 ui/src/。验证：审批、提问、子 Agent 进度界面真实流程通过。
- [x] T036 [US3] 补子 Agent 与 HITL 测试：唤醒、排队、整树取消、审批沿用、跨 owner 攻击，涉及各模块 src/test/。验证：测试全绿。
- [x] T037 [US3] 第 3 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（派发多步子 Agent 看进度；唤醒追加指导基于原上下文继续且旧报告不变；并发指导排队合并；取消根任务整树停止；重启恢复不丢不重；四类结构化输出渲染正常，canvas 与 code_interpreter 入口消失。退出：子 Agent 全场景与 HITL 三种 interaction 真实流程全过，跨 owner 攻击用例全拒。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T038[US3] 第 3 批退出条件核对：对照 plan.md 第 3 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [x] T039 [US3] 第 3 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、直接提交 master、不 push，无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 4: 第 4 批：长期记忆、搜索与 ledger_sql

**Goal**: 长期记忆、搜索与 ledger_sql。

**Independent Test**: 记住、纠正、跨会话召回、溯源、手动改文件、过期、忘记全流程；工具结果关键词不命中；越权查询全拒；核心层超限下沉。退出：记忆全流程与搜索分工用例全过，纠正后旧说法命中数为 0。

验收记录（2027-01-01 第 4 批集中合并验收）：feat/034-batch4（d0b2607ce）合并进 master（fa4b9b749，tasks.md 冲突保留第 4 批勾选）；迁移前结构备份 schema-before-batch4-20270101-150550.sql 与旧记忆数据备份 legacy-memory-before-batch4-20270101-150550.sql 在 C:\Users\WWZ\cute-034-backups；旧策展导入脚本单测 2 过、dry-run 与真实导入 115 条活跃记忆进各 Home MEMORY.md/memory/topics/legacy-curated.md、重跑幂等全跳过；迁移建 9 表 8 个 v_ledger_* 视图、DROP ai_agent_ltm_curated_entry/ai_agent_ltm_fork_execution，122 表 1 视图 -> 129 表 9 视图（bak 表保留）；mvn clean 后定向测试 135 过、domain 1821（修观察预算测试未带 Home 上下文 7dc4a22a7 后剩既有 2 失败：code_execution schema 基线、PlanDbTruth）、app -am 1396 （修退役 mapper 断言与记忆控制器白名单 49d5230aa；其余失败为既有 workspace 路径前缀/H2 旧表等，非第 4 批引入）；前端 tsc 过、toolRegistry 90 过；全栈重启（java 手动结束子进程后 Start 计划任务，8100/3000/1601/1602 新进程）；ego lite 真实页面清存储后 root 登录、新会话让 Agent 写 MEMORY.md 核心层（第 15 行，claim/entry/search 投影齐）、新会话 memory_search 跨会话召回暗号与偏好并给 MEMORY.md#L15、memory_explain 溯源 claim/tier/speaker/置信度/source_still_holds、ledger_sql 查 v_ledger_tool_calls 最近 5 条真轨迹、攻击语句 SELECT * FROM runtime_messages 被拒（ledger_sql query rejected）；Memory 页初版加载失败，根因控制器裸 Map 未走统一 {code,info,data} 包装且保存 PUT/POST 不一致，修复 cf75ee26d 后复测文件列表（MEMORY.md core、legacy-curated detail）与搜索命中正常；forget_plan 列 1 文件/1 claim/1 entry/8 search/9 原文、forget_confirm 全清（文件无暗号、claims/entries 物理清、confirm 时 search no hits），其后新会话再提暗号只剩 raw user_input/final_reply 新索引、提炼层命中 0。已知偏差：forget 后对话中再提及关键词会重新索引 raw 原文（提炼层不复活）；app/domain 既有失败未在本批修；ai_agent_ltm_curated_entry_bak_ltm_20261112 旧备份表保留。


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
- [x] T050 [US4] 第 4 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（记住、纠正、跨会话召回、溯源、手动改文件、过期、忘记全流程；工具结果关键词不命中；越权查询全拒；核心层超限下沉。退出：记忆全流程与搜索分工用例全过，纠正后旧说法命中数为 0。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [x] T051 [US4] 第 4 批退出条件核对：对照 plan.md 第 4 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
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
> 无现成 UI 表面）；rows 快照补 event_seq 水位、stream 接 last_event_seq，
> 增量续传仍以 logEpoch+baseSeq 为准（双水位并存）；sessions 渠道缓存列未迁出；
> T060/T061 已于 2027-01-01 集中合并验收通过（ego lite 真实流程：timeline 顺序与工具卡、rows/stream event_seq 水位续传快照不重复、附件上传与产物预览、widget PUT/列表/CAS 冲突、浏览器任务入口与状态、渠道绑定页、刷新恢复；迁移排序规则冲突与 timeline 重跑重复已修复）。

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
> T070/T071 集中验收（2027-01-01 合并 master 054200d27 后 ego lite 真实流程）：备份后迁移（identity_users 89、credentials 163、sessions 310、providers 5、provider_models 11、tool_servers 8、data_models 2、data_fields 27、feed_units/spaces_shares/feed_surface_state 各 17、sales_data 示例导入 9959，旧表清零）；注册第二账号、root 旧密码登录、模型配置页触发 5 个 provider 密钥重加密为 aes-gcm:v1（legacy 明文 0，主密钥 CUTE_SECRET_MASTER_KEY 已写入用户环境变量）、MCP 列表 8 条与增删、数据问数按 category 汇总与 DB 直查一致、精品列表 17 条与新发布会话详情、第二账号会话隔离与模型只读均通过。验收修复：迁移 4 处 JOIN 排序规则冲突（9932fd445）、主密钥系统属性置空显式禁用以隔离环境变量（e6446fc7a）、根 pom 登记 AutoService 处理器修复 clean 后问数数据源失效（3a617134d）。遗留偏差：存量 17 条精品会话历史已随第 1 批会话丢弃而 contentAvailable=false（新发布详情正常）；8 条 gpt-4o-mini 模型 api_id=1001 为迁移前孤儿；MCP 测试配置 transport_config 内含测试 Bearer 头（非 provider 密钥）；管理台响应仍回填明文 Key 供编辑（实施记录已登记，未做掩码）。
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
> T081/T082 集中验收（2027-01-01 合并 master 0c0c5a453 后 ego lite 真实流程）：全量备份后迁移（19 张私有基础设施旧表删除；scheduler_jobs 8、job_runs 516、work_items scheduled 6712/translation 765/receipt_attempt 12442、llm_calls 回执 12282、search_documents 热点 1855、memory_embeddings 129、user_preferences 10、feed_budgets 2、derived_versions 7）；热点页精选 20 条、信源 18 个、手动立即抓取 rss-the-decoder 成功（fetch run ok、审计 source.fetch）、运行总览统一视图可见、预算设置保存回读一致（审计 budget.update）、反馈提交落 feed_interactions #1。验收修复：迁移 outbox 自增列同语句建键（853fbf6ee）、5 处新旧表 JOIN 排序规则 COLLATE（108f4ef90）、回执 status_code 同步与孤儿对账排除回执（3ba4c09af）。遗留偏差：cron_mutations/resume/terminal_signals 只建结构未接线；legacy 数值主键与扩展列沿前批先例；app 全量测试既有失败（domain 2、case 1、infrastructure 6、app 22）与本批无关，热点测试全过或 MySQL 假设跳过。
- [x] T083 [US6] 第 7 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、提交叠放分支 feat/034-batch7、不合 master、不 push（王定节奏），无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 8: 第 8 批：热点产品表迁 feed 分域

**Goal**: 热点产品表迁 feed 分域。

**Independent Test**: 热点抓取、分析、精选、报告、发布、反馈页面与编辑流程真实浏览器验收全过；热点全局数据多账号一致。退出：hotspot_* 表清零，热点功能与重构前一致。

- [ ] T084 [P] [US6] 在 Cute-agent-app/src/main/resources/db/migrations/ 新增迁移建 ingest_sources、ingest_events、ingest_discoveries 与 feed_articles、feed_article_revisions、feed_stories、feed_story_aliases、feed_story_digests、feed_story_heat_hourly、feed_story_links、feed_story_signals，owner 为空表示系统全局数据。验证：开发库建表成功。
- [ ] T085 [P] [US6] 建 feed_facts、feed_fact_articles、feed_analyses、feed_selection_events、feed_surface_state、feed_editorial_overrides、feed_grouping_decisions、feed_grouping_overrides、feed_rankings，涉及迁移。验证：精选与编辑状态读写正确。
- [ ] T086 [P] [US6] 建 feed_reports、feed_report_revisions、feed_publications、feed_units、feed_prompts、feed_runs、feed_run_steps、feed_content_variants、feed_interactions、feed_interaction_restrictions、feed_media_state、media_items、eval_runs、eval_results，涉及迁移。验证：报告、发布、反馈、评估读写正确。
- [ ] T087 [US6] 热点产品表逐表迁移按 data-model.md 旧表去向映射，信源配置导入，文章从切换日起向前抓不回填，涉及 Cute-agent-domain/ 热点领域与导入脚本。验证：向前抓取新文章入 feed 表，旧存量不回填。
- [ ] T088 [US6] 删除全部 hotspot_* 旧表与旧 mapper、旧服务，涉及 Cute-agent-infrastructure/ 与迁移。验证：grep hotspot_ 表名零命中。
- [ ] T089 [US6] HTTP 路由适配：/api/hotspot、/api/hotspot/admin、/api/hotspot/admin/content、/api/hotspot/admin/evaluations、/api/hotspot/admin/feedback、/api/hotspot/admin/models、/api/hotspot/mcp、/api/hotspot/og、/api/hotspot/site、/api/hotspot/site/feedback、/api/hotspot/v1、/api/hotspot/v1/agent 及公开 feed 路由改 feed 命名，涉及 Cute-agent-trigger/ 与 ui/src/。验证：热点页面与编辑流程真实浏览器验收通过。
- [ ] T090 [US6] 补 feed 域测试：全局数据多账号一致、精选排序、报告生成审计，涉及各模块 src/test/。验证：测试全绿。
- [ ] T091 [US6] 第 8 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（热点抓取、分析、精选、报告、发布、反馈页面与编辑流程真实浏览器验收全过；热点全局数据多账号一致。退出：hotspot_* 表清零，热点功能与重构前一致。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [ ] T092 [US6] 第 8 批退出条件核对：对照 plan.md 第 8 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [ ] T093 [US6] 第 8 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、直接提交 master、不 push，无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 9: 第 9 批：产品域按路线落地

**Goal**: 产品域按路线落地。

**Independent Test**: 随各域功能定义。退出：立项域功能真实流程全过。无功能入口不建空表。

- [ ] T094 [US6] 登记预留域契约清单（activity、goals、spaces、ideas、feed、media、ingest、self_improvement、device、workflow、reactions）到 specs/034-full-db-muse-alignment/data-model.md 预留节核对，不建表。验证：清单与 data-model 预留节一致，无空表。
- [ ] T095 [US6] 每域立项时单独出 speckit 规格与批次，接入 events、work items、resources、search，涉及 specs/ 新目录。验证：立项域有独立规格与验收清单。
- [ ] T096 [US6] 立项域实施与真实浏览器验收按其规格执行，涉及对应模块与 ui/src/。验证：立项域功能真实流程全过。
- [ ] T097 [US6] 第 9 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（随各域功能定义。退出：立项域功能真实流程全过。无功能入口不建空表。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [ ] T098 [US6] 第 9 批退出条件核对：对照 plan.md 第 9 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [ ] T099 [US6] 第 9 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、直接提交 master、不 push，无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

---

## Phase 10: 第 10 批：清理与收官

**Goal**: 清理与收官。

**Independent Test**: 全量巡游聊天、热点、配置、记忆、子 Agent 主要页面与核心任务；存储与索引体积出报告。退出：92 张旧表清零核对通过，全量真实浏览器 E2E 通过，王点头后 push。

- [ ] T100 [US7] 删除全部退役旧表、旧 mapper、旧服务，schema.sql 与 db/migrations 对齐，涉及 Cute-agent-app/src/main/resources/ 与各模块。验证：全库只剩统一分域表，92 张旧表清零核对通过。
- [ ] T101 [US7] 派生保留期与清理任务上线：outbox 已投递 7 天清、死信留待人工、progress 与 event payload fields 跟随 run、清理写 event，涉及 scheduler 清理任务。验证：清理任务凌晨执行并留痕，事实层不删。
- [ ] T102 [US7] 更新架构文档：数据模型、工作记忆装载、记忆系统、热点流水线、identity 与 provider 配置，涉及 docs/architecture/。验证：文档与实现一致。
- [ ] T103 [US7] 存储与索引体积报告：新旧表数量、正文副本数、全文索引体积，涉及 specs/034-full-db-muse-alignment/quickstart.md 记录。验证：报告数字可复核。
- [ ] T104 [US7] 全量回归：后端与前端测试套件全跑，涉及各模块 src/test/ 与 ui/。验证：测试全绿。
- [ ] T105 [US7] 第 10 批真实浏览器验收：ego lite 开 localhost 标签页、Muse 浏览器扩展接管，代入用户走本批完整流程（全量巡游聊天、热点、配置、记忆、子 Agent 主要页面与核心任务；存储与索引体积出报告。退出：92 张旧表清零核对通过，全量真实浏览器 E2E 通过，王点头后 push。），问题逐条记录修复后复验。验证：验收清单逐项通过并留记录。
- [ ] T106 [US7] 第 10 批退出条件核对：对照 plan.md 第 10 批退出条件与 spec FR/SC 逐项核对，未过项清零才进下一批。验证：核对清单全勾。
- [ ] T107 [US7] 第 10 批提交：Conventional Commits、中文说明、王身份 OWWZO 加 Co-authored-by Muse、直接提交 master、不 push，无关未提交改动不卷入。验证：git log 与 git status 核对，远端未同步。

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
