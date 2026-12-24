# 执行轨迹重复 / 终答被替换 / 刷新回退 / 空流重连：4 条止血修复

> 2026-12-22 王确认免验收，直接归档。

- 状态：代码实现完成；单测、类型、lint、文档检查通过；浏览器验收待做
- 日期：2026-12-02
- 影响范围：`ui/src` 时间线投影、turn 合并、run timeline 重连；不改后端协议、不改表结构
- 与 032 的关系：这是 032 目标架构之前的**止血修复**，不改变
  `specs/032-agent-conversation-projection/tasks.md` 的验收口径

## 1. 执行轨迹不再各算各的

- 现状：主会话按“哪份轨迹行数多”在控制流快照与 canonical 轨迹之间切换。
- 修复：canonical 轨迹一旦存在就稳定接管；行数比较删除。
- 位置：`ui/src/components/ChatView/index.tsx`

## 2. 助手回复只出现一次，终答不被吞

- 结论只认 canonical 终答行（`run:<requestId>:final` 或终轮 `agent_stream`）。
- `run.finalSummaryText` 只在轨迹里没有终答时兜底；若同一文本已经作为助手行出现，
  不再复制成第二条结论。
- turn 合并取“最后一个有结论的 run”，空结论不能覆盖上一轮终答。
- 终轮正文写入结论区后，不再被过程帧清理立刻清掉。
- 位置：`ui/src/utils/chat/sessionTimelineChat.ts`、`ui/src/lib/turnGroups.ts`、
  `ui/src/utils/chat/timelineFrameProjection.ts`

## 3. 刷新后拿到同一份结果

- 历史与实时共用同一套投影与结论规则。
- committed 快照比已收到的 live 正文短时，保留更长的那一版，正文不回退。
- 位置：`ui/src/utils/timeline/timelineStore.ts`

## 4. 断线重连交给服务端

- 客户端不再维护“补哪一段”的游标；每次（重）连都请求完整 committed 快照。
- `stream.follow_pending` 保持连接；`stream.follow_idle` 表示没有活跃投影，
  客户端停止热重连，由外层 `revision` 重新订阅。
- 位置：`ui/src/hooks/useRunTimeline.ts`

## 5. 验证

- `npx vitest run`：239 个测试文件、2180 个测试通过
- `npx tsc --noEmit -p tsconfig.json`：通过
- `npx eslint`（改动文件）：通过
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`
- 新增/更新的保护：`turnGroups.test.ts`、`timelineStore.test.ts`、
  `sessionTimelineChat.test.ts`

### 5.1 审计后的补强（2026-12-02）

只读审计发现 1 个 P0 和 3 个 P1，已处理：

- P0：空 `result` 对象仍会被当成“已有结论”，覆盖上一轮终答并挡住账本摘要兜底。
  已新增 `hasConclusionContent()`，并接入所有“结论是否存在”的判断：
  turn 合并（含单 run 快路径）、投影写入、派生结论、`useConversationStream` 的
  4 处根 result 直写、`sessionTrace`、`Dialogue`、`conversationHistory`。
- P1：`timelineStore.test.ts` 增加 `responseAll` 断言，确保渲染字段也不回退。
- P1：`useRunTimeline` 的控制帧状态机抽成 `planRunTimelineControl()`，
  新增 `follow_pending` / `follow_idle` / `WAITING_INPUT` / 终态控制帧的回归测试。
- P1：`timeline-render-contract.md` 的措辞收窄到 `ASSISTANT_MESSAGE` 前缀快照，
  与 `mergeDeltaText` 的实现一致。
- P1：空结论消费点统一：`streamState`（父循环/运行阶段）、`stream/plans`
  （follow 结束状态）、`conversationHistory`（live 内容/空壳）、`Dialogue`（工具栏/结论区）
  都改为 `hasConclusionContent()`。
- P1：`handleTaskData` 在同一 chat 收到空 result 时保留已有非空终答。
- P1：`responseAll` 也遵守“助手正文不回退”，短快照自带更短 `responseAll` 时不会覆盖。
- P1（跨端）：`RunTimelineStreamService` / `AgentStreamResponseMapper` /
  `AgentStreamResponseVO` 补齐 `contentMode`，live 帧不再只能靠 `transient` 推断 append。

### 5.2 审计结论

- 2026-12-02 第四轮只读审计：**约定范围内（run timeline 的第 4 条）4 条止血已无
  P0/P1 实质缺口**。
- 范围外已知项：控制流会话流仍用自己的游标/退避重连；同一 requestId 的自动恢复
  没有独立入口；`useRunTimeline` 只有控制帧纯函数测试，没有 hook 级真实重连测试。

## 6. 未做

- `combineData` / `chat.tasks` / `multiAgent.tasks` 仍作为渲染适配层存在，
  尚未替换成 032 的后端完整 row projection。
- 浏览器端真实会话验收（派发子 Agent、续跑、刷新、空闲重连）待执行。
- 控制流会话流（`useConversationStream`）仍保留自己的 `lastEventSeq` 游标和
  `follow_idle` 退避重连；本次只收口了 run timeline 流。是否需要统一，待确认。
- 同一 requestId 上的 `follow_idle` 恢复没有自动重新订阅入口；当前恢复会以新 run
  出现，或依赖外层显式 `reload`。

## 7. 后续第一步：统一投影入口（已完成）

- `projectChatWithTimelineSource` 不再维护第二套投影逻辑，改为调用
  `buildSessionTimelineChat`，用 `baseChat` 复用控制流 shell（提问、附件、
  HITL tip、发送/停止状态），可见轨迹仍只由 canonical source 重建。
- 结论链统一为：canonical 终答 → 投影写回的结论 → 派生结论 → 控制流旧终答。
- 位置：`ui/src/utils/chat/sessionTimelineChat.ts`
- 验证：全量 239 个测试文件 / 2180 个测试通过，`tsc`、`eslint` 通过。
