---
title: Agent 工具目录
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: runtime tools + mcp + skill + code mode
source_zread:
supersedes:
superseded_by:
---

`todo_write` 的整表替换与持久化边界见 `docs/reference/session-todo-contract.md`。

# Agent 工具目录

`web_search` 的 provider 顺序、凭证回退与结果契约见 `docs/reference/websearch-provider-routing-contract.md`。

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
- canonical 工具名由 `ToolNameAliases` 集中声明；工具实现与策略读取同一名称，避免工具类和规则形成反向依赖。
- 工具结果统一经 `ToolObservationFormatter` / `ToolObservationBudget` 处理成 `ModelContent` 有序内容块后进入模型；账本与前端继续拿完整 `tool_result`。
- 模型可见内容块支持 `text` / `image` / `file` / `video` / `resource_link`；`workspace_read` 读图、浏览器截图和图片生成会显式构造媒体块，其余工具默认是单个文本块。
- 每个本地工具仍必须登记文本投影器，新增工具必须同时登记投影器；媒体块由工具显式设置，不替代投影器覆盖契约。
- 每个工具通过 `BaseTool#contract(AgentContext)` 声明契约（只读/破坏性/并发安全/副作用范围/风险/预算/超时/取消/trace），由 `ToolContractRegistry` 补齐默认值；完整模型见 `docs/reference/tool-contract.md`。

## 默认 PlanSolve 白名单

稳定工具清单来自 `application.yml`、`application-prod.yml`、配置类和环境变量；`application-dev.yml` 本地可能存在但未跟踪，不作为稳定证据源：

`agent, todo_write, task_stop, agent_list, send_message, enter_plan_mode, exit_plan_mode, ask_user_question, tool_search, tool_describe, tool_call, list_mcp_resources, list_mcp_resource_templates, read_mcp_resource, workspace_read, workspace_list, workspace_glob, workspace_grep, workspace_write, workspace_edit, workspace_cd, code_mode, skill_view, skills_search, memory, session_search, image_ocr, get_ui_components`

## 工具族

### Agent 与任务控制

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `agent` | `common/AgentDispatchTool.java` | 派发子 Agent |
| `todo_write` | `common/planmode/TodoWriteTool.java` | 整表替换会话任务清单；详见 `docs/reference/session-todo-contract.md` |
| `task_stop` | `common/planmode/TaskStopTool.java` | `oneOf` 约束 `agent_id`（直接子 Agent）或 `session_id`（shell 会话）恰好二选一 |
| `agent_list` | `common/planmode/AgentListTool.java` | 只读按需查询当前 Agent 的直接子 Agent；保留原参数/返回/逻辑 |
| `send_message` | `common/planmode/SendMessageTool.java` | 给运行中的 Agent 排队/注入消息，或后台续跑已结束 Agent |
| `enter_plan_mode` / `exit_plan_mode` | `common/planmode/` | 进入/退出计划模式；`exit_plan_mode` 的 `plan` 必填 |
| `ask_user_question` | `common/planmode/AskUserQuestionTool.java` | HITL 提问 |
| `request_desktop_control` | `common/planmode/RequestDesktopControlTool.java` | 请求桌面控制 |

### Agent 派发与控制工具契约（ZCode 对齐）

- **Agent 参数**：`description` 与 `prompt` 必填，空 `description` 直接失败，不再用类型或默认文案兜底；`subagent_type` 可选，有运行时 `SubAgentRegistry` 时由注册表动态生成稳定排序的 `enum`，省略时使用 `general-purpose`；`run_in_background` 可选。
- **Agent 输出（模型可见）**：前台成功返回 `status: "completed"`、`content: [{ type: "text", text }]`、`totalToolUseCount`、`totalDurationMs`，有真实数据时附带 `totalTokens`；后台启动返回 `status: "async_launched"`、`isAsync: true`、`agentId`、`backgroundTaskId`、`childSessionId`。不再返回 `ok` / `tool` / `agentCreated` / `resumable` / `retryable` 或 `status: "running"`。
- **后台 ACK 时机**：`SubAgentRunner.launch` 按 `run_in_background` 分叉到 `run` 或 `start`；后台 `start` 必须等子会话落库、身份绑定并广播 `subagent_start` 后才返回 `async_launched`。
- **不写临时产物**：不创建 `cute-agents/<sessionId>/<agentId>/`，不写 `metadata.json` / `output.txt` / `task.output`，模型可见 JSON 与文本都不含 `outputFile` / `canReadOutputFile` / `output_file`；后台状态复用任务表、Session Inbox、SSE 和前端投影。
- **模型可见文本**：前台对齐 ZCode `completed` 文本（正文、`agentId` 提示和 `<usage>`，空输出用 `(Subagent completed but returned no output.)`）；后台对齐 ZCode 无文件分支，以 `Async agent launched successfully.` 开头并明确要求简报后结束本轮。
- **send_message**：`to` / `summary` / `message` 均必填；输出 `status`、`messageId`、`agentId`、`delivery`（`queued` / `steered` / `resumed_background`）、`message`，续跑时附 `taskId`；失败返回 `status: "failed"` 与 `error`。
- **task_stop**：模型 schema 用 `oneOf` 表达 `agent_id` 与 `session_id` 恰好二选一，不增加 `not`，也不暴露 `recursive`；旧 `task_id` 只作为 deprecated 输入 alias 在执行入口接受并记录 WARN 日志，不进入模型 schema；执行层保留二选一防御判断。停止子 Agent 返回 `message`、`agentId`、`task_type`；停止 shell 返回 `message`、`sessionId`、`task_type=local_shell`。
- **agent_list**：保留全部执行逻辑、参数与返回结构，仅在工具描述中说明“按需查询，不要为了等待后台结果反复轮询”；后台完成由通知独立承载。
- **工具卡展示归类**：只有 `agent` / `task` 带真实派发身份（`agentId` 或 `childSessionId`）时才投影为 `display.kind=agent`；`agent_list` 走 `list`，`task_stop` 走 `task_stop`；`send_message` 的 `queued` / `steered` / `resumed_background` / 失败统一投影为 `message`，由消息卡展示目标、摘要、正文与投递状态。
- `skills_search` / `list_data_sources` / `recall_schema` / `tool_search` / `list_mcp_resources` / `list_mcp_resource_templates` / `session_search` / `get_ui_components` 投影为 `list`；`get_model_schema` 投影为 `schema`；`tool_describe` 投影为 `describe`；`memory` 投影为 `keyvalue`；`run_sql` 投影为 `table`；`read_mcp_resource` 投影为 `read`；`image_generation` / `image_ocr` / `canvas_publish` 投影为 `artifacts`。参数与原始 JSON 只进二级「调用详情」，对象参数按字段展示。
- **Browser / 产物卡收敛**：`browser` / `agent_browser` 的 `args` 在投影层用 shell 引号规则拼成 CLI 命令；出参取 `stdout` / `stderr`，失败时优先解析 `detail.stderr` 中的 `error.message`，避免用户只看到 `opencli_execution_failed`；冷回放由 `BrowserToolInvocationProjector` 保留失败时的结构化 `tool_result`。图片生成卡只输出图片文件引用与预览 URL，前端在工具行下方渲染图片小窗，不显示“图片生成完成”文本；`image_generation` 回放把 `artifactRefs` 挂在 `tool_result` 事件上，刷新后产物卡不会丢 URL；任务预览点击生图工具行时，目录未命中会回退到 display 文件 URL 直接显示图片，tab 标题使用 `toolLabel` 显示“生成图片”；OCR 卡只投影识别文本，调用详情只保留 `file_path`；`canvas_publish` 等带顶层 `fileName` / `relativePath` 的产物工具会回填 `fileRefs`，不再把整段 JSON 当结果。旧 `Bash` 历史记录也按 `exec_command` 展示。
- `todo_write` 投影为 `todo`，`enter_plan_mode` 投影为 `plan_guidance`，`exit_plan_mode` 投影为 `plan`，`skill_view` 投影为 `skill`；`web_search` 投影为独立的 `web_search` 展示卡（折叠为「聚合检索「query」」+ 耗时，展开为站点标题 / 域名结果列表），`web_fetch` 投影为独立的 `web_fetch` 阅读卡（`阅读 <domain>` + 耗时，整段可点击新标签打开抓取 URL），`workspace_glob / workspace_grep / workspace_list` 仍投影为不可展开的 `search`。
- **Agent 通知**：完成/失败/停止通知使用无 `output-file` 的 ZCode `task-notification` XML，`<task-id>` 写 agentId，`<usage>` 内嵌 `subagent_tokens` / `tool_uses` / `duration_ms`。

`agent` 的同轮并行派发、同树存活与树深上限、后台任务结算细节见 `docs/architecture/runtime/subagent-spawn.md`。

### 工具发现与 MCP

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `tool_search` | `common/mcp/ToolSearchTool.java` | 搜索延迟工具/MCP 工具；eager 工具（如 `exec_command`/`code_execution`）不在延迟目录，0 匹配时回查 eager 名/描述与同义词（shell/bash/terminal→`exec_command`、python→`code_execution`），命中返回 `already_loaded_matches` 提示直接按名调用 |
| `tool_describe` | `common/mcp/ToolDescribeTool.java` | 描述工具 schema |
| `tool_call` | `common/mcp/ToolCallTool.java` | 调用延迟工具；直连工具自动转发，账本/时间线用真实工具名 |
| MCP 工具 | `mcp/model/`、`McpRegistry.java`、`McpToolResultFormatter.java` | 外部 MCP server 工具；`CallToolResult` 转 `ToolResultPayload` 时保留全部 content 块与 `structuredContent` |
| MCP resources | `common/mcp/ListMcpResourcesTool.java`、`ListMcpResourceTemplatesTool.java`、`ReadMcpResourceTool.java` | `list_mcp_resources` 列资源、`list_mcp_resource_templates` 列模板、`read_mcp_resource` 读内容；模板只提供 `uriTemplate`，模型填入参数生成具体 URI 后调用 `read_mcp_resource` |

**命名规则（2026-12-22）**：原生工具对外 canonical 名称统一为 snake_case（如 `agent`、`task_stop`、`web_search`、`image_generation`）；旧 PascalCase / `_tool` 名称只在入口和读取边界经 `ToolNameAliases` 归一化，不保留双注册、双 schema 或旧执行链路。外部 MCP 工具继续使用 `mcp__server__tool`，不参与原生工具改名。模型看到的工具列表和 schema 只含 canonical 名称。

- **MCP 模型侧结果**：`McpToolExecutor.callTool` / `resumeTool` 返回 `ToolResultPayload`。`McpToolResultFormatter` 保留全部 `content` 块（文本原样、图片转 `ImageBlock`、音频占位、嵌入资源、`ResourceLink`），非空 `structuredContent` 追加为 `Structured content:` 段落，与文本同时保留；纯文本块用空行连接；错误结果标记失败并加 `MCP tool returned an error:` 前缀，失败路径不保留二进制。
- **MCP 前端展示**：账本/前端 `toolResult` 只保存可读文本，不暴露图片 base64；`McpToolCall` 一级展示结果（compact 短文本直接显示，其余进入 ZCode 风格 `CodeBlock`，支持限高滚动、自动换行、复制，不按前 8 行截断），说明与参数收进二级“调用详情”。

### 工作区与代码

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `workspace_read` | `workspace/WorkspaceReadTool.java` | 读取工作区文本（`file_path/offset/limit`，token 上限与续读提示）；图片在模型 `supportsImage=true` 时返回 `ImageBlock` 原图媒体块，不做缩放/压缩；PDF/视频本轮明确拒绝 |
| `workspace_write` | `workspace/WorkspaceWriteTool.java` | 新建/整文件覆盖；先读后写，Home 模式经 Home API 以已读 `version` 做 CAS，覆盖冲突 `write_file_stale` 要求重读；原子写、保留编码/换行、返回 `structuredPatch` |
| `workspace_edit` | `workspace/WorkspaceEditTool.java` | 局部字符串替换；先读后编辑、8 级匹配容错、`replace_all`、原子写、返回 `structuredPatch`；Home 模式冲突由 Python 重读重应用，耗尽报冲突副本 |
| `workspace_list` | `workspace/WorkspaceListTool.java` | 列目录 |
| `workspace_glob` | `workspace/WorkspaceGlobTool.java` | glob 匹配；全量收集后按 mtime 排序、跳过 VCS/符号链接/denylist、支持 `{a,b}`、不支持字符类 `[abc]`、返回 cwd 相对路径 |
| `workspace_grep` | `workspace/WorkspaceGrepTool.java` | 内容搜索；`pattern` 不 trim，Home 模式 Python ripgrep + Python fallback、本地降级 Java ripgrep/fallback，支持三种 `output_mode`、上下文、分页、`glob/type/multiline` |
| `workspace_cd` | `workspace/WorkspaceCdTool.java` | 切换当前会话 cwd（相对当前 cwd、Home 内已存在目录），持久化 `cwd_rel`，返回 `cwd/previousCwd/persisted` |
| `code_mode` | `codemode/CodeModeTool.java` | JavaScript 编排（仅 JS；内部命令失败只记录，不改外层状态） |
| `exec_command` | `common/shell/ExecCommandTool.java` | 启动 shell 会话；最多观察 `yield_time_ms`，未结束返回 `session_id` |
| `write_stdin` | `common/shell/WriteStdinTool.java` | 轮询增量输出、写 stdin 或向 idle PTY 继续发命令 |

### 工作区文件工具入参、出参与示例（2026-12-22，2026-12-29 切 Home API）

工作区文件工具统一使用严格输出 schema：成功业务字段之外的未知字段会被 schema 校验拒绝，顶层传输字段 `tool` / `ok` 允许存在但在模型可见文本中剥离。失败统一返回 `type=tool_error`、`tool`、`errorCode`、`message`、`suggestion`。旧 `path/start_line/line_count/matches/diff/patch` 不做兼容读，旧历史结果不迁移。

| 工具 | 必填入参 | 可选入参 | 成功出参（业务字段） | 常见错误码 |
|---|---|---|---|---|
| `workspace_read` | `file_path` | `offset`（`long`，>=0，默认第 1 行）、`limit`（`long`，>=1） | `text`: `type/filePath/homePath/content/numLines/startLine/totalLines/sizeBytes/bytesRead/truncated`，可选 `truncatedByTokenCap/partialViewNotice`；`image`: `type/filePath/homePath/base64/mimeType/originalSize/transformedSize/resized/compressed/compressionStrategy`，可选 `dimensions`；`file_unchanged`: `type/filePath/homePath` | `read_invalid_path`、`read_invalid_argument`、`read_file_not_found`、`read_path_is_directory`、`read_file_too_large`、`read_unsupported_encoding`、`read_unsupported_pdf`、`read_unsupported_video`、`read_output_too_many_tokens`、`read_io_error` |
| `workspace_write` | `file_path`、`content` | — | `type`（`create/update`）、`filePath`、`homePath`、`content`、`structuredPatch`、`originalFile`、`userModified` | `write_invalid_path`、`write_invalid_argument`、`write_symlink_refused`、`write_content_required`、`write_path_is_directory`、`write_file_not_read`、`write_file_stale`、`write_unsupported_encoding`、`write_io_error` |
| `workspace_edit` | `file_path`、`old_string`、`new_string` | `replace_all`（boolean，默认 `false`） | `filePath`、`homePath`、`oldString`、`newString`、`originalFile`、`structuredPatch`、`userModified`、`replaceAll`，可选 `matchStrategy`、`matchCandidateCount`、`casRetried`、`attempts` | `edit_invalid_path`、`edit_invalid_argument`、`edit_symlink_refused`、`FILE_NOT_EXIST`、`FILE_TOO_LARGE`、`FILE_UNSUPPORTED_ENCODING`、`FILE_NOT_READ`、`STALE_FILE`、`OLD_STRING_NOT_FOUND`、`AMBIGUOUS_REPLACE`、`NOTEBOOK_FILE` |
| `workspace_glob` | `pattern` | `path`（目录；缺省为当前 cwd） | `durationMs`、`numFiles`、`filenames`（cwd 相对）、`truncated` | `glob_invalid_pattern`、`glob_invalid_path`、`glob_invalid_argument`、`glob_io_error` |
| `workspace_grep` | `pattern` | `path`（文件或目录）、`glob`、`output_mode`、`-B`、`-A`、`-C`、`context`、`-n`、`-i`、`-o`、`type`、`head_limit`、`offset`、`multiline` | `mode`、`durationMs`、`numFiles`、`filenames`、`content`（content/count）、`numLines`、`numMatches`、`truncated`，可选 `appliedLimit`、`appliedOffset` | `grep_invalid_pattern`、`grep_invalid_path`、`grep_invalid_argument`、`grep_permission_denied`、`grep_io_error`、`grep_timeout`、`grep_cancelled` |

路径与语义补充：

- `workspace_write` / `workspace_edit` 可写虚拟 `skills/<name>/...`（映射全局技能库）；工作区外宿主绝对路径与写路径 symlink 拒绝。读路径会解析真实路径，工作区内 symlink 指向根外同样拒绝。
- `workspace_read` 超过 10MB 的显式范围读取使用流式增量解码；BOM 保留在内容中；CRLF 归一化为 LF 参与读取。
- `workspace_grep` 的 `context`/`-C` 有效时只传 `-C` 并忽略 `-A/-B`；`pattern` 不 trim；ripgrep 的 `glob` 支持空白/逗号拆分，fallback 将整个 `glob` 作为一个 pattern（已知毛病不修）；entries 保持搜索引擎顺序。
- Home 模式下 `workspace_read/list/write/edit/glob/grep` 经 `HomeFileClient` 调 Python Home API，Java 不本地执行；无 userId、自定义根或 client 不可用时过渡本地降级，阶段 6 删除。`workspace_cd` 与 `GET/PATCH /api/agent/workspace/cwd` 是 cwd 写入入口。

最小示例：

```json
{
  "tool": "workspace_read",
  "input": {"file_path": "src/a.txt", "offset": 1, "limit": 2},
  "output": {
    "type": "text",
    "filePath": "src/a.txt",
    "content": "line1\nline2",
    "numLines": 2,
    "startLine": 1,
    "totalLines": 2,
    "sizeBytes": 12,
    "bytesRead": 12,
    "truncated": false
  }
}
```

```json
{
  "tool": "workspace_edit",
  "input": {"file_path": "src/a.txt", "old_string": "line2", "new_string": "LINE2"},
  "output": {
    "filePath": "src/a.txt",
    "oldString": "line2",
    "newString": "LINE2",
    "originalFile": "line1\nline2",
    "structuredPatch": [
      {"oldStart": 1, "oldLines": 2, "newStart": 1, "newLines": 2,
       "lines": [" line1", "-line2", "+LINE2"]}
    ],
    "userModified": false,
    "replaceAll": false
  }
}
```

```json
{
  "tool": "workspace_glob",
  "input": {"pattern": "**/*.{ts,tsx}", "path": "src"},
  "output": {"durationMs": 4, "numFiles": 2, "filenames": ["src/a.ts", "src/b.tsx"], "truncated": false}
}
```

完整字段语义与引擎边界见 `docs/reference/workspace-browse-tool-contract.md`；与 ZCode 的有意差异见 `docs/architecture/known-drift.md`。

终端族工具卡展示：`exec_command` 投影为 `display.kind=exec_command`（执行命令）、
`write_stdin` 为 `write_stdin`（终端写入）、`code_execution` 为 `code_execution`
（运行 Python）、`code_mode` 为 `code_mode`（运行 JS）、`host_cli` 为 `host_cli`
（主机 CLI）。每个工具使用独立投影器和独立 kind，不再共用旧 `bash / command` 展示类型。
`code_execution` 保留原来的 Python 入参代码展示；出参只展示最终执行结果，直接接
`ExecuteOutput`，不额外展示标题、状态、截断或同步字段。投影层会从
终端族与 `browser` 工具卡优先展示模型填写的 `intent`（调用目的）；没有 `intent` 时
回退到命令 / 源码首行。摘要主文本在折叠与展开态都常驻，不随展开详情收回；展开区里的命令、代码与输出统一使用
`text-ui-caption`（13px）。
`code_execution` 的投影层会从
`code_mode` / `code_execution` 的结构化结果中提取 `stdout`、`stderr`、
`result`、`preview` 等最终文本，剥离 `exit_code`、`duration_ms`、`truncated`、
`hostExec*` 等包装字段，不把 JSON 信封直接展示给用户；`code_mode` 有主输出字段时
只展示该字段，不再铺开外层诊断字段。

Web 搜索卡：`web_search` 投影为 `display.kind=web_search`，字段为 `query`、`durationSec`、`hits[{title, url, domain, faviconUrl?, publishedDate?, imageUrls?}]`。前端 `WebSearchToolCall` 显示 `聚合检索「query」` 与耗时（展开后摘要仍常驻），展开后按左侧竖线导轨展示站点图标、带下划线的标题链接、灰色域名、有效发布时间短标签，以及最多 3 张 `imageUrls` 缩略图（点击新标签打开原图；未请求图片或无图时不显示图片墙）；不展示 `snippet`、`provider`、`reminder`、`author`、`timeFilter` 等原始字段，也不影响模型侧 observation。时间筛选与图片能力在模型侧 observation 顶层各显示一次（`Time filter` / `Image results`），每条结果展示 `Published`、有值时的 `Author` 与最多 6 条图片 URL；`ToolDisplayProjector` 只向卡片投影 `publishedDate/faviconUrl/imageUrls`。DeepSearch 投影为 `display.kind=deep_search`，携带 `query/stage/queries/chapters/sources/answer/chapterStreaming`；`report` 阶段保留累计 `queries/chapters/sources`，`ToolDisplayProjector` 递归展开嵌套 docs 来源，前端四段时间线（搜索方向、来源卡、章节进展、报告流式正文）均由 display 驱动。DeepSearch 来源卡片复用同一套站点图标回退与短日期标签，不展示 `author` / `timeFilter`；模型侧 DeepSearch observation 的 `## Sources` 在标题后附短年份，`unknown` 不伪造年份，报告文件名与落盘状态通过 `## Output File` 告知模型。
站点图标优先使用搜索源返回的 `faviconUrl`（Tavily / Exa / Brave）；源未提供或直链加载失败时回退后端 `GET /api/agent/favicon?domain={domain}`：后端先试根路径、再解析首页 `<link rel="icon">` / `apple-touch-icon` 声明的真实路径，最后回退常见路径，并校验图片魔数与体积；同域名并发请求共享一次解析，成功缓存 24 小时并落盘（`cute.favicon-cache-dir`，默认 `data/favicon-cache`），失败内存缓存 10 分钟。仍拿不到图标时前端回退为域名首字母圆标。

Web 抓取卡：`web_fetch` 投影为 `display.kind=web_fetch`，字段为 `url`、`domain`、`durationMs`。`url` 优先取结果里的最终 URL，回退到入参 `url / uri / target`；`domain` 由 URL 解析（转小写、去 `www.`、保留子域）；`durationMs` 取结果 `durationMs / duration_ms`。前端 `WebFetchToolCall` 展示外链图标 + `阅读 <domain>` + 外链图标，右侧显示耗时（`5800ms -> 5.8s`）；有 URL 时整段为 `<a target="_blank" rel="noopener noreferrer">`，点击直接打开抓取页面；不展示 `content`、`prompt` 等原始字段，失败时折叠行保留具体错误原因。

### Skill

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `skill_view` | `common/skill/SkillViewTool.java` | 查看 skill 内容；与观察文本投影共享 `ToolNameAliases.SKILL_VIEW` canonical 名称 |
| `skills_search` | `common/skill/SkillsSearchTool.java` | 搜索 skill |
| Skill loader | `tool/skill/` | 解析、校验、materialize、脚本发现 |

### 网络与搜索

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `web_search` | `common/WebSearchTool.java` | 多 provider 搜索；入参支持 `start_date/end_date` 精确日期（含边界，`start_date <= end_date`）与 `include_images`，域名过滤互斥；能力矩阵集中声明日期/图片/favicon/author/publishedDate；fallback 优先支持精确日期的 provider，`timeFilter` 如实标 `provider/query/unsupported`；去重优先 `canonicalUrl` 再 `normalizedUrl`；默认只返回 snippet 预览，不默认抓全文 |
| Web providers | `common/websearch/provider/` | AnySearch/Exa/LangSearch/Diffbot/Firecrawl/Brave/GPT/Grok/Tavily（Key / keyless）/DDGS/Exa MCP/Parallel MCP/Firecrawl Public |
| Python search backend | `cute-tool/.../search_component/core/` | `/web_search` 与 DeepSearch 共用 Java 同序 provider；默认 auto 顺序回退 |
| `web_fetch` | `common/WebFetchTool.java` | 网页抓取；JSON 按文本读取，HTML 下载失败或提取为空时按搜索优先级走 Exa/Tavily/Firecrawl/AnySearch/Diffbot/Tavily keyless/MCP/Jina 回退，PDF/Office/CSV 按对应格式子链回退；`autobots.autoagent.web_fetch.smart-extract=false` 时直接返回抓取正文，不再调用内部模型 |
| `deep_search` | `common/DeepSearchTool.java` | 深度研究；`query` 与 `reportFileName` 均必填，`reportFileName` 可省略 `.md`，系统自动补全后总长度不超过 20 个字符（含 `.md`） |
| `OutboundUrlGuard` | `domain/agent/security/OutboundUrlGuard.java` | SSRF 防护 |

### 文档与多模态

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `image_ocr` | `common/docread/ImageOcrTool.java` | 图片 OCR |
| 旧文档解析工具（PDF/Word/Excel 等，已退役） | — | 不再装配；文本与图片读取用 `workspace_read`，PDF/视频/notebook 仍后置，其余结构化文档由 `code_execution` / Skill 脚本处理 |
| `image_generation` | `common/ImageGenerationTool.java` | 图片生成；模型入参无 `mode`，`fileNames` 非空即图生图、为空即文生图，`maskFileNames` 必须配合 `fileNames` |
| docgen（已退役） | — | 由 `code_execution` / Skill 脚本生成文件替代，不再装配 |

### 数据与记忆

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `memory` | `common/MemoryTool.java` | 长期记忆工具入口；skip_memory 拒写并从子 Agent 工具池过滤 |
| `session_search` | `common/SessionSearchTool.java` | 会话记忆检索 |
| `list_data_sources` | `data/ListDataSourcesTool.java` | 取数目录工具：分页列出可查询模型（编码、名称、描述、列数），默认不带列名；需要字段时走 `get_model_schema` |
| `recall_schema` | `data/RecallSchemaTool.java` | 按自然语言问题召回相关模型与字段；只返回候选表、字段名、类型与模型总分，不生成 SQL，召回为空也不回退全量 schema |
| `get_model_schema` | `data/GetModelSchemaTool.java` | 按 `modelCode`（1～8 个）读取字段、口径、`metrics` 指标与双向 `joinHints`；默认 `detail=brief`；`detail=full&includeValues=true` 额外返回候选列的 top 值分布（有界采样） |
| `run_sql` | `data/RunSqlTool.java` | 执行 Agent 手写的只读 SELECT，落盘 CSV 并登记 artifact；校验只读、模型白名单、表数 ≤ 3、JOIN 白名单；`dryRun=true` 复用真实执行的静态校验与模型编码改写链路，再执行真实 `EXPLAIN`，只停在取数/CSV 写盘之前；支持 `metric:<code>` 占位符 |
| `DataAnalysisTool` | `common/DataAnalysisTool.java` | 已退役，不再装配；仅保留历史类与账本输出兼容 |

`list_data_sources` 是取数原子工具化的第一步：目录查询下推到 SQL，
每个 `modelCode` 只取最新一条并附带 `COUNT(DISTINCT column_id)`，
默认 `includeColumns=false`，避免几十张表的字段一次性进入模型上下文。
`recall_schema` 走 `DataAgentQueryService.recallModels`：只做 table_rag 召回并合并
`default_recall` 字段，召回为空直接返回空列表；不回退全量 schema。
`get_model_schema` 从 `chat_model_relation` 双向生成
`joinHints`（单模型最多 10 条），但提示不替代 `run_sql` 的 JOIN 白名单校验。
同一返回里的 `metrics` 来自 `chat_metric`（指标编码、口径公式、默认过滤、时间列），
写 SQL 时可引用 `metric:<code>`，由 `run_sql` 展开为 `(<formula>)`，
并在 SQL 未包含指标声明的 `default_filter` 时给出 `metricWarnings`。
`includeValues=true` 只对枚举倾向列（`few_shot` 非空、列名含
`status/type/level/channel/region/...`、或字符串类型）采样，每列最多 10 个值、
每模型最多 3 列、单次调用最多 10 列，单列失败只回 `valuesError`。
`run_sql` 复用 `Nl2SqlQueryService.queryData` 完成多模型表名重写、字段解析与行数控制；
模型编码按长度倒序改写，真实执行与 `dryRun` 共用同一条改写链路；
真实执行 SQL（物理表名）不回传给模型，模型只看列类型、预览行与 `csvPath`。
`dryRun=true` 的执行计划最多返回 20 行 / 4,000 字符；执行端口只拼接固定前缀
`explain `，不接受调用方传入 `EXPLAIN ANALYZE`。

`get_data` 已下线，不再装配到任何 Agent。`nl2sql` 仍保留 Python 端点代码，但 Java
不再调用；选表选列只走 `recall_schema`（table_rag），SQL 由 Agent 自己写。
Java 负责只读 SQL 校验、JDBC 执行、CSV 落盘与 artifact 登记。`run_sql` 结果只返回
预览（最多 200 行 / 20,000 字符）和紧凑 observation，完整数据以 CSV 为准。

### OpenUI 与 Canvas

| 工具/族 | 代码入口 | 作用 |
|---|---|---|
| `get_ui_components` | `common/openui/GetUiComponentsTool.java` | 无参返回组件索引；`names` / `query` / `category` 取完整定义 |
| `canvas_publish`（已摘除） | `common/canvas/CanvasPublishTool.java` | 已从模型工具表摘除、不再注册；实现与投影保留供历史回放 |
| OpenUI names | `common/openui/OpenUiToolNames.java` | 工具名常量 |

## 修改检查清单

- 新增工具时，先确定属于哪个工具族。
- 工具名必须是 snake_case；旧名只允许登记到 `ToolNameAliases`，不得新增双注册或旧 schema。
- 是否需要进入 PlanSolve 默认白名单？
- 是否需要进入子 Agent 可见白名单？
- 是否需要 `tool_search` / `tool_describe` 发现？
- **必须**补 `ToolObservationFormatter` 投影器：本地工具漏登记时 `ToolObservationCoverageTest` 会失败，工厂启动时也会 `log.warn`。外部 MCP / 动态工具不需要静态投影器，由 L0 信封剥离兜底。
- **必须**确认工具卡展示走 `ToolDisplayProjector`：新增工具要么落到已有 display kind
（`text/list/schema/describe/keyvalue/table/exec_command/write_stdin/code_execution/code_mode/host_cli/file_diff/read/browser/deep_search/agent/artifacts/mcp`），要么显式
  使用 `text`；前端不得再从 `tool_result` 原文猜卡片类型。MCP 工具名必须保持
  `mcp__{server}__{tool}`。
- **必须**补 `contract(AgentContext)` 声明；`ToolContractCoverageTest` 会校验契约完整性、预算值与 Plan Mode 一致性。
- 核心工具需在 `ToolOutputSchemas` 补 `outputSchema`，并在 `ToolOutputSchemaTest` 增加代表性返回样例。
- 是否补保护测试和本目录？

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL。**预览读票不过期**（王指令，2026-12-30）：`preview`/`file_preview` 票不写 `exp`、Python 验票跳过 `exp` 校验，历史已过期的预览链接同样放行；签名、kind、owner 与路径绑定照旧校验，无票/错票仍拒绝，无票无登录返回 401。上传票（一次性消费）与 `file_download` 票保持 900s 过期。`POST /api/agent/file/transfer/preview-url` 仍保留，给无票相对路径换带票 URL。安全口径：预览链接泄露即长期可读所绑文件（只读、只绑单个 owner+homePath 或 requestId+fileName），撤销只能轮换共享密钥（全部票据失效、需重启双端）或删/移文件。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
