# 026 已核实事实（勿凭记忆改）

本轮改动中三处**看起来像可优化点、实际是正确语义**的地方。动它们之前先读这里。

## 1. 控制面按生命周期拆分：`SessionControl` vs `RunControl`

| 状态 | 归属 | 共享性 |
|---|---|---|
| `sessionTaskList`（Todo 列表） | `SessionControl` | 父子共享 |
| `backgroundTasks`（TaskStop/TaskOutput） | `SessionControl` | 父子共享 |
| `turnClosed` | `RunControl` | **run 级独占** |
| `pendingInjects` | `RunControl` | **run 级独占** |
| `parentCancellation` / `ownCancellation` | `RunControl` | 令牌链，见下 |

**拆分理由**：`SubAgentContextFactory` 曾把整个 `RunControl` 共享给子 Agent，造成三类真实回归：

1. **`turnClosed` 泄漏** —— 子 Agent `finishRun` → `parent.markTurnClosed()` → `shouldSettleParentStream(parent)` 返回 true → 发 `stream_settle` + `runRegistry.end(requestId)`。父 `ActiveRun` 被摘掉后，同 sessionId 的用户插话走 newRun 分支，**中途指导静默丢失**。
2. **取消令牌互相覆盖** —— `SubAgentRunner` 的 `bindCancellation(cancellationOverride)` 把后台任务令牌写进共享 `RunControl`，顶掉 `ActiveAgentRunRegistry` 注入的用户 stop 令牌。`/stop` 取消的是已不可达的旧令牌（父 run 停不下来）；反向 `TaskStop` 又误杀主 Agent。
3. **inject 队列覆盖 + sibling 串扰** —— 子 Agent `bindPendingInjectQueue(...)` 直接覆盖父队列；两个兄弟子 Agent 各自 bind 是 last-write-wins。

**取消语义是令牌链，不是单令牌**：`isCancelled()` 返回 `ownCancellation.isCancelled() || parentCancellation.isCancelled()`。父 `/stop` 经 `parentCancellation` 透传到子（杀得到嵌套子 Agent）；子 Agent 覆盖 `ownCancellation` 换成任务级令牌（`TaskStop` 不误伤父）。`registerAbort(hook)` **必须同时注册到两个令牌**，任一侧 cancel 都能中止在途工作。

**透传上游时必须用整条链，不能用 `getCancellation()`**：`RunControl.getCancellation()` 是 own 优先，后台子 Agent 覆盖任务级令牌后会交出**任务令牌**而非用户 stop 令牌。`SubAgentContextFactory` 因此走 `AgentContext.getRunCancellationChain()` → `RunControl.cancellationChain()`，把 own 与 parent 两个令牌都挂到子 Agent 的 `parentCancellation` 上。只透传单个令牌时，第三层孙 Agent 收不到 `/stop`（`SubAgentToolFilter` 目前禁掉了子 Agent 的 Agent 派发工具，所以是潜伏而非活缺陷；守卫见 `grandchildMustReceiveUserStopEvenWhenParentIsBackgroundAgent` / `grandchildMustNotBeKilledByBackgroundTaskStop`）。

**`SubAgentContextFactory` 的 eager 物化不能改成惰性**：子 Agent 的 `sessionId` 是 `sub_<agentId>`，而 `requireSessionTaskList()` 用**自己的** sessionId 推导 listId。若等子 Agent 首次读取时补建，会用子 key 建 store 并绑进共享面，父侧的 TaskList / TaskOutput 从此全部 miss。spawn 时必须调 `parent.requireSessionTaskList()` / `parent.requireBackgroundTasks()`。

**并发约束**：`SessionControl` 的绑定与「读-判-建」以**它自己的实例**为 monitor（`synchronized (this)`）。不能依赖 `AgentContext.requireXxx()` 上的 `synchronized` —— 父与子是**两个不同的 AgentContext 对象**，各自的 monitor 互不覆盖，双检锁会失效（父线程与后台子线程同时看到 null，各建一个 store，两个 Todo 表静默分叉）。

**`forkForParallelTask` 必须与 `SubAgentContextFactory` 同构，不是例外**：并发 fork 拿的是
`new RunControl().withParentCancellation(getRunCancellation())` + 共享 `sessionControl()`。
曾改成 `.control(control())`（共享整个 run 级控制面），那是行为回退——026 之前的基线只共享
取消令牌与会话级任务表，`turnClosed` / inject 队列本就不在 fork 的 builder 参数里，子上下文
拿到的是全新的。共享 `control()` 会让并发子任务的 `finishRun` 关闭父回合、多个 fork 的步进
边界互相吃掉对方的 inject 队列。守卫测试见 `SubAgentControlIsolationTest` 的
`parallelFork*` 四条断言。

**守卫测试**：`SubAgentControlIsolationTest`（17 条断言，含 4 条并发 fork + 2 条嵌套令牌链）+ `StatelessToolSharingTest.subAgentMustShareSessionStateButNotRunControl`。

## 2. 工具必须无状态，`ToolIsolation` 已删除

已删除：`ToolIsolation`（反射 fork + 字段名嗅探）、`ContextScopedTool`（反射 setter + 共享锁）、`McpTool`、`ContextIsolatableTool`。

现行契约：`BaseTool.execute(Object input, AgentContext context)` —— context **只**从参数取。`AgentToolCollectionFactory` 不再有任何 context binder（`addStatelessTool` identity wrapper 也已删除，直接 `toolCollection.addTool(tool)`）。

**不得重新引入**：
- `BaseTool.execute(Object)` 单参重载（`StatelessToolSharingTest.baseToolMustNotDeclareContextFreeExecute` 会失败）
- 工具实例上的 `AgentContext` 字段（含 `ThreadLocal<AgentContext>` / `AtomicReference<AgentContext>` 等包装类型，含基类字段，含 static 缓存）—— `StatelessToolSharingTest.noToolShouldHoldAnAgentContextField` 会失败
- 工具里各自复制 `if (context == null || context.getRuntimeDependencies() == null) return null;` —— 用 `context.requireRuntimeDependencies()` 或 `context.subAgentRunner()` / `activeAgentRunRegistry()` / `planArtifactStore()` 三个语义化 getter

**「依赖是否装配」只有一个判定点**：`AgentContext.requireRuntimeDependencies()`。这段样板曾在 11 个文件里逐字复制 19 份（`CodeInterpreterTool` / `DataAnalysisTool` / `DeepSearchTool` / `MultiModalAgent` / `WebFetchTool` / `WebSearchTool` / `ImageGenerationTool` / `FileArtifactUploader` / `CodeModeTool` / `AbstractDocRemoteTool` / `BaseAgent` + `AgentToolCollectionFactory`），只有类名不同。现在全部收敛为该入口的直调；真正需要额外语义的只剩两处（`WebSearchTool.requireWebSearchProperties` 的 null 判定、`AbstractWorkspacePathTool.requireWorkspaceRoot` 的路径解析），它们是业务判断不是样板。

新增工具不要再写私有 `requireXxx(AgentContext)` 包装：直接 `context.requireRuntimeDependencies().requireXxx()`。`AgentContext` 缺依赖时抛的是 `"AgentContext 缺少 CuteRuntimeDependencies"`，不再按调用类名定制文案——异常文案从未被测试断言，按类名定制只制造了 11 份不一致的字符串。

`getDescription()` / `toParams()` 的无 context 版本**保留为抽象方法 + context 版 default 委托**：39 个工具的 schema 与运行时配置无关，强制它们都实现 context 版是纯噪音。context-aware 的工具（browser 的 bsk/opencli 命令面、AgentDispatch 的 subagent_type 清单）覆写 context 版即可。

## 3. deferred 目录的 schema 是执行期求值，不是注册期快照

`DeferredToolEntry` 的 `getParameters(AgentContext)` / `getDescription(AgentContext)`：

- **LOCAL 源**：执行期按本次 context 问 `BaseTool`，**不缓存**
- **MCP 源**：保持注册期快照（服务端声明的参数与 Java 侧 context 无关）

**为什么不能改回快照**：`DeferredToolCatalog.localEntry` 曾在注册期调 `tool.toParams()`（no-context）拍快照。`BrowserTool` 与 `AgentDispatchTool` 恰好都覆写了 `toParams(AgentContext)` —— browser 有 bsk/opencli 两套参数说明，Agent 的 `subagent_type` 候选清单来自运行时注册表。它们一旦进入 `LocalToolDeferralPolicy.DEFERRED_LOCAL_TOOL_NAMES`，deferred 目录里就会永久缓存 opencli 描述 + 空 subagent_type，而主 `tools[]` 里是 bsk 描述 —— **同一个工具两份 schema**。

`ToolDefinitionCache` 的 key 已含 description + schema 哈希，schema 变则 key 变，不会串。

## 4. 前端两处不可回退的修正

- **固定黑色遮罩上的文字不能用 `--color-text-on-accent`**：该 token 在深色模式下是 `#0d1117`（近黑），画在 `bg-black/40` 上等于不可读。`WorkspaceImageGeneration` 的涂抹编辑器 overlay 已改回字面白色系（`text-white/90` 等）。注意 `--color-danger` / `--primary` 填充按钮上的同名 token 用法**是正确的**，不要一起改。
- **Tailwind v4 的 `translate` 是独立属性**：`motion-reduce:transform-none` 挡不住 `y` / `hover:-translate-y-0.5`（v4 把它们编译成 `translate` 属性）。必须用 `motion-reduce:translate-none`。
- **`.kimi-diff-row` 不能加 `content-visibility: auto`**：它让行成为包含块，捕获内部 `position: sticky; left: 0` 的 `.kimi-diff-gutter`，横向滚动时行号不再跟随；`contain-intrinsic-size: auto 20px` 对换行长行的高度预估也不准，会致滚动条跳动。
