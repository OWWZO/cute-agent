---
title: 工具调用回放投影器注册表契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain ledger replay projector registry
source_zread:
supersedes:
superseded_by:
---

# 工具调用回放投影器注册表契约

## 适用范围

`ToolInvocationProjectorRegistry` 决定每条 tool invocation 在历史回放中用哪个 projector、落到哪个 task group，以及如何回填持久化 HITL 状态。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/ToolInvocationProjectorRegistry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/support/PersistedYieldLookup.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/AskUserQuestionToolInvocationProjector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/RequestDesktopControlToolInvocationProjector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/CanvasPublishToolInvocationProjector.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/askuser/AskUserQuestionToolInvocationProjectorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/desktopcontrol/RequestDesktopControlToolInvocationProjectorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/DeepSearchToolInvocationProjectorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/projector/impl/AbstractToolInvocationProjectorMissingLinkTest.java`
- 已知漂移：
  - `docs/architecture/agent-stream-accumulator-contract.md` 只列出注册表为代码入口。

## 选择规则

- 按 `tool_name` 选择 projector。
- 多个 projector 匹配同一工具名时取第一个并 warn。
- 没有专用 projector 时走 default。

## 分组规则

- 孤儿 invocation 单独开 task group，不能硬塞进相邻任务。
- `planning` 是特殊场景，可复用已有任务分组。
- 回放要保留 tool item 与 invocation 的父子关系。

## 持久化 HITL 回填

- AskUserQuestion 与 DesktopControl 通过 `PersistedYieldLookup` 回填持久化状态。
- 回放不能把历史卡片展示成“仍等待用户”，除非持久化状态确实未决。
- Canvas 失败调用不能回放成发布成功。

## 关键不变量

- projector 选择确定且可诊断。
- 默认 projector 保证未知工具不丢。
- 孤儿关系不能污染已有任务。
- HITL 回放以持久化状态为准。
- 失败工具不能美化成成功。

## 变更记录

- 2026-11-29：根据第 37 轮只读审计新增。
