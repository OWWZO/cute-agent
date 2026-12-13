---
title: LLM Token 估算与工具 Schema 缓存契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-13
verified_commit: 86e17304
scope: domain llm runtime util and cache
source_zread:
supersedes:
superseded_by:
---

# LLM Token 估算与工具 Schema 缓存契约

## 适用范围

本文说明后端如何规范化工具 schema、如何为工具定义生成稳定缓存键、如何估算请求 token。`docs/reference/context-usage-contract.md` 负责前端看到的上下文用量字段，本文负责后端估算与缓存边界。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/util/ToolSchemaNormalizer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ToolDefinitionCache.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/TokenCounter.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/TokenCounterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/llm/ToolDefinitionCacheTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSchemaNormalizerTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesOptionsMapperTest.java`
- 已知漂移：
  - token 数是估算值，不是模型账单的精确计价。

## ToolSchemaNormalizer

规范化目标是让语义相同的 schema 得到稳定字节序：

- 修复空对象 schema，避免下游模型工具协议报错。
- 递归稳定排序对象键。
- 保持数组顺序，因为数组顺序有语义。
- 规范化结果服务于 prompt cache，不能因为 Map 迭代顺序变化而破坏缓存命中。
- 不完整 schema 的自动补齐 warning 按 `toolName + 完整 stableSchema` 做 10 分钟时间窗去重，`schemaFp` 仅用于日志展示；详见 `docs/architecture/llm-usage-and-stream-tool-identity.md`。

## ToolDefinitionCache

缓存键由规范化后的 schema 加 description 生成：

- 相同 schema 但 Map 构造顺序不同，应命中同一缓存项。
- description 变化必须产生新键，避免工具说明更新后仍复用旧定义。
- 缓存上限 4096 条。
- 访问过期时间 30 分钟。

## TokenCounter

`TokenCounter` 区分两类计数：

- `countText`：面向字符/文本长度的计数。
- `estimateTokens`：面向 LLM token 预算的粗估。

图片或媒体 part 固定按 2000 tokens 计入粗估，避免多模态输入被当成普通短文本。

`TokenCounter.estimateToolSchemas` 只为 ContextMeter 暴露逐工具 schema 的字符/粗估 token 分组，不改变 `estimateTools` 的汇总值。上下文分项展示使用独立的 `ContextUsageEstimator`（中文 ×2、其余 ×1、除以 3），不得反向接入压缩阈值、历史预算或工具 observation 预算。

## 关键不变量

- prompt cache 的键必须使用规范化后的 schema。
- 规范化不能改变数组语义。
- token 估算只用于预算判断，不能当精确账单。
- 多模态 part 必须计入 token 粗估。
- 缓存容量与过期策略是有界资源保护，不是可选优化。

## 变更记录

- 2026-11-29：根据第 32 轮只读审计新增。
