---
title: 缓存友好型上下文压缩改造计划
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: Cute-agent / SessionContextCompaction / prompt cache prefix
supersedes:
superseded_by:
---

# 缓存友好型上下文压缩改造计划

> 2026-12-22 王确认免验收，直接归档。

## 1. 结论

本次改造只解决一件事：

> 压缩请求不再另起一套压缩专用 system prompt，而是复用主 Agent 当前的
> `model + system prompt + tools + history` 前缀，把压缩指令追加到 history 末尾。

这和“把主 Agent 的 system prompt 改掉”是两件事。主 Agent 的 system prompt
本身不改；改变的是压缩器这次请求的组装方式。

目标链路：

```text
主 Agent 当前请求前缀
  system + tools + 已经积累的 history
        │
        ├─ 正常主模型调用：最后追加本轮用户 query
        │
        └─ 触发压缩：最后追加压缩指令
                     │
                     └─ 压缩器读取同一前缀，生成 checkpoint
```

压缩完成后，主 Agent 下一轮仍然会用“摘要 + 保留消息”替换旧 history，所以
压缩完成点之后的缓存会重新建立；这是预期行为，不是本次改造要消除的问题。

## 2. 当前实现与根因

### 2.1 当前主链路

主 Agent 在每次主模型调用前做 mid-run 压缩检查，见
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java:996`。

它已经把主 Agent 的 system prompt 和工具集合传给压缩服务，见
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java:1005`。

但当前 `fullCompact` 没有使用这两个值来组装压缩请求：

- 它先按 head / middle / tail 切分历史；
- 它用 `CompactionPrompt.getCompactPrompt()` 生成压缩专用 system prompt；
- 它把 middle 序列化成一个用户消息；
- 它用 `summaryModelName` 重新创建 `LLM`，见
  `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java:393`、
  `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java:419`、
  `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java:447`、
  `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java:460`。

### 2.2 为什么当前无法复用主请求缓存

Prompt cache 是按请求前缀匹配的，至少受以下因素影响：

- 模型；
- system prompt；
- tools schema 及其顺序；
- history 的逐字内容；
- 请求中消息的顺序和最后追加位置。

当前压缩请求的 system prompt 从第一段就和主请求不同，所以压缩器这次调用
无法命中主请求的完整前缀。即使后面传入了相同的 history，前缀已经不同，
缓存也不能按主请求整段复用。

这不是说主 Agent 的 system prompt 被改了；主 Agent 的 system prompt 没变，
只是压缩器这次调用使用了另一套 system prompt。

### 2.3 不能只做“把 system prompt 塞进去”

如果仍然保留当前“middle 序列化 + 压缩专用 system”的结构，只是把主 system
替换进去，还是不能满足目标：

- middle 被改写成了新的用户消息，history 前缀已经不是原 history；
- 压缩模型如果仍使用 `summaryModelName`，模型不同也不会共享缓存；
- tools 如果没有原样传入，tools 前缀也会不同。

因此必须新增一条真正的 cache-aligned 请求路径，而不是在现有序列化逻辑上
做局部替换。

## 3. 目标与非目标

### 3.1 目标

- 正常压缩请求使用主 Agent 当前模型。
- 正常压缩请求使用主 Agent 当前 system prompt，不替换为压缩专用 system。
- 正常压缩请求使用主 Agent 当前 tools，保持 schema 和顺序一致。
- 正常压缩请求的 history 从主 Agent 当前 history 复制，不先序列化、不改写。
- 压缩指令只追加在 history 末尾。
- 压缩调用使用 `ToolChoice.NONE`，只要求模型返回文本 checkpoint。
- 压缩调用在账本中标记为内部压缩，不伪装成普通主模型工具调用。
- 没有父请求上下文、或者压缩请求本身超长时，保留现有 fallback，不阻断主链路。
- 保留现有 checkpoint 校验、literal identifier 保护、head/tail 保留、审计和
  工作记忆持久化能力。

### 3.2 非目标

- 不承诺压缩后的下一轮主请求继续完整命中旧缓存。
- 不改变压缩完成后的“摘要 + 保留消息”语义。
- 不重写压缩算法、Evaluator 或 CompactBench。
- 不改变 Execution Ledger 的事实来源。
- 不把压缩结果写回 system prompt。
- 不为了保证缓存而跳过 checkpoint 校验或工具配对保护。
- 不修改当前工作区中与本计划无关的未提交改动。

## 4. 方案设计

### 4.1 父上下文增加模型字段

当前 `LtmFlushParity` 已包含父 system prompt 和父 tools，见
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextCompactionService.java:23`。

增加一个父模型字段：

```java
record LtmFlushParity(
        String parentModel,
        String parentSystemPrompt,
        ToolCollection parentTools,
        LtmOwner owner
) {
    public static LtmFlushParity of(
            String model,
            String system,
            ToolCollection tools,
            LtmOwner owner) {
        return new LtmFlushParity(model, system, tools, owner);
    }
}
```

保留旧的三参数 `of(...)` 重载，默认 `parentModel = null`，避免测试和旧调用点
一次性全部修改。

`BaseAgent` 传入当前 `llm` 的模型引用：

```java
LtmFlushParity.of(
        llm == null ? null : llm.getModelReference(),
        getSystemPrompt(),
        availableTools,
        context.getLtmOwner());
```

这里必须使用主 Agent 实际请求所用的模型引用，而不是
`summaryModelName`。否则模型不同，缓存天然不能复用。

### 4.2 新增缓存对齐的压缩指令

在 `CompactionPrompt` 增加一个明确的“追加到 history 末尾”的指令构造函数，
例如：

```java
public static String getCacheAlignedInstruction(
        int summaryCharBudget,
        boolean hasPreviousCheckpoint)
```

要求：

- 仍然包含 `NO_TOOLS` 约束；
- 仍然要求 `## Goal`、`## Constraints & Preferences`、`## Active State`；
- 仍然要求保留具体标识符、文件、命令和未完成动作；
- 如果有旧 checkpoint，说明“历史中已经存在旧 checkpoint，请基于完整对话更新”；
- 不再把压缩指令放进 system prompt；
- 不再要求调用方把 middle 序列化成单独文本。

第一次压缩使用普通 checkpoint 指令；已有旧 checkpoint 时使用更新语义。
旧 checkpoint 已经作为 history 的一部分存在，不再重复拼接一份完整摘要。

### 4.3 新增 cache-aligned 的 fullCompact 路径

`SessionContextCompactionServiceImpl` 增加一个独立方法，例如：

```java
private List<Message> fullCompactCacheAligned(
        String sessionId,
        String requestId,
        List<Message> messages,
        CompactionBudget budget,
        LtmFlushParity parity,
        CompactionWindow window) throws Exception
```

请求组装规则：

```java
List<Message> input = new ArrayList<>(messages);
input.add(Message.userMessage(instruction, null));

Message system = Message.systemMessage(parity.parentSystemPrompt(), null);
LLM llm = new LLM(parity.parentModel(), "", runtimeDependencies());

LLM.ToolCallResponse response = llm.askTool(
        context,
        input,
        system,
        parity.parentTools(),
        ToolChoice.NONE,
        budget.getTemperature(),
        false,
        false,
        budget.getSummarizerTimeoutSeconds())
        .get(...);
```

必须满足：

- 不调用 `serializeMiddleForSummarizer`；
- 不把 `CompactionPrompt` 作为 system；
- 不复制、截断或重排原始 history；
- 不在 history 中间插入压缩提示；
- 不改变主 Agent 的 system prompt；
- 最后一条消息只能是本次追加的压缩指令。

### 4.4 输出与收口

压缩器返回后继续沿用现有质量保护：

1. 从 `ToolCallResponse.getContent()` 读取文本；
2. 如果返回了意外 tool calls，按压缩格式失败处理，不执行工具；
3. 调用 `formatAndValidateCompactSummary`；
4. 调用 `preserveLiteralIdentifiers`；
5. 调用 `groundHistoricalTaskSnapshot`；
6. 调用 `wrapSummaryForReinject`；
7. 用现有 `buildPostCompactMessages(head, reinject, role, tail)` 组装；
8. 继续现有审计、working memory 持久化和 post-compact reminder。

摘要失败时：

- 格式错误按现有 `FORMAT CORRECTION` 重试；
- prompt too long 时先按 tool-safe 边界丢弃最旧段重试；
- 仍失败则进入现有 `localFallback` 或 `drop-oldest` 兜底；
- 不能为了保持缓存而让主请求无限重试。

### 4.5 旧模型/旧摘要路径只做 fallback

以下场景继续使用现有 serialized middle 路径：

- `LtmFlushParity` 为空；
- 父 system prompt 为空；
- 父模型为空且无法安全解析；
- 调用方不是 `BaseAgent` mid-run，无法提供完整父上下文；
- cache-aligned 请求因上下文超限无法恢复。

这样可以把行为变化限制在主 Agent mid-run 的真实压缩链路，不需要同时改写
测试、Eval CLI 和直接调用 `applyIfNeeded` 的旧路径。

### 4.6 LLM 调用账本需要区分内部压缩

当前 `LLM.askTool` 把调用类型硬编码为 `CALL_KIND_ASK_TOOL`，见
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java:362`。

缓存对齐路径必须使用内部压缩调用类型，否则：

- 账本会把压缩调用记成普通主模型工具调用；
- 回放、统计和 prompt cache 观测会混入主执行轮次；
- 无法从账本区分“主对话”和“压缩器”。

建议给 `askTool` / `askToolOnCurrentModel` 增加可选的 `callKind` 参数，
现有调用保持 `CALL_KIND_ASK_TOOL`，压缩调用传
`CALL_KIND_INTERNAL_COMPACT`。

### 4.7 为什么优先使用 `askTool` 而不是 `ask`

主 Agent 的主模型请求走工具调用协议。如果压缩请求改用纯文本 `ask`，
会丢掉 tools 前缀，无法复用主请求缓存。

因此正常 cache-aligned 路径应使用与主请求相同的 `askTool` 形状；
`ToolChoice.NONE` 只限制模型不要调用工具，不改变 tools schema 前缀。

如果父 tools 为空，可以继续使用相同的空工具集合；不要在路径中途切换成
另一种协议。

## 5. 修改文件清单

| 层 | 文件 | 修改 |
| --- | --- | --- |
| Domain 契约 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextCompactionService.java` | `LtmFlushParity` 增加 `parentModel`，保留兼容重载 |
| Agent 运行时 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java` | 传入当前 `llm.getModelReference()` |
| 压缩提示 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java` | 增加追加式压缩指令，不新增 system prompt 用法 |
| LLM 门面 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java` | `askTool` 支持内部压缩 `callKind` |
| 压缩实现 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java` | 增加 cache-aligned 路径，旧路径保留为 fallback |
| 配置 | `Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CompactionProperties.java` | 可选：增加 `reuseParentPrompt` 开关，默认 `true` |
| 测试 | `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextCompactionOutcomeTest.java` | 增加父前缀复用、fallback 和超长重试测试 |
| 测试 | `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkingMemoryCompactorTest.java` | 验证 head/tail、tool pair 和摘要校验不受影响 |
| 测试 | `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/StableSystemPromptTest.java` | 验证主 system prompt 仍稳定 |
| 测试 | `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionLtmInputTest.java` | 验证 LTM input 与父上下文互不污染 |

## 6. 测试计划

### 6.1 纯请求组装测试

新增测试，断言 cache-aligned 请求：

- system 等于父 system；
- model 等于父 model；
- tools 与父 tools 相同且顺序不变；
- `messages[0..n-1]` 与原始 history 逐条相同；
- 最后一条是压缩指令；
- 没有使用 `CompactionPrompt` 作为 system；
- 没有调用 middle 序列化。

### 6.2 上下文超限测试

模拟第一次请求返回 prompt too long：

- 只按 tool-safe 边界删除最旧段；
- 不拆开 assistant tool_call / tool_result；
- 重试请求仍然保留父 system、tools 和模型；
- 达到重试上限后进入现有 fallback，不无限循环。

### 6.3 输出质量测试

确认新增路径仍然：

- 校验 `## Goal`、`## Constraints & Preferences`、`## Active State`；
- 保留用户给出的 literal identifier；
- 保留最近 tail；
- 不产生孤立 tool result；
- 审计事件记录策略、前后 token、before/after 消息数量和错误信息。

### 6.4 回归测试

至少执行：

```powershell
mvn -pl Cute-agent-app -am test -DskipTests=false `
  -Dtest=SessionContextCompactionOutcomeTest,WorkingMemoryCompactorTest,StableSystemPromptTest,SessionContextCompactionLtmInputTest
```

如果 `-am` 会触发上游模块测试范围过大，则拆成：

```powershell
mvn -pl Cute-agent-app test -DskipTests=false `
  -Dtest=SessionContextCompactionOutcomeTest,WorkingMemoryCompactorTest,StableSystemPromptTest
mvn -pl Cute-agent-infrastructure test -DskipTests=false `
  -Dtest=SessionContextCompactionLtmInputTest
```

## 7. 可观测性与验收

### 7.1 日志

压缩日志增加：

- `compactionRequestMode=parent-prefix|serialized-middle`
- `model`
- `systemFingerprint`
- `toolSchemaFingerprint`
- `promptTokens`
- `cachedPromptTokens`
- `cacheHitRatio`
- `beforeMessages` / `afterMessages`

现有 `[PROMPT-CACHE-RISK]` 和 `[PROMPT-CACHE-MISS?]` 继续保留。

### 7.2 成功标准

- 正常 mid-run 压缩请求使用父 model/system/tools/history 前缀；
- 压缩器这次调用可以观测到非零 `cachedPromptTokens`，且不出现
  `systemChanged` / `toolsChanged`；
- 压缩完成后主请求仍然只从替换点开始重建缓存；
- 压缩质量指标不下降；
- 所有定向测试通过；
- 没有新增对 Execution Ledger 或 working memory 事实源的旁路。

缓存命中率不设固定百分比门槛，因为是否命中取决于供应商、模型、缓存 TTL 和
请求时间间隔。验收以“同一前缀的请求形状”和实际 usage 日志为准。

## 8. 风险与取舍

| 风险 | 影响 | 处理 |
| --- | --- | --- |
| 压缩请求变成完整 history | 缓存冷启动时输入 token 增加 | 用缓存命中抵消；保留 fallback 和配置开关 |
| 摘要模型与主模型不同 | 无法共享缓存 | cache-aligned 路径强制使用父模型 |
| 工具 schema 顺序漂移 | 缓存 miss | 继续使用现有 tools 排序/规范化，并校验 fingerprint |
| system prompt 动态变化 | 缓存 miss | 保留 `buildStableSystemPrompt`；日志记录 fingerprint |
| `ToolChoice.NONE` 未被供应商支持 | 可能返回 tool call | 把 tool call 当作格式失败，重试或 fallback |
| 完整 history 超上下文 | 压缩调用失败 | tool-safe 删最旧段重试，最终 fallback |
| 当前工作区已有大量未提交改动 | 误覆盖风险 | 修改前记录目标文件 diff，不 reset/stash，不碰无关文件 |

## 9. 实施顺序

1. 先加 `LtmFlushParity.parentModel` 和兼容重载，保证编译。
2. `BaseAgent` 传入当前模型，暂无行为变化。
3. 新增 `CompactionPrompt` 追加式指令和纯请求组装方法。
4. 新增 `fullCompactCacheAligned`，先不接入主路径，补纯单测。
5. 给 `LLM.askTool` 增加 `callKind` 重载，补内部压缩账本测试。
6. 在 `fullCompact` 中按“有父上下文则 cache-aligned，否则 legacy”接入。
7. 增加超长重试和 fallback 测试。
8. 跑定向测试，检查日志中的接口和缓存指纹。
9. 如需灰度，增加 `reuseParentPrompt` 开关；默认开启，可一键回退旧路径。

每一步都必须保持可编译、可回退；不要把 9 个步骤合成一个无法定位问题的大 patch。

## 10. 回滚方案

- 代码回退：将 `fullCompact` 的路由改回 serialized middle，不删除新增方法；
- 配置回退：`reuseParentPrompt=false` 时强制走旧路径；
- 数据回退：不涉及表结构变更，无需数据库回滚；
- 运行影响：旧路径仍保留，压缩审计和 working memory 投影契约不变。

## 11. 待确认问题

1. 是否允许压缩调用固定使用主模型，即使 `summaryModelName` 配置了更便宜的模型？
   这会提高压缩调用成本，但这是复用 cache 的必要条件。
2. 是否需要首版就增加 `reuseParentPrompt` 配置开关，还是先内部写死为开启？
3. 当前 provider 是否把 tools schema 计入 prefix cache？如果某些 provider 不计入，
   仍应保持同一请求形状，但收益会小一些。
4. 是否要同时改造 `applyIfNeeded` 的直接调用路径，还是只改主 Agent mid-run 路径？
   本文建议先只改 mid-run，避免 Eval CLI 和旧测试链路一起变形。

## 12. 最终判断

这不是“换一个压缩提示词”的改动，而是**压缩请求的请求形状改造**。

正确的根因修复是：

```text
主 Agent 已积累 history
  -> 复制同一份 history
  -> 末尾追加压缩指令
  -> 使用同一个 model / system / tools
  -> 压缩器返回 checkpoint
  -> 用 checkpoint 替换 history 的压缩区间
```

只改压缩专用 prompt、只把 middle 放进新 system，或者只换一个摘要模型，
都不能达到 Codex 那种“压缩调用本身复用旧前缀”的效果。

## 13. 实施记录（2026-11-29）

### 13.1 已落地改动

| 文件 | 改动 |
| --- | --- |
| `SessionContextCompactionService.java` | `LtmFlushParity` 增加 `parentModel`；保留三参数兼容重载（`parentModel=null`） |
| `BaseAgent.java` | mid-run 压缩传入 `llm.getModelReference()` |
| `CompactionPrompt.java` | 新增 `getCacheAlignedInstruction(summaryCharBudget, hasPreviousCheckpoint)` |
| `LLM.java` | `askTool` 增加带 `callKind` 的重载；旧 8/9 参重载行为不变 |
| `SessionContextCompactionServiceImpl.java` | `fullCompact` 路由：有父 model+system 走 `parent-prefix`，否则走 `serialized-middle`；新增 `buildCacheAlignedRequest` 纯组装方法；压缩日志增加 mode/model/toolCount/cacheHitRatio |
| `SessionContextCompactionCacheAlignedTest.java` | 新增纯请求组装、指令契约、路由判据测试（5 个用例） |

### 13.2 关键行为

- 压缩请求的 history 是当前 `messages` 的逐条复制，最后只追加一条 user 压缩指令。
- 压缩请求使用父 `model + system + tools`，`ToolChoice.NONE`，账本类型
  `CALL_KIND_INTERNAL_COMPACT`。
- 压缩请求超长时，按 tool-safe 边界丢弃最旧 history 重试，最多 3 次；
  仍无法收缩则回退 `serialized-middle`，不影响主链路。
- 压缩完成后的“摘要 + head/tail”语义、格式校验、literal identifier 保护、
  working memory 持久化与审计全部复用原逻辑。
- 首版未增加 `reuseParentPrompt` 配置开关：只有父 model 和 system 都存在时才启用
  缓存对齐；其余情况自动回退，回退成本为 0。

### 13.3 验证结果

- `mvn -o -pl Cute-agent-app -am -DskipTests compile`：通过。
- 新增测试 + 既有压缩测试共 8 个用例：通过。
- `SessionContextCompactionOutcomeTest` 22 个用例中 21 个通过；失败项
  `checkpointNormalizesRealModelHeadingVariants` 是既有 ANSI 转义清洗问题，
  与本次改动无关（`CompactionPrompt` 的解析逻辑未修改）。
- `Cute-agent-infrastructure` 测试编译当前被工作区既有未提交改动阻塞：
  `ExecutionLedgerReconcileRepositoryTest` 构造参数不匹配、
  `SessionWorkingMemoryProviderStateIsolationTest` 未实现
  `queryOrphanedRunningLlmInvocations`。因此新测试改用独立 classpath 编译运行验证。

### 13.4 阈值比例调整（2026-11-29）

- `threshold-percent` 统一为 `0.40`：1M 窗口在 400k 触发压缩。
- 取消小窗口 `0.75` 抬升和 `64k` 地板，所有模型使用同一比例。
- 窗口解析改为优先 `parentModel`（主模型），没有再回退摘要模型，
  避免主模型 1M、摘要模型 128k 时提前触发。
- 相关测试同步更新：`WorkingMemoryCompactorTest`、`EvalCompactionCliTest`。
