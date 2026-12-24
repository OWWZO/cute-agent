# Research: Hermes 长期记忆机制移植

## Decision 1: 用户级策展记忆，而非会话级

- **Decision**: 内置 curated/user 记忆以 **userId / visitorId** 为主身份键跨 session 共享；sessionId/requestId 仅作写入来源元数据。
- **Rationale**: Spec 澄清明确 US1 为跨会话沿用；session 级无法满足「新会话不重复说明」。
- **Alternatives considered**:
  - 仅 session 级：与 US1 冲突
  - Agent 配置级全局共享：多用户串读风险不可接受

## Decision 2: 复用 prompt_memory 表族，不复活 session_memory

- **Decision**: 用 `ai_agent_prompt_memory_stream/turn/message` + `memory_scope=curated|user` 承载策展条目；禁止 `ai_agent_session_memory` 主路径。
- **Rationale**: 项目硬约束（ledger 唯一运行主账本；session_memory 为废弃设计）；prompt_memory 已有 stream/lease/turn 模型与测试骨架可演进。
- **Alternatives considered**:
  - 新建 `ai_agent_ltm_curated_memory` 独立大表：可行但增加第二套流语义；优先演进现有 stream
  - 文件型 MEMORY.md：与 Java 多实例/多用户部署不匹配

## Decision 3: prompt_memory stream 身份键演进

- **Decision**: 为 user 级流引入 `owner_id` + `owner_type`（USER/VISITOR），`session_id` 对 curated scope 可存空或写入来源 session；唯一键改为 `(owner_type, owner_id, memory_scope, prompt_contract_id, tool_contract_id)` 或等价设计。
- **Rationale**: 现表 `uk_prompt_memory_stream_identity (session_id, memory_scope, ...)` 以 session 为主键，无法直接表达用户级共享。
- **Alternatives considered**:
  - 把 userId 编码进 `session_id` 字段：语义污染、难排查
  - 每 session 复制一份 curated：浪费且合并冲突

## Decision 4: Hermes MemoryProvider 契约 + 运行时单外部

- **Decision**: 移植 `MemoryProvider` SPI（initialize / systemPromptBlock / prefetch / syncTurn / session hooks / onMemoryWrite / tools）；`LtmManager` 编排；**运行时最多 1 个外部 Provider**；本期实现 Builtin + Holographic + OpenViking 三套代码。
- **Rationale**: Spec FR-008/009 与 Hermes 工程约束（防 tool schema 膨胀）；单里程碑需三种配置可验收。
- **Alternatives considered**:
  - 同时激活多外部：工具冲突与召回噪声
  - 只实现 Builtin：不满足 SC-010 全量

## Decision 5: 冻结 system 快照 + 动态 user 侧围栏

- **Decision**: 策展记忆进入会话开始时的 **system 侧冻结快照**（对齐现有 SessionPromptFreeze / buildStableSystemPrompt）；深度 prefetch 进入 **用户消息侧 `<memory-context>` 围栏**，并做清洗。
- **Rationale**: Hermes 核心工程点：保护 prefix cache；防止记忆被当成新用户指令。
- **Alternatives considered**:
  - 每轮改写 system：破坏 cache 且成本高
  - 无围栏拼接：提示注入风险

## Decision 6: 增强 SessionContextCompactionService，不新造压缩主路径

- **Decision**: 在现有 `applyIfNeeded` / mid-run 路径上增加 `onPreCompress` 抢救钩子与压缩后异步整理；失败不回滚 working memory 压缩结果。
- **Rationale**: Spec 澄清 + 现网 working_memory_* 已是跨轮 hydrate 主路径。
- **Alternatives considered**:
  - 独立 LtmCompactionService 并行压缩：双主路径易不一致
  - 压缩时丢弃 LTM 机会：违反 SC-004

## Decision 7: visitorId 作为无登录用户的稳定 owner 降级

- **Decision**: 优先登录 userId；否则使用 `VisitorRequestContext` / `ai_agent_visitor_identity` 的 visitorId 作为 owner_id。
- **Rationale**: 现网已有匿名访客链路；FR-025 要求不得静默串用户。
- **Alternatives considered**:
  - 无 owner 时写全局桶：串数据
  - 无 owner 禁用 LTM：可接受但体验差；优先 visitor 降级

## Decision 8: 深度 Provider 本地优先、best-effort

- **Decision**: Holographic 以本地 SQLite/MySQL 事实存储 + 检索混合实现为参考（可简化为 MySQL+FTS/Jaccard）；OpenViking 以可配置 endpoint 的分层知识适配；向量/Qdrant 可选。
- **Rationale**: 无强制云依赖；失败降级到 builtin+working memory。
- **Alternatives considered**:
  - 强依赖云 Mem0：Out of Scope
  - 深度 Provider 仅空壳：不满足 SC-010

## Decision 9: memory tool 走 Agent 工具注册，写成功后镜像

- **Decision**: 新增 `memory` 工具（add/replace/remove/batch），经 `AgentToolCollectionFactory` 注册；成功提交后 `LtmManager.notifyMemoryToolWrite` → 外部 `onMemoryWrite`。
- **Rationale**: Hermes 主动自管记忆是 US2 核心。
- **Alternatives considered**:
  - 仅后台抽取：可控性差
  - 仅管理 API：本期无 UI 管理台

## Decision 10: 后台整理与 Skills 分离

- **Decision**: Background review 只提炼陈述性偏好/事实进 curated；可复用流程导向既有 skill 机制或明确标记非策展，不把完整剧本写入有界记忆。
- **Rationale**: Hermes Memory vs Skills；SC-008 误写入控制。
- **Alternatives considered**:
  - 全部写入 curated：容量爆炸
  - 本期不做 review：可砍但 Spec P3 要求单里程碑包含

## Decision 11: 情节检索用 Ledger + 可选 FTS 工具，对齐 Hermes session_search 效果

- **Decision**: **不**把无限原文塞进 system/working memory。无限原文真相源是 Execution Ledger；按需挖历史通过 Agent 可调用的 **会话检索工具**（语义对齐 Hermes `session_search`）：对 ledger（及必要时 working_memory 投影文本）做关键词/FTS/结构化过滤，返回带 run/tool 引用的摘录窗口，再由模型决定是否深挖。
- **Rationale**: Hermes 四层里 C 层是「无限 transcript + 按需 FTS」，不是「全量进 prompt」。Reactor 已有 ledger 事实与 working_memory 热路径；补齐的是 **按需检索面**，而不是第二套记忆账本。
- **Alternatives considered**:
  - 只靠 working_memory：窗口外细节永久不可主动挖
  - 每轮全量 embed 对话：成本高且偏离 Hermes 默认 FTS 原文策略
  - 复活 message 旧表做 FTS：违反 ledger 主路径

## Decision 12: 压缩前 Memory Flush 回合（对齐 Hermes flush_min_turns）

- **Decision**: 当工作记忆即将压缩且本会话累计用户轮次 ≥ `memory.ltm.flush-min-turns`（默认 6，0=关闭）时，在真正 `applyIfNeeded` 压缩 **之前** 插入一次 **Memory Flush 机会**：向模型注入短暂 system/user 侧提示，允许其在本回合（或压缩前专用 micro-turn）调用 `memory` tool 抢救值得长期保留的内容；然后再 `onPreCompress` + 压缩。中断/skip_memory 路径不 flush。
- **Rationale**: 仅 `onPreCompress` 是后端钩子，模型未必主动写 memory；Hermes 用 flush 降低「窗口丢掉但从未策展」的风险。
- **Alternatives considered**:
  - 仅 onPreCompress 无模型回合：实现简单但抢救率低
  - 每次压缩都强制完整 Agent 循环：成本高；用 min-turns 节流

## Decision 13: Builtin 策展记忆禁止向量化（对齐 Hermes）

- **Decision**: `curated`/`user` 内置策展 **永不** 写入 Qdrant/embedding 索引；检索方式仅为「全量有界注入 system 快照」。向量/混合检索 **只允许** 外部深度 Provider（Holographic/OpenViking 等）内部使用。
- **Rationale**: Hermes 故意让 Builtin 无 embedding——小而硬、可审计、零检索噪声。给 curated 上向量会：① 偏离 Hermes；② 与「有界全量可见」重复；③ 引入召回遗漏与多租户索引成本。
- **Alternatives considered**:
  - curated 也 embed top-k：表面「更智能」，实际破坏有界全量保证与 prefix-cache 友好性
)
