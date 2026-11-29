# DeepSearch observation 修复 + ToolView 收口 开发计划

> 状态：**任务 A 已执行完毕；任务 B 按建议不做**
> 前置：`RunControl` 拆分已完成（AgentContext 717 → 620 行，domain 545/0）
> 基线失败（与本计划无关，不修）：`ConfigProfileLoadingTest`、`DataSourceConfigProfileTest`、3 个 `*DaoTest`（需真实 MySQL）、`DeepSearchBuilderCompatibilityTest`

## 执行结果（2026-10-25）

| 任务 | 结果 |
|---|---|
| A. DeepSearch 测试修复 | ✅ 完成。`DeepSearchLlmObservationTest` 3/0 |
| B. ToolView | ⏭️ 不做。实测后护栏价值不成立（见 B.5.1 / B.7） |
| `buildLlmObservation()` 死代码 | ⏸️ 仅登记，未删（等你确认） |

**全量验证**：domain 545/0；app **833 / 2 / 35**（ERROR 由 37 降至 35，正好是修掉的 2 个）。

剩余 6 个失败类全部是基线项：
```
ConfigProfileLoadingTest / DataSourceConfigProfileTest
AiClientApiDaoTest / AiClientModelDaoTest / AiClientToolMcpConfigDaoTest   (需真实 MySQL)
DeepSearchBuilderCompatibilityTest
```

### A-1 实际改法与计划的差异

计划里写的「断言 `llmData` 是 `DeepSearchObservationOutput`」在实施时调整了：改为
`JSONObject llmObservation = (JSONObject) JSON.toJSON(payload.getLlmData())`，
保留原测试的全部字段断言（`results[0].docs` 数量、`summary` 截断、`subQueries` 数量），
只把取值来源从 `payload.getLlmObservation()` 换成 `payload.getLlmData()`，
并显式钉住 `assertNull(payload.getLlmObservation())`。

**中间踩过一个坑**：一度改用 `ToolObservationFormatter.format("deep_search", llmData)` 取观察文本，
但 `projectDeepSearch` 产出的是 Markdown 散文（正文 + `## Chapters` + `## Sources`），
不是 JSON，`JSON.parseObject` 直接抛 `JSONException`。原测试断言的是 `buildPayload`
构造的对象字段，不是最终投影文本——所以正确做法是断言 `llmData`。

---

## 任务 A：`DeepSearchLlmObservationTest` 修复

### A.1 现状核实结论

三条已核实的事实，决定了修复方向：

**事实 1：`fromData(data, structuredOutput)` 不填 `llmObservation` 是正确设计，不是缺陷。**

`ToolExecutionPipeline.normalizeToolResultPayload`（第 484-505 行）就是这个「中央 serialize」：

```java
String llmObservation = payload.getLlmObservation();
if (StringUtils.isBlank(llmObservation)) {
    String compact = failed ? null : ToolObservationFormatter.format(toolName, payload.getLlmData());
    ...
    llmObservation = ToolObservationBudget.apply(agent.getContext(), toolName, compact);
}
```

所以 `llmObservation` 为 null 时，生产路径会从 `llmData` 投影生成。`ToolExecutionPipeline:259` / `:593` 另有 `StringUtils.defaultIfBlank(payload.getLlmObservation(), toolResult)` 兜底。

**结论：`fromData` 不需要改。** 改它会波及 `ImageGenerationTool:381`、`okData(tool, fields, structuredOutput)` 等 ledger 路径。

**事实 2：`DeepSearchStructuredResultBuilder.buildLlmObservation()` 是死代码。**

```
grep -rn "buildLlmObservation" --include="*.java" .
→ 仅 1 处：定义处 DeepSearchStructuredResultBuilder.java:129
```

生产零调用。而它与 `buildPayload` 内部的 `DeepSearchObservationOutput` 构造**逐字段重复**（同样的 `.tool().query().subQueries().chapters().results().answerSummary()`）。

**事实 3：`buildPayload` 明明构造了 observation，却丢掉了它。**

```java
public ToolResultPayload buildPayload(String fallbackAnswer) {
    ...
    DeepSearchObservationOutput observation = DeepSearchObservationOutput.builder()...build();
    return ToolResultPayload.fromData(observation, output);   // ← observation 作为 llmData，但没序列化成 llmObservation
}
```

`observation` 确实传进去了（作为 `llmData`），但没序列化进 `llmObservation` 字段。测试断言 `payload.getLlmObservation()` 非 null，因此失败。

**根因定性**：`buildPayload` 在无状态化改造时从「自填 llmObservation」改成「交给中央 serialize」，但测试没跟着改。**是测试滞后，不是产品缺陷。**

### A.2 两个可选修法

#### 方案 A-1（推荐）：修测试，验证「llmData 承载 observation」

测试改为断言 `payload.getLlmData()` 是 `DeepSearchObservationOutput` 且字段正确，`llmObservation` 断言移除（因为按设计就该是 null）。

**理由**：不改任何生产代码，符合实际设计契约。

**改动量**：1 个测试文件，2 个用例，约 20 行。

```java
ToolResultPayload payload = builder.buildPayload("fallback");
DeepSearchToolOutput structuredOutput = (DeepSearchToolOutput) payload.getStructuredOutput();
// 按设计：observation 走 llmData，由 ToolExecutionPipeline.normalizeToolResultPayload 投影
DeepSearchObservationOutput observation = (DeepSearchObservationOutput) payload.getLlmData();
JSONObject asJson = JSON.parseObject(JSON.toJSONString(observation));

Assert.assertNotNull(structuredOutput);
Assert.assertEquals("deep_search", structuredOutput.getToolName());
...
Assert.assertFalse(asJson.containsKey("stages"));       // 原 llmObservation 断言搬到这里
Assert.assertEquals(2, asJson.getJSONArray("results").size());
...
Assert.assertNull(payload.getLlmObservation());         // 显式钉住「交给中央 serialize」的契约
```

**风险**：低。纯测试改动。

---

#### 方案 A-2：让 `buildPayload` 自填 `llmObservation`

> **已否决。** 下方「必须先验证」一项已执行，结论见 A.2.1。

```java
public ToolResultPayload buildPayload(String fallbackAnswer) {
    ...
    return ToolResultPayload.builder()
            .llmData(observation)
            .structuredOutput(output)
            .llmObservation(JSON.toJSONString(observation))
            .failed(Boolean.FALSE)
            .build();
}
```

同时删掉死代码 `buildLlmObservation()`（约 15 行）。

**优点**：
- 测试一行不改就能过
- 删掉 15 行死代码

**缺点**：
- **会绕过 `ToolObservationFormatter` 的 deep_search 专用投影器**（见 A.2.1）
- 偏离「observation 由中央 serialize 生成」的统一契约

### A.2.1 否决 A-2 的实测证据

`ToolObservationFormatter.java:54` 注册了 deep_search 专用投影器：

```java
Map.entry("deep_search", ToolObservationFormatter::projectDeepSearch),
```

第 84 行注释写明了它存在的原因：

> `llmData` 不一定是 Map：deep_search 等工具传的是 POJO，这里统一归一化后再投影。

也就是说，`llmData`（`DeepSearchObservationOutput` POJO）→ `projectDeepSearch` → 模型可见 observation，这条链路是**有意设计的**。`buildPayload` 自填 `llmObservation` 会让 `normalizeToolResultPayload` 跳过整条投影链（因为 `StringUtils.isBlank(llmObservation)` 不再成立），模型收到的观察文本会变成未经投影的完整 JSON。

**结论：A-2 不可行。只能走 A-1。**

### A.3 推荐

**执行 A-1。** 生产代码零改动，且是唯一不破坏投影链的方案。

### A.4 验证

```bash
mvn test -pl Cute-agent-app -am -Dtest=DeepSearchLlmObservationTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false
# 期望：Tests run: 3, Failures: 0, Errors: 0
```

**额外验证投影链未被破坏**：A-1 只改测试，理论上不影响，但改完仍需跑 app 全量确认 833/2/37。

### A.5 附带清理（可选，需你确认）

`DeepSearchStructuredResultBuilder.buildLlmObservation()`（第 129-141 行）生产零调用，且与 `buildPayload` 内构造重复。按项目约定「发现无关死代码先指出、不擅自删」，**此处仅登记，等你确认后再删**。

---

## 任务 B：`ToolView` 收口

### B.1 先明确：这不是 ZCode 的 `ToolExecutionContext`

ZCode 的 `ToolExecutionContext`（`tool/types.ts:128`）是**独立对象**，约 50 个字段全是 tool-call 级别（`toolCallId` / `traceId` / `abortSignal` / `readFileState` / `artifactStore` …），handler 拿不到 `AgentRuntimeInternal`。

你的现状不同：**69 个工具已经无状态化**，`BaseTool.execute(input, AgentContext)` 已能拿到 context。所以 `ToolView` 不是补一个缺失的能力，而是**收窄工具可见面**。

**收益是编译期约束，不是运行时行为。** 这点必须先说清楚——如果只是为了「看起来对齐 ZCode」，不值得做。

### B.2 现状核实

```
实现 BaseTool 的类            39
覆写 execute(input, AgentContext)  45
只覆写 execute(Object) 的        1  （AbstractWorkspacePathTool，抽象基类）
```

`ToolCollection` 已有双签名：
```java
public Object execute(String name, Object toolInput)                       // :166
public Object execute(String name, Object toolInput, AgentContext context)  // :175
public Object executeResolved(String name, Object toolInput)               // :198
public Object executeResolved(String name, Object toolInput, AgentContext)  // :208
```

**工具包内从 context 读取的口子（实测 300+ 次）**：

| accessor | 次数 |
|---|---|
| `getRequestId` | 96 |
| `getRuntimeDependencies` | 95 |
| `getSessionId` | 37 |
| `getPrinter` | 33 |
| `getWorkspaceRoot` | 28 |
| `getCurrentToolArtifactSource` | 15 |
| `getToolCollection` | 14 |
| `getProductFiles` / `getDisabledSkillNames` | 8 / 8 |
| `requireBackgroundTasks` / `requireSessionTaskList` | 13 |
| `getUserId` | 7 |
| `getLtmOwner` | 6 |
| `getAgentRunState` | 5 |
| 其余 17 个 accessor | 各 1-7 |

### B.3 设计

```java
package org.wwz.ai.domain.agent.runtime.tool;

/**
 * 工具可见的 Agent 运行时视图。
 *
 * <p>工具只能看到执行一次调用所需的事实：身份、依赖、工作区、产物来源、
 * 共享任务表。控制面（取消/注入/关闭）与提示词装配不在此暴露——
 * 工具改不了 run 的生命周期，也不该依赖 prompt 布局。</p>
 */
public interface ToolView {

    // ---- 身份 ----
    String getRequestId();
    String getSessionId();
    String getUserId();

    // ---- 依赖与输出 ----
    CuteRuntimeDependencies getRuntimeDependencies();
    Printer getPrinter();

    // ---- 工作区与文件 ----
    String getWorkspaceRoot();
    List<File> getProductFiles();
    ToolArtifactSource getCurrentToolArtifactSource();
    ToolArtifactSource requireCurrentToolArtifactSource(String toolName);
    ToolArtifactBinding registerGeneratedArtifact(ToolArtifactSource source, File file);
    List<ToolArtifactBinding> getArtifactBindingsByToolCallId(String toolCallId);

    // ---- 工具与能力开关 ----
    ToolCollection getToolCollection();
    Set<String> getDisabledSkillNames();
    Set<String> getDisabledMcpIds();
    Set<String> getToolDispatchWhitelist();

    // ---- 共享任务表（工具要读写） ----
    SessionTaskListStore requireSessionTaskList();
    RuntimeBackgroundTaskRegistry requireBackgroundTasks();

    // ---- 账本 ----
    AgentRunState getAgentRunState();
    AgentExecutionRecorder getExecutionRecorder();

    // ---- 记忆 ----
    LtmOwner getLtmOwner();

    // ---- Plan Mode ----
    PlanModeState requirePlanModeState();
}
```

`AgentContext implements ToolView` —— 因为已有全部同名方法，**零实现成本**。

### B.4 关键取舍：`BaseTool` 签名怎么改

**结论：不改 `BaseTool` 签名，不加 `ToolView` 重载。** 下面是实测依据。

原本设想给 `BaseTool` 加一个 `default Object execute(Object input, ToolView view)` 重载。**实测否决**：

```
grep -rn "execute([^,)]*,\s*null)" --include="*.java" .
→ 45 处
```

分布（每处都是 `execute(input, null)`）：

| 位置 | 说明 |
|---|---|
| 45 个工具类的 `execute(Object input)` 回落实现 | `return execute(input, null);` |
| `StatelessToolSharingTest:200` | 测试桩 |

**45 个调用点全部是 `execute(input, null)` 这种字面量 null。** 一旦存在 `execute(Object, AgentContext)` 和 `execute(Object, ToolView)` 两个重载，`null` 无法确定匹配哪个 → **全部编译失败**。

有人会想「那就全部加 `(AgentContext) null` 强转」——那是 45 处纯噪音改动，换来一个没人用的重载。不值得。

**采用方案：`ToolView` 只作为可选收窄手段，不进 `BaseTool` 签名。**

```java
// 工具内部按需收窄，不影响方法签名
public Object execute(Object input, AgentContext context) {
    ToolView view = context;              // 编译器保证只能调 ToolView 上的方法
    String root = view.getWorkspaceRoot();
}
```

**收益变化**：从「编译期强制」降为「可选收窄」。诚实地说，这让任务 B 的价值下降了一档——它不再是护栏，只是一个可用工具。

### B.5 分阶段执行

#### B.5.1 阶段 0：可行性验证 —— **已完成，结论如下**

| 步骤 | 结果 |
|---|---|
| 0.1 `execute(x, null)` 歧义调用点 | **45 处**（44 个工具 + 1 个测试桩） |
| 0.2 重载方案可行性 | **否决**。45 处字面量 null 全部歧义 |
| 0.3 `AgentContext implements ToolView` 签名冲突 | 无。所有接口方法与现有 getter 同名同签名 |

**阶段 0 结论：`BaseTool` 签名不动。`ToolView` 降级为「工具内部可选收窄」。**

这直接降低了任务 B 的定位——它不再是编译期护栏，只是提供了一个窄接口。**是否还值得做，见 B.7。**

#### B.5.2 阶段 1：加 `ToolView` + `AgentContext implements ToolView`

- 新增 `ToolView.java`（约 60 行接口）
- `AgentContext` 加 `implements ToolView`
- **零其他改动**，全量编译 + 测试

验证：`mvn clean test -pl Cute-agent-domain -am` → 545/0

工作量：半天。风险：零（纯新增接口）。

#### B.5.3 阶段 2：迁移工具（按收益排序，不一次做完）

按工具对 context 的依赖强度分三批：

| 批次 | 特征 | 预估数量 |
|---|---|---|
| 1 | 只用 `getRequestId` / `getWorkspaceRoot` / `getRuntimeDependencies` | ~20 |
| 2 | 额外用 `getCurrentToolArtifactSource` / `requireBackgroundTasks` | ~15 |
| 3 | 用 `getToolCollection` / `getAgentRunState` / `getLtmOwner` | ~10 |

每批做完独立编译 + 测试。

**注意**：因为 `BaseTool` 签名不变，阶段 2 是「在工具方法体内声明 `ToolView view = context;`」的机械改动。**它不产生任何编译期强制力**——任何工具仍然可以直接用 `context`。所以阶段 2 的实际收益接近于零，除非同时做阶段 3。

#### B.5.4 阶段 3：护栏测试 —— **前提不成立**

原计划加一条反射断言：tool 包下工具方法签名只接受 `ToolView`。**但阶段 0 已否决签名改动，工具签名仍然是 `AgentContext`。**

因此这条护栏**无法实现**。可退而求其次做一个弱版本：断言工具方法体内不出现 `context.getRunCancellation()` / `getPrinter()` 等控制面调用——但这需要字节码分析或源码扫描，脆弱且易误报。

**结论：阶段 3 取消。**

### B.6 成本与收益（修正后）

| 项 | 评估 |
|---|---|
| 阶段 1 工作量 | 半天，零风险 |
| 阶段 2 工作量 | 2-3 天（69 个工具，纯机械） |
| 阶段 3 | **取消**（前提不成立） |
| 运行时收益 | **无** |
| 编译期收益 | **无**（签名未变，无法强制） |
| 实际收益 | 仅「提供一个可选的窄接口」，无人强制使用 |
| 风险 | 阶段 2 的机械改动带来 review 成本，收益不成正比 |

### B.7 我的建议（修正后）

**任务 B 建议不做，或只做阶段 1。**

原本设想的价值是「编译期强制工具只能用窄接口」。实测后这个价值**不存在**：

1. 加 `ToolView` 重载 → 45 处 `execute(input, null)` 歧义，否决
2. 不加重载 → 只能靠工具自觉声明 `ToolView view = context;`，无强制力
3. 护栏测试 → 依赖签名改动，前提不成立，取消

剩下的只有一个 60 行的接口和「以后可以自愿用」。**这不是护栏，是约定。**

**如果一定要做，只做阶段 1**：成本半天、零风险，为将来 `AgentContext` 继续拆分留一个收口点。阶段 2 的 69 文件机械改动不值得。

**真正能让 `ToolView` 产生强制力的前提**是：`AgentContext` 内部不再直接持有那些工具不需要的字段（比如控制面已经搬进 `RunControl`，下一步可以把 `RunControl` 从工具可见面里彻底排除）。那时工具想拿也拿不到，不需要签名约束。

**换句话说：`ToolView` 的强制力来自「AgentContext 真的不给」，而不是来自「签名声明」。** 这需要继续拆 `AgentContext`，而不是加接口。

---

## 总体验证清单

每个任务完成后都必须跑：

```bash
# 1. 全量 clean（增量编译会产生假通过/假失败）
mvn clean test -pl Cute-agent-domain -am -DskipTests=false
# 期望：545 / 0

# 2. app 全量
mvn clean test -pl Cute-agent-app -am -DskipTests=false
# 期望：833 / 2 / 37（基线）

# 3. 失败类必须逐项比对基线清单
grep -aE "Tests run:.*(Failures: [1-9]|Errors: [1-9])" \
  Cute-agent-app/target/surefire-reports/*.txt
```

---

## 附录：本次 `RunControl` 拆分留下的经验

1. **Lombok `@Builder` 无法手写部分方法并访问自动生成的 builder 字段。** 一旦定义 `AgentContextBuilder`，Lombok 停止注入字段，`this.control` 无法解析。实测复现：
   ```
   error: 找不到符号 control
   ```
   替代方案：给值对象加流式 setter（`withCancellation` / `withBackgroundTasks`），调用点改为 `.control(new RunControl().withX(...))`。

2. **`mvn compile` 不 clean 会用旧 class 掩盖错误。** 本次 `SubAgentContextFactory:120` 的 `.runCancellation(...)` 残留就是被增量编译藏住的，`clean test` 才暴露。**每次验证必须 clean。**

3. **IDE 的 `builder() is undefined` / `getXxx() is undefined` 是 Lombok 噪声**，IDE 不跑注解处理。以 `mvn` 为准。

4. **surefire 2.6 不把 `Assume` 记为 skipped**，显示 `Skipped: 0` 但实际未执行。判断是否真的执行要看测试耗时和副作用。
