# 剩余工具无状态化 — 任务计划

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

## 背景

把 `BaseTool` 实现从「实例持有 `AgentContext`」改为「`execute(input, context)` 显式传入」，
从而能删除 `ToolIsolation`（反射 fork + 共享锁）和 `ContextScopedTool`（反射 rebind）。

**当前进度**：69 个工具中 60 个已无状态化，剩 9 个。

**已建立的地基**（前几轮完成，不必重做）：
- `BaseTool.execute(Object, AgentContext)` default 方法
- `BaseTool.getDescription(AgentContext)` / `toParams(AgentContext)` default 方法
- `AgentToolCollectionFactory.addStatelessTool(...)` / `addTool(..., ::setAgentContext)`
- `ToolIsolation.isStateless()` —— 无字段型工具直接返回，不 fork 不加锁

---

## 剩余 9 个工具的分类（本次调查结论）

### A 档 — 可直接迁移（3 个）

| 工具 | 阻塞点 | 备注 |
|---|---|---|
| `browser/AgentBrowserTool` | 无 | `getDescription()`/`toParams()` 都是常量，不读 context；只有 `execute` 读 |
| `common/DataAnalysisTool` | `isolateFor` | 除 context 外**无任何字段**，`isolateFor` 是空转 |
| `common/DeepSearchTool` | `isolateFor` | 同上 |
| `common/MultiModalAgent` | `isolateFor` | 同上 |

`isolateFor` 的现状（三个完全同构）：
```java
public BaseTool isolateFor(AgentContext context) {
    if (context == null) throw new IllegalArgumentException(...);
    XxxTool copy = new XxxTool();      // 无参构造
    copy.setAgentContext(context);     // 唯一赋值
    return copy;                       // 复制出的实例与原实例无差异
}
```
既然实例不含任何状态，`isolateFor` 返回 `this` 即可。迁移后 `ContextIsolatableTool`
接口对这三个工具失去意义，但接口本身还有 `ToolIsolation` 在用，**本期只改工具不改接口**。

### B 档 — 需改构造/装配（2 个）

| 工具 | 阻塞点 |
|---|---|
| `common/planmode/EnterPlanModeTool` | `planArtifactStore` 是构造注入，且**不在** `CuteRuntimeDependencies` 也不在 `AgentContext` 上 |
| `common/planmode/ExitPlanModeTool` | 同上；另有一个 `Object ignoredRegistry` 的死参数构造器 |

调查结论：`PlanArtifactStore` 无法从 context 取到，所以**不能**套用 `CodeModeTool` 那招。
要迁移就得先把它挂到 `CuteRuntimeDependencies` 上 —— 那是装配层改动，超出「工具无状态化」范围。

### C 档 — 阻塞（3 个）

| 工具 | 阻塞点 |
|---|---|
| `common/AgentDispatchTool` | `SubAgentRunner` / `SubAgentRegistry` / `ActiveAgentRunRegistry` 三个构造依赖，均不在 `CuteRuntimeDependencies` 上 |
| `common/planmode/SendMessageTool` | `SubAgentRunner` / `ActiveAgentRunRegistry`，同上 |
| `common/CodeInterpreterTool` | 用户已决定暂不动 |

### 建议

**本期只做 A 档（4 个工具）**。B/C 档需要先把依赖挂到 `CuteRuntimeDependencies`，
那是独立的装配层变更，应单独排期并单独验证。

---

## 执行步骤

### 步骤 1 — `AgentBrowserTool` 迁移

**改动文件**
- `Cute-agent-domain/.../tool/browser/AgentBrowserTool.java`
- `Cute-agent-domain/.../tool/factory/AgentToolCollectionFactory.java`（第 649 行）
- `Cute-agent-infrastructure/.../codemode/BrowserCodeCapability.java`（若引用）
- `Cute-agent-app/src/test/.../AgentBrowserToolTest.java`（6 处 `setAgentContext`）

**具体操作**
1. 删 `import lombok.Setter`、`@Setter`、`private AgentContext agentContext;`
2. 加 `execute(Object)` 委托：
   ```java
   @Override
   public Object execute(Object input) {
       return execute(input, null);
   }
   ```
3. `execute(Object input)` → `execute(Object input, AgentContext context)`
4. 方法体内 `agentContext` → `context`（共 13 处，见下方清单）
5. factory: `addTool(..., AgentBrowserTool::setAgentContext)` → `addStatelessTool(...)`
6. `AgentBrowserToolTest`：删 `tool.setAgentContext(ctx)`，`tool.execute(x)` → `tool.execute(x, ctx)`

**`agentContext` 出现位置**（第 38/65/68/73/94/168/173/175/188/197/202/206 行）
注意 225/227 行是 `firstTool` / `secondTool` 两个实例，分别绑 `first` / `second`。

**verify**: `mvn clean test -pl Cute-agent-domain -am -DskipTests=false` → 545 tests, 0 failures

---

### 步骤 2 — 三个 `ContextIsolatableTool` 迁移

**改动文件**（每个工具 3 处）
- `Cute-agent-domain/.../tool/common/DataAnalysisTool.java`
- `Cute-agent-domain/.../tool/common/DeepSearchTool.java`
- `Cute-agent-domain/.../tool/common/MultiModalAgent.java`
- `Cute-agent-domain/.../tool/factory/AgentToolCollectionFactory.java`（214/280/300 行）

**具体操作**（三个工具同构，逐个做）
1. 删 `@Data`、`import lombok.Data`、`private AgentContext agentContext;`
2. 删整个 `isolateFor(...)` 方法 —— 实例无状态，`ToolIsolation.isStateless()` 会直接返回 `this`
3. 类声明去掉 `implements ContextIsolatableTool`
4. 加 `execute(Object)` 委托，`execute(Object)` → `execute(Object, AgentContext context)`
5. 方法体内 `agentContext` → `context`
6. factory: `addTool(..., XxxTool::setAgentContext)` → `addStatelessTool(...)`

**风险点**：`MultiModalAgent` 有 `MultiModalAgentToolTest`，其中直接调
`multiModalAgent.setAgentContext(agentContext)` —— 需同步改测试。

**verify**: `mvn clean test -pl Cute-agent-domain -am -DskipTests=false` → 545 tests, 0 failures

---

### 步骤 3 — 测试与全量验证

**改动文件**
- `Cute-agent-app/src/test/.../AgentBrowserToolTest.java`
- `Cute-agent-app/src/test/.../MultiModalAgentToolTest.java`
- 其它因 `setAgentContext` 消失而报错的测试

**verify**
1. `mvn clean compile -DskipTests` → exit 0
2. `mvn clean test -pl Cute-agent-domain -am -DskipTests=false` → 545 tests, 0 failures
3. `mvn clean test -pl Cute-agent-app -am -DskipTests=false -Dtest='*Browser*Test,*MultiModal*,*DataAnalysis*,*DeepSearch*,*BoundaryTest,AgentToolCollectionFactoryTest' -Dsurefire.failIfNoSpecifiedTests=false` → 0 failures
4. `mvn clean test -pl Cute-agent-app -am -DskipTests=false` → **必须与基线 831 tests / 2 failures / 37 errors 完全一致**（这 2+37 是预存的 MySQL/profile/Lombok 环境问题，与本次无关）

---

## 硬性约束（来自前几轮的教训）

1. **绝不批量替换 `addTool(..., X::setAgentContext)`**。前几轮两次误伤 C 档工具
   （一次 6 个，一次 3 个），都会静默把 `null` 传给仍持有字段的工具。
   每次改 factory 后必须逐个核对类的字段状态。

2. **改接口 default 方法后，全局搜 `mock(BaseTool.class)`**。
   上一轮 `ReActAgent` 改调 `getDescription(context)` 导致
   `DigitalEmployeePromptFormattingTest` 失败 —— mock 不执行 default 实现，返回 null。

3. **一律 `mvn clean test`**。增量编译会残留旧 class，产生两类假象：
   - 假失败（`Unresolved compilation problem` / `missing type X$XBuilder`）
   - 假成功（`mvn compile` 报 SUCCESS 而 `mvn test` 才暴露）

4. **`mvn test -pl Cute-agent-app` 必须带 `-am`**，否则用本地仓库的旧 domain jar，
   报一堆假的「参数列表长度不同」。

5. **测试里 `execute` 的参数顺序是 `(input, context)`**。
   前几轮三次把 `ctx` 写进 `Map.of(...)` 内部。改完必须 grep 复核。

6. **改完 factory 必须核对**：
   ```
   grep -n "addTool(toolCollection" AgentToolCollectionFactory.java
   ```
   预期只剩 B/C 档那 5 个工具的注册。

---

## 完成判据

- [ ] `AgentBrowserTool` 无 `agentContext` 字段，factory 用 `addStatelessTool`
- [ ] `DataAnalysisTool` / `DeepSearchTool` / `MultiModalAgent` 无 `agentContext` 字段、
      无 `isolateFor`，factory 用 `addStatelessTool`
- [ ] `grep -rln "private AgentContext agentContext" tool/` 从 9 个降到 5 个
      （剩 `AgentDispatchTool`、`EnterPlanModeTool`、`ExitPlanModeTool`、
       `SendMessageTool`、`CodeInterpreterTool` + `ToolCollection`）
- [ ] domain 545 tests 0 failures
- [ ] app 全量与基线逐位一致（831 / 2 / 37）
