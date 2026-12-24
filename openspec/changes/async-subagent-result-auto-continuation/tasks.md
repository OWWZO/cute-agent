## 1. 通知基础设施（domain，Phase 1）

- [ ] 1.1 `RuntimeBackgroundTask` 增加 `AtomicBoolean notificationClaimed` + `claimNotification()`（CAS，双路径共用）
- [ ] 1.2 新增 `TaskNotification` 值对象（taskId/agentId/childSessionId/agentType/description/status/result/errorMsg/totalToolUseCount/totalDurationMs/parentToolUseId/createdAt，全部内联自包含）
- [ ] 1.3 新增 `SessionNotificationHub`（静态按 session，FIFO `offer`/`drain`/`evict`，`keyFor` 回退规则仿 `SessionBackgroundTaskHub`）
- [ ] 1.4 新增 `BackgroundTaskNotificationFormatter`：对齐 ZCode `formatLocalAgentTaskNotification` XML 形状（字段英文化）、escapeXml、120k 截断 + `[truncated]`、failed summary 追加 error、usage 段按可用字段裁剪、`formatBatch` 多条 join
- [ ] 1.5 新增 `BackgroundTaskWakePort`（domain adapter/port）+ `ReactorRuntimeDependencies.getOptionalBackgroundTaskWakePort()`，端口缺失降级放行并告警

## 2. 发射侧接入（domain，Phase 2）

- [ ] 2.1 `BackgroundSubAgentExecutor` 四条完成路径（cancelled/stopped、completed、failed、异常）统一收口 `notifyCompletion(parent, task)`：claim → format → offer → `wakePort.onBackgroundTaskCompleted`（offer 先于 dispatch，保证唤醒轮第一步 drain 必拿到）
- [ ] 2.2 `TaskOutputTool` 读到终态（COMPLETED/FAILED/STOPPED）时先 `claimNotification()`：claim 失败=已自动投递（照常返回结果）；claim 成功=完成路径不会再投
- [ ] 2.3 `emitBackgroundSettlement`（SSE tool_result isFinal + stream_settle + runRegistry.end）保持现状不动；补一条注释说明其与三态分发解耦

## 3. steer 注入（domain，Phase 3）

- [ ] 3.1 `Message` 增加 `modelOnly` 字段 + `modelOnlyUserMessage` 工厂
- [ ] 3.2 `BaseAgent` 新增 `drainBackgroundTaskNotificationsIntoMemory()`：drain hub(sessionId) → formatter.formatBatch → `updateMemory(USER, ...)` 标 modelOnly；挂在步进边界 `drainPendingInjectsIntoMemory()` 之后、`step()` 之前（每步执行含第一步，三态统一入口）
- [ ] 3.3 `BaseAgent.exportWorkingMemoryDelta()` 过滤 modelOnly 消息（不进持久化投影）；compact 路径不特殊处理（当轮内存保留供模型可见）
- [ ] 3.4 单测：hub FIFO/批量/evict；formatter XML 形状/转义/120k 截断/usage 裁剪；claim CAS 幂等（完成路径与 TaskOutput 互斥双投）

## 4. 唤醒续跑（case，Phase 4）

- [ ] 4.1 新增 `SessionYieldGate`：`hasOpenQuestion` / `hasOpenApproval` / desktop control 统一门面（复用 GptQuery 入口现成谓词；desktop 谓词不存在则按 repository 状态查）
- [ ] 4.2 新增 `BackgroundTaskWakeAdapter` 实现 port：三态判活（A: registry 条目 & !turnClosed → 不派发；边界: turnClosed → 有界重试 300ms×3 后回落；B: hasOpenYield → 不派发；C: dispatchWake）
- [ ] 4.3 新增 `BackgroundTaskAutoContinuationApplicationService.dispatchWake`：逐句仿 `AskUserResumeApplicationService:108-162`——构建 AgentExecutionCommand（新 requestId、query("")、`triggerSource=background_task`、config 从 `IExecutionLedgerReadRepository` 最近 dialogue_run 解析，不可用退默认）→ begin（`AgentConcurrentRunException` 即并发仲裁，回落）→ AgentStreamProjection → launchGate.defer → `AgentExecutorSupport.execute(dispatchExecutor, "backgroundTaskWake", ...)` → `agentDispatchService.dispatch` → `completeProjectionUnlessBackgroundRunning`
- [ ] 4.4 `AgentExecutionCommand` 增加 `triggerSource` 字段（验证现有机制；prepare/账本可据此区分唤醒轮）
- [ ] 4.5 验证 prepare 节点对「普通多轮 + query=""」路径的 working_memory hydrate 行为（与普通新消息一致；唤醒轮 history 非空故 `ensureQueryMessage` 不注入空 user 消息）
- [ ] 4.6 竞态用例：唤醒 vs 用户新消息（begin 同步先行）；唤醒 vs HITL resume（RESUME_PENDING 谓词仍为真）；唤醒 vs 唤醒（第二个 begin 抛异常回落，通知由第一轮批量 drain）；收尾窗口（turnClosed 重试）
- [ ] 4.7 集成测：A 态 steer 进下一 provider 请求；B 态 resume 轮第一步注入；C 态唤醒（用户零操作收到第 2 条回复，SSE 观察者收到）

## 5. 契约更新与崩溃兜底（Phase 5）

- [ ] 5.1 `AgentDispatchTool` run_in_background=true 回包文案更新：结果完成将自动回传主 Agent 继续，`TaskOutput` 为可选主动查询
- [ ] 5.2 `TaskOutputTool` 描述同步（自动回传语义 + claim 去重说明）
- [ ] 5.3 可选：REACT_SYSTEM_PROMPT 增补后台结果自动回传说明（小改，验证后决定）
- [ ] 5.4 崩溃对账补投：新 run prepare 阶段从 `TasklistPersistencePort` 恢复的 registry 筛「终态 + 未 claim」→ format → offer → 该轮第一步 drain 交付（验证持久化字段覆盖度；不覆盖 notified 则退化为「终态即补投」+ 事后去重）
- [ ] 5.5 前端验证：`BackgroundAgentsPanel` 对 isFinal 后台 tool_result 渲染在唤醒轮场景正常（卡片 + 第 2 条回复不冲突、不重复）

## 6. 收尾验证

- [ ] 6.1 全量 ZCode 效果对照表（design.md §1 P1-P10）逐条过测
- [ ] 6.2 编译/测试受影响 Maven 模块（domain、case、app）；手工冒烟：后台派发 → 主 Agent 收尾 → 完成 → 自动第 2 轮回复
- [ ] 6.3 更新 `AGENTS.md` / `CLAUDE.md` 中相关机制描述（如存在后台任务章节）
