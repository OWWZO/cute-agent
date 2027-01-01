# Implementation Plan: 全库数据骨架对齐 Muse 式分域重构

**Branch**: `034-full-db-muse-alignment`（直接在 master 实施，不开分支） | **Date**: 2026-12-31 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/034-full-db-muse-alignment/spec.md`；计划母本《Cute 表结构全库激进对齐 Muse 重构计划》（2026-12-31 定稿）

**Note**: 本文件由 `$speckit-plan` 流程生成。工作区原有未跟踪 plan.md 残留已覆盖重写，不作既有成果。

## Summary

cute-agent 全部 92 张旧表按 Muse 的数据拆分语义重构：Agent 一等身份、统一事件与请求因果链、正文只存一份的 canonical 表、上下文引用清单加压缩检查点、统一工作项、Markdown 为源的长期记忆加可重建索引、热点与基础域收编到统一分域。旧表不以原名和原形态保留，不原样复制 Muse 产品表，不照抄单用户假设。

技术路线：未上生产，直接改代码、开发库按新 schema 重建；不做双写、影子比对、停机切换与回滚。历史只导入记忆、配置、账号与热点信源，会话与热点存量丢弃。分 10 批推进（跳过第 0 批盘点），每批提交不 push、每批真实浏览器验收，退出条件卡死才进下一批。前端接口同步改，不保旧契约。

## Technical Context

**Language/Version**: Java 21（后端）；TypeScript + React 19（前端 ui/）；Python（cute-tool 边车）

**Primary Dependencies**: Spring Boot（spring-boot-starter-parent）、MyBatis + MyBatis-Plus（mybatis-plus-spring-boot4-starter）、MySQL Connector/J；前端 Vite + Tailwind + zustand + @microsoft/fetch-event-source（SSE）

**Storage**: MySQL 8（InnoDB、utf8mb4），全文索引用 ngram parser；用户 Home 文件系统（记忆 Markdown、文件产物本体）；数据库只登记资源不存文件字节

**Testing**: JUnit（后端单元与集成）、Vitest（前端）、真实浏览器 E2E（ego lite 开标签页、Muse 浏览器扩展接管操作）为每批退出门槛

**Target Platform**: Windows 本地开发（王电脑 master）；后续 Linux 服务器双机部署不在本计划内

**Project Type**: Web 应用（Java 后端多模块 + React 前端 + Python 边车）

**Performance Goals**: 上下文装配按 (agent_id, seq) 范围读加批量 join，禁止逐条查询；搜索只索引瘦文档集，memory_search 候选集先全文与结构化过滤；SSE 续传以会话投影序号为水位（SessionEventClock 发号、与快照 seq 同值；runtime_events.event_seq 为账本因果坐标，不承担续传），断线重连不重不漏

**Constraints**: 多用户 owner 强制隔离（服务端注入，不依赖调用方）；热点为全局数据 owner 为空表示系统；敏感字段（provider state、系统提示、推理原文、凭据）不进通用读面；主密钥只来自环境变量；预留域不建表；向量后置先全文

**Scale/Scope**: 92 张旧表全部拆分、合并、改名或退役；新表约 70 张（核心约 40、feed 与热点约 25、identity/provider/data 约 15，含派生投影）；2270 个 Java 文件中的数据层、执行链路、记忆、热点、账号与配置模块受影响；前端接口适配加新能力界面，视觉形态不动

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

`.specify/memory/constitution.md` 为未填模板。王 2026-12-31 clarify 拍板「constitution 先不管，保持未填模板，不作为本规格的约束来源」。因此本阶段无 constitution 门禁项，检查结果为通过（无约束可违反）。实施期约束来自 spec 的 FR-001~025 与 Clarifications 拍板，逐条在下方批次与 data-model 中承接。

Phase 1 设计后复检：data-model、contracts、quickstart 未引入与 spec 拍板冲突的设计；无新增复杂度需要豁免。复检通过。

## 拍板边界承接清单

以下边界全部来自 spec Clarifications，plan 逐条落实，实施不得偏离：

| 边界 | 落实位置 |
|---|---|
| 未上生产直接改代码，无双写、无影子比对、无停机切换、无回滚 | 批次设计整体；每批直接切新链路，旧链路同批删除 |
| 历史只迁记忆和配置，会话丢弃 | 第 4 批记忆导入、第 6 批配置与账号导入；旧会话链接失效提示（contracts/http-sse.md） |
| 热点只迁信源配置、向前抓不回填、全局 owner 为空为系统 | 第 7、8 批；data-model feed/ingest 域 owner 规则 |
| 预留域不建表 | data-model 预留契约节；第 9 批按功能立项逐个建 |
| 向量后置先全文 | memory_embeddings、memory_embedding_models 只建结构不接查询；memory_search 第一版全文加结构化过滤 |
| 推理长期存、隔离 | runtime_llm_reasoning；不进 search、timeline、ledger_sql、普通导出 |
| 前端不保旧契约 | contracts/http-sse.md 新契约；每批前端同步改 |
| 跳过盘点第 1 批开工 | 批次从第 1 批起；开工前只核对 master 现状 |
| 每批提交不 push | 每批一个或多个逻辑提交，全部验收后王点头再 push |
| 每批真实浏览器验收 | 每批验收清单与退出条件 |
| canvas_publish、code_interpreter 删除 | 第 3 批连 mapper、服务、前端渲染一起清 |
| session_search 删除 | 第 4 批删除工具面，不留兼容入口 |
| 记忆 Markdown 为源加 Muse 式工具组 | 第 4 批；contracts/memory-tools.md |
| 主密钥环境变量 | 第 6 批；runtime_providers 只存密钥引用 |
| 旧记忆用户层进核心、策展层进主题、保留时间 | 第 4 批导入脚本规则 |
| 核心层 40000 字符上限 | memory 域注入与下沉规则 |
| 蒸馏每日凌晨加空闲、压缩前 flush 保留 | 第 4 批 scheduler 触发与 work_class=memory_capture |
| ledger_sql 主全查子查子树 | contracts/ledger-sql.md 安全视图与范围规则 |
| 账号密码原样迁 | 第 6 批 identity 导入，BCrypt 哈希原样搬 |
| 事实长期存派生可重建、outbox 已投递 7 天 | data-model 保留期节；第 10 批清理任务 |
| constitution 先不管 | Constitution Check 节 |
| UUID 主键加 event_seq | data-model 通用约定 |
| forget 全链路清先计划确认 | contracts/memory-tools.md forget_plan/forget_confirm |
| 子 Agent 唤醒沿用审批 | 第 3 批；spawn run_no 与审批沿用规则 |

## Project Structure

### Documentation (this feature)

```text
specs/034-full-db-muse-alignment/
├── spec.md              # 规格（已定稿，clarify 十三项已回填）
├── plan.md              # 本文件（$speckit-plan 产物）
├── research.md          # Phase 0：技术决策与备选
├── data-model.md        # Phase 1：字段级数据模型
├── quickstart.md        # Phase 1：每批验收与验证指南
├── contracts/           # Phase 1：接口契约
│   ├── memory-tools.md  # 记忆工具组与 ledger_sql 工具面
│   ├── ledger-sql.md    # 受限轨迹查询安全视图契约
│   └── http-sse.md      # 前端 HTTP/SSE 新契约
├── checklists/          # 质量清单
└── tasks.md             # Phase 2（$speckit-tasks 产物，本阶段不建）
```

### Source Code (repository root)

```text
Cute-agent-types/            # 通用类型与枚举
Cute-agent-domain/           # 领域层：Agent 运行时、工具、记忆规范、热点领域逻辑
Cute-agent-infrastructure/   # 基础设施：mapper、仓储实现、投影器、搜索、文件服务对接
Cute-agent-case/             # 用例层
Cute-agent-trigger/          # 触发层：HTTP/SSE 入口、定时触发
Cute-agent-api/              # API 契约层
Cute-agent-app/              # 应用装配、schema.sql、db/migrations、配置
cute-tool/                   # Python 边车（文件服务、Deep Research、搜索抓取）
ui/                          # React 前端
specs/034-full-db-muse-alignment/  # 本规格与计划
```

**Structure Decision**: 沿用现有 DDD 多模块结构，不新建模块。改动量分布预估：infrastructure 约六成（mapper、仓储、投影、搜索），domain 约两成半（上下文装配、子 Agent 生命周期、记忆工具组、事件与工作项语义），app/trigger/api 约一成（装配、入口契约），前端约半成（接口适配与新能力界面）。每张新表字段必须有写入方、读取方与验收用例，否则不建该字段。

## 目标架构要点

1. **正文一份，引用多处**：runtime_messages、runtime_tool_calls、runtime_tool_outputs、runtime_llm_calls 为 canonical；agent_context_items 是有序引用清单；timeline、search、恢复投影为可重建派生。
2. **事件先行，派生异步**：canonical 写入与 runtime_events、context item、agent_runtime_state 同事务；timeline、search、字段投影走 runtime_outbox 异步生成，带水位线、重试、死信。
3. **压缩只记检查点**：agent_compactions 存摘要加被替代 seq 范围加保留起点，不复制 HEAD/TAIL，不保留 INVALID 代际。
4. **子 Agent 独立链**：每个 Agent 自己的 context items；继承父上下文引用父检查点与 seq 范围，不复制 transcript；唤醒同一 Agent，spawn run_no 递增，旧报告不可变，指导进 mailbox 排队合并，沿用上一轮审批。
5. **统一工作项**：runtime_work_items 承载后台任务、定时触发、投递重试、记忆捕获、模型探测、翻译执行；各业务域不自带 job、lease、retry、search、setting、audit。
6. **记忆文件为源**：Home 下 MEMORY.md 核心层加 memory/topics、people、groups、每日笔记；MySQL 六表为可重建索引；专用 memory 读写工具退役，通用文本文件工具读写，LtmPromptGuidance 铁律约束。
7. **搜索分工**：memory_search 只搜提炼结论、用户输入、Agent 最终回复；ledger_sql 只查安全视图；session_search 删除。
8. **owner 强制隔离**：每表冗余 owner_user_id 并建复合索引，服务端从登录上下文注入；热点全局数据 owner 为空表示系统；归属不明默认不可见。

## 分批实施

每批独立提交、独立真实浏览器验收；退出条件卡死才进下一批。无双写、无影子比对：每批直接切新链路并删除当批旧链路。开发库按新 schema 重建，导入脚本只保留记忆、配置、账号、热点信源四类。

### 第 1 批：身份、事件、消息、上下文清单骨架

- 建 agent_agents、runtime_requests、runtime_events、runtime_messages、agent_context_items、agent_runtime_state、runtime_outbox、runtime_derived_backlog、runtime_event_payload_fields、agent_context_item_fields、agent_context_text_segments、agent_context_item_resume_projection、runtime_writer_epoch、runtime_maintenance_markers。
- 薄 session 落地：ai_agent_dialogue_session 拆为 sessions 薄表加 agent_agents 身份，旧表删除。
- 执行链路改写新骨架：mailbox 接受提交、建 request、写 message 与 event、追加 context item；run 逻辑标识随 request 生成。
- 验收清单：新建会话发消息、触发工具调用、刷新页面内容一致；断线重连续传不重不漏；第二账号看不到第一账号会话。
- 退出条件：普通多轮对话与工具链真实流程全过；会话投影序号水位续传验证通过（event_seq 为账本因果坐标）。

### 第 2 批：上下文装配与压缩切读

- hydration 改读 context items 加 active compaction；Working Memory 三表停写并删除。
- 压缩改写 agent_compactions 检查点，停止复制 HEAD/TAIL 与 INVALID 代际；microcompact 变体落 variant_json。
- HITL resume 改按 request 与 context seq 范围装配，隔离规则不变。
- 恢复链路接 agent_context_item_resume_projection，刷新与重启秒开。
- 验收清单：长会话触发压缩后追问压缩前决定回答正确；多次压缩后无正文副本代际；压缩失败会话按原状态继续；刷新与重启后上下文一致。
- 退出条件：压缩、刷新、resume 真实流程全过；Working Memory 表与代码清零。

### 第 3 批：工具拆分、子 Agent、工作项与恢复

- ai_agent_tool_invocation 拆 runtime_tool_calls、runtime_tool_outputs、agent_subagent_spawns；四张保留的 tool_output 迁 runtime_tool_output_payloads typed payload；canvas_publish、code_interpreter 两表连 mapper、服务、前端渲染直接删除。
- 建 runtime_work_items、agent_message_mailbox、agent_ancestors、agent_subagent_progress 三张、runtime_agent_todo_snapshots、agent_recovery_owners、agent_restart_checkpoints。
- background task、session inbox、todo 迁 work items 与 mailbox；ai_agent_dialogue_run 物理表取消，排障改读 work items 与 v_ledger_run；session_state 拆分后删除。
- plan approval、user question、desktop control 合成 runtime_interactions，resume 按 kind 分发，审批期间不插话规则不变。
- 子 Agent 唤醒续跑、指导排队合并、报告 run_no 版本化、整树取消；唤醒沿用上一轮审批。
- 重启恢复按 recovery generation 与 work lease 判定，心跳在 work item。
- 验收清单：派发多步子 Agent 看进度；完成后唤醒追加指导基于原上下文继续且旧报告不变；并发两条指导排队合并；取消根任务整树停止；后台回传与重启恢复不丢不重；生图、深搜、数据分析、多模态输出渲染正常，canvas 与 code_interpreter 入口消失。
- 退出条件：子 Agent 全场景与 HITL 三种 interaction 真实流程全过；跨 owner 攻击用例全拒。

### 第 4 批：长期记忆、搜索与 ledger_sql

- 建 memory_claims、memory_entries、memory_entry_attributes、memory_metadata、memory_embedding_models、memory_embeddings（只建结构）、runtime_search_documents、agent_session_memory_capture_deadlines、runtime_summaries。
- Markdown 文件层落地：MEMORY.md 核心层 40000 字符上限、topics、people、groups、每日笔记；文件写入发事件进 outbox，投影器 upsert claim 与 entries、search documents；手动改文件监听 diff 重建变化段。
- 旧策展记忆导入：用户层进 MEMORY.md，策展层进主题文件，原条目时间保留；ai_agent_ltm_curated_entry、ai_agent_ltm_fork_execution 删除，记忆捕获并入 work tree。
- 退役专用 memory 读写工具与 session_search；上线 memory_search、memory_get、memory_explain、chat_read_messages、forget_plan、forget_confirm 工具组。
- 蒸馏每日凌晨加空闲触发，压缩前 flush 保留；捕获截止表防漏防重。
- 上线受限 ledger_sql 安全视图与攻击用例测试。
- 验收清单：记住、纠正、跨会话召回、溯源、手动改文件、过期、忘记全流程；工具结果关键词不命中；越权查询全拒；核心层超限下沉验证。
- 退出条件：记忆全流程与搜索分工用例全过；纠正后旧说法命中数为 0。

### 第 5 批：timeline、附件、widget 与浏览器任务读模型

- timeline 改 events 派生读模型，投影器独占写入；SSE 用会话投影序号续传（runtime_events.event_seq 为账本因果坐标）；ai_agent_timeline_item 删除或降为派生缓存表（二选一在 tasks 阶段按投影实现定，默认删除）。
- 建 runtime_resources、runtime_message_attachments、runtime_widgets、runtime_browser_tasks；ai_agent_artifact、file_record 合并后删除；ai_agent_kernel_browser_session 迁 browser tasks。
- chat_bindings、chat_event_transports 承接渠道表；agent_definitions、agent_capabilities、agent_volatile_context_pins 承接定义与能力表。
- 验收清单：刷新、断线重连、历史回放、子 Agent 轨迹、附件预览、widget 状态、渠道消息、浏览器任务真实流程全过。
- 退出条件：前端读面统一事件模型，视觉与交互无回退。

### 第 6 批：identity、provider、data 与精品会话收编

- 账号拆 identity_users、identity_credentials、identity_sessions、device_nodes、device_client_contexts；账号密码原样迁，BCrypt 哈希不重算；登录、吊销、设备事件进 events。
- 模型配置改 runtime_providers、runtime_provider_models、runtime_tool_servers；API Key 加密存储只存密钥引用，主密钥来自环境变量；模型探测改 work item。
- 数据问数改 data_models、data_fields、data_relations、data_metrics；sales_data 移出生产 schema 变 resource 示例数据集。
- 精品会话迁 spaces_shares、feed_units、feed_surface_state，封面改 resource 引用。
- 验收清单：登录、模型配置、MCP 工具、数据问数、精品会话分享真实流程全过；落盘无明文密钥。
- 退出条件：基础域收编完成，明文密钥数为 0。

### 第 7 批：热点基础设施抽离

- 建 scheduler_jobs、scheduler_job_runs、scheduler_cron_mutations、scheduler_scheduled_resume_registrations、scheduler_scheduled_resume_state、scheduler_terminal_signals、scheduler_delivery_targets、user_preferences、feed_budgets、runtime_derived_versions。
- 热点 job、job_run、fetch_run 迁 scheduler 与 work items；delivery、lease、receipt、attempt 迁 outbox 与 work lease；search_document、embedding 迁通用搜索；setting 迁 preferences；audit_log 迁 events；cache_version 迁派生版本；翻译执行与反馈提交状态改 work item 与 outbox。
- 验收清单：热点抓取、分析、发布、投递、重试、告警全走通用机制，任务状态在统一视图可见。
- 退出条件：热点私有基础设施表停写并删除。

### 第 8 批：热点产品表迁 feed 分域

- article、story、fact、analysis、report、selected、grouping、ranking、media、feedback、budget、selectbench 按 data-model 映射逐表迁移；信源配置导入，文章从切换日起向前抓不回填。
- 建 feed_prompts、feed_runs、feed_run_steps，生成过程可审计可复现。
- 验收清单：热点抓取、分析、精选、报告、发布、反馈页面与编辑流程真实浏览器验收全过；热点全局数据多账号可见一致。
- 退出条件：hotspot_* 表清零，热点功能与重构前一致。

### 第 9 批：产品域按路线落地

- scheduler、goals、spaces、activity、ideas、feed、media、ingest、self_improvement、device 按功能立项逐个建表并接入 events、work items、resources、search；无功能入口不建空表。
- 每域独立批次、独立验收，不与核心重构捆绑。
- 验收清单：随各域功能定义。
- 退出条件：立项域功能真实流程全过。

### 第 10 批：清理与收官

- 删除全部退役旧表、旧 mapper、旧服务；schema.sql 与 db/migrations 对齐，全库只剩统一分域表。
- 派生保留期与清理任务上线：outbox 已投递 7 天清、死信留待人工、progress 与 event payload fields 跟随 run、清理写 event 留痕。
- 更新架构文档：数据模型、工作记忆装载、记忆系统、热点流水线、identity 与 provider 配置。
- 验收清单：全量巡游聊天、热点、配置、记忆、子 Agent 主要页面与核心任务；存储与索引体积出报告。
- 退出条件：92 张旧表清零核对通过；全量真实浏览器 E2E 通过；王点头后 push。

## 风险与应对

| 风险 | 应对 |
|---|---|
| llm 拆分字段遗漏 | data-model 逐字段给去向；第 1、3 批验收含诊断字段核对 |
| run 视图多表 join 性能 | 视图索引按 owner、session、run 建复合索引；看门狗改读 work items 心跳，不走视图 |
| HITL 合一回归面大 | kind 分发加三种 interaction 各自验收用例，审批不插话规则单独验证 |
| 记忆文件与索引不一致 | content_hash 幂等、监听 diff、对账不上标待复核不自动删；core 注入直接读文件 |
| ledger_sql 越权 | 安全视图加 AST 改写加攻击用例进 CI，见 contracts/ledger-sql.md |
| 热点迁域引用遗漏 | 逐表映射清单核对，hotspot_* 清零为退出条件 |
| 批次间接口漂移 | contracts 先行，前端同批适配，每批验收卡死 |

## Complexity Tracking

无 constitution 违反项，本节不填。
