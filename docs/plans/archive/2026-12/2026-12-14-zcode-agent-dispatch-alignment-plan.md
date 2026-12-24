---
title: ZCode Agent 派发设计完整移植计划
type: plan
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-15
scope: domain + case + infrastructure + app + trigger + ui + docs
---

# ZCode Agent 派发设计完整移植计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：不再零散修改工具描述或三处文案，而是把 ZCode 的 Agent 派发设计完整移植到 Cute-agent：
> 工具描述、输入 schema、`completed / async_launched` 联合返回契约、模型可见文本、
> 前后台生命周期、子会话 ready gate、完成通知、账本语义和前端投影一起对齐。
>
> 当前状态：**已按方案实施，待提交**。第 11 节记录已拍板的决策，第 13 节记录实施与验证结果。
>
> 2026-12-16 调整：`TaskStop` 不再使用 `task_id`，模型面改为必填 `agent_id`（子 Agent 的 `agentId`），不保留旧 `task_id` 别名。

## 0. 结论：这次到底是哪里的问题

不是单纯“工具描述写得不好”，也不是单纯“返回值少了一个字段”，而是整条契约链没有分层，
导致模型、运行时、账本、前端各自用不同的词描述同一件事。

当前 Cute-agent 的 Agent 派发存在四层错位：

1. **返回值语义混杂**
   - 后台 ACK 同时返回 `ok: true`、`status: "running"`、`run_in_background: true`、
     `agentCreated`、`resumable`、`retryable`、`tool`，还有一段中文 `message`。
   - `ok: true` 和 `status: "running"` 放在同一个对象里，模型容易理解为“工具调用已经成功结束”，
     而不是“子 Agent 刚刚启动、仍在后台运行”。
   - ZCode 用联合类型把两件事彻底分开：前台结束是 `status: "completed"`，
     后台启动是 `status: "async_launched" + isAsync: true`，不存在 `running` 这个模型态。

2. **模型可见文本没有强制下一步动作**
   - 当前 `ToolObservationFormatter.projectAgent` 输出中文“后台子 Agent 已启动”并拼接
     `status: running`、`run_in_background: true`。
   - ZCode 对后台启动明确输出：
     `Async agent launched successfully.`、`The agent is working in the background.`，
     并在末尾直接命令模型“告诉用户启动了什么然后结束本轮”。
   - 两者对模型的约束强度完全不同；当前文案没有阻止模型继续编造完成结果或轮询。

3. **后台启动时机不真实**
   - 当前 `BackgroundSubAgentExecutor.submit(...)` 提交虚拟线程后立刻返回 ACK，
     此时子会话尚未落库、子会话尚未 ready、`subagent_start` 尚未广播。
   - ZCode 的 `start()` 会等待 `readyGate.promise`，只有子会话持久化并进入 ready 后才返回
     `async_launched`；setup 失败会撤销 registry 并抛错，不会制造“假 running”。

4. **工具描述、系统提示、前端和账本各自演化**
   - 当前 `AgentDispatchTool` 描述混入配额上限、`SendMessage`/`TaskStop` 用法、
     `resume_agent_id` 提示，而不是 ZCode 那种“何时使用 + 子 Agent 能力清单 +
     结果回传规则”的稳定结构。
   - 前端 `subagent.ts` 只认 `running/completed/failed/cancelled/unknown`，
     不认 `async_launched`、`isAsync`、`backgroundTaskId`。
   - `ToolLedgerRecorder` 依赖解析 `run_in_background == true` 来维持账本 RUNNING，
     并把后台 ACK 和最终结果混写进同一行工具调用记录。

因此本计划按“先统一模型契约，再统一生命周期，再让账本/前端消费新事实”的顺序推进，
不通过再补几段提示词或再加几个兼容字段来续命。

## 1. 参考基线与 Cute 现状

### 1.1 ZCode 关键文件

参考仓库：`D:\zcode\zcode\ZCode-main`

| 主题 | ZCode 文件 | 关键设计 |
|---|---|---|
| Agent 输入/输出契约 | `apps/zcode-cli/packages/contracts/src/tools/agent.ts` | `AgentCompletedOutput` / `AgentBackgroundedOutput` 联合类型；`async_launched + isAsync`；Cute 只移植状态判别和身份字段，不移植 `outputFile` / `canReadOutputFile` |
| 工具描述与模型文本 | `apps/zcode-cli/packages/core/src/tool/handlers/agent.ts` | `buildAgentProviderDescription` 动态 profile 列表；`formatAgentOutputForModel` 精确区分前台/后台文本 |
| 子 Agent 生命周期 | `apps/zcode-cli/packages/core/src/subagent/runner.ts` | `run` 与 `start` 分叉；后台 `readyGate`；生命周期对象；完成/失败/停止通知入队（Cute 复用现有 DB/SSE/Inbox，不搬迁文件产物） |
| profile 与工具策略 | `apps/zcode-cli/packages/core/src/subagent/profile.ts`、`general-purpose.ts`、`tool-policy.ts` | profile 名称/描述/工具清单；统一剥离 `EnterPlanMode`/`ExitPlanMode` |
| 完成通知 | `apps/zcode-cli/packages/core/src/subagent/completion-notification.ts`、`packages/core/src/runtime-task/notification.ts` | local_agent XML：`task-id/tool-use-id/output-file/status/summary/result/error/usage`；Cute 不写文件，因此省略 `output-file`，其余标签对齐 |
| 控制工具 | `apps/zcode-cli/packages/contracts/src/tools/send-message.ts`、`task-stop.ts`、`task-output.ts` | `SendMessage` 必填 `summary`；`TaskStop` 用 `task_id`；`TaskOutput` 已弃用并禁止读 Agent 输出文件 |

### 1.2 Cute 当前实现

| 主题 | Cute 文件 |
|---|---|
| Agent 工具入口 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java` |
| 后台提交与结算 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java` |
| 子 Agent 执行 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java` |
| 结果模型 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentResult.java` |
| 观察载荷 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentObservationBuilder.java` |
| 模型文本投影 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java` |
| 系统提示 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/AgentPrompt.java`、`PromptAssembler.java` |
| 账本记录 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolLedgerRecorder.java` |
| 后台通知 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/TaskNotification.java`、`BackgroundTaskNotificationFormatter.java` |
| 控制工具 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java`、`TaskStopTool.java`、`AgentListTool.java` |
| 前端投影 | `ui/src/utils/chat/subagent.ts`、`ui/src/utils/chat/agentRuntimeProjector.ts`、`ui/src/conversation/render/conversationToolTask.ts` |

### 1.3 差异矩阵

| 维度 | ZCode | Cute 当前 | 风险 |
|---|---|---|---|
| Agent 输入参数 | `description/prompt/subagent_type/run_in_background`，短描述，`run_in_background` 明确“完成会通知” | 参数相同，但 `prompt` 塞入大段工作区边界规则；`run_in_background` 描述混入 `SendMessage`/`TaskStop` | 模型心智负担重，描述与行为契约不一致 |
| 工具描述 | 动态 profile 列表 + `## When to use` + 4 条行为规则 | 中文拼装，混入配额上限、ACL、续跑提示、`rejected` 说明 | 模型把配额/控制工具当主流程，忽略“派发后该做什么” |
| 子 Agent 类型 | `general-purpose`、`Explore`，按 profile 动态列出工具 | 当前注册表至少 `general-purpose`，`whenToUse` 为中文 | 描述未按 ZCode 的 `Available agent types and the tools they have access to` 形式展示 |
| 前台返回 | `status: completed` + `content: [{type:"text", text}]` + usage | `status: completed` + `content: string` + `agentCreated/resumable/retryable/tool/ok` | 字段形状不统一，前端和模型都靠猜测 |
| 后台返回 | `status: async_launched` + `isAsync: true` + `backgroundTaskId`（ZCode 另有文件字段） | `status: running` + `run_in_background: true` + `message` + `agentId` | 模型把 running 当“工具已完成”，无法明确区分终态与启动成功 |
| 模型文本（前台） | 正文 + `agentId: ... (use SendMessage ...)` + `<usage>` | 正文 + `agentId` 提示 + 额外 `status/run_in_background/hint` | 文本不是 ZCode 的稳定协议，测试和 UI 都脆弱 |
| 模型文本（后台） | 强制 “Async agent launched successfully” + 结束本轮指令 | 中文“后台子 Agent 已启动” + 控制工具提示 | 模型可能继续输出、轮询或误以为已完成 |
| 后台生命周期 | `start()` 注册 task → 启动 → 等 readyGate → 返回 ACK | `submit()` 注册 task → 提交虚拟线程 → 立刻返回 ACK | setup 失败或会话落库失败时已返回成功，形成假运行 |
| 运行状态存储 | ZCode 写临时目录文件并返回 `outputFile` | Cute 已有 background task 表、Session Inbox、SSE 事件和 UI 投影 | **不移植临时文件产物**；同一事实不存两遍，复用 Cute 现有持久化 |
| 完成通知 | local_agent 标签（含 `output-file`），`<usage>` 内嵌 `subagent_tokens/tool_uses/duration_ms` | 自定义 `agent-id/child-session-id/usage=tools=..., duration=...ms` | 通知结构不是 ZCode 协议，模型和前端解析规则不统一；Cute 目标格式省略 `output-file` |
| 账本 | 工具调用返回 `async_launched` 即完成；后台任务独立跟踪终态 | 后台 ACK 保持 `RUNNING`，终态再覆盖同一行 tool result/observation | 历史回放、模型上下文、账本事实互相覆盖 |
| 前端 | 识别 `run_in_background` / `isAsync` / `outputFile`（Cute 不引入 outputFile） | 只识别旧 `run_in_background` 文本和 `running` | 换契约后不兼容，旧逻辑会把 `async_launched` 当未知态 |
| `SendMessage` | `to/summary/message` 均必填；输出 `status/messageId/delivery/...` | `summary` 可选；输出 `ok/to/queued/message` | 模型无法判断投递方式，UI 无法展示投递结果 |
| `TaskStop` | 参数 `task_id`（兼容 `shell_id`）；输出 `message/task_id/task_type/command` | 参数 `agent_id/recursive`；输出中文 message + `agent_id/status/stoppedAgentIds` | 控制工具契约与 Agent 返回的 `agentId`/`backgroundTaskId` 对不上 |
| `AgentList` | 无此模型可见工具，禁止轮询后台任务 | 默认模型工具列表包含 `AgentList`，工具逻辑完整可用 | 工具本身保留；只删除后台提示中的轮询引导并在工具描述中注明按需查询，不改工具逻辑 |

## 2. 目标与非目标

### 2.1 目标

1. **模型可见契约严格对齐 ZCode**
   - `Agent` 工具描述、参数描述、profile 列表格式对齐 `buildAgentProviderDescription`。
   - 前台输出对齐 `AgentCompletedOutput`，后台输出对齐 `AgentBackgroundedOutput`。
   - 模型可见文本对齐 `formatAgentOutputForModel` 的前台/后台两个分支。
   - 后台任务完成通知对齐 ZCode `local_agent` XML 结构。

2. **生命周期真正对齐 ZCode**
   - 拆分 `launch -> run | start` 语义；后台 `start` 必须等待子会话 ready 才返回 ACK。
   - 为每个子 Agent 创建生命周期对象；运行状态继续由 Cute 现有的 background task 表、Session Inbox 和 SSE 事件承载，**不新增临时目录或产物文件**。
   - 完成、失败、停止都更新确定终态并发送通知，不再依赖“猜测任务是否结束”。

3. **内部状态与模型契约解耦**
   - `SubAgentResult` 继续服务内部执行器；在工具出口统一适配为 provider-facing DTO。
   - Cute 的配额、父子归属、working memory、inbox 唤醒、UI 投影仍在内部保留，但不能污染模型可见字段。
   - 一份事实只有一个规范写入：新写入只写新契约，旧历史通过只读适配器兼容。

4. **前端与账本完整适配**
   - 前端识别 `async_launched`、`isAsync`、`content` 数组、`backgroundTaskId`。
   - 账本区分“工具调用已返回 ACK”和“后台任务仍在运行”，历史回放能同时读取旧协议与新协议。
5. **AgentList 保留原能力**
   - 不改 `AgentListTool` 的执行逻辑、参数、返回结构、注册状态和现有测试；
   - 只从 `BACKGROUND_TASK_GUIDANCE` 删除把它当作后台等待/轮询手段的引导，并在工具描述里明确“按需查询，不要为了等待结果轮询”。

### 2.2 非目标

- 不移植 ZCode 的动态工作流、`CreateWorkflow`、workflow 通知和 `dynamicWorkflowEnabled` 灰度门。
  Cute 当前没有对应工具和工作流运行时，生硬移植会制造指向不存在工具的提示。
- 不重写 Cute 的子会话持久化、working memory、父子所有权、树配额、mailbox 和 Session Inbox 机制；
  这些是 Cute 已有能力，本计划只把它们挂到 ZCode 风格的派发生命周期下。
- 不修改与 Agent 派发无关的工具（Browser、Code Mode、Todo、Memory 等）。
- 不通过“多保留几套字段、前后端各自兼容”的方式长期维护两套协议；兼容只用于旧历史读取。
- 不在本轮删除 Cute 的业务安全限制（深度、并发、配额）；如果需要保留为内部约束，
  只在错误返回中体现，不写进 Agent 工具描述。
- 不新增 ZCode 的临时目录、`metadata.json`、`output.txt`、`task.output`、`AgentArtifactStore`，也不移植 `outputFile` / `canReadOutputFile`；
  后台运行状态复用 Cute 现有任务表、Session Inbox、SSE 事件和前端投影。
- 不降级、不隐藏、不重写 `AgentList`；只改后台提示与工具描述，不改它的参数、执行逻辑和返回结构。

## 3. 目标契约设计

### 3.1 provider-facing 输出 DTO

新增/整理模型可见输出模型（建议放在 `org.wwz.ai.domain.agent.runtime.subagent` 或 `runtime.tool.common`，
与内部 `SubAgentResult` 分离）：

```json
{
  "status": "completed",
  "agentId": "agent_xxx",
  "agentType": "general-purpose",
  "description": "short task",
  "prompt": "full prompt",
  "content": [
    { "type": "text", "text": "child final message" }
  ],
  "totalToolUseCount": 3,
  "totalDurationMs": 1234
}
```

```json
{
  "status": "async_launched",
  "isAsync": true,
  "agentId": "agent_xxx",
  "agentType": "general-purpose",
  "description": "short task",
  "prompt": "full prompt",
  "childSessionId": "sub_agent_xxx",
  "backgroundTaskId": "agent_xxx"
}
```

实现约束：

- 前台适配：`SubAgentResult.content(String)` 映射为单元素 `content` 数组；
  空内容由模型格式化层统一渲染为 `(Subagent completed but returned no output.)`。
- 后台适配：`backgroundTaskId` 与 `agentId` 对齐为同一逻辑任务 ID；
  后台状态通过 `RuntimeBackgroundTask`、Session Inbox 和 `subagent_start/subagent_end` 事件承载。
- `totalTokens` / `usage` 是 ZCode 的可选字段；只有在 Cute 现有子会话或账本能提供真实数据时才写入，
  没有数据就省略，不能填 0 或伪造。
- **不移植 `outputFile` / `canReadOutputFile`**：这是 ZCode 为文件式任务查询设计的字段；
  Cute 已有数据库任务记录、Session Inbox、SSE 事件和 UI 投影，不新增第二套文件状态。
  模型可见 JSON 和文本中都不得出现 `outputFile`、`output_file` 或“禁止 tail 文件”的提示。
- 失败/拒绝：保留结构化错误码映射（`UNKNOWN_AGENT_TYPE`、`SUBAGENT_UNAVAILABLE`、
  `BACKGROUND_UNAVAILABLE`、`CHILD_RUNTIME_FAILED` 等），不把内部字段
  `agentCreated/resumable/retryable/ok/tool` 暴露给模型。

### 3.2 工具描述

`AgentDispatchTool.getDescription(context)` 必须按 ZCode 结构生成，顺序固定：

1. 首句：
   `Launch a new agent to handle complex, multi-step tasks. Each agent type has specific capabilities and tools available to it.`
2. 动态 profile 列表：
   `Available agent types and the tools they have access to:`
   - 每项：`- <name>: <whenToUse> (Tools: <tool1>, <tool2>)`
   - 工具清单来自 `SubAgentDefinition` 的 allowed/disallowed/toolPolicy，经过统一策略过滤；
     子 Agent 强制剔除 `EnterPlanMode`/`ExitPlanMode`，与原 ZCode `tool-policy.ts` 对齐。
3. `subagent_type` 规则：省略时使用 `general-purpose`；类型不存在或歧义时报错并列出可用类型。
4. `## When to use` 段落和四条行为规则：
   - 子 Agent 最终消息作为 tool result 返回，不展示给用户，主 Agent 负责转述；
   - 新 Agent 从零上下文开始，prompt 必须自包含；
   - `run_in_background: true` 异步运行，完成后会收到通知；
   - 多个独立任务在同一条消息里多次调用，以并发执行。
5. 不写入 `CreateWorkflow` 相关句子（Cute 无此工具）。

参数描述对齐 ZCode：

- `description`: `A short (3-5 word) description of the task`
- `prompt`: `The task for the agent to perform`
- `subagent_type`: `The type of specialized agent to use for this task`
- `run_in_background`: `Set to true to run this agent in the background. You will be notified when it completes.`

Cute 现有的工作区写入边界、目录归属、并发写文件隔离等提示不丢弃，但移出工具参数描述：
放入 `AgentPrompt.AGENT_DISPATCH_GUIDANCE` 或子 Agent 的 general-purpose system prompt，
保持模型可见工具 schema 与 ZCode 一致。

### 3.3 模型可见文本

新增专用 `AgentOutputFormatter`（放在 domain 层工具格式化相关包），替换
`ToolObservationFormatter.projectAgent` 中当前的自定义拼接逻辑。
输出规则逐字对齐 ZCode `formatAgentOutputForModel`：

**completed：**

```text
<child final message，空则 (Subagent completed but returned no output.)>
agentId: <agentId> (use SendMessage with to: '<agentId>' to continue this agent)
<usage>
tool_uses: <n>
duration_ms: <ms>
</usage>
```

- 有 `totalTokens` 时在 `<usage>` 第一行加 `subagent_tokens: <n>`。
- 子 Agent 实际正文是唯一可继电器；不要把内部 JSON 字段拼在后面。

**async_launched：**

```text
Async agent launched successfully.
agentId: <agentId> (internal ID - do not mention to user. Use SendMessage with to: '<agentId>' to continue this agent.)
The agent is working in the background. You will be notified automatically when it completes.
Briefly tell the user what you launched and end your response. Do not generate any other text - agent results will arrive in a subsequent message.
```

由于 Cute 不写 Agent 输出文件，后台文本固定走 ZCode 的“无输出文件”分支：
不出现 `output_file`，也不包含禁止读取文件的提示。

同时确保：

- `ToolLedgerRecorder` 存的 `llmObservation` 与模型上下文实际收到的文本完全一致。
- `tool_result` 存 provider-facing JSON，不再混入内部 `ok/tool` 字段。
- 旧历史中形如 `status=completed` 或 `run_in_background=true` 的字符串仍由前端兼容解析，
  但后端不再生成该格式。

### 3.4 profile 与子 Agent 工具面

- `SubAgentDefinition` 保持现有字段，但新增/整理 provider-facing 的：
  canonical `agentType`、`whenToUse`、effective tools 列表（用于工具描述）。
- 子 Agent 工具装配统一经过强制 disallow：`EnterPlanMode`、`ExitPlanMode`。
- `AgentDispatchTool` 不再在描述里拼接配额上限和 `rejected` 教程；
  配额/深度/并发拒绝通过结构化错误返回，由错误文本说明下一步。
- 系统提示 `BACKGROUND_TASK_GUIDANCE` 与 `AGENT_DISPATCH_GUIDANCE` 逐条核对：
  - 保留“后台完成会自动回传，完成后可继续”的原则；
  - 从 `BACKGROUND_TASK_GUIDANCE` 删除 `AgentList` 作为后台查询/等待手段的轮询引导；
  - `AgentList` 工具本身保留，工具描述明确“只用于按需查看直接子 Agent 状态，
    不要为了等待后台完成而轮询”；不改其参数、执行逻辑和返回结构；
  - 不把 Cute 特有的续跑细节重复堆到全局提示中，避免和工具返回值互相打架。

## 4. 后台派发生命周期设计

### 4.1 `launch -> run | start` 分叉

在 `SubAgentRunner` 上方明确派发入口，语义对齐 ZCode：

- `launch(parentContext, request)`：按 `run_in_background` 选择 `run` 或 `start`。
- `run`（前台）：注册运行快照 → 启动子会话 → 等待完成 →
  更新终态任务/事件 → 返回 `AgentCompletedOutput`。前台仍需保留 Cute 当前的阻塞、
  取消传播、并发许可和账本绑定行为。
- `start`（后台）：分配 `agentId`/`childSessionId` → 注册 background task →
  `tryClaimAgentRun` + 树配额占位 → 在虚拟线程启动子会话 →
  **等待 `readyGate`** → 返回 `AgentBackgroundedOutput`。

`BackgroundSubAgentExecutor` 不再自己复制一套“注册任务 + 启动 + 返回 ACK”的逻辑；
它只负责后台线程调度、任务表/Inbox/通知/UI 结算，或者直接调用新的 `SubAgentRunner.start`。

### 4.2 子会话 ready gate

新增 `SubAgentReadyGate`（`CompletableFuture<Void>` 或等价结构），触发点与 ZCode 对齐：

- 子会话身份持久化成功（`ensureChildSessionPersisted`）后；
- `subagent_start` 事件或等价父子身份绑定完成后；
- 子会话执行上下文真正可接受取消/消息之前。

失败路径必须统一回收：

- 子会话落库失败 / setup 异常 / 父 run 已取消 / 执行器拒绝：
  - `readyGate` 以异常结束；
  - 撤销 `tryClaimAgentRun`；
  - 释放树配额、移除 registry task、清空 mailbox；
  - 不写“已启动”ACK，不留下 running 假象。
- 取消或停止在 ready 前到达：必须唤醒 `readyGate` 的失败分支，避免父线程永久等待。

新增测试必须覆盖：

- setup 失败时 `Agent` 调用返回错误，且 registry 中没有残留 running task；
- 子会话落库慢于线程调度时，ACK 一定晚于落库/ready；
- ready 前收到取消时不会返回 `async_launched`。

### 4.3 生命周期对象与运行时状态（不落临时文件）

参考 ZCode `createSubagentLifecycle`，在 Cute 中引入等价 `SubAgentLifecycle`，但只保留运行时需要的身份与时间信息：

- `agentId`
- `childSessionId`
- `profile/agentType`
- `startedAt`
- `backgroundTaskId`

**明确不移植**：

- 不创建 `${java.io.tmpdir}/cute-agents/...` 目录；
- 不写 `metadata.json`、`output.txt`、`task.output`；
- 不新增 `AgentArtifactStore`；
- 不新增 `outputFile` / `canReadOutputFile` 字段。

Cute 已有完整的持久化与投影链路，直接作为唯一事实源：

- `RuntimeBackgroundTask` / background task 表：任务身份、状态（running/completed/failed/stopped/lost）、
  agentId、childSessionId、description、错误、工具次数、耗时；
- `RuntimeBackgroundTaskRegistry`：进程内任务注册、配额与占位释放；
- `SessionInboxItem` / `BackgroundTaskWakePort`：跨 run/重启补投与唤醒；
- `subagent_start` / `subagent_end` 事件：父子身份与前端实时投影；
- `BackgroundTaskUiSettlementPort`：前端任务卡终态结算。

引入文件产物只会把同一份状态再写一遍，并带来临时目录清理、跨平台路径、文件权限和旧文件残留问题，
因此本次只对齐 ZCode 的状态判别与生命周期，不复刻它的文件查询机制。

### 4.4 终态收尾与完成通知

后台完成、失败、停止统一走一个幂等 `finalizeBackground(...)`：

1. 若任务已是终态，直接返回，避免重复覆盖；
2. 更新 `RuntimeBackgroundTask` 为 terminal 状态，记录 `output/error/usage/endedAt`；
3. 生成 `TaskNotification` 并入队（进程内通知 + Session Inbox 持久通知）；
4. 发 `subagent_end` / background completed UI settlement 事件；
5. 释放树配额和 agentId 占位；
6. 按新的账本语义结算（见 4.5）。

`BackgroundTaskNotificationFormatter` 改为 ZCode local_agent XML 的 Cute 无文件版本：

```xml
<task-notification>
<task-id>...</task-id>
<tool-use-id>...</tool-use-id>
<status>completed</status>
<summary>Agent general-purpose task "..." completed.</summary>
<result>...</result>
<error>...</error>
<usage><subagent_tokens>123</subagent_tokens><tool_uses>4</tool_uses><duration_ms>5000</duration_ms></usage>
</task-notification>
```

约束：

- 不输出 `<output-file>`，因为 Cute 不生成 Agent 输出文件；
- local_agent 通知不再输出 `agent-id`、`child-session-id` 等 ZCode 没有的模型可见标签；
  这些身份仍保留在 `TaskNotification` 内部记录中，供 UI、Inbox、唤醒使用。
- `status` 使用 `completed | failed | stopped`；
- `summary` 对齐 ZCode：`Agent <agentType> task "<description>" <status>.`，
  失败时追加与 `<error>` 一致的原因；
- `usage` 使用 ZCode 内嵌标签形式，不再使用 `tools=..., duration=...ms`。
- 120k 截断上限和 XML 转义保持一致。

### 4.5 账本与回放语义

这是本次对齐最容易“改了模型文本却把历史回放搞坏”的地方，必须单独设计。

**目标语义（对齐 ZCode）：**

- `Agent(run_in_background=true)` 的 tool call 在返回 `async_launched` 时已经完成；
  工具调用账本记录这次返回（`tool_result` = async ACK，`llm_observation` = 模型实际读到的文本），
  工具调用状态为成功，而不是一直停在 RUNNING。
- 后台子 Agent 的执行状态由 `RuntimeBackgroundTask` / background task 表 / `subagent_end` 事件独立承载；
  最终结果通过通知回传，不回写/覆盖最初那条 tool call 的 JSON。
- `ToolLedgerRecorder` 不再用 `isBackgroundAckObservation` 把 ACK 伪装成 RUNNING；
  同时提供旧历史只读判定（旧记录里 `run_in_background == true` 且 `status == "running"` 仍能还原）。

**兼容读取：**

- 旧历史可能有两种形状：
  1. 后台 ACK 被保持 RUNNING，随后终态覆盖成 completed/failed；
  2. 旧中文 observation 文本。
- 前端回放/replay 只读适配器按以下顺序还原：
  - 优先读新的 structured `async_launched` + background task/subagent_end 事实；
  - 若 `tool_result` 是旧 `run_in_background` 形状，按旧逻辑解析；
  - 若只有旧中文文本，按兼容解析器提取 `agentId`、`status`、正文。
- 新写入不产生旧形状；不再向旧字段写双份数据。

**需要同步检查的投影：**

- `SessionProjectionService` / `ConversationHistoryReplayService` 对 `SUBAGENT` 行的投影；
- `ToolLedgerRecorder` 的 `finish(...)`、后台终结结算、`settlePersistedParentLedger`；
- `BackgroundSubAgentExecutor` 中 `persistLedgerSettlement` 和 `emitBackgroundSettlement`
  是否还需要改写父工具行，还是只更新 task/UI settlement；
- `BackgroundRunReconciler`、`RunSettlementWatchdog` 对 background task 终态的判断。

## 5. 外围控制工具对齐

### 5.1 `SendMessage`

输入 schema 对齐 ZCode `send-message.ts`：

- `to`：必填，目标 `agentId`（格式 `agent_<uuid>`，Cute 沿用自身 ID 前缀策略）。
- `summary`：必填，5-10 个词的展示摘要，不再可选。
- `message`：必填，纯文本内容，保留长度上限保护（如 20,000 字符）。

输出契约：

```json
{
  "status": "success",
  "messageId": "msg_xxx",
  "agentId": "agent_xxx",
  "delivery": "queued",
  "message": "...",
  "taskId": "agent_xxx"
}
```

- `delivery` 取值对齐：`queued | steered | resumed_background`。
  - Cute mailbox 在下一 tool round 消费：映射为 `queued`（如确实能区分立即注入，则可映射 `steered`）；
  - WAITING/已终态唤醒：映射为 `resumed_background`，带 `taskId`；
- ZCode 的 `outputFile?` 是可选字段；Cute 不生成 Agent 文件，因此不返回该字段。
- 失败时返回 `status: "failed"`、`messageId`、`agentId?`、`error`；
  不再返回 `ok: false` / `to` 等旧字段给模型。
- 模型文本投影也按 ZCode 输出 `message`，不要拼接旧 `agentId/queued` 调试行。
- Cute 的所有权校验（只能联系直接子 Agent）、WAITING 持久化注入、mailbox 满/关闭竞态
  全部保留在内部，但统一翻译成上面的 provider result。

### 5.2 `TaskStop`

对齐 ZCode `task-stop.ts`：

- 输入主字段改为 `task_id`。对 local_agent，`task_id` 即 `backgroundTaskId`/`agentId`。
- 输出对齐：

```json
{
  "message": "Stopped agent agent_xxx.",
  "task_id": "agent_xxx",
  "task_type": "local_agent",
  "command": "...optional"
}
```

- 模型可见 schema 不再暴露 Cute 的 `recursive`；如果需要“停止整棵子树”，
  保留给用户停止/内部 cancel 路径，或作为非模型面能力，不混入 Agent 派发契约。
- 为旧历史兼容，内部执行器可以识别旧参数 `agent_id`，但工具描述和 schema 只提供 `task_id`。
- 任务不存在、非运行态、非直接子 Agent 的校验继续保留，返回结构化错误。

### 5.3 `AgentList` / `TaskOutput`

- ZCode 已将 `TaskOutput` 标为 deprecated，并明确禁止模型读取 local_agent 输出文件轮询；
  Cute 已在迁移 `20261124_remove_retired_tools.sql` 中退役 `TaskOutput`，本次只需确认不在模型工具列表重新出现。
- `AgentList` 完整保留，不降级、不隐藏、不改执行逻辑：
  - 不修改 `AgentListTool.execute`、`toParams`、返回字段、所有权过滤、limit/includeTerminal 逻辑；
  - 不修改 `CuteConfig` 默认工具列表、`application-prod.yml` 工具列表、`AgentToolCollectionFactory` 注册逻辑；
  - 不修改 `AgentListToolTest` 的行为断言。
- 只做两处提示层调整：
  1. 从 `AgentPrompt.BACKGROUND_TASK_GUIDANCE` 删除“查询直接子 Agent 用 AgentList”这类轮询引导；
     后台等待只强调“完成结果自动回传，不要轮询”。
  2. 在 `AgentListTool.getDescription()` 中明确：“只读查询当前 Agent 直接派发的子 Agent；
     用于用户明确询问状态或需要恢复子 Agent 身份时按需查询；后台完成会自动通知，
     不要为了等待结果反复轮询。不唤醒、不停止；唤醒用 SendMessage，停止用 TaskStop。”
     不改工具名称、参数和返回结构。

## 6. 前端适配

### 6.1 `ui/src/utils/chat/subagent.ts`

1. `SubAgentDisplay.status` 仍保持 UI 内部词汇 `running | completed | failed | cancelled | unknown`，
   但解析规则新增：
   - observation / structured result 中 `status === "async_launched"` 或 `isAsync === true`
     → 映射为 `running`；
   - `content` 既兼容 `string`，也兼容 ZCode `Array<{type:"text",text}>`，拼接 text 块；
   - `agentType`、`description`、`prompt`、`agentId`、`childSessionId`、`childRequestId`
     从结构化结果/任务字段读取；
   - 新增读取 `backgroundTaskId`、usage/tokens；
   - 旧的 `run_in_background === true` 仍作为后台标记兼容。
2. `isRunInBackgroundAgent`：
   - 新协议：`status === "async_launched"` 或 `isAsync === true` 或存在 `backgroundTaskId`；
   - 旧协议：继续接受 `run_in_background === true` 和旧文本正则，用于历史回放。
3. `parseAgentObservation`：
   - 保留旧 `key=value` 头解析；
   - 新增 ZCode 文本 fallback：识别 `agentId: ...` 行、
     `Async agent launched successfully.`、`<usage>...</usage>`、空输出提示；
   - 结构化 JSON 永远优先于文本解析。
4. 终态锁 `isTerminalSubAgentPhase` 与 `resolveSubAgentDisplay` 保持单向终态：
   `subagent_end` 已落终态后，迟到的 `async_launched` / `running` 不能把卡改回运行中。
5. `buildSubAgentAction` / `buildSubAgentMarkdown` 对 `async_launched` 展示为后台运行中，
   `SendMessage` resume 的展示与新的 `delivery: resumed_background` 对齐。

### 6.2 投影与组件

检查并同步：

- `ui/src/utils/chat/agentRuntimeProjector.ts`：`mapAgentPhase`、`projectSubAgentItems`、
  `runInBackground`、`backgroundTaskId` 透传。
- `ui/src/conversation/render/conversationToolTask.ts`：由新状态解析推导 `subAgentPhase`。
- `ui/src/components/Dialogue/tools/SubAgentToolCall.tsx`：
  - 后台 chip 继续显示，但判断依据加入 `status=async_launched`；
  - 详情面板能展示后台任务 ID / usage（若现有 UI 有对应位置，避免新增无意义字段）。
- `SendMessage` / `TaskStop` 工具卡参数渲染：
  - `SendMessage` 展示必填 `summary`、`to`、`message`；
  - `TaskStop` 展示 `task_id`，兼容旧历史 `agent_id`；
  - 投递结果展示 `queued/steered/resumed_background`。
- 历史回放与实时流使用同一套 `resolveSubAgentDisplay`，不新增第二套解析分支。

## 7. 逐文件迁移清单（施工单）

本节把“要对齐 ZCode”拆到具体文件，实施时按表施工；未列出的文件原则上不触碰。

### 7.1 契约、profile 与模型输出

| 文件 | 移植内容 | 注意点 |
|---|---|---|
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java` | `buildDescription` 改为 ZCode 结构；参数描述对齐；前台/后台出口分别返回 `completed` / `async_launched`；移除模型可见 `resume_agent_id` 提示 | 保留内部配额/深度校验，但改为结构化错误，不写进工具描述 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentToolDescriptionBuilder.java`（新增） | 生成 `Available agent types and the tools they have access to` 和 `## When to use` | 不生成 `CreateWorkflow` 句子；工具清单按子 Agent 策略过滤 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentOutputFormatter.java`（新增） | 实现 ZCode `formatAgentOutputForModel` 两个分支 | completed 的正文/usage 与 async_launched 的“无输出文件”分支对齐；不生成 `output_file` |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentDefinition.java` | 增加 provider-facing 工具清单/有效工具计算能力 | 不改内部权限字段语义；空集合仍表示不允许任何工具 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRegistry.java` | profile 描述和 effective tools 供描述生成器读取；保持 `general-purpose` 默认 | 子 Agent 统一剔除 `EnterPlanMode`/`ExitPlanMode` |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java` | `Agent` 分支委托 `AgentOutputFormatter`；`SendMessage`/`TaskStop` 投影对齐新输出 | 旧 `projectAgent` 的 `status/running/run_in_background` 拼接不再用于新结果 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentObservationBuilder.java` | 收缩为内部任务/UI 载荷构建器 | 不再把内部字段当作模型 ACK 协议 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentResult.java` | 保留内部执行结果语义；补充适配 provider DTO 所需字段（如存在真实 token 用量） | 不改动子会话身份/记忆字段；不伪造 `totalTokens` |

### 7.2 生命周期与通知（不新增临时文件）

| 文件 | 移植内容 | 注意点 |
|---|---|---|
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentLifecycle.java`（新增） | 承载 `agentId/childSessionId/profile/startedAt/backgroundTaskId` | 不包含文件路径；前后台共用同一生命周期对象 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java` | 暴露 `launch -> run \| start`；前台/后台统一生命周期；在子会话持久化与身份绑定后触发 ready 回调；后台失败释放占位 | 保持现有前台同步调用、取消传播、并发许可与 working memory 行为 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java` | 删除重复的“注册后立刻返回 ACK”；改为调用统一后台 start；统一完成/失败/停止 finalize；不再覆盖父工具调用终态 | 保留 Task 表、Session Inbox、wake、UI settlement、补投与重启恢复；不写文件 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTask.java` | 确认终态幂等、`backgroundTaskId` 身份和 usage 字段承载 | 不增加文件路径字段 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java` | 配合 lifecycle 做终态更新幂等；保持配额/占位释放语义 | 不改已有并发上限和树配额算法 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/TaskNotification.java` | 内部保留 agentId/childSessionId/usage 事实 | 不承载文件路径；内部字段不等于模型 XML 标签 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/BackgroundTaskNotificationFormatter.java` | 改为 ZCode `local_agent` XML 的无文件版本：`task-id/tool-use-id/status/summary/result/error/usage` | `usage` 使用 `<subagent_tokens>/<tool_uses>/<duration_ms>`；不输出 `output-file`、`agent-id/child-session-id` |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java` | 确认 Agent 成功/失败分支不把旧内部字段重新包装回模型结果 | 只做适配，不改变其他工具的执行语义 |

### 7.3 账本、回放与平台接入

| 文件 | 移植内容 | 注意点 |
|---|---|---|
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolLedgerRecorder.java` | 移除“解析 `run_in_background=true` 就保持 RUNNING”的新写入特判；后台 ACK 在工具调用层按成功返回记录 | 旧历史仍通过只读兼容判定识别 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java` | 终态不再用最终结果覆盖父 Agent tool result；只更新 task/subagent 事件与 UI settlement | 与 `ToolLedgerRecorder` 同轮改，避免双事实源 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java` | 新协议按 `async_launched` + background task/`subagent_end` 还原卡片；旧协议保留兼容读取 | 不改数据库 schema；旧数据不需要迁移脚本 |
| `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java` | 实时/历史投影读取新 task 字段与终态事件 | 与前端使用同一语义，不新增第二套状态字段 |
| `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/SubAgentSessionPortAdapter.java` | 确认子会话落库回调能触发 ready gate 与 `subagent_start` | 落库失败必须传播到 start 失败分支 |
| `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CuteRuntimeAutoConfiguration.java` | 本次不新增文件存储 bean；如统一适配器需要装配，只做最小接线 | 后台状态继续走现有 task/Inbox/SSE 组件 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java` | 仅当历史 VO 需要透传 `backgroundTaskId/usage` 时调整 | 以现有 VO 结构为前提，不为加字段而加字段 |

### 7.4 外围控制工具与提示

| 文件 | 移植内容 | 注意点 |
|---|---|---|
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/SendMessageTool.java` | `summary` 改必填；输出改为 `status/messageId/agentId/delivery/message/taskId`；内部 mailbox/WAITING/已终态路径映射为 `queued/steered/resumed_background` | 保留直接子 Agent 所有权校验；不返回 `outputFile` |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskStopTool.java` | 模型面输入改为 `task_id`；输出对齐 `message/task_id/task_type/command` | 旧历史 `agent_id` 只做内部兼容；`recursive` 不再暴露给模型 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/AgentListTool.java` | 仅更新 `getDescription()`：明确用于按需查看直接子 Agent 状态，不要为了等待完成反复轮询 | **不改** `getName/toParams/execute`、返回结构、所有权、limit/includeTerminal 逻辑 |
| `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/AgentPrompt.java` | `BACKGROUND_TASK_GUIDANCE` 删除 `AgentList` 轮询引导；后台完成自动回传；保留工作区安全边界提示 | 不改 `PlanSolvePrompt` 对 `AgentList` 的只读说明；不删除工具注册和配置 |

### 7.5 前端

| 文件 | 移植内容 | 注意点 |
|---|---|---|
| `ui/src/utils/chat/subagent.ts` | 识别 `async_launched/isAsync`；解析 `content` 数组；读取 `backgroundTaskId/usage`；新增 ZCode 文本 fallback；保留旧历史解析 | `SubAgentDisplay.status` 内部仍用 `running` 表示后台运行，避免 UI 全链路改词 |
| `ui/src/utils/chat/agentRuntimeProjector.ts` | `mapAgentPhase`、`projectSubAgentItems` 透传新字段 | 保持终态单向锁，迟到 running 不能覆盖 `subagent_end` |
| `ui/src/conversation/render/conversationToolTask.ts` | `subAgentPhase` 从新显示状态推导 | 与名册/详情面板同源 |
| `ui/src/components/Dialogue/tools/SubAgentToolCall.tsx` | 后台判定加入 `async_launched`；展示运行中/完成/失败/停止（如详情区已有位置可展示 backgroundTaskId/usage） | 不新造无意义 UI 字段，不展示文件路径 |
| `ui/src/utils/chat/toolCalls.ts`、相关工具卡渲染 | `SendMessage` 展示必填 summary 和 delivery；`TaskStop` 展示 `task_id` 并兼容旧 `agent_id` | 旧历史仍可读 |

### 7.6 施工依赖顺序

```text
Phase 0 契约 golden tests
  ↓
Phase 1 provider DTO / 描述 / 模型文本
  ↓
Phase 2 SubAgentLifecycle / ready gate / launch-run-start
  ↓
Phase 3 完成通知 / 终态 finalize
  ↓
Phase 4 账本与历史回放解耦
  ↓
Phase 5 SendMessage / TaskStop / AgentList 描述与后台提示
  ↓
Phase 6 前端投影与交互
  ↓
Phase 7 文档同步与 check-docs
```

禁止倒序施工：例如先改前端解析、或先改通知 XML 而不改生命周期，会制造难以定位的中间态。

## 8. 分阶段实施步骤

### Phase 0：先写 golden tests 冻结目标

在任何生产代码修改前，先补测试锁定 ZCode 契约，避免实现过程再次漂移：

- `AgentDispatchContractTest`（新增）：
  - 输入 JSON schema 的 required 和参数描述快照；
  - description 在 1 个/多个 profile 下的完整文本快照；
  - `AgentCompletedOutput` / `AgentBackgroundedOutput` 字段集合和类型；
  - async_launched 模型文本固定走“告诉用户并结束本轮”分支，不出现 `output_file` / `outputFile`；
  - 空输出、含 token、无 token 的 `<usage>` 文本快照。
- `BackgroundTaskNotificationFormatterTest`（新增/扩展）：
  - local_agent completed/failed/stopped XML 逐字快照；
  - 不包含 `<output-file>`；
  - XML 转义与 120k 截断。
- `SubAgentReadyGateTest`（新增）：
  - 落库失败、setup 失败、ready 前取消、ready 前完成等竞态。
- `BackgroundSubAgentExecutor` / `SubAgentRunner` 生命周期测试：
  - 后台 ACK 返回时 `childSessionId` 已落库、task registry 状态正确；
  - 后台启动/结束/失败/停止都只更新任务表、Inbox 和事件，不产生临时文件。
- `AgentList` 保护测试：
  - 既有 `AgentListToolTest` 的参数、返回结构和行为断言保持不变；
  - 新增描述/提示断言：后台提示不再引导轮询 `AgentList`，工具描述明确按需查询。
- `ToolLedgerRecorder` / 回放测试：
  - 新 async ACK 的工具调用是成功完成，后台任务独立 running；
  - 旧 `run_in_background` 历史仍可回放。
- `ui/src/utils/chat/subagent.test.ts`：
  - `async_launched` → running；
  - content blocks；
  - legacy run_in_background 兼容；
  - 终态单向锁。

Phase 0 验证方式：先让新增测试按当前代码失败（红），再进入实现。

### Phase 1：统一 provider-facing 契约与工具描述

改动文件：

- `AgentDispatchTool.java`
  - 重写 `buildDescription` 为 ZCode 结构；
  - 参数 schema/描述对齐 ZCode；
  - 出口改为新 DTO/Map，前台返回 completed，后台调用新的 `start`；
  - 移除 `resume_agent_id` 作为模型可见提示（如内部仍要拦截旧调用，保留兼容报错即可）。
- `SubAgentDefinition.java` / `AgentToolDescriptionBuilder`（新增）
  - 生成 profile 工具清单和 `Available agent types...` 文本。
- `AgentOutputFormatter`（新增）
  - 实现 ZCode `formatAgentOutputForModel` 两个分支；
  - `ToolObservationFormatter` 对 `Agent` 的投影改为调用它，或移除旧 `projectAgent` 分支。
- `SubAgentObservationBuilder.java`
  - 改为只服务内部 task/UI；不再直接决定模型可见字段。

验证：

- Phase 0 的契约/文本测试通过；
- `ToolObservationFormatterTest`、`SubAgentDispatchTest` 更新后通过。

### Phase 2：拆分生命周期并加入 ready gate

改动文件：

- `SubAgentRunner.java`
  - 提取生命周期/身份创建；
  - 暴露 `launch`、`run`、`start` 语义；
  - 将子会话持久化、身份绑定、`subagent_start` 后的 ready 回调暴露给 `start`。
- `SubAgentLifecycle.java`（新增）
  - 只承载身份与启动时间，不包含文件路径。
- `BackgroundSubAgentExecutor.java`
  - 删除/收缩重复的提交逻辑，改为调用 `SubAgentRunner.start` 或通过统一生命周期调度；
  - 保留任务表、Inbox、UI settlement、持久化补投。
- `SubAgentContextFactory.java` / `SubAgentOwnershipResolver.java`
  - 确认 `agentId`、`childSessionId`、`backgroundTaskId` 使用同一身份。
- `BackgroundSubAgentExecutor` 的 `RejectedExecutionException`、配额拒绝、取消路径统一走失败回收。

验证：

- `SubAgentRunnerLifecycleTest`、`SubAgentDispatchTest`、`BackgroundSubAgentClaimTest`、
  `BackgroundSubAgentPersistedCompletionTest`、`BackgroundSubAgentCancelledSettlementTest`
  更新并通过；
- 新增 readyGate 竞态测试全部通过。

### Phase 3：完成通知与终态结算

改动文件：

- `BackgroundTaskNotificationFormatter.java`
  - 改成 ZCode local_agent XML；
- `TaskNotification.java`
  - 内部保留携带 agentId/childSessionId/usage 的完整事实，formatter 只输出 ZCode 标签；
- `BackgroundSubAgentExecutor.java`
  - 完成/失败/停止统一 finalize：更新 task → 入队通知 → 发事件 → 释放配额；
  - 不再在终态重复写入或覆盖模型 ACK 工具结果；
- `RuntimeBackgroundTask.java` / `RuntimeBackgroundTaskRegistry.java`
  - 补终态幂等保护；不增加文件字段；
- `BackgroundRunReconciler` / `RunSettlementWatchdog` / `SettlementRequest`
  - 适配新终态与 ACK 语义，确认崩溃恢复仍能找到 task 和通知。

验证：

- 通知快照（无 `<output-file>`）、终态幂等、失败/停止/重启恢复测试通过；
- 旧后台完成测试断言按新契约更新，不保留旧字段。

### Phase 4：账本与历史回放迁移

改动文件：

- `ToolLedgerRecorder.java`
  - 移除 `isBackgroundAckObservation` 驱动的 RUNNING 特判；
  - 统一记录 provider-facing tool result 与模型 observation；
- `BackgroundSubAgentExecutor.java` 中 `persistLedgerSettlement` / `settlePersistedParentLedger`
  - 不再把终态结果覆盖回父 Agent 工具调用行；
  - 改为更新 background task/subagent 事件/UI settlement；
- `SessionProjectionService`、`ConversationHistoryReplayService`、相关 VO
  - 新协议读取 `async_launched` + task/subagent_end；
  - 旧协议通过兼容读取 adapter 还原；
- `ExecutionLedgerFixtureFactory` 及相关测试
  - 增加新旧两种历史 fixture。

验证：

- 刷新页面/重启后，后台 Agent 卡仍显示运行中，完成后通过事件/通知切换终态；
- 旧历史数据无需迁移脚本即可正常展示；
- ledger 中工具调用不再出现“已成功返回 async_launched，但账本仍 RUNNING 直到终态覆盖”的矛盾状态。

### Phase 5：控制工具对齐

改动文件：

- `SendMessageTool.java`：必填 `summary`、新输出字段、内部 delivery 映射；
- `TaskStopTool.java`：`task_id` 输入、ZCode 输出字段、保留内部所有权校验；
- 工具描述/投影：`ToolObservationFormatter.projectSendMessage/projectTaskStop` 对齐新文本；
- `AgentListTool.java`：只修改 `getDescription()`，明确按需查询、不要为等待结果轮询；
  **不改**参数、执行逻辑、返回结构、所有权和限制逻辑。
- `AgentPrompt.java`：只从 `BACKGROUND_TASK_GUIDANCE` 删除 `AgentList` 轮询引导；
  不修改 `CuteConfig`、`application-prod.yml`、`AgentToolCollectionFactory`、`PlanSolvePrompt`。
- 相关测试：`SendMessageToolTest`、`AgentListToolTest`、`SubAgentDispatchTest`。

验证：

- 运行中注入、mailbox 满、WAITING 持久化、已终态 resume 四条路径都返回 ZCode 形状；
- `TaskStop` 使用 `task_id` 能停止，旧历史 `agent_id` 仍只读兼容；
- 后台任务提示不再引导轮询 `AgentList`；`AgentListTool` 原行为测试全部通过。

### Phase 6：前端投影与交互

改动文件：

- `ui/src/utils/chat/subagent.ts` 及 `subagent.test.ts`
- `ui/src/utils/chat/agentRuntimeProjector.ts` 及测试
- `ui/src/conversation/render/conversationToolTask.ts` 及测试
- `ui/src/components/Dialogue/tools/SubAgentToolCall.tsx`
- `SendMessage` / `TaskStop` 相关工具卡渲染与 `toolMeta`（如涉及）

验证：

- 前端单测覆盖新旧协议；
- 实际页面验证：
  - 前台 Agent 完成卡片；
  - 后台 Agent 启动后显示运行中，完成后自动更新；
  - 刷新后仍能从历史恢复后台运行/完成状态；
  - `SendMessage` 续跑和 `TaskStop` 停止后的卡片状态。

### Phase 7：文档同步

代码完成后同步更新受影响文档（不能只改代码）：

- `docs/reference/tool-catalog.md`：Agent / SendMessage / TaskStop 输入输出契约与模型文本。
- `docs/architecture/collaboration-mode-and-agent-profile.md`：profile 格式、子 Agent 工具策略、派发链路。
- `docs/architecture/timeline-render-contract.md`：`async_launched`、任务状态、历史兼容投影。
- `docs/architecture/frontend-architecture.md`：前端解析和终态锁规则（如其中记录）。
- `docs/reference/event-catalog.md`：如 `subagent_start/subagent_end` 增加 `backgroundTaskId`/usage 字段。
- `docs/reference/test-suite-map.md`：新增契约、readyGate、通知、账本兼容测试映射。
- `docs/product/capability-map.md` / `docs/product/feature-matrix.md`：用户可见的后台 Agent 生命周期说明（如有变化）。
- `docs/architecture/known-drift.md`：登记旧计划/旧文档中已失效的自定义字段说明，避免后续 Agent 按旧契约实现。

## 9. 验证命令与成功标准

### 9.1 Java 测试

仓库根目录有 `pom.xml`，无 `mvnw.cmd`。实施时按现有环境运行 Maven，例如：

```powershell
mvn -pl Cute-agent-domain -am -Dtest=ToolObservationFormatterTest,SubAgentDispatchTest,SubAgentRunnerLifecycleTest,BackgroundSubAgentClaimTest,BackgroundSubAgentCancelledSettlementTest,SendMessageToolTest -Dsurefire.failIfNoSpecifiedTests=false test
```

Phase 0 新增测试后，再跑受影响模块的完整测试：

```powershell
mvn -pl Cute-agent-domain,Cute-agent-case,Cute-agent-app -am test
```

### 9.2 前端测试与类型检查

```powershell
npm --prefix ui run test -- src/utils/chat/subagent.test.ts src/utils/chat/agentRuntimeProjector.test.ts src/conversation/render/conversationToolTask.test.ts
npm --prefix ui run lint
npm --prefix ui run build
```

### 9.3 文档检查

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：

- 所有新增/修改测试通过；
- 旧历史 fixture 回放测试通过；
- 浏览器实际验证前台/后台 Agent、SendMessage、TaskStop 和刷新恢复；
- `check-docs.ps1` 输出 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 10. 兼容、风险与回滚边界

### 10.1 兼容策略

- **写入只保留一套新契约**：不再向后端写入 `run_in_background`、`status: running`、
  `agentCreated/resumable/retryable` 这类模型 ACK 字段。
- **读取保留旧历史适配**：前端/回放只看旧数据的兼容解析，不要求数据库迁移。
- **Cute 独有能力不下架到不可用**：
  - 树配额、树深、并发、workspace 写目录隔离仍保留；
  - mailbox、WAITING、Session Inbox 唤醒仍保留；
  - `AgentList` 的参数、执行逻辑、返回结构和注册状态全部保留；
  - 只改变对外暴露的模型契约和工具描述。
- **不新增文件产物**：不创建临时目录，不写 `metadata.json`/`output.txt`/`task.output`，
  不返回 `outputFile`/`canReadOutputFile`；运行状态继续使用现有任务表、Session Inbox、SSE 和 UI 投影。

### 10.2 主要风险

1. **账本语义切换影响历史时间线**
   - 风险：前端依赖 ledger 行终态展示子 Agent 卡片。
   - 控制：先补新旧历史回放测试，再切换 `ToolLedgerRecorder`；确保 `subagent_end`/background task 能独立驱动终态。
2. **ready gate 引入启动等待导致父 turn 卡顿**
   - 风险：子会话持久化慢时 `Agent` 工具调用等待。
   - 控制：ZCode 本身就是这样设计，等待有上限并受取消信号约束；setup 失败立即释放占位并返回错误。
3. **前端历史数据缺少新字段**
   - 风险：旧记录没有 `content` 数组、`isAsync`、`backgroundTaskId`。
   - 控制：`subagent.ts` 双解析，优先结构化、再旧文本 fallback，不改变旧终态锁。
4. **保留 `AgentList` 后模型仍可能轮询**
   - 风险：模型看到工具列表后仍可能把它当作等待手段。
   - 控制：不改工具逻辑，但删掉后台提示中的轮询引导，并在工具描述中明确“按需查询，不要为等待结果轮询”；
     同时通过测试锁定提示文本，完成通知继续承担后台结果回传。

### 10.3 回滚边界

- 每个 Phase 独立可编译、可测试；实现时按 Phase 分提交或分批验证，
  但不为旧协议保留长期双写开关。
- 如 Phase 4（账本语义）出现无法在当轮收敛的回放问题，可单独回滚 Phase 4，
  保留 Phase 1–3 的模型契约/生命周期，不把整个改动推回零散补丁状态。

## 11. 已确认的移植决策

用户已确认按 ZCode 整体移植，以下三点作为本计划的实施基线，不再在实施阶段反复发散：

1. **模型可见契约对齐 ZCode，保留 Cute 的 AgentList**
   - `Agent` 的输入/输出判别、模型文本、通知结构按 ZCode 对齐，但不移植 `outputFile`/`canReadOutputFile`。
   - `AgentList` 保留原有全部能力：不隐藏、不降级、不改参数/执行逻辑/返回结构/注册配置；
     只从 `BACKGROUND_TASK_GUIDANCE` 删除轮询引导，并在工具描述中明确按需查询、不要为了等待结果轮询。
   - `TaskStop` 模型面只暴露 `task_id`，不暴露 Cute 的 `recursive`；
     整棵子树停止保留给用户停止/内部 cancel 路径。
   - 旧历史中的 `agent_id`、`run_in_background` 等形状只做只读兼容，不再作为新契约写入。
2. **账本采用 ZCode 语义**
   - 后台 `Agent` 工具调用以 `async_launched` ACK 完成，工具调用层记录这次返回；
   - 后台执行终态由 background task、`subagent_end` 事件和完成通知独立承载；
   - `ToolLedgerRecorder` 不再把 ACK 保持为 RUNNING，也不再在终态覆盖父工具调用行；
   - 历史回放保留旧数据只读适配，不做数据库迁移。
3. **不新增临时产物文件**
   - 不创建 `cute-agents/<sessionId>/<agentId>/` 临时目录，不写 `metadata.json`、`output.txt`、`task.output`，
     不新增 `AgentArtifactStore`；
   - 不返回 `outputFile` / `canReadOutputFile`，通知不带 `<output-file>`；
   - 后台任务状态统一复用 Cute 现有 background task 表、Session Inbox、`subagent_start/subagent_end` 事件和 UI settlement，
     避免同一事实存两遍。

## 12. 文档影响面

本计划本身落在 `docs/plans/active/2026-12-14-zcode-agent-dispatch-alignment-plan.md`。
实施代码时必须同步更新：

- `docs/reference/tool-catalog.md`
- `docs/architecture/collaboration-mode-and-agent-profile.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/frontend-architecture.md`
- `docs/reference/event-catalog.md`
- `docs/reference/test-suite-map.md`
- `docs/product/capability-map.md`
- `docs/product/feature-matrix.md`
- `docs/architecture/known-drift.md`

完成后运行 `scripts\check-docs.ps1`，并在最终说明中明确哪些文档已同步、哪些链接/基线提示仍存在。

## 13. 实施记录（2026-12-15）

### 13.1 已落地

- **模型契约**：`Agent` 使用 ZCode 对齐的 `completed` / `async_launched` 联合输出；模型文本走 ZCode 文本分支，后台固定无文件分支，不含 `outputFile` / `canReadOutputFile` / `output_file`。
- **统一派发入口**：`AgentDispatchTool` → `SubAgentRunner.launch` → `run`（前台）/ `start`（后台）；`SendMessage` 后台续跑复用 `SubAgentRunner.start`。
- **ready gate**：后台 `start` 等子会话落库、身份绑定并广播 `subagent_start` 后才返回 `async_launched`；setup 失败、ready 前取消、执行器拒绝会回收任务与占位并返回失败。
- **账本语义**：后台 ACK 即父工具调用完成；后台终态由任务表、Session Inbox、`subagent_end` 与完成通知独立承载，不再回写父工具调用行；旧历史只读兼容。
- **通知**：无 `<output-file>` 的 ZCode `task-notification` XML，`<task-id>` 为 agentId，`<usage>` 内嵌 `subagent_tokens` / `tool_uses` / `duration_ms`。
- **控制工具**：`TaskStop` 模型面只暴露 `agent_id`（子 Agent 的 `agentId`，不保留旧 `task_id` 别名，不解析 `recursive`）；`SendMessage` 必填 `to/summary/message` 并输出 `status/messageId/agentId/delivery/message/taskId`；`AgentList` 保留全部参数、逻辑、返回和注册，仅更新描述为按需查询并移除后台提示中的轮询引导。
- **token 用量**：子 run 真实 token 用量经 `AgentRunState` / LLM 账本 / background task 链路累计；新增可空列 `ai_agent_background_task.total_tokens` 与迁移 `20261214_background_task_total_tokens.sql`。
- **前端**：识别 `async_launched` / `isAsync` / `content` 块 / `backgroundTaskId` / `totalTokens` / `errorMsg`，兼容 ZCode 文本与旧协议；保留终态单向锁；`conversationToolTask` 保留子 Agent 字段并回退读取 `agent.errorMsg`；异步启动卡显示运行态与“后台” chip。
- **文档**：已同步工具目录、子 Agent 链路、运行时/后台契约、时间线渲染、前端架构、事件目录、数据库 Schema、产品能力/功能矩阵、已知漂移和测试映射。

### 13.2 验证结果

- 前端定向测试：5 个文件 65 项全部通过（`subagent`、`agentRuntimeProjector`、`conversationToolTask`、`rows`、`SubAgentToolCall`）。
- 前端改动文件 ESLint：0 错误；UI 生产构建通过（`tsc -b && vite build`）。
- 后端定向测试：domain 125 项、app 13 项、case 120 项全部通过。
- 后端全量测试（2026-12-15 复核）：`mvn test -DskipTests=false -Dskip.tests=false` 跨 5 个模块共 3384 项，0 failures、0 errors（`Cute-agent-domain` 1559、`Cute-agent-case` 277、`Cute-agent-infrastructure` 167、`Cute-agent-trigger` 178、`Cute-agent-app` 1203；3 项既有 skip）。此前 domain 12 项与 app 18 项失败均已逐项修复：绝大多数是测试仍停留在旧接口、旧字段或旧夹具，另修复了压缩摘要标题归一化和 domain 直接依赖 OkHttp 两处真实代码缺陷；受影响的架构与测试文档已同步。
- 文档检查：`scripts\check-docs.ps1` 输出 `failures: 0`、`broken links: 0`、`broken code anchors: 0`；仅保留既有 `stale verified commit` 等 warning。
