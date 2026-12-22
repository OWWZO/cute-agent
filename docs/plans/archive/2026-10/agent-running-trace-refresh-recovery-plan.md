# Agent 运行中刷新后轨迹恢复修复计划书

> 2026-12-22 王确认免验收，直接归档。

- 状态：代码实现完成；浏览器验收待后端环境
- 日期：2026-10-02
- 影响范围：`ui` 会话恢复主链路；后端只补充运行中 replay 的契约测试，原则上不改数据库结构
- 目标：交给实现 Agent 后可以按本文完成实现、测试和验收

## 1. 问题定义

当前 Agent 正在执行时，用户刷新浏览器页面，页面能够重新进入正在运行的会话，但刷新前已经显示过的计划、思考、工具调用和工具结果会消失。刷新之后产生的新事件仍可能继续显示；等 Agent 完整结束后，完整轨迹又会出现。

期望行为：

1. Agent 已经产生至少一条轨迹事件后刷新页面。
2. 页面恢复时，刷新前已经落盘的轨迹仍然存在。
3. 刷新后产生的新 SSE 事件继续追加到同一个 run，不重复、不覆盖。
4. 不重新提交用户问题，不创建第二个 Agent run。
5. Agent 在 replay 请求期间结束时，页面正确收口为 SUCCESS、FAILED、STOPPED、TIMEOUT 或 WAITING_INPUT。
6. 已完成历史会话的按需回放、分页和已有 HITL 恢复行为不回归。

## 2. 已定位的根因

### 2.1 刷新入口只恢复摘要壳

刷新后的首页会请求 session summary，然后调用：

- `ui/src/pages/Home/index.tsx:375-386`
- `ui/src/utils/conversationHistory.ts:52-60`

`hydrateConversationFromSummaryPage` 的设计是只创建轻量 run shell，不消费 replay frames。运行中的 run 会被初始化为：

- `loading: true`
- `multiAgent.tasks: []`
- `timeline: []`
- `replayLoaded: false`

因此刷新后的 React 状态中没有任何旧轨迹。

### 2.2 follow SSE 从旧游标继续，不会补历史事件

前端会把当前会话的 `lastEventSeq` 写入 `sessionStorage`：

- `ui/src/utils/activeRunStorage.ts:97-145`
- `ui/src/components/ChatView/useConversationStream.ts:865-878`

刷新后 follow 使用这个游标连接：

- `ui/src/components/ChatView/useConversationStream.ts:1465-1468`
- `ui/src/components/ChatView/useConversationStream.ts:2814-2817`

后端 follow 只调用 `replayAfter(lastEventSeq)`，并过滤掉 `eventSeq <= lastEventSeq` 的帧：

- `Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunFollowApplicationService.java:71-103`
- `Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentResponseProjectionStream.java:228-240`

所以旧帧既没有从历史 replay 注入，也不会通过 SSE 再发一次。

### 2.3 运行中的 run 没有可用的手动 replay 入口

当前 replay disclosure 会主动隐藏 `chat.loading` 的 run：

- `ui/src/components/Dialogue/ReplayDisclosure.tsx:141-147`
- `ui/src/components/Dialogue/index.tsx:254-266`

因此运行中刷新后，用户也无法手动点击“展开回放”来补齐旧轨迹。

### 2.4 为什么 Agent 结束后又能看到完整轨迹

当 follow 收到 `follow_idle` 后，已有代码会调用当前 run 的 replay 接口，并用 `mergeRunReplayIntoConversation` 合并：

- `ui/src/components/ChatView/useConversationStream.ts:1027-1043`
- `ui/src/components/ChatView/useConversationStream.ts:630-660`

这正好解释了“只有会话完整结束时才能看到完整轨迹”。

### 2.5 后端已经具备可复用的 replay 基础

当前 run replay 接口没有要求 run 必须是终态：

- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java:101-127`

它会读取当前 Execution Ledger 中已落盘的 run、LLM invocation、tool invocation 和 artifact：

- `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java:41-67`

因此本问题的第一修复方向应是把已有 replay 接入 RUNNING 会话恢复，而不是重新设计持久化表或重新发送用户请求。

## 3. 修复原则

1. **先用 Execution Ledger replay 补齐已落盘历史，再用 SSE follow 接收新增事件。**
2. 保留当前 `lastEventSeq`，不能只把游标重置为 0。
3. 不重新调用 Agent query，不创建第二个 run。
4. 不把完整 replay 塞回 session summary 接口，继续保持摘要分页的轻量语义。
5. 不新增数据库表，不接回旧 `ai_agent_message*` 或 transcript 表。
6. replay 合并必须按 `requestId` 定位 run，并复用现有 `combineData`、`hydrateRunReplay`、`mergeRunReplayIntoConversation`。
7. replay 请求失败时仍允许 follow 继续运行，不能把任务错误收口为失败。
8. 实现必须兼容当前工作区已有未提交改动，不得回退或覆盖无关文件。

## 4. 实现任务拆分

### P0：建立基线和复现

1. 实现 Agent 开始前检查 `git status --short`，记录已有未提交文件。
2. 使用现有测试确认前端基线：

   ```bash
   cd ui
   pnpm test --run src/pages/Home/sessionBootstrap.test.ts src/utils/conversationHistory.test.ts src/components/ChatView/useConversationStream.test.ts
   ```

3. 使用真实或 mock API 复现以下最小场景：

   - 运行中收到至少一条 `tool_call` 或 `plan`。
   - 保存当前 `lastEventSeq`。
   - 模拟刷新并重新 hydrate session summary。
   - 断言旧轨迹为空，确认回归测试确实能捕获当前 bug。

4. 记录后端测试当前基线问题。当前工作区已有测试 fixture 与 DAO 接口不一致，可能出现 `AbstractMethodError` / `NoSuchMethodError`，不要把它误判成此次功能修改造成的问题。

### P1：补充前端回归测试

优先选择纯函数或可注入 replay loader 的测试 seam，避免只测试单个渲染组件。

需要覆盖：

1. `RUNNING` run 的 replay frames hydrate 后：

   - `loading` 仍为 `true`。
   - `multiAgent.tasks`、`tasks` 或 `timeline` 保留 replay 内容。
   - run 状态仍为 `RUNNING`。

2. summary shell 加载后自动补 replay：

   - replay loader 使用 requestId 调用一次。
   - replay 结果替换同 requestId 的 shell。
   - 其它历史 run 顺序和对象状态不被覆盖。

3. replay 与后续 SSE 重叠时不产生重复卡片：

   - 同一 `taskId + messageId + messageType` 的事件应合并或原位更新。
   - 不得出现重复的工具调用卡片。
   - 不得重复追加最终结论。

4. replay 返回终态时不再启动无意义的 follow；replay 返回 RUNNING 时继续 follow。

5. replay 请求失败时保留 RUNNING 状态并允许 follow 继续。

建议补充或调整的测试文件：

- `ui/src/utils/conversationHistory.test.ts`
- `ui/src/components/ChatView/useConversationStream.test.ts`
- 如需抽出刷新编排纯函数，再补 `ui/src/pages/Home/sessionBootstrap.test.ts`

### P2：实现刷新恢复补 replay

在 `Home` 的两个历史入口统一接入：

1. 首次页面 bootstrap：

   - `getSessionDetail` 返回 summary 后先 hydrate shell。
   - 找到仍为 `RUNNING` 且有 `requestId` 的当前 run。
   - 调用已有 `conversationHistoryApi.getRunReplay(requestId)`。
   - 使用 `mergeRunReplayIntoConversation` 合并 replay。
   - 再执行 `restoreHitlForSession`，最后提交 `currentConversation`。

2. 用户从侧边栏打开服务端会话：

   - 与首次 bootstrap 使用同一套恢复函数，避免两条路径行为不一致。
   - 已在内存中拥有实时完整快照的本地会话不要被旧 summary 覆盖。

3. replay 请求去重：

   - 继续使用 requestId 或 `sessionId::requestId` 作为 in-flight key。
   - 同一 run 同时触发多个恢复请求时只保留一个 HTTP 请求。

4. 恢复与 follow 的时序必须固定为：

   ```text
   session summary
       -> hydrate summary shell
       -> replay RUNNING run from ledger
       -> commit replayed conversation
       -> useConversationStream detects RUNNING
       -> follow SSE from existing lastEventSeq
   ```

5. 不要在此处将 `lastEventSeq` 清零。历史事实由 replay 补，增量事实由 follow 补。

6. 如果 replay 返回时 run 已经终态：

   - 直接以 replay 返回的终态 hydrate。
   - 不要重复创建 query 或 follow。

7. 如果 replay 接口失败：

   - 保留当前 RUNNING shell。
   - 继续现有 follow 重连逻辑。
   - 输出带 requestId 的可定位日志。

### P3：后端 replay 契约测试和必要的边界修复

原则上不修改后端生产逻辑，先验证现有接口是否满足运行中 replay：

1. 构造一个 `STATUS_RUNNING` 的 run。
2. 为该 run 写入至少一条已完成 LLM invocation 和一条已完成 tool invocation。
3. 调用 `/api/agent/conversation/runs/{requestId}/replay` 对应的 controller/service。
4. 断言：

   - 返回成功。
   - replay frames 非空。
   - 包含已经完成的工具过程事件。
   - 返回状态仍是 `RUNNING`。
   - 不要求 `finishedAt` 或最终结论必须存在。

5. 如果发现运行中的账本事实无法被读取，再针对具体缺失点修复 recorder/DAO/projector。不要因为该问题引入第二套 transcript 持久化。

建议测试位置：

- `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`
- 或新增 `ConversationHistoryReplayServiceTest.java`

注意：当前已有 `ExecutionLedgerFixtureFactory` 与 `IDialogueRunLedgerDao` 的在途接口变更不一致，若测试仍然在 setup 阶段报 `AbstractMethodError`，先记录并隔离该基线问题，不能通过修改无关 fixture 掩盖本次回归。

### P4：验证和清理

1. 运行前端聚焦测试。
2. 运行 `pnpm build`，确认 TypeScript 类型和生产构建通过。
3. 运行 `pnpm lint`，确认新增代码没有 lint 问题。
4. 运行后端单测或至少运行 replay 相关测试；若被既有 fixture 阻断，在交付说明中保留完整错误信息。
5. 做一次真实浏览器验收：运行 Agent，产生多个轨迹事件，刷新页面，观察轨迹是否保留并继续增长。
6. 检查是否残留临时 debug 日志、临时 fixture 或临时脚本。

## 5. 验收标准

### 必须通过

- 刷新前已有的计划事件仍显示。
- 刷新前已有的 `tool_call`、`tool_result`、`tool_thought`、`llm_reasoning` 和子 Agent 进度仍显示。
- 刷新后新增事件可以继续追加。
- 同一工具不会因为 replay + SSE 重叠而显示两张卡。
- 最终结论不会显示两次。
- 不会因为刷新而创建第二个 run。
- Agent 仍为 RUNNING 时页面不会错误显示 SUCCESS 或 FAILED。
- Agent 在 replay 期间结束时页面可以正常收口。
- 已完成历史会话的按需 replay 仍然可用。
- HITL 等待状态和 resume 流程不回归。

### 不接受的实现

- 只把 `lastEventSeq` 设置成 0。
- 刷新时重新提交用户原始问题。
- 把所有 session detail 改成每次都携带完整 replay frames。
- 把运行事实写入旧消息表或新增另一套 transcript 账本。
- 只修改 UI 显示，让空轨迹看起来像有内容，但没有真实 replay 数据。

## 6. 预计修改文件

优先限制在以下文件：

- `ui/src/pages/Home/index.tsx`
- `ui/src/pages/Home/sessionBootstrap.ts`，如需要抽出可测试的恢复编排
- `ui/src/utils/conversationHistory.ts`
- `ui/src/utils/conversationHistory.test.ts`
- `ui/src/components/ChatView/useConversationStream.test.ts`
- `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java` 或新增 replay 测试

只有在测试证明运行中 replay 的账本事实确实缺失时，才扩大到后端生产代码。预计不需要修改 schema、Mapper XML 或前端 SSE 协议。

## 7. 给实现 Agent 的执行指令

1. 先阅读根目录 `CLAUDE.md`、`ui/CLAUDE.md` 和本计划书。
2. 执行 `git status --short`，保留现有用户改动。
3. 先写回归测试并确认当前版本能失败，再实现修复。
4. 实现完成后按 P4 顺序执行测试、构建和 lint。
5. 最终报告必须包含：修改文件、根因对应关系、测试命令及结果、无法执行的测试和剩余风险。
