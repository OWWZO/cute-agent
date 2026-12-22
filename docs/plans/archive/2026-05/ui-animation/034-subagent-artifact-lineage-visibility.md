# 034 — 子 Agent 产物进入前端虚拟文件系统：血缘可见性（lineage-scoped visibility）

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

> **状态：待执行（未动代码）· v2（2026-10-17 逐行评审后修订）**
>
> 本文档自包含：现象、根因（含 DB 实证与 `文件:行号`）、L1 后端查询谓词 / L2 回放 fold / L3 前端刷新
> 三层方案，每层的具体改法（SQL / Java / TS 均可直接照抄）、测试点、验收标准与验证命令。
> 执行 agent 按 §5 → §6 → §7 顺序做，每层一个独立提交。所有结论已在 2026-10-17 诊断会话用本地库
> `ai-agent-station` 逐环实证。设计对标 ZCode（`D:/zcode/zcode/ZCode-main`）：文件树以唯一真相源派生，
> 归属与可见性分层，子 agent 产物不挂父卡 observation、只进会话级文件视图。
>
> **v2 修订记录**（评审实证：本地库复跑 + 代码逐行核对，全部数据已复核）：
> 1. **阻塞 1（批量路径 fold 失效）**：§6.1 fold SQL 第二段改为同时重键 `run_id`（`parent.run_id`）与
>    `request_id`（父 run 的 `pr.request_id`）——否则折起来的 artifact 被
>    `resolveArtifactViews` 末尾 `groupingBy(ArtifactView::getRunId)`（`:579-585`）分进「子 run 桶」，
>    批量 `artifactsByRunId.get(run.getId())`（`:146`）取不到，冷恢复/刷新（`queryRunDetails` 批量路径，
>    `ConversationHistoryReplayService:150`）整批失效。
> 2. **阻塞 2（UNION ALL 重复 649 条）**：§6.1 第二段加互斥条件——单 run 版 `a.run_id <> parent.run_id`，
>    批量版 `a.run_id NOT IN (runIds)`。本地库实证：6610 条血缘里 **6513 条是同 run 记卡的历史形态**
>    （子调用直接记在父 run，仅 97 条是 10-15 后全分离的新形态），其中 649 条 visible output artifact
>    会被两段同时命中，且因第二段改写了 `tool_invocation_id`，`UNION` 去重救不了。
> 3. **缺口 3（前台子 Agent 无刷新钩子）**：§7.3 改为在 `useConversationStream` 的两个 `if (finished)`
>    分支（`:2756` 与 `:2823`，均先 `clearActiveRun` + `unbindLiveStream`）统一调新回调
>    `onTurnSettled`——同步终态与后台 `stream_settle` 都走 `finished`，一个钩子同时覆盖。
> 4. 次要修正：父卡判据由 `tool_name IN ('Agent','SendMessage')` 改为子侧 `c.sub_agent_id IS NOT NULL`
>    （`ToolExecutionPipeline.java:302` 保证；本地库 0 条反例）；「索引已就绪」说法有误，
>    新增 `db/migrations/20261017_subagent_lineage_artifact_visibility.sql` 补
>    `(parent_tool_call_id, deleted)` 索引（EXPLAIN 实证分支 2 原驱动表全表扫）；分支 2/3 的
>    「主/兜底」叙事改为「性能取舍 + 失效模式互斥」；§4/§9 明确实时与回放视图不一致是设计选择。

---

## 1. 现象

主 Agent 派发子 Agent 后，子 Agent 调用工具（`workspace_write` / `document_generate` / `deep_search` 等）
产生的文件**不会出现在前端虚拟文件系统**（会话侧栏「会话文件」、工作区文件树、终答相对引用解析）：

- 实时跑完一轮：侧栏/文件树看不到子 Agent 产出的 html/md；刷新或从历史重进会话同样看不到。
- 文件本身是好的：本地库 `ai_agent_artifact` 表里有记录，`download_url` 直链可访问。
- dev 环境复现（两端隔离 flag 实际都开着：`ui/.env` `VITE_SUBAGENT_CHILD_SESSION=1`、
  `Reactor-agent-app/src/main/resources/application-dev.yml` `subagent-isolated-session: true`）；
  prod 两端默认 false（透传模式）下实时流可能短暂漏进侧栏，但历史回放与会话文件清单同样缺失，
  **刷新即丢**——两种模式都不"注册"。

## 2. 根因

### 2.1 三层断点（每环已验证）

1. **账本归属与查询键被 `session_id` 一个字段绑死。** 子 Agent 落独立 run：
   `SubAgentRunner.runUnlocked` → `ExecutionLedgerRunSupport.initializeSubAgentRun`
   （`Reactor-agent-domain/.../ledger/ExecutionLedgerRunSupport.java:83-101`）用 childContext 建 run，
   `session_id = sub_{agentId}`（`SubAgentContextFactory.newChildSessionId`，`:193-197`）。
   子工具产物经 `ToolExecutionPipeline.recordToolArtifacts`（`.../runtime/agent/ToolExecutionPipeline.java:849-886`）
   落到**子 run** 的 invocation 上。
2. **会话级文件清单按 `run.session_id` 直查，天然查不到子会话。**
   `ExecutionLedgerQueryServiceImpl.querySessionArtifacts`（`.../ledger/impl/ExecutionLedgerQueryServiceImpl.java:73-78`）
   → mapper `artifact_ledger_mapper.xml` 的 `queryBySessionId`（`:69-77`）：
   `JOIN ai_agent_dialogue_run r ON r.id = a.run_id WHERE r.session_id = #{sessionId}`。
   这是前端"会话文件"的**唯一持久权威源**（`Home/index.tsx:353-384` → `getSessionFiles` →
   `buildSessionFileManifestTask` → `collectWorkspaceFiles`）。
3. **父会话帧链路在隔离模式下断裂。** 子工具事件只写子会话流，父流仅 `subagent_start/end`
   两条自包含帧（`SubAgentRunner.emitParentSubAgentFrame:502-529`，不含文件）；
   `AgentDispatchTool.buildObservationData`（`.../tool/common/AgentDispatchTool.java:188-209`）回执
   无任何文件字段；前端 `applySubAgentLifecycle`（`ui/src/utils/chat.ts:529-579`）只补
   childSessionId/summary。回放层 `ReplayProjector` 的 bundle 只含父 run 事实
   （`ConversationHistoryReplayService.queryRunReplay:113-118`），子 run artifact 不在其中。

### 2.2 DB 实证（本地库 ai-agent-station）

会话 `session-1792128660698-540`（8 个 `async-html/agent-*.html` 由 8 个子 Agent 写出）：

```sql
-- 现状谓词（前端 files API 在用）：0 条
SELECT COUNT(*) FROM ai_agent_artifact a JOIN ai_agent_dialogue_run r ON r.id=a.run_id
WHERE r.session_id='session-1792128660698-540' AND a.deleted=0 AND a.visibility='visible';
```

而血缘数据**早已完整落库**——`ai_agent_tool_invocation` 有 `parent_tool_call_id` + `sub_agent_id` 列：

```sql
SELECT a.id, a.file_name, t.parent_tool_call_id, t.sub_agent_id
FROM ai_agent_artifact a JOIN ai_agent_tool_invocation t ON t.id = a.tool_invocation_id
WHERE a.run_id IN (2266,2267,2268,2269,2270,2271,2272,2273);
-- 每条 artifact 的 invocation.parent_tool_call_id 都精确指向父会话 Agent 卡的 tool_call_id
-- 全局：7211 条子 agent 工具调用 / 403 个父卡，一条没丢
```

**两种历史形态必须一起考虑**（本地库实证，这是 v2 阻塞 2 的数据依据）：

```sql
-- 同 run 记卡（旧形态，2026-10-15 之前）vs 跨 run 新形态
SELECT SUM(c.run_id = p.run_id) AS same_run, SUM(c.run_id <> p.run_id) AS cross_run, COUNT(*) AS total
FROM ai_agent_tool_invocation c
JOIN ai_agent_tool_invocation p ON p.tool_call_id = c.parent_tool_call_id
WHERE c.parent_tool_call_id IS NOT NULL AND c.sub_agent_id IS NOT NULL;
-- same_run=6513, cross_run=97, total=6610
-- 两种形态下 c.sub_agent_id IS NOT NULL 均 100% 成立（反例 0 条），可作稳定判据
-- 父卡工具名实测只有 Agent（6610/6610），SendMessage 唤醒路径本地无样本——勿把工具名当判据
```

**索引现状（v2 修正：并非"已就绪"）**：

- `ai_agent_tool_invocation.idx_tool_parent_call (run_id, parent_tool_call_id, deleted)` 与
  `uk_run_tool_call (run_id, tool_call_id)` 的**前导列都是 run_id**，按 `parent_tool_call_id` /
  `tool_call_id` 单独查走不上。
- `ai_agent_artifact.idx_artifact_tool (tool_invocation_id, deleted, create_time)` 可用。
- EXPLAIN 实证（分支 2，本地库 1976 行 artifact）：驱动表 `ai_agent_artifact` **type=ALL 全表扫** +
  hash join——本地量级无感，**生产量级必须先加索引**（见 §10 迁移文件）。

### 2.3 关键不变量（谓词设计依据）

- `SubAgentToolFilter.buildDisallowed`（`.../runtime/subagent/SubAgentToolFilter.java:60-76`）剔除
  `Agent` 工具 → **子 Agent 不能再派生子 Agent**，血缘谓词一层即够（未来开放嵌套时升级递归 CTE，
  MySQL 8.0 支持，索引已备）。
- 主 Agent 自己的产物 + 用户上传 input artifacts（`ExecutionLedgerRunSupport.buildInputArtifacts:113-141`，
  `tool_invocation_id` 为 NULL）必须继续可见 → 现有谓词原样保留，只做 OR 扩展。
- `relativePath` 已写入 `metadata_json`（`ToolExecutionPipeline.buildArtifactMetadata:988-1007`）→
  `ArtifactRelativePath.resolve` 读出 → 前端 `normalizeSessionArtifactFiles` 组树，
  子 Agent 的 `async-html/agent-*.html` 会自然成目录，**前端零改动**。

## 3. 修复策略总览

| 层 | 内容 | 必要性 |
|---|---|---|
| L1 | `querySessionArtifacts` 谓词扩展：原样保留 + 卡片血缘（主）+ 会话血缘（兜底） | **必须**（files API / 侧栏 / 文件树 / 历史刷新） |
| L2 | 回放 fold：SQL 层把子 invocation 的 visible artifact `tool_invocation_id` 重键到父 Agent 卡 invocation | **必须**（回放/冷恢复让 Agent 卡带文件，前端现成链路消费） |
| L3 | 流终态（`finished` 双分支）触发会话文件 force 刷新，同步/后台一个钩子覆盖 | **必须**（实时可见性闭环） |

设计原则：**修读不修写**（独立 run / 独立计数是有意设计，一行不动）；**单一概念两处消费**
（血缘谓词同时服务 L1/L2）；**不新增真相源**（artifact 表唯一，父卡文件是按需 fold 的视图）。

## 4. 前置说明（两条链路的行为差异 + 已知视图不一致）

- **隔离模式**（dev 当前，prod 未来默认）：子工具事件只在子会话流 → L2/L3 之前父会话无实时文件，
  L1 刷新后可见。
- **透传模式**（prod 当前默认）：实时流有 `fileListOnly` file 事件短暂进侧栏，但 files API 与回放
  必断 → 刷新即丢。本方案对两种模式一致收敛到「ledger 唯一真相」。
- **已知视图不一致（设计选择，验收不当 bug）**：本方案落地后，**一轮进行中**父会话的 Agent 卡与
  侧栏仍无子 agent 文件（子 agent 没跑完就没有文件）；**该轮 `finished` 后** L3 刷新即刻可见，
  回放/冷恢复（L2）也一直可见。这是「父卡不囤文件、文件归会话级视图」的分层代价，
  与 ZCode 一致（ZCode 父时间线的 agentToolCall work item 同样不带文件，文件只出现在工作区树）。

## 5. L1 — 后端查询谓词（mapper + DAO + service）

### 5.1 mapper：`queryBySessionId` 扩展为三分支 UNION

文件：`Reactor-agent-app/src/main/resources/mybatis/mapper/artifact_ledger_mapper.xml`（现 `:69-77`）。

```sql
<select id="queryBySessionId" resultMap="ArtifactRecordMap">
    SELECT a.* FROM ai_agent_artifact a
    INNER JOIN ai_agent_dialogue_run r ON r.id = a.run_id
    WHERE r.session_id = #{sessionId}
      AND a.deleted = 0
      AND a.visibility = 'visible'
    UNION
    SELECT a.* FROM ai_agent_artifact a
    INNER JOIN ai_agent_tool_invocation c ON c.id = a.tool_invocation_id
    INNER JOIN ai_agent_tool_invocation p ON p.tool_call_id = c.parent_tool_call_id
    INNER JOIN ai_agent_dialogue_run pr ON pr.id = p.run_id
    WHERE a.deleted = 0
      AND a.visibility = 'visible'
      AND c.deleted = 0
      AND p.deleted = 0
      AND pr.deleted = 0
      AND c.sub_agent_id IS NOT NULL
      AND pr.session_id = #{sessionId}
    UNION
    SELECT a.* FROM ai_agent_artifact a
    INNER JOIN ai_agent_dialogue_run r ON r.id = a.run_id
    WHERE a.deleted = 0
      AND a.visibility = 'visible'
      AND r.session_id IN (
        SELECT s.session_id FROM ai_agent_dialogue_session s
        WHERE s.parent_session_id = #{sessionId}
          AND s.deleted = 0
      )
    ORDER BY create_time ASC, id ASC
</select>
```

分支语义（**顺序即优先级**）：

1. **原样保留**：主 Agent 产物 + `tool_invocation_id` 为 NULL 的 input artifacts（零回归）。
   注意：同 run 记卡的历史形态（6513 条）本就被这一支覆盖——子调用就在父 run 上，其 artifact
   `a.run_id = 父 run` 直查即得；L1 对新旧两种形态都不会漏。
2. **卡片血缘（保险，非便宜路径）**：artifact 的 invocation 带 `sub_agent_id`（=跑在子 agent 内），
   且其 `parent_tool_call_id` 指向**本会话某工具卡**。价值不在精度而在**失效模式互斥**——它不依赖
   `dialogue_session` 行，覆盖 `ensureChildSession` best-effort 静默降级的场景
   （`SubAgentRunner:536-562`：port 缺失只 warn 并放行，子 run 照跑但无 session 行，分支 3 会漏）。
   代价：今天全表扫，补 §10/§11 索引后转入 `pr → p → c → a` 索引链。
3. **会话血缘（便宜兜底）**：run.session_id 属于本会话的子会话树，走 `run.session_id` 索引。
   覆盖「subagent spawn without parentToolUseId」warn 路径（`SubAgentRunner.java:214-217`，
   血缘断但 session 行在）。

注意事项：

- `UNION`（非 UNION ALL）自带去重——分支 1 与分支 2 对同 run 历史形态返回**完全相同的行**，
  UNION 合并为一行；若是 UNION ALL 这里就会重复。
- MySQL 对复合 `SELECT ... UNION ... ORDER BY` 的排序作用于整体，`create_time ASC, id ASC`
  与原语义一致。
- 实测（2026-10-17 本地库）：分支 1 现为 0 条；分支 2 查出 8 条；分支 3 也 8 条；并集 8 条。
  全局分支 2 覆盖 680 条；52 条 `parent_tool_call_id IS NULL` 的全在旧架构数据
  （`session-sub-*` 前缀旧子会话，`dialogue_session` 无父行，分支 3 也救不了）——**接受为历史损失**，
  不做数据修复。

### 5.2 service：`querySessionArtifacts` 不变，仅谓词随 mapper 生效

`ExecutionLedgerQueryServiceImpl.java:73-78` **无需改动**（它已委托 `queryArtifactsBySessionId`）。
controller（`AgentConversationHistoryController.files:124-148`）与前端同样零改动。

### 5.3 L1 单测

扩 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerQueryServiceTest`（已存在，
有 `recordArtifacts` fixture 用法可参照 `:347`）：

1. 造父 run（session=S）下 Agent 工具 invocation（tool_call_id=`call_parent`，sub_agent_id 空），
   再造子 run（session=`sub_x`）下一工具 invocation（`parent_tool_call_id=call_parent`、
   `sub_agent_id=agent_x`）+ 一条 visible output artifact
   → 断言 `querySessionArtifacts("S")` 返回该 artifact。
2. 断言 `visibility='internal'` 的子 artifact **不**返回。
3. 断言无子 agent 的普通会话行为不变（只有本 run 产物 + input artifacts）。
4. **同 run 历史形态**：子调用与父 Agent 卡记在**同一个 run** 上（复刻 6513 条旧数据）→
   文件经分支 1 直查返回，且不重复（UNION 去重）。
5. **分支 2 保险场景**：子 run 存在但 `dialogue_session` **无父行**（port 降级）→ 分支 3 失效，
   分支 2 仍能返回。
6. Mapper XML 改动由既有 `ReactorMapperNamespaceBindingTest` 天然覆盖（namespace 绑定不断）。

## 6. L2 — 回放 fold（SQL 重键 tool_invocation_id，零 Java fold 代码）

核心技巧：**让 SQL 把子 artifact 的 `tool_invocation_id` 直接重键为父 Agent 卡 invocation 的 id**，
下游（`toToolViews` 计数、`toArtifactViews`、`ReplayProjector.groupArtifacts`、
`AbstractToolInvocationProjector.buildArtifactRefs:47-65`、前端 `readRawFiles(task.artifactRefs)`）
全部现成，无需任何新 Java 类型或内存 fold。

### 6.1 mapper：新增两个 fold 查询

同文件 `artifact_ledger_mapper.xml` 新增（放在 `queryByRunIds` 旁边）：

```xml
<select id="queryByRunIdWithSubagentFold" resultMap="ArtifactRecordMap">
    SELECT a.id, a.run_id, a.request_id, a.tool_invocation_id, a.tool_call_id, a.artifact_role,
           a.visibility, a.source_type, a.source_name, a.file_name, a.storage_key, a.download_url,
           a.preview_url, a.mime_type, a.file_size, a.file_hash, a.metadata_json, a.create_time,
           a.update_time, a.deleted
    FROM ai_agent_artifact a
    WHERE a.run_id = #{runId} AND a.deleted = 0 AND a.visibility = 'visible'
    UNION ALL
    SELECT a.id, parent.run_id AS run_id, pr.request_id AS request_id, parent.id AS tool_invocation_id,
           a.tool_call_id, a.artifact_role, a.visibility, a.source_type, a.source_name, a.file_name,
           a.storage_key, a.download_url, a.preview_url, a.mime_type, a.file_size, a.file_hash,
           a.metadata_json, a.create_time, a.update_time, a.deleted
    FROM ai_agent_artifact a
    INNER JOIN ai_agent_tool_invocation c ON c.id = a.tool_invocation_id
    INNER JOIN ai_agent_tool_invocation parent ON parent.tool_call_id = c.parent_tool_call_id
    INNER JOIN ai_agent_dialogue_run pr ON pr.id = parent.run_id
    WHERE a.deleted = 0 AND a.visibility = 'visible' AND a.artifact_role = 'output'
      AND c.deleted = 0 AND parent.deleted = 0 AND pr.deleted = 0
      AND c.sub_agent_id IS NOT NULL
      AND parent.run_id = #{runId}
      AND a.run_id <> parent.run_id
    ORDER BY create_time ASC, id ASC
</select>

<select id="queryByRunIdsWithSubagentFold" resultMap="ArtifactRecordMap">
    SELECT a.id, a.run_id, a.request_id, a.tool_invocation_id, a.tool_call_id, a.artifact_role,
           a.visibility, a.source_type, a.source_name, a.file_name, a.storage_key, a.download_url,
           a.preview_url, a.mime_type, a.file_size, a.file_hash, a.metadata_json, a.create_time,
           a.update_time, a.deleted
    FROM ai_agent_artifact a
    WHERE a.deleted = 0 AND a.visibility = 'visible' AND a.run_id IN
    <foreach collection="runIds" item="runId" open="(" separator="," close=")">#{runId}</foreach>
    UNION ALL
    SELECT a.id, parent.run_id AS run_id, pr.request_id AS request_id, parent.id AS tool_invocation_id,
           a.tool_call_id, a.artifact_role, a.visibility, a.source_type, a.source_name, a.file_name,
           a.storage_key, a.download_url, a.preview_url, a.mime_type, a.file_size, a.file_hash,
           a.metadata_json, a.create_time, a.update_time, a.deleted
    FROM ai_agent_artifact a
    INNER JOIN ai_agent_tool_invocation c ON c.id = a.tool_invocation_id
    INNER JOIN ai_agent_tool_invocation parent ON parent.tool_call_id = c.parent_tool_call_id
    INNER JOIN ai_agent_dialogue_run pr ON pr.id = parent.run_id
    WHERE a.deleted = 0 AND a.visibility = 'visible' AND a.artifact_role = 'output'
      AND c.deleted = 0 AND parent.deleted = 0 AND pr.deleted = 0
      AND c.sub_agent_id IS NOT NULL
      AND parent.run_id IN
    <foreach collection="runIds" item="runId" open="(" separator="," close=")">#{runId}</foreach>
      AND a.run_id NOT IN
    <foreach collection="runIds" item="runId" open="(" separator="," close=")">#{runId}</foreach>
    ORDER BY run_id, create_time ASC, id ASC
</select>
```

要点（v2，三条都是评审实证的硬约束）：

- **三个重键字段**（v2 阻塞 1）：第二段必须同时把 `tool_invocation_id`、`run_id`、`request_id`
  都改成**父卡侧**的值：
  - `parent.id AS tool_invocation_id`：让下游 `groupArtifacts` / `buildArtifactRefs` 挂到 Agent 卡；
  - `parent.run_id AS run_id`：**批量路径的生死线**——`resolveArtifactViews` 末尾按
    `ArtifactView::getRunId` 分组（`:579-585`），`run_id` 仍留 `a.run_id`（子 run）会被分进
    「子 run 桶」，而 `runs` 里只有父会话 run → `artifactsByRunId.get(run.getId())` 谁都取不到，
    冷恢复/刷新（`queryRunDetails` 批量路径）**整批失效**；只有单 run 的 `queryRunReplay`
    （artifacts 不分组）能work。
  - `pr.request_id AS request_id`：request_id 同样指回父 run（`ExecutionRunDetail.artifacts` 的
    ArtifactView.requestId 直接来自该列，不指回去会指向子 run）。
- **两段互斥条件**（v2 阻塞 2）：`a.run_id <> parent.run_id`（批量版 `a.run_id NOT IN (runIds)`）。
  同 run 记卡的历史形态（6513 条）下子 artifact 的 `a.run_id` = 父 run，**已被第一段捞到**，
  不排除就会被两段双杀 649 条且因 `tool_invocation_id` 被改写、连 `UNION` 都去不了重。
- **判据换成 `c.sub_agent_id IS NOT NULL`**（不再用父卡 `tool_name IN ('Agent','SendMessage')`）：
  `ToolExecutionPipeline.java:302` 保证子 agent 内创建的 invocation 必带 `sub_agent_id`
  （本地库 0 条反例），且父卡实测只有 Agent；用工具名字符串耦合没收益。
- 列清单显式写出（不用 `a.*`）：第二段三列来源不同；列序两段必须一致。
- `UNION ALL` 在加上互斥条件后合法；`ORDER BY` 作用于整体结果。

### 6.2 DAO / repository / domain 接口

1. `Reactor-agent-infrastructure/.../dao/reactor/IArtifactLedgerDao.java`：新增
   `queryByRunIdWithSubagentFold(@Param("runId") Long runId)` 与
   `queryByRunIdsWithSubagentFold(@Param("runIds") List<Long> runIds)`（风格照抄现有方法，带 javadoc
   说明"子 agent 产物按血缘重键到父 Agent 卡 invocation"）。
2. `Reactor-agent-infrastructure/.../adapter/repository/ExecutionLedgerReadRepository.java`：实现委托
   （照 `:71` / `:153` 现成模式）。
3. `Reactor-agent-domain/.../ledger/IExecutionLedgerReadRepository.java`：接口加两个方法（照 `:71`）。
4. `ExecutionLedgerWriteRepository.java`（infrastructure）**不加**——写路径不动。

### 6.3 service：两个装配点换查询

文件：`ExecutionLedgerQueryServiceImpl.java`。

1. `queryRunDetail(requestId)`（`:53`）：
   `queryArtifactsByRunId(run.getId())` → `queryByRunIdWithSubagentFold(run.getId())`。
   下游 `toToolViews(...)` / `toArtifactViews(...)` / `ExecutionRunDetail.artifacts` 不变。
2. `queryRunDetails(runs)` 的 artifact 来源 `resolveArtifactViews`（`:560-580`）：
   else 分支（`summariesLoaded=false`，即实际 DB 加载分支）里的
   `queryArtifactsByRunIds(runIds)` → `queryByRunIdsWithSubagentFold(runIds)`。
   **注意**：`DialogueRunView.artifactSummaries` 在生产代码中从不赋值（已 grep 实证：只有声明处与
   `queryRunReplay` 的 set 处），故 `summariesLoaded` 恒 false，fold 一定生效；实现时若发现该字段
   被新代码赋值，必须让赋值路径也走 fold 查询（或去掉 shortcut）。
3. `querySessionArtifacts`（§5）与 `queryByRunId` 的其他调用方（`ToolOutputReaderImpl` 等）
   **不换**——fold 只服务于"父会话投影"语义。

### 6.4 L2 单测（含两个阻塞的回归用例）

1. `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ReplayProjectorTest`（已存在）：
   造父 run + Agent invocation + 子 run 工具 invocation（`parent_tool_call_id` 指向 Agent 卡、带
   `sub_agent_id`）+ 子 artifact，走 `queryRunDetail`/`queryRunDetails` →
   `ReplayProjector.projectHistoryFrames`，断言：
   - Agent 卡的 `artifactRefs` 含子 agent 文件（fileName / relativePath / previewUrl 正确）；
   - 子 artifact 不出现在任何平铺工具卡的 `artifactRefs` 里（不泄漏到底层时间线）。
2. **阻塞 1 回归（批量路径）**：`ExecutionLedgerQueryServiceTest` 造 same-场景后调
   `queryRunDetails(List.of(父runView))`，断言返回的 `ExecutionRunDetail.artifacts`
   **非空且含子 artifact**——本条专门防「fold 行进子 run 桶、批量路径取不到」。
3. **阻塞 2 回归（同 run 历史形态）**：造**子调用与父 Agent 卡同一个 run**（`c.run_id = parent.run_id`，
   复刻 6513 条旧数据形态）+ 一条 visible output artifact，断言：
   - `queryRunDetail` 的 `artifacts` 里该文件**恰好出现一次**；
   - `toToolViews` 给 Agent 卡算的 `artifactCount = 1`（不翻倍）；
   - 回放帧 Agent 卡 `artifactRefs` 无重复项。
4. `AgentStreamEventHandlerReplayContractTest` / `ConversationHistoryControllerTest` 全量回归。

## 7. L3 — 前端 settle 触发 force 刷新

### 7.1 `sessionWorkspaceFiles.ts` 加 force

`ui/src/pages/Home/sessionWorkspaceFiles.ts`：`loadCachedSessionFiles` 增加第 6 参数
`force = false`；为 true 时跳过 `cache.has(sessionId)` 直接发请求，回来后照写 cache。

### 7.2 Home 暴露 force 刷新

`ui/src/pages/Home/index.tsx`：

1. `loadSessionWorkspaceFiles` 签名加 `force = false` 并透传。
2. `ensureCurrentSessionWorkspaceFiles` 加 `force = false` 透传（现有调用方 `index.tsx:393-402` 不变）。
3. 新增 prop 传到 ChatView（`index.tsx:1279-1280` 附近）：
   `onRefreshSessionFiles={() => ensureCurrentSessionWorkspaceFiles(true)}`。

### 7.3 ChatView / useConversationStream 接线（v2：单一 `finished` 钩子）

> v2 修订原因：`stream_settle` 只有 `BackgroundSubAgentExecutor:353` 在**后台空闲**时才发，
> **前台（同步）子 Agent 跑完不发**；而 `onEnsureSessionFiles` 只在用户点开右侧工作区时调
> （`ChatView/index.tsx:587 openRightWorkspace`）。原设计（两个 settle 触发点）覆盖不到同步场景。
> 修正：同步终态与后台 `stream_settle` **都走 SSE `finished`**——在 `finished` 分支统一挂钩，
> 一个钩子同时覆盖两种模式。

1. `ui/src/components/ChatView/index.tsx`：
   - Props 增加 `onRefreshSessionFiles?: () => void`（挨着现有 `onEnsureSessionFiles`，`:143`）。
   - `useConversationStream({...})`（`:450`）增加回调
     `onTurnSettled: () => onRefreshSessionFiles?.()`
     （照 `onPrepareStreamingWorkspace` / `onTokenUseUp` 的内联回调模式）。
2. `ui/src/components/ChatView/useConversationStream.ts`：
   - 入参接口 `UseConversationStreamOptions`（`:99-108`）加
     `onTurnSettled?: () => void;`，并在解构处（`:519` 附近）取出。
   - **触发点（两处 `finished` 分支，均已定位）**：
     a. `:2756` 分支（`stream_settle` / 空 eventData 带 `finished=true`）——在
        `clearActiveRun(requestId)` + `unbindLiveStream(...)` 之后调 `onTurnSettled?.()`；
     b. `:2823` 分支（带 eventData 的 `finished`）——同样在 `clearActiveRun` +
        `unbindLiveStream` 之后调。
   - 防抖：`const turnSettledRefreshRef = useRef(new Set<string>())`，按 `requestId` 判重
     （同一轮多个 finished 帧 / follow 重连只刷一次）；切换会话时无需清理（requestId 唯一）。
   - **时序安全性**：`finished` 时 artifact 必然已落库——前台路径子 artifact 在 Agent 工具返回前
     就写好（`recordToolArtifacts` 同步执行），后台路径 `stream_settle` 由
     `persistLedgerSettlement` 之后发（`BackgroundSubAgentExecutor.emitBackgroundSettlement`
     先 `printer.send(tool_result)` 再 `printer.send(stream_settle)`）。因此 v1 里
     「settle 早于落库需延时重试」的风险备注**作废**，不需要延时重试。

### 7.4 L3 单测

- `ui/src/pages/Home/sessionWorkspaceFiles.test.ts`（已存在）：补 `force=true` 绕过 cache 的用例
  （第二次同 session 调用仍发新请求，且回来后 cache 被更新）。
- `ui/src/components/ChatView/useConversationStream.test.ts`（已存在）：补 `finished` 帧
  （含 `stream_settle`/空 eventData 变体）触发 `onTurnSettled` 的断言——一次一轮、
  同 requestId 重复 finished 不重复触发。

## 8. 测试与回归命令（项目约定）

```bash
# 后端单测（项目约定：显式 -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false；app 模块加 -am；一次一个类）
# 下列测试类均在 Reactor-agent-app 模块（src/test/java/org/wwz/ai/test/domain/ 下）
cd "D:/Java Code/ai-agent/Reactor-agent"
mvn test -pl Reactor-agent-app -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ReplayProjectorTest
mvn test -pl Reactor-agent-app -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ExecutionLedgerQueryServiceTest
mvn test -pl Reactor-agent-app -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AgentStreamEventHandlerReplayContractTest
mvn test -pl Reactor-agent-app -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ConversationHistoryControllerTest
mvn test -pl Reactor-agent-app -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ReactorMapperNamespaceBindingTest

# 前端
cd ui && node node_modules/typescript/bin/tsc -b && node node_modules/vitest/vitest.mjs run src/pages/Home src/components/ChatView
```

回归基线（不得新增失败）：后端上述测试类全绿；前端全量 `vitest run` 已知基线失败 2 个
（`GeneralInput`「深度思考」、`WorkspaceMRag utils`）；eslint 只对改动文件逐个与 HEAD 比对。

## 9. 验收标准与验证命令

**L1 验收**（本地起服务，用现成数据会话 `session-1792128660698-540`）：

```sql
-- 目标：0 → 8（async-html/agent-*.html 中属于该会话的 8 个）
SELECT COUNT(*) FROM ai_agent_artifact a JOIN ai_agent_dialogue_run r ON r.id=a.run_id
WHERE r.session_id='session-1792128660698-540' AND a.deleted=0 AND a.visibility='visible';  -- 回归：仍是 0
```

然后：

```bash
curl -H "Authorization: Bearer <token>" \
  "http://localhost:<port>/api/agent/conversation/sessions/session-1792128660698-540/files"
```

断言：返回 8 条，`relativePath` 形如 `async-html/agent-04-weather.html`，`previewUrl/downloadUrl`
为 file_tool 直链（`http://127.0.0.1:1601/v1/file_tool/download/sub_xxx/...`，不依赖会话归属可直接打开）。
前端：打开该会话 → 侧栏/文件树出现这些文件，点击可预览，终答 Markdown 相对引用可解析。

**L2 验收**：重进会话（冷恢复）/ 刷新后，Agent 卡（时间线单行卡）在回放帧上带 `artifactRefs`
（DevTools Network 看 `/runs/{requestId}/replay` 或 history 响应里 Agent 卡 resultMap 顶层
`artifactRefs` 非空）；侧栏文件不重复（`workspaceFileKey` 按 resourceKey 去重已覆盖）。

**L3 验收**（同步与后台各跑一轮）：

1. 前台：新起一轮 → 派发默认（同步）子 Agent 写文件 → 父对话 loading 收口、SSE `finished` 后
   **无需手动开合工作区**，侧栏自动出现文件（L3 force 刷新）。
2. 后台：派发 `run_in_background=true` 子 Agent 写文件 → `stream_settle` 后同样自动出现。
3. 防抖：同一轮内多个 `finished` / follow 重连只发一次 files 请求（Network 面板数请求）。
4. 「一轮进行中侧栏暂无文件、结束后出现」是 §4 声明的设计行为，不算缺陷。

**全量回归**：`cd ui && npx tsc -b && npx vitest run`（基线失败不得新增）。

## 10. 风险与回滚

- **索引迁移（先于 L1 执行）**：`artifact_ledger_mapper.xml` 分支 2 今天全表扫
  （EXPLAIN 实证 type=ALL）。**先跑 §11 的迁移 SQL 再上 L1/L2**，跑完复测 EXPLAIN 确认
  驱动链为 `pr(session) → p(idx_tool_run_create) → c(新索引) → a(idx_artifact_tool)`。
  本地库手工执行（项目无 Flyway）；生产 ALTER 选低峰，表体积大时用 online DDL
  （`ALGORITHM=INPLACE, LOCK=NONE`）。
- **L1 风险**：三分支 UNION 谓词变慢。缓解：`session_id` 索引 + 新 `(parent_tool_call_id, deleted)`
  索引；子查询行数 = 会话的 Agent 卡数（个位数量级）。回滚 = revert 该 commit，SQL 语义回到
  原直查。**不加索引不要上生产**。
- **L2 风险**：`parent.tool_call_id = c.parent_tool_call_id` 依赖 tool_call_id 全局唯一（LLM 生成，
  `uk_run_tool_call` 是 (run_id, tool_call_id) 复合唯一非全局）。历史数据未发现冲突；正确做法是
  接受该不变量（tool_call_id 由 LLM 在一次会话内生成，前缀 `call_` + 32hex，碰撞概率可忽略）。
  回滚 = revert，  回放回到"Agent 卡无文件"。重键三个字段（run_id/request_id/tool_invocation_id）
  与互斥条件（`a.run_id <> parent.run_id`）是硬约束，缺一即踩文档头部 v2 修订记录里的两个阻塞，
  回归测试见 §6.4.2/.3。
- **L3 风险**：v1 的「settle 早于落库」已排除（`finished` 时 artifact 必然已落库，§7.3 论证）；
  残留风险仅是 follow 重连路径重复触发——防抖 ref 已覆盖。
- **不做/边界**：
  - 旧 `session-sub-*` 会话的 52 条 artifact 不做数据修复（历史损失，接受）。
  - 嵌套子 Agent（sub 派 sub）：当前被 `SubAgentToolFilter` 禁止；若未来开放，把 L1/L2 的子查询
    升级为 `WITH RECURSIVE` CTE（MySQL 8.0 支持）。
  - `dialogue_run.artifact_count` 父子不一致（父 run 不含子 agent 产物）：不在本方案修；
    fold 后 Agent 卡 invocation 级的 `artifactCount` 会自然含子产物（该字段回放路径不消费，无副作用）。

## 11. 涉及文件清单

| 文件 | 改动 |
|---|---|
| `db/migrations/20261017_subagent_lineage_artifact_visibility.sql` | **新增（v2 必修）**：补 `idx_tool_parent_call_id (parent_tool_call_id, deleted)`；手工跑本地库并复测 EXPLAIN |
| `Reactor-agent-app/src/main/resources/mybatis/mapper/artifact_ledger_mapper.xml` | `queryBySessionId` 三分支 UNION（§5.1）；新增 `queryByRunIdWithSubagentFold` / `queryByRunIdsWithSubagentFold`（§6.1，含三重重键 + 互斥条件） |
| `Reactor-agent-infrastructure/.../dao/reactor/IArtifactLedgerDao.java` | 新增 2 个 fold 查询方法声明 |
| `Reactor-agent-infrastructure/.../adapter/repository/ExecutionLedgerReadRepository.java` | 实现委托（照 `:71`/`:153` 模式） |
| `Reactor-agent-domain/.../ledger/IExecutionLedgerReadRepository.java` | 接口加 2 个方法 |
| `Reactor-agent-domain/.../ledger/impl/ExecutionLedgerQueryServiceImpl.java` | `:53` 与 `resolveArtifactViews` else 分支换 fold 查询（§6.3） |
| `ui/src/pages/Home/sessionWorkspaceFiles.ts` | `loadCachedSessionFiles` 加 `force`（§7.1） |
| `ui/src/pages/Home/index.tsx` | `loadSessionWorkspaceFiles`/`ensureCurrentSessionWorkspaceFiles` 加 force 透传；传 `onRefreshSessionFiles`（§7.2） |
| `ui/src/components/ChatView/index.tsx` | Props 加 `onRefreshSessionFiles`；useConversationStream 传 `onTurnSettled`（§7.3） |
| `ui/src/components/ChatView/useConversationStream.ts` | 入参加 `onTurnSettled`；两个 `finished` 分支触发 + requestId 判重（§7.3） |
| 测试：`ExecutionLedgerQueryServiceTest`、`ReplayProjectorTest`、`AgentStreamEventHandlerReplayContractTest`、`ConversationHistoryControllerTest`、`sessionWorkspaceFiles.test.ts`、`useConversationStream.test.ts` | §5.3 / §6.4 / §7.4 |

**明确不动**：`SubAgentRunner`、`SubAgentContextFactory`、`AgentDispatchTool`、
`BackgroundSubAgentExecutor`、`ToolExecutionPipeline`、SSE 协议、`SubAgentResult`、
任何 ledger **写入**路径（读路径按 §6 换 fold 查询；唯一 schema 变更是 §11 的索引迁移）。
