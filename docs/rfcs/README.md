---
title: 正式设计记录索引
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
scope: docs
source_zread:
supersedes:
superseded_by:
---

# 正式设计记录索引

RFC 使用轻量 ADR 规范，记录跨模块设计取舍；编号只增不改、不复用。

| ADR 编号 | 决策状态 | 标题 | 关联代码路径 | 关联计划 | 复审日期 |
|---|---|---|---|---|---|
| 0001 | accepted | [Execution Ledger 作为事实源](0001-execution-ledger-as-source-of-truth.md) | `Cute-agent-domain/.../ledger/`、`Cute-agent-infrastructure/.../repository/` | `docs/plans/active/2026-11-29-documentation-depth-and-evidence-plan.md` | 2026-11-29 |
| 0002 | accepted | [子会话回放边界](0002-child-session-replay-boundary.md) | `Cute-agent-domain/.../subagent/`、`Cute-agent-domain/.../inbox/` | `docs/plans/active/2026-11-29-documentation-depth-and-evidence-plan.md` | 2026-11-29 |
| 0003 | accepted | [双协议 fail closed](0003-dual-llm-protocol-fail-closed.md) | `Cute-agent-domain/.../runtime/CuteRuntimeDependencies.java`、`Cute-agent-infrastructure/.../mcp/` | `specs/031-dual-llm-protocol/quickstart.md` | 2026-11-29 |
| 0004 | accepted | [子 Agent 身份的唯一真相源](0004-subagent-identity-source-of-truth.md) | `Cute-agent-domain/.../subagent/SubAgentRunner.java`、`Cute-agent-domain/.../ledger/replay/`、`ui/src/utils/chat/agentPreviewIdentity.ts` | `docs/plans/active/2026-11-30-subagent-identity-preview-and-run-boundary-root-fix-plan.md` | 2026-11-30 |

新建 RFC 时按 `docs/DOCUMENTATION.md` 的“RFC / ADR 规范”补齐编号、状态、关联路径和复审日期。
