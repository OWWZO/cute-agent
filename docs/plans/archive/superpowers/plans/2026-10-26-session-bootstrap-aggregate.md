# 会话切换 bootstrap 聚合接口

> 目标：把「切换会话」从 5 个串行 HTTP 请求收敛为 1 个，并把 run 回放的 N 个串行请求改并行。

---

## 1. 问题

`ui/src/pages/Home/index.tsx` 的 `handleSelectRecentSession`（第 660 行起）在拿到数据前不切换界面，形成串行瀑布：

```
getSessionDetail                              ← 1 RTT
  └─ for await getRunReplay × N               ← N RTT（N = 目标 turn 的待补 run 数）
       └─ askUser.pending                     ← 1 RTT
            └─ desktopControl.pending         ← 1 RTT
                 └─ planApproval.pending      ← 1 RTT
                      └─ setCurrentConversation(restored)
```

实测（模拟真实 RTT）：

| 场景 | RTT=120ms | RTT=250ms |
|---|---|---|
| 已完成会话（1 个待补 run） | 600ms | 1250ms |
| 含 HITL（3 个 run） | 840ms | 1750ms |
| 长会话 + 多续跑（6 个 run） | 1200ms | 2500ms |

**这段时间界面完全冻结**——`setCurrentConversation` 在链路的最后一行。

三个 HITL pending 是三个独立业务域各自演化出的接口，互不知道对方存在，前端只能挨个问。而它们在语义上属于同一件事：「把这个会话恢复需要的一切给我」。

---

## 2. 方案

### 2.1 后端：新增聚合接口（方案 A）

```
GET /api/agent/conversation/sessions/{sessionId}/bootstrap
```

一次返回：

```json
{
  "detail":         { ...原 sessions/{id} 的 ConversationHistoryPageRespVO },
  "files":          [ ...原 sessions/{id}/files ],
  "askUser":        [ ...原 ask-user/pending ],
  "desktopControl": [ ...原 desktop-control/pending ],
  "planApproval":   [ ...原 plan-approval/pending ]
}
```

**鉴权**：`detail` 与 `files` 现有代码已经调 `ensureExistingSessionAccessible`，三个 pending **没有**鉴权。聚合入口统一在校验之后才查三个 pending，顺带补上这个缺口。

**边界**：聚合只做「顺序调用 + 打包」，不搬移、不改写三个业务域的 `listPending` 逻辑。三个 HITL 域的应用服务仍归各自域所有。

### 2.2 前端：run 回放串行改并行

`ui/src/pages/Home/sessionBootstrap.ts:134`：

```ts
// 现在：for await
for (const requestId of collectPendingReplayIds(target.chats)) {
  if (runningRequestIds.has(requestId)) continue;
  const replay = await loadReplay(requestId);
  next = mergeRunReplayIntoConversation(next, replay);
}
```

改为全部并行拉取、按原顺序合并：

```ts
const ids = collectPendingReplayIds(target.chats)
  .filter((requestId) => !runningRequestIds.has(requestId));
const replays = await Promise.all(ids.map((requestId) => loadReplay(requestId)));
// 合并仍按 ids 顺序，结果确定性与串行版一致
ids.forEach((requestId, index) => {
  try {
    next = mergeRunReplayIntoConversation(next, replays[index]);
  } catch (error) {
    onReplayError?.(requestId, error);
  }
});
```

**注意**：`loadRunReplay` 已有 in-flight 去重（`runReplayRequestsRef`，`Home/index.tsx:280`），并行不会重复请求；`catch` 语义逐项保留，单个 run 失败不阻塞其它 run。

### 2.3 前端：切到 bootstrap 接口

`services/agentConversation.ts` 新增 `getSessionBootstrap`；`Home/index.tsx` 的 `handleSelectRecentSession` 改为单次调用，删掉 `restoreHitlForSession` 的三个 pending 请求。

---

## 3. 不在本次范围

| 项 | 原因 |
|---|---|
| 乐观切换（先切壳后补数据） | 涉及中间态语义，需产品决策，单独一轮 |
| 首屏限流（`snapshotTailWindowRows` 式分页） | 需评估 `loadMoreHistory` 现有分页语义是否匹配 |
| HTTP/2 | 已确认 `application-*.yml` 未启用，但省的是握手不是服务端处理，收益有限 |
| 长连接订阅 | 多实例部署下需 WS 粘性或 Redis 广播层，成本远超收益 |

---

## 4. 实施步骤

### Step 1 — 后端聚合服务 + 接口

**verify:** `mvn -pl Cute-agent-trigger -am compile -DskipTests` 通过；新接口返回结构与 5 个原接口等价。

新增 `Cute-agent-case/.../application/agent/query/ConversationSessionBootstrapApplicationService.java`：

- 依赖 `ConversationHistoryReplayService`、`ExecutionLedgerQueryService`、三个 HITL 的 `*ApplicationService`
- 方法 `queryBootstrap(String sessionId)` 返回聚合模型
- **先由调用方完成鉴权**（见 Step 2），本服务不做鉴权，保持与 `ConversationHistoryReplayService` 一致的分层

新增 `Cute-agent-trigger/.../http/agent/vo/ConversationSessionBootstrapRespVO.java`：

- `detail: ConversationHistoryPageRespVO`
- `files: List<ArtifactReferenceRespVO>`
- `askUser: List<Map<String, Object>>`
- `desktopControl: List<Map<String, Object>>`
- `planApproval: List<Map<String, Object>>`

`AgentConversationHistoryController` 新增 `@GetMapping("/sessions/{sessionId}/bootstrap")`：

- 先 `ensureExistingSessionAccessible(UserRequestContext.requireUserId(), sessionId)`
- 再调聚合服务，复用现有 `toPageRespVO` / `toArtifactReferenceRespVO` 私有方法做 VO 转换

### Step 2 — 前端 service + 类型

**verify:** `pnpm --dir ui exec tsc --noEmit` 通过。

`ui/src/services/agentConversation.ts`：

```ts
getSessionBootstrap: (sessionId: string, params?: ConversationHistoryQuery) =>
  api.get<ConversationSessionBootstrap>(...)
```

新增对应 TS 类型（detail / files / askUser / desktopControl / planApproval）。

### Step 3 — 前端接线

**verify:** `pnpm --dir ui test` 与改动前基线一致（已知 2 个基线失败不受影响）。

`ui/src/pages/Home/index.tsx` 的 `handleSelectRecentSession`：

- 改为调 `getSessionBootstrap`
- 删除 `restoreHitlForSession` 调用链（`utils/hitlRestore.ts` 的 3 个 pending 请求）
- `restoreHitlForSession` 本身**不删**——首屏 bootstrap 仍在用（`Home/index.tsx:503`）。等 bootstrap 接口覆盖首屏后再清理

`ui/src/pages/Home/sessionBootstrap.ts`：

- `hydrateSessionWithRunningReplay` 的 `for await` 改并行（见 2.2）

---

## 5. 验收标准

| 项 | 标准 |
|---|---|
| 请求数 | 切换会话从 5+N 个串行 RTT 降为 **1 + N/并发**（N 个 replay 并行） |
| 界面响应 | RTT=120ms 场景下，切换可见延迟从 600–1200ms 降至 **~120ms**（乐观切换前的上界） |
| 行为等价 | `bootstrap` 返回的 detail/files/三个 pending 与 5 个原接口**逐字段一致** |
| 鉴权不回归 | `bootstrap` 对无权限 sessionId 的拒绝行为与 `sessions/{id}` 一致 |
| 测试 | `pnpm --dir ui test`、`mvn -pl Cute-agent-trigger -am compile` 均通过 |

---

## 6. 风险

| 风险 | 缓解 |
|---|---|
| 聚合接口把三个 HITL 域的失败传染给详情 | 三个 pending 各自 try/catch，失败返回空列表并打 warn，不让整个 bootstrap 失败 |
| payload 变大导致单请求变慢 | 三个 pending 在无 HITL 时是空数组，增量可忽略；有 HITL 时也比 5 个响应小 |
| `restoreHitlForSession` 半退役状态引起困惑 | 计划里已说明保留原因；首屏切完后再单独一轮清理 |
