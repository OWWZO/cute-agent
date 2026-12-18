---
title: API 参考
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: trigger + case + ui
source_zread:
supersedes:
superseded_by:
---

# API 参考

## 它解决什么问题

本文列出主对话、观察流、回放、HITL 和运行控制的高层 HTTP 契约。详细字段以 Controller 和 VO 为准。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java`
- 关键数据表 / 事件字段：`requestId`、`sessionId`、`eventSeq`、`itemId`、`status`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentIngressHttpContractTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`
- 已知漂移：管理端和目录接口很多，本文只覆盖主链与排障高频接口，不替代 Controller 清单。

## 字段 / 契约来源

- 请求字段：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/`
- 响应包装：`org.wwz.ai.api.response.Response`
- HTTP 状态与错误码：`AiAgentController`、`AgentRunController`

## 默认值来源

- `requestId` 缺失时服务端兜底为 `legacy-gpt-query`，但客户端应始终传稳定 ID。
- SSE 续接游标可来自 `lastEventSeq` 查询参数或 `Last-Event-ID` 请求头。
- `collaborationMode` 默认由入口映射处理；旧 `deepThink` 仅为兼容字段。

## 影响范围

接口改动会影响前端服务层、SSE 观察、历史回放、HITL 恢复和测试契约。

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentIngressHttpContractTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`

## 修改检查清单

1. 更新 Controller 与 VO。
2. 更新前端 service 调用。
3. 更新协议契约和数据字典。
4. 补最小契约测试。

## 核心接口

| 方法 | 路径 | 作用 | 关键入参 | 关键返回 |
|---|---|---|---|---|
| `POST` | `/web/api/v1/gpt/queryAgentStreamIncr` | 提交新一轮 Agent 执行 | `query`、`sessionId`、`requestId`、`model`、`collaborationMode`、`sessionFiles[].slot/kind/relativePath` | `accepted`、`sessionId`、`requestId` |
| `GET` | `/web/health` | 健康检查 | 无 | `ok` |
| `GET` | `/api/agent/session/{sessionId}/stream` | 会话级 SSE 观察 | `sessionId`、`lastEventSeq`、`Last-Event-ID` | `text/event-stream` |
| `POST` | `/api/agent/run/stop` | 停止运行 | `sessionId`、`requestId` | 运行结果 |
| `POST` | `/api/agent/run/inject` | 向运行中的会话注入消息 | `sessionId`、`requestId`、`text` | 注入结果 |
| `POST` | `/api/agent/file/upload` | 上传对话附件 | `sessionId`、multipart `file` | 文件元数据（含 `resourceKey`、`relativePath`、`mimeType`、`size`） |
| `GET` | `/api/agent/conversation/sessions/{sessionId}/bootstrap` | 会话首屏引导 | `sessionId` | bootstrap 数据 |
| `GET` | `/api/agent/conversation/sessions` | 会话分页列表；传 `query` 时做侧栏全局搜索 | `limit`、`after` 或 `query` | session 列表；搜索结果 `hasMore=false` |
| `PATCH` | `/api/agent/conversation/sessions/{sessionId}/title` | 手动重命名会话；写入 `titleSource=custom`，后续自动标题不再覆盖 | `title` | `sessionId`、`title`、`titleSource` |
| `GET` | `/api/agent/conversation/sessions/{sessionId}/rows` | 会话展示行快照 | `tailRuns` | `ConversationSnapshot` |
| `GET` | `/api/agent/conversation/sessions/{sessionId}/rows/older` | 更早一页展示行 | `beforeCursor`、`tailRuns` | `ConversationSnapshot`（只合并，不整体替换） |
| `GET` | `/api/agent/conversation/sessions/{sessionId}/rows/stream` | 会话展示行 SSE（`hello → snapshot → delta*`） | `tailRuns`、`protocolVersion` | `text/event-stream` |
| `GET` | `/api/agent/conversation/sessions/{sessionId}/turns/{turnId}/rows` | 按轮补齐完整展示行 | `protocolVersion` | `ConversationSnapshot` |
| `GET` | `/api/agent/featured-conversations/{featuredId}/sub-sessions/{childSessionId}/rows` | 精品详情的只读子会话 canonical 行（先校验父级发布状态与子会话归属） | `tailRuns`、`detail`、`protocolVersion` | `ConversationSnapshot` |
| `GET` | `/api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay` | 单轮只读展示回放树（含子 Agent 树） | `protocolVersion` | `ConversationTurnReplay`（`root` + `subSessions` + `meta`） |
| `POST` | `/api/agent/sessions/{sessionId}/inbox/{itemId}/cancel` | 取消尚未投递的排队消息 | `sessionId`、`itemId` | `accepted`、`state`、`message` |
| `POST` | `/api/agent/sessions/{sessionId}/inbox/resume` | 继续被 Stop 暂停的消息 | `sessionId` | `released`、`wakeScheduled` |
| `POST` | `/api/agent/sessions/{sessionId}/inbox/{itemId}/edit` | 取消排队消息并返回完整原文，供前端回填输入框 | `sessionId`、`itemId` | `accepted`、`text`、`state`、`message` |
| `GET` | `/api/agent/diagnostics/sessions/{sessionId}` | 会话投影诊断（连接、队列、行一致性） | `sessionId` | 只读诊断数据，不含正文 |
| `GET` | `/api/agent/diagnostics/sessions/{sessionId}/diff` | live / cold 逐行差异 | `tailRuns` | 差异摘要；仅管理员或开发环境 |

附件占位符协议：

- `query` 保留用户可见 `[Image #N]` / `[File #N]` / `[Asset #N]`。
- `sessionFiles[]` 必须带正整数 `slot`、`kind`（`image` / `file`）和合法
  `relativePath`；正文引用与附件必须一一对应。
- 后端在 run 准入阶段 fail closed 校验，缺少或重复 `slot`、类型不一致、路径越界
  都会拒绝请求。

`run` summary 返回 `runKind`：

- `user`：用户轮（含 HITL `resume_` 续跑）。
- `background_wake`：后台任务完成后的自动唤醒轮，必须独立成 turn。

单轮展示回放与执行回放边界：

- 已不存在 run 级回放接口；`/turns/{turnId}/replay` 是按用户可见轮次（含 HITL
  续跑）冷读的只读展示回放树，只查询账本与已有投影，不调用模型、工具或任何写接口。
- 根节点与每个子会话节点都返回既有 `ConversationSnapshot` / `ConversationRow`，
  协议版本与 `/rows` 一致；`meta.truncated`、`meta.omittedSubSessionIds`、
  `meta.missingSubSessionIds` 显式说明树被截断或缺失的子会话。
- 该轮不存在时返回业务错误 `0001`（`该轮执行轨迹不存在`）；协议不兼容同样返回
  `0001`，客户端需刷新或升级。

## HITL 接口

| 方法 | 路径 | 作用 |
|---|---|---|
| `POST` | `/api/agent/ask-user/answer` | 提交用户回答 |
| `POST` | `/api/agent/ask-user/resume` | 从用户回答断点续跑 |
| `GET` | `/api/agent/ask-user/pending` | 查询待回答请求 |
| `POST` | `/api/agent/desktop-control/complete` | 提交桌面控制结果 |
| `POST` | `/api/agent/desktop-control/resume` | 从桌面控制断点续跑 |
| `POST` | `/api/agent/plan-approval/approve` | 批准计划 |
| `POST` | `/api/agent/plan-approval/reject` | 拒绝计划 |
| `POST` | `/api/agent/plan-approval/resume` | 从计划审批断点续跑 |

## 错误行为

| HTTP 状态 | 场景 | 含义 |
|---|---|---|
| `200` | 成功提交 | 业务 `code` 仍需检查 |
| `400` | 参数非法 | `IllegalArgumentException` / `IllegalStateException` |
| `403` | 会话无权限或不可交互 | ownership / interactive 校验失败 |
| `409` | 同会话已有活跃 run | 返回 `activeRequestId` / `activeSessionId` |
| `429` | 执行器繁忙 | 稍后重试 |
| `500` | 未预期异常 | 查服务端日志 |
| `503` | 注入失败 | `accepted=false`、`retryable=true` |

## 相关文档

- [`protocol-contracts.md`](protocol-contracts.md)
- [`data-dictionary.md`](data-dictionary.md)
- [`../architecture/request-flow.md`](../architecture/request-flow.md)
