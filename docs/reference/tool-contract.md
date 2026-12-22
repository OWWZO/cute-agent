---
title: 工具契约模型与运行时消费
type: reference
status: active
owner: wwz
created: 2026-12-15
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: domain tool contract + registry + budget + plan-mode gate
source_zread:
supersedes:
superseded_by:
---

# 工具契约模型与运行时消费

## 它解决什么问题

工具能力原本分散在五处：工具类、Plan Mode 门禁、结果预算表、模型可见投影器和 schema 规范化。
同一件事要改五个地方，任何一处漏改都会让模型看到的行为与声明不一致。

本契约把权限、风险、副作用范围、结果预算、超时、取消、trace 与输出 schema 收进
`BaseTool#contract(AgentContext)` 一处声明，由 `ToolContractRegistry` 补齐默认值并校验，
运行时统一从契约读取。字段语义对齐 ZCode 的 `ToolContractDeclaration`。

## 适用范围

- 本地 `BaseTool` 实现（`Cute-agent-domain/.../runtime/tool/`）。
- MCP / 延迟工具：由注册表按工具元信息合成保守契约。
- 工具结果预算、Plan Mode 门禁、后续输入校验与输出 schema 校验。

## 证据基线

- 代码基线：working-tree
- 核对日期：2026-12-15
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/BaseTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolContract.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolContractRegistry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolContracts.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolNameAliases.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationBudget.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanModeToolPolicy.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolContractCoverageTest.java`
  - `Cute-agent-domain/src/test/resources/tool-contract-baseline.json`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolObservationCoverageTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationBudgetTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanMode*Test.java`

## 契约模型

`ToolContract` 聚合以下字段，缺省字段由注册表补齐：

| 字段 | 类型 | 语义 |
|---|---|---|
| `metadata` | `ToolMetadata` | 名称、描述、`readOnly`、`destructive`、`concurrentSafe`、`allowedInPlanMode` |
| `inputSchema` | `Map<String, Object>` | 入参 schema，默认取 `BaseTool#toParams(context)` |
| `outputSchema` | `Map<String, Object>` | 成功返回的 `llmData` 形状；核心工具已声明，未声明工具为空 Map（不校验） |
| `aliases` | `Map<String, String>` | 旧参数名 → 当前参数名；执行前由 `ToolArgumentNormalizer` 补写 |
| `inputValidator` | `ToolInputValidator` | 工具级语义校验（数量、长度、互斥参数）；null 表示只做结构校验 |
| `strict` | `boolean` | 是否有资格走 provider 严格模式；默认 false |
| `permission` | `ToolPermissionPolicy` | `permission`、`reason`、`riskLevel`、`sideEffectScope`、`needsApproval`、`alwaysAsk` |
| `resultBudget` | `ToolResultBudgetPolicy` | `maxInlineBytes`、`maxModelBytes`（UTF-8 字节）、`maxMediaBytes`、`strategy`、`previewChars`、`artifactEnabled` |
| `timeout` | `ToolTimeoutPolicy` | `none` 或 `timed(defaultMs, maxMs, allowCallOverride, cleanupGraceMs)` |
| `cancellation` | `ToolCancellationPolicy` | `supported`、`cleanup`（none/bestEffort/required）、`userVisibleMessage` |
| `trace` | `ToolTracePolicy` | `required`、`propagateToAdapters`、`recordInput`、`recordOutput` |

枚举：

- `ToolSideEffectScope`：`NONE` / `WORKSPACE` / `GIT` / `NETWORK` / `SYSTEM` / `SESSION` / `USER_INTERACTION`。
- `ToolRiskLevel`：`LOW` / `MEDIUM` / `HIGH`。

## 解析与默认值

`ToolContractRegistry` 是唯一解析入口：

1. `resolve(BaseTool, AgentContext)`：读取工具声明，补齐名称、描述、入参 schema、权限与预算默认值。
2. `resolve(String, AgentContext)`：先用 `ToolNameAliases.canonicalize` 归一旧工具名，再按本地工具 → MCP 工具 → 延迟工具顺序查找；找不到时合成保守契约。
3. `resolveResultBudget(String, AgentContext)`：预算热路径，只解析结果预算，不重算描述与参数 schema。
4. `resolveInputRules(String, AgentContext)`：入参热路径，只解析 schema、`aliases` 与 `inputValidator`；
   MCP / 未知工具返回空规则，不把供应商 schema 当成我们的契约。
5. `defaultsFor(BaseTool, AgentContext)`：未声明契约时的兼容默认值。

默认值规则：

- `readOnly=false`、`destructive=false`、`concurrentSafe=false`、`allowedInPlanMode=null`（交给既有门禁兜底）。
- `sideEffectScope`：只读工具为 `NONE`，其余默认 `WORKSPACE`；`riskLevel` 按 destructive/readOnly 推导为 HIGH/LOW/MEDIUM。
- 结果预算默认 30,000 **UTF-8 字节**、预览 2,000 字符、`strategy=ARTIFACT`、`artifactEnabled=true`；
  二进制媒体总量默认上限 `maxMediaBytes=40MB`。
- 超时默认 `none`；取消默认 `supported=false`；trace 默认开启且记录摘要。
- 只有工具名、拿不到工具实例的旧调用方（如预算单测）仍按兼容表取预算：`workspace_read=262,144`、`workspace_write/workspace_edit/workspace_glob=100,000`、`workspace_grep/workspace_list/web_search=20,000`；工具实例存在时以工具声明的契约为准。

## 运行时消费

| 消费方 | 行为 |
|---|---|
| `ToolObservationBudget` | 通过 `resolveResultBudget` 读取 `maxModelBytes`（按 UTF-8 字节）、`maxMediaBytes`、`previewChars`、`strategy`、`artifactEnabled`；`CAPS_BY_TOOL` 硬编码表已移除 |
| `PlanModeToolPolicy` | 当 `AgentContext` 带工具集合且契约显式声明 `allowedInPlanMode` 时优先采信契约；`null` 时回退既有规则（如 `workspace_write/edit` 仅放行 `.cute/plan.md`、`tool_call` 递归复检） |
| `ToolExecutionPipeline` | 执行前按 `inputSchema` + `inputValidator` 校验入参并归一旧别名，非法入参返回结构化 `invalid_arguments`；成功载荷按 `outputSchema` 校验，结果写入 `ToolResultPayload.outputSchemaValidated`；不匹配只记告警，不改写 `llmData` 与模型可见文本 |
| `ToolBatchRunner` | `concurrentSafe` 已声明，调度器当前仍按既有并行策略执行，未引入新的串行化行为 |
| `ToolObservationFormatter` | 仍使用现有投影器表；P2 起与 `outputSchema` 对齐 |

## 当前声明摘要

- 只读工具（`workspace_read/list/glob/grep`、`web_search`、`web_fetch`、`deep_search`、`skill_view`、`skills_search`、`agent_list`、数据目录工具、MCP 资源工具等）：`readOnly=true`、`riskLevel=LOW`。
- 写入/执行工具：`workspace_write/edit` 为 `WORKSPACE` 且 destructive；`bash`、`code_execution`、`host_cli`、`code_mode`、浏览器工具为 `SYSTEM` 且 destructive；`run_sql`、`canvas_publish`、`image_generation` 为 `WORKSPACE` 非破坏性。
- 会话/协议工具：`agent`、`send_message`、`task_stop`、`todo_write`、`enter_plan_mode`、`exit_plan_mode`、`agent_list` 为 `SESSION`；`ask_user_question`、`request_desktop_control` 为 `USER_INTERACTION`；`tool_call` 为 `SESSION` 且 Plan Mode 交给递归规则。
- 预算：`workspace_read`（256KB、`TRUNCATE`）、`workspace_write` / `workspace_edit`（1MB inline / 100KB model、`TRUNCATE`）、`workspace_glob`（100KB、`ARTIFACT`）、`workspace_grep` / `workspace_list` / `web_search`（20,000 字节、`ARTIFACT`）；其余工具默认 30,000 字节；媒体总量上限 40MB。
- `task_stop`：模型 schema 用 `oneOf` 表达 `agent_id` / `session_id` 恰好二选一，不增加 `not`；旧参数 `task_id` 通过执行入口的 deprecated alias 兼容并记录 WARN 日志（schema 不暴露）；执行层保留二选一防御判断，停止操作在同一锁内完成「查行 + 校验 + 落终态」。
- 超时：`bash`（默认/上限取 `SkillRuntimeOptions`）、`code_execution`（120s/600s）、`host_cli`（120s/300s）、浏览器工具（取 `OpenCliProperties`）、`web_fetch`（120s）、`deep_search`（20min）、`image_ocr`（320s）、`image_generation`（15min）、`workspace_grep`（默认 30s，可由 `cute.workspace.grep.timeoutMs` 覆盖）。
- 取消：上述长任务声明 `supported=true`，清理级别为 `BEST_EFFORT`；`agent` 为 `REQUIRED`。

## 输出 schema 与校验

核心工具（`workspace_read/write/edit/list/glob/grep`、`bash`、`web_search`、`web_fetch`、
`todo_write`、`agent`、`agent_list`、`task_stop`、`send_message`、`ask_user_question`、
`skill_view`、`skills_search`）已声明 `outputSchema`，定义集中在
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolOutputSchemas.java`。

- 校验器：`ToolOutputSchemaValidator` 实现轻量 JSON Schema 子集（`type` / `properties` /
  `required` / `items` / `enum` / `additionalProperties` / `anyOf` / `oneOf` / `allOf`），不引入外部依赖。
- 校验时机：`ToolExecutionPipeline.normalizeToolResultPayload` 对成功载荷执行一次；
  失败载荷（`failed=true`）与未声明 schema 的工具跳过。
- 校验结果：通过时 `outputSchemaValidated=true`，不匹配时 `outputSchemaValidated=false` 并记录
  `tool output schema mismatch` 告警；**不改写 `llmData`、`tool_result` 与 `llm_observe`**。
- 严格度：`ToolOutputSchemas.obj()` 生成 `additionalProperties: false`，未知业务字段会导致校验失败；顶层传输字段 `tool` / `ok` 显式允许，不误伤 `okData`；`structuredOutput` 账本通道保持原样。
- 边界：`ask_user_question` 是让出类工具，成功路径通过 `UserInputRequiredException` 返回问题清单；
  其 `outputSchema` 描述该问题清单形状，由 `ToolOutputSchemaTest` 校验，不走 `ToolResultPayload` 通道。

## 入参校验与别名归一

执行管线在调用 `execute` 之前统一处理入参，顺序固定：解析 JSON → 别名归一 → 结构校验 → 语义校验。

- 别名归一：`ToolArgumentNormalizer` 只补写缺失的当前字段名，**显式给出的当前参数名优先**；
  原始参数表不被修改，工具仍能读到旧字段。
- 结构校验：`ToolInputSchemaValidator.validateStructure` 检查必填、类型、枚举与 `anyOf/oneOf/allOf`。
  类型判定与 `ToolArgs` 的宽松语义一致，`"120"` 视为整数、`"true"` 视为布尔；
  可选字段显式传 `null` 视为未提供。
- 语义校验：工具在契约里声明的 `inputValidator` 负责数量、长度、互斥参数等硬约束
  （目前 `send_message` 的长度上限、`ask_user_question` 的题数/选项数）。
- 失败形态：错误码固定 `invalid_arguments`，`detail` 带 `tool`、`errorCode`、`message`、`field` 与
  `suggestion`；模型能直接按字段修正后重试。
- 取值边界默认不拦：`minimum/maxLength/minItems` 这类关键字在结构校验阶段被忽略，
  因为多数工具本来就会 clamp 或截断；需要硬拒绝时由 `inputValidator` 显式声明。
- JSON 解析失败同样落到 `invalid_arguments`，不再返回笼统的 `Tool X Error.`。
- 校验器自身抛异常视为契约实现缺陷：记告警后放行，不能因为校验器坏了让工具不可用。

当前声明的别名：

| 工具 | 旧参数 → 当前参数 |
|---|---|
| `workspace_list` | `file_path`/`filePath` → `path` |
| `bash` | `timeout` → `timeout_sec` |
| `task_stop` | `task_id` → `agent_id`（deprecated 兼容别名，schema 不暴露） |

`workspace_read`、`workspace_write`、`workspace_edit`、`workspace_glob`、`workspace_grep` 已于 2026-12-21 对齐 ZCode 字段（`file_path/offset/limit`、`old_string/new_string/replace_all`、`pattern/path`、`glob/output_mode/...`），不再声明旧别名；2026-12-22 审核修复后，旧历史工具结果不迁移、不做兼容读，旧 diff 不保证完整展示。

## 兼容边界与未完成阶段

- 五工具保留 `workspace_*` 工具名，但入参/出参与模型可见文本按 ZCode 对齐；`tool-contract-baseline.json` 锁定每个装配工具的 schema 指纹并已同步更新。
- 原生工具名统一为 snake_case；旧名只在入口和读取边界经 `ToolNameAliases` 归一化，不保留双注册、双 schema 或旧执行链路；MCP `mcp__server__tool` 不变。
- 本轮不统一模型可见输出 envelope；`ToolResultPayload`、Agent 与 Web 工具的业务返回结构保持各自现有契约。
- 2026-12-22 入参契约修复：`task_stop` 用 `oneOf`；`exit_plan_mode` 的 `plan` 必填且执行不再从 `.cute/plan.md` 或 state 兜底；`agent` 的 `description` 必填失败、`subagent_type` 动态 enum 且省略默认 `general-purpose`；`image_generation` 删除模型入参 `mode`，按 `fileNames` 推导文生图/图生图；`deep_search.reportFileName` 必填并明确 `.md` 自动补全后总长度 ≤ 20 字符（含 `.md`）。
- 保留工作区路径边界；不引入 ZCode 的 `providerNative`、动态工作流、Agent `outputFile`。
- 保留 `agent_list`，不降级、不改逻辑。
- 五文件工具的 PDF / 视频 / notebook 解析、`gitDiff` 与 `perf` 后置到 P7；其余工具的字段扩展按各自计划推进。

## 新增工具检查清单

1. 在工具类覆写 `contract(AgentContext)`，声明元数据、权限范围、预算、超时与取消（至少声明 `readOnly/destructive/concurrentSafe/sideEffectScope`）。
2. 在 `AgentToolCollectionFactory` 注册工具，并补 `ToolObservationFormatter` 投影器。
3. `ToolContractCoverageTest` 会自动检查契约完整性与 Plan Mode 一致性。
4. 核心工具在 `ToolOutputSchemas` 补输出 schema，并在 `ToolOutputSchemaTest` 增加代表性样例。
5. 若改了入参 schema，同步更新 `tool-contract-baseline.json` 并确认是有意变更。
6. 需要兼容旧参数名时在契约声明 `aliases`；有数量/长度/互斥类硬约束时声明 `inputValidator`，
   并在 `ToolInputValidationPipelineTest` 补用例。
7. 同步更新 `docs/reference/tool-catalog.md` 与相关契约文档。
