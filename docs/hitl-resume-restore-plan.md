# HITL resume 恢复（刷新场景）修复计划

> 范围：AskUserQuestion / PlanApproval 刷新后重复 resume（409）与「运行中」标记错位。
> 状态：**3.1~3.3 已实施**（2026-10-15）；3.5 后端幂等未做，待确认。
> docs/ 被 gitignore，本文件为本地计划，不入库。

## 0. 实施记录

| 提交 | 内容 |
| --- | --- |
| `66522e86` | 先行修复：观察流空流断开走账本回放收口 + 重连次数硬上限（`useConversationStream.ts`） |
| `6f38d34e` | 3.1 + 3.2：三态决策 + 运行中标记改挂续跑轮（新增 `utils/hitlResumeIntent.ts`，AskUser/PlanApproval 对齐） |
| `abc90dcb` | 3.3：派发页内幂等（15s 去重窗口） |

落地时与原计划的差异：

- `markChatResuming` / `markChatSettled` 一并放进 `hitlResumeIntent.ts` 共用（两个 restore 的文案与字段完全一致）。
- observe 分支多了 `resumeIndex !== index` 判断：续跑轮恰好就是当前定位到的轮时直接标它，不走「源轮收口」。
- 未做 3.4（DesktopControl）与 3.5（后端 RESUMING 幂等返回 accepted）。

## 1. 背景与证据

用户刷新前端后观察到两条现象：日志里出现 `ask-user resume concurrent (409)`；AskUser 作答完成后
状态条一直显示「工作中」、流式球不停。二者同源，都是**刷新后 HITL 恢复逻辑**的问题。

证据：

- `data/log/log_error.log:4307`（2026-10-15 19:06:59.086）
  `AgentConcurrentRunException: 续跑已在进行中` @ `AskUserResumeApplicationService.resume(:96)`
  —— 即 `record.status == RESUMING` 分支，说明刷新时后端续跑正在飞，前端又 POST 了一次。
- DB `ai_agent_user_question`（同一条记录）：
  `source_request_id = 1792062390301-4485`（账本 `status=5 WAITING_INPUT`）、
  `resume_request_id = resume_9495e560…`（账本 `status=1 SUCCESS`）、最终 `ANSWERED @19:07:05`。
- 日志里 19:07:05.867 起 1353 次 `observe idle, no live projection`，持续 1h35m；
  起点正好是 resume run 结束之后 —— 续跑轮收口成 SUCCESS 后，**被误标成 RUNNING 的源轮**
  成了唯一 `isChatItemFollowable` 的候选，观察流转而挂到源 requestId，后端无投影 → 空流。

关键代码位置：

| 环节 | 位置 |
| --- | --- |
| 状态压扁 | `AskUserQuestionObservationSupport.toClientStatus`：ANSWERED/RESUMING/RESUME_PENDING → `"answered"`，原始状态放 `persistenceStatus` |
| pending 返回 | `listPending` → `listOpenBySessionId`（OPEN 含 RESUMING） |
| 前端恢复 | `ui/src/utils/askUserRestore.ts` `mergePendingAskUserQuestions` |
| 刷新入口 | `ui/src/pages/Home/index.tsx:501` / `:675` → `restoreHitlForSession` |
| follow 选轮 | `useConversationStream.ts:837` `runningFollowKey`（`reverse().find(isChatItemFollowable)`） |
| 409 副作用 | `resumeHitlRun` catch → `applyGuardError`：chat 改 FAILED 并覆盖 conclusion |

## 2. 问题拆解（按严重度）

- **P0 运行中标记错位**：恢复时按 `payload.requestId`（＝ `source_request_id`）定位 chat，
  把**源轮**标成 `loading=true / status=RUNNING`，而真正在跑的是 `resumeRequestId` 那一轮。
  后果：续跑轮收口后，源轮成为唯一可 follow 的轮 → follow 挂到无投影的 requestId。
  （无限重挂已被前一轮「空流走账本收口」修复兜住，但仍会残留错误状态：账本 WAITING_INPUT →
  收口成「需要你的帮助」，而问题其实早已作答。）
- **P1 RESUMING 仍重发 resume**：`resumePending` 把 RESUMING 也算作未续跑 → 必撞 409；
  409 再经 `applyGuardError` 把当前 chat 改成 FAILED 并写入错误 conclusion（与真实 result 竞态）。
- **P2 同款代码扩散**：`planApprovalRestore.ts` 是完全一样的 `resumePending` 判断（clientStatus `decided`）；
  `desktopControlRestore.ts` 更宽松（`status !== "pending"` 即重发）。
- **P3 缺页内幂等**：`restore*ForSession` 用 `setTimeout(0)` 派发且无去重，
  快速切会话 / StrictMode 双调用会重复 POST。

## 3. 修改方案

### 3.1 `ui/src/utils/askUserRestore.ts`（核心）

抽出纯函数，用 `persistenceStatus` 三态决策（替代现在只看 clientStatus 的二值判断）：

```ts
export type HITLResumeIntent = "submit" | "observe" | "none";

export function resolveHitlResumeIntent(persistenceStatus?: string): HITLResumeIntent {
  const ps = String(persistenceStatus || "").toUpperCase();
  if (!ps || ps === "RESUME_PENDING") return "submit"; // 答案已落库但续跑未发出 → 补发
  if (ps === "RESUMING") return "observe";             // 续跑在飞 → 只挂观察，禁止重发
  return "none";                                        // ANSWERED/终态 → 什么都不做
}
```

`mergePendingAskUserQuestions` 的 `clientStatus === "answered"` 分支改为：

- `intent === "submit"`：保持现状（源轮标 `loading=true / RUNNING` + push autoResume）。
  这条路径安全：`resumeHitlRun` 会 `replaceItem(..., seedRequestId)` 把源轮原地替换成
  `requestId = resumeRequestId`，不会留下僵尸源轮。
- `intent === "observe"`（**新增分支**）：
  1. **不** push autoResume；
  2. **不**把源轮标成 RUNNING（保留历史加载出来的原状态，`loading=false`）；
  3. 改为把 `requestId === resumeRequestId` 的那条 chat 标 `loading=true / status=RUNNING`
     （它通常由 `hydrateSessionWithRunningReplay` 已加载，这里只做兜底/对齐）；
  4. 若 chatList 里**找不到** resume 轮（历史分页未包含），回退到源轮标 RUNNING，
     避免「明明在跑但界面完全没指示」。
- `intent === "none"`：同现在的 ANSWERED 处理（`loading=false`、`status=SUCCESS`）。

### 3.2 `ui/src/utils/planApprovalRestore.ts`

`clientStatus === "decided"` 分支套用同一个 `resolveHitlResumeIntent`（从 `askUserRestore.ts`
或新建 `utils/hitlResumeIntent.ts` 导出共用），语义与 3.1 一致。

### 3.3 页内派发幂等

`restoreAskUserQuestionsForSession` / `restorePlanApprovalsForSession` 各加一个 module 级
`Set<string>`（或共用 `utils/hitlResumeIntent.ts` 里的 `markResumeDispatched()`），
派发前判重、成功派发后登记；同一 `resumeRequestId` 在本次页面生命周期内只派发一次。

### 3.4 DesktopControl（本次不动，列入后续）

`mergePendingDesktopControls` 的 `status !== "pending" && resumeRequestId` 覆盖面比另两个更宽
（COMPLETED 也会重发），但它不改 chat 的 loading/status，UI 副作用小。
建议后续单独一个提交对齐成同一套三态判断，本次不混入。

### 3.5 后端（可选，独立提交）

`AskUserResumeApplicationService.resume()` 的 RESUMING 分支改为 `return accepted(record);`
（与 ANSWERED 分支一致的幂等语义：同一个 `resumeRequestId` 重复提交不该报错，
调用方只是想「确保续跑在跑并拿回 requestId 去观察」）。若采纳，需同步
`PlanApprovalResumeApplicationService` / `DesktopControlResumeApplicationService` 保持一致。

## 4. 影响面与风险

- **不再对 RESUMING 重发**：若进程重启导致 DB 残留 RESUMING 而实际没有 run，
  前端只挂观察 → follow idle → 账本 RUNNING → 走前一轮加的兜底收口
  （`loading=false` + 断连提示，重连 20 次封顶），不会永久转圈。
- **源轮不再被标 RUNNING**：若 resume 轮不在 chatList，靠 3.1 第 4 点回退保证仍有指示；
  最坏情况是提示略有延迟，不会卡死。
- **行为变化**：刷新后「正在推进任务…」的提示仍然出现（挂在续跑轮上），用户观感不变。

## 5. 验证计划

- 单测（新增/更新，`ui/src/utils/askUserRestore.test.ts`、`planApprovalRestore.test.ts`）：
  1. `resolveHitlResumeIntent("RESUMING") === "observe"`、`RESUME_PENDING → submit`、空 → submit、`ANSWERED → none`；
  2. RESUMING 记录：`autoResumes` 为空，且源轮 `loading !== true`；
  3. RESUMING 且 chatList 含 resume 轮：resume 轮被标 RUNNING、源轮不受影响；
  4. RESUMING 且 chatList 不含 resume 轮：回退标源轮；
  5. RESUME_PENDING：仍 push autoResume（回归保护，现有用例已覆盖一部分）。
- 回归：`tsc -b`；`vitest run src/components/ChatView src/components/Dialogue src/utils`；
  eslint 与改动前基线对比（当前基线：useConversationStream.ts + 其 test 共 26 errors / 4 warnings）。
- 手动：AskUser 作答 → 立刻刷新页面 →
  ① `log_error.log` 不再出现 `ask-user resume concurrent`；
  ② 不出现「需要你的帮助」；③ 续跑完成后状态条变「已工作」、球停；
  ④ 连刷 3 次仍只有一条 resume 生效。

## 6. 提交拆分

1. `fix(chat): HITL 恢复不再对 RESUMING 重复派发 resume`
2. `fix(chat): HITL 恢复把运行中标记挂到续跑轮而非源轮`
3. `fix(chat): HITL 恢复派发增加页内幂等`
4. （可选）`refactor(agent): resume 对 RESUMING 幂等返回 accepted`
