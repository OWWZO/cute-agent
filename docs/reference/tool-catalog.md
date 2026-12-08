---
title: Agent 工具目录
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: runtime tools + mcp + skill + code mode
source_zread:
supersedes:
superseded_by:
---

`TodoWrite` 的整表替换与持久化边界见 `docs/reference/session-todo-contract.md`。

# Agent 工具目录

WebSearch 的 provider 顺序、凭证回退与结果契约见 `docs/reference/websearch-provider-routing-contract.md`。

## 它解决什么问题

本文列出 Agent 运行时可装配的主要工具族、工具名来源、配置入口和代码位置。它不是逐个参数的 API 文档，而是“项目有哪些工具、分别在哪、属于哪一层”的目录。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
  - `Cute-agent-app/src/main/resources/application.yml`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationBudgetTest.java`

## 工具装配规则

- 工具由 `AgentToolCollectionFactory` 按 ReAct / PlanSolve / 子 Agent 场景装配。
- 配置中的 `plan-solve-main-tool-list` 给出主 PlanSolve Agent 默认工具白名单。
- 子 Agent 使用 `SubAgentToolFilter` 和 `SubAgentSessionToolScope` 再过滤，不能继承父 Agent 全部工具。
- 工具结果统一经 `ToolObservationFormatter` / `ToolObservationBudget` 处理后进入模型和前端。

## 默认 PlanSolve 白名单

稳定工具清单来自 `application.yml`、`application-prod.yml`、配置类和环境变量；`application-dev.yml` 本地可能存在但未跟踪，不作为稳定证据源：

`Agent, TodoWrite, TaskStop, AgentList, SendMessage, EnterPlanMode, ExitPlanMode, AskUserQuestion, ToolSearch, ToolDescribe, ToolCall, workspace_read, workspace_list, workspace_glob, workspace_grep, workspace_write, workspace_edit, code_mode, skill_view, skills_search, memory, session_search, image_ocr, canvas_publish, pdf_reader, word_reader, html_processor, excel_reader, csv_processor, get_ui_components`

## 工具族

### Agent 与任务控制

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `Agent` | `common/AgentDispatchTool.java` | 派发子 Agent |
| `TodoWrite` | `common/planmode/TodoWriteTool.java` | 整表替换会话任务清单；详见 `docs/reference/session-todo-contract.md` |
| `TaskStop` | `common/planmode/TaskStopTool.java` | 停止任务 |
| `AgentList` | `common/planmode/AgentListTool.java` | 列出 Agent |
| `SendMessage` | `common/planmode/SendMessageTool.java` | 给运行中的 Agent 发消息 |
| `EnterPlanMode` / `ExitPlanMode` | `common/planmode/` | 进入/退出计划模式 |
| `AskUserQuestion` | `common/planmode/AskUserQuestionTool.java` | HITL 提问 |
| `RequestDesktopControl` | `common/planmode/RequestDesktopControlTool.java` | 请求桌面控制 |

`Agent` 的同轮并行派发、5 个直接子节点上限和 `status=rejected` 语义见 `docs/architecture/runtime/subagent-spawn.md`。

### 工具发现与 MCP

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `ToolSearch` | `common/mcp/ToolSearchTool.java` | 搜索延迟工具/MCP 工具 |
| `ToolDescribe` | `common/mcp/ToolDescribeTool.java` | 描述工具 schema |
| `ToolCall` | `common/mcp/ToolCallTool.java` | 调用延迟工具 |
| MCP 工具 | `mcp/model/`、`McpRegistry.java` | 外部 MCP server 工具 |
| MCP resources | `common/mcp/ListMcpResourcesTool.java`、`ReadMcpResourceTool.java` | 资源列表与读取 |

### 工作区与代码

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `workspace_read` | `workspace/WorkspaceReadTool.java` | 读取文件 |
| `workspace_write` | `workspace/WorkspaceWriteTool.java` | 写文件 |
| `workspace_edit` | `workspace/WorkspaceEditTool.java` | 编辑文件 |
| `workspace_list` | `workspace/WorkspaceListTool.java` | 列目录 |
| `workspace_glob` | `workspace/WorkspaceGlobTool.java` | glob 匹配 |
| `workspace_grep` | `workspace/WorkspaceGrepTool.java` | 文本搜索 |
| `code_mode` | `codemode/CodeModeTool.java` | 受限脚本执行 |
| `bash` | `common/shell/BashTool.java` | shell 执行 |

### Skill

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `skill_view` | `common/skill/SkillViewTool.java` | 查看 skill 内容 |
| `skills_search` | `common/skill/SkillsSearchTool.java` | 搜索 skill |
| Skill loader | `tool/skill/` | 解析、校验、materialize、脚本发现 |

### 网络与搜索

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `WebSearchTool` | `common/WebSearchTool.java` | 多 provider 搜索 |
| Web providers | `common/websearch/provider/` | AnySearch/Exa/LangSearch/Diffbot/Firecrawl/Brave/GPT/Grok/Tavily（Key / keyless）/DDGS/Exa MCP/Parallel MCP/Firecrawl Public |
| Python search backend | `cute-tool/.../search_component/core/` | `/web_search` 与 DeepSearch 共用 Java 同序 provider；默认 auto 顺序回退 |
| `WebFetchTool` | `common/WebFetchTool.java` | 网页抓取；JSON 按文本读取，HTML 422 走 Firecrawl/Jina Reader 回退，PDF/Office/CSV 按 provider 链回退 |
| `OutboundUrlGuard` | `domain/agent/security/OutboundUrlGuard.java` | SSRF 防护 |

### 文档与多模态

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `image_ocr` | `common/docread/ImageOcrTool.java` | 图片 OCR |
| `pdf_reader` | `common/docread/PdfReaderTool.java` | PDF 读取 |
| `word_reader` | `common/docread/WordReaderTool.java` | Word 读取 |
| `excel_reader` | `common/docread/ExcelReaderTool.java` | Excel 读取 |
| `csv_processor` | `common/docread/CsvProcessorTool.java` | CSV 处理 |
| `html_processor` | `common/docread/HtmlProcessorTool.java` | HTML 处理 |
| `ImageGenerationTool` | `common/ImageGenerationTool.java` | 图片生成 |
| docgen | `common/docgen/` | Document/Excel/Slides/Template 生成 |

### 数据与记忆

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `memory` | `common/MemoryTool.java` | 长期记忆工具入口 |
| `session_search` | `common/SessionSearchTool.java` | 会话记忆检索 |
| `get_data` | `common/GetDataTool.java` | 模型可见的自然语言取数工具；底层调用 Python `/v1/tool/nl2sql`，通过 Agent run SSE 展示准备、生成 SQL、执行查询、写入 CSV 阶段，并落盘 CSV |
| `DataAnalysisTool` | `common/DataAnalysisTool.java` | 已退役，不再装配；仅保留历史类与账本输出兼容 |

`get_data` 与 `nl2sql` 不是同一个模型工具：`get_data` 是前端时间线可见的工具卡，
`nl2sql` 是 Python 服务接口。模型只调用 `get_data`；Java 负责只读 SQL 校验、
JDBC 执行、CSV 落盘、artifact 登记和 `dataQuery` 阶段投影。工具结果只返回预览
（最多 200 行 / 20,000 字符）和紧凑 observation，完整数据以 CSV 为准。

### OpenUI 与 Canvas

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `get_ui_components` | `common/openui/GetUiComponentsTool.java` | 获取 UI 组件 |
| `canvas_publish` | `common/canvas/CanvasPublishTool.java` | 发布 HTML 预览 |
| OpenUI names | `common/openui/OpenUiToolNames.java` | 工具名常量 |

## 修改检查清单

- 新增工具时，先确定属于哪个工具族。
- 是否需要进入 PlanSolve 默认白名单？
- 是否需要进入子 Agent 可见白名单？
- 是否需要 ToolSearch / ToolDescribe 发现？
- 是否补 `ToolObservationFormatter` 格式化规则？
- 是否补保护测试和本目录？
