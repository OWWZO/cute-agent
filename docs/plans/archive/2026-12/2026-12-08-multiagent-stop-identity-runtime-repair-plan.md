---
title: 多 Agent 时间线身份与停止收口根因修复计划
type: plan
status: implemented
owner: wwz
created: 2026-12-08
last_reviewed: 2026-12-08
scope: Cute-agent / 多 Agent E2E · 时间线身份 · 子 Agent 运行态 · 停止级联结算 · 长任务取消 · 历史展示名
supersedes:
superseded_by:
---

# 多 Agent 时间线身份与停止收口根因修复计划

> 2026-12-22 计划审计确认已完成，归档。

给实现 Agent 使用。目标不是继续给卡片、文案、运行数量打补丁，而是把
「同一逻辑 Agent 的稳定身份」「父 run 停止事实驱动整棵子 run 树终态」
「前端只反映账本事实」这三条契约一次性收口。

## 0. 一页结论

| 优先级 | 问题 | 根因 | 修复方向 | 验收信号 |
| --- | --- | --- | --- | --- |
| P0 | 刷新期间同一 Agent 出现调用卡 + 结果卡两张卡 | 实时流与账本回放的随机 `taskId` 不同；`findTaskIndex()` 只按 `taskId` 分组 | 前端任务分组与去重改为稳定业务身份（`toolCallId` / `llmInvocationId` / 稳定 `messageId`），`taskId` 只作弱提示 | 同一 `toolCallId` 全时间线只有一张逻辑卡 |
| P0 | `tool_result status=running` 被显示成已完成，顶部不显示运行数 | `resolveSubAgentDisplay()` 不识别 `resultMap.status=running`，`unknown` 又被投影成 `done` | 统一状态机：`running/completed/failed/cancelled`；`unknown` 不再默认完成 | 运行中子 Agent 进入运行数量、输入框提示和详情面板 |
| P0 | 停止后主时间线已停止，Agent 卡仍“执行失败/运行中”，顶部仍显示运行 | 前端 `stopActiveRun()` 在 API 返回后自行写 `STOPPED`，没有等待账本结算，也没有同步名册/详情 | 停止后以账本终态为准：失败不得伪写停止；重新拉取并让所有投影同源刷新 | 主卡、Agent 卡、名册、详情、输入框提示同一时刻进入“已停止” |
| P0 | 父 run 已 `USER_STOP`，子 run 仍 `RUNNING` | `DefaultRunCanceller` 只取消根 requestId；子 run 线程卡在长工具时不会自己写终态 | 停止事实按 `root_session_id` 幂等级联到整棵子 run 树；子 run、LLM、Tool 行统一结算 | 停止后树内不存在 `status=RUNNING AND finished_at IS NULL` |
| P0 | 停止后子 Agent 卡显示“执行失败” | `SubAgentDisplay` 没有 `cancelled`，非完成态大多落到失败 | 增加 `cancelled/stopped` 语义，映射到 `ToolRowStatus=suspended` 与 `AgentMember.status=cancelled` | 用户停止显示“已停止”，只有真实错误显示“执行失败” |
| P1 | 已结束 Agent 仍显示“已运行 X 秒” | `resolveSubAgentTimingLabel()` 对 done 复用运行中文案 | 已结束显示“耗时 X 秒”，运行中才显示“已运行” | 结束后文案为静态“耗时” |
| P1 | 历史会话顶栏显示 `general-purpose` | 历史构建把 `mainAgentDisplayName` 置空，恢复时依赖 profile 异步补齐 | 从 Agent catalog / profile 统一派生 displayName，历史恢复不丢展示名 | 普通会话顶栏始终“通用助手” |
| P1 | 长任务停止后仍等待数百秒 | `CodeExecutionTool` 读超时 660s；Python `context_gate()` 同会话无限等待 | 有限默认超时 + 取消信号中断/放弃远端请求 + 网关有限等待 | 停止后秒级返回，不留下 RUNNING tool |
| P2 | 首页新建任务后偶发回到首页，停止按钮不可见 | 尚未完成根因确认：可能是提交后的活动会话切换竞态 | 单独复现；用可观察的“已进入运行中会话”条件验收 | 提交后稳定进入运行中会话 |

## 1. E2E 现场证据

测试环境：Windows，Cute-agent `3000` 前端、`8100` 后端、`1601/1602` Python，
EgoLite 浏览器，MySQL `ai-agent-station`。

### 1.1 同 `toolCallId` 被拆成两组

`run=1796663675808-2055` 的原始 `multiAgent.tasks` 有 5 项，但逻辑上只有 2 个
Agent 调用：

| 类型 | toolCallId | 状态 |
| --- | --- | --- |
| `tool_result` Agent A | `chatcmpl-tool-a77faf9b5ba5342a` | completed |
| `tool_result` Agent B | `chatcmpl-tool-9b95942f464ecb5b` | running |
| `llm_reasoning` | - | - |
| `tool_call` Agent A | `chatcmpl-tool-a77faf9b5ba5342a` | success |
| `tool_call` Agent B | `chatcmpl-tool-9b95942f464ecb5b` | running |

实时流 `taskId` 与账本回放 `taskId` 不同，`findTaskIndex()` 只按组首项
`item[0]?.taskId` 查找，导致同一逻辑 Agent 的 `tool_result` 和 `tool_call`
落在两个任务组。`findToolCallPlaceholderForTask()` 只在当前组内按
`toolCallId` 查找，无法跨组命中，最终渲染成两张卡。

### 1.2 运行中子 Agent 被投影成完成

`round-28` 中 Agent B 原始事实仍是 `status=running`、`phase=working`，
但 `projectSubAgentItems()` 与 `collectSubAgentRoster()` 都返回 `state=done`。

原因链：

```text
resultMap.status = "running"
  -> resolveSubAgentDisplay() 没有识别
  -> status = "unknown"
  -> projectSubAgentItems() 把 unknown 映射成 done
  -> 顶部显示“9 个智能体”而不是“2 运行”
```

### 1.3 停止后的状态分裂

实测 `round-28`：

- 主时间线：已停止
- Agent 卡：`Terminated: 用户已停止本轮执行`
- 顶部：仍“2 运行”
- 输入框：仍“2 个子智能体正在运行”
- 右侧详情：仍“运行中”

### 1.4 停止接口成功不等于整棵树结算

最新复现：

| run | 结果 | 关键事实 |
| --- | --- | --- |
| 3105 主 run | `status=4 STOPPED` / `USER_STOP` | `finished_at=2026-12-08 01:24:03` |
| 3106 子 Agent A | `status=1 SUCCESS` | 约 104 秒完成 |
| 3107 子 Agent B | 最后一次查询 `status=0` / `finished_at=NULL` | 工具 30279 `code_execution` 后来才被写成 STOPPED |

直接调用停止 API：

- 第一次：`{ stopped: true, firstCancel: true }`
- 第二次：`{ stopped: false, message: "未找到进行中的 run（可能已结束）" }`

结论：取消令牌置位与账本终态是两件事；父 run 停止没有可靠级联到所有子
session / 子 run / 工具 / 时间线终态。

## 2. 根因矩阵

| 编号 | 层 | 根因 | 代码入口 |
| --- | --- | --- | --- |
| R1 | 前端时间线 | 任务分组身份依赖随机 `taskId` | `ui/src/utils/chat.ts` `findTaskIndex()` |
| R2 | 前端时间线 | 占位卡查找只在当前 taskGroup 内 | `ui/src/utils/chat.ts` `findToolCallPlaceholderForTask()` |
| R3 | 前端子 Agent | `tool_result.status=running` 未识别 | `ui/src/utils/chat/subagent.ts` `resolveSubAgentDisplay()` |
| R4 | 前端子 Agent | `unknown` 被默认投影为 `done` | `ui/src/utils/chat/agentRuntimeProjector.ts` |
| R5 | 前端停止 | API 返回后自行写 `STOPPED`，失败被吞掉 | `ui/src/components/ChatView/useConversationStream.ts` `stopActiveRun()` |
| R6 | 前端停止 | 名册/详情/顶部没有共享账本终态 | `SubAgentsPanel.tsx`、`AgentDetailPanel.tsx`、`subAgentRoster.ts` |
| R7 | 前端语义 | 没有 `cancelled` 状态，失败与停止混用 | `SubAgentDisplay`、`ToolRow`、`AgentMember` |
| R8 | 前端文案 | 已结束仍用“已运行” | `ui/src/components/ChatView/subAgentsModel.ts` |
| R9 | 后端停止 | 只取消根 requestId，不按树级联 | `DefaultRunCanceller.resolveTargets()` |
| R10 | 后端停止 | 子 worker 卡在长工具时，只能等它自己写 finally | `SubAgentRunner` finally + `ActiveAgentRunRegistry` |
| R11 | 运行时 | `code_execution` 660s 无界等待，取消不能中断 | `CodeExecutionTool.java`、`user_sandbox_manager.py` |
| R12 | 历史恢复 | `mainAgentDisplayName` 固定置空 | `ui/src/utils/conversationHistory.ts` |

## 3. 关键不变量

1. **身份不变量**：同一逻辑 Agent 调用的身份是 `toolCallId`；同一 LLM 轮次是
   `llmInvocationId`；`taskId` 只能是提示，不能作为唯一分组键。
2. **状态不变量**：`running`、`completed`、`failed`、`cancelled` 四态互斥；
   `unknown` 不能静默变成 `completed`。
3. **停止不变量**：父 run 的 `STOPPED` 事实必须幂等地传播到整棵子 run 树；
   树内不允许残留 `RUNNING` 的 run / LLM invocation / tool invocation。
4. **展示不变量**：前端停止操作只负责“请求停止”；最终展示必须来自账本终态，
   API 失败不得伪写 `STOPPED`。
5. **同源不变量**：主时间线、右上角名册、右侧目录、输入框徽标、详情面板
   必须从同一份 Agent 投影读取状态。
6. **历史不变量**：历史恢复与实时运行使用同一套 displayName / status 派生规则。

## 4. 明确不接受的补丁式方案

- 不接受“前端把 `unknown` 改成 `running`”就结束；必须补齐四态语义。
- 不接受“按文案包含 `Terminated` 判断停止”；必须读取结构化状态。
- 不接受“停止后前端直接写 `STOPPED`”；必须等待或重新拉取账本终态。
- 不接受“只给 `taskId` 加一个固定前缀”；必须使用业务身份。
- 不接受“只让子 Agent 自己检查取消令牌”；必须由父停止事实级联结算。
- 不接受“把 660s 改小”作为唯一修复；必须让取消能中断/放弃远端请求。

## 5. 实施阶段

### Phase 0：先写失败测试

前端：

- `ui/src/utils/chat.test.ts`
  - 同一 `toolCallId` 跨两个 `taskId` 组，`tool_call` 与 `tool_result` 只保留一张卡。
  - 并行两个不同 `toolCallId`，不能被错误合并。
  - 同一 `llmInvocationId` 的中间轮正文跨组只保留一份。
- `ui/src/utils/chat/subagent.test.ts`
  - `resultMap.status=running` → `running`。
  - `status=cancelled/stopped` → `cancelled`。
  - `status=failed` → `failed`。
- `ui/src/utils/chat/agentRuntimeProjector.test.ts`
  - running 进入运行名册；cancelled 不进入运行；unknown 不默认 done。
- `ui/src/components/ChatView/subAgentsModel.test.ts`
  - done 显示“耗时”，run 显示“已运行”。
- `ui/src/components/ChatView/SubAgentsPanel.test.tsx`
  - 停止后运行数量归零，条目显示“已停止”。

后端：

- `Cute-agent-case/src/test/.../AgentRunStopApplicationServiceTest.java`
  - 根 run 停止后，子 run 被结算为 STOPPED / PARENT_CANCELLED。
  - 重复停止幂等。
- `Cute-agent-domain/src/test/.../RunCancellerTest.java`
  - `CancelScope.ROOT` 找到同一 `rootSessionId` 下所有活跃子 run。
- `Cute-agent-domain/src/test/.../DefaultRunSettlementServiceTest.java`
  - 子 run 的未终态 LLM / tool 行被关闭。
- `Cute-agent-domain/src/test/.../BackgroundSubAgentCancelledSettlementTest.java`
  - 子 Agent 在长工具中被父停止，仍有终态。

### Phase 1：前端身份与四态

1. 在 `ui/src/utils/chat/toolCalls.ts` 增加跨组查找原语：
   - `findTaskGroupIndexByIdentity(tasks, identity)`
   - 身份优先级：`toolCallId` > `llmInvocationId` > 稳定 `messageId` > `streamKey`。
2. `findTaskIndex()` 改为先按身份匹配整个 `tasks`（所有组的所有项），再退回
   `taskId`。`handleTaskMessage()`、`handleToolCallMessage()`、
   `handleNonStreamingMessage()` 全部走同一入口。
3. `findToolCallPlaceholderForTask()` 改为跨组查找；命中后把结果合并到原卡，
   不新建组。
4. `handleAgentStreamMessage()` 的中间轮封口按 `llmInvocationId` 跨组去重。
5. `SubAgentDisplay.status` 增加 `cancelled`；`resolveSubAgentDisplay()`：
   - `running` / `in_progress` / `working` → running
   - `completed` / `success` / `isFinal=true` → completed
   - `cancelled` / `canceled` / `stopped` / `terminated` → cancelled
   - `failed` / `error` → failed
   - 其他 unknown 不映射成 done
6. `projectSubAgentItems()` 映射：
   - running → run
   - cancelled → stopped（新增 `TaskState`）
   - failed → fail
   - completed → done
   - unknown 且有终态证据 → done；否则 run，避免“未知即完成”。
7. `SubAgentToolCall` 的 `resolveSubAgentRowStatus()` 增加 cancelled → suspended。
8. `AgentMember` / `AgentPhase` 同步：cancelled → `phase=suspended`。
9. `resolveSubAgentTimingLabel()`：run 用“已运行”，其余用“耗时”。

### Phase 2：前端停止收口

1. `stopActiveRun()` 不再在 API 返回后无条件写 `STOPPED`。
2. 停止流程改为：
   - 发停止请求；
   - 若请求失败，保留运行态并提示失败，不伪写终态；
   - 请求成功后，等待账本/时间线进入终态（轮询或复用现有重连机制）；
   - 用账本终态刷新 chat、名册、详情、顶部计数。
3. 停止后统一清理：
   - `last.loading=false`
   - `metrics.status` 来自账本
   - Agent 卡状态来自 `resolveSubAgentDisplay()`
   - 名册从同一 `chat` 重新投影
   - `AgentDetailPanel` 的运行态跟随同一状态
4. 输入框“子智能体正在运行”只在 `selectRunningSubAgents().length > 0` 时展示。

### Phase 3：后端停止级联

1. 在 `ActiveAgentRunRegistry` 增加按 `rootSessionId` 查找活跃 run 的能力：
   - 遍历 `byRequestId`，读取 `agentContext.getRootSessionId()`；
   - 只返回同根且仍在运行的 run。
2. `DefaultRunCanceller.resolveTargets()`：
   - 先解析根 run；
   - 若 `scope=ROOT`，把同根的所有活跃子 run 加入 targets；
   - 每个 target 都置取消令牌并提交结算。
3. 增加数据库兜底：
   - 按 `IExecutionLedgerReadRepository.querySessionsByRootId()` 找整棵会话树；
   - 对每个子 session 的 RUNNING run 调用 `RunSettlementService.settle()`；
   - 终态统一 `STOPPED` + `PARENT_CANCELLED`（根 run 为 `USER_STOP`）。
4. 结算必须幂等：
   - run：`WHERE status=RUNNING AND finished_at IS NULL`
   - LLM / tool：已有 `updateLlmInvocationReconcileFinish` 与
     `updateToolInvocationFinish` 守卫
5. 子 session 的 `status`、`finished_run_count`、`failed_run_count` 同步更新，
   不能只改 run 行。
6. 停止 API 返回体增加可观测字段：
   - `targets`
   - `settledRunIds`
   - `pendingRunIds`
   便于前端与 E2E 判断是否真的收口。

### Phase 4：长任务取消

1. `CodeExecutionTool`：
   - 默认超时改为有限值（与产品目标对齐，不能 660s 无界）；
   - 取消时关闭 HTTP 连接 / 放弃响应；
   - 终态写 STOPPED，不写 FAILED。
2. `cute-tool`：
   - `context_gate()` 对同会话遗留调用设置有限等待；
   - 收到取消信号后释放 gate，不阻塞后续任务；
   - 子进程 / 沙箱任务可被终止或标记为放弃。
3. 验收：停止一个正在 `time.sleep(120)` 的子 Agent，10 秒内 run/tool 全部终态。

### Phase 5：历史展示名

1. `buildConversationHistory()` 不再把 `mainAgentDisplayName` 固定为 null。
2. 从 `mainAgentKey` + Agent catalog / profile 派生 displayName；
   catalog 未加载时保留 key，加载后补名。
3. 统一普通会话与 cluster 会话的顶栏展示。

### Phase 6：文档同步

代码完成后同步更新：

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/session-trace-merge-contract.md`
- `docs/reference/test-suite-map.md`
- 本计划状态改为 `implemented`，补验证记录

运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 6. 测试清单

### 前端单测

```powershell
pnpm --dir ui vitest run src/utils/chat.test.ts src/utils/chat/subagent.test.ts src/utils/chat/agentRuntimeProjector.test.ts src/components/ChatView/subAgentsModel.test.ts src/components/ChatView/SubAgentsPanel.test.tsx src/utils/conversationHistory.test.ts
```

### 后端单测

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\run-junit.sh -Dtest=AgentRunStopApplicationServiceTest,RunCancellerTest,DefaultRunSettlementServiceTest,BackgroundSubAgentCancelledSettlementTest,ActiveAgentRunRegistryTest,BackgroundRunReconcilerTest
```

### 浏览器 E2E

1. 首页新建任务，提交后确认进入运行中会话。
2. 两个并行子 Agent，均调用 `code_execution` 等待 45 秒。
3. 运行中刷新，确认：
   - 每个逻辑 Agent 只有一张卡；
   - 顶部显示“2 运行”；
   - 详情面板显示运行中。
4. 点击停止，确认：
   - 主 run / 子 run 数据库全部终态；
   - 顶部不再显示运行；
   - Agent 卡显示“已停止”，不是“执行失败”；
   - 输入框不再提示“子智能体正在运行”。
5. 完整刷新并重新打开，确认仍只有每个逻辑 Agent 一张卡。
6. 从侧栏打开已完成历史会话，确认顶栏显示“通用助手”。

## 7. 完成定义

- 所有失败测试先红后绿。
- 前端 `vitest` 相关文件通过。
- 后端相关 JUnit 通过。
- E2E 六个场景全部通过。
- 数据库验证：停止后树内 `status=0` 的 run / LLM / tool 行为 0。
- 文档已同步，`check-docs.ps1` 通过。

## 8. 实施与验证记录（2026-12-08）

### 根因修复

- 新建任务提交：ChatView 退场动画改为零时长，草稿目标在提交时快照，
  避免首条消息落到旧会话。
- 停止级联：根 run 的 `USER_STOP` 按会话树结算到全部子 run，子 run 统一
  `STOPPED / PARENT_CANCELLED`，未终态 LLM / tool 行一起关闭。
- 前端停止收口：停止成功后用账本回放水合并发更新主卡、Agent 卡、名册、
  详情与工作区任务；`resolveRunReplayState()` 优先账本状态，避免本地
  `SUCCESS` 覆盖 `STOPPED`。
- 四态语义：子 Agent 增加 `cancelled`，Agent 卡与工具行显示“已停止”；
  通用工具取消状态也投影为 `suspended`，不再落入“执行失败”。
- 历史展示名：从 Agent catalog / profile 派生，历史恢复顶栏保持“通用助手”。

### 自动化验证

- 前端目标测试：10 个文件、328 项全部通过。
- `pnpm exec tsc -b --pretty false`：通过。
- 针对性 ESLint：0 errors。
- 后端 JUnit：`RunCancellerTest`、`DefaultRunSettlementServiceTest`、
  `BackgroundSubAgentCancelledSettlementTest`、`ActiveAgentRunRegistryTest`、
  `BackgroundRunReconcilerTest`、`AgentRunStopApplicationServiceTest`、
  `RunSettlementWatchdogTest` 共 28 项通过。

### 真实 E2E 证据

- 停止场景：run `3135` 根 `STOPPED / USER_STOP`，run `3136/3137`
  子 run `STOPPED / PARENT_CANCELLED`；tool `30309/30310` Agent 与
  `30311/30312` code_execution 全部 `status=4`。
- 停止时已打开子 Agent 详情：250ms 内主卡显示 `STOPPED`，详情显示
  “已停止 2 分 57 秒”，Bash 行显示“已停止”，停止按钮消失。
- 完成场景：run `3138` 根 `SUCCESS`，run `3139/3140` 子 run `SUCCESS`；
  tool `30313/30314` Agent 与 `30315/30316` code_execution 全部成功。
- 完整刷新并重新打开历史会话：每个逻辑 Agent 只有一张卡，两个详情均为
  `Completed`，名册为 `2 个智能体`，顶栏为“通用助手”，无停止按钮。

