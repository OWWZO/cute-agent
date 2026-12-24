---
title: 工具 Observation 投影器全覆盖与信封剥离计划
type: plan
status: active
owner: wwz
created: 2026-12-15
last_reviewed: 2026-12-15
verified_commit: working-tree
scope: tool observation formatter + ToolResultPayload envelope
source_zread:
supersedes:
superseded_by:
---

# 工具 Observation 投影器全覆盖与信封剥离计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 背景

模型可见的工具返回值目前分两路：

- 已登记投影器的工具 → `ToolObservationFormatter` 产出紧凑文本，字段经过裁剪。
- 未登记投影器的工具 → 回退整包 JSON，模型会看到 `{"tool":"...","ok":true,...}` 这类传输元数据。

`ok` / `tool` 是 Cute 自己的信封约定，不是业务数据；其中 `ok=false` 又是 `ToolExecutionPipeline.toolFailureSignal` 的判据，不能直接删除。因此需要在"模型可见文本"这一层剥离，而不是改工具的返回内容。

同时缺少一条强制契约：新增工具时很容易忘记登记投影器，导致噪声回流。

## 2. 目标与非目标

目标：

1. 所有本地工具都拥有定制投影器，模型文本中不再出现信封字段。
2. 现有 37 个投影器做一次字段审计，清掉残留的传输元数据。
3. 建立可执行的契约与测试，新增工具漏登记时 CI 失败。

非目标：

- 不删除 `llmData` / `toolResult` 中的任何业务字段，账本、前端卡片、回放保持完整。
- 不改工具的参数 schema，不改工具描述。
- 不为外部工具（MCP / Python / 动态注入）静态编写投影器，见 4.3。

## 3. 现状盘点

本地工具共 43 个，其中 37 个已有投影器。

| 工具 | 现状 | 处理 |
|---|---|---|
| `Agent` `AskUserQuestion` `bash` `browser` `agent_browser` `canvas_publish` | 已有 | 审计字段 |
| `code_execution` `code_mode` `run_sql` `data_analysis` | 已有 | 审计字段 |
| `deep_search` `WebSearch` `WebFetch` `host_cli` | 已有 | 审计字段 |
| `image_generation` `image_generation_tool` `image_ocr` | 已有 | 审计字段 |
| `ListMcpResources` `ReadMcpResource` `ToolDescribe` `ToolSearch` | 已有 | 审计字段 |
| `memory` `session_search` `skill_view` `skills_search` | 已有 | 审计字段 |
| `EnterPlanMode` `ExitPlanMode` `SendMessage` `TaskStop` `TodoWrite` | 已有 | 审计字段 |
| `workspace_read/write/edit/list/glob/grep` | 已有 | 审计字段 |
| `RequestDesktopControl` | 已有 | 审计字段 |
| **`AgentList`** | **缺失** | 新增 |
| **`list_data_sources`** | **缺失** | 新增 |
| **`recall_schema`** | **缺失** | 新增 |
| **`get_model_schema`** | **缺失** | 新增 |
| **`ToolCall`** | **缺失** | 新增（按真实工具名二次投影） |
| **`get_ui_components`** | **缺失** | 新增 |
| MCP 业务工具 / Python 工具 / 动态工具 | 无法静态枚举 | 见 4.3 |

漏 `ok` 的根因集中在 4 个使用 `okData` 但无投影器的工具：`AgentList`、`list_data_sources`、`recall_schema`、`get_model_schema`。

## 4. 设计

### 4.1 L0：信封剥离

1. `ToolResultPayload` 增加 `enveloped` 标志，默认 `false`。
2. `okData(...)` 与 `softFailData(...)` 在构造时置 `enveloped = true`。
3. `ToolObservationSerializer` 新增只服务模型通道的入口：

   ```
   serializeModelPayload(payload)
   ```

   当 `enveloped = true` 且 `llmData` 为 `Map` 时，复制一份并移除顶层 `tool`、`ok`，再序列化。其余分支与 `serializePayload` 完全一致。

4. `ToolExecutionPipeline.normalizeToolResultPayload` 中，投影器未命中的回退分支由 `serializePayload` 改为 `serializeModelPayload`；`toolResult` 通道继续使用 `serializePayload`。

约束：

- 只在 `enveloped = true` 时剥离，避免误伤 MCP 工具自带的同名业务字段。
- `toolFailureSignal` 在剥离之前执行，判定逻辑不受影响。
- 投影器命中的分支不经过 L0，本身已不含信封字段。

### 4.2 L2：补齐 6 个投影器

字段裁剪原则：

- 保留：失败原因、正文、路径、计数、分页游标、行号、可执行下一步。
- 丢弃：`tool`、`ok`、`duration_ms`、`requestId`、`sessionId`、`toolCallId`、毫秒时间戳、恒为 `false` 的布尔标记、空数组与空对象。
- 时间戳类字段只从模型侧丢弃，`toolResult` 保留给前端展示。

| 工具 | 模型应看到 | 模型不该看到 |
|---|---|---|
| `AgentList` | 每个子 Agent 的 `agentId`、`status`、可读的一句话摘要；数量；错误 | `tool` `ok` `callerAgentId` `startedAtMs` `endedAtMs` `truncated=false` `childSessionId` |
| `list_data_sources` | 模型编码、名称、简述、总数、`nextCursor`；空结果给一句"无匹配模型" | `tool` `ok`、空的 `models` 数组 |
| `recall_schema` | 候选表名、字段名、类型、命中理由 | `tool` `ok`、原始分值明细、内部模型 ID |
| `get_model_schema` | 字段名/类型/口径、非空的 `joinHints`、`valuesError` | `tool` `ok`、空 `metrics`、空 `joinHints`、采样统计元数据 |
| `ToolCall` | 按真实被调工具名复用该工具的投影器；无对应投影器时输出原始内容的紧凑文本 | 包装层自己的字段 |
| `get_ui_components` | `names` / `query` 命中时的组件名与一句话用途 | 组件源码、props 全量 schema、内部路径 |

`ToolCall` 特殊：它是对其他工具的封装，禁止用统一规则裁剪内部结果，必须按 `toolName` 二次投影，否则会丢真实工具的关键字段。

### 4.3 外部工具边界

MCP 工具、Python 工具、动态注入工具的名字在运行时才知道，无法静态登记投影器。处理方式：

- 不追求"外部工具也有定制投影器"，这是不现实的。
- L0 已能保证：只要是本系统 `okData` 注入的信封，就不会进入模型文本。
- 外部工具的原样 JSON 保留，作为已知边界写入契约文档，避免后续误判为遗漏。

### 4.4 契约与强制

契约条目（写入 `docs/reference/tool-observation-and-output-budget-contract.md`）：

1. 每个本地工具必须登记模型可见投影器。
2. 投影器只能影响模型文本，不得修改 `llmData` 与 `toolResult`。
3. 新增工具时，"补投影器"与"加工具"必须同一提交完成。
4. 外部工具不受第 1 条约束，但必须走 L0 信封剥离。

强制手段：

- `ToolObservationFormatter` 暴露 `supports(String toolName)` 与 `projectedToolNames()`。
- `ToolCollection` 增加 `toolNames()`，用于枚举真实装配结果。
- 新增 `ToolObservationCoverageTest`：按各场景装配工具集合，断言每个 `getName()` 都被 `supports()` 覆盖；缺失即失败。
- `AgentToolCollectionFactory` 装配结束时做一次非致命自检，缺失只 `log.warn`，不影响启动。

## 5. 任务分解

| 编号 | 任务 | 主要文件 | 验收 |
|---|---|---|---|
| T1 | `ToolResultPayload` 增加 `enveloped`，`okData` / `softFailData` 置位 | `runtime/tool/ToolResultPayload.java` | 现有测试全绿；单测断言 `enveloped` 取值 |
| T2 | 新增 `serializeModelPayload` 并在回退分支接入 | `ToolObservationSerializer.java`、`ToolExecutionPipeline.java` | 无投影器工具的输出不含 `"ok"` / `"tool"` |
| T3 | 新增 `AgentList` 投影器 | `ToolObservationFormatter.java` | 用例覆盖成功、空列表、失败三态 |
| T4 | 新增取数三件套投影器（`list_data_sources` / `recall_schema` / `get_model_schema`） | 同上 | 用例覆盖空结果与分页游标 |
| T5 | 新增 `ToolCall` 与 `get_ui_components` 投影器；`ToolCall` 按真实工具名二次投影 | 同上 | 用例覆盖"内层工具已登记/未登记"两条分支 |
| T6 | 暴露 `supports()` / `projectedToolNames()`，`ToolCollection` 增加 `toolNames()` | 同上、`ToolCollection.java` | 编译通过，方法有单测 |
| T7 | 新增覆盖契约测试与工厂自检告警 | `ToolObservationCoverageTest.java`、`AgentToolCollectionFactory.java` | 故意删一个投影器登记时测试失败 |
| T8 | 审计现有 37 个投影器的残留噪声字段 | `ToolObservationFormatter.java` | 逐个核对，无输出包含第 4.2 节列出的噪声键 |

顺序：T1 → T2 → T6 → T3/T4/T5 → T7 → T8。

## 6. 测试计划

新增：

- `ToolObservationEnvelopeStripTest`：`enveloped=true` 时 `tool`/`ok` 被剥离；`enveloped=false` 时同名业务字段保留；`ok=false` 的软失败仍被 `toolFailureSignal` 判为失败。
- `ToolObservationCoverageTest`：全量装配后逐工具断言 `supports()` 为真。
- 每个新增投影器一条用例，至少覆盖"正常返回 / 空结果 / 失败"三种。

回归：

- `ToolObservationFormatterTest`、`ToolObservationBudgetTest`、`ToolObservationSerializerTest`
- `AgentToolCollectionFactoryTest`
- `ToolLlmObservationRuntimeTest`

命令：

```
mvn -pl Cute-agent-domain -am -Dtest='ToolObservation*Test' test
mvn -pl Cute-agent-app -am -Dtest='ToolLlmObservationRuntimeTest' test
```

## 7. 风险与回滚

| 风险 | 影响 | 处置 |
|---|---|---|
| 误剥外部工具的业务字段 `ok` | MCP 返回被改 | 只在 `enveloped=true` 时剥离；有专项用例 |
| 投影器裁掉了前端依赖的字段 | 前端卡片缺数据 | 只改模型通道，`toolResult` 不动；逐工具用例比对 |
| 覆盖测试用硬编码清单 | 新工具仍会漏 | 测试从真实装配结果枚举，不维护第二份名单 |
| `ToolCollection.toolNames()` 被误用 | 无 | 仅用于自检与测试，标注用途 |

回滚粒度：T1/T2 可独立回滚；T3–T5 每个投影器独立，删掉注册即回到回退路径。

## 8. 文档同步

- `docs/reference/tool-observation-and-output-budget-contract.md`：新增"投影器全覆盖"与"信封剥离"两节，补 L0 不变量。
- `docs/reference/tool-catalog.md`：修改检查清单中的"是否补 `ToolObservationFormatter` 格式化规则"改为强制项，并补 `toolNames()` 自检说明。
- 前端无改动，`toolOutputLimit.ts` 的展示截断保持不变。

## 9. 完成定义

- [x] 43 个本地工具全部命中投影器，覆盖测试可证明。
- [x] 模型可见文本中不再出现 `tool` / `ok` 信封字段。
- [x] `ok=false` 的软失败判定无回归。
- [x] 六个新投影器各有三态用例。
- [x] 刻意删除一条投影器登记，覆盖测试必须失败。
- [x] 两份契约文档完成同步。

## 10. 实施记录（2026-12-15）

- L0：`ToolResultPayload.enveloped` + `ToolObservationSerializer.serializeModelPayload(...)`；pipeline 的模型回退分支已切换，账本分支不变。
- L2：新增 `AgentList`、`list_data_sources`、`recall_schema`、`get_model_schema`、`ToolCall`、`get_ui_components` 投影器；顺带修正 `TaskStop` 直接回吐整包 JSON 的残留。
- 契约：`ToolObservationFormatter.supports(...)` / `projectedToolNames()`、`ToolCollection.toolNames()`、工厂非致命告警、`ToolObservationCoverageTest`。
- 测试：`ToolObservationEnvelopeStripTest`、`ToolObservationNewProjectorsTest`、`ToolObservationCoverageTest` 全部通过。
- 说明：`ToolCall` 的正常调用会先被 pipeline 解包成真实工具名，只有包装层校验失败时才会以 `ToolCall` 作为 toolName，因此投影器按“失败原因 + 重试提示”裁剪，而不是对不存在的内层结果做二次投影。
