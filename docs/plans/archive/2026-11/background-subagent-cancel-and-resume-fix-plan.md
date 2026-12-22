# Background subagent cancellation and resume repair plan

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。 注：「停主 Agent、后台继续跑」未做且现行语义为点停止杀整棵树，如需改语义另开新需求。

Status: proposed  
Date: 2026-11-21  
Scope: Code Mode 使用报错、主 Agent 停止误伤异步子 Agent、`SendMessage` 无法唤醒已停止子 Agent，以及残留的 `TaskOutput` 提示。

## 1. 目标

本次修复要实现以下行为：

1. 主聊天界面点击停止时，只停止主 run 和同步派发的子 Agent。
2. `run_in_background=true` 的异步子 Agent 是 detached background task，不因主聊天停止而取消。
3. `TaskStop` 仍可显式停止指定的异步子 Agent，并递归停止其运行中的后代任务。
4. 用户停止后，新一轮对话中的 `SendMessage` 能正常唤醒原 `agentId`，复用同一子会话和 working memory。
5. 不再向模型返回已经废弃的 `TaskOutput` 操作提示。
6. Code Mode 明确保持同步宿主调用语义，用户在脚本中使用 JavaScript `try/catch`，不把 `browser.command` 包装成 Promise。

## 2. 已确认的根因

### 2.1 Code Mode 的 `.catch` 报错

`browser.command`、`host.exec` 和 `workspace.*` 是同步宿主函数，调用后直接返回 `ProxyObject`，不是 JavaScript `Promise`。

相关代码：

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/CodeModeJsBindings.java:84`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/CodeModeJsBindings.java:104`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/BrowserCodeCapability.java:44`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/GraalJsValueConverter.java:118`

下面的写法会先读取返回对象上的 `.catch`，因为对象没有该成员，最终报 `Unknown identifier: catch`：

```js
await browser.command({ args: ["wait-ms", "--ms", "1500"] }).catch(() => {});
```

正确写法：

```js
try {
  await browser.command({ args: ["wait-ms", "--ms", "1500"] });
} catch (e) {
  // 记录或忽略预期错误
}
```

这不是 Code Mode 运行时的随机故障，也不建议为了让 `.catch` 可用而把整个 capability API 改成 Promise。

### 2.2 主 Agent 停止误伤异步子 Agent

同步和异步子 Agent 当前共用同一套父取消链：

- `SubAgentContextFactory.java:124`
- `SubAgentContextFactory.java:127`
- `SubAgentContextFactory.java:192`
- `SubAgentContextFactory.java:194`
- `RunControl.java:59`

`SubAgentContextFactory` 创建子上下文时，无条件把父 run 的取消链绑定为 `parentCancellation`。异步子 Agent 虽然通过 `cancellationOverride` 绑定了自己的任务级取消令牌，但父用户停止令牌仍然存在。

`RunControl.isCancelled()` 的语义是：

```text
子 Agent 自己的任务取消 OR 任一父级取消
```

因此主界面停止后，异步子 Agent 也会被判定为已取消。

`SubAgentRunner` 还有两处直接检查父上下文是否取消，不能只改上下文工厂：

- `SubAgentRunner.java:207`：启动前检查。
- `SubAgentRunner.java:610`：后台工作收尾轮检查。

现有设计文档也明确写过不应把用户停止级联到 detached background children：

- `docs/plans/archive/2026-10/subagent-query-lifecycle.md:22`

### 2.3 `SendMessage` 唤醒时自我拒绝

`SendMessage` 的 resume 路径会调用 `BackgroundSubAgentExecutor.submit`。提交顺序如下：

1. 先按 `agentId` 登记一条新的 `running` 后台任务。
2. 再把任务提交给后台执行器。
3. 后台线程进入 `SubAgentRunner` 的 resume 分支。
4. resume 分支检查该 `agentId` 是否还有 running 任务。

相关代码：

- `BackgroundSubAgentExecutor.java:118`
- `BackgroundSubAgentExecutor.java:130`
- `BackgroundSubAgentExecutor.java:165`
- `SubAgentRunner.java:402`
- `RuntimeBackgroundTaskRegistry.java:659`

问题在于：`isSubAgentStillRunning` 遍历注册表中的全部 running 任务，没有排除当前刚登记的 `logicalRunId`。于是新任务把自己识别成了“另一个仍在运行的旧任务”，稳定返回：

```text
子 Agent 仍在运行，请用 TaskOutput 等待后再 resume
```

现有 `BackgroundSubAgentClaimTest` 将 `SubAgentRunner` mock 掉了，因此没有覆盖这段真实组合路径。

### 2.4 残留的 `TaskOutput` 文案

`TaskOutput` 已从部署给模型的计划求解工具列表中移除，但运行时仍有三条面向模型的旧提示：

- `SubAgentRunner.java:290`
- `SubAgentRunner.java:404`
- `BackgroundSubAgentExecutor.java:741`

文案过期不是唤醒失败的主因，但会误导模型继续调用不存在的工具。

## 3. 设计边界

### 3.1 必须保持

- 同步派发的子 Agent 仍随主 run 的用户停止一起结束。
- `TaskStop(agent_id)` 仍能显式停止后台子 Agent。
- 后台子 Agent 完成后，现有完成通知、auto continuation 和 session inbox 唤醒链路保持不变。
- `SendMessage` 对运行中目标仍走 mailbox 注入，不启动第二条 run。
- `SendMessage` 对已停止目标仍启动一条后台 resume run，复用原 `agentId` 和 `childSessionId`。
- `tryClaimAgentRun` 的原子占位仍保留，防止并发 `SendMessage` 开出两条 run。

### 3.2 明确不做

- 不恢复 `TaskOutput` 工具。
- 不修改数据库表结构。
- 不改动后台任务的账本格式和前端时间线模型。
- 不修改多级子 Agent 的树配额、并发上限和 UI 展示。
- 不把 Code Mode capability 改成 Promise API。
- 不清理本次修复无关的脏工作区改动。

## 4. 实施步骤

### Step 1：先补失败用例

验证目标：现有实现会失败，修复后通过。

新增或扩展 domain 测试：

1. `syncSubagentIsCancelledByParentUserStop`
   - 同步派发子 Agent。
   - 取消父 run。
   - 断言子上下文收到取消，最终状态为 `STOPPED`。

2. `backgroundSubagentSurvivesParentUserStop`
   - 通过 `BackgroundSubAgentExecutor.submit` 启动后台子 Agent。
   - 取消父 run。
   - 断言后台任务仍为 `RUNNING`，子 Agent 可以继续完成。

3. `taskStopStillCancelsBackgroundSubagent`
   - 后台任务运行中调用 `TaskStop`。
   - 断言任务变为 `STOPPED`，且不是由父用户停止触发。

4. `sendMessageResumeDoesNotRejectItsOwnTask`
   - 使用真实 `SubAgentRunner` 和已登记的后台任务走 resume 路径。
   - 断言 `SubAgentRunner` 不会因为新任务自身仍为 `running` 而返回“仍在运行”。

5. `modelFacingSubagentMessagesDoNotMentionTaskOutput`
   - 覆盖 mailbox busy、resume rejection 和并发 claim 失败三类返回。
   - 断言响应中不再出现 `TaskOutput`。

重点测试文件：

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentControlIsolationTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentRunnerLifecycleTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/BackgroundSubAgentClaimTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/BackgroundSubAgentCancelledSettlementTest.java`

### Step 2：显式区分同步派发和 detached background

验证目标：取消作用域由执行模式决定，而不是由“有没有 `cancellationOverride`”隐式猜测。

建议改动：

1. 在 `SubAgentRunner.run` 的参数中增加明确的 detached/background 标志，或复用现有 `cancellationOverride` 时增加专门的命名。
2. 给 `SubAgentContextFactory.create` 增加重载，传入 `inheritParentCancellation`。
3. 保留原签名并默认继承父取消链，避免一次性修改所有测试调用方。
4. 后台执行路径调用“不继承父取消链”的重载，只绑定任务级取消令牌。
5. 将 `SubAgentRunner.java:207` 的启动前检查改为：
   - 同步：检查父 run 是否取消。
   - 后台：只检查任务级取消令牌。
6. 将 `SubAgentRunner.java:610` 的收尾轮检查改为：
   - 同步：检查子上下文和父上下文。
   - 后台：只检查子上下文自己的取消状态。

不要直接删除父上下文检查。否则同步派发在父 run 已停止后仍可能启动子 Agent。

### Step 3：修复 resume 自我拒绝

验证目标：`SendMessage` 唤醒已停止子 Agent 时，只拒绝真正的其它并发 run，不拒绝当前 run。

建议改动：

1. 将 `isSubAgentStillRunning` 改为接受 `excludeTaskId`。
2. `runClaimed` 把当前 `logicalRunId` 传入检查。
3. 遍历 running 任务时跳过 `task.id == excludeTaskId`。
4. 保留 `BackgroundSubAgentExecutor.tryClaimAgentRun`，它仍是防止并发 resume 的主闸门。
5. 如果 `logicalRunId` 为空，保持原有检查语义，兼容直接调用 `SubAgentRunner` 的路径。

验收时不能只断言工具返回 `ok=true`，还要断言后台任务确实进入了 resume 执行，而不是立即变为 failed。

### Step 4：清理模型侧旧文案

验证目标：模型不再被引导使用不存在的 `TaskOutput`。

建议文案：

- mailbox 占位失败：
  - `子 Agent 正在启动或收尾，请稍后重试 SendMessage。`
- 已确认仍有其它运行实例：
  - `目标 agentId 仍有另一条运行中的任务，请等待其结束或先用 TaskStop 停止后再唤醒。`
- 后台 claim 冲突：
  - `该子 Agent 正在启动或收尾，请稍后重试。`

同时审计：

- `Cute-agent-app/src/main/resources/application*.yml`
- `AgentToolCollectionFactoryTest`
- `ui/src/utils/chat/subagent.test.ts`
- 模型提示词和工具描述中是否仍把 `TaskOutput` 当作可用工具。

### Step 5：补充 Code Mode 使用说明

验证目标：不再让模型或用户把宿主 capability 当 Promise。

建议改动：

1. 在 `CodeModeTool.getDescription()` 中明确说明：
   - `browser.command`、`host.exec`、`workspace.*` 是同步宿主调用。
   - 可以使用 `await` 兼容异步写法，但返回值没有 `.then` / `.catch`。
   - 错误处理使用 JavaScript `try/catch`。
2. 增加一个 Code Mode 回归测试，覆盖：
   - `browser.command` 返回可读取对象。
   - `try/catch` 可以捕获 capability 异常。
3. 不改变 capability 的同步 Java 接口，也不把它包装成 Promise。

## 5. 建议代码落点

| 目标 | 文件 |
|---|---|
| 子上下文取消链 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java` |
| 启动与收尾检查 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java` |
| 后台任务提交 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java` |
| resume 运行检查 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java` |
| running 任务查询 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java` |
| Code Mode 说明 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/codemode/CodeModeTool.java` |
| 回归测试 | `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/`、`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/` |

## 6. 验证命令

运行 domain 子 Agent 回归：

```powershell
mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=SubAgentControlIsolationTest,SubAgentRunnerLifecycleTest,BackgroundSubAgentClaimTest,BackgroundSubAgentCancelledSettlementTest
```

运行 app 侧 Code Mode 和工具暴露回归：

```powershell
mvn -pl Cute-agent-app -am test -DskipTests=false -Dtest=GraalJsCodeModeExecutorTest,AgentToolCollectionFactoryTest
```

运行全量验收前先记录基线失败，避免把既有失败误算成本次回归。

## 7. 验收标准

1. 主 Agent 停止后：
   - 主 run 进入 `STOPPED`。
   - 同步子 Agent 进入 `STOPPED`。
   - 后台子 Agent 仍为 `RUNNING`，并能正常完成。
2. 后台子 Agent 完成后，现有自动回传和唤醒链路仍工作。
3. 对已停止子 Agent 调用 `SendMessage`：
   - 只创建一条 resume run。
   - 不返回“自己仍在运行”的拒绝。
   - 使用原 `agentId` 和原 `childSessionId`。
4. `TaskStop` 仍能取消后台子 Agent，且不误伤主 run。
5. 模型可见的工具描述、错误文案和配置中不再把 `TaskOutput` 当作可用工具。
6. Code Mode 使用 `try/catch` 可以正常处理 capability 错误；`.catch` 的误用有明确说明。
7. 不引入数据库迁移，不恢复旧消息账本，不改变 Execution Ledger 内容源。

## 8. 风险与注意事项

- `specs/026-stateless-tool-contract-convergence` 中关于“用户停止应透传到子 Agent”的测试，需要按同步/异步重新拆分，不能直接删除。
- 后台任务脱离父 run 后，其生命周期仍应受根会话的树配额和 `TaskStop` 管理。
- 不能把 `cancellationOverride != null` 以外的非取消语义误判为 detached background。
- resume 修复不能绕过 `tryClaimAgentRun`，否则并发 `SendMessage` 可能开出两条 run。
- 工作区当前已有大量未提交改动，实施时只修改本计划列出的文件，并保留无关改动。
