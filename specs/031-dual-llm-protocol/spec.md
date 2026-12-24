# Feature Specification: Dual LLM Protocol, MCP Modernization & Live Tool Streaming

**Feature Branch**: `031-dual-llm-protocol`

**Created**: 2026-11-22

**Status**: Draft

**Input**: User description: "先完成底层平台升级，再把 Responses 能力接进来；Responses 与当前 Chat Completions 平起平坐，只是另一种请求接口，不是主备关系。Responses 首版只支持普通响应、推理和现有 Agent 调用语义，不启用 hosted tools；MessagePart 分阶段接入，现有 HITL、会话记忆和执行账本不能被替换或破坏。同时把 MCP Client 升级到新版协议与异步能力，并补齐工具入参流式展示和 MCP 执行进度。"

## Clarifications

### Session 2026-11-22

- Q: Responses 的推理内容是否要向用户展示？ → A: 保持现有展示方式，可读推理和完整 reasoning 文本继续展示；仅 opaque 元数据、签名和加密载荷不可展示。
- Q: Responses 的续接状态存放在哪里？ → A: 复用现有 assistant 消息与工作记忆链路，在消息行上保存隐藏的协议续接状态，不新增独立旁路账本。
- Q: 请求协议和路径配置放在哪一层？ → A: 放在 API 连接层；模型继承所属 API 的协议，Chat Completions 路径保持兼容，并增加独立的 Responses 路径。
- Q: Responses 能力按 API 还是按模型验证？ → A: 每个模型绑定分别验证，不能以 API 连通性替代模型能力。
- Q: 什么证据算 Responses 探测成功？ → A: 使用该模型发送一次极小输出上限、无工具的真实 Responses 请求，并要求返回可解析响应。
- Q: 隐藏的协议续接状态如何保存和清理？ → A: 原样保存为内部隐藏 JSON，日志、公开 API 和前端均不可读取；仅在未完成 run 中生效，run 终态后清空。
- Q: 恢复时续接状态缺失或损坏怎么办？ → A: Fail closed，明确报告续接状态不可用；不得猜测重建或自动切换协议。
- Q: run 执行期间模型或协议配置变化怎么办？ → A: 不冻结配置；每次模型调用使用当时解析出的模型、API 和协议，续接状态只在模型、API、协议均匹配时复用。
- Q: 工具循环中途是否允许跨协议 fallback？ → A: 允许沿用现有模型 fallback；备用模型使用自己的协议，并从标准化消息重建请求。
- Q: “所有模型默认支持 Responses”是否表示旧配置默认改用 Responses？ → A: 不是；这是能力前提，缺少协议选择的旧配置仍默认 Chat Completions，Responses 需要显式选择。
- Q: MCP 本轮做 Client 还是同时做 Server？ → A: 只完整升级 MCP Client；MCP Server 的 WebMVC、WebFlux 和 STDIO 暴露另开规格。
- Q: 新旧 MCP 协议如何兼容？ → A: 同时支持旧协议与 MODERN 协议，由客户端自动协商，现有 SSE、STDIO 和 Streamable HTTP 配置无需迁移。
- Q: MCP 客户端采用什么运行模式和作用域？ → A: 异步客户端为主；默认 SHARED，单个 MCP 服务可选择 PER_REQUEST 或 CUSTOM。
- Q: 单个 MCP 服务故障如何处理？ → A: 服务级冷却，其他 MCP 和本地工具继续工作，冷却后异步探测恢复。
- Q: MCP 能力动态变化如何生效？ → A: 订阅 Tools、Resources、Prompts 变更通知，按服务局部原子刷新；在途任务继续使用旧快照。
- Q: MCP InputRequiredResult 如何接入？ → A: 映射到现有 HITL，保存 requestState，用户回答后继续同一个 MCP 调用。
- Q: 是否支持 MCP Prompts 与 Completions？ → A: 支持 prompts/list、prompts/get 和 completion/complete，但必须显式选择使用。
- Q: 模型生成工具入参时是否流式展示？ → A: Chat Completions 与 Responses 都发送累计 tool_call_delta；增量只用于实时展示，最终只持久化一次完整工具调用。
- Q: 流式入参在界面中如何呈现？ → A: 流式期间展示累计原始 JSON 和可稳定抽取的结构化摘要，完整后展示格式化 JSON。
- Q: 并行工具调用如何展示？ → A: 每个 toolCallId 独立成卡，ID 暂缺时使用稳定临时流键，拿到真实 ID 后原地重绑。
- Q: 敏感或超长工具参数如何处理？ → A: 执行使用完整参数；前端预览脱敏敏感字段并截断超长内容。
- Q: MCP 工具执行进度是否展示？ → A: 新版 MCP progress 通知合并到同一张 MCP 工具卡，显示进度文本和百分比。
- Q: MCP 服务冷却时用户看到什么？ → A: 工具发现隐藏冷却服务；明确调用时显示服务暂不可用和预计重试时间，不做全局故障横幅。
- Q: MCP Prompts 第一版如何提供？ → A: 管理台可浏览、预览和补全；用户或 Agent 必须显式选择，不自动注入系统提示词。
- Q: MCP 服务必需能力如何校验？ → A: 支持 requiredCapabilities；缺少必需能力时只拒绝并冷却对应 MCP。
- Q: MCP 动态通知后的刷新粒度是什么？ → A: 按服务局部刷新并原子替换快照；全局 reload 只用于管理台主动操作。
- Q: MCP 多轮输入状态存在哪里？ → A: 复用现有 HITL 隐藏 resume context，保存问题、toolCallId、MCP 服务、调用参数和 requestState。
- Q: 用户停止任务时 MCP 调用如何处理？ → A: 取消异步 MCP 调用和 progress 订阅，迟到结果不得写入时间线或账本。
- Q: Tool delta 与 MCP progress 的频率和持久化是什么？ → A: 两类事件都节流合并并只实时推送，不逐帧入库；最终工具事实只持久化一次。

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 升级后现有对话能力不退化 (Priority: P1)

作为现有 Agent 用户，我希望底层平台升级后，现有模型配置、流式回复、工具调用、人工确认、历史会话和执行记录继续按原行为工作，这样升级不会让已有任务失效。

**Why this priority**: 这是所有新能力的前提。若升级引入现有功能回归，双协议支持没有业务价值。

**Independent Test**: 使用升级前已有的代表性模型配置执行现有回归场景，覆盖普通对话、流式回复、工具调用、人工确认恢复、历史刷新和 MCP 工具调用；任一场景行为与升级前不一致即失败。

**Acceptance Scenarios**:

1. **Given** 一个已存在的 Chat Completions 模型配置，**When** 用户发起普通对话，**Then** 文本内容、流式展示、结束状态和用量记录与升级前一致。
2. **Given** 一个会触发人工确认的现有流程，**When** 用户完成确认并恢复执行，**Then** 原 Run 关联、时间线、工具结果和最终回复保持完整。
3. **Given** 一个已启用的现有 MCP Server，**When** Agent 发现并调用工具，**Then** 工具名称、参数、结果和失败提示保持兼容。

---

### User Story 2 - 管理员为 API 连接选择平级请求协议 (Priority: P1)

作为模型管理员，我希望为每个 API 连接明确选择 Chat Completions 或 Responses，两种模式没有默认主次关系，也不需要修改代码才能切换。

**Why this priority**: 这决定用户能否把 Responses 当作正式能力使用，而不是实验分支。

**Independent Test**: 创建两个除协议选择外配置相同的 API 连接及模型，分别发起对话；两者都能独立完成请求，切换协议只需修改 API 连接配置并让后续模型调用使用该连接。

**Acceptance Scenarios**:

1. **Given** 管理员配置一个 Chat Completions API 连接及其模型，**When** 用户选择该模型，**Then** 系统使用 Chat Completions 协议处理请求。
2. **Given** 管理员配置一个 Responses API 连接及其模型，**When** 用户选择该模型，**Then** 系统使用 Responses 协议处理请求。
3. **Given** 一个既有 API 连接没有协议选择，**When** 系统升级后继续使用该连接，**Then** 系统仍按 Chat Completions 处理请求。
4. **Given** 两种协议都已启用且均可用，**When** 用户或管理员作出选择，**Then** 系统不会因为任一协议被标记为默认而改变该选择。

---

### User Story 3 - Responses 模型支持完整 Agent 对话语义 (Priority: P1)

作为 Agent 用户，我希望 Responses 模型能够输出普通文本、推理内容、工具调用、流式增量和用量信息，这样它可以承担与 Chat Completions 相同的 Agent 任务。

**Why this priority**: 只有文本而缺少工具和流式语义，Responses 不能被视为平级能力。

**Independent Test**: 使用一个支持 Responses 的模型完成一次包含推理、工具调用、工具结果回传和最终文本的流式任务，并检查用量与历史。

**Acceptance Scenarios**:

1. **Given** Responses 模型返回可见文本，**When** 用户查看实时对话，**Then** 文本按增量持续展示并在结束时形成完整回复。
2. **Given** Responses 模型返回推理内容，**When** 后续工具轮次继续，**Then** 可读推理和完整 reasoning 文本按现有方式展示，需要回传的内部续接状态不丢失，且 opaque 元数据和签名不进入用户可见历史。
3. **Given** Responses 模型请求工具，**When** 当前工具循环执行工具，**Then** 工具参数、结果、失败信息和时间线记录与 Chat Completions 模式保持同一用户语义。
4. **Given** Responses 请求完成，**When** 系统记录用量，**Then** 输入、输出和推理相关用量在可用时被记录；上游未提供时明确标记为不可用而不是伪造为零。

---

### User Story 4 - 失败、切换和降级行为可预测 (Priority: P2)

作为管理员，我希望协议配置错误、上游不支持 Responses、流中断或工具调用异常时得到明确错误，而不是被静默切换到另一种协议。

**Why this priority**: 静默换协议会造成成本、行为和数据格式差异，使用户无法判断实际执行路径。

**Independent Test**: 分别模拟 Responses 不支持、鉴权失败、流中断和工具参数不完整；验证系统报告明确失败，且没有在未配置 fallback 时自动改用 Chat Completions。

**Acceptance Scenarios**:

1. **Given** 上游不支持 Responses，**When** 管理员启用 Responses 模型并测试，**Then** 系统在正式使用前报告明确的不支持错误。
2. **Given** Responses 请求失败，**When** 同一选择链中存在 Chat Completions 备用模型，**Then** 系统不会隐式切换；只有既有 fallback 规则被显式触发时才允许备用模型按自己的协议执行。
3. **Given** 流式请求中断，**When** 用户查看结果，**Then** 已展示内容、失败状态和重试信息保持可理解，且不会重复执行已成功的工具。

---

### User Story 5 - MCP Client 升级且现有服务不中断 (Priority: P1)

作为 Agent 用户，我希望 MCP 客户端升级到新版协议和异步能力后，现有 MCP 配置继续可用，单个服务故障也不会拖垮整个任务。

**Why this priority**: MCP 是 Agent 获取外部工具与资源的关键链路，升级不能造成现网配置失效或全任务级联失败。

**Independent Test**: 分别连接旧协议与 MODERN 协议 MCP 服务，执行工具、资源和 Prompt 发现；再模拟一个服务故障，验证其他 MCP 与本地工具仍可工作。

**Acceptance Scenarios**:

1. **Given** 一个既有 SSE、STDIO 或 Streamable HTTP MCP Server，**When** 客户端升级后连接，**Then** 系统自动协商可用协议并保持原工具调用行为。
2. **Given** 两个 MCP Server 中只有一个不可用，**When** Agent 装配工具，**Then** 故障服务进入冷却，另一个服务与本地工具继续可用。
3. **Given** MCP 服务声明了必需能力，**When** 实际能力不足，**Then** 系统只拒绝该服务并报告缺失能力。
4. **Given** 服务端工具、资源或 Prompt 列表发生变化，**When** 通知到达，**Then** 系统局部刷新该服务快照，在途任务继续使用旧快照。

---

### User Story 6 - MCP 多轮输入、Prompt 与取消语义可用 (Priority: P2)

作为 Agent 用户，我希望 MCP 工具能在执行中请求补充输入、能显式使用服务端 Prompt，并且停止任务时真正取消外部调用。

**Why this priority**: 这些是新版 MCP 与现有 Agent/HITL 体验衔接的关键行为。

**Independent Test**: 让 MCP 工具返回 InputRequiredResult，经过刷新后继续；显式选择一个 MCP Prompt；再在调用进行中停止任务。

**Acceptance Scenarios**:

1. **Given** MCP 工具要求补充输入，**When** 用户提交答案，**Then** 系统使用保存的 requestState 继续同一个 MCP 调用。
2. **Given** 管理台展示 MCP Prompt，**When** 用户或 Agent 未显式选择，**Then** 该 Prompt 不会自动进入系统提示词。
3. **Given** 用户在 MCP 调用中停止任务，**When** 工具或 progress 稍后返回，**Then** 结果被丢弃且不进入时间线和执行账本。

---

### User Story 7 - 工具入参与 MCP 进度实时可见 (Priority: P1)

作为 Agent 用户，我希望模型生成工具参数时能实时看到参数增长，并在 MCP 工具执行期间看到进度，而不是只看到长时间的“运行中”。

**Why this priority**: 工具调用是 Agent 最漫长的阶段，实时反馈直接影响可理解性和等待体验。

**Independent Test**: 使用 Chat Completions 和 Responses 各执行一次并行工具调用，检查独立卡片、累计入参、敏感字段脱敏、最终格式化以及 MCP progress。

**Acceptance Scenarios**:

1. **Given** 模型正在生成工具参数，**When** 增量到达，**Then** 前端在对应工具卡中展示累计原始入参和稳定可抽取的字段摘要。
2. **Given** 多个工具并行生成，**When** 参数交错到达，**Then** 每个工具使用独立卡片，真实 toolCallId 到达后原地重绑而不闪烁。
3. **Given** 参数包含敏感字段或内容过长，**When** 前端展示预览，**Then** 敏感值被脱敏且超长内容被截断，完整参数只用于实际执行。
4. **Given** 参数尚未完整，**When** 流仍在继续或中断，**Then** 系统不会把半截参数当成可执行工具。
5. **Given** MCP 服务发送执行进度，**When** 进度到达，**Then** 同一张 MCP 工具卡展示最新进度和百分比。

---

### Edge Cases

- 同一会话中切换使用不同协议的模型时，历史消息必须保持可读，不能因为协议差异丢消息或改变角色。
- Responses 仅返回推理而没有可见文本时，系统必须给出可理解的结束状态，不能显示空白成功。
- 工具调用参数分片不完整或流中断时，系统不得把不完整参数当成可执行工具。
- 上游返回未知内容类型时，系统必须保留安全降级行为，不得把未知内部数据直接展示给最终用户。
- API 连接或模型配置引用了不存在的协议、路径或能力时，允许保存未完成探测的草稿，但在启用或使用前必须明确失败。
- 旧模型配置没有协议字段时，必须继续按既有行为工作。
- 两种协议的能力不同，例如某上游不支持服务端工具或服务端会话；首版不得向用户承诺这些未启用能力。
- 管理员同时配置 Chat Completions 和 Responses 时，系统必须按 API 连接及其模型绑定做确定性选择，不能依据请求内容或模型名称猜测。
- Responses 返回的可读推理和完整 reasoning 文本可以按现有推理展示行为呈现，但签名、加密载荷、原始 item ID 和其他 opaque 续接元数据不得展示。
- Responses 的隐藏续接状态在 HITL、刷新或服务重启后缺失或损坏时，系统必须明确失败，不得用标准化消息冒充完整原始状态继续请求。
- 同一 run 中切换模型或 fallback 到另一协议时，旧模型的隐藏续接状态只可在模型、API 和协议完全匹配时复用；否则必须从标准化消息重建新协议请求。
- 工具循环进行中允许既有 fallback 选择另一协议的备用模型；切换后不得把前一协议的 opaque 状态传给新协议。
- 首版不支持图片、音频、PDF 等多模态输入，也不支持结构化输出；这些能力不得被隐式启用。
- MCP 服务进入冷却时，其工具不得出现在新的工具快照中；明确调用冷却工具时必须返回可理解的暂不可用状态。
- MCP 服务缺少管理员声明的必需能力时，不得以部分能力继续假装完整可用。
- MCP 动态通知重复、乱序或短时间大量到达时，系统必须合并刷新且不得反复重建所有 MCP 客户端。
- MCP InputRequired 的 requestState 缺失、损坏或与当前服务、工具、用户不匹配时，必须 fail closed。
- 用户停止任务后迟到的 MCP 结果或 progress 必须被丢弃，不能改写已结束的工具状态。
- 并行工具调用的 ID 缺失、重复或延迟到达时，系统必须使用稳定临时身份，且不得把不同工具合并成一张卡。
- 工具参数包含未闭合 JSON、转义字符或超长字符串时，系统只能展示安全预览，不得执行或错误格式化。
- MCP Prompt 只有被用户或 Agent 显式选择后才可使用，不能因为服务已启用而自动注入。

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: 系统 MUST 在平台升级后保持现有对话、流式回复、工具调用、人工确认、历史恢复、执行账本和 MCP 行为的兼容性。
- **FR-002**: 系统 MUST 将 Chat Completions 与 Responses 定义为两个平级请求协议，而不是主协议与备用协议。
- **FR-003**: 系统 MUST 在 API 连接层提供显式请求协议选择，并允许该连接下的模型继承该协议；Chat Completions 与 Responses 必须具有各自明确的请求路径。
- **FR-004**: 缺少协议选择的历史配置 MUST 继续使用 Chat Completions，不得因为模型具备 Responses 能力而自动改变旧配置语义。
- **FR-005**: 系统 MUST 使用模型所属 API 连接的显式协议决定执行路径，不得根据模型名称、地址或请求内容猜测。
- **FR-006**: 系统 MUST NOT 在没有显式 fallback 配置的情况下，仅因为协议请求失败而自动从 Responses 切换到 Chat Completions，或反向切换。
- **FR-007**: 既有模型回退、备用模型和模型选择规则 MUST 保持可用，包括工具循环进行中触发的 fallback；备用模型仍须使用其自身所属 API 的显式协议配置。
- **FR-008**: Responses 模式 MUST 支持可见文本响应。
- **FR-009**: Responses 模式 MUST 支持流式文本增量展示。
- **FR-010**: Responses 模式 MUST 按现有推理展示行为展示可读推理和完整 reasoning 文本，并在需要跨工具轮次回传时保持内部 opaque 状态、工具调用和原始顺序完整；opaque 元数据不得展示。
- **FR-011**: Responses 模式 MUST 支持现有 Agent 工具调用语义，包括工具请求、工具结果回传、工具失败和工具时间线。
- **FR-012**: Responses 模式 MUST 在可用时记录输入、输出和推理相关用量；不可用时 MUST 明确表示未知。
- **FR-013**: Responses 模式 MUST 支持同步和流式两种请求路径，除非某模型能力明确不支持其中一种，并在使用前明确报错。
- **FR-014**: 首版 Responses MUST NOT 启用由上游代执行的服务端工具、服务端会话连续性或服务端响应持久化。
- **FR-015**: 系统 MUST 允许保存尚未完成探测的配置草稿，但模型在启用、允许用户选择或进入正式任务前，MUST 使用该模型完成一次极小输出上限、无工具的真实 Responses 探测，并验证路径、鉴权、模型名和响应格式。
- **FR-016**: 协议错误、鉴权错误、流中断、工具参数不完整以及续接状态缺失或损坏 MUST 产生用户可理解且可诊断的失败结果。
- **FR-017**: 系统 MUST NOT 在日志、错误信息、时间线或用户回复中暴露 API Key、访问令牌、opaque 续接状态、签名或加密载荷。
- **FR-018**: 消息和历史的公开结构 MUST 保持稳定；协议专用的推理载荷和未知内容只能由内部适配层处理，不得泄漏到最终用户界面。
- **FR-019**: 一个会话和同一 run MUST 允许继续使用既有模型切换与 fallback 规则；跨协议时历史角色、工具调用和工具结果必须保持可重放，隐藏续接状态只在模型、API 和协议均匹配时复用，否则从标准化消息重建请求。
- **FR-020**: 工具参数流式到达时，系统 MUST 只展示累计预览，不得把尚未完整的参数标记为可执行工具。
- **FR-021**: 管理员 MUST 能在不修改代码、不重新定义会话的情况下，通过修改 API 连接的协议配置切换后续模型调用使用的协议。
- **FR-022**: 本次 MUST 只升级 MCP Client，不交付对外 MCP Server；既有 SSE、STDIO 和 Streamable HTTP 配置 MUST 继续可用。
- **FR-023**: 本规格 MUST NOT 替换现有 HITL、会话工作记忆、历史召回或执行账本；所有新协议输出必须映射到现有用户体验。
- **FR-024**: 首版 Responses MUST NOT 支持图片、音频、PDF 等多模态输入或结构化输出。
- **FR-025**: 系统 MUST 将 Responses 隐藏续接状态附着于产生它的 assistant 消息和工作记忆，并确保其跨 HITL、刷新和服务重启可恢复；该状态 MUST NOT 进入日志、公开 API、用户时间线、长期记忆或历史召回。
- **FR-026**: 隐藏续接状态 MUST 仅在未完成 run 中有效，并在 run 进入终态后清空。
- **FR-027**: 隐藏续接状态缺失、损坏或与当前模型、API、协议不匹配时，系统 MUST fail closed，不得猜测重建、伪造推理或隐式切换协议。
- **FR-028**: MCP Client MUST 同时支持旧协议与 MODERN 协议并自动协商，不得要求现有 MCP 配置迁移后才能使用。
- **FR-029**: MCP Client MUST 以异步调用能力为主，并支持 SHARED、PER_REQUEST 和 CUSTOM 三种客户端作用域；默认作用域为 SHARED。
- **FR-030**: MCP 服务 MUST 支持配置必需能力；缺少必需能力时只拒绝并冷却该服务，不影响其他 MCP 或本地工具。
- **FR-031**: MCP Client MUST 支持发现和读取 Tools、Resources、Prompts，并支持 Prompt 参数补全。
- **FR-032**: MCP Prompts MUST 仅在用户或 Agent 显式选择时使用，并记录显式选择；不得自动注入系统提示词。
- **FR-033**: MCP Client MUST 订阅 Tools、Resources、Prompts 列表变更，并按服务局部原子刷新快照；在途任务继续使用旧快照。
- **FR-034**: 单个 MCP 服务不可用时 MUST 进入服务级冷却；其他 MCP 和本地工具继续工作，冷却后自动探测恢复。
- **FR-035**: MCP `InputRequiredResult` MUST 映射到现有 HITL，隐藏保存 requestState，并支持刷新或服务重启后继续同一个调用。
- **FR-036**: 用户停止任务时，系统 MUST 取消对应 MCP 调用和 progress 订阅；迟到结果或进度 MUST NOT 写入时间线或执行账本。
- **FR-037**: Chat Completions 与 Responses MUST 在模型生成工具参数时发送累计工具参数增量事件，不得等完整参数生成后才首次展示。
- **FR-038**: Tool delta 与 MCP progress MUST 节流合并并只用于实时推送，不得逐帧持久化；最终工具事实只持久化一次。
- **FR-039**: 并行工具调用 MUST 按 toolCallId 独立展示；ID 缺失时 MUST 使用稳定临时身份，并在真实 ID 到达后原地重绑。
- **FR-040**: 流式工具参数 MUST 展示累计原始 JSON，并在可稳定抽取时展示结构化摘要；参数完整后 MUST 展示格式化 JSON。
- **FR-041**: 前端工具参数预览 MUST 脱敏敏感字段并限制超长内容；实际执行仍使用完整参数，敏感值不得写入日志或实时事件。
- **FR-042**: MCP progress MUST 合并到对应工具卡，展示最新进度文本，并在服务提供比例时展示百分比；工具结束后由最终结果覆盖进度展示。
- **FR-043**: 冷却服务或明确调用不可用工具时，系统 MUST 返回包含服务标识、不可用原因和预计恢复信息的可理解状态。

### Key Entities

- **API Connection**: 一组上游连接信息，包含地址、鉴权、显式请求协议，以及 Chat Completions 和 Responses 各自使用的请求路径。
- **Model Configuration**: 一个可被用户选择的模型绑定，包含上游模型、能力声明和所属 API 连接；请求协议继承自 API 连接。
- **Request Protocol**: Chat Completions 或 Responses，两者平级，决定请求与响应的交互语义。
- **Conversation Turn**: 一轮用户输入及其后续助手回复、推理、工具调用和工具结果。
- **Reasoning Text**: 上游返回、可按现有推理展示行为呈现给用户的可读推理和完整 reasoning 响应文本。
- **Protocol Continuation State**: 上游返回、随 assistant 消息隐藏保存并可能需要原样回传的 opaque 推理条目、签名、item ID 和顺序信息；其展示、日志和公开读取均被禁止。
- **Tool Invocation**: Agent 请求执行工具的完整记录，包括参数、结果、状态、时间和关联轮次。
- **Protocol Attempt**: 一次按显式协议发出的模型调用，记录成功、失败、用量和可诊断原因。
- **Fallback Chain**: 既有模型备用顺序；备用模型仍由各自协议配置执行，不表示未配置情况下的跨协议自动切换。
- **MCP Server Configuration**: 一个 MCP 客户端连接配置，包含传输方式、客户端作用域、必需能力和冷却状态。
- **MCP Capability Snapshot**: 单个 MCP 服务当前可用的 Tools、Resources、Prompts 与 Completions 快照；刷新时按服务整体原子替换。
- **MCP Prompt**: 服务端提供的可显式选择 Prompt 模板及其参数补全信息，不自动进入系统提示词。
- **MCP Progress Event**: MCP 工具执行期间的实时进度通知，只用于展示，不逐条持久化。
- **Tool Argument Stream**: 模型生成工具调用参数时的累计实时视图；它不是可执行事实，完整工具调用才进入执行账本。

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 升级后现有核心回归场景 100% 保持原有验收结果，包括普通对话、流式回复、工具调用、人工确认恢复、历史刷新和 MCP 调用。
- **SC-002**: 100% 的合格 API 连接能够明确选择且只使用一种请求协议；模型继承该协议，不存在依赖模型名称猜测协议的情况。
- **SC-003**: Responses 模式下，文本、可读推理展示、隐藏续接状态回传、工具调用、流式展示和用量记录的代表性验收场景全部通过。
- **SC-004**: 未显式配置 fallback 时，跨协议自动切换次数为 0；显式 fallback 触发跨协议时，备用模型使用自身协议且 opaque 状态跨协议复用次数为 0。
- **SC-005**: 管理员切换模型协议时，无需修改业务代码或重建已有会话；配置切换后的首个请求使用新协议。
- **SC-006**: 不支持的协议组合在正式任务开始前被 100% 拒绝，并给出可操作错误。
- **SC-007**: 升级与双协议验证过程中，历史消息丢失、工具重复执行、密钥泄漏、opaque 续接状态泄漏和跨协议状态误用的事件数均为 0。
- **SC-008**: 现有 MCP 工具发现和调用的验收结果与升级前一致；旧协议与 MODERN 协议服务都能完成自动协商并正常调用。
- **SC-009**: 单个 MCP 服务故障时，其他 MCP 与本地工具可用率保持 100%，且故障服务进入冷却而不是让整个任务失败。
- **SC-010**: MCP 能力变更通知到达后，只有对应服务快照被刷新；其他服务客户端重建次数为 0，在途任务使用旧快照直到下一次调用。
- **SC-011**: 配置了必需能力的 MCP 服务中，能力缺失被 100% 在执行前识别并给出缺失项。
- **SC-012**: Chat Completions 与 Responses 的模型入参流式都能够在参数生成期间显示累计内容，并且两个协议的代表性并行工具场景全部通过。
- **SC-013**: 工具参数预览中的密钥、令牌、Cookie 和授权信息泄漏事件数为 0；超长参数不会再无上限传到前端。
- **SC-014**: 用户停止任务后继续到达的 MCP 结果或 progress 写入事件数为 0。
- **SC-015**: MCP Prompt 自动进入系统提示词的次数为 0；所有 Prompt 使用都必须有显式选择记录。

## Assumptions

- 底层平台升级目标为项目已确认的最新稳定版本组合；具体依赖版本和迁移步骤由后续计划阶段确定。
- 协议选择属于 API 连接配置，而不是由最终用户在每次对话中临时选择；模型继承所属 API 连接的协议。
- Chat Completions 与 Responses 可以共享同一凭据与上游供应商，但必须各自配置明确的请求路径。
- 首版不启用上游代执行工具、服务端会话连续性和服务端响应存储。
- MessagePart 相关能力先在内部适配层使用，暂不改变现有用户可见消息模型或时间线模型；工作记忆可增加不公开的协议续接字段。
- MCP 本次只升级 Client，不交付对外 MCP Server；旧协议与新协议通过客户端自动协商共存。
- MCP 默认使用异步 SHARED 客户端；单服务可配置 PER_REQUEST 或 CUSTOM，原有传输配置保持兼容。
- MCP Prompts 和 Completions 只提供发现、读取与显式使用，不自动注入提示词。
- MCP InputRequired 复用现有 HITL 记录保存隐藏 requestState，不新增第二套用户输入生命周期。
- Tool delta 与 MCP progress 是高频展示事件，只做节流推送，不作为独立账本事实持久化。
- 上游是否支持 Responses 取决于实际供应商和网关；不支持时应在配置或首次使用阶段明确失败。
- 所有模型可以被视为具备 Responses 能力，但这不等于旧配置默认切换到 Responses；缺少协议选择的配置继续使用 Chat Completions。
- Responses 的完整 reasoning 文本沿用现有展示方式；opaque 续接状态与其分开保存，不进入可见推理文本。
- Responses 隐藏续接状态复用现有 assistant 消息和工作记忆持久化链路，以内部 JSON 保存，不新增独立旁路账本，也不改变公开消息契约。
- run 执行期间不冻结模型或协议配置；每次模型调用使用当时解析出的模型、API 和协议，隐藏续接状态只在三者均匹配时复用。
- 现有模型回退机制保留，并允许在工具循环进行中触发；协议本身不新增默认优先级，跨协议 fallback 时从标准化消息重建请求。
- 首版不支持多模态输入和结构化输出，后续能力必须作为独立规格引入。
