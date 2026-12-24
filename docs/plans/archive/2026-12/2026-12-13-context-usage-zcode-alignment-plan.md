---
title: 上下文用量组件与 zCode 口径对齐计划
type: plan
status: active
owner: wwz
created: 2026-12-13
last_reviewed: 2026-12-13
scope: context usage 数据契约、展示专用 token 估算、按来源拆分、账本持久化、ContextMeter 分项百分比、used=prompt+completion
supersedes:
superseded_by:
---

# 上下文用量组件与 zCode 口径对齐计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 结论

这次对齐分五层做，不能只改前端文案：

1. **数据契约**：`ContextUsagePayload` / `ConversationSessionState.contextUsage` 增加按来源拆分的 `breakdown`。
2. **后端计算**：新增一个**只服务展示**的估算器，按 zCode 的“中文 ×2、其他 ×1、再除以 3”口径生成分项；压缩阈值、工具预算继续用现有 `TokenCounter`，不跟着换。
3. **持久化**：把 breakdown 写进 `ai_agent_llm_invocation`，刷新后从账本恢复，和实时看到的是同一份数据。
4. **前端**：`ContextMeter` 的结构、尺寸、动效、弹层视觉全部不动，只把分项 chip 的值从 token 数改成百分比，并补上 zCode 的分类；token 数放到 chip 的原生 tooltip 里。
5. **顶部口径**：按 zCode 改成 `used = promptTokens + completionTokens`，表示这一轮结束后窗口被占用了多少；分项仍只描述输入侧。

### 已确认约束

- 前端组件的样式、布局、动画、弹层视觉不变，只增加分类、改百分比。
- 分项显示“百分比 + token tooltip”，不把 token 数和顶部总量混排。
- 展示估算器独立，不改变压缩阈值和历史预算。
- 顶部 `used` 改为 `promptTokens + completionTokens`，与 zCode 一致；前端优先读 `used`，不自己重复相加。
- 分项 breakdown 仍只描述输入侧；completion 只进入顶部总量和进度条占用，不进入 breakdown 百分比。
- 本轮不新增“缓存命中率”UI，避免改变现有版式；账本已有 `cached_prompt_tokens`，以后要加再单独做。
- 老会话没有 breakdown 时只显示顶部总量，不伪造“未分类”。

## 2. 现状与证据

### 2.1 现在为什么会算出“未分类”

`ui/src/components/GeneralInput/ContextMeter.tsx:105` 当前口径：

```text
measured     = promptTokens（供应商实测）
estimatedSum = history + tools + sys（本地估算）
未分类       = max(0, measured - estimatedSum)
```

以会话 `session-1797154743918-1671` 的真实数据为例：

| 字段 | 值 |
|---|---|
| `promptTokens` | 50,046 |
| `history` | 30,108 |
| `tools` | 8,442 |
| `sys` | 5,376 |
| 估算合计 | 43,926 |
| 差额（现在的“未分类”） | 6,120 |

差额不是某段真实内容，而是两套口径的差：顶部是供应商 tokenizer，分项是本地 `4 chars/token` 粗估。

### 2.2 现有估算器

- `Cute-agent-domain/.../runtime/llm/TokenCounter.java:34`：`CHARS_PER_TOKEN = 4`。
- `TokenCounter.java:368`：`estimatedTotalTokens = systemTokens + messageTokens + toolTokens`。
- 这套值同时喂给上下文压缩、工具 observation 预算和历史预算，不能直接换公式。

### 2.3 zCode 的对应设计

本机源码：`D:\zcode\zcode\ZCode-main`。

- 顶部 `used` 用主调用实测：`event-reducer.ts:212`、`contracts/src/model/index.ts:529`。
- 顶部计算是 `inputTokens + outputTokens`；AI SDK v6 的 input 已含 cache read/write，不能再加 cache 明细：`zcodeTaskServiceAdapter.ts:5545`。
- 只认主会话调用，sidecar 调用不覆盖仪表：`event-reducer.ts:60`。
- 分项估算：中文按 2 个字符、其余按 1 个字符，再除以 3：`core/src/context/utils.ts:12`、`shared/src/usage-stats.ts:9`。
- 分项来源固定：消息、系统提示词、其他上下文、技能、工具提示词、系统工具、MCP 工具：`core/src/runtime/methods/context-usage.ts:158`。
- 分项只显示百分比，不显示 token 数：`packages/ui/src/chat-input-toolbar/contextUsage.tsx:961`。

## 3. 目标口径

### 3.1 来源映射

| 目标来源 | Cute-agent 数据来源 | 说明 |
|---|---|---|
| `messages` | 本轮请求里的普通 user / assistant / tool 消息 | 排除 system role，排除 `<session_env>` / `<system-reminder>`；当前轮 completion 不在这里 |
| `system_prompt` | 最终 system prompt 去掉 OpenUI、LTM、技能索引后的剩余部分 | 对应 zCode 的 System prompt 主体 |
| `openui_protocol` | 最终 system prompt 中的 OpenUI 协议块 | 前端 chip“智能界面”；主 Agent 专属 |
| `long_term_memory` | LTM 使用规范 + LTM 快照 | 前端 chip“长期记忆”；`skip_memory` 时不出现 |
| `meta_user_context` | `<session_env>` 和 `<system-reminder>` 用户消息 | 对应 zCode 的 Meta user context；前端展示为“环境” |
| `skills` | `PromptBundle` 的 `skillIndex` 或 `appendSkillPromptIndex` 实际追加块 | 只统计真正进入最终 system 的那一份 |
| `tool_prompt` | 当前没有 | 固定 0，不展示 |
| `system_tool_schemas` | 本地工具 schema | 按工具逐项估算后汇总 |
| `mcp_tool_schemas` | MCP 工具 schema | 按工具逐项估算后汇总 |

### 3.2 顶部数字

按 zCode 口径正式改成：

```text
有实测 prompt：used = promptTokens + completionTokens（completion 为空按 0）
只有 prompt：  used = promptTokens
无实测：       used = estimatedTotal
max：          仍取模型 catalog 的 maxInputTokens
```

- `source = measured` 仍然表示顶部有供应商实测值。
- `promptTokens` / `completionTokens` 继续保留原始值，供 tooltip 和排障使用。
- `promptTokens` 已经包含 cached read/write，不能再额外加 `cachedPromptTokens`，否则会重复计算。
- `estimatedTotal` 仍是输入侧 breakdown 的合计，不等于 `used`；两者不能互相覆盖。
- `breakdown` 仍只统计输入侧；不要把 completion 再算进 messages 或 tools。
- 例：`50,046 + 456 = 50,502`，顶部会从 `50.0K` 变成 `50.5K`，百分比从 `5.0%` 变成 `5.1%`。

### 3.3 前端统一读取 `used`

后端改成 `used = prompt + completion` 后，前端必须只认 `used`：

```text
measuredFallback = (promptTokens || 0) + (completionTokens || 0)
measured         = usage.used || measuredFallback || estimatedSum
```

不能继续优先读 `usage.promptTokens`，否则后端虽然改了，页面还是只显示输入侧，等于没移植。

增加一个独立的 `reply` 项：

- `reply.tokens = completionTokens`，只在 `completionTokens > 0` 时出现。
- `reply` 同时进入进度条和 chips，保证“输入分项 + 回复 = used”。
- 输入分项先按字符占比把估算值分摊到实测 `promptTokens`，百分比按归一化后的 `used` 计算。
- `roomTokens = max - used`，保证“分项 + 回复 + 剩余空间”正好等于窗口大小。
- `reply` 的 hover 文案显示“回复 X”，颜色复用现有 `--k-other` 或新增一个派生变量，不改布局和动效。

这样顶部数字、进度条、分项百分比三者不会互相打架。

## 4. 后端设计

### 4.1 新增展示专用估算器

新增 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextUsageEstimator.java`：

```text
estimateText(text):
  chinese = 匹配 [一-鿿] 的字符数
  other   = text.length - chinese
  return ceil((chinese * 2 + other) / 3)
```

只被 `LlmPromptObservability` 和 breakdown 构建使用。

**不修改** `TokenCounter.estimateTokens()`；压缩、预算、工具 observation 的行为保持不变。

### 4.2 breakdown 构建

新增 `ContextUsageBreakdownItem`：

```java
// Lombok @Data @Builder @NoArgsConstructor @AllArgsConstructor
class ContextUsageBreakdownItem {
    String source;
    int chars;
    int tokens;
    String tokenMethod;   // estimated
    String confidence;    // low | medium
    String tokenizer;     // zcode.estimateTokens.v1
}
```

构建规则：

1. `messages`：按 role 分组；排除 `system`；排除以 `<session_env>` / `<system-reminder>` 开头的 user 消息。
2. `meta_user_context`：上述被排除的 user 消息。
3. `openui_protocol`：从 `# 可选输出通道：openui 智能界面` 标记切到下一个动态块；单独记为“智能界面”。
4. `long_term_memory`：从 `You have persistent memory across sessions.`（或 `MEMORY (curated notes)` 快照头）
   切到技能索引头；LTM 规范与 LTM 快照合并为“长期记忆”。
5. `skills`：不新增 PromptBundle 字段；直接从最终 system prompt 的 `<available_skills> ... </available_skills>` 标记切分，BaseAgent 已把实际技能索引追加到最终 system。
6. `system_prompt`：从最终 system prompt 中切掉 OpenUI、LTM、技能块后，再对剩余文本做 `estimateText`；
   三块分别独立统计，不重复计数。
7. `system_tool_schemas` / `mcp_tool_schemas`：`TokenCounter` 增加逐工具估算结果（name + description + schema），按 local / MCP 分别汇总。
8. `tool_prompt`：当前为 0，不进入 payload。
9. `estimatedTotal = sum(breakdown.tokens)`。

约束：

- OpenUI、LTM、技能索引各只算一次，避免 `system_prompt` 与它们重复。
- 每条 breakdown 同时带 `chars`，用于测试“最终字符数对得上”。
- confidence：system/tools/messages 用 `medium`，工具 schema 用 `low`，与 zCode 对齐。

### 4.3 主调用过滤

账本查询 `queryUsageSummariesByRunIds` 现在取每个 run 的 `MAX(id)`，可能取到标题生成、压缩摘要或工具内部调用。

改成：

```sql
WHERE deleted = 0
  AND run_id IN (...)
  AND call_kind NOT LIKE 'internal%'
GROUP BY run_id
```

保留 `ask` 和 `askTool`：`ask` 用于最终答复恢复，仍是主上下文请求。

如果某个 run 没有主调用行，则退回该 run 的最新行，保证老数据仍能显示顶部总量。

### 4.4 契约扩展

`ContextUsagePayload` 增加：

```java
private List<ContextUsageBreakdownItem> breakdown;
private Integer estimatedTotal;   // 若已有则复用
private String method;            // estimated | measured
private String confidence;        // low | medium
private String tokenizer;         // zcode.estimateTokens.v1
```

保留现有 `sys` / `tools` / `history` / `files` 作为旧字段：

- 新前端优先读 `breakdown`。
- 老前端或没有 breakdown 的数据继续读旧字段。
- 旧字段不再参与“未分类”的计算。

`ConversationSessionState.ContextUsage` 同步增加 `breakdown`、`method`、`confidence`、`tokenizer`；`fromPayload` 解析同样的键。

### 4.5 持久化

新增迁移 `db/migrations/20261213_llm_context_breakdown.sql`：

```sql
ALTER TABLE ai_agent_llm_invocation
    ADD COLUMN context_breakdown_json JSON NULL
    COMMENT '上下文分项估算（JSON 数组）' AFTER est_tool_tokens;
```

写入链：

1. `LlmPromptObservability.logRequest` 构建 breakdown，存入 `ObservationBundle`。
2. `LlmInvocationLedger.create` 把 `ObservationBundle.breakdown` 序列化进 `LlmInvocationStartRecord.contextBreakdownJson`（调用开始时就已确定输入分项，不需要等 finish）。
3. `AgentExecutionRecorderImpl` 写入 `context_breakdown_json`。
4. `LlmUsageSummary` 增加 `contextBreakdownJson`、`cachedPromptTokens`。
5. `queryUsageSummariesByRunIds` 一并查询。

读取链：

1. `ExecutionLedgerQueryServiceImpl.queryRunContextUsage` 反序列化 breakdown。
2. `ContextUsagePayload.used` 按 `promptTokens + completionTokens` 回填，并带上 breakdown。
3. `ConversationHistoryReplayService` 的冷回放把它放进 `ConversationRunReplay.contextUsage`。
4. `SessionProjectionService.contextUsageFromReplay` 原样带进 `ConversationSessionState.contextUsage`。

历史查询里的公式必须与实时帧一致：

```java
int completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
int used = promptTokens != null ? promptTokens + completion : estimated;
```

`completionTokens` 为 `0` 或 `null` 时，`used` 自然退化成 `promptTokens`，不需要额外分支。

### 4.6 实时链路

`LlmPromptObservability.logRequest` 发出的 estimate 帧带 breakdown。

`LlmPromptObservability.logResponse` 发出的 measured 帧复用同一份 breakdown，只覆盖 `used/promptTokens/completionTokens/source`：

- 分项仍是估算值，不假装是 provider 反推。
- 顶部是实测值：`used = promptTokens + completionTokens`。
- `completionTokens` 为空时按 0 处理，仍然保留 `promptTokens` 原值。
- `ContextUsagePayload.fromEstimate` 不再清空 breakdown。

## 5. 前端设计

### 5.1 保持不动的部分

- `ContextMeter.tsx` 的 DOM 结构：`ctx-head` / `ctx-figure` / `ctx-bar` / `ctx-chips` / `ctx-act`。
- `ContextMeter.css` 的尺寸、圆角、动画、颜色变量、弹层宽度。
- `Roll` 数字滚动、`hot` 高亮、`compact` 按钮行为。
- `ChatView/index.tsx` 的 `contextUsage` 数据入口。

### 5.2 只改这四件事

1. **顶部数字改读 `used`**
   - `measured = usage.used || (promptTokens || 0) + (completionTokens || 0) || estimatedSum`。
   - 不再优先用 `promptTokens` 覆盖 `used`。
   - 顶部大数字仍然是 `used / max`。

2. **分项值改成百分比**
   - chip 文本：`对话 60.2%`，不再显示 `30.1K`。
   - 分摊规则：按 `chars / totalChars` 把输入分项估算值分摊到实测 `promptTokens`。
   - 百分比分母：归一化后的 `used`（`promptTokens + completionTokens`），输入分项加 `reply` 合计 100%。
   - 分项 token 放进 tooltip；小于 1000 显示整数，非零但小于 0.1% 显示 `<0.1%`。

3. **增加分类 chip**
   - 新增：`智能界面`、`长期记忆`、`技能`、`系统工具`、`MCP 工具`、`环境`、`最终回复`。
   - `system_prompt` 的 chip 显示为 `系统提示词`。
   - `智能界面` = `openui_protocol`；`长期记忆` = `long_term_memory`。
   - `环境` = `meta_user_context`，不是差额。
   - `tool_prompt` 为 0 时不渲染。
   - chip 仍按现有 `ctx-chip` 样式换行排列。

4. **token 数放进 tooltip**
   - 每个 chip 加 `title={`${kind.name} ${formatTokens(kind.tokens)}`}`。
   - 分项 token 先按 chars 比例分摊到实测 `promptTokens`；百分比按分项 token 占 `used` 计算，tooltip 显示分摊后的 token。
   - 不新增可见行，不改变弹层高度以外的视觉语言。

### 5.3 颜色映射

保持现有 4 个视觉 kind 不变：

- `chat` → `--k-chat`
- `sys` → `--k-sys`
- `tools` → `--k-tools`
- `other` → `--k-other`

新增 5 个派生色，全部用 `color-mix` 从现有语义色生成：

- `openui` → 基于 `--k-chat` 的浅一档
- `ltm` → 基于 `--k-sys` 的浅一档
- `skills` → 基于 `--k-chat` 的浅一档
- `systemTools` → 基于 `--k-tools` 的浅一档
- `mcpTools` → 基于 `--k-tools` 的深一档
- `reply` → 复用 `--k-other`，同时出现在进度条和 chip，百分比按 `used` 计算

只加 CSS 变量和 `data-kind` 选择器，不改布局。

### 5.4 删除的逻辑

删除 `unattributed` 计算和“未分类” chip：

```ts
// 删除
const unattributed = Math.max(0, measured - estimatedSum);
```

`roomTokens` 改成：

```ts
const replyTokens = clampTokens(usage?.completionTokens);
const roomTokens = Math.max(0, max - visibleTokens - replyTokens);
```

没有 completion 时 `replyTokens = 0`，退化成原来的 `max - sum(kind.tokens)`。

### 5.5 类型与归一化

`ui/src/conversation/protocol/rows.ts`：

- `ConversationContextUsage` 增加 `breakdown?: ConversationContextUsageBreakdownItem[]`。
- `normalizeContextUsage` 解析 `source/chars/tokens/confidence/tokenizer`。
- `used` 仍是后端权威值；`promptTokens` / `completionTokens` 只做 tooltip 和兼容兜底。
- 没有 breakdown 时返回空数组，不生成“未分类”。

## 6. 兼容与降级

| 场景 | 行为 |
|---|---|
| 新会话实时帧 | 顶部 measured + breakdown |
| 刷新/冷回放 | 账本 `context_breakdown_json` 恢复 |
| completion 为空 | 顶部 `used = promptTokens`，不生成 `reply` 段 |
| 老会话无 breakdown | 只显示顶部总量；不显示分项 |
| 老前端收到新字段 | 忽略未知字段，继续用 `sys/tools/history`；若仍优先 `promptTokens`，只显示旧口径，不报错 |
| 某个 run 没有主调用 | 退回最新调用行，仅顶部可用 |

## 7. 实施阶段

### Phase 0：契约与估算器

改动：

- 新增 `ContextUsageEstimator`
- 新增 `ContextUsageBreakdownItem`
- `ContextUsagePayload` / `ConversationSessionState.ContextUsage` 加字段
- `TokenCounter` 增加逐工具估算结果（不改变现有汇总值）

验证：

- 中文/英文/混合文本估算单测
- breakdown 字段序列化/反序列化单测

### Phase 1：breakdown 构建与实时帧

改动：

- breakdown 从最终 system 的 OpenUI / LTM / `<available_skills>` 标记切出三块
- `LlmPromptObservability` 构建 breakdown，estimate/measured 两帧都携带
- measured 帧的 `used = promptTokens + completionTokens`

验证：

- `ContextUsageEstimatorTest`：estimate 帧、measured 帧都有同一份 breakdown
- `ContextUsageEstimatorTest`：measured 帧 `used = prompt + completion`
- `SessionProjectionTest`：`snapshot()` / `syncState()` 不丢 breakdown

### Phase 2：账本持久化与冷回放

改动：

- 新增 `context_breakdown_json` 迁移和 schema
- `LlmInvocationStartRecord` / `LlmInvocation` / `AgentExecutionRecorderImpl` / `ContextUsageBreakdownCodec`
- `LlmUsageSummary` + `queryUsageSummariesByRunIds`
- `queryRunContextUsage` 反序列化，并按 `promptTokens + completionTokens` 回填 `used`

验证：

- mapper 集成测试：写入后能读回同一份 JSON
- `ExecutionLedgerQueryServiceTest`：`internal*` 调用不覆盖主调用 usage；现有 fixture `prompt=13100`、`completion=700` 的断言要改成 `used=13800`
- 真实接口：刷新前后 `contextUsage.breakdown` 一致

### Phase 3：前端 ContextMeter

改动：

- `ContextMeter.tsx`：优先读 `used`、百分比 + 新分类 + title tooltip、进度条 `reply` 段
- `ContextMeter.css`：新增 3 个派生色，不改布局
- `rows.ts`：类型与归一化

验证：

- 顶部优先使用 `used`，不会被 `promptTokens` 覆盖
- `reply` 段只画进度条，不进入 chip 百分比
- 分项百分比按 `chars` 合计 100%，tooltip 显示估算 `tokens`
- 不再出现“未分类”
- 老 payload 无 breakdown 时只显示顶部
- 桌面/移动截图对比，确认视觉语言未变

### Phase 4：文档与回归

改动：

- `docs/reference/context-usage-contract.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/reference/database-schema.md`
- `docs/reference/test-suite-map.md`

验证：

- `scripts/check-docs.ps1`：failures / broken links / broken anchors 为 0
- `npx tsc --noEmit`
- 相关 vitest / JUnit

## 8. 测试计划

### 后端

- `ContextUsageEstimatorTest`：中文加权、OpenUI/LTM/技能/meta/messages 切分、`used = prompt + completion`
- `ContextUsageEstimatorTest`：estimate/measured 帧 breakdown 一致；measured 的 `used = prompt + completion`
- `LlmInvocationLedgerTest`：`context_breakdown_json` 往返
- `ExecutionLedgerQueryServiceTest`：`internal*` 过滤、主调用回退、`used = prompt + completion`
- `SessionProjectionTest`：breakdown 在 snapshot/sync 中保留
- `ConversationLiveProjectorTest`：`context_usage` 帧进入 state 且不生成 notice 行

### 前端

- `contextMeterModel.test.ts`：顶部优先 `used`、字符百分比、无“未分类”、`reply` 段不重复计数
- `useConversationStream.test.ts`：实测帧透传 completion / breakdown
- `rows.test.ts`：breakdown 归一化与缺失降级
- `conversationProjectionStore.test.ts`：state.contextUsage 更新

### 真实 E2E

1. 新会话发一轮，确认顶部 `used = prompt + completion`，分项为百分比且合计 100%。
2. 刷新页面，确认顶部、分项、`reply` 段都不变。
3. 长会话/压缩后，确认 breakdown 跟着最新主调用变化。
4. 运行中切到侧边 Agent 再切回，确认不会显示 sidecar 的小 usage。

## 9. 文档同步

| 文档 | 更新内容 |
|---|---|
| `docs/reference/context-usage-contract.md` | 新契约、`used = prompt + completion`、9 类来源（含智能界面/长期记忆）、展示估算器、主调用过滤 |
| `docs/architecture/timeline-render-contract.md` | `state.contextUsage.breakdown` 字段、`used = prompt + completion` 与快照规则 |
| `docs/reference/database-schema.md` | `context_breakdown_json` 字段与迁移 |
| `docs/reference/test-suite-map.md` | 新增测试保护关系 |
| `docs/architecture/known-drift.md` | 如旧文档仍描述“未分类”或 `used=promptTokens`，登记并删除 |

## 10. 风险与回滚

| 风险 | 处理 |
|---|---|
| 技能索引块识别不准，`system_prompt` 与 `skills` 重复 | `PromptBundle.skillIndexBlock` 只记录实际追加的字符串；测试断言总字符数 |
| 老数据没有 breakdown | 只显示顶部总量，不生成假分类 |
| 估算器与预算口径分叉 | 展示估算器独立命名，禁止被 `TokenCounter` 调用 |
| 账本 JSON 写入失败 | breakdown 为空，顶部 measured 仍可用；不阻塞主流程 |
| 前端 chip 变多导致弹层变高 | 只影响内容高度，不改宽度/圆角/动效；截图对比确认 |
| 前端把 `used` 又加一次 completion | `used` 是后端权威值，前端只做 fallback，不重复相加 |
| completion 进入 breakdown 导致重复计数 | completion 只进顶部和 `reply` 项，不进入输入 breakdown |
| 把 cachedPromptTokens 再加到 promptTokens | `promptTokens` 已含 cached，禁止重复相加 |

回滚：

- 前端可单独回滚 `ContextMeter`，后端字段是新增，不影响旧 UI。
- 迁移只加可空列，回滚代码后旧代码忽略该列。

## 11. 明确不做

- 不改变压缩阈值、历史预算、工具 observation 预算。
- 不把 completion 放进输入 breakdown 来源，避免消息、工具、系统提示词重复计数。
- 不新增缓存命中率 UI（账本已有数据，后续单独做）。
- 不把 breakdown 用于 compaction 决策。
- 不引入真实 tokenizer（`tiktoken` / provider count API）；本轮先用 zCode 同款字符估算。

## 12. 验收记录（2026-12-13）

真实环境：后端 `:8100` 重启加载新代码，前端 `:3000`，MySQL `ai-agent-station`。

| 场景 | 结果 |
|---|---|
| 新会话实测帧 | run 4030：`promptTokens=19240`、`completionTokens=20`，顶部 `used=19260`（19.3K） |
| System Prompt 拆分 | run 4031：system 2,427 + 智能界面 11,076 + 长期记忆 5,027 + 技能 2,974 = 21,504 字符，总数与拆分前一致 |
| 拆分 token | 系统 1,254 + 智能界面 3,699 + 长期记忆 2,267 + 技能 1,059 = 8,279，约等于原 system 8,278 |
| breakdown 持久化 | `context_breakdown_json` 含 system_prompt / openui_protocol / long_term_memory / meta_user_context / skills / messages / system_tool_schemas |
| 分项百分比 | 归一化后：系统提示词 7.5%、智能界面 22.1%、长期记忆 13.5%、环境 0.1%、技能 6.3%、系统工具 50.4%、最终回复 <0.1% |
| chip tooltip | `系统提示词 1.5K`、`智能界面 4.4K`、`长期记忆 2.7K`、`环境 23`、`技能 1.3K`、`系统工具 10.0K`、`最终回复 3` |
| 刷新/冷回放 | 刷新后顶部 19.9K、分项百分比与 tooltip 完全一致 |
| 老会话降级 | run 4029（`promptTokens=50046`、`completionTokens=456`）显示 50.5K；chip 数为 0，无“未分类” |
| 文档守卫 | `scripts/check-docs.ps1`：failures 0、broken links 0、broken code anchors 0 |
