# Cute Agent 智能体选择与集群模式开发计划

> 日期：2026-11-18（2026-11-22 修订）
> 状态：Phase 1–7、运行期提示词稳定性收口和数据库迁移均已完成
> 范围：普通智能体选择、通用协调者集群模式、提示词按会话动态拼装、`deepThink` 字段迁移

## 1. 最终结论

普通模式和集群模式是两个互斥入口，不是两个可以自由组合的维度。

| 入口 | 主 Agent | 用户选择 | 调度能力 |
|---|---|---|---|
| 普通模式 | 用户在左上角选择的业务 Agent | 通用助手或任一已启用 Agent | 主 Agent 仍可通过 `Agent` 工具调度其他 Agent |
| 集群模式 | 唯一的通用协调者 | 只能通过输入框的“集群模式”按钮开启 | 协调者调度已启用的配置 Agent 和内置 Agent |

关键约束：

- 普通模式和集群模式只能二选一。
- 开启集群模式后，左上角直接显示“协调者”，普通 Agent 选择器只读。
- 协调者不是业务 Agent，不出现在左上角的普通选择器中。
- 协调者只有一套通用提示词，不为数据分析、深度研究、办公等场景分别创建协调者。
- 普通 Agent 和 Worker 使用同一份领域系统提示词，不维护两套人格。
- Worker 仍通过 `Agent` 工具派发；Worker 返回内容面向用户可读，不再使用面向协调者的专用终答契约。
- Worker 本次任务范围说明放在任务消息中，不写进第二份长期人格提示词。
- Worker 子会话、workspace、memory 的隔离和展示沿用现有实现，本轮不重做。
- 所有已启用的配置 Agent 默认既可出现在左上角，也可被协调者调度。
- 每条会话在第一条消息发出后绑定模式、主 Agent 和提示词快照。

## 2. 已冻结的产品决策

### 2.1 普通模式

- 默认选择“通用助手”。
- 用户可以切换到后台配置并启用的其他 Agent，例如数据分析、深度研究、办公、代码等。
- 左上角列表来自同一份 Agent 配置，不额外增加“主 Agent 可选”“Worker 可调度”两套开关。
- 普通模式主 Agent 仍可调用 `Agent` 工具；是否实际拥有该工具由工具装配策略决定，不由模式强行收回。

### 2.2 集群模式

- 输入框的“集群模式”按钮是唯一入口。
- 开启后，当前主 Agent 直接变成通用协调者。
- 左上角显示“协调者”，不能让用户再从普通 Agent 列表中另选一个主 Agent。
- 协调者根据任务自行决定直接回答，或派发一个或多个 Agent。
- 协调者负责综合 Worker 结果、处理用户沟通和给出最终答复。

### 2.3 Worker

- Worker 是一个被派发的 Agent 实例，不是第三种长期产品模式。
- Worker 与同名主 Agent 使用相同的核心规则、领域职责、工具规则和用户终答契约。
- Worker 额外收到的是一次任务说明，例如目标、边界、输入材料和期望交付。
- Worker 拥有自己的真实子会话，用户可以进入子会话查看完整过程并继续直接对话。
- 父会话展示 Worker 的摘要卡，完整内容保留在 Worker 子会话中，这是现有行为，不新增一套交互。
- Worker 的回答必须面向用户，不再输出“给协调者看的固定交付格式”。

### 2.4 切换和恢复

- 第一条用户消息发出前可以切换普通 Agent 或集群模式。
- 第一条用户消息发出后锁定。
- 中途切换必须新建会话或创建分支，不在原会话内静默换提示词。
- 页面刷新后，模式和 Agent 以数据库会话记录为准，不以浏览器内存为准。

### 2.5 老会话兼容

- 旧 `Deep Think = 1` 映射为 `collaborationMode = cluster`。
- 旧 `Deep Think = 0` 映射为 `collaborationMode = normal`。
- 旧 ReAct 会话恢复为普通模式，主 Agent 回退到内置 `general-purpose`。
- 旧 PlanSolve 会话恢复为集群模式，主 Agent 显示通用协调者。
- 旧子会话继续通过 `sub_agent_type` 恢复 Worker 类型。

## 3. 当前代码基线

| 能力 | 当前落点 |
|---|---|
| ReAct 执行链 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/` |
| PlanSolve 执行链 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/` |
| ReAct 与子 Agent 提示词 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/AgentPrompt.java` |
| PlanSolve 协调者提示词 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java` |
| 主 Agent 运行时装配 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java` |
| ReAct Agent | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java` |
| PlanSolve 主循环 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/RunReactLoopNode.java` |
| 上下文装配 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java` |
| Worker 执行 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java` |
| Agent 定义 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentDefinition.java` |
| Agent 注册表 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRegistry.java` |
| 前台 Agent 目录 | `GET /api/v1/catalog/sub-agents` |
| 子会话身份 | `session_kind`、`parent_session_id`、`root_session_id`、`sub_agent_type` |
| 子会话直聊 | `ui/src/components/Dialogue/SubAgentSessionComposer.tsx` |
| 会话表 | `ai_agent_dialogue_session` |
| 会话实体 | `DialogueSession`、`DialogueSessionView`、`DialogueSessionUpsertRecord` |
| 会话 Mapper | `dialogue_session_ledger_mapper.xml` |
| 主页 | `ui/src/pages/Home/index.tsx`、`ui/src/pages/Home/WelcomeView.tsx` |
| 输入框 | `ui/src/components/GeneralInput/index.tsx` |
| 聊天主视图 | `ui/src/components/ChatView/index.tsx` |

### 3.1 当前提示词的过渡状态

`COORDINATOR_FACING_REPLY_CONTRACT` 已被移除，当前 Worker 组装结果大致是：

```text
REACT_SYSTEM_PROMPT
+ Subagent directive
```

这不是最终状态。Worker 有独立子会话且用户可以直接对话，因此下一步应改成：

```text
AGENT_CORE_RULES
+ 当前 Agent 领域职责
+ USER_FACING_REPLY_CONTRACT
+ 当前可用能力说明
```

本次任务说明通过派发消息传给 Worker，不写进长期人格提示词。

### 3.2 当前提示词结构的问题

- `REACT_SYSTEM_PROMPT` 同时承担角色、工作方式、后台任务、并行工具、memory、skill、工作区等多类职责，职责边界混在一起。
- 角色段仍写死“深度调研与数据分析”，不适合作为通用助手和办公 Agent 的共同底座。
- memory 和 skill 规则被无条件写入 system，即使当前会话没有对应工具。
- PlanSolve 协调者提示词仍偏调研和分析，需要收敛为通用协调者。
- PlanSolve、Worker 和主 Agent 分散调用不同的提示词拼接方法，不利于稳定缓存和版本追踪。

## 4. 使用流程

### 4.1 普通模式启动

1. 用户进入主页。
2. 左上角默认显示“通用助手”。
3. 用户可切换任一已启用 Agent。
4. 第一条消息发送时，后端校验所选 Agent 存在且已启用。
5. 后端为该会话生成并保存稳定提示词快照。
6. 后续轮次复用该快照，直到新建会话或分支。

### 4.2 集群模式启动

1. 用户在新会话输入框点击“集群模式”。
2. 左上角切换为“协调者”，普通 Agent 选择器禁用。
3. 第一条消息发送时，后端绑定 `collaborationMode = cluster`。
4. 协调者生成计划，并决定直接回答还是派发 Agent。
5. 每个 Worker 打开自己的子会话，使用对应 Agent 的同一套领域提示词。
6. 父会话展示 Worker 摘要卡，协调者综合结果并回复用户。

### 4.3 会话后切换

- 已有消息时点击其他 Agent：提示新建会话。
- 已有消息时点击集群模式：提示新建会话。
- 集群会话中关闭集群模式：提示新建会话。
- 可通过分支机制复制必要上下文到新会话，但新旧会话各自绑定自己的模式。

### 4.4 Worker 子会话直聊

1. 用户从父会话打开 Worker 子会话。
2. 前端传入子会话 ID。
3. 后端根据持久化的 `sub_agent_type` 找到 Agent 定义。
4. 使用与派发入口相同的 Agent 系统提示词。
5. 用户消息进入该 Worker 子会话，不退回主 Agent 身份。

## 5. 会话身份模型

### 5.1 会话字段

建议在 `ai_agent_dialogue_session` 保存：

| 字段 | 类型 | 语义 |
|---|---|---|
| `main_agent_key` | `VARCHAR(64) NULL` | 普通模式选中的 Agent；集群模式为空 |
| `collaboration_mode` | `VARCHAR(16) NOT NULL` | `normal` 或 `cluster` |
| `prompt_version` | `VARCHAR(64) NULL` | 会话首次装配时的可读版本号 |
| `prompt_hash` | `CHAR(64) NULL` | 稳定提示词前缀的 SHA-256 |
| `prompt_snapshot` | `MEDIUMTEXT NULL` | 会话冻结的最终 system 前缀，内部字段，不返回前端 |

保留：

- `session_kind`
- `parent_session_id`
- `root_session_id`
- `sub_agent_type`

说明：

- `main_agent_key` 只表示普通模式主 Agent。
- 集群模式使用虚拟身份“协调者”，不写入普通 Agent key。
- `prompt_snapshot` 是为了满足“老会话不受管理员后来修改 Agent 提示词影响”的必要快照，不是新的配置中心。
- `prompt_snapshot` 只能由后端读取，不通过公开目录、会话列表或 SSE 下发。
- Worker 子会话也保存自己的 `prompt_snapshot`，由 `sub_agent_type` 和子会话首次运行确定。

### 5.2 内部执行类型

`AgentType` 可以继续作为执行链内部标识：

```text
normal  -> react
cluster -> plan_solve
```

但外部 API、数据库新字段、前端状态和用户文案统一使用 `collaborationMode`，不再暴露 `deepThink` 布尔值。

## 6. 提示词动态拼装设计

### 6.1 设计目标

借鉴 Codex 的分层思路，但不照搬其全部文本：

- 核心规则短而稳定。
- 身份和职责由当前会话选择的 Agent 决定。
- 协作规则只给需要的角色。
- 工具、skill、memory、OpenUI 等能力说明按实际可用能力注入。
- 日期、工作区、用户输入、历史、RAG 和工具结果不塞进 system prompt。
- 同一会话的稳定前缀只生成一次。
- 每个会话可以追踪版本和 hash。

### 6.2 提示词分层

| 层 | 内容 | 作用域 | 生成时机 |
|---|---|---|---|
| `AGENT_CORE_RULES` | 通用工作原则、真实性、最小修改、验证、回答风格 | 所有 Agent | 会话首次 |
| `AGENT_ROLE` | 通用助手、数据分析、深度研究、办公等 Agent 的领域职责 | 当前 Agent | 会话首次 |
| `COORDINATOR_ROLE` | 通用协调者职责、派发、综合、交付 | 集群模式 | 会话首次 |
| `COLLABORATION_RULES` | 单 Agent 的 `Agent` 工具规则，或协调者调度规则 | 按角色 | 会话首次 |
| `USER_FACING_REPLY_CONTRACT` | 先结论、用户可读、文件标记、Markdown 规则 | 用户可直聊角色 | 会话首次 |
| `BENCHMARK_REPLY_CONTRACT` | 评测专用 `FINAL_ANSWER` 等格式 | 评测会话 | 评测首轮 |
| `CAPABILITY_GUIDANCE` | memory、skill、OpenUI、后台任务等规则 | 仅当前能力可用时 | 会话首次 |
| `SKILL_INDEX` | skill 名称、简介和加载规则 | 有 skill 工具时 | 会话首次快照 |
| `WORKER_CATALOG` | 协调者可见的已启用 Agent 目录 | 集群会话 | 会话首次快照 |

### 6.3 建议的核心提示词

`AGENT_CORE_RULES` 应控制在约 400 到 700 个中文字符，目标约 300 到 500 tokens。它只描述所有 Agent 都必须遵守的共性，不写具体业务、不写工具清单、不写 memory/skill 细则。

建议内容：

```text
# 工作原则
- 先理解用户目标和当前约束，再行动；不确定且会显著影响结果时先问。
- 只完成当前任务需要的工作，不擅自扩大范围、重构无关代码或增加未要求的配置。
- 先检查现状和已有能力，再修改；不要猜测接口、文件内容或运行结果。
- 非平凡任务先做简短计划，完成后用命令、测试或产物验证结果。
- 重要结论必须有工具结果或文件证据；无法验证时明确说明，禁止把猜测说成成功。
- 工具失败时说明工具名、关键错误和下一步；相同失败不要原样反复重试。
- 面向用户回答，默认中文；先给结论，再给必要说明，避免套话和冗长过程复述。
```

目前的长 `REACT_SYSTEM_PROMPT` 不应直接改名为核心规则。应拆成：

- 上述短核心。
- 通用工作区规则。
- 后台任务规则。
- 并行工具规则。
- 有 memory 工具时才注入的 memory 规则。
- 有 skill 工具时才注入的 skill 规则。
- 回复契约。

### 6.4 普通主 Agent

```text
AGENT_CORE_RULES
+ AGENT_ROLE（用户选择的 Agent systemPrompt）
+ COLLABORATION_RULES
+ USER_FACING_REPLY_CONTRACT
+ CAPABILITY_GUIDANCE
+ SKILL_INDEX（如有）
```

普通主 Agent 可以拥有 `Agent` 工具，因此可以调度其他 Agent。模式本身不增加“普通模式禁止派发”的限制。

### 6.5 协调者

```text
AGENT_CORE_RULES
+ COORDINATOR_ROLE
+ WORKER_CATALOG
+ COLLABORATION_RULES
+ USER_FACING_REPLY_CONTRACT
+ CAPABILITY_GUIDANCE
```

实施上复用现有 `PlanSolvePrompt.ORCHESTRATION` 执行链，但把内容收敛为唯一一套通用协调者提示词。不要再新建一套长期并存的第二协调者。

协调者不套用某个业务 Agent 的领域提示词。各业务 Agent 的完整提示词在真正派发 Worker 时装配。

### 6.6 Worker

```text
同一 Agent 的普通主 Agent system prompt
```

派发时额外追加到任务消息：

```text
本次任务目标
输入材料和边界
期望交付
相关工作区路径
```

因此：

- 顶层“数据分析 Agent”和 Worker“数据分析”使用同一份系统提示词。
- 顶层“深度研究 Agent”和 Worker“深度研究”使用同一份系统提示词。
- Worker 不需要新的人格提示词。
- Worker 不重新注入 `COORDINATOR_FACING_REPLY_CONTRACT`。
- Worker 必须注入 `USER_FACING_REPLY_CONTRACT`，因为用户可以进入子会话直接对话。

### 6.7 评测角色

评测继续保留独立契约：

```text
当前 Agent 稳定提示词
+ BENCHMARK_REPLY_CONTRACT
```

约束：

- 评测契约在评测会话首次运行时选定并冻结。
- 不在每一步重新追加。
- 评测契约与用户 `$$$` 展示规则冲突时，以评测契约的最终格式为准。
- 非评测会话不加载评测契约。

### 6.8 什么放 system，什么放消息

| 内容 | 放置位置 | 原因 |
|---|---|---|
| 核心规则 | system 稳定前缀 | 所有轮次都需要 |
| 当前 Agent 领域职责 | system 稳定前缀 | 会话身份 |
| 协调者职责 | system 稳定前缀 | 集群会话身份 |
| 用户终答契约 | system 稳定前缀 | 所有最终回答都适用 |
| skill 名称和简介 | system 会话快照 | 让模型知道有哪些按需能力 |
| 完整 `SKILL.md` | 工具结果或消息上下文 | 按需加载，不常驻 |
| memory 使用规则 | 仅 memory 工具存在时的 system 能力块 | 没有工具时不占空间 |
| memory 事实 | 检索后的消息上下文 | 属于动态工作记忆，不写进系统人格 |
| Worker 目录 | 协调者 system 会话快照 | 调度身份的一部分 |
| 当前日期、工作区 | 消息上下文 | 每轮可变 |
| 用户输入、历史消息 | 消息上下文 | 属于对话 |
| RAG 结果、工具结果 | 消息上下文 | 属于本轮事实 |
| 后台任务、预算、plan 提醒 | 消息上下文 | 属于运行时状态 |

原则：不要把动态上下文伪装成系统人格，也不要把工具说明无条件塞进所有会话。

### 6.9 运行时再拼的含义

“运行时拼装”不是每一步都重新拼一份完整 system，而是：

1. 会话第一条消息发送时，后端根据入口、Agent、工具能力和评测身份生成一次稳定 system 前缀。
2. 保存 `prompt_snapshot`、`prompt_version` 和 `prompt_hash`。
3. 同一会话后续轮次复用快照。
4. 每轮只把日期、工作区、用户输入、历史、RAG、工具结果和提醒放进消息上下文。
5. 管理员修改 Agent 配置后，只影响新会话。

这样能同时满足：

- 动态选择身份。
- 稳定前缀缓存。
- 老会话可复现。
- 不把 task-specific 规则每轮追加到 system。

### 6.10 统一装配入口

新增统一的 `PromptAssembler`，返回 `PromptBundle`：

```text
PromptBundle
├── systemPrompt
├── promptVersion
├── promptHash
└── sectionNames
```

输入至少包含：

```text
PromptAssemblyContext
├── executionRole: MAIN / COORDINATOR / WORKER
├── collaborationMode
├── agentKey
├── agentDefinition
├── availableTools
├── skillIndex
├── workerCatalog
├── benchmarkMode
└── existingPromptSnapshot（用于恢复）
```

要求：

- 各执行节点不再分散手写 `setSystemPrompt()` 拼接逻辑。
- `PromptAssembler` 负责选择模块、去重、排序、加版本 marker 和计算 hash。
- `PlanModePromptInjector` 的完整规则若必须在 system 中出现，应在会话首次装配时确定；后续步骤提醒走消息上下文。
- OpenUI 协议只在具备该输出能力时注入。
- 同输入必须产生稳定的 section 顺序和 hash。

## 7. Agent 配置与目录

### 7.1 配置模型

继续使用现有 `SubAgentDefinition` / `SubAgentDefinitionRecord` 字段：

- `agentKey`
- `displayName`
- `whenToUse`
- `systemPrompt`
- `allowedTools`
- `disallowedTools`
- `toolPolicyMode`
- `deferredTools`
- `maxSteps`
- `status`

不要新增：

- `selectableAsMain`
- `callableAsWorker`
- `allowedSubAgents`
- `memoryScope`
- `maxWorkerDepth`

原因：

- 用户已经确认所有启用 Agent 同时可被选择、可被调度。
- Worker 的 workspace/memory 隔离沿用现有实现。
- 全局并发、预算和授权边界继续由现有运行时代码控制，不通过 Agent 配置再造白名单。

### 7.2 目录接口

复用现有：

```http
GET /api/v1/catalog/sub-agents
```

前端左上角使用该接口，并只展示 `status = 1` 的 Agent。返回字段控制在展示所需范围：

```json
{
  "agentKey": "data_analysis",
  "displayName": "数据分析",
  "whenToUse": "表格清洗、SQL、指标计算与分析报告",
  "toolSummary": ["..."],
  "status": 1
}
```

安全要求：

- 不返回完整 `systemPrompt`。
- 不返回内部工具参数细节。
- 协调者作为虚拟身份由前端和后端共同识别，不出现在目录数据中。
- 目录加载失败时选择器显示错误态，不伪造默认 Agent 列表。

### 7.3 校验

后端在首轮请求时校验：

- `collaborationMode` 合法。
- `normal` 模式的 `agentKey` 存在且已启用；为空时回退 `general-purpose`。
- `cluster` 模式忽略普通 `agentKey`，主 Agent 固认为协调者。
- Worker 派发目标存在且已启用。
- 前端传入的显示名、提示词和模式不作为权威数据，后端重新解析。

## 8. `deepThink` 到 `collaborationMode` 迁移

### 8.1 迁移原则

直接把现有 `deepThink` 语义替换为 `collaborationMode`，不保留两套并行业务字段。

```text
deep_think TINYINT(1) 0/1
    -> collaboration_mode VARCHAR(16) normal/cluster
```

旧值映射：

```text
1 -> cluster
0 -> normal
```

### 8.2 数据库迁移

建议新增迁移文件：

```text
db/migrations/20261121_session_collaboration_mode.sql
```

核心步骤：

```sql
ALTER TABLE ai_agent_dialogue_session
    CHANGE COLUMN deep_think collaboration_mode VARCHAR(16) NOT NULL DEFAULT 'normal'
        COMMENT '主模式：normal=普通 Agent；cluster=通用协调者集群';

UPDATE ai_agent_dialogue_session
SET collaboration_mode = CASE collaboration_mode
    WHEN '1' THEN 'cluster'
    WHEN '0' THEN 'normal'
    ELSE 'normal'
END;

ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN main_agent_key VARCHAR(64) NULL
        COMMENT '普通模式主 Agent key；cluster 模式为空' AFTER sub_agent_type,
    ADD COLUMN prompt_version VARCHAR(64) NULL
        COMMENT '会话稳定提示词版本' AFTER collaboration_mode,
    ADD COLUMN prompt_hash CHAR(64) NULL
        COMMENT '稳定提示词 SHA-256' AFTER prompt_version,
    ADD COLUMN prompt_snapshot MEDIUMTEXT NULL
        COMMENT '会话冻结的 system 提示词快照；内部字段' AFTER prompt_hash;
```

迁移前后检查：

```sql
SELECT collaboration_mode, COUNT(*)
FROM ai_agent_dialogue_session
WHERE deleted = 0
GROUP BY collaboration_mode;

SELECT COUNT(*) AS invalid_mode
FROM ai_agent_dialogue_session
WHERE deleted = 0
  AND collaboration_mode NOT IN ('normal', 'cluster');

SELECT COUNT(*) AS bad_main_agent
FROM ai_agent_dialogue_session
WHERE deleted = 0
  AND session_kind = 'conversation'
  AND collaboration_mode = 'cluster'
  AND main_agent_key IS NOT NULL;
```

注意：

- 项目没有 Flyway/Liquibase，迁移仍需人工执行。
- 迁移前按现有惯例备份会话表。
- `schema.sql` 同步更新，但它是建表快照，不作为线上迁移工具。
- 不在 MySQL 里使用难以演进的枚举类型；合法性由应用层校验。

### 8.3 后端字段链路

需要一并修改：

| 层 | 当前 | 目标 |
|---|---|---|
| 数据库 | `deep_think` | `collaboration_mode` |
| 实体 | `DialogueSession.deepThink: Integer` | `DialogueSession.collaborationMode: String` 或枚举 |
| 查询视图 | `DialogueSessionView.deepThink` | `collaborationMode` |
| Upsert | `DialogueSessionUpsertRecord.deepThink` | `collaborationMode` |
| Mapper | `deep_think` result/column/insert/update | `collaboration_mode` |
| 请求 | `GptQueryRequestVO.deepThink` | `collaborationMode` + `agentKey` |
| 应用命令 | `GptQueryCommand.deepThink` | `collaborationMode` + `agentKey` |
| 会话偏好 | `SessionPreferences.deepThink` | `SessionPreferences.collaborationMode` |
| 执行命令 | `AgentExecutionCommand.deepThink` | `collaborationMode` + `agentKey` |
| 映射器 | `deepThink != 0` 推导 PlanSolve | `cluster` 推导 PlanSolve，`normal` 推导 ReAct |
| 历史回放 | `ConversationHistoryPage/Detail.deepThink` | `collaborationMode` + `mainAgentKey` |
| 后台续跑 | 读取 `session.getDeepThink()` | 读取 `session.getCollaborationMode()` |
| 精品会话 | 透传 `deepThink` | 透传 `collaborationMode` |
| 前端类型 | `deepThink: boolean` | `collaborationMode: "normal" \| "cluster"` |

重点文件：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/DialogueSession.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/DialogueSessionView.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/DialogueSessionUpsertRecord.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ConversationHistoryPage.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ConversationHistoryDetail.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryCommand.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/SessionPreferences.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/mapper/AgentExecutionCommandMapper.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/BackgroundTaskAutoContinuationApplicationService.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/GptQueryRequestVO.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/AgentSessionQueryReqVO.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationHistoryPageRespVO.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionQueryController.java`
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml`

### 8.4 API 兼容

规范字段：

```json
{
  "sessionId": "s-1",
  "agentKey": "data_analysis",
  "collaborationMode": "normal"
}
```

集群模式：

```json
{
  "sessionId": "s-2",
  "agentKey": null,
  "collaborationMode": "cluster"
}
```

为兼容旧前端，可在 HTTP 入口做一次短期适配：

- 收到旧 `deepThink: 1` 时转换为 `collaborationMode = cluster`。
- 收到旧 `deepThink: 0` 时转换为 `collaborationMode = normal`。
- 新响应只返回 `collaborationMode`。
- 该兼容只存在于边界层，不进入数据库、领域实体或执行命令。

前后端可以原子发布时，可以不保留旧字段适配，但必须确认没有其他客户端仍在发送 `deepThink`。

### 8.5 历史回放

- 历史记录返回 `collaborationMode`、`mainAgentKey` 和展示名。
- `AgentType` 仍可从历史 run 中读取，用于判断实际执行链。
- 前端恢复模式时以会话记录为准，不能用某条最新 run 推导后覆盖会话绑定。
- 旧 run 没有新模式字段时，按 `AgentType.PLAN_SOLVE -> cluster`、`AgentType.REACT -> normal` 兼容推导。

## 9. 后端改造设计

### 9.1 领域模型

新增或收敛：

- `CollaborationMode`：`NORMAL` / `CLUSTER`
- `AgentExecutionRole`：`MAIN` / `COORDINATOR` / `WORKER`
- `PromptAssemblyContext`
- `PromptAssembler`
- `PromptBundle`
- `AgentProfileCatalog` 或复用现有 `SubAgentCatalogApplicationService`

不新增 Agent 可见性配置。

### 9.2 请求解析

`GptQueryApplicationService` 处理顺序：

1. 读取并校验 `collaborationMode`。
2. 读取会话已有的模式和主 Agent。
3. 首轮时校验并绑定请求值。
4. 已有消息时，请求值与会话绑定不一致则拒绝，并提示新建会话。
5. 解析 Agent 定义和工具集合。
6. 通过 `PromptAssembler` 生成或恢复提示词快照。
7. 将内部 `agentType` 设为 `react` 或 `plan_solve`。

### 9.3 普通模式执行

- 使用 ReAct 执行链。
- 主 Agent 提示词使用所选 Agent 的领域职责。
- 工具集合保留 `Agent` 工具，是否可派发由实际工具装配决定。
- Worker 派发仍走现有 `SubAgentRunner`。

### 9.4 集群模式执行

- 复用 PlanSolve 执行链。
- 主 Agent 提示词改为通用协调者。
- Worker 目录来自所有已启用 Agent。
- 协调者调用 `Agent` 工具派发任务。
- Worker 结果以普通用户化文本返回，协调者负责综合。
- 不新增 Worker 白名单过滤。

### 9.5 Worker 执行

- `SubAgentRunner` 通过 `sub_agent_type` 解析 Agent 定义。
- 使用同一份 Agent system prompt。
- 追加用户终答契约。
- 任务目标、边界、输入和交付要求放入派发消息。
- 子会话身份、workspace 和 memory 继续沿用现有端口。
- Worker 子会话直聊时按 `sub_agent_type` 恢复同一提示词快照。

### 9.6 Plan Mode 和 task-specific 规则

- 会话首轮确定当前任务是否需要 plan mode、bug-fix 或 benchmark 规则。
- 稳定部分进入该会话的 system 快照。
- 后续 step reminder、等待批准、预算提醒和工具状态变化进入消息上下文。
- 禁止每个模型步骤调用 `setSystemPrompt()` 追加不同规则，导致前缀漂移。
- 若当前 plan mode 状态确实需要在 system 中标记，应使用同一段可替换的会话级 section，并明确记录版本；不得逐步追加多个副本。

### 9.7 并发与安全边界

保留现有：

- 会话级并发控制。
- Worker 并发门控。
- token、时间和工具预算。
- 用户、会话树和子会话授权。
- 工具 allow/deny 和 deferred tool 策略。

本计划不新增：

- Agent 主用/Worker 用白名单。
- Agent 之间的调用白名单。
- 新的调度深度配置。

## 10. 前端改造设计

### 10.1 左上角 Agent 选择器

建议新增：

```text
ui/src/components/AgentProfilePicker.tsx
```

落点：

- 新会话主页头部或侧栏左上角。
- 聊天页顶部保留当前会话身份展示。

状态：

| 状态 | 展示 |
|---|---|
| 新会话、普通模式 | 可选任一启用 Agent |
| 新会话、集群模式 | 显示“协调者”，选择器禁用 |
| 已有消息、普通模式 | 显示已绑定 Agent，切换需新建会话 |
| 已有消息、集群模式 | 显示“协调者”，不可切换 |
| 目录加载中 | loading |
| 目录为空 | 明确空态，不伪造 Agent |
| 目录加载失败 | 错误态，可重试 |

### 10.2 集群模式按钮

建议放在 `GeneralInput` 输入控制区，替代现有“Deep Think”语义。

行为：

- 新会话无消息时可开启/关闭。
- 开启后左上角立即显示协调者。
- 关闭后恢复普通 Agent 选择器。
- 已有消息后不可切换。
- 按钮只提交意图，后端做最终校验。

### 10.3 状态模型

前端会话状态统一从：

```ts
deepThink: boolean
```

迁移为：

```ts
collaborationMode: "normal" | "cluster"
mainAgentKey?: string | null
mainAgentDisplayName?: string | null
```

主要修改点：

- `ui/src/types/chat.ts`
- `ui/src/services/agentConversation.ts`
- `ui/src/utils/agentRequest.ts`
- `ui/src/utils/agentMode.ts`
- `ui/src/utils/constants.ts`
- `ui/src/utils/conversationHistory.ts`
- `ui/src/utils/chat.ts`
- `ui/src/components/GeneralInput/`
- `ui/src/components/ChatView/index.tsx`
- `ui/src/components/ChatView/useConversationStream.ts`
- `ui/src/pages/Home/index.tsx`
- `ui/src/pages/Home/WelcomeView.tsx`

内部如果仍需 `isPlanSolve`，由 `collaborationMode === "cluster"` 派生，不再从布尔 `deepThink` 派生。

### 10.4 请求构造

新请求：

```ts
{
  sessionId,
  requestId,
  query,
  agentKey,
  collaborationMode,
  model,
  thinking,
  thinkingEffort
}
```

普通模式：

```ts
agentKey = selectedAgentKey
collaborationMode = "normal"
```

集群模式：

```ts
agentKey = null
collaborationMode = "cluster"
```

### 10.5 历史恢复

- 会话列表和 bootstrap 返回 `collaborationMode`、`mainAgentKey`、`mainAgentDisplayName`。
- 刷新后先恢复会话模式，再恢复消息时间线。
- `localStorage` 只可保存 UI 偏好，不能覆盖后端会话绑定。
- 旧会话按后端兼容映射返回标准模式。

### 10.6 Worker 子会话

- `SubAgentSessionComposer` 保留。
- 不做 workspace/memory 新隔离设计。
- 发送消息时只传递子会话 ID 和用户输入。
- 后端根据 `sub_agent_type` 恢复 Worker 身份和提示词。
- 前端继续展示完整 Worker 子会话。

## 11. 实施阶段

### Phase 0：实施前保护

目标：确认改动范围，不破坏当前未提交工作。

任务：

- 记录当前 `git.exe status --short`。
- 确认已有 84 个未提交改动，不清理、不重排、不覆盖。
- 只修改本计划列出的文件。
- 不执行 `git add`、`git commit`、`git push`。

验收：

- 实施前工作区快照已记录。
- 本阶段无代码改动。

### Phase 1：提示词装配基础

目标：先把分散的提示词拼接收敛到一个入口。

任务：

- 提取短 `AGENT_CORE_RULES`。
- 把业务角色从 ReAct 底座中拆出。
- 把 memory、skill、后台任务、并行工具等规则拆成能力块。
- 新增 `PromptAssembler`、`PromptAssemblyContext`、`PromptBundle`。
- 普通主 Agent、协调者、Worker 三种角色统一走装配器。
- Worker 补回 `USER_FACING_REPLY_CONTRACT`。
- 删除任何面向协调者的 Worker 终答契约残留。
- 把 `PlanSolvePrompt.ORCHESTRATION` 收敛为通用协调者。

验收：

- 普通主 Agent 和同名 Worker 的系统提示词主体一致。
- Worker 含用户终答契约，不含协调者契约。
- 没有 memory 工具时不出现 memory 细则。
- 没有 skill 工具时不出现 skill 索引。
- 同一上下文产生稳定 hash。
- 核心提示词控制在目标长度内。

### Phase 2：会话字段和数据库迁移

目标：让模式和主 Agent 可持久化、可恢复。

任务：

- 编写 `20261121_session_collaboration_mode.sql`。
- 将 `deep_think` 改为 `collaboration_mode`。
- 增加 `main_agent_key`、`prompt_version`、`prompt_hash`、`prompt_snapshot`。
- 更新 `DialogueSession`、`DialogueSessionView`、`DialogueSessionUpsertRecord`。
- 更新 mapper resultMap、columns、insert、upsert、preferences update。
- 更新 schema.sql。
- 确认旧 0/1 数据全部转换。

验收：

- 旧 `1` 全部为 `cluster`，旧 `0` 全部为 `normal`。
- 没有非法 `collaborationMode`。
- `cluster` 会话没有普通 `mainAgentKey`。
- 老会话仍可读取。

### Phase 3：请求、执行和提示词快照

目标：首轮绑定模式，后续复用快照。

任务：

- `GptQueryCommand`、VO、`AgentExecutionCommand` 改为新字段。
- `SessionPreferences` 改为 `collaborationMode`。
- 首轮校验 Agent 和模式并写会话。
- 后续轮次校验请求没有静默切换。
- 首轮生成并保存 `promptVersion`、`promptHash`、`promptSnapshot`。
- 后续轮次恢复快照。
- 更新后台续跑、精品会话和历史回放。
- 保留边界层旧 `deepThink` 兼容，若确认无需兼容则删除。

验收：

- 普通会话刷新后仍恢复同一 Agent。
- 集群会话刷新后仍显示协调者。
- 管理员更新 Agent 提示词后，老会话使用原快照，新会话使用新内容。
- 已有消息时切换模式被拒绝。

### Phase 4：普通 Agent 目录和 ReAct 主路径

目标：左上角能使用所有启用 Agent。

任务：

- 前端调用 `GET /api/v1/catalog/sub-agents`。
- 过滤 `status = 1`，不添加可主用/可调度字段。
- 普通模式首轮解析 `agentKey`。
- ReAct 主 Agent 使用对应 Agent 的领域职责。
- `Agent` 工具按工具策略保留。

验收：

- 所有启用 Agent 都出现在列表中。
- 默认通用助手可正常对话。
- 选中数据分析、深度研究或办公 Agent 后，系统提示词按所选领域变化。
- 普通模式仍可调用 `Agent` 工具。

### Phase 5：集群模式和协调者

目标：集群模式进入唯一通用协调者。

任务：

- 替换旧 Deep Think 入口为集群模式按钮。
- PlanSolve 执行链使用通用协调者提示词。
- 协调者目录包含所有启用 Agent。
- 协调者调度时使用目标 Agent 的同一套领域提示词。
- 父会话保留 Worker 摘要卡。

验收：

- 开启集群模式后左上角只显示协调者。
- 协调者可派发多个 Worker。
- Worker 结果回到协调者并由协调者综合。
- 不存在新的 Worker 白名单。
- 简单任务允许协调者直接回答。

### Phase 6：Worker 子会话和直聊

目标：Worker 在派发和直聊两个入口行为一致。

任务：

- `SubAgentRunner` 使用统一 Worker 提示词。
- Worker 系统提示词含用户终答契约。
- 任务说明只进入派发消息。
- 子会话直聊按 `sub_agent_type` 恢复。
- 既有 workspace/memory 隔离不改。

验收：

- 协调者派发的 Worker 子会话可打开。
- 用户直接在 Worker 子会话发消息，身份不退回主 Agent。
- Worker 回答面向用户可读。
- 不出现 `COORDINATOR_FACING_REPLY_CONTRACT_V1`。

### Phase 7：前端收口和回归

目标：统一 UI 文案、状态和测试。

任务：

- 左上角选择器。
- 输入框集群模式按钮。
- 移除业务代码中的 `deepThink` 新语义和旧文案。
- 历史恢复。
- 子会话直聊回归。
- 更新所有受影响的测试。

验收：

- 普通模式、集群模式、Worker 直聊、刷新恢复全部可用。
- 无新旧字段并存导致的请求冲突。
- 评测链路仍能选择正确 Agent 和 benchmark contract。

## 12. 测试计划

### 12.1 提示词单元测试

- 短核心规则长度符合目标范围。
- 普通主 Agent 包含所选 Agent 领域职责和用户终答契约。
- 同名 Worker 与普通主 Agent 的系统主体一致。
- Worker 只多收到任务消息，不增加第二份人格提示词。
- Worker 包含用户终答契约，不包含协调者契约。
- 协调者包含通用协调职责和 Worker 目录。
- 协调者不包含某个业务 Agent 的完整领域提示词。
- memory 工具不存在时不出现 memory 使用规则。
- skill 工具不存在时不出现 skill 索引。
- skill 正文不进入常驻 system。
- 同一输入生成稳定 hash。
- 评测契约仅评测会话注入。

### 12.2 会话与服务测试

- 首轮绑定 `normal` + `agentKey`。
- 首轮绑定 `cluster` + 协调者。
- 已有消息后切换模式被拒绝。
- 已有消息后切换 Agent 被拒绝。
- 老会话 0/1 映射正确。
- 老会话不因 Agent 配置修改而改变快照。
- 目录只返回已启用 Agent。
- 普通模式可使用 `Agent` 工具。
- 集群模式使用 PlanSolve 执行链。
- 后台续跑恢复正确模式。
- 历史回放返回正确模式。

### 12.3 前端测试

- 左上角默认通用助手。
- 目录加载、空态、错误态。
- 所有启用 Agent 可选择。
- 集群按钮开启后显示协调者并禁用选择器。
- 关闭集群模式恢复普通选择器。
- 已有消息后切换提示新建会话。
- 刷新后从 bootstrap 恢复。
- 旧会话兼容展示。
- `deepThink` 类型残留检查。

### 12.4 端到端场景

1. 普通模式选择数据分析 Agent，完成一次工具调用并刷新，身份不变。
2. 普通模式选择深度研究 Agent，通过 `Agent` 工具派发 Worker。
3. 开启集群模式，协调者派发数据分析 Agent 和深度研究 Agent。
4. 用户打开 Worker 子会话，直接发送追问，Worker 保持原身份。
5. 普通会话已有消息后尝试开启集群模式，被要求新建会话。
6. 管理员修改 Agent system prompt 后，老会话提示词 hash 不变，新会话 hash 改变。
7. 评测运行仍使用 benchmark contract，不误注入用户 `$$$` 展示规则。

### 12.5 迁移验证命令

仅在允许访问数据库时执行：

```sql
SELECT collaboration_mode, COUNT(*)
FROM ai_agent_dialogue_session
WHERE deleted = 0
GROUP BY collaboration_mode;

SELECT COUNT(*)
FROM ai_agent_dialogue_session
WHERE deleted = 0
  AND collaboration_mode NOT IN ('normal', 'cluster');

SELECT COUNT(*)
FROM ai_agent_dialogue_session
WHERE deleted = 0
  AND collaboration_mode = 'cluster'
  AND main_agent_key IS NOT NULL;
```

## 13. 风险与应对

| 风险 | 应对 |
|---|---|
| 每轮重拼 system 导致 prompt cache 失效 | 首轮生成快照，后续复用；动态信息放消息上下文 |
| `deepThink` 引用面很广，漏改导致请求冲突 | 全仓 `rg` 检查，按表结构、实体、Mapper、VO、执行、历史、前端逐层迁移 |
| 新老客户端字段不一致 | HTTP 边界短期兼容旧 `deepThink`，内部只保留 `collaborationMode` |
| Agent 提示词被管理员修改后影响老会话 | 保存 `prompt_snapshot` 和 hash |
| Worker 与主 Agent 人格分裂 | 两者共用同一套领域提示词，任务边界放消息 |
| Worker 回答又变成协调者格式 | 明确只保留用户终答契约，测试禁止旧 marker |
| memory/skill 规则无条件占系统空间 | 按工具可用性注入 |
| 协调者仍带调研/分析专用语义 | 收敛 `PlanSolvePrompt.ORCHESTRATION` 为通用协调者 |
| 新白名单破坏“全部可选、可调度” | 不增加 `selectableAsMain`、`callableAsWorker` 等字段 |
| 提示词快照泄露内部规则 | 仅后端读取，不通过目录和会话 API 返回 |
| 当前工作区已有大量未提交改动 | 分阶段小改，避开无关文件，不执行清理或提交 |

## 14. 验收标准

- 普通 Agent 选择器和集群模式是两个互斥入口。
- 普通模式默认通用助手，并可选所有启用 Agent。
- 普通模式仍可通过 `Agent` 工具调度其他 Agent。
- 集群模式开启后主 Agent 为唯一通用协调者。
- 协调者不出现在普通选择器中。
- 协调者可调度所有启用 Agent，不存在第二套 Agent 调度白名单。
- 顶层 Agent 和同名 Worker 使用同一套系统提示词。
- Worker 用户终答契约存在，协调者专用终答契约不存在。
- Worker 子会话可直接打开和继续对话，现有隔离不变。
- 首轮锁定模式和主 Agent，后续不可静默切换。
- 同一会话稳定 system 前缀只生成一次并可追踪版本/hash。
- 动态日期、工作区、历史、RAG 和工具结果留在消息上下文。
- `deep_think` 已完成到 `collaboration_mode` 的数据和代码迁移。
- 旧会话可正常打开，并映射到正确模式。
- 管理后台更新 Agent 提示词不影响老会话。
- 现有子会话、SSE、工具、memory、skills 和评测链路回归通过。

## 15. 当前状态与下一步

本轮已按计划完成：

1. `PromptAssembler`、短核心规则和角色分层已接入普通 Agent、协调者与 Worker。
2. `deepThink -> collaborationMode` 已完成领域、应用、持久化 Mapper、HTTP 和前端状态迁移；HTTP 仅保留旧客户端入站兼容。
3. 会话首轮生成并冻结 `prompt_snapshot`、`prompt_version`、`prompt_hash`；后续轮次恢复快照。
4. 普通模式使用所选 Agent，集群模式使用唯一通用协调者。
5. 协调者目录由所有已启用 Agent 动态生成，不暴露完整领域提示词。
6. Worker 与同名主 Agent 共用身份主体和用户终答契约，任务边界只进入派发消息。
7. 首页已接入 Agent 选择器与集群模式入口；刷新和会话恢复读取后端绑定。
8. Plan Mode 完整规则与 sparse/full 提醒只进入消息上下文，运行期不再改写 system prompt；
   ReAct/PlanSolve 入口也不再按当前请求动态追加 plan/execution system 段。
9. 集群会话不保存普通主 Agent key；历史恢复时普通 Agent 先以 key 显示，目录加载后再校正显示名。
10. 修正 Agent 身份提示词初始化顺序：Prepare 在工具池绑定后先解析最终 system prompt，
    Agent 构造时首次规范化并冻结该提示词，不再先冻结默认 `REACT_SYSTEM_PROMPT` 再尝试覆盖。
    主 ReAct、PlanSolve 和 Worker 三条构造入口统一遵循该顺序。

数据库迁移：

- 已于 2026-11-22 对本地开发库 `ai-agent-station` 执行
  `db/migrations/20261121_session_collaboration_mode.sql`。
- 执行前文件备份：
  `D:\cute-eval-tmp\db-backups\ai_agent_dialogue_session_before_collabmode_20261122.sql`。
- 库内旧表快照：`ai_agent_dialogue_session_bak_collabmode_20261121`，共 1481 行。
- 迁移后验收：`normal=1481`、`cluster=0`、`invalid_mode=0`、`bad_main_agent=0`；
  逐行对照备份确认旧 `deep_think=0` 全部映射为 `normal`。
- 未执行 `git add`、`git commit` 或 `git push`。

验证结果：

- `mvn -q -DskipTests test-compile` 通过。
- Plan Mode、提示词装配与会话定向 Java 测试通过。
- 新增回归断言：带“数据分析子代理”职责的 `resolvedSystemPrompt` 在
  `ReactImplAgent` 首次构造后必须直接生效，且不含默认通用助手角色。
- SubAgent 生命周期、派发、子会话持久化和工具过滤定向测试通过。
- `ui` 的定向测试 `7 files / 45 tests` 通过，`tsc -b` 与生产构建通过。
- `git diff --check` 通过，仅有 CRLF 提示。
- 全量测试存在两个与本轮无关的既有失败，分别位于 WorkspaceMRag 默认配置断言和工作记忆压缩审计格式断言。
