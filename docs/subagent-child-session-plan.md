# Reactor-agent 真实子会话（Child Session）改造计划书

> 设计依据：ZCode 子会话机制（`zcode-protocol-v4` 协议层 + `SessionPane` 渲染层 + `sessionDataLayer` 传输层）。  
> 本计划**不**采用仓库内既有 openspec 提案的设计与勾选状态（其 `tasks.md` 全勾但代码零落地）。  
> 状态：**Phase 0–4 已实施并提交**（见 `docs/subagent-child-session-handover.md` 的提交表）。
> Phase 5 等 flag 灰度后再做；Phase 6 有 1 项待产品决策（§5.7）。
> 两端 flag（`autobots.agent.subagent-isolated-session` / `VITE_SUBAGENT_CHILD_SESSION`）默认关闭。

---

## 1. 目标

把子智能体从「父任务里的一段内嵌投影」变成「一份真实落库、可独立订阅、只读可见的隐藏会话」，对齐 ZCode 的四条设计支柱：

| ZCode 做法                                                                                                       | Reactor 现状                                                                                                            | 目标                                                      |
| -------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------- |
| 子会话是协议层的真实会话，有自己的 `sessionId` / `run` / `event_seq`（`zcode-protocol-v4/rows.ts` 的 `taskType:"subagent_child"`） | `SubAgentContextFactory` 复用父 `sessionId` / `executionRecorder` / `agentRunState`（`SubAgentContextFactory.java:52-96`） | 子 Agent 持有独立 sessionId + 独立 run + 独立事件水位                |
| `SessionPane` 是唯一渲染器，父子同构，无 `if (isChildSession)` 分支                                                           | `AgentDetailPanel` 把父任务子树**合成**成假 `ChatItem` 再喂 `Dialogue`（`subAgentChat.ts:243-311`）                                 | 右侧直接渲染子会话本身，删掉合成投影                                      |
| 传输按 `conversation/<sessionId>` topic 寻址，session 级 refCount 租约                                                  | 只有父流一条 SSE，子帧打 `parentToolUseId` 混进去（`SubAgentPrinter.java:53-58`）                                                    | 详情打开才订 `GET /api/agent/session/{childSessionId}/stream` |
| 可见性靠 `taskType` 白名单（`task-list-session-membership.ts:10-24`），**不是** `parentId is null`                         | 侧栏无条件列所有会话                                                                                                            | `session_kind` 白名单过滤                                    |

### 1.1 本期内不做（Non-Goals）

- **Rewind（文件版本回退）**：ZCode 依赖 CLI 侧文件级 checkpoint（`applyFileRewind` + `fileRewindPreview`）。全仓 grep `rewind` 在 Reactor 侧 0 命中，无对应能力。这是成本独立的一项，另立项。
- 子会话的 composer / 输入 / fork / retry / edit：ZCode 用 `readOnly` 一把关掉，本方案同样只读。
- 跨进程 child run 租约复活、SendMessage 到已结束子会话、多 workspace pane。
- 不新建第二套账本，不接回 `ai_agent_message*`。

## 2. 现状与差距（已核实）

**执行链**（`Reactor-agent-domain/.../runtime/subagent/`）：

- `SubAgentContextFactory.java`：`.sessionId(parent.getSessionId())`、`.executionRecorder(parent…)`、`.agentRunState(parent…)`（:52-96）
- `SubAgentPrinter.java`：所有子帧 `delegate.send(...)` 打 `parentToolUseId/subAgentId/subAgentType` 后透传父 printer（:53-58、:126-135）
- `SubAgentRunner.java`：跑 `ReactImplAgent`，产出 `SubAgentResult`
- `AgentDispatchTool.java:154-171`：前台直接 run，observation 由 `buildObservationData()` 组装（:188-206）

**传输链**：

- `AgentSessionStreamController.java:29-42`：`GET /api/agent/session/{sessionId}/stream?lastEventSeq=N`，**按 sessionId 寻址**，`reserve(ownerKey)` 用 userId 做并发限额
- `SessionProjectionRegistry.java:22-38`：`register(sessionId, stream)`，`listLive(sessionId)` 按 sessionId 取活投影 —— **已经支持多 session 并存**
- `dialogue_session_ledger_mapper.xml` 的 `bumpEventSeq(sessionId, eventSeq)`：按 session 维护高水位

**前端链**：

- `SubAgentToolCall.tsx:58-85`：`expandable={false}` 单行卡，整行 `onOpenAgent`
- `AgentDetailPanel.tsx:47-50`：`chatItemFromSubAgent(tool, chat)` 合成 ChatItem
- `subAgentChat.ts:243-311`：造 container task + `buildLiveTextTask` + 倒序找 conclusion
- `BackgroundTasksDock.tsx:139-152`：后台子代理唯一入口

**结论：后端「按 sessionId 索引」的地基已经在了，缺的是子代理自己不持有 sessionId。**

## 3. 目标架构

```
父会话 (session_kind=conversation)
  ├─ SSE: GET /api/agent/session/{parentSessionId}/stream
  │    └─ 父流只出现：子代理摘要卡（start/end 两条自包含帧）
  └─ 子代理摘要卡（单行、不可展开）
        └─ 点击 → 右侧详情面板

子会话 (session_kind=subagent, parent_session_id=父)
  ├─ 独立 sessionId（确定性生成：sub_{agentId}）
  ├─ 独立 run（ai_agent_dialogue_run.session_id = 子会话）
  ├─ 独立 event_seq（bumpEventSeq 按子 session 走）
  └─ SSE: GET /api/agent/session/{childSessionId}/stream?lastEventSeq=N
         └─ 仅在 AgentDetailPanel 打开时订阅，关闭即断
```

## 4. 分阶段任务

每个 Phase 独立可回滚，最终各自一个提交。

---

### Phase 0 · 完成并验证已落盘的持久化改动（前置，必须）

**背景**：本轮先前已写入一批改动但**未编译、未跑测试**：

- `db/migrations/20261015_subagent_child_session.sql`（新建）
- `db/schema.sql`：`ai_agent_dialogue_session` 加 `session_kind` + `parent_session_id` + 索引
- `DialogueSession.java` / `DialogueSessionUpsertRecord.java` / `DialogueSessionView.java`：加字段
- `dialogue_session_ledger_mapper.xml`：resultMap、列片段、两处 upsert、三处列表查询
- `SessionKind.java`（新建枚举）

**任务**：

1. `mvn -pl Reactor-agent-domain -am compile -DskipTests` —— 确认 domain 编译
2. `mvn -pl Reactor-agent-app -am test -Dtest=ConversationSessionAuthorizationServiceTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false` —— 确认 upsert 路径无回归（若无此类测试则改跑 `*BoundaryTest`）
3. 手工核对 `working_memory_message_mapper.xml:121,153` 的 JOIN：确认它不会把子会话的 working memory 搜进结果（当前靠 `memory_scope='main'` 过滤，子 Agent `skipMemory=TRUE` 理论上无行，但需一条测试固化）
4. 若 `schema.sql` 与线上库已有差异（CLAUDE.md 明说它是**滞后快照**），在迁移文件头部补一行说明「以线上库为准」，避免误导

**验收**：迁移 SQL 可在 MySQL 8 执行；domain/app 编译通过；相关测试绿。

**风险**：`session_kind NOT NULL DEFAULT 'conversation'` 对存量表是安全加列；`ON DUPLICATE KEY` 段刻意不覆盖身份列（见 §5.1）。

---

### Phase 1 · 子会话身份：确定性 ID + 落库 + 授权穿透

**目标**：子 Agent 派发时即创建一条 `session_kind='subagent'` 的会话行，并把 `childSessionId` 回传给父工具结果。此时**父流不变**（子帧仍混在父流），零行为破坏。

**任务**：

1. `SubAgentContextFactory` 新增 `newChildSessionId(agentId)`：形态 `sub_{agentId}`（对齐 ZCode `createSessionId("subagent_"+agentId)` 的确定性，可由 agentId 反推，便于冷恢复兜底）
2. **遵守 DDD 边界，不让 domain 的 `AgentDispatchTool` 直接依赖 case 层 `ConversationSessionAuthorizationService`**（`CLAUDE.md` 明确 domain 不依赖 case/controller）：
   - 在 domain 定义子会话身份/创建端口（例如 `SubAgentSessionPort`，通过 `ReactorRuntimeDependencies` 注入）；infrastructure adapter 用现有 ledger repository 实现。
   - `SubAgentRunner` 在执行子 Agent 前调用端口确保 session 记录已创建，字段为 `sessionId=childSessionId`、`sessionKind="subagent"`、`parentSessionId=parent.sessionId`、`userId=parent.userId`、`title=description`。
   - case 层负责将具体 adapter 组装进 runtime dependencies；不得从 domain 回 Spring 容器查 Bean。
   - **必须在 child run 开始前完成落库**（对齐 ZCode「持久化早于 Spawned 广播」），失败则不启动 child run，避免无主运行与无法查询。
3. `buildObservationData()` 增加 `childSessionId` 字段（`AgentDispatchTool.java:188-206`），前端 `parseAgentObservation()` 已能解析 KV 头，无需改协议
4. 侧栏列表查询已由 Phase 0 的 `listableSessionKindPredicate` 过滤，确认三条列表 SQL 覆盖所有入口（含 admin 接口）
5. `ConversationSessionAuthorizationService` 补一条：子会话授权只认 `parent_session_id` 同 userId 的用户（不透传到子会话本身）

**验收**：

- 派发一个子 Agent → `ai_agent_dialogue_session` 新增一行 `session_kind='subagent'`
- 侧栏列表看不到该行
- `GET /api/agent/conversation/sessions` 不含子会话
- observation 里带 `childSessionId=...`

**风险**：`unq_dialogue_session_id (session_id, deleted)` 唯一键 —— 确定性 ID 若被复用（同 agentId 二次派发）需保证 `agentId` 全局唯一（`SubAgentContextFactory.newAgentId()` 已是 UUID，安全）。

---

### Phase 2 · 执行隔离：子会话自己的 run 与 recorder

**目标**：子 Agent 的 LLM / tool 记账落到子 run，不再计入父 run 计数。

**任务**：

1. `SubAgentContextFactory.create()`：`.sessionId(childSessionId)` 替换 `parent.getSessionId()`；`executionRecorder` / `agentRunState` 改为**新建**而非共享
   - ⚠️ 共享 `runCancellation` 必须保留（父 /stop 要能杀嵌套子 Agent）；共享 `sessionTaskList` / `backgroundTasks` 需评估——todo 列表是否要跨父子共享由产品决定，**默认保留共享**（避免子 Agent 改 todo 不生效）
2. `ExecutionLedgerRunSupport.initializeRun(recorder, request)` 用子 sessionId 调一次，使 `ai_agent_dialogue_run` 落在子会话
3. `AgentExecutionRecorderImpl.java:83` 的 `upsertSessionOnRunStart` 调用需带上 `sessionKind`，否则子会话行被 upsert 时身份可能被刷（Phase 0 的 SQL 已保证不覆盖，但调用方应显式传值）
4. `EventSeqClock` / 高水位：确认 `bumpEventSeq` 按子 sessionId 走（`dialogue_session_ledger_mapper.xml` 末段）

**验收**：

- 子 Agent 跑完 → `ai_agent_dialogue_run` 出现 `session_id='sub_xxx'` 的行，父 run 的 `llm_call_count` / `tool_call_count` 不再含子代理调用
- 父 /stop 仍能中断子 Agent
- 子 Agent todo 与父 todo 关系符合产品预期

**风险**：`SubAgentConcurrencyGate`（maxConcurrent=4）与子会话创建的解耦——**并发闸门必须在创建子会话之前判定**，否则超限时已建孤儿会话行。

---

### Phase 3 · SSE 隔离：子帧改道 + 父流只留摘要

**目标**：子 Agent 的思考 / 过程回复 / 子工具调用不再进父流；父流只出现子代理的开始与结束两条帧。**这是 BREAKING 改动，必须与 Phase 4 同发或以 feature flag 保护。**

**任务**：

1. `SubAgentPrinter` 的 delegate 从「父 printer」换成「注册在 childSessionId 下的子投影」：
   - 新帧仍带 `parentToolUseId`（父摘要卡定位用）与 `childSessionId`（前端下钻用）
   - `SessionProjectionRegistry.register(childSessionId, projection)` 在子 Agent 启动时注册，结束时 `unregister`
2. 父流新增两条自包含帧（复用现有 messageType 通道，不造新协议）：
   - `subagent_start`：`delegationId` / `childSessionId` / `parentToolCallId` / `subagentType` / `mode`
   - `subagent_end`：同一 `delegationId`，补 `status` / `summary` / `durationMs`
   - 只有终态 CAS 赢家写 `subagent_end`（后台任务与前台 settle 竞态）
3. 父 SSE 的 `hasRunning` 拖流逻辑：后台子 Agent 不再拖住父 SSE（`AgentDispatchTool.java:182-186` 的 settle 路径需重新评估）
4. flag：`autobots.agent.subagent-isolated-session`（dev/prod yml + `ReactorConfig` `@Value` 兜底默认值，**test profile 走它，最易漏** —— 与新增工具三处同步的教训同源）
5. 契约测试：父 observer 断言**收不到**子 `tool_call` / 嵌套 `result` / `subagent_progress`；父 run 在后台子 Agent 运行时也能 settle

**验收**：flag 关 → 行为与 Phase 2 完全一致；flag 开 → 父流只剩 start/end，子过程只在子会话流。

**风险（最高）**：切完后若前端未同步改造，右侧详情面板为空。**必须与 Phase 4 同 PR，或 flag 默认关。**

---

### Phase 4 · 前端：详情读子会话 + 单行摘要卡

**目标**：`AgentDetailPanel` 渲染**真实子会话**，不再是合成投影。

**任务**：

1. 新增 `useSubAgentSession(childSessionId, enabled)`：
   - `enabled=false` 时不建连（对齐 ZCode「详情打开才订」）
   - 用 `buildAgentSessionStreamUrl({sessionId: childSessionId, lastEventSeq})` 订阅
   - 带 `lastEventSeq` 续传；组件卸载即断
   - **不做** keep-warm 30s（ZCode 的 `sessionDataLayer` 有，本期简化为 refCount 归零即断）
2. 新增 `subAgentSessionHistory` 查询：`GET /api/agent/conversation/sessions/{childSessionId}` 拉历史（Phase 1 已保证该行存在）
3. `AgentDetailPanel` 改造：
   - `chatItemFromSubAgent()` 降级为「仅当 flag 关闭时的兜底路径」
   - flag 开启时：history + 实时流 → 走**现有** `Dialogue` 渲染（复用，不写 `ChildSessionPane`）
   - 保留现有吸底 rAF effect（`AgentDetailPanel.tsx:85-101`），判据改为基于子会话流
   - `readOnly` 语义：详情面板**不渲染 composer / 输入框 / 行级 fork-retry-edit**
4. `SubAgentToolCall` 摘要行：
   - running 时用 `subagent_start` 的字段；completed 时用 `subagent_end` 的 summary
   - 摘要从静态 description 改为「最新子工具动作」文案（读子会话流的最后一条 tool 帧）——复用上批已落地的 `QueuedSummaryContent` 上滚动画
   - 点击仍走 `onOpenAgent`，无展开箭头
5. `BackgroundTasksDock` 改为读 `ai_agent_background_task` 时带出 `childSessionId`，点击打开详情
6. 删除/降级 `subAgentChat.ts` 的 `buildLiveTextTask` / `mergeProcessChildren` / heartbeat 判断逻辑（对话见 §5.4）

**验收**：

- 前台子 Agent：父时间线单行卡 → 右侧看到完整子会话轨迹（思考 / 工具 / 过程回复 / 结论）
- 后台子 Agent：Dock 一行 → 点击开详情，运行中实时追加
- 刷新后：父时间线仍是摘要卡；详情打开时才拉子会话历史
- 关 flag：行为与当前完全一致

**风险**：`Dialogue` 的 props 假设了完整 chat 结构（`conclusion` / `tasks` / `loading`），子会话的 shape 需对齐；`isDuplicateOfConclusion` 等去重逻辑在子会话里应禁用（子会话没有父 conclusion 可比）。

---

### Phase 5 · 收尾：删合成投影 + 单测重写

**任务**：

1. flag 灰度稳定后删除 `chatItemFromSubAgent` / `subAgentChat.ts` 的大部分逻辑（保留 `resolveSubAgentDisplay`）
2. 重写 `subagent.test.ts` / `subAgentChat.test.ts` / `AgentDetailPanel.test.tsx` 到新契约
3. 清理 `resultMap.subAgentLiveText` / `subAgentProgressLines` / `subAgentElapsedMs` 的写入路径（`utils/chat.ts:530-534`）与后端对应字段

**验收**：全量 `npx vitest run` 仅剩既有基线失败（`GeneralInput`、`WorkspaceMRag utils`）。

---

### Phase 6 · 验收总清单

- [x] 子会话落库且侧栏不可见 —— `session_kind` 白名单 + `SessionKind` fail-closed
- [x] 子会话 run / event_seq 独立 —— `initializeSubAgentRun` 落子 sessionId
- [x] 父 observer 收不到子帧（有测试）—— `SubAgentSessionStreamIsolationTest`
- [x] 父 run 在后台子 Agent 运行时能 settle —— `endRunUnlessBackground` 立即释放占用槽
- [ ] **用户第二句在后台子 Agent 运行时被接受** —— 未满足，根因与方案见 §5.7
- [x] 详情面板只读（无 composer / 无行级编辑）—— 面板只挂 `Dialogue`，不传 `onUndo` / composer
- [x] 子会话详情打开才订阅、关闭即断 —— `useSubAgentSession` 的 `enabled` 闸门 + abort
- [x] 跨用户不能访问他人子会话 —— `ensureExistingSessionAccessible` 只读路径按 owner 校验
- [x] flag 关闭时行为与改造前一致 —— 合成投影兜底路径保留未删（Phase 5 才删）


---

## 5. 关键设计决策与坑

### 5.1 `session_kind` 身份列不可被 upsert 覆盖

`dialogue_session_ledger_mapper.xml` 的两处 upsert 把 `session_kind` / `parent_session_id` 写进 INSERT 列表，但**刻意排除在 `ON DUPLICATE KEY UPDATE` 之外**。原因：父 run 的 `upsertSessionOnRunStart` 若也覆盖身份列，一次普通对话的续轮就可能把一行子会话刷回 `conversation`，重新漏进侧栏。

### 5.2 并发闸门必须先于建会话

`SubAgentConcurrencyGate`（`maxConcurrentSubAgents=4`）的判定必须发生在 `childSessionId` 落库**之前**。否则第 5 个并发派发会在超限被拒时留下一条孤儿子会话行，永不清除。

### 5.3 确定性 childSessionId 的复用安全

`sub_{agentId}` 可由 agentId 反推（对齐 ZCode `createSessionId("subagent_"+agentId)` 的思路），前提是 agentId 全局唯一。`SubAgentContextFactory.newAgentId()` 用 UUID，安全；但**续跑**（`resumeAgentId`）路径必须复用同一个 childSessionId 而不是新建，否则同一次 SendMessage 唤醒会拆成两个子会话。

### 5.4 heartbeat 不能冒充轨迹

当前 `subAgentChat.ts:262-273` 明确「liveText 是真实过程增量，heartbeat 进度行不能冒充轨迹，只有零子步骤时才拿来占位」。改到真子会话后这层兜底会自然消失——但要**先确认子会话流在第一个子工具出现前有内容可渲染**，否则详情面板打开后是空白。建议 `useSubAgentSession` 在 history 拉回前显示 loading 骨架，而不是塞假轨迹。

### 5.5 working memory 不沿父子链 hydrate

`session_kind='subagent'` 的会话**不得**被 ContextAssembler / working memory hydrate 当作父会话的前置上下文。ZCode 用「taskType 只进控制面」守这条；Reactor 侧靠 `SubAgentContextFactory` 已有的 `.skipMemory(TRUE)` + `.workingMemoryMessages(null)`（:80-81、:85）天然满足，但子会话的 `ai_agent_working_memory_message` 若出现行，需保证 `memory_scope='main'` 过滤兜得住。

### 5.6 flag 必须三处同步

新配置项按项目既有教训：注册条件、PlanSolve 主 Agent 白名单（dev/prod yml 各一份）、`ReactorConfig` 的 `@Value` 兜底默认值。漏了 `@Value` 兜底，`test` profile 下 flag 解析失败会直接启动崩。

### 5.7 父 SSE settle 与后台子 Agent 解耦（**已验证：未满足，待产品决策**）

现有 `AgentDispatchTool.settleLedgerIfTerminal` / `BackgroundSubAgentExecutor` 会在后台任务未结束时拖住父 SSE。Phase 3 后父流只发 start / end，`subagent_end` 由终态 CAS 赢家写，父 SSE 不应再靠 `hasRunning` 等待。这是「用户第二句能被接受」的直接前提。

**Phase 0–4 落地后的实测结论**：`subagent_end` 帧本身不影响 `hasRunning`，但后台子 Agent 运行期间
`SessionBackgroundTaskHub.hasRunning(...)` 为 true，仍会：

1. 让父 run 的根 `result` 帧 `finish=false`（`AgentSessionPrinter` 的 `backgroundRunning` 判据）；
2. 让 `GptQueryApplicationService.shouldDeferProjectionComplete` 推迟关闭父 SSE；
3. 前端因此保持 `streamLoading=true` → 输入框 `disabled`。

后端并发层其实已经不挡（`endRunUnlessBackground` 在父循环结束即释放占用槽），
**唯一挡路的是「父 SSE 必须开着才能把后台任务结算推回父时间线」这个既有设计**。
直接改会让后台任务的 `tool_result` 结算回不到父卡，属 UX 倒退，且对 flag 关闭路径同样生效。

→ 因此本项从「机械修复」升级为**产品决策**，三个候选方案与改动落点见
`docs/subagent-child-session-handover.md` §3.6。改动前必须先把
`SubAgent*Test,SessionKindTest,BackgroundAgentTaskTest`（34 条）跑绿留底。

### 5.8 数据库变更必须五件套同步

本次已改 `schema.sql`、mapper、PO / Record / View，还需：DAO 接口（若加新查询）、测试数据、管理接口（后台若要筛子会话）。CLAUDE.md 的 Working Agreements 是硬要求。

## 6. 依赖顺序与可回滚点

```
Phase 0（持久化验证）
   └─> Phase 1（身份 + 落库）── 零行为破坏，可独立上线
          └─> Phase 2（run 隔离）── 仍无父流破坏
                 └─> Phase 3（SSE 隔离，BREAKING，flag 保护）
                        └─> Phase 4（前端改造）── 必须与 3 同发
                               └─> Phase 5（删合成投影）
```

Phase 1 / 2 可随时停下并安全发布；Phase 3 + 4 是同一个不可分割的发布单元。

## 7. 可复用的既有资产（不要重造）

| 需要的能力               | 已存在                                                                         |
| ------------------- | --------------------------------------------------------------------------- |
| 按 sessionId 寻址的 SSE | `AgentSessionStreamController` + `AgentSessionStreamHub.open(sessionId, …)` |
| 多 session 并存的投影索引   | `SessionProjectionRegistry.bySession`                                       |
| 按 session 的事件水位     | `bumpEventSeq(sessionId, eventSeq)`                                         |
| 会话落库 upsert         | `ConversationSessionAuthorizationService` + `IDialogueSessionLedgerDao`     |
| 后台任务控制面表            | `ai_agent_background_task`                                                  |
| 只读详情面板骨架            | `AgentDetailPanel`                                                          |
| 摘要上滚动动画             | `QueuedSummaryContent`（上一批已落地）                                              |
| 单行不可展开工具卡           | `SubAgentToolCall` + `ToolRow expandable={false}`                           |

## 8. 设计依据（源码位置）

**ZCode 侧**（只作设计参照，不复用代码）：

- 协议层 `packages/shared/src/zcode-protocol-v4/rows.ts`：`subagentRowSchema`（`parentToolCallId` / `subagentType` / `status` / `summaryText` / `childSessionId`）、`SESSION_TASK_TYPES`
- 可见性 `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/task-list-session-membership.ts:10-24`：taskType 白名单，而非 `parent_id is null`
- 只读闸门 `.../zcode-protocol/v4-bridge.ts:1584-1595`、`server-operations.ts:1921-1925`：服务端强校验，不靠 UI
- 渲染 `packages/ui/src/app-shell/SubagentSessionSidePane.tsx:39-59`：provider scope + readOnly；`v4/SessionPane.tsx:4364-4366`：readOnly 时 composer 置 null
- 传输 `packages/ui/src/v4/sessionDataLayer.ts:62-94,130-155`：per-topic refCount + keep-warm
- 落库早于广播 `apps/zcode-cli/packages/core/src/runtime/methods/subagent.ts:376-382`

**Reactor 侧**（本仓实现依据）：

- `CLAUDE.md`：DDD 边界、持久化硬规则、测试命令
- `docs/zcode-tool-ui/README.md`：工具卡 / 对话流 UI 契约
- `.workbuddy-ai/memory/2026-10-15.md`：子代理调研结论与已落地清单

---

## 附：对齐 ZCode「账本权威、流可断」（2026-10-16 实施）

> 起因：2026-10-15 「后台子 Agent 派发后主对话转圈 6 分钟」bug（提交 `3aeba09f` 只修了 UI 收口）。
> 本章把**父 SSE 流与后台子 Agent 的收口耦合**整体拆除，对齐 ZCode 的父子/后台耦合模型。

### 设计决策

| 维度 | 旧行为（耦合） | 新行为（默认，对齐 ZCode） |
| --- | --- | --- |
| root result 帧 | 后台在飞则不打 `finish`，父流挂着 | 照常 `finish`，父流即关 |
| 投影 complete | `SessionBackgroundTaskHub.hasRunning()` 为真时 defer（`defer projection complete` 日志） | root result 即 complete、注销投影 |
| 后台终态送达 | 只搭父流晚帧（`tool_result` + `stream_settle`） | 只落 Execution Ledger（`persistLedgerSettlement` 早已无条件落账） |
| 父卡终态刷新 | 靠晚帧推送（秒级） | 前端有界轮询 replay（5s × 24 次上限，最终一致） |
| 停止路径 | 后台在飞则不 complete 流 | 停止即关流 |

- 灰度开关：`autobots.autoagent.stream.defer-background-settle`（默认 **false** = 新行为；true = 旧行为），由 `ReactorConfig` 写入静态持有者 `StreamSettlePolicy`（消费方均为静态/普通类）。
- 双写保留：`BackgroundSubAgentExecutor` 后台结算时 `persistLedgerSettlement`（账本）先于 `emitBackgroundSettlement`（流帧）；新行为下晚到的 `tool_result` 走 printer 会被已关闭的投影丢弃，账本不受影响。
- 前台（同步）子 Agent 不受影响：`nestedSubAgent` 闸门原样保留，其终态帧在 root result 前到达。
- Phase 0 已验证：A1 后台终态落账本（`BackgroundSubAgentExecutor.java:245`）；A2 前端冷路径（`mergeRunReplayIntoConversation` + `hydrateRunReplay` 复用同一渲染链）；A3 消费方盘点（3 处生产引用 + 2 个测试类）。

### 改动清单

- 新增 `Reactor-agent-domain/.../tasklist/StreamSettlePolicy.java`（静态开关持有者）
- `ReactorConfig`：`@Value` 装配 `defer-background-settle` 默认 false
- `AgentSessionPrinter.java:119-131`：finish 决策解绑后台任务（deferSettle 三重条件）
- `GptQueryApplicationService.shouldDeferProjectionComplete`：flag 关闭时直接 complete
- `BackgroundSubAgentExecutor.shouldSettleParentStream`：flag 关闭时不再发 `stream_settle`
- `AgentRunStopApplicationService`：停止路径按 flag 决定是否立即关流
- `BackgroundStreamSettleTest`：17 个用例 = 新行为断言 + legacy 变体（flag=true）双覆盖
- 前端 `streamState.ts`：新增纯函数 `planBackgroundCardRefresh`（loading 在飞 / running 后台卡 / WAITING_INPUT 三态决策）
- 前端 `useConversationStream.ts`：流收口后有界轮询 replay 合并回会话，终态即停、切会话/卸载即清
- 前端测试 `useConversationStream.test.ts`：+1 `planBackgroundCardRefresh` 六态用例

### 验证

- 后端 `BackgroundStreamSettleTest` 17/17 通过（`mvn -pl Reactor-agent-app -am -Dtest=BackgroundStreamSettleTest`）
- 前端 `vitest` ChatView/Dialogue/utils 55 文件 505 通过（基线 504 +1）
- `tsc -b` 干净；eslint 与 HEAD 逐规则对比零增量

### 回滚与后续

- 一键回滚：`autobots.autoagent.stream.defer-background-settle=true`（无需改码）。
- 稳定后清理（Phase 5）：删 `stream_settle` 发射与三 handler settle 分支、`hasRunning` 的 finish 关联、`StreamSettlePolicy` 本体；父卡刷新可评估改为事件驱动（账本变更推送）以去掉轮询。

### 修订：推送优先（2026-10-16 当日二次订正）

上文「全解耦 + 前端轮询」方案经用户质疑后复核订正——**ZCode 并不轮询**，其父卡刷新主路径是订阅存活期的 delta 推送，快照只是断订阅兜底。前端代码复核确认：root result（带 eventData）只收口 loading、**不断流**（`useConversationStream.ts` 的 `unbindLiveStream` 仅触发于 guard error / 无 eventData 的 finished / tokenUseUp 三分支）。定稿两层分离：

| 层 | 语义 | 开关 |
| --- | --- | --- |
| 业务态 | root result 帧**恒 `finish=true`**，前端 loading 立即收口，不等后台 | 无开关（无条件） |
| 传输层 | 默认 `deferBackgroundSettle=true`：后台在飞则投影不 complete、父流保持打开直到 `stream_settle`，结算 `tool_result` 经活连接**推送**，父卡秒级刷新（ZCode delta 推送等价物） | `autobots.autoagent.stream.defer-background-settle` |

- 前端轮询 effect 已删除；`planBackgroundCardRefresh` 降级为全解耦模式（flag=false）的现成积木，有测试无生产消费方。
- 代价：连接在后台在飞期间保持打开（分钟级、心跳维持、UI 无感知——等的只是投递通道，不是业务态）。
- 风险备注：服务端在后台在飞时重启 → 内存后台任务丢失、账本 tool invocation 永远 running → 僵卡（ZCode 有 `lost` 终态处理，Reactor 暂无，属遗留项）。
