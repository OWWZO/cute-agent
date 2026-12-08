---
title: get_data 取数落盘与数据分析 Skill 链
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-07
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

主对话中的 `get_data` 还会把 Java 能确认的阶段通过同一条 Agent run SSE 投影成 `tool_call.dataQuery`：准备取数 → 生成 SQL → 执行查询 → 写入 CSV → 完成。`think` 是累计全文，前端替换而不是追加；`sql` 在执行阶段写入并在后续阶段保留。失败时发送 `failed` 阶段，并用 `failedPhase` 标出最后一个成功进入的节点。该阶段流不是第二条 SSE，也不把 `nl2sql` 暴露成模型工具。

右侧工作区用 `data-query` 面板消费同一张工具卡：阶段条、思考过程、生成的 SQL、复用 `DataChat` 的图表/表格/KPI、CSV 下载和预览截断提示都在这里。面板身份按 `toolCallId` 隔离；同一个 `get_data` 调用只自动打开一次，用户关闭后本轮不重复弹回。即使 CSV 已登记为 artifact，`get_data` 仍固定打开任务 tab，CSV 只作为面板内下载入口，避免自动跟随时绕过流式过程。

## 模块边界

- `domain/.../runtime/tool/common/GetDataTool.java`
- `domain/.../agent/rag/model/query/DataQueryPhase.java`
- `domain/.../agent/rag/model/query/DataQueryProgress.java`
- `domain/.../agent/rag/model/query/DataQueryProgressListener.java`
- `ui/src/components/ActionPanel/DataQueryPanel.tsx`
- `ui/src/components/ActionPanel/dataQueryModel.ts`
- `runtime/skills/data-analysis/SKILL.md`
- `Cute-agent-app/src/main/resources/db/migrations/20261124_remove_retired_tools.sql`
- `docs/reference/tool-catalog.md`
- `docs/architecture/workspace-and-artifacts.md`

## 主调用链

1. 模型调用 `get_data`。
2. 工具通过 `DataQueryProgressListener` 发送准备、生成 SQL、执行查询、写入 CSV 阶段；这些阶段复用 Agent run 的 `tool_call` 帧。
3. 工具执行查询，把结果落成 CSV，并把最多 200 行 / 20,000 字符的预览字段写入 `tool_result`。
4. CSV 注册为 workspace artifact；右侧 `data-query` 面板按 `toolCallId` 展示阶段、SQL、图表和下载入口。
5. 模型 observation 只保留紧凑字段；完整数据仍由 CSV 承载。
6. 模型调用 `code_execution` 读取 CSV。
7. data-analysis Skill 提供统计脚本和洞察步骤。
8. 分析结果再作为文件产物或文本结论返回。

## 关键不变量

- 大结果集不进入模型上下文。
- `tool_result` 只带预览，完整数据以 CSV 为准；预览上限为 200 行 / 20,000 字符；`truncated` 表示服务端已按 `maxRows` 截断。
- CSV 文件必须落在授权 workspace root。
- `get_data` 的阶段帧必须带真实 `toolCallId`；进度回调跨线程时要在工具执行线程先捕获来源。
- 右侧问数面板按 `toolCallId` 隔离，多个 `get_data` 不能串数据。
- `get_data` 的工具卡和面板失败时不能显示成功图表。
- retired tools 不能重新出现在白名单。
- Skill 脚本只消费已落盘数据，不绕过数据权限。
- artifact lineage 要保留到根 session。

## 已知偏差

- 工具目录中 `get_data` 只是一行入口；本文才是工作流边界。
- 旧“智能问数”独立整页状态机仍保留历史只读兼容；新建问数统一走主对话 `get_data`。

## 相关决策

- 用落盘 + 脚本替代上下文中数据分析。
- 用 Skill 替代固定 data_clean/data_merge 工具。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/GetDataTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java`
  - `ui/src/components/ActionPanel/DataQueryPanel.tsx`
  - `ui/src/components/ActionPanel/dataQueryModel.ts`
  - `runtime/skills/data-analysis/SKILL.md`
  - `Cute-agent-app/src/main/resources/db/migrations/20261124_remove_retired_tools.sql`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/GetDataToolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/rag/Nl2SqlQueryServiceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
  - `ui/src/components/ActionPanel/dataQueryModel.test.ts`
  - `ui/src/components/ChatView/streamState.test.ts`
  - `ui/src/components/ChatView/workspaceTabSentinel.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQueryExecutionAdapterTest.java`
- 修改检查清单：
  - 是否让大数据集回到模型上下文？
  - 是否重新启用 retired tools？
  - 是否影响 workspace 落盘或 artifact 归属？
  - 是否同步 data-analysis Skill？
