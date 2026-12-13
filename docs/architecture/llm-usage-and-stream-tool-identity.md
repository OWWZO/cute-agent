---
title: LLM Usage 记账与流式工具身份
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
verified_commit: 86e17304
scope: cache tokens + usage snapshot + tool item identity + sanitizer
source_zread:
supersedes:
superseded_by:
---

# LLM Usage 记账与流式工具身份

## 它解决什么问题

本文说明 cache write token 如何独立记账，以及流式工具 delta 如何归属到稳定 `toolItemId` 并对参数做脱敏。

## 当前系统怎么做

`LlmUsageSnapshot` 把 `cacheWritePromptTokens` 作为独立 usage 字段，并支持合并多次观测。`LlmPromptObservability` 计算 cache hit ratio；`PROMPT-CACHE-RISK` / `PROMPT-CACHE-MISS?` 只以主 `askTool` 调用做缓存健康判断，内部 `ask`、工具抽取、截断恢复、LTM fork 等不参与该判断：运行观测标记为 `EXCLUDED`，账本落库归一为 `OK`，避免把正常的低缓存命中误报为故障。数字员工动态生成链路已移除。迁移 `20261125_llm_cache_write_tokens.sql` 明确 cache-write token 不能重复计入 prompt/total 成本。

`SpringAiResponseMapper` 把 Spring AI 的 `cacheWriteInputTokens` 映射到领域 usage。`StreamResponseHandler` 对匿名或同名 tool delta 做累加器归属，并发出 `toolItemId`。`ToolArgumentPreviewSanitizer` 对字符串值本身做密钥脱敏，不只按 key 名判断。

每个会话的第一次主 `askTool` 调用是 cache warmup：provider 首次本就没有可命中前缀，`cachedPrompt=0` 只记录 `PROMPT-CACHE-WARMUP`，不再输出 `PROMPT-CACHE-MISS?` WARN。没有 system 正文或工具 schema 的调用也没有稳定可复用前缀，运行观测直接标记为 `EXCLUDED`，仍记录 usage 但不参与 cache 健康判断。`DiagnosticLogWindow` 对重复诊断告警做 10 分钟时间窗去重：`PROMPT-CACHE-RISK` 按 `sessionId + riskFlags + toolSchemaFingerprint`、`PROMPT-CACHE-MISS?` 按 `sessionId` 聚合，窗口内首次输出 WARN，后续只输出 DEBUG 计数；窗口容量分别为 2048 与 512。`sessionId` 为空时 MISS 不参与去重，避免把未知会话的告警压成一条。`ToolSchemaNormalizer` 按 `toolName + 完整 stableSchema` 聚合不完整 schema 告警，`schemaFp` 只用于日志展示。降噪只影响日志，`ObservationBundle.cacheStatus/cacheRiskFlags` 与账本 usage 不变。

## 模块边界

- `domain/.../runtime/llm/LlmUsageSnapshot.java`
- `domain/.../runtime/llm/LlmPromptObservability.java`
- `domain/.../runtime/util/DiagnosticLogWindow.java`
- `domain/.../runtime/util/ToolSchemaNormalizer.java`
- `infrastructure/.../llm/springai/SpringAiResponseMapper.java`
- `domain/.../runtime/llm/StreamResponseHandler.java`
- `domain/.../runtime/llm/ToolArgumentPreviewSanitizer.java`

## 主调用链

1. provider 返回 usage 和流式 delta。
2. mapper 把 cache write tokens 映射到领域字段。
3. usage snapshot 合并多次观测。
4. ledger 写入最终 usage。
5. tool delta 按 toolItemId 归属到同一工具卡。
6. 参数预览在发给前端/模型前做脱敏。

## 关键不变量

- cache write token 独立记账，不能重复计入 prompt/total。
- cache hit ratio 基于一致字段计算。
- 匿名/同名 tool delta 不能串卡。
- toolItemId 必须稳定。
- 参数脱敏不只按 key 名，要看字符串值。
- usage 事实与用户可见提示分离。
- 告警降噪只改变日志级别与计数，不能改变 `cacheStatus`、`cacheRiskFlags` 或账本 usage。

## 已知偏差

- `data-model.md` 只列了迁移字段；本文写字段语义和流式身份链。

## 相关决策

- usage 统一在 domain snapshot 合并。
- 工具身份在流式 handler 中稳定化。
- 脱敏放在预览边界，避免敏感值进入展示和日志。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmUsageSnapshot.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java`
  - `Cute-agent-app/src/main/resources/db/migrations/20261125_llm_cache_write_tokens.sql`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ToolArgumentPreviewSanitizer.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmUsageSnapshotTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandlerAccumulatorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmInvocationLedgerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservabilityWarningDedupTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSchemaNormalizerTest.java`
- 修改检查清单：
  - 是否改变 cache token 记账？
  - 是否让 tool delta 串到另一卡？
  - 是否改变 toolItemId？
  - 是否绕过参数脱敏？
