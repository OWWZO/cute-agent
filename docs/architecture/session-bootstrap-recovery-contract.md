---
title: 会话切换 Bootstrap 恢复协议
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
verified_commit: ec64d0195
scope: session bootstrap + replay budget + hitl restore
source_zread:
supersedes:
superseded_by:
---

Todo 的写入与持久化不变量见 `docs/reference/session-todo-contract.md`。

# 会话切换 Bootstrap 恢复协议

## 它解决什么问题

本文说明首屏、切换会话、渠道外部 run 刷新时，前端如何通过 bootstrap 接口一次性恢复历史、文件、Todo、三类 HITL pending 和尾部回放。
普通会话的可见轨迹由 canonical 行投影提供，bootstrap 只建控制壳，不再逐 run 补回放。

## 当前系统怎么做

`ConversationSessionBootstrapApplicationService` 聚合这些状态，并受 256KB 内联预算约束。`AgentConversationHistoryController` 暴露 `/sessions/{sessionId}/bootstrap`，支持 `includeFiles` / `includeReplays` 裁剪。

响应中的 `replaysIncluded` 告诉前端哪些尾部回放已经内联；超预算时前端走补拉。前端 `sessionBootstrap.ts` 合并内联回放，`hitlRestore.ts` 恢复 AskUser、PlanApproval、DesktopControl 三类 pending。

## 模块边界

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionBootstrapRespVO.java`
- `ui/src/pages/Home/sessionBootstrap.ts`
- `ui/src/utils/hitlRestore.ts`

## 主调用链

1. 首屏 / 切会话 / 渠道外部 run 刷新触发 bootstrap。
2. 后端聚合历史、文件、Todo、HITL pending、尾部 replay。
3. 按 256KB 预算裁剪内联内容。
4. 前端建控制壳：普通会话直接用摘要页；集群会话再合并 replay。
5. 恢复 persistent Todo 和三类 HITL pending。
6. `replaysIncluded=false` 的部分由前端补拉。

## 关键不变量

- 256KB 是内联预算，不是总历史上限。
- `includeFiles` / `includeReplays` 是降级开关，不改变业务事实。
- Todo 必须恢复持久化状态，不能只恢复展示文本。
- 三类 HITL pending 都要恢复。
- 尾部 replay 不能覆盖 live stream 已有内容。
- 普通会话打开/翻页不同步等待逐 run replay，轨迹只认 canonical 行；
  集群会话仍按 `replaysIncluded` 补拉缺失部分。
- 本地发生过变化（刚发送、流式更新）但还没被服务端 bootstrap 确认的会话，
  切回时必须重新拉 bootstrap 再合并，不能直接复用本地快照。否则服务端 ACK 与
  run 落库之间的窗口会让“刚发起的那一轮”在切回时缺失，只能靠整页刷新恢复。
  `canReuseCompletedSessionSnapshot` 的 `locallyMutated` 参数就是这道门禁；
  bootstrap 成功合并后清除标记。
- 刷新首帧还要同步读取 `cute.viewedSession.v1:*` 绑定当前 `sessionId`，不能等 bootstrap
  effect 回来后再切会话；否则慢请求期间会先显示欢迎页。真正的详情仍由 bootstrap 合并。
- 会话草稿按 `账号标识:productType` scope 存进 `sessionStorage`（账号标识优先稳定用户 id，
  未登录时为 `anonymous`）；队列“编辑”载入草稿时同步走这条链路，刷新后输入框能恢复；
  切换账号时重读新 scope 并清空旧输入/附件，提交成功、删除或确认会话不存在后清空对应草稿。

撤销不再是本地变化：服务端 rewind 成功后该轮已经从账本消失，切回时按普通
bootstrap 读取即可，不需要 `undoneTurnId` 之类的本地补丁。

## 刷新恢复语义（2026-12-10）

刷新恢复和断线续跑是两本账，不能共用一个 `RUNNING` 门禁：

- `cute.viewedSession.v1:<scope>` 只回答“用户正在看哪个会话”；
- `cute.activeRun` 只回答“哪个 run 还需要续流”；
- 恢复条件看首次导航是否为 renderer reload，而不是 run 是否仍在跑。

规则：

1. `performance.getEntriesByType("navigation")[0].type === "reload"` 时，
   读取 viewed session，只要会话仍存在就恢复。
2. `SUCCESS / FAILED / STOPPED / WAITING_INPUT` 都允许恢复；
   不再只恢复 `RUNNING`。
3. 冷启动（新标签页、新窗口、应用首次进入）不读取 viewed session，
   直接进入新建任务，并清掉旧指针。
4. 服务端会话消失（例如被其他端删除）后，下一次 bootstrap 返回空详情、
   或恢复失败时，清理 viewed session，回到新建任务，不能停在一个只有壳的旧会话。
   “空详情”只指响应没有 `detail` 或 `detail.sessionId` 为空；
   `runs=[]`（session 行已建、首轮 run 还没落库）不算空，必须继续 hydrate。
5. 空草稿不写入 viewed session；用户显式选中会话、提交首条消息、
   或会话已有内容后都写入。提交首条消息时不能等 ACK 或 `chatList` 回填，
   否则刷新会丢掉恢复指针。

`resolveInitialSession` 的 `restoreReason` 是唯一入口：`reload` 允许恢复和
首批列表外的详情补查，`cold_start` 一律返回空。

## 已提交会话状态（2026-12-11）

前端用显式的 `committedSessionId` 表示“这个会话已经被用户提交过”，
不再用 `chatList.length` 推断：

- 提交首条消息时立即标记并同步写 viewed session，不等 POST/ACK 或入队；
- 刷新 bootstrap 拿到 `sessionId` 后立即标记，再拉详情；
- 新建任务、bootstrap 空详情/失败时清空标记和指针；
- `canRenderChatView` / 文件树加载 / viewed session 写入以这个标记为主，
  旧 `chatList` 内容和首条输入仅作兜底。

不能用 `chatList` 判断的原因：canonical 行投影和 `chatList` 是两条回填链路，
首条消息发出后主区已经能渲染轨迹，但旧 `chatList` 可能还是空的。

## 已知偏差

- `api-reference.md` 只列接口；本文写恢复协议和预算语义。

## 相关决策

- 首屏恢复用一次 bootstrap 聚合，避免多次往返。
- 大 payload 用预算裁剪 + 补拉，不牺牲完整历史。

## 证据基线

- 代码基线：`ec64d0195`（P0 刷新恢复改动尚未提交，核对于工作区）
- 核对日期：2026-12-12
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionBootstrapRespVO.java`
  - `ui/src/pages/Home/sessionBootstrap.ts`
  - `ui/src/pages/Home/index.tsx`（`committedSessionId` / `markSessionCommitted`）
  - `ui/src/pages/Home/viewedSessionStorage.ts`
  - `ui/src/pages/Home/conversationDraftStorage.ts`
  - `ui/src/utils/rendererNavigation.ts`
  - `ui/src/utils/hitlRestore.ts`
- 保护测试：
  - `ui/src/pages/Home/sessionBootstrap.test.ts`
  - `ui/src/pages/Home/viewedSessionStorage.test.ts`
  - `ui/src/pages/Home/conversationDraftStorage.test.ts`
  - `ui/src/utils/rendererNavigation.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`
- 修改检查清单：
  - 是否改变 bootstrap 聚合内容？
  - 是否改变 256KB 预算？
  - 是否漏恢复任一 HITL pending？
  - 是否影响前端补拉逻辑？

## 变更记录

- 2026-12-10：刷新恢复改为 renderer reload 语义；恢复范围扩展到
  `SUCCESS / FAILED / STOPPED / WAITING_INPUT`；新增 viewed session 存储，
  与 active run 指针解耦。
- 2026-12-11：新增“已提交会话”显式状态；`runs=[]` 不再判为空会话；
  viewed session 在提交首条消息时即写入，修复新会话刷新回欢迎页。
- 2026-12-12：补“服务端无此会话且本地无快照时回滚已提交状态”的边界；
  明确空详情口径、标记与兜底条件的主次。
