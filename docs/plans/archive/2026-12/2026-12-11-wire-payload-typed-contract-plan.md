---
title: 会话行 wire payload 判别联合（Phase 6）实施计划
type: plan
status: active
owner: wwz
created: 2026-12-11
last_reviewed: 2026-12-11
scope: backend + ui + docs
supersedes:
superseded_by:
---

# 会话行 wire payload 判别联合（Phase 6）实施计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-12-11

关联文档：

- `specs/032-agent-conversation-projection/spec.md`（FR-037 / FR-038 / SC-014）
- `docs/plans/active/2026-12-11-tool-card-typed-view-model-plan.md`（第 10 节，Phase 1–5 已完成）
- `docs/architecture/timeline-render-contract.md`
- `docs/reference/database-schema.md`

## 1. 一句话

把 `ConversationRow.payload` 从“按 kind 的字符串键自由 map”升级为
“按 `kind` 判别的封闭 schema”：

- 后端为 10 种 `ConversationRowKind` 各定义一个 payload 记录类型，
  wire 序列化时只输出该类型声明的字段，map 里的多余键在边界丢弃。
- 前端 `ConversationRow` 改为按 `kind` 收窄的判别联合，
  `payload` 不再出现 `Record<string, unknown>`。
- 协议主版本 `1.0` → `2.0`；主版本不一致直接拒绝，不做降级解析。

## 2. 为什么必须做

Phase 1–5 只把“适配器之后”的视图模型强类型化了。wire 边界仍然是：

```text
后端 map.put("toolName", …)  →  JSON object  →  前端 payload["toolName"]
```

这条边界没有任何编译期约束，拼错字段、字段搬家、多个来源覆盖，
都只能靠运行时和真实会话发现。ZCode 的做法是
`conversationRowSchema = z.discriminatedUnion("kind", …)`，
行类型就是协议本身。

## 3. 目标 wire 形状

行信封不变，只改 `payload`：

```json
{
  "protocolVersion": "2.0",
  "rowId": "tool:call_1",
  "kind": "toolCall",
  "status": "RUNNING",
  "payload": {
    "toolCallId": "call_1",
    "toolName": "read_file",
    "argumentsText": "{\"path\":\"a.txt\"",
    "argsStreaming": true
  }
}
```

### 3.1 各 kind 的 payload 字段

| kind | 字段 |
|---|---|
| `turnHeader` | `title`、`startedAt`、`state`、`status`、`runOutcome`、`runKind`、`runIds`、`toolCount`、`stepCount`、`hasTrajectory`、`workSegments`、`endedAt`、`activeMs`、`durationMs` |
| `userInput` | `text`、`attachments`、`accepted` |
| `assistantText` | `text`、`phase`、`format` |
| `reasoning` | `text` |
| `toolCall` | `messageType`、`stage`、`toolCallId`、`streamToolKey`、`toolName`、`displayName`、`input`、`output`、`error`、`artifacts`、`argumentsText`、`argumentsRaw`、`argsStreaming`、`truncated`、`childSessionId`、`childRequestId` |
| `artifact` | `path`、`title`、`mime`、`previewUrl`、`downloadUrl`、`size`、`resourceKey`、`fileListOnly` |
| `plan` | `title`、`steps`、`text` |
| `hitl` | `interactionType`、`prompt`、`options`、`questionId`、`questions`、`answers`、`controlId`、`reason`、`streamUrl`、`sessionId`、`approvalId`、`planContent`、`planFilePath`、`approved`、`feedback`、`hitlStatus`、`resolved` |
| `subagent` | `childSessionId`、`childRequestId`、`input`、`agentName`、`description`、`summary`、`state`、`subAgentPhase`、`subAgentElapsedMs`、`subAgentLiveText`、`subAgentProgressLines`、`toolCallId` |
| `systemNotice` | `messageType`、`stage`、`level`、`message`、`code` |

`stage` / `input` / `output` / `artifacts` / `options` / `questions` /
`answers` / `steps` 是“工具自有 JSON”，保持不透明 JSON 值；
它们不是给前端猜字段的自由袋子，工具卡只能通过既有适配器读取。

### 3.2 结构约束

- 所有字段可选，除非后端保证必填（`assistantText.text`、`reasoning.text`、
  `systemNotice.message` 等）。
- 缺省字段序列化时省略（`@JsonInclude(NON_NULL)`），与 v1 的 map 行为一致。
- 多余键（包括历史遗留字段）在服务端序列化边界丢弃，不再上网。
- 未知 `kind` 仍降级为 `systemNotice`，payload 只保留 `unknownKind`。

## 4. 后端实现

1. 新增 `Cute-agent-domain/.../conversation/payload/ConversationRowPayload.java`：
   `sealed interface` + 10 个 `record`（含 `WorkSegment`、`Attachment` 两个嵌套记录）。
2. 新增 `ConversationRowPayloads.of(kind, Map)`：
   唯一 map → record 转换点；只拷贝 schema 字段，未知键丢弃。
3. `ConversationRow`：
   - 内部仍保留 `Map<String,Object> payload`（投影合并逻辑继续用 map，避免一次性重写归约）。
   - `getPayload()` 标 `@JsonIgnore`；新增 `@JsonProperty("payload")` 的
     wire 访问器返回 `ConversationRowPayload`。
   - `PROTOCOL_VERSION` 升为 `2.0`，`ConversationProtocol.MAJOR` 升为 `2`。
4. 新增契约测试：
   - 10 种 kind 的 map 经序列化后只含 schema 字段；
   - 塞入未知键后序列化结果不含该键；
   - 序列化/反序列化往返不丢字段；
   - 未知 kind 的 fallback 只带 `unknownKind`。

> 不在本批把 `SessionProjection` 的内部 map 改成 record：归约层需要
> 字段级补丁（HITL settle、正文追加、子 Agent 进度），属于独立重构。
> wire 合同已经由 record 收口，内部 map 不再外泄。

## 5. 前端实现

1. `ui/src/conversation/protocol/rows.ts`：
   - 每个 kind 一个 payload 类型；
   - `ConversationRow` 改为 `ConversationRowBase & { kind: K; payload: P }` 的联合；
   - `normalizeConversationRow` 按 kind 调 `normalizePayload`，
     返回完整判别联合；未知键不进入结果。
2. 消费方按编译器提示收窄：
   - `buildTurnRenderUnits`：只从 `turnHeader` / `userInput` 读字段；
   - `conversationToolTask` / `toToolCardModel`：只从 `toolCall` / `subagent` 读；
   - `hitlCardModel`：只从 `hitl` 读；
   - `ConversationRowView` / `ConversationTurnView` / `rowsToChatItems`：先按 kind 收窄。
3. `conversationProjectionStore`：
   - `appendText` 只对 `assistantText` / `reasoning` 生效，按 kind 构造 payload；
   - `mergeRow` 改成 `mergePayload(kind, existing, incoming)`，
     同 kind 才合并，后到帧不能改身份字段。
4. 协议版本：`CONVERSATION_PROTOCOL_VERSION = "2.0"`、`MAJOR = 2`。

## 6. 兼容与拒绝策略

- 前端只接受主版本 2；收到 1.x 帧时停止应用并停止自动重连，
  由用户刷新拿到新服务端快照。
- 后端握手同样只接受主版本 2。
- 历史 replay / SSE 顶层 `resultMap` 信封不在本批范围（那是传输壳，不是 row payload）。

## 7. 验收

- `cd ui; pnpm exec tsc -b`：`payload` 不再有 `Record<string, unknown>`；
  每种 kind 的消费点都经过收窄。
- `cd ui; pnpm exec vitest run` 全量通过。
- 后端 `mvn -pl Cute-agent-domain,Cute-agent-case -am test`（或项目既有测试命令）通过。
- 新增序列化契约测试：
  - 10 种 kind 的 wire payload 字段集合与本文 3.1 一致；
  - 未知键被丢弃；
  - `payload` 不再是任意 map。
- 真实会话：首轮消息、工具卡、子 Agent 下钻、HITL、刷新、断线重连均正常。

## 8. 风险

| 风险 | 对策 |
|---|---|
| 漏掉某个前端读取字段 | 以本文 3.1 为清单，逐个 rg 核对；`tsc` 会报出所有未收窄读取 |
| HITL settle 的补丁字段被丢弃 | `hitl` schema 显式包含 `approved` / `feedback` / `planContent` / `hitlStatus` / `answers` |
| 工具专用卡 `stage` 被裁掉 | `stage` 作为不透明 JSON 原样保留 |
| 协议升级导致旧页面打不开 | 主版本拒绝是预期行为；刷新即恢复，不保留降级解析 |

## 9. 文档影响面

- `docs/architecture/timeline-render-contract.md`：补“wire payload 判别联合”一节。
- `docs/architecture/frontend-architecture.md`：协议层说明更新。
- `docs/reference/test-suite-map.md`：新增序列化契约测试条目。
- 本计划完成后归档。

## 10. 实施进度（2026-12-11）

已完成：

- 后端新增 `ConversationRowPayload`（10 种 kind）+ `ConversationRowPayloads`，
  `ConversationRow` 的 wire `payload` 改为 typed record，内部归约 map 不再外泄。
- `ConversationRow.PROTOCOL_VERSION`、`ConversationProtocol.MAJOR` 升到 `2.0`。
- 新增 `ConversationRowPayloadWireTest`：字段白名单、未知键丢弃、HITL 决策字段、
  10 种 kind 全覆盖；`ConversationRowContractTest` 固定协议版本。
- 前端 `ConversationRow` 改为按 kind 收窄的判别联合，`normalizeConversationRow`
  按 kind 解析 payload；所有消费点（轮次头、工具卡、HITL、计划、artifact、
  投影 store）按 kind 收窄。
- `conversationProjectionStore` 的 `appendText` 只作用于 `assistantText` /
  `reasoning`；`mergeRow` 只在同 kind 时保留旧 payload。
- 顺带修正：desktop-control HITL 卡改读 `hitlStatus`（原先读的 `payload.status`
  服务端从未写入）；子 Agent 派发卡不再合成空的 `prompt` 字段。

验证：

- `cd ui; pnpm exec tsc -b`：通过。
- `cd ui; pnpm exec vitest run`：252 文件、2116 用例通过。
- `mvn -q -DskipTests compile`：通过。
- 后端对话投影相关测试：`ConversationColdReplayTest`、`SessionProjectionTest`、
  `ConversationRowMapperTest` 等通过。
- 已知无关失败（不属于本批）：`ConversationHistoryControllerTest` 仍在断言已被
  删除的 replay `resultMap`；`ConversationSessionAuthorizationServiceTest`
  的 `collaborationMode` 期望与当前实现不一致。

边界：

- 投影内部的 `Map<String,Object>` 仍然是归约载体（HITL settle、正文追加、
  子 Agent 进度需要字段级补丁），但它已经不能直接出现在 wire 上。
- SSE 顶层 `MESSAGE.Answer.resultMap` 信封与历史 replay 传输壳不在本批范围。
