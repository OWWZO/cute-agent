# Implementation Plan: 无状态工具契约收口与 RunControl 生命周期拆分

**Branch**: `026-stateless-tool-contract-convergence` | **Date**: `2026-10-25` | **Spec**: [spec.md](./spec.md)
**Input**: Feature specification from `/specs/026-stateless-tool-contract-convergence/spec.md`
**来源**: `/thermo-nuclear-code-quality-review` 对当前工作区（`ToolIsolation` 删除 + 工具无状态化 + `ui/` 设计 token 化）的评审结论，12 项 findings

## Summary

本轮不改 `ToolIsolation` 已完成的正确方向（删掉反射 fork / `ContextScopedTool` / `McpTool`），只修评审发现的四类问题：

1. **三个真实行为回归**：`SubAgentContextFactory` 把整个 `RunControl` 共享给子 Agent，使 run 级的 `turnClosed`、`pendingInjects`、`runCancellation` 被跨 run 共享：
   - 子 Agent `finishRun` → `markTurnClosed()` → 提前发 `stream_settle` 并摘掉父 `ActiveRun`，父 run 结束前的用户插话静默丢失
   - `bindCancellation(cancellationOverride)` 覆盖掉用户 stop 令牌 → `/stop` 杀不住父 run；反向 `TaskStop` 又误杀主 Agent
   - `bindPendingInjectQueue` 覆盖父队列 → 用户指导丢失；多个子 Agent 互相 drain
   
   修法不是加特例，而是**按生命周期把 `RunControl` 拆开**，让共享边界由类型表达（见决策 1、5）。

2. **44 份复制粘贴的迁移期 stub**：`BaseTool.execute(Object)` 在 main 路径的调用数是 0，却让 37 个工具各写一份 `if (context == null) return failure("无 AgentContext")`。主链路已全部切完，直接删。

3. **fork 消失后新长出的样板**：8 个工具各写一份逐字相同的 `resolveXxx(AgentContext)`，收成一个规范入口。

4. **纯删除类 + 前端 4 处对比度/动效回归**：死 overload、identity wrapper、死参数、死导入、零消费方的新增 API；以及 `WorkspaceImageGeneration` overlay 用 `--color-text-on-accent`（深色模式下是近黑）画在 `bg-black/40` 上导致工具条不可见、`DeepSearchChapterPanel`/`SearchListRenderer` 的 `bg-white` 卡片内嵌深色 token、`motion-reduce:transform-none` 挡不住 Tailwind v4 的 `translate` 属性。

前端只做两件事：`shikiTokens.ts` 的 `fg/bg` 与 `shouldUseSyntaxHighlighting` 接到真实消费方（否则删掉），以及 `Timeline.tsx` 的无关注缩进重排还原。

## Technical Context

**Language/Version**: Java 21（后端 Maven 多模块主链路）+ TypeScript 5.7（`ui/`）
**Primary Dependencies**: Spring Boot 3.4.3、Lombok、现有 `Cute-agent-domain` runtime 子域、Vitest + Motion（`ui/`）
**Storage**: 本期不新增表、不改 schema。`ai_agent_working_memory_turn` / `ai_agent_working_memory_message` 等 ledger 表结构不受影响
**Testing**:
- Java: `mvn -pl Cute-agent-domain -am test -DskipTests=false`（domain 层回归）、`mvn -pl Cute-agent-app test -Dtest='*BoundaryTest' -DskipTests=false`（边界守卫）、`mvn -pl Cute-agent-app test -Dtest='*Background*Test,*SubAgent*Test,*SendMessage*Test' -DskipTests=false`
- UI: `pnpm check:tokens`（594 文件门禁，当前 0 违规）、`pnpm test`（基线：2 失败为缺 `.env` 的既有失败，其余通过）
**Target Platform**: Spring Boot 后端 + React 前端
**Project Type**: Maven multi-module 棕地主链路收敛 + 前端设计 token 收口
**Performance Goals**: 不引入可感知退化；`turnClosed` 拆分后 `shouldSettleParentStream` 语义必须与 `HEAD` 完全一致（后台在飞时不得 settle）；工具描述/参数 schema 的下发内容不变（除修正 bsk 面在 deferred 目录中的错格外）
**Constraints**:
- 必须保持 `Trigger -> Case -> Domain <- Infrastructure`；`domain` 不得直接创建 `OkHttpClient` / `JdbcDataProvider` / 调 `SpringContextHolder`
- 不得重新引入 `ai_agent_message*` 作为主路径；不得新增 `ai_agent_turn` / `ai_agent_transcript_block` 等第二账本
- `AgentContext` 的公开方法签名对 `case` / `trigger` / `app` 保持不变（ facade 保留），只改内部归属
- `ui/` 禁止 Tailwind 调色板直写与裸 hex；动效参数只来自 `src/lib/motion.ts`
- 只清理本计划自己造成的孤立项，不动预先存在的无效代码
**Scale/Scope**: `Cute-agent-domain`（tool / runtime / cancel / subagent / llm）、`Cute-agent-infrastructure`（codemode 2 文件）、`Cute-agent-app`（test + autoconfig 无需改）、`ui/`（2 个文件 + 1 个还原）

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

- [x] 变更遵守 `types/api/domain/infrastructure/trigger/app` 职责边界：`RunControl` 拆分仍留在 `domain/agent/runtime/cancel`，无 HTTP/JDBC 细节上移
- [x] 优先复用既有能力：`SessionBackgroundTaskHub`、`RunCancellation`、`PendingInjectMessage`、`CuteRuntimeDependencies.getOptionalXxx` 全部沿用，不新建平行机制
- [x] 每个改动点都有可执行验证方式：新增 3 个回归测试 + 既有关门禁 + 精确 grep 计数
- [x] 外部调用与流式链路的异常/可观测性已纳入：`stream_settle` 时序由测试锁定，工具失败文案不变
- [x] 无额外宪章违例；本轮净删除代码（预计 -600 行以上），复杂度低于保留双签名与混装控制面

Phase 1 设计复核：通过，无例外。

### 设计决策（评审后确认，替代方案已排除）

**决策 1：`RunControl` 拆成 `SessionControl`（父子共享）+ `RunControl`（run 级独占），而不是给 `RunControl` 加 boolean 开关**

| 方案 | 判断 |
|---|---|
| A. `RunControl` 加 `shareTurnClosed` / `shareInjects` 开关 | 否决：把运行时歧义固化成配置项，两个 run 各自的开关状态成为新的事实源，比现状更难推理 |
| B. 拆成两个对象，按生命周期归属 | **采纳**：`SubAgentContextFactory` 只传 `.sessionControl(parent.sessionControl())` 一行，「哪些必须共享」由类型系统保证，注释里的手工约定全部可删 |
| C. 全部不共享，子 Agent 按需回查父 | 否决：`TaskStop` / `TaskOutput` / `/stop` 命中子 Agent 的现有能力会被破坏，属于行为回退 |

拆分后的归属（**评审后修正**：原方案让 `runCancellation` 父子共享，这是错的——`SubAgentRunner:240` 的 `bindCancellation(cancellationOverride)` 会把后台任务令牌**覆盖**掉 `ActiveAgentRunRegistry` 注入的用户 stop 令牌，导致 `/stop` 杀不住父 run）：

| 状态 | 现归属 | 新归属 | 共享性 |
|---|---|---|---|
| `sessionTaskList` | `RunControl` | `SessionControl` | 父子共享（但必须**立即物化**，见决策 5） |
| `backgroundTasks` | `RunControl` | `SessionControl` | 父子共享（同上） |
| `runCancellation` | `RunControl` | `RunControl` | **run 级独占**；父令牌显式下传，子令牌可覆盖自己 |
| `turnClosed` | `RunControl` | `RunControl` | **run 级独占**（回归根因） |
| `pendingInjects` | `RunControl` | `RunControl` | **run 级独占**（子 Agent 用自己的 mailbox 队列） |

`/stop` 语义的新实现：`RunControl` 持有 `RunCancellation` 字段但**不再提供无条件的 `bindCancellation` 覆盖写**。改为「令牌链」：`RunControl` 保存 `parentCancellation`（只读引用）+ `ownCancellation`（可覆盖），`isCancelled()` 返回 `own.isCancelled() || parent.isCancelled()`。这样：

- 父 `/stop` → 父令牌置位 → 子的 `isCancelled()` 透过 `parentCancellation` 立刻为 true（`/stop` 杀得到嵌套子 Agent，能力不退化）
- 后台子 Agent 覆盖 `ownCancellation` 为任务级令牌 → `TaskStop` 只杀任务，不误伤父 run
- 两者互不覆盖，取消范围由链式结构表达，不需要注释约定

**决策 5：`SessionControl` 必须在 `SubAgentContextFactory` 立即物化，不能继续惰性**

评审发现 HEAD 的 `.sessionTaskList(parent.requireSessionTaskList())` / `.backgroundTasks(parent.requireBackgroundTasks())` 是**eager 调用**，这不是偶然：子 Agent 的 `sessionId` 是 `sub_<agentId>`（`SubAgentContextFactory:91`），而 `AgentContext.requireSessionTaskList()` 用**自己的** `sessionId` 推导 `listId`。改成共享 `RunControl` 后，若子 Agent 先调 `requireSessionTaskList()`，会用 `sub_<agentId>` 建 store 并绑进共享控制面，父 Agent 后续的 TaskList/TodoWrite 就全落到子会话 ID 上，用户可见的会话 todo 列表为空。

同理 `requireBackgroundTasks()` 会用子 key 建 `RuntimeBackgroundTaskRegistry`，父的 `TaskOutput`/`TaskStop` 全部 miss。**修法：`SubAgentContextFactory` 必须保留 HEAD 的 eager 调用**（`parent.requireSessionTaskList()` / `parent.requireBackgroundTasks()`），在 spawn 时就用父的 sessionId 把两个 store 钉进共享的 `SessionControl`。

**决策 2：直接删 `BaseTool.execute(Object)`，而不是保留为 `default` 抛异常**

删除后 24 处测试调用改为传 `AgentContext`。保留 deprecated 重载只会让「无 AgentContext」这条失败路径继续存在于 37 个工具里；删掉后 `context == null` 检查只在真正可能为 null 的边界（后台/测试路径显式传 null）保留，且文案改为不泄露实现细节。

**决策 3：`resolveXxx` 样板收敛到 `AgentContext`，而不是新建 `ToolDependencies` 门面**

`AgentContext` 已有 `@Getter`，`getRuntimeDependencies()` 已是规范访问器。新增门面会多一层间接；直接在 `AgentContext` 上暴露三个语义化 getter（`subAgentRunner()` / `activeAgentRunRegistry()` / `planArtifactStore()`），8 处样板直接消失。

**决策 4：`DeferredToolEntry` 增加 context-aware 解析，而不是让 deferred 目录缓存错 schema**

`localEntry` 现在拍 no-context 快照。改为：entry 持有 `BaseTool` 引用 + 一个 `Function<AgentContext, Map>` 解析器，在 `ToolDescribeTool` / `ToolSearchTool` 执行期用本次 context 求值。这样 browser/Agent 未来进 deferred 名单也不会双 schema。

## Project Structure

### Documentation (this feature)

```text
specs/026-stateless-tool-contract-convergence/
├── plan.md
├── spec.md
└── tasks.md
```

### Source Code (repository root)

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/
├── runtime/cancel/
│   ├── RunControl.java                    # 拆分：只留 run 级（含取消令牌链）
│   ├── SessionControl.java                # 新增：会话级共享
│   └── ActiveAgentRunRegistry.java        # bindContext 改调 control 的令牌链
├── runtime/agent/
│   ├── AgentContext.java                  # control/sessionControl 双访问器 + facade
│   └── BaseAgent.java
├── runtime/subagent/
│   ├── SubAgentContextFactory.java        # 只共享 sessionControl（回归修复点）
│   └── SubAgentRunner.java
├── runtime/tool/
│   ├── BaseTool.java                      # 删 1-arg execute
│   ├── ToolCollection.java                # 删 1-arg overload
│   └── common/**, browser/**, workspace/**  # 删 stub + null 检查
├── runtime/llm/
│   └── LlmRequestAssembler.java           # 删 1-arg overload
└── runtime/tool/deferred/
    └── DeferredToolEntry.java             # context-aware schema 解析

Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/
├── BrowserCodeCapability.java             # 已传 context，无需改
└── HostCodeCapability.java                # 已传 context，无需改

ui/src/
├── lib/shikiTokens.ts                     # fg/bg 与 shouldUseSyntaxHighlighting 接消费方
└── components/Dialogue/Timeline.tsx       # 还原无关注缩进重排
```

## Verification Plan

每个 Phase 都有独立可执行验证，按顺序累计。

| 阶段 | 验证命令 / 方法 | 通过标准 |
|---|---|---|
| P0 回归测试先行 | 新增 `SubAgentControlIsolationTest` 跑红 | 复现 `turnClosed` / 令牌覆盖 / inject 队列三类泄漏 |
| P1 拆分 | `mvn -pl Cute-agent-domain -am compile -DskipTests` + 上述测试转绿 | 编译通过 + 新测试绿 |
| P2 删 stub | `mvn -pl Cute-agent-domain -am test -DskipTests=false` | domain 全绿 |
| P2 app 层 | `mvn -pl Cute-agent-app test -Dtest='*BoundaryTest,*Background*,*SubAgent*,*SendMessage*' -DskipTests=false` | 全绿 |
| P3 收样板 | 编译 + P2 全量回归 | 全绿 |
| P4 deferred | domain + app 两个模块的 deferred 测试（见 tasks.md T035） | 全绿 |
| P5 纯删除 | `mvn clean compile -DskipTests` + `pnpm check:tokens` + `pnpm test` | 编译 0 错误 / 0 违规 / UI 维持 2 失败基线 |
| P5 前端回归 | 深色模式下目视 `WorkspaceImageGeneration` 涂抹编辑器、`DeepSearchChapterPanel`、`SearchListRenderer` | 工具条/卡片文字可读，非近黑叠黑 |
| P6 终局守卫 | 精确 grep 计数（见 tasks.md T050–T055） | 全部归零或达到目标值 |

## Phase 总览

| Phase | 主题 | 风险 | 净代码 |
|---|---|---|---|
| P0 | 回归测试先行（锁行为） | 无（只加测试） | +150 行测试 |
| P1 | `RunControl` 拆分（含令牌链）+ eager 物化 + 修 3 个回归 | **高**（改共享语义） | ≈ +80 行 |
| P2 | 删 1-arg stub + null 检查 | 中（触 44 文件） | **-700 行** |
| P3 | 收敛 8 处 resolveXxx 样板 | 中 | -90 行 |
| P4 | deferred schema context-aware + `denyIfNotWhitelisted` 穿 context | 中 | +60 行 |
| P5 | 纯删除（死 overload/wrapper/导入/UI API）+ 前端 4 处回归 | 低 | -140 行 |
| P6 | 终局守卫 + 文档 | 无 | +70 行守卫 |

P0–P1 是一个可独立发布的原子单元（含回归修复）；P2–P6 是纯清理，可分批提交。
