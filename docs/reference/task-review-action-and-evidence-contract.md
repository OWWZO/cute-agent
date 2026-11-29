---
title: Task Review 行动项与证据定位契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: action compiler + evidence index + developer action cards
source_zread:
supersedes:
superseded_by:
---

# Task Review 行动项与证据定位契约

## 它解决什么问题

本文说明 Task Review 怎样把失败签名变成可执行行动项，并从 `tool:<requestId>:<toolCallId>` 定位到原始工具输入输出。

## 适用范围

- 行动项聚合与 playbook。
- 复现步骤和测试计划。
- DeveloperActionCard 可复制 prompt。
- EvidenceInspectorDialog 证据定位。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/task_review/action_compiler.py`
  - `evals/agent/src/cute_evals/task_review/action_playbooks.py`
  - `evals/agent/src/cute_evals/task_review/evidence_index.py`
  - `ui/src/components/TaskReview/DeveloperActionCard.tsx`
  - `ui/src/components/TaskReview/EvidenceInspectorDialog.tsx`
  - `ui/src/components/TaskReview/NarrativeReportPanel.tsx`
- 保护测试：
  - `evals/agent/tests/test_task_review_evidence.py`
  - `ui/src/components/TaskReview/NarrativeReportPanel.test.tsx`

## 字段 / 契约来源

行动项按失败签名聚合，而不是逐条失败重复展示。每个行动项包含复现步骤、修复建议、测试计划和可复制给 Coding Agent 的文本。

证据索引使用 `tool:<requestId>:<toolCallId>` 定位原始工具调用，并把输入输出引用回报告。

## 默认值与不变量

- 行动项必须能回溯到失败签名和证据。
- 可复制 prompt 不能丢失引用路径。
- 证据定位不能跨 requestId / toolCallId 串位。
- 报告文本与卡片视图使用同一行动项数据。
- 自动修复建议不能伪装成已验证事实。

## 修改检查清单

- 是否改变失败签名聚合？
- 是否改变证据 id 格式？
- 是否影响前端卡片字段？
- 是否同步 evidence 测试？
