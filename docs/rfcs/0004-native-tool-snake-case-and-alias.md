---
title: 原生工具统一 snake_case 与旧名 alias 边界
type: decision
status: active
owner: wwz
created: 2026-12-22
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: domain + app + infrastructure + ui + docs
source_zread:
supersedes:
superseded_by:
---

# 原生工具统一 snake_case 与旧名 alias 边界

- ADR 编号：`0004`
- 决策状态：`accepted`
- 复审日期：`2026-12-22`

## 背景

同一项目内原生工具名存在 PascalCase（`Agent`、`TaskStop`、`WebSearch`）、snake_case
（`workspace_read`、`run_sql`）和 `_tool` 后缀（`image_generation_tool`）多种风格；
提示词、子 Agent 配置、数据库种子/账本、回放投影和前端映射各自维护一套名称，容易漏改。

## 决策

1. 原生工具对外 canonical 名称统一为 snake_case；模型看到的工具列表与 schema 只含 canonical 名称。
2. 旧名只在入口和读取边界通过 `ToolNameAliases` 显式映射归一化，不保留双注册、双 schema 或旧执行链路。
3. 外部 MCP 工具继续使用 `mcp__server__tool`，不参与原生工具改名。
4. 历史账本与子 Agent 配置中的已知旧名由 `20261222_tool_name_snake_case.sql` 幂等迁移；未知名称不改。
5. `image_generation_tool` / `multimodalagent_tool` 作为持久化工具名一起迁移，下游结果、持久化和回放字段兼容不变。

## 备选方案

1. 保留 PascalCase 与 snake_case 两套名称长期并行。
2. 只改 `getName()`，由调用方各自兼容旧名。
3. 统一包括 MCP 在内的所有工具名。

## 为什么选它

单一 canonical 名称降低提示词、配置、账本、回放与前端映射的维护成本；显式 alias 表让兼容边界可审计、可迁移，
又不会把旧名重新暴露给模型。MCP 名称由外部服务器契约决定，强行改名会破坏发现与路由。

## 后果与代价

- 历史会话中的旧工具名需要读取边界归一化或运行迁移脚本。
- 新工具必须使用 snake_case，且不得新增未登记的旧名分支。
- 契约 baseline、测试和文档中的工具名需要随本轮同步更新。

## 验证证据

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionUnknownToolHintTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDefinitionToolNameContractTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolContractCoverageTest.java`
- `ui/src/components/Dialogue/tools/toolRegistry.test.ts`

## 关联代码路径

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolNameAliases.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`
- `Cute-agent-app/src/main/resources/db/migrations/20261222_tool_name_snake_case.sql`

## 关联计划

- `docs/plans/archive/2026-12/2026-12-22-tool-contract-alignment-and-naming-plan.md`
