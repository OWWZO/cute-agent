# LLM 流式失败诊断修复计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 背景

最新失败 run 为 `2840`，对应 session `session-1795793528909-3148`。

- 第 1 次 invocation `19476` 正常返回工具调用。
- 第 2 次 invocation `19477` 返回 `error_msg = 502: Unknown`。
- 该 invocation 已有 `first_token_at`，但 `stream_completed` 为空，说明请求已经开始输出，随后在流式过程中断开。
- `chunk_count = 0` 与当前适配层的增量记录时机不一致，不能单独据此判断“模型没有输出”。
- `retry_attempt = 1`，且没有生成下一次 invocation，说明该错误没有进入有效的重试路径。

## 2. 根因

Provider 或网关返回了 502，但流式适配层把异常以普通异常文本传入领域层，导致状态码、provider request id 和响应体可能在边界处丢失。

同时，部分网关只返回裸文本 `502: Unknown`。旧分类器无法稳定抽取该状态码时，会把它当成未知错误处理，重试判定和用户提示都不够准确。这使得一次“模型请求已发出、流式响应中断”的错误表现为 React 循环没有后续工具调用，并最终停在失败状态。

## 3. 修复内容

### 3.1 在流式入口保留 Provider 错误事实

新增 `LlmProviderStreamException`，由 `SpringAiChatCompletionAdapter` 的流式 `onError` 入口统一包装：

- `statusCode`
- `providerRequestId`
- `responseBody`
- 原始异常作为 cause

包装只在确实读到结构化信息时发生；普通异常仍保留原异常类型，避免改变既有行为。Chat Completions 和 Responses 共用该流式适配路径，因此两种协议都覆盖。

### 3.2 完善 LLM invocation 账本字段

在 `ai_agent_llm_invocation` 中使用以下诊断字段：

- `failure_code`：结构化失败原因，例如 `MODEL_REQUEST_FAILED`、`SERVER_ERROR`。
- `failure_stage`：流式失败阶段。
- `provider_request_id`：Provider 或网关请求标识。

失败收口时，账本优先写入分类器提供的失败原因；无法细分时至少写入 `LlmErrorCode`，不再只依赖 `error_msg` 文本。

`responseBody` 只在结构化异常对象中保留，不直接写入账本，避免把 Provider 原始响应中的敏感内容或大段错误体写入长期业务表。

### 3.3 区分首 token 前后

流式失败阶段定义如下：

| `failure_stage` | 含义 |
| --- | --- |
| `BEFORE_FIRST_TOKEN` | 请求已发出，但首个有效增量尚未到达 |
| `AFTER_FIRST_TOKEN` | 已收到首个有效增量，之后发生断流或 Provider 错误 |
| `STREAM_COMPLETED` | 流已经正常完成；通常不应进入失败收口 |

这样可以区分“模型完全没有准备输出/请求无响应”和“模型已经开始输出但连接中断”。

### 3.4 恢复裸 502 的重试

失败检查器现在支持从 `502: Unknown` 这类裸错误文本中提取 HTTP 状态码。502 会归类为：

- `failure_code = MODEL_REQUEST_FAILED`
- `failure_reason = SERVER_ERROR`
- `retryable = true`

因此它会进入现有的有限次重试策略，而不是直接把错误交给最终失败收口。取消、用户停止、TaskStop 等主动中断仍不会被重试。

## 4. 数据库变更

### 初始化 schema

已更新：

`Cute-agent-app/src/main/resources/db/schema.sql`

### 增量迁移

已新增：

`Cute-agent-app/src/main/resources/db/migrations/20261128_llm_invocation_failure_stage.sql`

本地 MySQL 已执行：

```sql
ALTER TABLE ai_agent_llm_invocation
  ADD COLUMN failure_stage VARCHAR(32) NULL
  AFTER failure_code;
```

已有的 `provider_request_id` 和 `failure_code` 由前一份流式重试诊断迁移补齐：

`Cute-agent-app/src/main/resources/db/migrations/20261127_llm_invocation_stream_retry_diagnostics.sql`

## 5. 验证标准

- 结构化流式异常能够保留 502、provider request id 和响应体。
- `502: Unknown` 能被识别为 502，并进入可重试分类。
- 失败 invocation 能写入 `failure_code`、`failure_stage`、`finished_at`。
- 首 token 前失败记录为 `BEFORE_FIRST_TOKEN`；首 token 后断流记录为 `AFTER_FIRST_TOKEN`。
- 主链路编译通过，不改变主动取消的语义。

已完成验证：

```powershell
mvn -pl Cute-agent-domain "-Dtest=LlmProviderStreamExceptionTest,LlmInvocationLedgerTest,LlmFailureClassifierTest,LlmRequestRetryTest,LlmUserFacingErrorTest" test
```

结果：49 项测试通过。

```powershell
mvn -pl Cute-agent-infrastructure -am "-DskipTests" compile
```

结果：`Cute-agent-types`、`Cute-agent-domain`、`Cute-agent-infrastructure` 编译通过。

## 6. 后续观察

上线后重点查询以下组合：

```sql
SELECT id, run_id, invocation_seq, status, finish_reason,
       failure_code, failure_stage, provider_request_id,
       first_token_at, stream_completed, finished_at, error_msg
FROM ai_agent_llm_invocation
WHERE status IN ('FAILED', 'TIMEOUT')
ORDER BY id DESC;
```

如果仍出现“第 N 次调用后没有下一次调用”，先看 `failure_code`、`failure_stage` 和 `retry_attempt`，再判断是 Provider 失败、重试预算耗尽，还是主动停止/服务重启。不要再仅凭前端“已停止”或一条笼统的 `error_msg` 判断原因。
