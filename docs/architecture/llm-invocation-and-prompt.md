---
title: LLM 调用、Prompt 与失败恢复
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: llm + prompt + retry + springai adapters
source_zread:
supersedes:
superseded_by:
---

# LLM 调用、Prompt 与失败恢复

## 它解决什么问题

本文说明 Agent 如何组装提示词、调用模型、处理流式响应、分类失败、重试与降级。它是 `runtime/re-act-loop.md` 下面一层的调用栈说明。

## 当前系统怎么做

稳定提示词由 `PromptAssembler` 统一生成。普通 Agent、协调者、Worker 共用同一个入口，但根据角色加入 core、coordinator、workerCatalog、agentRole、memory、workspace、skillIndex、taskInstructions、openUiProtocol 等不同段落。`PromptAssembler.VERSION_PREFIX = prompt-v1`，并用 SHA-256 前 12 位生成稳定版本，便于缓存和审计。

模型调用入口在 `LLM.java`，流式处理在 `StreamResponseHandler.java`，Spring AI 适配在 `infrastructure/llm/springai/`。失败分类由 `LlmFailureClassifier` 承担，判定顺序是：显式非法响应/请求、取消、provider 业务码、超时/429/529/401/403/400/422/超窗/5xx、TLS/代理/网络、provider 显式可重试、旧英文文案兜底。

## 模块边界

- `domain/.../runtime/prompt/`：提示词段落、版本、PromptBundle。
- `domain/.../runtime/llm/`：领域模型、调用入口、流式事件、失败分类。
- `infrastructure/.../llm/springai/`：Spring AI 消息映射、responses continuation codec、供应商适配。
- `docs/plans/archive/2026-09/llm-fallback-timeout-handoff.md`：历史专题材料，作为线索而非最终契约。

## 主调用链

1. Agent 准备执行时调用 `PromptAssembler.assemble` 得到 system prompt、version、hash 和 section names。
2. 动态上下文、压缩后的 working memory、工具列表和本轮消息与 system prompt 合并。
3. `LLM` 通过 `LlmCompletionPort` 发起模型请求。
4. `StreamResponseHandler` 处理流式增量，把它转成 Agent stream event 或最终 response。
5. 失败时 `LlmFailureClassifier.classify` 给出取消、永久失败、可重试、超窗等分类。
6. 可重试失败进入重试/切换策略；不可恢复失败生成 user-facing error 并写入账本。

## 数据流 / 状态流

- `PromptBundle`：稳定前缀、版本、hash、段落名。
- `LlmRequest` / `LlmResponse`：模型调用输入输出。
- `LlmStreamEvent`：流式事件。
- `LlmUserFacingError`：用户可见错误。
- `LlmInvocation`：账本中的调用事实。

## 关键不变量

- 取消不是错误，优先级最高。
- provider 业务码不能简单按 HTTP 状态码推断。
- 旧英文文案匹配只是兼容兜底，新增判断应走结构化分类。
- 稳定提示词只在会话首轮生成，后续复用快照。
- 提示词版本必须可追踪，便于对比评测结果。
- 用户可见错误不能直接泄漏密钥、内部堆栈或 provider 原始敏感信息。

## 已知偏差

- `ResponsesContinuationCodec` 是供应商协议细节，不应被领域层直接依赖。
- 历史文档 `llm-fallback-timeout-handoff.md` 记录了演进背景，但当前行为以代码和测试为准。

## 相关决策

- Prompt 装配集中到 `PromptAssembler`，避免各 Agent 自己拼字符串。
- 失败分类集中到 domain，避免每个 provider adapter 做不同判断。
- 稳定前缀与动态上下文分离，兼顾缓存和正确性。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureClassifier.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/ResponsesContinuationCodec.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/StreamResponseHandlerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/LlmPromptShapeFactorySecurityTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmFailureClassifierTest.java`
- 修改检查清单：
  - 是否改变 prompt version 或段落顺序？
  - 是否改变取消与失败优先级？
  - 是否影响流式事件和账本记录一致性？
  - 是否泄漏 provider 敏感信息？
