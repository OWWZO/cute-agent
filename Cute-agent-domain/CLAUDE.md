[根目录](../CLAUDE.md) > **ai-agent-station-study-domain**

# ai-agent-station-study-domain 模块

## 模块职责

核心业务逻辑层，包含领域模型、领域服务、仓储接口定义。当前 Agent 有界上下文已按 `runtime / ledger / memory / rag` 收敛核心能力，并仅保留少量 `service` / `cute` 延期契约与策略节点。

Cute Phase 1 之后，本模块不再承载 legacy HTTP controller，也不再承载低风险 Spring 装配类型；这些职责分别回到 `trigger` 与 `app`。当前收敛阶段新增 `ai-agent-station-study-case` 作为应用编排层，`domain` 对外优先保留领域模型、领域服务、仓储端口与外部能力 port 定义，不再新增 HTTP / SSE 协议适配职责。

---

## 入口与启动

本模块为纯业务逻辑模块，无启动类，由 app 模块启动时扫描加载。

---

## 对外接口

### 领域服务接口
| 接口 | 职责 |
|-----|------|
| `IRagService` | RAG 检索服务 |
| `GptQueryAgentRequestFactory` | 浏览器 GptQueryReq → 运行时 AgentRequest 翻译 |
| `DataAgentQueryService` | 数据问答运行时查询服务 |
| `ExecutionLedgerQueryService` | 执行账本查询服务 |

### 执行策略工厂
| 工厂 | 职责 |
|-----|------|
| `DefaultAutoAgentExecuteStrategyFactory` | 自动 Agent 执行策略工厂 |
| `DefaultFlowAgentExecuteStrategyFactory` | 流程 Agent 执行策略工厂 |
| `DefaultArmoryStrategyFactory` | 装配策略工厂 |

---

## 关键依赖与配置

### 核心依赖
- `spring-ai-starter-model-openai`: Spring AI OpenAI 支持
- `spring-ai-starter-mcp-client-webflux`: MCP 客户端
- `mybatis-plus-spring-boot3-starter`: MyBatis-Plus
- `xfg-wrench-starter-design-framework`: 扳手设计模式框架
- `clickhouse-jdbc`: ClickHouse 支持
- `elasticsearch-rest-high-level-client`: ES 客户端
- `okhttp/okhttp-sse`: HTTP/SSE 客户端

---

## 数据模型

### 实体 (Entity)
- `AgentExecuteResultEntity`: Agent 执行结果
- `ArmoryCommandEntity`: 装配命令
- `ExecuteCommandEntity`: 执行命令
- `ExecutionPlanStep`: 执行计划步骤
- `JoyAgentEvent`: Agent 事件

### 值对象 (VO)
- `AiAgentVO`: Agent 值对象
- `AiClientVO`: 客户端值对象
- `AiClientApiVO`: API 值对象
- `AiClientAdvisorVO`: Advisor 值对象
- `AiClientModelVO`: 模型值对象
- `AiClientSystemPromptVO`: 系统提示词值对象
- `AiClientToolMcpVO`: MCP 工具值对象
- `AiAgentTaskScheduleVO`: 任务调度 VO
- `AiAgentClientFlowConfigVO`: 流程配置 VO
- `AiRagOrderVO`: RAG 订单 VO

### 枚举
- `AiAgentEnumVO`: Agent 类型枚举
- `AiClientTypeEnumVO`: 客户端类型枚举

### Cute 包模型
- `AgentRequest`: Agent 请求
- `AgentContext`: Agent 上下文
- `BaseAgent`: Agent 基类
- `PlanningAgent`: 规划 Agent
- `ReactImplAgent`: ReAct 实现
- `SummaryAgent`: 总结 Agent
- `AgentState`: Agent 状态枚举
- `AgentType`: Agent 类型枚举

### Cute Phase 1 边界
- legacy `/1/**`、`/data/**` controller 已迁到 `ai-agent-station-study-trigger`
- `ReplayProjectorAutoConfiguration`、`DataAgentInitRunner`、`Es7HighLevelClientConfig` 已迁到 `ai-agent-station-study-app`
- execution ledger 只在本模块定义 `IExecutionLedgerReadRepository`、`IExecutionLedgerWriteRepository` 端口，由 `infrastructure` 提供生产实现
- run / LLM / tool / artifact 查询统一经 `IExecutionLedgerReadRepository`；写端口只保留写操作与按 `runId` 读取 run、分页、撤销锁等不同语义能力
- `CuteConfig` 仍是过渡态共享配置契约，本期仅允许通过测试和文档锁边界，不做物理迁移

### Cute Phase 2A 边界
- `domain` 不再承载 Cute `@Mapper`、`BaseMapper` 或 `org.wwz.ai.domain.agent.cute.mapper.*`
- chat-model 元数据通过 `IChatModelMetadataRepository` 端口访问持久化，`ChatModelInfoService`、`ChatModelSchemaService` 不再继承 `ServiceImpl`
- `SessionContextMemoryService`、`IWorkspaceImageGenerationService` 仍在 `domain` 定义接口，但其基于 DAO 的技术实现已下沉到 `infrastructure`
- tool-output 读写与 execution ledger 持久化协作统一依赖 `infrastructure.dao.cute.*`
- **执行事实主路径是 Execution Ledger**；跨轮 LLM 工作记忆默认 hydrate 自 `working_memory_*` 投影表（`SessionWorkingMemoryService`），与本轮 `Memory` 同构，服务 prompt cache
- `SessionContextMemoryService.hydrateWorkingMessages` 是账本历史 hydrate 入口；history replay 仍只读 ledger
- 不得再引入 `ai_agent_message*` 或 transcript block 四表作为运行主账本

### Channel（IM 渠道）
渠道语义全部是纯规则与端口，不依赖 Spring Web / OkHttp / MyBatis。

| 子包 | 内容 |
|------|------|
| `channel/model/` | `ChannelTarget` / `ChannelInboundEvent` / `ChannelPushResult` / `ChannelAttachmentRef` / `ChannelChatType` / `ChannelBinding` / `ChannelIdentity` |
| `channel/policy/` | 纯函数：`ChannelSessionKey`（会话键）、`ReplyWindow`（被动回复窗口）、`ChannelFrameFilter`（只认终答帧）、`ChannelUrlPolicy`（可点击链接判定）、`ChannelAttachmentFormatter`、`MarkdownToPlainText`、`TextChunker`（4000 字切块）、`ChannelUserId`（确定性平台身份） |
| `channel/port/` | `ChannelAdapter`、`ChannelBindingRepository`、`ChannelIdentityRepository`、`ChannelConnectionPort`、`ChannelQrGateway`、`ChannelActivationListener`、`ChannelInboundPort`、`ChannelBindingOwnershipPort` |

端口都定义在这里而不是 case：infrastructure 的 QQ 连接层需要调用入站编排，而
infrastructure 不能反向依赖 case。`ChannelBindingOwnershipPort` 放这里是为了让
`ConversationSessionAuthorizationService`（case）与渠道实现解耦，未启用渠道时走 `deniesAll()`。

### Agent DDD 最终边界（019）
- `trigger` 只能依赖 `case` 暴露的 dispatch / rag / query / dataagent seam
- `domain` 中禁止新增 `SseEmitter`、`new OkHttpClient`、`JdbcDataProvider`、`SpringContextHolder`、`applicationContext.getBean(...)`
- `RemoteHttpPort`、`RemoteStreamPort`、`FileArtifactPort`、`DataQueryExecutionPort`、`DataQueryMetadataPort` 是当前稳定 seam
- GPT query / dataagent bridge 已删除，新增逻辑必须优先进入 `runtime / ledger / memory / rag`
- `domain/agent/service`、`domain/agent/cute` 中剩余内容仅允许作为延期契约或策略节点，禁止继续新增 catch-all 主逻辑
- 已删除的旧 handler bridge：`AgentHandlerService`、`AgentHandlerFactory`、`PlanSolveHandlerImpl`、`ReactHandlerImpl`
- 明确延期的 legacy contract 包：`cute/config/data/**`、`cute/model/{req,response,multi,dto,imagegeneration}/**`、`cute/service/**`、`service/{execute,armory,runtime}/**`
- 延期目录必须带中文职责说明，且只允许承载已登记语义，禁止继续扩张

---

## 测试与质量

### 核心测试
- `AgentTest`: Agent 领域测试
- `AutoAgentTest`: 自动 Agent 测试
- `FlowAgentExecuteTest`: 流程执行测试
- `FixedAgentExecuteStrategyTest`: 固定策略测试
- `StepReactNodeRoutingTest`: ReAct 路由测试

---

## 常见问题 (FAQ)

**Q: 执行策略工厂的作用是什么？**
A: 工厂模式封装不同 Agent 类型的执行逻辑，支持 AutoAgent、FlowAgent 等不同执行策略的切换。

**Q: Cute 包是什么？**
A: Cute 是 Agent 执行引擎的核心实现，包含 Agent 生命周期管理、工具调用、消息处理等。

---

## 相关文件清单

### 领域服务
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/domain/agent/rag/IRagService.java` | RAG 服务接口 |
| `src/main/java/org/wwz/ai/domain/agent/rag/RagService.java` | RAG 服务实现 |
| `src/main/java/org/wwz/ai/domain/agent/runtime/GptQueryAgentRequestFactory.java` | 主聊天请求协议翻译 |
| `src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryService.java` | 数据问答稳定查询 seam |

### 执行策略
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/domain/agent/service/execute/auto/step/factory/DefaultAutoAgentExecuteStrategyFactory.java` | 自动 Agent 策略工厂 |
| `src/main/java/org/wwz/ai/domain/agent/service/execute/flow/step/factory/DefaultFlowAgentExecuteStrategyFactory.java` | 流程 Agent 策略工厂 |
| `src/main/java/org/wwz/ai/domain/agent/service/armory/node/factory/DefaultArmoryStrategyFactory.java` | 装配策略工厂 |

### Cute 核心
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/domain/agent/cute/model/req/AgentRequest.java` | 延期保留的 legacy Agent 请求契约 |
| `src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java` | Agent 基类 |
| `src/main/java/org/wwz/ai/domain/agent/runtime/agent/PlanningAgent.java` | 规划 Agent |
| `src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java` | ReAct Agent |
| `src/main/java/org/wwz/ai/domain/agent/runtime/agent/SummaryAgent.java` | 总结 Agent |
| `src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java` | Agent 上下文 |
| `src/main/java/org/wwz/ai/domain/agent/runtime/enums/AgentState.java` | Agent 状态 |
| `src/main/java/org/wwz/ai/domain/agent/runtime/enums/AgentType.java` | Agent 类型 |
| `src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java` | 执行账本查询 |
| `src/main/java/org/wwz/ai/domain/agent/memory/SessionContextMemoryService.java` | 兼容 historyDialogue 文本（调试/legacy） |
| `src/main/java/org/wwz/ai/domain/agent/memory/SessionWorkingMemoryService.java` | 跨轮工作记忆 hydrate/persist |
| `src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java` | Memory ↔ 行表投影 |
| `src/main/java/org/wwz/ai/domain/agent/cute/service/IAgentConversationService.java` | 会话服务接口 |
| `src/main/java/org/wwz/ai/domain/agent/cute/service/IAgentStreamPersistService.java` | 流式持久化接口 |

---

## 变更记录 (Changelog)

### 2026-10-27
- 新增 `channel/` 子域（model / policy / port）。原独立 `Cute-agent-channel` 模块合并回本模块。

### 2026-04-07
- 初始化模块文档
