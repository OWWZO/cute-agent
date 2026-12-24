# 开发计划书：QQ 会话并入主对话（Web 继续 + 实时观看）

**状态**：已评审，待实施
**日期**：2026-11-02
**关联**：[spec.md](./spec.md)、[plan.md](./plan.md)、[tasks.md](./tasks.md)
**范围**：`Cute-agent-domain` / `Cute-agent-case` / `Cute-agent-trigger` / `Cute-agent-app` / `ui`

## Summary

把 QQ 机器人从「独立会话来源」降级为「一种消息出入口」：

- QQ 会话进入主会话列表，和普通会话混排，带 QQ 标记；
- 点开即普通对话界面，完整执行轨迹（回放）可用；
- QQ 侧正在跑时，Web 打开会话能在 2–3 秒内进入实时跟随；
- owner 可以直接在 Web 继续对话：run 进行中发送走既有 **inject** 语义（指导补充），run 结束后发送走新一轮；
- Web 发起的轮次和回复**不回推 QQ**；
- 机器人管理页不再维护独立的会话列表。

不新增数据库表/列；复用现有 SSE、投影、账本回放和 inject 队列。

## 1. 现状与根因

| 环节 | 现状 | 结果 |
|---|---|---|
| 会话归属 | `ChannelInboundDispatchService.dispatch` 把 `ChannelIdentity.userId`（`ch_<bindingId>_<hash>`）绑定到 `UserRequestContext`，会话行 `user_id` 是访客身份 | 会话不属于 owner 的 Web 账号 |
| Web 列表 | `GET /api/agent/conversation/sessions` 只查 `user_id = 当前登录用户`（`queryRecentSessionsByUserId` / `...After`） | QQ 会话永远不出现 |
| 机器人页 | `ChannelOwnerQueryService` 只返回标题/轮数/时间 | 看不到执行轨迹，形成两套列表 |
| 授权 | `ensureExistingSessionAccessible` 已放行 binding owner（只读） | 读没问题，写被刻意拒绝 |
| 实时 | SSE 按 sessionId 索引；投影支持多下游；inject 链路完整 | 能力都在，只是 Web 不知道 QQ run 的存在 |

结论：不是能力缺失，是**列表口径**和**交互身份**没打通。

## 2. 目标（可验证）

- **G1**：QQ 会话出现在左侧「任务」列表，显示 QQ 徽标、私聊/群聊和匿名访客短码。
- **G2**：点开 QQ 会话，显示完整历史与执行轨迹（思考、工具调用、产物）。
- **G3**：QQ 侧正在执行时打开该会话，2–3 秒内自动进入实时跟随，后续步骤实时可见。
- **G4**：run 进行中在 Web 发送，输入不报错，消息作为指导注入当前 run，最终答复体现指导。
- **G5**：run 结束后在 Web 发送，正常开新一轮，回复只在 Web 呈现。
- **G6**：同一会话的并发语义不变：一轮未结束时不会并行起第二轮。
- **G7**：机器人管理页不再有独立会话列表。

## 3. 已确认决策

| # | 决策 | 说明 |
|---|---|---|
| D1 | 实时跟随**仅当前打开的会话** | 不做未读、桌面通知、侧栏实时排序 |
| D2 | 实时发现用**轮询 2–3 秒** | 复用现有续绑/SSE，首帧延迟 ≤ 一个轮询周期 |
| D3 | 注入内容**不渲染成时间线气泡** | 只 toast「已作为指导发送」，与现有 Web 行为一致 |
| D4 | 列表**混排 + QQ 徽标 + 私聊/群聊** | 不再单独分组 |
| D5 | 访客只显示**匿名短码**（`访客 a1b2`） | 不展示昵称、openid、完整内部 userId |
| D6 | QQ 会话**禁止「设为精品」** | 精品区是公开内容，访客对话不能默认发布 |
| D7 | Web 补充的轮次**不标记来源** | 不新增 run source 字段，就是同一段对话 |
| D8 | **删除**机器人管理页的会话列表 | 统一从主列表进入 |
| D9 | QQ 侧 HITL **本次不处理** | 合入后 owner 至少能在 Web 看到并回答待办 |
| D10 | **允许**在 Web 停止 QQ 正在跑的 run | 失控工具调用需要能立即掐断 |

## 4. 非目标

- 不把 Web 的消息或回复推送到 QQ。
- 不为渠道 run 做工具白名单（D9）。
- 不做未读/通知/侧栏实时刷新。
- 不做会话来源字段、不做审计视图。
- 不引入多实例：SSE 与 inject 队列仍是进程内。
- 不改 `AgentStreamProjection`、`AgentSessionStreamHub`、`AgentDispatchService` 的核心语义。

## 5. 关键事实与约束

1. **模块边界**：`trigger` 不能直接依赖 `infrastructure`；`trigger` 目前通过 case 的传递依赖使用 domain 类型（既有代码即如此）。渠道会话键工具在 `domain.agent.channel.policy.ChannelSessionKey`。
2. **数据**：`ai_agent_dialogue_session.binding_id` 与 `idx_dialogue_session_binding` 已存在（`db/migrations/20261026_channel_qq.sql`），本次不需要迁移。
3. **开关**：`cute.channel.enabled` 默认已改为 `true`；关闭时渠道 Bean 与 Mapper 全部不注册，本次改动不影响关闭态。
4. **inject 语义**：`POST /api/agent/run/inject` 把消息放进 `ActiveRun.pendingInjects`，`BaseAgent` 在步进边界 drain 成 `<system-reminder>` 的 user 消息；只影响当前 run，不产生新 run。turn 已关闭时返回 `mode=new_run`。
5. **并发拒绝**：`AgentConcurrentRunException` 的 HTTP 409 响应体已带 `activeRequestId` / `activeSessionId`（`AiAgentController`），前端目前丢弃了 `data`。
6. **HITL 现状**：`AskUserQuestionTool` / `RequestDesktopControlTool` 无条件注册给主 Agent 工具集，没有按渠道过滤；QQ run 可能停在提问上（遗留风险，见 §10）。
7. **访客身份格式**：`ch_{bindingId}_{sha256(openid) 前 16 位}`（`ChannelUserId`）。
8. **会话键格式**：`qq_c2c_...` / `qq_group_...` / `qq_guild_...` / `qq_dm_...`（`ChannelSessionKey`）。

## 6. 技术方案

### 6.1 权限与执行身份

**目标**：owner 能以 visitor 的身份继续这段对话，但记忆不串。

修改 `Cute-agent-case/.../authorization/ConversationSessionAuthorizationService.java`：

1. 交互路径 `ensureSessionAccessible(userId, sessionId, queryText, allowBindWhenMissing)`：
   当前在 `!StringUtils.equals(existing.getUserId(), userId)` 时直接抛 `SessionOwnershipDeniedException`，注释明确写着「交互路径刻意不放行 owner」。
   改为：`if (isChannelOwner(existing, userId)) return existing;` 再抛异常。
2. `ensureInteractiveSessionAccessible(userId, sessionId)` 同样放行 owner。
3. 新增：

```java
/**
 * 代聊时的执行身份：owner 继续渠道会话时，run 必须用会话原本的 userId 执行，
 * 否则长期记忆会串到 owner 名下。
 */
public String resolveRunUserId(String currentUserId, DialogueSession session) {
    if (session == null || session.getBindingId() == null) {
        return currentUserId;
    }
    if (StringUtils.equals(session.getUserId(), currentUserId)) {
        return currentUserId;
    }
    return isChannelOwner(session, currentUserId) ? session.getUserId() : currentUserId;
}
```

4. 更新第 174–178 行的注释，记录「owner 只读」决策已反转（原因：owner 本来就能看到全部内容，且这是自己的 bot）。

修改 `Cute-agent-case/.../query/GptQueryApplicationService.java`：

- `submitAgentQuery`：`ensureSessionAccessible(...)` 返回 `DialogueSession`；用 `resolveRunUserId` 得到 `runUserId`，覆盖 `agentRequest.setUserId(runUserId)`，并把 `runUserId` 传给 `activeAgentRunRegistry.begin(...)` 和 `scheduleDispatch(...)`。
- `submitSessionQuery`：同样在鉴权后解析 `runUserId`。
- 注意：`toExecutionCommand(params, currentUserId)` 先带的是 owner id，必须在鉴权之后覆盖。

**副作用（预期）**：owner 在 Web 的轮次写入访客的 working memory / LTM；owner 自己的 LTM 不参与。这符合「同一段对话、不同入口」。

### 6.2 会话列表合并

修改 `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml`：

```sql
-- queryRecentSessionsByUserId 与 queryRecentSessionsByUserIdAfter 的 WHERE 都改为：
WHERE deleted = 0
  AND (
    user_id = #{userId}
    OR binding_id IN (
      SELECT id FROM ai_agent_channel_binding
      WHERE owner_user_id = #{userId} AND deleted = 0
    )
  )
  AND session_kind = 'conversation'
```

- 游标条件（`last_active_at` / `id`）保持不变。
- `resultMap` 增加 `<result column="binding_id" property="bindingId"/>`；`DialogueSessionView` 增加 `private Long bindingId;`。
- `queryRecentSessions(userId, limit)` 同步口径（一致性），生产目前只有分页版本在用。

性能：

- 现有索引 `idx_dialogue_session_user_active(user_id, deleted, last_active_at DESC)` 与 `idx_dialogue_session_binding(binding_id, deleted, last_active_at DESC)`；
- 先跑 `EXPLAIN` 验证；若 OR 导致全表扫描/大量 filesort，降级为**两条查询归并**：按同一游标谓词各取 `limit + 1`，在 Java 里按 `(last_active_at, id)` 归并截断。两条 SQL 都能走各自索引。

### 6.3 会话 VO 扩展

修改 `Cute-agent-trigger/.../agent/vo/ConversationSessionRespVO.java`，新增：

| 字段 | 类型 | 说明 |
|---|---|---|
| `bindingId` | `Long` | 非空 = 来自渠道 |
| `channelChatType` | `String` | `"C2C"` / `"GROUP"`，非渠道为 null |
| `visitorLabel` | `String` | 匿名短码，如 `访客 a1b2`，非渠道为 null |

派生规则：

- `channelChatType`：在 `ChannelSessionKey` 增加 `chatTypeOf(String sessionId)`；前缀 `qq_c2c_` → C2C，`qq_group_` → GROUP，其余 qq 前缀按对应枚举返回，null 安全。
- `visitorLabel`：`userId` 最后一段（hash）取前 4 位，拼 `访客 `。**不返回原始 userId / openid / 昵称**。短码只做视觉区分，允许极小概率碰撞。

`toSessionRespVO` 同步映射。

### 6.4 状态接口与实时跟随

**后端**：新增

```
GET /api/agent/conversation/sessions/{sessionId}/status
→ { status: "RUNNING" | "SUCCESS" | ..., latestRequestId: "...", bindingId: 12 }
```

- 鉴权：`ensureExistingSessionAccessible(currentUserId, sessionId)`（owner 已放行）。
- 实现：`executionLedgerReadRepository.querySessionEntity(sessionId)` 单行查询，状态标签复用 `resolveStatusLabel`。
- 目的：让 Web 低成本发现「QQ 那边新起了一轮」，并拿到 `activeRequestId`。

**前端**：新增 `ui/src/pages/Home/useChannelSessionWatcher.ts`

- 入参：`{ sessionId, bindingId, onRunDetected(requestId) }`。
- 每 **2500ms** 轮询 status；仅当 `document.visibilityState === "visible"`；隐藏时暂停，恢复可见立即查一次。
- 去重：记录 `lastRunningRequestId`；同一 requestId 不重复回调；状态非 RUNNING 时清空，允许下一轮触发。
- `bindingId == null` 时不轮询（普通会话维持现状）。首次可从 status 响应补齐 `bindingId`。

**Home 接入**：

1. 从 `handleSelectRecentSession` 中抽出 bootstrap 合并逻辑（`applySessionBootstrap(sessionId, bootstrap, { resetInput })`），原路径行为不变。
2. 新增 `refreshActiveSessionForExternalRun()`：对当前会话重新拉 bootstrap 并合并，**不显示切换骨架、不重置输入框**。
3. 回调链：watcher 发现新 `requestId` → `refreshActiveSessionForExternalRun()` → 会话里出现 RUNNING 的 chat 壳 → `useConversationStream` 现有的 `runningFollowKey` effect 自动调用 `followActiveRun(requestId)` → `authorizeAndAttach`（owner 已放行）→ SSE 实时帧。
4. 若刷新时 run 已结束，则只展示最终状态，不进入跟随。

这样不需要改 `AgentSessionStreamHub`，也不需要新的长连接。

### 6.5 注入与并发回退

**后端**：`AgentRunController` 的 `/inject` 与 `/stop` 增加归属校验。

```java
String userId = UserRequestContext.requireUserId();
conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, req.getSessionId());
```

- 两个接口都要求 `sessionId` 非空（前端一直会带；直接调 service 的测试不受影响）。
- 目的：放开 owner 写入后，必须阻止「知道 requestId 就能往别人会话注入/停止」。
- 校验放在 controller 而不是 `AgentRunInjectApplicationService`，原因：该 service 现有单测用单参构造，且校验属于入口关注点；避免无意义地改 constructor 和测试。

**前端**：

1. `AgentQuerySubmitError` 增加 `activeRequestId` / `activeSessionId`，从 409 响应的 `data` 解析。
2. 提交错误分支（`useConversationStream.ts`，约 2416 / 3264 行两处）：
   - `concurrent === true` 且 `activeRequestId` 存在且 `activeSessionId` 与当前会话一致时，先调用 `agentRunApi.inject({ sessionId, requestId: activeRequestId, text })`；
   - 成功 → `toast.success("已作为指导发送")`，不提示并发错误；
   - 返回 `new_run` → 有界重试一次正常提交；
   - 其他失败 → 维持现有 `CONCURRENT_RUN_HINT`。
3. 该回退对**所有会话**生效（普通 Web 会话也能因此少一次并发报错），不是渠道专用。

**行为矩阵**：

| 时机 | 判定 | 结果 |
|---|---|---|
| run 可见且父循环仍 live | 前端本地判断 | `injectActiveRun` → 指导 |
| 轮询还没追上（409） | 服务端 `activeRequestId` | 自动 inject → 指导 |
| turn 已关闭 | inject 返回 `new_run` | 正常新一轮 |
| run 正在停止 | inject 拒绝 | 提示并发冲突 |
| 非 owner / 非本人 | 归属校验失败 | 403 |

### 6.6 展示与清理

1. **侧栏**（`ConversationSidebar.tsx`）：
   - `bindingId` 非空时，在标题前/后显示 `QQ · 私聊` 或 `QQ · 群聊` 小徽标；
   - 第二行（或 title 旁）显示 `visitorLabel`；
   - `ConversationSessionItem` 类型增加 `bindingId` / `channelChatType` / `visitorLabel`。
2. **设为精品**：`canFeatureConversationSession` 增加 `&& !session.bindingId`；菜单项禁用并给 title 说明「QQ 会话不能设为精品」。
3. **机器人管理页**（`ChannelAdmin/index.tsx`）：删除「查看会话」整块（展开按钮、列表、加载态、相关 state/handler）。
4. **后端清理（可选，独立提交）**：`GET /api/channel/binding/{bindingId}/sessions`、`ChannelOwnerQueryService`、`ChannelAutoConfiguration` 中的 Bean、`ui/src/services/channel.ts` 的 `sessions()`。删除前确认无其他调用方（当前仅此页面使用）。

### 6.7 安全影响

- **决策反转留痕**：owner 从只读变为可写。前提：owner 能看到全部内容，且这是其绑定的 bot。非 owner 仍无法访问。
- **执行身份隔离**：run 以会话原身份执行，不把 owner 的 LTM 带入访客会话。
- **注入/停止鉴权**：补上归属校验，防止请求 ID 泄漏后的越权。
- **身份不落地到前端**：只给匿名短码，不返回 openid、昵称、完整 userId。
- **精品区隔离**：QQ 会话禁止发布。

## 7. 改动清单

### 后端

| 模块 | 文件 | 改动 |
|---|---|---|
| case | `authorization/ConversationSessionAuthorizationService.java` | owner 可写；`resolveRunUserId`；注释更新 |
| case | `query/GptQueryApplicationService.java` | 两个提交入口使用 `runUserId` |
| domain | `ledger/model/DialogueSessionView.java` | 增加 `bindingId` |
| domain | `channel/policy/ChannelSessionKey.java` | 增加 `chatTypeOf(sessionId)` |
| app | `mybatis/mapper/dialogue_session_ledger_mapper.xml` | 列表查询 OR 绑定；resultMap 映射 `binding_id` |
| trigger | `agent/vo/ConversationSessionRespVO.java` | `bindingId` / `channelChatType` / `visitorLabel` |
| trigger | `agent/AgentConversationHistoryController.java` | VO 映射；新增 `/status` |
| trigger | `agent/AgentRunController.java` | inject / stop 归属校验 |
| app | `AgentRunInjectDegradeTest` | 不改（校验在 controller） |
| 测试 | 新增/修改单测 | 授权、runUserId、列表口径、chatType、status、inject 鉴权 |

### 前端

| 文件 | 改动 |
|---|---|
| `services/agentConversation.ts` | 会话类型字段；`getSessionStatus` |
| `services/agentRun.ts` | `AgentQuerySubmitError` 带 `activeRequestId` / `activeSessionId` |
| `pages/Home/useChannelSessionWatcher.ts`（新增） | 轮询与去重 |
| `pages/Home/index.tsx` | 抽出 bootstrap 合并；接入 watcher；刷新当前会话 |
| `pages/Home/ConversationSidebar.tsx` | QQ 徽标、访客短码、精品禁用 |
| `components/ChatView/useConversationStream.ts` | 409 → inject 回退 |
| `pages/ChannelAdmin/index.tsx` | 删除会话列表块 |
| `services/channel.ts` | 可选：删除 `sessions()` |

## 8. 实施步骤

| 阶段 | 内容 | 验证 |
|---|---|---|
| **M0** | 授权与执行身份（6.1） | 单测：owner 可交互、陌生人拒绝、普通会话不变；手工：Web 发送能起 run |
| **M1** | 列表合并 + VO 字段（6.2 / 6.3） | SQL 单测/集成：owner 列表含绑定会话、游标不重不漏；`EXPLAIN` 通过 |
| **M2** | status 接口（6.4 后端） | 单测：owner/本人可查，陌生人拒绝；返回字段正确 |
| **M3** | 前端展示与清理（6.6） | `pnpm exec tsc -b`；侧栏可见徽标/短码；精品项禁用；机器人页无列表 |
| **M4** | 实时跟随（6.4 前端） | 手工：QQ 发消息，Web 已打开会话 3 秒内开始实时输出 |
| **M5** | 注入回退与鉴权（6.5） | 单测/手工：409 自动 inject；`new_run` 回退；非 owner 403 |
| **M6** | 回归与验收 | 全量测试 + G1–G7 手工验收 |

依赖顺序：M0 → M1/M2 可并行 → M3 → M4 → M5 → M6。

## 9. 测试计划

**单元**

- `ConversationSessionAuthorizationService`：owner 放行（读/写）；非 owner 拒绝；`bindingId=null` 行为不变。
- `resolveRunUserId`：owner 代聊返回会话 userId；本人返回本人；无绑定返回本人。
- Mapper：`queryRecentSessionsByUserId` 结果含 owner 绑定会话；与本人会话混排；游标翻页边界。
- `ChannelSessionKey.chatTypeOf`：四种前缀 + 非渠道 null。
- 状态接口：鉴权与字段。
- `AgentRunController`：inject/stop 缺 `sessionId` 或非 owner → 403。

**集成（本地，需 MySQL + 已迁移）**

1. QQ 发消息 → Web 列表出现会话（徽标/短码）→ 点开看到完整回放。
2. QQ 正在跑 → Web 打开 → 3 秒内实时跟随。
3. 跑的过程中 Web 发送 → toast「已作为指导发送」→ 后续步骤采纳 → QQ 收到受指导后的最终答复。
4. 轮询未追上时发送 → 409 自动转为 inject。
5. run 结束后 Web 发送 → 新一轮，QQ 侧无新消息。
6. Web 停止 QQ run → run 终止，QQ 无回复；会话可继续。
7. 非 owner 用户对同一 requestId 调 inject/stop → 403。
8. QQ 会话「设为精品」不可用。

**回归**

- 普通用户的会话列表与行为不变（无绑定 → 子查询为空）。
- 子 Agent 会话仍不进侧栏。
- `cute.channel.enabled=false` 时启动正常、接口 404、无渠道 Bean。
- 机器人绑定/扫码/解绑流程不受影响。
- 现有 inject 单测（`AgentRunInjectDegradeTest`）保持通过。

**验收清单**

- [ ] G1–G7 全部通过。
- [ ] 普通会话列表 P95 延迟无明显变化（对比改动前后）。
- [ ] 360 秒长跑：QQ 连续多轮，Web 跟随/注入/停止均正常。

## 10. 风险与遗留

| 风险 | 影响 | 处理 |
|---|---|---|
| 列表 OR 查询走全表 | 列表变慢 | M1 先 EXPLAIN；不行改双查询归并 |
| 轮询开销 | 每个打开的渠道会话 2.5s 一次单行查询 | 仅渠道会话、仅可见标签页；量大再加常驻 SSE |
| 首帧延迟 | 最多 2.5s 才进入实时 | 可接受；后续可换 SSE watch 模式 |
| QQ 侧 HITL | run 可能停在提问上，访客无回复 | 本次不做；合入后 owner 可在 Web 看到并回答，后续补渠道工具白名单 |
| Web 补充的轮次不标记来源 | 长时间线里分不清谁说的 | 已确认接受；需要时再加 run source |
| 注入不渲染气泡 | 用户可能忘记发过指导 | 已有 toast；必要时后续加时间线卡片 |
| 多标签同时操作 | 两个标签都可能注入/停止 | 服务端单 run + 幂等队列，结果安全 |

## 11. 回滚

- 无数据迁移，全部是代码/查询口径改动。
- 回滚顺序：前端回退 → 后端回退。后端回退只需撤销：
  1. `ConversationSessionAuthorizationService` 的 owner 写分支；
  2. `GptQueryApplicationService` 的 `runUserId`；
  3. mapper 的 OR 子句与 VO 字段；
  4. `/status` 接口与 controller 鉴权。
- 关闭 `CUTE_CHANNEL_ENABLED=false` 可立即止血（渠道 Bean/接口全部不注册），但已生成的 QQ 会话数据保留。

## 12. 开放问题

无。D1–D10 已确认；实施中若发现新的分支，先记录在本文件再动代码。

## 13. 实施记录（2026-11-02）

**已完成**：M0–M5 的代码与自动化测试；M6 的自动化回归。手工 QQ 联调需真实凭证，尚未执行。

| 阶段 | 落地 |
|---|---|
| M0 | `canAccessInteractive` 放行 owner；`resolveRunUserId` 让代聊 run 以访客身份执行 |
| M1 | mapper 两条列表 SQL 改为「本人 OR owner 绑定」；`DialogueSessionView` / VO 增加 `bindingId` / `channelChatType` / `visitorLabel` |
| M2 | `GET /api/agent/conversation/sessions/{sessionId}/status` |
| M3 | 侧栏 QQ 徽标 + 访客短码；精品项禁用；机器人页删除会话列表及前端无用 service/hook 字段 |
| M4 | `useChannelSessionWatcher`（2.5s 轮询、可见性暂停、requestId 去重）；Home 合并式刷新，不重置输入 |
| M5 | inject / stop 归属校验；409 + `activeRequestId` 自动注入，`new_run` 有界重试一次 |

**EXPLAIN 实测**（本地 MySQL 8，`ai_agent_dialogue_session` 1363 行）：

- 主查询：`type=range`，走 `idx_dialogue_session_active(deleted,last_active_at,id)`，`Using index condition; Using where`，无 filesort、无临时表；
- 子查询：`type=ref`，走 `uk_channel_binding_owner`，1 行。
- 结论：保持单条 OR 查询，不降级为双查询归并。数据量级继续增长后，若 `deleted=0` 的扫描范围成为瓶颈，再切换两查询归并。

**与计划的差异**：

1. `AgentRunController` 沿用该 controller 现有的 `Response<Map>` 风格：鉴权失败返回业务码 `0004 FORBIDDEN`（HTTP 200），而不是 HTTP 403。前端拦截器同样按错误处理。
2. 409→inject 回退只接**普通发送**路径；HITL resume 的提交是结构化答案，没有可注入文本，保持原并发错误处理。
3. `status` 接口复用 `executionLedgerQueryService.querySession(...)`，没有直接依赖 repository。

**自动化验证**：

- 后端：domain 613、app 相关单测（授权、run 身份、列表 VO、status、inject/stop 鉴权、子会话提交）全部通过；Spring 上下文 `ApiTest` 启动通过。
- 前端：`tsc -b` 通过；vitest 全量 1655 通过，2 个失败来自工作区里与本需求无关的既有改动（GeneralInput / WorkspaceMRag）。
- 全量 app 测试中的失败均为环境依赖（OpenAI key、dev profile、DB 注入、一个测试文件包名损坏），与本次改动无关。
