---
title: 工作记忆与上下文压缩
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
当前位置：[You are currently here] —— **工作记忆与上下文压缩**。本页聚焦一个核心问题：在多轮 ReAct 执行中，系统如何把上一轮有效消息带入下一轮模型请求，如何在上下文接近窗口阈值时压缩消息链，并保证压缩不会破坏工具协议、提示词缓存前缀、审计轨迹或长期记忆边界。这里的根本边界是：`working_memory_*` 是跨轮 prompt 投影，执行账本负责事实回放，压缩只替换投影，不改写历史账本。  
Sources: [SessionWorkingMemoryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionWorkingMemoryService.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

## 1. 从第一性原理理解：工作记忆不是历史回放

**工作记忆**在这里不是“保存所有历史消息”的同义词，而是“下一轮模型请求所需的有效前缀”。`WorkingMemoryProjector` 明确把 `working_memory` 定义为跨轮 prompt 的投影，只保存下一轮 hydrate 所需字段；压缩服务也明确说明「只改 hydrate 投影；ledger 不变」。这意味着系统同时维护两类事实：执行账本记录发生了什么，工作记忆投影决定模型下一轮看到什么。  
Sources: [WorkingMemoryProjector.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

`SessionWorkingMemoryService` 给出了这一抽象的对外契约：`loadReadyMessages` 在下一轮开始前加载 READY 消息链，`persistTurn` 在 run 成功后写入本轮 delta，`replaceReadyProjection` 只在压缩场景下整体替换 READY turns。这个接口还规定了两个高级开发者必须记住的工程约束：读写按 `sessionId + memoryScope` 隔离；压缩替换旧 turns 时必须在同一事务内完成“旧投影失效 + 新投影写入”。  
Sources: [SessionWorkingMemoryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionWorkingMemoryService.java) [SessionWorkingMemoryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionWorkingMemoryService.java)

与工作记忆投影相邻的是 `SessionContextMemoryService`：它可以把执行账本 hydrate 为模型可见的 `Message` 链，但 `buildHistoryDialogue` 被标记为仅兼容/调试，不再作为 LLM 主输入。理解这点可以避免把“账本重放”误认为“当前上下文主路径”；前者更适合审计与历史回放，后者服务于下一轮 prompt 续写。  
Sources: [SessionContextMemoryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextMemoryService.java)

## 2. 组件关系与模块边界

下面的关系图用于建立心智模型：矩形表示领域服务或运行时组件，圆柱体表示持久化结构。阅读时请先把注意力放在三条主链路上：**装载链路**从 `working_memory_*` 读出 READY 投影进入 `AgentContext`；**压缩链路**在每步主模型调用前由 `BaseAgent` 触发；**持久化链路**在 run 成功后只写本轮 delta，压缩则通过 `replaceReadyProjection` 生成新的 compact turn。  
Sources: [PrepareAgentContextAssembly.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) [SessionWorkingMemoryServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java)

```mermaid
flowchart LR
    subgraph Domain["Domain / Runtime"]
        CMD["AgentExecutionCommand<br/>workingMemoryMessages"]
        CTX["AgentContext<br/>workingMemoryMessages"]
        BASE["BaseAgent<br/>compactWorkingMemoryIfNeeded"]
        WM["SessionWorkingMemoryService"]
        CS["SessionContextCompactionService"]
        CP["WorkingMemoryCompactor"]
        PR["CompactionPrompt"]
        PJ["WorkingMemoryProjector"]
    end

    subgraph Infra["Infrastructure"]
        WMIMPL["SessionWorkingMemoryServiceImpl"]
        CSIMPL["SessionContextCompactionServiceImpl"]
    end

    subgraph Store["Persistence"]
        TURN[("ai_agent_working_memory_turn")]
        MSG[("ai_agent_working_memory_message")]
        AUDIT[("ai_agent_working_memory_compaction")]
        LEDGER[("Execution Ledger")]
    end

    CMD --> CTX
    WM --> WMIMPL
    WMIMPL --> TURN
    WMIMPL --> MSG
    PJ --> WMIMPL
    BASE --> CS
    CS --> CSIMPL
    CSIMPL --> CP
    CSIMPL --> PR
    CSIMPL --> AUDIT
    CSIMPL --> WM
    CSIMPL -. "不改写" .-> LEDGER
```

投影层的关键实现是 `WorkingMemoryProjector.project` 与 `hydrate`：project 会保留 `role`、`content`、`reasoningContent`、`toolCallId`、`toolCallsJson`、`base64Image`、`messageKind`、`visibility` 与 `originMessageKey`；hydrate 会恢复这些字段，尤其不能丢失 `originMessageKey`，否则 Responses 协议中的 `llm:<invocationId>` 锚点会在重新投影时失效。未知 role 不会被猜测成 USER，而是跳过，避免把历史内容错误地当作用户输入注入 prompt。  
Sources: [WorkingMemoryProjector.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java) [WorkingMemoryProjector.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java)

作用域模型已经统一到 `main`。`WorkingMemoryScopes.normalize` 只做空白回退与 trim，不迁移历史 `sub:{agentId}`；迁移脚本把旧子 Agent 记忆从父会话的 `sub:` 作用域搬到 `(childSessionId, main)`，使父派发子 Agent 与用户从会话树进入子会话续聊时读写同一份主视图。  
Sources: [WorkingMemoryScopes.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryScopes.java) [20261027_working_memory_subagent_key_unify.sql](db/migrations/20261027_working_memory_subagent_key_unify.sql)

## 3. 一轮请求中的工作记忆生命周期

以下时序图以“单步 ReAct 主模型调用前”为中心。读图时先确认一个关键事实：`applyIfNeeded` 作为兼容入口保留，但接口注释指出真正的压缩检查发生在 `BaseAgent` 每 step 主模型调用前的 mid-run 路径；这也是为什么压缩必须与 `memory`、`AgentContext`、`ContextTokenTracker` 和重复读取围栏同步。  
Sources: [SessionContextCompactionService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextCompactionService.java) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

```mermaid
sequenceDiagram
    participant Prev as 上一轮 run
    participant WM as WorkingMemoryService
    participant Req as AgentExecutionCommand
    participant Ctx as AgentContext
    participant Agent as BaseAgent
    participant Compact as CompactionService
    participant Audit as CompactionAudit

    Prev->>WM: persistTurn(turnMessages)
    WM->>WM: project messages into READY turn
    Req->>Ctx: workingMemoryMessages copied into context
    Agent->>Agent: build current memory messages
    Agent->>Compact: applyIfNeededMidRun(...)
    Compact->>Compact: microcompact / threshold decision
    alt 超阈值
        Compact->>Compact: session-memory / full-llm / local-fallback
        Compact->>WM: replaceReadyProjection(compacted)
        Compact->>Audit: insertEvent(...)
        Compact-->>Agent: compacted messages
        Agent->>Agent: memory.replaceMessages + context snapshot reset
    else 未压缩
        Compact-->>Agent: original messages
    end
    Agent->>WM: exportWorkingMemoryDelta()
```

装载阶段，`PrepareAgentContextAssembly.assemble` 把请求中的 `workingMemoryMessages` 原样放入 `AgentContext`，并初始化 ledger run；注释明确 working memory 只在本轮结束后作为下一轮 prompt 投影，因此这里不会把历史消息重新写回旧 message/transcript 主账本。  
Sources: [PrepareAgentContextAssembly.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java) [PrepareAgentContextAssembly.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java)

`BaseAgent.exportWorkingMemoryDelta` 负责避免重复写入跨轮前缀：它用 `context.workingMemoryMessages.size()` 作为 preloadSize，只导出当前消息链中超过 preload 的后缀；如果 mid-run 压缩已经把 `workingMemoryMessages` 同步为新前缀，后续 delta 仍会从正确边界计算。  
Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

存储适配器以 turn 为父记录、message 为子记录。`persistTurn` 先按 `requestId` 做幂等查重，再计算 `turnSeq`、写入 turn 与批量消息；`loadReadyMessages` 查询 READY turns、排除当前 request、按 turn 顺序 hydrate，并在 provider continuation state 查询失败时只丢弃这一附属层，不让记忆故障阻断主 Agent 请求。  
Sources: [SessionWorkingMemoryServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java) [SessionWorkingMemoryServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java)

## 4. 压缩触发：阈值不是“消息数量”，而是整包请求 token

`CompactionBudget.threshold()` 将触发阈值建模为模型上下文窗口的一个比例，默认 50%，但实现带有两个保护规则：窗口小于 512k 时比例至少抬到 75%；计算出的阈值还会受 64k 下限约束，若下限已超过窗口，则退化为窗口的 85%。因此高级开发者在排查“为什么没有压缩”时，不能只看消息数量，而要看 `system + tools + messages` 的整包估算。  
Sources: [CompactionBudget.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionBudget.java) [CompactionBudget.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionBudget.java)

`WorkingMemoryCompactor.shouldCompact` 在启用状态下比较 `estimateRequestTokens(systemPrompt, messages, tools)` 与预算阈值；完整请求估算会把 system 消息、messages 与 tools 一起交给 `TokenCounter.estimatePrompt`。服务层在 mid-run 场景下优先用 `ContextTokenTracker` 的快照与 `PromptShape` 对齐当前请求形态，消息被改写后才回退到本地估算，避免因估算口径漂移造成误触发。  
Sources: [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

配置现在只有一个来源：应用层 `CompactionProperties` 绑定 `autobots.autoagent.compaction.*`，再由 `CuteRuntimeAutoConfiguration` 构建不可变 `CompactionBudget`；压缩服务构造器直接接收该 budget，不再持有摊开的 `@Value` 字段。唯一运行时解析的是模型窗口：服务从 `CuteConfig` 选择 summary/react/planner 模型，并从 `LLMSettings.maxInputTokens` 读取窗口大小，失败时回退默认 100k。  
Sources: [CompactionProperties.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CompactionProperties.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

关键配置可按关注点划分为四组：

| 关注点 | 配置项 | 默认/语义 | 影响 |
|---|---|---:|---|
| 总开关 | `enabled`, `midRunEnabled` | `true`, `true` | 决定是否启用压缩，以及是否允许每 step 的 mid-run 检查 |
| 阈值与窗口 | `thresholdPercent`, `summaryTargetRatio` | `0.50`, `0.20` | 决定触发比例与摘要目标 token 规模 |
| 保留窗口 | `keepMinTokens`, `keepMinTextMessages`, `keepMaxTokens` | `10000`, `5`, `40000` | 决定尾部保留范围 |
| 结构保护 | `protectFirstN`, `protectLastN` | `3`, `8` | 控制 head 保护数量与 tail 最小规模 |
| 工具结果裁剪 | `microKeepRecentToolResults`, `microToolResultMaxChars` | `5`, `8000` | 控制 microcompact 对旧工具结果的清理强度 |
| LLM 摘要 | `llmEnabled`, `temperature`, `summarizerTimeoutSeconds` | `true`, `0.2`, `120s` | 控制 full-LLM compact 是否执行及超时 |
| 审计 | `auditEnabled`, `auditStoreMessages`, `persistProjection` | `true`, `true`, `true` | 控制审计事件与压缩投影回写 |

Sources: [CompactionProperties.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CompactionProperties.java) [CompactionBudget.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionBudget.java) [CompactionBudget.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionBudget.java)

## 5. 压缩策略谱系：从低成本裁剪到结构化 checkpoint

压缩不是单一算法，而是一条有优先级的策略链。服务类注释把它概括为 `microcompact → session-memory compact → full LLM compact → drop-oldest`；接口注释进一步规定了失败契约：永久失败返回入口快照并记录 `abort-unchanged`，临时失败降级为 `local-fallback` 或 `drop-oldest`，且两种结果都必须写审计事件。  
Sources: [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [SessionContextCompactionService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextCompactionService.java)

| 策略 | 触发条件 | 核心机制 | 优点 | 风险/约束 |
|---|---|---|---|---|
| `micro-only` | microcompact 后已低于阈值 | 清空较早 TOOL 正文，保留最近 N 条工具结果 | 无 LLM 调用，成本低 | 只有 token 真正下降才会回写投影 |
| `session-memory` | `sessionMemoryEnabled=true` 且已有 notes | 复用已有摘要 + recent tail | 避免重复调用全量摘要模型 | 可控性依赖 notes 质量 |
| `full-llm` | 仍超阈值、`llmEnabled=true`、未熔断 | 调用摘要模型生成结构化 checkpoint | 语义压缩质量最高 | 需要处理格式失败、413 与超时 |
| `local-fallback` | 临时失败或熔断打开 | 本地静态摘要 + 保留窗口 | 保证压缩链路不中断 | 语义质量低于 LLM |
| `drop-oldest` | 摘要后仍超阈值或无法摘要 | tool-safe 从最旧侧整段丢弃 | 最终兜底，稳定性强 | 可能损失较早细节 |
| `abort-unchanged` | 鉴权、配额等永久失败 | 返回入口快照，不改上下文 | 避免错误策略污染上下文 | 必须审计失败状态 |

Sources: [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

Microcompact 的目标非常具体：它只处理较早的 TOOL 结果正文，最近 N 条工具结果保持完整；旧结果被替换为 `[Old tool result content cleared]`，但 `toolCallId` 保留，确保消息协议仍成对；过长的新近结果截取前 `microToolResultMaxChars` 字符并追加截断标记，同时移除 base64 图片。  
Sources: [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java)

Full-LLM compact 先调用 `splitForFullCompact` 得到 `headEnd/tailStart/previousSummary`。它会识别已有 handoff 摘要作为迭代压缩基础，调整 head/tail 边界以保留最后 user 与最后 assistant，并把切点推到 tool pair 组外，避免 assistant 的 `tool_calls` 与对应 `tool_result` 被拆散。  
Sources: [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java) [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java)

摘要调用使用结构化 checkpoint 协议：`CompactionPrompt` 要求固定英文标题，包括 Goal、Constraints & Preferences、Completed Actions、Active State、Blocked、Key Decisions、Resolved Questions、Relevant Files 与 Critical Context，并明确禁止 XML 标签、analysis/summary 标记、工具调用和“摘要报告式”输出。这样生成的手off 是可续写的工作状态，而不是对模型的自由发挥。  
Sources: [CompactionPrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java) [CompactionPrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java)

摘要返回后会经过强校验：`formatAndValidateCompactSummary` 要求非空且必须包含 Goal、Constraints & Preferences、Active State 三个关键段；`preserveLiteralIdentifiers` 会从源消息中提取用户提供的字面标识符并加入 Critical Context，避免模型把文件名、ID、URL 等关键字面量改写掉；`groundHistoricalTaskSnapshot` 则用最近可行动用户消息纠正 Historical Task Snapshot。  
Sources: [CompactionPrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java) [CompactionPrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java) [CompactionPrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java)

最终 handoff 不会简单作为“用户消息”粗暴插入。`buildPostCompactMessages` 会基于 head 与 tail 的可见角色选择 handoff 角色；如果继续插入 USER 会破坏角色交替，就通过 `mergeHandoffIntoTail` 把摘要合并进已有 tail 消息。所有压缩结果最后都会经过 `sanitizeToolProtocol`，丢弃孤立 `tool_result`，并剥离没有 result 的 `tool_call`，从而维持模型工具调用协议合法性。  
Sources: [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java) [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java)

## 6. 一致性、失败语义与递归防护

压缩服务通过 ThreadLocal 传递 mid-run 上下文：`applyIfNeededMidRun` 设置 `LtmFlushParity`、`PromptShape` 与 token snapshot，委托给 `applyIfNeeded`，最终在 `finally` 中清理。接口明确要求这些上下文缺失时按“无该上下文”处理并回退本地估算，不能静默丢弃。  
Sources: [SessionContextCompactionService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextCompactionService.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

服务会拒绝压缩自身的递归调用：只要 `requestId` 包含 `-compact`、`-flush` 或 `-bg-review`，就原样返回；`BaseAgent` 也对 LTM flush/review fork 关闭 mid-run compact，避免递归 flush 冲掉对话快照。这是压缩与长期记忆交互时必须保留的隔离边界：本页只关心它作为前置钩子如何避免污染压缩，长期记忆体系本身见 [长期记忆体系](./13-chang-qi-ji-yi-ti-xi.md)。  
Sources: [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

失败分类以异常类型与错误文本为依据：`TimeoutException`、取消、timeout、empty、5xx、502/503/504 被视为临时失败；401/403、unauthorized、forbidden、auth、quota、billing、insufficient_quota 被视为永久失败。临时失败会累加 session 级连续失败计数，达到 `maxConsecutiveFailures` 后打开熔断并走 local fallback；成功则清空失败计数。  
Sources: [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

运行时同步是 mid-run 压缩最容易出错的一环。`BaseAgent` 只有在返回值既非 null、也非同一实例、且不等于当前消息链时才认为发生压缩；随后同时替换 `memory.replaceMessages`、`context.setWorkingMemoryMessages`，重置 token tracker，并清理 workspace/openui/skill 的重复读取围栏，保证被压缩掉的正文在下一次需要时能被重新读取。  
Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java)

## 7. 投影替换、审计与可观测性

压缩结果回写不是“更新旧消息”，而是 append-only 式的投影替换：`replaceReadyProjection` 先把同 session/scope 的 READY turns 标记为 INVALID，再插入 `entryAgent="compaction"` 的新 READY turn，并把压缩后的消息批量写入 message 表。Mapper 层通过 `selectReadyBySessionIdAndScope` 只读取 `status=1` 的 turn，通过 `markReadyInvalidBySessionIdAndScope` 完成失效更新。  
Sources: [SessionWorkingMemoryServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java) [working_memory_turn_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_turn_mapper.xml)

是否回写由 `maybePersistIfChanged` 决定：审计关闭、abort、空结果、无结构变化且无 token 节省时都不写；`micro-only` 还额外要求 token 必须下降。真正写入时，`tryPersist` 生成 `wm-compact-<uuid>` 形式的新 requestId，避免长 requestId 超出 `request_id VARCHAR(64)`，并通过 `replaceReadyProjection` 完成原子替换。  
Sources: [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

每次有效压缩会写入 `ai_agent_working_memory_compaction` 审计表，字段覆盖触发 request、compact request、策略、状态、压缩前后 token/消息数、阈值、摘要文本与错误信息。`WorkingMemoryCompactionEvent` 在构造时强制截断过大的 before/after JSON，压缩服务还会移除 base64 图片、用 `[image-omitted]` 替换，并在超限时用 SHA-256 标记原始内容，避免审计表成为新的上下文爆炸点。  
Sources: [WorkingMemoryCompactionEvent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactionEvent.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [working_memory_compaction_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_compaction_mapper.xml)

消息表保留了搜索与可见性所需的额外维度：`messageKind` 区分 query、tool_observation、assistant、system_note 与 background_notification；`visibility=MODEL_ONLY` 在 hydrate 时恢复为 `modelOnly`，但 session_search 一律不返回后台通知。这说明工作记忆投影不仅服务 prompt，也承担了“哪些历史内容可被检索、哪些只对模型可见”的边界表达。  
Sources: [WorkingMemoryProjector.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java) [working_memory_message_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_message_mapper.xml)

## 8. 高级开发者排查清单

排查“没有发生压缩”时，应按以下顺序验证：压缩是否启用、是否处于 mid-run 路径、requestId 是否被 compact/flush/bg-review 排除、当前估算是否达到阈值、`systemPrompt` 与 tools 是否纳入估算、summary/react 模型窗口是否解析正确。日志中 `context-token skip compact`、`auto-compact triggered`、`microcompact` 与 `persist compacted projection` 是最直接的观察点。  
Sources: [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java) [SessionContextCompactionServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java)

排查“压缩后模型行为异常”时，优先检查三件事：handoff 是否保留了 Goal/Active State/Historical Task Snapshot，tool pair 是否被协议清洗破坏，压缩后是否重置了 `ContextTokenTracker` 与 workspace/openui/skill 的 read-state。若使用的是 Responses 协议，还要检查 `originMessageKey` 是否在 project/hydrate 往返中保留。  
Sources: [CompactionPrompt.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java) [WorkingMemoryCompactor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java) [WorkingMemoryProjector.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryProjector.java)

排查“历史还在但下一轮看不到”时，问题通常不在 message 行本身，而在 turn 的 READY/INVALID 状态、memoryScope 是否归一为 `main`、当前 requestId 是否被排除，或 provider continuation state hydrate 失败。由于读取失败按 best-effort 返回空列表，应用日志中的 `loadReadyMessages failed` 与 `provider-state hydrate failed` 必须纳入上下文缺失排查。  
Sources: [SessionWorkingMemoryServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java) [WorkingMemoryScopes.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryScopes.java)

## 9. 与其他页面的边界

工作记忆与上下文压缩位于运行时核心链路中：理解它之前应掌握 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md) 中的消息与工具执行节奏；需要核对账本事实、历史恢复和事件投影时，继续阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；当问题进入 curated memory、flush 或跨会话长期事实时，转向 [长期记忆体系](./13-chang-qi-ji-yi-ti-xi.md)；若关注表结构、迁移与索引，参见 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)。