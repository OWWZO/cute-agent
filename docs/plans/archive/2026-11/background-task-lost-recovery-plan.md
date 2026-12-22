# 后台任务 / 运行态重启收敛计划书（lost 终态对齐）

> 2026-12-22 王确认免验收，直接归档。

> 日期：2026-10-16 ｜ 状态：**Phase 1 已实施，待真机 kill -9 验收**  
> 上游：`docs/subagent-child-session-plan.md` 附录「对齐 ZCode『账本权威、流可断』」遗留项  
> 关联提交：`3aeba09f`（loading 修复）→ `4dcf1bc5`/`5c7d2b4d`（全解耦首版）→ `f49b4231`/`66ad02b0`（两层分离定稿）

---

## 1. 背景与问题定义

「父等子」改造定稿后（业务态 root result 恒 finish、传输层默认挂起推送），剩最后一类僵尸：**服务端重启会把内存里的执行态全部蒸发，而账本只双写正常路径**。三类僵尸：

| #  | 僵尸            | 账本表现                                                                                | 用户可见现象                                  |
| -- | ------------- | ----------------------------------------------------------------------------------- | --------------------------------------- |
| Z1 | 根 run 被中断     | `dialogue_run.status=RUNNING` 永不落终态                                                 | 会话列表永远「运行中」；重进会话 follow 不到投影、拿不到终态      |
| Z2 | 后台子 Agent 被中断 | `tool_invocation.status=RUNNING, finished_at=NULL`（`persistLedgerSettlement` 从未被调到） | 父卡永远转圈/「后台进行中」；`TaskOutput` 永远 running  |
| Z3 | 后台任务登记行       | `ai_agent_background_task.status='running'` 永不更新                                    | `TaskOutput`/`TaskStop` 对已死任务返回 running |

根因：`SessionBackgroundTaskHub` / `ActiveAgentRunRegistry` / `AgentStreamProjection` / `BACKGROUND_EXECUTOR` **全在 JVM 内存**；kill -9、OOM、滚动发布都会留下「账本说在跑、世上已无人执行」的孤儿。

## 2. 参照方案（ZCode）

ZCode 把 **`lost` 做成一等终态**，两条收敛路径（已核实代码）：

1. **观察丢失即终态**：`core/src/tool/executor/background-tasks.ts:134-160`——后台任务跟踪拿不到 snapshot 源（无 snapshot provider、无 direct waiter）时，立即发 `BackgroundTaskCompleted(status="lost")` + 通知，不挂起。
2. **展示层推断**：`bootstrap/src/zcode-protocol/subagent-session-query.ts:370-372`——父工具 part 是 `async_launched` 且子会话无任何终态 outcome，展示直接推断 `lost`。

Reactor 的缺口：ZCode 的 lost 是「运行时观察丢失」瞬间判定；Reactor 连「重启后无人观察」这个时刻都没有判定者——需要补的是**启动对账**。

## 3. 现状核查（代码事实，2026-10-16 已核实）

**已有（可复用）**：

- `ai_agent_background_task` 表（`schema.sql:801+`）：`session_id/task_id/type/status/agent_id/agent_type/output/error_msg/started_at_ms/ended_at_ms`…，`status` 是 `VARCHAR(32)`——**加 `lost` 语义无需 DDL**（注释枚举 running|completed|stopped|failed 仅注释）。
- 持久化链路已通：`SessionBackgroundTaskHub.getOrCreate(sid, TasklistPersistencePort)` → `MyBatisTasklistPersistence.upsertBackgroundTask`（register/complete 钩子落库），`loadBackgroundTasks` 可回放。
- 账本无上下文改终态的能力已具备：`IExecutionLedgerWriteRepository.updateToolInvocationFinish(ToolInvocation)` 与 `updateRunFinish(DialogueRun)` 均可脱离 `AgentContext` 直接调用，且**幂等**（`updateRunFinish` 返回 0 行 = 已是终态，调用方据此避免重复累加会话计数）。
- 启动钩子先例：`org.wwz.ai.config.SubAgentDefinitionAutoConfiguration implements ApplicationListener<ApplicationReadyEvent>`（app 模块 config 包）。
- 前端收敛路径已存在（**论证前端零改动**）：连接断 → `planObservationClose` 重连 → 投影已亡 → `follow_idle` → `resyncAfterFollowIdle` 拉 `getRunReplay` 合并回会话 → 卡片以账本真相重渲染。只要账本被对账器改成终态，前端自动收敛。

**缺失（本计划新增）**：

- 跨 run 的孤儿扫描查询（现有查询都是按 runId/sessionId 维度：`queryToolInvocationsByRunId`、`queryRunByRequestId`）。
- 启动对账器本体（无 `ApplicationReadyEvent` 监听 reconciled 先例）。
- `lost` 状态在 UI/TaskOutput 文案层的呈现（前端工作量小，主要是文案映射）。

## 4. 目标 / 非目标

**目标**：服务端重启后，一次启动对账把 Z1/Z2/Z3 全部收敛到终态；用户重开会话即见终态卡片，会话列表不再水恒 running；全程无需人工干预。

**非目标**：

- 不做跨实例任务接管/恢复执行（多实例共享账本时的所有权判定——见风险 R1）。
- 不改 `SessionBackgroundTaskHub` 的内存架构、不引入分布式锁。
- 不重跑中断的后台任务（语义上做不到，子 Agent 副作用不可重入）。
- 不改前端轮询/推送主链路（对账只改账本，前端走既有 follow_idle/replay 收敛）。

## 5. 方案设计

### 5.1 启动对账器 `BackgroundRunReconciler`

- 位置：`Reactor-agent-app` `org.wwz.ai.config.reconciler`（与 `SubAgentDefinitionAutoConfiguration` 同层先例），监听 `ApplicationReadyEvent`，**只跑一次**。
- 开关：历史方案曾写 `autobots.agent.background.reconcile-on-start`（默认 true）；当前实现以 `autobots.autoagent.background.reconcile-on-start`（默认 false）为准，详见 `docs/reference/configuration-catalog.md`。
- 宽限窗：`reconcile.grace-ms`（默认 60_000）——只扫 `started_at < bootTime - grace` 的记录，容忍上一实例 graceful shutdown 拖尾。
- 幂等：重复执行无副作用（终态Update 返回 0 行即跳过；会话计数只在行数>0 时累加）。
- 观测：每个扫描器输出处理行数 + skip 行数到日志（`reconcile.run_orphan` / `reconcile.tool_orphan` / `reconcile.task_row_lost`）。

### 5.2 扫描器 R1：僵尸根 run（Z1）

```sql
-- 新增 DAO：queryOrphanedRunningRuns(before: LocalDateTime)
SELECT * FROM dialogue_run
WHERE status = #{STATUS_RUNNING} AND started_at < #{before}
LIMIT #{batch}
```

处理：构建 `DialogueRun`（`status=STOPPED, finished_at=now, error_msg="server restarted"`）→ `updateRunFinish` → 行数>0 时 `updateSessionRunFinish(sessionId, STOPPED, "", 0, failedDelta)` 修正会话聚合。

### 5.3 扫描器 R2：僵尸后台 tool_invocation（Z2）

```sql
-- 新增 DAO：queryOrphanedRunningToolInvocations(before: LocalDateTime)
SELECT t.* FROM tool_invocation t
JOIN dialogue_run r ON r.id = t.run_id
WHERE t.status = #{STATUS_RUNNING} AND t.finished_at IS NULL
  AND r.status <> #{STATUS_RUNNING}          -- 父 run 已终态（含 R1 刚收敛的）
  AND t.started_at < #{before}
LIMIT #{batch}
```

处理：`updateToolInvocationFinish(ToolInvocation{ status=STOPPED, finished_at=now, error_msg="server restarted" })`。回放投影据此生成终态 `tool_result` 帧（`AbstractToolInvocationProjector.buildToolResultResponse`），父卡渲染 stopped。

> 注意：`run_in_background` 的判定靠 tool invocation 的 `tool_name` + 参数，扫描 SQL 可按 `tool_name IN ('Agent','Task')` 预筛降噪；无差别全扫亦可（running+父终态本身就是孤儿充要条件）。

### 5.4 扫描器 R3：僵尸任务登记行（Z3）

```sql
-- 复用 IBackgroundTaskDao.selectBySessionId 家族，新增按状态扫：
SELECT * FROM ai_agent_background_task
WHERE status = 'running' AND started_at_ms < #{beforeMs}
LIMIT #{batch}
```

处理：status→`lost`、`ended_at_ms=now`、`error_msg="server restarted"` → `upsertBackgroundTask`。`TaskOutput` 对 lost 行直接返回「任务已丢失（服务重启）」而非 running。

### 5.5 前端：零改动 + 一个兜底

- **主路径零改动**：见 §3 前端收敛论证。
- **兜底（可选，P2）**：会话 hydrate 后若 `hasRunningBackgroundTask(chat)` 且该 run 已终态（`planBackgroundCardRefresh` 积木已在 `streamState.ts`），做一次 one-shot `getRunReplay` 合并——覆盖「对账器未跑/开关关闭」时的人工查看场景。不加轮询。

### 5.6 语义与文案

- 账本 tool_invocation 用既有 `STATUS_STOPPED` + `error_msg`（不新增账本状态枚举，不动回放投影）。
- `ai_agent_background_task.status` 新增 `lost` 取值（VARCHAR 无需 DDL），前端 TaskOutput 文案映射 `lost → 任务已丢失（服务端重启）`。
- 对齐 ZCode 语义命名，便于两侧对照排障。

## 6. 实施阶段

| 阶段      | 内容                                                                                                                                                            | 出口标准              |
| ------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------- |
| Phase 0 | ① `dialogue_run`/`tool_invocation` 索引核查（`status`/`started_at`/`finished_at`/`run_id`，缺则补迁移）；② 真机复现一次僵尸（派后台 → kill -9 → 重启 → 确认卡片/列表/ TaskOutput 三者水恒 running） | 复现截图/日志 + 索引结论    |
| Phase 1 | DAO 三个扫描查询 + mapper；`BackgroundRunReconciler` + 配置项；单测（内存 stub：僵尸收敛 / 非僵尸不碰 / 幂等重入 / 宽限窗边界 / 会话计数不双累加）                                                        | 单测全绿 + `mvn` 编译通过 |
| Phase 2 | 真机验证：Phase 0 场景重放 → 重启后开会话卡片终态、列表不 running、TaskOutput 返回 lost；开关关闭时行为不变                                                                                       | 三项验收全过            |
| Phase 3 | `docs/subagent-child-session-plan.md` 追附录、MEMORY.md 硬约定、提交（后端 + 可选前端兜底分两个提交）                                                                                  | 文档/提交落地           |

## 7. 风险与回滚

- **R1 多实例误杀（最高优先）**：滚动发布时实例 B 的启动对账会把实例 A 正在跑的任务判 lost。缓解：默认仅在单实例开启；多实例部署显式 `reconcile-on-start=false`；长期方案是给任务行加 `owner_instance` 列（另立小项）。当前 `SessionBackgroundTaskHub` 本就是单实例内存设计，此约束与现状一致，不构成回归。
- **R2 扫描成本**：三张表全扫。缓解：启动只跑一次 + `LIMIT batch` 分页 + Phase 0 索引核查补索引。
- **R3 误杀**：boot 时刻本 JVM 无任何执行体，`started_at < bootTime - grace` 的记录必为孤儿——单实例下是充要条件；grace 窗容纳上一实例拖尾。
- **回滚**：`autobots.agent.background.reconcile-on-start=false` 即回到现状，无需改码。

## 8. 验收标准

- [ ] kill -9 重启后：开后会话，原后台父卡为终态（stopped + 「服务端重启」说明），不再转圈
- [ ] 会话列表该会话不再显示运行中（Z1 收敛 + 计数修正）
- [ ] `TaskOutput` 对该任务返回 lost 语义而非 running
- [ ] 对账器重复执行（手动触发/再次重启）无副作用、无计数双累加
- [ ] 开关关闭时全部行为与现状一致
- [ ] 单测覆盖 §6 Phase 1 出口标准全绿

## 9. 其他遗留 backlog（不在本计划范围，仅登记）

- DesktopControl 的 `status!=="pending"` 宽口径重发（上一会话遗留）
- `AskUserResumeApplicationService.resume()` RESUMING 分支改幂等 accepted（上一会话遗留）
- 「用户第二句在后台子 Agent 运行时被接受」未满足，属产品决策（交接书 §3.6）
- Phase 5 清理：`stream_settle` 双路径稳定后收敛、`defer-background-settle=false` 分支若无灰度需求可删、`planBackgroundCardRefresh` 积木去留

---

## 10. 实施记录（2026-10-16）

### 已落地

- Phase 0 索引核查完成：本地库确认三张表结构与当前 running 行，新增并执行 `db/migrations/20261016_orphan_run_reconcile_index.sql`：
  - `idx_dialogue_run_reconcile(status, deleted, started_at)`
  - `idx_tool_invocation_reconcile(status, deleted, finished_at, started_at)`
  - `idx_background_task_reconcile(status, deleted, started_at_ms)`
- Phase 1.1 DAO / Mapper 完成：三个跨 run 孤儿扫描查询，并为工具终态更新补上 `status=RUNNING AND finished_at IS NULL` 幂等守卫。
- Phase 1.2 对账器完成：
  - domain：`IExecutionLedgerReconcileRepository`、`OrphanBackgroundTaskRow`、`BackgroundRunReconciler`
  - infrastructure：`ExecutionLedgerReconcileRepository` 与 MyBatis 适配
  - app：`BackgroundRunReconcileConfiguration`，监听 `ApplicationReadyEvent`，默认启动执行一次
  - `RuntimeBackgroundTask.STATUS_LOST` 与 `TaskOutput` 的 lost 文案已接入
- 历史方案默认值：`autobots.autoagent.background.reconcile-on-start=true`、`reconcile-grace-ms=60000`、`reconcile-batch-size=500`；当前代码默认 `reconcile-on-start=false`。

### 验证结果

- `mvn -pl Reactor-agent-app -am -DskipTests compile`：通过。
- `BackgroundRunReconcilerTest`：7/7 通过。
- `TaskOutputToolTest` + `BackgroundStreamSettleTest`：20/20 通过。
- 全量 app 测试执行到 769 个用例时，仓库整体结果为 2 failures + 37 errors，主要为既有测试环境/配置与数据库注入问题；新增对账相关用例及编译链路均通过，未发现由本改动触发的相关失败。

### 尚未完成

- 尚未执行真实服务端 `kill -9 → 重启 → 开会话` 演练（当前服务未监听 HTTP 端口）。
- 多实例部署仍需显式关闭 `reconcile-on-start`，当前不做跨实例接管。
