# Implementation Plan: Dual LLM Protocol, MCP Modernization & Live Tool Streaming

**Branch**: `031-dual-llm-protocol` | **Date**: 2026-11-22 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `specs/031-dual-llm-protocol/spec.md`

## Summary

本次升级分三条主线，按依赖顺序交付：

1. 将平台升级到 Java 21、Spring Boot 4.2 和 Spring AI 2.1，修复现有 Chat Completions、工具、HITL、工作记忆与 MCP 的编译和行为回归。
2. 在 API 连接层增加平级协议配置，引入 Chat Completions / Responses 双适配器；Responses 首版只覆盖文本、reasoning、工具调用、流式与 usage，并通过隐藏工作记忆字段跨工具轮次和 HITL 保存 opaque 续接状态。
3. 将 MCP Client 升级为旧协议/MODERN 自动协商的异步客户端，补齐按服务冷却、局部快照刷新、Prompts/Completions、InputRequired HITL 和 progress；同时补齐 Chat Completion 与 Responses 共用的累计工具入参流式展示。

实施必须保持现有 Execution Ledger、Session Working Memory、Session Search、HITL 与公开 SSE/UI 语义稳定，不新增 MCP Server 对外能力。

## Technical Context

**Language/Version**: Java 21；TypeScript 5.7；React 19

**Primary Dependencies**:

- Spring Boot 4.2
- Spring AI 2.1.0（OpenAI Chat Completions + Responses）
- Spring AI MCP Client / MCP Java SDK 2.2 兼容线
- MyBatis + MyBatis-Plus（实施首步锁定 Spring Boot 4 兼容版本）
- React 19、Vite 6、Vitest 4、Zustand

**Storage**:

- MySQL：API/模型/MCP 配置、工作记忆、Execution Ledger、HITL
- 运行期内存：MCP 服务冷却、局部能力快照、tool delta / progress 合并状态
- 不新增 Responses 独立旁路表；opaque 续接状态附在工作记忆消息行

**Testing**:

- Java：Maven + JUnit 4 现有测试体系；新增测试保持当前风格
- UI：Vitest + Testing Library
- 验证：`mvn clean test-compile`、定向 Maven 测试、定向/全量 `pnpm test`、`pnpm build`

**Target Platform**: Windows/Linux 上的 Spring Boot Web 服务 + React Web UI

**Project Type**: 多模块后端 Web 服务 + 单页 Web 前端

**Performance Goals**:

- Tool delta 与 MCP progress 合并节流，单连接事件频率不超过约 20 帧/秒
- MCP 能力通知采用局部、去抖、原子快照刷新；不触发全局客户端重建
- 工具入参展示不得阻塞模型流、工具执行或最终账本写入

**Constraints**:

- 不改变现有 Execution Ledger 作为执行事实唯一来源
- 不替换 HITL、Working Memory、Session Search
- 不交付 MCP Server、hosted tools、服务端 Conversation、多模态或结构化输出
- 不保存逐帧 tool delta / MCP progress
- Responses opaque 状态不得进入日志、公开 API、时间线、LTM 或检索
- 一个 model/API/协议组合只复用自己匹配的 opaque 状态

**Scale/Scope**:

- 后端 6 个业务 Maven 模块 + `Cute-agent-types`
- UI 时间线、工具卡、管理台配置页
- 仅升级 MCP Client；服务数量按现有配置规模扩展

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

`.specify/memory/constitution.md` 仍是未填写模板，没有已批准的可执行治理条款。因此本计划以仓库 `AGENTS.md` / `CLAUDE.md` 与本次用户约束作为最低门禁：

- PASS：不替换现有 HITL、Working Memory、Session Search、Execution Ledger。
- PASS：不在未确认的情况下引入多模态、结构化输出、hosted tools 或 MCP Server。
- PASS：高频 UI 事件不逐帧入库；最终工具事实仍只由账本持久化一次。
- PASS：显式协议选择，不按模型名猜测；无显式 fallback 时禁止隐式跨协议切换。
- PASS：MCP 故障按服务隔离，不扩大为全局任务失败。
- PASS：不执行 `git add`、`git commit`、`git push`，不触碰无关未提交改动。

## Project Structure

### Documentation (this feature)

```text
specs/031-dual-llm-protocol/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── admin-config-api.md
│   └── stream-events.md
└── checklists/
    └── requirements.md
```

`tasks.md` 由后续 `$speckit-tasks` 生成，不在本阶段创建。

### Source Code (repository root)

```text
Cute-agent-api/
└── src/main/java/org/wwz/ai/api/dto/
    ├── AiClientApiRequestDTO.java
    ├── AiClientApiResponseDTO.java
    ├── AiClientToolMcpRequestDTO.java
    └── AiClientToolMcpResponseDTO.java

Cute-agent-case/
└── src/main/java/org/wwz/ai/application/
    ├── catalog/api/
    ├── catalog/mcp/
    ├── agent/askuser/
    └── agent/stream/

Cute-agent-domain/
└── src/main/java/org/wwz/ai/domain/agent/
    ├── catalog/model/
    ├── memory/
    ├── runtime/llm/
    ├── runtime/askuser/
    ├── runtime/tool/mcp/
    └── runtime/agent/

Cute-agent-infrastructure/
└── src/main/java/org/wwz/ai/infrastructure/
    ├── adapter/repository/
    ├── dao/
    ├── llm/springai/
    └── mcp/

Cute-agent-trigger/
└── src/main/java/org/wwz/ai/trigger/http/
    ├── admin/
    └── agent/

Cute-agent-app/
└── src/main/resources/
    ├── db/schema.sql
    └── mybatis/mapper/

ui/src/
├── components/Dialogue/tools/
├── components/ChatView/
├── services/
├── types/
└── utils/chat/

db/migrations/
└── 20261122_dual_llm_mcp_streaming.sql
```

**Structure Decision**: 保持现有 DDD 分层和前后端单体仓库结构。Responses/MCP 协议细节留在 infrastructure，domain 只暴露供应商无关请求、能力快照和工具执行端口；UI 通过现有 SSE 时间线链路消费新增字段。

## Phase 0 Research Output

见 [research.md](./research.md)。所有技术未知已在计划层收敛为明确决策；实现首步仍需通过依赖树解析和干净编译验证目标版本在当前环境可获取。

## Phase 1 Design Output

- 数据模型：[data-model.md](./data-model.md)
- 管理台契约：[contracts/admin-config-api.md](./contracts/admin-config-api.md)
- 流式事件契约：[contracts/stream-events.md](./contracts/stream-events.md)
- 端到端验证：[quickstart.md](./quickstart.md)

## Implementation Strategy

### Workstream 1 - Platform Upgrade Baseline

1. 升级父 POM：Spring Boot 4.2、Spring AI BOM 2.1.0，并解析 Spring Boot 4 兼容的 MyBatis / MyBatis-Plus / MySQL connector。
2. 修正 Spring AI 2.x 明确破坏点，包括已删除的 `internalToolExecutionEnabled(false)` 与 MCP Java SDK 2.x 包/方法变化。
3. 先跑 `mvn clean test-compile`，再跑现有 Chat Completion、工具、HITL、工作记忆和 MCP 定向测试。
4. 在平台迁移未稳定前不叠加 Responses、MCP 行为和 UI 新功能。

### Workstream 2 - LLM Protocol Configuration and Probe

1. `ai_client_api` 增加 `api_mode` 与 `responses_path`；旧行默认 `chat_completions`。
2. 管理台 DTO、MyBatis mapper、domain model、repository 与 UI 表单同步增加协议和路径字段。
3. `ai_client_model` 增加 Responses 探测状态；仅 Responses API 下启用模型前要求探测通过。
4. 探测使用当前模型发出最小、无工具的 Responses 请求，记录成功、时间与脱敏错误。

### Workstream 3 - Protocol Adapter Split

1. 将 `SpringAiLlmCompletionAdapter` 拆成协议无关门面加两个内部适配器：Chat Completions adapter 与 Responses adapter。
2. 使用模型绑定携带的协议做确定性路由；禁止按模型名或 URL 猜测。
3. 保留现有 `LlmCompletionPort`、`LlmRequest`、`LlmResponse`、`LlmStreamEvent` 作为 domain 契约。
4. 在基础设施适配层内部使用 Spring AI 2.1 `MessagePart` / reasoning / tool-call 能力，不重构领域消息模型。
5. 移除旧 `internalToolExecutionEnabled(false)`，继续由 Cute Agent 自己执行工具循环。

### Workstream 4 - Responses Continuation and Fallback

1. `Message` / `WorkingMemoryMessage` / `ai_agent_working_memory_message` 增加隐藏 `provider_state_json`。
2. 仅 Responses assistant 消息写入 opaque 状态；Chat Completions 保持为空。
3. hydrate 时恢复状态；下一次调用仅在 `model + apiId + protocol` 匹配时复用，否则从标准化消息重建。
4. run 进入终态后清空未完成续接状态。
5. 缺失、损坏或不匹配时 fail closed，不重新伪造推理或自动跨协议续接。
6. 保留当前按 LLM 调用触发的模型 fallback；跨协议 fallback 从标准化消息重建新请求。

### Workstream 5 - MCP Client Modernization

1. 将 `McpClientRuntime` 从单一同步客户端改为异步优先运行时，并保留同步兼容门面。
2. 支持 `SHARED`、`PER_REQUEST`、`CUSTOM` 客户端作用域；旧配置默认 `SHARED`。
3. 旧协议/MODERN 协议由 SDK 自动协商；保留 SSE、STDIO、Streamable HTTP。
4. 扩展能力快照为 Tools / Resources / Prompts / Completions，并按 `mcpId` 原子替换。
5. 增加必需能力校验、服务级冷却与异步恢复探测。
6. 订阅列表变更通知；通知去抖、合并、局部刷新，在途任务持有旧快照引用。
7. 将 MCP `InputRequiredResult` 映射到现有 AskUserQuestion/HITL，resume context 保存 requestState。
8. 取消传播覆盖 MCP 调用与 progress 订阅；迟到回调由 run/toolCallId 门禁丢弃。

### Workstream 6 - MCP Prompts and Progress

1. 扩展 `McpToolExecutor` 或引入相邻领域端口，提供 Prompts/Completions 的发现、读取和显式选择。
2. 管理台增加 Prompt 浏览、参数补全和预览；不得自动注入系统提示词。
3. 将 MCP progress 映射为现有工具卡字段，不新增持久化事实。
4. 冷却状态与缺失能力通过管理台和明确工具调用返回，不使用全局故障横幅。

### Workstream 7 - Live Tool Argument Streaming

1. `StreamResponseHandler` 在累计 `LlmToolCall` 参数时按稳定 key 发送 `tool_call_delta`。
2. Chat Completions 与 Responses 映射到同一累计参数事件。
3. 使用 50ms 节流或累计阈值合并高频 delta；并发生成时按 `toolCallId` / 临时 stream key 独立。
4. 参数未完整时只展示；完整后才进入 `ToolExecutionPipeline`。
5. 发送前执行字段名脱敏和长度限制；实际执行继续使用完整参数。
6. 前端沿用 `ToolArgStreamPreview` / `ToolArgStreamCard`，完善原始 JSON、结构化摘要、最终格式化和并行卡重绑。

### Workstream 8 - Verification and Rollout

1. 先验证旧 Chat Completions、现有 MCP、HITL 与 Replay 不回归。
2. 再验证 Responses 单轮、工具轮次、reasoning、HITL 恢复、usage 与 fallback。
3. 再验证 MCP 旧/MODERN、作用域、冷却、动态刷新、Prompts、InputRequired、progress 和取消。
4. 最后验证双协议并行工具入参流、脱敏、长度限制与前端性能。
5. 部署保持向后兼容：旧配置无需迁移即可启动；Responses 和新增 MCP 字段均可为空或使用默认值。

## Cross-Cutting Rules

- 协议和 MCP SDK 类型只出现在 infrastructure；case/domain 不直接依赖 Spring AI/MCP SDK。
- 所有新增配置字段必须有默认值或 null-safe 兼容路径。
- 所有外部状态恢复必须 fail closed，并保留脱敏诊断信息。
- 所有新增 UI 字段必须先兼容历史 replay；历史没有字段时按旧行为渲染。
- 高频实时事件不得改变历史事实数量，历史仍按最终 ToolInvocation / Ledger 重建。

## Risks and Mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| Spring Boot 4 / Spring AI 2.1 依赖兼容面大 | 编译或现有测试大面积失败 | 先做独立平台升级门禁，不与新行为混合提交 |
| MCP Java SDK 2.x API 变化 | 当前同步实现无法直接编译 | 先建立最小适配层和端到端旧协议回归，再迁移异步 |
| opaque reasoning 状态泄漏或误复用 | 安全或工具链错误 | 工作记忆隐藏字段、状态匹配键、fail closed、日志脱敏 |
| tool delta 高频导致 UI/SSE 压力 | 卡顿或事件风暴 | 50ms 合并、逐工具卡、前端 rAF 自动滚动、不逐帧入库 |
| MCP 通知触发全局 reload | 客户端重建和任务抖动 | 按服务快照原子替换；在途任务持旧快照 |
| 旧配置被新字段默认值改变 | 现网行为回归 | DB 默认 Chat Completions / SHARED / 自动协议 |

## Complexity Tracking

| Added Complexity | Why Needed | Simpler Alternative Rejected Because |
|---|---|---|
| 双协议适配层 | Chat Completions 与 Responses 请求/响应模型不同 | 在单个适配器内 if/else 会让流式、reasoning 和工具语义继续耦合 |
| Responses opaque 状态 | 无状态 Responses 工具轮次和 HITL 恢复需要原样回传 | 只存可读 reasoning 会丢失签名、item 顺序和供应商状态 |
| 异步 MCP Client | 并发、progress、取消与动态能力需要非阻塞语义 | 继续同步加全局锁无法可靠支持新协议能力 |
| 局部 MCP 快照 | 动态通知与在途任务必须隔离 | 全局 reload 会影响无关服务和在途调用 |

## Post-Design Constitution Check

- PASS：设计没有替换 Execution Ledger、Working Memory、HITL 或 Session Search。
- PASS：公开历史仍以最终工具事实与账本投影为准，实时 delta/progress 不持久化。
- PASS：Responses 与 MCP opaque 状态均有匹配键、可见性边界和 fail-closed 行为。
- PASS：MCP 仅升级 Client，没有引入未确认的 Server 交付。
- PASS：计划保持向后兼容默认值，并要求先完成平台升级门禁再开发新行为。

## Phase Completion

Phase 0 和 Phase 1 设计产物已定义。下一步由 `$speckit-tasks` 将工作流拆成可执行、依赖有序的任务清单。
