---
title: 会话实时链路连接预算、单一传输与懒加载根治计划
type: plan
status: implemented
owner: wwz
created: 2026-12-10
last_reviewed: 2026-12-10
scope: ui + case + trigger + docs
supersedes:
superseded_by:
---

# 会话实时链路连接预算、单一传输与懒加载根治计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-12-10  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：Phase 0–2、4、5 已实施；Phase 3 由前两步取代，不再新增连接  
关联文档：

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/session-follow-and-live-projection-contract.md`
- `docs/plans/active/2026-12-09-zcode-aligned-conversation-architecture-refactor-plan.md`
- `docs/plans/active/2026-12-09-conversation-render-performance-identity-plan.md`

本计划只处理“会话实时链路的连接预算、传输收敛和按需加载”，
不重写行模型，也不新建第二套 UI 业务真相。

---

## 1. 现象与结论

### 1.1 用户可见现象

| 编号 | 现象 | 触发条件 |
|---|---|---|
| P1 | 打开会话执行历史时弹出 `timeout of 10000ms exceeded` | 长任务运行中，同一个会话打开两个标签页 |
| P2 | 会话轨迹偶尔要等几秒才出来，但数据量并不大 | 双标签页、子 Agent 面板打开时更明显 |
| P3 | 单标签页通常正常，关掉一个标签页就恢复 | 连接数回落到浏览器上限以下 |

### 1.2 结论

**不是慢查询，也不是数据量问题，而是浏览器同源连接被长连接占满。**

证据：

- 前端全局 HTTP 超时是 10 秒：`ui/src/utils/request.ts:36`；
  没有收到响应时弹出的是 axios 的 `error.message`：`ui/src/utils/request.ts:245`。
- 后端 `log_info.log` 中“会话行投影构建较慢”（≥500ms 才打印）为 **0 条**；
  同一时间段 `log_error.log` 只有 WebFetch 工具失败，没有接口 500/异常。
- 真实数据很小：`session-1796889573044-5795` 只有 9 条时间线、4 个工具、约 0.01MB；
  另一个 119 条时间线、48 个工具的会话也只有 0.22MB。
- MySQL 慢查询阈值是 10 秒，而这个量级的查询不可能触发。

### 1.3 为什么恰好是“两个标签页”

接口直连 `http://127.0.0.1:8100`（`ui/.env:2`）。Chrome/Edge 对同一个 host 的
HTTP/1.1 并发连接上限默认是 **6 条，并且同一浏览器 profile 的所有标签页共享**。

跑任务时，一个标签页同时持有 3 条长连接：

| 连接 | 建立位置 | 生命周期 |
|---|---|---|
| canonical 轨迹流 `/rows/stream` | `ui/src/conversation/data/sessionConnection.ts:325` | 会话打开期间常驻，断线重连 |
| 旧常驻控制流 `/api/agent/session/{id}/stream?keepAlive=true` | `ui/src/components/ChatView/useConversationStream.ts:720`、`:787` | 有对话内容就常驻；后端明确“run 终态也不关闭” |
| 运行中的 follow 流 `/api/agent/session/{id}/stream` | `ui/src/components/ChatView/useConversationStream.ts:1692`、`:3265` | 每个运行中的 run 一条 |

**3 条 × 2 个标签页 = 6 条**，正好占满浏览器配额。
第 7 个请求（`bootstrap`、`/rows`、加载更早记录、工作区文件）只能排队，
排不到连接就 10 秒超时；后端甚至没有收到这个请求，所以日志里没有慢查询。

如果右侧再打开子 Agent 面板，每个面板会为子会话再加一条 `/rows/stream`：

```text
主会话 rows(1) + 控制流(1) + follow(1) + 子 Agent rows(1) = 4 条/标签页
4 × 2 = 8 条，必现超时
```

### 1.4 “有时候要几秒”怎么解释

不是后端算得慢，而是普通 XHR 在等某条 SSE 让出连接：

- 5 条长连接时，还剩 1 个槽位，请求能过，但可能排在别的请求后面；
- 6 条占满时，请求一直排队，直到某条 SSE 断开/重连才拿到连接；
- 所以延迟会从几十毫秒突然跳到几秒，再跳到 10 秒超时。

日志里同一会话 2.5 分钟内出现 7 次 `observe attached`，说明控制流/跟随流
存在重复建连或重连，这会进一步放大槽位竞争。

---

## 2. 当前链路的职责拆分

### 2.1 新 canonical 流

- 入口：`GET /api/agent/conversation/sessions/{sessionId}/rows/stream`
- 帧：`hello → snapshot → delta* → heartbeat`
- 负责：展示行、轮次、运行状态、队列、HITL、子 Agent 行
- 代码：`AgentConversationProjectionController.java:136`、
  `SessionProjectionService.java:217`、`ui/src/conversation/data/sessionConnection.ts`

### 2.2 旧控制流

- 入口：`GET /api/agent/session/{sessionId}/stream?keepAlive=true`
- 负责：
  - `workspace_file`：工作区文件失效信号
  - `background_task_settled`：后台任务结算
  - `run_wake` / `run_wake_failed`：后台唤醒
  - 旧会话卡片补丁
- 代码：`AgentSessionStreamHub.java:126`、`useConversationStream.ts:720`

### 2.3 旧 follow 流

- 入口：`GET /api/agent/session/{sessionId}/stream`
- 负责：旧 `conversation.chatList` 的流式正文、工具卡、停止按钮、HITL 状态
- 代码：`useConversationStream.ts:1692`、`:3265`

### 2.4 为什么会出现两套并存

canonical 行模型是后来接上的，旧 `conversation.chatList` 派生层仍然负责发送、
停止、注入和一些后台事件。两套链路都“怕漏帧”，于是各自维持长连接；
在新链路上线后，旧连接没有退役，连接预算就被叠加了。

---

## 3. 目标架构

### 3.1 连接预算目标

| 场景 | 当前 | 目标（P0 完成后） | 目标（P1 完成后） |
|---|---|---|---|
| 1 个标签页，1 个运行中会话 | 3 | 1 | 1 |
| 2 个标签页，同一运行中会话 | 6 | 2 | 1（跨标签页共享） |
| 2 个标签页 + 子 Agent 面板 | 8 | 2–3 | 1–2 |
| N 个后台任务 | N 条控制流 | 1 条全局后台流 | 1 |

### 3.2 传输模型

```text
每个标签页：
  active session  ── /rows/stream（rows + notice + heartbeat）
  background      ── /api/agent/events/stream（可选，只有后台任务时建立）
  不再有 per-run follow GET

跨标签页（P1）：
  leader tab ── 唯一 SSE ── BroadcastChannel ── follower tabs
```

### 3.3 职责收敛

- `/rows/stream` 成为会话展示的唯一实时来源。
- `notice` 只承载“无法表达成行、但前端需要立即反应”的轻量事件。
- 发送、停止、注入仍然是命令接口，不通过 SSE 观察。
- 旧 `/api/agent/session/{id}/stream` 保留一个版本用于回滚，随后删除。

---

## 4. 协议设计

### 4.1 新增 `notice` 帧

在 `ConversationFrame` 中新增：

```java
public static final String FRAME_NOTICE = "notice";
```

线格式：

```json
{
  "protocolVersion": "1",
  "frameType": "notice",
  "topic": "conversation",
  "sessionId": "session-...",
  "logEpoch": "epoch-...",
  "seq": 42,
  "sentAt": "2026-12-10T08:00:00Z",
  "payload": {
    "kind": "workspace.changed",
    "revision": 17
  }
}
```

首批 `kind`：

| kind | 来源 | 前端动作 |
|---|---|---|
| `workspace.changed` | `workspace_file` | 重新读取工作区文件树，不拼接事件载荷 |
| `background.wake` | `run_wake` | 切到新 run / 提示有新消息 |
| `background.settled` | `background_task_settled` | 收敛父卡片、刷新会话列表 |
| `background.wake_failed` | `run_wake_failed` | 提示唤醒失败 |

规则：

1. `notice` 与 delta 同流，但**不占用**增量序号：`seq` 使用投影当前水位。
   原因是前端增量契约是 `delta.seq == 本地 seq + 1`；通知帧如果推进序号，
   客户端会把下一次 delta 误判成跳号并触发重连。
2. 未知 `kind` 必须忽略，不能报错或断开连接。
3. `notice` 不进入行投影，不产生 `ConversationRow`。
4. 重连后以 `snapshot` 为准；`notice` 不补发，前端在 `hello`/`snapshot`
   后主动重读一次工作区文件树即可。

### 4.2 轻量快照（P2）

`GET /rows` 增加 `detail`：

- `detail=full`（默认）：现有完整行。
- `detail=summary`：只返回
  - `turnHeader`（含 `toolCount / stepCount / hasTrajectory`）
  - `userInput`
  - 最终 `assistantText`
  - 运行中轮次仍返回全量

新增：

```text
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/rows
```

按轮拉取完整轨迹，前端展开时合并，按 `rowId` 去重。

---

## 5. 分阶段实施

### Phase 0：观测与护栏（0.5 天）

目标：先能证明连接数，再谈优化。

后端：

1. `AgentSessionStreamHub.connectionCount()` 已有，暴露到
   `/api/agent/diagnostics/overview`。
2. `SessionProjectionService.diagnostics()` 已有 `live.sinks`，补充
   `liveSessions` 总数和 `AgentSessionStreamHub` 连接总数。
3. 新增诊断测试，断言连接打开/关闭后计数正确。

前端：

4. 新增 `ui/src/utils/streamStats.ts`：
   - `registerStream(kind, sessionId)` / `unregisterStream(id)`
   - dev 环境挂到 `window.__cuteStreamStats`
5. `querySSE` 和 `sessionConnection` 建连/断连时登记，方便在 DevTools 直接数连接。
6. 增加开关 `VITE_CANONICAL_STREAM_ONLY`：默认开启，设置 `0` 回退旧控制流。

验收：

- 双标签页复现时，DevTools 能看到 6 条活跃 SSE；
- 诊断接口能看到对应会话的 `sinks`。

### Phase 1：控制流并入 rows（P0，1–2 天）

后端：

1. `ConversationFrame` 增加 `FRAME_NOTICE` 和工厂方法。
2. `SessionProjectionService.LiveSession.apply()` 中识别控制帧：
   - `workspace_file` → `workspace.changed`
   - `run_wake` / `run_wake_failed` / `background_task_settled` → 对应 notice
3. 新增 `broadcastNotice(kind, payload)`，与 `broadcast(deltas)` 共用 `seq`。
4. 保持 `ConversationLiveProjector` 对这些类型“不生成行”的现有语义。
5. 测试：
   - `workspace_file` 产生 `notice` 且不产生行；
   - `run_wake` 产生 `notice` 且不产生幽灵轮次；
   - notice 顺序与 delta 一致。

前端：

6. 新增 `ui/src/conversation/data/sessionNoticeBus.ts`：
   - 按 `sessionId` 订阅；
   - `emit(sessionId, notice)` / `subscribe(sessionId, handler)`。
7. `sessionConnection` 处理 `frameType === "notice"`，转发到总线；未知 kind 忽略。
8. 工作区文件树改为订阅 `workspace.changed`，收到后重新拉取树；
   不再依赖旧控制流的 `applyWorkspaceFileControlFrame`。
9. `run_wake` / `background_task_settled` 迁移到 notice 或 canonical 行驱动；
   旧 `handleBackgroundRunWake` 只保留给关闭开关时的回滚路径。
10. `ensureBackgroundControlStream` 加门禁：`CANONICAL_STREAM_ONLY` 时完全不建旧控制流。

验收：

- 双标签页 + 长任务：总连接从 6 降到 4；
- 子 Agent 写文件后，左侧文件树仍能实时刷新；
- 后台任务结算仍能收敛父卡片。

### Phase 2：退役 follow GET（P0，1–2 天）

前端：

1. `useConversationStream` 在 canonical 模式下不再打开 follow GET。
2. 停止按钮、busy、tip 改用 `mainProjection.sessionState.control`
   （`ui/src/components/ChatView/index.tsx` 已有权威控制态）。
3. HITL 状态由 canonical 行的 `WAITING_INPUT` 驱动；刷新恢复走快照。
4. 发送/停止/注入命令保持不变。
5. 保留旧 follow 代码在开关关闭时可用，一个版本后删除。

测试：

6. 新增测试：canonical 模式下运行一轮，断言没有
   `buildAgentSessionStreamUrl` 的 GET 调用。
7. 回归：停止按钮、注入、HITL 回答、刷新后继续。

验收：

- 双标签页 + 长任务：总连接从 4 降到 2；
- 停止按钮不消失，HITL 回答后正常收口；
- 刷新后终答和工具卡不重复、不丢失。

### Phase 3：后台事件单流（P0/P1，1–2 天）

问题：`ensureBackgroundControlStream` 是“每个会话一条”，
多个后台任务时仍会叠加。

方案：

1. 新增 `GET /api/agent/events/stream`（用户级，不是会话级）。
2. 只推 `background.wake` / `background.settled` / `workspace.changed`
   这类跨会话通知，payload 带 `sessionId`。
3. 前端在 Home 只建立一条；按 `sessionId` 路由到各会话 store。
4. 只有存在后台任务时才建立；全部结算后关闭。

验收：

- N 个后台任务仍然只有 1 条后台流；
- 后台任务唤醒后，对应会话能自动刷新/提示。

### Phase 4：跨标签页单连接（P1，2–3 天）

新增 `ui/src/conversation/data/streamLeader.ts`：

1. `BroadcastChannel("cute-stream")` 选主：
   - 每个标签页生成 `tabId`；
   - leader 每 2 秒心跳，follower 5 秒收不到就重新选主；
   - leader 关闭/隐藏超过 30 秒主动让位。
2. leader 持有 `/rows/stream`，把 `snapshot/delta/notice/heartbeat`
   原样转发给 follower。
3. follower 不建 SSE，只消费转发帧并写入本地 store。
4. `BroadcastChannel` 不可用时回退到当前“每标签页一条”的行为。
5. 只共享同一 profile 的标签页；不同浏览器/隐私窗口不共享，这是预期。

测试：

6. jsdom 中用 mock BroadcastChannel 测选主、让位、消息路由。
7. 真实浏览器：两个同源标签页，断言后端 `sinks === 1`。

验收：

- 两个标签页看同一会话：后端只有 1 条 rows 流；
- 关闭 leader 后 follower 在 5 秒内接管；
- 刷新任一标签页不出现重复行。

### Phase 5：两阶段懒加载（P2，2–3 天）

后端：

1. `SessionProjectionService` 增加 `detail=summary` 构建：
   - 轮头带 `toolCount / stepCount / hasTrajectory`；
   - 只保留 userInput、最终 assistantText；
   - 运行中的轮次强制 full。
2. 新增按轮读取接口：
   `GET /sessions/{sessionId}/turns/{turnId}/rows`。
3. 复用现有 `ConversationRowMapper`，不新增第二套映射。

前端：

4. `useConversationProjection` 首屏请求 summary；
5. 展开某轮时请求该轮 full rows，按 `rowId` 合并；
6. 运行中的轮次始终 full，避免流式正文缺失；
7. 轮次轨迹做缓存，切回不重复请求。

验收：

- 500+ 行会话首屏返回行数明显下降；
- 展开轨迹后内容与 full 快照一致；
- 实时轮次不因 summary 丢正文。

---

## 6. 测试矩阵

| 场景 | 断言 |
|---|---|
| 1 标签页 + 运行中会话 | 连接数 ≤ 1（P0 后）；无 10s 超时 |
| 2 标签页 + 同一运行中会话 | 连接数 ≤ 2（P0 后）、=1（P1 后） |
| 2 标签页 + 子 Agent 面板 | 连接数 ≤ 3（P0 后） |
| 后台任务在另一个会话 | 后台流 1 条，不随任务数增长 |
| 刷新运行中会话 | 快照恢复，终答/工具卡不重复 |
| 断线重连 | 服务端快照兜底，notice 不重复执行 |
| 子 Agent 写文件 | 左侧文件树实时刷新，不依赖会话转发 |
| HITL 等待 + 刷新 | 待确认卡片仍在，回答后一起收口 |
| 停止 / 注入 | 控制态来自 `sessionState.control`，不闪回 |
| 500+ 行长会话 | 首屏有界，展开轨迹后顺序正确 |

自动化：

- Java：`AgentSessionStreamHubTest`、`SessionProjectionServiceTest`、
  `ConversationProjectionParityTest`、`AgentSessionStreamControllerTest`。
- TS：`sessionConnection.test.ts`、`useConversationStream.test.ts`、
  `conversationProjectionStore.test.ts`、新增 `streamLeader.test.ts`、
  `sessionNoticeBus.test.ts`。
- E2E：两个同源标签页 + 长任务，记录连接数、bootstrap 耗时、超时次数。

---

## 7. 验收指标

1. 双标签页同一运行中会话：30 分钟内 0 次 `timeout of 10000ms exceeded`。
2. 普通请求（bootstrap / rows / older）p95 < 800ms；不出现秒级排队。
3. 连接预算：
   - Phase 2 后：2 标签页 ≤ 2 条；
   - Phase 4 后：2 标签页 = 1 条。
4. 行一致性：无重复 `rowId`，终答不丢失，刷新前后一致。
5. 视觉零变化：工具卡、思考折叠、文件卡、Agent 卡样式不变。

---

## 8. 风险与回滚

| 风险 | 缓解 |
|---|---|
| notice 丢失导致文件树不刷新 | `hello`/`snapshot` 后主动重读一次文件树 |
| 旧后台唤醒逻辑被切断 | 开关关闭时保留旧控制流；先灰度再删 |
| 跨标签页 leader 僵死 | 心跳 + 5 秒接管 + 让位 |
| 按轮懒加载与虚拟化冲突 | 先只对已完成轮启用，运行中轮保持 full |
| 协议不兼容 | `protocolVersion` 主版本不匹配直接拒绝，前端提示刷新 |

回滚：

- Phase 1/2 由 `VITE_CANONICAL_STREAM_ONLY` 控制，关闭即回到旧链路。
- Phase 3/4 独立开关，失败不影响单标签页基本功能。
- Phase 5 由 `detail=summary` 参数控制，默认仍可回退 full。

---

## 9. 文件清单

后端：

- `Cute-agent-case/.../conversation/ConversationFrame.java`
- `Cute-agent-case/.../conversation/SessionProjectionService.java`
- `Cute-agent-trigger/.../agent/AgentConversationProjectionController.java`
- `Cute-agent-trigger/.../agent/AgentConversationDiagnosticsController.java`
- `Cute-agent-trigger/.../cute/support/AgentSessionStreamHub.java`（逐步退役）

前端：

- `ui/src/conversation/data/sessionConnection.ts`
- `ui/src/conversation/data/useConversationProjection.ts`
- `ui/src/conversation/data/sessionNoticeBus.ts`（新增）
- `ui/src/conversation/data/streamLeader.ts`（新增）
- `ui/src/components/ChatView/useConversationStream.ts`
- `ui/src/components/ChatView/index.tsx`
- `ui/src/pages/Home/index.tsx`
- `ui/src/utils/streamStats.ts`（新增）

文档：

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/session-follow-and-live-projection-contract.md`
- `docs/reference/event-catalog.md`
- `docs/reference/api-catalog.md`
- `docs/reference/test-suite-map.md`

---

## 10. 明确不做的事

- 不靠把 axios 超时从 10 秒调大来“修复”问题。
- 不为同一个会话再加缓存层或轮询兜底。
- 不在本轮重写 UI 渲染；本计划只改传输和加载边界。
- 不保留“新旧两套都开”的长期兼容路径；灰度期结束后删除旧流。

---

## 11. 未决问题

1. 旧 `/api/agent/session/{id}/stream` 是否还有第三方调用方？
   如果没有，Phase 2 后可以直接删除，不必保留一个版本。
2. `notice` 是否需要独立的 `noticeSeq`，还是与 delta 共用 `seq`？
   当前建议共用，保证“文件失效”和“行更新”的先后关系。
3. 后台事件单流放在 `/api/agent/events/stream`，还是并入会话列表接口？
   建议独立 SSE，职责更清晰。
4. 跨标签页共享是否只共享“同一会话”，还是连后台流也共享？
   建议都共享，由 leader 统一持有。

## 12. 实施进度

### Phase 0（已完成，2026-12-10）

- `SessionProjectionService.diagnostics()` 增加 `live.liveSessions`；
  新增 `liveSessionCount()`。
- 新增 `GET /api/agent/diagnostics/overview`：
  `controlStreamConnections` + `liveProjectionSessions`，仅管理员或 dev/local/test。
- 新增 `ui/src/utils/streamStats.ts`；`querySSE` 通过 `streamMeta` 登记长连接，
  DevTools 可用 `window.__cuteStreamStats()` 直接数活跃流。
- rows / control / follow 四类调用点均已标注 `streamMeta`。
- 新增 `ui/src/conversation/data/canonicalStreamMode.ts`。

### Phase 1（已完成，2026-12-10）

- `ConversationFrame.FRAME_NOTICE` + `ConversationFrame.notice(...)`。
- `SessionProjectionService.LiveSession` 把四类控制帧翻译成 notice：
  `workspace.changed` / `background.wake` / `background.settled` /
  `background.wake_failed`；投影语义保持“不生成行”。
- 前端新增 `sessionNoticeBus`；`sessionConnection` 处理 notice，
  快照后主动补一次 `workspace.changed`。
- 工作区文件树订阅 `workspace.changed`，只把通知当失效信号，重新读取 tree。
- `useConversationStream` 订阅通知驱动 settled / wake / wake_failed 的旧 handler；
  `ensureBackgroundControlStream` 在 canonical 模式下直接返回。
- 测试：
  - Java `SessionProjectionServiceTest`：17 通过，新增 notice 两条；
  - TS `sessionNoticeBus.test.ts` / `sessionConnection.test.ts` / `querySSE.test.ts` /
    `useConversationStream.test.ts` / `useSessionWorkspaceFiles.test.tsx`：62 通过。

### Phase 2（已完成，2026-12-10）

- canonical 模式下不再建立 follow GET：
  `sendMessage`、`followActiveRun`、HITL resume 三处入口全部由
  `shouldOpenFollowStream()` 门禁。
- run 收口时由 canonical 轮次回写旧 `chatList`（loading / status），
  避免下一轮被 `isParentLoopLive` 误判成“继续注入”。
- HITL、停止、busy 继续读 `sessionState.control` 与 canonical 行。
- 新增 `canonicalStreamMode.ts` / `canonicalStreamMode.test.ts`。

### Phase 4（已完成，2026-12-10）

- 新增 `ui/src/conversation/data/streamLeader.ts`：
  Web Locks 选主 + BroadcastChannel 转发原始帧。
- leader 持有唯一 rows SSE；follower 不建连，只消费广播帧和快照。
- 新 follower 加入时 leader 用本地投影拼当前快照（相同 rowId/协议）；
  leader 关闭后，follower 的 pending 锁自动升级为 leader 并重新建连。
- Web Locks / BroadcastChannel 不可用时退回“每标签页一条”，行为不变。
- 新增 `streamLeader.test.ts` 覆盖选主、快照转发和接管。

### Phase 5（已完成，2026-12-10）

- 后端 `/rows`、`/rows/older`、`/rows/stream` 支持 `detail=summary`：
  只返回轮头、用户输入、最终答复、产物；运行中/待确认轮次保持 full。
- 轮头 payload 增加 `toolCount / stepCount / hasTrajectory`。
- 新增按轮读取接口：`sessions/{sessionId}/turns/{turnId}/rows`；
  最近窗口找不到时按 run 顺序有界扫描整轮，包含 resume 续跑段。
- 前端 `useConversationProjection` 增加 `loadTurnRows`，
  `ConversationTurnView` 复用现有“已工作 X”展开按钮触发补拉，
  补回的行按 rowId 合并，不改变 seq / logEpoch。
- 开关 `VITE_TURN_SUMMARY_FIRST`：默认开启，`0` 退回整轮全量。

### Phase 3（不实施，已被取代）

原计划的“全局后台事件流”是为了解决“每个会话一条常驻控制流”。
Phase 1/2 已经把常驻控制流整体退役，后台唤醒/结算改走当前会话的
`notice`；Phase 4 又把同一会话的跨标签页连接收敛成一条。
此时再加一条用户级 SSE 只会增加连接数，因此不实施。

