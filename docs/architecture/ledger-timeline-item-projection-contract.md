---
title: Ledger Timeline Item 身份与回放装配契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain ledger timeline projection
source_zread:
supersedes:
superseded_by:
---

# Ledger Timeline Item 身份与回放装配契约

## 结论

`ai_agent_timeline_item` 是时间线的目录表：只保存稳定身份、父子关系和排序；正文、文件地址与终答载荷在回放时按 Ledger 事实补齐，不写第二套内容回目录表。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/LedgerTimelineProjectionWriter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemKey.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineFact.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/TimelineFactAssembler.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/timeline/LedgerTimelineProjectionWriterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemKeyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineFactTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjectionTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/TimelineFactAssemblerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/timeline/TimelineItemProjectionContractTest.java`
- 已知漂移：
  - `docs/architecture/timeline-render-contract.md` 负责前端渲染，不展开后端 committed item 身份。

## 稳定身份

`TimelineItemKey` 只从 Ledger 真实主键派生，禁止用 messageId、临时 UUID 或 SSE 序号兜底：

- LLM：`llm:<invocationId>`
- LLM reasoning：`llm:<invocationId>:reasoning`
- Tool：`tool:<toolCallId>`
- Artifact：`artifact:<artifactId>`
- Run final：`run:<requestId>:final`

数值主键必须为正，字符串主键不能为空；否则直接拒绝。

## 写入与回放

- 写入器按事实分组持久化目录行，并保持父子关系和排序键。
- 回放时 `TimelineFactAssembler` 按 artifactId 读取 artifact 事实，补齐 fileName、downloadUrl、previewUrl、mimeType、fileSize、storageKey、artifactRefs 等字段。
- run final 项按 requestId 读取 run 的 finalSummaryText，补齐 eventData。
- 可渲染 payload 必须是可写 map；只读 payload 会复制成 LinkedHashMap，保证幂等回放不写入失败。

## 关键不变量

- 目录表不保存第二份业务正文。
- itemId 是稳定 Ledger 身份，不是临时流式 id。
- artifact 与 final 的载荷按事实回填。
- 父子 toolCallId 从 `tool:` 前缀 itemId 反解。
- 回放重复执行不能修改只读 payload。

## 变更记录

- 2026-11-29：根据第 37 轮只读审计新增。
