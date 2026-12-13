---
title: 子 Agent 定义种子与前向迁移契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: subagent seed data + forward-only migrations
source_zread:
supersedes:
superseded_by:
---

# 子 Agent 定义种子与前向迁移契约

## 适用范围

`db/data.sql` 用 `INSERT IGNORE` 提供新库种子，但老库已经存在的子 Agent 定义不会被它更新。
因此当工具白名单、提示词或使用场景变化时，必须同时提供前向迁移，把老库推进到新语义。

## 当前契约

- 种子是新库基线：例如 `doc-writer` 与 `data-analyst` 的提示词、工具白名单来自 `db/data.sql`。
- 前向迁移是老库升级路径：`20261124_remove_retired_tools.sql` 负责清理退役工具、补充新工具、同步提示词。
- 只写 `INSERT IGNORE` 不算完成迁移；老库会静默保留过期的工具白名单与提示词。
- 迁移必须幂等：重复运行不能重复追加工具，也不能把已经删除的工具重新加回来。

## 退役工具清理

迁移中的 `scrub_retired_tools` 遍历 `ai_agent_sub_agent_definition.allowed_tools_json`：

- 清理 retired 列表中的旧工具名，例如 TaskOutput、dataprep 系列、旧 docread 处理器、data_analysis、docgen 六工具。
- 使用 `JSON_SEARCH` 定位路径后 `JSON_REMOVE`，并用 `JSON_CONTAINS` 循环处理重复项。
- `_` 和 `%` 必须转义，否则 `data_analysis` 会误删同形名字。
- 游标循环内每次成功取到行都要把 `done` 清零，避免内层 SELECT 影响外层循环结束判断。
- 空数组表示“明确没有工具”，不能写成 NULL 把权限扩大为允许全部。

## 前向回填

- `data-analyst` 缺失 `get_data` 时追加。
- `doc-writer` 只保留代码/Skill 生成工具；旧 `html_processor` 已退役，不再回填。
- 两个 Agent 的 `when_to_use` 与 `system_prompt` 用迁移同步到与种子一致。
- 提示词字面量在迁移和 `db/data.sql` 中重复维护；修改种子时必须同步迁移。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| 种子只服务新库 | 老库升级必须依赖前向迁移 |
| 迁移幂等 | 重复执行不改变结果 |
| 空数组是拒绝所有工具 | 不能退化成 NULL 或全允许 |
| 白名单变化要同步提示词 | 否则 Agent 会描述自己已无权的工具 |
| 字面量双写要同步 | `db/data.sql` 与迁移文件保持一致 |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/db/migrations/20261124_remove_retired_tools.sql`
  - `Cute-agent-app/src/main/resources/db/data.sql`
  - `docs/reference/subagent-definition-admin-contract.md`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentDefinitionRepositoryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDefinitionToolNameContractTest.java`
- 修改检查清单：
  - 是否同时更新新库种子和老库迁移？
  - 是否保持 JSON 工具名精确匹配？
  - 是否保留空数组语义？
  - 是否同步提示词和 `when_to_use`？

## 变更记录

- 2026-11-29：第 39 轮审计补充种子数据与前向迁移边界。
