---
title: 执行账本 run 身份幂等与轨迹丢失根治计划
type: plan
status: active
owner: wwz
created: 2026-12-15
last_reviewed: 2026-12-15
scope: domain + infrastructure + app + docs
---

# 执行账本 run 身份幂等与轨迹丢失根治计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：修复普通用户轮次“准入阶段预建 run、派发阶段复用失败”导致的 `runId=null`，
> 让主 run 的 LLM 调用、工具调用、子 Agent 身份绑定、结束收尾都稳定落到同一行账本，
> 同时确保重复创建 run 不会重复累加 session 计数，也不会出现永久 RUNNING 的僵尸轮。
>
> 设计原则：**一个 run 只有一个创建者；创建者把 `runId` 作为确定身份交给后续环节，
> 后续环节只绑定、不重建。** 幂等是仓储边界的安全网，不是正常流程的第二次创建。
>
> 当前状态：**已实施并完成自动化 + 真实 MySQL + 真实浏览器验收（2026-12-15）**。

## 1. 问题现象

用户最新会话中出现了连续两条异常表现：

1. 主 Agent 派发多个子 Agent 后，后台任务回传并唤醒新一轮 run 时，主轮次原有的最终回复、执行轨迹、子 Agent 卡片突然全部消失，页面只剩用户输入和“工作中”转圈。
2. 刷新页面后仍无法恢复：只显示用户输入、一个后台结果轮（标题“调研免费特殊模态模型”+ 一段部分回复）以及持续转圈；反复刷新结果不变。

这两条不是前端渲染偶发问题，而是同一个账本事实缺失问题在实时投影和冷回放上的两种表现。

## 2. 根因

### 2.1 根因链

普通用户消息提交分为两步：

1. 准入阶段先把 run 落库（“准入即事实”）：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java:340`。
2. 真正派发 Agent 时，`ExecutionLedgerRunSupport.initializeRun()` 又用同一个 `requestId` 调用一次 `createRun()`：
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java:53`。

第二次 `createRun()` 内部执行：

```sql
INSERT INTO ai_agent_dialogue_run (...) VALUES (...)
ON DUPLICATE KEY UPDATE id = id
```

代码假设“已存在时返回 0”：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java:176`

但 MySQL Connector/J 在默认 `useAffectedRows=false`（连接带 `CLIENT_FOUND_ROWS`）语义下，
重复且值未变化时 `ON DUPLICATE KEY UPDATE id = id` 返回的是 **1（匹配到行）**，不是 0。
因此出现以下错误路径：

1. `inserted == 0` 分支不进入，未复用已存在的 run；
2. 重复插入没有产生新的自增 ID，`entity.getId()` 仍为 `null`；
3. `createRun()` 在 `AgentExecutionRecorderImpl.java:209` 返回 `null`，并且仍被记为成功；
4. `ExecutionLedgerRunSupport.initializeRun()` 调用 `agentContext.activateLedgerRun(null, requestId)`，上下文 `runId` 为 `null`；
5. `AgentContext.hasActiveLedgerRun()` 为 `false`（`AgentContext.java:954`）；
6. 之后所有主 run 的账本写入被静默跳过：
   - `LlmInvocationLedger.start()`（`LlmInvocationLedger.java:46`）返回 disabled，日志出现 `invocationId=null`；
   - `ToolLedgerRecorder` 跳过工具调用记录；
   - `SubAgentRunner.bindParentChildIdentity()`（`SubAgentRunner.java:1145`）提示 `parent runId absent`，父卡与子会话的账本边没有写入；
   - `ExecutionLedgerRunSupport.finishRun()`（`ExecutionLedgerRunSupport.java:84`）因为 `hasActiveRun()` 为 false 直接返回，run 永远不会结束。
7. 第二次 `createRun()` 还会错误走到 `upsertSessionOnRunStart()`，把同一轮的 `run_count` 再累加一次。

### 2.2 为什么后台回传轮和子 Agent 正常

- 后台任务唤醒 run（`trigger_source=background_task`）没有经过“准入预建 → 派发复用”的双重创建，直接插入成功，能拿到真实 `runId`，所以它的 LLM 调用和最终回复能落库。
- 子 Agent run 走 `initializeSubAgentRun()`，同样是一次直接新建，所以子 Agent 轨迹正常。
- 只有普通用户消息触发的**主 run**稳定中招。

### 2.3 为什么图 1 轨迹突然全没了，图 2 又卡在转圈

1. 主 run 执行期间界面能看到工具卡、子 Agent 卡片，是因为实时 SSE 事件在内存投影里生成了行；但主 run 的账本明细没有写入。
2. 后台任务回传启动新 run 时，实时投影需要恢复订阅/按账本重建；账本中的主 run 只有 run 头和用户输入，没有任何执行行，于是内存里的旧轨迹被空账本快照替换，画面只剩下“用户输入 + 工作中”（图 1）。
3. 刷新后读取冷回放：
   - 主 run 仍停在 `RUNNING`，只有 turnHeader + userInput，没有过程行，所以一直显示“工作中”并转圈；
   - 后台结果 run 有完整账本行，所以能看到“调研免费特殊模态模型”和那段部分回复（图 2）。

### 2.4 现场证据

会话 `session-1797305286976-7989`：

- 主 run `4490` 的 `ai_agent_llm_invocation` 记录为 **0**，`ai_agent_tool_invocation` 记录为 **0**；
- 后台回传 run `4502` 有 LLM 调用记录；
- 会话实际只有 2 条 run，但 `ai_agent_dialogue_session.run_count = 3`，正好对应同一 run 被重复创建、重复累加了一次；
- 日志中主 run 的每次模型调用都出现 `invocationId=null`，派发子 Agent 时出现：
  `subagent child identity skipped: parent runId absent`。

上一个会话 `session-1797258202521-5333` 同样：

- `run_count = 5`，实际 run 只有 4 条；
- 用户主 run `4476` 的 LLM / 工具调用都是 0；
- 后台回传 run `4487`–`4489` 有正常的调用记录。

说明这是“准入即事实”改动后的系统性问题，不是单个会话的数据损坏。

### 2.5 放大因素（已单独修复，不在本计划范围）

11:39–11:40 后台回传轮准备上下文耗时约 86 秒，是当时 6 条测试 MCP 配置仍在反复重连叠加造成的；
该问题已通过禁用脏配置并让被动预热跳过冷却服务修复。本计划只处理 run 身份与账本链路。

## 3. 修复目标与非目标

### 3.1 目标

1. 普通用户轮次的准入阶段是唯一创建者：创建 run 后必须得到非空 `runId`，并把该身份随执行命令交给派发阶段；
2. 派发阶段不再为同一个普通用户轮次创建 run，只验证并绑定准入阶段交来的 `runId`；
3. 后台唤醒、子 Agent 等没有准入预建的入口，由各自的单一创建者创建一次；仓储层仍提供确定性幂等兜底；
4. 只有真正新建 run 时才执行 `upsertSessionOnRunStart()`，不重复累加 `run_count`；
5. 主 run 激活后 `AgentContext.hasActiveLedgerRun()` 恒为 `true`，LLM、工具、子 Agent 身份和终态收尾都写入该 run；
6. `createRun()` 不再存在“成功但返回 null”的静默路径；准入已建 run 但未成功派发时，必须被明确收口为失败/取消；
7. 增加能在真实 MySQL 行为下复现并证明修复的回归测试，防止内存 fake 掩盖 Connector/J 行数语义。

### 3.2 非目标

- 不伪造、不重写历史会话已经缺失的 LLM/工具调用行；
- 不通过前端补丁掩盖“工作中”转圈；
- 不改变会话协议、数据库表结构或既有 run 对外字段；
- 不顺带重构无关的账本写入路径；
- 不自动回滚或批量改写历史 `run_count`，避免误伤旧会话数据。

## 4. 实施方案

### Phase 1：建立“单一创建者 + runId 显式交接”模型（核心重构）

#### 1.1 为什么不继续保留“准入和派发各 create 一次”

“两次创建 + 仓储兜底去重”虽然能修好当前 bug，但把同一个身份的生命周期切成了两半：
准入不知道自己是不是最终创建者，派发也不知道自己该不该负责创建和计数，
每次都要回查数据库来猜。这会把并发、驱动行数语义和计数一致性都压在幂等分支上，后续容易再出窟窿。

更优雅的模型是：**谁先建立事实，谁就拥有并交出身份。**

- 普通用户轮次由准入阶段创建 run 并拿到 `runId`；
- 派发阶段接收同一个 `runId`，只做归属校验和上下文绑定，不再创建、不再更新 `run_count`；
- 仓储的“按 `requestId` 幂等”只作为重试/异常并发的最后一道安全网，而不是正常路径的必需步骤。

#### 1.2 准入阶段唯一创建并交出 runId

- `GptQueryApplicationService.persistAcceptedRun()` 不再只返回 `boolean`，而是返回创建得到的 `Long runId`；
- 创建成功后把 `runId` 写入 `AgentExecutionCommand`（新增内部字段 `ledgerRunId`），随 `scheduleDispatch()` 一路传到运行时；
- 创建失败（返回 null 或抛错）时不允许进入派发，按现有准入失败路径明确返回错误；
- 只有准入阶段调用 `upsertSessionOnRunStart()`，`run_count` 在这里原子加一。

#### 1.3 派发阶段只验证和绑定，不重建

- `ExecutionLedgerRunSupport.initializeRun()` 优先读取 `request.getLedgerRunId()`：
  - 非空时按该 `runId` 校验它确实属于当前 `sessionId` / `requestId`，然后直接
    `agentContext.activateLedgerRun(runId, requestId)`；
  - 校验失败或不匹配时明确报错，不临时另建一条 run 掩盖问题；
- `ledgerRunId` 为空时才走“本入口是创建者”的单次创建路径（后台唤醒、子 Agent、桌面控制等直接派发入口），
  创建成功后同样必须得到非空 `runId`；
- 普通用户轮次的派发阶段不再调用 `createRun()`，也不再调用 `upsertSessionOnRunStart()`。

#### 1.4 仓储层确定性幂等兜底

`AgentExecutionRecorderImpl.createRun()` 仍要修正为不依赖受影响行数的确定性实现，服务所有创建者：

1. 在 `lockSessionForRewind(sessionId)` 已持有的会话行锁保护下，先调用
   `executionLedgerWriteRepository.queryRunByRequestId(requestId)`；
2. 已存在时校验 `sessionId` 一致后直接返回 `existing.id`，不插入、不更新 `run_count`；
   跨会话复用则记录 warn 并失败；
3. 不存在时执行普通 `insertRun`（不再用 `ON DUPLICATE KEY UPDATE id = id` 判断是否新建）；
4. 插入后必须拿到非空 `entity.getId()`；若生成主键为空，再按 `requestId` 回查一次，
   查到则复用返回，仍查不到则记录 error 并失败；
5. 只有确认本次新建成功，才调用 `upsertSessionOnRunStart()`。

同时调整仓储与 DAO 契约：

- `IExecutionLedgerWriteRepository` / `ExecutionLedgerWriteRepository` 暴露普通 `insertRun`，或提供返回真实
  `runId` 的明确方法；
- 删除或停用 `insertRunIfAbsent` 的“受影响行数表示是否新建”契约，避免后续再有人按行数误判；
- mapper 保留普通插入和 `request_id` / `run_uid` 唯一索引保护；
- 更新 `ExecutionLedgerFixtureFactory`，让内存 fake 与真实 MySQL 的新契约一致。

#### 1.5 失败防线与未派发收口

- `ExecutionLedgerRunSupport.initializeRun()` 拿不到有效 `runId` 时不能静默激活空身份：
  记录 error 并让本轮明确失败，避免“页面在跑、账本没有身份”的僵尸轮；
- `AgentContext.activateLedgerRun()` 拒绝 `runId == null` 的激活，防止后续代码误以为账本可用；
- 检查 `ExecutionLedgerRunSupport.finishRun()` 不会因为 `runId == null` 无声跳过终态结算；
- 核查准入已建 run 但在真正派发前失败/被拒绝/被取消的路径（launch gate 异常、executor busy、用户停止等），
  必须把该 run 收口为失败/停止并写入明确 `errorCode`，不能留下永久 `RUNNING`；
- 这项收口复用现有 run 结算/取消链路，不新增独立状态机。

### Phase 2：回归测试

#### 2.1 单元测试（domain）

更新 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java`：

1. 准入已提供 `ledgerRunId` 时，`initializeRun()` 只校验并绑定该 id，不再调用 `createRun()`；
2. 准入提供的 `ledgerRunId` 与当前会话/请求不匹配时明确失败，不偷偷新建 run；
3. 没有预建 run 的入口（后台唤醒等）调用一次 `createRun()` 并激活非空 `runId`；
4. 已有 run 存在时，仓储层 `createRun()` 直接复用同 `requestId` 的 `runId`，不再插入、不再调用 `upsertSessionOnRunStart()`；
5. 同一 `requestId` 出现在其他会话时仍被拒绝；
6. 新 run 插入成功时返回非空 id，并只调用一次 `upsertSessionOnRunStart()`；
7. 新 run 插入后生成 id 为空时，能回查并按规则复用或失败，不会返回“成功 + null”；
8. `finishRun()` 在 run 激活后能把 `RUNNING` 收口为终态。

#### 2.2 真实 MySQL 集成测试（app）

新增或扩展真实 MyBatis/MySQL 测试，使用 SpringBootTest + `@Transactional` 回滚，覆盖：

1. 模拟“准入预建 run + 派发使用 `ledgerRunId` 绑定”：
   - 两个阶段拿到同一个 `runId`；
   - `ai_agent_dialogue_run` 只新增 1 行；
   - `ai_agent_dialogue_session.run_count` 只增加 1；
   - 派发阶段不产生第二条 run，也不重复累加 session 计数；
2. 仓储层对同一 `requestId` 重复调用 `createRun()` 的幂等兜底：
   - 返回同一个 `runId`；
   - 不改变 `run_count`；
3. 主 run 激活后：
   - `AgentContext.hasActiveLedgerRun()` 为 true；
   - 创建一条 LLM invocation 能挂到该 run；
   - 创建一条 tool invocation 能挂到该 run；
   - `finishRun()` 能把 run 置为终态，不再停留 RUNNING；
4. 验证真实 MySQL 驱动行为不再影响幂等结果，防止后续回归测试只靠内存 fake 通过；
5. 准入已建 run 但派发在开始前失败时，run 被收口为失败/停止，不停留 RUNNING。

#### 2.3 会话投影回归测试（case/app）

补一条覆盖“主 run 有轨迹 + 后台结果 run 插入”的投影测试：

1. 用户主 run 包含用户输入、LLM 调用、工具调用和子 Agent 派发；
2. 后台任务回传生成新 run；
3. 冷投影和实时重建都保留主 run 的最终回复与执行轨迹；
4. 刷新后不会只剩用户输入，也不会因为主 run 未收口而永久显示 RUNNING。

### Phase 3：行为验收

#### 3.1 自动化测试

运行定向测试并全部通过：

```powershell
mvn -q -pl Cute-agent-domain -am "-Dtest=AgentExecutionRecorderCreateRunTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -q -pl Cute-agent-case -am "-Dtest=GptQueryApplicationServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -q -pl Cute-agent-app -am "-Dtest=AgentExecutionLedgerRepositoryTest,ExecutionLedgerQueryServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -q -pl Cute-agent-app -am "-Dtest=<真实MySQL集成测试类名>" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

必要时加跑：

- `McpRegistryCooldownProbeTest`（避免本轮改动影响既有 MCP 冷却行为）；
- `PrepareAgentContextAssemblyTest`（确认 `ledgerRunId` 传入与无预建入口的单次创建路径）；
- `ConversationRowMapperTest` / `SessionProjectionServiceTest`。

#### 3.2 真实链路验收

重启后端后，在真实浏览器执行一次包含子 Agent 的普通用户轮次：

1. 发送消息后立即切换到其他会话再切回，确认用户输入和运行状态正常；
2. 派发至少 2 个子 Agent，等待其中 1 个返回并触发后台结果轮；
3. 观察：
   - 原主轮的最终回复、工具卡、子 Agent 派发卡仍在；
   - 后台结果轮作为独立轮次展示，不覆盖原轮；
   - 页面不会一直停在“工作中”；
4. 刷新页面，确认主轮和后台结果轮都从账本恢复；
5. 查库确认：
   - 主 run 的 `ai_agent_llm_invocation` 数量 > 0；
   - 主 run 的 `ai_agent_tool_invocation` 数量 > 0；
   - 主 run 的 `llm_call_count` / `tool_call_count` 与明细一致；
   - `session.run_count` 等于该会话 `ai_agent_dialogue_run` 实际行数；
   - run 的 `finished_at` / `status` 不再停留在 RUNNING。

#### 3.3 历史数据说明

- 2026-12-15 11:42 重启时，`BackgroundRunReconciler` 已把当时仍在 RUNNING 的 run 标记为 `SERVER_RESTART`；
- 受影响的历史主 run 无法从数据库恢复缺失的 LLM/工具明细，不伪造轨迹；
- 本计划只保证修复后的新 run 不再出现同类问题。

### Phase 4：文档同步

- 更新 `docs/architecture/mcp-tool-runtime.md` 或相关执行账本契约文档（以实际存在的账本契约页为准），说明 run 创建的幂等语义与 `runId` 失败防线；
- 更新 `docs/reference/test-suite-map.md`，登记本次新增的真实 MySQL 幂等回归测试；
- 更新 `docs/COVERAGE-MATRIX.md`（如已有对应账本覆盖条目则补充测试保护）；
- 跑 `scripts/check-docs.ps1`，标准为：
  - `failures: 0`
  - `broken links: 0`
  - `broken code anchors: 0`

## 5. 风险与回滚

| 风险 | 说明 | 应对 |
|---|---|---|
| 同 requestId 并发跨会话 | 两个会话同时用同一 requestId 插入 | 唯一索引兜底；先查后建 + 冲突时明确失败，不静默返回空 id |
| 旧测试依赖 `inserted == 0` | 内存 fake 与生产 MySQL 行为不一致 | 同步修改 fake 与新契约，并增加真实 MySQL 集成测试 |
| 历史 run_count 偏大 | 已污染的历史会话仍显示偏大的 run_count | 本次不自动改写历史；后续如需修复单独做只读审计与人工确认 |
| 账本写入失败导致本轮明显失败 | 失败防线从静默降级为显式失败 | 这是预期行为：宁可本轮报错，也不留下永久 RUNNING 的僵尸轮；确认错误文案对用户可理解 |

## 6. 预计修改文件

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/command/AgentExecutionCommand.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerWriteRepository.java`
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml`（按最终 DAO 契约调整）
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/AgentExecutionRecorderCreateRunTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerFixtureFactory.java`
- 新增/扩展的真实 MySQL 账本集成测试
- 受影响的 `docs/` 契约与测试地图

## 7. 验收标准

- [x] 普通用户轮次只在准入阶段创建一次 run，派发阶段通过 `ledgerRunId` 绑定同一个非空 `runId`；
- [x] 同一 requestId 重复调用仓储 `createRun()` 也返回同一个非空 `runId`；
- [x] 重复创建不重复增加 `session.run_count`；
- [x] 普通用户主 run 至少产生 LLM invocation 记录，工具调用和子 Agent 身份绑定正常；
- [x] 主 run 结束时会正常收口为终态，不出现永久 RUNNING；
- [x] 准入已建但未开始执行的 run 会被收口，不悬挂为 RUNNING；
- [x] 后台任务回传后原主轮轨迹保留，刷新后不丢失；
- [x] 真实 MySQL 集成测试通过，不只依赖内存 fake；
- [x] 相关 Java 定向测试全部通过；
- [x] 文档同步完成且 `scripts/check-docs.ps1` 无失败项。

## 8. 实施记录

| 阶段 | 状态 | 说明 |
|---|---|---|
| Phase 1 幂等判定 | 已完成 | 准入唯一创建并传出 `ledgerRunId`；派发只校验绑定不重建；仓储按 `requestId` 幂等且仅新建累加 `run_count`；失败/未派发按已知 `runId` 收口 |
| Phase 2 回归测试 | 已完成 | 更新 domain/case 单测，新增真实 MySQL 集成测试与会话投影回归测试 |
| Phase 3 行为验收 | 已完成 | 定向 + 广域回归共通过；真实浏览器验证刷新、切换会话、后台回传与原主轮保留 |
| Phase 4 文档同步 | 已完成 | 更新 `ledger-write.md`、`test-suite-map.md`、`COVERAGE-MATRIX.md` 与本计划 |

## 9. 验收记录（2026-12-15）

### 9.1 自动化验证

```powershell
mvn -q -pl Cute-agent-domain -am "-Dtest=AgentExecutionRecorderCreateRunTest,PrepareAgentContextAssemblyTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -q -pl Cute-agent-case -am "-Dtest=GptQueryApplicationServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -q -pl Cute-agent-app -am "-Dtest=AgentExecutionRunIdentityMySqlIntegrationTest,AgentRunIdentitySessionProjectionRegressionTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dskip.tests=false" "-DskipTests=false" test
mvn -q -pl Cute-agent-app -am "-Dtest=AgentExecutionLedgerRepositoryTest,ExecutionLedgerQueryServiceTest,AgentRunIdentitySessionProjectionRegressionTest,AgentExecutionRunIdentityMySqlIntegrationTest,BackgroundTaskAutoContinuationSettlementTest,SubAgentSessionQueryTest,SubAgentSessionPortRaceTest,GptQueryApplicationServiceUserIdBindingTest,ReactExecutionLedgerIntegrationTest,PlanSolveExecutionLedgerIntegrationTest,SubAgentRunnerLifecycleTest,SubAgentDispatchTest,BackgroundSubAgentClaimTest,AgentRunStopApplicationServiceTest,SendMessageResumeTest,ConversationRewindIntegrationTest,SubAgentReadyGateTest,AgentDispatchContractTest,AgentExecutionRecorderCreateRunTest,PrepareAgentContextAssemblyTest,GptQueryApplicationServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dskip.tests=false" "-DskipTests=false" test
```

- 真实 MySQL 集成测试与投影回归：`Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`（MySQL 用例真实执行，0 skipped）；
- 账本 / 后台 / 子 Agent / 收口 / 投影广域回归：`Tests run: 63, Failures: 0, Errors: 0, Skipped: 0`；
- 代码复核：`rg "insertRunIfAbsent"` 确认仅剩历史计划文档描述，不再有实现引用。

### 9.2 真实浏览器与数据库验收

重启后端（`scripts/start-backend.ps1`）后，在 EGO 浏览器完成两轮真实会话：

1. 会话 `session-1797308211323-5700`（标题“派发两个后台子Agent”）：
   - 主 run `4513`：`status=1`、`llm_call_count=2` / 明细 2、`tool_call_count=2` / 明细 2、`finished_at` 非空；
   - 两个 `Agent` 工具调用均记录了 `child_session_id` 与 `child_request_id`；
   - 后台回传 run `4516`、`4517`：均 `status=1`、LLM 明细 1、`finished_at` 非空；
   - `ai_agent_dialogue_run` 实际 3 行 = `session.run_count = 3`、`finished_run_count = 3`、`failed_run_count = 0`；
   - 浏览器刷新后主轮输入/最终回复、两张子 Agent 卡、两条后台结果轮全部恢复，页面不再停留在“工作中”；
   - 切换到其他会话再切回，主轮与后台结果轮完整保留；
   - 日志中主 run / 后台 run 的 `invocationId` 均为非空数值，未出现 `parent runId absent`、`createRun failed` 或并发重复插入记录。
2. 会话 `session-1797308355120-449`（标题“异步派发子Agent解释CAS”）：
   - 运行中切到其他会话再切回，用户输入、运行态/完成态和回复均正常；
   - 主 run `4518`：`status=1`、LLM 明细 2、工具明细 1、`finished_at` 非空；
   - 后台回传 run `4520`：`status=1`、LLM 明细 1、`finished_at` 非空；
   - 实际 2 行 run = `session.run_count = 2`、`finished_run_count = 2`；主轮与后台结果轮均正常展示。

### 9.3 观察项（不属本计划范围，未改动）

- 第一条会话中两个后台任务分别完成后触发了两轮后台唤醒，第二轮唤醒收到一条重复提醒（`react drained background notifications count=1 taskIds=[4d38d8c5735d]`），随后模型回复“两个后台任务此前都已汇报完毕，没有新增结果”。该现象来自 session inbox 通知投递/确认链路，与本次 run 身份创建修复无关，run 行数、计数与轨迹均正确；如需处理应单独审计 inbox 认领/ACK 时序。
