# Feature Specification: 无状态工具契约收口与 RunControl 生命周期拆分

**Feature Branch**: `026-stateless-tool-contract-convergence`
**Created**: 2026-10-25
**Input**: `/thermo-nuclear-code-quality-review` 对当前工作区的评审结论（12 项 findings）
**Status**: Draft

## 背景

`019-agent-ddd-convergence` 与 `020-prune-agent-bridges` 之后，Agent 主链路已收敛到 `runtime / ledger / memory / rag / role` 五子域。当前工作区在此基础上做了一轮**正确的**收敛：

- 删除 `ToolIsolation`（328 行反射 fork + 字段名嗅探）、`ContextScopedTool`（反射 setter + `synchronized` 串行化）、`McpTool`
- 工具实例无状态化：context 由 `execute(input, context)` 显式传入
- `AgentToolCollectionFactory` 的 67 处 `addTool(coll, tool, ctx, X::setAgentContext)` 收敛为 `addStatelessTool(coll, tool)`
- `AgentContext` 从 717 行降到 693 行（拆分后 747 行，见下）
- `ui/` 设计 token 化：新增 `--text-display-*` 轨、`motion.ts` 弹簧预设、`pnpm check:tokens` 门禁（594 文件 0 违规）

评审确认该方向成立，但发现四类问题，其中一类是**真实行为回归**。本特性只修这些问题，不改上述方向。

## User Scenarios & Testing

### User Story 1 - 后台子 Agent 运行期间，父 SSE 不得被提前关闭 (Priority: P1) 🎯 MVP

主 Agent 派发 `run_in_background=true` 的子 Agent 后，父 run 继续执行直到正常 `finishRun`。在子 Agent 仍在运行时，父 SSE 投影必须保持打开（`deferBackgroundSettle=true` 语义），且同一 sessionId 的用户插话必须仍能被父 run 接收。

**Why this priority**: `SubAgentContextFactory` 把整个 `RunControl` 共享给子 Agent，导致**三类** run 级状态被跨 run 共享：

1. **`turnClosed` 泄漏**：子 Agent `finishRun` → `parent.control().markTurnClosed()` → `shouldSettleParentStream(parent)` 返回 true → 发 `stream_settle` + `runRegistry.end(requestId)`。父 `ActiveRun` 被摘掉后，`AgentRunInjectApplicationService.inject` 对同 sessionId 的插话走 newRun 分支，回「父 run 已结束，将作为新消息发送」，**用户中途指导静默丢失**。
2. **取消令牌互相覆盖**：`SubAgentRunner:240` 的 `childContext.control().bindCancellation(cancellationOverride)` 把后台任务令牌写进与父共享的 `RunControl`，顶掉 `ActiveAgentRunRegistry.bindContext` 注入的用户 stop 令牌。结果是 `/stop` 取消的是**已不可达的旧令牌**，父 run 停不下来；反向 `TaskStop` 取消任务令牌又误杀仍在跑的主 Agent。两个并发后台子 Agent 时最后 spawn 的令牌同时管两边。
3. **inject 队列覆盖 + sibling 串扰**：`SubAgentRunner:252` 对 child `bindPendingInjectQueue(SessionAgentMailboxHub.queue(...))` 直接覆盖父 run 的队列，父 inject 从此投递不到；两个兄弟子 Agent 各自的 bind 也是 last-write-wins，谁的步进先谁吃掉对方的指导，且无日志。

现有测试抓不到：`BackgroundStreamSettleTest` 只用裸 `AgentContext`，不经过 `SubAgentContextFactory`。

**Independent Test**: 新增 `SubAgentControlIsolationTest`（放 app 模块，因需调 `AgentDispatchTool.shouldSettleParentStream` 触发 `@Slf4j`），经 `SubAgentContextFactory.create()` 构造父子上下文，断言：

1. 子 `finishRun` 后 `parent.isTurnClosed()` 仍为 `false`，且 `shouldSettleParentStream(parent)` 为 `false`
2. 父 `finishRun` 后 `child.isTurnClosed()` 仍为 `false`
3. 父子 `sessionTaskList` / `backgroundTasks` 为同一实例（共享不破）
4. **eager 物化**：子 Agent 先调 `requireSessionTaskList()`，父的 `getListId()` 仍是**父** sessionId（不是 `sub_<agentId>`），父的 `requireBackgroundTasks()` 仍命中自己注册的任务
5. 子 Agent 覆盖自己的令牌后 `parent.isRunCancelled()` 为 `false`；父令牌取消后 `child.isRunCancelled()` 为 `true`（`/stop` 双向语义）
6. 两个兄弟子 Agent 的 inject 队列互不共享、互不 drain
7. 子 `bindPendingInjectQueue` 后父队列仍是原实例，父 `drainPendingInjects()` 能取到投递的消息

**验收命令**:
```bash
mvn -pl Cute-agent-app test -Dtest=SubAgentControlIsolationTest -DskipTests=false
mvn -pl Cute-agent-app test -Dtest=BackgroundStreamSettleTest,SendMessageResumeTest,AgentRunInjectDegradeTest -DskipTests=false
```

---

### User Story 2 - 工具无状态契约由类型系统表达，不需要 44 份复制粘贴 (Priority: P2)

开发者读 `BaseTool` 时应一眼看出「工具必须无状态、context 从参数拿」；调用方不可能误用旧签名，因为旧签名不存在。

**Why this priority**: 当前 `BaseTool.execute(Object)` 在 **main 路径的调用数是 0**（grep 验证），却造成：

- 44 个工具文件各有一份逐字相同的 `public Object execute(Object input) { return execute(input, null); }` + 同一条注释
- 37 个工具每个都要写 `if (context == null) return failure("... 无 AgentContext", ..., "no context")`，且这是**活跃路径**（`DocToolRemoteProtocolTest` 13 处、`WebSearchToolQueryValidationTest` 3 处、`GetUiComponentsToolTest` 1 处都在走它），不是防御性编程
- `getDescription()` / `toParams()` 的 no-context 重载更危险：`AgentDispatchTool.getDescription()` 调 `buildDescription(null)` 产出「可用 subagent_type：general-purpose」假描述；`BrowserTool.getDescription()` 退化成 opencli 描述

**Independent Test**:
1. `grep -rc "return execute(input, null);" Cute-agent-domain/src/main/java` 归零
2. `grep -rn "无 AgentContext" Cute-agent-domain/src/main/java` 归零
3. `grep -rn "public Object execute(Object input)" Cute-agent-domain/src/main/java` 归零
4. 24 处测试调用改为传 context 后，domain + app 全量回归绿

**验收命令**:
```bash
mvn -pl Cute-agent-domain -am test -DskipTests=false
mvn -pl Cute-agent-app test -Dtest='*BoundaryTest' -DskipTests=false
```

---

### User Story 3 - 依赖解析不收尾在 8 份私有样板里 (Priority: P2)

`ToolIsolation` 的反射 fork 消失后，新长出一层「每个工具自己知道依赖从哪取」的样板。

**Why this priority**: 8 处逐字相同的私有静态方法：

```
AgentDispatchTool:  resolveSubAgentRunner / resolveSubAgentRegistry / resolveActiveAgentRunRegistry
SendMessageTool:    resolveSubAgentRunner / resolveActiveAgentRunRegistry
EnterPlanModeTool:  resolvePlanArtifactStore
ExitPlanModeTool:  resolvePlanArtifactStore
```

内容全是 `if (context == null || context.getRuntimeDependencies() == null) return null; return context.getRuntimeDependencies().getOptionalXxx();`。原来的反射 fork 虽然丑，但至少是**一个**地方。

**Independent Test**: `grep -rn "resolveSubAgentRunner\|resolveActiveAgentRunRegistry\|resolveSubAgentRegistry\|resolvePlanArtifactStore" Cute-agent-domain/src/main/java` 归零；改由 `AgentContext.subAgentRunner()` / `activeAgentRunRegistry()` / `planArtifactStore()` 三个语义化 getter 提供，调用方从 4 个文件降到 0 个样板定义。

**验收命令**: 编译 + domain/app 全量回归

---

### User Story 4 - deferred 工具目录不得缓存 context 相关的错 schema (Priority: P3)

`DeferredToolCatalog.localEntry(tool, sourceName)` 在注册期调 `tool.toParams()`（no-context）拍快照。`BrowserTool` 与 `AgentDispatchTool` 恰好都覆写了 `toParams(AgentContext)`：

- browser：bsk 与 opencli 两套参数说明
- Agent：`subagent_type` 候选清单来自运行时注册表

这两个工具目前不在 `LocalToolDeferralPolicy.DEFERRED_LOCAL_TOOL_NAMES` 的 25 个候选里，所以**还没炸**；但谁往名单里加一个，deferred 目录里就永久缓存 opencli 描述 + 空 subagent_type，而主 `tools[]` 里是 bsk 描述 —— 同一个工具两份 schema。`ToolSearchTool.getDescription(context)` 同理，它把 catalog listing 拼进描述，而 listing 读的是 entry 快照。

**Why this priority**: 潜在缺陷，非当前故障；但修法（把 schema 改为执行期求值）与 P2 删 no-context 重载直接冲突，必须一起做。

**Independent Test**: 新增测试把 `browser` 临时加入 deferred 名单（或直接对 `DeferredToolEntry` 构造），断言 `ToolDescribeTool` 返回的参数说明与 context 相关版本一致，而非空 context 快照。

**验收命令**:
```bash
mvn -pl Cute-agent-app test -Dtest='DeferredLocalToolCallTest,ToolSearchBridgeTest,McpToolSearchAndNamePolicyTest,SubAgentDeferredToolPolicyTest' -DskipTests=false
```

---

### User Story 5 - 清理死代码与前端未接线的 API (Priority: P3)

**Why this priority**: 纯删除，无行为风险，但每留一处就多一个误导下一位读者的陷阱。

清单：

| 项 | 位置 | 验证 |
|---|---|---|
| `buildToolDefinitions(ToolCollection)` 1-arg overload | `LlmRequestAssembler.java:96` | 唯一调用是自己转手传 null |
| `ToolCollection.execute(name, input)` / `executeResolved(name, input)` 1-arg | `ToolCollection.java:167,198` | 主链路 0 调用，仅 2 处测试 |
| `ToolCallTool:71` 调 2-arg `executeResolved` **漏传 context** | `ToolCallTool.java` | deferred 工具静默拿 null |
| `addStatelessTool` identity wrapper | `AgentToolCollectionFactory.java:704` | 实体就是 `toolCollection.addTool(tool)`，调 67 次 |
| 5 个 `registerXxx` 的死参数 `agentContext` | `AgentToolCollectionFactory.java:479,534,556,588,737` | awk 验证方法体内只出现声明本身 |
| `RunControl.withSessionTaskList` 零调用 | `RunControl.java:175` | 全仓 0 引用 |
| `AgentContext.getRunCancellation()` 主链路零调用 | `AgentContext.java:505` | 仅 1 处测试 |
| `AtomicBoolean` 死导入 | `AgentContext.java:35` | 本 diff 自己造成 |
| `TokenizedCode.fg/bg` 零消费方 | `ui/src/lib/shikiTokens.ts:42` | `ui/src` 下 0 引用 |
| `shouldUseSyntaxHighlighting` 零消费方 | `ui/src/lib/shikiTokens.ts:52` | 仅自己的测试 |
| `Timeline.tsx` 无关注缩进重排 | `ui/src/components/Dialogue/Timeline.tsx:660` | 约 40 行，82 行 diff 的主体 |

**Independent Test**:
- Java: `mvn clean compile -DskipTests` 0 错误 + 全量回归绿
- UI: `pnpm check:tokens` 0 违规 + `pnpm test` 维持 2 失败基线（缺 `.env` 的既有失败）

## Requirements

### Functional Requirements

- **FR-001**: 系统必须保证 `turnClosed` 与 `pendingInjects` 是 run 级独占状态，不得被父 Agent 与子 Agent 共享
- **FR-002**: 系统必须保证 `sessionTaskList` 与 `backgroundTasks` 是会话级共享状态，父子 Agent 必须是同一实例（`TaskStop` / `TaskOutput` 命中子 Agent 的能力不退化）；且**必须由 spawn 方用父 sessionKey eager 物化**，因为子 Agent 的 `sessionId` 是 `sub_<agentId>`，惰性补建会把子 key 绑进共享面
- **FR-003**: 系统必须保证取消语义是**令牌链**而非单令牌覆盖：父（用户 stop）令牌透传到子 Agent；子 Agent 可覆盖自己的任务级令牌而不影响父；`TaskStop` 不得误杀主 Agent，`/stop` 不得漏杀子 Agent
- **FR-003a**: 系统必须保证兄弟子 Agent 之间的 inject 队列互不共享
- **FR-004**: `shouldSettleParentStream` 在「后台子 Agent 在飞 + 父 run 未 finish」时必须返回 `false`，与 `HEAD` 行为一致
- **FR-005**: `BaseTool` 不得保留无 context 的 `execute(Object)` 重载
- **FR-006**: `BaseTool` 的 `getDescription()` / `toParams()` no-context 重载必须删除或改为显式抛错，不得静默产出错 schema
- **FR-007**: 工具从 `AgentContext` 取运行时依赖必须走统一入口，不得在每个工具里复制 null 检查
- **FR-008**: deferred 工具目录中的参数 schema 必须在执行期按本次 context 求值，不得缓存空 context 快照
- **FR-009**: `AgentContext` 对 `case` / `trigger` / `app` 的公开方法签名必须保持不变（facade 保留），只改内部归属
- **FR-010**: `ToolCollection.denyIfNotWhitelisted` 必须用与本次执行相同的 context 做 whitelist 判定，不得回退到 collection 实例上绑定的 context
- **FR-011**: 工具的 catch 块读取 `context.getRequestId()` 时必须做 null 保护，不得在异常路径上二次抛 NPE 丢失失败载荷
- **FR-012**: 深色主题下，固定黑色遮罩上的文字必须保持浅色；`bg-white` 卡片的内层块不得使用深色模式下为近黑的 surface token

### Non-Functional Requirements

- **NFR-001**: 本轮净删除代码 ≥ 600 行（不含测试与文档）
- **NFR-002**: `AgentContext.java` 不因拆分而超过 800 行（当前 747 行）
- **NFR-003**: 不新增 `domain` 对 HTTP / JDBC / Spring runtime lookup 的依赖
- **NFR-004**: 不新增表、不改 schema、不动 `ai_agent_message*` 弃用表
- **NFR-005**: UI 门禁 `pnpm check:tokens` 全程维持 0 违规

### Key Entities

- **`SessionControl`**（新增）：会话级共享控制面。持有 `SessionTaskListStore` 与 `RuntimeBackgroundTaskRegistry`，父子 Agent 共享同一实例。
- **`RunControl`**（拆分）：run 级控制面。持有 `RunCancellation`、`turnClosed`、`pendingInjects`。父子各自一份；`runCancellation` 由父显式注入以保持 `/stop` 语义。
- **`AgentContext`**：同时暴露 `sessionControl()` 与 `control()`；现有 facade 方法（`isRunCancelled` / `requireSessionTaskList` / `requireBackgroundTasks` / `drainPendingInjects` / …）签名不变，内部改调对应对象。

## Success Criteria

- **SC-001**: `SubAgentControlIsolationTest` 全部断言绿，且该测试在改动前至少 5 条失败（覆盖 `turnClosed`、令牌覆盖、inject 队列、eager 物化四类回归）
- **SC-001a**: 系统开启「减弱动态效果」后，composer dock 无位移残留、发送/停止行不被裁切
- **SC-001b**: 深色主题下 `WorkspaceImageGeneration` 涂抹编辑器 overlay 与 `DeepSearchChapterPanel` / `SearchListRenderer` 卡片文字对比度正常
- **SC-002**: `grep -rc "return execute(input, null);" Cute-agent-domain/src/main/java` 输出 0
- **SC-003**: `grep -rn "无 AgentContext" Cute-agent-domain/src/main/java` 输出 0
- **SC-004**: `grep -rn "resolveSubAgentRunner\|resolveActiveAgentRunRegistry\|resolveSubAgentRegistry\|resolvePlanArtifactStore" Cute-agent-domain/src/main/java` 输出 0
- **SC-005**: `grep -rn "withSessionTaskList" Cute-agent-domain/src/main/java` 输出 0
- **SC-006**: `grep -n "AtomicBoolean" Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java` 输出 0；`grep -rn "import lombok.Setter" Cute-agent-domain/src/main/java` 输出 0
- **SC-007**: `ui/src/lib/shikiTokens.ts` 的 `fg` / `bg` 与 `shouldUseSyntaxHighlighting` 要么有真实消费方，要么已删除
- **SC-008**: `Timeline.tsx` 的 diff 行数从 82 降到 ≤ 45（去掉无关注缩进）
- **SC-009**: `mvn clean compile -DskipTests` + `mvn -pl Cute-agent-domain -am test -DskipTests=false` 全绿
- **SC-010**: `pnpm check:tokens` 0 违规；`pnpm test` 维持 2 失败基线
- **SC-011**: 净删除 ≥ 600 行（`git diff --shortstat`，不含测试与文档）

## Assumptions

- `deferBackgroundSettle` 默认为 `true`，`StreamSettlePolicy` 本期不改
- `SessionAgentMailboxHub` 的 per-agentId 队列语义不变，子 Agent 继续用它作为自己的 inject 队列
- `SubAgentRunner:240` 的 `bindCancellation(cancellationOverride)` 保留调用形态，但语义变为「覆盖 own 令牌」—— 后台子 Agent 需要独立于父 run 的任务级取消，但不能顶掉父的用户 stop 令牌（HEAD 靠 `setRunCancellation` 直接替换字段，本轮的令牌链是它的不覆盖版）
- 24 处测试调用改为传 context 时，若测试本身没有 context，统一构造最小 `AgentContext.builder().requestId(...).sessionId(...).build()`（`StatelessToolSharingTest` 已有此样板）
- `--color-text-on-accent` 在深色模式下为 `#0d1117`（`global.css:281`），只适用于 accent 填充元素上的文字，不适用于固定黑色遮罩
- `--chat-surface-soft` / `--chat-surface-muted` 在深色模式下为 `oklch(0.2/0.25 …)`，与硬编码 `bg-white` 卡片不兼容

## Out of Scope

- `ToolIsolation` 已完成的删除方向（不重新评估）
- `useConversationStream.ts`（2743 行）与 `ActionView.tsx` `ActionViewInner`（517 行）的拆分 —— 属 `ui-complexity-audit-exhausted` 记录的已知硬骨头，需单独变更
- `CuteConfig` 的物理迁移（Phase 1 明确延期）
- `SessionContextMemoryServiceImpl` / `WorkspaceImageGenerationServiceImpl` 下沉后的进一步重构
- `DESIGN.md` / `HANDOVER-UI-REFACTOR.md` / `ui/APPLE-GRADE-CHECKLIST.md` 的内容修订（本轮只还原代码噪音，不改设计文档）

## Dependencies & Risks

| 风险 | 影响 | 缓解 |
|---|---|---|
| `RunControl` 拆分触碰 `/stop` 与 `TaskStop` 语义 | 高 | P0 先写 5 条断言测试；`runCancellation` 显式注入而非默认共享 |
| 删 1-arg stub 触发 44 文件连锁编译错误 | 中 | P2 一次性全删 + 全量编译；不分子批提交 |
| deferred schema 改执行期求值后缓存失效 | 中 | `ToolDefinitionCache` 的 key 已含 description+schema 哈希，schema 变则 key 变，不会串 |
| `ToolCallTool` 补传 context 改变失败路径 | 低 | 现有 `DeferredLocalToolCallTest` 覆盖；补传后 null 分支减少，行为只会更正确 |
| 令牌链改动影响 `/stop` 与 `TaskStop` 双向语义 | 高 | T001 有 3 条专门断言（`backgroundTaskCancelMustNotKillParent` / `parentUserStopMustCancelChild` / `taskStopAndUserStopMustBeIndependent`）；`registerAbort` 同时注册两个令牌，任一侧 cancel 都能中止在途工作 |
| eager 物化改动影响 spawn 性能 | 低 | 只是把原本首次使用时发生的建表提前到 spawn 时刻，总量不变 |
| UI `content-visibility` 优化与 sticky gutter 冲突 | 中 | T043d 给出「移位或撤掉」二选一，并要求横向滚动目视验证 |
| `WorkspaceImageGeneration` overlay 改回字面白色需扩白名单 | 低 | 在 `check-design-tokens.mjs` 的 `ALLOW` 按「文件 + 行片段」登记，理由写明「遮罩底色固定为黑」 |
| UI `fg/bg` 接入改变渲染 | 低 | 若不需要则删除，不改渲染 |
