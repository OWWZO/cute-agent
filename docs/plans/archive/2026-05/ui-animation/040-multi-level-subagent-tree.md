# 040 — 多层级子 Agent 多叉树：递归派发、静默回传、内联降级与虚拟线程

> 2026-12-22 王确认免验收，直接归档。

> **状态：核心链路已实现并通过代码级回归；端到端人工验收尚未执行**
>
> 目标：允许主 Agent、子 Agent、孙 Agent 继续向下派发，形成受硬上限约束的多叉树；
> 子树完全静默前绝不向父 Agent 回传；前台调用在父线程同步收口，后台调用进入
> `WAITING` 并释放线程；任务池或并发闸门拒绝时，由提交任务的当前线程原地执行。
>
> 虚拟线程基础改造、多层级树、前台 drain、后台 WAITING、Inbox 唤醒、树配额与
> 持久化回传已落地；编译、定向测试和 domain 全量测试已完成，仅剩端到端人工验收。
> 所有数量、状态和边界命名都是首版固定值，不额外引入配置项。

---

## 1. 目标与结论

### 1.1 要解决的问题

1. 根 Agent 派发子 Agent，子 Agent 继续派发孙 Agent，直到达到深度上限。
2. 每一级都只在“自己名下没有运行中的后台任务、后台子 Agent、未消费结果”时，
   才把最终结果交给上一级。
3. 前台子 Agent 阻塞父 Agent 的 `Agent` 工具调用，直到整棵子树静默。
4. 后台子 Agent 不靠线程等结果；进入 `WAITING` 后释放线程，由后台任务完成通知唤醒。
5. 线程池、全局并发闸门或本树名额不足时，不能互相等待成环。
6. 所有高 I/O 后台执行改走虚拟线程；平台线程只保留给定时调度等不适合虚拟线程的场景。

### 1.2 核心结论

- **不是只改线程池拒绝策略。** 当前前台派发本身就在调用线程执行，不会新开线程；
  真正需要改的是并发闸门不可重入、后台执行器固定平台线程、Runner 过早返回
  `COMPLETED`，以及唤醒链路拒绝子会话。
- **前台递归的防死锁办法是“复用当前执行权，不再抢第二把锁”。**
  父线程已经进入子树时，子 Agent 再派发时直接沿同一线程继续；
  `SubAgentConcurrencyGate` 必须支持同线程重入。
- **后台递归的防死锁办法是“逻辑任务存活，但线程可释放”。**
  后台子 Agent 有未完成后台工作时进入 `WAITING`，不结束任务、不通知父 Agent；
  后台任务或消息到达后，复用同一逻辑任务唤醒新一轮执行。
- **上游只能收到最后一条静默终答。**
  中间轮最终回复只进入子会话历史，不能作为父 Agent 的 `Agent` 工具结果。
- **不新建 logical run 注册表。**
  用现有 `RuntimeBackgroundTask` 承载跨轮逻辑任务身份，补齐父回传目标和树元数据；
  每个实际 Agent turn 仍使用现有 Execution Ledger 的正常 run 记录。

---

## 2. 首版硬约束

以下值在首版固定，不新增 YAML 开关：

| 约束 | 首版值 | 语义 |
|---|---:|---|
| 最大委派深度 | 3 层边 | 主 `depth=0`，子 `1`，孙 `2`，曾孙 `3`；`depth=3` 不能再派发 |
| 单树累计子 Agent | 20 | 按不同的 `agentId` 计数，完成后不回收；复活同一 `agentId` 不重复计数 |
| 单树同时存活 | 8 | `RUNNING` 与 `WAITING` 都算存活；终止后释放存活名额 |
| 单 Agent 直接子节点 | 5 | 按不同的直接子 `agentId` 计数，孙 Agent 不占父级的直接名额 |
| 根 Agent 派发权限 | 允许 | 保持现状 |
| 子 / 孙派发权限 | 允许 | 首版全开，但受上述硬上限约束 |
| 前台超时 | 不设子 Agent 专属上限 | `Agent` 工具按长任务处理，不套用工具批次 5400 秒；仍受用户 stop、父 run cancel 和单次 LLM/工具自身超时约束 |
| 后台逻辑任务总超时 | 不设总时长上限 | 不按 2 小时终止；仍受用户 stop、父 run cancel 和后台收尾轮数约束 |
| 后台收尾轮数 | 5 | 初始轮之后，因后台结果/消息触发的新回合最多 5 次 |
| dataAgent | 不挂派发工具 | 保持现有问数专用边界 |

超过深度、累计数量、直接子节点或存活数量时，必须在任何子会话/任务副作用之前
**硬失败**，向模型返回明确原因，不能静默降级成“忽略这次派发”。

---

## 3. 不可破坏的语义

### 3.1 静默完成条件

一条子 Agent 最终回复只有在下面四项同时成立时，才能作为父 Agent 的结果：

```text
当前 Agent 名下没有 running 的后台任务
+ 当前 Agent 名下没有 running/WAITING 的后台子 Agent
+ 当前 Agent 名下没有已终态但尚未注入上下文的 result
+ 当前最终回复是在最后一次结果注入之后生成的
```

只检查 `running == 0` 不够。后台任务可能在“模型生成最终回复之后、完成检查之前”完成；
如果此时直接回传，父 Agent 会拿到不包含最新结果的旧 summary。

实现上需要一次最终的原子检查：

1. 当前 turn 产生候选最终回复。
2. 进入该逻辑任务的收尾检查临界区。
3. 重新枚举本 Agent 名下的运行任务、未消费通知和当前回复序号。
4. 静默：只允许一次 `RUNNING -> COMPLETED` 转换并回传。
5. 不静默：只允许一次 `RUNNING -> WAITING` 转换；结束本轮线程，不回传。

后台任务完成和子 Agent 收尾必须使用同一协调边界，避免“检查时静默、回传后结果才到”的
窗口；不能仅靠两次无同步的 `listRunning()`。

### 3.2 前台与后台的区别

| 场景 | 线程行为 | 父 Agent 感知 | 最终结果 |
|---|---|---|---|
| `run_in_background=false` | 在父工具线程内同步递归，直到子树静默 | `Agent` 工具调用一直未完成 | 直接作为工具结果返回；不受子 Agent 专属超时限制 |
| `run_in_background=true` | 逻辑任务持续存在，线程可在 WAITING 释放 | 立即拿到 `agentId`，结果由 Inbox 通知回传 | 只在静默终态通知一次 |

前台子 Agent 自己可以后台派发孙 Agent；它必须在当前线程上等这些孙 Agent 和后台任务也静默，
不能提前返回。这里的 `Agent` 工具是长任务，不能因为父工具批次 5400 秒到期就把它当成
子 Agent 超时；只有用户 stop、父 run cancel 或内部单次 LLM/工具自身失败才能结束它。

### 3.3 `WAITING` 不是终态

- `RuntimeBackgroundTask.status` 继续是 `running`。
- 额外显示 `phase=waiting_background`。
- `TaskOutput` 仍返回 `running`，前端显示“等待后台任务”。
- 父 Agent 不收到完成通知。
- 子会话可显示中间最终回复，但不会写到父 Agent 的工具结果里。

### 3.4 只回传一次

同一个逻辑任务从首次 spawn 到最终静默，只允许：

- 一次 `COMPLETED`，或
- 一次 `FAILED`，或
- 一次 `STOPPED`，或
- 一次 `LOST`。

后续唤醒不得再向父 Agent 追加第二条“完成”通知。

---

## 4. Kimi Code 的参照结论

参照 `D:\kimicode\kimi-code-main`：

- `packages/agent-core/src/session/subagent-host.ts`
  - 每个子 Agent 有稳定的 `agentId` 和 `parentAgentId`。
  - 前台完成不是“一轮 turn 返回就结束”，而是
    `waitForChildCompletion -> drainChildBackgroundTasks`。
  - 它会循环等待子 Agent 的后台 Bash、后台嵌套 Agent，并处理在等待期间新触发的回合。
  - 取消时递归取消前台子树；后台任务不在同一条前台取消链里。
- `packages/agent-core/src/agent/background/index.ts`
  - 后台 Agent 结果通过后台任务记录和通知桥回传，不靠创建者线程持有结果。

本项目采用它的两个正确点：

1. 前台子 Agent 做 drain，而不是 turn 结束后立即回传。
2. 后台子 Agent 有稳定父身份和可唤醒的任务记录。

不照抄它的缺口：

- Kimi v2 的后台取消没有完整递归覆盖；本项目所有子 Agent 终止（前台、后台、WAITING）
  都必须递归取消整棵子树。

本项目与 Kimi 的差异：

- Kimi 主要用进程内 `activeChildren`；本项目必须把父回传目标持久化到
  `RuntimeBackgroundTask`，否则后台线程结束后目标丢失。
- Kimi 前台主要阻塞 drain；本项目后台额外使用 `WAITING + Inbox Wake`，让线程在等待时释放。

---

## 5. 当前实现差距

| 位置 | 现状 | 必须改成 |
|---|---|---|
| `SubAgentToolFilter` | 默认 `allowDispatch=false`，并无条件移除 `Agent`、`TaskStop`、`SendMessage` | 非 dataAgent Agent 始终装配三个管理工具；取消对它们的无条件移除 |
| `AgentToolCollectionFactory` | 只在主 Agent 装配 `Agent`；直聊子会话再次过滤时也会删除 | 根、子、孙、直聊子会话统一装配派发与管理能力 |
| `SubAgentRunner` | `agent.run(prompt)` 返回后立即构造 `COMPLETED` 并结束 child ledger run | 加入 turn 结果、drain、WAITING 和静默判定，不能直接回传 |
| `SubAgentRunner` 的 ActiveRun | 只有 `isolatedChildPrinter != null` 才登记子 run；生产配置关闭隔离子会话流 | 每个子 Agent turn 都登记 ActiveRun，不能把生命周期绑在 SSE 隔离开关上 |
| `ToolExecutionPipeline` | `Agent` 工具先提交 task 池；池满时直接返回失败 | `Agent` 工具提交被拒绝时由当前 ReAct 线程原地执行 |
| `SubAgentConcurrencyGate` | 普通非重入 `Semaphore` | 同线程重入；拒绝/超时可降级为当前线程原地执行 |
| `BackgroundSubAgentExecutor` | 已改为虚拟线程 thread-per-task；固定 16 平台线程路径已消失 | 保留准入、取消、异常结算和 Future 语义 |
| `BackgroundSubAgentExecutor` 的父目标 | `parent` / `parentToolUseId` 只在线程闭包里 | 持久化到任务行，线程释放后仍能回传 |
| `RuntimeBackgroundTask` | 没有父会话、父 tool call、根会话、深度、phase、execution mode | 补齐跨轮逻辑任务和树控所需字段 |
| `RuntimeBackgroundTaskRegistry` | 父子共享同一 registry，`listRunning()` 没有创建者过滤 | 增加 `ownerAgentId`，子 Agent 只能等待自己创建的后台任务 |
| `RuntimeBackgroundTaskRegistry` hydrate | 加载到 running 行就自动标 `lost` | 只有启动对账可以标 lost，运行中的 registry 不能误杀活任务 |
| `BackgroundTaskAutoContinuationApplicationService` | 明确拒绝 `SessionKind.SUBAGENT` | 允许有活跃逻辑任务的子会话被通知唤醒 |
| `SendMessageTool` | WAITING 时任务仍 running，但邮箱可能已关闭，可能只返回“稍后重试” | WAITING 使用持久 Session Inbox 入队并触发唤醒 |
| `TaskStopTool` | 只停止指定任务，不递归；子 Agent 没有该工具 | 向下递归取消并限制只能操作自己的后代 |
| `SubAgentContextFactory` | 有直接父 `parentToolUseId`，没有树深度/根会话上下文 | 增加深度、根会话、当前 Agent 身份并透传到子上下文 |
| `SubAgentToolFilter` 直聊路径 | `filter(... false)` 会移除派发和管理工具 | 直聊子会话也遵守“所有非 dataAgent 都能派发和管理下级” |
| `BoundedVirtualThreadExecutor` | `tryAcquire` 满即拒绝；虚拟线程分支忽略 `rejectPolicy` | 不对它静默依赖 YAML；Agent 工具提交边界和后台执行器边界都要显式内联降级 |
| `ConversationSessionAuthorizationService` / `GptQueryApplicationService` | 子会话直聊是普通 run，不知道活跃逻辑任务 | 有活跃逻辑任务时归入同一 mailbox；没有时不回传父 Agent |
| `PrepareAgentContextAssembly` | 普通 run 不构造子 Agent 身份，也不应用子 Agent 定义 | 直聊/Wake 时 hydrate `subAgentId`、父 task、定义和工具裁剪状态 |

---

## 6. 目标数据模型

### 6.1 不新增 logical run 注册表

`logicalRunId` 直接使用 `RuntimeBackgroundTask.id`。它表示一次跨 turn 的子 Agent 逻辑任务。

每个 turn 仍然是现有 Execution Ledger 的一条正常 child run，不把多个 turn 硬塞进同一个
`ai_agent_dialogue_run`。这样可以：

- 保留现有历史回放和 run 计数；
- 每轮重新加载 working memory；
- 用同一个任务行协调父回传、WAITING、取消和收尾轮数。

### 6.2 `RuntimeBackgroundTask` 新增字段

| 字段 | 用途 |
|---|---|
| `parentSessionId` | 收到最终回传通知的父 Agent 会话，必须是直接父会话 |
| `parentRequestId` | 发起当前派发/续跑的父 run，用于日志和唤醒判活 |
| `parentToolUseId` | 父 Agent 的 `Agent` / `SendMessage` 工具调用 ID，用于账本结算 |
| `parentAgentId` | 直接父 Agent 的稳定 ID；根 Agent 可用其 sessionId 作身份 |
| `ownerAgentId` | 创建这条后台任务的当前 Agent；终态判断只能等待自己创建的任务 |
| `rootSessionId` | 整棵树的根会话 ID，用于累计/存活/深度统计 |
| `delegationDepth` | 新 Agent 的深度，根 `0`，子 `1` |
| `phase` | `running` 或 `waiting_background`；不新增任务终态 |
| `executionMode` | `inline` 或 `pool` |
| `closingTurnCount` | 后台 WAITING 后被后台结果/消息唤醒的收尾轮数 |

`agentId` 继续作为模型可见句柄；`RuntimeBackgroundTask.id` 不暴露给模型。

### 6.3 配额按稳定身份计数

- 单树累计：`count(distinct agentId) where rootSessionId = ?`
- 单树存活：`count(distinct agentId) where rootSessionId = ? and status = running`
- 直接子节点：`count(distinct agentId) where parentSessionId = ?`

因此：

- 首次 spawn 才增加累计和直接子节点计数；
- `SendMessage` 复活同一个 `agentId` 不重复消耗累计名额和深度；
- `COMPLETED` 后的 `SendMessage` 新建 logical task，但沿用同一个 `agentId`；
- 没有活跃逻辑任务的子会话直聊，以该子会话作为新的本地树根；
- WAITING 仍计入存活；
- `completed/failed/stopped/lost` 释放存活，但不减少累计。

### 6.4 数据库迁移

新增 migration，扩展现有 `ai_agent_background_task`：

- `parent_session_id`
- `parent_request_id`
- `parent_tool_use_id`
- `parent_agent_id`
- `owner_agent_id`
- `root_session_id`
- `delegation_depth`
- `phase`
- `execution_mode`
- `closing_turn_count`

建议索引：

- `(root_session_id, status, agent_id)`
- `(parent_session_id, agent_id)`
- `(owner_agent_id, status)`
- `(child_session_id, status)`

存量行回填：

- `parent_session_id = session_id`
- `parent_agent_id = session_id`（仅 local_agent，旧行无法还原更深父身份）
- `owner_agent_id = session_id`（旧行的直接创建者按根会话处理）
- `root_session_id = session_id`
- `delegation_depth = 1`（仅 local_agent）
- `phase = running`（仅 status=running）
- `execution_mode = 'pool'`（仅 local_agent）

同步修改：

- `TasklistPersistencePort`
- `MyBatisTasklistPersistence`
- `BackgroundTaskPO`
- `background_task_mapper.xml`
- `schema.sql` 参考快照

---

## 7. 上下文与工具身份

### 7.1 `AgentContext` 新增树字段

至少增加：

- `rootSessionId`
- `delegationDepth`
- `parentAgentId`（当前 Agent 的直接父，根为空）
- `logicalRunId`（当前 Agent 所属逻辑任务；根为空）
- `toolScopeApplied`（工具池是否已按子 Agent 定义裁剪；直聊和父派发必须区分）

`SubAgentContextFactory.create` 从父上下文推导：

```text
child.rootSessionId = parent.rootSessionId（根为自身 sessionId）
child.delegationDepth = parent.delegationDepth + 1
child.parentAgentId = parent.subAgentId，根场景为 parent.sessionId
child.logicalRunId = 本次派发的 RuntimeBackgroundTask.id
child.toolScopeApplied = false（父派发在 SubAgentRunner 内完成裁剪后再置 true）
```

### 7.2 工具装配

- `Agent`、`TaskStop`、`SendMessage` 不进入 `allowedTools` 白名单，也不再由自定义白名单决定是否出现。
- 所有非 dataAgent Agent 在工具池构建尾部统一装配这三个管理工具。
- `SubAgentToolFilter` 不再因 `allowDispatch=false` 删除 `Agent`；
  `allowDispatch` 参数应删除或改成无行为兼容参数，避免留下第二个决策点。
- `TaskStop` / `SendMessage` 也默认装配给所有可派发的非 dataAgent Agent；
  它们不再依赖 `allowedTools` 才出现。
- 三个管理工具都只能操作自己的后代，不能操作父、兄弟或无关任务。
- 直聊子会话走 `SubAgentSessionToolScope` 时也必须得到这三个工具；
  但工具池裁剪和 `subAgentId` 身份必须分开表达，不能因为已是子会话就跳过裁剪。
- dataAgent 继续不装配 `Agent`、`TaskStop`、`SendMessage`。

### 7.3 管理工具的后代校验

新增一个纯领域校验：

```text
调用者自己的 agentId == target.ownerAgentId
或
target.parentSessionId 位于 caller 的向下子树
```

`TaskStop(agent_id)` 和 `SendMessage(to=agentId)` 在执行前校验；失败返回明确的
`not_owned`，不能只按全局 agentId 查。

---

## 8. 线程与调度设计

### 8.1 三类执行资源

不要用一个 `Semaphore` 同时表达所有事情，拆成：

1. **全局执行槽**：真正正在跑 Agent turn 的并发上限，沿用现有 Gate 配置。
2. **树存活名额**：每棵树最多 8 个不同 `agentId` 处于 running/WAITING。
3. **后台执行器线程**：高 I/O 只用虚拟线程；不再是固定 16 个平台线程。

这样 WAITING 释放线程和全局执行槽，但仍占用树的“存活名额”，不会因为线程释放而突破
每树 8 个逻辑任务的上限。

### 8.2 `SubAgentConcurrencyGate` 可重入

- 使用 `ThreadLocal` 记录当前线程持有全局执行槽的数量。
- 外层层级首次进入时获取一个许可。
- 同线程内联派发时只递增计数，**不再获取第二个许可**。
- 只有最外层退出时释放。
- 不同线程仍严格受全局上限约束。

这样：

```text
父线程持有许可
 -> 派发子 A（复用许可）
 -> 子 A 派发孙 B（继续复用许可）
 -> 孙 B 完成
 -> 子 A 完成
 -> 父线程释放许可
```

不会出现“每个父节点都占一把锁、再等子节点拿锁”的环形等待。

### 8.3 拒绝后的内联降级

首版必须在两个边界都做内联降级，不依赖虚拟线程执行器的 `rejectPolicy`：

1. `ToolExecutionPipeline` 提交 `Agent` 工具到 task 池时，如果 task 池立即拒绝，
   由当前 ReAct 线程执行同一个 `AgentDispatchTool`，不能先把失败写回模型。
2. 进入 `SubAgentRunner` 后，如果全局闸门或后台执行器仍拒绝，再在当前线程执行
   同一个 `SubAgentRunner.run`。
3. 内联执行复用当前线程已持有的执行权，不再申请第二许可，也不新开线程。
4. 任务记录 `executionMode=inline`。
5. 内联执行不新增独立超时；不因父工具批次 5400 秒到期而被强行判定为子 Agent 超时。

对 `run_in_background=true` 的极端降级要明确写进 observation：

```text
后台执行资源暂不可用，已在当前线程内联执行；本次调用会等待它完成。
```

这是有意的降级，不是“看起来后台、实际偷偷阻塞”。

### 8.4 后台执行器改虚拟线程（已落地）

`BackgroundSubAgentExecutor`：

- 去掉固定 16 平台线程的 `ThreadPoolExecutor`。
- 改成虚拟线程 per-task executor。
- 准入由“全局执行槽 + 每树存活名额 + 累计/深度限制”负责，不再用 16 个载体线程冒充业务并发上限。
- 保留 shutdown、拒绝、Future 取消、异常结算能力。
- 虚拟线程执行路径必须使用 `try/finally` 释放准入。
- 长 I/O 不占平台线程；同步块应保持短小，避免 Java 21 虚拟线程因 monitor pinning 卡住 carrier。

现有 `BoundedVirtualThreadExecutor` 证明主链路其他高 I/O 执行器已经支持虚拟线程；
后台子 Agent 是遗漏点，不是项目整体没有虚拟线程。

### 8.5 超时与取消

- 子 Agent 任务不设总时长上限：1 小时、2 小时、4 小时都由任务实际执行时间决定。
- 同步 `Agent` 工具按长任务处理，不套用工具批次 5400 秒到期规则；内联降级也不额外造定时器。
- 后台逻辑任务不设 2 小时总超时；WAITING 可以跨越任意多个消息回合。
- 后台收尾轮仍最多 5 次，这不是时间上限，而是防止无限注入/收尾。
- 单次 LLM 请求、单个工具自身、连接客户端仍保留各自超时；它们只约束具体一步，不构成子 Agent 总时长上限。
- 用户 stop、父 run cancel、TaskStop、会话删除仍必须递归取消子树、落终态、通知父 Agent，且只通知一次。

---

## 9. Runner 状态机

### 9.1 首次 spawn

```text
校验父未取消、prompt、工具池、深度、树累计、直接子节点
 -> 原子预留 agentId + 逻辑任务
 -> 落子会话身份
 -> 初始化 child ledger run
 -> 运行第一轮
 -> 持久化 working memory
 -> 静默检查
```

### 9.2 前台

```text
RUNNING
 -> turn 完成但不回传
 -> 等待本 Agent 名下后台任务/后台子 Agent
 -> 把结果注入下一轮上下文
 -> 继续 turn
 -> 直到静默
 -> COMPLETED + 父工具结果
```

前台 drain 循环不能使用“新 run 每轮独立 sleep 轮询”来拖时间。优先复用现有
`RuntimeBackgroundTaskRegistry.awaitUntilTerminal`、Session Inbox 通知和已有
500ms debounce；当前线程持有父工具调用，本来就可以阻塞等待。
等待和静默检查必须先按 `ownerAgentId` 过滤，只消费当前 Agent 自己创建的任务；
父子共享 registry 不等于共享“名下任务”。

### 9.3 后台

```text
RUNNING
 -> turn 完成
 -> 有未完成后台工作
 -> phase=waiting_background，不通知父 Agent，不上报 stream settle
 -> 结束当前线程
 -> 后台结果/消息进入 Session Inbox
 -> Inbox 唤醒同一 childSessionId 的逻辑任务
 -> 新一轮 turn
 -> 静默检查
 -> COMPLETED + 只通知父 Agent 一次
```

每一轮都被视为同一个逻辑任务的 turn，但 ledger 仍记录该轮正常的 child run。
WAITING 不启动总时长计时器，只有用户 stop、父 run cancel、TaskStop 或会话删除能提前终止。

### 9.4 终答正确性

- 候选最终回复先保存为“本轮候选”，不能立即写父任务 output。
- 静默检查通过后，才把候选赋值为 `RuntimeBackgroundTask.output`。
- WAITING 轮的候选只保留在子会话自己的 ledger/时间线。
- 父 Agent 的 `Agent` 工具 observation 只读取逻辑任务最终 `output`。

---

## 10. 回传与唤醒

### 10.1 父回传身份

后台 executor 创建任务时必须写入：

- 直接父 session
- 直接父 request
- 直接父 `Agent` tool call ID
- 父 agentId
- 当前任务的 owner agentId
- 根 session
- 深度
- execution mode

线程退出后，靠任务行而不是线程闭包恢复回传目标。

### 10.2 回传方式

子逻辑任务静默完成时：

1. `RuntimeBackgroundTaskRegistry.complete(taskId, finalResult)`。
2. 用任务行中的父目标 `parentSessionId` 写 Session Inbox `BACKGROUND_NOTIFICATION`。
3. 用 `TaskNotification.from(task, parentToolUseId)` 生成模型可见通知。
4. `BackgroundTaskWakePort` 判断父会话是否空闲；空闲则 500ms 合并后 wake。
5. 父 Agent 下一轮通过 `<task-notification>` 获得最终结果。

失败、lost 同样回传；用户 `TaskStop` 不产生完成唤醒。这里没有子 Agent 总超时终态。

### 10.3 `WAITING` 状态下的消息

- `SendMessage` 检测到目标任务 `phase=waiting_background` 时，不再尝试写已关闭的内存 mailbox。
- 消息写入 Session Inbox，触发同一逻辑任务唤醒。
- 用户从子会话直接发消息：
  - 有活跃逻辑任务：进入同一个 Inbox/mailbox，唤醒同一逻辑任务；
  - 没有活跃逻辑任务：作为子会话本地普通 run，不回传父 Agent；如果它再派发子孙，
    以该子会话作为新的本地树根，`parentSessionId` 只保留审计关系。
- 用户消息和后台结果可以在一次 wake 的同一轮中被 drain。
- `TaskStop` 例外：只取消，不入待唤醒队列。
- 有活跃逻辑任务的子会话 Wake 必须进入 `SubAgentRunner` continuation 入口，不能直接走
  普通根会话 run；否则会丢失原 system prompt、父 task 和回传目标。

### 10.4 多子结果合并

同一子 Agent 名下多个后台任务/子 Agent在 debounce 窗口内完成时：

- 结果按 Inbox 顺序注入；
- 一次 turn 可以消费多条通知；
- 最终静默检查按“消费完所有可投递通知”为标准；
- 不要求为每条通知单独开一轮。

---

## 11. 取消、重启与生命周期收口

### 11.1 递归取消

- 父 run `/stop`：递归取消所有前台和后台后代。
- `TaskStop`：递归取消目标 Agent 及其全部后代。
- 取消先置取消令牌，再清 Inbox 中该任务尚未投递的通知，避免取消后仍被后台结果唤醒。
- WAITING 任务没有线程，也必须通过任务级取消令牌和 Inbox 清理收敛到 `STOPPED`。
- 前台子 Agent 的取消覆盖 drain。
- 后台子 Agent 的取消覆盖 WAITING 和收尾轮。

### 11.2 会话生命周期

- SSE 断开：继续运行。
- 会话归档：继续运行。
- 会话删除：递归取消整棵树。
- 进程重启：所有 running/WAITING 逻辑任务收敛为 `lost`，给父会话补一条 lost 通知；
  不自动复活。

---

## 12. Ledger、SSE 与 UI

### 12.1 Ledger

- 前台：父 `Agent` 工具行保持 running，直到子树静默后一次写成功/失败。
- 后台：沿用现有 provisional ACK，进入 WAITING 时不结算；最终静默才结算父工具行。
- 子 Agent 每轮有正常 child run；根因需按 requestId/runId 关联。
- 中间最终回复只存在于 child session 历史，不覆盖父工具行 observation。

### 12.2 SSE

- WAITING 不发 `subagent_end` / `stream_settle`；父卡片保持运行态。
- 关闭本轮子会话观察流可以发生，但父工具任务仍未完成。
- 可增加只用于 UI 的 `subagent_waiting` 帧；不改变现有 payload volume 和内容事实源。
- 只有最终 completed/failed/stopped/lost 才发一次 `subagent_end`。

### 12.3 UI/API

- `TaskOutput` 在 WAITING 时返回 `status=running`、`phase=waiting_background`。
- `BackgroundAgentsPanel` 显示“运行中”或“等待后台任务”，不显示为完成。
- 卡片可展示 `execution_mode=inline|pool`，便于定位降级。
- 树形层级只读取已持久化的 parent/root 关系；不靠前端线程快照推断。

---

## 13. 分阶段实施

### Phase 0 — 合同与测试骨架

任务：

- 增加 `SubAgentTreeLimits` 常量：20 / 8 / 5 / 3。
- 增加树身份 contracts：root、parent、owner、depth、logicalRunId、phase、executionMode、toolScopeApplied。
- 先把静默条件写成纯函数：
  `canReportToParent(runningOwned, unconsumedOwned, lastInjectionSeq, finalReplySeq)`。
- 为前台、后台、WAITING、cursor/turn 逻辑写失败测试骨架。

验证：

- 纯单元测试覆盖 16 种静默/非静默组合。
- 所有硬上限在无副作用时拒绝。

### Phase 1 — 数据模型与持久化

任务：

- 扩展 `RuntimeBackgroundTask`、`RuntimeBackgroundTaskRegistry`。
- 新增 migration、PO、mapper、persistence port。
- hydrate 时兼容旧行：缺失 root/parent/owner 时按旧语义退化，但不能把运行中的行自动标 lost。
- 增加按 `rootSessionId`、`parentSessionId`、`ownerAgentId`、`childSessionId` 查询。
- 增加“按 childSessionId 找活跃 logical task”的查询，供直聊绑定原父目标和原 registry。
- 不创建第二张 logical run 表，继续复用 `ai_agent_background_task`。

验证：

- migration 可在旧库幂等执行。
- 旧 running 行重启后仍是 lost，不误当 WAITING。
- 新字段完整 round-trip。
- 同一 agentId 的 resume 不重复计数。

### Phase 2 — 树配额与上下文身份

任务：

- `AgentContext` 增加 root/depth/parent/owner/logicalRunId/toolScopeApplied。
- `SubAgentContextFactory` 推导并透传。
- 没有活跃逻辑任务的直聊以自身 session 为 root；有活跃任务时沿用原 root。
- 新增原子 `SubAgentTreeQuota`。
- 在创建子会话/任务前完成预留。
- 失败返回具体限制原因。

验证：

- 深度 0→3 成功，3→4 失败。
- 第 5 个直接子允许，第 6 个失败。
- 单树第 20 个不同 agentId 允许，第 21 个失败。
- 8 个存活后第 9 个失败；一个终止后恢复。
- SendMessage 复活不占新累计名额。
- 直聊已完成子会话并派发子孙时，使用新的本地树根。

### Phase 3 — 工具权限

任务：

- `SubAgentToolFilter`、`AgentToolCollectionFactory` 调整。
- `Agent`、`TaskStop`、`SendMessage` 默认装配且不受 allowedTools 控制。
- `TaskStop` / `SendMessage` 取消无条件删除。
- 增加后代 ownership 校验。
- 直聊子会话 `SubAgentSessionToolScope` 不再移除 `Agent` / `TaskStop` / `SendMessage`。
- dataAgent 保持排除。

验证：

- 根、子、孙、直聊子会话都能看到 `Agent`、`TaskStop`、`SendMessage`。
- 子 Agent 不能停止父/兄弟/无关任务。
- 自定义 `allowedTools/disallowedTools` 不能删除三个管理工具。
- dataAgent 仍只有问数入口。

### Phase 4 — 前台同步递归

任务：

- `SubAgentConcurrencyGate` 改可重入。
- `ToolExecutionPipeline` 对 `Agent` 工具提交被拒绝时立即 CallerRuns。
- `SubAgentRunner` 前台路径增加 drain 循环和最终静默检查。
- 子 Agent 的后台结果注入下一轮；最终输出只取静默轮。
- 前台每轮持久化 working memory。
- 每个 child turn 都登记 ActiveRun，不再依赖隔离子会话流。
- 父工具调用维持 pending。
- `subagent_end` 只在真正终态发。

验证：

- 父→子→孙三级前台派发不阻塞死。
- 子 Agent 派发后台孙 Agent 时，前台子 Agent 等都完成才返回。
- 父线程不申请第二许可。
- 计划/预算/用户 stop/父 cancel 能正常打断，长任务不因父工具批次 5400 秒被误杀。

### Phase 5 — 后台 WAITING 与虚拟线程

任务：

- `BackgroundSubAgentExecutor` 改虚拟线程执行。
- 后台 turn 结束后执行静默检查。
- 非静默进入 WAITING，不 complete、不 notify。
- `TaskOutput`/SSE/UI 能识别 phase。
- 不增加子 Agent 总超时；只保留 5 次收尾轮。
- task 池或执行器拒绝时按 §8.3 立即内联降级。

验证：

- 后台子 Agent 有后台孙 Agent时返回 ACK，但线程进入 WAITING 后释放。
- 后台孙 Agent完成后，子 Agent唤醒新一轮并最终只回传一次。
- 旧 summary 不会被回传。
- 后台执行器线程名为虚拟线程，未再固定 16 平台线程。
- WAITING 8 个后第 9 个拒绝；终止一个后恢复。
- WAITING 跨小时不因 2 小时定时器被置 lost。

### Phase 6 — Inbox、唤醒与取消

任务：

- `BackgroundTaskAutoContinuationApplicationService` 允许有活跃逻辑任务的 SUBAGENT。
- WAITING 的 SendMessage/用户直聊走 Session Inbox 并触发 wake。
- 有活跃逻辑任务时 Wake 进入 `SubAgentRunner` continuation，不另起普通根 run。
- 无活跃逻辑任务时直聊保持本地普通 run，并以子会话作为新树根。
- `TaskStop` 递归取消子树，取消通知不入唤醒队列。
- 父 stop、会话删除、归档、SSE 断开的生命周期对齐。
- 重启 lost 收敛和父通知。

验证：

- WAITING 收到用户直聊/ SendMessage 能唤醒同一逻辑任务。
- TaskStop 后没有任何 turn/通知。
- 父 stop 取消整棵前台和后台树。
- 重启只补 lost，不自动恢复。

### Phase 7 — 回传持久化与账本结算

任务：

- 后台任务完成时从任务行读取父 target，而不是依赖线程闭包。
- 父工具行只在静默终态结算一次。
- 中间候选 summary 不覆盖父 observation。
- WAITING 到 COMPLETED 幂等。
- 失败/lost 走统一终态回传；不引入子 Agent 总超时终态。

验证：

- 模拟 executor 线程退出后完成 WAITING 任务，父 notification 仍包含正确 toolUseId。
- 重复完成回调不产生第二条通知。
- ACK 行在 WAITING 期间保持 running，最终才终态。

### Phase 8 — 全链路回归与文档

任务：

- 增加集成测试：后台子 Agent → 后台孙 Agent → 结果回传 → 父 Agent 继续。
- 增加并发竞态测试：最终回复与子结果完成同时发生。
- 更新 CLAUDE/计划说明，明确默认虚拟线程、platform 兼容分支和 QqBot 阻塞连接迁移；
  定时调度器仍保留平台线程。
- 检查所有新增状态在历史回放、刷新和 TaskOutput 中一致。

验证：

- Java 域层测试全绿。
- app 层 wake/settlement 测试全绿。
- UI 相关测试与类型检查通过。

---

## 14. 测试矩阵

### 14.1 单元测试

| 用例 | 断言 |
|---|---|
| 同线程嵌套 Gate | 只获取 1 个许可，不等待 |
| 跨线程 Gate | 仍受全局上限约束 |
| inline fallback | 不新开线程、不申请第二许可、任务可结算 |
| 深度限制 | depth=3 再派发失败，无子会话、无任务行 |
| 累计限制 | 第 21 个不同 agentId 失败 |
| 直接子限制 | 第 6 个直接子失败，孙不占父名额 |
| 存活限制 | 第 9 个 running/WAITING 失败 |
| 静默纯函数 | running=0 但 unconsumed>0 时不可回传 |
| reply-after-injection | 注入后的最终回复才可回传 |
| TaskStop ownership | 不能停兄弟/父/无关任务 |
| 非 owner 任务 | 子 Agent 不得等待/结算其他 Agent 创建的任务 |
| 长任务 | 超过 5400 秒的同步 Agent 调用不会被工具批次误杀 |
| completed 后再 SendMessage | 新建 logical task，但沿用同一 agentId，不重复计树名额 |
| 直聊无活跃任务后派发 | 以子会话作为新树根 |

### 14.2 并发测试

1. 子 Agent 最终回复生成后、静默检查前，后台孙 Agent 完成。
   - 必须进入 WAITING，不能回传旧 summary。
2. 静默检查和后台完成同时发生。
   - 通过统一收尾边界只能产生一个终态。
3. 两个 SendMessage 同时到达 WAITING 子 Agent。
   - 两条消息都不丢，只唤醒一次或按 Inbox 顺序安全唤醒。
4. TaskStop 与后台完成同时发生。
   - 只收敛 STOPPED，不发 completed 通知。
5. Session Inbox offer 与 wake 同时发生。
   - 通知先落库，再做 wake 判断。
6. 同线程父子连续 inline。
   - Gate 计数归零，无许可泄漏。

### 14.3 集成/e2e

1. 主 → 子（前台）→ 孙（后台）→ 孙完成 → 子 drain → 父收到最终结果。
2. 主 → 子（后台）→ 孙（后台）→ 子 WAITING → 孙完成 → 子唤醒 → 父收到一次通知。
3. 用户直聊 WAITING 子会话：消息并入同一逻辑任务，最终父收到包含该消息影响的 summary。
4. 用户直聊已完成子会话：只产生子会话本地 run，不通知父。
5. 刷新页面/断线重连时，所有 running/WAITING 状态和树关系保持一致。
6. 重启后运行中/WAITING 收敛为 lost，父收到 lost 通知，不自动复活。

### 14.4 验证命令

优先跑窄范围：

```powershell
mvn -pl Cute-agent-domain -am -DskipTests=false -Dtest=SubAgentConcurrencyHardeningTest test
mvn -pl Cute-agent-domain -am -DskipTests=false -Dtest=SubAgentRunnerLifecycleTest test
mvn -pl Cute-agent-app -DskipTests=false -Dtest=BackgroundTaskAutoContinuationSettlementTest test
mvn -pl Cute-agent-app -DskipTests=false -Dtest=AgentToolCollectionFactoryTest test
```

阶段完成后：

```powershell
mvn -pl Cute-agent-domain -am -DskipTests=false test
mvn -pl Cute-agent-app -DskipTests=false test
cd ui; pnpm exec tsc -b; pnpm exec vitest run
```

若全量测试有既有基线失败，必须另取干净 worktree 复跑确认，不能把基线失败归因于本计划。

---

## 15. 验收标准

首版完成必须同时满足：

- 根、子、孙都可使用 `Agent`、`TaskStop`、`SendMessage` 和 `run_in_background=true`。
- 前台三级递归不死锁，父 `Agent` 调用直到整棵前台子树静默才返回。
- 子 Agent 不设总时长上限；长任务不因父工具批次 5400 秒被误杀。
- 后台子 Agent 有未完成工作时进入 WAITING，线程可释放，父 Agent 不提前收到结果。
- 只有最后一条静默最终回复回传，且每个逻辑任务只回传一次。
- `TaskStop` 和父 run stop 能递归取消前台、后台、WAITING 子树，取消后无唤醒。
- 单树 20、存活 8、直接子 5、深度 3 的硬限制可验证。
- 所有高 I/O 后台子 Agent 执行使用虚拟线程；固定 16 平台线程路径消失。
- 旧任务行可兼容 hydrate；重启 lost 语义不回退。
- 原 task 的 WAITING 恢复复用同一 logical task；已 COMPLETED 后的 SendMessage 新建 logical task。
- 直聊已完成子会话时形成新的本地树根，不继续消耗旧树累计名额。
- 单实例部署下的树配额强一致；多实例部署必须显式关闭或改造为数据库级配额。
- 相关 Java 单测、并发测试、app 集成测试和 UI 类型检查通过。

---

## 16. 风险与仍需对齐的实现细节

### 16.1 高风险点

1. **最终回复竞态**：必须把后台完成与静默检查放在同一个协调边界，不能只依赖两次查询。
2. **后台线程退出后的父目标**：不能继续依赖 `BackgroundSubAgentExecutor` 的线程闭包。
3. **虚拟线程 pinning**：Java 21 中长 `synchronized` 块可能 pin carrier；任务收尾与 registry
   锁要短，必要时用 `ReentrantLock`。
4. **父工具行悬挂**：前台 drain 和后台 WAITING 都可能让父 `Agent` 行长时间 running；
   SSE/刷新/TaskOutput 必须能解释长时间 running；只能由 stop/cancel 或最终静默收敛，
   不能偷偷加回 2 小时总超时。
5. **直聊归属**：同样一个 `childSessionId`，有活跃逻辑任务和无活跃逻辑任务必须走不同语义。
6. **多 JVM**：首版按单实例强一致；多实例必须在启动时显式拒绝或改用数据库级配额，不能假装内存原子足够。
7. **旧数据**：存量 `background_task` 行缺少父/根字段，backfill 后不能误把历史子 Agent 当成新树。

### 16.2 已确认决策

1. **深度**：按 3 条边，主 `0`、子 `1`、孙 `2`、曾孙 `3`；`depth=3` 不能再派发。
2. **dataAgent**：保持问数专用，不装配 `Agent`、`TaskStop`、`SendMessage`。
3. **管理工具**：所有非 dataAgent Agent 默认装配 `Agent`、`TaskStop`、`SendMessage`；
   三个工具都只允许操作自己的后代。
4. **内联降级**：`ToolExecutionPipeline` 的 task 池拒绝和 `SubAgentRunner` 的闸门/执行器拒绝
   都由当前线程立即执行，不再等待第二个许可；`run_in_background=true` 也接受显式退化为同步。
5. **WAITING 唤醒**：有活跃逻辑任务时进入同一 `SubAgentRunner` continuation；直聊没有活跃任务时
   才走本地普通 run。每个 child turn 都登记 ActiveRun，不依赖 SSE 隔离开关。
6. **逻辑任务**：WAITING 复用同一个 task；COMPLETED 后的 SendMessage 新建 task，但沿用
   `agentId`，不重复消耗树累计名额。
7. **直聊建树**：没有活跃逻辑任务的直聊以子会话自身为新的本地树根，保留 `parentSessionId`
   只作审计关系。
8. **超时**：不设子 Agent 总时长上限，也不同时保留 2 小时或 5400 秒硬终止；只保留单次
   LLM/工具自身超时、用户 stop、父 cancel、TaskStop 和 5 次收尾轮约束。
9. **虚拟线程**：默认配置切换为 virtual，保留 platform 分支作为显式回滚；定时调度器仍用平台线程，
   QqBot 等实际阻塞连接移到虚拟线程。
10. **detached**：首版不提供，删除相关字段和语义。
11. **多 JVM**：首版按单实例强一致；多实例必须显式拒绝或实现数据库级配额。

---

## 17. 实施边界

本计划落地时：

- 不修改 Execution Ledger 作为内容事实源的地位。
- 不新增第二套 transcript/message 存储。
- 不把一棵树的所有 turn 强行塞进一个 ledger run。
- 不扩大 `dataAgent` 能力。
- 不为未使用的“未来灵活性”新增配置。
- 不优先重构无关代码；所有改动只服务于树形委派、静默回传、WAITING、取消和虚拟线程。

---

## 18. 实施与验证记录

### 18.1 已完成

- 根、子、孙 Agent 递归派发，深度/树累计/存活/直接子节点硬限制已接入。
- 前台调用沿当前执行链收口，task 池或并发闸门拒绝时 CallerRuns，不再申请第二个许可。
- 后台子 Agent 使用虚拟线程；定时心跳仍保留平台线程。
- 后台逻辑任务有未完成工作时进入 `WAITING`，不提前回传；唤醒后在同一个 logical task 上继续。
- 最终回传只从最后一次静默终答生成；后台子 Agent、任务结果、未消费通知都参与静默判断。
- 用户直聊 WAITING 子会话复用逻辑任务；直聊已结束子会话时作为新的本地树根，不回传旧父 Agent。
- TaskStop、父 run cancel 和收尾轮耗尽均有终态收敛，避免父工具行永久悬挂。
- `dataAgent` 不装配 `Agent`、`TaskStop`、`SendMessage`；其他 Agent 默认装配管理工具。
- 任务树字段已持久化，旧任务行 hydrate 兼容；Execution Ledger 仍是唯一内容事实源。

### 18.2 验证结果

```text
mvn -pl Cute-agent-app -am -DskipTests compile
结果：BUILD SUCCESS

app 定向回归
BackgroundTaskAutoContinuationSettlementTest
AgentToolCollectionFactoryTest
SkipMemoryGuardTest
结果：41 tests, 0 failures, 0 errors

domain 定向回归
PrepareAgentContextAssemblyTest
BackgroundTaskNotificationTest
SubAgentTreeQuotaTest
SubAgentConcurrencyHardeningTest
SubAgentAllowlistContractTest
TasklistPersistenceHookTest
BackgroundSubAgentCancelledSettlementTest
BackgroundSubAgentClaimTest
结果：37 tests, 0 failures, 0 errors

infrastructure 定向回归
MyBatisTasklistPersistenceBackgroundTaskTest
ExecutionLedgerReconcileRepositoryTest
结果：3 tests, 0 failures, 0 errors

domain 全量回归
结果：1191 tests, 1 failure, 0 errors, 2 skipped
唯一失败：WorkingMemoryCompactionEventTest.oversizedPayloadsAreTruncatedAtConstruction
```

`WorkingMemoryCompactionEventTest` 的失败已在干净 `HEAD` worktree 单独复跑确认，
属于既有基线问题，不是本计划引入。`git diff --check` 通过。

### 18.3 未执行

- 未执行真实页面、真实模型调用和真实 stop 操作的端到端人工验收。
- 未创建 commit，未 push。
