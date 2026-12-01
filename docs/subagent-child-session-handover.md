# 子智能体真实子会话改造 · 交接书

> 写给接手的 Agent / 开发者。规格唯一真相源是 [`docs/subagent-child-session-plan.md`](./subagent-child-session-plan.md)，
> 本文档只回答三件事：**已经做了什么、现在卡在哪、接下来精确怎么做**。
> 交接时间：2026-10-15。分支 `master`。

---

## 0. 一分钟速览

| Phase | 内容 | 状态 |
|---|---|---|
| 0 | 会话表 `session_kind` / `parent_session_id` 持久化 | ✅ 已提交 `fb18f216` |
| 1 | 子会话确定性 ID + 落库 + 授权只读穿透 | ✅ 已提交 `d9c5267c` |
| 2 | 子 Agent 记账落子会话独立 run | ✅ 已提交 `3b58897d` |
| 3 | SSE 隔离（flag 保护，默认关） | ✅ 已提交 `5300efc9` |
| 4 | 前端：详情读真实子会话 + 摘要卡 | ✅ 已提交（见下） |
| 5 | 删合成投影 + 单测重写 | ⏸ 暂缓（等 flag 灰度，见 §3.7） |
| 6 | 验收总清单 | 🚧 8/9 已满足，1 项待产品决策（见 §3.6） |

Phase 4 的提交序列（按时间序）：

| 提交 | 内容 |
|---|---|
| `7bc290c6` | 子会话详情订阅骨架（`useSubAgentSession`，未接真实数据） |
| `67122c6f` | `subAgentChildSession` 投影层，详情面板改读真实子会话 + 账本回放 |
| `47144e49` | 消费父流 `subagent_start` / `subagent_end`，摘要行动态文案 + Dock 下钻 |
| `2c9758af` | README 环境变量与两端成对开启说明 |
| `dc7ae675` | 详情面板 flag 开/关两条渲染契约 + 新增 lint 清理 |
| `d352c56d` | **修 401**：子会话流改走带鉴权的 `querySSE`（见 §2「鉴权」） |
| `3d66e572` | **修「完成后工具卡消失」**：回放帧剥离会话外的父链标签（见 §3.1 末） |
| `d0640c39` | **修并发上限**：429 内容协商 + 子会话观察流独立配额（见 §4.5） |
| `9be4eb11` | **终态子会话不建实时流** + 429 前端提示（见 §4.5） |

> ⚠️ 灰度前必读 §3.6：**「用户第二句在后台子 Agent 运行时被接受」这条验收项未满足**，
> 根因是既有的「后台任务拖住父 SSE」设计，属于产品决策而非机械修复。

---

## 1. 已完成部分的精确坐标

### Phase 0（`fb18f216`）持久化
- `ai_agent_dialogue_session` 新增 `session_kind`（默认 `conversation`）、`parent_session_id`、索引 `idx_dialogue_session_kind`
- 迁移 SQL：`db/migrations/20261015_subagent_child_session.sql`
- ⚠️ **迁移已执行到本地库**（2026-10-15）：本仓**无 Flyway/Liquibase**，`db/migrations/*.sql`
  全靠手工执行。此前只落了文件没跑 SQL，导致侧栏列表 500（`Unknown column 'session_kind'`）。
  复现/补跑命令：
  ```bash
  "/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql" -h127.0.0.1 -P3306 -uroot -p123456 \
    -D"ai-agent-station" < db/migrations/20261015_subagent_child_session.sql
  ```
  执行后 972 行存量会话全部回落 `conversation`，侧栏不受影响。其余 5 个近期迁移经核对均已应用。
- `SessionKind` 枚举 **fail-closed**：未知/缺失 → `UNKNOWN`（`isListable=false`），绝不回落 `CONVERSATION`
- 三条侧栏列表 SQL 加 `session_kind='conversation'` 白名单；**按 sessionId 的 detail/history 不过滤**（这是 Phase 4 详情能打开的前提）
- 身份列被刻意排除在 `ON DUPLICATE KEY UPDATE` 之外 → 父 run 续轮不会把子会话刷回 `conversation`
- 用户级 working memory 检索 JOIN 加 `s.session_kind='conversation'` 兜底

### Phase 1（`d9c5267c`）身份 + 落库 + 授权
- `SubAgentContextFactory.newChildSessionId(agentId)` → **确定性** `sub_{agentId}`（可反推，冷恢复无需映射表）
- `AgentContext.subAgentChildSessionId` 字段
- domain 端口 `SubAgentSessionPort`（`adapter/port/`），经 `ReactorRuntimeDependencies.subAgentSessionPort` 注入；infra 实现 `SubAgentSessionPortAdapter`（**已存在即 no-op**，不覆盖 run_count / 身份列）
- `SubAgentRunner`：并发闸门获取之后、child run 启动之前落库；**落库失败即返回 failed 并中止**，避免无主运行
- `SubAgentResult.childSessionId` 透出到 `AgentDispatchTool` / `BackgroundSubAgentExecutor` 的 observation 与 `RuntimeBackgroundTask`
- 授权拆两条路径（`ConversationSessionAuthorizationService`）：
  - `ensureExistingSessionAccessible` = **只读**（owner 可读子会话 history / stream）
  - `ensureSessionAccessible` / 新增 `ensureInteractiveSessionAccessible` = **交互**，子会话抛 `SessionNotInteractiveException`
  - 三个 resume 服务（plan / askuser / desktopcontrol）已切到交互版
- `querySessionOwnership` 补取 `session_kind`（读取路径返回的实体必须能判类型）

### Phase 2（`3b58897d`）run 隔离
- `SubAgentContextFactory.create`：子上下文 `sessionId = childSessionId`、`agentRunState = new AgentRunState()`（**不传父实例**）
- `ExecutionLedgerRunSupport.initializeSubAgentRun`：不走 `AgentExecutionCommand`，直接 `createRun + activateLedgerRun`；runId 落库失败则不激活，由 `hasActiveLedgerRun` 闸门天然跳过记账
- `ExecutionLedgerConstants.ENTRY_AGENT_SUBAGENT = "subagent"`
- `SubAgentRunner` finally 里用 `AtomicInteger/AtomicReference` 收口终态（`/stop` → `STATUS_STOPPED`）
- **关键坑已处理**：`persistSubWorkingMemory` 显式传**父 sessionId** —— `sub:{agentId}` 工作记忆侧链是 resume 的承载，跟子 sessionId 走会读到空投影
- **刻意不隔离**：`sessionTaskList` / `backgroundTasks` 仍沿用父引用（它们是父控制面，TaskStop / TaskOutput 必须能命中子 Agent）

### Phase 3（`5300efc9`）SSE 隔离
- flag：`autobots.agent.subagent-isolated-session`（`ReactorConfig.subagentIsolatedSession`，**默认 false**；prod yml 已加，dev/test yml 不在 git 内但本地已加）
- domain 端口 `SubAgentSessionStreamPort`；case 层实现 `SubAgentSessionStreamPortAdapter`：
  - 建独立 `AgentStreamProjection` 并 `sessionProjectionRegistry.register(childSessionId, projection)`
  - 因此 `GET /api/agent/session/{childSessionId}/stream` **天然可达**，无需新端点
  - handlerMap 与主链同源（子投影 request.agentType 用主 Agent 类型）
- `SubAgentContextFactory.create` 新增重载 `(…, Printer isolatedChildPrinter, String childRequestIdOverride)`
- `SubAgentRunner`：open 失败（null / 抛错 / flag 关）一律回退旧 `SubAgentPrinter` 透传父流
- 父流新增 `subagent_start` / `subagent_end` 两条自包含帧，字段：
  `delegationId, childSessionId, parentToolCallId, subAgentId, subagentType, description, status, summary`
- 隔离路径下子 requestId 在建流时定死，**resume 不再重新分配**（否则投影与 ledger run 对不上）

---

## 2. Phase 4 的最终形态（工作区干净）

**订阅侧**（`ui/src/components/Dialogue/useSubAgentSession.ts`）：
- `subscribeSubAgentSession(childSessionId, enabled, onState)` 纯函数工厂：
  - `enabled=false` 或 `childSessionId` 空 → **零请求**（含 history），返回空 abort 句柄
  - 并行做两件事：`conversationHistoryApi.getSessionDetail(childSessionId,{limit:50})` + SSE 订阅
  - SSE 逐行解析 `data:`，JSON 优先、纯文本兜底；缓冲上限 `MAX_BUFFERED_FRAMES=512`
  - **控制帧不进轨迹**：`heartbeat` / `follow_pending` 直接丢，`follow_idle` 触发回放兜底
  - 返回 `() => controller.abort()`，hook 卸载即断
- state 形状：`{ ready, loading, error, frames, history, replay, source }`

**两个数据源互斥（关键）**：
- 运行中 run：SSE `lastEventSeq=0` 自带投影内全量回放 → 只用实时帧，**不拉 replay**
- 终态 run：无活投影，SSE 立刻 `follow_idle` → 改拉 `getRunReplay(requestId)`
- 两者绝不叠加，否则 `agent_stream` 增量会被追加两次（`handleAgentStreamMessage` 是字符串拼接）

**鉴权（踩过的坑）**：子会话流**必须**走 `querySSE`，不能自己 `fetch`。
裸 `fetch` 只带 `Accept`，不带 `Authorization`，会被 `AuthenticationFilter` 挡成 401，
面板报「子会话流响应异常: 401」并回退本地投影。`querySSE` 统一注入 `Bearer` +
401 刷新 token 重试；history 走 axios（`utils/request.ts` 的请求拦截器注入 token），所以
**只有流这一条会 401**，history 正常——这个「半成功」现象正是定位线索。
`useSubAgentSession.test.ts` 有一条回归测试断言该链路不直连 `fetch`。

**投影侧**（`ui/src/utils/chat/subAgentChildSession.ts`，纯函数）：
- `buildChildSessionChat({childSessionId, history, replay, frames, fallbackQuery})` → `CHAT.ChatItem`
- 复用 `combineData` + `buildConversationTaskData`，不新写 Pane
- **子会话不套用父链去重判据**：`result` / `task_summary` 一律是本会话结论，
  派生层 `handleTaskData` 会按「result 且无 `parentToolUseId`」重建 conclusion，
  因此显式结论必须在 `buildConversationTaskData` **之后**覆盖回来（`explicitConclusion`）
- 实时帧按 `eventSeq` 递增去重；`finished=true` 时收口 `loading`，且**不被滞后的账本 RUNNING 拉回**

**面板侧**（`AgentDetailPanel.tsx`）：`key` 用 `child-session-{childSessionId}`；
rAF 吸底依赖含 `frames.length` / `replay` / `history`；history 未回时显示骨架不塞假轨迹。

**父流摘要帧**：`AgentSessionPrinter` 把 `subagent_start` / `subagent_end` 纳入
`data_analysis` 同款结构化分支（否则 extra 里的 `childSessionId` 会丢）。
前端在 `handleTaskMessageByType` 加 case，**只写父卡投影字段、不新建卡片**，
父卡晚到时进 pending 桶（与 `subagent_progress` 共用，按帧类型分流）。

**测试基线（本轮实测）**：
- UI：`subAgentChildSession.test.ts` 13/13、`subAgentLifecycle.test.ts` 6/6、
  `useSubAgentSession.test.ts` 10/10、`subagent.test.ts` 10/10、`subAgentChat.test.ts` 11/11、
  `AgentDetailPanel.test.tsx` 1/1、`npx tsc -b` 0 错误
- 后端：`mvn -o -DskipTests compile` 通过；
  domain `SubAgent*Test,SessionKindTest,BackgroundAgentTaskTest` **34/34**；
  app `SubAgentRunIsolationTest,...` 等 8 个类 **43/43**

---

## 3. 剩余工作（按优先级）

### 3.1 ✅ 已完成 · 真实子会话数据接入 `AgentDetailPanel`
落地在 `67122c6f`。实现要点与踩坑见 §2「两个数据源互斥」「子会话不套用父链去重判据」。
`sourceChat` 的占位符已消除，flag 开时走 `buildChildSessionChat`。

#### 3.1.1 后续修复：子 Agent 完成后中间工具卡全部消失（`3d66e572`）

**现象**：详情面板运行中能看到子 Agent 的工具卡，任务一结束就只剩终答。

**根因**（两条链路的标签不对称）：
- 实时链路：隔离模式下 `SubAgentContextFactory.create` 直接用 `isolatedChildPrinter`，
  **不包 `SubAgentPrinter`** → 子会话流帧不带 `parentToolUseId` → 前端按根时间线渲染，正常。
- 回放链路：`AbstractToolInvocationProjector.appendSubAgentNestingTags` **无条件**把 ledger 的
  `parent_tool_call_id` 写成 `parentToolUseId`（`mirrorNestingToOuter` 还会镜像到外层
  envelope）。子会话自己 run 的工具，其 `parent_tool_call_id` 指向的是**父会话**那张
  `Agent` 卡，本子会话内不存在。
- 前端 `handleTaskData`（`utils/chat.ts:2122-2130`）：带 `parentToolUseId` 的任务走
  `nestChildrenUnderParent` → 进 `pendingByParentId`；父卡始终不出现 →
  既不进 `taskList` 也不进时间线（`utils/chat.ts:2137-2142` 只在无父时 push）→ 整批消失。
  `result` 同理（`2148` 要求无父才算 `requestConclusion`），终答靠 `ensureReadableConclusion`
  / `applyFallbackConclusion` 才留下——正好是「只剩最终回复」。

**触发时序**：面板打开时 run 还在跑 → 订阅后 history 请求在途 → 子 Agent 结束 →
history 带 `SUCCESS` 回来 → `shouldFetchChildSessionReplay` 为真 → 拉回放 →
`buildChildSessionChat` 优先用回放（`replayFrames.length > 0`）→ 实时帧里的工具卡被换掉。
`frameCount > 0` 的兜底挡不住这条，因为它是「回放 vs 实时帧」的取舍，不是「拉不拉回放」。

**修法**（`ui/src/utils/chat/subAgentChildSession.ts`，纯前端投影层）：
1. 先把帧统一成 `ChildSessionFrameEvent[]`（`readReplayFrameEvents` / `readLiveFrameEvents`），
   实时路径保留 `eventSeq` 去重。
2. `collectChildSessionOwnKeys` 收集本会话自身的全部身份键
   （复用 `identityKeys(readTaskIdentity(...))`，与派生层嵌套判据**同源**）。
3. `detachExternalParentTags` 逐帧判定：父 id 在本会话内找不到卡 → 复制后剥掉
   `parentToolUseId` / `parentToolCallId`（顶层 + `resultMap` + `resultMap.resultMap` + `toolResult`），
   让事件回到根时间线；**找得到就保留**，所以「子 Agent 再派子 Agent」的嵌套不受影响。
   实现为复制而非就地删除，**不改动入参帧**（帧来自 React state）。

**回归测试**（`subAgentChildSession.test.ts`，3 条）：
- 带父会话标签的回放帧 → 工具卡仍在时间线（**未修复时该用例失败**，已用 `git stash` 验证）
- 内层 Agent 卡确实在本会话内 → 子工具仍挂在其 `children` 下（防「无脑全剥」）
- 入参帧序列化前后一致（防就地 mutation）

**为什么不在后端改**：回放 payload 是共用契约，父会话视角下 `parentToolUseId` 是正确信息；
「子会话是自己时间线的根」这条语义本就由投影层承担（同层的结论去重豁免已先例）。

**未做**：内层子 Agent 的 `result` 帧仍会写 `chat.conclusion`（`applyChildSessionEvent`
对任意 `result`/`task_summary` 无条件收下），多层派发时结论可能取到内层的。
这是既有行为、不是本次引入，需要时再按「帧是否仍带会话内父 id」收窄。

### 3.2 ✅ 已完成 · 消费 `subagent_start` / `subagent_end`
落地在 `47144e49`。
- 后端：`AgentSessionPrinter` 把两条帧并入 `data_analysis` 同款结构化分支
  （`JSON.parseObject` → `setResultMap` → 再 merge `extraResultMap`）。
- 前端：**没有**走 `agentRuntimeProjector`，而是在 `utils/chat.ts` 的
  `handleTaskMessageByType` 加 case → `handleSubAgentLifecycleMessage`。
  原因：这两条帧与 `subagent_progress` 一样是「父卡事实补充」，走同一个
  `findSubAgentProgressTarget` 定位 + pending 桶回灌即可，且天然避免新建时间线卡片。
- `isNestedSubAgentEvent()` 行为未动：extra 里仍带 `KEY_PARENT_TOOL_USE_ID`，
  父 SSE 不会被提前关闭。
- 新增类型字段：`ResultMap.childSessionId` / `parentToolCallId` / `delegationId` / `subAgentSummary`。

### 3.3 ✅ 已完成 · `SubAgentToolCall` 摘要行动态文案
落地在 `47144e49`。
- `SubAgentDisplay` 新增 `summary`（读 `resultMap.subAgentSummary`）
- 摘要文案：running → `liveText || 最后一条 progressLine || description`；
  终态 → `summary || description`
- 未按原计划「读子会话流最后一条 tool 帧」——那需要每张父卡各开一条子会话 SSE，
  而 `AgentSessionStreamHub.MAX_STREAMS_PER_OWNER = 3`，多子代理场景必被限流。
  改用父卡上已有的投影字段，零新增连接。

### 3.4 ✅ 已完成 · `BackgroundTasksDock` 带 childSessionId
落地在 `47144e49`。
- `DockTaskItem.childSessionId` + `projectDockTasks` 透出
- 父卡缺失（刷新后只剩账本任务行）时用合成的最小 `tool_call` 卡 + `childSessionId`
  兜底开详情——真实模式下详情面板只靠 `childSessionId` 取数，不依赖父时间线卡片。

### 3.5 ✅ 已完成 · flag 三处同步 + 环境变量
| 位置 | 状态 |
|---|---|
| 后端 `autobots.agent.subagent-isolated-session` | ✅ dev/test/prod yml 均已落盘（dev/test 不在 git 内，属本地专属）；`ReactorConfig @Value` 兜底 |
| 前端 `VITE_SUBAGENT_CHILD_SESSION` | ✅ `.env` / `.env.production` 补默认值（两文件均被 gitignore，不入库）；README 补环境变量表与配对说明（`2c9758af`） |
| `application-test.yml` | **刻意保持 false** —— 隔离路径已有独立测试覆盖，测试基线按关闭态断言 |
| `application-prod.yml` | **保持 false**（该文件入库，改动等于生产行为变更，需单独决策） |

**当前本地状态（2026-10-15 起）：dev 已开启。**
`application-dev.yml` → `true`，`ui/.env` → `1`；`target/classes/application-dev.yml` 已用
`mvn -o -pl Reactor-agent-app -am process-resources` 同步。
两端都必须重启才生效（yml 需重启 JVM；`.env` 由 Vite 启动时读取，HMR 不会重载）。

装配链已核实：`application-*.yml` → `ReactorConfig.@Value` → `ReactorRuntimeDependencies.isSubAgentIsolatedSessionEnabled()`
→ `SubAgentRunner.openIsolatedChildStream()`（返回 null 即回退旧透传）。

⚠️ **开启后可见的行为变化**：`emitSubAgentProgress`（30s 一条心跳）挂在 `childContext.getPrinter()` 上，
隔离路径下子上下文用的是子会话 printer → 心跳不再进父卡。因此
**父卡摘要行在运行中会退化为静态 `description`**（`liveText` / `progressLines` 为空），
直到 `subagent_end` 到达才换成真摘要。心跳帧改落在子会话流里（30s 一条，量级可忽略）。

### 3.6 ⚠️ 已验证 · 父 SSE settle 与后台子 Agent 解耦 —— **未满足，且需产品决策**

**验证结论：这条验收项（「用户第二句在后台子 Agent 运行时被接受」）当前不满足。**

根因链条（已逐层核实）：

1. `subagent_end` 帧本身**不影响** `hasRunning` —— 它只是帧，注册表由任务对象驱动。✅
2. 但 `SessionBackgroundTaskHub.hasRunning(sessionId, requestId)` 在后台子 Agent 运行期间为
   **true**，它同时卡住两处：
   - `AgentSessionPrinter.send` 的 `finish` 计算：`("result" && !nestedSubAgent && !backgroundRunning)`
     → 父 run 的根 `result` 帧 `finish=false`
   - `GptQueryApplicationService.shouldDeferProjectionComplete` → 父 SSE 不关闭
3. 前端 `ChatView/index.tsx:873` `loading = streamLoading || dataLoading`，
   `streamLoading` 由 SSE 开合驱动 → 输入框 `disabled={loading}`、placeholder 变成「任务进行中…」。
4. 注意：`chat.loading`（对话项）其实**已经**在根 result 帧到达时被清掉了
   （`useConversationStream.ts:662` 的 `isRootResult` 分支）。真正挡住输入的是 `streamLoading`。
5. 后端并发层面**不挡**：`GptQueryApplicationService.endRunUnlessBackground` →
   `endOccupancy`，父循环结束即释放占用槽（注释明写「即使后台子 Agent 还在跑」）。

**为什么不能顺手改**：父 SSE 故意保持打开，是为了在后台任务结束时把
`emitBackgroundSettlement` 的最终 `tool_result`（含 `childSessionId` / `status` / 输出）
推回父时间线。若直接让 `shouldSettleParentStream` 提前返回 true 或去掉 `backgroundRunning` 判据，
后台任务的结算结果就再也回不到父卡上，只能靠刷新——这是**后台任务 UX 的倒退**，
且对 flag 关闭路径同样生效，违反「flag 关闭时行为与改造前一致」。

**需要产品先回答**：后台子 Agent 运行期间，用户发起下一轮时——
- 方案 A：允许，且后台任务结果改为只走 Dock / 刷新后的账本回放（放弃父时间线实时结算）；
- 方案 B：允许，但后台任务结果在下一轮 SSE 建立时补推；
- 方案 C：维持现状（不允许第二句），把该验收项从清单里划掉。

**改动落点（选定方案后）**：
- `BackgroundSubAgentExecutor.shouldSettleParentStream` / `emitBackgroundSettlement`
- `AgentSessionPrinter` 的 `backgroundRunning` 判据
- `GptQueryApplicationService.shouldDeferProjectionComplete`
- 前端 `ChatView/index.tsx` 的 `loading` 派生（需区分「父循环未收口」与「仅后台任务在跑」）

**基线留底（本轮实测，改动前后必须对比）**：
`mvn -o -pl Reactor-agent-domain -am test -Dtest='SubAgent*Test,SessionKindTest,BackgroundAgentTaskTest'`
→ **34/34 绿**。

### 3.7 ⏸ 暂缓 · Phase 5 收尾
计划书要求「flag 灰度稳定后」再做。当前两端 flag 默认关闭、尚未灰度，
**此时删合成投影会让 flag 关闭路径直接失去兜底**，因此不动。
灰度完成后再执行：
1. 删 `chatItemFromSubAgent` / `subAgentChat.ts` 大部分逻辑（**保留 `resolveSubAgentDisplay`**）
2. 重写 `subagent.test.ts` / `subAgentChat.test.ts` / `AgentDetailPanel.test.tsx` 到新契约
3. 清理 `resultMap.subAgentLiveText` / `subAgentProgressLines` / `subAgentElapsedMs` 的
   写入路径（`utils/chat.ts`）与后端对应字段
4. 验收：全量 `npx vitest run` 仅剩既有基线失败（`GeneralInput`、`WorkspaceMRag utils`）

---

## 4. 关键契约与坑（违反任何一条都会回归）

1. **`childSessionId = sub_{agentId}`，纯函数派生**。落库 / AgentContext / 账本 run 三处必须一致。
   不要引入第二种派生方式。
2. **身份列不可覆盖**：`session_kind` / `parent_session_id` 排除在 `ON DUPLICATE KEY UPDATE` 之外；
   `SubAgentSessionPortAdapter` 对已存在行是 no-op。改 upsert 时务必保持。
   **派发边同样是账本事实**：`ai_agent_tool_invocation.child_session_id` / `child_request_id`
   必须在 child run 启动前写入父卡行（`SubAgentRunner.bindParentChildIdentity`），
   回放投影优先读这两列。子 Agent 运行期间 `tool_result` 仍为 `NULL`，
   不能只靠派发结束后的 observation JSON 还原身份。
3. **并发闸门先于建会话**（计划书 §5.2）：端口调用必须在 `concurrencyGate.runWithPermit` 之内。
4. **working memory 钉在父会话**（§5.5）：`persistSubWorkingMemory(childContext, parentContext, …)`，
   resume 按 `parentContext.getSessionId()` 寻址。改成子会话 = resume 全挂。
5. **隔离路径下 requestId 一次定死**：建流时传 `childRequestIdOverride`，resume 分支
   `if (isolatedChildPrinter == null)` 才重新分配。动这段前先看
   `SubAgentSessionStreamIsolationTest` 的注释。
6. **flag 默认关 + 回退路径必须保留**：`openIsolatedChildStream` 返回 null 时走旧透传。
   这是 Phase 3/4 的安全网，删掉就变成硬破坏。
7. **heartbeat 不能冒充轨迹**（§5.4）：`emitSubAgentProgress` 的 `subagent_progress` 是进度心跳，
   不得进入子会话轨迹/历史。
8. **只读闸门 fail-closed**：`SessionKind.fromCode` 未知值 → `UNKNOWN` → 拒绝交互。
   不要改成"默认 conversation"。
9. **数据库五件套**（§5.8）：schema.sql / 迁移 SQL / mapper XML / entity / `ExecutionLedgerFixtureFactory`
   （内存夹具）必须同步改，夹具的列表过滤要对齐 SQL 的 `session_kind='conversation'`。
10. **测试注释里的"为什么不"比代码更重要**：`SubAgentRunIsolationTest` / `SubAgentSessionStreamIsolationTest` /
    `SubAgentChildSessionPersistenceTest` 里每条断言都对应一条计划书约束。
11. **SSE 端点上加 JSON 错误响应必须预设 `Content-Type`**（曾经踩过，见 §4.5）。流端点
    `produces=text/event-stream`，客户端发 `Accept: text/event-stream`；`@ExceptionHandler` 返回 JSON 实体时
    不写 `.contentType(MediaType.APPLICATION_JSON)`，Spring 会先做内容协商、推不出 `text/event-stream` 就抛
    `HttpMediaTypeNotAcceptableException`。该异常发生在**异常处理阶段**，被
    `ExceptionHandlerExceptionResolver` 以 WARN 吞掉并返回 null → 原始异常冒泡 → dispatcherServlet 记
    ERROR 回 **500**，状态码语义全丢。**当前流端点没有任何 JSON 错误响应**（`AgentStreamExceptionHandler`
    随并发上限一起删除），所以这条是给"下次要加"的人看的。
12. **不做按 userId 的并发连接数限制**（先分桶、后整体移除，见 §4.5）。`AgentSessionStreamHub` 里
    不要再引入 `ownerCounts` / `StreamKind` / `reserve(...)` 这类配额机制：连接数由客户端行为决定，
    限流只会把正常操作（开几个对话页、打开几个详情面板）变成报错。`open(sessionId, lastEventSeq)`
    就是唯一入口。仍然要守的是**连接必须被回收**——`AgentSessionStreamHubTest` 三条断言锁死这点。

---

## 4.5 并发流限制：加过、修过、最后整体移除

这一段留档，因为中间那个「500 而不是 429」的坑是通用的。

**第一版现象**：打开子 Agent 详情面板报「子会话读取失败，已回退本地投影：SSE 请求失败，状态码: 500」，
后端日志是 `AgentStreamLimitException: 并发对话流已达上限（3）`。

**当时定位到两个独立缺陷**：

| # | 缺陷 | 关键证据 |
|---|---|---|
| 1 | 上限异常拿不到 429 | 测试复现出 `WARN Failure in @ExceptionHandler ... HttpMediaTypeNotAcceptableException: No acceptable representation` |
| 2 | 子会话观察流与主对话流共用同一份 3 条配额 | 详情面板是页面派生的只读通道，把对话页挤掉、自己也拿不到流 |

**当时的修法**（`d0640c39` / `9be4eb11`）：异常处理器预设 Content-Type；配额按
`StreamKind{CONVERSATION(3), SUB_AGENT(8)}` 分桶；前端 `useSubAgentSession` 改成
**先拉 history、再决定建不建流**，终态 run 完全不建流。

**最终决定：限制整体移除**。用户明确要求「不需要限制」。删掉的东西：
`MAX_STREAMS_PER_OWNER` / `MAX_OBSERVE_STREAMS_PER_OWNER` / `StreamKind` / `ownerCounts` /
`acquireSlot` / `releaseSlot` / `StreamReservation` / `AgentStreamLimitException` /
`AgentStreamExceptionHandler` / `SubAgentContextFactory.isChildSessionId` /
`AgentSessionStreamLimitContractTest`。`AgentSessionStreamHub.open(sessionId, lastEventSeq)` 是唯一入口。

**保留下来的两件事**（都不是配额，都有测试）：
- 前端仍然**先拉 history 再决定建不建流**：终态 run 的流唯一归宿就是立刻 `follow_idle`，
  建了纯属白跑一次往返、白起一个 emitter 与心跳任务。「回看已完成的子 Agent」是详情面板的主要用法。
  实时流从 `lastEventSeq=0` 订阅、投影自带全量回放，晚订阅不丢帧 → 原先「follow_idle 早于 history」
  的竞态结构性消失，`streamSettled` 机制删除。
- **连接必须被回收**：`AgentSessionStreamHubTest` 三条断言（最后一个 run 完成后关闭、
  断开后不残留、无配额时每次都真的建连）。不再有限流兜底，所以泄漏的后果更直接。

**删文件后必须清 `target` 里的孤儿 class**：Maven 增量编译不会删掉已删除源文件对应的 `.class`。
本次删了 `AgentStreamExceptionHandler` / `AgentStreamLimitException`，`target/classes` 里恰好被重编清掉了，
但 `Reactor-agent-app/target/test-classes/.../AgentSessionStreamLimitContractTest.class` 残留，
surefire 仍会扫到它并因 `NoClassDefFoundError` 让整个测试阶段失败——已手工删除。
**以后删类都记得 `find . -name '<DeletedClass>*.class'` 复查一遍。**

**ZCode 对照**（用户要求参考）：ZCode 走的是**一条物理连接多路复用多个 topic 订阅**
（`v4/conversation/subscribe|unsubscribe` + `connectionId`/`subscriptionId`，见
`packages/shared/src/zcode-protocol-v4/transport.ts`），详情面板再开订阅不增加物理连接数，
天然没有这类按连接的配额冲突；它也没有按用户的并发连接上限。Reactor 是「一条 SSE 一个 session」，
无法靠复用连接消解，所以直接取消了限制。

---

## 5. 验证命令（全部离线 `-o`）

```bash
# 后端编译（必须全模块，-pl 单模块会因本地仓库缺 types 快照而误报）
mvn -o -DskipTests compile

# domain 侧子代理/账本回归（27 条）
mvn -pl Reactor-agent-domain -am test \
  -Dtest='SubAgent*Test,SessionKindTest' \
  -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -o

# app 侧授权/隔离/历史回归（43 条）
mvn -pl Reactor-agent-app -am test \
  -Dtest='SubAgentRunIsolationTest,SubAgentSessionPortAdapterTest,ConversationSessionAuthorizationServiceTest,ConversationHistoryControllerTest,WorkingMemoryMapperBindingTest,GptQueryApplicationServiceUserIdBindingTest,SendMessageResumeTest,SkipMemoryGuardTest' \
  -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -o

# UI 类型检查 + 相关单测
cd ui && npx tsc -b
cd ui && npx vitest run src/utils/chat/subagent.test.ts \
  src/components/Dialogue/useSubAgentSession.test.ts \
  src/components/Dialogue/AgentDetailPanel.test.tsx
```

**已知基线失败（不是你的问题，不要修）**：`GeneralInput`、`WorkspaceMRag utils` 的 UI 测试；
eslint 基线脏。**改动前后必须对比**，不能让基线变差。

**当前基线数字**（2026-10-15，并发限制移除之后）：全量 `npx vitest run` = **857 passed / 2 failed**，
失败恰为上述两条；`npx tsc -b` 0 错误；`subAgentChildSession.test.ts` 16/16、
`useSubAgentSession.test.ts` 13/13。
后端：`AgentSessionStreamHubTest` + 隔离/授权/历史 7 类 **38/38**；
domain `SubAgentChildSessionPersistenceTest` 等 **17/17**；全模块 `mvn -o -DskipTests compile` 通过。

**提交规范**：中文 `type(scope):`，标题/正文不得出现上游项目名，逻辑拆分提交。

---

## 6. 改动文件地图（Phase 0-3 已提交部分）

| 文件 | 作用 |
|---|---|
| `Reactor-agent-domain/.../ledger/model/SessionKind.java` | 会话类型枚举（fail-closed） |
| `Reactor-agent-domain/.../adapter/port/SubAgentSessionPort.java` | 身份落库端口 |
| `Reactor-agent-domain/.../adapter/port/SubAgentSessionStreamPort.java` | 子会话独立流端口 |
| `Reactor-agent-domain/.../runtime/subagent/SubAgentContextFactory.java` | 确定性 childSessionId + 隔离上下文 |
| `Reactor-agent-domain/.../runtime/subagent/SubAgentRunner.java` | 落库时机 / 子 run 生命周期 / 父流摘要帧 |
| `Reactor-agent-domain/.../runtime/subagent/BackgroundSubAgentExecutor.java` | childSessionId 透出 |
| `Reactor-agent-domain/.../ledger/ExecutionLedgerRunSupport.java` | `initializeSubAgentRun` |
| `Reactor-agent-case/.../authorization/ConversationSessionAuthorizationService.java` | 只读/交互双路径 |
| `Reactor-agent-case/.../authorization/SessionNotInteractiveException.java` | 只读拒绝异常 |
| `Reactor-agent-case/.../stream/SubAgentSessionStreamPortAdapter.java` | 子会话投影注册（SSE 可达的关键） |
| `Reactor-agent-infrastructure/.../adapter/port/SubAgentSessionPortAdapter.java` | 身份落库实现（幂等 no-op） |
| `Reactor-agent-app/.../config/reactor/ReactorRuntimeAutoConfiguration.java` | 两个端口的装配 |
| `Reactor-agent-app/src/test/.../ExecutionLedgerFixtureFactory.java` | 内存夹具（身份列 + 列表过滤） |

---

## 7. 建议的接手顺序

1. **先提交当前工作区**（3 个 UI 文件，`feat(subagent): Phase 4 前端子会话订阅骨架`）
2. 做 §3.1（真实数据接线）——这是唯一真正卡住的点
3. 做 §3.2（start/end 帧消费）——后端 switch 一处 + 前端投影一处
4. §3.3 / §3.4（摘要卡 + Dock）
5. §3.5 补 env 文档；跑 §6 全量验证
6. §3.6 验证「第二句可被接受」验收项，需要时才动 settle 逻辑
7. 全部绿后按 Phase 6 清单逐条打勾，再考虑 Phase 5 清理

---

## 8. 2026-11-30 追加：身份、预览与 Run 边界根治

> 本节适用于当前 `Cute-agent` 仓库。上文出现的 `Reactor-agent-*` 路径属于历史阶段记录，
> 当前模块名是 `Cute-agent-*`。

### 8.1 派发边是账本事实

- `ai_agent_tool_invocation` 新增 `child_session_id` / `child_request_id`，
  迁移：`Cute-agent-app/src/main/resources/db/migrations/20261130_tool_invocation_child_identity.sql`。
- `SubAgentRunner.bindParentChildIdentity` 在 child run 启动前写父卡行；只写展示身份，fail-open。
- 回放投影 `AbstractToolInvocationProjector` 优先读两列，observation JSON 只做旧数据兜底。
- 旧数据不回填；派发在创建子会话前被拒绝时，两列保持空，不能伪造子会话。

### 8.2 右侧 Agent tab 来源感知

- `ChatView` 的 `AgentPreviewTab` 先按 `previewIdentity.sourceSessionId` 读取来源会话时间线，
  再回退主会话实时卡、兜底卡和打开快照。
- 从子会话面板下钻孙 Agent 时，主会话 `chatList` 本来就没有那张卡；宿主层禁止据此判
  「历史身份缺失」。
- 身份解析按元组整对选取，禁止跨候选拼 `childSessionId` / `childRequestId`。

### 8.3 五态空态

`resolveAgentPreviewState` 区分：

| 状态 | 文案 |
|---|---|
| `READY` | 正常渲染 |
| `IDENTITY_PENDING` | 正在建立子会话… |
| `NO_CHILD_SESSION` | 本次派发未创建子会话 |
| `IDENTITY_MISSING` | 子会话身份缺失 |
| `NO_TRACE` | 该子 Agent 没有可用的独立会话轨迹 |

### 8.4 Run 边界

- Turn 分组只认 `resume_` 前缀或 `runKind === "continuation"`。
- 空 query 不再默认并入上一轮；后台唤醒、未知来源空 query 都独立成轮。
- 每条 run 由后端写入 `trigger_source`，前端 `createSessionRunShell` 稳定写 `runKind`。

### 8.5 终态锁

- `subagent_end` 同时写 `subAgentPhase`、`status`、`isFinal`。
- 终态后迟到的 `subagent_progress` 被丢弃，不改 phase / elapsed；
  `isTimelineToolActive` 对终态子 Agent 直接返回 false，已完成步骤组不再扫光。

### 8.6 投影收敛

- `TimelineItemProjection.isNestedSubAgentDetail` 只认真实 `parentToolCallId`，
  不再仅凭 `subAgentId` 把子会话普通工具当嵌套明细。
- `buildSessionTimelineChat` 的 `isolatedSession` 不再默认 `true`：
  `sub_` 子会话为 `true`，主会话为 `false`。
