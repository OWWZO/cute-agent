# Reactor-agent DDD 收敛实施计划

## 文档状态

- 状态：执行中
- 创建日期：2026-10-08
- 适用范围：Java 后端 Maven 多模块
- 当前模块名：`Reactor-agent-api`、`Reactor-agent-domain`、`Reactor-agent-case`、`Reactor-agent-infrastructure`、`Reactor-agent-trigger`、`Reactor-agent-app`、`Reactor-agent-types`
- 不包含：本计划不主动改造 `ui/`、`reactor-tool/`、`reactor-client/`，除非后端接口契约确实发生变化

## 1. 目标

本计划用于把当前“具备 DDD 分层骨架、但存在技术实现回流和旧契约混用”的后端，逐步收敛为边界明确的 DDD / 六边形架构。

最终目标不是单纯调整目录，而是让以下规则在代码和测试中都成立：

```text
Trigger       只负责 HTTP / SSE / Job 协议适配
API           只负责跨层接口契约和 DTO
Case          负责应用用例、事务边界和跨能力编排
Domain        负责领域规则、领域模型、Repository / Port 契约
Infrastructure 负责 DAO、PO、HTTP、ES、Qdrant、Spring AI 等技术实现
App           负责 Spring Boot 启动和 Bean 装配
Types         负责稳定的基础类型和共享内核
```

目标依赖图：

```text
                         ┌──────────────┐
                         │     app      │
                         │ 启动与装配    │
                         └──────┬───────┘
                                │
              ┌─────────────────┼─────────────────┐
              ▼                 ▼                 ▼
          trigger        infrastructure          case
        HTTP / SSE        DAO / Gateway        应用编排
              │                 │                 │
              └────────►  api  ◄┘                 │
                              ▲                   │
                              └────── domain ◄────┘
                                         │
                                       types
```

## 2. 当前基线

### 2.1 已经成立的部分

- `case` 已经承载主对话提交、Agent 执行策略、流式会话编排。
- Execution Ledger 已经存在 Repository Port：`IExecutionLedgerReadRepository`、`IExecutionLedgerWriteRepository`。
- `infrastructure` 已经存在账本 Repository Adapter。
- `UserAuthSession` 已经有 `isUsableAt`、`slideExpiryAt`、`belongsTo` 等领域行为。
- `ExecutionLedgerBoundaryTest` 可以验证账本服务不直接持有 DAO。

### 2.2 当前主要偏离

#### Trigger 直接操作 Infrastructure

以下入口仍然直接依赖 DAO / PO：

- `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/catalog/CatalogController.java`
- `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientApiAdminController.java`
- `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientModelAdminController.java`
- `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientToolMcpAdminController.java`

此外，`trigger/pom.xml` 仍直接依赖 `Reactor-agent-infrastructure`。

#### Domain 承载技术客户端

当前 `domain` 仍直接包含或依赖：

- Spring AI / `OpenAiChatModel`
- Elasticsearch `RestHighLevelClient`
- Qdrant `QdrantClient`
- MyBatis-Plus `@TableName` / `@TableLogic`
- Qdrant / ES / OkHttp 相关实现

重点文件包括：

- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmChatModelResolver.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/SchemaRecallService.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/reactor/service/QdrantService.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/ChatModelInfo.java`
- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/ChatModelSchema.java`

#### Legacy Reactor 契约仍穿透到 Case / Trigger

当前 `case` 和 `trigger` 仍直接使用：

```text
org.wwz.ai.domain.agent.reactor.model.req.*
org.wwz.ai.domain.agent.reactor.model.response.*
org.wwz.ai.domain.agent.reactor.data.*
org.wwz.ai.domain.agent.reactor.service.*
```

这些类型需要通过 Application Command、Case Stream Model、Data Query Model 或明确的 Port 逐步替代。

#### 边界测试路径过期

以下测试仍寻找旧模块名 `ai-agent-station-study-*`，当前执行会在静态初始化阶段报“无法定位项目根目录”：

- `SpringRuntimeBoundaryTest`
- `ReactorPersistenceBoundaryTest`

在边界测试修复前，不能把这些测试视为有效的架构验收门槛。

## 3. 硬性架构规则

### 3.1 模块规则

```text
trigger/src/main/java 不得 import org.wwz.ai.infrastructure
case/src/main/java 不得 import org.wwz.ai.infrastructure
domain/src/main/java 不得依赖 DAO、Mapper、PO 或技术客户端
infrastructure 必须通过 domain 定义的 Repository / Port 接口回接业务能力
app 负责 Bean 装配，不负责 HTTP 业务流程
```

### 3.2 Domain 禁止技术依赖

以下包在 `Reactor-agent-domain/src/main/java` 中应逐步归零：

```text
org.apache.ibatis
com.baomidou
org.elasticsearch
io.qdrant
okhttp3
org.springframework.ai
org.springframework.jdbc
jakarta.servlet
org.springframework.web
```

`org.springframework.stereotype`、`org.springframework.transaction` 等 Spring 注解在第一轮允许作为过渡依赖保留，避免一次性改变所有 Bean 生命周期。它们不是本计划第一阶段的阻断项，但后续可继续清理。

### 3.3 数据库规则

- 不修改现有数据库表结构。
- 不修改 Execution Ledger 的表语义和状态编码。
- 不重新接入旧消息账本。
- 不引入第二套对话主账本。
- DAO 负责 PO，Repository 负责 PO 与 Domain Model 的映射。

### 3.4 行为规则

- 现有 HTTP 路径、请求格式和响应格式默认保持不变。
- 现有 RAG 降级语义必须保持：向量不可用、ES 不可用或召回为空时仍能走既有回退路径。
- 现有 Agent 执行、工具调用、账本写入、历史回放和 LLM fallback 不能因分层迁移改变行为。

## 4. 执行原则

1. 每个阶段只解决一类边界问题，禁止顺手重构无关模块。
2. 每个阶段必须补充或修复边界测试。
3. 先建立 Port / Application Service，再移动技术实现。
4. 不允许把 DAO 从 Trigger 直接复制到 Case；Case 必须依赖 Domain Port。
5. 不允许把所有旧类型简单重命名后继续保留原耦合。
6. 不允许在多个 Agent 中同时修改同一个核心装配文件。
7. 当前工作区存在未提交修改，任何 Agent 都不得使用 `git reset --hard`、`git clean` 或覆盖其他 Agent 的修改。
8. 每个 Agent 完成后必须提交变更摘要、测试结果和未完成项。

## 5. 分阶段实施计划

## Phase 0：建立基线和边界守卫

### 负责人

Agent 0。

### 前置条件

无。该阶段必须先完成。

### 任务范围

1. 修复 `SpringRuntimeBoundaryTest` 的项目根目录检测。
2. 修复 `ReactorPersistenceBoundaryTest` 的项目根目录检测。
3. 将旧路径替换为当前模块路径：

```text
Reactor-agent-domain
Reactor-agent-infrastructure
Reactor-agent-app
```

4. 增加源码边界检查：

```text
trigger 不得 import infrastructure
case 不得 import infrastructure
domain 不得 import DAO / Mapper / MyBatis / ES / Qdrant / OkHttp / Spring AI
```

5. 不修改生产代码行为。

### 验收标准

以下测试必须真实执行，而不是在静态初始化阶段失败：

```powershell
mvn -pl Reactor-agent-app test `
  '-Dtest=SpringRuntimeBoundaryTest,ReactorPersistenceBoundaryTest,ExecutionLedgerBoundaryTest' `
  '-DskipTests=false'
```

同时执行：

```powershell
mvn -pl Reactor-agent-app -am -DskipTests compile
```

### 输出

- 当前真实违规文件清单。
- 边界测试修复结果。
- 后续阶段需要处理的违规项。

## Phase 1：收敛 Trigger 到 Case 的依赖

### 负责人

Agent 1。

### 前置条件

Phase 0 完成。

### 任务范围

#### 1. 增加 Domain Repository Port

建议接口：

```text
IAiClientApiConfigRepository
IAiClientModelConfigRepository
IAiClientToolMcpRepository
```

已有接口可以复用，但不得继续把所有配置能力堆进万能的 `IAgentRepository`。

#### 2. 增加 Infrastructure Adapter

建议实现：

```text
ApiConfigRepository
ModelConfigRepository
McpConfigRepository
```

适配器负责：

- DAO 调用。
- PO 与 Domain Model 转换。
- 配置 JSON 解析。
- 数据库异常转换。

#### 3. 增加 Case Application Service

建议服务：

```text
AiClientApiAdminApplicationService
AiClientModelAdminApplicationService
AiClientToolMcpAdminApplicationService
```

应用服务负责：

- 参数校验。
- 唯一性校验。
- 事务边界。
- LLM Catalog 缓存失效。
- MCP Runtime reload。
- 模型连接测试编排。

#### 4. 简化 Controller

以下 Controller 只能保留协议适配：

```text
CatalogController
AiClientApiAdminController
AiClientModelAdminController
AiClientToolMcpAdminController
```

Controller 不得：

- 注入 DAO。
- 构造 PO。
- 直接调用数据库。
- 负责事务。
- 直接实现 MCP reload 业务。

#### 5. 移除 Trigger 对 Infrastructure 的 Maven 依赖

从 `Reactor-agent-trigger/pom.xml` 删除：

```xml
Reactor-agent-infrastructure
```

#### 6. Browser Relay 适配

`BrowserRelayHub` 当前直接依赖 Infrastructure 的 Socket Bridge。应增加 Domain Port：

```text
BrowserRelaySocketPort
```

由 Infrastructure 实现，Trigger 只注入该 Port 或由 Case Application Service 间接使用。

### 验收标准

```powershell
rg "org\.wwz\.ai\.infrastructure" Reactor-agent-trigger/src/main/java
```

结果为空。

```powershell
rg "(Dao|PO)" Reactor-agent-trigger/src/main/java
```

不得出现 DAO / PO 字段和直接调用。

必须通过现有 Admin、Catalog、认证和模型配置回归测试。

## Phase 2：拆出 Data Query / RAG 技术适配

### 负责人

Agent 2。

### 前置条件

Phase 0 完成。建议在 Phase 1 后合入。

### 任务范围

#### 1. 定义 Domain Port

建议接口：

```text
TextEmbeddingPort
VectorSearchPort
VectorIndexAdminPort
ColumnValueSearchPort
ColumnValueIndexAdminPort
```

Port 不得暴露以下类型：

```text
Points.Filter
Points.ScoredPoint
RestHighLevelClient
QdrantClient
SearchRequest
SearchHit
```

#### 2. 移动技术实现

以下实现应移动到 Infrastructure：

```text
EmbeddingService
QdrantService
VectorService 中的 Qdrant 操作
SchemaRecallService 中的 ES 查询
ColumnValueSyncService 中的 ES 操作
ESUtil
```

建议目录：

```text
Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dataquery/
├── vector/
├── elasticsearch/
└── embedding/
```

#### 3. 保留 Domain 语义

Domain 只保留：

- 是否启用召回源的业务规则。
- 召回失败后的降级规则。
- schema 合并。
- 默认字段补全。
- 问数领域流程。

#### 4. 调整 DataAgentInitRunner

`DataAgentInitRunner` 不得直接依赖 Qdrant / ES 技术 Service。它应通过初始化 Port 或 Application Service 完成：

```text
连接健康检查
索引初始化
模型元数据刷新
能力降级
```

### 验收标准

```powershell
rg "(org\.elasticsearch|io\.qdrant|okhttp3)" `
  Reactor-agent-domain/src/main/java
```

结果为空。

必须通过：

```text
TableRagServiceFallbackTest
QdrantServiceCloudClientTest
EmbeddingServiceProxyTest
DataAgentInitRunnerRefreshTest
DataAgentCapabilityDegradeTest
```

测试需要 Mock Port，不得为了测试把 Qdrant / ES 类型重新引回 Domain。

## Phase 3：分离 Domain Model 与 Persistence PO

### 负责人

Agent 3。

### 前置条件

Phase 0 完成。

### 第一批范围：Chat Model Metadata

重点文件：

```text
ChatModelInfo
ChatModelSchema
ChatModelMetadataRepository
```

任务：

1. 新建 Infrastructure PO：

```text
AiChatModelInfoPO
AiChatModelSchemaPO
```

建议目录：

```text
Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/po/reactor/
```

2. 将 `@TableName`、`@TableLogic` 移动到 PO。
3. DAO 只返回 PO。
4. Repository 完成 PO 与 Domain Model 双向映射。
5. 修改 Mapper XML 的 `resultType` 和参数类型。

### 第二批范围：Execution Ledger

在第一批稳定后，再处理：

```text
DialogueSession
DialogueRun
LlmInvocation
ToolInvocation
ArtifactRecord
```

这一批不能改变账本语义，只能改变对象归属和映射方式。

### 验收标准

```powershell
rg "(@TableName|@TableLogic|com\.baomidou|org\.apache\.ibatis)" `
  Reactor-agent-domain/src/main/java
```

结果为空。

新增边界测试：

- DAO 不返回 `domain.entity`。
- Mapper XML 不绑定 `domain.entity`。
- Repository 能完成 PO / Domain 双向映射。
- Execution Ledger 的写入和回放行为保持不变。

禁止：

- 修改数据库表结构。
- 修改状态编码。
- 引入第二套账本。

## Phase 4：隔离 Spring AI 和 LLM 技术实现

### 负责人

Agent 4。

### 前置条件

Phase 1 完成。建议 Phase 2 的 Port 迁移稳定后再做。

### 第一阶段：隔离模型调用

在 Domain 定义技术无关契约：

```text
LlmCompletionPort
LlmRequest
LlmResponse
LlmToolDefinition
LlmToolCall
LlmUsage
```

改造 `LLM`，使其依赖 `LlmCompletionPort`，而不是依赖 Spring AI 具体类型。

在 Infrastructure 实现：

```text
SpringAiLlmCompletionAdapter
SpringAiMessageMapper
SpringAiResponseMapper
```

由 App 负责装配：

```text
SpringAiLlmCompletionAdapter -> LlmCompletionPort
```

### 第二阶段：隔离 MCP Callback

定义 Domain 侧的：

```text
DomainToolDefinition
DomainToolInvoker
```

Infrastructure 负责将它们转换为 Spring AI `ToolCallback`。

### 验收标准

```powershell
rg "org\.springframework\.ai" `
  Reactor-agent-domain/src/main/java
```

结果为空。

必须保持以下行为：

```text
ReAct askTool
Plan-Solve
LLM fallback
stream response
tool call
token usage
model catalog
```

禁止在本阶段重写 Agent 主循环。本阶段只替换 LLM 出站适配边界。

## Phase 5：清理 Legacy Reactor 契约

### 负责人

Agent 5A：Data Query Legacy。  
Agent 5B：Conversation / Stream / Image Legacy。

### 前置条件

分别依赖 Phase 2 和 Phase 1。

### 迁移目标

| 当前旧类型 | 目标位置 |
|---|---|
| `GptQueryReq` | Trigger VO 或 API Request DTO |
| `AgentRequest` | Case Application Command 或 Domain Runtime Command |
| `GptProcessResult` | Case Stream Model |
| `AgentResponse` | Case Stream Model |
| `DataAgentChatReq` | API / Case DataQuery Command |
| `NL2SQLReq` | DataQuery Domain Command |
| `ChatQueryData` | DataQuery Domain Result |
| Image Generation DTO | API / Case / Domain Port 对应模型 |

### 实施策略

1. 先创建新类型。
2. 增加显式 Mapper：

```text
GptQueryRequestMapper
DataQueryRequestMapper
AgentStreamFrameMapper
ImageGenerationCommandMapper
```

3. 修改调用方。
4. 用 grep 确认旧类型没有新增调用方。
5. 最后删除旧类型，或暂时放入明确的 `legacy` 包。

### 过渡规则

```text
legacy 包允许暂时存在
禁止新增引用
必须记录迁移负责人和剩余调用方
必须有删除条件或最终删除阶段
```

### 验收标准

```powershell
rg "domain\.agent\.reactor" Reactor-agent-trigger/src/main/java
rg "domain\.agent\.reactor" Reactor-agent-case/src/main/java
```

目标是逐步归零。

## Phase 6：补齐充血领域模型

### 负责人

Agent 6。

### 前置条件

Phase 3 完成。

### UserAccount

增加领域行为：

```text
activate()
disable()
isActive()
changePasswordHash()
changeNickname()
```

密码加密仍由 Application / Port 协作，Domain 不负责具体 BCrypt 实现。

### UserAuthSession

保留现有行为：

```text
isUsableAt()
slideExpiryAt()
belongsTo()
```

补充：

```text
revokeAt()
isRevoked()
```

### DialogueSession

增加：

```text
bindOwner(userId)
rename(title)
startRun(requestId, queryText, now)
finishRun(status, summary, now)
recordFailedRun(now)
```

领域规则：

```text
已绑定会话不能被其他用户覆盖
runCount 不得为负数
finishedRunCount 不得超过 runCount
failedRunCount 不得超过 finishedRunCount
```

### DialogueRun

增加：

```text
start()
finishSuccess(summary)
finishFailed(errorCode, errorMessage)
finishStopped(reason)
isFinished()
isTerminal()
```

数据库整数状态保持不变，在 Infrastructure 或映射层完成转换。

### PlanApproval / UserQuestion / BackgroundTask

逐步把状态转换下沉为：

```text
open()
approve()
reject()
cancel()
expire()
```

### 验收标准

- 每个状态行为都有纯单元测试。
- Application Service 只负责加载聚合、调用行为、保存聚合。
- Application Service 不重复实现状态判断。
- 不把 `AgentContext` 强行改成持久化聚合。

## Phase 7：最终收敛 Maven 依赖和目录

### 负责人

Agent 7。

### 前置条件

Phase 1 至 Phase 5 基本完成。

本阶段只能由一个 Agent 统一修改各模块 `pom.xml`。

### 目标依赖

```text
types
  不依赖业务模块

api
  只依赖 DTO / Validation 所需最小库

domain
  只依赖 types 和必要的纯业务库

case
  依赖 api + domain + types

infrastructure
  依赖 domain + types + 技术库

trigger
  依赖 api + case + types

app
  依赖 trigger + case + infrastructure
```

重点清理：

```text
trigger -> infrastructure
domain -> MyBatis
domain -> ES
domain -> Qdrant
domain -> Spring AI
domain -> OkHttp
case -> infrastructure
```

不要在这一阶段继续大规模移动 Java 文件，只清理已完成迁移后的残留依赖。

## 6. Agent 派发顺序

| 顺序 | Agent | 任务 | 是否可并行 |
|---:|---|---|---|
| 1 | Agent 0 | 修复边界测试、建立基线 | 不可 |
| 2 | Agent 1 | Catalog / Admin Trigger -> Case | 可与 Agent 2、3 并行 |
| 3 | Agent 2 | RAG / ES / Qdrant Port 化 | 可与 Agent 1、3 并行 |
| 4 | Agent 3 | Persistence PO 分离 | 可与 Agent 1、2 并行 |
| 5 | Agent 4 | Spring AI LLM Adapter | 依赖 Agent 1 |
| 6 | Agent 5A | Data Query Legacy 迁移 | 依赖 Agent 2 |
| 7 | Agent 5B | Stream / Image Legacy 迁移 | 依赖 Agent 1 |
| 8 | Agent 6 | 充血领域模型 | 依赖 Agent 3 |
| 9 | Agent 7 | Maven 依赖最终收敛 | 最后执行 |

以下文件必须指定单一负责人，禁止多个 Agent 同时修改：

```text
pom.xml
ReactorRuntimeDependencies.java
DataAgentInitRunner.java
GptQueryApplicationService.java
AgentContext.java
domain/agent/reactor/**
```

## 7. Agent 通用执行模板

派发给每个 Agent 时附加以下要求：

```text
实施约束：

1. 不回退工作区已有修改。
2. 不修改数据库表结构和外部 HTTP 路径。
3. 不改变状态编码和持久化语义。
4. 不新增对旧 legacy 包的依赖。
5. 先阅读根 CLAUDE.md 和目标模块 CLAUDE.md。
6. 只修改任务范围内的文件。
7. 先写/补行为测试，再修改实现。
8. 完成后运行指定 Maven 测试。
9. 输出修改文件、依赖变化、测试结果和未完成项。
```

## 8. 最终验收标准

### 8.1 源码边界

```powershell
rg "org\.wwz\.ai\.infrastructure" Reactor-agent-trigger/src/main/java
```

结果为空。

```powershell
rg "org\.wwz\.ai\.infrastructure" Reactor-agent-case/src/main/java
```

结果为空。

```powershell
rg "(org\.apache\.ibatis|com\.baomidou|org\.elasticsearch|io\.qdrant|okhttp3|org\.springframework\.ai)" `
  Reactor-agent-domain/src/main/java
```

结果为空。

### 8.2 Maven 编译

```powershell
mvn -pl Reactor-agent-app -am -DskipTests compile
```

### 8.3 Domain 回归

```powershell
mvn -pl Reactor-agent-domain -am test '-DskipTests=false'
```

### 8.4 Application 边界测试

```powershell
mvn -pl Reactor-agent-app test `
  '-Dtest=*BoundaryTest' `
  '-DskipTests=false'
```

### 8.5 重点功能回归

```text
AuthApplicationServiceTest
UserAuthSessionTest
ExecutionLedgerBoundaryTest
AgentExecutionLedgerRepositoryTest
ConversationSessionAuthorizationServiceTest
LlmModelCatalogTest
TableRagServiceFallbackTest
EmbeddingServiceProxyTest
DataAgentCapabilityDegradeTest
```

## 9. Definition of Done

本计划完成的判断标准不是“目录看起来像 DDD”，而是以下行为全部成立：

```text
Controller 不知道 DAO
Application Service 不知道数据库实现
Domain 不知道技术客户端
Infrastructure 只实现 Domain Port / Repository
状态转换由领域模型承担
跨上下文调用通过明确契约
每条核心规则都有行为测试
旧 legacy 契约不再扩张
边界测试真实执行并通过
完整 Maven 编译通过
```

## 10. 非目标

本计划不包含以下工作：

- 不重写 Agent 主循环。
- 不更换 Spring Boot、Spring AI、MyBatis 或数据库。
- 不修改 Execution Ledger 表结构。
- 不重新接入废弃的旧消息账本。
- 不在没有 Port 和测试的情况下直接移动技术实现。
- 不为了追求“纯 POJO Domain”而在第一轮移除所有 Spring 注解。
- 不把每个业务上下文立即拆成新的 Maven 模块。

建议先通过包和 Port 形成稳定边界，再决定是否需要进一步拆分 Maven 模块。

## 11. 包结构、文件归属与命名验收标准

本计划将“代码拆分、包分布、目录组织和命名”作为 DDD 的硬性验收项。仅通过依赖扫描而目录职责仍然混杂，不能视为完成。

### 11.1 组织原则

1. 模块边界之外，优先按 bounded context / capability 组织包；同一用例的 Command、Result、Mapper、Application Service 和测试应尽量相邻。
2. 每个目录只能表达一个稳定职责，不允许把技术实现、领域模型、外部协议 DTO 和应用编排混放在同一个 `model`、`service`、`reactor`、`util` 或 `common` 目录。
3. 新代码不得进入 `domain/agent/reactor/**`、无上下文的 `service/**` 或跨领域万能工具包；延期 legacy 必须位于明确的 `legacy` 包并登记剩余引用和删除条件。
4. 包名必须反映业务语义和职责，文件夹名、Java package、类名不得互相矛盾；迁移过程中允许保留兼容入口，但不得继续扩张旧目录。
5. 不为了形式拆分出只包含一个转发方法的空层；如果一个包同时包含多个职责，则按真实边界拆分并补对应测试。

### 11.2 固定归属

```text
domain/{context}/
├── model/aggregate/       聚合根和一致性边界
├── model/entity/          带身份和行为的实体
├── model/vo/              不可变值对象
├── service/               领域服务和领域策略
└── adapter/
    ├── repository/        IRepository：本地持久化抽象
    └── port/              IPort：外部能力抽象

case/application/{context}/{capability}/
├── I{Name}ApplicationService.java  用例入口契约
├── {Name}ApplicationService.java   用例编排实现
├── command/                         用例输入
├── result/                          用例输出
└── mapper/                          DTO/VO 与用例模型转换

infrastructure/
├── adapter/repository/              Repository 实现和 Domain ↔ PO 映射
├── adapter/port/                    Port 实现
├── dao/{context}/                   DAO 接口
├── dao/po/{context}/                以 PO 结尾的持久化对象
├── gateway/{context}/               外部 HTTP/RPC/MCP 客户端及其 DTO
├── dataquery/{capability}/          问数技术实现
└── config/                          Spring/客户端装配，不放业务规则

trigger/http/{context}/{capability}/
├── {Name}Controller.java            HTTP 协议适配
├── vo/                              RequestVO / ResponseVO
└── mapper/                          HTTP VO 与 Application Command/Result 转换

app/
├── config/                          Spring Bean 装配和启动配置
└── resources/mybatis/mapper/        XML 只绑定 Infrastructure DAO/PO
```

### 11.3 命名规则

- Domain Repository：`I{Name}Repository`；Infrastructure 实现：`{Name}Repository`。
- Domain Port：`I{Name}Port`；Infrastructure 实现：`{Name}Port` 或 `{Name}Adapter`，不得使用含糊的 `Impl`。
- DAO：`I{Name}Dao`；PO：`{Name}PO`；Mapper XML namespace 绑定 DAO，不绑定 Domain Entity。
- Application Service：`I{Name}ApplicationService` 与 `{Name}ApplicationService`；复杂流程内部节点按 `{Capability}{Step}Node` 命名。
- HTTP 入口：`{Name}Controller`；HTTP 模型使用 `{Name}RequestVO` / `{Name}ResponseVO`；外部 API DTO 不得冒充 Domain VO。
- Domain Entity / Aggregate / VO 必须分别放在对应目录，禁止用 `*VO` 命名可变请求对象或持久化对象。

### 11.4 结构性 Definition of Done

```text
同一 bounded context 的代码可以从包路径看出业务能力和技术职责
一个目录不会同时包含 Domain、Application、HTTP、DAO、PO 和外部客户端
Controller、Application Service、Domain、Infrastructure、App 各自只有一种主职责
DAO/PO/Mapper 不出现在 Domain；HTTP VO/DTO 不成为 Domain 行为输入
所有新 Port/Repository 都有对应 Adapter 和边界测试
legacy 目录只承载登记项，且没有新增引用
```
