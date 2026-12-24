---
title: 工具入参契约对齐与工具命名统一计划
type: plan
status: active
owner: wwz
created: 2026-12-22
last_reviewed: 2026-12-22
scope: domain + case + infrastructure + app + trigger + ui + docs
source_zread:
supersedes:
superseded_by:
---

# 工具入参契约对齐与工具命名统一计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

> 目标：让“模型看到的工具 schema”和“运行时真正接受的参数”保持一致，并把原生工具对外名称统一为 snake_case。
>
> 范围：`TaskStop`、`ExitPlanMode`、`Agent`、`image_generation_tool`、`deep_search` 的入参契约修复，以及原生工具 canonical 名称统一。
>
> 不在本轮：模型可见输出 envelope、`workspace_glob` / `workspace_grep` 路径语义、`session_search` 模式拆分、通用 `not` 校验、MCP `mcp__server__tool` 命名。

## 1. 背景与问题

当前问题不是单个字段写错，而是同一份工具契约被拆成了几处：

1. `toParams()` / `toParams(context)` 决定模型看到的 schema。
2. `execute()` 内部又用 `ToolArgs`、默认值、文件读取或 state 兜底决定实际行为。
3. 工具名在常量、提示词、子 Agent 配置、数据库种子、账本、回放 projector、前端展示和测试里分别维护。

因此模型经常只能从 description 猜规则，运行时才会遇到“schema 没说必须，但代码会失败”或“schema 说必填，但代码其实会兜底”的情况。

### 1.1 本轮要解决的具体问题

| 工具 | 当前问题 | 影响 |
|---|---|---|
| `TaskStop` | schema 的 `required` 为空，只在 description 里说 `agent_id` / `session_id` 二选一 | 模型可能两个都传或两个都不传，直到执行时才报错 |
| `ExitPlanMode` | `plan` 在 schema 中可选，执行时会依次读取 `.cute/plan.md` 和 state 兜底 | 模型看不出“必须已有计划”，隐式前提不透明 |
| `Agent` | `description` 在 schema 中必填，但空值会被 `subagent_type` 或 `subagent-task` 顶替；`subagent_type` 没有 enum | schema、description 和运行时语义不一致，模型不知道有哪些类型 |
| `image_generation_tool` | `mode` 和 `fileNames` 同时存在，可能互相矛盾 | 模型可能传 `mode=edits` 但没有参考图，或传了参考图却写 `mode=images` |
| `deep_search` | `reportFileName` 已是必填，但没有说清“省略 `.md` 会自动补，补完不能超过 20 字符” | 模型可能按原始长度判断，或误以为扩展名必须自己写 |
| 原生工具名 | PascalCase、snake_case、带 `_tool` 后缀混用 | 提示词、配置、账本、回放和前端映射需要记多套名字 |

### 1.2 与现有计划的关系

`docs/plans/active/2026-12-15-tool-contract-quality-alignment-plan.md` 做的是契约模型、权限、预算、输出 schema 和运行时接线；其中“本轮不重命名任何工具”是当时范围。本计划是在该计划之上的后续专项：

- 不推翻契约对象、输出 schema、权限和预算体系。
- 只修正本轮列出的 schema / runtime 不一致，并单独做原生工具名统一。
- 实施时应在旧计划的“非目标”处补一条边界说明，指向本计划，避免两个 active 计划互相矛盾。

同时，`docs/architecture/known-drift.md` 已记录“工作区五工具旧历史结果不迁移、不做兼容读”。本计划不改变这个取舍：

- 不恢复旧参数名、旧 diff 或旧结果结构。
- 只为“工具名称”增加边界 alias，并迁移账本中的旧工具名。

## 2. 目标与非目标

### 2.1 目标

1. `TaskStop` 的模型 schema 用 `oneOf` 表达 `agent_id` / `session_id` 恰好二选一；运行时判断继续保留。
2. `ExitPlanMode` 的 `plan` 在 schema 中必填；执行只认参数，不再从 `.cute/plan.md` 或 state 读取正文兜底；工具仍负责写 `.cute/plan.md` 和更新计划状态。
3. `Agent` 的空 `description` 直接失败；`subagent_type` 保持可选，并从 `SubAgentRegistry` 动态生成稳定排序的 `enum`；description 明确省略时使用 `general-purpose`。
4. `image_generation_tool` 删除 `mode` 入参；`fileNames` 非空即图生图，为空即文生图；`maskFileNames` 非空但 `fileNames` 为空时直接失败；网关、结果、持久化和回放继续保留推导出的 `mode`。
5. `deep_search` 只补充 `reportFileName` 描述，行为不变。
6. 原生工具对外 canonical 名称统一为 snake_case；旧名只作为入口 alias；MCP 的 `mcp__server__tool` 命名保持不变。
7. 所有受影响的提示词、子 Agent 配置、数据库种子/迁移、账本读写、回放、前端展示、契约 baseline、测试和文档同步更新。

### 2.2 非目标

- 不统一模型可见输出 envelope；不在本计划改 `ToolResultPayload` 的成功/失败结构。
- 不改 `workspace_glob` / `workspace_grep` 的 path 语义和参数错误提示。
- 不拆分 `session_search`，不新增 `session_read` / `session_scroll`。
- 不给通用输入校验器增加 `not` 支持。
- 不改 `TaskStop` 的取消范围、父子归属判断、结算语义或停止锁。
- 不改 `ExitPlanMode` 的审批流、continuation run 或前端计划卡协议。
- 不改 `Agent` 的派发、后台运行、HUD/SSE 或子 Agent 结算语义。
- 不改图片网关协议、产物落盘、图片历史表结构；只删除模型入参 `mode` 并集中推导。
- 不重命名 MCP 外部工具，不改 `mcp__server__tool` 的格式。
- 不顺手重构无关工具、UI 视觉、账本结构或历史回放协议。

## 3. 成功标准

### 3.1 契约与运行时

- [ ] `TaskStop.toParams()` 返回 `oneOf` 两个分支；校验器对“只传 agent_id”“只传 session_id”通过，对“两个都传”“两个都不传”拒绝。
- [ ] `TaskStop.execute()` 仍保留运行时二选一检查，绕过 schema 校验直接调用时也不会执行错误目标。
- [ ] `ExitPlanMode.toParams().required` 包含 `plan`；空 `plan` 直接失败，不再读取 `.cute/plan.md` 或 `PlanModeState` 作为正文来源。
- [ ] `ExitPlanMode` 成功路径仍写入 `.cute/plan.md`，并调用 `state.requestExitWithPlan(...)` 后抛 `PlanApprovalRequiredException`。
- [ ] `Agent` 的 `description` 为空时失败，不再用 `subagent_type` 或 `subagent-task` 兜底。
- [ ] `Agent.toParams(context)` 的 `subagent_type.enum` 来自当前 `SubAgentRegistry`，包含内置和已配置类型，并按字典序稳定输出；无 context 时不伪造不存在的候选列表。
- [ ] `image_generation_tool` 的模型 schema 不再包含 `mode`；`fileNames` 非空时推导 `edits`，为空时推导 `images`；只传 `maskFileNames` 时在调用网关前失败。
- [ ] `image_generation_tool` 的结果、图片历史持久化和回放仍能读到推导出的 `mode`。
- [ ] `deep_search` 的 `reportFileName` 仍为必填，描述明确“省略 `.md` 自动补全，补全后总长度不超过 20 字符（含 `.md`）”。

### 3.2 命名统一

- [ ] 原生工具 canonical 名称全部为 snake_case；模型看到的工具列表和 schema 不再出现旧 PascalCase 或 `_tool` 后缀名。
- [ ] 旧名只在入口 alias 层解析；不保留两套并行工具实现、两套 schema 或两套执行路径。
- [ ] 子 Agent 配置、`CuteConfig` 默认工具列表、`data.sql` 种子和数据库迁移都使用 canonical 名称。
- [ ] 旧账本行和新账本行的回放都能命中正确 projector；新账本写 canonical 名称。
- [ ] 前端工具卡、工具目录和标签映射只依赖 canonical 名称；历史旧名由服务端回放/展示投影归一化，不在前端新增双读分支。
- [ ] `tool-contract-baseline.json` 只更新本轮受影响的工具条目，不掩盖无关既有漂移。

### 3.3 验证

- [ ] 定向 domain 测试、受影响的前端测试、编译检查和文档检查通过；既有失败与本轮新增失败分开记录。
- [ ] `git diff --check` 无空白错误。
- [ ] 文档中的工具名、schema 描述、配置示例和迁移说明与代码一致。

## 4. 工具名迁移总表

### 4.1 原生工具 canonical 映射

| 旧名 / 入口 alias | canonical 名称 | 说明 |
|---|---|---|
| `Agent` | `agent` | 子 Agent 派发 |
| `AgentList` | `agent_list` | 直接子 Agent 查询 |
| `TaskStop` | `task_stop` | 停止子 Agent / shell 会话 |
| `SendMessage` | `send_message` | 给子 Agent 发消息或唤醒 |
| `TodoWrite` | `todo_write` | 会话任务清单 |
| `EnterPlanMode` | `enter_plan_mode` | 进入计划模式 |
| `ExitPlanMode` | `exit_plan_mode` | 提交计划并请求批准 |
| `AskUserQuestion` | `ask_user_question` | HITL 提问 |
| `RequestDesktopControl` | `request_desktop_control` | 请求桌面控制 |
| `WebSearch` | `web_search` | 网页搜索 |
| `WebFetch` | `web_fetch` | 网页抓取 |
| `ToolSearch` | `tool_search` | MCP 延迟工具检索 |
| `ToolDescribe` | `tool_describe` | MCP 延迟工具描述 |
| `ToolCall` | `tool_call` | MCP 延迟工具调用 |
| `ListMcpResources` | `list_mcp_resources` | 列出 MCP resources |
| `ListMcpResourceTemplates` | `list_mcp_resource_templates` | 列出 MCP resource templates |
| `ReadMcpResource` | `read_mcp_resource` | 读取 MCP resource |
| `image_generation_tool` | `image_generation` | 图片生成；同时涉及账本持久化名 |
| `multimodalagent_tool` | `multimodal_agent` | 多模态检索；同时涉及账本持久化名 |

以下名称本来就是 snake_case，保持不变：

`workspace_read`、`workspace_list`、`workspace_glob`、`workspace_grep`、`workspace_write`、`workspace_edit`、`code_mode`、`code_execution`、`deep_search`、`image_ocr`、`canvas_publish`、`memory`、`session_search`、`run_sql`、`list_data_sources`、`recall_schema`、`get_model_schema`、`skill_view`、`skills_search`、`get_ui_components`、`browser`、`agent_browser`、`host_cli` 等。

外部 MCP 工具继续使用 `mcp__<server>__<tool>`，不在本轮改格式。

### 4.2 持久化名迁移

`image_generation_tool` 和 `multimodalagent_tool` 不只是展示名，还出现在：

- `ToolOutputNames.IMAGE_GENERATION` / `ToolOutputNames.MULTIMODAL_AGENT`
- `ToolOutputNames.PERSISTED_TOOL_NAMES`
- `ImageGenerationWorkspaceConstants.WORKSPACE_TOOL_NAME`
- 图片/多模态输出 projector、回放、账本查询和测试

本计划默认**一起迁移**，但放在命名阶段的最后执行，避免和 schema 修复混在一起难以回滚：

1. 先把 canonical 常量和 `ToolNameAliases` 建好。
2. 再迁移非持久化名称。
3. 最后迁移 `image_generation` / `multimodal_agent`，并同步持久化白名单、账本迁移、回放 alias 和前端标签。

## 5. 实施步骤

### Phase 0：隔离工作区与建立基线

**目的**：避免碰到当前主工作区已有未提交改动。

1. 先确认当前工作区状态：
   - 现有未提交的 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/imagegeneration/ImageGenerationClient.java` 修改不能覆盖、回滚或混入本轮提交。
   - 现有未跟踪文件（如 `autobots.db*`、`scripts/.classpath.txt.bak-*`、`scripts/qa-asset-placeholder/`）不触碰。
2. 在计划确认后，从当前分支创建独立 worktree / 分支执行，例如：
   - `fix/tool-contract-alignment`
   - 若使用 Orca worktree，按仓库现有 worktree 流程创建；不在 `master` 直接修改。
3. 记录基线：
   - 运行受影响测试，记录当前失败项。
   - 运行 `git status --short` 和 `git diff --check`。
   - 确认 `scripts/check-docs.ps1` 的既有失败项，避免把它误判成本轮引入。

**完成标准**：实施分支和主工作区互不污染；后续每批改动都能单独回滚。

### Phase 1：`TaskStop` 用 `oneOf` 表达恰好二选一

#### 改动文件

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TaskStopTool.java`
- 相关测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/TaskStopGuardTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TaskStopScopeTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolInputSchemaValidatorTest.java`

#### 具体改动

1. `toParams()` 保留 `agent_id`、`session_id` 两个属性，删除空 `required` 的误导性表达，增加：

```json
{
  "oneOf": [
    { "required": ["agent_id"] },
    { "required": ["session_id"] }
  ]
}
```

2. 不增加 `not`。JSON Schema 的 `oneOf` 已经满足：
   - 只传 `agent_id`：命中第一个分支，通过。
   - 只传 `session_id`：命中第二个分支，通过。
   - 两个都传：两个分支同时命中，因不是“恰好一个”而失败。
   - 两个都不传：零个分支命中，失败。
3. 保留 `execute()` 中的 `hasAgent == hasSession` 判断，作为直接调用工具时的防御性校验。
4. 保留现有 `task_id` → `agent_id` 的输入兼容归一化，但不把 `task_id` 重新暴露给模型；同时修正文档中“是否保留 `task_id`”互相矛盾的说法。
5. 不改 `TaskStop` 的停止范围、父子归属、取消原因码和结算逻辑。

#### 测试

- schema 序列化包含 `oneOf`，不包含 `not`。
- 参数校验器覆盖四种组合：只 `agent_id`、只 `session_id`、两者都有、两者都没有。
- 直接调用 `execute()` 传两者或都不传时仍返回失败。
- 旧 `task_id` alias 在归一化后仍可工作，且不会进入模型 schema。

#### 文档

- `docs/reference/task-stop-and-child-cancellation-contract.md`
- `docs/reference/tool-contract.md`
- `docs/reference/tool-catalog.md`

统一说明：schema 用 `oneOf` 表达恰好一个；运行时保留防御判断；旧 `task_id` 仅作为 deprecated 输入 alias。

### Phase 2：`ExitPlanMode` 的 `plan` 改为真正必填

#### 改动文件

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/ExitPlanModeTool.java`
- 提示词与状态相关：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanModePromptInjector.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanModeToolPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanApprovalObservationSupport.java`
- 相关测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeToolGuardTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeToolsTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanModeCchahaParityTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/PlanApprovalObservationSupportTest.java`

#### 具体改动

1. `toParams()`：
   - `plan` 描述改为“必填，完整计划 Markdown 正文”。
   - `required` 改为 `["plan"]`。
   - 删除“可选 plan 参数……也可事先写入 `.cute/plan.md`”的旧描述。
2. `execute()`：
   - 只从 `params.get("plan")` 读取计划正文。
   - `plan` 为空或纯空白时直接返回失败，例如：
     `ExitPlanMode 失败：plan 不能为空，请传入完整计划 Markdown 正文。`
   - 删除 `planArtifactStore.readPlan(...)` 和 `state.getPlanContent()` 作为正文兜底。
   - 不再读取未暴露的 `planFilePath` 入参；计划文件固定写入 `.cute/plan.md`。
   - 保留 `planArtifactStore.writePlan(...)`、`state.requestExitWithPlan(...)` 和 `PlanApprovalRequiredException` 抛出顺序。
3. 提示词：
   - `PlanModePromptInjector` 明确要求模型调用 `ExitPlanMode` 时传入完整 `plan` 正文。
   - `PlanSolvePrompt` 同步说明“写 `.cute/plan.md` 是工作区产物，不是 `ExitPlanMode` 的正文来源”。
   - `PlanModeToolPolicy` 的拒绝文案不再暗示可以只写文件后不传参数。
4. `PlanModeCchahaParityTest` 中 `denyReason(state, "ExitPlanMode", Map.of())` 只测工具门禁，不要误改门禁语义；新增的必填测试应直接测 `ExitPlanModeTool.toParams()` 和 `execute()`。

#### 测试

- `toParams().required` 等于 `["plan"]`，属性描述包含“必填”。
- 空参数、空字符串、纯空白 `plan` 都失败，且不读取 `.cute/plan.md` 或 state。
- 即使 `.cute/plan.md` 或 `state.planContent` 有内容，未传 `plan` 仍然失败。
- 传入 `plan` 后仍写入 `.cute/plan.md`，state 进入待审批状态，并抛出 `PlanApprovalRequiredException`。
- 非 plan mode 下仍然失败。

#### 文档

- `docs/architecture/plan-mode-and-task-control.md`
- `docs/reference/tool-catalog.md`
- `docs/reference/tool-contract.md`
- 相关 PlanSolve / prompt 文档中所有“可选 plan”或“从 `.cute/plan.md` 自动读取”表述。

### Phase 3：`Agent` 的 `description` 必填与 `subagent_type` 动态 enum

#### 改动文件

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentToolDescriptionBuilder.java`
- 相关测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/AgentDispatchContractTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDefinitionToolNameContractTest.java`

#### 具体改动

1. `execute()`：
   - `description` 为空或纯空白时直接返回失败，例如：
     `Agent 执行失败：description 不能为空。`
   - 删除 `StringUtils.defaultIfBlank(subagentType, "subagent-task")` 兜底。
   - `prompt` 空值判断保持不变。
2. `toParams(context)`：
   - `subagent_type` 保持可选，不加入 `required`。
   - 从当前 `AgentContext` 的 `SubAgentRegistry` 读取类型名，去重后按字典序排序，写入 `enum`。
   - `enum` 至少包含内置 `general-purpose` 和已配置类型；无 context 或没有 registry 时不写死一份假的枚举，保留普通 string 类型。
   - `description` 写明：`可选；省略时使用 general-purpose。可用值见 enum。`
3. `AgentToolDescriptionBuilder`：
   - 保持列出当前可用类型及其工具。
   - 将“specify a subagent_type”改为明确可选、省略时默认 `general-purpose`。
   - 过滤 plan mode 禁止工具时使用 canonical 常量，不硬编码旧 PascalCase。
4. `toParams()` 与 `toParams(context)` 保持结构一致；无 context 版本只用于没有运行时注册表的契约快照，不伪造动态类型。

#### 测试

- `description` 必填，`subagent_type` 不在 `required`。
- 空 `description` 失败，不再生成 `subagent-task`。
- 有 registry 时 `enum` 包含 `general-purpose` 和已配置类型，且顺序稳定。
- 无 registry 时 schema 仍是合法 string 参数，不包含伪造的类型列表。
- description 文本包含“省略时使用 general-purpose”。

#### 文档

- `docs/architecture/runtime/subagent-spawn.md`
- `docs/reference/tool-catalog.md`
- `docs/reference/tool-contract.md`
- `docs/architecture/collaboration-mode-and-agent-profile.md` 中涉及 `Agent` 参数的说明。

### Phase 4：`image_generation_tool` 删除 `mode` 入参，改为按参考图推导

#### 改动文件

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/ImageGenerationTool.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/model/ImageGenerationExecuteCommand.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/service/impl/ImageGenerationExecutionKernelImpl.java`
- 相关测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/image/ImageGenerationExecutionKernelImplTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/image/ImageGenerationBatchPersistenceServiceImplTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentImageGenerationToolAvailabilityTest.java`

#### 具体改动

1. 模型 schema：
   - 删除 `mode` 属性。
   - `prompt`、`fileName` 继续必填。
   - `fileNames`、`maskFileNames`、`size` 继续可选。
   - description 明确：
     - `fileNames` 非空就是图生图；
     - `fileNames` 为空就是文生图；
     - `maskFileNames` 只能配合 `fileNames` 使用；
     - 不再要求模型选择模式。
2. 执行命令：
   - 删除 `ImageGenerationExecuteCommand.mode`，避免工具层删了参数但内核仍接受一个可绕过的模式值。
   - 由 `ImageGenerationExecutionKernelImpl` 统一推导模式：
     - 规范化后的 `fileNames` 非空 → `edits`；
     - `fileNames` 为空 → `images`。
3. 参数校验：
   - `maskFileNames` 非空（过滤空白后仍有值）而 `fileNames` 为空时，在调用网关前直接失败，错误信息明确指出“maskFileNames 需要同时提供 fileNames”。
   - 保留现有 `maskFileNames` 数量与 `fileNames` 对齐的校验。
4. 下游保持：
   - `ImageGenerationGatewayRequest` 继续带推导出的 `mode`。
   - `ImageGenerationExecutionResult` 继续带推导出的 `mode`。
   - 持久化表和回放 projector 继续读取结果中的 `mode`，不改表结构。
5. 旧模型仍传 `mode` 时，不再使用该字段做决策；不要出现“传了 `mode=images` 但带参考图”时覆盖推导结果的路径。是否记录 warning 只作为日志，不作为业务输入。

#### 测试

- schema 不包含 `mode`。
- 无 `fileNames`、无 `maskFileNames` → 网关请求 `mode=images`。
- `fileNames` 非空 → 网关请求 `mode=edits`。
- `maskFileNames` 非空但 `fileNames` 为空 → 工具失败，网关调用次数为 0。
- 结果、持久化和回放中的 `mode` 与推导值一致。
- 旧调用传入 `mode` 不会改变基于 `fileNames` 的推导结果。

#### 文档

- `docs/reference/file-and-image-tools.md`
- `docs/reference/tool-catalog.md`
- `docs/reference/tool-contract.md`
- 任何写着“模型需要传 `mode`”的图片工具说明。

### Phase 5：`deep_search.reportFileName` 只补描述

#### 改动文件

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchTool.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchToolSchemaTest.java`

#### 具体改动

`reportFileName` 继续保持 `required` 和 `maxLength: 20`，只把描述改为类似：

> 最终研究报告文件名称，必填；可省略 `.md`，系统会自动补全；补全后总长度不超过 20 个字符（含 `.md`）。例如：新能源汽车行业报告.md

行为、文件名清洗策略、默认值逻辑和产物注册都不改。

#### 测试

- `required` 仍为 `["query", "reportFileName"]`。
- 描述包含“省略 `.md` 自动补全”和“补全后不超过 20 个字符（含 `.md`）”。
- 原有文件名边界测试继续通过。

#### 文档

- `docs/architecture/deep-research.md`
- `docs/reference/tool-catalog.md` 中 DeepSearch 参数说明。

### Phase 6：原生工具 canonical 名称统一为 snake_case

#### 6.1 建立单一 canonical 与 alias 规则

新增一个集中式工具名归一化入口，例如：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolNameAliases.java`

职责：

1. 维护“旧名 → canonical”的显式映射，不靠大小写猜测或通用字符串替换。
2. `canonicalize(String name)`：
   - 已是 canonical 的返回原值；
   - 命中显式 alias 的返回 canonical；
   - `mcp__server__tool` 和未知名称原样返回。
3. 提供只读的 alias 集合供测试、迁移和回放边界使用。
4. 不在这里放业务权限、预算或执行逻辑，避免又变成第二套工具注册表。

#### 6.2 更新 canonical 常量

同步更新：

- `AgentDispatchTool.NAME`
- `TaskToolNames`
- `AskUserQuestionTool.NAME`
- `RequestDesktopControlTool.NAME`
- `WebSearchTool.TOOL_NAME`
- `WebFetchTool.TOOL_NAME`
- `McpToolNames`
- `ToolOutputNames`
- `ImageGenerationTool.getName()` / `MultiModalAgent.getName()`
- 相关错误文案和日志中的工具名

保留 Java 类名，不因为工具名改 snake_case 就重命名类。

#### 6.3 入口解析只走 alias，不保留旧执行链路

更新以下入口，统一先 canonicalize：

- `ToolCollection.resolveExecutionName(...)`
  - 精确 canonical 命中优先；
  - 显式 alias 命中次之；
  - 移除按 `toSnakeCase` 自动猜测任意名称的逻辑，避免把未知工具误判成别的工具。
- `DeferredToolCall.resolve(...)`
  - `ToolCall.name` 使用 canonical 名称；
  - 旧名 `ToolSearch` / `ToolDescribe` / `ToolCall` 在入口 alias 层归一化。
- `ToolContractRegistry`
  - 查询工具契约、预算、输出 schema 前 canonicalize；
  - `LEGACY_NAME_CAPS` 中的 `WebSearch` 改为 canonical，或改由工具实例声明优先。
- `SubAgentToolFilter`
  - 白名单/黑名单进入过滤前 canonicalize；
  - 兼容数据库里尚未迁移的旧名，但只作为读取边界归一化。
- `AgentToolCollectionFactory`
  - 配置里的工具名统一 canonicalize；
  - `matchesAny` 不再需要为每个工具维护一套旧名/新名双写。
- `McpToolNames.isBridge(...)`
  - 使用 canonical + alias 判断，避免旧 `ToolCall` 调用绕过桥工具保护。

要求：不新增“旧名工具注册一份、新名工具注册一份”的双注册；只有 canonical 工具实例。

#### 6.4 配置、种子和数据库迁移

更新：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/cute/config/CuteConfig.java`
  - 默认 `plan-solve-main-tool-list` 改为 canonical 名称。
- `Cute-agent-app/src/main/resources/db/data.sql`
  - 子 Agent 种子的 `allowed_tools_json` / `disallowed_tools_json` 改为 canonical 名称。
- 新增迁移脚本：
  - `Cute-agent-app/src/main/resources/db/migrations/20261222_tool_name_snake_case.sql`
  - 只更新已知旧工具名，不修改未知值。
  - 迁移对象至少包括：
    - `ai_agent_tool_invocation.tool_name`
    - `ai_agent_sub_agent_definition.allowed_tools_json`
    - `ai_agent_sub_agent_definition.disallowed_tools_json`
  - 不修改历史迁移文件；`20261212_remove_docgen_tools.sql` 等历史脚本保持原样。
  - 执行前先统计旧名分布，执行后核对每张表的受影响行数；迁移脚本应可重复审阅，避免无条件改写未知 JSON。
- `ToolOutputNames.PERSISTED_TOOL_NAMES`
  - 更新为 `image_generation` / `multimodal_agent`。
- `ImageGenerationWorkspaceConstants.WORKSPACE_TOOL_NAME`
  - 继续引用 `ToolOutputNames.IMAGE_GENERATION`，不新增字面量。

#### 6.5 提示词、模型观察、账本和回放

同步更新以下语义位置（不是全局替换）：

- 提示词：
  - `AgentPrompt.java`
  - `PlanSolvePrompt.java`
  - `PlanModePromptInjector.java`
  - `PlanModeToolPolicy.java`
- 模型可见观察：
  - `ToolObservationFormatter.java`
  - 统一使用 canonical 名称查 projector；历史旧名先 canonicalize，再投影。
- 账本/回放：
  - `ToolInvocationProjectorRegistry.java` 在匹配 projector 前 canonicalize；
  - `PlanApprovalToolInvocationProjector`
  - `ImageGenerationToolInvocationProjector`
  - `MultiModalToolInvocationProjector`
  - `AskUserQuestionToolInvocationProjector`
  - `RequestDesktopControlToolInvocationProjector`
  - 新账本写 canonical 名称；历史旧行由迁移或读取边界归一化。
- 工具显示投影：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjector.java`
  - 先 canonicalize 再做 `display.kind` 判断；
  - 不再为每个集合重复维护新旧两套名字。

#### 6.6 前端展示兼容

目标不是在前端复制一套旧名分支，而是保证前端只消费 canonical `toolName`：

1. 服务端 `ToolDisplayProjector` / 回放 projector 先把历史旧名归一化，再返回给前端。
2. 更新前端工具标签、图标和目录映射：
   - `ui/src/components/Dialogue/tools/toolMeta.ts`
   - `ui/src/components/Dialogue/tools/ArtifactsToolCall.tsx`
   - `ui/src/components/Dialogue/tools/toolRegistry.tsx`
   - `ui/src/conversation/render/toolCardModel.ts`
   - `ui/src/pages/ToolCatalog/toolCatalog.ts`
3. 前端测试覆盖 canonical 名称，以及服务端归一化后的历史行能落到正确卡片。
4. 不在前端新增“旧名 -> 新名”的运行时双读分支；否则会与 `2026-12-16-canonical-single-source-legacy-removal-plan.md` 的单一事实源方向冲突。

#### 6.7 契约 baseline 与测试

- 更新 `Cute-agent-domain/src/test/resources/tool-contract-baseline.json`：
  - 键名改为 canonical；
  - 只更新本轮确实改变 schema 的工具 hash；
  - 对未触及工具保持原 hash，避免掩盖既有漂移。
- 更新 `ToolContractCoverageTest` 的 key 断言。
- 更新 `SubAgentDefinitionToolNameContractTest` 的种子期望值和 stub pool。
- 更新 `AgentToolCollectionFactoryTest`（如存在旧名断言）。
- 增加 alias 测试：
  - 旧名入口能解析到 canonical；
  - 未知工具不会被自动猜测成已有工具；
  - 外部 `mcp__server__tool` 原样保留；
  - 旧名调用只产生 canonical 工具实例和新账本名。

## 6. 验证方式

### 6.1 后端定向测试

在仓库根目录使用 PowerShell：

```powershell
mvn test -pl Cute-agent-domain -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TaskStopGuardTest,TaskStopScopeTest,PlanModeToolsTest,PlanModeToolGuardTest,PlanModeCchahaParityTest,AgentDispatchContractTest,SubAgentDispatchTest,SubAgentDefinitionToolNameContractTest,DeepSearchToolSchemaTest,ImageGenerationExecutionKernelImplTest,ImageGenerationBatchPersistenceServiceImplTest,AgentImageGenerationToolAvailabilityTest,ToolContractCoverageTest,ToolDisplayProjectorTest,ToolCollectionUnknownToolHintTest,ToolInputSchemaValidatorTest
```

如果 `-am` 上游模块没有匹配测试导致 Surefire 报错，改用：

```powershell
mvn test -pl Cute-agent-domain -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TaskStopGuardTest,PlanModeToolsTest,PlanModeToolGuardTest,AgentDispatchContractTest,SubAgentDefinitionToolNameContractTest,DeepSearchToolSchemaTest,ImageGenerationExecutionKernelImplTest,ToolContractCoverageTest,ToolDisplayProjectorTest
```

快速编译检查：

```powershell
mvn -pl Cute-agent-domain -am compile -DskipTests
```

### 6.2 前端定向测试

在 `ui` 目录：

```powershell
pnpm vitest run src/conversation/render/toolCardModel.test.ts src/components/Dialogue/tools/toolRegistry.test.ts src/conversation/render/ConversationRowView.test.tsx src/conversation/render/ConversationTurnView.test.tsx src/pages/ToolCatalog/ToolCatalog.test.tsx
```

### 6.3 文档与静态检查

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
git diff --check
```

验收口径：

- 本轮新增的文档链接、代码锚点和工具名引用必须有效。
- 若 `scripts/check-docs.ps1` 仍报告既有 `ui/src/services/sopWorkspace.ts` 断链，单独记录为既有问题，不把它算作本轮引入，也不顺手修无关文档。
- 不用“前端全量测试”或“app 全量测试”替代定向验证；`Cute-agent-app` 当前存在既有编译/测试环境问题，若触发需在最终报告中单列，不能声称全量通过。

### 6.4 测试保护矩阵

| 改动 | 保护测试 | 必须证明的行为 |
|---|---|---|
| `TaskStop` | `TaskStopGuardTest`、`ToolInputSchemaValidatorTest` | 恰好一个参数；两种非法组合失败；执行层仍防御 |
| `ExitPlanMode` | `PlanModeToolGuardTest`、`PlanModeToolsTest` | `plan` 必填；无文件/state 兜底；仍写计划并进入待审批 |
| `Agent` | `AgentDispatchContractTest`、`SubAgentDispatchTest` | 空 description 失败；enum 动态且稳定；默认 general-purpose 仅用于省略类型 |
| 图片生成 | `ImageGenerationExecutionKernelImplTest`、`ImageGenerationBatchPersistenceServiceImplTest` | 无 mode 入参；参考图推导 edits；mask 无参考图失败；下游 mode 保留 |
| `deep_search` | `DeepSearchToolSchemaTest`、文件名边界测试 | 必填和 20 字符规则不变；描述准确 |
| 命名统一 | `ToolContractCoverageTest`、`SubAgentDefinitionToolNameContractTest`、`ToolCollectionUnknownToolHintTest` | canonical schema、alias 入口、旧名回放、配置种子和 baseline 一致 |
| 前端展示 | `toolCardModel.test.ts`、`toolRegistry.test.ts`、工具目录测试 | canonical 名称落到正确卡片；历史行经服务端归一后显示正常 |

## 7. 风险、取舍与回滚

### 7.1 风险

1. **模型缓存与 schema 漂移**：工具名和 schema 改变会影响 prompt cache 和契约 baseline。应只更新受影响工具，不做无关格式重排。
2. **历史回放**：旧账本中保存的是旧工具名。若只改 projector 的 `supports()` 而不处理读取边界，旧会话会落到默认投影。
3. **持久化 rich tool 名称**：`image_generation_tool` / `multimodalagent_tool` 改名会影响 `ToolOutputNames`、输出表路由和回放；必须和迁移一起做，不能只改 `getName()`。
4. **配置与种子漏改**：`CuteConfig`、`data.sql`、子 Agent 定义表和前端目录任一处漏改，都会导致工具静默消失或显示成通用卡。
5. **`ExitPlanMode` 改变模型习惯**：以前模型可能只写 `.cute/plan.md` 再调用工具；改后必须把计划正文传入参数。提示词、测试和最终文档必须同时更新，否则模型仍会按旧习惯调用。
6. **`image_generation` 历史数据**：旧数据中的 `mode` 仍应可读；本次只删除模型入参，不删除结果和持久化字段。

### 7.2 回滚策略

- Phase 1–5 每个工具单独提交或至少单独成组，schema/runtime 改动可独立回滚。
- Phase 6 命名统一放在独立提交/PR，先完成非持久化名称，再完成 `image_generation` / `multimodal_agent` 和数据库迁移。
- 数据库迁移上线前保留旧名分布统计和备份；迁移脚本不删除未知工具名。
- 若命名迁移出现历史回放问题，优先回退服务端 projector/alias 层和迁移提交，不回退已经验证通过的 schema 修复。

### 7.3 明确不做的取舍

- 不为了兼容旧模型调用而恢复旧 schema 或旧执行路径。
- 不把旧工具名重新暴露给模型。
- 不在前端增加第二套旧名分发逻辑。
- 不修无关既有失败，不触碰当前工作区已有的 `ImageGenerationClient.java` 修改和未跟踪文件。

## 8. 文档影响

- 新增/更新：
  - 新增本计划：`docs/plans/active/2026-12-22-tool-contract-alignment-and-naming-plan.md`
  - 更新 `docs/reference/tool-catalog.md`
  - 更新 `docs/reference/tool-contract.md`
  - 更新 `docs/reference/task-stop-and-child-cancellation-contract.md`
  - 更新 `docs/reference/file-and-image-tools.md`
  - 更新 `docs/reference/session-todo-contract.md`
  - 更新 `docs/architecture/plan-mode-and-task-control.md`
  - 更新 `docs/architecture/mcp-tool-runtime.md`
  - 更新 `docs/architecture/runtime/subagent-spawn.md`
  - 更新 `docs/architecture/deep-research.md`
  - 更新 `docs/reference/configuration-catalog.md`（默认工具列表变化）
  - 更新 `docs/reference/database-schema.md` / `docs/reference/migration-ledger.md`（工具名迁移）
  - 更新 `docs/reference/test-suite-map.md`（新增或变更保护测试）
  - 更新 `docs/architecture/known-drift.md`（记录旧工具名 alias 边界和旧计划边界）
  - 更新 `docs/plans/active/2026-12-15-tool-contract-quality-alignment-plan.md` 的命名边界说明
- 是否需要更新能力地图：否。工具能力不变，变化在契约、名称和兼容边界。
- 是否需要更新架构文档：是。至少覆盖 Plan Mode、子 Agent 派发、MCP 工具运行时和图片工具链路。
- 是否需要更新参考文档：是。工具目录、工具契约、TaskStop、图片工具、Session Todo、配置、数据库和测试映射均受影响。
- 是否需要写决策记录：是。建议新增一篇 RFC/决策记录，明确“原生工具统一 snake_case、旧名只做入口 alias、持久化名迁移策略”，避免后续 Agent 再引入 PascalCase 新工具。
- 是否需要更新 known-drift：是。登记旧名 alias、旧账本迁移边界，以及 `2026-12-15` 计划中“本轮不重命名”的历史范围。
- 是否需要重跑 zread：否。不改变能力地图和外部产品能力，只更新正式参考/架构文档。
- 验证人 / 日期：wwz / 实施当日（计划创建日期 2026-12-22）

## 9. 结论与遗留项

### 9.1 建议执行顺序

1. 先做 Phase 1–5，把“schema 与运行时不一致”单独修干净并验证。
2. 再做 Phase 6 的非持久化工具名统一。
3. 最后做 `image_generation` / `multimodal_agent` 的持久化名迁移和账本迁移。
4. 每批完成后同步文档和契约 baseline，不把命名迁移和 schema 修复混成一个巨大提交。

### 9.2 需要确认的默认决策

本计划默认采用以下决策；如无额外指示，实施时按此执行：

- `image_generation_tool` → `image_generation`、`multimodalagent_tool` → `multimodal_agent` 一起迁移，放在命名阶段最后。
- `TaskStop` 的旧 `task_id` 继续作为 deprecated 输入 alias，不进入模型 schema。
- 前端不新增旧工具名双读；由服务端回放/展示边界归一化历史名称。
- `ExitPlanMode` 只认 `plan` 参数，不再从 `.cute/plan.md` 或 state 自动取正文。
- `Agent.subagent_type` 保持可选，省略时使用 `general-purpose`；没有 registry 时不伪造 enum。

### 9.3 实施前置条件

- 计划确认后创建独立 worktree / 分支。
- 当前工作区的 `ImageGenerationClient.java` 未提交修改和未跟踪文件保持原样，不覆盖、不回滚、不混入本轮。
- 若实施期间发现既有测试/文档失败与本轮无关，记录在最终报告，不顺手扩大修复范围。
