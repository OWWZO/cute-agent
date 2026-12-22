---
title: LLM 缓存写入 Token 落库计划
status: implemented
owner: wwz
created: 2026-11-25
last_reviewed: 2026-11-25
scope: Cute-agent / LLM usage / cache_write_tokens
supersedes:
superseded_by:
---

# LLM 缓存写入 Token 落库计划

> 2026-12-22 王确认免验收，直接归档。

## 0. 结论

本次只做一件事：把供应商返回的 `cache_write_tokens` 从协议适配层一路带到 LLM 调用账本，并落库保存。

明确边界：

- 只保存每次 LLM 调用的缓存写入总量，不拆分到具体缓存组。
- `null` 表示上游没有上报，`0` 表示上游明确上报为 0，两者不能合并。
- 不把 `cache_write_tokens` 加进 `prompt_tokens` / `total_tokens`，避免和供应商的 prompt 总量重复计算。
- 不改变当前“只取第一个候选”的行为；`choices[1..]` 仍不进入业务链路。
- 本次不涉及前端对话展示；字段先保证可查询、可导出、可用于成本核算。

## 1. 背景

当前 LLM usage 已经保存了：

- `prompt_tokens`
- `completion_tokens`
- `total_tokens`
- `cached_prompt_tokens`
- `prompt_text_tokens`
- `prompt_audio_tokens`
- `prompt_image_tokens`
- `completion_text_tokens`
- `completion_audio_tokens`
- `reasoning_tokens`

但 Responses 协议会返回：

```json
{
  "usage": {
    "input_tokens_details": {
      "cached_tokens": 0,
      "cache_write_tokens": 0
    }
  }
}
```

其中 `cache_write_tokens` 当前没有进入 `LlmUsageSnapshot`，也没有对应数据库列，成本核算会漏掉缓存写入部分。

Chat Completions 官方字段通常不包含缓存写入；部分兼容网关可能返回 `cache_write_tokens` 或 `cache_creation_input_tokens`。能拿到就记录，拿不到保持 `null`。

## 2. 现状链路

```text
Spring AI Usage
  -> SpringAiResponseMapper.toUsage
  -> LlmUsage
  -> LlmUsageSnapshot
  -> LLM.ToolCallResponse
  -> LlmInvocationLedger.write
  -> ai_agent_llm_invocation
  -> LlmInvocationView / TaskReviewTraceExportService
```

本次在每一层补一个字段，不改变现有字段和汇总逻辑。

## 3. 设计决策

### 3.1 字段命名

| 层 | 名称 |
| --- | --- |
| Java | `cacheWritePromptTokens` |
| MySQL | `cache_write_prompt_tokens` |
| 上游 Responses | `input_tokens_details.cache_write_tokens` |
| 上游兼容别名 | `prompt_tokens_details.cache_write_tokens`、`cache_creation_input_tokens` |

使用 `cache_write_prompt_tokens` 是为了和现有 `cached_prompt_tokens` 对齐，明确这是输入侧 token，不是输出侧缓存。

### 3.2 null 与 0

- 上游字段缺失：存 `null`。
- 上游明确返回 `0`：存 `0`。
- 不允许在解析、合并、落库时把 `0` 归一成 `null`。

### 3.3 不重复计入总量

`prompt_tokens` 已经包含输入侧的所有 token，`cache_write_tokens` 只是其中缓存写入部分的细分。

因此：

- `totalTokens` 不变。
- `promptTokens` 不变。
- `ContextTokenTracker` 的现有估算逻辑不变。
- 成本计算时单独使用 `cached_prompt_tokens` 和 `cache_write_prompt_tokens` 套不同单价。

### 3.4 只保存聚合值

上游返回的是单次调用的总量，不包含“每个缓存组写了多少”的明细。

本次只能保证：

- 每次 LLM 调用保存一个 `cache_write_prompt_tokens`。
- 如果上游返回 0，也必须保存 0。

不能保证：

- 按缓存组拆分。
- 还原每个缓存组的 key / 命中范围。

如果以后需要分组明细，需要供应商额外返回结构化数据，属于另一项能力。

### 3.5 两种协议的取值方式

| 协议 | 取值来源 | 说明 |
| --- | --- | --- |
| Responses | `input_tokens_details.cache_write_tokens` | Spring AI 已通过 `Usage.getCacheWriteInputTokens()` 暴露 |
| Chat Completions | `prompt_tokens_details.cache_write_tokens` 或兼容网关的 `cache_creation_input_tokens` | 官方通常没有；有就记录，没有就 `null` |

### 3.6 非目标：不改变 choices 只取第一个

当前 `SpringAiResponseMapper` 使用 `response.getResult()`，而 Spring AI 的 `getResult()` 返回 `generations.get(0)`。

这是有意的单答案约束：

- Agent 一次 LLM 调用只产出一个可执行动作：一段正文加一组工具调用。
- 多候选需要额外策略决定执行哪一个，不能把多个候选同时塞进同一条时间线，否则可能重复执行有副作用的工具。
- 默认请求没有设置 `n`，OpenAI 默认 `n=1`，正常情况下没有第二候选。
- 只有 `ext_params` 配置了 `n > 1`，或供应商自行返回多候选时，后续候选才会被完全忽略。

本次不扩展多候选能力。若以后需要“多候选 / 最佳答案”，应单独设计候选模型、选择策略和 UI，不在这条链路里顺手保留。

## 4. 修改清单

| 层 | 文件 | 修改 |
| --- | --- | --- |
| 协议适配 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper.java` | `toUsage` 读取 `Usage.getCacheWriteInputTokens()` |
| 领域模型 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmUsage.java` | 增加 `cacheWritePromptTokens` |
| 用量快照 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmUsageSnapshot.java` | 解析、合并、复制、判空、回填 |
| 运行时响应 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java` | `ToolCallResponse` 增加字段并写入 usage 快照 |
| 账本写入 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmInvocationLedger.java` | 完成记录带上新字段 |
| 账本实体 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/LlmInvocation.java` | 增加字段 |
| 完成记录 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/LlmInvocationFinishRecord.java` | 增加字段 |
| 记录实现 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java` | 映射新字段 |
| 查询视图 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/LlmInvocationView.java` | 增加字段 |
| 查询实现 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java` | 映射新字段 |
| 审阅导出 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewTraceExportService.java` | 导出 `cacheWritePromptTokens` |
| 日志观测 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java` | `[LLM-RESP]` 增加 `cacheWritePrompt=` |
| MyBatis | `Cute-agent-app/src/main/resources/mybatis/mapper/llm_invocation_ledger_mapper.xml` | resultMap、列清单、insert、update |
| 初始化快照 | `Cute-agent-app/src/main/resources/db/schema.sql` | 增加列 |
| 迁移脚本 | `Cute-agent-app/src/main/resources/db/migrations/20261125_llm_cache_write_tokens.sql` | 新增幂等迁移 |

### 4.1 用量模型

`LlmUsage` 增加：

```java
Integer cacheWritePromptTokens;
```

`LlmUsageSnapshot` 增加同名字段，并同步以下方法：

- `resolve`
- `fromJsonNode`
- `fromObject`
- `mergeLatest`
- `mergePreferPrimary`
- `copyOf`
- `isEmpty`
- `applyTo`

解析优先级：

1. 原生 usage 中的 `input_tokens_details.cache_write_tokens` / `prompt_tokens_details.cache_write_tokens`。
2. 原生 usage 顶层的 `cache_write_tokens` / `cache_write_input_tokens` / `cache_creation_input_tokens`。
3. `Usage.getCacheWriteInputTokens()` 的兜底值。

实现时还需要注意：

- `resolve` 在原生 usage 解析不到时，回填 `usage.getCacheWritePromptTokens()`。
- `fromObject` 处理 `com.openai.models.responses.ResponseUsage$InputTokensDetails` 时，
  `normalizeStructuredObject` 需要同时暴露 `cachedTokens` 和 `cacheWriteTokens`。
- Map 分支的 details 解析需要同时接受 `cache_write_tokens` 和 `cacheWriteTokens`。

### 4.2 协议适配

`SpringAiResponseMapper.toUsage` 增加：

```java
.cacheWritePromptTokens(toInteger(usage == null ? null : usage.getCacheWriteInputTokens()))
```

Responses 的 `DefaultUsage` 已经携带缓存写入值；Chat Completions 通常为 `null`。

### 4.3 运行时与账本

- `LLM.ToolCallResponse` 增加 `cacheWritePromptTokens`。
- `toUsageSnapshot()` 写入该字段。
- `LlmInvocationLedger.write` 将该字段写入 `LlmInvocationFinishRecord`。
- `AgentExecutionRecorderImpl` 将该字段写入 `LlmInvocation`。

### 4.4 数据库

新增列：

```sql
ALTER TABLE ai_agent_llm_invocation
    ADD COLUMN cache_write_prompt_tokens INT NULL
        COMMENT 'cache write tokens; null=not reported, 0=reported zero'
        AFTER cached_prompt_tokens;
```

迁移脚本保持幂等，写法与现有迁移一致：

```sql
DELIMITER $$

DROP PROCEDURE IF EXISTS add_llm_cache_write_tokens$$

CREATE PROCEDURE add_llm_cache_write_tokens()
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'ai_agent_llm_invocation'
          AND COLUMN_NAME = 'cache_write_prompt_tokens'
    ) THEN
        ALTER TABLE ai_agent_llm_invocation
            ADD COLUMN cache_write_prompt_tokens INT NULL
                COMMENT 'cache write tokens; null=not reported, 0=reported zero'
                AFTER cached_prompt_tokens;
    END IF;
END$$

DELIMITER ;

CALL add_llm_cache_write_tokens();
DROP PROCEDURE IF EXISTS add_llm_cache_write_tokens;
```

MyBatis 需要同步修改：

- `resultMap` 增加 `cache_write_prompt_tokens`。
- `llmInvocationColumns` 增加该列。
- `insertLlmInvocation` 的列和 values 增加该字段。
- `updateLlmInvocationFinish` 增加 `cache_write_prompt_tokens = #{cacheWritePromptTokens}`。

### 4.5 查询与导出

- `LlmInvocationView` 增加 `cacheWritePromptTokens`。
- `ExecutionLedgerQueryServiceImpl` 从实体映射到视图。
- `TaskReviewTraceExportService` 的 LLM JSON 增加 `cacheWritePromptTokens`。
- `LlmPromptObservability` 的响应日志增加 `cacheWritePrompt=`，方便上线后直接确认字段是否到达。

### 4.6 前端

本次不改前端。

原因：

- 该字段用于成本核算和排障，不参与对话渲染。
- 现有上下文环使用 `promptTokens`，不应因为缓存写入字段改变展示口径。

如果后续要在任务审阅页展示“缓存命中 / 缓存写入”，再单独加 UI 字段。

## 5. 测试计划

### 5.1 单元测试

| 测试 | 覆盖点 |
| --- | --- |
| `LlmUsageSnapshotResponseUsageTest` | Responses 的 `input_tokens_details.cache_write_tokens` 被正确解析 |
| `LlmUsageSnapshotTest` | Map / JSON 两种输入、别名、`null` 与 `0` 的区分 |
| `LlmChatResponseMapperTest` | `DefaultUsage` 的 `cacheWriteInputTokens` 被映射到 `LlmResponse.usage` |
| `LlmInvocationLedgerTest` | 完成记录携带 `cacheWritePromptTokens` |

### 5.2 验证命令

```powershell
mvn -q -pl Cute-agent-infrastructure -am "-Dtest=LlmUsageSnapshotResponseUsageTest" "-Dskip.tests=false" test

mvn -q -pl Cute-agent-app -am "-Dtest=LlmUsageSnapshotTest,LlmChatResponseMapperTest,LlmInvocationLedgerTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-DskipTests=false" test
```

### 5.3 联调验证

1. 执行数据库迁移。
2. 重启后端。
3. 使用 Responses 模型发起一次真实调用。
4. 查询：

```sql
SELECT id, model_name, prompt_tokens, cached_prompt_tokens,
       cache_write_prompt_tokens, total_tokens
FROM ai_agent_llm_invocation
ORDER BY id DESC
LIMIT 5;
```

验收：

- 上游返回 `cache_write_tokens > 0` 时，数据库值一致。
- 上游返回 `cache_write_tokens = 0` 时，数据库是 `0`，不是 `NULL`。
- 上游没有该字段时，数据库是 `NULL`。
- `prompt_tokens` / `total_tokens` 没有因为新字段发生变化。

## 6. 风险与回滚

| 风险 | 处理 |
| --- | --- |
| 新代码先于迁移上线，update 会因缺列失败 | 先执行迁移，再重启应用 |
| 把缓存写入重复计入 prompt/total | 只保存独立字段，不改现有汇总 |
| 把 0 当成未上报 | 解析和落库全程保留 nullable，禁止用默认 0 覆盖 |
| 兼容网关字段名不一致 | 只接受明确别名，解析不到就 `null`，不猜测 |
| 前端展示口径变化 | 本次不改前端，不改 `ContextTokenTracker` |

回滚：

- 代码回滚后，新增列可以保留，不影响旧代码。
- 不需要删除列。

## 7. 实施顺序

- [x] 新增数据库迁移与 `schema.sql` 列。
- [x] 扩展 `LlmUsage` / `LlmUsageSnapshot`。
- [x] 扩展 `SpringAiResponseMapper`。
- [x] 扩展 `LLM.ToolCallResponse` 与 `LlmInvocationLedger`。
- [x] 扩展实体、完成记录与 `AgentExecutionRecorderImpl`。
- [x] 更新 MyBatis XML。
- [x] 扩展查询视图与审阅导出。
- [x] 补充单元测试。
- [ ] 执行迁移、重启、真实调用验证。（迁移已执行并通过幂等复跑；真实调用需重启后端后触发一次对话）

## 8. 验收标准

- [x] Responses 的 `cache_write_tokens` 能落库。
- [x] Chat Completions 没有该字段时保持 `NULL`。
- [x] `0` 与 `NULL` 严格区分。
- [x] `prompt_tokens` / `total_tokens` 不变。
- [x] `LlmInvocationView` 和审阅导出能读到新字段。
- [x] 目标测试全部通过。
- [x] 前端对话展示无变化。

