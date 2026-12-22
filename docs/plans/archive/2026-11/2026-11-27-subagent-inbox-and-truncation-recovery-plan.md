---
title: 子 Agent Inbox 收口与输出截断恢复修复计划
status: implemented-pending-integration-validation
owner: wwz
created: 2026-11-27
last_reviewed: 2026-11-27
scope: Cute-agent / 子 Agent Session Inbox、ReAct 终答收口、LLM 输出上限与 LENGTH 恢复
supersedes:
superseded_by:
---

# 子 Agent Inbox 收口与输出截断恢复修复计划

> 2026-12-22 王确认免验收，直接归档。

## 背景与问题

2026-11-27 会话 `session-1795780412079-304` 的子会话 `sub_495a27f5f41349ee` 出现终答被延后、模型继续调用并最终失败的情况。账本显示：

- 一次 `finish_reason=STOP`、无工具调用的完整回答没有作为子 Agent 最终结果回传。
- Session Inbox 中存在该子会话的 `BACKGROUND_NOTIFICATION`，状态为 `CLAIMED`，`delivered_at_ms` 为空；租约过期后，查询认为它可投递，但同一 run 又无法重新认领。
- 后续模型调用达到 `finish_reason=LENGTH`，又经历恢复/空响应，最终触发后台收尾轮失败。

因此本计划依次处理 inbox 认领与 ACK、完整终答收口、有效输出上限，以及截断后的有限恢复。提高输出上限只能降低可避免的截断，不能替代状态机修复和恢复次数保护。

## 目标与非目标

### 目标

- 过期 `CLAIMED` inbox 项可被安全重新认领，不出现“显示可投递但无法领取”的死锁。
- 子 Agent 已将 inbox 内容注入并成功持久化后，正确 ACK；持久化或 run 失败时释放认领。
- 完整终答不因已消费通知的 ACK 残留而被降级为候选答复；只有确有仍在运行的后台任务时才继续等待。
- 查明 `max_tokens` 的实际生效值和 Provider/模型上限，并在支持范围内提高配置，避免盲目超过模型限制。
- 对纯文本 `finish_reason=LENGTH` 提供最多 **4 次恢复调用**；初始调用不计入这 4 次。达到上限或遇到不可恢复情形后明确失败，不继续空转。

### 非目标

- 不增加首 token 超时、主动 abort 或无依据的网络重试。
- 不把未注入模型、未持久化的后台通知直接 ACK。
- 不重放截断或不完整的工具参数 JSON。
- 不改变 `USER_STOP`、`TASK_STOP`、Provider 网络错误等其他失败原因的既有语义。
- 不因提高输出上限而移除 `finish_reason=LENGTH` 的失败识别。

## 成功标准

- 当前 run 对已过期的自身 `CLAIMED` 项能重新认领；并发认领仍由数据库行锁/条件更新保证只有一个消费者成功。
- inbox 消息仅在进入模型记忆且工作记忆持久化成功后变为 `DELIVERED`；失败路径释放 claim，消息仍可再次投递。
- `STOP + 无工具调用 + 非空完整终答` 且无真正运行中的后台任务时，子 Agent 直接完成并回传，不额外产生收尾 LLM 调用。
- 真正运行中的后台任务仍使子 Agent 保持等待；待任务终结后，其通知会被消费、持久化和 ACK，再完成收口。
- 每次 `LENGTH` 恢复都是独立 invocation，可关联到被恢复的 invocation；最多执行 4 次恢复调用，第 5 次仍截断时终态失败。
- 工具调用参数被截断时不执行半截参数，也不把它错误计入纯文本恢复预算。
- 模型有效 `max_tokens`、Provider 上限和超限行为有可核验记录；配置值不超过该模型/网关确认支持的上限。

## 实施步骤

### 1. 修复过期 CLAIMED 的认领死锁

- 统一 inbox 的“可投递”和“可认领”判断条件，消除 `hasDeliverableKind` 认为过期项可投递、`claimPending` 却排除当前 run 的不一致。
- 允许持有者 run 在租约过期后重新认领自己的项；保留行锁、租约更新和条件更新，确保并发安全。
- 子 Agent 在 inbox 内容注入后，只有工作记忆持久化成功才 ACK 为 `DELIVERED`。
- 持久化失败、异常、取消等未成功收口路径释放本 run 的 claims；不得 ACK 未注入或未持久化的通知。
- 补充数据库 Mapper/持久化集成测试，覆盖租约过期、同 run 重领、不同 run 接管、并发争抢、ACK 与 release。

### 2. 修复完整终答与后台通知的收口判断

- 将“仍有真实运行中的后台任务”与“存在待处理/已认领/已消费但未 ACK 的 inbox 通知”分开判断。
- 只在有真实运行中的、归属当前 Agent 的后台任务时进入 `WAITING_BACKGROUND`。
- 对已被 drain 并持久化的通知完成 ACK；ACK 残留不能单独推翻 `STOP` 的完整终答。
- 若通知尚未注入模型但关联后台任务已终结，先让通知进入记忆并持久化，再根据模型结果收口；不得静默丢弃结果。
- 增加子 Agent 回归测试：完整终答 + 已消费通知可直接完成；真正运行中的后台任务仍等待；未消费通知不会被提前 ACK。

### 3. 核实并调整模型输出上限

- 沿 `LLMSettings -> CuteRuntimeDependencies -> LlmRequestAssembler -> Provider Adapter` 核对实际发送的 `max_tokens` / `max_completion_tokens`，不要只根据 completion token 数推断请求参数。
- 查询当前模型、运行时模型配置和 Provider 文档/实测上限，区分项目配置、模型上限、网关上限及 Provider 实际返回的 `finish_reason`。
- 在确认兼容的范围内调高有效输出上限；优先使用模型级配置，避免对所有模型盲目设同一个过高值。
- 加测试或启动/请求诊断，验证配置确实传到请求，不被默认值、模型目录或 adapter 覆盖。
- 保留 `LENGTH` 识别与明确失败语义；提高上限只降低发生率，不视为截断问题已彻底解决。

### 4. 为纯文本 LENGTH 增加最多四次恢复保护

- 将“最多 4 次”定义为：首次 `LENGTH` 之后，最多额外发起 4 次恢复调用；每次恢复都使用新的 invocation 记录。
- 恢复仅适用于纯文本终答被 `LENGTH` 截断的情况；网络错误、用户停止、任务停止和工具执行失败仍走各自既有策略。
- 恢复提示要求模型基于已保留内容给出更短、完整的答复；不得机械重复同一段超长输出。
- 每次恢复记录 attempt/关联 invocation、结束原因和最终结果，前端能区分“恢复中”与终态失败。
- 第 4 次恢复后仍为 `LENGTH`、空响应或无有效终答时，run 以明确截断失败终止，不再被后台收尾轮重复唤起。
- 对含不完整工具调用参数的截断保持现有安全规则：不执行半截参数；不将其误当成纯文本终答恢复。
- 增加边界测试：4 次内成功、4 次均截断后失败、空恢复响应、工具参数截断、取消中断恢复、恢复 invocation 关联记录。

## 验证方式

- 运行 Session Inbox Mapper/持久化测试，证明过期 claim 可重领且并发只能有一个认领者。
- 运行子 Agent 收尾测试，覆盖“完整终答 + inbox ACK 残留”和“后台任务确实仍在运行”两种相反情况。
- 使用请求构造测试确认模型级输出上限最终传入 Provider 请求；用支持的模型/网关验证调高后的值被接受。
- 运行 ReAct 截断回归测试，证明恢复调用最多 4 次，成功即结束，耗尽后明确失败且不重复空转。
- 对比一次受控长输出的 invocation 序列、`finish_reason`、attempt 关联、run 终态及 inbox 最终状态。
- 运行受影响模块的定向 Maven 测试与 `git diff --check`；不以模拟 Provider 的通过替代 live 配置值核验。

## 结论与遗留项

已实现：

- 过期 `CLAIMED` 行允许原 run 重新认领；子 Agent 的 inbox 消费在工作记忆成功持久化后 ACK，失败时释放 claim。
- 收口判断改为检查真实运行任务和排除当前 run 的可投递消息，已消费但未 ACK 的残留不再单独阻止收口。
- 纯文本 `LENGTH`/`MAX_TOKENS` 最多额外恢复 4 次；恢复调用关闭前端流式透传并不携带工具，仍截断时明确进入原有失败终态。
- 截断工具参数继续只生成失败观测，不执行半截 JSON。

验证结果：

- `Cute-agent-domain` 的 `StreamResponseHandlerTruncationTest`、`SubAgentRunnerLifecycleTest` 定向测试通过，共 5 项。
- `git diff --check` 通过。
- `Cute-agent-app` / `Cute-agent-infrastructure` 全量编译仍被当前工作区既有接口漂移阻塞（如 `ExecutionLedgerReconcileRepository`、`SessionWorkingMemoryServiceImpl`、`RuntimeBackgroundTask` 相关测试/接口），未将这些无关问题混入本修复。

遗留：

- 仍需在统一 checkout 先解决上述既有接口漂移，再运行 Inbox Mapper、收口和新增 `ReactTruncatedToolCallTest`；当前未修改 Provider 的 `max_tokens`，因为有效值来自模型管理台/yml/provider 上限，尚无目标模型的可核验上限证据。
