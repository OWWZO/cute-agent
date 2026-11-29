---
title: WebSearch 多 Provider 路由契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: WebSearchTool provider routing and credential fallback
source_zread:
supersedes:
superseded_by:
---

# WebSearch 多 Provider 路由契约

## 它解决什么问题

说明 WebSearch 工具如何在 Grok、GPT、Exa、Tavily、Brave 之间选择 provider、处理凭证缺失和失败续试，并把搜索结果规范成统一结构。

## 适用范围

- `WebSearchTool`。
- `autobots.autoagent.web-search.*` 配置。
- Provider 搜索结果解析与引用输出。
- 搜索工具的保护测试。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebSearchTool.java`
  - `Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/WebSearchProperties.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ShellAndWebSearchToolTest.java`

## 字段 / 契约来源

`WebSearchProperties` 的 prefix 是 `autobots.autoagent.web-search`，yml 中可以写 `web_search`，relaxed binding 会归一化。

`mode` 支持 `auto`、`grok`、`xai`、`gpt`、`openai`、`exa`、`tavily`、`brave`、`disabled`。`auto` 时只加入具备凭据的 provider，按 Grok → GPT → Exa → Tavily → Brave 顺序尝试；强制模式只尝试指定 provider，缺少配置时直接报未配置。

结果 data 包含 `tool`、`ok`、`query`、`provider`、`durationSec`、`hits` 和引用提示；存在 summary 时也返回 summary。

## 默认值与不变量

- `mode` 默认 `auto`。
- Grok 没有独立 key 时回退 `llm.default` / `llm.settings`。
- 非 Grok 模型不能误发 Grok 搜索参数。
- `allowed_domains` 与 `blocked_domains` 不能同时使用。
- provider 失败的续试不能污染已成功结果。
- 最终回答需要带 markdown 链接的 Sources 段。
- 所有 provider 都不可用时返回明确“未配置”错误，而不是空成功。

## 修改检查清单

- 是否改变 provider 顺序或强制模式别名？
- 是否改变凭证回退？
- 是否同步 provider 请求/响应解析？
- 是否保持域名过滤互斥？
- 是否补充 provider 优先级测试？
