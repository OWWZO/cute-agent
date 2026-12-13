---
title: LLM 请求重试与模型 fallback 三层恢复契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
verified_commit: 86e17304
scope: request retry, empty completion retry and fallback model chain
source_zread:
supersedes:
superseded_by:
---

# LLM 请求重试与模型 fallback 三层恢复契约

## 它解决什么问题

LLM 失败恢复不是单次重试：空补全重试、请求级重试和模型链 fallback 三层会叠加。本文记录每层的触发条件、不可恢复错误、顺序和取消传播，避免把历史交接材料当真相源。

## 适用范围

- `LlmRequestRetry`：同步 / 异步请求重试编排。
- `LlmFailureClassifier` / `LlmRetryPolicy` / `LlmRetryDelay`：分类、策略与退避。
- `LlmModelFallback`：主模型耗尽后的备用模型顺序切换。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-12-12
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelFallback.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestRetry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureClassifier.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelFallbackChainTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmModelCatalogTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmRequestRetryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmRequestRetryCancellationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmFailureClassifierTest.java`

## 三层顺序

1. 空补全重试：空响应、空流、空 body 在调用层先作为可恢复信号处理。
2. 请求级重试：`LlmRequestRetry` 对同一模型执行有界重试，尊重 `Retry-After`。
3. 模型 fallback：主模型和请求级重试都耗尽后，按模型目录返回的 fallback 顺序逐个尝试。

`LlmModelFallback.afterPrimary` 在主 Future 成功时原样返回；失败时先做资格判断，不合格直接失败，不进入备用链。

## 请求级重试

`LlmRequestRetry` 的策略从环境变量 / 系统属性构造一次：

- `call` 每次失败都从头执行；达到次数上限或永久错误则抛出。
- `callAsync` 整次失败后丢弃当前 Future / 流累积并新开请求，覆盖首 chunk 前与中途失败。
- `stream` 只允许在尚未产出 chunk 前重开，避免把半截流拼进同一累积器。
- 延迟由 `LlmRetryDelay.calculate(policy, attempt, retryAfterMs)` 计算；jitter 在封顶值上乘 `0.5–1.0`。
- 取消后不再做分类、日志、listener 或延时调度。
- `mapCancellable` 保留 source future 的取消；`propagateCancellation` 把公共 future 的取消传回在途请求。

分类基于异常类型、状态码和 provider 业务码；英文文案匹配只作兜底。

## fallback 资格

不可 fallback：

- 取消 / 中断：`CancellationException`、`InterruptedException`，或消息含 user_stop / cancelled / canceled。
- 上下文超限：prompt too long、context length、maximum context 等。

可 fallback：

- 请求级分类为瞬态。
- 空响应：empty response、empty streaming、empty body。
- 模型不可用：model_not_found、not available、high demand、capacity、overloaded，或 404 / 529。
- 鉴权 / 证书：unauthorized、invalid api key、authentication、certificate、PKIX、hostname mismatch，或 401 / 403。

异常判断会 unwrap `CompletionException` / `ExecutionException` 并沿 cause 链扫描；`getStatusCode` 通过反射兼容不同 provider 异常类型。

## 顺序与执行现场

`resolveFallbackModelNames` 从 `LlmDependencies.modelCatalog.resolveFallbackModelNames(primaryModel)` 获取顺序，解析失败按无备用处理。顺序规则是：先返回显式标记 `model_usage=fallback/backup/备用` 的模型；没有显式备用或显式备用耗尽后，再把其余可出站主模型作为最后兜底。自动兜底优先选择不同 `apiId` 的模型，避免同一账号的 401/限额故障原样复制到备援路径。

401/403 被分类为 `PROVIDER_NOT_CONFIGURED/AUTH_FAILED` 且不可请求级重试：当前模型不会在同一账号上反复重试，而是直接进入 fallback 链。因此多子 Agent 同时遇到 WorkBuddy 401 时，每个调用应只失败一次并尝试下一个模型，而不是反复撞同一个失效账号。

`executeFallbackChain` 顺序尝试候选：

- 候选成功即返回。
- 候选失败且仍可 fallback 时继续下一个。
- 候选失败不可 fallback 时立即失败。
- 候选耗尽返回最后一次错误。

测试锁定 primary → backup-1 → backup-2 的尝试顺序和 transition 事件，以及耗尽后返回最后一个错误。

fallback 回调运行在异步线程上，因此先通过 `LlmExecutionPosition.capture(state)` 捕获 agentName / stepNo 等现场，再在每次 fallback 调用时用 `restore(state)` 恢复，避免账本写到错误位置。

## 关键不变量

- 取消和上下文超限不能换模型重试。
- fallback 顺序由模型目录决定，不在异常分支硬编码。
- 异步 fallback 必须恢复执行现场。
- 流已产出 chunk 后不能在同一累积器上重开。
- 重试和 fallback 都必须有界并留下 listener / transition 证据。

## 修改检查清单

- 是否改变三层顺序？
- 是否改变可重试 / 可 fallback 分类？
- 是否改变退避、Retry-After 或 jitter？
- 是否改变 fallback 顺序或执行现场捕获？
- 是否同步 fallback chain 与 retry 测试？

## 相关文档

- `docs/architecture/llm-invocation-and-prompt.md`
- `docs/reference/llm-failure-classification-contract.md`
- `docs/architecture/model-probe-and-selection-gate.md`
