# 子会话作为一等公民：会话元数据持久化 + 独立对话入口 + 记忆键统一

> 状态：**已实施**（2026-10-27）
> 六个任务（A/B/C/D/E/F/G/H）全部完成，验证见下方总览。
> 关联计划：`2026-10-26-product-files-removal-plan.md`（已实现）、`2026-10-26-subagent-stream-stall-fix.md`（已实现）

---

## 实施进度总览

| 任务 | 状态 | 验证 |
|---|---|---|
| H `SubAgentToolFilter` 参数化 | ✅ 已实施 | `SubAgentDispatchTest` 8/8、`SkipMemoryGuardTest` 9/9、`SubAgentDeferredToolPolicyTest`+`ToolSearchBridgeTest` 8/8 |
| B `dateInfo` 每次现算 | ✅ 已实施 | `SubAgentControlIsolationTest` 18/18（含新增用例） |
| G `SessionKind` 放行 + 403 | ✅ 已实施 | `SessionKindTest` 6/6、`ConversationSessionAuthorizationServiceTest` 9/9 |
| F `root_session_id` 预留 | ✅ 已实施 | domain 全量 545/0/0 |
| A 会话元数据持久化 | ✅ 已实施 | `ConversationSessionPreferencesTest` 4/4；app 全量 870 运行 / 2 失败 + 35 错误，**与基线完全一致（零新增）** |
| E 记忆键统一 + 迁移 | ✅ 已实施 | `SubAgentWorkingMemoryKeyTest` 3/3、`SubAgentLtmIsolationTest` 4/4、`SessionContextCompactionOutcomeTest` 15/15 |
| D `workspaceRoot` 血缘上溯 | ✅ 已实施 | `WorkspaceRootLineageTest` 6/6（含循环血缘、父缺失降级） |
| C 独立 run 入口 | ✅ 已实施 | `SubAgentSessionQueryTest` 6/6 |

**最终验证**（2026-10-27）：
- 后端 `mvn test -pl Cute-agent-app`：**885 运行 / 2 失败 + 35 错误**，与基线完全一致的 6 个既有失败类，**零新增**
- 后端 `mvn test -pl Cute-agent-domain`：**545 / 0 / 0**
- 前端 `pnpm test`：**1510 运行 / 2 失败**（缺 `.env` 的既有失败）
- 前端 `tsc --noEmit`：通过

**任务 A 实施中修正的两个设计缺陷**（原计划有误，实现时发现）：

1. **偏好写入不能走 `upsertSession`**。那个 SQL 的 `ON DUPLICATE` 段对 `title` / `status` / `run_count` 是**直接覆盖**，而偏好服务不持有这些值（全是 null）——写入偏好会把会话标题、状态、轮次计数**清空**。改为新增专用 `updateSessionPreferences`（只 UPDATE 四列，null 不清空）。
2. **`SessionKind.isListable()` 的改动已回滚**。它在 main 代码里零调用，真正过滤侧栏的是 MyBatis 的 `listableSessionKindPredicate`；改它没有任何运行时效果，却让 `SubAgentSessionPortAdapterTest.subAgentSessionShouldNotAppearInSidebarList` 变红。子会话进侧栏必须与前端会话树 UI 一起做（见 §7.4）。

---

## 0. 目标与设计决策

### 0.1 核心命题

**主 Agent 派发子 Agent，与用户从会话树点进子会话对话，是同一个会话的两种驱动方式。**

因此：
- 记忆是**同一份**（同一个 `sessionId`、同一个 scope）
- 账本是**同一个会话下的多个 run**
- 观察流是**同一个 sessionId**
- 工作区是**同一份**（继承父）

「隐藏会话不可续聊」这个当初对齐 ZCode 的设计**被本计划推翻**——理由：产品形态要求子会话可见、可对话。

### 0.2 已确认的 23 项设计决策

| # | 决策 | 依据 |
|---|---|---|
| D1 | 模式 2 产物是**新 run**，挂在同一 `childSessionId` 下 | 账本按 run 记账，`run_count` 递增 |
| D2 | 模式 1 继续继承父的**当前运行时值**；落库只服务模式 2 | 子 Agent 应跟随父本轮选择 |
| D3 | `parent_session_id` 是权威，`root_session_id` 是缓存 | 血缘事实 vs 派生值 |
| D4 | 不支持会话删除 | 用户决策 |
| D5 | 前端**永远传当前值**（模型/思考/deepThink），后端 upsert；未传不清空 | 「用户切换」与「未传」无法区分，用 COALESCE 处理 |
| D6 | 存 `deep_think` 而非 `agentType` | `agentType` 由 `deepThink` 派生，存派生值会不一致 |
| D7 | 保留 `<session_env>` 机制；`SubAgentContextFactory` 改用 `DateUtil.CurrentDateInfo()` 每次现算 | 不继承父的陈旧值 |
| D8 | `assertInteractive` 放行 `SUBAGENT`；同时改 `isListable()` 与 javadoc | 推翻「隐藏」语义 |
| D9 | `SessionNotInteractiveException` 映射 403（顺手修） | 现在落 500 是缺陷 |
| D10 | `isListable` 语义改为「可被会话列表接口返回」，树形展示由前端负责 | 后端只管可查性 |
| D11 | **记忆键统一为 `(childSessionId, main)`** + 一次性迁移 | 同一个会话，同一份记忆 |
| D12 | 迁移时 `turn_seq` 偏移，与已有数据拼接 | 模式 1 历史在前，模式 2 在后 |
| D13 | `hasPersistedMemory(childSessionId)` 单参；`SendMessageTool` 同步改 | 机械联动，不改会误判 |
| D14 | 压缩服务的子会话判据从 `isSubScope(scope)` 换成 `session_kind == SUBAGENT` | scope 是存储细节，会话类型是业务事实 |
| D15 | `WorkingMemoryScopes` 整个废弃，`memoryScope` 写死 `"main"` | 三个方法两个零调用、一个即将零调用 |
| D16 | 子会话仍会被压缩，只是不 flush LTM | 子会话不需要沉淀长期记忆 |
| D17 | LTM 开关先硬编码「只有 CONVERSATION flush」，不预留配置项 | 无实际需求不提前设计 |
| D18 | `SubAgentToolFilter` 参数化 `allowDispatch`，当前全传 `false` | 为嵌套预留决策点，行为不变 |
| D19 | `root_session_id` 加列，为嵌套预留数据模型 | 将来开嵌套不用改 schema |
| D20 | 任务 A 必须同时含**前端回读**（`getSessionDetail` 返回四字段 + 模型选择框初始化） | 只做写入不做回读 = 半成品，用户感知不到 |
| D21 | 任务 A **整体交给同一个 agent**（后端 + 前端契约），不拆分 | 拆分会产生「后端存了、前端还没读」的中间态，正是 D20 要避免的 |
| D22 | `workspaceRoot` **不进 `AgentExecutionCommand`**，改在 `ensureWorkspaceRoot` 内上溯 | 派生值应在派生处算，不该混进请求参数；一处改动覆盖所有入口 |
| D23 | `WorkspaceService` 直接注入 `IExecutionLedgerReadRepository` | 已核实它是 `@Component` + `@RequiredArgsConstructor`；端口在 domain，方向正确 |

### 0.3 范围内

| # | 任务 | 类型 |
|---|---|---|
| A | 会话元数据持久化（4 列 + COALESCE upsert + **前端回读**） | schema + 后端读写 + 前端契约 |
| B | `dateInfo` 每次现算（保留 `session_env`） | 纯代码 |
| C | 子会话独立 run 入口（模式 2） | 新端点 + 新服务 |
| D | `workspaceRoot` 血缘上溯 | 纯代码 |
| E | **记忆键统一 + 迁移** | schema 迁移 + 纯代码 |
| F | `root_session_id` 预留 | schema |
| G | `SessionKind` 放行 + 403 映射 | 纯代码 |
| H | `SubAgentToolFilter` 参数化 | 纯代码 |

**任务 A 含前端回读（D20）**：写入与回读必须同一任务完成，否则「库里存了但用户看不到」是半成品。

### 0.4 范围外

| 项 | 原因 |
|---|---|
| 嵌套子 Agent（3 层以上） | D18/D19 只预留，不开放 |
| 前端 `MAX_BUFFERED_FRAMES = 512` | 其他 agent 负责 |
| 后端 `prunePersistedDeltas` 验证 | 其他 agent 已实现，见 §9 |
| 前端会话树 UI、模型选择框 | 本文只做后端能力 |

---

## 1. 任务 A：会话元数据持久化

### 1.1 问题

`SubAgentContextFactory.java:99-101,123` 从父 `AgentContext` 内存快照拷贝 `model` / `thinking` / `thinkingEffort` / `agentType`。父 context 被 GC 后，模式 2 无法重建——**静默回退默认模型**。

### 1.2 已核实的事实

**`AgentExecutionCommand` 已带这四个字段**（`AgentExecutionCommand.java:27,34,35,36`），无需扩契约。

**主会话入口的字段来源**（已核实）：

| 字段 | 来源 | 链路 |
|---|---|---|
| `model` | **前端传** | `GeneralInput/index.tsx:195` `selectedModel` → payload → `AgentExecutionCommandMapper.java:43` |
| `thinking` | **前端传**（默认 `true`） | `GeneralInput/index.tsx:196` → `:44` |
| `thinkingEffort` | **前端传**（默认 `"high"`） | `GeneralInput/index.tsx:197` → `:45` |
| `agentType` | **后端按 `deepThink` 派生** | `AgentExecutionCommandMapper.java:33,40`：`planSolve = deepThink != 0` |

`ai_agent_dialogue_session` 现有 19 列，这四个一个都没有。

### 1.3 Schema 改动

按项目规矩（CLAUDE.md）：数据库改动需同步 PO / DAO / Mapper XML / `schema.sql` / 测试数据。

#### A-1｜`db/schema.sql`

```sql
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN model            VARCHAR(128) NULL COMMENT '会话级模型标识；NULL=未显式选择' AFTER last_active_at,
    ADD COLUMN thinking         TINYINT(1)   NULL COMMENT '是否开启深度思考；NULL=未显式选择' AFTER model,
    ADD COLUMN thinking_effort  VARCHAR(32)  NULL COMMENT '思考强度（low/medium/high）；NULL=默认' AFTER thinking,
    ADD COLUMN deep_think       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT 'Deep Think 开关；派生 agentType' AFTER thinking_effort;
```

**注意 D6**：存 `deep_think` 不存 `agentType`——后者由前者派生（`AgentExecutionCommandMapper:33,40`）。

**`deep_think` 为何 NOT NULL DEFAULT 0**：它是布尔开关，没有「未选择」的歧义（前端永远传 1/0）。其余三列允许 NULL，语义是「未显式选择」。

**`schema.sql` 是 live MySQL 的派生快照**。实际执行前需在 live 库确认列不存在，并同步更新快照文件。

#### A-2｜实体与模型

- `DialogueSession`（domain）加四字段
- `DialogueSessionUpsertRecord`（domain）加四字段
- `DialogueSessionView`（domain）加四字段

#### A-3｜`dialogue_session_ledger_mapper.xml`

1. resultMap 加四行 `<result>`
2. `<sql>` 列清单加四列
3. **`ON DUPLICATE KEY UPDATE` 段必须包含四列**：

```xml
<!-- 现有注释（:72-76）说明 session_kind / parent_session_id 只在建行时写，ON DUPLICATE 段刻意不覆盖。
     新增四列必须进 ON DUPLICATE 段：用户切换模型时需要更新，这是与身份列的本质区别。
     COALESCE 保证「未传（null）不清空已有值」——实现 D5。 -->
ON DUPLICATE KEY UPDATE
    ...
    model = COALESCE(VALUES(model), model),
    thinking = COALESCE(VALUES(thinking), thinking),
    thinking_effort = COALESCE(VALUES(thinking_effort), thinking_effort),
    deep_think = VALUES(deep_think),
```

**`deep_think` 不用 COALESCE**：它 NOT NULL 且前端永远传，直接覆盖。

**这是本任务最容易写错的地方**：若把四列加进「只在建行时写」那组，用户切换模型永远不生效。

### 1.4 读取点：前端回读（必须与写入同一任务完成）

#### A-4a｜问题

用户在会话树点进子会话时，前端需要显示「上次用的模型」。若 `getSessionDetail` 不返回这四个字段，模型选择框是空的——**用户每次都要重新选**，而且选完发的第一轮用的还是默认模型。

**这会让任务 A 变成半成品**：库里存了，但用户感知不到。

#### A-4b｜链路（已核实）

- 前端：`conversationHistoryApi.getSessionDetail(childSessionId)`（`useSubAgentSession.ts:213`）
- 后端：`AgentConversationController` 的会话详情端点 → `ConversationSessionBootstrapApplicationService` 或 `ExecutionLedgerQueryService.querySession(sessionId)` → `DialogueSessionView`
- VO：`ConversationSessionDetailRespVO`（或 `ConversationSessionBootstrapRespVO`，实现时确认实际类型）

**`DialogueSessionView` 加四字段后，VO 层要一起加**，否则数据到不了前端。

#### A-4c｜改动清单

| 层 | 文件 | 改动 |
|---|---|---|
| domain | `DialogueSessionView` | 加四字段（A-2 已含） |
| trigger | 会话详情 VO | 加四字段 |
| trigger | VO 映射处 | 拷贝四字段 |
| 前端 | `services/agentConversation.ts` 的类型定义 | 加四字段 |
| 前端 | 打开子会话时的模型选择框初始化 | 用 `session.model \|\| 上次选择` 回填 |

#### A-4d｜验收标准

1. `getSessionDetail` 返回的 JSON 含 `model` / `thinking` / `thinkingEffort` / `deepThink`
2. 前端打开子会话时，模型选择框显示库里存的值（不是空）
3. 主会话的 `getSessionDetail` 也返回四字段（同一接口，行为一致）
4. 存量会话四字段为 null 时，前端回退到「sessionStorage 里的选择」或系统默认，不报错

**前端部分需要与后端同步**：若实现 agent 只做后端，前端读不到就是空框。建议在同一 change 里完成，或明确在前端任务里排期。

#### A-4e｜任务边界（D21）

**任务 A 整体交给同一个 agent 完成**，范围是：

| 包含 | 不包含 |
|---|---|
| schema 四列 + 实体 + Mapper | 会话树 UI（谁来实现另议） |
| `upsertPreferences` 应用服务 | 会话树的树形渲染 |
| 挂到 `GptQueryApplicationService` 主链路 | 前端整体布局调整 |
| 会话详情 VO 扩展四字段 | 模型选择框的**样式/交互**改造 |
| 前端 `agentConversation.ts` 类型定义加四字段 | |
| 前端打开子会话时**用库值初始化**模型选择框 | |

**「初始化」的具体含义**：打开子会话时，模型选择框的初值从 `session.model` 读取；为 null 时回退到现有逻辑（sessionStorage 里的选择 → 系统默认）。**不改变选择框的外观和交互**——主页那个框长什么样，子会话就用什么样。

**为什么不拆**：拆分会产生「后端存了、前端还没读」的中间态。那个状态下用户进子会话看到空选择框，会误以为是 bug。

### 1.5 写入点

#### A-4｜新增应用服务

**文件**：`Cute-agent-case/.../application/agent/query/ConversationSessionPreferencesApplicationService.java`

```java
/**
 * 会话级偏好（模型 / 思考 / Deep Think）的 upsert。
 * <p>语义是「用户在本轮显式选择的值」；未传（null）时不覆盖已有值。</p>
 */
public void upsertPreferences(String sessionId, String model, Boolean thinking,
                              String thinkingEffort, Integer deepThink) {
    if (StringUtils.isBlank(sessionId)) {
        return;
    }
    if (model == null && thinking == null && thinkingEffort == null && deepThink == null) {
        return;   // 四个都没传，不必写库
    }
    // 走 IExecutionLedgerWriteRepository.upsertSession(...)
}
```

**关键约束**：**不能复用 `SubAgentSessionPortAdapter.ensureChildSession`**——那个是「已存在即 no-op」（`:37-41`），与「偏好需要更新」语义相反。

#### A-5｜挂到主链路

**位置**：`GptQueryApplicationService.submitAgentQuery`，在 `ensureSessionAccessible`（`:89-95`）之后、`activeAgentRunRegistry.begin(...)`（`:109-112`）之前。

```java
conversationSessionAuthorizationService.ensureSessionAccessible(userId, sessionId, query);
// 新增：会话级偏好落库（D5）
sessionPreferencesService.upsertPreferences(sessionId,
        params.getModel(), params.getThinking(), params.getThinkingEffort(),
        params.getDeepThink());
```

### 1.6 验收标准

1. `mvn clean test -DskipTests=false` 与基线一致：`domain 546/0/0`、`app 846/2/35`
2. 单测：传 `model="gpt-5"` → 库中更新；再传 `model=null` → 保持 `gpt-5`（COALESCE 生效）
3. 单测：四个参数全 null → 不产生 DB 调用
4. 单测：新建会话时 `model`/`thinking`/`thinking_effort` 为 NULL，`deep_think` 为 0
5. **回归**：`session_kind` / `parent_session_id` 仍在「只在建行时写」组，重复 upsert 不改它们
6. **A-4c**：`getSessionDetail` 返回 JSON 含四字段
7. **A-4c**：打开子会话时前端模型选择框显示库里存的值，不是空
8. **A-4c**：主会话的同一接口也返回四字段（行为一致）
9. **A-4c**：存量会话四字段为 null 时，前端回退到默认，不报错

---

## 2. 任务 B：`dateInfo` 每次现算

### 2.1 决策依据（D7）

**保留 `<session_env>` 机制**，只改子 Agent 的值来源。

已核实的关键事实：
- `PrepareAgentContextAssembly.java:112` 是**唯一**初始来源：`.dateInfo(DateUtil.CurrentDateInfo())`
- `BaseAgent.java:511-515` 把它拼成一条 **user 消息**（非 system），仅**首轮**且**无 working memory** 时注入（`:224-239`）
- 该消息会持久化进 working memory（`WorkingMemoryProjector.java:38` 注释）
- `BaseAgent.java:503-509` 已含 `<session_env>` 则跳过
- `AgentContext` 无 `setDateInfo`，构造后不可变

### 2.2 改动

#### B-1｜`SubAgentContextFactory.java:124`

```java
// 旧
.dateInfo(parent.getDateInfo())
// 新
.dateInfo(DateUtil.CurrentDateInfo())
```

**必须确认 `DateUtil` 可被 `SubAgentContextFactory` 引用**（同包或已 import）。若不在同包，加 import。

#### B-2｜不删 `session_env` 机制

`BaseAgent:511-515`、`WorkingMemoryProjector:38` **不动**。

#### B-3｜接受的行为

子会话的日期 = **首次进入模式 2 那天**。因为第二轮起有 working memory，`BaseAgent` 不再 re-seed。

这与主会话行为一致（主会话也是首轮注入），**不是新问题**。

### 2.3 验收标准

1. 子 Agent 的 `dateInfo` 是**当前日期**，不是父 spawn 那天的陈旧值
2. `BaseAgent` 的 `session_env` 逻辑未改动（`git diff` 不含 `BaseAgent.java`、`WorkingMemoryProjector.java`）
3. 单测：`SubAgentContextFactory.create(...)` 产出的 childContext `getDateInfo()` 非 null 且含当日

---

## 3. 任务 C：子会话独立 run 入口（模式 2）

### 3.1 为什么不能简单「加个 controller 方法」

`SubAgentRunner.run()` 第一个参数是 `parentContext`，内部字段全从它派生。父结束后无 `parentContext` 可传。

**模式 2 必须走主链路 `AgentExecuteStrategy.execute(command, stream)`**——它本来就是按 sessionId 寻址的，没有任何「必须是主会话」的假设。

### 3.2 已核实的主链路（事实）

```
AiAgentController.queryAgentStreamIncr(:48)            POST /web/api/v1/gpt/queryAgentStreamIncr
  → gptQueryApplicationService.submitAgentQuery(GptQueryCommand)
      GptQueryApplicationService.java:83
        :84-85  agentExecutionCommandMapper.toExecutionCommand(params, currentUserId())
        :86     validateRequestedModel(...)
        :89-95  ensureSessionAccessible(userId, sessionId, query)   ← 这里会拦子会话
        :109-112 activeAgentRunRegistry.begin(...)
        :114-126 agentRunLaunchGate.defer(...)  ← dispatch 延迟 2s，首个观察者订阅时提前
  → agentDispatchService.dispatch(request, projectingStream)
  → AgentExecuteStrategy.execute(request, stream)      AgentExecuteStrategy.java:72-96
```

**userId 权限**：trigger 层 `AuthenticationFilter` 做 token→userId 绑定（`UserRequestContext.bind`），case 层 `ensureSessionAccessible` 做归属校验。**请求体无 `userId` 字段**（有测试固化）。

### 3.3 改动

#### C-1｜新增应用服务

**文件**：`Cute-agent-case/.../application/agent/query/SubAgentSessionQueryApplicationService.java`

```java
/**
 * 子会话独立对话入口。
 * <p>
 * 与主会话共用 {@link AgentExecuteStrategy}：子会话是 session_kind=subagent 的普通会话，
 * 不需要第二条执行链路。本服务的唯一职责是把「会话元数据 + 用户输入」翻译成
 * {@link AgentExecutionCommand}，补齐模式 1 由 parentContext 提供的那部分。</p>
 */
public AgentExecutionCommand buildChildSessionCommand(String childSessionId,
                                                      String userId,
                                                      String query,
                                                      AgentExecutionFile... files) {
    DialogueSessionView session = ledgerReadRepository.querySession(childSessionId);
    if (session == null) {
        throw new IllegalArgumentException("子会话不存在: " + childSessionId);
    }
    if (!SessionKind.SUBAGENT.code().equals(session.getSessionKind())) {
        throw new IllegalArgumentException("不是子会话: " + childSessionId);
    }
    boolean deepThink = session.getDeepThink() != null && session.getDeepThink() == 1;
    return AgentExecutionCommand.builder()
            .requestId(generateRequestId())
            .sessionId(childSessionId)
            .userId(userId)
            .query(query)
            .model(session.getModel())                    // 任务 A 落库的值
            .thinking(session.getThinking())
            .thinkingEffort(session.getThinkingEffort())
            .agentType(deepThink
                    ? AgentType.PLAN_SOLVE.getValue()     // D6：派生
                    : AgentType.REACT.getValue())
            .isStream(Boolean.TRUE)
            .sessionFiles(toExecutionFiles(files))
            .build();
}
```

**注意**：`model`/`thinking`/`thinkingEffort` 为 null 时**不要伪造默认值**——下游 `AgentBootstrap.configure`（`AgentBootstrap.java:41-44`）和 `applyThinkingOverride`（`:57-71`）已有回退逻辑。

#### C-2｜workspaceRoot 不需要在本任务显式处理

**任务 D 已把上溯做进 `AgentToolCollectionFactory.ensureWorkspaceRoot`**，覆盖所有入口。

模式 2 的 `AgentContext` 新建时 `workspaceRoot` 为空 → `ensureWorkspaceRoot` 自动上溯 → 拿到父的工作区。**本任务无需任何额外代码。**

**这是 D-2 选择的直接好处**：入口层不用关心 workspaceRoot，派生逻辑收在一处。

#### C-3｜`memoryScope` 写死 `"main"`

模式 2 的 `AgentContext.memoryScope` 用 `MAIN`（D11）。若任务 E 的 `WorkingMemoryScopes` 废弃，直接写字面量 `"main"`。

#### C-4｜新增端点

**文件**：`Cute-agent-trigger/.../http/agent/AgentSubAgentSessionController.java`（或并入现有 controller）

```java
@PostMapping("/api/agent/session/{sessionId}/query")
public Response<String> query(@PathVariable String sessionId,
                              @RequestBody SubAgentQueryReqVO body) {
    String userId = UserRequestContext.currentUserId();
    if (StringUtils.isBlank(userId)) {
        throw new IllegalArgumentException("userId不能为空");
    }
    AgentExecutionCommand command = subAgentSessionQueryApplicationService
            .buildChildSessionCommand(sessionId, userId, body.getQuery(), ...);
    // 复用主链路的 dispatch 路径
    ...
}
```

**必须复用** `GptQueryApplicationService` 的 dispatch 路径（`agentRunLaunchGate.defer` + `agentDispatchService.dispatch`），**不要**另写一套异步派发——那会绕开 `AgentRunLaunchGate` 的 2 秒延迟启动与「首个观察者提前 launch」机制。

**建议**：把 `GptQueryApplicationService.submitAgentQuery` 中「command 已构建后的部分」抽成一个可复用方法，两个入口共用。

#### C-5｜`SessionNotInteractiveException` 映射 403（D9）

`AiAgentController.java:80-85` 现在只把 `IllegalArgumentException | IllegalStateException` 映射 400；`SessionOwnershipDeniedException` / `SessionNotInteractiveException` 落通用 `Exception` → **500**。全仓无 `@RestControllerAdvice`。

新增 catch 分支：

```java
} catch (SessionNotInteractiveException | SessionOwnershipDeniedException e) {
    return Response.<String>builder()
            .code(ResponseCode.FORBIDDEN.getCode())
            .info(e.getMessage())
            .build();
}
```

**`ResponseCode` 是否有 FORBIDDEN 需实现时确认**，没有就用已有的等价码。

#### C-6｜`SubAgentDefinition` 反查（已核实可行）

`SubAgentRegistry.java:86` 有 `resolveOrDefault(String agentType)`，key 就是 `definition.getAgentType().trim()`，configured 优先、builtins 兜底。模式 2 传 `session.getAgentType()` 即可，**无需降级逻辑**。

### 3.4 验收标准

1. `mvn clean test` 与基线一致
2. 单测：`buildChildSessionCommand` 对主会话 ID 抛 `IllegalArgumentException`
3. 单测：元数据 `model=null` → command 的 `model` 也是 null（不伪造默认值）
4. 单测：`deep_think=1` → `agentType == PLAN_SOLVE`；`0` → `REACT`
5. 手工验证：父 Agent 已结束 → 用户对子会话发 query → 正常执行、账本有新 run、观察流可用
6. 手工验证：非 owner 访问 → 403（不是 500）

---

## 4. 任务 D：`workspaceRoot` 血缘上溯

### 4.1 问题（已核实的机制）

| | 模式 1 | 模式 2（未修） |
|---|---|---|
| 来源 | `SubAgentContextFactory:122` 继承父 | `AgentToolCollectionFactory:528` 现算 `skilloutput/{childSessionId}` |
| 能读父文件 | ✅ | ❌（全新空目录） |

`ensureWorkspaceRoot`（`AgentToolCollectionFactory.java:520-531`）已有值就不重算。模式 2 的 context 是新构建的，值为空 → 现算成自己的空目录。

### 4.2 改动

#### D-1｜`WorkspaceService` 新增上溯解析

**位置**：`Cute-agent-domain/.../runtime/tool/workspace/WorkspaceService.java`

```java
/**
 * 解析「该会话应使用的工作区根」，沿 parent_session_id 上溯到根。
 * <p>
 * 子会话与父共享工作区（文件双向可见）是既有设计：模式 1 由
 * {@code SubAgentContextFactory} 继承父的 workspaceRoot。模式 2 没有父 context，
 * 只能靠血缘查回来。</p>
 * <p>
 * 上溯失败（父不存在 / 循环）时降级为「自己的目录」，不抛异常——子会话至少要能工作。</p>
 */
public Path resolveSessionWorkspaceRoot(String sessionId) {
    return resolveAndEnsureRoot(resolveRootSessionId(sessionId));
}

private String resolveRootSessionId(String sessionId) {
    String current = sessionId;
    Set<String> visited = new HashSet<>();   // 循环检测
    while (StringUtils.isNotBlank(current) && visited.add(current)) {
        DialogueSession session = ledgerReadRepository.querySessionEntity(current);
        if (session == null) {
            return current;                        // 父不存在
        }
        if (StringUtils.isNotBlank(session.getRootSessionId())) {
            return session.getRootSessionId();      // 快速路径（任务 F）
        }
        String parent = session.getParentSessionId();
        if (StringUtils.isBlank(parent)) {
            return current;                         // 到达根
        }
        current = parent;
    }
    return sessionId;                               // 循环，保守回退
}
```

#### D-2｜`ensureWorkspaceRoot` 改为血缘上溯（**唯一改动点**）

**已核实**：`AgentExecutionCommand` **没有** `workspaceRoot` 字段（20 个字段，无此项）。

**决定：不给 command 加字段。** 理由：`workspaceRoot` 是**派生值**（sessionId + 血缘算出），不是请求参数。塞进 command 会让它跟 `model` / `query` 混在一起，将来有人误以为可从前端传。

**改为**在 `AgentToolCollectionFactory.ensureWorkspaceRoot`（`:520-531`）内部上溯：

```java
private void ensureWorkspaceRoot(AgentContext agentContext) {
    if (agentContext == null || !workspaceService.isEnabled()) {
        return;
    }
    if (StringUtils.isNotBlank(agentContext.getWorkspaceRoot())) {
        return;   // 已有值（模式 1 继承父）不重算
    }
    try {
        // 沿 parent_session_id 上溯到根；子会话因此与父共享工作区
        agentContext.setWorkspaceRoot(
                workspaceService.resolveSessionWorkspaceRoot(agentContext.getSessionId()).toString());
    } catch (Exception e) {
        log.warn("{} ensure workspace root failed", agentContext.getRequestId(), e);
    }
}
```

**这个改法优于「入口处填 command」**：

| | 改 `ensureWorkspaceRoot` | 给 command 加字段 |
|---|---|---|
| 主会话行为 | 上溯返回自己 → **完全不变** | 需确保所有入口都填，漏填就退化 |
| 模式 1 行为 | 已有值 → `if` 直接 return，**不受影响** | 不受影响 |
| 模式 2 | 自动修好 | 需在入口手动填 |
| 覆盖范围 | **所有入口**（一处改动） | 每个入口都要改 |
| 语义 | 派生值在派生处算 | 派生值混进请求参数 |

#### D-3｜`WorkspaceService` 直接注入仓储

**已核实**：`WorkspaceService` 是 `@Component`，用 `@RequiredArgsConstructor` 构造器注入四个依赖。

```java
@Component
@RequiredArgsConstructor
public class WorkspaceService {
    private final WorkspaceRuntimeOptions workspaceRuntimeOptions;
    private final WorkspacePathGuard workspacePathGuard;
    private final SkillRegistry skillRegistry;
    private final SkillVirtualPaths skillVirtualPaths;
    private final IExecutionLedgerReadRepository ledgerReadRepository;   // 新增
```

**合法性**：`IExecutionLedgerReadRepository` 端口定义在 domain，`WorkspaceService` 也在 domain，方向正确（实现由 infrastructure 提供）。

**性能**：`resolveSessionWorkspaceRoot` 只在 `ensureWorkspaceRoot` 里调，而 `ensureWorkspaceRoot` 在 `AgentToolCollectionFactory.build` 里，**每个 run 只执行一次**。`resolveSandboxRoot` 那条 per-call 路径用的是已解析好的 `configuredRoot`，**不查库**。

### 4.3 验收标准

1. 单测：`parent_session_id` 指向 A → 返回 A 的工作区
2. 单测：`parent_session_id` 为空 → 返回自己的目录
3. 单测：父不存在 → 降级返回自己的目录，不抛异常
4. 单测：循环引用 A→B→A → 不死循环，返回传入的 sessionId
5. 手工验证：父 Agent 写 `report.md` → 子会话独立对话 → `workspace_read("report.md")` 能读到
6. 手工验证：子会话写的文件，父会话也能读到

---

## 5. 任务 E：记忆键统一 + 迁移（**推翻原计划的任务 E**）

### 5.1 原方案为何错

原计划（双读）基于一个错误前提：认为子 Agent 的记忆「在父会话下，需要兼容读取」。

**实际**：`childSessionId` 由 `agentId` 派生（`SubAgentContextFactory:214-218`），`agentId` 在 resume 时复用（`SubAgentRunner:152-154`）。**一个子 Agent 从头到尾只有一个 childSessionId。**

所以记忆本该按 `(childSessionId, main)` 存——与主会话完全同构。`persistSubWorkingMemory:583-585` 的「有 parentContext 就用父 sessionId」是「子会话不是一等公民」的根源。

### 5.2 改动

#### E-1｜写入键改成 `(childSessionId, main)`

**`persistSubWorkingMemory:583-585`**：

```java
// 旧
String workingMemorySessionId = parentContext == null
        ? childContext.getSessionId()
        : StringUtils.defaultIfBlank(parentContext.getSessionId(), childContext.getSessionId());
// 新：始终用子会话自己的 sessionId
String workingMemorySessionId = childContext.getSessionId();
```

**`SubAgentRunner.java:254-255`**：

```java
// 旧
String memoryScope = WorkingMemoryScopes.forSubAgent(agentId);
childContext.setMemoryScope(memoryScope);
// 新（D11/D15：scope 统一 main）
childContext.setMemoryScope(WorkingMemoryScopes.MAIN);   // 或字面量 "main"
```

#### E-2｜`hasPersistedMemory` 改单参（D13）

**`SubAgentRunner.java:81-93`**：

```java
// 旧
public boolean hasPersistedMemory(String sessionId, String agentId) {
    ...
    loadReadyMessages(sessionId, WorkingMemoryScopes.forSubAgent(agentId), newChildRequestId(agentId));
}
// 新
public boolean hasPersistedMemory(String childSessionId) {
    ...
    loadReadyMessages(childSessionId, WorkingMemoryScopes.MAIN, null);
}
```

**`SendMessageTool.java:179` 同步改**：

```java
// 旧
if (!subAgentRunner.hasPersistedMemory(agentContext.getSessionId(), target.agentId))
// 新
if (!subAgentRunner.hasPersistedMemory(
        SubAgentContextFactory.newChildSessionId(target.agentId)))
```

**不同步改的后果**：SendMessage 用父 sessionId 查，永远查不到 → 拒绝唤醒已完成的子 Agent。

#### E-3｜resume 读取（`SubAgentRunner:271-272`）

```java
// 旧
List<Message> prior = sessionWorkingMemoryService.loadReadyMessages(
        parentContext.getSessionId(), memoryScope, resumeRequestId);
// 新
List<Message> prior = sessionWorkingMemoryService.loadReadyMessages(
        childContext.getSessionId(), WorkingMemoryScopes.MAIN, resumeRequestId);
```

#### E-4｜压缩服务判据换成 `session_kind`（D14）

**`SessionContextCompactionServiceImpl.java:157-160`**：

```java
// 旧
if (!WorkingMemoryScopes.isSubScope(scope)) {
    current = applyLtmPreCompactHooks(sessionId, requestId, current);
}
// 新
if (!isSubAgentSession(sessionId)) {
    current = applyLtmPreCompactHooks(sessionId, requestId, current);
}
```

`isSubAgentSession` 实现：查一次 ledger 的 `session_kind`。

**为什么必须改**：scope 改成 `main` 后，`isSubScope` 恒 false，子会话会开始触发 LTM flush，把子 Agent 的过程细节写进共享长期记忆。

**性能**：压缩本身低频，一次查询可接受。

#### E-5｜`WorkingMemoryScopes` 废弃（D15）

- `forSubAgent` → `@Deprecated`，注明「迁移期兼容」
- `isSubScope` → 生产调用改完后可删
- `extractSubAgentId` → 零调用，删
- `MAIN` / `normalize` → 保留（或直接写字面量）

**实现时以 grep 结果为准**：若 `isSubScope` 还有其他调用，逐个评估后再删。

#### E-6｜一次性数据迁移（D11/D12）

**`working_memory_turn` 的唯一键**（`schema.sql:644-645`）：

```sql
UNIQUE KEY uk_wm_turn_request (request_id, deleted),
UNIQUE KEY uk_wm_turn_session_scope_seq (session_id, memory_scope, turn_seq, deleted),
```

**迁移目标**：`session_id = 父sessionId AND memory_scope = 'sub:agentId'` 的行 → `session_id = 'sub_' || agentId AND memory_scope = 'main'`。

**`turn_seq` 偏移（D12）**：目标键已有数据时，`turn_seq` 要接在现有最大值之后。

```sql
-- 1. 找出所有需要迁移的 (父sessionId, sub:agentId) 对，并计算目标 sessionId
--    childSessionId = CONCAT('sub_', SUBSTRING(memory_scope, 5))
-- 2. 对每一对：target_seq_offset = COALESCE(MAX(turn_seq) WHERE session_id=child AND scope='main'), 0)
-- 3. UPDATE ... SET session_id = child, memory_scope = 'main',
--        turn_seq = turn_seq + target_seq_offset
--    WHERE session_id = 父 AND memory_scope = 'sub:agentId'
```

**必须处理的细节**：
1. `uk_wm_turn_request (request_id, deleted)` —— `request_id` 在迁移中不变，所以不撞
2. `uk_wm_turn_session_scope_seq` —— 靠 `turn_seq` 偏移避开
3. `working_memory_message.turn_id` 是 FK 到 `working_memory_turn.id`，**改 `session_id` 不影响 message 行**（message 不带 session_id）
4. `turn_seq` 在 `(session_id, memory_scope)` 内唯一，偏移基数必须是「迁移那一刻目标键的 MAX(turn_seq)」

**执行方式**：一次性 SQL 脚本 + 应用启动时幂等检查（检查是否还有 `memory_scope LIKE 'sub:%'` 的行，有才提示需要迁移）。**不要做成启动时常驻逻辑**——模式 2 可能正在写，会竞态。

**迁移前必须备份** `working_memory_turn` 表。

### 5.3 验收标准

1. 单测：`persistSubWorkingMemory` 写入的 `sessionId` 是 childSessionId，不是父的
2. 单测：`hasPersistedMemory("sub_agent1")` 能查到模式 1 迁移后的记忆
3. 单测：`SendMessageTool` 唤醒路径用 childSessionId 查询
4. 单测：压缩服务对 `session_kind=SUBAGENT` 的会话不调 `applyLtmPreCompactHooks`
5. 迁移脚本：在测试库跑一遍，`SELECT COUNT(*) FROM working_memory_turn WHERE memory_scope LIKE 'sub:%'` 为 0
6. 迁移脚本：迁移后 `(childSessionId, main)` 的 `turn_seq` 连续无重复
7. **回归**：主会话的 `(sessionId, main)` 数据完全不受影响
8. 手工验证：父派发子 Agent 跑完 → 用户进子会话提问 → 记得之前的执行内容
9. 手工验证：子会话第二轮的上下文包含第一轮（含模式 1 时期的）

---

## 6. 任务 F：`root_session_id` 预留（D19）

### 6.1 为什么现在加

为嵌套预留数据模型，将来开嵌套不用改 schema。

`parent_session_id` 每层记直接父，链完整。但「查整棵树」需逐层查。加 `root_session_id` 后一次查询搞定。

**只加数据模型，不开放嵌套行为。**

### 6.2 改动

#### F-1｜`db/schema.sql`

```sql
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN root_session_id VARCHAR(64) NULL COMMENT '根会话ID；根会话指向自己，子会话指向树根。用于一次查询取整棵会话树' AFTER parent_session_id,
    ADD KEY idx_dialogue_session_root (root_session_id, deleted);
```

**存量回填**（执行顺序不能反）：

```sql
-- 1. 根会话指向自己
UPDATE ai_agent_dialogue_session
SET root_session_id = session_id
WHERE parent_session_id IS NULL AND root_session_id IS NULL;

-- 2. 一层子会话：根 = 父的 root（父是根则 = parent_session_id）
UPDATE ai_agent_dialogue_session c
INNER JOIN ai_agent_dialogue_session p ON p.session_id = c.parent_session_id
SET c.root_session_id = COALESCE(p.root_session_id, p.session_id)
WHERE c.parent_session_id IS NOT NULL AND c.root_session_id IS NULL;
```

**当前只有两层，跑一次即可**。若 live 库有更深嵌套，重复第 2 条直到 `affected rows = 0`。

#### F-2｜实体与 Mapper

- `DialogueSession` / `DialogueSessionUpsertRecord` / `DialogueSessionView` 加 `rootSessionId`
- mapper resultMap + 列清单加 `root_session_id`
- **ON DUPLICATE 段不覆盖**（身份列，与 `session_kind` / `parent_session_id` 同组）

#### F-3｜写入点

`SubAgentSessionPortAdapter.ensureChildSession`（`:43-55`）加：

```java
.rootSessionId(resolveRootSessionId(parentSessionId))
```

其中 `resolveRootSessionId(parent)`：查父的 `rootSessionId`，为空则 = `parent`（父就是根）。

**`SubAgentContextFactory` 已有 `rootSessionId` 传递链**：`parent.getRootSessionId() == null ? parent.getSessionId() : parent.getRootSessionId()`。

### 6.3 验收标准

1. 单测：新建子会话 `root_session_id` = 根的 sessionId
2. 单测：新建根会话 `root_session_id` = 自己的 sessionId
3. 手工验证：`SELECT * FROM ai_agent_dialogue_session WHERE root_session_id = 'A'` 返回 A 及所有子会话
4. **回归**：重复 upsert 不改 `root_session_id`

---

## 7. 任务 G：`SessionKind` 放行 + 403（D8/D9/D10）

### 7.1 要改的三处（必须同时改）

`SessionKind.java` 的 javadoc 明确写了原设计意图：

```java
/** 子智能体隐藏会话：真实落库、可独立订阅，但不进侧栏、不可续聊。 */
SUBAGENT("subagent"),
```

以及为什么用类型白名单而非 `parent_session_id is null`：

> 对齐 ZCode 的 `taskType`：可见性由类型白名单决定，而不是层级查询——后者会把「有父但应当在列表中」的会话误杀，也会让「有父但必须隐藏」的子会话漏出来。

#### G-1｜`SessionKind.isListable()`

```java
public boolean isListable() {
    return this == CONVERSATION || this == SUBAGENT;
}
```

javadoc 改为「可被会话列表接口返回；树形/扁平展示由前端决定」（D10）。

#### G-2｜`SessionKind.SUBAGENT` javadoc

改为「子智能体会话：与主会话同构（独立 run / 记忆 / 观察流），可续聊」。

#### G-3｜`ConversationSessionAuthorizationService.assertInteractive`（`:155-164`）

```java
private static void assertInteractive(DialogueSession session) {
    if (session == null) {
        return;
    }
    SessionKind kind = SessionKind.fromCode(session.getSessionKind());
    if (kind != SessionKind.CONVERSATION && kind != SessionKind.SUBAGENT) {
        throw new SessionNotInteractiveException(
                "该会话为只读会话（" + kind.code() + "），不支持继续对话或续跑");
    }
}
```

**`UNKNOWN` 的 fail-closed 保留不动**——`SessionKind.java:24-29` 的注释理由（「新增类型若被误判成普通会话会绕过权限闸门」）仍成立。

### 7.2 测试影响

`ConversationSessionAuthorizationServiceTest:122,136` 有两条用例断言 `SUBAGENT` 抛 `SessionNotInteractiveException`。**这两条必须改**——它们的断言与本计划的设计相反。

**这是本任务最容易被漏的地方**：实现 agent 若只改 main 代码不改测试，`mvn test` 会红，然后可能误以为改错了而回退。

### 7.3 403 映射

见 §3.3 C-5。**已实施**：`ResponseCode` 原本没有 403 码，新增 `FORBIDDEN("0004", "无权访问")`；
`AiAgentController` 新增 `catch (SessionNotInteractiveException | SessionOwnershipDeniedException)` 分支返回 HTTP 403。

### 7.4 遗留缺口：列表 SQL 仍硬编码 `conversation`（**未处理**）

改完 `SessionKind.isListable()` 之后，**它在 main 代码里零调用** —— 真正决定侧栏可见性的是
`dialogue_session_ledger_mapper.xml` 的 SQL 片段：

```xml
<sql id="listableSessionKindPredicate">
    AND session_kind = 'conversation'
</sql>
```

被 `queryRecentSessions` / `queryRecentSessionsByUserId` / `queryRecentSessionsByUserIdAfter`
三处引用。**这三个查询仍然会把子会话过滤掉**，所以 `isListable()` 的改动目前不产生任何运行时效果。

**这是刻意的**：前端 `ui/src` 里搜不到 `sessionKind` / `parentSessionId`，会话树 UI 还不存在。
若现在放开 SQL，子会话会以**扁平条目**混进侧栏（没有树形归属、没有父会话上下文），
用户体验反而更差。

**因此本缺口与「前端会话树 UI」绑定**，在树形展示落地时一起改：

```xml
<sql id="listableSessionKindPredicate">
    AND session_kind IN ('conversation', 'subagent')
</sql>
```

同时 `working_memory_message_mapper.xml:124,158` 的用户级记忆检索过滤（`s.session_kind = 'conversation'`）
**应保持不动** —— 子会话的记忆不该被用户的全局记忆检索搜出来，这与「可续聊」不冲突。

**验收标准（待树形 UI 落地时补）**：侧栏接口返回子会话时带 `parentSessionId` / `rootSessionId`，
前端按 `rootSessionId` 聚成树。

### 7.5 验收标准

1. `ConversationSessionAuthorizationServiceTest` 中两条用例改为断言「SUBAGENT 可交互」
2. 单测：`SessionKind.isListableCode("subagent")` 返回 true
3. 单测：`SessionKind.isListableCode("unknown")` / `""` 返回 false（fail-closed 保留）
4. 手工验证：用子会话 ID 走主会话入口 → 不再抛 `SessionNotInteractiveException`
5. 手工验证：`session_kind='unknown'` 的会话 → 仍抛异常，且 HTTP 403

---

## 8. 任务 H：`SubAgentToolFilter` 参数化（D18）

### 8.1 改动

`SubAgentToolFilter.buildDisallowed` 现在硬编码剥离 `AgentDispatchTool.NAME`。

改为（模式 1 和模式 2 当前都传 `false`，**行为完全不变**）：

```java
public static ToolCollection filter(ToolCollection parentTools,
                                    SubAgentDefinition definition,
                                    boolean allowDispatch) {
    ...
    if (!allowDispatch) {
        disallowed.add(AgentDispatchTool.NAME);
    }
    ...
}
```

**保留旧的重载**（`filter(parentTools, definition)`）委托到 `filter(parentTools, definition, false)`，避免改所有调用点。

**原 `parentInPlanMode` 参数已标 `@SuppressWarnings("unused")`**（`:44-47`），本次可顺手删或保留，实现时定。

### 8.2 验收标准

1. **回归**：现有 `filter` 调用点行为不变（工具集与改动前逐一相同）
2. 单测：`filter(..., true)` 时 `AgentDispatchTool` 保留；`false` 时剥离

---

## 9. 前置风险

### 9.1 现有未验证改动 —— ✅ 已验证通过（2026-10-26）

`git status` 显示 61 个已跟踪文件改动（+1701/−897）加 9 项未跟踪新增，未提交。含：

- `AgentStreamProjection` 的 `prunePersistedDeltas`（去掉 512 上限，改按落库边界清理）
- `useSubAgentSession` 的重订语义
- `followObservation.ts`
- `productFiles` 移除（全部 6 个主文件 + 3 个测试文件）

**验证结论**：这批次改动是安全的，可以在此之上实施本计划。

| 门禁 | 结果 |
|---|---|
| `mvn clean install -DskipTests`（主链路 8 模块） | **全部 SUCCESS** |
| `mvn test -pl Cute-agent-app -DskipTests=false` | 865 运行 / **2 失败 + 35 错误，全部为既有失败**（见下） |
| `pnpm test` | 1501 运行 / **2 失败，全部为既有失败** |

**6 个失败测试类全部在 HEAD `4c7854a9` 上同样失败**（用 `git worktree add` 检出纯净 HEAD 独立复跑验证）：

| 测试类 | 失败数 | 既有原因 |
|---|---|---|
| `dao.AiClientApiDaoTest` | 9 错误 | legacy `IAiClientApiDao` 无 bean |
| `dao.AiClientToolMcpConfigDaoTest` | 14 错误 | 同上 |
| `dao.AiClientModelDaoTest` | 11 错误 | 同上 |
| `DataSourceConfigProfileTest` | 1 错误 | `OpenAiAudioSpeechAutoConfiguration` 缺 api-key |
| `ConfigProfileLoadingTest` | 1 失败 | `spring.profiles.active` 读到 null |
| `DeepSearchBuilderCompatibilityTest` | 1 失败 | 隔离 ClassLoader 加载不到内部类 |

前端 2 个既有失败（缺 `.env` 的 `VITE_Mrag_TOOL_URL`）：`GeneralInput/index.test.tsx`、`WorkspaceMRag/utils.test.ts`。

**注意**：`Cute-agent-channel/` 是另一条工作线的未跟踪新模块，`channel-domain` 编译失败（`org.wwz.ai.channel.api` 找不到）与本计划无关，跑全量 `mvn install` 时需带 `-pl` 限定或忽略该失败。

**后续实施者的判断标准**：本计划任何任务完成后，失败清单必须仍是上表这 6 个类 —— **新增任何一个都算回归**。

### 9.2 未定位的子会话流式 bug

`2026-10-26-subagent-stream-stall-fix.md` 已实现（`followObservation.ts` 已落地且测试通过），但无实测数据证明是候选 A 还是 B。模式 2 会**增加**子会话观察流的使用频率，若根因在后端，会被放大。

---

## 10. 实施顺序

```
§9.1  ✅ 已完成（基线失败清单已固化，见 9.1）
   ↓
任务 H  SubAgentToolFilter 参数化（最小，先热身）
   ↓
任务 B  dateInfo 每次现算
   ↓
任务 G  SessionKind 放行 + 测试修正 + 403
   ↓
任务 F  root_session_id（schema，任务 D 依赖）
   ↓
任务 A  会话元数据持久化（schema）
   ↓
任务 E  记忆键统一 + 迁移（schema 迁移）
   ↓
任务 D  workspaceRoot 血缘（依赖 F）
   ↓
任务 C  独立 run 入口（依赖 A/D/E/G）
```

**每步的门禁命令**（在 `D:\Java Code\ai-agent\Cute-agent` 下）：

```bash
# 后端：必须仍只有 9.1 表里那 6 个类失败
mvn -o test -pl Cute-agent-app -DskipTests=false

# 前端：必须仍只有 GeneralInput / WorkspaceMRag 两个失败
cd ui && pnpm test --run
```

> 不要跑根级 `mvn clean install` 判门禁 —— `Cute-agent-channel/` 的编译失败会掩盖真实结果。

**依赖理由**：
- H 最小且零风险，先做能确认工具链正常
- G 的测试修正是硬门槛，早做早暴露
- F / A / E 都是 schema，集中做
- D 依赖 F（`root_session_id` 快速路径）
- C 依赖 A（元数据）、D（工作区）、E（记忆）、G（鉴权放行）

---

## 11. 待确认

### 11.1 已核实（无需实现时再查）

| # | 问题 | 结论 |
|---|---|---|
| 1 | `AgentExecutionCommand` 是否已有 `workspaceRoot` 字段？ | **没有**（20 字段无此项）。已决定不加，改在 `ensureWorkspaceRoot` 内上溯（D-2） |
| 2 | `WorkspaceService` 是否 Spring bean？ | **是**，`@Component` + `@RequiredArgsConstructor`，加第五个依赖零成本（D-3） |

### 11.2 实现时确认

| # | 问题 | 影响 |
|---|---|---|
| 3 | `DateUtil` 与 `SubAgentContextFactory` 是否同包/可引用？ | B-1 可能要加 import |
| 4 | `ResponseCode` 是否有 FORBIDDEN 等价码？ | C-5 |
| 5 | live 库 `working_memory_turn` 的 `sub:%` 行有多少？ | E-6 迁移耗时与风险 |
| 6 | 前端会话树 UI 谁实现？ | **任务 A 含「回读 + 初始化」（D21）**，但不含会话树渲染；树形 UI 另行排期 |
| 7 | 会话详情 VO 的实际类型（`ConversationSessionDetailRespVO` 还是 `ConversationSessionBootstrapRespVO`）？ | A-4c 要改哪一个 |
