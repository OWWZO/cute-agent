---
title: 工具契约质量对齐 ZCode 计划
type: plan
status: active
owner: wwz
created: 2026-12-15
last_reviewed: 2026-12-16
scope: domain + case + infrastructure + app + trigger + docs
---

# 工具契约质量对齐 ZCode 计划

> 目标：把 Cute-agent 的**工具契约**从“接口只有名字 + 描述 + 入参 schema + execute”，
> 升级成 ZCode 那样“每个工具都有一份可声明、可校验、可被运行时消费的完整契约”：
> 输入/输出 schema、权限、风险、副作用范围、结果预算、超时、取消、trace 全部显式化。
>
> 本文只做**契约质量**对齐，不照搬 ZCode 的产品形态（不引入动态工作流、不放开工作区边界、
> 不引入 Agent `outputFile`、不替换 Cute 的工具名与中文描述风格）。
>
> 当前状态：**P0 + P1 + P2 + P3 已实施并验证**（见第 9、10、11 节）；P4–P5 待启动。

## 0. 先说清楚：这次要解决的不是“文案问题”

当前问题不是某个工具的描述写得不好，而是**契约没有分层**：

| 层 | ZCode | Cute-agent 现状 |
|---|---|---|
| 声明 | `ToolContractDeclaration` 一份对象声明全部能力 | 只有 `getName / getDescription / toParams / execute` |
| 输出 | 每个工具有 `outputSchema` | 只有 `ToolResultPayload.llmData`（任意 `Object`） |
| 权限 | `ToolPermissionSpec`（permission / riskLevel / sideEffectScope / needsApproval / alwaysAsk） | `ToolAccessPolicy` 按工具名/类别硬编码 |
| 预算 | `ToolResultBudget`（maxInlineBytes / maxModelBytes / strategy / preview / artifact） | `ToolObservationBudget.CAPS_BY_TOOL` 硬编码 Map |
| 超时 | `ToolTimeoutPolicy`（none / timed + defaultMs / maxMs / allowCallOverride / cleanupGraceMs） | 由各工具自己读参数，无统一策略 |
| 取消 | `ToolCancellationPolicy`（supported / cleanup / userVisibleMessage） | 依赖 `ActiveAgentRunRegistry`，无统一声明 |
| 校验 | `validateInput` + `strict` | 各工具内部 `ToolArgs` 宽松解析 |
| 模型可见文本 | `formatModelContent` 为契约的一部分 | `ToolObservationFormatter` 中按工具名硬编码 projector |

结果是：**同一件事在五个地方各写一遍**（工具类、AccessPolicy、ObservationBudget、
ObservationFormatter、ToolSchemaNormalizer），任何一处改动都可能与其余四处不一致，
模型看到的行为也就无法从“工具声明”推导出来。这就是要根治的点。

## 1. 目标与非目标

### 1.1 目标

1. **契约单一来源**：一个工具的全部能力（schema、权限、预算、超时、取消、trace）
   只在一处声明，运行时全部从这份声明读取。
2. **输出强类型**：核心工具声明 `outputSchema`，返回结构与声明一致，可被测试校验。
3. **输入可校验**：入参在进入 `execute` 前统一校验，非法输入返回结构化失败而非异常。
4. **元数据可推导**：`readOnly / destructive / concurrentSafe / sideEffectScope / riskLevel`
   由声明推导，不再散落在调度器和权限判断里。
5. **零行为回归**：默认值保证未迁移工具的模型可见描述、入参 schema、返回文本完全不变。
6. **可审计**：新增契约覆盖测试，保证“暴露给模型的每个工具都能解析到契约”。

### 1.2 非目标（明确不做）

- 不引入 ZCode 的 `create-workflow` / `amend-workflow` / 动态工作流体系。
- 不把 `workspace_*` 改成任意绝对路径；Cute 的工作区边界是产品约束，保留。
- 不引入 Agent 的 `outputFile` / `canReadOutputFile`。
- 不引入 `providerNative` 工具（ZCode 里用于托管给 provider 的原生工具）。
- 不重命名任何工具，不改中文工具描述语气，不改前端工具卡片协议。
  - 后续边界说明（2026-12-22）：本计划“不重命名任何工具”只代表当时范围；原生工具 canonical 名称统一为 snake_case、旧名仅做入口 alias 的后续专项以 `docs/plans/active/2026-12-22-tool-contract-alignment-and-naming-plan.md` 为准，本计划其余契约/权限/预算体系仍然有效。
- 不删除 `AgentList`，不改变其逻辑，只补契约与描述措辞。
- 不为了“对齐”而一次性重写全部工具实现；按阶段推进，每阶段可独立回滚。

## 2. 当前差距清单（按影响排序）

### 2.1 契约模型缺失

- `BaseTool` 只有 `getName / getDescription / toParams / execute`，没有 `contract()`。
- 没有 `outputSchema`，`ToolResultPayload.llmData` 是 `Object`，任何形状都能返回。
- 没有工具级 `timeout / cancellation / trace` 声明。
- 没有 `metadata`（`readOnly / destructive / concurrentSafe / allowedInPlanMode`）。
- 没有 `aliases`，旧参数名只能靠工具内部兼容。

### 2.2 运行时逻辑分散

- `ToolAccessPolicy`：按工具名判断是否只读/需要审批。
- `ToolObservationBudget`：`CAPS_BY_TOOL` 硬编码 5 个工具的预算，其余走默认值。
- `ToolObservationFormatter`：按工具名硬编码模型可见文本 projector。
- `ToolSchemaNormalizer`：只补空 `object` schema，不做契约校验。
- `ToolExecutionPipeline` / `ToolBatchRunner`：并发安全、超时、取消各自判断。

### 2.3 输入校验宽松

- 入参主要靠 `ToolArgs` 在 `execute` 内部解析，缺字段时可能抛异常或返回不一致错误。
- 没有“必填 / 类型 / 枚举 / 范围”的统一校验，也没有旧参数别名归一化。

### 2.4 具体工具能力差距（只列需要补契约/输出的，不盲目扩功能）

| 工具 | Cute 现状 | ZCode 参考 | 本计划处理 |
|---|---|---|---|
| `workspace_read` | 返回文本 + 行号选项 | `Read` 支持 PDF/图片/视频、`offset/limit` | 只补 `outputSchema` 与元数据，媒体能力单独立项 |
| `workspace_write` | 简化返回 | `Write` 返回 `structuredPatch/originalFile/gitDiff` | 补 `outputSchema`，不新增 git diff 能力 |
| `workspace_edit` | 简化返回 | `Edit` 返回 patch 结构 | 同上 |
| `workspace_glob` | 基础字段 | 支持 `head_limit/offset` | 补契约；参数扩展按需另开 |
| `workspace_grep` | `path/pattern/regex/case_sensitive` | 支持 `output_mode/-A/-B/-C/-i/-o/type/head_limit/offset/multiline` | 补契约 + 分批补高频参数（见 P4） |
| `Bash` | `intent/command/timeout_sec` | `command/timeout/description/run_in_background/dangerouslyDisableSandbox` | 补契约与结构化状态；后台执行单独评估 |
| `WebSearch` | `provider/hits/reminder` | `query/results/sources/summary/durationMs/modelUsage` | 补 `outputSchema`，保留现有 provider 路由 |
| `WebFetch` | `content/degraded/extractError/hint` | `finalUrl/status/redirects/cacheHit/artifactPath/truncated` | 补 `outputSchema`，不改变抓取实现 |
| `TodoWrite` | `oldCount/newCount/tasks` | `oldTodos/todos/summary` | 补契约，输出字段保持兼容 |
| `AskUserQuestion` | 简化 | 有 `preview/annotations/metadata` | 补契约；新增字段按需 |
| `Skill` | `skills_search` + `skill_view` | 单个 `Skill` | 保持双工具，补契约 |
| `Agent` | 已基本对齐 | 有 `usage` 可选 | 补契约元数据 + 可选 `usage` |
| `TaskStop` / `AgentList` / `SendMessage` | 已可用 | ZCode 有对应 | 补契约，逻辑不动 |

## 3. 目标契约模型（Java 侧设计）

### 3.1 新增 domain 包

包路径：`org.wwz.ai.domain.agent.runtime.tool.contract`

```
ToolContract.java               // 聚合根，对齐 ToolContractDeclaration
ToolMetadata.java               // name/description/readOnly/destructive/concurrentSafe/allowedInPlanMode
ToolPermissionPolicy.java       // permission/reason/riskLevel/sideEffectScope/needsApproval/alwaysAsk
ToolResultBudgetPolicy.java     // maxInlineBytes/maxModelBytes/strategy/preview/artifact
ToolTimeoutPolicy.java          // none | timed(defaultMs,maxMs,allowCallOverride,cleanupGraceMs)
ToolCancellationPolicy.java     // supported/cleanup/userVisibleMessage
ToolTracePolicy.java            // required/propagateToAdapters/recordInput/recordOutput
ToolSideEffectScope.java        // enum: none/workspace/git/network/system/session/userInteraction
ToolRiskLevel.java              // enum: low/medium/high（与现有 RiskLevel 对齐）
ToolOutputSchema.java           // 轻量 schema 描述 + 校验入口
ToolContractRegistry.java       // 解析、补默认值、校验覆盖、对外查询
```

设计要点：

- `ToolContract` 用 Lombok `@Builder` + `@With`，便于工具覆写局部字段。
- `ToolContractRegistry` 负责“未声明 → 兼容默认值”的推导，工具类本身不写默认值。
- 所有枚举与现有 `ToolAccessPolicy` / 前端 `riskLevel` 取值对齐，避免新增第二套词表。

### 3.2 `BaseTool` 扩展（向后兼容）

```java
default ToolContract contract(AgentContext context) {
    return ToolContractRegistry.defaultsFor(this, context);
}
```

- 只有需要显式声明的工具覆写 `contract`。
- `contract` 不替代 `getDescription / toParams`，而是引用它们，保证 prompt 快照不变。
- MCP / Python / 动态工具在注册时由 `ToolContractRegistry` 合成契约，失败则降级默认值并记录日志。

### 3.3 运行时接线点

| 现状 | 改为 |
|---|---|
| `ToolObservationBudget.CAPS_BY_TOOL` | 读 `ToolResultBudgetPolicy.maxModelBytes` |
| `ToolAccessPolicy` 工具名判断 | 读 `ToolPermissionPolicy`，保留现有策略作为兜底 |
| `ToolBatchRunner` 并发判断 | 读 `ToolMetadata.concurrentSafe` |
| `ToolExecutionPipeline` 超时/取消 | 读 `ToolTimeoutPolicy` / `ToolCancellationPolicy` |
| `ToolObservationFormatter` projector | 优先读 `ToolContract.modelContentFormatter`，未声明回退现有 projector |
| `ToolSchemaNormalizer` | 先做契约校验，再补默认 schema |

## 4. 分阶段实施计划

### P0 · 契约模型落地 + 覆盖审计（不改行为）

**目标**：先把“契约对象”建起来，并证明每个工具都能拿到契约，行为零变化。

步骤：

1. 新增 `contract` 包与全部契约类（枚举 + Builder）。
2. `ToolContractRegistry` 实现：
   - 从 `BaseTool` 读取 name/description/params；
   - 生成兼容默认值（预算 30KB、超时 none、取消 unsupported、权限按现有 `ToolAccessPolicy` 推导）；
   - 提供 `contractOf(toolName)` 查询。
3. `BaseTool` 增加 `default contract(...)`，不覆写任何实现。
4. 新增测试 `ToolContractCoverageTest`：
   - 遍历 `AgentToolCollectionFactory` 注册的全部工具；
   - 断言每个工具都能解析出非空契约；
   - 断言契约里的 description / params 与 `getDescription()/toParams()` 快照一致。
5. 新增 golden 快照 `tool-contract-baseline.json`（测试资源），锁定当前 schema 序列化结果，
   防止后续阶段意外改变 prompt。

验证：

- `ToolContractCoverageTest` 通过；
- 全部现有测试通过；
- `git diff` 中没有任何工具行为代码被修改（只新增契约层）。

### P1 · 元数据默认值与运行时接线（仍不改行为）

**目标**：让运行时真正从契约读取，但默认值必须与现状等价。

步骤：

1. 为每个工具声明 `ToolMetadata`：
   - `readOnly`：`workspace_read/glob/grep/list`、`WebSearch`、`WebFetch`、`AgentList`、`SkillView`、`SkillsSearch`；
   - `destructive`：`Bash`、`workspace_write/edit`、`CodeMode`、`HostCli`、`TaskStop`；
   - `concurrentSafe`：只读检索类为 true，写入/终端类为 false；
   - `allowedInPlanMode`：只读类为 true。
2. 声明 `ToolPermissionPolicy`，与现有 `ToolAccessPolicy` 逐条比对，确保判定结果一致。
3. 声明 `ToolResultBudgetPolicy`，把 `CAPS_BY_TOOL` 的 5 个值搬进对应工具契约，其余用默认值。
4. 声明 `ToolTimeoutPolicy` / `ToolCancellationPolicy`：
   - `Bash` 用 `timed`，默认值与现有 `timeout_sec` 默认值一致；
   - 长任务工具声明 `cancellation.supported=true`，其余为 false。
5. 接线改造：
   - `ToolObservationBudget.apply` 改为接收契约；
   - `ToolAccessPolicy` 判断改为先读契约、后走旧逻辑；
   - `ToolBatchRunner` 并发开关读 `metadata.concurrentSafe`。
6. 新增等价性测试 `ToolContractBehaviorEquivalenceTest`：
   - 同一批输入下，改造前后 `readOnly/needsApproval/预算/模型可见文本` 完全一致。

验证：

- 等价性测试通过；
- 删除 `ToolObservationBudget.CAPS_BY_TOOL` 后测试仍通过（证明预算已迁移）；
- 全量测试通过。

### P2 · 结构化输出（outputSchema）

**目标**：核心工具的输出从“任意 Object”变成“声明 + 校验”。

步骤：

1. 定义统一输出信封 `ToolOutputEnvelope`（沿用现有 `tool + ok` 信封，不破坏前端）：
   `tool`、`ok`、`data`、`error{code,message}`、`meta{truncated,artifactPath,durationMs}`。
2. 为以下工具声明 `outputSchema` 并落测试：
   - `workspace_read / write / edit / glob / grep / list`
   - `Bash`
   - `WebSearch / WebFetch`
   - `TodoWrite`
   - `Agent / AgentList / TaskStop / SendMessage`
   - `AskUserQuestion`
   - `SkillView / SkillsSearch`
3. `ToolResultPayload` 增加可选 `outputSchemaValidated` 标记；校验失败时：
   - 生产环境：记录告警 + 降级返回现有 `llmData`，不打断用户；
   - 测试环境：直接失败，保证契约不漂移。
4. 新增 `ToolOutputSchemaTest`：每个核心工具跑一次真实/桩执行，断言输出满足 schema。

注意：

- 不改变前端消费字段；新增字段只增不改。
- `structuredOutput`（ledger）继续保留，与 `outputSchema` 校验并存。

验证：

- 核心工具输出全部通过 schema 校验；
- 现有前端工具卡片测试通过；
- 模型可见文本无变化（golden 对比）。

### P3 · 输入校验与参数归一化

**目标**：非法输入返回结构化失败，旧参数名继续可用。

步骤：

1. `ToolContract` 增加 `inputValidator` 钩子，默认实现用 JSON Schema 校验必填/类型/枚举。
2. 在 `ToolExecutionPipeline` 调用 `execute` 前执行校验，失败返回：
   `{tool, ok:false, error:{code:"invalid_arguments", message, field}}`。
3. 参数别名归一化：
   - `timeout_sec` ↔ `timeout`
   - `start_line` ↔ `offset`
   - `end_line` ↔ `limit`（仅语义等价时）
   - 其他别名按工具在契约里声明 `aliases`。
4. 为每个核心工具补 `ToolInputValidationTest`：缺字段、错类型、越界、旧别名四类用例。

验证：

- 非法输入不再抛异常；
- 旧参数名测试通过；
- 工具执行路径覆盖率不下降。

### P4 · 工具能力对齐（按需，不一次性铺开）

按“模型最容易误判”的顺序推进，每项独立 PR/提交：

1. **Grep**：补 `output_mode`、`-A/-B/-C`、`-i`、`head_limit`、`offset`，
   保留 `regex/case_sensitive` 旧参数。验证：与系统 `rg` 结果一致。
2. **Bash**：补结构化 `status`（`success/failed/timeout/cancelled`）与 `signal`，
   评估 `run_in_background` 是否接入现有后台任务体系（需单独决策，不默认做）。
3. **WebSearch**：补 `maxUses` 可选参数与 `sources/durationMs` 输出字段。
4. **WebFetch**：补 `finalUrl/status/truncated` 输出字段，抓取逻辑不变。
5. **Write/Edit**：补 `structuredPatch` 输出（不引入 git diff 命令依赖）。
6. **TodoWrite**：输出补 `summary`，保留 `oldCount/newCount/tasks`。
7. **Agent**：补 `usage` 可选字段与契约元数据，保持无 `outputFile`。

每项都必须满足：

- 入参向后兼容；
- 输出只增字段；
- 有 schema 测试与行为测试；
- 文档同步更新。

### P5 · 文档、测试与验收

1. 新增 `docs/reference/tool-contract.md`：契约模型、字段语义、默认值、扩展方式。
2. 更新 `docs/reference/tool-catalog.md`：每个工具补契约摘要（权限/预算/超时/输出）。
3. 更新 `docs/reference/cute-tool-runtime-contracts.md`、`tool-observation-and-output-budget-contract.md`、
   `tool-argument-normalization-contract.md`，删除与硬编码实现绑定的描述。
4. 更新 `docs/reference/test-suite-map.md`：新增契约测试映射。
5. 运行：
   - `mvn -q test`（domain / case / infrastructure / trigger / app）
   - `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`

## 5. 兼容策略

| 风险点 | 策略 |
|---|---|
| 未迁移工具 | `ToolContractRegistry.defaultsFor` 生成等价默认值，行为不变 |
| 工具描述/schema 漂移 | P0 golden 快照 + P2 schema 校验双重锁定 |
| 入口参数改名 | 契约声明 `aliases`，旧名继续可用，逐步废弃 |
| 前端字段 | 只增不改；`structuredOutput` 与 `llmData` 均保留 |
| MCP/动态工具 | 注册时合成契约，失败降级默认值并告警，不阻塞工具可用 |
| prompt cache | schema 序列化顺序固定（`LinkedHashMap`），避免顺序抖动 |

## 6. 验收标准

- [ ] 暴露给模型的每个工具都能解析出非空 `ToolContract`。
- [ ] 核心工具（文件/Grep/Bash/WebSearch/WebFetch/Todo/Agent 系列）有 `outputSchema` 且测试通过。
- [ ] 结果预算、超时、取消、权限不再依赖新增硬编码；删除 `CAPS_BY_TOOL` 后测试仍通过。
- [x] 非法输入返回结构化 `invalid_arguments`，不抛未捕获异常。
- [x] 旧参数名全部兼容，有测试覆盖。
- [ ] 模型可见文本与改造前逐字节一致（golden 对比）。
- [ ] 全量测试通过，`scripts/check-docs.ps1` 输出 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 7. 已拍板的决策

1. **保留 `AgentList`**，不降级、不改逻辑，只补契约与工具描述措辞。
2. **保留工作区路径边界**，不采用 ZCode 的任意绝对路径。
3. **不引入 Agent `outputFile`**，产物仍走现有账本/通知链路。
4. **不引入动态工作流**（`create-workflow` 等）。
5. **分阶段落地**：P0/P1 零行为变化，P2 起才改变输出结构，且只增不改。
6. **工具名与中文描述保持不变**，避免 prompt 与前端卡片同时抖动。

## 8. 实施顺序与预估

| 阶段 | 内容 | 预估改动 | 风险 |
|---|---|---|---|
| P0 | 契约模型 + 覆盖测试 | 新增 11 个类 + 2 个测试 | 低 |
| P1 | 元数据 + 运行时接线 | 改 5 个运行时类 + 全工具声明 | 中（等价性测试兜底） |
| P2 | outputSchema | 改 `ToolResultPayload` + 15 个工具 | 中 |
| P3 | 输入校验 | 改 `ToolExecutionPipeline` + 工具校验器 | 中 |
| P4 | 能力对齐 | 按工具独立提交 | 低-中 |
| P5 | 文档与验收 | 5 份文档 + 全量测试 | 低 |

建议先做 P0+P1 一个批次（纯地基、零行为变化），验证通过后再开 P2。

## 9. 实施记录（P0 + P1）

### 9.1 已完成

- 新增 `org.wwz.ai.domain.agent.runtime.tool.contract` 包：
  `ToolContract`、`ToolMetadata`、`ToolPermissionPolicy`、`ToolResultBudgetPolicy`、
  `ToolTimeoutPolicy`、`ToolCancellationPolicy`、`ToolTracePolicy`、
  `ToolSideEffectScope`、`ToolRiskLevel`、`ToolContracts`、`ToolContractRegistry`。
- `BaseTool` 增加 `default ToolContract contract(AgentContext)`；全部工具类完成契约声明。
- 预算接线：`ToolObservationBudget` 删除 `CAPS_BY_TOOL`，改读 `ToolContractRegistry.resolveResultBudget`；
  超限策略、预览长度与落盘开关均由契约驱动。
- Plan Mode 接线：`PlanModeToolPolicy.denyReason(AgentContext, ...)` 优先采信契约显式声明的
  `allowedInPlanMode`；`null` 时保留既有规则（条件写计划文件、`ToolCall` 递归、未知工具按 token 拦截）。
- 新增测试：
  - `ToolContractCoverageTest`：契约完整性、schema 与描述不漂移、预算值、Plan Mode 一致性、
    MCP 合成契约、未知工具保守默认、契约驱动预算、schema 基线对比。
  - `tool-contract-baseline.json`：装配工具集入参 schema 的 SHA-256 基线。
  - 抽出 `MaximalToolCollectionFixture`，与 `ToolObservationCoverageTest` 共用真实装配夹具。
- 文档：新增 `docs/reference/tool-contract.md`；同步 `tool-catalog.md`、
  `tool-observation-and-output-budget-contract.md`、`test-suite-map.md`、`docs/README.md`、`COVERAGE-MATRIX.md`。

### 9.2 与计划的偏差说明

- 计划里的 `ToolAccessPolicy` 实际是 WebFetch 按 Origin 熔断，不是工具权限门禁；
  权限/Plan Mode 的真实接线点是 `PlanModeToolPolicy`，已按后者落地。
- `concurrentSafe` 已声明，但 `ToolBatchRunner` 目前没有并发开关，P1 不引入新的串行化行为。
- `ToolObservationFormatter` 继续使用现有投影器表，待 P2 `outputSchema` 落地后一起收敛。
- `code_execution` 与 `memory` 的 `allowedInPlanMode` 暂声明为 `null`（沿用既有门禁判定），
  避免在纯地基阶段改变 Plan Mode 行为。

### 9.3 验证结果

- 定向测试：`ToolContractCoverageTest`、`ToolObservationCoverageTest`、`ToolObservationBudgetTest`、
  `ToolObservationFormatterTest`、Plan Mode 四组测试全部通过。
- `Cute-agent-domain` 全量：1610 项测试，0 failures，0 errors，2 skipped。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`（仅既有警告）。

### 9.4 待办

- P3：统一入参校验、旧参数别名归一化。
- P4：Grep / Bash / WebSearch / WebFetch / Write / Edit / TodoWrite / Agent 能力补齐。
- P5：全量跨模块测试与文档总验收。

## 10. 实施记录（P2）

### 10.1 已完成

- 新增 `ToolOutputSchemaValidator`：轻量 JSON Schema 子集校验器
  （`type` / `properties` / `required` / `items` / `enum` / `additionalProperties` /
  `anyOf` / `oneOf` / `allOf`），不引入外部依赖。
- 新增 `ToolOutputSchemas`：集中定义 17 个核心工具的成功返回形状：
  `workspace_read/write/edit/list/glob/grep`、`bash`、`WebSearch`、`WebFetch`、
  `TodoWrite`、`Agent`、`AgentList`、`TaskStop`、`SendMessage`、`AskUserQuestion`、
  `skill_view`、`skills_search`。
- `ToolContractRegistry` 增加 `resolveOutputSchema(toolName, context)` 热路径，只解析输出 schema。
- `ToolResultPayload` 增加 `outputSchemaValidated` 标记；`@Builder(toBuilder = true)` 支持无副作用拷贝。
- `ToolExecutionPipeline.normalizeToolResultPayload` 对成功载荷执行 schema 校验：
  通过打 `true`，不匹配打 `false` 并记录告警；不改写 `llmData`、`tool_result`、`llm_observe`；
  失败载荷与未声明 schema 的工具跳过。
- 测试：
  - `ToolOutputSchemaTest`：17 个核心工具 schema 非空、代表性成功返回校验、
    真实工作区工具执行校验、校验器缺字段/错类型/oneOf/anyOf 行为。
  - `ToolOutputSchemaPipelineTest`：管线打标、不匹配不改写载荷与模型文本、失败载荷与未声明 schema 跳过。
- 文档：同步 `tool-contract.md`、`tool-observation-and-output-budget-contract.md`、
  `test-suite-map.md`、`tool-catalog.md`。

### 10.2 与计划的偏差说明

- 没有引入独立的 `ToolOutputEnvelope` 包装类：现有 `okData` 的 `tool + ok` 信封与
  `ToolObservationSerializer` 已稳定服务前端/账本，P2 只声明并校验 `llmData` 形状，
  避免无谓改写现有输出结构。
- 计划里“测试环境校验失败直接失败”改为：生产路径只告警不打断，
  由 `ToolOutputSchemaTest` / `ToolOutputSchemaPipelineTest` 在 CI 中强制失败。
  这样避免在领域层嗅探运行环境。
- `AskUserQuestion` 成功路径通过异常让出，不产生 `ToolResultPayload`；
  其 schema 由单测覆盖，未强行接入管线校验。

### 10.3 验证结果

- 定向测试：`ToolOutputSchemaTest`、`ToolOutputSchemaPipelineTest`、`ToolContractCoverageTest`、
  `ToolObservationFormatterTest`、`ToolObservationBudgetTest` 全部通过。
- 全量测试 `mvn -q test -DskipTests=false` 通过：共 3465 项测试，0 failures，0 errors，3 skipped
  （app 1208 / case 288 / domain 1620 / infrastructure 168 / trigger 181）。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`（仅既有警告）。

### 10.4 待办

- P4：Grep / Bash / WebSearch / WebFetch / Write / Edit / TodoWrite / Agent 能力补齐。
- P5：全量跨模块测试与文档总验收。

## 11. 实施记录（P3）

### 11.1 已完成

- 新增 `ToolInputSchemaValidator`：入参 schema 的轻量校验器，支持
  `type` / `properties` / `required` / `items` / `enum` / `anyOf` / `oneOf` / `allOf`，
  并提供两种模式：
  - `validateStructure`：只校验结构，忽略 `minimum/maxLength/minItems` 等取值边界；
  - `validate`：结构 + 取值边界，供需要硬边界的地方显式调用。
  类型判定与 `ToolArgs` 一致：`"120"` 视为整数、`"true"` 视为布尔；可选字段显式 `null` 视为未提供。
- 新增 `ToolInputValidator` 与 `ToolInputRules`：工具可声明语义校验，
  `ToolContractRegistry.resolveInputRules` 提供入参热路径，MCP / 未知工具返回空规则。
- 新增 `ToolArgumentNormalizer`：按契约 `aliases` 补写旧参数名，显式当前参数优先，且不修改原参数表。
- `ToolContract` 增加 `aliases` 与 `inputValidator`；`ToolContractRegistry` 在 `resolve` / `resolveInputRules`
  中透传并做不可变拷贝。
- `ToolExecutionPipeline.executeInternal` 在调用 `execute` 前固定执行：
  解析 JSON → 别名归一（仅对象入参）→ 结构校验 → 语义校验。
  非法入参（含 JSON 解析失败）返回错误码 `invalid_arguments`，
  `detail` 带 `tool` / `errorCode` / `message` / `field` / `suggestion`，且不进入工具实现。
- 校验器自身抛异常时记告警并放行，避免校验实现缺陷让工具整体不可用。
- 已声明的别名：
  - `workspace_read`：`file_path`/`filePath` → `path`，`offset` → `start_line`，`limit` → `line_count`；
  - `workspace_write/edit/list/glob/grep`：`file_path`/`filePath` → `path`；
  - `bash`：`timeout` → `timeout_sec`；
- 已声明的语义校验：
  - `SendMessage`：`to`/`summary`/`message` 必填与长度上限；
  - `AskUserQuestion`：1–4 题、每题 2–4 个选项、选项 label/description 必填。
- 测试：
  - `ToolInputSchemaValidatorTest`：必填/类型/枚举/嵌套对象、数字与布尔字符串、可选 `null`、
    取值边界只在完整校验生效、别名补写优先级与不可变性。
  - `ToolInputValidationPipelineTest`：缺必填、错类型、坏 JSON 均返回结构化 `invalid_arguments`
    且不进入 `execute`；旧别名在进入工具前完成归一；工具语义校验器生效。

### 11.2 与计划的偏差说明

- 计划里的 `end_line` ↔ `limit` 未采用：`workspace_read` 的 `limit` 是“读取行数”，
  与 `end_line`（结束行号）不是同一语义，强行映射会读错范围。已按实际语义改为 `limit` → `line_count`。
- 计划里“默认实现用 JSON Schema 校验必填/类型/枚举”落地为结构校验，
  取值边界默认不拦：多数工具本来就会 clamp/截断（如 `max_depth`、`timeout_sec`、`limit`），
  提前拒绝会把原本能跑的调用挡掉；需要硬拒绝的工具改用 `inputValidator` 显式声明。
- 没有为每个核心工具单独新建 `ToolInputValidationTest` 类：管线级用例覆盖通用路径，
  工具特有约束放进 `ToolInputValidationPipelineTest` 与既有工具测试，避免 17 份重复夹具。
- `ToolResultPayload` 未新增字段承载字段名：`field` 只出现在失败 `detail` 里，
  不影响成功载荷与前端协议。

### 11.3 验证结果

- 定向测试：`ToolInputSchemaValidatorTest`、`ToolInputValidationPipelineTest`、
  `ToolContractCoverageTest`、`ToolOutputSchemaTest`、`ToolObservationCoverageTest` 全部通过。
- `Cute-agent-domain` 全量：1636 项测试，0 failures，0 errors，2 skipped。
- 全量测试 `mvn -q test -DskipTests=false` 通过：共 3481 项测试，0 failures，0 errors，3 skipped
  （app 1208 / case 288 / domain 1636 / infrastructure 168 / trigger 181）。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`（仅既有警告）。

### 11.4 待办

- P4：Grep / Bash / WebSearch / WebFetch / Write / Edit / TodoWrite / Agent 能力补齐。
- P5：全量跨模块测试与文档总验收。
