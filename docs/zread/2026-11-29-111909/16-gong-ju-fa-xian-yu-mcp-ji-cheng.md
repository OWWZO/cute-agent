---
title: 工具发现与 MCP 集成
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
当前页位于文档目录的「深入理解 → Agent 运行时核心 → 工具发现与 MCP 集成」。本页聚焦一个边界清晰的问题：系统如何把外部 MCP 服务发现为 Agent 可理解的工具元数据，如何在模型上下文成本与工具可用性之间做延迟加载，以及这些工具如何经过统一执行端口回到 MCP 注册中心完成调用。它会与 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md) 和 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 衔接，但只讨论工具发现、能力裁剪和 MCP 集成本身。Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java)

## 架构假设与核心抽象

可以把本模块理解为三层：**配置与连接层**负责把数据库中的 MCP 配置变成可用的 MCP 客户端；**发现与目录层**负责把远端 `tools/list` 结果转成领域侧 `McpToolInfo`，再放入一次性 `ToolCollection` 的能力快照；**桥接与执行层**负责让模型通过 `ToolSearch → ToolDescribe → ToolCall` 使用大量工具，同时把所有实际调用统一路由到 `McpToolExecutor`。这三层通过领域端口 `McpToolExecutor` 解耦，基础设施实现不会把 MCP SDK、Spring AI callback 或 WebClient 生命周期泄漏到领域层。Sources: [McpToolExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/port/McpToolExecutor.java)

阅读下图前，先记住两个名字：**eager 工具**是直接进入 `tools[]`、模型可直接 function call 的工具；**deferred 工具**只进入 `DeferredToolCatalog`，模型必须通过桥接工具发现和调用。`ToolCollection` 同时持有本地工具表、MCP 工具表和执行器，并在执行阶段统一解析真实工具。Sources: [ToolCollection.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java)

```mermaid
flowchart LR
    DB[(MCP 配置表)] --> Registry[McpRegistry]
    Registry -->|tools/list| MCPServer[(MCP Server)]
    Registry --> Cache[toolCache / resourceCache / capabilitySnapshots]
    Cache --> Factory[AgentToolCollectionFactory]
    Factory --> TC[ToolCollection]
    TC --> Eager[eager tools[]\nBaseTool + alwaysLoad MCP]
    TC --> Deferred[DeferredToolCatalog\nlocal + MCP]
    Deferred --> Bridge[ToolSearch / ToolDescribe / ToolCall]
    Eager --> Exec[ToolCollection.executeResolved]
    Bridge --> Exec
    Exec --> Port[McpToolExecutor]
    Port --> Registry
```

图中可以看到，发现并不是把远端工具永久“激活”：它只是填充一次请求的能力快照。`ToolCollection.executeResolved` 先做白名单校验，再按本地工具、eager MCP、deferred 条目的顺序查找真实工具；deferred MCP 最终仍回到 `McpToolExecutor.callTool`。Sources: [ToolCollection.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java)

## MCP 配置、连接与工具发现

MCP 配置通过管理接口维护，`/api/v1/admin/ai-client-tool-mcp` 提供创建、按 id 或 mcpId 更新、删除、按状态/传输类型查询、查询启用项等入口。这些配置是 `McpRegistry.reload()` 的输入：注册中心从仓储读取启用列表，同步下线项，预热新项，并发布不可变 `globalEnabledMcpIds` 快照。Sources: [AiClientToolMcpAdminController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientToolMcpAdminController.java)

`McpRegistry` 是领域端口的生产实现，同时实现 `McpToolExecutor` 与 `McpPromptCatalog`。它维护运行时缓存、工具发现缓存、资源发现缓存、资源能力缓存、初始化能力快照以及 `ToolCallback` 缓存；这些缓存共同避免每次请求都重新连接和列举远端能力。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

单个 MCP 服务的预热路径非常明确：构造 `McpServerDescriptor`，由 `McpClientFactory` 创建客户端运行时，调用 `discoverTools(runtime)` 拉取工具，发现资源和能力快照；若必需能力缺失则关闭运行时并进入冷却，否则先替换缓存再关闭旧连接，以避免并发读线程拿到已关闭的客户端。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

工具发现使用 MCP 同步客户端的 `listTools()`，并支持 cursor 分页；整个分页过程在同一个 `ReentrantLock` 内完成，避免复用客户端时不同请求交错。每个远端 `McpSchema.Tool` 会被转换为领域侧 `McpToolInfo`，再按 mcpId 写入 `toolCache`，`listToolsByMcpIds` 只是按 mcpId 聚合缓存结果。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

传输层支持三类协议：`sse`、`stdio`、`streamable_http`。`McpClientFactory` 按配置分派到不同运行时创建路径；`McpTransportFactory` 集中封装 WebFlux SSE、WebClient Streamable HTTP、STDIO 以及新版 MCP modern transport 的构建细节。Sources: [McpClientFactory.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java) Sources: [McpTransportFactory.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/transport/McpTransportFactory.java)

| 传输类型 | 客户端运行时策略 | 关键实现 |
|---|---|---|
| SSE | 基于 `baseUri + endpoint` 构建 WebFlux SSE transport，并创建共享运行时 | [McpClientFactory.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java) |
| STDIO | 初始化同步客户端、异步客户端和 modern 客户端；失败时立即关闭已创建资源 | [McpClientFactory.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java) |
| Streamable HTTP | 默认可预连接；预连接不兼容时按配置降级为按需连接 | [McpClientFactory.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java) |

`McpClientRuntime` 一个服务对应一个同步客户端，HTTP 传输还会保留独立 transport 的异步客户端；同一服务上的工具发现和执行统一串行，释放时按 modern subscription、modern transport、sync client、async client 的顺序幂等关闭。Sources: [McpClientRuntime.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientRuntime.java) Sources: [McpClientRuntime.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientRuntime.java)

## 工具命名、元数据与协议边界

远端工具在模型侧使用 FQ 名 `mcp__{server}__{tool}`，但 `tools/call` 仍使用服务端原始名。`McpToolInfo` 同时保存 `name`、`originalName`、`mcpId`、`serverKey`、参数 schema、描述、`alwaysLoad`、`searchHint` 以及只读/破坏性提示；`resolveWireName()` 决定真正发送给 MCP 服务的工具名。Sources: [McpToolInfo.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/McpToolInfo.java)

`McpToolNamePolicy` 负责规范化 server 与 tool 片段：非 `[a-zA-Z0-9_-]` 字符替换为下划线，连续下划线折叠，片段截断到 64 字符。这一策略保证 FQ 名稳定，但也明确说明 FQ 名不能反推出原始工具名，因此调用方必须保留 FQ 到 wire name 的映射。Sources: [McpToolNamePolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/McpToolNamePolicy.java)

`serverKey` 优先来自可读的 `mcpName`，否则回退到规范化的 `mcpId`；这直接影响 FQ 工具名和 ToolSearch 的来源分组。`buildDescriptor` 还会读取 `clientScope`、`requiredCapabilities`、`cooldownSeconds` 并注册 `list_changed` 回调，使单服务刷新可以被通知驱动。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

Spring AI 兼容路径没有绕过注册中心：`RegistryBackedToolCallback` 只缓存 `ToolDefinition`，实际 `call` 会回到 `McpToolExecutor.callTool`，并使用 `resolveWireName()` 发送原始工具名。Sources: [RegistryBackedToolCallback.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/adapter/RegistryBackedToolCallback.java) Sources: [RegistryBackedToolCallback.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/adapter/RegistryBackedToolCallback.java)

## 延迟发现：ToolSearch、ToolDescribe 与 ToolCall

`AgentToolCollectionFactory.attachMcpSurface` 是工具发现进入 Agent 运行时的核心入口。它调用 `discoverConfiguredTools()`，过滤被会话禁用的 MCP，并按 `alwaysLoad` 将工具分成 eager 可见集合与 deferred 候选集合。发现失败只降级远程工具，不阻断本地工具集合启动。Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java)

延迟模式由 `cuteConfig.getMcpToolSearchMode()` 控制。默认 `always`：只要存在 deferred 候选就启用延迟目录；`auto` 在候选数达到阈值时启用，默认阈值为 8；`standard`、`false`、`off` 则把所有 MCP 工具直接加入 eager 工具表。Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java)

| 模式 | 触发条件 | 结果 |
|---|---|---|
| `always` / 空配置 | deferredCount > 0 | 建立 `DeferredToolCatalog` 并注册三件套桥接工具 |
| `auto` | deferredCount ≥ 阈值，默认 8 | 工具较多时才启用延迟目录 |
| `standard` / `false` / `off` | 总是 | 不延迟，所有发现的 MCP 工具进入 `mcpToolMap` |

Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java)

延迟目录并不只服务 MCP。本地工具候选由 `LocalToolDeferralPolicy` 定义，包括文档生成、文档模板、Excel/Slides 生成、模板填充、主题设计、CSV/Excel/HTML/PDF 读取以及 `deep_search`。只有实际装配进当前 `ToolCollection` 的候选才会被移动到 catalog。Sources: [LocalToolDeferralPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/LocalToolDeferralPolicy.java)

`moveLocalDeferredTools` 从 eager `toolMap` 删除候选并生成 `DeferredToolEntry`，而 `DeferredToolCatalog.mcpEntry` 把 `McpToolInfo` 转成同一套目录条目。这样本地工具和 MCP 工具共享搜索、listing 和来源语义，但不会因搜索进入 `tools[]`。Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java) Sources: [DeferredToolCatalog.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java)

`ToolSearch` 只搜索目录，不激活工具，也不改变 eager map。它的 description 会拼接完整延迟目录清单，避免模型在看到工具名后错误声称工具不可用；搜索结果只包含 `name`、`source`、`source_name` 和截断到 400 字符的描述，不包含参数 schema。Sources: [ToolSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolSearchTool.java) Sources: [ToolSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolSearchTool.java)

搜索算法是轻量 BM25：支持 `select:name1,name2` 精确选择，支持关键词 token 化，中文会额外生成二元组；BM25 无结果时回退到工具名子串匹配；结果默认 5 条、最多 50 条。`availableSources()` 会在无词法匹配时返回已连接来源，帮助模型换关键词重试。Sources: [DeferredToolCatalog.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java) Sources: [DeferredToolBm25.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolBm25.java)

`ToolDescribe` 接收 ToolSearch 返回的精确工具名，拒绝桥接工具自身，并检查该名字是否属于本次 collection 的 deferred catalog。通过后返回完整 `parameters` schema；若工具不在目录中，则提示重新 ToolSearch，或如果它已在 `tools[]` 中则直接调用。Sources: [ToolDescribeTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolDescribeTool.java) Sources: [ToolDescribeTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolDescribeTool.java)

`ToolCall` 是 deferred 工具的唯一调用入口。`DeferredToolCall.resolve` 会拒绝空名称、桥接工具名、不在目录中的工具、非对象 `arguments` 以及缺失的 required 参数；解析成功后由 `ToolCollection.executeResolved` 执行真实工具。Sources: [ToolCallTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolCallTool.java) Sources: [DeferredToolCall.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java) Sources: [DeferredToolCall.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java)

如果模型绕过 `ToolCall` 直接调用 deferred 工具，`ToolCollection.execute` 会返回明确提示：该工具是 deferred，必须使用 `ToolCall(name + arguments)`，而不是直接 function call。Sources: [ToolCollection.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java)

下面的时序图描述一次典型的延迟 MCP 工具路径。它假设已经完成 MCP 预热，且工具因 `alwaysLoad=false` 或延迟模式进入 catalog。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

```mermaid
sequenceDiagram
    participant Model as LLM
    participant TS as ToolSearchTool
    participant TD as ToolDescribeTool
    participant TC as ToolCallTool / ToolCollection
    participant P as McpToolExecutor
    participant R as McpRegistry
    participant S as MCP Server

    Model->>TS: query
    TS-->>Model: name / source / short description
    Model->>TD: name
    TD-->>Model: full JSON schema
    Model->>TC: ToolCall(name, arguments)
    TC->>TC: resolve + required 参数校验
    TC->>P: callTool(McpToolInfo, args, toolCallId, listener, context)
    P->>R: callTool(mcpId, wireName, ...)
    R->>S: tools/call
    S-->>R: CallToolResult
    R-->>Model: formatted tool result
```

## 会话级能力裁剪

会话能力采用**差集语义**：系统只保存用户显式修改过的 skill/MCP 开关，未配置 override 的 MCP 默认全部启用。`SessionCapabilityService.capabilities` 把工具发现结果按 mcpId 去重，生成 UI 需要的 `CapabilityItem`，并对发现失败做空列表降级。Sources: [SessionCapabilityService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService.java) Sources: [ISessionCapabilityRepository.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/repository/ISessionCapabilityRepository.java)

UI 通过 `GET /api/agent/session/{sessionId}/capabilities` 读取能力列表，通过 `PUT` 传入 `{kind, refId, enabled}` 更新开关；前端服务层将 `kind` 限定为 `"skill" | "mcp"`。控制器把异常包装为标准 `Response`，仓储层将 enabled 以 1/0 存储。Sources: [AgentSessionCapabilityController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionCapabilityController.java) Sources: [sessionCapability.ts](ui/src/services/sessionCapability.ts) Sources: [SessionCapabilityRepository.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/SessionCapabilityRepository.java)

真正执行请求时，`PrepareAgentContextAssembly` 读取 disabled 集合并写入 `AgentContext.disabledMcpIds`；随后 `AgentToolCollectionFactory` 在发现后调用 `applySessionCapabilityFilter`，从 eager `mcpToolMap` 移除禁用 MCP，并从 deferred catalog 中过滤对应 MCP 条目。Sources: [PrepareAgentContextAssembly.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java) Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java)

## 执行、进度与失败语义

`McpToolExecutor` 只暴露领域需要的发现、调用、资源和刷新语义；带进度、带 toolCallId、带取消上下文以及以 `McpToolInfo` 为参数的调用，都通过默认重载逐步收敛到基础 `callTool`。这使 `ToolCollection` 不需要理解 MCP SDK。Sources: [McpToolExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/port/McpToolExecutor.java)

`McpRegistry.callTool` 在真正调用前再次懒加载 MCP，检查冷却状态，解析 wire name，并把 `McpProgressListener` 传递给执行策略。成功调用会清除冷却并取消冷却探测；`UserInputRequiredException` 和取消异常会原样上抛，普通异常则进入冷却并返回格式化错误结果。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

共享运行时适合 SSE 和 Streamable HTTP：若有进度监听和异步客户端，会注册 `McpProgressRouter` 并使用带 `progressToken` 的异步调用；否则在锁内使用同步客户端。STDIO 则采用短生命周期策略，每次调用创建临时运行时并在 finally 中关闭，避免 transport 复用后内部调度器失效或子进程泄漏。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java)

| 失败或边界 | 系统行为 | 依据 |
|---|---|---|
| MCP 发现失败 | 只降级远程工具，本地工具集合继续启动 | [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java) |
| MCP 预热失败 | 记录错误并进入冷却 | [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java) |
| 服务冷却中 | 返回 `MCP_COOLDOWN` 文本，提示 retry after | [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java) |
| 缺少 required 参数 | 不调用工具，返回 schema 和 hint | [DeferredToolCall.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java) |
| 会话禁用 MCP | eager 和 deferred 两条路径都被过滤 | [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java) |

## 资源、Prompt 与前端呈现

除 tools 外，MCP 资源也进入统一注册中心。`listResourcesByMcpIds`、`listResources`、`hasAnyResources` 使用资源发现缓存；`AgentToolCollectionFactory` 在非 `dataAgent` 场景始终注册 `ListMcpResourcesTool` 和 `ReadMcpResourceTool`，即使当前没有资源，也避免能力探测抖动导致工具集签名变化。Sources: [McpRegistry.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java) Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java)

Prompt 与 Completion 通过独立管理接口暴露：`/api/v1/admin/mcp/{mcpId}/prompts`、`/prompts/get`、`/completions` 和 `/runtime-status`。它们属于 MCP 管理面，和 Agent 工具调用共享注册中心，但不经过 deferred catalog。Sources: [McpPromptAdminController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/McpPromptAdminController.java)

前端工具注册表把 MCP 作为独立 `kind` 分类，并由 `McpToolCall` 组件承担 MCP 工具调用的展示；组件注释明确其标签策略对齐 ZCode 的 MCP renderer，类别标签固定为 `MCP`。这部分只负责渲染语义，不改变后端发现或执行路径。Sources: [toolRegistry.tsx](ui/src/components/Dialogue/tools/toolRegistry.tsx) Sources: [toolRegistry.tsx](ui/src/components/Dialogue/tools/toolRegistry.tsx) Sources: [McpToolCall.tsx](ui/src/components/Dialogue/tools/McpToolCall.tsx)

## 设计不变量

| 不变量 | 含义 | 收益 |
|---|---|---|
| 领域端口隔离 | 领域层只依赖 `McpToolExecutor`，不依赖 SDK 或 transport | 替换 MCP SDK/传输实现时不改变 Agent 运行时 |
| FQ 名与 wire 名分离 | 模型看到 `mcp__server__tool`，服务端收到原始名 | 保证多服务工具名不冲突，同时兼容服务端协议 |
| deferred 不激活 | `ToolSearch` 不修改 `tools[]`，只搜索 catalog | 控制 prompt token 成本，保持一次请求的能力快照稳定 |
| 统一执行 | eager MCP、deferred MCP 都走 `ToolCollection.executeResolved` | 白名单、进度、toolCallId 和错误处理只有一套路径 |
| 会话差集开关 | 只存显式覆盖，不存全量能力拷贝 | UI 开关不会破坏连接级 MCP 配置 |

Sources: [McpToolExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/port/McpToolExecutor.java) Sources: [McpToolInfo.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/McpToolInfo.java) Sources: [DeferredToolCatalog.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java) Sources: [ToolCollection.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java) Sources: [SessionCapabilityService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService.java)

## 阅读路径

若要继续追踪一次工具调用如何进入执行账本和流式工具事件，请阅读 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md) 与 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；若关注 MCP 配置落库和迁移演进，请阅读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)；若关注配置、认证与安全边界，请阅读 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)。Sources: [ToolExecutionPipeline.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java) Sources: [PrepareAgentContextAssembly.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java)