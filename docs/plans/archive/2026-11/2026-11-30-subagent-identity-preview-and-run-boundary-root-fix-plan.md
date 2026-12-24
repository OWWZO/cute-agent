---
title: 子 Agent 身份、预览与 Run 边界根治计划（第二阶段）
type: plan
status: active
owner: wwz
created: 2026-11-30
last_reviewed: 2026-11-30
scope: ui + case + domain + app + docs
---

# 子 Agent 身份、预览与 Run 边界根治计划（第二阶段）

> 2026-12-22 王确认免验收，直接归档。

日期：2026-11-30  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：已确认，实施中
关联前序计划：

- `docs/plans/active/2026-11-28-subagent-preview-child-session-identity-contract-plan.md`
- `docs/plans/active/2026-11-28-unified-session-preview-render-and-switch-plan.md`
- `docs/plans/active/2026-11-30-workspace-file-realtime-tree-sync-plan.md`

本计划聚焦“子 Agent 身份、右侧预览、子会话轨迹、Run 边界、终态表现”这一条链路。
文件实时同步、新会话首请求、文件预览 catalog 竞态是另外两条链路，不在本计划内，
但它们共享同一个设计原则：**界面只消费一份可追溯的事实，不在入口层各自猜。**

---

## 1. 背景与问题

### 1.1 用户可见现象

1. 从右侧子 Agent 预览面板里，再点它派发出的孙 Agent 卡，进入新的 Agent tab，
   显示“历史身份缺失”。
2. 同一个子会话从左侧会话树点进去，能看到用户提示词和最终回答，但中间执行轨迹为空；
   展开后也没有工具卡。
3. 子 Agent 结果回传/续跑时，结果被塞进上一轮的执行轨迹，上一轮最终回复被替换，
   看起来像只有一轮 Run。
4. 会话执行轨迹里的助手正文重复渲染。
5. 子 Agent 已经结束，右侧面板计时仍在走。
6. 已完成的工具组仍然有从左到右的扫光；已完成的单个工具卡也可能仍然是运行态。

### 1.2 当前实现状态

工作区里已经落地了三步：

- **P0**：`ai_agent_tool_invocation` 增加 `child_session_id / child_request_id`，
  派发开始时由 `SubAgentRunner.bindParentChildIdentity` 写父卡；
- **P1**：移除 `renderAgentTab` 里“主会话扫不到父卡就判历史身份缺失”的提前短路；
- **P2**：`AgentDetailPanel` 改为订阅子会话当前 run，不再把订阅钉死在派发时的
  `childRequestId`。

但截至 2026-11-30 本机账本核对：

- `tool_name='Agent'` 的 890 条记录，`child_session_id` **全部为空**；
- 其中嵌套派发 153 条，也全部为空；
- 最新一条 Agent 调用发生在 `2026-11-30 14:04`；
- 子会话账本里确实有轨迹：`sub_26a99e4a...` 有 123 条 timeline item，
  其他子会话也有 33~194 条；
- `kind='SUBAGENT'` 的 timeline item 只有 36 条，全部是 2026-11-16 的旧数据，
  近期 `subagent_start / subagent_end` 没有落成 canonical timeline item。

这说明两件事：

1. **P0 的 SQL 只是加列，当前运行的后端进程还没有写这两列**，必须重启并用新派发验证。
2. 即使 P0 生效，仍有若干边界情况会继续产生“身份缺失”或“轨迹为空”，
   因为身份读取、空态判断、Run 分组仍然分散在多个入口。

### 1.3 真实数据证据

本机只读核对结果（不记录密码）：

```sql
-- 全部 Agent 派发
SELECT COUNT(*) AS agent_calls,
       SUM(child_session_id IS NULL) AS missing_child,
       SUM(parent_tool_call_id IS NOT NULL) AS nested_calls,
       SUM(parent_tool_call_id IS NOT NULL AND child_session_id IS NULL) AS nested_missing
FROM ai_agent_tool_invocation
WHERE tool_name = 'Agent';
```

结果：`890 / 890 / 153 / 153`。

```sql
-- 被并发上限拒绝的嵌套派发
SELECT id, tool_call_id, status, error_msg,
       child_session_id, child_request_id,
       tool_result LIKE '%childSessionId%' AS has_child_in_result
FROM ai_agent_tool_invocation
WHERE tool_name = 'Agent'
  AND parent_tool_call_id IS NOT NULL
ORDER BY id DESC
LIMIT 10;
```

结果里存在 `27083`、`27084` 两条嵌套派发：

- `status=2`；
- 错误是“同时运行的子 Agent 已超过 8”；
- `tool_result` 里没有 `childSessionId`；
- 这两次派发**根本没有创建子会话**。

这不是“历史身份丢失”，而是“本次派发没有子会话”。当前 UI 却把它们统一显示成
“历史身份缺失”，这是状态语义错误。

---

## 2. 根因模型

### 2.1 不是渲染器分叉，是身份事实有四本账

叶子渲染是公用的：

- `Dialogue`
- `useSessionTimelineView`
- `useSessionTimeline`
- `applyTimelineSourcesToChat`
- 工具卡、时间线、结论区

真正分叉的是**宿主层的身份来源和空态门禁**：

| 事实 | 存储位置 | 产生时机 | 主要读取方 |
|---|---|---|---|
| 结构化派发关系 | `ai_agent_tool_invocation.child_session_id / child_request_id` | 派发开始时（新代码） | 历史回放投影 |
| 父流摘要 | `subagent_start / subagent_end` SSE | 运行中，当前不落 canonical timeline | 主会话实时链路 |
| 子会话轨迹 | 子 run 的 LLM / tool / artifact / timeline | 子 run 运行和结束后 | 左侧会话树、子面板 |
| 打开快照 | `WorkspaceAgentTab.previewIdentity / fallbackTool` | 点击那一刻 | `renderAgentTab` |

四个入口拿的不是同一本账：

- 主会话拿“主会话实时账”；
- 左侧会话树拿“子会话轨迹账”；
- 右侧 Agent tab 拿“主会话账 + 打开快照”；
- 子面板下钻时，卡在子会话账里，但 tab 仍去主会话账里找。

### 2.2 为什么从子面板点孙 Agent 会失败

`ui/src/components/ChatView/index.tsx` 的 `renderAgentTab` 只扫
`conversation.chatList`，也就是当前主会话。

从子面板点孙 Agent 时：

1. 孙 Agent 的派发卡存在于**子会话时间线**；
2. 主会话 `chatList` 里没有这张卡；
3. `renderAgentTab` 找不到 `source`，退到 `tab.fallbackTool / tab.fallbackChat`；
4. 如果打开那一刻快照里没有 `childSessionId`，就显示“历史身份缺失”；
5. `buildAgentPreviewIdentity` 其实已经写了 `sourceSessionId`，
   但 `renderAgentTab` 从来没有用它去读对应会话的时间线。

### 2.3 为什么实时身份只有一次机会

`Cute-agent-domain/.../SubAgentRunner.java`：

- `subagent_start` 只在 `isolatedChildPrinter != null` 时发送；
- `subagent_end` 也只在隔离流可用且不是 background waiting 时发送；
- 这两个帧当前不会落成 canonical timeline item。

同时，`ToolCallEventEmitter.emit` 生成的最终 `tool_call` 事件不带
`childSessionId / childRequestId`。

因此父卡实时身份只有一个来源：`subagent_start`。一旦出现下面任一情况：

- 隔离流关闭或端口不可用；
- 前端在 start 之后才连上；
- 断线重连后只补到后续帧；
- 从历史回放打开一张运行中的卡；

父卡就没有身份，直到刷新父会话、重新走回放。

### 2.4 为什么“历史身份缺失”会误伤

`ui/src/components/Dialogue/AgentDetailPanel.tsx` 目前只有两个判断：

- 运行中且没有 `childSessionId` → “正在建立子会话…”；
- 非运行中且没有 `childSessionId` → “历史身份缺失”。

它无法区分：

1. 派发被并发配额拒绝，**没有子会话**；
2. 旧数据没有结构化列，JSON 也没有身份；
3. 身份正在路上，只是还没到；
4. 有子会话，但子会话没有可展示轨迹；
5. 身份真的丢了。

### 2.5 为什么续跑会覆盖上一轮终答

`ui/src/lib/turnGroups.ts` 的 `isContinuationRun` 有一个兜底：

```ts
return !String(chat.query || "").trim();
```

也就是“没有用户 query 就当续跑”。

但后台唤醒、SendMessage 唤醒、旧数据也可能 query 为空。后端
`ConversationHistoryReplayService.resolveRunKind` 只有在
`trigger_source === "background_task"` 时才返回 `background_wake`；
其他非空 trigger_source 都算 `user`。

一旦唤醒轮没有被正确标记：

1. 前端把它当 continuation；
2. `mergeTurnChats` 把两轮 tasks 拼在一起；
3. `conclusion` 取最后一个 run；
4. 第一轮最终回复被覆盖；
5. 两轮看起来像一轮；
6. 同一段助手正文可能同时以第一轮 task 和最后一轮 conclusion 出现，形成重复。

### 2.6 为什么完成后的工具还在闪光

`ui/src/components/Dialogue/agentProcessModel.ts`：

```ts
const active = options.loading && isTimelineToolActive(item.tool);
```

只要整个 run 还在 loading，且某个 step 仍被判定为 active，
`AgentStepTimeline` 就会给整组标题加 `thinking-shimmer`，
`ToolRow` 也会给运行态加扫光。

常见的 step 仍 active 原因：

- 最终 `tool_call` 帧丢了或晚到；
- 子 Agent 的 `subagent_end` 后，迟到 `subagent_progress` 把 phase 改回 `working`；
- 子会话流关闭时最后几条工具终态没有完整消费；
- 背景任务仍在运行，而卡片被误判为已结束。

### 2.7 为什么子会话轨迹会空

账本里其实有数据，所以优先怀疑回放投影，而不是渲染器。

`ConversationHistoryReplayService.buildTimelineItems` 会过滤：

```java
if (TimelineItemProjection.isNestedSubAgentDetail(eventData)
        && runToolCallIds.contains(parentToolCallId)) {
    continue;
}
```

`isNestedSubAgentDetail` 的判定很宽：只要有 `parentToolCallId` 或 `subAgentId`
就算嵌套明细。子会话里的工具天然都带“父会话的 parentToolCallId”；
如果某天这个 id 恰好和本 run 的某个 tool id 撞上，或者读取层级错了，
整段轨迹会被当成 nested detail 丢掉。

另外，`buildSessionTimelineChat` 的 `isolatedSession` 默认是 `true`，
对主会话预览也生效。它会剥掉指向本会话之外的父链标签；如果父卡不在当前分页，
工具卡可能被错误地提升成顶层或直接消失。

---

## 3. 目标与非目标

### 3.1 目标

1. **身份单一化**：任何 Agent 派发卡的身份只认一个元组
   `(childSessionId, childRequestId)`，不允许字段级拼接。
2. **来源感知**：右侧 Agent tab 必须能从它所属的 `sourceSessionId` 解析身份，
   不再只扫主会话。
3. **实时/回放/刷新一致**：同一张卡在实时、历史回放、刷新、重连后身份一致。
4. **空态可解释**：没有子会话、身份待建立、身份缺失、无轨迹必须分开显示。
5. **Run 边界清晰**：续跑/唤醒轮不能靠“query 为空”猜，不能覆盖上一轮终答。
6. **终态稳定**：终态后不再被迟到 progress 改回运行态，计时冻结，扫光清除。
7. **轨迹投影稳定**：子会话轨迹不全、主会话误挂子工具的情况有测试保护。
8. **可验证**：每一项都有账本 SQL、单元测试或真实 UI 场景验收。

### 3.2 非目标

- 不重做子会话存储模型。
- 不要求回填旧数据的 `child_session_id`。
- 不让“被拒绝的派发”去伪造一个空子会话。
- 不在本计划里改左侧文件树实时同步；它已有独立计划。
- 不在本计划里改新会话首请求的会话创建竞态。
- 不重写 `Dialogue` 视觉系统。
- 不为了兼容旧数据重新开放“从 observation 自由文本猜身份”的主路径。

---

## 4. 成功标准

### 4.1 账本与实时身份

- 新派发一次子 Agent 后，父卡行在子 run 启动前就有
  `child_session_id / child_request_id`；
- 运行中 `tool_result` 仍为空，但两个身份列已有值；
- 刷新父会话后，父卡仍能打开子会话；
- 子 Agent 运行中、完成、失败、取消四种终态都能保留身份。

### 4.2 右侧预览

- 从主会话点 Agent 卡，正常打开；
- 从左侧会话树点开子会话，正常；
- 从子面板继续点孙 Agent，正常；
- 三层、四层嵌套仍正常；
- 运行中短暂显示“正在建立子会话…”，身份到达后自动恢复；
- 刷新、切 tab、重连后不退回“历史身份缺失”。

### 4.3 空态语义

- 被并发上限拒绝的派发显示“本次派发未创建子会话”，不显示“历史身份缺失”；
- 终态且确实应有子会话但身份缺失，才显示“子会话身份缺失”；
- 有身份但没有轨迹，显示“该子 Agent 没有可用的独立会话轨迹”；
- 运行中身份未到，不误报缺失。

### 4.4 Run 边界

- 后台唤醒轮独立成一个视觉 turn；
- HITL continuation 仍按 `resume_` 前缀并入原 turn；
- 任何“未知来源 + 空 query”的 run 不再被默认并入上一轮；
- 上一轮最终回复不会被下一轮 conclusion 覆盖；
- 同一段助手正文在 3 次刷新/切换后仍只出现一次。

### 4.5 终态表现

- 已完成工具组不再扫光；
- 子 Agent 结束后计时冻结；
- `subagent_end` 后迟到 progress 不会把 phase 改回 `working`；
- 背景任务仍在跑时，运行态展示仍正确，不误清。

### 4.6 测试与文档

- 前端定向测试、全量测试、`tsc -b`、定向 eslint 通过；
- 后端 domain 全量、app 相关集成测试通过；
- `scripts/check-docs.ps1` 通过；
- 所有受影响契约文档同步。

---

## 5. 设计决策

### D1：身份是元组，不是两个独立字段

```text
AgentDispatchIdentity = (childSessionId, childRequestId, toolCallId, sourceSessionId)
```

解析时必须整对选取。禁止：

```text
childSessionId 来自快照 A，childRequestId 来自实时卡 B
```

### D2：候选来源优先级固定

从高到低：

1. `sourceSessionId` 对应会话的实时 Agent 卡；
2. `sourceSessionId` 对应会话的 canonical timeline / replay；
3. 当前主会话实时卡；
4. 账本结构化列；
5. 旧 `tool_result` JSON；
6. 打开 tab 时的 `previewIdentity` 快照。

快照是最低优先级，只做兜底。

### D3：tab 只存稳定身份，不存易变事实

`WorkspaceAgentTab` 保留：

- `toolCallId`
- `sourceSessionId`
- `sourceRequestId`
- `previewIdentity`（仅兜底）

渲染时用 `sourceSessionId + toolCallId` 重新解析当前卡，不把打开瞬间的
`childSessionId` 当成永久事实。

### D4：实时身份必须有无隔离流也能到达的路径

- `subagent_start / subagent_end` 不再依赖隔离流是否开启；
- 最终 Agent/SendMessage `tool_call` 事件带上身份，或补一条自包含终态帧；
- 身份以账本列为 durable 事实，实时帧只负责阶段与即时展示。

本阶段不强制把 `subagent_start/end` 落成 timeline item；如果后续需要阶段回放，
再单独设计 `item_id` 规则，避免和历史 `subagent:<uuid>` 数据冲突。

### D5：预览状态机拆成五态

| 状态 | 条件 | UI 文案 | 动作 |
|---|---|---|---|
| `READY` | 有身份，有轨迹 | 正常渲染 | 无 |
| `IDENTITY_PENDING` | 运行中，身份未到 | 正在建立子会话… | 等待，不报错 |
| `NO_CHILD_SESSION` | 终态，派发被拒绝或未创建子会话 | 本次派发未创建子会话 | 禁用打开 |
| `IDENTITY_MISSING` | 终态，应有子会话但身份缺失 | 子会话身份缺失 | 提供重试/修复 |
| `NO_TRACE` | 有身份，但子会话无轨迹 | 该子 Agent 没有可用的独立会话轨迹 | 允许刷新 |

### D6：Run 边界只认显式来源

- 新增/补全 `trigger_source`，每个 run 都写入；
- `runKind` 只由 `trigger_source` 或明确协议字段派生；
- 前端不再用 `!query` 作为 continuation 主判据；
- `resume_` 前缀继续表示 HITL continuation；
- 无法识别的空 query run 默认独立成 turn，宁可多一轮，不覆盖上一轮。

### D7：终态有锁

一旦卡片或 run 进入终态：

- 忽略迟到 progress；
- 不允许低优先级 status 覆盖终态；
- elapsed 冻结；
- `active` 假；
- 扫光清除。

### D8：投影作用域显式化

`isolatedSession` 不再默认对所有会话为 `true`。

- 主会话：`false`；
- 子会话/会话树预览：`true`；
- 是否剥父链由 session 身份显式决定，不靠默认值。

---

## 6. 实施步骤

### P0：运行态复核（先做，不改协议）

目标：确认已落地的 P0/P1/P2 是否真的在当前进程生效。

- [ ] 重启后端，确保新 mapper 和 `bindParentChildIdentity` 生效。
- [ ] 新派发一次前台子 Agent，确认父卡行在运行中已有两个身份列。
- [ ] 新派发一次嵌套子 Agent，确认孙卡行也有两个身份列。
- [ ] 刷新父会话，确认父子卡都能打开。
- [ ] 用被并发拒绝的派发确认 `NO_CHILD_SESSION` 场景仍存在。

验证 SQL：

```sql
SELECT tool_call_id, child_session_id, child_request_id, status,
       tool_result IS NOT NULL AS has_result
FROM ai_agent_tool_invocation
WHERE tool_name = 'Agent'
  AND create_time > NOW() - INTERVAL 10 MINUTE
ORDER BY id DESC;
```

预期：

- 运行中：`has_result=0`，两个身份列非空；
- 完成：`has_result=1`，两个身份列仍非空；
- 拒绝派发：两个身份列为空，且错误是并发上限/父 run 取消等启动前失败。

### P1：统一身份读取模型

目标：右侧 Agent tab 不再只扫主会话，也不再把快照当永久事实。

新增：

- `ui/src/utils/chat/agentPreviewIdentity.ts`
  - 新增 `resolveAgentPreviewIdentityFromSource(...)` 或等价纯函数；
  - 输入 `tab`、`sourceTool`、`sourceChat`、`ledgerIdentity`；
  - 输出完整元组，禁止字段级拼接。
- `ui/src/hooks/useAgentPreviewIdentity.ts`（可选）
  - 根据 `tab.sourceSessionId + tab.toolCallId` 订阅/读取该会话时间线；
  - 仅在 Agent tab 打开时启用；
  - 复用 `useSessionTimelineView`，不新增第二套会话读取逻辑。

修改：

- `ui/src/components/ChatView/index.tsx`
  - `renderAgentTab` 先按 `sourceSessionId` 解析；
  - 只有 `sourceSessionId` 为空或读取失败时，才回退主会话 `chatList`；
  - 快照只做最后兜底。
- `ui/src/components/ActionView/ActionView.tsx`
  - `WorkspaceAgentTab` 保持稳定 key：`agentTabKey(toolCallId)`；
  - 不因身份快照变化重建 tab。

测试：

- `ui/src/utils/chat/agentPreviewIdentity.test.ts`
  - 子会话来源优先于主会话；
  - 快照优先级最低；
  - 不允许跨候选拼 session/request；
  - 源会话读取失败时才回退快照。
- `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
  - 从子面板下钻时，`onOpenAgent` 收到当前 `turn.chat` 和正确 `sourceSessionId`。

### P2：实时身份补发与持久化

目标：实时卡片不再只依赖一次 `subagent_start`。

修改：

- `Cute-agent-domain/.../runtime/subagent/SubAgentRunner.java`
  - `subagent_start / subagent_end` 无论隔离流是否可用都发送；
  - 仍保留 fail-open，发送失败不影响子 Agent；
  - `subagent_end` 携带最终 status/summary。
- `Cute-agent-domain/.../runtime/agent/ToolCallEventEmitter.java`
  - Agent/SendMessage 的最终 `tool_call` payload 增加
    `childSessionId / childRequestId`（从当前 tool invocation 或 outcome 读取）；
  - 不改变普通工具的事件结构。
- `Cute-agent-domain/.../runtime/handler/BaseAgentStreamEventHandler.java`
  - 复核 Agent/SendMessage 终态帧确实把身份写到外层和 `resultMap`；
  - 若已有 `appendSubAgentNestingTags` 覆盖，补最小字段即可。

测试：

- Java：隔离流关闭时，父卡仍能收到 `subagent_start/end`；
- Java：Agent 终态 `tool_call` 带身份；
- TS：live `tool_call` 终态能把身份写回父卡；
- TS：旧 `subagent_start` 缺失时，终态帧仍能恢复身份。

### P3：空态拆分

目标：不再把四种情况都叫“历史身份缺失”。

修改：

- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - 引入 `resolveAgentPreviewState(...)` 纯函数；
  - 运行中无身份 → `IDENTITY_PENDING`；
  - 终态且 `dispatchRejected=true` → `NO_CHILD_SESSION`；
  - 终态且应有子会话但无身份 → `IDENTITY_MISSING`；
  - 有身份无轨迹 → `NO_TRACE`；
  - 不再用 `sub.status` 单字段决定一切。
- `ui/src/components/ChatView/index.tsx`
  - `NO_CHILD_SESSION` 不打开 Agent tab，或打开后显示明确说明；
  - 不要让“被拒绝的派发”进入 `IDENTITY_MISSING`。
- `ui/src/utils/chat/subagent.ts`
  - 增加 `isRejectedDispatch(task)` 或等价判定：
    - 终态；
    - 无 `childSessionId`；
    - observation/error 是并发上限、父 run 停止、深度上限、工具池为空等启动前失败。

测试：

- 配额拒绝 → `NO_CHILD_SESSION`；
- 运行中 → `IDENTITY_PENDING`；
- 终态缺失 → `IDENTITY_MISSING`；
- 有身份无 items → `NO_TRACE`；
- 正常 → `READY`。

### P4：Run 边界与 turn 分组

目标：续跑/唤醒不覆盖上一轮终答，不再靠空 query 猜。

后端：

- [ ] 每个 run 都写入 `trigger_source`；
- [ ] `resolveRunKind` 改为显式映射：
  - `background_task` → `background_wake`；
  - 其他系统唤醒来源 → `background_wake` 或新增 `system_wake`；
  - 明确 continuation → `continuation`；
  - 其余 → `user`；
- [ ] 如果现有 `trigger_source` 取值不够表达，先补常量与写入点，再改读取。

前端：

- `ui/src/lib/turnGroups.ts`
  - `isContinuationRun` 只认：
    - `requestId` 以 `resume_` 开头；
    - 或显式 `runKind === "continuation"`；
  - 删除 `!query` 兜底；
- `ui/src/utils/chat/sessionTimelineChat.ts`
  - 把 `runKind` 稳定写入 `backgroundWake` / `runKind`；
- `ui/src/hooks/useSessionTimelineView.ts`
  - 后台唤醒始终新 turn；
- `mergeTurnChats`
  - 只有显式 continuation 才合并；
  - 不合并时 `conclusion` 不得覆盖上一轮。

产品决策：

- 前台 SendMessage 续跑目前仍是父 run 里的工具卡，不会天然形成新 parent run。
- 本阶段先保证“不覆盖上一轮终答”，并把续跑段在 UI 上明确标出。
- 如果产品要求“必须新开一轮 Run”，再单独立项做协议变更：
  父 run 在 yield 时收口，子结果回来时创建新的 parent run。

测试：

- `ui/src/lib/turnGroups.test.ts`
  - 空 query + 未知来源 → 新 turn；
  - `resume_` 前缀 → 合并；
  - `background_wake` → 新 turn；
  - 上一轮 conclusion 不被覆盖。
- `ui/src/utils/chat/sessionTimelineChat.test.ts`
  - `runKind` 保留；
  - 旧数据缺 `runKind` 时不误合并。

### P5：终态锁、计时与扫光

目标：完成后不再闪、不再计时、不再被迟到帧改回运行态。

修改：

- `ui/src/utils/chat.ts`
  - `applySubAgentLifecycle`：
    - `subagent_end` 写终态；
    - 写 `subAgentPhase`、`subAgentSummary`、`finish/isFinal`；
  - `applySubAgentProgress`：
    - 若父卡已终态，直接丢弃；
    - 不允许低优先级 phase 覆盖终态；
- `ui/src/components/Dialogue/agentProcessModel.ts`
  - `active` 必须同时满足 `loading && isTimelineToolActive && !terminal`；
  - 终态步骤即使 run 还在 loading 也不能 active；
- `ui/src/components/Dialogue/AgentStepTimeline.tsx`
  - 组标题 shimmer 只由真实 active step 驱动；
- `ui/src/components/Dialogue/tools/ToolRow.tsx`
  - `status === "running"` 之外再加终态保护，避免迟到 status 回退。

测试：

- `subagent_end` 后迟到 `subagent_progress` 不改 phase；
- 已完成工具卡在 `loading=true` 的父 run 中不 active；
- 背景任务仍运行时保持 active；
- elapsed 在终态后不再变化。

### P6：子会话轨迹投影收敛

目标：子会话有账本数据时，历史回放不应无故为空。

修改：

- `Cute-agent-domain/.../ledger/replay/ConversationHistoryReplayService.java`
  - `detachParentOutsideRun` / `isNestedSubAgentDetail` 的判定改为显式
    “父卡是否属于本 run”；
  - 不要用宽泛的 `subAgentId` 作为过滤条件；
  - 增加日志：被过滤的 itemId、parentToolCallId、runToolCallIds 是否命中。
- `Cute-agent-domain/.../ledger/timeline/TimelineItemProjection.java`
  - `isNestedSubAgentDetail` 区分：
    - 子 Agent 的普通输出；
    - 子 Agent 的派发卡；
    - `subagent_start/end` 摘要帧。
- `ui/src/utils/chat/sessionTimelineChat.ts`
  - `isolatedSession` 改为显式参数：
    - 主会话 `false`；
    - 子会话 `true`；
    - 不再默认 `true`。
- `ui/src/utils/chat/timelineProjection.ts`
  - `detachExternalParentTags` 只剥“父卡不在本会话”的标签；
  - 不剥本会话内真实存在的父卡。

测试：

- Java：子会话 run 的普通工具不被父 run 过滤；
- Java：父 run 只保留子 Agent 摘要卡，不重复子工具；
- TS：子会话 `isolatedSession=true` 时，顶层工具仍渲染；
- TS：主会话 `isolatedSession=false` 时，嵌套工具仍挂在父卡下。

### P7：测试、文档与验收

- [ ] 前端定向测试：
  - `agentPreviewIdentity`
  - `AgentDetailPanel`
  - `turnGroups`
  - `sessionTimelineChat`
  - `agentEventProjection`
  - `streamState`
- [ ] 前端全量测试与 `pnpm exec tsc -b`。
- [ ] 定向 eslint，只允许既有 warning。
- [ ] 后端 domain 全量测试。
- [ ] 后端 app 相关集成测试：mapper、ledger、conversation history。
- [ ] `scripts/check-docs.ps1`。
- [ ] 真实 UI 验收矩阵，见第 8 节。
- [ ] 文档同步，见“文档影响”。

---

## 7. 手动验收矩阵

| 场景 | 操作 | 预期 |
|---|---|---|
| 主会话前台子 Agent | 新派发、运行中打开 | 短暂“正在建立子会话…”，随后有轨迹 |
| 主会话前台子 Agent | 完成、刷新、再打开 | 身份和轨迹都在，无“历史身份缺失” |
| 子面板孙 Agent | 从子会话面板点孙卡 | 打开正确子会话，不退回主会话 |
| 三层/四层嵌套 | 连续下钻 | 每层都能打开，身份不串 |
| 运行中刷新 | 子 Agent 运行时刷新父会话 | 仍能打开，显示加载/运行态 |
| 断线重连 | 断开 SSE 后恢复 | 身份不丢，轨迹补齐 |
| 并发拒绝 | 让子 Agent 超过 8 个 | 显示“本次派发未创建子会话”，不显示历史缺失 |
| 背景子 Agent | 后台完成自动回传 | 新 turn 或明确续跑段，不覆盖上一轮终答 |
| HITL continuation | AskUserQuestion 后回答 | 仍合并为同一 turn，不重复 |
| 已完成工具组 | 同轮还有别的工具在跑 | 已完成组不扫光 |
| 子 Agent 结束 | 观察计时 | 冻结，不继续走 |
| 助手正文 | 连续刷新/切换 3 次 | 同一段正文只出现一次 |
| 左侧会话树 | 打开子会话 | 提示词、终答、中间轨迹都可见 |

---

## 8. 验证方式

### 8.1 账本验证

```sql
-- 新派发是否在运行中写入身份
SELECT tool_call_id, child_session_id, child_request_id, status,
       tool_result IS NOT NULL AS has_result
FROM ai_agent_tool_invocation
WHERE tool_name = 'Agent'
  AND create_time > NOW() - INTERVAL 10 MINUTE
ORDER BY id DESC;

-- 被拒绝的派发是否有身份
SELECT id, tool_call_id, status, error_msg,
       child_session_id, child_request_id
FROM ai_agent_tool_invocation
WHERE tool_name = 'Agent'
  AND error_msg LIKE '%同时运行的子 Agent%'
ORDER BY id DESC
LIMIT 10;

-- 子会话是否有轨迹
SELECT session_id, COUNT(*) AS items
FROM ai_agent_timeline_item
WHERE session_id LIKE 'sub\_%'
GROUP BY session_id
ORDER BY MAX(id) DESC
LIMIT 20;
```

### 8.2 前端测试

定向：

```powershell
pnpm --dir ui exec vitest run src/utils/chat/agentPreviewIdentity.test.ts `
  src/components/Dialogue/AgentDetailPanel.test.tsx `
  src/lib/turnGroups.test.ts `
  src/utils/chat/sessionTimelineChat.test.ts `
  src/utils/chat/agentEventProjection.test.ts
```

全量：

```powershell
pnpm --dir ui test
pnpm --dir ui exec tsc -b
```

### 8.3 后端测试

```powershell
mvn -pl Cute-agent-domain test
mvn -pl Cute-agent-app -Dtest=AgentExecutionLedgerRepositoryTest,ConversationHistoryControllerTest test
```

### 8.4 文档检查

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

---

## 9. 风险与回滚

### 9.1 旧数据不会回填

`child_session_id / child_request_id` 只对新派发生效。

- 旧会话靠 `tool_result` JSON 兜底；
- 启动前失败且没有子会话的派发永远没有身份；
- 不要为了“让旧数据也有身份”去伪造 `childSessionId`。

### 9.2 来源感知读取可能增加请求

右侧 Agent tab 打开时最多多读一个会话的时间线。

- 只在 tab 打开时订阅；
- 复用 `useSessionTimelineView` 缓存；
- 关闭 tab 后释放订阅；
- 不允许为主会话每个 Agent 卡预加载所有子会话。

### 9.3 Run 边界改动可能改变历史展示

删除“空 query 即 continuation”兜底后，旧数据可能出现更多独立 turn。

- 这是有意的：宁可多一轮，不覆盖上一轮；
- 如果旧数据确实需要合并，用 `resume_` 前缀或显式 `runKind` 标记；
- 不做按时间窗口猜合并。

### 9.4 终态锁可能遮住真实运行

如果后端把“仍在运行”误标为终态，前端会不再闪。

- 终态锁只认明确的 `isFinal` / 终态 status；
- 背景任务在 `waiting` 状态不能写成终态；
- 增加账本状态与 UI 状态对比日志。

### 9.5 回滚

- 数据库只做 nullable 加列，不做破坏性迁移；
- 代码按 P1–P6 分 commit，可单独 revert；
- 若来源感知读取导致性能问题，可临时回退到“主会话 + 快照”，
  但必须保留 `NO_CHILD_SESSION` 状态拆分；
- 不删除旧 `previewIdentity` 字段，避免旧 tab 恢复时崩溃。

---

## 10. 任务拆分与依赖

| 阶段 | 依赖 | 交付物 |
|---|---|---|
| P0 运行态复核 | 无 | 重启后账本证据 |
| P1 来源感知身份 | P0 | 统一 resolver + 测试 |
| P2 实时身份补发 | P0 | start/end 无条件发送 + 终态身份 |
| P3 空态拆分 | P1 | 五态状态机 + UI 文案 |
| P4 Run 边界 | P0 | runKind/trigger_source + turn 分组 |
| P5 终态锁 | P2 | 计时冻结、扫光清除 |
| P6 轨迹投影 | P0 | 子会话轨迹不再误过滤 |
| P7 测试文档 | P1–P6 | 全量验证与文档同步 |

建议顺序：P0 → P1/P2 并行 → P3 → P4 → P5 → P6 → P7。

---

## 11. 文档影响

- 新增/更新：
  - `docs/reference/agent-preview-identity-snapshot-contract.md`
  - `docs/architecture/session-preview-contract.md`
  - `docs/reference/database-schema.md`
  - `docs/reference/test-suite-map.md`
  - `docs/subagent-child-session-handover.md`
  - 本计划自身
- 是否需要更新能力地图：是，子 Agent 预览从“部分可用”改为“多入口一致”。
- 是否需要更新架构文档：是，`session-preview-contract` 增加来源感知身份解析与五态模型。
- 是否需要更新参考文档：是，数据库 schema 说明两个新列是派发开始事实，不是回填数据。
- 是否需要写决策记录：是，建议新增
  `docs/rfcs/2026-11-30-subagent-identity-source-of-truth.md`，记录四本账与候选优先级。
- 是否需要更新 known-drift：是，如果 2026-11-28 计划的“主会话扫描 + 快照”描述
  与本次实现冲突，登记到 `docs/architecture/known-drift.md`。
- 是否需要重跑 zread：否，本次是运行时契约修复，不改变模块边界。
- 验证人 / 日期：由实现该计划的 Agent 在实现后自查，日期填实际验收日。

---

## 12. 结论与遗留项

### 12.1 结论

这不是“子 Agent 渲染器不统一”，而是**身份事实分散在四本账，入口层各自解析**。
根治方向不是继续加兜底，而是：

1. 把身份收敛成一个元组；
2. 让 tab 按 `sourceSessionId` 读对应会话；
3. 让实时链路无论隔离流开关都能拿到身份；
4. 把空态拆成可解释的五态；
5. 让 Run 边界由 `runKind/trigger_source` 决定，不由空 query 猜；
6. 给终态加锁，迟到帧不能复活运行态。

### 12.2 遗留项

1. **前台 SendMessage 是否必须新开 parent run**：
   本计划先保证不覆盖上一轮终答，并在 UI 标出续跑段。
   如果产品要求严格的新 Run 边界，需要单独立项改协议。
2. **旧数据回填**：
   本计划不伪造旧身份；旧会话继续靠 JSON 兜底。
3. **`subagent_start/end` 是否落 timeline**：
   本阶段不强制；如果后续要做阶段回放，再设计稳定 `item_id`。
4. **左侧文件树实时同步**：
   由 `2026-11-30-workspace-file-realtime-tree-sync-plan.md` 负责，
   本计划只保证 Agent 卡身份不阻塞文件预览。
5. **新会话首请求“当前会话不存在”**：
   独立链路，需单独排查会话创建与 follow 流的时序。

---

## 13. 实施完成定义

只有同时满足以下条件，才把本计划从 `active` 改为 `done`：

- [ ] 真实 UI 验收矩阵全部通过；
- [ ] 新派发账本行有身份，运行中 `tool_result` 为空；
- [ ] 被拒绝派发显示 `NO_CHILD_SESSION`，不再显示历史身份缺失；
- [ ] 三层/四层嵌套可打开；
- [ ] 刷新/重连后身份不丢；
- [ ] 续跑不再覆盖上一轮终答；
- [ ] 已完成工具组不扫光；
- [ ] 子 Agent 结束后计时冻结；
- [ ] 前端全量、后端相关测试、`tsc -b`、`check-docs.ps1` 通过；
- [ ] 文档影响清单全部完成；
- [ ] 由修改代码的 Agent 自查当前 diff，确认“没有新的高价值代码簇需要沉淀”。

---

## 14. 实施记录（2026-11-30）

### 14.1 已落地

- **P0**：迁移与 `SubAgentRunner.bindParentChildIdentity` 已在工作区；
  回放投影优先读 `child_session_id` / `child_request_id`。
- **P1**：`AgentPreviewTab` 按 `previewIdentity.sourceSessionId` 读取来源会话；
  身份解析改为元组整对选取，快照只做最后兜底。
- **P2**：`subagent_start/end` 不再依赖隔离流；Agent 终态 `tool_call` / `tool_result`
  携带同一对身份字段。
- **P3**：新增 `resolveAgentPreviewState` 五态；被并发上限拒绝的派发显示
  `本次派发未创建子会话`。
- **P4**：`isContinuationRun` 删除空 query 兜底；每条 run 写 `trigger_source`，
  子 Agent run 标为 `subagent`，前端稳定写 `runKind`。
- **P5**：`subagent_end` 写 `status/isFinal/subAgentPhase`；终态后迟到 progress 丢弃；
  `isTimelineToolActive` 对终态子 Agent 返回 false。
- **P6**：`isNestedSubAgentDetail` 只认真实 `parentToolCallId`；
  `buildSessionTimelineChat` 的 `isolatedSession` 按 `sub_` 前缀显式派生。

### 14.2 验证结果

- `pnpm --dir ui exec tsc -b`：通过。
- 前端定向测试：8 个文件 / 164 用例通过。
- 前端全量：237 个文件中 236 个通过；唯一失败是无关的
  `toolCatalogContract.test.ts` 5 秒超时，单独复跑通过。
- 后端 domain 全量：1366 用例通过（2 skipped）。
- 后端 `Cute-agent-app -am -DskipTests compile`：通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。
- 定向 eslint：0 error，仅 1 条既有 `exhaustive-deps` warning。

### 14.3 仍需现场完成

- **重启后端**：当前 8100 进程仍是旧代码，账本里 `child_session_id` 仍全空；
  重启后按 §8.1 SQL 验证新派发在 `tool_result IS NULL` 时已写身份。
- **App 集成测试编译失败**：`AgentSessionStreamHubTest`、`ExecutionLedgerFixtureFactory`
  等测试夹具与工作区已改接口不一致，属于本轮之前的既存脏改动，未在本计划内修复。
- **真实 UI 验收矩阵**：需要重启后用三层/四层嵌套、并发拒绝、刷新、后台唤醒逐条走一遍。

---

## 15. 2026-12-08 前端收口补记

本轮在不引入 `032` 大重构的前提下，只修当前主链的展示事实：

- `resolveSubAgentDisplay` 读取 `resultMap` / 嵌套 `resultMap` / task 顶层相位；
  `subagent_end` 的终态相位成为单向锁，迟到 `running` 只能补元数据。
- `resolveTaskToolStatus` 与 `isTimelineToolActive` 共用同一组终态判断；
  已完成子 Agent 不再被父 run 的 `loading` 带出扫光。
- 身份候选改为整组绑定来源；从子会话预览下钻孙 Agent 时，fallback 宿主使用
  当前预览的 `sourceSessionId`，不再回主会话扫卡。
- 新增定向测试：
  `ui/src/utils/chat/subagent.test.ts`、
  `ui/src/components/Dialogue/tools/toolTaskAdapter.test.ts`、
  `ui/src/utils/chat/agentPreviewIdentity.test.ts`。
- 验证：前端全量 242 文件 / 2231 用例通过；`tsc --noEmit` 与定向 eslint 通过。

仍需现场完成的事项保持不变：重启后端验证新派发身份列、真实 UI 三层/四层嵌套
验收，以及既有的 App 测试编译夹具问题。
