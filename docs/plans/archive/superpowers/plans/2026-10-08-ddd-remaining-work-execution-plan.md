# Reactor-agent 剩余 DDD 收敛执行计划

## 文档状态

- 状态：待分派执行
- 适用范围：Java 后端 Maven 多模块
- 前置计划：`docs/superpowers/plans/2026-10-08-ddd-convergence-implementation-plan.md`
- 本文只描述当前工作区已经完成初步迁移后的剩余工作，不回滚已有改动。

## 1. 当前基线

### 1.1 已完成并通过的方向

- Trigger 不再直接 import Infrastructure。
- Case 不再直接 import Infrastructure。
- Catalog/Admin 已按 model、mcp、skill、subagent、capability 拆成 Case capability。
- Browser Relay 已拆成 Trigger WebSocket 适配、Case 编排、Domain policy/port、Infrastructure connection registry。
- Qdrant、ES、Embedding、JDBC、Spring AI、MCP SDK 主技术实现已迁移到 Infrastructure。
- Chat Model 已从 `ledger/entity` 移入 `domain/agent/rag/model/chatmodel`，PO/DAO/Repository 已分离。
- Data Query legacy data/request/response 主链路已迁移到 RAG model、Case command/result、Trigger VO/mapper 和 Infrastructure JDBC model。
- Auth 已迁移为 Case Command/Result + Trigger DTO/Response mapper。
- Agent Request / GPT Query / Stream Response / EventResult 已迁移为 Runtime Command/Stream、Case Frame、Trigger VO。
- Domain 主源码已无 MyBatis、MyBatis-Plus、ES、Qdrant、OkHttp、Spring AI、MCP SDK、WebFlux import。
- Domain POM 已移除上述主要技术依赖；Infrastructure POM 已显式声明技术实现依赖。

### 1.2 当前必须诚实保留的风险

- 工作区尚未提交，包含大量跨批次未提交修改；任何 Agent 不得 reset、clean、checkout 或覆盖其他 Agent 文件。
- `reactor-tool/autobots.db-shm`、`reactor-tool/autobots.db-wal` 是已有运行产物，不属于本计划。
- 当前完整编译可通过，但旧 replay / working-memory 集成回归仍需单独收口。
- Domain 仍保留 Spring 注解、`ReactorConfig`、部分 `domain/agent/service/execute/**` 和 imagegeneration legacy；这些是后续批次，不得通过新增兼容桥继续扩张。

## 2. 剩余任务总表

| 批次 | 任务 | 负责人 | 前置 | 是否可并行 |
|---:|---|---|---|---|
| R0 | 建立当前最终静态基线和工作区快照 | Coordinator | 无 | 不可，先执行 |
| R1 | 收口 ReplayProjector / working-memory 回归 | Agent Replay | R0 | 可与 R2、R3 并行，但不得改同一文件 |
| R2 | 清理 Image Generation legacy 契约 | Agent Image | R0 | 可与 R1、R3 并行 |
| R3 | 清理 Runtime 配置与剩余执行策略包 | Agent Runtime | R0 | 可与 R1、R2 并行；不得改 Agent Stream 核心文件 |
| R4 | Ledger 充血模型和聚合行为 | Agent Ledger | R1 基本稳定 | 不与 R1 并行 |
| R5 | API Service interface 与 Trigger Controller 职责收敛 | Agent API | R0 | 可与 R1、R2、R3 并行 |
| R6 | LLM/MCP/RAG model 不可变性与大型 Infrastructure Registry 拆分 | Agent Contracts | R1、R2、R3 后 | 可拆两个子 Agent，不得改 LLM 主循环 |
| R7 | Legacy 零引用、PO/DAO 命名统一、最终 POM 审计 | Agent Final | R1-R6 完成 | 最后单人执行 |
| R8 | 全量回归和最终只读 DDD 审计 | Coordinator + Audit Agent | R7 | 不可，最后执行 |

## 3. R0：最终静态基线

### 负责人

Coordinator。

### 任务

1. 记录 `git status --short`、`git diff --stat`，不修改或清理已有未提交文件。
2. 顺序执行：

```powershell
mvn -pl Reactor-agent-app -am -DskipTests compile
mvn -pl Reactor-agent-app -am test-compile '-DskipTests=false'
```

3. 运行当前架构扫描：

```powershell
rg "org\.wwz\.ai\.infrastructure" Reactor-agent-trigger/src/main/java Reactor-agent-case/src/main/java
rg "org\.apache\.ibatis|com\.baomidou|org\.elasticsearch|io\.qdrant|okhttp3|org\.springframework\.ai|io\.modelcontextprotocol|org\.springframework\.web\.reactive|reactor\.core\.publisher" Reactor-agent-domain/src/main/java
```

4. 记录当前失败测试的准确类名、断言和文件，不把旧报告当作当前结果。

### 交付

- `baseline.md` 或 Agent 回报中的当前扫描结果。
- 明确 R1-R7 的文件冲突表。

## 4. R1：ReplayProjector 与 Working Memory 回归

### 目标

修复 Agent Stream 契约迁移后已有回放和工作记忆行为差异，保持 Execution Ledger 为唯一执行事实来源，不引入旧 message ledger 或第二套 transcript 主路径。

### 独占文件范围

- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/**`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/replay/**`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/**` 中直接涉及 working-memory hydrate/persist 的文件
- 相关 App 测试：`ReplayProjectorTest`、`ReactExecutionLedgerIntegrationTest`、`PlanSolveExecutionLedgerIntegrationTest`、`SessionContextMemoryIntegrationTest`、history/replay tests

### 已知失败

- `ReplayProjectorTest`：planning/file projector 断言。
- `ReactExecutionLedgerIntegrationTest`：planner round 断言。
- `SessionContextMemoryIntegrationTest`：旧 `historyDialogue` 注入断言。

### 约束

- 先确认失败是预期契约迁移差异还是回归；禁止直接修改断言以“变绿”。
- 明确默认 working-memory hydrate、legacy debug `historyDialogue` 和 UI history replay 的边界。
- 不修改数据库表结构、状态编码、Mapper XML 或主账本表语义。

### 验收

```powershell
mvn -pl Reactor-agent-app -am test '-Dtest=ReplayProjectorTest,ReactExecutionLedgerIntegrationTest,PlanSolveExecutionLedgerIntegrationTest,SessionContextMemoryIntegrationTest' '-DskipTests=false'
```

## 5. R2：Image Generation legacy 收敛

### 目标

将工作台图片生成从 `domain/agent/reactor/model/imagegeneration/**` 和 `domain/agent/reactor/service/imagegeneration/**` 迁入明确的 image capability，不继续使用 `reactor` 作为主链路目录。

### 独占文件范围

- Domain `runtime/tool/common/ImageGenerationTool.java`、`runtime/ReactorRuntimeDependencies.java` 中 image port 字段
- Domain `reactor/model/imagegeneration/**`
- Domain `reactor/service/imagegeneration/**`
- Infrastructure `reactor/service/impl/WorkspaceImageGenerationServiceImpl.java`、`gateway/ReactorImageGenerationGateway.java`、`imagegeneration/**`
- Trigger `AgentImageGenerationController.java` 及 image VO mapper
- Image generation tests

### 目标包

```text
domain/agent/image/model/
domain/agent/image/port/
domain/agent/image/service/
case/application/agent/image/
trigger/http/agent/image/
infrastructure/imagegeneration/
```

### 约束

- HTTP DTO/VO 不进入 Domain。
- Domain Port 不暴露 OkHttp、Spring AI、文件服务客户端或 DAO/PO。
- 保留图片生成、历史分页、批量持久化、文件上传和错误码行为。

## 6. R3：Runtime 配置与执行策略收敛

### 目标

清理 `domain/agent/reactor/config/ReactorConfig` 对大量 Runtime/Infrastructure/Case 的穿透，以及 `domain/agent/service/execute/**` 作为 Case 主链路真实实现的结构问题。

### 独占文件范围

- `domain/agent/reactor/config/ReactorConfig.java`
- `domain/agent/runtime/**` 中直接读取 ReactorConfig 的配置适配点
- `domain/agent/service/execute/**`
- Case `application/agent/execute/**` 仅在接口迁移必需时修改
- App runtime config wiring

### 目标结构

```text
domain/agent/runtime/config/        纯运行时配置值模型/Port
case/application/agent/execute/     应用策略和流程编排
infrastructure/runtime/             外部客户端和配置绑定
app/config/reactor/                 Bean 装配
```

### 约束

- 不重写 ReAct/PlanSolve 主循环。
- 不把配置 Bean 直接作为 Domain 业务对象扩散。
- 如果保留 Spring 注解作为过渡，必须有删除条件和边界测试。
- 不与 R4 同时修改 `AgentContext` 或 Ledger 核心实体。

## 7. R4：Ledger 充血模型和聚合行为

### 目标

让 Ledger Entity / Aggregate 真正承载状态规则，Application Service 不再重复实现状态判断。

### 独占文件范围

- `domain/agent/ledger/entity/DialogueSession.java`
- `domain/agent/ledger/entity/DialogueRun.java`
- `domain/agent/ledger/entity/LlmInvocation.java`
- `domain/agent/ledger/entity/ToolInvocation.java`
- `domain/agent/ledger/entity/ArtifactRecord.java`
- 新增 `domain/agent/ledger/model/aggregate/**`
- 对应 Domain service、Ledger Repository mapping 和 behavior tests

### 必须落地的行为

```text
DialogueSession.bindOwner()
DialogueSession.rename()
DialogueSession.startRun()
DialogueSession.finishRun()
DialogueSession.recordFailedRun()
DialogueRun.start()
DialogueRun.finishSuccess()
DialogueRun.finishFailed()
DialogueRun.finishStopped()
DialogueRun.isTerminal()
```

### 约束

- 数据库整数状态在 Infrastructure mapping 层转换，不能改状态编码。
- 聚合行为测试先于 Application Service 调整。
- 不能把 AgentContext 改成持久化聚合。
- 不能修改 Ledger 表结构或新增第二套账本。

## 8. R5：API Service interface 与 Trigger Controller 收敛

### 目标

API 模块只保留 DTO/validation/外部契约；Trigger Controller 不再同时承担旧 API service implementation 和新 Case Application Service 两套角色。

### 独占文件范围

- `Reactor-agent-api/src/main/java/org/wwz/ai/api/I*Service.java`
- `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/*Controller.java`
- `trigger/http/**/mapper/**`
- API/Trigger boundary tests

### 约束

- 先全仓检索 API interface 消费者，再逐个删除或迁入 Case/Application interface。
- 保持 HTTP 路径、DTO 字段、Response code/info/data 格式。
- Auth 的 `IAuthService` 已完成迁移，可作为模板。
- 不修改 Controller 的业务实现为另一种业务逻辑；只清理接口归属和映射层。

### 验收

```powershell
rg "implements IAi.*AdminService" Reactor-agent-trigger/src/main/java
rg "org\.wwz\.ai\.api\.(dto|response)" Reactor-agent-case/src/main/java
```

## 9. R6：跨 Adapter 契约稳定性与拆分

### R6A：LLM/RAG Contract Model

- 将 `LlmRequest`、`LlmResponse`、`LlmMessage`、`LlmToolDefinition`、RAG request/result 的 `@Data + setter` 改为不可变构造/record 或防御性复制。
- 不改变字段语义和序列化外部协议。
- 专属文件：`domain/agent/runtime/llm/{LlmRequest,LlmResponse,LlmMessage,LlmToolDefinition}.java`、`domain/agent/rag/model/**`、相应 tests。

### R6B：MCP Registry 拆分

- 保持 `McpToolExecutor` Port 不变。
- 将 Infrastructure `McpRegistry` 拆成：配置加载、Runtime lifecycle、Tool discovery/invocation、Resource discovery/read、Cache policy。
- `Object args` 和自由字符串结果只有在新增 typed model 后才替换；不要一次改变 MCP 外部工具结果格式。
- 专属文件：`infrastructure/mcp/**` 和 MCP tests。

R6A 与 R6B 可并行，但不要同时修改 `McpToolExecutor`、`LlmCompletionPort` 定义。

## 10. R7：最终 POM、PO/DAO 和 Legacy 收口

### 目标

由一个 Agent 统一做最终结构审计和命名收口，避免多个 Agent 改同一 POM/扫描规则。

### 任务

1. 清理 Domain POM 中仍无源码依据的技术库。
2. 确认 Infrastructure POM 对 Spring AI/Qdrant/ES/OkHttp/MyBatis/AutoService 有直接依赖。
3. 统一 PO 命名：旧 `dao/po/AiClientApi.java`、`AiClientModel.java`、`AiClientToolMcp.java` 等按 context-first 迁移为 `*PO`，同步 DAO/XML/Repository。
4. 统一 DAO 命名规则：数据库 DAO 使用 `I{Name}Dao`；Mapper 只作为 MyBatis 技术命名，不能让 Domain 看见。
5. 删除无消费者的 legacy `EventMessage`、`AutoBotsResult`、image/config 旧包；有消费者的必须登记剩余引用和删除条件。
6. 增加最终静态守卫：

```text
Domain 禁止技术 import
Case/Trigger 禁止 Infrastructure import
Case 禁止 API DTO/Response import
Trigger 不得 implements 旧 API Service
DAO/Mapper/PO 不得返回 Domain persistence entity
Domain/Case 不得新增 reactor legacy 引用
```

## 11. R8：最终验证和审计循环

### 顺序命令

```powershell
mvn -pl Reactor-agent-app -am -DskipTests compile
mvn -pl Reactor-agent-app -am test-compile '-DskipTests=false'
```

### 验收门槛

- 所有 BoundaryTest 真实执行并通过。
- 完整编译通过。
- Domain 回归通过；已知 Logback 环境失败必须先修复或明确归档为独立环境问题。
- Replay/working-memory 失败项归零。
- Case/Trigger/Infrastructure 不再引用已删除 legacy 契约。
- Domain POM 不再携带 Infrastructure 技术依赖。
- 每个 RAG/LLM/MCP/Browser/Auth/Agent Stream Port 都有 fake/contract test。
- Ledger 聚合行为测试覆盖所有状态转移和不变量。

### 审计循环

每个 R1-R7 批次完成后：

1. 只读 Agent 扫描包树、imports、POM、Mapper、测试。
2. Coordinator 对照本计划更新剩余清单。
3. 只将不重叠问题派给下一批 Agent。
4. 最后一轮不得再产生新的 `reactor/service`、`reactor/model`、`util/common` catch-all 主逻辑。

## 12. Agent 通用提示词

```text
不要询问用户，按计划中的推荐方案执行。
先读根 CLAUDE.md、目标模块 CLAUDE.md、DDD skill 和本计划对应章节。
不回退工作区已有改动，不运行 git reset/clean/checkout，不提交 commit。
只修改任务范围和直接测试；不跨批次修改共享核心文件。
不修改数据库 schema、HTTP path、状态编码或 Execution Ledger 表语义。
先建立/修复针对性测试，再改实现；测试必须能真实执行。
完成后报告修改文件、包结构、行为保持、命令结果、残余引用和冲突文件。
```
