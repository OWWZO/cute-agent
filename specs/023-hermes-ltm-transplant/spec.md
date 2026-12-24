# Feature Specification: Hermes 长期记忆机制移植

**Feature Branch**: `023-hermes-ltm-transplant`  
**Created**: 2026-08-03  
**Status**: Draft  
**Input**: User description: "参考 Hermes 的长期记忆设计，尽可能完整移植到 Reactor-agent。内置策展记忆走 `ai_agent_prompt_memory_stream`（`memory_scope=curated`）；外部 Provider 复用 Hermes 插件契约并落地内置 + Holographic + OpenViking；压缩策略用 Hermes context_compressor 思路增强现有 `SessionContextCompactionService`。废弃 `ai_agent_session_memory`，不接回主路径。"

## Existing System Context *(mandatory for brownfield features)*

- **Affected Modules**: `Reactor-agent-domain`（`memory` 子域为主）、`Reactor-agent-infrastructure`（DAO/仓储落地）、`Reactor-agent-app`（装配、schema、测试）、`Reactor-agent-case`（执行编排中的会话生命周期钩子，最小接入）
- **Existing Capabilities to Reuse**:
  - Execution Ledger 主路径（会话/run/工具/产物事实）
  - `SessionWorkingMemoryService` + `ai_agent_working_memory_*`（跨轮工作记忆 hydrate/persist）
  - `SessionContextCompactionService`（工作记忆超阈值压缩入口）
  - 既有 `ai_agent_prompt_memory_stream / turn / message` 流式记忆表与相关测试骨架
  - Agent 运行时工具注册、系统提示词装配、会话边界（new/reset/resume 类路径）
  - 可选向量能力（Qdrant / embedding，best-effort，不作为内置必选项）
- **Out of Scope**:
  - 不改 `ui/`、`reactor-tool/`、`reactor-client/`
  - 不把旧 `ai_agent_session_memory` / transcript 四表接回主路径
  - 不把旧 `ai_agent_message*` 接回主路径
  - 不在本期接入 Honcho / Mem0 / Supermemory 等云端 Provider
  - 不重做前端历史回放；UI 回放仍只读 Execution Ledger
  - 不把 LTM 变成第二套对话账本
  - 不分期交付：本期以**单里程碑全量**验收（内置策展 + 可切换深度 Provider 实现 + 压缩/边界钩子一并完成）
- **Current Constraints**:
  - 运行事实真相源仍是 Execution Ledger
  - Working Memory 与 Long-Term Memory 必须分层：前者服务本会话 prompt hydrate；后者服务跨会话策展知识与可选深度召回
  - DDD 边界：领域规则在 `domain/agent/memory`，持久化在 `infrastructure`，装配在 `app`
  - 外部记忆 Provider 同一时刻最多激活 1 个，避免工具 schema 冲突与召回污染
  - 内置策展记忆采用有界容量，不允许无限堆叠

## Clarifications

### Session 2026-08-03

- Q: 内置策展记忆（用户画像/环境事实）的作用域应是什么？ → A: 用户级：同一用户跨所有 session 共享 curated/user 记忆；持久化以 userId（及必要时 agent 维度）为键，session 仅作写入来源元数据
- Q: 外部深度记忆 Provider 的落地策略是？ → A: 默认同一运行实例最多激活 1 个外部深度 Provider（符合 Hermes 约束）；本期实现内置策展 + Holographic + OpenViking 三套能力，但运行时外部仅可启用其一
- Q: 压缩策略如何与现有 SessionContextCompactionService 协作？ → A: 增强现有 `SessionContextCompactionService`：压缩前触发 LTM 抢救钩子，压缩后可异步整理/同步；不另起并行压缩主路径
- Q: 本期交付切片如何切？ → A: 单里程碑全量交付：用户级 curated 内置 + Provider 契约 + Holographic/OpenViking 可切换实现 + 压缩钩子 + 会话边界收尾；运行时外部深度 Provider 仍最多启用其一，未选中的可配置关闭
- Q: 如何对齐 Hermes 无限原文按需挖？ → A: Ledger 为无限原文真相源；working_memory 仅热窗口；提供 session_search 类工具对 ledger 做按需检索摘录（非把全文灌进 prompt）
- Q: 压缩前是否需要 Memory Flush？ → A: 需要。当轮次 ≥ flush-min-turns 且即将压缩时，先给模型一轮写 memory 的机会，再 onPreCompress + 压缩
- Q: curated 是否允许向量索引？ → A: 禁止。Builtin 策展仅有界全量注入；向量仅允许外部深度 Provider 内部使用

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 跨轮/跨会话记住用户与关键事实 (Priority: P1)

作为持续使用同一 Agent 的用户，我希望系统能记住“我是谁、我偏好什么、环境里有哪些稳定约定”，这样我不必每次重复说明，下一轮或新会话也能正确沿用这些信息。

**Why this priority**: 这是长期记忆的核心价值。没有有界策展记忆，系统只能依赖当前工作记忆窗口，长任务与跨会话体验会迅速退化。

**Independent Test**: 在会话 A 中明确告知偏好或稳定事实（如“请始终用简洁中文回复”“项目默认部署端口 8080”），结束后开启会话 B 或同会话后续轮次，验证系统在未再次说明时仍按该偏好/事实行动。

**Acceptance Scenarios**:

1. **Given** 用户已通过对话或记忆工具写入一条用户偏好，**When** 同一用户在任意后续 session 继续对话，**Then** 系统应在回答风格/约束上体现该偏好
2. **Given** 用户已写入一条环境或项目约定事实，**When** 该用户开启新会话或后续任务引用相关场景，**Then** 系统应能使用该事实，而不是要求用户重新说明
3. **Given** 内置策展记忆接近容量上限，**When** 再写入新条目，**Then** 系统必须拒绝静默丢失，并提示需要合并/整理，而不是悄悄覆盖关键旧事实

---

### User Story 2 - Agent 可主动管理内置记忆 (Priority: P1)

作为执行复杂任务的用户，我希望 Agent 能主动把值得长期保留的内容写入记忆，也能修正或删除过时条目，而不是只靠用户手工粘贴摘要。

**Why this priority**: Hermes 的关键交互是“Agent 自管记忆”。若只有后台抽取没有主动写入工具，记忆质量与可控性都会下降。

**Independent Test**: 在可调用记忆工具的会话中，要求 Agent 记录、替换、删除某条记忆；随后验证记忆内容与后续行为一致，且写入结果可被再次读取/注入。

**Acceptance Scenarios**:

1. **Given** Agent 拥有记忆管理能力，**When** 用户要求“记住这件事”，**Then** 系统应新增对应策展记忆条目并在后续可用
2. **Given** 已有一条过时记忆，**When** 用户要求更正，**Then** 系统应替换原条目而不是留下互相冲突的重复条目
3. **Given** 某条记忆不再成立，**When** 用户要求忘记，**Then** 系统应删除该条目，后续注入中不再出现

---

### User Story 3 - 每轮可按需召回深度记忆，但不污染主上下文 (Priority: P2)

作为处理长链路任务的用户，我希望系统在每轮开始前能从深度记忆中召回相关背景，同时这些召回内容应被明确标记为“记忆参考”而非“用户新输入”，避免模型误把旧记忆当成本轮新指令。

**Why this priority**: Hermes 的工程关键是：热路径只保留小而硬的策展记忆；深度召回按需注入且与用户输入隔离。

**Independent Test**: 预先在外部/深度记忆中放入与当前问题相关和无关的多条事实；发起新一轮提问，验证只注入相关内容，且注入块带有明确记忆边界，不影响用户真实请求语义。

**Acceptance Scenarios**:

1. **Given** 深度记忆中存在相关与无关事实，**When** 用户提出新问题，**Then** 系统应优先召回相关事实并注入本轮上下文
2. **Given** 本轮注入了召回记忆，**When** 模型处理请求，**Then** 召回内容必须可识别为记忆参考，不得被当成新的用户消息正文
3. **Given** 深度记忆服务超时或不可用，**When** 用户继续对话，**Then** 主对话仍可仅依赖内置策展记忆与工作记忆继续，不得整轮失败

---

### User Story 4 - 会话结束与压缩时不丢关键记忆 (Priority: P2)

作为会中途中断、压缩上下文或开启新会话的用户，我希望系统在会话边界和上下文压缩前后仍能保住值得长期保留的信息，而不是只在当前窗口里短暂存在。

**Why this priority**: 长期记忆若只在正常回合写入、在压缩/切会话时丢失，会在真实使用中失效。

**Independent Test**: 构造接近上下文上限的长对话并触发压缩；另构造显式结束/新开会话操作；验证压缩前可抢救洞察、会话结束可做最终整理，且不会把半截中断回合当作可靠记忆源。

**Acceptance Scenarios**:

1. **Given** 会话即将因上下文过长而压缩，**When** 压缩发生，**Then** 系统应有机会从即将丢弃内容中提炼或保留关键长期信息，且不破坏现有工作记忆压缩主路径
2. **Given** 用户结束当前会话或开启新会话，**When** 会话边界处理完成，**Then** 系统应完成必要的记忆收尾，并切换到新的会话作用域
3. **Given** 某轮执行被中断或未完成，**When** 系统同步记忆，**Then** 不得把半截回合当作完整可靠记忆写入深度后端

---

### User Story 5 - 后台整理与程序性经验分离 (Priority: P3)

作为反复执行同类任务的用户，我希望系统能周期性整理“用户是谁/当前情况”类陈述性记忆，同时把“如何做这类任务”的经验留给技能/流程层，而不是全部塞进长期记忆。

**Why this priority**: Hermes 明确区分 Memory 与 Skills。混写会导致记忆膨胀、流程难复用。

**Independent Test**: 在多轮对话中既出现用户偏好修正，也出现可复用操作步骤；触发后台整理后，验证偏好进入长期记忆，而可复用流程被导向技能/程序记忆通道（或明确标记为非策展记忆），二者不互相污染。

**Acceptance Scenarios**:

1. **Given** 对话中出现稳定用户偏好，**When** 后台整理运行，**Then** 该偏好应进入策展记忆候选并最终可注入
2. **Given** 对话中出现可复用操作流程，**When** 后台整理运行，**Then** 系统不应把完整流程无脑写入内置策展记忆，而应导向程序性能力通道
3. **Given** 后台整理失败，**When** 主对话继续，**Then** 主链路不受阻断，仅缺少本轮自动整理结果

### Edge Cases

- 内置记忆容量已满：必须拒绝新增并给出可操作的整理提示，禁止静默丢弃
- 重复写入相同内容：应识别为无变更成功，不制造重复条目
- 外部 Provider 未配置或初始化失败：仅禁用深度记忆，内置策展记忆与工作记忆继续可用
- 同一时刻尝试激活多个外部 Provider：必须拒绝第二个，并保持已激活者唯一
- 子代理 / 定时任务 / 内部 flush 路径：默认跳过会污染用户画像的记忆写入
- 记忆注入内容含伪造“用户指令”边界标记：必须清洗，防止提示注入
- 压缩后工作记忆被替换：不得误删或回写 Execution Ledger 事实
- 历史会话重开：应按**同一用户**加载策展记忆；不得串用其他用户的记忆
- 不同用户并发写入各自策展记忆时：不得互相覆盖或串读
- 写入审批开启时：未批准的记忆变更不得进入可注入状态

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: 系统 MUST 提供**用户级**跨会话共享的内置策展长期记忆，至少覆盖“用户画像/偏好”与“代理环境与约定事实”两类；同一用户的不同 session 共享同一策展记忆视图
- **FR-002**: 内置策展记忆 MUST 有界；达到容量上限时 MUST 拒绝继续堆叠，并要求整理后再写
- **FR-003**: 系统 MUST 支持对内置记忆的新增、替换、删除，以及同轮批量变更
- **FR-004**: 系统 MUST 提供 Agent 可调用的记忆管理能力，使模型能在对话中主动维护长期记忆
- **FR-005**: 内置策展记忆 MUST 在会话开始时进入稳定的系统侧上下文快照；会话中途写入可立即持久，但不得为了刷新记忆而破坏既有上下文缓存友好策略
- **FR-006**: 系统 MUST 支持每轮开始前的深度记忆预取，以及每轮结束后的异步同步
- **FR-007**: 深度召回结果 MUST 以明确记忆边界注入本轮用户侧上下文，且 MUST 与用户真实输入区分
- **FR-008**: 系统 MUST 采用可插拔记忆提供者模型；同一运行实例最多激活**一个**外部深度提供者
- **FR-009**: 本期 MUST 以**单里程碑**实现三类提供者能力代码：内置策展提供者、Holographic、OpenViking；运行时外部深度提供者最多启用其一且可配置关闭未选中者；其余云端提供者明确延后
- **FR-010**: 系统 MUST 在会话结束、新开/重置会话时执行“先收尾、再切换”的边界顺序；深度记忆的会话作用域可切换，但用户级策展记忆不得因换 session 而清空
- **FR-011**: 系统 MUST 在工作记忆压缩前提供长期记忆抢救能力，并通过增强现有 `SessionContextCompactionService` 接入，而不是另起一套主压缩账本；顺序为：可选 **Memory Flush 回合**（见 FR-026）→ Provider `onPreCompress` → 执行压缩；压缩后允许异步整理/同步，失败不得回滚已成功的工作记忆压缩
- **FR-012**: 系统 MUST 支持可选的后台整理：周期性从近期对话提炼陈述性记忆，并与程序性技能/流程经验分离
- **FR-013**: 内置记忆成功写入后，若外部提供者已激活，系统 MUST 能镜像同步该写入（失败不得阻断主对话）
- **FR-014**: 中断、失败、未完成回合 MUST NOT 被当作完整可靠来源同步到深度记忆
- **FR-015**: 长期记忆 MUST NOT 成为对话事实第二账本；历史列表与 UI 回放仍只依赖 Execution Ledger
- **FR-016**: 跨轮 LLM 工作记忆仍由现有 working memory 投影负责（仍按 session 隔离）；长期记忆只提供用户级策展知识与可选深度召回，不替代工作记忆 hydrate
- **FR-017**: 内置策展记忆的持久化 MUST 复用 `ai_agent_prompt_memory_stream` 体系，以 `memory_scope=curated`（及用户画像对应 scope）承载，并以**用户标识**（而非 session_id）作为策展流的主身份键；session/request 仅作为写入来源元数据；禁止复活 `ai_agent_session_memory`
- **FR-018**: 记忆相关能力默认归属 `domain/agent/memory` 子域；持久化与外部适配在 `infrastructure`；装配与开关在 `app`
- **FR-019**: 系统 MUST 提供可配置开关：启用/关闭内置记忆、选择至多一个外部提供者、整理间隔、写入审批、容量上限
- **FR-020**: 当写入审批开启时，所有记忆变更（含后台整理）MUST 先进入待审状态，批准后才可注入与对外同步
- **FR-021**: 系统 MUST 对记忆注入内容做安全清洗，防止伪造边界标签或把记忆内容伪装成新的用户指令
- **FR-022**: 子代理、cron/内部维护类执行上下文 MUST 默认跳过会污染主用户画像的记忆写入
- **FR-023**: 深度记忆不可用时，系统 MUST 降级为“仅内置策展记忆 + 工作记忆”，并保持主对话可用
- **FR-024**: 系统 MUST 提供可验证的观测信息（至少：写入成功/拒绝原因、预取是否命中、同步失败、边界收尾完成），便于排查“为什么没记住”
- **FR-025**: 不同用户的策展记忆 MUST 严格隔离；缺少稳定 userId 时 MUST 有明确降级策略（例如访客匿名身份），不得静默串用其他用户记忆
- **FR-026**: 当配置 `flush-min-turns` > 0 且本会话用户轮次达到阈值、即将触发工作记忆压缩时，系统 MUST 在压缩前提供一次 Memory Flush 机会，允许模型通过 `memory` tool 写入策展记忆；flush 失败 MUST NOT 阻止后续压缩
- **FR-027**: 系统 MUST 提供对齐 Hermes `session_search` 效果的情节按需检索能力：以 Execution Ledger 为无限原文真相源，通过工具返回检索摘录与稳定引用；MUST NOT 为「按需挖」而把无限原文整段注入 system prompt
- **FR-028**: 内置策展记忆（curated/user）MUST NOT 建立 embedding/向量索引；有界条目仅以全量快照方式注入。向量/混合检索若存在，仅属于外部深度 Provider 内部实现

### Key Entities

- **Curated Memory Entry（策展记忆条目）**: 有界、可人工/代理维护的长期条目；区分用户画像与环境/约定事实；归属用户级；支持增删改与去重
- **Memory Stream（记忆流）**: 以内置策展作用域组织的持久化流；本期以 `prompt_memory_stream` 的 curated/user scope 承载，**主身份键为用户标识**
- **Memory Provider（记忆提供者）**: 可插拔后端，负责预取、同步、工具暴露、会话边界与镜像写入；运行时最多一个外部提供者处于激活态
- **Memory Prefetch Block（预取块）**: 每轮召回后的参考文本，带边界标记，注入用户侧上下文而非污染系统快照
- **Session Boundary Event（会话边界事件）**: 结束、新开、重置、恢复等事件；深度记忆可切换会话作用域，用户级策展记忆保持跨 session 连续
- **Background Review Result（后台整理结果）**: 从近期对话提炼出的陈述性记忆候选，与程序性技能候选分离
- **Working Memory Projection（工作记忆投影）**: 现有跨轮 hydrate 投影（session 隔离），与用户级 LTM 分层协作，不互相替代
- **Execution Ledger Fact（执行账本事实）**: 对话与工具执行的唯一事实源；LTM 只引用或摘要，不复制为第二账本

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 在至少 10 个“用户 A 先记忆、再开新 session 追问”的样本中，系统能在不重新说明的情况下正确沿用关键偏好/事实，成功率 ≥ 90%
- **SC-002**: 用户或 Agent 发起的记忆新增/替换/删除操作，从确认到后续轮次（含新 session）可被使用的闭环可完成
- **SC-003**: 内置策展记忆注入后，主对话仍可正常进行；深度记忆关闭或超时时，主对话失败率不因此升高（深度记忆故障不得导致主链路不可用）
- **SC-004**: 触发上下文压缩的长会话中，压缩后仍能保留此前明确要求“长期记住”的信息，抽检保留率 ≥ 85%；工作记忆压缩成功不因 LTM 钩子失败而回滚
- **SC-005**: 会话新开/重置后，深度记忆的会话作用域切换不出现交叉污染；用户级策展记忆在同用户新 session 仍可用（抽检 0 条串用户写入）
- **SC-006**: 同时配置多个外部提供者时，系统始终只激活一个；第二个提供者 100% 被拒绝或保持未激活
- **SC-007**: 对“记住/改掉/忘记”三类用户请求，首次即可完成正确记忆变更的比例 ≥ 90%
- **SC-008**: 后台整理不会把一次性失败噪声或完整操作剧本大量写入内置策展记忆；人工抽检中，明显误写入比例 < 10%
- **SC-009**: 用户 A 与用户 B 的策展记忆互不可见；交叉读取抽检为 0
- **SC-010**: 单里程碑验收时，在仅启用内置、仅启用 Holographic、仅启用 OpenViking 三种配置下，主对话均可完成“记住 → 新会话沿用 / 预取降级不炸主链路”的最小闭环
- **SC-011**: 触发压缩且满足 flush-min-turns 时，flush 路径可观测；至少在测试夹具中可验证「flush 提示出现且 memory 写入后压缩仍成功」
- **SC-012**: 对窗口外、仅存在于 ledger 的历史事实，Agent 能通过情节检索工具找回摘录（抽检成功率 ≥ 80% 的构造样本）
- **SC-013**: 代码与配置审查确认 curated/user 路径无 Qdrant/embedding 写入

## Assumptions

- 本期以后端主链路为交付范围；前端仅消费既有对话能力，不新增独立“记忆管理台”也可验收
- 用户接受“小而硬的策展记忆 + 可选深度召回”模型，而不是无限向量库全量回灌
- 内置策展记忆为**用户级**共享；`ai_agent_prompt_memory_stream` 以 user 身份 + `memory_scope=curated|user` 承载，不需要复活 `ai_agent_session_memory`
- 现有访客/匿名身份能力（如 `ai_agent_visitor_identity`）可复用为缺少登录用户时的稳定 user 键降级来源
- 现有 `SessionWorkingMemoryService` 继续负责**会话级**跨轮工作记忆；本期 LTM 只与其协作，不替换
- 现有 `SessionContextCompactionService` 继续作为压缩主入口；本期增强其与 LTM 的钩子协作（压缩前抢救、压缩后可异步整理），不新造并行压缩主路径
- Holographic 与 OpenViking 作为本地/可自托管深度提供者优先实现；运行时外部仅启用其一；云端 Provider 延后
- 本期按**单里程碑全量**交付与验收，不把深度 Provider 拆到后续 change 才算完成
- 同一 Agent 运行实例只启用一个外部深度提供者是可接受的产品约束
- 子代理与内部维护任务默认不写用户长期画像，是安全与质量上的合理默认
- 写入审批可以默认关闭，但必须可配置开启
- Execution Ledger 仍是历史回放与执行事实唯一真相源；LTM 不承担 UI 回放职责
- 可选向量/图谱能力按 best-effort 接入，缺失时不得阻塞内置记忆主路径
)
