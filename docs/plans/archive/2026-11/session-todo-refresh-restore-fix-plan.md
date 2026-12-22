# 会话 Todo 刷新丢失修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-11-21  
状态：待确认后实施  
范围：会话级 Todo（`TodoWrite` / `TaskCreate` / `TaskUpdate`）在页面刷新、切换会话后的恢复

## 1. 现象与已确认事实

用户现象：

1. Agent 调用 Todo 工具后，输入框上方的任务进度可以正常显示。
2. 刷新页面或重新打开同一会话后，任务进度消失。

已核对的代码和数据：

- Todo 写入数据库的链路存在：
  - `TodoWriteTool` 调用 `SessionTaskListStore.replaceAll(...)`；
  - `TaskCreateTool` / `TaskUpdateTool` 调用 store 的增改方法；
  - `MyBatisTasklistPersistence` 将数据写入 `ai_agent_session_todo`；
  - `SessionTaskListStore` 重新构造时会从 `TasklistPersistencePort.loadTodos(...)` hydrate。
- 实时 SSE 链路存在：
  - `SessionTaskListPublisher.publish(...)` 发送 `session_tasks`；
  - 前端 `handleTaskData` 会把 `session_tasks` 放进 `taskList`；
  - `SessionTaskComposerBar` 从 `taskList` 中取最新快照。
- 当前数据库确实存在有效 Todo：
  - `session-1795251301759-3452` 在 `ai_agent_session_todo` 中有 4 条 `deleted=0` 记录；
  - 其中 1 条 `in_progress`、3 条 `pending`。

## 2. 根因

### 2.1 主因：刷新恢复接口不返回 Todo

`ConversationSessionBootstrapApplicationService.queryBootstrap(...)` 当前只返回：

- 历史摘要 `detail`
- 工作区文件 `files`
- 三类 HITL pending
- 末尾 turn replay（本次首屏还明确关闭）

没有读取或返回 `ai_agent_session_todo`。

相关内容：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java:87`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java:297`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionBootstrapRespVO.java:21`
- `ui/src/services/agentConversation.ts:167`

### 2.2 前端首屏没有 Todo 初始化入口

会话切换和刷新时：

- `Home` 用 `getSessionBootstrap(..., includeReplays: false)` 加载历史摘要；
- `hydrateConversationFromSummaryPage(detail)` 只生成轻量 run 壳；
- `useConversationStream` 在会话变化时先执行 `setTaskList([])`；
- 后续只从当前 conversation 的 `multiAgent.tasks` / timeline 派生任务，拿不到会话级 Todo 快照。

相关内容：

- `ui/src/pages/Home/index.tsx:783`
- `ui/src/pages/Home/index.tsx:816`
- `ui/src/components/ChatView/useConversationStream.ts:1002`
- `ui/src/components/ChatView/useConversationStream.ts:1066`

因此即使数据库有 Todo，首屏刷新也会得到空 `taskList`。

### 2.3 不应依赖历史 replay 恢复 Todo

`session_tasks` 是会话级事件，不是某一轮 run 的完整执行结果。当前首屏还明确设置了 `includeReplays: false`，历史 replay 也不是为会话 Todo 设计的。

不建议：

- 为了恢复 Todo 强制加载所有历史 turn replay；
- 从所有 Todo 工具调用中反向重放并重建当前列表；
- 把会话级 Todo 混进某一条 run 的永久时间线。

推荐把 `ai_agent_session_todo` 作为 Todo 的唯一恢复事实源，SSE 只负责实时更新。

## 3. 推荐方案

### 3.1 总体原则

- 实时链路保持不变：`session_tasks` SSE 继续驱动即时 UI。
- 恢复链路新增一份轻量 Todo 快照：会话 bootstrap 返回 `sessionTasks`。
- 前端 `taskList` 初始化时使用该快照，之后继续由实时 SSE 覆盖。
- 不新增数据库表，不迁移现有 Todo 数据。

### 3.2 后端改动

1. 在 `ConversationSessionBootstrapApplicationService` 注入 `TasklistPersistencePort`。
2. 新增只读快照构造逻辑，复用 `SessionTaskListStore.toClientSnapshot()` 的统计口径，避免前后端两套完成数/进行中数算法。
3. bootstrap 返回：

```json
{
  "listId": "session-xxx",
  "tasks": [
    {
      "id": "1",
      "subject": "...",
      "description": "...",
      "activeForm": "...",
      "status": "in_progress"
    }
  ],
  "total": 4,
  "pending": 3,
  "inProgress": 1,
  "completed": 0
}
```

4. `ConversationSessionBootstrap` 和 `ConversationSessionBootstrapRespVO` 增加 `sessionTasks` 字段。
5. Controller 的 `toBootstrapRespVO(...)` 映射该字段。
6. 读取 Todo 失败时返回空快照并记录 warn，不能让整个会话 bootstrap 失败。

建议的代码入口：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/SessionTaskListStore.java`
  - 抽出静态 `toClientSnapshot(listId, items)`，实例方法复用。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java`
  - 加载 `tasklistPersistence.loadTodos(sessionId)`。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionBootstrapRespVO.java`
  - 增加 `private Map<String, Object> sessionTasks;`。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/ConversationHistoryController.java`
  - 增加字段映射。

### 3.3 前端改动

1. `ConversationSessionBootstrap` 类型增加 `sessionTasks?: SessionTaskSnapshot | null`。
2. 增加一个转换函数，把后端快照转换成前端已有的 `session_tasks` 工具卡形态，继续复用现有 `extractSessionTaskSnapshot` / `findLatestSessionTasks`，不新增第二套 Todo 组件。
3. 在 `Home` 把 bootstrap 快照应用到当前 conversation，建议字段名为 `sessionTaskTool?: CHAT.Task`。
4. `useConversationStream`：
   - 初始化和会话切换时，优先用 `conversation.sessionTaskTool` 作为 `taskList`；
   - 从 conversation 派生任务时，如果已有实时 `session_tasks`，以实时值为准；
   - 只有在没有实时 `session_tasks` 时才回退到 bootstrap 快照。
5. `SessionTaskComposerBar` 不需要改 UI；它已经消费 `taskList`。

建议改动文件：

- `ui/src/services/agentConversation.ts`
- `ui/src/types/chat.ts`
- `ui/src/pages/Home/sessionBootstrap.ts`
- `ui/src/pages/Home/index.tsx`
- `ui/src/components/ChatView/useConversationStream.ts`

关键防回归点：

- bootstrap 响应回来时，必须再次校验当前 `sessionId`，不能把 A 会话的 Todo 写到 B 会话。
- 实时 `session_tasks` 到达后，bootstrap 快照不能覆盖实时值。
- 同一会话多轮请求共享同一份会话级 Todo；新一轮 run 不应清掉旧 Todo，除非工具明确发送了空快照。

## 4. 关于“全部完成后消失”

当前 `SessionTaskListStore.replaceAll(...)` 有一个独立行为：

- 如果传入的所有 Todo 都是 `completed`，会清空内存并持久化空列表。
- 代码：`SessionTaskListStore.java:240`
- 现有测试把该行为当作约定：`PlanModeToolsTest.java:137`

这不是本次最新会话丢 Todo 的主因，因为数据库里当前仍有 `pending/in_progress` 条目。

但它会导致另一个可观察现象：任务全部完成后刷新，任务栏也会消失。这里需要产品决策：

- 方案 A（保持现状）：全部完成后自动收起 Todo，节省输入区空间。
- 方案 B（保留最终结果）：全部完成后仍显示列表，直到用户开始新清单或显式删除。

建议本次先不改这个约定；如果用户希望“完成后仍能看到全部任务”，再单独改 `replaceAll` 和对应测试。

## 5. 次生风险：持久化失败被静默吞掉

`SessionTaskListStore` 的 `persistUpsert`、`persistDelete`、`persistReplace` 当前捕获异常后只保留内存状态，不记录日志（`SessionTaskListStore.java:287`）。

建议至少：

- 记录 `listId`、操作类型和异常摘要；
- 若未来 Todo 被定义为必须持久化的数据，再让工具返回明确的“实时显示成功但恢复保存失败”状态。

本次不建议直接把 Todo 写入失败升级为 Agent 工具失败，避免为了非执行事实打断主流程。

## 6. 测试计划

### 后端

1. `ConversationSessionBootstrapApplicationServiceTest`：
   - mock `TasklistPersistencePort.loadTodos(...)` 返回 2 条任务；
   - 断言 bootstrap 的 `sessionTasks.total=2`、状态计数正确；
   - 断言读取异常时 bootstrap 仍成功且返回空快照。
2. `SessionTaskListStore` 快照测试：
   - 覆盖 pending / in_progress / completed 三种计数；
   - 验证实例快照和静态快照结果一致。
3. 现有 `TasklistPersistenceHookTest` 继续验证 hydrate 能读回数据库记录。

### 前端

1. `sessionBootstrap.test.ts`：
   - 输入 `sessionTasks` 快照，断言生成唯一的 `session_tasks` task；
   - 断言会话 ID 不匹配时不会应用。
2. `useConversationStream` 相关测试或组件测试：
   - 没有 replay、只有 bootstrap 快照时，`taskList` 不为空；
   - 实时 `session_tasks` 到达后覆盖 bootstrap 快照；
   - 切换会话后不残留上个会话的 Todo。
3. `SessionTaskComposerBar`：
   - 快照有任务时显示“X/Y 完成”；
   - 快照为空时隐藏。

### 手工验收

1. 让 Agent 调用 `TodoWrite` 或 `TaskCreate` 创建 4 条任务。
2. 刷新页面，确认输入框上方仍显示同一份任务和状态。
3. 切换到其他会话，再切回来，确认不串数据。
4. 进入下一轮请求，确认旧 Todo 不会被新 run 无故覆盖。
5. 任务进行中、部分完成、全部完成三种状态分别验证。

## 7. 验收标准

- Todo 写入数据库后，刷新页面仍能看到同一份会话 Todo。
- 切换会话不会把 Todo 显示到错误会话。
- 实时 SSE 更新仍保持原行为。
- 不增加历史 replay 的首屏负担。
- 读取 Todo 失败只影响 Todo 区域，不影响会话详情、HITL 和工作区加载。

## 8. 明确不做

- 不为了恢复 Todo 加载所有历史 run replay。
- 不把会话级 Todo 写进 Execution Ledger 充当第二条执行事实。
- 不在本次改动中悄悄改变“全部完成后自动清空”的既有约定。
- 不修改无关的 subagent / 取消 / SendMessage 逻辑。
