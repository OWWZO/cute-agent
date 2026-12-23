---
title: 正式设计记录索引
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-23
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
| 0004 | accepted | [原生工具统一 snake_case 与旧名 alias 边界](0004-native-tool-snake-case-and-alias.md) | `Cute-agent-domain/.../runtime/tool/contract/ToolNameAliases.java`、`Cute-agent-app/src/main/resources/db/migrations/` | `docs/plans/archive/2026-12/2026-12-22-tool-contract-alignment-and-naming-plan.md` | 2026-12-22 |
| 0005 | proposed | [平台目标架构与分阶段演进](0005-agent-platform-target-architecture.md) | `Cute-agent-app/src/main/resources/db/schema.sql`、`docker-compose.yml` | [产品演进路线](../product/product-evolution-review.md) | 2027-01-23（暂定） |
| 0006 | proposed | [Java Agent、Python 文件服务与算力沙箱共享工作区](0006-shared-sandbox-workspace.md) | `cute-tool/cute_tool/tool/e2b_sandbox_backend.py`、`docker-compose.yml` | [平台提案第 2、3 阶段](0005-agent-platform-target-architecture.md) | 2027-01-23（暂定） |
| 0007 | proposed | [分层工作区、算力池与版本化执行架构](0007-layered-workspace-and-sandbox-architecture.md) | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/`、`cute-tool/cute_tool/tool/user_sandbox_manager.py` | [共享工作区与平台演进](0006-shared-sandbox-workspace.md) | 2027-01-23（暂定） |

新建 RFC 时按 `docs/DOCUMENTATION.md` 的“RFC / ADR 规范”补齐编号、状态、关联路径和复审日期。
