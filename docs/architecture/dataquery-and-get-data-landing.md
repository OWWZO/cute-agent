---
title: get_data 取数落盘与数据分析 Skill 链
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: get_data + csv landing + data-analysis skill + retired tools
source_zread:
supersedes:
superseded_by:
---

# get_data 取数落盘与数据分析 Skill 链

## 它解决什么问题

本文说明新的取数工作流：数据不直接塞进模型上下文，而是由 `get_data` 落成 CSV，再由 `code_execution` 读取分析；旧的 `data_clean`、`data_merge` 等工具已下线，相关能力由 Skill 脚本承担。

## 当前系统怎么做

`GetDataTool` 负责查询并落盘，产物进入 workspace/artifact 体系。模型只拿到文件引用和摘要，不直接承载完整数据集。`runtime/skills/data-analysis/SKILL.md` 定义统计洞察脚本。迁移 `20261124_remove_retired_tools.sql` 清理旧工具配置，避免工具白名单继续暴露 retired tools。

## 模块边界

- `domain/.../runtime/tool/common/GetDataTool.java`
- `runtime/skills/data-analysis/SKILL.md`
- `Cute-agent-app/src/main/resources/db/migrations/20261124_remove_retired_tools.sql`
- `docs/reference/tool-catalog.md`
- `docs/architecture/workspace-and-artifacts.md`

## 主调用链

1. 模型调用 `get_data`。
2. 工具执行查询，把结果落成 CSV。
3. CSV 注册为 workspace artifact。
4. 模型调用 `code_execution` 读取 CSV。
5. data-analysis Skill 提供统计脚本和洞察步骤。
6. 分析结果再作为文件产物或文本结论返回。

## 关键不变量

- 大结果集不进入模型上下文。
- CSV 文件必须落在授权 workspace root。
- retired tools 不能重新出现在白名单。
- Skill 脚本只消费已落盘数据，不绕过数据权限。
- artifact lineage 要保留到根 session。

## 已知偏差

- 工具目录中 `get_data` 只是一行入口；本文才是工作流边界。

## 相关决策

- 用落盘 + 脚本替代上下文中数据分析。
- 用 Skill 替代固定 data_clean/data_merge 工具。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/GetDataTool.java`
  - `runtime/skills/data-analysis/SKILL.md`
  - `Cute-agent-app/src/main/resources/db/migrations/20261124_remove_retired_tools.sql`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/GetDataToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQueryExecutionAdapterTest.java`
- 修改检查清单：
  - 是否让大数据集回到模型上下文？
  - 是否重新启用 retired tools？
  - 是否影响 workspace 落盘或 artifact 归属？
  - 是否同步 data-analysis Skill？
