---
title: 工具 Observation 三通道与输出预算契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: tool observation formatter budget serializer
source_zread:
supersedes:
superseded_by:
---

# 工具 Observation 三通道与输出预算契约

## 适用范围

本文说明工具结果如何分成模型 observation、账本/前端完整结果与落盘续读信封三路，以及大输出如何有界展示。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationBudget.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationSerializer.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationBudgetTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationSerializerTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ToolLlmObservationRuntimeTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReactTruncatedToolCallTest.java`
  - `ui/src/components/Dialogue/tools/toolOutputLimit.ts`
- 已知漂移：
  - `docs/architecture/mcp-tool-runtime.md` 只写统一格式化的总原则。

## 三通道

- `llm_observe`：给模型的紧凑 observation，优先控制 token。
- `tool_result`：账本与前端保留的完整结果，不因模型预算而丢事实。
- `<persisted-output>`：超限正文写入 `.cute/observations` 后返回的可续读信封。

不同工具有 30KB / 20KB cap。超过 cap 时，序列化器先把文本落盘，再返回续读信封；落盘失败必须退回普通截断，不能让工具执行整体失败。

## 安全与失败投影

- 工具名写入落盘路径前必须清洗，防止路径逃逸。
- 状态感知工具即使 `ok=false`，也走专用失败投影，不能被普通失败文本吞掉。
- 截断必须可识别，模型与前端都要知道结果不完整。

## 前端展示

`toolOutputLimit.ts` 默认按 200 行做 head + tail 截断，避免长输出把工具卡撑爆。前端截断只影响展示，不修改账本中的完整结果。

## 关键不变量

- 模型预算不能破坏账本事实。
- 大输出落盘失败要有截断兜底。
- 路径必须由工具名安全构造。
- 状态感知失败要保留结构。
- 前端展示截断与模型 observation 是不同层。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
