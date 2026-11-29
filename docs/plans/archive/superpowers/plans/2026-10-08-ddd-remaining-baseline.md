# Reactor-agent DDD 剩余工作 — R0 最终静态基线

> 对应任务书：`docs/superpowers/plans/2026-10-08-ddd-remaining-work-execution-plan.md`
> 采集时间：2026-10-08（工作区未提交状态）
> 采集人：Coordinator（R0，独占）

## 1. 工作区快照

- Git 仓库根：`Reactor-agent/`（外层 `D:/Java Code/ai-agent` 不是 git 仓库）。
- 分支：`master`。
- `git status --short`：411 项变更
  - 修改（` M`）：199
  - 删除（` D`）：99
  - 新增未跟踪（`??`）：113
- `git diff --stat`：298 files changed, 3306 insertions(+), 13921 deletions(-)（仅跟踪文件）。
- **未做任何 reset / clean / checkout / commit**，未覆盖任何已有改动。

## 2. 编译基线

```powershell
mvn -pl Reactor-agent-app -am -DskipTests compile
mvn -pl Reactor-agent-app -am test-compile '-DskipTests=false'
```

- 结果：两者均 **BUILD SUCCESS**（8 个模块：api / types / domain / case / trigger / infrastructure / app）。
- 耗时：compile ≈ 86s；test-compile ≈ 117s。
- 仅存在既有 `@Builder will ignore the initializing expression` 与 deprecation/unchecked 警告，无编译错误。

## 3. 架构扫描基线（全部为空 = 边界成立）

| 扫描 | 目标 | 结果 |
|---|---|---|
| `org\.wwz\.ai\.infrastructure` | `trigger/src/main/java` | **空** |
| `org\.wwz\.ai\.infrastructure` | `case/src/main/java` | **空** |
| `org\.apache\.ibatis\|com\.baomidou\|org\.elasticsearch\|io\.qdrant\|okhttp3\|org\.springframework\.ai\|io\.modelcontextprotocol\|org\.springframework\.web\.reactive\|reactor\.core\.publisher` | `domain/src/main/java` | **空** |
| `org\.wwz\.ai\.api\.(dto\|response)` | `case/src/main/java` | **空** |
| `implements IAi\w*AdminService` | `trigger/src/main/java` | **3 处命中**（R5 目标） |

`implements IAi*AdminService` 命中文件：

```text
trigger/http/admin/AiClientApiAdminController.java:31
trigger/http/admin/AiClientModelAdminController.java:32
trigger/http/admin/AiClientToolMcpAdminController.java:31
```

Domain/Case/Trigger 仍存在的 `org.wwz.ai.domain.agent.reactor` legacy 引用集中在 imagegeneration、`AgentImageGenerationController`、`AgentExecutionCommandMapper`、`ReactExecutionLedgerIntegrationTest` 等（R2/R7 目标）。

## 4. BoundaryTest 基线

```powershell
mvn -pl Reactor-agent-app -am test '-Dtest=*BoundaryTest' '-DskipTests=false' '-Dsurefire.failIfNoSpecifiedTests=false'
```

- **27 项全部通过，BUILD SUCCESS**。
- 覆盖：AuthApplication / ReactorPhase1 / BrowserRelay / SpringRuntime / ReActCancellation / ExecutionLedger / DataQueryLegacy / ReactorPersistence / ReactorRuntime 等边界测试。

## 5. R1 已知失败（真实结果）

```powershell
mvn -pl Reactor-agent-app -am test '-Dtest=ReplayProjectorTest,ReactExecutionLedgerIntegrationTest,PlanSolveExecutionLedgerIntegrationTest,SessionContextMemoryIntegrationTest' '-DskipTests=false' '-Dsurefire.failIfNoSpecifiedTests=false'
```

共 **9 项失败**：

| 测试类 | 失败数 | 失败方法 / 断言 |
|---|---:|---|
| `ReplayProjectorTest` | 6 | `shouldProjectBundleByToolNameAndInvocationOrder`（expected `file` was `tool_result`）、`shouldProjectPlanningToolInvocationAsPlanAndTask`（2 vs 1）、`shouldPreferStructuredPlanningOutputOverLegacyInputJson`（2 vs 1）、`shouldNotProjectPhantomTaskWhenPlanningOutputIsAlreadyFinished`（`plan` vs `task`）、`shouldIgnoreLegacyInvalidMarkStepIndexDuringFallbackReplay`（4 vs 2）、`shouldExposePlannerRoundIdOnPlanningThoughtReplayFrame`（3 vs 2） |
| `ReactExecutionLedgerIntegrationTest` | 1 | `shouldKeepRealtimeAndHistoryPlanThoughtContractAligned`（history plannerRoundId expected `1` was `null`） |
| `SessionContextMemoryIntegrationTest` | 2 | `shouldInjectHistoryDialogueBeforeReactExecution`、`shouldInjectHistoryDialogueBeforePlanSolveExecution` |
| `PlanSolveExecutionLedgerIntegrationTest` | 0 | 已通过 |

## 6. 关键操作结论（必须遵守，否则基线不可复现）

1. **必须带 `-am`**：`Reactor-agent-domain` 在本地仓库 `~/.m2` 的 jar 为 10/06 旧版本；仅 `-pl Reactor-agent-app`（不带 `-am`）会从旧 jar 解析依赖，导致大面积 `NoClassDefFoundError`（如 `AgentStreamResult`、`AgentExecutionCommand`）的**假失败**。
2. **必须带 `-Dsurefire.failIfNoSpecifiedTests=false`**：`-am` 会进入 domain 模块，其 surefire 为 `3.0.0-M7`，在 `-Dtest=<app 类名>` 无匹配测试时会直接判定构建失败。
3. 任务书中的验收命令需按上述两点修正后执行。

## 7. R1-R7 文件冲突表（独占范围）

| 批次 | 独占文件/目录 | 冲突提示 |
|---|---|---|
| R1 | `domain/agent/ledger/replay/**`、`domain/agent/memory/**` hydrate/persist、Replay/History 相关测试 | 不与 R4 同时改 ledger entity |
| R2 | `domain/agent/reactor/{model,service}/imagegeneration/**`、image infra/gateway、`AgentImageGenerationController`、Image 测试 | 不碰 `AgentStream` 核心文件 |
| R3 | `domain/agent/reactor/config/ReactorConfig.java`、`domain/agent/service/execute/**`、App runtime wiring | 不与 R4 同改 `AgentContext`/Ledger entity |
| R4 | `domain/agent/ledger/entity/{DialogueSession,DialogueRun,LlmInvocation,ToolInvocation,ArtifactRecord}.java`、新增 `model/aggregate/**` | 依赖 R1 稳定 |
| R5 | `api/I*Service.java`、`trigger/http/admin/*Controller.java`、`trigger/http/**/mapper/**` | 可与 R1/R2/R3 并行 |
| R6 | `domain/agent/runtime/llm/{LlmRequest,LlmResponse,LlmMessage,LlmToolDefinition}.java`、`domain/agent/rag/model/**`、`infrastructure/mcp/**` | 依赖 R1-R3 |
| R7 | 全部 `pom.xml`、PO/DAO 命名、架构守卫测试 | 单人独占，最后执行 |

**共享核心文件（任何批次不得并发修改）**：`pom.xml`、`ReactorRuntimeDependencies.java`、`AgentContext.java`、`domain/agent/reactor/**`（除 R2/R3 授权范围）。
