# 子 Agent 终态收口与前端一致性修复计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-11-26  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：部分实施（P0-1、P0-2、P0-3、P1-1、P1-2、P1-3、P2-1、P2-2 已实现）  
目标会话树：`session-1795684341606-9357`

## 背景

本轮 DFly2 调研会话树出现了多类现象：

- 子 Agent 预览面板提示“该子 Agent 没有可用的独立会话轨迹”，但从会话树入口可以进入并看到执行记录；
- 某些子 Agent 显示 Queued、运行中或“已工作 X 分 X 秒”，但后台任务实际已经停止或失败；
- 工具调用失败时，实时界面不显示红色，刷新后才显示；
- 主会话从树节点进入时显示“大模型请求失败，请稍后重试”，同时前端曾出现加载球一直转；
- 多 Agent 并发写同一工作区，出现 `WORKSPACE_SYNC_FAILED`、`WORKSPACE_DELETE_CONFLICT`、Bash 500；
- 之前另一棵树出现过“子 Agent 深度上限为 3”，当前树主要是“单树同时存活子 Agent 已达上限 8”。

这些问题不是单点 bug，而是同一份“终态事实”散落在多个地方：后台任务、子 run、父工具卡、通知、前端 live 状态、replay。任一处漏写或写得不一致，都会表现为卡住、误报、刷新前后不一致。

## 已确认的关键事实

### 会话树规模

- root session：`session-1795684341606-9357`
- 子会话：10 条左右
- run：多条，其中主会话当前数据库状态已经结束
- 后台任务终态包括 completed / failed / stopped

### `sub_2d225287b475407a`

复核 SQL：

```text
timeline_all      = 39
timeline_deleted0 = 39
llm               = 11
tool              = 20
```

对应 run：

```text
id                = 2792
request_id        = sub:2d225287b475407a:2784826a
status            = 0
llm_call_count    = 0
tool_call_count   = 0
artifact_count    = 0
finished_at       = NULL
```

结论：这个子 Agent **实际执行过**。run 头里的 0 是初始汇总值，不是事实调用次数。

最后一次 LLM 调用：

```text
id         = 18406
status     = 4
error_msg  = LLM call aborted: task_stop
finished_at = 2026-11-26 17:18:34.397
```

后台任务：

```text
task_id = 56ef562ce85b
status  = stopped
phase   = running
notified= 1
output  = Terminated: 用户已停止本轮执行
```

结论：父 Agent 通过 `TaskStop(agent_id="2d225287b475407a")` 停止了它；后台任务已经 stopped，但子 run 头和父工具卡没有同步终态。

### failed 通知

复核 SQL：

```text
background:34b830954dda -> inbox id 40 -> DELIVERED
background:09d811aa5609 -> inbox id 41 -> DELIVERED
```

两条 failed 任务的错误都是：

```text
后台子 Agent 收口失败：Cannot invoke "java.lang.Long.longValue()" because the return value of
"org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask.getTotalDurationMs()" is null
```

结论：不是“通知完全没发”，而是通知内容被收口异常污染。

### 工具失败

复核事实：

```text
tool_invocation 24117:
  status = 2
  error_msg = bash 执行失败: HTTP request failed, code=500,
              url=http://127.0.0.1:1601/v1/tool/bash,
              body={"code":500,"message":"bash sandbox failed"}
```

timeline 中对应 tool item 也有 FAILED。

结论：账本知道失败，实时事件和前端合并链路没有稳定把失败状态带过去。

### LLM 失败

复核事实：

```text
llm_invocation 18547: run 2797, status=2, [server_error] WorkBuddy: Invalid request parameters
llm_invocation 18572: run 2800, status=2, [server_error] WorkBuddy: Invalid request parameters
llm_invocation 18630: run 2803, status=2, [server_error] WorkBuddy: Invalid request parameters
```

但这些 run 最终状态是 `status=1`，摘要是“大模型请求失败，请稍后重试”。

结论：真实 LLM 调用失败，但被当成最终答案，并按成功 run 收口。

### 主会话状态

复核：

```text
session-1795684341606-9357:
  status = 1
  run_count = 5
  finished_run_count = 5
```

结论：后端主 run 已经结束，加载球一直转是前端 live 状态/父卡状态问题，不是后端主 run 仍在跑。

### 深度与并发

最大深度：

```text
MAX_DELEGATION_DEPTH = 3
```

语义：

```text
主 Agent = 0
一级子 Agent = 1
二级子 Agent = 2
三级子 Agent = 3
三级子 Agent 不能再派四级
```

当前树没有深度上限失败；明确 quota 失败全部是“单树同时存活子 Agent 已达上限 8”。深度失败来自更早的旧树和旧进程。

## 总体设计原则

1. **终态事实优先**  
   后台 task、子 run、父工具卡、通知、前端 live 状态必须从同一份终态事实派生。

2. **真实执行明细优先**  
   `timeline_item`、`llm_invocation`、`tool_invocation` 是事实；`dialogue_run` 的计数是汇总头，由 `finishRun` 从明细重算。

3. **保留后台 Agent 语义**  
   父 Agent 派发后台 Agent 后可以继续往前做别的事；子 Agent running 时不通知；completed/failed/lost 才通知；stopped 更新 UI 终态但不自动唤醒父 Agent 继续跑。

4. **live 和 replay 同构**  
   实时事件和刷新重建必须使用同一套字段，尤其 `status/errorMsg/toolCallId/childSessionId/childRequestId`。

5. **最小改动优先**  
   并发工作区问题只改提示词约束，不做 workspace_scope 参数、不做文件锁、不做工作区事务。

## 问题清单与修复方案

### P0-1 修 `totalDurationMs` 空指针和通知污染

状态：已实现

**问题**  
`BackgroundTaskAutoContinuationApplicationService.java:235` 把可空 `Long` 传给 primitive `long`，导致收口 NPE。收口异常又把真实 completed 任务改写成 failed，并污染父 Agent 收到的通知。

**修复**

- 将 `task.getTotalDurationMs()` 做 null 安全处理。
- 收口异常只记日志，不覆盖真实 task 状态和 output。
- 失败路径补准确 `totalDurationMs`。

**验证**

- 构造 `totalDurationMs=null` 的 completed task；
- 自动续跑收口不抛异常；
- task 保持 completed；
- inbox 通知内容是真实结果，不是“收口失败”。

---

### P0-2 修 stopped / failed 后子 run 和父工具卡不一致

状态：已实现

**问题**  
`sub_2d225...` 被 TaskStop 停止后，后台 task 是 stopped，但子 run 仍 status=0/finished_at=NULL/counters=0，父工具卡也仍 status=running。

**修复**

- TaskStop / failed / completed 终态分支必须同步关闭对应 child run。
- 从明细重算：
  - `llm_call_count`
  - `tool_call_count`
  - `artifact_count`
  - token totals
- 父工具卡写：
  - `status=stopped/failed/completed`
  - `childSessionId`
  - `childRequestId`
  - `agentId`
  - `finished_at`
- stopped 不应映射成工具失败，应映射为明确的 stopped 终态。

**验证**

- 新跑一棵树，刚派发后台 Agent 后立刻 TaskStop；
- 后台 task=stopped；
- 子 run=STOPPED 且 finished_at 非空；
- 父工具卡 result.status=stopped；
- timeline 不被删除。

---

### P0-3 修工具失败实时不红、刷新后才红

状态：已实现

**问题**  
`ToolResultStreamPayload` 没有 `status/errorMsg`；`BaseAgentStreamEventHandler` 处理 `tool_result` 时只复制 `toolResult`；前端用 `tool_result` 覆盖前面的失败 `tool_call`，导致红色丢失。刷新后 replay 从账本重建，失败状态又恢复。

**修复**

- `ToolResultStreamPayload` 增加：
  - `status`
  - `errorMsg`
- `BaseAgentStreamEventHandler` 的 `tool_result` 分支复制这些字段。
- 前端 `ui/src/utils/chat.ts` 替换 tool_call 占位卡时，普通工具也要继承：
  - `status`
  - `errorMsg`
  - `toolCallId`
  - `streamToolKey`
  - `itemId`
- 新事件没有明确成功/失败状态时，不能擦掉旧的 failed/cancelled。

**验证**

- 触发一个失败 Bash / WebFetch；
- 实时 UI 即显示红色；
- 刷新后仍为红色；
- 同一个 `toolCallId` 只有一张卡。

---

### P1-1 修子 Agent 工具卡预览误报“没有轨迹”

状态：已实现

**问题**  
父工具卡 observation 是旧式文本：`status: running`、`agentId: ...`；前端 `parseAgentObservation()` 只识别 `key=value`，导致 `childSessionId/childRequestId` 解析不到，工具卡预览不会订阅真实子会话。

**修复**

- 后台结算父工具卡时，无条件写结构化字段：
  - `childSessionId`
  - `childRequestId`
  - `agentId`
  - `status`
- 前端解析器兼容 `key=value` 和 `key: value`。
- 空态细分：
  - running：正在读取轨迹；
  - stopped：任务已停止；
  - failed：显示 errorMsg；
  - completed 但无数据：才显示“没有可用轨迹”。

**验证**

- 从父工具卡点击 stopped/completed/failed 子 Agent；
- 能进入真实子会话预览；
- 不再错误显示“没有可用轨迹”。

---

### P1-2 修 LLM 失败被写成成功 run

状态：已实现

**问题**  
LLM 调用真实失败：`[server_error] WorkBuddy: Invalid request parameters`，但后端把“ 大模型请求失败，请稍后重试 ”当成最终答案，走 `closeSuccessfulTurn`，导致 run.status=1、error_code=null、final_summary_text 是失败文案。

**修复**

- `RunReactLoopNode` 判断：
  - executor 状态 ERROR；
  - 或 runResult 以 `Terminated: LLM think failed` 开头。
- 走失败收口：
  - `status=FAILED`
  - `error_code=LLM_THINK_FAILED`
  - `error_msg=原始 provider 错误`
  - `final_summary_text=用户可见文案`
- 错误分类补充：
  - `Invalid request parameters` -> 参数不兼容；
  - `context exceeded` -> 上下文过长；
  - `server_error` -> 模型服务异常。
- 增加脱敏请求诊断日志，不写正文和 base64。

**验证**

- mock provider 返回 `Invalid request parameters`；
- run 必须为 FAILED；
- replay 中显示明确失败原因，不是“成功 run + 失败摘要”。

---

### P1-3 修主会话前端 live 状态不收口

状态：已实现

**确认的设计原则**

- 主 Agent React 循环结束即结束本轮：主 run 终态、主 spinner 收口、输入框恢复，不等待后台子 Agent。
- 后台子 Agent 状态属于工具卡自己的状态，只能改变父工具卡，不再驱动主会话 running。
- 后台任务完成后必须写账本；当前页面实时更新只是通知增强，不是 run 生命周期依赖。
- 后台完成若需要父 Agent 继续处理，必须开新一轮 `run_wake`，不得复活旧 run。

**推荐实现**

1. 后端新增会话级轻量控制帧 `background_task_settled` / `background.task.settled`，只带：
   - `parentRequestId`
   - `parentToolUseId`
   - `taskId`
   - `status`
   - `childSessionId`
   - `childRequestId`
   - `finishedAt`
2. `BackgroundSubAgentExecutor` 在父工具卡账本终态写完后发布该帧；它不再仅依赖当前主 SSE 是否仍开着。
3. 前端收到该帧后，只 patch 对应 chat 的后台工具卡，不创建结果、不改主 run 状态、不打开主 spinner。
4. 主 SSE 在根 result / `finishRun` 后可关闭；后台状态变化通过会话级观察连接或轮询继续可见。
5. 前端 `isChatItemRunning()` 移除 `hasRunningBackgroundTask()` 依赖；后台卡状态只由工具卡自己展示。

**验证**

- 父 Agent 派发后台 Agent 后结束：主 spinner 立即停止，主 run 为终态。
- 后台 Agent 完成后：父工具卡实时变终态，但主 run 不被改回 running。
- 后台 wake 触发时：前端建立新 chat / 新 run，而不是把旧 chat 改回 running。

---

### P2-1 并发工作区：只改 Agent 工具描述

状态：已实现

**问题**  
主 Agent 派发多个会写文件的子 Agent 时，没有提示它们分配目录，导致多个子 Agent 在同一目录读写删，出现 workspace sync 冲突。

**本轮不做**

- 不加 workspace_scope 参数；
- 不加文件锁；
- 不做工作区事务；
- 不改成每个 Agent 独立目录；
- 不做 revision/CAS。

**修复**

只改 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java:80` 的 `prompt` 参数说明，加入：

```text
如果子 Agent 会写入工作区文件，prompt 开头必须写明：
1. 工作目录：本次子 Agent 负责的目录或文件
2. 只读目录：哪些目录只能读不能写
3. 交付文件：最终必须写到哪个路径
4. 禁止事项：不要删除、覆盖、同步或修改其它 Agent 负责的目录

并发派发多个子 Agent 时，必须给它们分配互不重叠的写入路径。
如果无法分配，就不要并发派发写文件的子 Agent。
```

**验证**

- 派发多个写文件子 Agent 时，主 Agent 的 prompt 中出现互不重叠的工作目录。

---

### P2-2 深度过滤漏网路径

状态：已实现

**问题**  
当前树没有深度失败；旧树深度失败来自旧进程。源码中仍有两处旧的两参数 `SubAgentToolFilter.filter()`，可能让直聊/恢复路径的三级 Agent 继续拿到 Agent 工具。

**修复**

- `AgentToolCollectionFactory.java:361`
- `SubAgentRunner.java:1203`

改为传 depth 的版本。

**验证**

- 三级子 Agent 从父派发、直聊、恢复路径都不能看到 `Agent` 工具。

---

### P3-1 当前会话树存量补偿

状态：不处理（用户决定忽略存量数据）

**问题**  
代码修复只管以后，当前树里的旧数据不会自动变好。

**补偿范围**

只处理：

```text
root_session_id = session-1795684341606-9357
```

**补偿内容**

- run 2792：
  - status=STOPPED(4)
  - finished_at 非空
  - duration_ms 补齐
  - 从明细重算 counters 和 token totals
- session `sub_2d225287b475407a`：
  - status=STOPPED(4)
- 父工具卡 23870：
  - status 不再 running
  - result.status=stopped
  - 补 childSessionId/childRequestId
- 两个 failed 任务：
  - 修正被 NPE 污染的结果字段，前提是有真实 run 结果可恢复
- 不动 timeline。
- 不动其它树。

**执行要求**

- 先写 dry-run SQL；
- 人工确认输出；
- 再执行；
- 执行后逐项验证。

## 明确不做的改动

- 不做 workspace_scope 工具参数；
- 不做文件锁；
- 不做工作区事务；
- 不调大 MAX_ALIVE_AGENTS_PER_TREE；
- 不调大 MAX_DELEGATION_DEPTH；
- 不让 stopped 自动唤醒父 Agent 继续跑；
- 不删除或覆盖已有 timeline；
- 不扫全库补偿，只处理目标树。

## 推荐实施顺序

1. P0-1：`totalDurationMs` 空指针和通知污染。
2. P0-2：stopped / failed 后子 run 和父工具卡一致。
3. P0-3：工具失败实时红色。
4. P1-1：子 Agent 工具卡预览身份字段。
5. P1-2：LLM 失败按失败 run 收口。
6. P1-3：主会话 live 状态收口。
7. P2-1：Agent 工具描述加入目录分工约束。
8. P2-2：深度过滤漏网路径。
9. P3-1：当前树存量补偿。

## 完成标准

- 后台 Agent 未完成时：父 Agent 可以继续做别的，但不会收到提前完成通知。
- 后台 Agent completed/failed/lost：父 Agent 收到可靠通知。
- 后台 Agent stopped：UI 显示 stopped，但不自动唤醒父 Agent 继续跑。
- 子 run 头与真实明细一致。
- 父工具卡与后台任务状态一致。
- 工具失败实时可见，刷新后仍一致。
- 从父工具卡能打开真实子会话预览。
- LLM 失败不再写成成功 run。
- 主会话不再因已终态后台任务继续转圈。
- 多子 Agent 写工作区时，prompt 中有明确目录分工。

