# Feature Specification: Speckit Vibecoding Principles

**Feature Branch**: `[021-speckit-vibecoding-principles]`  
**Created**: 2026-06-17  
**Status**: Draft  
**Input**: User description: "将speckit的原理 用 $java-interview-note-organizer 总结出来 说明为什么它能保障vibecoding的高效准确进行"

## Existing System Context *(mandatory for brownfield features)*

- **Affected Modules**: `specs/021-speckit-vibecoding-principles/` 交付物、仓库现有 `.agents/skills/speckit-*` 工作流说明、`java-interview-note-organizer` 输出契约
- **Existing Capabilities to Reuse**: 当前仓库已经安装的 Speckit 规范化流程、feature hook 机制、`java-interview-note-organizer` 的口语化表达结构与高风险易错点约束
- **Out of Scope**: `Reactor-agent-domain`、`Reactor-agent-app`、`ui/`、`reactor-tool/`、`reactor-client/`、数据库结构、运行时 Agent 行为
- **Current Constraints**: 必须基于当前仓库里的 Speckit 实际流程来解释，不得抽象成脱离仓库的空泛方法论；输出要能直接给中文读者口头复述；本次只产出说明性内容，不引入新的运行时能力

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 快速讲清核心价值 (Priority: P1)

作为正在使用 AI 辅助编码的开发者，我希望拿到一份能直接说出口的解释，快速说明 Speckit 到底是什么，以及它为什么能同时提升 vibe coding 的效率和准确性，这样我在讨论流程时不需要再临时拼凑观点。

**Why this priority**: 这是整份交付物的核心价值。如果主答无法先讲清楚“它为什么有效”，后续再多流程拆解也只是资料堆积，无法帮助用户建立稳定理解。

**Independent Test**: 只阅读主答部分，读者就应当能够独立复述 Speckit 的核心目标、主要机制，以及它对效率和准确性的直接帮助。

**Acceptance Scenarios**:

1. **Given** 用户只知道 Speckit 是一套流程，**When** 他阅读交付物的主答部分，**Then** 他能说清楚 Speckit 通过先定规格、再拆计划、再控执行来减少无效试错
2. **Given** 用户担心流程会拖慢节奏，**When** 他阅读交付物的主答部分，**Then** 他能理解 Speckit 不是为了增加步骤，而是为了减少返工、上下文漂移和错误实现

---

### User Story 2 - 对齐阶段与收益 (Priority: P2)

作为希望深入理解流程的人，我希望看到 Speckit 各阶段分别解决什么问题，并且每个阶段都对应到 vibe coding 中常见的失败模式，这样我能把“为什么有效”讲成一条完整因果链，而不是背几个孤立结论。

**Why this priority**: 用户不仅要知道“有效”，还要知道“为什么这个阶段能解决那个问题”。只有把阶段和失败模式对齐，效率与准确性的来源才站得住。

**Independent Test**: 只看阶段拆解部分，读者也应能独立说明 specification、planning、tasking、implementation guardrail 各自防止什么问题。

**Acceptance Scenarios**:

1. **Given** 用户想知道 Speckit 的每一步到底值不值，**When** 他查看阶段拆解内容，**Then** 他能看到每个阶段对应的风险收敛目标和带来的收益
2. **Given** 用户把 vibe coding 理解成“先写再说”，**When** 他查看阶段拆解内容，**Then** 他能理解 Speckit 是如何把“先想清楚再高效执行”落到具体步骤上的

---

### User Story 3 - 提前接住追问和误解 (Priority: P3)

作为要把这套原理讲给别人听的人，我希望交付物能附带高频追问和高风险误解，这样我不仅能讲主线，还能解释为什么 Speckit 不是官僚流程、也不是保证零错误的魔法。

**Why this priority**: 如果没有追问和误区部分，主答容易被别人一句“那不就是多写文档吗”打断，用户仍然需要临场补逻辑。

**Independent Test**: 只看追问与误区部分，读者也应能独立回应“为什么不直接开写”“为什么它能提准确率”“什么时候流程会失效”等问题。

**Acceptance Scenarios**:

1. **Given** 有人质疑 Speckit 只是把开发变慢，**When** 用户使用交付物里的追问回答，**Then** 他能解释其核心是在前置对齐换取后续更少返工
2. **Given** 有人误以为用了 Speckit 就不会出错，**When** 用户使用交付物里的误区说明，**Then** 他能指出流程只能降低风险，不能替代验证和工程判断

---

### Edge Cases

- 当当前仓库的 Speckit 配置与通用教程存在差异时，说明内容必须以本仓库实际存在的 skill、hook 和阶段为准，而不是引用无关流程
- 当“vibe coding”被泛化成任何 AI 辅助写代码时，说明内容必须先收敛语境，明确这里指的是高节奏、强依赖上下文、容易边写边漂移的协作式编码
- 当某些阶段被刻意跳过时，说明内容必须同步说明由此带来的返工、范围漂移或验收失真风险，不能仍然宣称流程效果完整成立

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: 系统必须产出一份中文说明，直接回答 Speckit 的核心原理，以及它为什么能保障 vibe coding 的高效与准确
- **FR-002**: 系统必须按可直接口头复述的结构组织内容，至少覆盖主答、2 到 4 个高频追问、2 到 4 个高风险易错点
- **FR-003**: 系统必须明确说明 Speckit 各关键阶段与其要解决的失败模式之间的因果关系，至少覆盖范围漂移、隐性假设、执行失序、验证缺失这几类问题
- **FR-004**: 系统必须把“效率收益”和“准确性收益”分开讲清楚，并说明两者分别由哪些流程机制产生
- **FR-005**: 系统必须基于当前仓库里的 Speckit 实际工作流给出说明，而不是输出脱离上下文的通用方法论
- **FR-006**: 系统必须标明本次内容的归属来源，至少说明 Speckit skill 说明与 `java-interview-note-organizer` 输出契约是本次交付的核心依据
- **FR-007**: 系统必须明确说明本特性是否需要新的数据、配置、工具 schema 或外部接口变更；如果不需要，也必须显式写明“无新增运行时变更”
- **FR-008**: 系统必须显式指出 2 到 4 个常见误解或误用方式，并说明为什么这些误解会让人错误判断 Speckit 的价值
- **FR-009**: 系统必须把范围控制在“原理说明与表达组织”内，不要求修改产品功能、后端链路、前端页面或 Python 工具行为

### Key Entities *(include if feature involves data)*

- **Speckit Workflow Phase**: 用来解释 Speckit 的阶段性单元，例如规格定义、计划拆解、任务编排、执行约束与验证闭环
- **Vibe Coding Failure Mode**: 需要被说明和收敛的问题类型，例如目标模糊、上下文漂移、遗漏边界、实现与验收脱节
- **Explanation Artifact**: 面向用户的最终说明成品，包含主答、追问回答和高风险易错点
- **Benefit Claim**: 关于“效率提升”或“准确性提升”的具体论断，必须能映射到对应的流程机制

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 读者在一次阅读后，能够在 5 分钟内复述 Speckit 至少 4 个关键阶段及其各自解决的问题
- **SC-002**: 最终成品中的每一条“效率”或“准确性”论断，都能对应到至少一个明确的流程机制，不能出现无法落点的空泛收益描述
- **SC-003**: 最终成品完整包含 1 段主答、2 到 4 个高频追问回答、2 到 4 个高风险易错点，读者无需额外查阅源文件也能继续解释下去
- **SC-004**: 评审者能够仅依据这份成品判断某个工作项应该先回到 specify、plan、tasks 还是可以直接实施，而不需要额外打开流程说明文档

## Assumptions

- 目标读者是中文开发者，已经对 AI 辅助编码和基本软件交付流程有基础认知
- 本次说明以当前仓库现有的 Speckit skill、hook 和模板为事实来源，不重新发明一套新流程
- 最终交付是说明性内容，不需要新增数据库字段、接口契约、运行时配置或 UI 页面
- `java-interview-note-organizer` 的输出结构适合把流程原理整理成“能直接说给别人听”的表述
- 即使流程说明做得很好，Speckit 依然只是降低风险和返工概率，不等于替代工程验证、测试和代码审查
