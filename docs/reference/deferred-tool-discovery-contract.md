---
title: 延迟工具发现与 tool_search 桥契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: 86e17304
scope: deferred tool catalog + tool_search + tool_describe + tool_call
source_zread:
supersedes:
superseded_by:
---

# 延迟工具发现与 tool_search 桥契约

## 它解决什么问题

说明本地工具和 MCP 工具如何统一进入延迟目录，以及模型如何通过 `tool_search`、`tool_describe`、`tool_call` 三件套发现和调用它们，而不把完整 schema 塞进常驻 tools 列表。旧名 `ToolSearch` / `ToolDescribe` / `ToolCall` 只作为入口 alias，模型看到的是 canonical snake_case 名称。

## 适用范围

- `DeferredToolCatalog` / `DeferredToolEntry` / `DeferredToolCall`。
- 默认延迟的本地文档工具和 DeepSearch。
- `tool_search` / `tool_describe` / `tool_call` 工具。
- 子 Agent 工具过滤后的延迟目录继承。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolEntry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/LocalToolDeferralPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DeferredToolCatalogTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSearchBridgeTest.java`

## 字段 / 契约来源

`DeferredToolCatalog` 是不可变目录。本地 `BaseTool` 和 `McpToolInfo` 使用同一套搜索、listing 和来源语义；搜索不会改变 eager tool map，也不会维护 activated 状态。

`LocalToolDeferralPolicy` 定义默认延迟候选：文档生成、模板、Excel、Slides、CSV/Excel/HTML/PDF 读取、DeepSearch。工具改名会通过 `TOOL_NAME` 常量触发编译失败。

`DeferredToolEntry` 保存工具引用。LOCAL 工具的描述和 schema 会在调用时按 `AgentContext` 重新求值，MCP 工具使用注册期快照。browser / Agent browser 这类 context-aware 工具因此不会出现两份不一致 schema。

## 默认值与不变量

- `search` 默认返回 5 条，最多 50 条。
- `select:name1,name2` 走精确选择，不参与 BM25 打分。
- BM25 无结果时回退到工具名 substring 匹配。
- `tool_search` 结果只含 name / source / description，不直接返回 parameters。
- `tool_describe` 才返回 parameters schema。
- `tool_call` 不能调用 bridge 工具自身。
- `tool_call` 会在 dispatch 前校验 required 参数；缺参时不执行底层工具。
- 已在 `tools[]` 中的工具必须直接调用，不能通过 `tool_call` 再走一次。
- 子 Agent 只有保留 `tool_call` 时才能触达 deferred catalog；过滤掉 `tool_call` 后目录也不可达。

## 修改检查清单

- 是否改变默认延迟名单？
- 是否让搜索修改了 eager tool map？
- 是否让 LOCAL 工具在注册期拍死 context-aware schema？
- 是否改变 `tool_search` / `tool_describe` / `tool_call` 的职责边界？
- 是否同步子 Agent 过滤和防递归测试？
