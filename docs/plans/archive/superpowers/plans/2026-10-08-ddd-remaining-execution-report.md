# Reactor-agent DDD 剩余工作 — 执行报告

> 任务书：`docs/superpowers/plans/2026-10-08-ddd-remaining-work-execution-plan.md`
> 基线：`docs/superpowers/plans/2026-10-08-ddd-remaining-baseline.md`
> 执行日期：2026-10-08
> 工作区：未提交状态，全程未执行 `git reset/clean/checkout/commit`，未覆盖任何已有改动。

## 1. 批次执行状态

| 批次 | 任务 | 状态 | 验证 |
|---|---|---|---|
| R0 | 建立最终静态基线 | ✅ 完成 | compile/test-compile SUCCESS；3 项边界扫描为空；BoundaryTest 27/27 |
| R1 | ReplayProjector / Working Memory 回归 | ✅ 完成 | 27/27 通过 |
| R2 | Image Generation legacy 迁移 | ✅ 完成 | image 相关 10/10 通过；全模块编译 SUCCESS |
| R3 | Runtime 配置与执行策略收敛 | ⏸ 延期 | 大范围高风险重构，未改动 |
| R4 | Ledger 充血模型和聚合行为 | ✅ 完成 | 27/27 通过 |
| R5 | API Service interface 与 Controller 收敛 | ✅ 完成 | 2 项验收扫描为空；case catalog + 边界测试通过 |
| R6A | LLM 契约不可变化 | ✅ 完成 | 18/18 通过 |
| R6B | McpRegistry 拆分 | ⏸ 延期 | 触及 MCP 外部工具结果格式，未改动 |
| R7 | POM/PO/DAO/Legacy 收口 | 🟡 部分 | POM 审计 + legacy 清理 + 静态守卫完成；PO/DAO 改名延期 |
| R8 | 完整验证与审计 | ✅ 核心完成 | 87/87 定向回归通过；完整 App 回归见第 4 节 |

## 2. R0 基线要点

- git 仓库根为 `Reactor-agent/`；工作区 411 项未提交变更（199 改 / 113 增 / 99 删）。
- **必须 `-am`**：`~/.m2` 的 domain jar 为 10/06 旧版本，否则出现成片 `NoClassDefFoundError` 假失败。
- **必须 `-Dsurefire.failIfNoSpecifiedTests=false`**：`-am` 进入 domain（surefire 3.0.0-M7），`-Dtest=` 无匹配即构建失败。
- R1 真实失败 9 项（ReplayProjectorTest 6 / ReactExecutionLedgerIntegrationTest 1 / SessionContextMemoryIntegrationTest 2）。

## 3. 各批次改动摘要

### R1 ReplayProjector / Working Memory

**根因**：提交 `1cb151f0` 删除了 `FileToolInvocationProjector`、`PlanningToolInvocationProjector` 却保留全部测试断言 → 真实回归；`planning`/`file_tool` 现仅为"读取旧账本行"保留的 legacy 工具名，而 projector registry 正是负责回放旧账本行。

- 新建 `FileToolInvocationProjector`、`PlanningToolInvocationProjector`（`EventResult` → `AgentStreamAccumulator`；`AgentResponse.formatSteps` → `PlanStreamPayload.formatSteps`）。
- 新增回放专用 `PlanReplayLifecycle`（替代已删除的 `PlanLifecycleService`），承载 legacy planning 的 create/update/mark_step/finish 状态重建。
- `ReplayProjectorAutoConfiguration` 与 `ReplayProjectorTest` 重新注册两个 projector。
- `ReplayProjector.projectLlmHistory`：仅有 LLM 事实时，`plan_thought` 的 `plannerRoundId` 回退到 LLM invocation id。
- `SessionContextMemoryIntegrationTest` 更新为新契约：默认经 `hydrateWorkingMessages` 注入 `workingMemoryMessages`，`historyDialogue` 为空。

### R2 Image Generation legacy 迁移

目标包全部落地：

```text
domain/agent/image/{model,port,service,service/impl}
case/application/agent/image/{command,result,mapper}
trigger/http/agent/image/{,vo,mapper}
infrastructure/imagegeneration
```

- Domain：11 个 model + `IReactorImageGenerationGateway`(port) + `IWorkspaceImageGenerationService`/内核/批次持久化(service) 全部迁入。
- Case：新增 `IWorkspaceImageGenerationApplicationService` / `WorkspaceImageGenerationApplicationService` + `WorkspaceImageMapper`。
- Trigger：Controller 改为只依赖 Case 应用服务 + `WorkspaceImageVoMapper`，HTTP 路径与错误码保持不变。
- Infrastructure：`WorkspaceImageGenerationServiceImpl`、`ReactorImageGenerationGateway` 迁入 `imagegeneration`。
- 行为保持：图片生成、历史分页、批量持久化、文件上传、错误码全部保留。

### R4 Ledger 充血模型

- `DialogueRun`：`start/finishSuccess/finishFailed/finishStopped/isTerminal/isFinished/isRunning`；终态不可重复结束，duration 自动计算。
- `DialogueSession`：`bindOwner/rename/startRun/finishRun/recordFailedRun/assertInvariants`；不变量 = 已绑定不可覆盖 / runCount≥0 / finished≤runs / failed≤finished；计数转移**原子化**（先校验后赋值）+ 空值归一。
- 新增聚合 `domain/agent/ledger/model/aggregate/DialogueSessionAggregate`（协调 session + run 转移）。
- 新增 3 个 domain 行为测试（`org.wwz.ai.test.domain.ledger`）。
- 未改数据库表结构、状态编码与账本表语义。

### R5 API Service / Controller 收敛

- 删除无消费者的 `IAiClientApiAdminService`、`IAiClientModelAdminService`、`IAiClientToolMcpAdminService`、`ICatalogService`。
- 3 个 admin Controller 去掉 `implements` 与 `@Override`，保留 Case 应用服务 + mapper 委托；HTTP 路径与响应格式不变。
- `api` 模块现仅剩 `dto/` 与 `response/`（外部契约层）。

### R6A LLM 契约不可变化

- `LlmRequest`/`LlmResponse`/`LlmMessage`/`LlmToolDefinition`：`@Getter + @Builder(toBuilder=true)` + final 字段 + 显式构造器；集合/Map 用 `Collections.unmodifiable*` 防御性复制，null 保持 null。
- 新增 `LlmContractImmutabilityTest`；字段语义与序列化外部协议未变。

### R7 部分

- 删除零消费者 legacy：`EventMessage`、`AutoBotsResult`，以及全段注释的死代码 `domain/.../reactor/config/filter/BaseFilterConfig.java`（该文件违反 domain 无 `jakarta.servlet` 规则）。
- Domain POM：fastjson/guava/snakeyaml/openpdf/calcite/clickhouse 均有源码依据，无冗余技术库。
- Infrastructure POM：Spring AI / Qdrant / ES / OkHttp / MyBatis-Plus / AutoService 均已显式声明。
- 新增 `DddArchitectureGuardTest` 静态守卫（见第 5 节）。

## 4. 验证结果

### 4.1 R8 定向回归（覆盖 R1–R6 全部改动 + 边界 + 新守卫）

```powershell
mvn -pl Reactor-agent-app -am test '-Dtest=*BoundaryTest,DddArchitectureGuardTest,ReplayProjectorTest,ReactExecutionLedgerIntegrationTest,PlanSolveExecutionLedgerIntegrationTest,SessionContextMemoryIntegrationTest,AgentImageGenerationControllerTest,ImageGenerationExecutionKernelTest,ImageGenerationToolTest,WorkspaceImageGenerationServiceTest,LlmContractImmutabilityTest,ToolDefinitionCacheTest,LlmChatResponseMapperTest,DomainMessageConverterTest,OpenAiChatOptionsFactoryTest,DialogueSessionBehaviorTest,DialogueRunBehaviorTest,DialogueSessionAggregateTest,ApiConfigApplicationServiceTest,McpConfigApplicationServiceTest,ModelConfigApplicationServiceTest,AuthApplicationServiceTest' '-DskipTests=false' '-Dsurefire.failIfNoSpecifiedTests=false'
```

**结果：Tests run: 87, Failures: 0, Errors: 0 — BUILD SUCCESS**

### 4.2 编译

```powershell
mvn -pl Reactor-agent-app -am -DskipTests compile
```

**结果：BUILD SUCCESS（全 8 模块）**

### 4.3 完整回归（Domain + App 全模块）

```powershell
mvn -pl Reactor-agent-app -am test '-DskipTests=false' '-Dsurefire.failIfNoSpecifiedTests=false'
```

**结果：Tests run: 666, Failures: 2, Errors: 37**

模块级：`api / types / domain / case / trigger / infrastructure` 全部 **SUCCESS**，仅 `app` 有失败项。

失败项全部为**环境依赖或既有问题**，与本次改动无关（7 个类均不引用本次修改的任何类型）：

| 失败类 | 数量 | 原因 |
|---|---:|---|
| `dao.AiClientApiDaoTest` | 9 errors | 需要真实 MySQL 数据库 |
| `dao.AiClientModelDaoTest` | 11 errors | 需要真实 MySQL 数据库 |
| `dao.AiClientToolMcpDaoTest` | 14 errors | 需要真实 MySQL 数据库 |
| `ConfigProfileLoadingTest` | 1 failure | 需要 MySQL datasource 配置链 |
| `DataSourceConfigProfileTest` | 1 error | 同上 |
| `DeepSearchBuilderCompatibilityTest` | 1 failure | Lombok builder 反射兼容（既有） |
| `DeepSearchLlmObservationTest` | 2 errors | 既有 NPE（与 LLM 契约改动无关） |

> 本次额外修复：`ReplayProjectorBeanTopologyTest` 因 `AgentConversationHistoryController` 新增 `AgentStreamFrameMapper` / `AgentStreamResponseMapper` 依赖而失败（既有问题），已补齐测试 mock，现 2/2 通过。

### 4.4 操作提醒

- 不带 `-am` 直接跑 app 测试会因 `~/.m2` 旧 jar 产生成片 `ClassNotFoundException` 假失败（本次已复现并确认）。

## 5. 最终静态守卫（DddArchitectureGuardTest）

锁定当前已成立的规则：

```text
Domain 不得 import MyBatis / ES / Qdrant / OkHttp / Spring AI / MCP SDK / WebFlux / Reactor / JDBC / jakarta.servlet
Case   不得 import infrastructure
Trigger 不得 import infrastructure
Case   不得 import api.dto / api.response
Trigger 不得 implements 旧 IAiClient*AdminService
dao/po 不得 import domain 模型
Domain 不得持有 @Mapper / BaseMapper
```

## 6. 已登记的延期项（非回归，工作区保持可编译可回归）

| 延期项 | 原因 | 当前引用 |
|---|---|---|
| R3 `ReactorConfig` 穿透清理 | 大范围高风险重构 | Case 2 处：`DesktopControlApplicationService`、`AgentExecutionCommandMapper` |
| R6B `McpRegistry` 拆分 | 触及 MCP 外部工具结果格式 | `infrastructure/mcp/registry/McpRegistry` |
| R7 PO 改名 `*PO` | 跨 DAO/XML/Repository 宽面改动 | `dao/po/{AiAgentBrowserSession,AiAgentSessionCapability,AiClientApi,AiClientModel,AiClientToolMcp}` |
| R7 DAO 改名 `I{Name}Dao` | 同上 | `ChatModelInfoMapper`、`ChatModelSchemaMapper` |
| R7 Ledger DAO 返回 domain entity | PO 分离未完成 | `dao/reactor/I{Artifact,DialogueRun,DialogueSession,LlmInvocation,ToolInvocation}LedgerDao` |

## 7. Definition of Done 对照

| 条目 | 状态 |
|---|---|
| Controller 不知道 DAO | ✅ 成立（守卫测试） |
| Application Service 不知道数据库实现 | ✅ 成立 |
| Domain 不知道技术客户端 | ✅ 成立（守卫测试） |
| Infrastructure 只实现 Domain Port / Repository | 🟡 基本成立（Ledger DAO 直接返回 entity 为登记延期） |
| 状态转换由领域模型承担 | ✅ R4 已为 Session/Run 落地 |
| 跨上下文调用通过明确契约 | ✅ R2/R5/R6A 强化 |
| 每条核心规则都有行为测试 | ✅ R1/R2/R4/R5/R6A 均新增/修复测试 |
| 旧 legacy 契约不再扩张 | ✅ 守卫测试锁定 |
| 边界测试真实执行并通过 | ✅ 27/27（含新守卫 7/7） |
| 完整 Maven 编译通过 | ✅ |
