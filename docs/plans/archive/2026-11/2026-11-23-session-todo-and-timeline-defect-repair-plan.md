---
title: 会话 Todo 持久化与执行时间线缺陷修复计划
status: draft
owner: wwz
created: 2026-11-23
last_reviewed: 2026-11-23
scope: Cute-agent / 会话 Todo 持久化 + 失败工具回放 + 时间线分段
supersedes:
superseded_by:
---

# 会话 Todo 持久化与执行时间线缺陷修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

> 目标：修复「刷新后 Todo 回到初始态」「失败的工具卡刷新后变成成功」「每次 TodoWrite 都把
> 『执行了 N 个步骤』切断重来」三类缺陷，并把「两条中间回复」判定为非缺陷、明确不做改动。
>
> 结论先行：这四条现象里只有 **1 条是数据正确性问题（P0）**，其余两条是显示层缺陷，
> 还有 1 条是正常行为。P0 会静默丢数据，必须最先修。

## 1. 现象与定性

| 编号 | 现象 | 定性 | 责任层 |
| --- | --- | --- | --- |
| A | 同一轮出现两张 `Write` 卡 | 非缺陷：模型真的调用了两次 | 模型行为 |
| B | 第一张 `Write` 看起来「写了但没落盘」 | 缺陷：失败态在回放中丢失 | 后端回放投影 |
| C | 出现两条中间回复 | 非缺陷：两轮真实模型输出 | 无 |
| D | 每次改 Todo 都新增一块 UI 并「重新计数」 | 缺陷：Todo 被当成 HITL 同类切段 | 前端时间线分段 |
| E | 刷新后 Todo 即使全完成也回到初始态 | 缺陷（最严重）：持久化写入被唯一键挡住且异常被吞 | 后端持久化 |

## 2. 证据（来自本机会话真实账本）

会话 `session-1795441687436-4578`，run `1795441689094-2738`。

### 2.1 现象 A / B：两次 Write，第一次缺 `path`

```sql
SELECT id, tool_name, status, error_msg,
       JSON_UNQUOTE(JSON_EXTRACT(input_json,'$.path')) AS path,
       CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(input_json,'$.content'))) AS content_len
FROM ai_agent_tool_invocation WHERE id IN (22657, 22658);
```

实测结果：

| id | tool_name | status | error_msg | path | content_len |
| --- | --- | --- | --- | --- | --- |
| 22657 | workspace_write | 2（FAILED） | `path is required` | `NULL` | 22022 |
| 22658 | workspace_write | 1（SUCCESS） | `NULL` | `backtest/build_report.py` | 24447 |

`22657` 的 `input_json` 键集合只有 `["intent", "content"]`，确实没有 `path`，在校验阶段即被拒，
一个字节都没写。**「没落盘」是真的，因为它本来就失败了。**

### 2.2 现象 B 的真正缺陷：回放丢失失败态

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/AbstractToolInvocationProjector.java:257`

```java
private Map<String, Object> newToolReplayEnvelope(ToolInvocationView invocation, String messageType) {
    ...
    boolean running = invocation != null
            && Integer.valueOf(ExecutionLedgerConstants.STATUS_RUNNING).equals(invocation.getStatus());
    response.put("isFinal", !running);
    response.put("finish", !running);
    if (running) {
        response.put("status", "running");
    }
    return response;
}
```

只写 `running`，**失败既不写 `status: failed` 也不写 `errorMsg`**。前端
`ui/src/components/Dialogue/tools/toolTaskAdapter.ts` 的 `resolveTaskToolStatus` 读不到
`failed`/`error` 时走兜底 `return "ok"`，于是失败卡被渲染成「成功但内容为空」。

### 2.3 现象 D：Todo 与 HITL 共用 `interactive` 分段语义

`ui/src/components/Dialogue/agentProcessModel.ts:249`

```ts
session_tasks: "interactive",
```

`agentProcessModel.ts:904` 起：

```ts
// 3.5) 富交互步骤（AskUserQuestion / ExitPlanMode / 桌面控制）：**先切开前面的工具组**。
if (step.kind === "interactive") {
  flushWorkGroup(false);
  buffer.push(step);
  continue;
}
```

`interactive` 的「切段」语义本意是给 **AskUserQuestion / PlanApproval / 桌面控制** 用的——
那类步骤要停下来等用户，必须打断时间线。Todo 是**会话状态**，不是一次执行步骤，却被塞进同一分类，
于是每次 `TodoWrite` 都会：切掉前一组 → 自己成段 → 后面的工具再开新组。

同一 run 内 `TodoWrite` 出现在 `llm_invocation` 第 2、3、4 轮，等于把时间线切了三刀。

### 2.4 现象 E：软删除撞唯一键，异常被静默吞掉

表结构（`Cute-agent-app/src/main/resources/db/schema.sql:819`）：

```sql
UNIQUE KEY uk_session_todo (session_id, task_id, deleted)
```

写入路径（`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistence.java:50`）：

```java
sessionTodoDao.softDeleteAllBySessionId(sid);   // deleted: 0 -> 1
...
sessionTodoDao.upsert(toTodoPo(sid, item));      // 插入 deleted = 0
```

- 第 1 次替换：旧行 `0 -> 1`，新行插 `0`，正常。
- 第 2 次替换：又要把 `0 -> 1`，但表里**已存在同 `task_id` 的 `deleted=1` 行** → 唯一键冲突。

在目标库上实测复现：

```text
ERROR 1062 (23000): Duplicate entry 'zz-repro-1-1-1' for key 'ai_agent_session_todo.uk_session_todo'
```

随后 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/SessionTaskListStore.java:149`：

```java
} catch (Exception ignored) {
    // best-effort
}
```

异常被吞。结果：内存已更新（实时 SSE 正确）→ 数据库停留在第一次快照 → 刷新读库回到初始态。

库内实测吻合：

```sql
-- 该会话 TodoWrite 调用了 6 次，其中 22606 已是 5 项全 completed
-- 但库里 deleted=0 的 5 行全部停在 19:17:27 那次的内容与状态
SELECT session_id, task_id, deleted, status, create_time, update_time
FROM ai_agent_session_todo WHERE session_id='session-1795432534506-7771'
ORDER BY deleted DESC, seq_no, id;
```

同时 `session-1795435001927-9469` 里能同时看到 `deleted=1` 的旧行与 `deleted=0` 的新行
（同一秒创建），正是「第一次成功、第二次开始撞键」的指纹。

## 3. 根因链

三条缺陷共享一个更深的设计问题，但必须分开修，因为它们各自的失败模式不同：

1. **「会话状态」被按「执行步骤」建模**（D）。
   Todo 是会话当前状态，却被塞进时间线步骤分类，还借用了 HITL 的切段语义。
2. **「失败」是步骤的终态，却在回放投影里被抹平**（B）。
   实时链路会写 `status: failed`，历史投影只写 `running`，两套契约不一致。
3. **「状态快照」用软删除 + 唯一键建模，天然只能容纳一份历史**（E）。
   第二次覆盖必撞键，而错误又被 `catch ignored` 静默，导致内存与数据库长期分叉。

其中第 3 条最危险：它不报错、不告警，只在刷新时暴露。所有「刷新后数据回退」类问题，
都应优先怀疑这种「写了但被吞了」的路径。

## 4. 修复方案

### 4.1 P0：Todo 持久化改为「硬删除 + 事务 + 可观测」

**为什么优先**：这是唯一会丢用户可见数据的缺陷，且修好后 E 立即消失。

**设计判断**：Todo 是会话当前状态，不是历史记录；审计价值由
`ai_agent_tool_invocation` 里的 `TodoWrite` 调用本身承担。因此不需要保留软删除行，
`deleted` 列只为兼容旧数据保留。

#### 改动点

1. `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/ISessionTodoDao.java:20`
   - `softDeleteAllBySessionId` 改名为 `deleteAllBySessionId`，语义为物理删除。

2. `Cute-agent-app/src/main/resources/mybatis/mapper/session_todo_mapper.xml:45`
   - 把 `UPDATE ... SET deleted = 1` 改为 `DELETE FROM ai_agent_session_todo WHERE session_id = #{sessionId}`。
   - `selectBySessionId` 的 `AND deleted = 0` 保留，兼容尚未清理的历史行。

3. `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistence.java:50`
   - `replaceTodos` 加 `@Transactional(rollbackFor = Exception.class)`，保证「删除 + 重插」原子化。
     当前没有事务，中途失败（如 `subject` 超过 512 字符）会先删光旧列表再抛错 → 直接丢数据。
   - 调用改为 `deleteAllBySessionId`。

4. `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/SessionTaskListStore.java:149`
   - `catch (Exception ignored)` 改为 `log.error` 并带上 `listId` 与条目数。
   - **不改为向上抛**：保持「推送/持久化是 best-effort」的既有契约，避免 Todo 落库失败
     反向打断 Agent 主循环。但必须留下可诊断日志，不能再静默。
   - `SessionTaskListStore` 目前没有 logger，需要补 `@Slf4j` 或静态 logger。

5. 新增一次性清理迁移 `db/migrations/20261123_session_todo_purge_soft_deleted.sql`
   - 删除历史 `deleted = 1` 行，避免表无界增长：
     ```sql
     DELETE FROM ai_agent_session_todo WHERE deleted = 1;
     ```
   - 迁移前后各跑一次计数校验（见 6.1）。
   - 本项目没有 Flyway/Liquibase，迁移文件由人工执行，需在文件头注明。

#### 边界与不做的事

- **不改唯一键**。改为物理删除后 `(session_id, task_id, deleted)` 不会再冲突；
  改键需要先清重复行，收益低、风险高，本轮不做。
- **不改 `SessionTaskComposerBar` / `resolveSessionTaskSnapshot` 的实时优先级**。
  实时 `session_tasks` 事件仍优先于 bootstrap 快照，空列表仍表示显式清空。
- **不改 bootstrap 契约**。`sessionTasks` 字段与 `TasklistPersistencePort` 不变。

#### 测试

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/TasklistPersistenceHookTest.java`
  - 新增：连续两次 `replaceAll` 后重新 `new SessionTaskListStore(...)` 仍读到第二次内容。
  - 新增：第二次写入为「全部 completed」时，重载后状态仍为 completed（对应现象 E）。
- 新增 `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistenceReplaceTest.java`
  - mock `ISessionTodoDao`，断言 `replaceTodos` 先调用 `deleteAllBySessionId`，再逐条 `upsert`；
  - 断言 `upsert` 抛异常时异常向外传播（由事务回滚），不被吞。

### 4.2 P1：回放投影补齐失败态，并让旧历史也能显示失败

**为什么两处都改**：后端只影响「修复之后新产生的回放」；已经写进
`ai_agent_timeline_item.payload.eventData` 的旧会话不会自动重写，需要前端用
`frame.itemStatus` 兜底。

#### P1a 后端：信封写真实终态

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/AbstractToolInvocationProjector.java:257`

`newToolReplayEnvelope` 按 `ExecutionLedgerConstants` 映射为前端认识的线协议值：

| 账本状态 | 常量 | 线上 `status` | 附加字段 |
| --- | --- | --- | --- |
| `STATUS_RUNNING` (0) | 运行中 | `running` | 无 |
| `STATUS_SUCCESS` (1) | 成功 | `success` | 无 |
| `STATUS_FAILED` (2) | 失败 | `failed` | `errorMsg` |
| `STATUS_TIMEOUT` (3) | 超时 | `failed` | `errorMsg` |
| `STATUS_STOPPED` (4) | 用户停止 | `cancelled` | 无 |

`STATUS_WAITING_INPUT` (5) 本轮**不映射**：HITL 卡片由专用 projector 负责，
在通用信封里改状态会波及 AskUser / PlanApproval 卡片，超出本次范围。

同时把 `errorMsg` 也写进 `toolResult` 载荷（`buildToolResultResponse` 已在
`resolveProjectedResultText` 里对失败取 `errorMsg`，无需重复改）。

**注意**：`isFinal` / `finish` 的现有推导（`!running`）保持不变，不要顺手改成「只有 success 才 final」。

#### P1b 前端：用帧状态兜底旧历史

`ui/src/utils/chat/timelineFrameProjection.ts` 的 `applyTimelineFrameToChat`，
在 `combineData(eventData, chat)` 之前：

- 若 `frame.status`（或 `frame.itemStatus`）为 `FAILED` / `TIMEOUT` / `STOPPED`，
  且 `eventData.resultMap.status` 为空，则注入 `status: "failed"`（STOPPED 注入 `cancelled`）。
- 若 `frame.errorMsg` 有值且 `eventData.resultMap.errorMsg` 为空，则一并注入。

**只做降级、不做升格**：绝不把 `success` 强行注入过程帧，避免把仍在进行中的卡片提前封口。

#### 测试

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolInvocationProjectorStatusTest.java`
  - 新增：失败调用经 `DefaultToolInvocationProjector` 投影后，
    信封含 `status=failed` 与 `errorMsg`，且 `toolResult.toolResult` 等于错误文本。
  - 新增：成功调用信封含 `status=success`。
- `ui/src/utils/chat/timelineFrameProjection.test.ts`（若不存在则新建）
  - 旧帧（无 `status`）但 `itemStatus=FAILED` → 卡片 `resolveTaskToolStatus` 返回 `error`。
  - 成功帧不被强行写入 `status`。

### 4.3 P2：把 Todo 从「切段」语义中拆出来

**目标**：Todo 写多少次都不切断「执行了 N 个步骤」，并且它仍然在时间线里可见
（保留现有的「开始『…』/ 完成『…』」安静提示行）。

#### 设计

新增步骤类型 `notice`，与 `thinking` 一样「进缓冲、不切段」，但不计入步骤数：

1. `ui/src/components/Dialogue/agentProcessModel.ts`
   - `ProcessStepKind` 增加 `"notice"`。
   - `STEP_KIND_AFTER_SUBAGENT.session_tasks` 从 `"interactive"` 改为 `"notice"`。
   - `countsAsExecutableStep` 对 `notice` 显式返回 `false`（不计入 N）。
   - `segmentProcessSteps` 中，`notice` 不触发 `flushWorkGroup`，直接 `buffer.push(step)`。
   - `flushWorkGroup`：
     - 增加 `notices` 过滤；
     - `if (!executables.length)` 的「仅思考」短路条件改为「无 executable 且无 notice」；
     - `ordered` 的过滤条件补上 `isNoticeStep`，否则 notice 会在组内被丢弃。
   - `expandable` 的 kind 判断补上 `"notice"`，与 `"interactive"` 并列。

2. `ui/src/components/Dialogue/AgentStepTimeline.tsx`
   - `isRichInlineStep` 已按 `messageType`（`RICH_INLINE_TYPES` 含 `session_tasks`）判定，
     无需改动；确认 `CompactStepRow` 的 `rich` 分支仍渲染 `ToolItem → SessionTaskList`。
   - **必须同步改这里**：`AgentStepTimeline.tsx:633` 的 `stepCount` 是渲染层重新算的
     ```ts
     stepCount: visibleSteps.filter((step) => step.kind !== "thinking" && step.kind !== "assistant_reply").length || visibleSteps.length,
     ```
     notice 会被算进 N，导致标题仍随 Todo 次数增长。要改成排除 `notice`，并保留
     `|| visibleSteps.length` 兜底（否则只剩 notice 时 N=0，会走 `stepCount <= 1` 平铺分支）。
   - 若某组只有 notice（`stepCount = 0`），`ProcessSegmentView` 的
     `stepCount <= 1 && completed` 分支会直接平铺行、不显示「执行了 0 个步骤」标题；
     需要为 `active` 时补一条标题兜底（见下）。

3. 组标题兜底
   - `buildGroupTitle` 在 `stepCount === 0` 时不输出「执行了 0 个步骤」，
     改为空串或「更新任务清单」，由 `StepGroupBlock` 决定是否显示。

4. 耗时估算（实施时新发现的副作用）
   - `estimateDurations` 用「下一个有 `startedAt` 的步骤」作为上一个工具的耗时上界。
     Todo 一旦进组，它自己的时间戳会把前一个工具的耗时拉长（实测 8 秒写入）。
   - 修法：在 `estimateDurations` 里把 `session_tasks` 的 `startedAtMs` 置空，
     使它既不产出耗时、也不成为别人的边界。

#### 备选方案（若要求最小改动）

只把 `session_tasks` 从 `"interactive"` 改成 `"tool"`（一行）。
效果：不再切段，Todo 会作为一步计入 N。
代价：「执行了 N 个步骤」被 Todo 写次数污染（一次任务 6 次 TodoWrite 就多 6 步）。
**不推荐**，仅作为 P2 无法按期完成时的降级路径。

#### 明确不做

- **不删除** `SessionTaskList` 的「开始/完成」提示行。它是用户理解 Todo 变化的唯一时间线反馈。
- **不动** `SessionTaskComposerBar`（输入框上方那份完整清单），它本来就是独立组件。
- **不动** `AskUserQuestion` / `PlanApproval` / `DesktopControl` 的 `interactive` 切段行为。

#### 测试

- `ui/src/components/Dialogue/agentProcessModel.test.ts`
  - 更新第 1293 行断言：`resolveProcessStepKind(plain("session_tasks"))` 期望值由
    `"interactive"` 改为 `"notice"`。
  - 新增回归：`[toolA, session_tasks, toolB]` 只产生 **1 个** group，
    `stepCount === 2`，且 group 内包含 3 条 step。
  - 新增回归：连续两个 `session_tasks` 夹在工具之间，仍只有 1 个 group。
  - 新增边界：只有 `session_tasks` 没有工具时，不产生「执行了 0 个步骤」标题。

## 5. 执行顺序

按「数据正确性 → 显示正确性 → 视觉语义」排序，每批独立可验证、可回滚：

| 批次 | 内容 | 验证 | 风险 |
| --- | --- | --- | --- |
| B1 | P0 全部（DAO/Mapper/事务/日志/迁移） | 后端单测 + 真实库连续两次写入后刷新 | 低（不改表结构） |
| B2 | P1a 后端信封 | `ToolInvocationProjectorStatusTest` | 低（只增字段） |
| B3 | P1b 前端兜底 | 前端单测 + 用旧会话刷新实测 | 低（只降级） |
| B4 | P2 时间线分段 | `agentProcessModel.test.ts` + 浏览器实测 | 中（改分段主逻辑） |

B4 放在最后：它改的是渲染主链路，必须等 B1–B3 稳定后单独验证，避免把
「看起来像没修好」误判成分段回归。

## 6. 验收标准

### 6.1 P0 验收

```sql
-- 迁移前
SELECT session_id, COUNT(*) AS total,
       SUM(deleted = 0) AS live, SUM(deleted = 1) AS soft_deleted
FROM ai_agent_session_todo GROUP BY session_id ORDER BY MAX(update_time) DESC LIMIT 10;
```

1. 迁移后 `soft_deleted` 全为 0。
2. 在任一会话连续触发 2 次以上 `TodoWrite`，且最后一次为「全部 completed」：
   ```sql
   SELECT task_id, status, deleted, update_time FROM ai_agent_session_todo
   WHERE session_id = '<该会话>' ORDER BY seq_no;
   ```
   必须看到 `deleted=0` 且 `status='completed'`。
3. 刷新页面，Todo 保持全部完成态，不回退。
4. 应用日志不再出现被吞的持久化异常；若仍失败，必须能看到 `ERROR` 级日志与 `listId`。

### 6.2 P1 验收

1. 打开本计划第 2.1 节那条旧会话（`22657` 失败写入），刷新后该卡片显示为**失败态**并带
   `path is required`。
2. 新产生一条失败工具调用，刷新前后状态一致。
3. 成功卡片不出现虚假错误样式。

### 6.3 P2 验收

1. 触发一次包含 ≥3 次 `TodoWrite` 的任务，时间线上只出现 **1 个**「执行了 N 个步骤」，
   不再随 Todo 变化重新开始计数。
2. 「开始『…』」提示行仍出现在该组内，位置与工具卡顺序一致。
3. `AskUserQuestion` 仍能正常切断工具组（回归确认 `interactive` 语义未被误伤）。

## 7. 验证命令

后端（注意根 POM 用 `skip.tests`，必须用 `-Dskip.tests=false`）：

```powershell
mvn -pl Cute-agent-domain -am test -Dskip.tests=false `
  -Dtest='TasklistPersistenceHookTest,SessionTaskListStoreReplaceAllTest,ToolInvocationProjectorStatusTest'

mvn -pl Cute-agent-infrastructure -am test -Dskip.tests=false `
  -Dtest='MyBatisTasklistPersistenceReplaceTest,MyBatisTasklistPersistenceBackgroundTaskTest'
```

前端：

```powershell
cd ui
pnpm exec vitest run src/components/Dialogue/agentProcessModel.test.ts `
  src/utils/chat/timelineFrameProjection.test.ts `
  src/components/Dialogue/sessionTaskModel.test.ts
pnpm exec tsc -b --pretty false
pnpm exec eslint src/components/Dialogue/agentProcessModel.ts `
  src/utils/chat/timelineFrameProjection.ts
```

`pnpm run check:tokens` 当前存在约 291 条存量违规，只过滤本次触碰的文件，
不要把存量违规算作本次回归。

## 8. 风险与回滚

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 物理删除后无法回溯 Todo 历史 | 低 | 审计由 `ai_agent_tool_invocation` 承担；迁移前先备份表 |
| 信封新增 `status: success` 改变历史卡片样式 | 低 | 前端 `resolveTaskToolStatus` 本就默认 `ok`，语义一致 |
| 前端兜底把成功卡误判为失败 | 中 | 只对 `FAILED/TIMEOUT/STOPPED` 降级，不注入 `success` |
| `notice` 改动切段主逻辑 | 中 | B4 单独批次；保留「一行降级方案」可随时回退 |
| 事务开启后长事务持锁 | 低 | `replaceTodos` 是短事务（单会话几十行） |

回滚方式：B1 只需把 mapper 的 `DELETE` 改回 `UPDATE ... deleted = 1`（但需同时清掉
`deleted=1` 旧行，否则会复现原缺陷）；B2/B3/B4 均为单文件级改动，可按批次 revert。

## 9. 本次明确不做

- 不重构 Execution Ledger，不改 `ai_agent_timeline_item` 结构。
- 不合并 `SessionTaskComposerBar` 与 `SessionTaskList` 两个 Todo 展示面。
- 不改「两条中间回复」的呈现（C 是正常行为）；P1 修好后中间那个失败的 403 工具卡会显形，
  届时再评估是否需要调整折叠组默认展开策略。
- 不修改 `docs/` 之外的 Git 跟踪内容；本仓库 `docs/` 为本地忽略目录。
