---
title: 会话内追问与 Todo 任务条展示契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger + ui + session task list
source_zread:
supersedes:
superseded_by:
---

# 会话内追问与 Todo 任务条展示契约

## 结论

已有会话内追问是“在旧 session 里开新一轮 run”，不是创建新会话；前端输入框上方的 Todo 条展示最新任务快照，并且 live 快照必须压过刷新恢复的旧快照。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionQueryController.java`
  - `ui/src/components/Dialogue/SessionComposer.tsx`
  - `ui/src/components/ChatView/SessionTaskComposerBar.tsx`
  - `ui/src/components/Dialogue/sessionTaskModel.ts`
- 保护测试：
  - `docs/reference/test-suite-map.md` 中登记的会话前端测试入口
- 已知漂移：
  - `docs/reference/api-catalog.md` 曾把该 Controller 写成“新会话查询入口”，本轮已修正。

## 会话内追问入口

`AgentSessionQueryController` 暴露 `POST /{sessionId}/query`，向统一入站服务提交：

- `type = NEW_TURN`
- `commandOrigin = SESSION_QUERY`
- `source = WEB`
- `sessionId` 来自路径，`query` 来自 body，`requestId` 来自 body。

它与主对话流式入口不同。主入口从请求体读模型、thinking、thinkingEffort、collaborationMode、agentKey；会话内追问从会话元数据或 body 重建这些偏好。子会话在父 Agent 结束后内存上下文已回收，只能靠库中偏好还原运行时选择。

观察流仍走单独的 session stream 接口，与追问提交接口无关。

## 错误语义

| 场景 | 响应 | 前端处理 |
|---|---|---|
| 非交互会话 / 资源归属拒绝 | 403 | 显示权限或不可交互原因 |
| 当前 session 已有活跃 run | 409，data 带 `activeRequestId`、`activeSessionId` | `SessionComposer` 恢复并跟随活跃 run |
| 注入失败 | 503，data 带 `accepted=false`、`mode=INJECT_FAILED`、`activeRequestId`、`retryable=true` | 允许重试或跟随活跃请求 |
| 参数非法 | 400 | 显示参数错误 |
| 其他异常 | 500 | 记录日志并展示错误 |

`SessionComposer` 用 `latestSessionIdRef` 处理 sessionId 切换时的旧响应：如果请求返回时当前 session 已经变了，就不再用旧结果更新状态。

## Todo 快照模型

`sessionTaskModel.ts` 从 `session_tasks` 工具事件里提取最新快照：

- `asSessionTasks()` 把原始 task 数组规范化为 `id`、`subject`、`description`、`status`、`activeForm`、`blockedBy`。
- `asSessionTaskSnapshot()` 兼容 `resultMap.resultMap`、`resultMap`、根对象三层结构，并计算 `total`、`completed`、`inProgress`。
- `findLatestSessionTasks()` 从聊天 tasks 或独立 taskList 里找最后一个 `session_tasks` 事件。
- `resolveSessionTaskSnapshot()` 规定 live 事件优先于刷新恢复快照。即使 live 是空列表，也优先；否则用户显式清空 Todo 后，旧持久化快照会复活。

连续快照通过 `diffSessionTaskTransitions()` 生成安静的时间线提示：从未完成变为 `completed` 是“完成”，从未完成变为 `in_progress` 是“开始”。首个快照只播报进行中任务。

行模式同样复用这套模型：`ConversationRowMapper` 把 `session_tasks` 投影成
`systemNotice` 行（`payload.messageType=session_tasks`，快照放在
`payload.resultMap`），`ConversationRowView` 再交给旧 `SessionTaskList`
做相邻快照差异，不另写一套 Todo 渲染。

后台唤醒轮（`trigger_source=background_task`）的 query 是内部续跑提示，
只能用于该轮 turn header；会话标题和 `latestQueryText` 必须保留上一条用户
输入。旧数据里已经被写成“后台任务已完成，正在继续处理”的标题，读取时按
无效标题处理，从首个非空 run query 恢复。

## 输入栏任务条

`SessionTaskComposerBar` 展示：

- 收起态：完成数 / 总数、进行中数量、当前 `activeForm` 或 `subject`。
- 展开态：每个任务的状态图标、标题、`activeForm`。
- 状态图标使用固定尺寸，避免文本变化引发布局抖动。
- 没有任务快照时不渲染。

## 关键不变量

- 追问是 NEW_TURN，不是新 session。
- 运行时偏好从会话元数据或 body 重建，不能假设旧主入口参数还在。
- 409 与 503 都带足够信息让前端恢复，而不是简单报错。
- live Todo 快照的优先级高于持久化快照。
- Todo 条只读展示任务状态，不负责创建、派发或启动 Agent。

## 变更记录

- 2026-11-29：根据第 30 轮只读审计新增。
