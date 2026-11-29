# Hermes ToolSearch 移植计划

> 给实现 agent 的完整开发计划。先改测试再改代码。步骤用 `- [ ]` 跟踪。
> 本期只改 Java 主链路；不改 `reactor-tool/`、`reactor-client/`。SSE `toolName` 解包后，`ui/` 不需要为 `ToolSearch` 特判。

**Goal:** 把 Reactor 的 MCP `ToolSearch` 从「搜索即激活、改写 `tools[]`」换成 Hermes 的渐进披露执行模型：`tools[]` 在一次 run 内冻结，延迟 MCP 只能经 `ToolSearch` → `ToolDescribe` → `ToolCall` 使用。

**Architecture:** 每个 `ToolCollection` 持有一份不可变 deferred catalog。可见 `tools[]` = 本地工具 + `alwaysLoad` MCP + 三个 bridge（仅当 deferred > 0）。`ToolCall` 在进入 ledger / SSE / artifact 之前解包成真实 `mcp__server__tool`；写给 LLM 的 Memory 仍保留模型发出的 `ToolCall`。

**Tech Stack:** Java 17, Spring Boot 3.4, Spring AI 1.1.4, JUnit 4。BM25 内联实现，不新增依赖。不改 schema / ledger 表语义。

---

## 0. 已敲定决策

| 决策 | 结论 |
|---|---|
| 要买的 Hermes 层 | 执行模型现在做；Cloudflare 级 listing token 分层延期 |
| 延迟面 | **只延迟 MCP**。本地工具 / Skill / workspace / Plan Mode / OpenCli / HostCli 全部 eager |
| `alwaysLoad` | 仍进 `tools[]`，不走 bridge |
| 旧协议 | **杀死**。延迟 MCP 不能再被直接 function-call；必须 `ToolCall` |
| schema 路径 | 三步：`ToolSearch` 只返回 name/source/description；`ToolDescribe` 返回完整 schema；`ToolCall` 执行 |
| 目录展示 | 写进 `ToolSearch` description（name + 一句短描述，按 server 分组，字典序）。删除 system 里的 `<available-deferred-tools>` |
| 谁可以 call | 凡是拿到三件套的 Agent：ReAct 主、PlanSolve 主、`allowAll` 子 Agent。目录先滤 session 禁用 MCP，再滤该 Agent 白名单 |
| 名字分流 | Memory 对 LLM 仍是 `ToolCall`；ledger / SSE / artifact / history replay 用真实 MCP 名 |
| 检索 v1 | BM25（name + desc + 顶层参数名 + `searchHint`）+ 保留 `select:`；零命中返回 `available_sources`；缺 required 返回 schema、不 dispatch |
| 命名 | 保持 PascalCase：`ToolSearch` / `ToolDescribe` / `ToolCall` |
| 配置 | 继续 `autobots.autoagent.mcp.tool-search-mode`；`always` 语义改为「有可延迟 MCP 才注册 bridge」；deferred=0 不注册 |
| 不做 | JS code-mode、Hermes registry/toolset 体系、搜索即激活兼容双轨、本期扩到非 MCP 工具 |

---

## 1. 现状与问题

```
McpRegistry 预热并缓存全部 MCP 元数据
        ↓
DeferredMcpCatalog（可变：all + activated）
        ↓
alwaysLoad → ToolCollection.mcpToolMap
其余只把名字写入 system <available-deferred-tools>
        ↓
ToolSearch 命中后 activate() + addMcpTool()
        ↓
下一轮 askTool 的 tools[] / toolSig 变了  ← 打爆 prompt cache
```

已知正确性洞：`applySessionCapabilityFilter()` 只从 `mcpToolMap` 删禁用 MCP，**不从 catalog 删**。禁用 MCP 若仍 deferred，可被搜到并重新激活。

---

## 2. 目标架构

```
发现 MCP（已滤 session disabledMcpIds）
        ├─ alwaysLoad     → mcpToolMap（进 tools[]）
        └─ 其余 deferred  → ToolCollection.deferredCatalog（不进 tools[]）
                              │
                              ▼  deferred.size > 0 才注册
                         ToolSearch / ToolDescribe / ToolCall

模型：
  ToolSearch(query)     → matches[]，不改 tools[]
  ToolDescribe(name)    → parameters schema
  ToolCall(name, args)  → pipeline 解包 → McpToolExecutor.executeTool

直接调用 mcp__*（deferred）：
  返回明确错误，提示走 ToolCall。不执行。
```

一次 run 内 `LlmToolCallbackProvider.buildToolSignature(tools)` 在 `ToolSearch` 前后必须相等。

---

## 3. 验收标准

1. 同一次 run，`ToolSearch` 之后 `tools[]` 签名不变，`mcpToolMap` 不新增延迟工具。
2. 延迟 MCP 只能经 `ToolCall` 执行；直接 `execute(mcp__x)` 失败并提示 `ToolCall`。
3. ledger / SSE `tool_call` / artifact source 的 `toolName` 是真实 `mcp__*`；Memory 里模型可见的 function name 仍是 `ToolCall`。
4. session 禁用的 MCP：搜不到、describe 不到、call 不到。
5. 子 Agent 不能 call 父目录里自己没被授权的 MCP。
6. `standard` / `off` 仍全量 eager，不注册三件套。
7. deferred=0（含发现失败）不注册三件套。
8. `alwaysLoad` MCP 仍在 `tools[]`，可直接调用。
9. 缺 required 的 `ToolCall` 返回 schema，不打到 MCP。
10. system prompt 不再含 `<available-deferred-tools>`。

---

## 4. 任务

### Task 1: 冻结契约测试（红灯）

**Files:**
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/McpToolSearchAndNamePolicyTest.java`
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSearchBridgeTest.java`
- Modify: `Reactor-agent-domain/src/test/java/org/wwz/ai/test/domain/DeferredMcpCatalogTest.java`

- [ ] 改写 `toolSearchShouldAttachActivatedToolsToCollection`：`ToolSearch` 之后 `mcpToolMap` **不含**命中工具；catalog 无 `activate` 语义。
- [ ] 改写 `executeShouldHintWhenDeferredToolNotActivated`：直接执行 deferred 名必须提示 `ToolCall`，不再提示 `select:` 激活。
- [ ] 新增失败测试，覆盖验收 1–9 的最小闭环：
  - search 不改变 `buildToolSignature`
  - describe 返回 parameters
  - ToolCall 解包后能经 `ToolCollection.execute` 打到 mock executor
  - 直接调 deferred 名失败
  - 禁用 mcpId 从 catalog 消失
  - 缺 required 不 dispatch
  - deferred=0 无三件套（可先写在 factory 测试，Task 4 再亮）
- [ ] 跑 `mvn -pl Reactor-agent-app -Dtest=McpToolSearchAndNamePolicyTest,ToolSearchBridgeTest -DskipTests=false test` → 期望 FAIL / 编译失败。

### Task 2: 不可变 catalog + BM25

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/runtime/DeferredMcpCatalog.java`
- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/runtime/DeferredToolBm25.java`（可与 catalog 同文件，若 <80 行则不要新文件）
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`

契约：

```java
public final class DeferredMcpCatalog {
    public DeferredMcpCatalog(Collection<McpToolInfo> deferredTools);
    public int size();
    public McpToolInfo get(String name);
    public boolean contains(String name);
    public List<McpToolInfo> search(String query, int maxResults);
    public List<Map<String, Object>> availableSources();
    public String formatListingForToolSearchDescription(); // 分组、字典序、短描述
    public DeferredMcpCatalog filter(Predicate<McpToolInfo> keep);
}
```

- [ ] **删除** `activate` / `activated` / `isActivated` / `listActivated` / `listDeferredNames` / `formatAvailableDeferredToolsBlock` / `deferredNamesSignature`。
- [ ] `search`：`select:a,b` 精确（大小写不敏感，可匹配 FQ 名或 originalName）；否则 BM25；零分时工具名 substring fallback；空 query 不扫全量预览，返回空 matches。
- [ ] BM25 文档字段：name（拆 `__`/`_`）+ desc + `searchHint` + 顶层 parameter 名。不要索引整个 schema body。
- [ ] `max_results` 默认 5，上限 50。
- [ ] catalog 挂在 **`ToolCollection`**，不挂共享 `AgentContext`。`AgentContext.deferredMcpCatalog` 删除或改为从当前 `toolCollection` 读取的兼容 getter（禁止主/子共享可变 activated 集）。
- [ ] 单测：`documents` 命中 alpha；`select:mcp__demo__beta` 精确；BM25 把 `create github issue` 排到 `mcp__github__create_issue` 前；零命中 `availableSources` 非空。
- [ ] 跑 catalog / bridge 测试 → catalog 行为 PASS，bridge 执行仍 FAIL。

### Task 3: 三个 bridge 工具

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/McpToolNames.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolSearchTool.java`
- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolDescribeTool.java`
- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/mcp/ToolCallTool.java`
- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/runtime/DeferredToolCall.java`（parse / probe / 权限，pipeline 与 ToolCallTool 共用）

```java
public static final String TOOL_SEARCH = "ToolSearch";
public static final String TOOL_DESCRIBE = "ToolDescribe";
public static final String TOOL_CALL = "ToolCall";
```

`ToolSearch` 参数：`query`（必填）、`max_results`。返回：

```json
{
  "query": "...",
  "total_available": 12,
  "matches": [{"name":"mcp__github__create_issue","source":"mcp","source_name":"github","description":"..."}],
  "available_sources": [{"name":"github","tool_count":12}],
  "hint": "..."
}
```

`available_sources` / `hint` **仅零命中且 catalog 非空时**出现。matches **不含** `parameters`。description 截断到 400 字。

`ToolDescribe` 参数：`name`。命中返回 `{name, description, parameters}`；非 deferred / 不在本 collection catalog → 明确错误。

`ToolCall`：
- 模型侧 schema：`name` + `arguments`（object）必填。
- `execute` **不**自己跑 MCP。它只用于：若有代码路径直接 `ToolCollection.execute("ToolCall", ...)`，则走与 pipeline 相同的 `DeferredToolCall.resolve`。
- 真正执行入口是 pipeline 解包（Task 5）。禁止在 `ToolCallTool.execute` 里再打一遍 MCP 造成双执行。

`DeferredToolCall.resolve(collection, args)`：

1. 禁止 `name` 为三个 bridge 之一。
2. `name` 必须在 **当前 collection** 的 deferred catalog。
3. 解析 `arguments`（object 或 JSON 字符串）。
4. 按 schema `required` 做 key 存在性检查；缺参返回 schema + hint，不 dispatch。不做类型检查。
5. 成功返回 `(underlyingName, underlyingArgs)`。

`ToolSearch` description 必须嵌入 `formatListingForToolSearchDescription()`，并写明：看到精确名字可跳过 search，直接 `ToolDescribe`；invoke 必须 `ToolCall`。listing 渲染必须字典序，保证同 catalog 字节稳定。

- [ ] `ToolSearchTool` 删除 `attachToCollections` / `activate`。
- [ ] 跑 `ToolSearchBridgeTest` 中 search/describe/resolve 部分 → PASS；pipeline 解包仍 FAIL。

### Task 4: 装配 — 冻结 tools[] + 按 collection 挂 catalog

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentToolFilter.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java`（PlanSolve 白名单默认值加上 `ToolDescribe,ToolCall`）
- Modify: `Reactor-agent-app/src/main/resources/application-dev.yml`
- Modify: `Reactor-agent-app/src/main/resources/application-prod.yml`（若有 `plan-solve-main-tool-list`）
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`

`attachMcpSurface`：

1. `discoverConfiguredTools()`，失败则空列表，不阻断本地工具。
2. 丢掉 `disabledMcpIds` 命中的工具（用 mcpId，缺省 serverKey）。
3. `alwaysLoad==true` → `addMcpTool`。
4. 其余进入 `DeferredMcpCatalog`，`toolCollection.setDeferredMcpCatalog(catalog)`。
5. `shouldDefer && catalog.size()>0 && !dataAgent` → 注册三个 bridge。
6. `shouldDefer && catalog.size()==0` → **不**注册 bridge。
7. `ListMcpResources` / `ReadMcpResource` 行为不变（仍 eager）。

`filterForPlanSolveMain`：
- 白名单含 `ToolSearch` 时同时放行 `ToolDescribe` / `ToolCall`（即使列表漏写，三件套要成组）。
- `alwaysLoad` MCP 继续在含 `ToolSearch` 时对主 Agent 可见。
- 主 collection 拷贝 **同一份 filtered catalog**（session 已滤），不要拷 `mcpToolMap` 里的 deferred（本来就不该在 map 里）。

`SubAgentToolFilter`：
- 拷贝 parent 的 deferred catalog，再按子 Agent `allowedTools` / `disallowedTools` filter。
- `allowAll`：保留三件套 + 过滤后的 catalog。
- 显式白名单：只有白名单包含 `ToolCall` 或具体 `mcp__*` 时，子 Agent 才能 call 对应 deferred 工具；catalog 只留被允许的名字。
- **不要**把 deferred MCP 写进子 `mcpToolMap`。

- [ ] `shouldDeferMcpToolsAndExposeToolSearchInAlwaysMode`：有 1 个 deferred + 1 个 alwaysLoad → 三件套都在；`mcpToolMap` 只有 alwaysLoad；catalog.size==1。
- [ ] 新增：discovered 为空 + always 模式 → 无三件套。
- [ ] 新增：session disabled mcpId → catalog 与 listing 都不含该 server 工具。
- [ ] 跑 `AgentToolCollectionFactoryTest` 中与 MCP/ToolSearch 相关的用例。`shouldNotRegisterLegacySocialTools` 是既有 social 删除残留，**不在本 change 修**，除非它挡住编译。

### Task 5: Pipeline 解包（ledger / SSE / 执行）

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`
- Test: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ToolCallUnwrapPipelineTest.java`

解包必须发生在 `ensureToolInvocationIds` / `emitToolCallRunningEvents` **之前**。Memory 里的 assistant `tool_calls` 不要改写。

```text
command.function.name == ToolCall
    → DeferredToolCall.resolve(availableTools, args)
    → 执行名 = mcp__*
    → ledger.toolName / SSE.toolName / artifact.toolName = mcp__*
    → ToolCollection.execute(mcp__*, unwrappedArgs)
    → Memory observation 仍挂在原 tool_call_id 上（对 LLM 是 ToolCall 的结果）
```

`ToolCollection.execute`：
- 本地工具、已在 `mcpToolMap` 的 alwaysLoad：不变。
- 名字在 deferred catalog：返回错误「经 ToolCall 调用」，**不**执行。
- `name==ToolCall`：允许从 collection 进入 resolve+execute（防漏解包的测试/调用）；生产主路径应已被 pipeline 解包，注意幂等，避免解包两次。

`PlanModeToolPolicy` / LTM whitelist：对 **解包后的真实名** 生效。`ToolCall` 本身若出现在白名单检查里，以 underlying 为准。

- [ ] 测试：模型 command 为 `ToolCall`，ledger start 记录 `mcp__demo__remote_tool`，mock executor 收到 originalName。
- [ ] 测试：Memory 不要求改 assistant 的 function name（保持 `ToolCall`）。
- [ ] 测试：缺 required 不调 executor，outcome 含 schema。
- [ ] 测试：直接 execute deferred 名失败。
- [ ] 跑 `ToolCallUnwrapPipelineTest,ToolSearchBridgeTest` → PASS。

### Task 6: system prompt 去 listing

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
- Test: 可并入 `ToolSearchBridgeTest` 或现有 prompt freeze 测试

- [ ] 删除 `formatAvailableDeferredToolsBlock` 注入。
- [ ] `toolSig` 不再拼接 `|def:` deferred 名（deferred 不在 `tools[]`，签名只反映可见工具 + 三件套）。
- [ ] 断言 system 不含 `<available-deferred-tools>`；同 catalog 两次装配 `ToolSearch.getDescription()` 字节相等。

### Task 7: 回归与文档

**Files:**
- Modify: `README.md`（ToolSearch 三条改成三件套协议）
- 本计划保持为实施真源

- [ ] 跑 `mvn -pl Reactor-agent-app -Dtest=McpToolSearchAndNamePolicyTest,ToolSearchBridgeTest,ToolCallUnwrapPipelineTest,AgentToolCollectionFactoryTest -DskipTests=false test`
- [ ] 跑 `mvn -pl Reactor-agent-domain -am test -DskipTests=false` 中与 MCP / ToolCollection / SubAgent 相关的测试
- [ ] 确认无 schema 变更，无需 deployment-config-sync

---

## 5. 明确延期

| 项 | 原因 |
|---|---|
| listing token 预算 / names-only / server summary 分层 | Q1 已延期；当前 MCP 面远小于 Hermes 的 3300 工具场景 |
| 延迟 OpenCli / HostCli / 非 MCP 插件 | Q2 已排除 |
| 搜索即激活双轨 | Q3 已排除 |
| 改 `ui/` 组件 | SSE `toolName` 解包后现有通用 tool_call 卡片即可 |
| Hermes `tools.tool_search.listing_max_tokens` 配置项 | 没有分层就不需要 |

---

## 6. 风险

- **多 1～2 轮模型调用。** 这是冻结 `tools[]` 的代价。listing 写在 `ToolSearch` description 里，模型看到名字后可跳过 search，只 describe+call。
- **旧会话教法失效。** 历史 Memory 若教「ToolSearch 后直接调 mcp__*」，本轮会失败一次并提示 `ToolCall`。接受。
- **PlanSolve 白名单漏写。** 装配时三件套成组放行，避免只留 `ToolSearch` 不能 describe/call。
- **解包漏点。** 只改 `ToolCollection.execute` 不够，ledger/SSE 会仍记 `ToolCall`。必须改 pipeline。
- **子 Agent 目录。** catalog 必须跟 collection 走；禁止再挂在共享 `AgentContext` 上激活。
