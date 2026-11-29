---
title: 长期记忆体系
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
当前页面位于文档目录的 **深入理解 → Agent 运行时核心 → 长期记忆体系**，标记为 `[You are currently here]`。本页只讨论 Cute-agent 中跨会话持久化记忆的建模、归属、写入、注入、后台整理与运行约束；它不展开工作记忆压缩细节、执行账本 Schema 或 Skill Runtime 的实现。长期记忆的核心实现集中在 `domain.agent.memory.ltm` 与 `infrastructure.memory`，由 `LtmManager` 统一编排 Provider、提示词片段、预取与生命周期钩子。Sources: [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java)

## 1. 架构定位：长期记忆不是对话历史

这里的“长期记忆”是**有界、策展、可跨会话复用的稳定事实**，不是完整对话日志，也不是任务执行流水。写入规范明确区分两类目标：`user` 保存身份、偏好、沟通风格、反复修正与工作方式期待；`curated` 保存稳定的环境或项目事实；同时显式排除临时 TODO、任务进度、完成日志、PR/Issue 号、commit SHA、原始数据和完整 SOP，并建议这类过去轮次细节改用 `session_search`。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

从架构上看，LTM 由三条通路协同：**同步注入通路**把策展快照或外部 Provider 召回内容在轮次开始前交给 Agent；**显式写入通路**通过 `memory` 工具让模型在对话中直接 add/replace/remove；**后台整理通路**通过压缩前 flush 与周期性 review 再进行小回合抽取。所有通路都围绕 `MemoryProvider` 抽象展开，内置 Provider 不占用外部槽位，外部 Provider 全局只允许一个，避免同一工具名和生命周期事件被多个后端重复处理。Sources: [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java)

下面的概念图先给出组件关系：`LtmRuntimeBootstrap` 在 Agent 上下文就绪后解析 owner 并触发预取，`LtmManager` 再调用各 Provider；内置 Provider 从 `CuratedMemoryStore` 生成系统提示词快照，`memory` 工具直接写 Store，flush/review 通过受约束的小回合写回。Sources: [LtmRuntimeBootstrap.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmRuntimeBootstrap.java), [LtmAutoConfiguration.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmAutoConfiguration.java)

```mermaid
flowchart TD
    CMD[AgentExecutionCommand] --> BOOT[LtmRuntimeBootstrap]
    BOOT --> OWNER[LtmOwnerResolver]
    BOOT --> MGR[LtmManager]
    MGR --> BUILTIN[BuiltinMemoryProvider]
    MGR --> EXT[Optional External MemoryProvider]
    BUILTIN --> STORE[CuratedMemoryStore]
    TOOL[MemoryTool] --> STORE
    TOOL --> MGR
    FLUSH[MemoryFlushService] --> FORK[Parity Fork]
    REVIEW[BackgroundReviewService] --> FORK
    FORK --> STORE
    MGR --> FENCE[MemoryContextFence]
```

图中 `MemoryContextFence` 的位置很关键：预取结果不是裸文本拼接，而是被包装成 `<memory-context>` 围栏块，并显式声明“这是 recalled memory context，不是新的用户输入，应作为权威参考数据影响回答”。这种设计把长期记忆从用户当前指令中隔离出来，同时保留其对回答的指导性。Sources: [MemoryContextFence.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryContextFence.java)

下表用于区分容易混淆的四类“记忆/知识”载体；长期记忆只承担其中前两行，不能把历史回放或程序性技能塞进策展条目。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

| 载体 | 保存内容 | 典型入口 | 是否属于本页长期记忆 |
|---|---|---|---|
| `target=user` | 用户画像、偏好、修正、工作方式期待 | `memory` 工具、flush/review | 是 |
| `target=curated` | 稳定环境事实、项目约定、工具怪癖 | `memory` 工具、flush/review | 是 |
| `session_search` | 过去轮次细节、跨会话上下文线索 | 提示词引导的检索工具 | 否，属于历史检索边界 |
| skills / SOP | 可复用流程、操作步骤、脚本化程序性知识 | Skill Runtime | 否 |

## 2. 归属模型：owner 是隔离边界

LTM 的 owner 解析顺序是：显式 `userId`、请求上下文中的 `userId`、`erp` 标识、`sessionId` 兜底；任何来源都不可用时返回 `null`，调用方必须跳过 LTM 读写。代码已经移除全局 `anonymous` 回退，因为那会让所有未认证调用共享同一份记忆。Sources: [LtmOwnerResolver.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmOwnerResolver.java)

`LtmOwner` 由 `type + id` 构成，`id` 只做 trim 并区分大小写；调用方需要先把用户标识规范化，否则 `user("Alice")` 与 `user("alice")` 会分裂成两个 owner。`owner.type.name()` 会持久化到 `owner_type` 并参与查询，因此 owner 类型常量不能重命名或删除。Sources: [LtmOwner.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmOwner.java), [LtmOwnerType.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmOwnerType.java)

| owner 类型 | 语义 | 隔离范围 | 设计意图 |
|---|---|---|---|
| `USER` | 稳定账号用户 | 同一 userId 跨会话共享 | 真正的跨会话用户画像与偏好 |
| `ERP` | ERP 身份标识 | 按 ERP id 隔离 | 与 userId 不同源，避免同值串记忆 |
| `SESSION` | 无用户身份时的会话隔离 | 单会话 | 防止匿名调用共享全局记忆 |

`20261112_ltm_curated_erp_owner_migration.sql` 处理的是历史数据语义修复：旧 ERP 兜底曾把某些行写成 `USER`，迁移脚本依据 `user_account`、`ai_agent_dialogue_session` 与 `ai_agent_dialogue_run` 的关系判定受影响行，并把 `owner_type` 从 `USER` 改为 `ERP`，但保留 `owner_id` 原值以匹配 `selectActive(ownerType, ownerId, ...)` 查询契约。Sources: [20261112_ltm_curated_erp_owner_migration.sql](db/migrations/20261112_ltm_curated_erp_owner_migration.sql)

迁移脚本先创建备份表，再执行受条件约束的 UPDATE，最后给出验收与回滚语句；它要求真实 `userId` 行即使与会话身份不一致也不能进入迁移集合。这类迁移改变了 owner 语义，属于权限边界变更，执行前必须保留备份并按脚本中的验收查询复核。Sources: [20261112_ltm_curated_erp_owner_migration.sql](db/migrations/20261112_ltm_curated_erp_owner_migration.sql), [20261112_ltm_curated_erp_owner_migration.sql](db/migrations/20261112_ltm_curated_erp_owner_migration.sql), [20261112_ltm_curated_erp_owner_migration.sql](db/migrations/20261112_ltm_curated_erp_owner_migration.sql)

## 3. 持久化模型：有界策展 Store

`CuratedMemoryStore` 是用户级有界策展记忆端口，接口注释明确禁止向量索引，只采用全量快照注入；默认单次快照读取上限为 500 条，实际实现必须把 LIMIT 下推到查询，避免大量短条目造成热路径全量扫描。Sources: [CuratedMemoryStore.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/CuratedMemoryStore.java)

`CuratedMemoryEntry` 表示一条策展条目，包含 `ownerType`、`ownerId`、`scope`、`content`、`status`、`sourceSessionId`、`sourceRequestId` 与 `writeOrigin`。`status` 区分 `ACTIVE`、`PENDING_APPROVAL`、`DELETED`，`source` 字段保留了写入来源，便于后台审计与回溯，但不混入 Execution Ledger 的运行事件。Sources: [CuratedMemoryEntry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/CuratedMemoryEntry.java)

`MyBatisCuratedMemoryStore` 是 MySQL 持久化实现，默认 `curated` 上限 2200 字符、`user` 上限 1375 字符；字符统计会包含条目间的 `\n§\n` 分隔符，所以容量判断与最终快照口径一致。Sources: [MyBatisCuratedMemoryStore.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MyBatisCuratedMemoryStore.java), [MyBatisCuratedMemoryStore.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MyBatisCuratedMemoryStore.java)

写操作采用“先读活跃集合、再校验、后落库”的策略：`add` 拒绝空内容、重复内容和超容量写入；`replace` 与 `remove` 通过 `old_text` 子串匹配，零匹配或多匹配都会失败，从机制上避免模糊删除。Sources: [MyBatisCuratedMemoryStore.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MyBatisCuratedMemoryStore.java), [MyBatisCuratedMemoryStore.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MyBatisCuratedMemoryStore.java)

| 操作 | 匹配方式 | 容量策略 | 失败分支 |
|---|---|---|---|
| `add` | 与现有 content 全等去重 | 计算现有字符 + 分隔符 + 新文本，超上限拒绝 | 空文本、重复、超限、insert 0 行、异常 |
| `replace` | `old_text` 必须是唯一子串 | 试算替换后的总字符数 | 参数为空、零匹配、多匹配、替换后超限 |
| `remove` | `old_text` 必须是唯一子串 | 不需要扩容 | 参数为空、零匹配、多匹配 |

快照格式固定为两个区块：`MEMORY (curated notes)` 与 `USER PROFILE`，每个区块头部输出占用百分比和 `used/limit` 字符数，条目按 `id ASC` 顺序稳定排列。Sources: [MyBatisCuratedMemoryStore.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MyBatisCuratedMemoryStore.java)

MyBatis Mapper 对应表 `ai_agent_ltm_curated_entry`：插入时写入 `deleted=0` 与当前时间；删除是软删除，同时把 `status` 改为 `DELETED`；查询只取 `deleted=0 AND status='ACTIVE'`，并按 `owner_type`、`owner_id`、`scope` 过滤后 LIMIT。Sources: [ltm_curated_entry_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/ltm_curated_entry_mapper.xml), [ltm_curated_entry_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/ltm_curated_entry_mapper.xml), [ltm_curated_entry_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/ltm_curated_entry_mapper.xml)

## 4. Provider 与运行时编排

`LtmManager` 维护 Provider 列表和工具路由表。注册时，如果 Provider 声明 `isExternal()=true`，全局只允许一个外部 Provider；如果 `isAvailable()=false`，则不注册，并释放外部槽位。工具 schema 中的 `name` 会在注册阶段固定路由到对应 Provider，调用阶段只做参数补齐和异常 JSON 化。Sources: [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java), [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java)

`MemoryProvider` 接口把不同钩子明确分成不同执行上下文，并要求实现自行保证线程安全：同步 `prefetch` 可与后台 `syncTurn`、会话边界回调、调用方线程上的 `initialize/systemPromptBlock/handleToolCall` 并发重叠，不能依赖未保护的实例可变状态或 ThreadLocal 跨钩子传值。Sources: [MemoryProvider.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryProvider.java)

| 执行上下文 | 线程池/调用方 | 主要方法 | 关键约束 |
|---|---|---|---|
| 初始化与提示词 | 调用方线程 | `initialize`、`systemPromptBlock` | 单 Provider 失败被隔离，不阻断主链路 |
| 同步预取 | `ltm-prefetch` 单线程 | `prefetch` | 外部 Provider 受 `prefetchTimeoutMs` 超时保护 |
| 后台任务 | `ltm-bg` 单线程 | `queuePrefetch`、`syncTurn`、`onSessionEnd`、`onSessionSwitch` | 与预取隔离，避免慢任务拖垮当前轮提示词 |
| 工具调用 | 调用方线程 | `handleToolCall` | 工具名注册时静态路由，异常转成失败 JSON |

`initializeAll`、`buildSystemPrompt`、`prefetchAll`、`onPreCompress` 都逐 Provider 捕获异常；同步预取会汇总所有 Provider 的结果，再交给 `MemoryContextFence.buildBlock` 生成围栏块。异步预取只排队，不进入当前提示词，以免多个外部请求争抢上下文或连接资源。Sources: [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java), [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java)

`BuiltinMemoryProvider` 是非 external Provider，它在 `initialize` 阶段保存 owner，并在 `systemPromptBlock` 中调用 `CuratedMemoryStore.formatSnapshot(owner)` 生成内置记忆快照。也就是说，策展记忆的注入不是每次临时拼装业务数据，而是通过 Provider 抽象统一进入系统提示词。Sources: [BuiltinMemoryProvider.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BuiltinMemoryProvider.java)

配置由 `memory.ltm` 前缀驱动：可开关 LTM、选择 `none/holographic/openviking` Provider、设置 OpenViking endpoint、预取超时、flush 最小用户轮数、策展字符上限、flush 与后台 review 参数、sessionSearch 开关。`LtmAutoConfiguration` 在 DAO 存在时装配 `MyBatisCuratedMemoryStore`，否则降级到 `InMemoryCuratedMemoryStore` 并明确警告“memory tool success will NOT write MySQL”。Sources: [LtmProperties.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmProperties.java), [LtmAutoConfiguration.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmAutoConfiguration.java)

| 配置项 | 默认值 | 作用 | 风险点 |
|---|---:|---|---|
| `memory.ltm.enabled` | `true` | 总开关 | 关闭后相关 Bean 不装配 |
| `memory.ltm.provider` | `none` | 外部 Provider 选择 | 外部 Provider 全局唯一 |
| `memory.ltm.prefetchTimeoutMs` | `8000` | 外部同步预取超时 | 超时会取消 Future 并返回空结果 |
| `memory.ltm.curated.charLimit` | `2200` | curated scope 字符上限 | add/replace 会拒绝超限 |
| `memory.ltm.curated.userCharLimit` | `1375` | user scope 字符上限 | 用户画像必须更精简 |
| `memory.ltm.flush.enabled` | `true` | 压缩前 flush 开关 | 关闭后只依赖主链路工具写入 |
| `memory.ltm.flushMinTurns` | `6` | 触发 flush 的最小用户轮数 | 低值会增加 fork 成本 |
| `memory.ltm.backgroundReview.enabled` | `true` | 周期性 review 开关 | 间隔过小会增加后台 LLM 调用 |
| `memory.ltm.backgroundReview.nudgeInterval` | `10` | review 频率 | 与 timeout 共同决定成本与延迟 |

## 5. Agent 可见工具与提示词契约

`memory` 工具名固定为 `memory`，描述直接复用 `LtmPromptGuidance.MEMORY_TOOL_DESCRIPTION`，参数 schema 支持 `action`、`target`、`content`、`old_text` 与批量 `operations`。单个变更使用裸字段，批量整理使用 `operations` 数组；`target` 只允许 `user` 或 `curated`。Sources: [MemoryTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/MemoryTool.java), [MemoryTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/MemoryTool.java)

| 参数 | 类型 | 必填条件 | 含义 |
|---|---|---|---|
| `action` | string enum | 总是必填 | `add`、`replace`、`remove` |
| `target` | string enum | 总是必填 | `user` 或 `curated` |
| `content` | string | add/replace | 新条目内容 |
| `old_text` | string | replace/remove | 用于定位条目的唯一短子串 |
| `operations` | array | 批量写入 | 每项包含 action/content/old_text |

工具执行时会先检查 `LtmMemoryGuard`，再解析 Store 与 owner；owner 优先取 `AgentContext.getLtmOwner()`，否则按 session 兜底解析，仍无 owner 时返回 `memory owner unavailable`。每个成功且非 staged 的写入都会携带 `session_id`、`request_id`、`write_origin=assistant_tool` 等元数据通知外部 Provider 镜像。Sources: [MemoryTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/MemoryTool.java), [MemoryTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/MemoryTool.java)

写入规范是整个体系的“唯一文本源”：主 Agent 提示词、工具 schema、后台复盘 fork、压缩前 flush fork 与紧凑提醒都引用同一组规则，避免不同入口对“什么值得记忆”产生漂移。优先级明确为“用户偏好与修正 > 环境事实 > 程序性知识”，并强调最佳记忆是能阻止用户重复解释或反复纠偏的事实。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java), [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

条目文本必须是声明式事实，而不是对未来的命令。例如“User prefers concise responses”是合法记忆，“Always respond concisely”会在未来被重新读取为覆盖当前请求的指令；同理，项目事实应写成“Project uses pytest with xdist”，而不是“Run tests with pytest -n 4”。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

工具提示还定义了容量耗尽时的恢复协议：如果 add 因容量被拒绝，响应会返回 `used/limit`，模型应在一个批次中缩短或删除过时条目并同时加入新内容，而不是静默丢弃。这是“有界记忆”能长期稳定工作的关键交互约束。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

## 6. 写入路径：显式工具、回合同步、flush 与 review

LTM 的生命周期入口分为四类：轮次开始的 bootstrap、成功回合后的 sync、压缩前 flush、周期性 background review。下面时序图展示主请求与后台整理的关系；需要特别注意，sync 会先复制消息快照，后台 review 只接收可见消息，`modelOnly` 的内部通知不会进入长期记忆。Sources: [LtmTurnSyncSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java), [LtmTurnSyncSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java)

```mermaid
sequenceDiagram
    participant U as User Turn
    participant B as LtmRuntimeBootstrap
    participant M as LtmManager
    participant T as MemoryTool
    participant S as CuratedMemoryStore
    participant F as Flush/Review Fork

    U->>B: 创建 AgentContext
    B->>B: 解析 LtmOwner
    B->>M: initializeAll + prefetchAll
    U->>T: 可选 add/replace/remove
    T->>S: 直接写入策展记忆
    U->>U: 成功回合结束
    U->>M: syncAll + queuePrefetchAll
    U->>F: review 按频率调度
    Note over F: 压缩前或周期性小回合
    F->>S: 受白名单约束写入
```

`LtmRuntimeBootstrap` 在身份缺失时把 `ltmMemoryContext` 置空并直接返回，形成 fail-closed 行为；有 owner 时才初始化 Provider，并在 query 非空时执行同步预取。这说明 LTM 的读路径不是“尽力而为地猜身份”，而是以明确 owner 为前提。Sources: [LtmRuntimeBootstrap.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmRuntimeBootstrap.java)

`LtmTurnSyncSupport` 只处理成功 turn，并且跳过 `skipMemory` 与禁用副作用的上下文；子 Agent 是临时执行上下文，不能向共享用户 LTM sync 或调度 review。它从执行器内存中取一次消息快照，同时用于同步与复盘，避免两处读到不同版本。Sources: [LtmTurnSyncSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java), [LtmTurnSyncSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java)

成功回合后，若存在 `BackgroundReviewService`，同步逻辑会把 sessionId、requestId、owner、用户 query、assistant 回答、可见消息快照、父 system prompt 与父工具集合交给 review；如果上下文没有 owner，会再次按 session 兜底解析，仍无身份则跳过，避免把内容写入共享匿名 owner。Sources: [LtmTurnSyncSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmTurnSyncSupport.java)

压缩前 flush 采用独立小回合：它要求消息非空、未禁用、非嵌套 fork、owner 非空、请求与会话未在处理中，并满足最小用户轮数；随后用父 system/tools parity 与窗口消息执行 `runParityFork`。`FlushResult` 明确区分 `skipped` 与 `failed`，避免把策略跳过误报成系统故障。Sources: [MemoryFlushServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MemoryFlushServiceImpl.java), [MemoryFlushServiceImpl.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MemoryFlushServiceImpl.java), [MemoryFlushService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryFlushService.java)

flush 的策略层提供两个关键提示：`shouldFlush` 只有在实际将压缩且用户轮数达到阈值时才为真；`prependFlushNudge` 与 `prependPostCompactReminder` 会把统一提示插入消息列表，前者提醒模型在压缩前保存长期事实，后者提醒压缩后不要重新执行摘要流程。Sources: [MemoryFlushPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryFlushPolicy.java), [MemoryFlushPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryFlushPolicy.java)

后台 review 的契约是“同模型 + 父 system/tools 原样 + 全量 messages 重放 + runtime memory 白名单”。review fork 可使用 `memory`、`workspace_*`、`skill_view`、`skills_search`、`bash` 这些策展工具；flush fork 更严格，只能调用 `memory`，其他工具即使仍在列表中也会在运行时被拒绝。Sources: [BackgroundReviewService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/BackgroundReviewService.java), [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

review 指令要求模型主动判断是否需要更新记忆或技能：用户画像、偏好、个人细节与行为期待写入 `target=user`，稳定环境与项目约定写入 `target=curated`；可复用流程应进入 skill 而不是 memory；如果没有值得保存的新事实，应输出 “Nothing to save.” 且不调用工具。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

## 7. 安全边界与运维要点

LTM 的失败处理遵循“记忆不能反向破坏主请求”的原则：初始化、提示词生成、预取、后台同步、会话边界、工具镜像与 shutdown 都捕获异常并记录日志；外部同步预取超时会取消 Future 并返回空结果。代价是记忆写入或召回失败通常不会让主 Agent 失败，因此需要通过日志、fork 执行事件和配置检查来观测。Sources: [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java), [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java), [LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java)

| 场景 | 系统行为 | 开发者关注点 |
|---|---|---|
| userId 为空 | 依次尝试 ERP、session；全空则跳过 | 不要依赖 anonymous 共享记忆 |
| 子 Agent | `skipMemory=true` 时跳过 LTM 生命周期 | 子 Agent 不污染共享用户记忆 |
| 副作用禁用 | 跳过 turn sync 与 review 调度 | 适合只读/评估类调用 |
| 外部 Provider 超时 | 取消等待，当前轮返回空记忆上下文 | 调整 `prefetchTimeoutMs` 前先看尾部延迟 |
| DAO 缺失 | 降级为内存 Store 并告警 | 工具可能“成功”但不写 MySQL |
| 容量满 | add/replace 返回 used/limit | 用一次 batch 合并或删除旧条目 |

操作上，修改 owner 语义必须同时考虑查询契约和历史数据；当前 SQL 迁移保留 `owner_id` 裸值，只修 `owner_type`，因为 `MyBatisCuratedMemoryStore.listActive` 使用 owner 的 `type.name()` 与 `id` 直接查询。若未来调整 owner key 编码方式，必须同步审视 Mapper 查询、备份表和回滚语句。Sources: [20261112_ltm_curated_erp_owner_migration.sql](db/migrations/20261112_ltm_curated_erp_owner_migration.sql), [MyBatisCuratedMemoryStore.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/MyBatisCuratedMemoryStore.java)

调优时不要把 LTM 当成“越多越好”的召回库：策展 Store 明确禁止向量索引，只做全量快照注入，并通过字符上限保持提示词稳定；对过去轮次细节应使用 `session_search` 引导，对程序性流程应使用 skills/SOP。Sources: [CuratedMemoryStore.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/CuratedMemoryStore.java), [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java), [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java)

## 8. 设计取舍

长期记忆体系的核心取舍是用**强约束换稳定性**：限制容量、限制内容类型、限制 owner 解析、限制 fork 工具权限、限制外部 Provider 数量，换取提示词可控、身份不串扰、后台写入可审计和主链路不被记忆后端拖垮。理解这些约束比理解单个类更重要，因为多数故障都来自绕过约束，例如把任务进度写进 memory、在匿名上下文共享记忆、或在 DAO 缺失时误以为工具写入已持久化。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java), [LtmOwnerResolver.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmOwnerResolver.java), [LtmAutoConfiguration.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/LtmAutoConfiguration.java)

| 模式 | 带来的收益 | 代价/约束 |
|---|---|---|
| 有界快照注入 | 提示词可预测，不依赖向量召回质量 | 容量满时必须主动策展 |
| owner fail-closed | 避免跨用户、跨身份串记忆 | 身份缺失时宁可不写 |
| 单外部 Provider | 防止工具路由和生命周期重复执行 | 多外部后端需要上层合并后再接入 |
| 独立预取线程池 | 慢后台任务不阻塞当前轮提示词 | 外部召回仍有超时上限 |
| parity fork | 后台写入接近主 Agent 的语义与工具环境 | 需要额外 LLM 调用与权限白名单 |
| 软删除 + status | 保留审计痕迹 | 活跃查询必须同时过滤 deleted 与 status |

## 9. 下一步阅读

要理解 LTM 与上下文压缩如何衔接，继续阅读 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)；要理解 `session_search` 所依赖的历史事实来源，阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；要理解“流程不进 memory、应进 skills”的另一侧实现，阅读 [Skill Runtime 与程序性记忆](./17-skill-runtime-yu-cheng-xu-xing-ji-yi.md)；要核对表结构与迁移治理，阅读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)。Sources: [LtmPromptGuidance.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmPromptGuidance.java), [MemoryFlushPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryFlushPolicy.java), [ltm_curated_entry_mapper.xml](Cute-agent-app/src/main/resources/mybatis/mapper/ltm_curated_entry_mapper.xml)