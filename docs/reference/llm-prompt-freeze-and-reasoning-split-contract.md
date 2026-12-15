---
title: LLM Prompt 冻结、推理拆分与上下文估算契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: domain llm runtime prompt and reasoning
source_zread:
supersedes:
superseded_by:
---

# LLM Prompt 冻结、推理拆分与上下文估算契约

## 适用范围

本文说明 LLM 请求的 prompt cache 稳定性、观测快照折叠、reasoning/content 分流和上下文 token 估算边界。`docs/reference/llm-token-and-tool-schema-cache-contract.md` 负责工具 schema 与 token 基础估算。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/SessionPromptFreeze.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptRequestSnapshotSupport.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ReasoningContentExtractor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmControlTagSanitizer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextTokenTracker.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ContextTokenTrackerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/executor/ContextTokenTrackerAnchorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/ReasoningContentExtractorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/llm/LlmControlTagSanitizerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/LlmPromptRequestSnapshotSupportTest.java`
- 已知漂移：
  - provider usage 是估算锚点，不是精确计费结果。

## SessionPromptFreeze

会话级 system 正文按 `sessionId + agentSlot + toolSignature` 冻结：

- 同一会话多次构造 Agent 时复用首次 system prompt，避免字节漂移打爆 prompt cache。
- 空白 system prompt 不冻结。
- 显式 skill reload 时清理该会话冻结项，下一轮使用新的工具索引。

## 快照折叠

`LlmPromptRequestSnapshotSupport.collapseSystemMessages()` 把多段 system message 合并成单条快照消息：

- 只用于观测侧稳定指纹。
- 不改变真正发给模型的请求。
- 空消息被过滤后再合并。

## Reasoning 拆分

`ReasoningContentExtractor` 同时支持：

- metadata 中的 `reasoningContent`、`reasoning`、`thinking`。
- 正文中的 `<think>...</think>` 块。
- 正文中的 `<think:hash>...</think:hash>` 块（Hy 系模板带 hash 后缀）。
- 未闭合的 `<think>` 尾段。
- 只剩闭合标记 `</think:hash>` 的孤儿块：开标签被上游吞掉时，闭合标记之前
  的内容归入 reasoning，之后才是可见正文。

事件类型是 `llm_reasoning`。流式单 chunk 的 reasoning 增量只做 null 归一，不 trim，保留 token 前后空格，避免流式拼接边界丢失。

## 控制标记清洗

`LlmControlTagSanitizer` 处理供应商 chat template 泄漏到正文的控制标记：

- 只认带 hash 后缀的标记（如 `<tool_calls:6124c78e>`）：这是模板专有写法，
  正文里不会自然出现。
- 完整 `<tool_calls:hash>…</tool_calls:hash>` 控制块整段丢弃；流结束时仍未闭合的块同样丢弃。
- 残留的 `arg_key` / `arg_value` / `tool_sep` / `eos` 等带 hash 标签按 token 删除；
  无 hash 的 `</tool_call>` 闭合标签也删除，因为正文不会这样写。
- 无 hash 的开标签（`<tool_call>`、`<arg_value>`）保留：正文可能在讨论协议本身，
  误删会吃掉正常内容。普通 `<`、`>` 和 `<div>` 代码片段同样不受影响。
- 流式路径用 `StreamingFilter` 缓冲可能跨 chunk 的标签，未闭合的片段不推给前端；
  因此直播帧、终帧快照、ledger 和终答正文使用同一份已清洗文本。

## ContextTokenTracker

估算优先级：

- provider usage 可用时，以 `promptTokens + completionTokens` 为锚点。
- 锚点消息数不超过当前 shape 消息数，且 promptShapeFingerprint 一致时才复用。
- 新消息用 `TokenCounter.estimateMessageDelta()` 估算增量。
- provider usage 过期或不可用时回退本地估算，并标记 `estimateSource = local_estimate`。

## 关键不变量

- system prompt 冻结是 cache 稳定手段，不是永久缓存工具状态。
- skill reload 必须解冻。
- 观测快照不能改写真实请求。
- reasoning 拆分不能破坏 token 边界。
- provider usage 只能作为有 fingerprints 的锚点，不能盲信。

## 变更记录

- 2026-11-29：根据第 33 轮只读审计新增。
