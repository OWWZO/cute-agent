# Research: 全库数据骨架对齐 Muse 式分域重构

Phase 0 产物。Technical Context 无 NEEDS CLARIFICATION 残留：全部未知项已由 spec Clarifications 拍板或由现有代码现状核实（master 492a2bc04，schema.sql 92 张表）。本文记录关键技术决策、理由与备选。

## 决策 1：直接改代码重建开发库，不做双写与回填

- Decision: 未上生产，每批直接切新链路并删除当批旧链路；开发库按新 schema 重建，只保留记忆、配置、账号、热点信源导入脚本。
- Rationale: 双写、影子比对、回填是为保历史数据设计的；历史会话与热点存量已拍板丢弃，这套成本是纯负担。
- Alternatives considered: 双写渐进切读（成本高、无收益）；新库并行旧库只读（保留旧读路径违背终局单链路）。

## 决策 2：正文 canonical 加 context 引用清单，替代 Working Memory 正文投影

- Decision: runtime_messages、runtime_tool_calls、runtime_tool_outputs 为正文真相源；agent_context_items 有序引用清单决定装配；压缩只记 agent_compactions 检查点（摘要加被替代 seq 范围）。
- Rationale: 当前账本、READY 投影、INVALID 代际、全文索引多份正文复制，存储与索引膨胀、上下文错位。引用清单使刷新、断线、重启按同一条链重建。
- Alternatives considered: 保留 Working Memory 只瘦身索引（正文复制仍在）；事件溯源全量重放装配（装配成本随历史线性增长，清单加检查点更直接）。

## 决策 3：UUID 主键加 event_seq 全库自增因果坐标（2027-01-02 修订口径）

- Decision: 实体主键 CHAR(36) UUID；runtime_events.event_seq BIGINT AUTO_INCREMENT 为跨入口账本因果坐标（排序与归属追溯）；SSE 续传水位为会话投影序号（SessionEventClock 发号、与快照 seq 同值），两套坐标不得混用；context item 以 (agent_id, seq) 唯一。
- Rationale: UUID 不暴露数据量、跨表引用不撞；event_seq 单独承担全局因果顺序，续传只需会话内单调的投影序号，各干各的。照 Muse 形态。（原决策误写 event_seq 为 SSE 续传坐标，实现一直为投影序号续传，复审修订。）
- Alternatives considered: 全自增数字 ID（暴露量级、合并数据易撞）；雪花 ID（引入时钟与节点配置，单机部署过度设计）。

## 决策 4：owner 冗余列加复合索引，热点 owner 为空为系统

- Decision: 每张业务表冗余 owner_user_id VARCHAR(64)（与现有 user_id 形态一致），复合索引以 owner 打头；查询入口从登录上下文注入 owner，不接受模型传参；热点全局表 owner 为空表示系统数据；归属不明默认不可见。
- Rationale: 提示词要求加 user_id 不是隔离；冗余列加索引使隔离可由服务端机制与攻击用例验证。
- Alternatives considered: 只靠 join session 表判归属（查询复杂、易漏）；行级安全策略（MySQL 无原生 RLS）。

## 决策 5：派生投影走 outbox，事实与派生同事务边界分明

- Decision: canonical 写入与 event、context item、runtime state 同事务；timeline、search、字段投影、恢复投影走 runtime_outbox 异步，runtime_derived_backlog 记重试、死信与水位线。
- Rationale: 同步投影拖慢 ReAct 循环；异步派生可重试、可重建，落后可接受且可观测。
- Alternatives considered: 全部同步写（写路径过长）；定时全量重建（新鲜度差）。

## 决策 6：记忆 Markdown 为源，MySQL 六表为可重建索引

- Decision: Home 下 MEMORY.md 核心层（40000 字符上限）加 topics、people、groups、每日笔记；memory_claims、memory_entries、memory_entry_attributes、memory_metadata、memory_embedding_models、memory_embeddings 为派生索引；专用 memory 读写工具退役，通用文本文件工具读写；同步靠文件事件加 outbox 投影，content_hash 幂等。
- Rationale: 文件给人看和改，数据库给机器查；rg 字面搜索分不清新旧、无溯源、搜不到对话原文。工作区已按用户严格隔离，通用文件工具不会串写，无需专用工具护栏。
- Alternatives considered: 保留 memory 工具作文件后端薄封装（多一层与 Muse 形态不符，王已否决）；只存表不存文件（用户看不见改不了，纠正覆盖历史）。

## 决策 7：搜索瘦索引只含提炼结论、用户输入、最终回复；向量后置

- Decision: runtime_search_documents 一行一文档，只对 search_text 建 ngram 全文索引；工具结果、中间消息、系统提示、压缩摘要不进；memory_embeddings 只建结构，第一版 memory_search 全文加结构化过滤。
- Rationale: 当前对全部 Working Memory 消息建 ngram 索引，体积大召回脏。全文加 claim 状态过滤覆盖大部分召回，向量是锦上添花，不阻塞主线。
- Alternatives considered: 应用层余弦向量第一版就上（供应商 embedding 接口未核实）；外部向量库 Qdrant（量级未到，部署成本先行）。

## 决策 8：ledger_sql 安全视图加 AST 改写，不暴露原表

- Decision: Agent 只能查服务端锁定的安全视图；owner 由登录上下文绑定；SQL AST 解析只允许 SELECT、白名单表列、有限 JOIN，拒绝子查询绕过、UNION、系统表、危险函数、多语句；行数、超时、扫描量上限；敏感列不进视图；主 Agent 查全用户，子 Agent 只查子树；每次落审计，错误信息模糊化。
- Rationale: cute 多用户不能照抄 Muse 单用户只读诊断；自由 SQL 直查生产表等于把隔离交给模型自觉。
- Alternatives considered: 复用现有 run_sql 业务问数工具（面向业务数据，不适合系统轨迹）；固定参数化查询接口（排障灵活性不足）。

## 决策 9：子 Agent 身份与 run 拆分，唤醒复用上下文

- Decision: agent_agents 子行长期存在，agent_subagent_spawns 以 run_no 编号每轮，旧报告不可变；追加指导进 agent_message_mailbox 排队合并；唤醒沿用上一轮审批；agent_ancestors 闭包支持整树查询与取消。
- Rationale: 完成即退场只能新派，旧探索过程丢失；唤醒、排队、版本化都有现成机制基础，不是原理障碍。
- Alternatives considered: 完成即终态新派加简报传递（上下文丢失，王已否决）。

## 决策 10：LLM 调用拆四表，推理隔离长期存

- Decision: runtime_llm_calls 存调用事实与诊断，runtime_llm_provider_state 存供应商状态（敏感），agent_token_usage 存用量，runtime_llm_reasoning 隔离存推理原文长期保留；响应正文只存 runtime_messages。
- Rationale: cute 现有 llm_invocation 诊断粒度强于 Muse，拆分是保能力分存放，不是砍能力；推理排障偶尔有用，长期存但不进通用读面。
- Alternatives considered: 学 Muse 不设 LLM 调用表（诊断降级）；推理 7 天自动删（王拍板长期存）。

## 决策 11：密钥引用加环境变量主密钥

- Decision: runtime_providers 只存密钥引用，密钥密文加密存储，主密钥来自环境变量，不进数据库、仓库与配置文件明文。
- Rationale: 没上生产、单机部署，环境变量最简单；明文 API Key 是已确认的安全欠账。
- Alternatives considered: 独立密钥文件（多一个文件管理面）；外部密钥服务（过度设计）。

## 决策 12：热点产品语义保留，基础设施收编

- Decision: article、story、fact、report、selected、editorial 等产品事实迁 feed 分域保留语义；job、lease、delivery、search、setting、audit 并入 scheduler、outbox、通用搜索、preferences、events；信源配置导入，文章向前抓不回填。
- Rationale: 热点编辑流水线是产品事实，压成通用表丢语义；重复基础设施才是真收益。改名收益在形态统一，王已选全库激进版。
- Alternatives considered: 热点原名保留只抽基础设施（王已否决，选全库激进版）。

## 决策 13：前端契约同步改，SSE 以会话投影序号续传（2027-01-02 修订口径）

- Decision: 不保旧契约、不做兼容层；SSE 断线续传坐标为会话投影序号（SessionEventClock 发号、帧字段 event_seq 与快照 seq 同值）；runtime_events.event_seq 是账本因果坐标，不承担续传；视觉与交互形态不动。
- Rationale: 没上生产无外部调用方，兼容层是长期负担；投影序号与快照同值、会话内单调，断线带 last_event_seq（投影序号）即可不重不漏；账本 event_seq 跨会话跳号、投影折叠后帧序号与之不等，不适合做续传坐标。（原决策误写续传改 event_seq，复审修订。）
- Alternatives considered: 保持旧接口后端映射（兼容转换长期维护）。

## 决策 14：保留期分层

- Decision: 事实层长期存不自动删；派生层可重建，outbox 已投递保留 7 天、死信留待人工，progress 与 event payload fields 跟随 run；清理走 scheduler 每日凌晨并写 event。
- Rationale: 自动删事实风险远大于存储成本；派生副本清理零风险。
- Alternatives considered: 全部长期存（派生表无限涨）；轨迹 90 天过期（排障与溯源受损）。

## 现状核实记录

- 基准：王电脑 master 492a2bc04（spec 定稿提交），未用本机旧克隆。
- schema.sql 共 92 张表，与 spec 口径一致；InnoDB、utf8mb4。
- Java 21、Spring Boot、MyBatis 加 MyBatis-Plus、MySQL；前端 React 19、Vite、zustand、fetch-event-source。
- constitution 为未填模板，按拍板不作为约束。
- 无 .specify/extensions.yml，无 before/after plan hooks。
