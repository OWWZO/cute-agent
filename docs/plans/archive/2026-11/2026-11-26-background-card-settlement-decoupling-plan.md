# 后台任务卡实时收口与主 Agent SSE 解耦计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-11-26  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已实施  
关联问题：P1-3 主会话前端 live 状态不收口

## 背景

当前会话树里出现过一个问题：后端主 run 已经是终态，但前端主会话仍显示加载球；刷新后加载球消失，后台工具卡也变成真实终态。

这不是主 Agent 没结束，而是前端把两种状态混在了一起：

- 主 Agent React 循环是否还在运行；
- 后台子 Agent 的父工具卡是否还在运行。

当前实现为了在后台任务完成后实时刷新父工具卡，会让主 SSE 观察流继续挂起；前端又把后台工具卡的 `running` 状态纳入主会话 running 判断，最终导致主 Agent 明明结束但 spinner 不停。

## 已确认的设计原则

1. **主 Agent React 循环结束即本轮结束**  
   主 run 写终态，前端停止主 spinner，输入框恢复可用，不等待后台子 Agent。

2. **后台任务状态只属于工具卡**  
   后台子 Agent 未完成时，只让父工具卡显示 running；不能让主会话继续显示运行中。

3. **账本是事实，实时通知只是增强**  
   后台任务完成后必须写账本。当前页面是否实时更新，不应决定 run 生命周期是否正确。

4. **后台完成需要父 Agent 继续处理时，开新一轮**  
   通过 `run_wake` 创建新 chat / 新 run；不得把已经结束的旧 run 改回 running。

5. **stopped 不自动唤醒父 Agent**  
   用户停止的后台任务只更新卡片终态，不触发后台续跑。

## 根因链路

### 主 Agent 已经结束

主 run 终态由 `finishRun` 写入；前端 timeline 也能从 run-final 控制帧收到终态。

相关代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java:785`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/RunTimelineStreamService.java:100`
- `ui/src/hooks/useRunTimeline.ts:218`

### 但前端仍把后台卡 running 当成主会话 running

前端主会话 running 判断会调用后台任务判断：

- `ui/src/components/ChatView/streamState.ts:41` `isChatItemRunning()`
- `ui/src/components/ChatView/streamState.ts:102` `hasRunningBackgroundTask()`

只要后台父工具卡里还有 `status=running`，主会话就会被判成 running。

### 后端为了实时刷新父卡，默认让主 SSE 挂起

相关代码：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java:130`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java:223`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java:528`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java:521`

这个设计把“主 turn 是否结束”和“后台卡是否要实时更新”绑在了一条主 SSE 上，是本次 bug 的结构性原因。

## 目标行为

修完后应该满足：

- 父 Agent 派发后台 Agent 后结束：主 spinner 立即停止，主 run 为终态。
- 后台 Agent 仍在运行：父工具卡显示运行中，但主会话不再显示运行中。
- 后台 Agent 完成/失败/停止：父工具卡实时变成真实终态。
- 后台任务完成需要父 Agent 继续处理：前端收到 `run_wake`，创建新的 chat / 新 run。
- 刷新页面：刷新前后状态一致。

## 实施方案

### 第一步：前端主状态与后台卡状态解耦

**改动文件**

- `ui/src/components/ChatView/streamState.ts`
- `ui/src/components/ChatView/stream/plans.ts`
- `ui/src/components/ChatView/index.tsx`
- `ui/src/components/ChatView/useConversationStream.ts`

**改动内容**

1. `isChatItemRunning()` 不再调用 `hasRunningBackgroundTask()`。
2. `hasRunningBackgroundTask()` 保留，但只用于后台卡自身状态展示或旧逻辑兼容，不再参与主 spinner / 输入框禁用判断。
3. 根 `result` 到达后，主 chat 直接进入 loading=false；不再因为后台任务在飞而保持主 spinner。
4. 主 run 状态只看 run 终态或 chat.metrics.status，不看后台任务卡。

**风险**

- 低。先保留现有 SSE 和后台结算链路，只拆前端判断。

**验证**

- 派发后台 Agent 后主 spinner 立即停止。
- 后台 Agent 还在跑时，输入框可用。
- 后台卡仍显示 running。

### 第二步：新增后台任务完成轻量控制帧

**改动文件**

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentTimelineFrameEnricher.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionEventBus.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`

**新增帧**

```text
packageType = background_task_settled
eventType   = background.task.settled
```

载荷字段：

- `parentRequestId`
- `parentToolUseId`
- `taskId`
- `status`（completed / failed / stopped / lost）
- `errorMsg`
- `childSessionId`
- `childRequestId`
- `finishedAt`

**后端行为**

- `BackgroundSubAgentExecutor` 在父工具卡账本终态写完后发布该控制帧。
- 控制帧通过 `AgentSessionEventBus.publish(sessionId, frame)` 发到会话级观察连接。
- 该帧不写 run-final、不生成 result、不改变主 run 状态。

**风险**

- 中低。控制帧是新语义，前端未识别前必须忽略，不能影响旧链路。

**验证**

- 后台任务完成时会发布一次控制帧。
- 控制帧不会因为老前端不认识而报错。
- 控制帧不会生成重复终答。

### 第三步：前端只更新父工具卡

**改动文件**

- `ui/src/components/ChatView/useConversationStream.ts`
- `ui/src/utils/chat/taskIdentity.ts`
- `ui/src/utils/chat/toolCalls.ts`
- 相关测试文件

**前端行为**

收到 `background_task_settled` 后：

1. 找到 `parentRequestId` 对应的 chat。
2. 找到 `parentToolUseId` 对应的后台工具卡。
3. 更新工具卡：
   - `status`
   - `errorMsg`
   - `childSessionId`
   - `childRequestId`
   - `finishedAt`
   - observation
4. 不创建 result。
5. 不改 `chat.metrics.status`。
6. 不打开主 spinner。
7. 不触发主 run follow。

**风险**

- 中。必须防重复帧、乱序帧、老 run 帧。

**防呆规则**

- `parentToolUseId` 匹配不到时忽略。
- 已终态卡片不得回退成 running。
- `stopped` 不触发任何自动续跑。
- 帧上的 `parentRequestId` 与 chat.requestId 不一致时忽略。

**验证**

- 后台完成后父工具卡实时变终态。
- 主 run 保持已结束。
- 重复控制帧不会生成重复卡片。
- 旧控制帧不会覆盖新状态。

### 第四步：关闭主 SSE 对后台任务的依赖

**改动文件**

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentStreamProjection.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`

**改动内容**

1. 根 result / `finishRun` 后，主 run 投影允许 complete。
2. 后台任务是否在飞不再决定是否关闭主 SSE。
3. 后台状态更新和 `run_wake` 通过会话级 SSE / 事件总线继续投递。
4. `stream_settle` 退化为传输层清理信号，不再承担主 UI 收口职责。

**风险**

- 中高。必须确保 `run_wake` 不丢。

**保障措施**

- 后台完成发布顺序固定为：
  1. 写后台任务账本；
  2. 写子 run / 父工具卡账本；
  3. 发布 `background_task_settled`；
  4. 若需要续跑，发布 `run_wake`。
- `run_wake` 仍走现有 `BackgroundTaskAutoContinuationApplicationService`，只走会话级事件总线，不复活旧 run。
- 前端收到 `run_wake` 后建立新 chat / 新 run，不处理旧 chat。

**验证**

- 主 SSE 在根 result 后关闭。
- 后台完成后父工具卡仍实时更新。
- 自动续跑时仍能收到 `run_wake`。
- 刷新页面后状态一致。

## 兼容性策略

用户已明确要求：**不做旧数据兼容，只保留新的结构化字段与新逻辑**。

因此：

- 不再靠 observation 文本里的 `"status":"running"` 判断后台任务状态；
- 只认结构化字段 `status` / `parentToolUseId` / `childSessionId` / `childRequestId`；
- 旧脏数据刷新后如果显示异常，不做特殊兜底，避免把旧字符串逻辑重新引入。

## 明确不做

- 不复活旧 run；
- 不让 stopped 自动唤醒父 Agent；
- 不改主 run 终态语义；
- 不改 timeline run-final 身份；
- 不改执行账本的父子计数规则；
- 不把后台工具卡状态写回主 run 状态；
- 不新增轮询为主路径，除非会话级 SSE 确认不可达。

## 推荐实施顺序

1. 前端解耦主 spinner 与后台卡状态。
2. 新增并发布 `background_task_settled` 控制帧。
3. 前端只 patch 后台工具卡。
4. 主 SSE 在根 result 后关闭，不再等待后台任务。
5. 最后跑整体回归。

## 验证清单

### 单元测试

- `isChatItemRunning()` 不再因后台卡 running 返回 true。
- `background_task_settled` 控制帧只更新工具卡，不生成 result。
- 已终态卡片不被 running 帧回退。
- stopped 控制帧不触发 wake。

### 集成验证

- 父 Agent 派发后台 Agent 后结束：主 spinner 停。
- 后台 Agent 完成后：父工具卡实时变终态。
- 后台 Agent 失败后：父工具卡变红，主 run 不变。
- 后台 Agent 被 stop 后：父工具卡 stopped，不续跑。
- 后台 auto continuation：出现新 chat / 新 run。
- 刷新页面后：状态与实时更新一致。

## 完成标准

- 主 Agent React 循环结束即结束，不会被后台任务钉在 running。
- 后台任务状态实时可见，但只影响工具卡。
- 主 SSE 关闭不影响后台卡终态写入和实时更新。
- `run_wake` 仍是新 run，不再污染旧 run。
- 刷新前后状态一致。
