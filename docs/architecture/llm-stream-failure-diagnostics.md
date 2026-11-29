---
title: LLM 流式失败诊断链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: stream failure stage + provider diagnostics + retry classification
source_zread:
supersedes:
superseded_by:
---

# LLM 流式失败诊断链路

## 它解决什么问题

本文说明 provider 流式失败的结构化包装、诊断字段写入账本、失败分类读取这些字段的过程，以及首包前后失败的语义差异。

## 当前系统怎么做

Spring AI 适配层把 provider 流式异常包装成 `LlmProviderStreamException`，携带 provider 状态码、请求 id、响应片段等诊断信息。`LlmInvocationLedger` 在调用结束时写入这些字段，数据库迁移 `20261127_llm_invocation_stream_retry_diagnostics.sql` 和 `20261128_llm_invocation_failure_stage.sql` 提供列。

`LlmFailureInspector` 与 `LlmFailureClassifier` 使用结构化信息判断可重试、超窗、取消或永久失败，避免只靠英文文案猜测。

## 模块边界

- `infrastructure/.../llm/springai/SpringAiChatCompletionAdapter.java`：provider 异常包装。
- `infrastructure/.../llm/springai/SpringAiProtocolRouter.java`：协议路由与失败归一化。
- `domain/.../runtime/llm/retry/LlmProviderStreamException.java`：结构化异常。
- `domain/.../runtime/llm/retry/LlmFailureInspector.java`：诊断读取。
- `domain/.../runtime/llm/LlmInvocationLedger.java`：账本写入。
- `db/migrations/20261127_*`、`20261128_*`：字段来源。

## 主调用链

1. 模型流式请求开始。
2. provider 在首包前或流中失败。
3. adapter 捕获异常并包装成结构化 provider stream exception。
4. 失败分类读取状态码、错误码、请求 id、响应片段。
5. `LlmInvocationLedger` 写入失败阶段和诊断字段。
6. 上层决定重试、降级或用户可见错误。

## 关键不变量

- 首包前失败和首包后中断要能区分。
- provider 请求 id 要记录，便于对账。
- 响应片段要做长度和敏感信息控制。
- 跨基础设施边界时要把原始 provider 异常清洗成 `LlmSanitizedProviderException`，剥离 URL、请求头、响应体，只保留分类所需字段和稳定 message。
- 结构化字段优先于英文文案匹配。
- 失败诊断不能改变账本调用事实，只补充解释。

## 已知偏差

- 旧 `LEGACY_TRANSIENT_MARKERS` 仍保留兼容兜底，不应新增依赖。

## 相关决策

- 失败诊断字段进账本，而不是只打日志。
- provider 适配层负责结构化包装，domain 负责分类。
- 迁移字段和领域语义必须一起维护。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmSanitizedProviderException.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmProviderStreamException.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmInvocationLedger.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureInspector.java`
  - `Cute-agent-app/src/main/resources/db/migrations/20261127_llm_invocation_stream_retry_diagnostics.sql`
  - `Cute-agent-app/src/main/resources/db/migrations/20261128_llm_invocation_failure_stage.sql`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmProviderStreamExceptionTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/StreamResponseHandlerTest.java`
- 修改检查清单：
  - 是否改变失败阶段语义？
  - 是否记录 provider request id？
  - 是否控制响应片段长度和敏感信息？
  - 是否保持分类优先级？
  - 是否同步迁移、数据字典和账本写入？
