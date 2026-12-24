# 子 Agent 身份泄漏与配额拒绝修复计划

Status: implemented  
Date: 2026-11-30  
Scope: 修复 Agent 派发在配额拒绝后仍向模型暴露候选 `agentId`，导致模型错误调用 `SendMessage` 唤醒不存在的子 Agent；同时统一同步派发、后台派发、观察投影和续跑判定。

## 1. 背景与问题现象

同一个主会话中并行派发第 6 个子 Agent 时，Agent 工具返回：

```text
单个 Agent 的直接子节点已达上限 5
```

但主 Agent 实际收到的 observation 被拼成了：

```text
Error: 单个 Agent 的直接子节点已达上限 5

agentId: d13cc4f4487141fd (use SendMessage with to: 'd13cc4f4487141fd' to continue this agent)
status: failed
```

主 Agent 因此调用：

```text
SendMessage(to=d13cc4f4487141fd)
```

最终收到：

```text
无法唤醒子 Agent：未找到 agentId=d13cc4f4487141fd 的工作记忆
```

数据库核验结果：

- `d13cc4f4487141fd` 没有对应的 dialogue session。
- 没有对应的 dialogue run。
- 没有 working memory turn/message。
- 没有任何成功创建事实。
- 原始 Agent 工具拒绝原因为 `单个 Agent 的直接子节点已达上限 5`。

## 2. 已确认根因

### 2.1 配额检查晚于候选 ID 生成

`SubAgentRunner.run(...)` 当前先执行：

```text
newAgentId()
newChildSessionId(agentId)
reserveTreeAgent(..., agentId)
```

配额拒绝时，仍调用 `failed(agentId, childSessionId, ...)`，把尚未提交的候选身份放进失败结果。

相关代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java`

### 2.2 失败 observation 无条件输出 `agentId`

`SubAgentObservationBuilder` 当前无条件写入：

```java
body.put("agentId", result.getAgentId());
```

因此即使是“尚未创建”的失败结果，也会把候选 ID 交给模型。

相关代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentObservationBuilder.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentResult.java`

### 2.3 observation formatter 把失败 ID 误认为续跑入口

`ToolObservationFormatter.projectAgent(...)` 当前只检查 `agentId` 是否非空，就追加：

```text
use SendMessage ... to continue this agent
```

它没有区分：

- 已真实创建且可续跑的 Agent；
- 已创建但工作记忆不可恢复的 Agent；
- 配额拒绝前生成的候选 ID。

相关代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`

### 2.4 后台派发存在同类风险

`BackgroundSubAgentExecutor.submit(...)` 也会在配额检查前生成 `preferredAgentId`，并在以下失败数据中继续返回它：

- `quotaDeniedData(...)`
- `rejectedData(...)`
- `softBusy(...)`

需要分别处理“新 Agent 创建被拒绝”和“已有真实 Agent 并发操作被拒绝”，不能把两者共用一套提示。

相关代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java`

## 3. 修复目标

1. 配额拒绝、深度拒绝、父 run 已停止、参数无效等创建前失败，不向模型暴露 `agentId`。
2. 不存在的候选 ID 不得进入 child session、working memory、SSE、账本 observation 或 UI 续跑提示。
3. 真实创建成功的 Agent 仍保留原有 `SendMessage` 指导和续跑能力。
4. 已创建但没有可恢复工作记忆的 Agent，不再被提示为可续跑。
5. 后台派发与同步派发遵循同一身份生命周期和错误协议。
6. `SendMessage` 能区分“Agent 从未创建”和“Agent 已创建但无工作记忆”。
7. 不改变正常 Agent 派发、后台任务、TaskStop 和真实 Agent resume 的现有语义。

## 4. 核心设计：三种身份状态

### 4.1 候选身份

候选身份由运行时内部生成，用于尝试申请树配额：

```text
candidateAgentId
```

它只能存在于当前派发调用的局部状态中，在配额和创建前置条件通过前不得进入任何对外结果。

### 4.2 已创建身份

只有满足以下条件后，身份才升级为已创建：

1. 树配额申请成功。
2. 子会话身份成功落库，或后台任务已经成功登记为真实运行任务。
3. 子 Agent 的会话/任务定位信息可被运行时重新查询。

已创建身份才允许写入：

- `SubAgentResult.agentId`
- `childSessionId`
- `childRequestId`
- 后台任务记录
- 子 Agent SSE/账本关联

### 4.3 可续跑身份

已创建不等于可续跑。只有以下情况才设置 `resumable=true`：

- 目标 Agent 仍在运行，可以通过 mailbox 接收指导；或
- 目标 Agent 已结束，且存在可读取的工作记忆；或
- 明确存在其他可恢复的持久化续跑状态。

配额拒绝、创建前失败和没有工作记忆的终态不得设置 `resumable=true`。

## 5. 计划改动

### Step 1：收紧 `SubAgentResult` 身份语义

目标：失败结果不再靠“有没有字符串 ID”隐式表达生命周期。

建议增加结构化字段：

```java
private boolean agentCreated;
private boolean resumable;
private String errorCode;
private boolean retryable;
```

约束：

- `agentCreated=false` 时，`agentId`、`childSessionId`、`childRequestId` 必须为空。
- `resumable=true` 时，`agentCreated` 必须为 `true`。
- `errorCode` 使用稳定值，例如 `DIRECT_CHILD_LIMIT`、`MAX_DEPTH`、`PARENT_CANCELLED`、`CHILD_SESSION_PERSIST_FAILED`。
- `retryable` 只描述是否可以重新调用 `Agent` 或稍后重试，不代表可以调用 `SendMessage`。

新增内部工厂方法，避免每个失败分支自行决定是否带 ID：

```text
failedBeforeAgentCreated(...)
failedAfterAgentCreated(...)
completedCreatedAgent(...)
waitingCreatedAgent(...)
```

### Step 2：修复同步 `SubAgentRunner` 的提交顺序

目标：配额拒绝路径不泄漏候选 ID。

实施要点：

1. 保留内部 `candidateAgentId`，用于树配额原子预占。
2. `reserveTreeAgent(...)` 失败时返回 `agentCreated=false` 的 rejection 结果。
3. 不把 `candidateAgentId` 放入 `SubAgentResult`。
4. 子会话落库失败时也返回 `agentCreated=false`，并回滚对应树配额/占位。
5. 子会话成功落库后，才构造带 `agentCreated=true` 的运行结果。
6. 已经实际进入子 Agent 执行、但后续 LLM 或工具失败的路径，保留真实 `agentId`，但由 `memoryPersisted` 决定是否可续跑。

需要重点检查的前置失败路径：

- 父 `AgentContext` 为空。
- 深度超限。
- prompt 为空。
- 父 run 已停止。
- 父工具池为空。
- 工作记忆服务未注入的 resume 路径。
- 树配额拒绝。
- 并发许可等待中断。
- 子会话身份落库失败。

### Step 3：修复后台 `BackgroundSubAgentExecutor`

目标：后台创建与同步创建使用同一套身份协议。

#### 新 Agent 创建被拒绝

`quotaDeniedData(...)`、深度拒绝和执行器拒绝不得返回候选 `agentId` 或 `childSessionId`，应返回：

```json
{
  "ok": false,
  "status": "rejected",
  "agentCreated": false,
  "resumable": false,
  "retryable": true,
  "errorCode": "DIRECT_CHILD_LIMIT",
  "errorMsg": "单个 Agent 的直接子节点已达上限 5",
  "retryHint": "请等待已有子 Agent 结束后重新调用 Agent"
}
```

同时保证：

- `tryClaimAgentRun` 失败时正确释放必要的临时占位。
- `reserveTreeAgent` 失败时回滚树配额。
- 不注册 `RuntimeBackgroundTask`。
- 不创建 mailbox。
- 不发送 `subagent_start`。

#### 已有 Agent 的并发操作被拒绝

如果目标是已有真实 Agent，可保留真实 `agentId`，但不得把它解释成新的续跑成功：

```json
{
  "ok": false,
  "status": "busy",
  "agentId": "真实 agentId",
  "agentCreated": true,
  "resumable": false,
  "retryable": true,
  "message": "该子 Agent 正在启动或收尾，请稍后重试。"
}
```

### Step 4：收紧 `SubAgentObservationBuilder`

目标：观察结构与生命周期保持一致。

规则：

1. 只有 `agentCreated=true` 才输出 `agentId`。
2. 只有真实存在的 `childSessionId` 才输出该字段。
3. 只有真实启动过的 run 才输出 `childRequestId`。
4. 始终输出 `status`、`ok`、`agentCreated`、`resumable`、`retryable` 和 `errorCode`，便于模型区分状态。
5. 创建前拒绝结果不包含任何可被 `SendMessage` 或 UI 当作实体身份的字段。

### Step 5：修复 `ToolObservationFormatter`

目标：格式化器不再根据裸 `agentId` 自动制造续跑建议。

`projectAgent(...)` 只有在以下条件同时满足时才追加 `SendMessage` 续跑提示：

```text
agentCreated=true
agentId 非空
resumable=true 或当前状态明确为可指导运行中 Agent
```

不同状态的模型可见文案：

| 状态 | 模型可见结果 |
|---|---|
| 创建前被拒绝 | 直接说明拒绝原因和 retryHint，不出现 `agentId` |
| 已创建并运行中 | 可用 `SendMessage` 指导，不能说“唤醒” |
| 已完成且有记忆 | 可用 `SendMessage` 续跑 |
| 已完成但无记忆 | 明确“无法续跑”，建议重新调用 `Agent` |
| 已有并发操作 | “正在启动或收尾，请稍后重试”，不追加新的续跑动作 |
| 后台执行器拒绝 | 说明后台任务未创建，不出现 `agentId` |

### Step 6：强化 `SendMessage` 的目标存在性判断

目标：即使历史 observation、模型缓存或旧版本数据携带脏 ID，也不能把所有问题都归因于工作记忆。

建议区分：

1. **Agent 从未创建**

   ```text
   目标子 Agent 从未成功创建，无法唤醒；请重新调用 Agent。
   ```

2. **Agent 已创建但无工作记忆**

   ```text
   目标子 Agent 已创建，但没有可恢复工作记忆，无法续跑；请重新调用 Agent。
   ```

3. **工作记忆读取异常**

   ```text
   目标子 Agent 的工作记忆读取失败，请稍后重试；不要把读取异常当成记忆不存在。
   ```

目标解析应优先检查：

- 当前会话直接子 Agent 目录/后台任务记录。
- 子会话是否存在。
- 是否存在对应 run。
- 是否存在工作记忆。

不能只通过 `sub_{agentId}` 推导出来后直接查询 working memory。

## 6. 测试计划

### 6.1 同步派发测试

新增或扩展 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/` 下测试：

1. 直接子节点达到上限时：
   - `ok=false`。
   - `status=rejected`。
   - `agentCreated=false`。
   - `agentId` 缺失。
   - `childSessionId` 缺失。
   - 不创建子会话。
   - 不写 working memory。
2. 深度超限、父 run 停止、prompt 为空同样不泄漏身份。
3. 正常创建仍返回真实 `agentId` 和 `childSessionId`。
4. 已创建但 LLM 失败的 Agent 保留真实身份，并正确反映 `memoryPersisted` 与 `resumable`。

### 6.2 后台派发测试

扩展：

- `BackgroundSubAgentClaimTest`
- `BackgroundAgentLedgerStatusTest`
- `BackgroundSubAgentCancelledSettlementTest`

覆盖：

1. quota denied 不注册后台任务。
2. executor rejected 不返回候选 ID。
3. 已有真实 Agent busy 时保留真实 ID，但不提示错误续跑。
4. quota、claim、task register 任一步失败都正确回滚：
   - `agentRun` 占位。
   - 树存活名额。
   - mailbox。
   - 后台任务。

### 6.3 Observation 测试

扩展：

- `SubAgentObservationBuilderTest`
- `ToolObservationFormatterTest`
- `ToolExecutionPipelineObservationTest`

至少固定以下断言：

1. 创建前失败 observation 不包含 `agentId`。
2. 创建前失败 observation 不包含 `SendMessage` 续跑提示。
3. 已创建可续跑 observation 包含真实 `agentId` 和正确提示。
4. 已创建但不可续跑 observation 不追加续跑提示。
5. `status`、`agentCreated`、`resumable`、`retryable` 和 `errorCode` 不互相矛盾。

### 6.4 SendMessage 测试

扩展：

- `SendMessageResumeTest`
- `SubAgentResumeHardeningTest`

覆盖：

1. 不存在的 `agentId` 返回“从未成功创建”。
2. 存在子会话但无 working memory 返回“已创建但不可续跑”。
3. working memory 查询异常不伪装成空记忆。
4. 真实已结束 Agent 仍可正常 resume。
5. 真实运行中 Agent 仍走 mailbox，不新建第二条 run。

## 7. 不修改范围

本次不做以下无关改动：

- 不改变树配额数值。
- 不删除历史工作记忆。
- 不新增数据库表或迁移。
- 不恢复旧消息账本。
- 不改变真实 Agent 的 `SendMessage` resume 语义。
- 不修改前端视觉，只修复前端消费所依赖的结构化状态字段时同步调整必要解析。
- 不把所有失败都改成可重试；只为明确的容量拒绝标记 `retryable=true`。

## 8. 文档同步计划

代码实施完成后同步更新：

1. `docs/architecture/runtime/subagent-spawn.md`
   - 增加候选身份、已创建身份、可续跑身份的生命周期。
2. `docs/reference/background-agent-mailbox-contract.md`
   - 明确 quota rejection 不创建 mailbox，不返回 `agentId`。
3. `docs/reference/tools-and-subagents.md`
   - 更新 Agent 与 SendMessage 的失败/续跑协议。
4. `docs/architecture/run-registry-and-background-task-lifecycle-contract.md`
   - 记录 quota、claim、task register 的回滚不变量。
5. `docs/reference/test-suite-map.md`
   - 登记新增的配额拒绝、观察投影和 SendMessage 目标校验测试。
6. `docs/architecture/known-drift.md`
   - 仅在发现现有稳定文档与实现存在其他未修复冲突时登记，不为本次计划制造无关条目。

## 9. 验证命令

先运行领域层子 Agent 回归：

```powershell
mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=SubAgentObservationBuilderTest,SubAgentTreeQuotaTest,SubAgentResumeHardeningTest,BackgroundSubAgentClaimTest
```

再运行应用层工具与续跑回归：

```powershell
mvn -pl Cute-agent-app -am test -DskipTests=false -Dtest=SendMessageResumeTest,AgentToolCollectionFactoryTest,ToolObservationFormatterTest,ToolExecutionPipelineObservationTest
```

文档同步后运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

验收重点不是只看测试返回 `ok=true`，还要确认：

- 配额拒绝结果中没有任何候选 `agentId`。
- 模型 observation 中没有伪造的 `SendMessage` 续跑提示。
- 数据库没有为拒绝任务产生子会话、run、working memory 或 mailbox 事实。
- 正常创建、后台运行、TaskStop 和真实 resume 都未回归。

## 10. 成功标准

1. 第 6 个 Agent 被配额拒绝后，模型只看到容量拒绝和重试建议，不看到 `agentId`。
2. 主 Agent 不再对拒绝任务调用 `SendMessage`。
3. `SendMessage` 不再用“未找到工作记忆”掩盖“Agent 从未创建”。
4. 真正创建过的子 Agent 仍能被指导、停止和续跑。
5. 失败、重试、回滚和终态投影在同步与后台两条路径上保持一致。
6. 代码、工具 observation、UI 所依赖的字段和项目文档保持一致。

## 11. 实施结果

- `SubAgentResult` 已增加 `agentCreated`、`resumable`、`retryable`、`errorCode`，创建前失败不再携带候选身份。
- 同步派发、后台派发、观察格式化和 `SendMessage` 已统一身份生命周期；配额拒绝不会生成续跑提示，后台执行器提交失败会清理未发布任务登记。
- 子会话端口已提供存在性查询，`SendMessage` 可区分目标从未创建、已创建但无工作记忆和工作记忆读取异常。
- 已增加/更新配额拒绝、观察投影、子会话落库失败和不可续跑结果测试，并同步更新运行时、邮箱、工具和测试地图文档。
