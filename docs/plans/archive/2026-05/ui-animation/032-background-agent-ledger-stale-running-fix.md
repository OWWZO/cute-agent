# 032 — 修复后台子 Agent「运行时间无限累加」：账本 ACK 抢占终态 + 存量数据修复

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

> **状态：待执行（未动代码）**
>
> 本文档自包含：现象、根因（含 DB 实证与文件:行号）、P0 后端根修 / P1 存量修复 / P2 前端兜底三层方案、
> 每层的具体改法、测试点、验收标准与验证命令。执行 agent 按 §4 → §5 → §6 顺序做，
> §6 为可选。所有结论已在 2026-10-16 诊断会话中逐环验证（本地库 `ai-agent-station` 实锤）。

---

## 1. 现象

右上角「智能体」面板（`BackgroundAgentsPanel`）中，已全部结束的后台子 Agent 仍显示
「N 运行」，且「已运行 X 分 Y 秒」从**派发时刻**起无限累加；同批派发的 N 个条目 elapsed 完全相同
（实测：10 个条目全部「已运行 302 分 25 秒」≈ 13:32 派发到 18:35 截图时刻）。

时间线里的「后台 Agent 过程」卡同样停在运行态（`后台运行中，等待输出`）。

**只在刷新页面 / 断线重连 / 从历史打开会话时复现**；实时 SSE 流内正常（完成后秒级刷新为终态）。

## 2. 根因（后端账本，非前端组件）

### 2.1 因果链（每环已验证）

1. **派发时抢先写终态。** 异步派发走 `AgentDispatchTool.execute` → `BackgroundSubAgentExecutor.submit`
   立即返回 ACK 回执（成功 payload）。随后 `ToolExecutionPipeline.finishToolInvocation`
   （`Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java:798-837`）
   把它当普通工具完成处理：`ledgerStatus(outcome)`（同文件 `:559-567`）对成功 outcome 返回
   `STATUS_SUCCESS`，于是 `ai_agent_tool_invocation` 行立即变为**终态**（status=1、finished_at 已写），
   而 observation 写的是 ACK 回执 JSON——内含 `"status":"running"` 和 `task_id`。
2. **真结束时被 SQL 守卫挡掉。** 后台任务完成 → `BackgroundSubAgentExecutor.persistLedgerSettlement`
   （`.../subagent/BackgroundSubAgentExecutor.java:211-261`）再次调用 `finishToolInvocation` 写真正的
   终态 observation（status=completed + content + totalDurationMs）。但 mapper 的更新带守卫
   （`Reactor-agent-app/src/main/resources/mybatis/mapper/tool_invocation_ledger_mapper.xml:79-94`）：

   ```sql
   WHERE id = #{id} AND deleted = 0 AND status = 0 AND finished_at IS NULL
   ```

   行在步骤 1 已终态 → **匹配 0 行，结算 observation 静默丢失**。
   `AgentExecutionRecorderImpl.finishToolInvocation`（`.../ledger/impl/AgentExecutionRecorderImpl.java:272-290`）
   不检查 affected rows、无日志，失败完全无声。
3. **历史回放把陈旧 ACK 当现状。** 会话历史/回放帧由账本投影生成：
   `DefaultToolInvocationProjector.project`（`.../ledger/replay/projector/impl/DefaultToolInvocationProjector.java:30`）
   把 `invocation.getLlmObservation()` **原样**塞进 `toolResult.toolResult`。
   前端 `resolveSubAgentDisplay`（`ui/src/utils/chat/subagent.ts:342-365`）解析该 JSON，
   `parsed.status === "running"` → `status = "running"` →
   `BackgroundAgentsPanel` 的 `projectDockTasks` 判 `state = "run"`，
   `AgentRow`（`ui/src/components/ChatView/BackgroundAgentsPanel.tsx`）按
   `formatBackgroundAgentElapsed(now - startedAtMs)` 计时，`startedAtMs` 取自 messageTime（≈派发时刻）→ 无限累加。
   时间线的 `BackgroundAgentProcessCard` 同样读到 running。

### 2.2 DB 实证（本地库 ai-agent-station，session 1792128669703-6855）

```sql
SELECT id, tool_call_id, status, LEFT(llm_oberserve, 120) AS obs, finished_at
FROM ai_agent_tool_invocation
WHERE run_id IN (SELECT id FROM ai_agent_dialogue_run WHERE request_id='1792128669703-6855')
  AND tool_name='Agent' ORDER BY id LIMIT 5;
```

结果：全部 `status=1`（终态）、`finished_at` 已写、`llm_oberserve` 全是派发时的 ACK 回执
（`{"tool":"Agent","ok":true,"status":"running","task_id":"...","agentId":"...","childSessionId":"sub..."}`）——
结算 observation 从未落库。

### 2.3 波及范围

- 所有 `run_in_background=true` 的 **Agent 派发**与 **SendMessage 后台续跑**（两者共用
  `BackgroundSubAgentExecutor.submit`，回执形状相同：含 `run_in_background:true` 与 `task_id`）。
- 快速完成（`settleLedgerIfTerminal` 在管线尾部即时结算，`ToolExecutionPipeline.java:828-836`）能补救；
  正常秒级以后完成的任务全部中招。
- 实时 SSE 路径本来就是对的（结算 tool_result 经活连接推送合并），本 bug 只污染账本/历史回放。

## 3. 修复策略总览

| 层 | 内容 | 必要性 |
|---|---|---|
| P0 | 管线对「后台 ACK」outcome 不写终态（status 保持 RUNNING、finishedAt=null），让 settle 能过守卫 | **必须**（根修） |
| P1 | 存量陈旧行一次性修复 SQL（ACK → 结算回执） | **必须**（修已有脏数据） |
| P2 | 前端对「陈旧的 running 卡」兜底（不无限计时） | 可选（防观感误导） |

## 4. P0 — 后端根修（ToolExecutionPipeline）

### 4.1 判定「后台 ACK」

在 `ToolExecutionPipeline.finishToolInvocation`（`:798`）写库前判定。判定逻辑建议下沉到
`BackgroundSubAgentExecutor` 新增静态方法（回执格式的知识归它所有）：

```java
// BackgroundSubAgentExecutor.java
/** 后台派发 ACK 回执：run_in_background=true，说明子 Agent 仍在跑，工具调用未完成 */
public static boolean isBackgroundAckObservation(String llmObservation) {
    if (StringUtils.isBlank(llmObservation)) {
        return false;
    }
    try {
        Map<?, ?> parsed = JSON.parseObject(llmObservation, Map.class);
        return parsed != null && Boolean.TRUE.equals(parsed.get("run_in_background"));
    } catch (Exception e) {
        return false;
    }
}
```

### 4.2 改 finishToolInvocation 的写入参数

`ToolExecutionPipeline.java:814-827` 现状：

```java
context.getExecutionRecorder().finishToolInvocation(ToolInvocationFinishRecord.builder()
        .toolInvocationId(toolInvocationId)
        ...
        .status(ledgerStatus(outcome))
        .llmObservation(outcome == null ? null : StringUtils.defaultIfBlank(
                outcome.getLedgerObservation(), outcome.getLlmObservation()))
        ...
        .finishedAt(finishedAt)
        .build());
```

改为（仅当 toolName ∈ {`Agent`, `SendMessage`} 且 observation 是后台 ACK 时走 provisional 分支）：

```java
String observation = outcome == null ? null : StringUtils.defaultIfBlank(
        outcome.getLedgerObservation(), outcome.getLlmObservation());
boolean backgroundAck =
        (AgentDispatchTool.NAME.equals(toolName) || TaskToolNames.SEND_MESSAGE.equals(toolName))
                && BackgroundSubAgentExecutor.isBackgroundAckObservation(observation);
// 后台 ACK 不是工具完成：子 Agent 还在跑。写 RUNNING + finishedAt=null，
// 让 BackgroundSubAgentExecutor.persistLedgerSettlement 的终态更新能过 mapper 守卫
// （status=0 AND finished_at IS NULL）。
int ledgerStatus = backgroundAck ? ExecutionLedgerConstants.STATUS_RUNNING : ledgerStatus(outcome);
LocalDateTime ledgerFinishedAt = backgroundAck ? null : finishedAt;
```

其余字段不变。`toolName` 的取值沿用方法内已有的解析（`:807-809`，注意 dispatch 为空时从
`command.getFunction().getName()` 取）。

### 4.3 为什么这样是安全的

- 创建时（`createToolInvocations`）行本就是 status=0、finished_at=null；provisional 写保持现状语义：
  工具调用**确实**还在进行（子 Agent 在后台跑）。
- settle 到达时 `persistLedgerSettlement` 的正常更新即可过守卫（status=0 且 finished_at IS NULL）落终态。
- `settleLedgerIfTerminal`（管线尾 `:828-836`，处理「瞬间就完成」的竞态）同样能工作。
- 后台任务永不结算的极端场景（JVM 被杀）→ 行留 running → 已有 `BackgroundRunReconciler`
  （Z2，`.../ledger/reconcile/BackgroundRunReconciler.java:148`）启动时收敛为 STOPPED，无需新机制。
- 同步派发（observation 无 `run_in_background`）与其他所有工具：路径完全不变。

### 4.4 需要同步检查的点

- `TaskToolNames.SEND_MESSAGE` 常量位置：`.../runtime/tool/common/planmode/TaskToolNames.java`。
- 失败回执（submit 抛异常的 `failureFrom`）不含 `run_in_background` → 仍写 FAILED 终态，正确
  （该路径不会有后续 settle）。
- 回归排查：`grep -rn "finishToolInvocation" --include=*Test*.java`，确认没有既有测试断言
  「Agent 派发后 tool_invocation 立即为终态」——若有，按新语义更新。

## 5. P1 — 存量数据修复（幂等 SQL）

### 5.1 目标行

`ai_agent_tool_invocation` 中 `status=1`（终态）但 `llm_oberserve` 仍是 ACK 回执
（JSON 内含 `"status":"running"`）的行。识别方式（避免误伤正常终态行）：

```sql
status = 1
  AND llm_oberserve LIKE '%"run_in_background":true%'
  AND llm_obeserve LIKE '%"status":"running"%'   -- 注意库列名拼写：llm_oberserve
```

> 列名是历史上拼错的 `llm_obeserve`（mapper `:82` 有注释佐证），SQL 里照写。

### 5.2 修复数据源

`ai_agent_background_task`（列已确认）：`task_id / status / output / error_msg /
total_duration_ms / ended_at_ms / agent_id / agent_type`。从 ACK 的 `task_id` 关联。

### 5.3 迁移文件

新建 `db/migrations/20261016_background_agent_invocation_backfill.sql`，要点：

1. **UPDATE … JOIN**（MySQL 8.0 支持）：把 `ai_agent_tool_invocation.llm_oberserve` 改写为
   与实时 settle 同形的回执；`status` / `finished_at` / `duration_ms` 保持终态值不动
   （步骤 1 已写好，只是 observation 错）。

   ```sql
   UPDATE ai_agent_tool_invocation t
   JOIN ai_agent_background_task b
     ON JSON_UNQUOTE(JSON_EXTRACT(t.llm_oberserve, '$.task_id')) = b.task_id
   SET t.llm_oberserve = JSON_OBJECT(
         'tool', 'Agent',
         'ok', b.status = 'completed',
         'status', b.status,
         'agentId', b.agent_id,
         'agentType', b.agent_type,
         'childSessionId', JSON_UNQUOTE(JSON_EXTRACT(t.llm_obeserve, '$.childSessionId')),
         'description', b.description,
         'content', COALESCE(b.output, ''),
         'totalToolUseCount', b.total_tool_use_count,
         'totalDurationMs', b.total_duration_ms,
         'run_in_background', true,
         'errorMsg', COALESCE(b.error_msg, '')
       )
   WHERE t.status = 1
     AND t.llm_obeserve LIKE '%"run_in_background":true%'
     AND t.llm_obeserve LIKE '%"status":"running"%';
   ```

   执行前务必先 `SELECT` 同样 JOIN 条件核对行数与样例（见 §8）。
2. **兜底 UPDATE**：ACK 的 task_id 在 background_task 找不到（任务行已清/从未落库）的行，
   至少把 observation 的 status 改掉，绝不留 running：

   ```sql
   UPDATE ai_agent_tool_invocation
   SET llm_oberserve = JSON_SET(
         llm_obeserve,
         '$.status', 'failed',
         '$.errorMsg', 'ledger settlement lost (backfill: background task row missing)'
       )
   WHERE status = 1
     AND llm_obeserve LIKE '%"run_in_background":true%'
     AND llm_obeserve LIKE '%"status":"running"%';
   ```
3. 幂等：两条都带 `LIKE '%"status":"running"%'` 条件，重跑只影响未修行。
4. `status='stopped'/'lost'` 的任务行也按同形写入（`ok` 取 false），不特殊化。

### 5.4 执行要求

按仓库约定（MEMORY.md）：`db/migrations/*.sql` 需**手工执行到本地库**
（`/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql -h 127.0.0.1 -u root -p123456 ai-agent-station`），
执行前后各跑一次 §8 的核对 SELECT。

## 6. P2 — 前端兜底（可选）

即使 P0+P1 落地，也对「数据陈旧」留最后一道观感防线。改
`ui/src/components/ChatView/BackgroundAgentsPanel.tsx` 的 `AgentRow` 与
`ui/src/components/Dialogue/tools/BackgroundAgentProcessCard.tsx`：

- running 态且 `now - startedAtMs > 2h`（阈值常量，命名如 `STALE_RUNNING_MS`）：
  不再显示递增的「已运行 X 分 Y 秒」，改显「状态未知（数据陈旧）」；头部计数可选择把这类
  不计入「N 运行」（需要把陈旧判定提到面板层，`runningCount` 同步排除）。
- 若实施，同步更新 `BackgroundAgentsPanel.test.tsx` / `BackgroundAgentProcessCard.test.tsx`。

## 7. 测试计划

### 7.1 后端（P0）

新增/扩展单测（建议放 `Reactor-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
同目录，类名如 `BackgroundAgentLedgerStatusTest`）：

1. **ACK 不写终态**：模拟 Agent 工具后台派发（observation 含 `run_in_background:true`），
   断言 `finishToolInvocation` 收到 `status=RUNNING(0)` 且 `finishedAt=null`。
2. **settle 能覆盖**：紧接一次 `persistLedgerSettlement`（等价调 `BackgroundSubAgentExecutor`
   的 settle 路径），断言库内行 status=SUCCESS、observation 为结算回执（含 content/totalDurationMs）。
   若单测接真实库，用 `@MybatisTest` 或既有 repository 测试模式（参照现有 ledger 测试）。
3. **同步派发不受影响**：observation 无 `run_in_background` → 仍写 SUCCESS 终态。
4. **SendMessage 后台续跑**同 1+2 再跑一遍。
5. 运行方式（项目约定）：`mvn test -pl Reactor-agent-domain -am -DskipTests=false
   -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BackgroundAgentLedgerStatusTest`
   （一次测一个类）。

### 7.2 P1

SQL 无自动化测试，验收靠 §8 查询。

### 7.3 回归

- `grep -rn "finishToolInvocation" --include=*Test*.java` 全仓排查语义翻转。
- 后端既有相关测试：`SubAgentDispatchTest`、`SubAgentParentToolUseIdTest`、
  `ToolArtifactBindingRuntimeTest`（app 模块）全绿。
- 前端若动 P2：`cd ui && npx vitest run src/components/ChatView src/components/Dialogue/tools`。

## 8. 验收标准与验证命令

**P0 验收**（本地起服务后做一次真实异步派发，或直接跑 §7.1 单测）：

```sql
-- 派发后、完成前：行应为 running(0)、finished_at NULL、obs 是 ACK
SELECT id, status, finished_at, LEFT(llm_obeserve, 90) FROM ai_agent_tool_invocation
WHERE tool_name='Agent' ORDER BY id DESC LIMIT 3;
-- 完成后：status=1、obs 含 "status":"completed" 与 content/totalDurationMs
```

**P1 验收**（执行迁移前后各跑一次）：

```sql
-- 修复前：>0 行为脏数据
SELECT COUNT(*) FROM ai_agent_tool_invocation
WHERE status=1 AND llm_obeserve LIKE '%"run_in_background":true%'
  AND llm_obeserve LIKE '%"status":"running"%';
-- 修复后必须为 0
-- 抽样核对改写结果
SELECT t.id, b.status, t.llm_obeserve FROM ai_agent_tool_invocation t
JOIN ai_agent_background_task b
  ON JSON_UNQUOTE(JSON_EXTRACT(t.llm_obeserve, '$.task_id')) = b.task_id
WHERE t.tool_name='Agent' ORDER BY t.id DESC LIMIT 5;
```

**前端验收**：刷新曾异步派发的会话 → 右上角面板显示「N 个智能体」而非「N 运行」、
条目为「已完成 · Xm Ys」；时间线过程卡为「已收到子智能体回传」。

**全量回归基线**（与改动前对比）：`cd ui && npx tsc -b && npx vitest run`
（已知基线失败 2 个：`GeneralInput`「深度思考」、`WorkspaceMRag utils`，不得新增）；
eslint 逐个改动文件与 HEAD 比对，增量净增 0。

## 9. 风险与回滚

- **P0 风险**：若某后台任务的 settle 因未知原因永不到达，tool_invocation 会保持 running 直到
  `BackgroundRunReconciler` 在下次启动收敛——这是既有设计（Z2），可接受。回滚 = revert 该 commit，
  行为回到「立即写终态」。
- **P1 风险**：UPDATE…JOIN 写错列会污染 observation。缓解：迁移内先 SELECT 核对（§5.3）、
  条件带 `status=1 AND LIKE running` 双保险；执行前对本地库做一次
  `mysqldump` 或至少 `CREATE TABLE ai_agent_tool_invocation_bak AS SELECT ...` 备份目标行。
- **P2 风险**：阈值判定可能把「真跑了 >2h」的任务误标陈旧——只影响 UI 文案，不碰数据；
  不愿承担就不做 P2（P0+P1 已修复根因）。

## 10. 涉及文件清单

| 文件 | 改动 |
|---|---|
| `Reactor-agent-domain/.../subagent/BackgroundSubAgentExecutor.java` | 新增 `isBackgroundAckObservation` 静态方法 |
| `Reactor-agent-domain/.../agent/ToolExecutionPipeline.java` | `:798` 方法内 provisional 分支（§4.2） |
| `db/migrations/20261016_background_agent_invocation_backfill.sql` | 新增，存量修复（§5） |
| 后端单测（新建 `BackgroundAgentLedgerStatusTest` 或扩 `SubAgentDispatchTest`） | §7.1 |
| （可选）`ui/src/components/ChatView/BackgroundAgentsPanel.tsx`、`ui/src/components/Dialogue/tools/BackgroundAgentProcessCard.tsx` + 对应测试 | P2（§6） |
