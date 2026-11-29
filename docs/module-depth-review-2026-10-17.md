# Reactor-agent 模块深度体检（codebase-design 视角）

扫描范围：`Reactor-agent-*/src/main/java` 共 1148 个主源文件，269 个测试文件。
判据来自 `codebase-design` skill：深度（接口杠杆率）、局部性、缝的真实性、删除测试、接口即测试面。

---

## 0. 一句话结论

**分层是干净的，模块是不深的。** 019/020 两轮收敛把架构边界（Trigger → Case → Domain ← Infrastructure）守住了，
但边界内部的模块形状还是「宽接口 + 薄/散实现」：`ReactorRuntimeDependencies` 一个 30 字段的依赖袋贯穿 37 个类，
`AgentContext` 787 行 48 字段，遗留契约成双出现（两套执行节点、两个 Printer、两个 BrowserRelaySocketAdapter）。
真正称得上深模块的只有 `BaseTool` 一条缝。

---

## 1. 先说做得好的（别在重构里弄坏）

### 1.1 `BaseTool` 是教科书级深模块 ✅

```java
public interface BaseTool {
    String getName();
    String getDescription();
    Map<String, Object> toParams();
    Object execute(Object input);
}
```

- 接口 4 个方法，`runtime/tool/**` 下 165 个文件、44 个直接实现者挂在它后面。
- 缝上有几十个 adapter，`AgentToolCollectionFactory` 是唯一装配点（812 行，承担了全部注册复杂度）。
- **杠杆极高**：新工具只需要实现 4 个方法；**局部性极好**：工具协议变更集中在 `ToolSchemaNormalizer` + 工厂。

代价是 `Object execute(Object input)` 把类型错误推到运行期——这是深度的账单，可接受，但不要再往里塞第 5 个方法。

### 1.2 分层依赖无违规 ✅

`domain/src/main/java` 全量扫描，对 `org.wwz.ai.infrastructure` 的引用只有 1 处，且是 `package-info.java` 的注释。
Port/Adapter 的缝是真的：27 个 `*Port` 中 22 个在测试里有替身（31 个 Fake/Stub 文件、50 个 Mockito 文件）。

---

## 2. P0：`ReactorRuntimeDependencies` —— 反深模块的依赖袋

**证据**

| 指标 | 数值 |
|---|---|
| 文件 | `domain/agent/runtime/ReactorRuntimeDependencies.java` |
| 行数 / 字段数 | 361 行 / ~30 个字段 |
| 引用它的主源文件 | **37 个**（domain 30、infrastructure 5、app 2） |
| 访问器风格 | 3 套并存：`requireX()` / `getOptionalX()` / `resolveX()` |
| 内嵌业务逻辑 | `resolveLlmSettings()` + `enrichSamplingFromYml()` + `buildDefaultLlmSettings()` + `parseInt()` / `parseDouble()` |

**为什么按标尺算问题**

- **接口宽度 = 系统宽度。** 任何接受 `deps` 的模块，其真实契约是「这 30 个字段里哪几个在我这条调用路径上恰好非 null」。
  这不是接口，这是把整个运行时配置表当成参数传进去。调用方无法从签名看出自己需要什么。
- **删除测试在这里是反向信号。** 删掉它，复杂度不会消失、会散到 37 个调用点——说明它确实在承担「装配」职责，
  但承担的方式错了：它是穿了类型外衣的 Service Locator。
- **两件事塞进了一个模块。** 一半是「依赖容器」，一半是「LLM 配置解析器」（DB 管理台 → yml → env 三级 fallback + 采样参数覆盖）。
  后者是纯业务规则，完全可以独立成一个深模块并被单独测试；现在它被封在一个 `@Value` 不可变包里，测试它要先造出 30 个字段的 builder。

**建议方向**

1. 先做零风险的**逻辑剥离**：把 `resolveLlmSettings` / `enrichSamplingFromYml` / `buildDefaultLlmSettings` / `parseInt` / `parseDouble`
   抽成 `LlmSettingsResolver`（只依赖 `LlmModelCatalog` + `ReactorConfig` + `Environment` 三个入参）。这一步不动任何调用方。
2. 再按子域切袋：`LlmDeps` / `ToolDeps` / `MemoryDeps` / `StreamDeps` / `InfraDeps`。
   切分依据不是包结构，而是**谁跟谁一起被用到**：统计每个调用点实际取了哪几个字段，共现的归一组。
3. 三套访问器收敛成一套：`requireX()` 抛异常 + `Optional<X> x()`。现在 `getOptionalBrowserRelayPort()` 与 `requireRemoteHttpPort()`
   混在一起，调用方每次都要判断该用哪个。

---

## 3. P0：遗留契约成双出现，且有一半是死的

### 3.1 两套几乎逐行复制的执行节点

`domain/agent/service/execute/` 下 `planexecute/step/` 与 `react/step/` 各有同名的 4 个类：

| 类名 | planexecute | react | diff 行数 |
|---|---|---|---|
| `AbstractExecuteSupport` | 19 行 | 20 行 | 23 |
| `CloseTurnNode` | 48 行 | 48 行 | 42 |
| `PrepareAgentContextNode` | 352 行 | 374 行 | 360 |
| `RunReactLoopNode` | 133 行 | 100 行 | 110 |

配套两个工厂：`DefaultPlanSolveAgentExecuteStrategyFactory` / `DefaultReactAgentExecuteStrategyFactory`。
CLAUDE.md 已把它们标为「明确延期的 legacy contract，禁止扩张」——但它们仍在被编译和装配。

**局部性最差的一种形态**：同一个概念（准备上下文 / 跑循环 / 收尾）有两份真相。改一次上下文准备要改两处 350+ 行的类。

### 3.2 两个 `Printer`，死的那个接口更宽

| 接口 | 方法数 | 直接 import 数 |
|---|---|---|
| `domain/agent/adapter/port/Printer.java` | 6（4 个 `send` 重载 + `close` + `updateAgentType`） | **0** |
| `domain/agent/runtime/printer/Printer.java` | 3（2 个 `send` 重载 + …） | **35** |

值得玩味：**接口更宽的那个死了，更窄的那个活了。** 这正好是深模块判据的实证——6 个方法里的 3 个 `send` 重载纯属接口噪音，
没人愿意为它写实现。行动很明确：删掉 `adapter/port/Printer.java`。

### 3.3 其他同名重复

- `BrowserRelaySocketAdapter` ×2：`infrastructure/adapter/port/`（**0 引用，死**）与 `infrastructure/browserrelay/adapter/`（活的）。
- `Constants` ×2：`domain/agent/reactor/model/constant/` 与 `types/common/`。
- `DataQueryResult` ×2：case 与 domain 各一份（这个可能是有意的 DTO/领域模型分离，需确认）。
- `WorkspaceImageGenerationCommand` ×2：case 与 domain 各一份（同上）。

---

## 4. P1：上帝类与上下文包

| 文件 | 行数 | 说明 |
|---|---|---|
| `runtime/llm/LLM.java` | 1299 | 3 个 `ask` 重载 + 2 个 `askTool` 重载 |
| `infrastructure/imagegeneration/ImageGenerationClient.java` | 1189 | |
| `runtime/agent/ToolExecutionPipeline.java` | 1166 | 工具执行主干 |
| `memory/WorkingMemoryCompactor.java` | 1035 | |
| `runtime/tool/common/WebSearchTool.java` | 983 | 单个工具类 983 行 |
| `infrastructure/mcp/registry/McpRegistry.java` | 966 | |
| `runtime/subagent/SubAgentRunner.java` | 876 | |
| `runtime/tool/factory/AgentToolCollectionFactory.java` | 812 | 装配点，25 个方法 |
| `runtime/agent/AgentContext.java` | 787 / 48 字段 | 可变上下文包 |

**`AgentContext` 与 `ReactorRuntimeDependencies` 是同一种病**：一个不可变的依赖袋，一个可变的上下文袋，
两者都让「这个模块到底需要什么」变成运行期问题。`LLM` 的 5 个重载同理——重载是接口宽度的隐形膨胀，
每个重载都要求调用方知道该选哪个。

`AgentToolCollectionFactory` 812 行 / 25 个方法是**可以接受的**（它是 44 个实现的单一装配点，深度体现在别处），
但它是 §2 切袋后的最大受益者，建议放到最后动。

---

## 5. P1：5 个没有测试替身的端口（假缝）

按「一个 adapter 是假想缝，两个 adapter 才是真缝」，这 5 个端口目前只有生产实现：

```
ConversationFilePort
ICatalogSkillPackagePort
LlmResilientCompletionPort
SubAgentSessionStreamPort
TasklistPersistencePort
```

其中 `SubAgentSessionStreamPort` 挂在 `subagent-isolated-session` 开关后面（当前 dev 开、prod 关），
没有测试替身意味着这条链路只能在真实 SSE 上端到端验证。优先级：**给它补一个内存 adapter，再谈灰度**。

---

## 6. 数据附录

```
模块规模（主源）  domain 739 | app 212 | infrastructure 207 | case 117 | trigger 103 | api 25 | types 14
domain/agent 分布 runtime 331 | ledger 98 | rag 73 | memory 46 | adapter 32 | image 18 | catalog 18 | service 14 | model 9 | browser 9 | reactor 6
接口总数          137
  单实现者        64（其中 27 个是 *Port）
  零实现者        39（绝大多数是 MyBatis DAO，由 XML 实现，属正常）
Service 类        68      Port 27      Repository 34      Dao 35      Adapter 24
*Support 类       14      *Util/Utils  10
```

---

## 7. 建议动手顺序（按风险从低到高）

1. **删死代码**（零风险，立刻可做）：`adapter/port/Printer.java`、`infrastructure/adapter/port/BrowserRelaySocketAdapter.java`。
2. **抽 `LlmSettingsResolver`**（低风险，不动调用方）：把配置解析逻辑从依赖袋里拿出来单独测。
3. **给 5 个假缝补内存 adapter**（中风险，但解锁后续）：先做 `SubAgentSessionStreamPort`。
4. **合并两套执行节点**（中高风险）：先把 `PrepareAgentContextNode` 的 360 行差异逐条归因，确认哪些是真差异、哪些是复制漂移。
5. **切依赖袋**（高风险，最后做）：按字段共现分组，配合 §4 的分批。
6. 全程保护 `BaseTool` 这条缝——它是全项目唯一真正深的模块，别在第 5 步里把它加宽。
