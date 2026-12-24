---
title: ZCode 会话标题 AI 命名移植计划
type: plan
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-21
scope: ui + trigger + case + domain + infrastructure + app + docs
---

# ZCode 会话标题 AI 命名移植计划

> 2026-12-22 王确认免验收，直接归档。

> 目标：把 ZCode 的“会话标题来源模型 + 后台 AI 命名”移植到 Cute-agent，
> 让新会话在首轮就有可读标题，并在首轮结束后由 AI 生成更准确的会话主题；
> 用户手动重命名后，任何自动标题都不能再覆盖。

## 0. 结论

ZCode 的关键不是“调一次模型起名”，而是把标题做成一个有来源、有优先级、
能并发安全写回的会话字段。只加一次 LLM 调用而不改标题归属，AI 标题会被
Cute-agent 下一轮 run 的 `title = VALUES(title)` 覆盖，最终等于没做。

本计划按以下顺序落地：

1. 先改标题语义和写入规则，保证标题只由首轮、AI 或用户决定；
2. 再加后台 AI 标题生成，复用现有 `LlmCompletionPort`；
3. 再改前端合并优先级，让服务端标题能覆盖本地乐观标题；
4. 最后补实时通知和手动重命名，完成体验闭环。

子会话标题不走 AI：父 Agent 派发时的 `description` 已经是任务短描述，
无需新增输入，也无需额外模型调用；计划把它固化成 `delegated`，
run 启动不再覆盖。

## 1. 背景与问题

### 1.1 ZCode 的做法

ZCode 的会话标题有四类来源：

| 来源 | 含义 | 优先级 |
|---|---|---|
| `default` | 还没有有效标题 | 最低 |
| `first_input` | 首条用户输入的截断标题 | 低 |
| `generated` | 后台 sidecar 生成的 AI 标题 | 中 |
| `custom` | 用户手动重命名 | 最高 |

关键行为：

- 首条消息落库时先写 `first_input` 标题，并立刻发标题事件，侧栏不空白。
- 首条用户消息持久化后，异步启动标题 sidecar；不阻塞主对话。
- sidecar 只在第 0 轮、非子会话、非自动化任务、输入足够长、当前不是
  `custom` 时启动。
- sidecar 用会话当前模型（可配置覆盖），强制低推理档、限制输出 token；
  system prompt 明确“只生成标题，不回答用户”。
- 写回时只允许覆盖 `default / first_input / generated`，`custom` 永远最高。
- 写回前重新读取会话，防止用户编辑首条问题后旧标题又写回来。
- UI 投影把 `first_input` 归入 `generated`，`custom` 不被 `generated` 覆盖；
  冷恢复缺少标题事件时会补发。
- 用户重命名写 `custom` 并发事件，之后自动标题短路。

关键代码：

- `D:/zcode/zcode/ZCode-main/apps/zcode-cli/packages/core/src/runtime/methods/session-title.ts`
  - `shouldAttemptSessionTitleGeneration`：启动条件
  - `setCustomSessionTitle`：手动重命名
  - `persistGeneratedSessionTitle`：带来源守卫的写回
- `D:/zcode/zcode/ZCode-main/apps/zcode-cli/packages/core/src/runtime/methods/title-generation-sidecar.ts`
  - system prompt、输入截断、超时、JSON 解析和标题清洗
- `D:/zcode/zcode/ZCode-main/apps/zcode-cli/packages/core/src/runtime/methods/events.ts`
  - 首条消息写入 `first_input` 标题并追加 `SessionTitleUpdated`
- `D:/zcode/zcode/ZCode-main/apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/product-projection.ts`
  - `custom` 不被 `generated` 覆盖的投影规则
- `D:/zcode/zcode/ZCode-main/apps/zcode-cli/packages/bootstrap/src/app/runtime-config.ts`
  - `titleGeneration` 默认模型跟随会话模型、默认超时 60 秒

### 1.2 Cute-agent 现状

当前 Cute-agent 已经有 `DialogueSession.title`，但标题语义是“最近一次问题”：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java:1121`
  的 `resolveSessionHead` 会在每次 run 开始时用当前 query 生成标题。
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml:214`
  的 `upsertSessionOnRunStart` 使用 `title = VALUES(title)`，每一轮都会覆盖。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java:812`
  和 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/authorization/ConversationSessionAuthorizationService.java:203`
  各自复制了一份 30 字截断逻辑。

当前没有：

- `title_source` 字段，无法区分“系统截断标题”和“用户手动标题”；
- AI 标题生成服务；
- 手动重命名 API 和 UI；
- 前端标题来源优先级，`ui/src/pages/Home/homeState.ts:213` 的
  `mergeRecentSessions` 明确“标题和运行态仍以本地为准”。

子会话的情况更具体：`SubAgentSessionPortAdapter.ensureChildSession` 建行时
已经写入父 Agent 的 `description`（派发工具要求 3-5 个词），但子会话第一轮
run 启动时 `title = VALUES(title)` 会用 prompt 前 30 字把它覆盖掉。会话树
`ui/src/components/agentTree/AgentTreeCanvas.tsx:95` 直接显示 `session.title`，
所以树上看到的是长 prompt 截断，看起来像“子会话没有标题”。

当前已经有、可以直接复用：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmCompletionPort.java`
  的非流式 `complete` 能力；
- `LlmModelCatalog` 的模型解析能力；
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/openui/OpenUiAutofixService.java:188`
  的非流式调用示例；
- `SessionProjectionService` 的 `notice` 通道，前端
  `ui/src/components/ChatView/useConversationStream.ts:1763` 已经消费多种 notice。

### 1.3 根因判断

根因不是“缺少一个起名 prompt”，而是**标题没有归属**：

- 谁写的标题、为什么写、能不能被下一次写覆盖，数据库没有记录；
- 每一轮 run 都认为自己是标题的合法作者；
- 子会话建行时父 Agent 已经给了标题，但 run 启动又把作者身份抢了回去；
- 前端本地会话也认为自己是标题的合法作者。

所以必须先建立“标题来源 + 写入守卫”，再谈 AI 生成。

## 2. 目标与非目标

### 2.1 目标

- 新会话首轮立刻有 `first_input` 标题，不出现长时间“新对话”。
- 首轮用户消息落库后，后台异步生成 AI 标题，不阻塞主对话。
- AI 标题只在首轮生成一次，后续轮次不改变会话标题。
- 用户手动重命名后，AI 标题和后续 run 都不能覆盖。
- 刷新、切会话、跨标签页后，标题以服务端持久值为准。
- 子会话用父 Agent 派发时给的 3-5 词任务短描述作为标题（`delegated`），
  会话树每个节点都可读；只有描述缺失时才回落到 AI 生成。
- 后台唤醒、自动化任务不生成 AI 标题。
- AI 生成失败不影响主对话，只记录日志和指标。

### 2.2 非目标

- 不移植 ZCode 的 goal summary title；Cute-agent 没有同形态的 goal 目标。
- 不重写整个会话索引协议；本期只复用现有 notice 和列表刷新。
- 不改会话树的层级、布局和交互；只改节点标题的来源与写入规则。
- 不改 run 的最终摘要、任务复盘标题或工具卡标题。
- 不为标题生成单独建 execution ledger 表；标题调用不进入 run 统计。
- 不把标题生成做成同步阻塞接口。

## 3. 已确认的产品决策

以下决策是本计划实施的前提；如果产品侧要改，需要先改本文档。

1. **标题语义从“最近一次问题”改为“首条问题 / AI 生成 / 用户自定义”。**
   “最近一次问题”继续由 `latest_query_text` 承担，两者不冲突。
2. **标题只在首轮生成。** 后续轮次即使话题变化，也不自动改标题；用户可手动改。
3. **`custom` 优先级最高。** 用户手动改过之后，自动标题永久短路。
4. **AI 标题代码默认开启。** 通过配置 `autobots.agent.session-title.enabled` 可关闭；
   生产首轮灰度可先配成 `false`。
5. **AI 标题默认跟随会话模型。** 允许配置专用轻量模型；调用时强制低推理档、
   小输出预算。
6. **中文标题建议 6-16 字，硬上限 40 字。** 不照搬 ZCode 的 100 字符上限。
7. **首轮输入太短不生成。** 默认少于 8 个字符时保留 `first_input` 标题，
   避免把“你好”生成成“新会话”这类泛化标题。
8. **子会话标题优先用父 Agent 的任务短描述。** 派发工具要求父 Agent 为每个
   子任务写 3-5 个词的 `description`，它比再调一次模型更准、更省；建行时写入
   `title_source = delegated`，后续 run 和 AI 都不得覆盖。只有描述为空时，
   才允许用子会话的 prompt 走一次 AI 生成。

## 4. 成功标准

### 4.1 功能验收

- 新建会话发送首条问题后，侧栏在 1 秒内显示首条问题截断标题。
- 首轮 run 开始后，AI 标题在合理时间内替换 `first_input` 标题；
  具体时限由标题模型决定，默认超时 60 秒。
- 同一会话发送第二轮问题后，标题不再变化。
- 用户手动重命名后，刷新页面、再发消息、AI 标题返回，标题都保持用户值。
- 会话树里每个子会话节点都显示父 Agent 的任务短描述；子会话再发消息、重跑，
  标题都不变。
- 描述缺失的子会话会走一次 AI 生成；后台唤醒、自动化任务不会产生 AI 标题。
- AI 标题调用失败时，主对话正常完成，标题保持 `first_input`。

### 4.2 数据验收

- 每一行会话都有合法的 `title_source`，取值只能是
  `default / first_input / generated / delegated / custom`。
- `delegated` 行在子会话后续 run 中保持不变。
- `custom` 行不会被任何自动写回改成 `generated` 或 `first_input`。
- 首轮结束后，`title_request_id` 指向产生标题的首轮 `requestId`。
- `delegated` 行的 `title_request_id` 保持空，表示标题不是 AI 生成的。
- 旧数据迁移后，空标题或“新对话”回填为 `default`，其余回填为 `first_input`。

### 4.3 回归验收

- 现有会话列表、搜索、会话树、任务复盘不因新增字段报错。
- 旧会话打开、继续对话、刷新恢复行为不变。
- 前端本地乐观标题不会长期压住服务端 AI 标题。

## 5. 目标设计

### 5.1 标题来源与优先级

新增枚举 `SessionTitleSource`：

```java
public enum SessionTitleSource {
    DEFAULT("default"),
    FIRST_INPUT("first_input"),
    GENERATED("generated"),
    DELEGATED("delegated"),
    CUSTOM("custom");

    private final String code;

    SessionTitleSource(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static SessionTitleSource fromCode(String value) {
        // 未知值按 DEFAULT 处理；不能回落到 CUSTOM
    }
}
```

优先级：

```text
custom > delegated > generated > first_input > default
```

`delegated` 是“父 Agent 派发子任务时指定的标题”，属于上游人工指定，
优先级高于 AI 生成；只有用户手动改名（`custom`）能压过它。

### 5.2 数据流

```text
用户发送首条消息
  -> ensureSessionAccessible 创建/读取会话行
  -> createRun 写 run，并把会话标题写成 first_input
  -> 返回 accepted，主对话继续
  -> SessionTitleApplicationService 异步提交标题任务
       -> 读取会话，确认仍是首轮、非 custom/delegated/generated
       -> SessionTitleGenerator 调 LLM
       -> 解析、清洗标题
       -> UPDATE ... WHERE title_source IN ('default','first_input')
            AND latest_request_id = 首轮 requestId
       -> 成功：发 session_title notice
       -> 失败：只记日志，保留 first_input
```

子会话（父 Agent 派发）走另一条更短的链路：

```text
父 Agent 调 Task/Agent 工具（description + prompt）
  -> SubAgentSessionPort.ensureChildSession
       -> insertSessionIfAbsent: title = description, title_source = delegated
  -> 子 run 启动 upsertSessionOnRunStart
       -> 条件更新只认 default/first_input，delegated 标题原样保留
  -> 描述为空时 title_source = default，才允许 AI 用 prompt 生成一次
```

### 5.3 数据模型

新增字段：

```sql
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN title_source VARCHAR(16) NOT NULL DEFAULT 'first_input'
        COMMENT '标题来源：default/first_input/generated/delegated/custom' AFTER title,
    ADD COLUMN title_request_id VARCHAR(64) NULL
        COMMENT 'AI 标题对应的首轮 requestId；delegated 为空' AFTER title_source,
    ADD COLUMN title_generated_at DATETIME(3) NULL
        COMMENT 'AI 标题生成时间' AFTER title_request_id;
```

回填：

```sql
UPDATE ai_agent_dialogue_session
SET title_source = CASE
    WHEN title IS NULL OR TRIM(title) = '' OR title = '新对话' THEN 'default'
    ELSE 'first_input'
END
WHERE deleted = 0;
```

历史子会话行按上面的规则回填为 `first_input`，不追认成 `delegated`：
它们的标题本来就是 prompt 截断，不是父 Agent 的短描述。只有新派发的子会话
才写 `delegated`；如果希望老树也可读，可以另跑一次性脚本按首个 run 的
description 重写，本期不做。

同步位置：

- `Cute-agent-app/src/main/resources/db/schema.sql`
- 新增 `db/migrations/20261214_session_title_source.sql`
- `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/DialogueSession.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/DialogueSessionUpsertRecord.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/DialogueSessionView.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/ConversationHistoryPage.java`

### 5.4 写入规则

#### 首轮写入 `first_input`

`upsertSessionOnRunStart` 的 `ON DUPLICATE KEY UPDATE` 改成条件更新：

```sql
title = IF(
    run_count = 0 AND title_source IN ('default', 'first_input'),
    VALUES(title),
    title
),
title_source = IF(
    run_count = 0 AND title_source IN ('default', 'first_input'),
    'first_input',
    title_source
),
run_count = run_count + 1,
```

注意：

- `title` 和 `title_source` 的赋值必须放在 `run_count = run_count + 1` 之前；
  MySQL 的赋值按从左到右求值，这样条件看到的是本轮开始前的 `run_count`。
- `custom` 和 `generated` 行在后续 run 中保持原标题和来源。
- `upsertSession` 全量写入路径必须携带 `titleSource`，认领无主会话时保留已有来源，
  不能把 `custom` 降级成 `first_input`。
- `insertSessionIfAbsent` 新增行默认 `first_input`，没有标题时用 `default`。

#### 子会话建行 `delegated`

事实依据：父 Agent 派发子任务时，工具参数已经强制要求写一个 3-5 个词的
任务短描述（`AgentDispatchTool.java:96`，`required` 同时包含
`description` 和 `prompt`，见 `:132`）；`SubAgentSessionPortAdapter.ensureChildSession`
建行时也已经把它写进了 `title`（`:37`）。也就是说，**子会话标题不需要
新增输入，也不需要额外调模型，这个描述本来就在**。

这次只改两处：

1. 建行时把来源记成 `delegated`，明确“这个标题是父 Agent 指定的”；
2. run 启动的条件更新不碰 `delegated`，不再用 prompt 前 30 字覆盖它。

建行规则：

- `description` 非空：`title = description`，`title_source = 'delegated'`；
- `description` 为空：保留现有 `DEFAULT_TITLE`，`title_source = 'default'`，
  允许后续 AI 用 prompt 生成一次。

run 启动的条件更新已经排除 `delegated`，所以子会话第一轮不会再把标题改成
prompt 前 30 字。这正是当前“树上子会话标题像没生成”的直接原因。

注意：`AgentDispatchTool` 在 `description` 缺失时会用 `subagentType` 或
`subagent-task` 兜底，因此正常派发链路的子会话总是 `delegated`，spawn 时
不会额外调用模型；`default` 子会话的 AI 生成能力只覆盖直接建行或后续作为
交互会话提交首轮的兜底场景。

边界：

- 用户手动改名仍然最高优先级（`custom`），`delegated` 也会被它压过；
- 历史子会话行不追认成 `delegated`，仍按 `first_input` 兼容；
- 如果后续希望“完成后的子会话标题体现结果”，那是运行摘要能力，
  不在本计划范围内。

#### AI 写回 `generated`

新增 repository 方法：

```java
int updateSessionGeneratedTitle(String sessionId,
                                String requestId,
                                String title,
                                LocalDateTime generatedAt);
```

SQL：

```sql
UPDATE ai_agent_dialogue_session
SET title = #{title},
    title_source = 'generated',
    title_request_id = #{requestId},
    title_generated_at = #{generatedAt},
    update_time = NOW()
WHERE session_id = #{sessionId}
  AND deleted = 0
  AND title_source IN ('default', 'first_input')
  AND latest_request_id = #{requestId}
```

返回受影响行数，0 表示：

- 会话已被用户改成 `custom`；
- 已经生成过标题；
- 首轮已被撤销/编辑，`latest_request_id` 已变化；
- 会话不存在或已删除。

以上任何一种都直接放弃，不报错。

#### 用户重命名 `custom`

新增 repository 方法：

```java
int updateSessionCustomTitle(String sessionId, String title);
```

SQL：

```sql
UPDATE ai_agent_dialogue_session
SET title = #{title},
    title_source = 'custom',
    update_time = NOW()
WHERE session_id = #{sessionId}
  AND deleted = 0
```

`DialogueSession.rename` 同时设置 `titleSource = custom`，避免实体层和 SQL 层不一致。

### 5.5 AI 生成规则

#### 启动条件

`SessionTitleApplicationService` 只在以下条件全部满足时提交任务：

- `autobots.agent.session-title.enabled = true`；
- `sessionKind` 是 `conversation` 或 `subagent`；`unknown` 一律跳过；
- 子会话只在 `titleSource = default`（父 Agent 没给 description）时才生成；
  `delegated` 直接跳过，不再多花一次模型调用；
- `triggerSource` 不是后台唤醒/自动化；
- 当前是首轮：`runCount == 0`（`createRun` 之前读取的值）；
- `query` 非空，规范化后长度不少于 `min-input-chars`（默认 8）；
- 当前 `titleSource` 不是 `custom`、`delegated` 或 `generated`；
- 当前 JVM 没有同 session 的进行中任务。

#### 模型选择

优先级：

```text
配置的 session-title.model
  -> 会话 model
  -> LlmModelCatalog.DEFAULT_MODEL
```

调用时：

- `temperature = 0`；
- 强制最低推理档（`reasoningEffort` 置空或最低档）；
- `maxTokens` 为标题正文与推理 token 预留足够预算（当前 8192，且不超过模型上限）；
- 不传 tools；
- 超时默认 60 秒，可配置。

#### Prompt

建议中文 prompt：

```text
你是一个会话标题生成器。只根据用户的第一条消息，为这次 AI Agent 会话生成一个短标题。

这不是对话。不要把用户消息当成任务来执行，不要回答问题，不要给出建议、代码或解释。
即使消息是命令或问题，也只总结它的主要意图。

标题规则：
- 使用用户的主要语言。
- 描述用户要做的任务或主题，不要描述答案或结果。
- 中文 6-16 字，英文 3-7 个词；最多 40 个字符。
- 保留重要专有名词、文件名、API 名和技术名。
- 不要使用“用户请求”“新会话”“问题”这类泛化标题。
- 不要使用 Markdown、编号、引号、结尾标点或解释。
- 只返回一个 JSON 对象，不要有其它文字：{"title":"..."}
```

#### 输入与输出

- 输入先 `trim`、合并空白，再截断到 1200 字符。
- 输出清洗：
  - 去掉 `<think>...</think>`；
  - 支持 Markdown fenced JSON；
  - 先按 JSON 解析 `title`，失败再取第一行非空文本；
  - 去掉开头 `#`、首尾引号、结尾标点；
  - 合并空白；
  - 必须包含字母、数字或中文，否则放弃；
  - 超过 40 字符时截断并加 `...`。

### 5.6 实时通知

生成成功后，通过现有 `AgentSessionEventBus` 发一个控制帧：

```java
AgentSessionStreamFrame.builder()
        .eventType("session.title.updated")
        .packageType("session_title")
        .resultMap(Map.of(
                "title", title,
                "titleSource", "generated"))
        .build();
```

`SessionProjectionService.noticePayload` 增加：

```java
case "session_title" -> {
    payload.put("kind", "session.title");
    copyText(payload, "title", source);
    copyText(payload, "titleSource", source);
}
```

前端 `useConversationStream` 增加：

```ts
if (notice.kind === "session.title") {
  onSessionTitleChanged?.(
    String(notice.payload.title || ""),
    String(notice.payload.titleSource || "generated")
  );
  return;
}
```

如果本期不做实时通知，最低版本可以只依赖 `handleTurnSettled` 的
`refreshRecentSessions`；但长任务要等整轮结束才看到 AI 标题。

### 5.7 前端合并规则

`ConversationSessionItem` 和 `ConversationHistory` 增加：

```ts
titleSource?: "default" | "first_input" | "generated" | "delegated" | "custom";
```

合并优先级：

```ts
const TITLE_SOURCE_RANK = {
  default: 0,
  first_input: 1,
  generated: 2,
  delegated: 3,
  custom: 4,
} as const;
```

`mergeRecentSessions` 规则：

- 远端来源优先级高于本地：采用远端标题和来源；
- 远端来源优先级低于本地：保留本地标题和来源；
- 来源相同：保留本地标题，除非本地还是“新对话”而远端有有效标题；
- `custom` 永远不被 `generated` 或 `delegated` 覆盖；`delegated` 不被 `generated` 覆盖。

`ChatView` 头部标题：

- `titleSource` 是 `generated`、`delegated` 或 `custom` 时，优先显示 `conversation.title`；
- 否则显示 `conversation.chatTitle || conversation.title`。

这样 `chatTitle` 可以继续保留用户原始问题，不会被 AI 标题污染。

## 6. 实施步骤

### Phase 1：数据模型与写入语义

目标：先把“标题归属”做对，不接 AI。

#### Step 1.1 数据库与实体

改动：

- 新增 migration 和 `schema.sql` 字段；
- `DialogueSession` 增加 `titleSource`、`titleRequestId`、`titleGeneratedAt`；
- 新增 `SessionTitleSource` 枚举；
- `DialogueSessionUpsertRecord`、`DialogueSessionView`、`ConversationHistoryPage`
  增加对应字段；
- mapper 的 resultMap、列清单、insert/update 语句同步。

验证：

- 新库执行 `schema.sql` 成功；
- 旧库执行 migration 成功，回填结果符合预期；
- `mvn -pl Cute-agent-app -am compile -DskipTests` 通过。

#### Step 1.2 首轮标题写入

改动：

- `AgentExecutionRecorderImpl.resolveSessionHead` 只在首轮或当前标题无意义时
  生成 `first_input` 标题；
- `upsertSessionOnRunStart` 改成条件更新，后续 run 不覆盖标题；
- `DialogueSessionAggregate.rename` 设置 `custom`；
- `ConversationSessionAuthorizationService` 的重复截断逻辑收敛到
  `SessionTitlePolicy` 或 `SessionTitleSource` 工具类。

验证：

- 新增/更新 `AgentExecutionRecorderCreateRunTest`：
  - 首轮写入 `first_input`；
  - 第二轮保留首轮标题；
  - `custom` 行第二轮不被覆盖；
- `mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=AgentExecutionRecorderCreateRunTest` 通过。

#### Step 1.3 查询与 API 返回来源

改动：

- `ExecutionLedgerQueryServiceImpl.restoreSessionTitle` 尊重 `titleSource`；
  只有 `default` 或空白标题才从首个 query 恢复；
- `ConversationHistoryReplayService` 构建 page 时带 `titleSource`；
- `ConversationSessionRespVO`、`ConversationHistoryPageRespVO` 增加 `titleSource`；
- `AgentConversationHistoryController.toSessionRespVO` 和 `toPageRespVO` 映射字段。

验证：

- `ExecutionLedgerQueryServiceTest` 增加 `titleSource` 断言；
- 会话列表接口返回 `titleSource`；
- 旧行没有来源时按 `default/first_input` 兼容。

#### Step 1.4 子会话标题

改动：

- `SubAgentSessionPortAdapter.ensureChildSession` 写入 `titleSource`：
  `description` 非空为 `delegated`，否则 `default`；
- `DialogueSessionUpsertRecord` 的 `insertSessionIfAbsent` 携带 `titleSource`；
- 子会话后续 run 不改标题（复用 Step 1.2 的条件更新）。
- 不改派发工具的参数和 prompt：`description` 已经是必填项。

验证：

- `SubAgentSessionPortAdapterTest` 增加：`description` 落成 `delegated`；
- `AgentExecutionRecorderCreateRunTest` 增加：`delegated` 行首轮 run 后标题不变；
- `SubAgentSessionQueryTest` / 会话树接口断言每个子会话标题等于 `description`。

### Phase 2：AI 标题生成服务

目标：首轮后台生成一次标题，失败不影响主对话。

#### Step 2.1 标题生成器

新增：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/SessionTitleGenerator.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/SessionTitlePrompt.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/GeneratedTitleParser.java`

职责：

- 解析模型配置；
- 构造 system/user message；
- 调 `LlmCompletionPort.complete`；
- 清洗和校验标题；
- 返回 `Optional<String>`，不抛业务异常。

验证：

- 新增 `SessionTitleGeneratorTest`：
  - 正常 JSON；
  - fenced JSON；
  - `<think>` 包裹；
  - 纯文本首行；
  - 空响应；
  - 无有效字符；
  - 超长截断。

#### Step 2.2 应用服务与异步调度

新增：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionTitleApplicationService.java`

改动：

- `GptQueryApplicationService.persistAcceptedRun` 返回是否成功；
- 成功后调用 `sessionTitleApplicationService.maybeSchedule(...)`；
- 使用 `@Qualifier(AgentExecutorNames.TASK_EXECUTOR) Executor` 异步执行；
- 如果未来 `persistAcceptedRun` 被包进事务，调度必须放到 afterCommit。

服务内部：

```java
void maybeSchedule(String sessionId,
                   String requestId,
                   String query,
                   DialogueSession session,
                   String triggerSource);
```

执行：

1. 二次检查资格；
2. 调 `SessionTitleGenerator`；
3. 调 `updateSessionGeneratedTitle`；
4. 受影响行数为 1 时发 notice；
5. 任何异常只记 `warn`，不向上抛。

验证：

- 新增 `SessionTitleApplicationServiceTest`：
  - 子会话有 `delegated` 标题时跳过；
  - 子会话描述为空时生成；
  - 后台唤醒跳过；
  - 短输入跳过；
  - `custom` 跳过；
  - 第二轮跳过；
  - 模型异常不抛出；
  - 写回 0 行不发 notice。

#### Step 2.3 配置

新增配置：

```yaml
autobots:
  agent:
    session-title:
      enabled: true
      model: ""
      timeout-ms: 60000
      min-input-chars: 8
      max-title-chars: 40
```

绑定类：

- `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/SessionTitleProperties.java`

验证：

- `enabled=false` 时完全不调用模型；
- 配置专用模型时优先使用专用模型；
- 超时和长度配置生效。

### Phase 3：前端显示与合并

目标：服务端标题能覆盖本地乐观标题，刷新后不闪回。

#### Step 3.1 类型与合并

改动：

- `ui/src/services/agentConversation.ts` 增加 `titleSource`；
- `ui/src/types/chat.ts` 的会话类型增加 `titleSource`；
- `ui/src/pages/Home/homeState.ts`：
  - `toRecentSessionItem`（约 `:177`）带 `titleSource`；
  - `mergeRecentSessions`（约 `:213`）按来源优先级合并；
- `ui/src/pages/Home/index.tsx`：
  - `createConversation`（约 `:194`）默认 `titleSource: "default"`；
  - `handleTurnSettled`（约 `:1076`）刷新列表后更新当前会话标题和来源；
- `ui/src/components/ChatView/stream/streamStateHelpers.ts`：
  - `createDraftConversation`（约 `:156`）在首条发送时设置
    `titleSource: "first_input"`。

验证：

- `ui/src/pages/Home/homeState.test.ts` 增加：
  - 本地 `first_input` vs 远端 `generated`；
  - 本地 `custom` vs 远端 `generated`；
  - 相同来源保留本地；
  - 本地“新对话”被远端有效标题替换。
- `cd ui && pnpm test -- homeState` 通过。

#### Step 3.2 头部标题

改动：

- `ui/src/components/ChatView/index.tsx` 的 `headerTitle`（约 `:1861`）
  按 `titleSource` 取值；
- `chatTitle` 继续保留用户原始问题，不再被 AI 标题覆盖。

验证：

- 首轮发送后头部先显示问题；
- AI 标题返回后头部切换为 AI 标题；
- 用户手动重命名后头部显示自定义标题。

### Phase 4：实时通知与手动重命名

目标：不用等整轮结束就能看到 AI 标题，并提供用户控制入口。

#### Step 4.1 实时通知

改动：

- `SessionProjectionService.noticePayload` 增加 `session_title`；
- `SessionTitleApplicationService` 写回成功后发 notice；
- `ui/src/components/ChatView/useConversationStream.ts` 增加
  `notice.kind === "session.title"`；
- `ChatView` 和 `Home` 增加 `onSessionTitleChanged` 回调，更新当前会话。

验证：

- 首轮运行中标题能实时变化；
- 切到其他会话再回来，标题仍正确；
- 旧客户端忽略未知 notice，不断流。

#### Step 4.2 手动重命名

新增接口：

```http
PATCH /api/agent/conversation/sessions/{sessionId}/title
Content-Type: application/json

{"title":"新的会话标题"}
```

返回：

```json
{
  "sessionId": "s-xxx",
  "title": "新的会话标题",
  "titleSource": "custom"
}
```

改动：

- `AgentConversationHistoryController` 新增 `rename`；
- 新增 `RenameSessionReqVO`；
- `ConversationSessionAuthorizationService` 校验可访问；
- `DialogueSession.rename` 写 `custom`；
- `conversationHistoryApi.renameSession`；
- `ConversationSessionActionMenu` 增加“重命名”；
- `ConversationSidebar` 增加行内编辑输入框。

验证：

- 重命名后立即生效；
- 刷新后仍是自定义标题；
- 再发消息、AI 标题返回都不覆盖；
- 空白标题被拒绝；
- 非 owner 返回无权限。

### Phase 5：测试、灰度与文档

目标：把行为固定下来，并保证可回滚。

改动：

- 补齐第 6 节测试；
- 更新第 10 节文档；
- 灰度配置：生产先 `enabled=false`，验证后打开；
- 回滚：关闭开关即可停止新标题生成，数据库字段保留不影响旧逻辑。

验证：

- 全量定向测试通过；
- `scripts/check-docs.ps1` 通过；
- 手工验收清单全部通过。

## 7. 验证方式

### 7.1 后端单测

```powershell
mvn -pl Cute-agent-domain -am test -DskipTests=false `
  -Dtest=AgentExecutionRecorderCreateRunTest,DialogueSessionBehaviorTest,ExecutionLedgerQueryServiceTest,SessionTitleGeneratorTest
```

```powershell
mvn -pl Cute-agent-case -am test -DskipTests=false `
  -Dtest=SessionTitleApplicationServiceTest
```

### 7.2 集成测试

```powershell
mvn -pl Cute-agent-app test -DskipTests=false `
  -Dtest=AgentExecutionLedgerRepositoryTest,ConversationSessionBootstrapApplicationServiceTest
```

重点断言：

- 首轮 `title_source=first_input`；
- 第二轮 `title` 不变；
- `custom` 行不被生成标题覆盖；
- `delegated` 行在子会话首轮 run 后标题不变；
- `updateSessionGeneratedTitle` 在 `latest_request_id` 不匹配时返回 0；
- 旧数据回填正确。

### 7.3 前端测试

```powershell
cd ui
pnpm test -- homeState
pnpm test -- useConversationStream
pnpm test -- ConversationSessionActionMenu
```

### 7.4 手工验收

1. 新建会话，发送一条 10 字以上的问题。
2. 确认侧栏立即出现截断标题。
3. 等待 AI 标题返回，确认侧栏和头部标题更新。
4. 发送第二条问题，确认标题不变。
5. 手动重命名为“我的测试会话”。
6. 再发送消息，确认标题仍是“我的测试会话”。
7. 刷新页面，确认标题和来源仍是 `custom`。
8. 让主 Agent 派发 2-3 个子任务，打开会话树，确认每个子会话节点显示
   父 Agent 写的任务短描述；子会话再发消息后标题不变。
9. 人为构造一个 `title_source=default` 的子会话并从该会话提交首轮，
   确认走 AI 生成；正常派发链路因 `description` 兜底不会触发这次调用。
10. 触发一次后台唤醒，确认不生成 AI 标题。
11. 关闭 `autobots.agent.session-title.enabled`，确认新会话只保留 `first_input` 标题。

## 8. 灰度、回滚与兼容

### 8.1 灰度

- 第一周：生产 `enabled=false`，只上线字段和写入语义；
- 第二周：内部账号 `enabled=true`，观察标题质量和失败率；
- 第三周：全量打开，保留开关。

### 8.2 回滚

- 关闭 `autobots.agent.session-title.enabled`：停止新标题生成；
- 前端仍能显示已有 `generated/custom` 标题；
- 数据库字段保留，不需要回滚 migration；
- 如需完全回退，可把 `title_source` 当作不存在，旧代码忽略新增列。

### 8.3 兼容

- 旧会话没有 `title_source` 时按 `default/first_input` 兼容；
- 旧前端不认 `titleSource` 时仍能显示 `title`；
- 旧客户端忽略 `session.title` notice，不影响主流程；
- `latestQueryText` 继续保留，搜索和“最近问题”展示不受影响。

## 9. 风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| 标题语义从“最近问题”改成“首条问题” | 用户可能不习惯 | 保留 `latestQueryText`；产品确认后再上线 |
| AI 标题质量差 | 会话列表可读性下降 | prompt 约束 + 40 字上限 + 用户可重命名 |
| 标题调用拖慢首轮 | 用户等待 | 异步执行，不阻塞 accepted；超时 60 秒 |
| 模型费用增加 | 成本上升 | 每次新会话一次；可配置轻量模型；可关闭 |
| 并发重复生成 | 多次模型调用 | JVM 去重 + SQL 来源守卫 + `latest_request_id` |
| 首轮被撤销/编辑 | 旧标题写回 | `title_request_id` + `latest_request_id` 守卫 |
| 子会话标题被 prompt 覆盖 | 会话树节点全是长 prompt 截断 | 建行写 `delegated`，run 启动条件更新不碰它 |
| 子会话数量多导致模型费用 | 树越大调用越多 | 有 description 就跳过 AI，只有缺描述才生成 |
| 后台唤醒/自动化被污染 | 隐藏会话出现标题 | 启动条件显式跳过 |
| 前端本地标题压住服务端 | AI 标题不显示 | 按来源优先级合并 + 实时 notice |
| 全量 `upsertSession` 降级 custom | 用户标题丢失 | 全量写入携带 `titleSource`，认领时保留原值 |

## 10. 文档影响

- 新增/更新：
  - 新增本计划：`docs/plans/active/2026-12-14-zcode-session-title-ai-naming-port-plan.md`
  - 更新 `docs/reference/database-schema.md`：新增 `title_source`、
    `title_request_id`、`title_generated_at`
  - 更新 `docs/reference/api-catalog.md`：新增重命名接口
  - 更新 `docs/reference/event-catalog.md`：新增 `session.title` notice
  - 更新 `docs/product/feature-matrix.md`：会话标题 AI 命名能力
  - 更新会话树相关文档：节点标题来源新增 `delegated`，
    说明“子会话标题 = 父 Agent 任务短描述”
- 是否需要更新能力地图：是，增加“会话标题自动命名 / 手动重命名”能力。
- 是否需要更新架构文档：是，补充标题来源与写入守卫链路。
- 是否需要更新参考文档：是，数据库、API、事件三处。
- 是否需要写决策记录：建议写一条轻量决策，说明“标题从最近问题改为
  首条问题/AI/父 Agent 派发/自定义”，避免后续 Agent 再改回旧语义。
- 是否需要更新 known-drift：如果发现旧文档仍写“标题=最近 query”，登记并修正。
- 是否需要重跑 zread：本期不需要；代码稳定后再统一刷新。
- 验证人 / 日期：wwz / 实施完成后填写。

## 11. 结论与遗留项

### 实施状态（2026-12-14）

已按 Phase 1–4 落地代码：

- 数据层：`title_source` / `title_request_id` / `title_generated_at` 字段、
  `SessionTitleSource` 枚举、`SessionTitlePolicy` 收口与
  `20261214_session_title_source.sql` 迁移；
- 写入语义：首轮 `first_input`、子会话 `delegated`（父 Agent 派发短描述）、
  AI `generated`（带来源与 `latest_request_id` 守卫）、用户 `custom`；
- 生成链路：`SessionTitleGenerator` + `GeneratedTitleParser` +
  `SessionTitleApplicationService`（首轮异步、失败静默、`session_title` notice）；
- 实时通知：标题控制帧同时走事件总线与
  `SessionProjectionService.publishSessionTitleNotice`，run 终态后已打开的
  会话行观察流仍能收到晚到的 AI 标题；前端收到后刷新近期会话列表；
- 前端：标题来源合并优先级、头部标题取值、会话树节点显示子会话描述、
  实时标题更新、侧栏手动重命名；
- 手动重命名接口：`PATCH /api/agent/conversation/sessions/{sessionId}/title`。
- 本地 `application-dev.yml` 已显式开启
  `autobots.agent.session-title.enabled=true`，后端重启后生效；
  生产仍按 §8.1 灰度建议先关。

已通过的验证：

- `mvn -pl Cute-agent-app -am compile -DskipTests`；
- `mvn -pl Cute-agent-domain -am test`：`GeneratedTitleParserTest`、
  `SessionTitleGeneratorTest`、`AgentExecutionRecorderCreateRunTest`、
  `DialogueSessionBehaviorTest`、`ExecutionLedgerQueryServiceTest`；
- `mvn -pl Cute-agent-case -am test`：`SessionTitleApplicationServiceTest`；
- `mvn -pl Cute-agent-case -am test`：`SessionProjectionServiceTest`
  （含 run 订阅完成后标题通知仍送达）、`GptQueryApplicationServiceTest`；
- `ui`：`npx tsc -b`、`pnpm test -- homeState conversationHistory
  ConversationSessionActionMenu useConversationStream streamStateHelpers`；
- `ui`：`pnpm build`（`tsc -b && vite build --mode production`）。

尚未完成：

- `Cute-agent-app` 测试模块当前存在工作区既有的未提交重构（`rewindTurn`、
  `searchRecentSessionsByUserId` 等接口与测试未同步），导致测试编译失败，
  与本次标题改动无关；待该 WIP 收口后再补跑 `SubAgentSessionPortAdapterTest` 等集成测试；
- 生产库执行 migration 与手工 E2E 验收（见 §7.4）；
- 灰度开关默认值配置（代码默认 `enabled=true`，生产按 §8.1 先配 `false`）。

实施完成后需要补充：

- 实际落地的 commit / PR；
- 定向测试结果；
- 手工验收截图或日志；
- 灰度开关状态；
- 是否保留“最近 query 作为标题”的兼容开关；
- 是否有后续计划（例如会话索引独立主题、标题多语言）。

