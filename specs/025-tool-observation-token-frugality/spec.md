# Feature Specification: 工具观察值 Token 瘦身（账本双列 + 投影层）

**Feature Branch**: `025-tool-observation-token-frugality`
**Created**: 2026-10-22
**Revised**: 2026-10-22（v2：账本新增 `tool_result` 列，`llm_oberserve` 专职存模型实际看到的内容）
**Status**: Draft
**Input**: User description:
> "分析 zCode 工具调用返回给 Agent 的内容，和本项目的工具返回值有什么区别 —— 我这个项目返回了很多多余的没用的信息，导致 token 浪费。同时你帮我移植 zCode 这个省 token 的一些设计，写一个详细的开发计划。"
>
> 追加（v2）：
> "工具调用表里面再加一个新字段，用来存完整的工具调用结果。然后 LLM Observation 它就存这个大模型实际看到了哪些结果，也就是它 Memory 里面的内容。"

## Existing System Context *(brownfield)*

- **Affected Modules**: `Reactor-agent-domain`（`runtime/agent`、`runtime/tool`、`ledger`）、`Reactor-agent-app`（`schema.sql`、Mapper XML）、`db/migrations/`
- **Not affected**: `Reactor-agent-trigger`、`Reactor-agent-case`、`Reactor-agent-api`、`ui/`
- **Existing Capabilities to Reuse**:
  - `ToolResultPayload.toolResult` / `llmObservation` 两通道字段（已存在，只是没分别落库）
  - `ToolExecutionPipeline.normalizeToolResultPayload` 的 observation 生成逻辑
  - `FileArtifactPort` / `ToolArtifactFormatter` 的产物能力
- **Out of Scope**:
  - 不改任何工具的 `execute()` 业务逻辑
  - 不改 `llmData` 的字段结构（除 3 处确认缺陷）
  - 不改前端任何代码
  - 不修正 `llm_oberserve` 的历史拼写（改列名要全量 SQL 迁移，与本特性无关）

## 核心问题

### 问题一：一份 JSON 喂给三方

zCode 是**两层**模型，Reactor 是**一层**：

| | zCode | Reactor（现状） |
|---|---|---|
| 结构化 output | 给 UI / ledger / 调试 | `llmData` |
| 模型可见文本 | `formatModelContent(output)` 投影 | **同一个 `llmData` 被 `JSON.toJSONString` 全量塞进上下文** |

`ToolObservationSerializer.serializePayload` 对成功结果直接 `JSON.toJSONString(payload.getLlmData())`，于是所有为前端和账本设计的字段（`tool`、`ok`、`bytes`、`charsBefore`、`startLine`、`numLines`、`type`…）全部进入模型上下文。

### 问题二：账本只有一列，语义被迫合并

`ai_agent_tool_invocation` 只有 `llm_oberserve MEDIUMTEXT`（注意实际列名拼写）一列。为让历史回放能拿到结构化 JSON，`llmObservation` 不得不兼两份职责：

```
llmObservation ─┬→ Memory → 下一轮 LLM 上下文      （需要紧凑）
                └→ llm_oberserve → 历史回放 → 前端   （需要完整 JSON）
```

两份需求互相拉扯，是当前所有回落逻辑（`ToolExecutionPipeline:501-506`、`ToolLedgerRecorder:144-145`）的根因。

### 实测膨胀（同一份内容）

| 工具 | Reactor | zCode | 膨胀 |
|---|---|---|---|
| `workspace_grep` 20 条命中 | 2454 | 1706 | +44% |
| `workspace_list` 60 项 | 4196 | 1489 | +182% |
| `workspace_read` TSX 40 行 | 3206 | 2850 | +12% |
| 混合一轮合计 | 9856 | 6045 | **+63%（约 950 tokens）** |

## 目标数据模型

账本加一列，三通道收敛为两列：

| 列 | 内容形态 | 写入源 | 读取方 | 生命周期 |
|---|---|---|---|---|
| `llm_oberserve` | 紧凑投影文本 | `outcome.getLlmObservation()` | Memory / `working_memory` / 下一轮 LLM | 永久（与 Memory 一致） |
| `tool_result`（**新增**） | 完整 JSON | `outcome.getToolResult()` | 历史回放 → 前端卡片/右侧预览 | 永久 |

`ToolResultPayload.ledgerObservation` 失去存在理由 —— 它在 `BrowserTool:134`、`AgentBrowserTool:121` 里的值与 `toolResult` 完全相同（都是脱敏 JSON），随本特性删除。

实时 SSE 仍走 `outcome.getToolResult()`，与新增列同源，前端零感知。

## User Stories

### US1 (P1) — 模型只看到它需要的
模型在 `workspace_read/grep/glob/list/edit/write` 上收到的 observation 是紧凑文本，不含 UI/账本专用字段。
**Independent Test**: `ToolObservationFormatter.format(...)` 输出不含 `"tool":`、`"charsBefore"`、`"bytes"`，字符数较 JSON 下降 ≥30%。

### US2 (P1) — 前端零感知
实时 SSE 与历史回放拿到的 `toolResult` 仍是原有 JSON，`extractReadResult` / `resolveTaskToolPatch` 的 `JSON.parse` 不被打断。
**Independent Test**: `ui` 侧 `pnpm test` 全绿且 `toolPreviewSource.test.ts` 无改动。

### US3 (P1) — 账本可审计
任意一次工具调用，都能从 `tool_result` 列还原出完整结构化结果，从 `llm_oberserve` 列还原出模型当时实际看到的文本。
**Independent Test**: 新增测试断言两列内容不同且各自可解析。

### US4 (P2) — 超长输出优雅降级
单个工具输出超过预算时，完整内容落盘并给出可继续操作的提示，而不是被无提示截断。
**Independent Test**: 构造 40 KB grep 结果，observation 含落盘路径与预览，长度 ≤ 预算。

### US5 (P2) — 修掉确认缺陷
`TaskOutput` 不再把同一份子 Agent 输出存两遍；`code_*` 不再每条结果重复固定 hint；`session_search` 不再回显入参。
**Independent Test**: `TaskOutputToolTest` 断言 `output` 只出现一次；`SessionSearchToolTest` 断言成功 payload 无 `query` 键。

## Functional Requirements

### 账本
- **FR-001** `ai_agent_tool_invocation` 新增 `tool_result MEDIUMTEXT NULL`，位置在 `llm_oberserve` 之后。
- **FR-002** 同步更新：PO（`ToolInvocation`）、查询视图（`ToolInvocationView`）、DAO 接口（无新增方法）、Mapper XML（2 个 resultMap + 列清单 + insert + update + 2 个显式列 SELECT）、`schema.sql`、测试夹具（`ExecutionLedgerFixtureFactory`）。
- **FR-003** `llm_oberserve` 与 `tool_result` 独立写入，不再互相回落。
- **FR-004** 历史行 `tool_result` 为 NULL；所有读取点必须 `defaultIfBlank(toolResult, llmObservation)` 兜底。

### 投影层
- **FR-005** 新增工具结果投影注册表，按工具名把 `llmData` 压成模型可见文本；未注册工具保持 JSON 序列化（行为不变）。
- **FR-006** 投影只作用于 `llmObservation`；`toolResult` 永远是完整结构化 JSON。
- **FR-007** 投影遇到缺键、`ok=false`、异常时返回 `null`，由调用方回落 JSON（安全降级）。
- **FR-008** `struct_parse` 模式下 observation 需带 `[toolName]` 前缀（该路径无 `tool_use_id` 绑定）。
- **FR-009** `workspace_read` 保留 `N | ` 行号前缀（与 `WorkspaceEditTool` 的 "不要包含行号前缀" 指令配套，不改成 tab）。

### 预算层
- **FR-010** 每个工具可配置 observation 字节预算；超限时完整文本落盘到 `{workspaceRoot}/.reactor/observations/` 并返回 `<persisted-output>` 信封。
- **FR-011** `max_observe` 必须 ≥ 最大 per-tool 预算，避免信封被二次截断。

### 保留项
- **FR-012** `AgentDispatchTool` / `SendMessage` 的 observation 必须保持原样（`BackgroundSubAgentExecutor.isBackgroundAckObservation` 依赖其 JSON 形态）。

## Success Criteria

| 指标 | 现状 | 目标 |
|---|---|---|
| 混合一轮（grep20 + list60 + read40） | 9856 字符 | ≤ 6300（≥35% 降幅） |
| `workspace_list` 60 项 | 4196 | ≤ 1700 |
| `workspace_grep` 20 条 | 2454 | ≤ 1750 |
| 账本可还原完整结果 | 否（只有合并列） | 是 |
| 前端代码改动 | — | 0 行 |
| 现有测试 | — | 全绿，断言不改（除 Phase 3 明示的 3 处） |

## Assumptions

- `llmData` 字段名在工具内部是稳定契约；投影器依赖这些键，缺失时安全降级为 JSON。
- 前端只从 SSE `tool_result` 帧的 `toolResult` 取结构化结果（已核实 `toolPreviewSource.ts`、`toolTaskAdapter.ts`、`BaseAgent.sendToolResult:192`）。
- 所有历史回放投影器都应读 `tool_result` 列而非 `llm_oberserve`（共 7 处，见 plan Phase 0）。
- `MEDIUMTEXT`（16 MB）足以容纳完整 JSON；当前 96k 上限只是序列化层限制，不是存储限制。
