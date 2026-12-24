---
title: MCP Resource Template 支持开发计划
type: plan
status: active
owner: wwz
created: 2026-12-18
last_reviewed: 2026-12-18
scope: domain + infrastructure + app + docs
supersedes:
superseded_by:
---

# MCP Resource Template 支持开发计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-12-18

目标：在 Cute-agent 现有 MCP 能力上补齐 `resources/templates/list` 的发现、缓存和模型工具入口，使模型能够完成“列出资源模板 → 按模板生成具体 URI → 使用 `ReadMcpResource` 读取内容”的完整链路。

对照结论：

- Codex 已实现 `list_mcp_resource_templates`，并接入 `resources/templates/list` 分页发现；Cute-agent 当前只有 `ListMcpResources` 和 `ReadMcpResource`，缺少资源模板这一层。
- Codex 当前没有实现 `resources/subscribe` / `resources/unsubscribe`，只有收到 `resource updated` / `resource list changed` 通知后的日志回调。资源订阅推送不属于本计划范围。
- Cute-agent 已支持 tools、resources、prompts、completions 的后端能力；本计划只补 resources 下的资源模板发现，不改 Prompt 链路。

## 1. 背景与现状

### 1.1 MCP Resource Template 是什么

Resource Template 不是 Prompt 模板，而是带参数的 Resource URI 模板，例如：

```text
file:///{path}
db:///{database}/{table}/rows
```

模板本身不承载内容。完整使用链路是：

```text
resources/templates/list
        ↓
ListMcpResourceTemplates（模型工具）
        ↓
模型根据 uriTemplate 填入参数，生成具体 URI
        ↓
ReadMcpResource(server, concreteUri)
        ↓
resources/read
```

因此不需要新增“执行模板”或“读取模板内容”的 MCP 方法；读取仍复用现有 `ReadMcpResource`。

### 1.2 当前 Cute-agent 的 MCP 客户端模型

- `McpRegistry` 是全局单例注册中心，不是所有 MCP Server 共用的一条客户端连接。
- `runtimeCache` 按 `mcpId` 保存 `McpClientRuntime`，每个启用的 MCP Server 有自己的 runtime。
- 当前预热流程对每个启用的 Server 执行：
  - 建立客户端；
  - `tools/list` 分页发现并写入 `toolCache`；
  - `resources/list` 分页发现并写入 `resourceCache`；
  - 生成 `McpCapabilitySnapshot`。
- 当前模型可见的资源工具：
  - `ListMcpResources`
  - `ReadMcpResource`
- 当前缺少：
  - `McpResourceTemplateInfo` 领域模型；
  - `McpToolExecutor` 的资源模板查询端口；
  - `McpRegistry.resourceTemplateCache` 和 `resources/templates/list` 发现；
  - `ListMcpResourceTemplates` 模型工具及其展示、契约、文档。

### 1.3 关键不变量

- 资源模板发现失败不能阻断该 MCP Server 的工具预热。
- 服务端没有声明 `resources` 能力时，不调用 `resources/templates/list`，避免产生无意义的协议错误。
- 模板发现结果按 `mcpId` 缓存，多个会话和多个 Agent 复用同一份发现结果。
- 模板只提供 URI 结构，模型必须用具体 URI 调用 `ReadMcpResource`。
- 新增工具必须保持现有工具契约基线、展示投影和文档同步。

## 2. 目标与非目标

### 2.1 目标

- 领域层能够表达资源模板元数据，并通过端口查询全局或单个 MCP Server 的模板。
- `McpRegistry` 在 MCP 预热时完成 `resources/templates/list` 的分页发现和缓存。
- 新增模型工具 `ListMcpResourceTemplates`，返回可读的模板列表。
- 模型可以通过模板生成具体 URI，并成功使用现有 `ReadMcpResource` 读取资源。
- 模板缓存跟随服务刷新、禁用、移除和 `list_changed` 通知保持一致。
- 新工具完成契约、展示、测试和文档闭环。

### 2.2 非目标

- 不修改 `ToolSearch` / `ToolDescribe` / `ToolCall` 的 deferred loading 语义。
- 不新增 Codex 式工具暴露、权限、namespace 或环境分层。
- 不实现 `resources/subscribe` / `resources/unsubscribe` 和资源更新推送。
- 不新增资源模板的参数自动展开器；模板参数由模型按 `uriTemplate` 填入。
- 不改动现有 MCP Server 配置字段、数据库 schema、传输协议或 Prompt 调用链。
- 不重构无关的 MCP 冷却、InputRequired、进度通知和 UI 卡片体系。

## 3. 总体数据流

```text
McpRegistry.reload()
  └─ preloadMcps()
       ├─ McpClientFactory.createRuntime(descriptor)
       ├─ discoverTools(runtime)               -> toolCache
       ├─ discoverResources(runtime)           -> resourceCache
       ├─ discoverResourceTemplates(runtime)   -> resourceTemplateCache
       └─ inspectCapabilities(...)             -> capabilitySnapshots

ListMcpResourceTemplates 工具
  └─ McpToolExecutor.listGlobalEnabledResourceTemplates()
     或 McpToolExecutor.listResourceTemplates(server)
       └─ McpRegistry 读取 resourceTemplateCache

模型读取模板后
  └─ ReadMcpResource(server, concreteUri)
       └─ McpRegistry.readResource()
            └─ resources/read
```

## 4. 阶段一：领域模型和端口

### 4.1 阶段目标

把“资源模板”提升为领域层的一等概念，先固定数据契约和端口边界，不触碰 MCP SDK 和运行时实现。

### 4.2 改动清单

#### P1-1 新增领域模型

新增文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/model/McpResourceTemplateInfo.java`

字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `mcpId` | `String` | MCP 配置唯一标识 |
| `serverKey` | `String` | 展示和过滤用 server 标识，与工具 FQ 名保持一致 |
| `uriTemplate` | `String` | MCP 返回的 URI 模板，例如 `file:///{path}` |
| `name` | `String` | 模板名称 |
| `title` | `String` | 可选展示标题 |
| `description` | `String` | 可选说明 |
| `mimeType` | `String` | 可选 MIME 类型 |

风格沿用 `McpResourceInfo`：Lombok `@Data`、`@Builder`、`@NoArgsConstructor`、`@AllArgsConstructor`。

#### P1-2 扩展工具名常量

文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/McpToolNames.java`

新增：

```java
public static final String LIST_MCP_RESOURCE_TEMPLATES = "ListMcpResourceTemplates";
```

命名与现有 `ListMcpResources`、`ReadMcpResource` 保持 PascalCase，不采用 Codex 的 snake_case 名称。

#### P1-3 扩展 MCP 执行端口

文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/port/McpToolExecutor.java`

新增方法：

```java
List<McpResourceTemplateInfo> listGlobalEnabledResourceTemplates();

List<McpResourceTemplateInfo> listResourceTemplates(String serverOrMcpId);
```

语义：

- `listGlobalEnabledResourceTemplates()`：返回所有全局启用 MCP 的模板汇总。
- `listResourceTemplates(serverOrMcpId)`：按 `mcpId` 或 `serverKey` 过滤；空参数时返回空列表或按调用方约定处理，工具层负责先判断空参数。
- 不新增 `hasAnyResourceTemplates()`：工具始终注册，没有模板时返回空列表即可，避免工具集签名随能力探测抖动。

#### P1-4 更新测试替身和端口契约测试

需要同步所有实现 `McpToolExecutor` 的测试替身和 fake，重点检查：

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/mcp/McpToolExecutorPortContractTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/mcp/SessionCapabilityServiceMcpTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java` 中的 Mockito stub

新增或扩展端口契约测试，明确：

- 全局模板查询返回所有启用服务的模板。
- 按 server 查询只返回目标服务模板。
- 空 `mcpId` / 未知 server 返回空列表，不抛出未受控异常。

### 4.3 阶段验收

- `McpResourceTemplateInfo` 字段与 MCP `ResourceTemplate` 语义一致，不泄漏 SDK 类型到领域层。
- `McpToolExecutor` 端口只暴露查询能力，不把客户端、transport、SDK 对象带入领域层。
- 领域模块编译通过，所有端口实现和测试替身编译通过。
- 端口契约测试覆盖全局查询、单服务查询和空结果。

## 5. 阶段二：注册中心发现与缓存

### 5.1 阶段目标

在 `McpRegistry` 的 MCP 预热和刷新生命周期中接入 `resources/templates/list`，做到“支持就缓存、不支持就降级为空、刷新时同步更新”。

### 5.2 改动清单

#### P2-1 增加模板缓存

文件：

`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`

新增：

```java
private final Map<String, List<McpResourceTemplateInfo>> resourceTemplateCache = new ConcurrentHashMap<>();
```

缓存键为 `mcpId`，值与 `resourceCache` 一样使用不可变列表，写入和读取都使用 `List.copyOf` 或等价不可变快照。

#### P2-2 增加模板发现方法

新增私有方法，例如：

```java
private List<McpResourceTemplateInfo> discoverResourceTemplates(McpClientRuntime runtime)
```

行为要求：

1. 先读取 `runtime.getSyncClient().getServerCapabilities()`。
2. 若 `capabilities == null` 或 `capabilities.resources() == null`，直接返回 `List.of()`，不发起 `resources/templates/list` 请求。
3. 若声明了 resources 能力：
   - 在 `runtime.getLock()` 内按 cursor 循环调用 `listResourceTemplates()` / `listResourceTemplates(cursor)`；
   - 将 `McpSchema.ResourceTemplate` 转换为 `McpResourceTemplateInfo`；
   - 处理空结果、`nextCursor` 为空、重复 cursor 防护（避免异常服务端导致死循环）。
4. 若服务端未实现模板方法、返回方法不存在或其他协议错误：
   - 捕获异常，记录 debug 日志；
   - 返回 `List.of()`；
   - 不改变 `resourcesSupported` 和工具预热结果；
   - 不进入 MCP 冷却，不阻断该 Server 的工具可用性。
5. 转换字段时补齐：
   - `mcpId` 来自 `runtime.getDescriptor().getMcpId()`；
   - `serverKey` 来自 `descriptor.resolveServerKey()`；
   - `uriTemplate`、`name`、`title`、`description`、`mimeType` 来自 SDK `ResourceTemplate` 对应访问器。

#### P2-3 接入预热主流程

在 `preloadMcps()` 中：

1. 完成 `discoverTools(runtime)` 和 `discoverResources(runtime)` 后，调用 `discoverResourceTemplates(runtime)`。
2. 在成功建立新 runtime 后，将结果写入 `resourceTemplateCache`。
3. 若模板发现失败，写入空列表并继续保留 tools/resources 的成功结果。
4. 旧 runtime 关闭前完成缓存替换，避免并发读取拿到已关闭客户端。
5. 日志补充 `resourceTemplateCount`，方便判断某个服务是否真的暴露模板。

建议保持现有替换顺序：

```text
先准备新 runtime 和全部发现结果
  -> runtimeCache.put(...)
  -> toolCache.put(...)
  -> resourceCache.put(...)
  -> resourceTemplateCache.put(...)
  -> capabilitySnapshots.put(...)
  -> 关闭旧 runtime
```

#### P2-4 增加查询接口

在 `McpRegistry` 中实现：

- `listGlobalEnabledResourceTemplates()`：
  - 先 `ensureGlobalMcpsLoaded()`；
  - 汇总 `globalEnabledMcpIds` 对应的模板缓存。
- `listResourceTemplates(String serverOrMcpId)`：
  - 先 `ensureGlobalMcpsLoaded()`；
  - 使用现有 `resolveMcpId()` 解析 `mcpId` 或 `serverKey`；
  - 目标不存在时返回空列表；
  - 返回不可变列表。

与现有 `listResources` 保持一致：

- 支持传入 `mcpId` 和 `serverKey`；
- 结果顺序保持服务配置顺序或发现顺序稳定；
- 不在查询时重新发起网络请求，只读缓存。

#### P2-5 清理缓存和刷新语义

以下位置同步清理或替换 `resourceTemplateCache`：

- `removeService(mcpId)`：移除该 `mcpId` 的模板缓存。
- `syncDisabledMcps()`：禁用服务通过 `removeService` 自动清理。
- `refreshService(mcpId)`：单服务刷新后写入新模板列表，旧列表被覆盖。
- `reload()`：全局预热后替换启用服务的模板缓存。
- `list_changed` 通知：沿用现有 `requestServiceRefresh()` 单服务刷新链路，资源列表变化时同步刷新模板缓存。

注意：MCP `list_changed` 可能只通知资源列表变化，但现有客户端把 tools/resources/prompts 变更统一映射到单服务刷新，因此模板发现会跟随同一次刷新更新；需要新增测试证明刷新后模板缓存确实变化。

### 5.3 测试清单

新增或扩展以下测试（类名可按现有测试风格落地）：

#### 发现与分页

- 服务声明 resources 且返回两页模板：完整收集两页并去重，返回顺序稳定。
- 服务返回空模板列表：缓存空列表，不抛异常。
- 服务返回 `nextCursor` 但下一页为空：正常结束，不死循环。
- 服务返回重复 cursor：达到保护上限后终止，不让预热无限循环。

#### 能力降级

- 服务只声明 tools，不声明 resources：不调用 `resources/templates/list`，模板列表为空，tools 仍成功预热。
- 服务声明 resources，但 `resources/templates/list` 返回方法不存在或异常：模板列表为空，tools/resources 仍可用，不进入冷却。
- `getServerCapabilities()` 返回 null：模板列表为空，不阻断预热。

#### 缓存生命周期

- 模板按 `mcpId` 缓存，按 serverKey 能正确解析到同一服务。
- 禁用服务后 `resourceTemplateCache` 不再保留该 `mcpId`。
- 单服务刷新后模板缓存替换为新列表，旧列表不残留。
- 刷新失败或处于冷却期时，不误清空其他服务模板。

#### 兼容性

- `ListMcpResources` 和 `ReadMcpResource` 现有行为不变。
- 模板发现失败不会改变 `McpCapabilitySnapshot` 中已声明的 tools/resources 结果。

### 5.4 阶段验收

- `McpRegistry` 预热会按需调用 `resources/templates/list`，且只对声明 resources 的服务调用。
- 模板分页、降级、缓存清理、刷新和 `list_changed` 行为有测试覆盖。
- 现有 MCP 工具发现、资源读取、冷却探测和 InputRequired 测试无回归。
- 服务端不开放 resources 时，预热结果与改造前一致，只是日志中模板数量为 0。

## 6. 阶段三：模型工具、展示与契约

### 6.1 阶段目标

把资源模板通过一个清晰的模型工具暴露出来，并完成注册、展示投影、工具契约基线、测试和文档同步。

### 6.2 改动清单

#### P3-1 新增 `ListMcpResourceTemplatesTool`

新增文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ListMcpResourceTemplatesTool.java`

工具定义：

- 名称：`McpToolNames.LIST_MCP_RESOURCE_TEMPLATES`，即 `ListMcpResourceTemplates`
- 契约：只读、网络副作用范围，与 `ListMcpResourcesTool` 一致
- 入参：

```json
{
  "type": "object",
  "properties": {
    "server": {
      "type": "string",
      "description": "可选：mcpId 或 serverKey，过滤单个 MCP 服务器"
    }
  },
  "required": []
}
```

- 执行逻辑：
  - 解析 `AgentContext` 中的 `McpToolExecutor`；
  - 有 `server` 时调用 `executor.listResourceTemplates(server)`；
  - 无 `server` 时调用 `executor.listGlobalEnabledResourceTemplates()`；
  - 输出字段：
    - `resourceTemplates`：数组，每项包含 `uriTemplate`、`name`、`title`、`description`、`mimeType`、`server`、`mcpId`；
    - `count`：本次返回数量；
    - 超过上限时增加 `total`、`truncated`；
  - 返回数量上限建议沿用 `ListMcpResourcesTool` 的 100 条，避免挤爆模型上下文；
  - 异常只返回通用错误文案，不把 MCP 内部地址、端口、token 暴露给模型，细节写日志。

工具描述建议：

```text
列出已连接 MCP 服务器上的 resource URI 模板。
模板本身没有内容；请按 uriTemplate 填入参数生成具体 URI，
然后使用 ReadMcpResource 读取对应资源。
```

#### P3-2 注册模型工具

文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`

在 `registerMcpResourceTools()` 中与现有两个资源工具一起注册：

```text
ListMcpResources
ReadMcpResource
ListMcpResourceTemplates
```

要求：

- 始终注册，不在没有模板时隐藏，避免工具集签名抖动；
- 无模板时工具返回空 `resourceTemplates` 和 `count: 0`；
- 注册日志可以记录 `hasResources` / `hasResourceTemplates` 的探测结果，但不改变工具注册集合。

#### P3-3 更新配置默认工具列表

文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/cute/config/CuteConfig.java`

将 `ListMcpResourceTemplates` 加入 `plan-solve-main-tool-list` 默认列表，和 `ListMcpResources`、`ReadMcpResource` 放在一起，保证规划模式也能访问资源模板。

#### P3-4 更新工具观察投影

文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`

新增：

- 在工具名到投影器的映射中注册 `ListMcpResourceTemplates`；
- 新增 `projectListMcpResourceTemplates(...)`；
- 投影时优先展示 `uriTemplate`、`name`、`server`，不要把完整原始 JSON 全量塞入一级观察文本。

#### P3-5 更新工具展示投影

文件：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjector.java`

把 `ListMcpResourceTemplates` 映射为 `list` 类展示，与 `ListMcpResources` 保持一致；确认前端 `ToolCall` 卡片能够正常展示模板列表，不新增不必要的专用卡片。

#### P3-6 更新工具契约基线

文件：

`Cute-agent-domain/src/test/resources/tool-contract-baseline.json`

新增 `ListMcpResourceTemplates` 的契约条目，并与实际 `toParams()` 保持一致：

- 名称；
- 描述关键文本；
- 入参 schema；
- 只读 / 网络副作用契约。

若仓库中的契约测试会校验工具总数或快照顺序，按现有生成/更新流程刷新基线，不手工跳过断言。

### 6.3 测试清单

#### 工具单元测试

新增 `ListMcpResourceTemplatesToolTest`（或按现有命名习惯放入对应工具测试目录）：

- 无 `server` 时调用全局模板查询；
- 有 `server` 时调用单服务模板查询；
- 空结果返回 `count: 0`；
- 超过 100 条时截断并返回 `total`、`truncated`；
- executor 缺失时返回失败结果；
- executor 抛异常时返回通用错误文案，不泄漏内部地址或 token；
- 工具名、描述和参数 schema 与契约基线一致。

#### 注册和展示测试

- `AgentToolCollectionFactoryTest` 断言工具集合同时包含：
  - `ListMcpResources`
  - `ReadMcpResource`
  - `ListMcpResourceTemplates`
- `ToolObservationFormatterTest` 断言 `ListMcpResourceTemplates` 输出包含模板 URI 和 server 信息。
- `ToolDisplayProjectorTest` 断言 `ListMcpResourceTemplates` 投影为 `list` 类展示。

#### 端到端行为测试

使用测试 MCP Server 或现有测试夹具：

1. Server 声明 resources 并返回资源模板；
2. 触发预热后，`ListMcpResourceTemplates` 返回模板；
3. 模型/测试代码按模板填入参数生成具体 URI；
4. 调用 `ReadMcpResource(server, concreteUri)` 成功读取内容；
5. 触发 `list_changed` 后，模板列表刷新为新内容。

### 6.4 阶段验收

- `ListMcpResourceTemplates` 在模型工具目录中可见，入参和描述清晰。
- 工具返回结果能指导模型生成具体 URI，并可通过 `ReadMcpResource` 读取。
- 观察投影和展示投影不把模板当普通文本 JSON 原样展开。
- 工具契约基线测试通过，未破坏现有工具契约。

## 7. 文档同步清单

本计划落地代码时，必须同步更新以下稳定文档，不能只改代码：

- `docs/architecture/mcp-tool-runtime.md`
  - 补充资源模板发现链路、`resourceTemplateCache`、能力降级和刷新语义。
- `docs/reference/tool-catalog.md`
  - 新增 `ListMcpResourceTemplates` 条目、展示分类和参数说明。
- `docs/product/feature-matrix.md`
  - 若 MCP 能力矩阵或用户可见能力列表记录 resources，补充资源模板支持。
- `docs/reference/test-suite-map.md`
  - 新增或扩展测试类后，同步测试保护关系。
- `docs/architecture/known-drift.md`
  - 如果本计划关闭了既有 MCP 资源模板差距，更新对应记录。
- `docs/README.md` / `docs/COVERAGE-MATRIX.md`
  - 仅当新增稳定文档或覆盖区域变化时更新，不制造空改动。

文档检查命令：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 8. 总体验收标准

### 8.1 功能验收

- 支持 resources 和 templates 的 MCP Server：
  - 预热后模板列表可查询；
  - 分页完整；
  - 模型工具可见；
  - 模型可按模板生成 URI 并读取资源。
- 只支持 tools 的 MCP Server：
  - 不调用 `resources/templates/list`；
  - 模板工具返回空列表；
  - tools 预热和调用不受影响。
- 模板发现异常：
  - 不进入冷却；
  - 不阻断工具和静态资源列表；
  - 错误细节只进入日志。

### 8.2 回归验收

- 现有 `ListMcpResources`、`ReadMcpResource` 行为不变。
- 现有 MCP 工具发现、工具调用、冷却探测、InputRequired、MODERN 客户端测试通过。
- `AgentToolCollectionFactory` 工具集合测试、工具契约基线测试通过。
- 相关领域、基础设施和应用模块定向测试通过。
- `scripts/check-docs.ps1` 通过。

### 8.3 交付边界

- 本计划不实现资源订阅推送。
- 本计划不改变 deferred loading 的调用模型。
- 本计划不新增 MCP Server 配置字段或数据库迁移。

## 9. 风险与决策

### 9.1 为什么模板单独做工具

`resources/list` 和 `resources/templates/list` 是 MCP 两个不同方法，返回结构不同。合并进 `ListMcpResources` 会让模型误以为模板本身有内容、可以直接读取。单独提供 `ListMcpResourceTemplates`，并在描述中明确“模板生成 URI 后调用 `ReadMcpResource`”，语义更清晰。

### 9.2 为什么工具始终注册

现有 `ListMcpResources`、`ReadMcpResource` 已经采用始终注册、无资源返回空列表的策略，目的是避免能力探测抖动导致工具集签名变化。资源模板工具沿用同一策略，减少运行时差异。

### 9.3 为什么不在客户端展开模板参数

MCP 资源模板是 URI 模板，不是可执行工具。客户端只负责发现和展示模板，参数由模型结合任务语义填写；读取时仍由服务端按具体 URI 解析。这样不引入额外参数校验规则，也不偏离 MCP 协议。

### 9.4 主要风险

- 某些服务声明了 resources 但不实现 templates 方法：必须按“空列表降级”处理，不能把整个服务打成失败。
- 服务端 cursor 异常：必须有最大页数或重复 cursor 保护，避免预热卡死。
- 工具面增加一个常驻工具：需要确认上下文预算可接受；若后续实测影响明显，再单独评估是否改为延迟工具，不在本计划内提前优化。

## 10. 后续阶段（本计划之外）

1. **Deferred loading 语义对齐**：研究 Codex 搜索命中后下一轮直接可调用的模型交互，评估是否减少 `ToolCall` 包裹层。
2. **工具暴露与权限分层**：对齐 Codex 的 direct / deferred / model-only、namespace、environment、permission 等分层能力。
3. **资源订阅推送**：实现 `resources/subscribe` / `resources/unsubscribe`、`notifications/resources/updated` 到会话事件链路的映射。Codex 当前也没有实现这条能力，优先级低于资源模板和 deferred loading。

## 11. 建议实施顺序

1. 阶段一：领域模型、端口、测试替身，先让领域层编译和端口契约通过。
2. 阶段二：注册中心发现、缓存、分页、降级和刷新测试。
3. 阶段三：工具类、注册、配置、观察投影、展示投影、契约基线和测试。
4. 同步文档并运行定向测试、契约测试和 `scripts/check-docs.ps1`。
5. 完成后把本计划移入 `docs/plans/archive/`，并在迁移记录中保留路径。

## 12. 真实浏览器验收记录（2026-12-18）

使用 Orca 终端执行 `scripts/start-all.ps1` 一键启动，四个服务均就绪：Python `:1601/:1602`、后端 `:8100`、评测 `:8765`、前端 `localhost:3000`。

使用 EGO 浏览器以 `root` 登录态打开 `http://localhost:3000`，完成以下验收：

1. 询问模型是否可见 `ListMcpResourceTemplates`，模型回答“能”。
2. 要求模型实际调用 `ListMcpResourceTemplates`（`server` 留空），页面出现真实工具卡，工具名为 `ListMcpResourceTemplates`。
3. 工具卡摘要显示“没有可用的 MCP 资源模板”，模型最终回复工具返回为 `resource templates (0):`，即没有列出任何 MCP 资源模板。
4. 结果说明：新工具已经进入模型工具集，工具调用、观察投影和列表卡展示均生效；当前本地 MCP 配置没有暴露 resource templates，因此返回空列表是预期结果。

EGO 任务空间 `mcp-template-e2e-20261218` 已在验收完成后关闭。
