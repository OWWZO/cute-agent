---
title: 工具卡 Display 协议与旧前端结构彻底移除计划
type: plan
status: active
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
scope: domain + case + ui + docs
supersedes: plans/active/2026-12-11-tool-card-typed-view-model-plan.md
superseded_by:
---

# 工具卡 Display 协议与旧前端结构彻底移除计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-12-16  
范围：`domain`、`case`、`ui`、`docs`  
目标：把工具卡改成 ZCode 式“**canonical 行 + 独立 display 判别联合 + 单一视图模型**”，
并彻底删除旧前端兼容结构，不再保留双读、字段猜取或多源兜底。

## 1. 一句话

这次不是给现有工具卡再补几个字段，而是**换掉工具卡的前端数据模型**：

```text
旧：ConversationRow -> CHAT.Task 字段袋 -> 多源解析器 -> 组件自己猜
新：ToolCallRow -> ToolCardModel -> display.kind 判别联合 -> 专用 renderer
```

`display` 只服务前端展示，不进入模型 observation，也不改变账本中的完整工具结果。

## 2. 硬决策

本计划按用户要求采用 **breaking change**：

1. 不保留旧前端工具卡兼容路径。
2. 不保留 `CHAT.Task` 作为 canonical 行的交换类型。
3. 不保留 `resultMap`、`stage`、`messageType` 在工具卡视图中的分流作用。
4. 不保留 `rawResult`、`resultText`、`target`、`patch`、`files` 这类散装字段。
5. 不保留 `resolveTaskToolOutput`、`resolveTaskToolPatch`、`resolveTaskFields`
   这类多源猜测函数作为主链。
6. 旧会话没有新 `display` 时，由服务端重新投影成 `display.kind = "text"` 的最小摘要，
   **不读取旧的 `stage` / `messageType` / `argumentsText` / `rawResult`**。
7. 账本中的完整 `tool_result`、结构化输出和 artifact 不删除；它们只退出前端工具卡协议。

这意味着实施期间会出现一次前后端同步升级窗口。不能一边让旧前端读旧字段，
一边让新后端只发新字段；必须按阶段切换并做完整回归。

## 3. 当前基线

### 3.1 Cute 已有的基础

- canonical 行协议已经存在，且注释要求单行自包含：
  `ui/src/conversation/protocol/rows.ts:1`
- `ToolCallPayload` 当前仍是一个宽泛结构：
  `ui/src/conversation/protocol/rows.ts:164`
  - `messageType`
  - `stage`
  - `output: unknown`
  - `argumentsText` / `argumentsRaw`
  - `argsStreaming`
  - `error: string`
- 后端 `ConversationRowPayload.ToolCall` 也是宽字段记录：
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowPayload.java:82`
- `ConversationRowMapper` 把工具事件映射成 `input/output/error/stage`：
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:525`
- 前端仍把 row 摊平成 `CHAT.Task`：
  `ui/src/conversation/render/conversationToolTask.ts:53`
- 工具卡模型仍依赖多个旧解析器：
  `ui/src/conversation/render/toolCardModel.ts:216`
- 输出兜底会把多个字段拼起来：
  `ui/src/components/Dialogue/tools/toolTaskAdapter.ts:220`
- 默认输出上限仍是前端 200 行截断：
  `ui/src/components/Dialogue/tools/toolOutputLimit.ts:10`

### 3.2 ZCode 参考

- `ToolCallRow` 的字段是窄而明确的行协议：
  `packages/shared/src/zcode-protocol-v4/rows.ts:191`
- `display` 是独立判别联合，专门服务工具卡：
  `packages/shared/src/zcode-protocol-v4/toolDisplay.ts:1`
- `ProductProjection` 把工具结果投影为 row，并把 display 收窄进协议：
  `apps/zcode-cli/packages/bootstrap/src/zcode-protocol-v4/product-projection.ts:2942`
- 前端适配器只把强类型 row 转成旧 renderer 的强类型输入：
  `packages/ui/src/v4/toolCallRowAdapter.ts:82`

### 3.3 现有计划的边界

`docs/plans/active/2026-12-11-tool-card-typed-view-model-plan.md` 已经完成了
一部分 typed view 和 `resultMap` 嵌套退役，但它仍保留 `CHAT.Task` 交换层，
并且没有定义独立的 display 协议。本计划取代它剩余的兼容路线。

## 4. 目标架构

### 4.1 三层数据面

```text
模型面：llmObservation
  - 由 ToolObservationFormatter / ToolObservationBudget 产生
  - 只给 LLM，不进入工具卡

账本面：tool_result / structuredOutput / artifacts
  - 保留完整事实
  - 供审计、回放、排障、导出

展示面：ToolCallRow.output.display
  - 只给前端工具卡
  - 字段窄、结构固定、可运行时归一化
```

**display 不是模型返回值，也不是账本原文。**

### 4.2 目标行协议

`ToolCallPayload` 收敛为：

```ts
export type ToolCallStatus =
  | "inputStreaming"
  | "pendingApproval"
  | "running"
  | "success"
  | "error"
  | "cancelled";

export type ToolCallPayload = {
  toolCallId: string;
  toolName: string;
  status: ToolCallStatus;

  inputText: string;
  input?: unknown;

  output?: {
    text: string;
    display?: ToolDisplay;
    truncated?: boolean;
  };

  error?: {
    code?: string;
    message: string;
  };

  artifacts?: ArtifactRef[];
  childSessionId?: string;
  childRequestId?: string;
  startedAt?: string;
  endedAt?: string;
};
```

明确删除：

- `messageType`
- `displayName`（工具名由 `toolName` 唯一表达）
- `stage`
- `argumentsText`
- `argumentsRaw`
- `argsStreaming`（由 `status = inputStreaming` 表达）
- `truncated` 顶层字段（归入 `output.truncated`）
- `error: string`（改为结构化 `error`）

`inputText` 替代旧的 `argumentsText/argumentsRaw`；流式参数增长仍然只更新
`inputText`，终态 upsert 时写完整 `input`。

### 4.3 `ToolDisplay` 判别联合

第一版只定义当前产品真实需要的种类，不为了“通用”预造空类型：

```ts
export type ToolDisplay =
  | {
      kind: "text";
      summary: string;
      text?: string;
    }
  | {
      kind: "command";
      command: string;
      exitCode?: number;
      summary: string;
      stdoutTail?: string;
      stderrTail?: string;
      truncated?: boolean;
    }
  | {
      kind: "file_diff";
      path: string;
      additions: number;
      deletions: number;
      patch?: string;
      truncated?: boolean;
    }
  | {
      kind: "read";
      path: string;
      snippet?: string;
      notice?: string;
    }
  | {
      kind: "browser";
      url?: string;
      title?: string;
      summary?: string;
      steps?: BrowserStep[];
    }
  | {
      kind: "deep_search";
      query: string;
      stage: "extend" | "search" | "chapter_summary" | "report";
      queries?: string[];
      chapters?: DeepSearchChapter[];
      sources?: DeepSearchSource[];
      answer?: string;
    }
  | {
      kind: "agent";
      agentId?: string;
      childSessionId?: string;
      status: "running" | "waiting" | "completed" | "failed" | "cancelled";
      summary?: string;
      activity?: string[];
      totalTokens?: number;
    }
  | {
      kind: "artifacts";
      summary: string;
      files: ArtifactRef[];
    }
  | {
      kind: "mcp";
      serverName: string;
      toolName: string;
      summary?: string;
      progressText?: string;
      progressPercent?: number;
    };
```

约束：

1. `kind` 是唯一卡片类型来源。
2. 未知 `kind` 在边界归一化为 `text`，不丢整个 display。
3. 未知字段在归一化时删除；不允许把任意 `Record<string, unknown>` 传进 renderer。
4. `url` 只作为前端预览可选信息，不进入模型 observation，也不默认显示在卡片摘要。
5. 文件卡只展示相对路径、名称、类型、大小；不把内部文件服务 URL 写进 Agent 可见文本。

### 4.4 目标视图模型

新增或重写：

```ts
export type ToolCardModel = {
  rowId: string;
  toolCallId: string;
  toolName: string;
  status: ToolCallStatus;
  inputText: string;
  input?: unknown;
  output?: {
    text: string;
    display?: ToolDisplay;
    truncated?: boolean;
  };
  error?: {
    code?: string;
    message: string;
  };
  artifacts?: ArtifactRef[];
};
```

```ts
export type ToolPresentation =
  | { kind: "generic"; display: Extract<ToolDisplay, { kind: "text" }> }
  | { kind: "command"; display: Extract<ToolDisplay, { kind: "command" }> }
  | { kind: "file_diff"; display: Extract<ToolDisplay, { kind: "file_diff" }> }
  | { kind: "read"; display: Extract<ToolDisplay, { kind: "read" }> }
  | { kind: "browser"; display: Extract<ToolDisplay, { kind: "browser" }> }
  | { kind: "deep_search"; display: Extract<ToolDisplay, { kind: "deep_search" }> }
  | { kind: "agent"; display: Extract<ToolDisplay, { kind: "agent" }> }
  | { kind: "artifacts"; display: Extract<ToolDisplay, { kind: "artifacts" }> }
  | { kind: "mcp"; display: Extract<ToolDisplay, { kind: "mcp" }> };
```

前端适配器只做一次：

```ts
toToolCardModel(row: ToolCallRow): ToolCardModel
```

不再有：

- `toConversationToolTask`
- `buildToolCardModel(task)`
- `resolveTaskToolOutput`
- `resolveTaskToolPatch`
- `resolveTaskToolArg`
- `resolveTaskFields`
- `rawResult`
- `resultText`
- `patch`
- `files`（改由 `display.artifacts` 提供）

## 5. 数据流前后对比

### 5.1 当前链路

```text
Tool handler
  -> ToolResultPayload
       toolResult / llmObservation / llmData / structuredOutput
  -> ToolExecutionOutcome
  -> tool_result SSE
  -> ConversationRowMapper
       payload.input  = toolParam
       payload.output = toolResult / result / output
       payload.stage  = 专用卡阶段
  -> toConversationToolTask
       row.payload -> CHAT.Task
  -> buildToolCardModel
       task + toolName + messageType + stage + resultMap
  -> resolveTaskToolOutput
       toolResult + summaryText + result + codeOutput + data + errorMsg
  -> Renderer
```

问题：

- 同一语义有多个来源，优先级靠 `if` 顺序。
- 新工具只要往 `output` 里塞 JSON，就会把内部字段展示出来。
- `messageType/stage` 同时表达卡片类型和阶段，边界模糊。
- 实时、冷回放、旧 Home 入口各自可能走不同适配器。

### 5.2 目标链路

```text
Tool handler
  -> ToolResultPayload
       llmObservation      -> 模型面
       toolResult          -> 账本面
       structuredOutput    -> display 投影输入
  -> ToolDisplayProjector
       只生成前端展示所需事实
  -> ConversationRowMapper
       ToolCallPayload {
         inputText, input,
         output: { text, display, truncated },
         status, error, artifacts
       }
  -> toToolCardModel(row)
  -> resolveRenderer(display.kind)
  -> Renderer
```

关键变化：

1. **display 的唯一生成点是 `ConversationRowMapper` 调用的纯函数 `ToolDisplayProjector`**，
   保证实时和冷回放一致。
2. **前端不再读账本原文**。`output.text` 是摘要/预览，`display` 是结构化卡片事实。
3. **专用卡不再依赖 `messageType` 或 `stage`**，只认 `display.kind`。
4. **未知 display 统一降级为 `text`**，不会把完整原始 JSON 铺出来。

## 6. 后端修改计划

### 6.1 新增 Display 模型

新增 Java 侧展示模型，建议放在：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/`

例如：

```text
ToolDisplay.java
ToolDisplayKind.java
ToolDisplayFile.java
ToolDisplayProjector.java
```

Java 侧可以使用 sealed interface + records，也可以用“record + kind 字段”的
单一 DTO；无论选哪种，wire 上必须是 `{ kind, ...bounded fields }`，
不能继续使用任意 `Map<String, Object>` 作为工具卡 display。

### 6.2 `ConversationRowPayload.ToolCall` 收窄

修改：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowPayload.java:82`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/ConversationRowPayloads.java:132`

目标记录：

```java
record ToolCall(
        String toolCallId,
        String toolName,
        String status,
        String inputText,
        Object input,
        ToolOutput output,
        ToolError error,
        List<ArtifactRef> artifacts,
        String childSessionId,
        String childRequestId,
        String startedAt,
        String endedAt
) implements ConversationRowPayload {
}
```

`ToolOutput`：

```java
record ToolOutput(
        String text,
        Object display,
        Boolean truncated
) {
}
```

归一化函数必须对 `display` 做 whitelist：

- 只保留已声明 `kind` 的字段。
- 未知 `kind` 归一化为 `text`。
- 未知字段直接丢弃。
- 不允许 `display` 原样透传任意 map。

### 6.3 `ConversationRowMapper` 统一投影

修改：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:525`

改法：

1. 从 `toolViews` 读取 `toolName`、`input`、`toolResult`、`structuredOutput`、`artifacts`。
2. 调用 `ToolDisplayProjector.project(...)`。
3. 写入：

```java
payload.put("status", resolveToolStatus(...));
payload.put("inputText", resolveInputText(...));
payload.put("input", input);
payload.put("output", Map.of(
        "text", resolveOutputText(...),
        "display", display,
        "truncated", resolveTruncated(...)
));
payload.put("error", resolveToolError(...));
payload.put("artifacts", artifacts);
```

4. 不再写：
   - `messageType`
   - `stage`
   - `argumentsText`
   - `argumentsRaw`
   - `argsStreaming`
   - 旧 `output` 字符串

### 6.4 `ToolDisplayProjector` 规则

建议至少覆盖：

| 工具族 | display |
|---|---|
| `workspace_edit` / `workspace_write` | `file_diff` |
| `workspace_read` | `read` |
| `bash` / `host_cli` / `code_execution` | `command` |
| `deep_search` | `deep_search` |
| `browser` / `agent_browser` | `browser` |
| `Agent` / `Task`（带真实派发身份） / `SendMessage`（仅 `resumed_background`） | `agent` |
| `AgentList` / `TaskStop` / `SendMessage`（`queued`、`steered` 或失败） | `text` |
| `image_generation` / `canvas_publish` / `run_sql` | `artifacts` |
| MCP 工具 | `mcp` |
| 其他本地工具 | `text` |

实现原则：

- `display` 只读 `toolName`、`input`、`structuredOutput`、`toolResult`、`artifacts`、状态。
- 不读 `llmObservation`。
- 不把 `duration`、`requestId`、`sessionId`、`toolCallId`、`ok`、`tool` 写入 display。
- 不把完整 `stdout/stderr` 放进摘要；摘要只保留首行或明确计数，完整内容放 `output.text`。
- 文件 URL 不进入模型可见文本；display 文件项优先使用相对路径/资源引用。

### 6.5 旧专用卡事实迁移

- `deep_search` 的 `stage/queries/docs/chapters/answer` 收进 `display.kind = "deep_search"`。
- `browser` 的 `url/title/steps/streamUrl` 收进 `display.kind = "browser"`。
- Agent 的 `childSessionId/agentId/summary/activity/totalTokens` 收进 `display.kind = "agent"`。
- 文件类工具的 artifact 列表收进 `display.kind = "artifacts"`。
- HITL 仍是独立 `hitl` 行，不塞进 tool display；但 `toConversationHitlTask` 一并删除，
  由 `HitlCardModel` 直接消费 `hitl` payload。

## 7. 前端修改计划

### 7.1 协议类型

修改：

- `ui/src/conversation/protocol/rows.ts:164`

任务：

1. 用第 4 节的 `ToolCallPayload` 替换旧结构。
2. 新增 `ToolDisplay` 与 `ToolCallStatus`。
3. 在 `normalizeConversationRow` / `ConversationRowPayloads` 对应边界加
   `normalizeToolDisplay()`。
4. 未知 `display.kind` 转 `text`；缺 `display` 转默认 `text`。

### 7.2 视图模型

修改：

- `ui/src/conversation/render/toolCardModel.ts:216`

任务：

1. 删除 `CHAT.Task` 输入。
2. `buildToolCardModel(row: ToolCallRow): ToolCardModel` 只读新 row。
3. `presentation.kind` 只由 `display.kind` 决定。
4. 删除 `rawResult / resultText / patch / files`。
5. 删除 `isMigrated`、`needsPatch`、`CANVAS_TOOL_NAMES` 这类按工具名猜的逻辑。

### 7.3 删除旧适配层

删除或清空：

- `ui/src/conversation/render/conversationToolTask.ts`
- `ui/src/components/Dialogue/tools/toolTaskAdapter.ts` 中的工具卡解析函数
- `ui/src/components/Dialogue/tools/toolStreamPreview.ts` 中旧任务字段读取
- `ui/src/utils/chat/toolCalls.ts` 中只服务工具卡的 `resolveTask*`
- `ui/src/utils/taskArtifacts.ts` 中从 `toolResult` 猜文件的路径

迁移后 `ui/src/conversation/render` 中不再出现：

```text
CHAT.Task
toolParam
toolResult
resultMap
stage
messageType
rawResult
```

只允许 `systemNotice`、`hitl`、`subagent` 等非工具卡行保留各自的明确字段。

### 7.4 Renderer 收口

修改：

- `ui/src/components/Dialogue/tools/toolRegistry.tsx`
- `GenericToolCall.tsx`
- `EditToolCall.tsx`
- `ReadToolCall.tsx`
- `McpToolCall.tsx`
- `BrowserToolCall.tsx`
- `SubAgentToolCall.tsx`

任务：

1. renderer 入参统一为 `ToolCardModel`。
2. generic 只显示 `display.summary` + `output.text` 的截断预览。
3. edit 只读 `display.kind === "file_diff"`。
4. read 只读 `display.kind === "read"`。
5. browser / deep_search / agent / artifacts / mcp 只读对应 display。
6. 没有 display 时只显示统一空态，不回退到原始 JSON。

### 7.5 默认展开策略

- 参数区默认收起。
- 原始输出默认只显示摘要和受限预览。
- 完整输出只在明确的“查看原始结果”入口中出现。
- 成功卡不显示 `ok`、`tool`、`requestId`、`duration` 等传输字段。

## 8. 实施阶段

### Phase 0：契约冻结

任务：

- 确定 `ToolCallPayload`、`ToolDisplay`、`ToolCardModel` 最终字段。
- 写一份 wire 样例 fixture。
- 写负向样例：未知 display、缺字段、旧字段混入。

验证：

- 前后端对 fixture 的字段集合一致。
- 未知字段不会进入 renderer。

### Phase 1：后端 row 投影

任务：

- 新增 `ToolDisplayProjector`。
- 改造 `ConversationRowMapper`。
- 改造 `ConversationRowPayload.ToolCall` 与 `ConversationRowPayloads.toolCall`。
- 先不删旧前端代码，但新 row 已只发新字段。

验证：

- `ConversationRowMapperTest`。
- 新 wire fixture 序列化通过。
- 旧字段在工具卡 payload 中为 0。

### Phase 2：前端新模型

任务：

- 替换 `ToolCallPayload` 类型。
- 新增 `normalizeToolDisplay()`。
- 新增 `toToolCardModel(row)`。
- `ConversationRowView` / `Timeline` 不再构造 `CHAT.Task`。

验证：

- `toolCardModel.test.ts`。
- `ConversationRowView.test.tsx`。
- `tsc -b` 暴露的旧引用全部清零。

### Phase 3：Renderer 迁移

按工具族逐批：

1. generic / command / artifacts
2. read / file_diff
3. browser / deep_search
4. agent / mcp

每批要求：

- 视觉只允许“更少字段”，不允许新增旧字段。
- 专用卡字段必须来自 display。
- 对应组件测试通过。

### Phase 4：删除旧结构

任务：

- 删除 `conversationToolTask.ts`。
- 删除 `CHAT.Task` 的工具卡交换用途。
- 删除 `toolTaskAdapter.ts` 工具卡解析函数。
- 删除 `resolveTaskToolOutput`、`resolveTaskToolPatch`、`resolveTaskToolArg`。
- 删除 `rawResult`、`resultText`、`patch`、`files` 等旧模型字段。
- 删除 `messageType` / `stage` 在工具卡分流中的使用。

验证：

- `rg -n "CHAT\\.Task" ui/src/conversation/render` 无命中。
- `rg -n "resolveTaskTool(Output|Patch|Arg)|toConversationToolTask" ui/src` 无命中。
- `rg -n "rawResult|resultText" ui/src/conversation ui/src/components/Dialogue/tools` 无命中。
- `tsc -b`、eslint、vitest 通过。

### Phase 5：历史与回放

任务：

- 在 `ConversationRowMapper` 中对历史工具行重新生成 display。
- 无法生成专用 display 的历史行统一生成 `text` 摘要。
- 确认实时、刷新、单轮回放、子 Agent 回放都使用同一 display。

验证：

- 同一工具在实时、刷新、回放三种路径的 `display.kind` 和摘要一致。
- 旧会话不会出现空卡、原始 JSON 卡或布局闪烁。

### Phase 6：文档与契约测试

任务：

- 更新 `docs/architecture/frontend-architecture.md`。
- 更新 `docs/architecture/timeline-render-contract.md`。
- 更新 `docs/reference/tool-observation-and-output-budget-contract.md`。
- 更新 `docs/reference/tool-catalog.md`。
- 新增 `ToolDisplayCoverageTest` 与 `ToolCallRowDisplayContractTest`。

## 9. 测试清单

### 后端

- `ToolDisplayProjectorTest`
  - 每个 display kind 的代表性工具输出。
  - 未知工具默认 `text`。
  - 失败结果不丢错误信息。
  - 不把 `ok/tool/requestId/duration/url` 写进摘要。
- `ToolDisplayCoverageTest`
  - 枚举真实装配工具名。
  - 每个本地工具要么有专用 projector，要么显式注册默认 `text`。
- `ConversationRowMapperTest`
  - 新 `ToolCall` payload 只含新字段。
  - 旧字段不出现。
  - 实时和冷回放同一份输入产生同一 display。

### 前端

- `toolCardModel.test.ts`
  - 每种 `display.kind` 只读对应字段。
  - 缺 display 走 `text` 空态。
  - 未知 display 归一化为 `text`。
  - 旧 `stage/messageType/rawResult` 不影响分流。
- `ToolOutputBlock.test.tsx`
  - 成功卡默认不显示完整 JSON。
  - 只有显式“原始结果”入口才展示完整文本。
- `ConversationRowView.test.tsx`
  - 工具行不再构造 `CHAT.Task`。
  - 参数流、运行态、终态、失败态不闪回。
- `sessionConnection` / `conversationProjection` 相关测试
  - display 在 snapshot/delta/replay 中保持一致。

## 10. 验收标准

自动化：

```powershell
pnpm -C ui exec tsc -b
pnpm -C ui exec eslint <改动文件>
pnpm -C ui exec vitest run
```

```powershell
mvn -q -pl Cute-agent-domain -am "-Dtest=ToolDisplayProjectorTest,ToolDisplayCoverageTest,ConversationRowMapperTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

代码搜索：

```text
ui/src/conversation/render 中 CHAT.Task = 0
ui/src 中 toConversationToolTask = 0
ui/src 中 resolveTaskToolOutput = 0
ui/src 中 resolveTaskToolPatch = 0
ui/src 中 rawResult = 0
ToolCallPayload 中 stage/messageType/argumentsRaw = 0
```

真实会话：

1. Bash / read / write / edit 卡片默认只显示业务摘要。
2. deep_search / browser / agent / artifacts 卡仍能显示专用结构。
3. 实时出卡、参数流式增长、完成不闪回。
4. 刷新页面后卡片与实时一致。
5. 单轮回放与实时卡片使用同一 `display.kind`。
6. 旧会话不出现整包 JSON、内部 URL、`ok/tool` 字段。

## 11. 风险与回滚

| 风险 | 对策 |
|---|---|
| 前后端升级窗口不一致 | 先合后端 row fixture，再合前端；发布时同版本切换 |
| display 字段被归一化误删 | 契约测试覆盖所有 kind 的字段保留 |
| 历史会话缺 display | 统一由 `ConversationRowMapper` 重新投影为 `text` |
| 专用卡视觉回归 | 按工具族逐批迁移，每批截图与组件测试 |
| 旧解析器仍有调用方 | Phase 4 用 `rg` + `tsc` 清零，不做运行时兜底 |
| 大输出撑爆前端 | 摘要与 `output.text` 分离，详情仍按现有 head/tail 截断 |

回滚点：

1. 只回滚前端 renderer 批次，不动后端 row。
2. 只回滚 display projector，不动账本 `tool_result`。
3. 最后才回滚协议版本；协议回滚必须前后端同批。

## 12. 明确不做

- 不新增 `ai_agent_display_event` 表。
- 不把 display 写入模型上下文。
- 不删除账本完整 `tool_result` / structuredOutput / artifacts。
- 不为旧前端结构保留双读路径。
- 不把 HITL、子 Agent 会话身份塞进 tool display 的通用字段袋。
- 不在本计划里重做视觉语言、Tailwind token、动画系统。

## 13. 最终结果

完成后，工具卡只剩一条主链：

```text
Execution Ledger / live event
  -> ConversationRowMapper
  -> ToolCallRow { inputText, input, output.text, output.display, status, error }
  -> ToolCardModel
  -> display.kind renderer
```

模型看到的、账本保存的、前端展示的，三者明确分离：

- 模型看 `llmObservation`；
- 账本存完整 `tool_result`；
- 前端只看 `display`。

这才算真正把 ZCode 的“row 自包含 + display 专供工具卡”移植到 Cute。

## 14. 实施状态（2026-12-16）

已完成：

- 后端新增 `ToolDisplay` 判别联合与 `ToolDisplayProjector`；
  `ConversationRowPayload.ToolCall` 收窄为
  `toolCallId / streamToolKey / toolName / status / inputText / input /
  output{text,display,truncated} / error{code,message} / artifacts /
  childSessionId / childRequestId`。
- `ConversationRowMapper` 统一调用投影器，删除工具行的
  `messageType / stage / argumentsText / argumentsRaw / argsStreaming / displayName`。
- 前端 `rows.ts` 新增 `ToolDisplay` 与 `normalizeToolDisplay()`；
  `toolCardModel.ts` 重写为 `toToolCardModel(row)`，只按 `display.kind` 分流。
- 删除 `conversationToolTask.ts`；canonical 行改用 `conversationRowTask.ts`
  为工作区/预览等非展示消费者提供摘要。
- 旧 Featured Conversation 入口的 `CHAT.Task` 读取收口到
  `components/ChatView/legacyToolCardModel.ts`。
- renderer 已删除 `rawResult / resultText / patch / files / messageType` 读取；
  `GenericToolCall` 不再铺原始 JSON 兜底。
- 后端 `ToolDisplayProjectorTest`、`ConversationRowMapperTest`、
  `ConversationRowPayloadWireTest` 与前端全量 vitest（2222 个用例）通过。

仍需真实会话验收：

- Bash / read / write / edit 在实时、刷新、单轮回放三条路径的卡片一致。
- deep_search / browser / agent / artifacts 专用卡视觉回归。
- 旧历史会话缺 display 时的服务端重投影与空态。
