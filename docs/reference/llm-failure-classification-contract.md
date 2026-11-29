---
title: LLM 失败分类与取消语义契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: llm retry + cancellation + user-facing error + failed turn
source_zread:
supersedes:
superseded_by:
---

# LLM 失败分类与取消语义契约

## 它解决什么问题

模型请求失败可能来自用户取消、provider 业务码、HTTP 状态、TLS、代理、网络或旧 SDK 的模糊文案。本文说明如何把这些失败稳定分类，哪些失败可重试，哪些失败必须终止，以及用户最终看到的中文提示从哪里来。

## 适用范围

- ReAct 执行中的 LLM 调用失败。
- Response / Chat Completions 两种协议适配层的失败归一化。
- 用户取消与连接中断的区分。
- 账本 failureStage 与用户可见错误提示。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureClassifier.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureInspector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmUserFacingError.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/FailedTurnNode.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmFailureClassifierTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmUserFacingErrorTest.java`
- 已知漂移：
  - `LlmFailureClassifierTest.java` 位于 `Cute-agent-domain` 模块，不在 app 模块。

## 分类顺序

`LlmFailureClassifier.classify(error, aborted)` 的判定顺序有意义，不能随意调整：

1. 本域显式标记的非法响应 / 非法请求码。
2. 用户取消：调用方 `aborted=true`、`CancellationException`、`InterruptedException`、`AbortError`、`ABORT_ERR` 都归为取消。
3. provider 业务码：配额、并发、超窗等语义无法只靠 HTTP 状态码反推。
4. 超时、429、529、401/403、400/422、上下文超窗、5xx。
5. TLS 证书失败、TLS 握手中断、代理、网络。
6. provider 显式标记的可重试。
7. 旧英文文案兜底。

取消优先级最高。用户取消不能被 `connection reset`、`broken pipe` 等旧瞬态 marker 误判成网络错误。

## 结构化事实优先

`LlmFailureInspector` 负责从异常里抽取事实，判定顺序是：

- 先看异常类型与业务异常字段。
- 再看状态码、错误码、响应头、`Retry-After`、`x-should-retry`。
- 文案只作为类型信息缺失时的 fallback。
- `LlmSanitizedProviderException` 是跨层清洗后的稳定异常：URL、请求头和响应体不会继续向 domain 传播，分类只读取状态码、错误码、request id、headers 中的 Retry-After / x-should-retry 与受控 message。

关键判定包括：

- `isAbortFailure`：取消信号优先。
- `isTimeoutFailure`：408、稳定 timeout code、`SocketTimeoutException`、`TimeoutException`、`HttpTimeoutException`。
- `isContextExceededFailure`：稳定 code 优先，其次 provider 文案；`context deadline exceeded` 不算上下文超窗。
- `isCertificateValidationFailure`：证书校验失败是不可重试配置问题。
- `isTlsHandshakeInterrupt`：握手被打断是可重试瞬态故障。
- `isProxyThrowable` / `isNetworkThrowable`：优先按异常类型层次识别。

旧 `LEGACY_TRANSIENT_MARKERS` 只保留兼容，不应新增依赖。

## 用户可见错误

`LlmUserFacingError.toUserMessage` 把失败映射为固定中文提示，避免把网关状态码原文、堆栈或 provider 原始文案推给用户。主要映射：

| 事实 | 用户提示 |
|---|---|
| 408 / 504 / 522 / 524 或 timeout 文案 | 大模型请求超时，请稍后重试 |
| 429 或 rate limit 文案 | 大模型请求过于频繁，请稍后重试 |
| 500 / 502 / 503 / 520 / 521 / 523 / 525 / 527 或 unavailable 文案 | 大模型服务暂时不可用，请稍后重试 |
| connection reset / broken pipe / empty body 等 | 大模型连接中断，请稍后重试 |
| 参数不兼容 | 大模型请求参数不兼容，请稍后重试 |
| context window / context exceeded | 大模型上下文过长，请精简输入后重试 |
| 其他 | 大模型请求失败，请稍后重试 |

`extractStatusCode` 会尝试 `getStatusCode`、`getRawStatusCode` 和常见状态文案；状态码只用于选择提示，不直接展示给最终用户。

## FailedTurnNode 的职责边界

`FailedTurnNode` 只返回 `failed` 并终止 ReAct 逻辑树。它不重复写失败账本，也不重新决定用户可见错误。失败收口已在 Run 节点完成；逻辑失败节点只负责让树停止继续走工具循环。

## 关键不变量

- 取消不是错误，且优先级最高。
- provider 业务码不能退化成通用 HTTP 分类。
- 证书失败不可重试；TLS 握手中断可重试。
- 结构化异常字段优先于英文文案。
- 用户可见提示是固定中文集合，不暴露网关原文。
- `FailedTurnNode` 不负责失败收口。

## 修改检查清单

- 是否改变分类顺序？
- 是否让取消落到网络失败或超时分支？
- 是否把 provider 业务码降级成状态码推断？
- 是否把 `context deadline exceeded` 误判成上下文超限？
- 是否新增用户可见文案？若新增，是否同步测试？
- 是否让 `FailedTurnNode` 承担账本写入职责？

## 相关文档

- `docs/architecture/llm-invocation-and-prompt.md`
- `docs/architecture/llm-stream-failure-diagnostics.md`
- `docs/reference/protocol-contracts.md`
