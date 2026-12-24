# 会话树产物实时同步到左侧文件列表 —— 根因与根治计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-11-30
范围：`D:\Java Code\ai-agent\Cute-agent`
状态：已实施（2026-11-30）
关联现象：后台子 Agent 写完文件后，左侧文件列表不出现；刷新或重新点开才看到。

> 2026-12-16 更新：本计划中的“根会话文件事件总线 / `workspace_file` / `workspace.changed`”
> 方案已被 `2026-12-16-zcode-workspace-file-watcher-architecture-port-plan.md` 取代并移除。
> 当前文件树与预览只以文件系统 watcher 为失效源；本文仅保留为历史记录。

## 1. 现状链路（证据）

左侧文件列表有三个数据源：

1. `sessionWorkspaceFiles`：`GET /api/agent/conversation/sessions/{sessionId}/files`，
   服务端按会话聚合（`artifact_ledger_mapper.xml` 的 `artifactQueryBySessionId`）。
2. `applyLiveWorkspaceFiles`：实时 `file` 帧，来自 `useConversationStream` 的
   `readWorkspaceFileEvent`（`ui/src/utils/chat/workspaceFileEvents.ts`）。
3. 会话 chat 里的文件任务：`collectSessionFileTasks`。

子 Agent 写文件时的实际链路：

```text
WorkspaceWriteTool / WorkspaceEditTool
  -> WorkspaceFileRegistration.registerLocalFile
       -> agentContext.getPrinter().send("file", payload)
            -> WorkspaceFileEventPrinter
                 -> childPrinter（子会话自己的流）
                 -> parentPrinter（父 run 的流）   <-- 问题在这里
```

`WorkspaceFileEventPrinter` 是唯一的跨会话中继点
（`Cute-agent-domain/.../runtime/subagent/WorkspaceFileEventPrinter.java`），
它在 `SubAgentRunner.runClaimed` 里被包装（`SubAgentRunner.java:379`）。

## 2. 为什么后台 / 嵌套会丢

### 2.1 后台子 Agent：父 run 已经收尾

中继目标是 `parentContext.getPrinter()`，也就是**父 run 的投影流**。后台子 Agent
启动后父 run 立刻收尾，浏览器已经不再读那条流；中继帧即使写进投影缓冲，也没有
观察者消费。左侧列表因此收不到。

### 2.2 嵌套子 Agent：中继到了错误的父流

子 Agent 还能再派发子 Agent。第二层运行时 `parentContext` 是**子 Agent 上下文**，
它的 printer 是子会话流，不是根会话流。于是孙 Agent 的 `file` 帧被中继到子会话流：

- 只有打开该子 Agent 面板时才可能被消费；
- 根会话的文件列表永远收不到。

### 2.3 服务端聚合清单也只覆盖一层

`artifactQueryBySessionId` 的三个 UNION 分支分别覆盖：

1. 本会话 run 的产物；
2. `parent_tool_call_id` + `sub_agent_id` 关联到本会话工具调用的产物；
3. `parent_session_id = 本会话` 的**直接子会话**产物。

两层以上嵌套不在覆盖范围内。所以“实时丢”和“兜底也漏”是同一类作用域问题。

### 2.4 结论

现在“实时出现在左侧列表”只在一个很窄的条件下成立：

```text
前台子 Agent + 只有一层 + 父 run 还在跑
```

后台、多层嵌套、父 run 已收尾，全都会丢。

### 2.5 为什么现在会「follow_idle → 关连接 → 1 秒重连」

这条端点最初是按 **run 观察**设计的，不是按会话观察：

```text
GET /api/agent/session/{id}/stream
  -> authorizeAndAttach
       有活跃 run   -> attach 到该 run 的投影
       没有活跃 run -> 返回 IDLE
  -> IDLE 时：发 follow_idle，然后 complete 连接
```

客户端据此判断“这一轮已经结束”，再用账本回放补齐结果
（`useConversationStream.applyFollowIdleReplay`）。

后来后台任务需要一个“run 结束后还能收控制帧”的通道
（`run_wake` / `background_task_settled`），复用了同一条端点：

```text
ensureBackgroundControlStream
  -> 收到 follow_idle
  -> handleClose 里 sawAnyFrame=true
  -> 1 秒后重连
```

于是空闲期就变成了 1Hz 的“建连 → follow_idle → 断开 → 再建连”循环。
这不是有意设计的轮询，而是**把 run 观察流当成会话观察流用**的副作用；
文件事件如果正好落在这 1 秒空窗里就会丢。

## 3. 目标契约

```text
会话树内任一 Agent 登记 workspace 产物
  -> 直接发布到「根会话」的会话级事件总线
  -> 左侧文件列表实时 upsert

账本 /files 只做最终一致兜底（重连、漏帧、历史数据）
```

关键点：**产物归属用根会话，不用父 run**。产物本来就已经按根会话作用域登记
（`fileScopeId = rootSessionId`，见 2026-11-27 的产物作用域修复），事件也应该
走同一个作用域。

## 4. 现成能力（不需要新造轮子）

- 会话级事件总线：`AgentSessionEventBus.publish(sessionId, frame)`；
- HTTP 端点：`GET /api/agent/session/{sessionId}/stream`
  （`AgentSessionStreamController`）；
- 前端常驻控制流：`useConversationStream.ensureBackgroundControlStream`
  已经订阅这个端点，用来收 `background_task_settled` / `run_wake`，断线会重连；
- 同款模式先例：`BackgroundTaskUiSettlementAdapter`
  （domain port -> case adapter -> `agentSessionEventBus.publish`）。

也就是说，需要的通道和消费端都已经存在，缺的只是“把文件事件发布到根会话总线”。

## 5. 方案对比

### 方案 A：前端定时轮询 `/files`

- 优点：改动最小，天然覆盖任意深度。
- 缺点：不是实时（至少一个轮询周期），请求随会话数增长；子 Agent 高频写文件时
  会放大服务端压力。
- 定位：只适合做兜底，不适合做主路径。

### 方案 B：前端给每个子会话单独开 SSE

- 优点：事件天然按子会话隔离。
- 缺点：连接数随会话树增长；要在子 Agent 动态创建/销毁时维护连接生命周期；
  与“左侧是根会话视图”这个语义不匹配。

### 方案 C：根会话事件总线（推荐）

- 一条连接覆盖整棵树（任意深度、前台/后台）；
- 与现有 `background_task_settled` / `run_wake` 同一条通道，复用重连逻辑；
- 事件按 `rootSessionId` 发布，天然与产物作用域一致。

### 方案 D：数据库 CDC / 消息队列

- 正确但过重，当前规模不需要。

## 6. 实施步骤

### P0：后端把子 Agent 的文件事件发布到根会话总线

1. 新增 domain 端口（`Cute-agent-domain/.../adapter/port`）：

```java
public interface WorkspaceFileUiEventPort {
    void publish(String rootSessionId, Map<String, Object> resultMap);
}
```

2. case 层适配器（与 `BackgroundTaskUiSettlementAdapter` 同构）：

```java
agentSessionEventBus.publish(rootSessionId, AgentSessionStreamFrame.builder()
        .packageType("workspace_file")
        .eventType("workspace.file")
        .resultMap(resultMap)      // 含 messageType=file / fileInfo / workspaceOnly / 身份字段
        .finished(false)
        .build());
```

3. 注册进 `CuteRuntimeDependencies`（可选端口，缺失时降级为现有行为），
   在 `CuteRuntimeAutoConfiguration` 装配。

4. `WorkspaceFileEventPrinter` 改为：

```text
childPrinter.send(...)                       // 子会话自己的流保持不变
fileEventPort.publish(rootSessionId, payload) // 替代 parentPrinter
```

`rootSessionId` 取 `SubAgentContextFactory.rootSessionId(parentContext)`，
空时回退 `fileScopeId()`。

### P1：前端消费新帧

1. `useConversationStream.ensureBackgroundControlStream` 的 `handleMessage`：
   把 `workspace_file` 加入可消费帧集合，用 `readWorkspaceFileEvent(data)` 解析，
   调 `onWorkspaceFilesChanged(rootSessionId || sessionId, files)`。
2. 控制流改为**会话挂载即建立**，不再只在 root result 收尾时打开：
   打开历史会话、刷新页面、从会话树切进来时都要建立；沿用现有重连与游标逻辑。
3. 合并沿用 `mergeWorkspaceFiles`（按 `resourceKey/relativePath` 去重），
   重复帧幂等。

#### P1.1 空闲不再关连接（已定）

给观察流加 `keepAlive=true`，**只用于后台控制流**：

- 服务端空闲时仍发 `follow_idle`（告诉客户端“当前没有活跃 run”），
  但**不 complete 连接**，只保留心跳；
- 后续任何 `workspace_file` 帧都能即时送达，不再有 1 秒空窗；
- 主对话流保持原语义（`follow_idle` 后关闭），因为它的
  `applyFollowIdleReplay` 依赖“这一轮结束”来收口。

### P2：直接移除父流中继（已定，不做双发过渡）

删除 `WorkspaceFileEventPrinter` 对 `parentPrinter` 的依赖
（构造参数与 `wrap` 签名同步收敛）。子 Agent 的 `file` 帧只走
`childPrinter`（子会话自己的流）和根会话总线，不再进入父 run 流。

注意：主 Agent 自己的 `file` 事件仍走自己的 run 流，行为不变（时间线文件卡）。

### P3：兜底与恢复

1. 控制流重连成功后，强制拉一次 `/files` 与服务端对齐（漏帧补偿）。
2. 切会话、run 终态、点击文件时已有刷新逻辑保留（含 2026-11-29 的
   “先等权威刷新再判定”修复）。
3. 事件帧不带 `eventSeq`，不进回放缓冲；漏帧只能靠 P3.1 对齐，这是明确取舍。

### P4：测试与文档

- 后端单测：子 Agent 登记产物后，`rootSessionId` 上收到 `workspace_file` 帧；
  两层嵌套同样发布到根会话；主 Agent 不发该帧。
- 前端单测：控制流收到 `workspace_file` 帧后，文件列表按 key upsert；
  重复帧幂等；未知 `packageType` 不影响其它帧。
- 文档：`docs/reference/event-catalog.md` 增加 `workspace_file`；
  `docs/architecture/timeline-render-contract.md` 或工具 UI 文档补充
  “产物实时同步契约”；`docs/reference/test-suite-map.md` 登记新测试。

### P5（可选，建议同期做）：`/files` 聚合覆盖整棵树

把 `artifactQueryBySessionId` 的跨会话分支改成 `root_session_id = 根会话` 等值查询，
覆盖整棵会话树。这样兜底清单与实时事件的作用域完全一致，深层嵌套也不会漏，
同时命中现有的 `idx_dialogue_session_root`，不引入无索引的父链扫描。

## 7. 验收标准

1. 后台子 Agent 写文件：左侧列表在 1 秒内出现，无需刷新。
2. 前台子 Agent 写文件：同样实时出现。
3. 两层嵌套子 Agent 写文件：根会话左侧列表实时出现。
4. 列表里点开刚出现的文件：直接可预览（不再出现“不在会话产物中”）。
5. 断线 5 秒后恢复：列表与服务端 `/files` 对齐，不丢文件。
6. 主 Agent 写文件：时间线文件卡与左侧列表行为不变。
7. 同一文件被多次写入：列表只有一个条目，URL/大小为最新。

## 8. 风险与兼容

- `rootSessionId` 必须传对；空值回退 `sessionId`，再回退 `fileScopeId()`。
- 帧不带序号，断线期间会丢；必须保留 P3 的 `/files` 对齐。
- 空闲观察流不关闭后，每个打开的会话会长期持有一条 SSE；已有心跳与重连机制，
  成本可控，但需要在连接数监控里能看到。
- P2 直接删除父流中继属于行为变更，落地时必须同时验证前台子 Agent、
  后台子 Agent 和两层嵌套三条路径。
- 工作区已有并行改动，实施时只动本计划涉及的文件，不覆盖、不回滚。

## 9. 明确不做

- 不用前端轮询作为主路径。
- 不为每个子会话单独维护 SSE 连接。
- 不引入消息队列 / CDC。
- 不改主 Agent 的 `file` 事件语义。
- 不在本计划里改动产物 URL 生成规则（作用域已由 2026-11-27 计划统一）。

## 10. 实施记录（2026-11-30）

### 后端

- 新增 `WorkspaceFileUiEventPort`（domain）与 `WorkspaceFileUiEventAdapter`（case），
  发布 `packageType=workspace_file` / `eventType=workspace.file` 的根会话控制帧。
- `CuteRuntimeDependencies` 增加可选端口；`CuteRuntimeAutoConfiguration` 装配。
- `WorkspaceFileEventPrinter` 删除“把子 Agent 文件事件额外中继到父 run 流”的逻辑：
  隔离模式只写子会话流；透传回退模式仍按原行为写父流（否则子 Agent 事件不可见）。
  两种模式都同时发布到根会话总线；`SubAgentRunner` 用根会话 ID（空时回退 `fileScopeId()`）发布。
- `AgentSessionStreamHub.open` 增加 `keepAlive`：空闲发 `follow_idle` 但不 complete，
  `completeSession` 不关闭常驻控制流；控制器增加 `keepAlive` 参数。
- `AgentRunFollowApplicationService` 拆分 `authorizeSession` / `notifyIdle`，
  常驻控制流只做会话授权，不挂 run 投影、不回放时间线。
- `artifactQueryBySessionId` 改为 `root_session_id = 根会话` 等值查询，
  `/files` 兜底覆盖任意深度嵌套，并复用现有 `idx_dialogue_session_root`。
  历史行若 `root_session_id` 为空，与现有 `querySessionsByRootId` 的“自己即根”降级语义一致。

### 前端

- `useConversationStream`：
  - 会话有内容、且首条消息已被 POST 接受（session 行已落库）后才建立常驻控制流；
    空会话和「刚点新建、首条 POST 在飞」的草稿会话都不发请求；
  - 控制流 URL 带 `keepAlive=true`；
  - 控制流、主对话流、续跑流、发送流统一消费 `workspace_file`；
  - 控制流每次建连成功后调用 `onWorkspaceFilesSync` 强制 `/files` 对齐。
- 修复「新建会话发首条消息弹出『当前会话不存在』」：控制流原先按
  `chatList.length > 0` 建连，乐观消息一出现就早于 POST 落库，建连回调里的
  `GET /files` 被鉴权拒绝并触发全局 toast。现在用 `unpersistedSessionIdsRef`
  标记前端草稿会话，POST 成功后才删标记并允许建流。
- `GET /files` 属于后台对齐读取，axios 请求带 `silent: true`：失败由调用方落空清单，
  不再弹全局错误 toast（真正的前台操作仍走原有提示）。
- 控制流鉴权失败时静默关闭、不发 `follow_idle`，避免前端把“收到帧后关闭”误判为
  空闲断线并进入 1 秒重连；首个 run 收口后由 settle 路径重新建立。
- `ChatView` / `Home` 新增 `onWorkspaceFilesSync` 并接 `loadSessionWorkspaceFiles(sessionId, true)`。

### 验证

- `mvn -q -pl Cute-agent-domain -am test -Dtest=WorkspaceFileEventPrinterTest` 通过。
- `mvn -q -pl Cute-agent-case -am test -Dtest=WorkspaceFileUiEventAdapterTest` 通过。
- `mvn -q -pl Cute-agent-domain -am test` 与 `mvn -q -pl Cute-agent-case test` 全量通过。
- `mvn -q -pl Cute-agent-app -am compile -DskipTests` 通过。
- `pnpm exec tsc -b` 通过；`pnpm test` 236 文件 / 2124 用例全过；定向 eslint 无 error。
- `AgentSessionStreamHubTest` 已补 keepAlive 用例，但 `Cute-agent-app` 测试编译仍被
  既有 `ExecutionLedgerFixtureFactory` / `ResponsesHitlResumeIntegrationTest`
  缺少新 DAO 方法的无关问题阻塞，本轮未修改。

## 11. 2026-12-08 补记

- `Home.applyLiveWorkspaceFiles` 在本地即时 upsert 后，按会话做 250ms 防抖，
  再强制拉一次根会话树 `/files` 权威清单；文件事件载荷不完整或漏帧时仍能收敛。
- `resolveWorkspaceFileByPathWithRefresh` 增加有界重试参数；文件 chip 打开入口
  使用 3 次 × 180ms，避免产物索引晚一拍就误报“文件不存在”。
- `write` 工具点文件名 chip 时，`buildToolPreviewSource` 把入参正文作为
  `fallbackContent`，索引未就绪也能立即看到刚写入的内容。
- 后端未改表、SQL 或协议：`WorkspaceFileEventPrinter` 的根会话总线与
  `artifactQueryBySessionId` 的 `root_session_id` 聚合已覆盖本需求。
