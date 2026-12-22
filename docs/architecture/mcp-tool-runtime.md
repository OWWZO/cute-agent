---
title: 工具、MCP 与 Code Mode 运行时
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: 86e17304
scope: tool runtime + mcp + skill + code mode
source_zread:
supersedes:
superseded_by:
---

# 工具、MCP 与 Code Mode 运行时

## 它解决什么问题

本文说明 Agent 的工具不是一次性 function call，而是一套运行时：工具集合按 Agent 类型装配，MCP 工具动态注册并冷却探测，工具结果统一格式化并受 token 预算约束，Code Mode 则提供受限脚本化调用能力。

## 当前系统怎么做

`AgentToolCollectionFactory` 按 ReAct / PlanSolve 场景构造 `ToolCollection`，并对子 Agent、技能视图、session scope 做过滤。`ToolExecutionPipeline` 负责执行工具，MCP 工具失败时进入冷却探测规则；单任务调度、异常吞噬与关闭清理见 `docs/reference/mcp-cooldown-probe-scheduler-contract.md`。

MCP 的核心在 `McpRegistry`：它加载配置、刷新单个服务、列出全局或指定 mcpIds 的工具/资源/prompt，并把工具转成 Spring AI `ToolCallback`。`McpClientFactory` 负责创建 SSE、stdio、streamable HTTP 三类 runtime。

MCP 预热按服务分别发现 `tools/list`、`resources/list` 和 `resources/templates/list`，结果按 `mcpId` 缓存在 `toolCache` / `resourceCache` / `resourceTemplateCache`。资源模板只在服务声明 `resources` 能力时拉取，支持 cursor 分页和重复 cursor / 页数保护；服务未实现模板方法或调用失败时降级为空列表，不影响工具预热和静态资源列表。模型侧通过 `list_mcp_resource_templates` 查看 `uriTemplate`，填入参数生成具体 URI 后再调用 `read_mcp_resource` 读取内容；模板本身不承载内容，也不新增执行型 MCP 方法。

工具名是 `mcp__{serverKey}__{tool}`，其中 `serverKey` 经 `McpToolNamePolicy.normalizeSegment` 归一化为 ASCII 片段：非 `[a-zA-Z0-9_-]` 替换为下划线、折叠连续下划线、去掉首尾下划线；纯中文名这类归一化后为空的片段回退成稳定哈希（如 `sjxj4dp`）。因此 FQ 名只用于路由，不能反解展示名。可读服务名（配置里的 `mcpName`）随 `McpToolInfo.serverName` / `McpServerDescriptor.serverName` 传递，并写入工具行 `input.__mcpServerName`；工具说明写入 `input.__toolDescription`，两者都只用于前端卡片，不进入模型参数。

原生工具与 MCP 工具命名边界（2026-12-22）：原生工具对外 canonical 名称统一为 snake_case（如 `tool_search`、`tool_describe`、`tool_call`、`list_mcp_resources`、`list_mcp_resource_templates`、`read_mcp_resource`）；旧 PascalCase 名称只在入口和读取边界经 `ToolNameAliases` 归一化，不保留双注册或旧执行链路。外部 MCP 工具继续使用 `mcp__server__tool`，不参与原生工具改名，也不会被别名层改写。

MCP 调用的返回值由 `McpToolResultFormatter` 统一转成 `ToolResultPayload`，不再把 `CallToolResult` 压成单个字符串。模型侧 `modelContent` 保留全部 `content` 块：文本块原样保留，图片块转成 `ImageBlock`（data URL），音频输出占位文本，`EmbeddedResource` / `ResourceLink` 输出资源 JSON；存在非空 `structuredContent` 时追加 `Structured content:` 段落，文本与 `structuredContent` 同时返还，不做二选一。只有多个纯文本块时才用空行合并为单一文本。错误结果标记 `failed=true`，模型侧加 `MCP tool returned an error:` 前缀。

面向账本和前端展示的 `toolResult` 只保存可读文本（优先文本块，其次格式化 `structuredContent`，图片只留占位，不把 base64 铺进展示面）。Spring AI 兼容入口 `RegistryBackedToolCallback` 从 `modelContent.text()` 取文本；MCP InputRequired 续跑由 `AskUserResumeApplicationService` 按 `ModelContent` 写回工具消息，保留图片等内容块。

工具结果通过 `ToolObservationFormatter` 统一格式化。它的重要性不在“拼字符串”，而在于控制模型看到什么：成功/失败、结构化结果、截断、敏感信息、预算占用都在这里收敛。

Code Mode 由 `GraalJsCodeModeExecutor` 执行，`WorkspaceCodeCapability` 暴露受限的 workspace 读写能力。它不是任意 JS 沙箱逃逸通道，而是受 properties、workspace root、intent 记录约束的受控执行面。

## 模块边界

- `Cute-agent-domain/.../runtime/tool/`：内建工具、工具格式化、工具状态。
- `Cute-agent-domain/.../runtime/tool/factory/AgentToolCollectionFactory.java`：工具集合装配与过滤。
- `Cute-agent-domain/.../runtime/agent/ToolExecutionPipeline.java`：执行与失败处理。
- `Cute-agent-infrastructure/.../mcp/`：MCP registry、client、transport、model，含 `McpCooldownProbeScheduler.java` 与 `McpCooldownManager.java`。
- `Cute-agent-infrastructure/.../codemode/`：受限脚本执行。
- `docs/code-mode.md`：Code Mode 专题说明。
- `docs/reference/tools-and-subagents.md`：工具和子 Agent 的参考索引。

## 主调用链

1. Agent 启动时，`AgentToolCollectionFactory` 根据 AgentContext 和 command 构造工具集合。
2. 模型输出 tool call。
3. `ToolExecutionPipeline` 解析分发：`tool_call` 先按 canonical 名称解包（旧 `ToolCall` 只在入口 alias 归一）——桥工具拒绝、直连工具直接转发、deferred 工具按 catalog 校验；账本和事件都使用解析后的真实 canonical 工具名。
4. 若是 MCP 工具，调用落到 `McpRegistry.callTool` / `executeTool`，由对应 client runtime 发到外部服务；返回的 `CallToolResult` 经 `McpToolResultFormatter` 转成 `ToolResultPayload`（保留模型内容块与展示文本）。
5. 工具结果进入 `ToolObservationFormatter`，按工具名和失败状态格式化。
6. 格式化结果写回模型上下文，同时投影为 SSE / timeline 事件供前端展示。
7. 若失败触发 MCP 冷却，`McpRegistry` 与相关测试约束后续可见性和探测频率。
8. Code Mode 工具把脚本交给 `GraalJsCodeModeExecutor`，脚本只能通过 `WorkspaceCodeCapability` 访问工作区能力。
9. Code Mode 内部 capability 不写独立 tool invocation，只保留外层 `code_mode` 一行；
   内部命令失败记在结果的 `failed_calls` / `failures` 里，不改外层 `ok`。

## 数据流 / 状态流

工具系统有几类状态：

- 注册表状态：哪些工具可用，哪些 MCP 服务启用。
- 能力快照状态：session 内可见哪些工具、资源、prompt。
- 冷却状态：MCP 失败后暂时不可用或进入探测。
- 输出状态：工具结果被格式化、截断、记录预算。
- 工作区状态：Code Mode 读写文件后的变更需要同步给主工作区。

## 关键不变量

- 子 Agent 只能看到过滤后的工具集合，不能继承父 Agent 的全部权限。
- 工具结果格式在实时流与回放中必须一致。
- MCP 失败不能无限重试，必须进入冷却或探测。
- MCP 模型返回值必须保留全部内容块与 `structuredContent`，不能只取第一段文本，也不能把图片 base64 铺进账本/前端展示文本。
- 工具输出预算不能无限增长。
- Code Mode 只能访问授权 workspace 能力，不能通过脚本绕出工作区。
- 账本 JSON 列只接受合法 JSON；Code Mode 的参数摘要不能写成 `{key=value}`。
- `tool_call` 转发直连工具后，账本/时间线必须显示真实 canonical 工具名（如 `workspace_read`），不能显示成 `tool_call`。
- 原生工具 canonical 名称统一 snake_case；旧名仅在 `ToolNameAliases` 中登记入口 alias，模型看不到旧名；MCP `mcp__server__tool` 命名保持不变。
- 新增工具名或别名时必须考虑 `tool_search` / `tool_describe` 的发现契约。

## 已知偏差

- `docs/host-script-unified-js-tool-design.md` 是设计演进材料，不应覆盖当前 Code Mode 实现。
- 有些工具测试位于 `Cute-agent-domain/src/test`，有些位于 `Cute-agent-app/src/test`；查找时不能只看一个模块。
- `WebFetchToolTest.java.disabled` 是禁用测试，不应当作当前保护网。

## 相关决策

- MCP registry 作为统一入口，避免每个工具自己管理连接。
- 工具输出统一格式化，避免每个工具自行决定模型可见文本。
- Code Mode 使用受控 capability 而非开放脚本环境。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpToolResultFormatter.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/GraalJsCodeModeExecutor.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ListMcpResourceTemplatesToolTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryResourceTemplateTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpToolResultFormatterTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipelineMcpCooldownTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/GraalJsCodeModeExecutorTest.java`
- 修改检查清单：
  - 是否影响工具可见性或子 Agent 白名单？
  - 是否改变工具结果的模型可见文本？
  - 是否影响 MCP 冷却、刷新或能力快照？
  - 是否保持实时流与回放一致？
  - Code Mode 是否仍能限制在 workspace 内？
