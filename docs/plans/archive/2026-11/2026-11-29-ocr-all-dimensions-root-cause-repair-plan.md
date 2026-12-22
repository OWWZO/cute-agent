---
title: 2026-11-29 Open Code Review 全维度根因修复计划
status: completed
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: Cute-agent 当前未提交改动的 Open Code Review 全维度审核结果
source_review: [.ocr-review/worktree-20261129-current.json, .ocr-review/worktree-20261129-rerun.json, .ocr-review/commits-20261125-to-20261128.md]
related_plan: docs/plans/archive/2026-11/2026-11-29-ocr-reviewed-defect-repair-plan.md
---

# 2026-11-29 Open Code Review 全维度根因修复计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 计划目的

本计划针对 Open Code Review 对当前工作区未提交改动返回的全部类别意见，而不是只处理 `bug` 类意见。

第一轮针对当前未提交工作区的 OCR 返回了 `254` 条意见；第二轮针对
2026-11-25 至 2026-11-28 提交的 OCR 返回了 `113` 条原始意见。两轮报告存在
重复、同一问题的不同定位，以及 OCR 自我更正，因此本计划不把 `367` 条简单相加，
而是按根因合并后实施。

| 类别 | 原始数量 | 本计划处理方式 |
| --- | ---: | --- |
| Bug | 167 + 84 | 按根因合并，优先处理数据丢失、错误状态和错误结论 |
| 可维护性 | 32 + 6 | 删除死逻辑，统一状态、事件和错误处理入口 |
| 风格 | 17 + 4 | 只修影响可读性、无障碍或约定一致性的项目 |
| 其他设计问题 | 16 + 10 | 先确认契约，再决定修复或记录为设计决策 |
| 性能 | 8 + 2 | 优先减少重复 SQL、首屏阻塞和无意义回放请求 |
| 安全 | 3 + 5 | 先处理敏感日志、路径越界和权限解析失败开放问题 |
| 文档 | 9 + 2 | 修复文档检查脚本、依赖约束和运行前提 |
| 测试 | 2 | 让测试覆盖新的构造函数、Inbox 和真实失败路径 |

本计划不把 OCR 意见直接当作事实。每项实施前都必须满足：

1. 当前源码中存在明确触发路径；
2. 能说明用户、数据、性能或维护成本上的影响；
3. 能设计至少一个针对性的验证；
4. 如果只是风格偏好或产品取舍，先记录决策，不直接改代码。

## 2. 审核边界

### 2.1 已知审核限制

- OCR 状态为 `partial`，有 `16` 个分组没有完整完成；
- OCR 工具自身出现 `83` 次搜索或文件读取失败；
- 因此本计划不是“所有文件都已无遗漏”的证明；
- OCR 后续已经撤回的意见不进入修复范围；
- 当前工作区已有大量未提交改动，实施时不得 `reset`、`checkout`、`stash` 或覆盖既有修改；
- 每批开始前记录该批涉及文件的基线，避免把已有改动误认为本批产生的改动；
- 不提交、不推送、不创建分支。

### 2.2 明确不作为缺陷修复的意见

以下意见已经被 OCR 自己撤回或人工确认不成立：

- `ContextMeter.tsx` 中 `React.CSSProperties` 导致 TypeScript 编译失败；实际 `tsc -b` 已通过；
- `useConversationStream.ts:606` 的事件更新丢失；`combineData` 会原地修改 chat；
- `loadHistory: false` 导致当前 run 没有回放；hook 有专用 `loadRun` 路径；
- `subscribeSessionRunSubmitted` 使用错误事件通道；当前区分是有意设计；
- WebFetch cache hit 泄漏 HALF_OPEN probe；缓存命中不会经过 loader；
- E2B scope 重建时重新上传本地文件；scope 变化后的完整推送是预期行为；
- 504 响应或 middleware done 日志缺失；属于 OCR 误判；
- `produced_paths` 是独立并发问题；它已经合并到“超时线程仍继续运行”的主问题；
- `user_sandbox_manager.py` 的 loguru 日志高频性能问题；OCR 已撤回。

### 2.3 第二轮 OCR 的复核结论

第二轮报告标记为 `Review partially complete: 113 finding(s); 23 of 147 selected
item(s) failed`。它不能作为 147 个文件全部审完的证明，但其中多数意见有明确文件、
触发条件和代码路径。复核后的合并结果如下：

| 第二轮意见 | 处理结论 | 合并位置 |
| --- | --- | --- |
| LLM fallback 丢失 usage、超时后仍可能重试、provider cause 泄漏、脱敏顺序 | 采纳，但不照搬“只保存 withTimeout 返回值”的错误解释 | 批次二 |
| stopped 结果空值、停止语义被当失败、停止通知提前关流、补投状态错误 | 采纳，统一放入终态收口 | 批次一 |
| child/tool item identity、MCP progress 不带同一 itemId、Spring AI null id | 采纳，统一放入事件身份契约 | 批次三 |
| GetData 限制、失败语义、多个查询结果、CSV 公式注入 | 采纳，作为一次数据查询边界治理 | 批次四 |
| E2B lease、timeout floor、hashless 比较、冲突覆盖、删除竞态、context 淘汰 | 采纳，但冲突必须阻止覆盖和错误登记产物 | 批次四 |
| skillLibraryRoot、code execution 实例状态、workspace 关闭时工具注册 | 采纳，作为权限和执行作用域治理 | 批次三、四 |
| `SessionTaskListStore` 预写内存、回滚顺序、持久化接口契约 | 采纳，采用“持久化成功后原子发布内存快照” | 批次五 |
| data-analysis `isinstance`、常量 measure、非法 measure_type、调试入口 | 采纳，作为技能运行质量收口 | 批次五 |
| Read/Edit 失败展示、fallback 行号、tool catalog、导航和 rAF | 采纳，作为前端状态与可维护性收口 | 批次五 |
| `ApiMode`、detail source 必然并入 file tab、reasoning delta 丢失、cache usage 遮蔽 | 已复核不成立，不修 | 不进入计划 |
| “withTimeout 返回值丢弃必然导致无超时”“SKILL_NOT_FOUND 会泄漏 sandbox”“WebFetch 相关猜测” | OCR 已自我更正或证据不足，不修 | 不进入计划 |

第二轮新增的 `jd_review_collector_drission_5cols.py` 采集脚本问题属于独立脚本，
不属于 Cute-agent 主运行链路。若该脚本确实在本仓库交付范围内，按批次五的“外部脚本
质量”小节处理；否则只记录，不把它混入 Agent 运行时修复。

## 3. 根因总览

本次意见并不是二百多个互不相关的小问题，主要可以归并为以下六个根因：

| 根因 | 表现 | 根治方向 |
| --- | --- | --- |
| Inbox 生命周期没有唯一管理者 | 用户消息被当通知、ACK 太早、失败不释放、重复投递 | 建立 Inbox delivery coordinator 和明确状态机 |
| 身份、文件作用域、执行作用域混用 | 子 Agent 文件或远程执行状态互相污染 | 显式区分 run、session、file scope、execution scope |
| 异步链路依赖 ThreadLocal 和隐式上下文 | LLM chunk、重试和失败诊断丢失或串请求 | 使用显式 invocation context |
| 实时事件、回放事件和旧 resultMap 多套契约并存 | 子 Agent 覆盖主结论、前端大量 fallback | 统一 TimelineEvent 契约和唯一投影入口 |
| 各模块自行维护状态终态 | 迟到 running 覆盖终态、重复结算 | 统一终态枚举和合法迁移 |
| 质量规则缺少工程门禁 | 重复 SQL、死代码、过期脚本、重复 helper | 增加测试、检查脚本和轻量静态门禁 |
| 持久化与内存状态不是一个原子快照 | UI 读到未提交任务，失败回滚后顺序或内容改变 | 先持久化、后发布不可变有序快照 |
| 同步冲突被降级成 warning | 本地文件被覆盖、外部文件被冒充为本次产物 | 三方基线判冲突，保留双方并阻止自动覆盖 |
| 工具和技能契约漂移 | 前端展示不存在的工具、技能脚本运行时才崩溃 | 单一目录源、契约测试和可重复模板构建 |

## 4. 目标与非目标

### 4.1 目标

- Inbox 消息不丢失、不重复 ACK、不因失败长期卡在 `CLAIMED`；
- 父子 Agent 的文件共享和远程执行隔离有清晰、可测试的边界；
- LLM 流式、重试、取消和失败诊断在异步线程中仍归属于正确 invocation；
- 实时流和历史回放使用同一套事件语义；
- 终态任务不能被迟到的运行态覆盖；
- 历史页面先展示摘要，再增量补回放，不被单个慢请求阻塞；
- 白名单解析失败默认拒绝，URL 日志不泄露凭证；
- 删除确认成立的死代码、重复常量和重复错误解析；
- 测试、文档检查脚本、前端 Token 和无障碍行为与新契约一致。
- E2B 同步不会把冲突文件冒充当前执行的产物，也不会因孤儿计数或 timeout floor
  丢失而错误清理仍在运行的沙箱。

### 4.2 非目标

- 不重写整个 Agent 执行引擎；
- 不重新设计数据库主账本；
- 不把父子会话合并成一个 ledger run；
- 不恢复已删除且没有明确备份的文件；
- 不根据低置信度 OCR 风格意见进行大范围格式化；
- 不为了“以后可能会用”增加通用抽象；
- 不修改与本计划无关的既有脏改动。

### 4.3 方案优选：为什么不按 OCR 意见逐条打补丁

第二轮 OCR 给出的局部建议中，有些方向正确，但直接照做并不是最优方案：

1. **不是把 113 条意见变成 113 个修复提交。** 多条意见实际指向同一个根因，
   例如 `itemId`、MCP progress、Spring AI null id 和子 Agent 身份问题，本质都是
   “事件缺少稳定身份”。统一身份契约比在每个分支增加一个 `if` 更不容易再次漂移。
2. **不是只修表面症状。** `withTimeout` 的“保存返回值”并不能单独解决底层请求继续
   执行的问题；真正的边界是 delegate cancellation、retry gate 和一次性终态收口。
3. **不是把冲突改成 warning。** E2B 的本地/远端写冲突如果仍返回成功，用户会误以为
   文件和产物可信。最优取舍是保留双方、明确返回 conflict、阻止自动覆盖和产物登记，
   把数据安全放在“自动帮用户选一边”之前。
4. **不是用全局锁解决并发。** code execution 需要按 session/execution scope 隔离，
   全局锁虽然能暂时隐藏竞态，却会把所有用户串行化；因此只在底层 sandbox 确实不支持
   并发时按 session 加锁。
5. **不是把所有限制都堆到内存层。** `maxRows` 必须下推到数据库，终态和白名单必须
   在后端契约层归一化，前端只负责展示；这样才能同时解决内存占用、状态漂移和误导性
   UI，而不是在最后一步截断或改颜色。
6. **不是大规模重构。** 每批只引入能消除当前根因的最小对象和测试；旧协议只保留一个
   明确的兼容归一化层，已经确认不成立的 OCR 意见不改代码。

因此，本计划采用“状态机/契约先行、作用域显式、持久化原子发布、冲突 fail-safe、
测试证明行为”的方案。这比逐条复制 OCR suggestion 更优，也更符合当前项目的
Execution Ledger、Session Inbox 和 DDD 边界，不会把问题继续扩散到更多模块。

## 5. 执行批次总览

| 批次 | 主题 | 主要风险 | 交付物 |
| --- | --- | --- | --- |
| 一 | Inbox 生命周期与统一终态 | 丢消息、重复投递、状态回退 | Inbox 状态机、收口服务、状态迁移测试 |
| 二 | LLM 异步上下文与失败收口 | 诊断丢失、错误重试、失败显示成功 | Invocation context、失败终态、LLM 测试 |
| 三 | 事件契约、身份和作用域 | 子 Agent 覆盖主结论、文件/执行隔离混乱 | TimelineEvent 契约、作用域对象、回放测试 |
| 四 | 性能和安全治理 | 重复 SQL、首屏阻塞、敏感日志、权限扩大 | 批量查询、增量回放、脱敏和 fail-closed |
| 五 | 可维护性、测试、文档和 UI 质量 | 死代码、脚本失效、样式漂移 | 清理清单、回归测试、文档脚本和 Token 修复 |

每一批必须遵循：先写能复现问题的测试，再做最小实现，最后执行批次验收。若某项需要产品取舍，暂停该项并记录决策，不用临时默认值掩盖不确定性。

# 批次一：Inbox 生命周期与统一终态

## 6. 批次目标

根治以下问题：

- 用户 Inbox 消息被当成后台通知；
- 消息在工作记忆落库前被 ACK；
- 失败路径没有释放 claim；
- 已 ACK 消息被重新释放；
- 不可变集合导致释放逻辑异常；
- 后台任务、工具卡和 SSE 的终态规则不一致。

## 7. 统一 Inbox 状态机

### 7.1 目标状态

```text
PENDING
  -> CLAIMED
  -> CLASSIFIED
  -> INJECTED
  -> WORKING_MEMORY_PERSISTED
  -> DELIVERED
```

失败路径：

```text
CLAIMED / CLASSIFIED / INJECTED
  -> PENDING
```

`DELIVERED` 是不可回退状态。已经 ACK 的消息不能再被 release 到 `PENDING`。

### 7.2 责任划分

| 组件 | 允许做什么 | 不允许做什么 |
| --- | --- | --- |
| `BackgroundTaskWakeAdapter` | 触发 claim 和 run | 直接决定消息是否已投递 |
| `BaseAgent` | 按类型解析并注入 | 直接 ACK |
| `InboxDeliveryCoordinator` | 分类、记录消费、ACK、release | 不负责执行 Agent |
| `ReactTurnCloseSupport` | 通知 coordinator 成功或失败 | 自己猜哪些 ID 可释放 |
| `SessionInboxPersistence` | 按 ID 做幂等状态更新 | 修改业务语义 |

### 7.3 实施任务

1. 引入一个最小的 Inbox delivery coordinator，集中管理本次 run 的：
   - claimed IDs；
   - classified kind；
   - injected IDs；
   - consumed-but-unacked IDs；
   - delivered IDs。
2. 将 `USER_MESSAGE` 和 `BACKGROUND_NOTIFICATION` 分成两个明确的 typed handler。
3. `BaseAgent` 不再在首次 drain 时直接调用 `ackDelivered`。
4. 工作记忆持久化成功后，coordinator 才批量 ACK。
5. 成功收口时只 ACK 本次真正注入的消息。
6. 失败、取消、启动失败和竞争失败时，只 release 仍为 `CLAIMED` 的消息。
7. 数据库 Mapper 增加“只更新当前 run 且状态仍为 CLAIMED”的条件，避免旧 run 修改新 run 的 claim。
8. 用可变集合或不可变集合差集生成方式替代直接修改 `Set.copyOf` 返回值。

### 7.4 停止结果和自动续跑的统一规则

- `SubAgentRunner` 返回 `null` 时，先从 registry 读取已经产生的 output，再构造
  `STOPPED` 结果；不得先调用 `result.getAgentId()` 再判空。
- `STOPPED` 是“用户主动停止”，不是 `FAILED` 的别名：清除失败错误文案，保留
  可用输出，并在补投路径保持 `STOPPED`。
- 停止通知可以写入 ledger/Inbox，但不能被当成“已接管自动续跑”的信号，不能据此
  提前发送 `stream_settle` 或关闭父 SSE。
- `auto-continuation=false` 时，停止任务必须被明确标记为已消费或不再等待通知，避免
  `notified=0` 永久让父 Agent 认为仍有未收口工作。
- `isStopped()` 只有在实际终态分支被使用时才保留，否则删除，避免新增无调用点的状态入口。

## 8. 统一任务终态

### 8.1 终态集合

```text
SUCCESS
COMPLETED
FAILED
CANCELLED
STOPPED
TIMEOUT
LOST
```

### 8.2 合法迁移

```text
RUNNING -> WAITING
RUNNING -> SUCCESS
RUNNING -> FAILED
RUNNING -> CANCELLED
RUNNING -> STOPPED
RUNNING -> TIMEOUT
RUNNING -> LOST
```

终态之后禁止回到 `RUNNING`，也禁止用迟到事件覆盖终态。

### 8.3 实施任务

- 后端统一终态常量和状态迁移判断；
- 数据库更新增加终态保护条件；
- 前端 `backgroundSettlement`、工具卡和 timeline 共用终态集合；
- settlement 应用前先判断目标卡是否已经终态；
- 重复结算必须幂等，不得重复追加时间线内容。

## 9. 批次一验收

- 用户消息不会被后台通知解析器消费；
- 工作记忆保存失败时消息仍可在下一轮投递；
- ACK 失败时只有未 ACK 消息回到 `PENDING`；
- claim 启动失败、并发失败和 LLM 失败都能释放 claim；
- `DELIVERED` 永远不会被 release 回 `PENDING`；
- `SUCCESS/FAILED/STOPPED/TIMEOUT` 不会被迟到 `RUNNING` 覆盖；
- 重复 settlement 不新增重复卡片或重复时间线项。
- 停止任务不会被补投成失败，不会因停止通知提前关闭父流，也不会在关闭自动续跑时无限重试。

# 批次二：LLM 异步上下文与失败收口

## 10. 批次目标

根治以下问题：

- ThreadLocal 在异步回调中丢失；
- retry/failure code 记录到错误 invocation；
- 空 chunk 丢失结束原因和 provider state；
- 取消被误判为可重试；
- 普通文本数字被误判成 HTTP 状态码；
- LLM 失败后前端保留成功答案。

## 11. 引入显式 InvocationContext

定义一次 LLM 调用的显式上下文，至少包括：

```text
LlmInvocationContext
  invocationId
  runtimeTiming
  diagnostics
  retryState
  requestId
  stream / non-stream
```

所有异步链路显式传递：

```text
LLM
  -> StreamResponseHandler(invocationContext)
  -> RetryListener(invocationContext)
  -> CompletionHandler(invocationContext)
```

`ReplayTiming.currentLlmDiagnostics()` 不再作为业务回调读取方式。ThreadLocal 如果暂时保留，只能作为同步兼容入口，不能承载主语义。

## 12. 失败分类和诊断规则

1. 用户取消永远优先于网络重试分类；
2. 结构化 provider error code 优先于错误文案；
3. HTTP 状态码只接受明确上下文：
   - `HTTP 502`；
   - `status: 502`；
   - `502: Unknown`；
4. 普通正文中的 `500`、`429`、`502` 不作为状态码；
5. retry 期间的错误只写入当前 invocation context；
6. 最终成功时清除失败 code、失败阶段和失败原因；
7. 最终失败时一次性固化最终分类，不使用上一次 retry 的残留状态；
8. provider state、usage、finish reason 的采集必须在空正文判断前完成。

### 12.1 取消、超时和 fallback 的真正修法

- 不把“保存 `withTimeout` 返回值”当作唯一修复；第二轮 OCR 已确认仓库实现的超时
  入口会作用于传入 future。真正要修的是 `CancellableFuture` 在 timeout/cancel 后
  取消实际 delegate，并让 retry supplier 在原始请求已取消或超时后不再启动。
- stream 和 non-stream 共用取消契约：超时只允许一次终态收口，不能出现“外层失败、
  内层仍请求、随后又重试”的三套状态。
- `LlmInvocationLedger` 的 fallback 使用与主路径同一个 usage snapshot builder，至少
  保留 prompt/completion/cache read/cache write、provider/model 和 failure stage。
- provider 原始 cause 是否保留由重试分类需要决定，但不得让 cause.message 进入用户
  文案、普通日志或监控序列化；保留时使用结构化安全字段或统一 scrub 边界，而不是
  盲目删除 cause 导致鉴权/重试分类失效。
- 参数预览先解析并脱敏完整值，再截断展示；同时用已知字段优先和严格 token 规则，
  避免把普通 `sk-learn` 等文本无条件误伤。

## 13. 失败终态展示

- `closeFailedTurn` 必须同时完成账本失败收口、Inbox 失败结算和前端可见失败终态；
- 不能让旧的 assistant 文本继续被当作成功结论；
- 截断恢复时，恢复请求要么不推送正文，要么使用明确的“替换旧正文”事件；
- 恢复成功后不能把截断正文和完整正文都写进最终记忆。

## 14. 批次二验收

- 异步流式回调能记录 chunk、tool delta、finish reason、provider state；
- retry 次数和 failure code 归属正确 invocation；
- 取消不会触发 retry；
- 文本 `token count: 500` 不会被识别成 HTTP 500；
- 空正文结束帧仍能记录完成信息；
- LLM 失败时前端显示失败终态而不是成功答案；
- 截断恢复不会重复显示或重复写入正文。
- timeout 后底层请求和 retry supplier 都停止；fallback 账本仍有完整 usage；敏感 provider
  原文不会从 cause 链泄漏到用户可见或普通日志。

# 批次三：事件契约、身份和作用域

> 当前执行状态：进行中。批次一已完成；批次二的异步取消、显式诊断、usage
> fallback、前端失败终态和 provider 原始异常隔离已完成。基础设施全量测试仍受
> 两个既有测试基线编译错误阻断，详见本文件的实施记录；不在本批次顺手修复。

## 15. 统一 TimelineEvent 契约

实时流、历史回放和 canonical item 统一输出：

```text
TimelineEvent
  eventId
  sessionId
  requestId
  itemId
  parentItemId
  parentToolUseId
  agentId
  childSessionId
  childRequestId
  kind
  phase
  semanticRole
  visibility
  conclusionEligible
  status
  payload
```

后端负责决定：

- 是否是最终答案；
- 是否属于子 Agent；
- 是否用户可见；
- 是否允许进入 conclusion。

前端不再依靠 `messageType`、文本内容或多层 `firstText` fallback 猜测这些语义。

## 16. 子 Agent 结论隔离

- 带 `parentToolUseId` 的结果默认不是主会话 conclusion；
- 后端明确发送 `conclusionEligible=false`；
- 主结论必须有 root identity；
- 前端 `canBecomeConclusion` 只消费规范化字段；
- canonical payload、frame 和 legacy eventData 只在一个兼容层归一化。

## 17. 拆分四种身份

```text
RunIdentity
  requestId       当前一次运行
  sessionId       当前会话

FileScope
  rootSessionId   父子 Agent 共享文件范围

ExecutionScope
  executionId     远程代码/沙箱执行隔离范围
```

约束：

- 账本、日志、SSE run 关联使用 `requestId`；
- 会话查询使用 `sessionId`；
- 文件登记、工作区清单和产物展示使用 `fileScopeId`；
- 远程代码执行、进程和 Python 状态使用 `executionScopeId`；
- 不允许工具自行把一个 ID 同时当成以上多个概念。

## 18. 文件迁移与 provider 工具身份

- 文件迁移冲突时同步根作用域、标准化文件名和 request ID；
- `WorkspaceFileRegistration` 的 `sessionId` 保持真实 session 身份，另加 root scope 字段；
- Spring AI 工具调用按 `id`、`itemId` 和 provider attributes 匹配；
- 替换工具调用时保留 provider 的 itemId 和 opaque payload；
- 子 Agent preview identity 必须整体选择，不能从不同来源拼接 session/request 两个半身份。

### 18.1 子 Agent、工具流和执行作用域的具体契约

- 创建子 Agent run 时只生成一次 `childRequestId`，之后由 runner、账本、SSE、Inbox、
  mapper 和通知全链路传递；upsert 不得用空值覆盖已有身份。
- 流式 tool call 的匹配顺序固定为 `itemId -> toolCallId -> index -> streamKey -> name`。
  `name` 只能兜底，不能承担同轮多个同名调用的身份。
- Responses delta、running、终态和 MCP progress 必须带同一个 `toolItemId`，或由后端
  保留可证明的一致映射；不能让前端一部分事件使用 `item:`、另一部分使用 `stream:`。
- Spring AI mapper 对 null tool-call id 不得使用 `Objects.equals(null, null)` 合并；无 id
  时使用 part index 或 provider item id，并对 null attributes 做保护。
- 达到最大 delegation depth 时只禁止继续派生 `AgentDispatchTool`，保留停止、查询、
  发消息等管理工具，防止深层任务无法收口。
- `skillLibraryRoot` 只能由服务端允许根目录产生，执行 context、sandbox、workspace、
  skill scope 都属于一次调用的局部状态；同一 session 的底层 sandbox 若不支持并发，
  只按 session 加锁，不能用全局锁。

## 19. 批次三验收

- 实时流和历史回放对同一事件生成相同语义字段；
- 子 Agent 结果不能覆盖主 conclusion；
- canonical item 没有嵌套 eventData 时仍能保留 semantic role 和 visibility；
- 父子 Agent 文件共享符合 file scope；
- 两个并行子 Agent 的远程执行状态不会互相覆盖；
- preview 不会生成跨来源的错误子会话身份。
- 并行子 Agent、同名 tool call、MCP progress 和 null-id provider 事件都能稳定归并，
  不会出现重复卡片、错绑结果或子 Agent 覆盖主结论。

# 批次四：性能和安全治理

> 当前执行状态：进行中。批次三的事件身份、MCP progress、最大委派深度和子 Agent
> requestId 收口已完成；本批先处理数据库结果上限与路径边界，E2B 生命周期和前端
> 历史增量回放随后按同一批次继续验收。

> 2026-11-29 本轮进度：GetData 查询行数限制、失败语义、CSV 公式防护已实现；
> `GetDataTool` 输出路径增加真实路径/符号链接检查与工作区内临时文件原子替换；
> `skillLibraryRoot` 的 E2B code interpreter 入口改为服务端配置根目录校验；
> Bash 与 code execution 的 E2B 同步冲突改为失败终态且不登记冲突产物。
> Python 定向测试 `142 passed`，`GetDataToolTest` `10 passed`，
> `ExecutionLedgerQueryServiceBatchStatusTest` `3 passed`，前端定向 Vitest `46 passed`。
>
> 本轮已补齐：E2B in-flight lease/heartbeat（owner + 到期时间，重启只回收已过期或
> 已死实例的租约）、`timeout_floor` 多次 upsert 不丢失、Bash 墙钟超时向执行线程发
> 取消信号并禁止超时后继续 apply remote changes、context 淘汰跳过仍有 inflight 的
> session、会话树 latest-run 改为一次批量快照查询、历史摘要先渲染再限并发补回放、
> 非法工具白名单 JSON（含字面量 `null`）fail-closed。
>
> 未完成/待确认：WebFetch 缓存与熔断语义仍属计划 §33 的产品决策项，未擅自改变；
> 另有仓库既有测试基线错误（infrastructure 与 app 测试 fake DAO 缺方法）阻断全量
> `mvn test`，不计入本批回归结论。

## 20. 批量查询优化

会话树一次获取每个 session 的最新 run 快照：

```text
LatestRunSnapshot
  status
  errorCode
  failureStage
  startedAt
  finishedAt
```

应用层从同一批结果生成三个 map，不再分别执行三次 latest-run 查询。

### 20.1 GetData 的正确限流和结果语义

- `GetDataTool.maxRows` 必须进入 `DataQueryExecutionPort`，再进入 dialect/statement，
  不能只拼进自然语言提示。有效值为工具上限、服务上限和硬上限的最小值。
- 为准确判断“是否还有第 N+1 行”，优先执行 `LIMIT effectiveLimit + 1` 或使用等价的
  `Statement.setMaxRows` 策略；只有实际取到多一行才标记 `truncated=true`，正好 N 行不
  算截断。
- 数据库执行上限、工具返回上限和 LLM/图表展示上限分开；超出展示上限时优先生成
  文件产物，不把大结果直接塞进 SSE 和上下文。
- 先判断 `loadSucceed` 和 `errorMessage`，再判断 `dataList`；只有
  `Boolean.TRUE.equals(loadSucceed)` 才能当作成功。多个 GeneratedQuery 都有结果时，
  要么分别产出文件，要么明确报告省略数量，不能静默只取第一个。
- CSV 公式防护只作用于文本字段中以 `= + - @` 开头的值，真实数值列保持数值语义；
  CSV 引号转义与公式防护分开测试。

## 21. 历史回放增量加载

加载分为两个阶段：

1. 立即使用 session summary 和 run summary 渲染页面；
2. 后台增量加载有 `hasReplay=true` 的 run。

要求：

- `hasReplay=false` 不发回放请求；
- 回放请求有并发上限；
- 单个 run 超时或失败不阻塞整个页面；
- 切换会话时取消旧会话尚未完成的回放请求；
- 回放完成后只更新对应 run，不重建整个会话状态。

## 22. 安全默认拒绝

工具白名单语义固定为：

```text
NULL / 空白       继承默认策略
[]                明确禁止所有工具
合法数组          使用指定白名单
非法 JSON         拒绝保存/拒绝加载，不得放开权限
```

URL 日志统一经过脱敏器：

```text
raw URL -> AgentBrowserCredentialRedactor -> log
```

不得在 INFO 日志输出 query token、签名 URL 或临时凭证。

### 22.1 路径和 workspace 安全

- workspace root 和输出文件都按真实路径校验：解析真实 root，解析最近存在的父目录，
  对目标检查符号链接，最后验证真实目标仍在真实 workspace 内。
- 写文件使用工作区内临时文件，再执行不跟随符号链接的安全替换；不能只把字符串
  `normalize().startsWith(root)` 改成另一种字符串比较。
- `skillLibraryRoot` 拒绝绝对路径、`..`、跨盘符和符号链接越界；允许根目录只能来自
  服务端配置。增加 Windows 反斜杠和伪造请求参数测试。
- 工具白名单解析失败必须 fail-closed；`NULL`、`[]` 和合法数组语义不能在 admin、
  mapper、数据库 JSON 和运行时之间漂移。

## 23. WebFetch 缓存与熔断决策

实施前确定一种产品语义：

- **方案 A：**熔断只限制远程访问，允许读取旧缓存，但响应标记为 cached/stale；
- **方案 B：**熔断代表来源完全不可信，缓存命中也拒绝。

无论选择哪种，必须由统一的 `WebFetchAccessDecision` 决定，不能让缓存路径默默绕过访问策略。

## 24. Bash 超时治理

- 给 E2B 执行增加取消/停止信号；
- 超时后禁止继续 apply remote changes；
- lease release 必须由唯一 owner 执行；
- 超时结果中的 produced files 使用线程完成后的快照；
- 同一 execution scope 不能同时存在未收口的孤儿执行。

### 24.1 E2B 同步的根治方案

- `in_flight` 不用“更新时间是否早于本进程启动时间”猜孤儿；持久化 owner/instance id、
  lease expiry 和 heartbeat，启动时只回收已过期 lease。
- `timeout_floor` 与完整状态对象一起 upsert，或在最终 upsert 后写入；后续 upsert
  不得用 NULL/默认值覆盖已经提升的 floor。
- hash 模式只用 hash 比较，hashless 模式只用 size+mtime；hashless 无法证明一致时
  禁止自动覆盖，宁可报告 conflict。
- 本地、远端、base 三者同时存在且各自变化时，返回明确 `conflict`，保留本地和远端
  副本及三方 hash/指纹；不以 warning 伪装 success，不自动选择 remote-wins。
- 冲突下载的文件不能进入本次执行的 `produced_files`，也不能覆盖现有 artifact；
  只有由当前 execution scope 真正创建或修改且通过 provenance 证明的文件才能登记。
- 删除同步只依据本次调用开始时的稳定 baseline 和明确删除意图，不能用最新 manifest
  重建 snapshot 后把兄弟调用刚上传的文件误判为删除。
- context 淘汰前检查同 session 的 inflight/lease/远端 active 状态；本地后端要么继续
  提供 input/output staging 和 runtime variables，要么明确从 schema 删除这些入参，
  不能保留“接受但静默失效”的契约。

## 25. 批次四验收

- 会话树 latest-run SQL 每次请求只执行一次；
- 历史摘要不再等待所有回放完成；
- 无回放 run 不发请求；
- URL 日志不包含 token 和签名参数；
- 非法白名单配置不会变成允许全部；
- Bash 超时后不会继续修改共享工作区或 manifest；
- WebFetch 缓存和熔断行为符合明确产品决策。
- E2B 冲突、删除、lease、timeout floor 和 context 淘汰均有并发/重复执行测试；冲突
  不覆盖本地、不污染产物、不会被报告成成功。

# 批次五：可维护性、测试、文档和前端质量

## 26. 死逻辑和重复抽象清理

在前四批行为稳定后，只删除已经确认没有调用方的代码：

- 永远返回 `false` 的 projection defer helper；
- 未使用的 event options；
- 没有生产者/消费者的事件 helper；
- `sessionTrace` helper 已用于主会话预览与子 Agent 详情的可展示轨迹判断，不应再按“未使用死代码”清理；后续只检查是否还有重复实现；
- 重复的 timeline merge wrapper；
- 重复的工具终态常量；
- 重复的 Read 错误解析逻辑；
- 重复的 LLM error code 和默认文案。

清理原则：先用 `rg` 和编译器确认调用方，再删除；不因为 OCR 说“可能死代码”就删除未知外部入口。

### 26.1 Tasklist 和技能脚本的维护性根治

- `SessionTaskListStore.replaceAll` 不先改共享 map 再回滚；先校验并构造有序不可变快照，
  持久化成功后在锁内一次性发布，读者要么看到旧快照，要么看到新快照。
- rollback 保留原始顺序；若 API 确实是公开 domain contract，保留兼容 overload，或在
  计划中明确这是有意 breaking change，不能静默改变 `replaceAll` 返回类型。
- `TasklistPersistencePort` 明确“失败抛出”还是“内部吞并”；内存 store 的 persisted
  标志必须与接口实际语义一致。
- data-analysis 的 `isinstance` 类型参数、constant measure、`measure_type` 枚举先补
  失败测试再修；复制脚本删除生产 `__main__` 调试入口、修正拼写和不可达编码 fallback。
- E2B template 固定 `pydantic>=2.11.7`；真实 E2B 验证脚本把 kill/shutdown 清理失败
  反映为非零退出码；pytest 在 collection 前固定 local backend，避免误连真实沙箱。
- `jd_review_collector_drission_5cols.py` 只有确认属于交付范围后才修复图片 URL、日期
  解析、失败退出码和安全文件名；否则记录为外部脚本待办。

### 26.2 工具目录、数据 Agent 和前端质量

- 前后端工具目录建立 contract test；删除已退役 `data_analysis`，补齐真实的 `get_data`，
  不允许 UI 展示无法注册的工具。
- workspace 关闭时，`get_data` 和 `code_execution` 作为同一条依赖链路显式失败或同时
  不注册，不能留下半可用的执行入口和 cwd fallback。
- Read/Edit 失败保留真实错误、`image_too_large` 用户提示、fallback 内容和正确行号；
  fallback 只在确实无法打开完整文件时触发，不能在 file source 一出现就抢先返回。
- tool preview 抽出小范围共享的 tokenization/line rendering 逻辑；流式状态传入
  `SnippetCodeView`，避免每个 delta 都启动高亮。
- tool status 统一把 timeout/cancelled/stopped 归一为 terminal + failed/error，
  并确保 `argsStreaming=false`；assistant 中间轮合并 resultMap 时保留原身份元数据。
- 导航统一 header/content 坐标；items 变化重置 pinned index 并同步，键盘离开恢复
  follow，所有 rAF 在卸载、dismiss 和离开时取消，卡片 clamp 同时考虑自身高度。
- 清理未使用的 `isRunning`、`TICK_LENGTH_PX`、未消费的 `--ease-tick`，或让它们真正
  成为唯一来源；补齐 `kimi-inline-diff-*` 样式，不做全局格式化。

## 27. 数据库迁移与测试契约

- `20261128_llm_invocation_failure_stage.sql` 改为幂等 migration；
- 同步检查 migration、`schema.sql`、PO、DAO、Mapper 和相关测试；
- 修复 `ExecutionLedgerReconcileRepositoryTest` 的构造函数变化；
- 补齐 Inbox claim/ACK/release 失败路径测试；
- 测试重复 settlement、迟到 running、已 ACK 不可回退；
- 为每个根因保留“修复前失败、修复后通过”的回归测试。

## 28. 文档检查脚本

- `check-docs-extended.ps1` 使用 `Get-Date`；
- 测试时允许传入固定日期；
- 快照路径从配置/frontmatter 获取或自动选择最新快照；
- PowerShell 路径使用 `Join-Path` 或标准化分隔符；
- 显式捕获子脚本退出码，避免 `$LASTEXITCODE` 污染最终结果。

## 29. 前端样式和无障碍

- ContextMeter 的组件样式从 `global.css` 移到专用样式文件；
- 新 UI 使用 `--chat-*` 业务 Token，不继续扩大 `--color-*` 兼容层；
- `.ctx-trigger` 增加 `:focus-visible`；
- 数字滚动使用 `tabular-nums`；
- 删除被 `w-auto` 覆盖的无效宽度声明；
- 只对本批涉及的嵌套三元、宽松比较和缩进做最小修正，不进行全局格式化。

## 30. 批次五验收

- Java 编译和受影响模块测试通过；
- 前端 `tsc -b`、定向 Vitest 和 lint 通过；
- Python 定向 pytest 通过；
- 文档检查脚本在 Windows 和 pwsh 兼容场景下结果正确；
- 页面键盘操作能看到 ContextMeter 焦点；
- 样式 Token 检查不再报告新增旧 Token 使用；
- 删除的代码均有调用方搜索和测试结果作为依据。
- 技能脚本、工具目录、Tasklist、Read/Edit 预览和导航均有对应的定向回归测试，且不会
  因测试导入阶段误连 E2B。

## 31. 总体验收矩阵

| 领域 | 最低验收标准 |
| --- | --- |
| Inbox | 消息不丢、不重、不长期卡 claim，ACK/release 幂等 |
| LLM | 异步诊断归属正确，取消不重试，失败状态准确 |
| Timeline | 实时和回放语义一致，子 Agent 不覆盖主结论 |
| 作用域 | 文件共享和执行隔离分开，父子身份可追踪 |
| 性能 | latest-run 不重复查询，历史摘要不等待全部回放 |
| 安全 | URL 脱敏，非法白名单 fail-closed |
| 测试 | 每个根因至少一个回归测试，构造函数和失败路径完整 |
| 文档 | 日期、快照、路径和退出码检查可重复、可跨环境运行 |
| UI | 终态不回退，Token 一致，键盘焦点可见 |

## 32. 实施纪律

每次实施前后都执行：

1. `git status --short`，确认没有覆盖已有改动；
2. 记录本批文件清单和基线；
3. 先添加或确认失败测试；
4. 只修改直接对应当前批次目标的代码；
5. 执行最小定向测试；
6. 再执行模块级回归；
7. 检查 `git diff --check`；
8. 报告已修复、未修复、误报和阻塞项；
9. 不在未确认的产品决策上擅自选方案。

## 33. 暂不自动修复的决策项

以下事项必须先确认产品语义或运行契约：

- WebFetch 熔断是否阻止已有缓存；
- 父子 Agent 是否共享远程 Python 执行状态；
- `NULL` 工具白名单是否继续表示继承默认权限；
- 是否保留旧事件协议的兼容层；
- 历史回放失败时 UI 是展示摘要还是显示明显错误。

在这些决策明确前，只能增加观测和测试，不能用临时行为改变生产语义。

## 34. 计划完成标准

本计划只有在以下条件全部满足时才标记为 `completed`：

- 五个批次的代码、测试和文档任务均有结果；
- 所有确认的 P0/P1 问题有回归测试；
- 所有 P2 性能和维护任务要么完成，要么记录明确延期原因；
- OCR 撤回意见未被误修；
- 全量验证命令和失败原因已记录；
- 工作区原有无关改动没有被覆盖；
- 重新执行一次 Open Code Review 后，新增意见已按同样的全维度流程处理。

## 35. 实施记录（2026-11-29）

### 35.1 批次状态

| 批次 | 状态 | 说明 |
| --- | --- | --- |
| 一 | 已完成 | Inbox 状态机、统一终态、停止语义；定向测试通过 |
| 二 | 已完成 | LLM 取消/重试、失败诊断、usage fallback、provider 异常脱敏 |
| 三 | 已完成 | 事件身份、MCP progress、工具白名单、最大委派深度 |
| 四 | 已完成 | 查询上限、CSV 公式防护、路径 realpath、E2B lease/冲突、历史回放增量加载 |
| 五 | 已完成 | 死代码清理、前端失败态、导航坐标、文档脚本、ToolCatalog 契约 |

### 35.2 批次五本轮改动

- data-analysis 技能脚本：
  - 删除 `cute_data_model.py` / `cute_insights.py` 末尾的生产环境 `__main__` 调试入口；
  - `constract_from_data_model` 更正为 `construct_from_data_model`，保留旧名别名；
  - `transform_data` 增加 `measure_type` 合法值校验，聚合方式收敛到 `_measure_agg`；
  - 新增“技能副本必须与 `analysis_component` 源码一致（仅 import 前缀不同）”的契约测试。
- 前端工具卡：
  - Read 失败态可展开并展示真实错误；
  - `image_too_large` 的用户提示进入 Read 卡片正文；
  - Edit 失败保留文件列表与 `+A −B` 概要，但不渲染未成功的 diff 正文；
  - `ToolPreviewPanel` 先加载完整文件，只有确实不可用时才用已读片段兜底，片段按真实起始行编号；
  - `timeout` / `timed_out` / `cancelled` / `canceled` / `stopped` 统一归一为失败终态，
    终态后 `argsStreaming` 强制为 false；
  - 抽出 `useTokenizedCodeLines` + `renderTokenizedLine`，三处代码预览共用高亮门禁与行渲染。
- 会话导航：
  - 虚拟行 `start` 统一换算到“扣掉 header 的列表内容坐标”后再计算活跃轮次；
  - `items.length` 变化时清除 pinned index 并同步一次；
  - 键盘浏览时窗口跟随焦点刻度，焦点离开轨道恢复 follow；
  - 删除未使用的 `isRunning` 字段；
  - 同一轮两段助手正文按到达顺序排列，不再互相插队。
- 文档：
  - 两份 reference 文档补齐真实保护测试锚点，`check-docs-extended.ps1` 的
    “missing test anchors” 归零。

### 35.3 验证结果

| 检查 | 结果 |
| --- | --- |
| `pnpm test`（前端全量） | 236 个文件、2104 个用例全部通过 |
| `pnpm tsc -b` | 通过 |
| `npx eslint <本批改动文件>` | 0 error（仅剩 ReadToolCall 一条既有 warning） |
| Python 定向 pytest | 13 passed，3 subtests passed |
| `scripts/check-docs-extended.ps1 -AsOf 2026-11-29` | failures 0；warnings 18（均为历史架构图 revision，见下） |

### 35.4 已知基线（不属于本计划改动，未顺手修复）

- `pnpm lint` 全量仍失败：主要是 `ui/dist-doc` 生成产物被 ESLint 扫描，另有 33 个
  `src` 既有错误（openui 生成组件、`router/routes.ts` 控制字符正则、少量未使用参数）。
  本批改动文件单独 lint 为 0 error。
- 文档检查剩余 18 条 warning 全部是架构图 `verified_commit` 停留在旧提交
  （652 commits behind）或未声明 revision；在真正重画/核对图之前不应把 revision
  直接改成 HEAD，否则会把“未复核”伪装成“已复核”。

### 35.5 待办

- 针对当前未提交工作区重新执行 Open Code Review，并把新增意见按同一全维度流程处理；
  完成前本计划保持 `in_progress`。

### 35.6 第二次 OCR 复审记录（当前未提交工作区）

执行命令：

```powershell
ocr.exe review --format json --audience agent --timeout 120 `
  -o .ocr-review/worktree-20261129-rerun.json
```

结果：`partial`，238 条意见，213 个分组中 5 个未完成（路径/行号探测失败），耗时约 53 分钟。

| 维度 | 数量 | 维度 | 数量 |
| --- | ---: | --- | ---: |
| bug | 167 | maintainability | 19 |
| style | 16 | other | 14 |
| security | 10 | performance | 8 |
| documentation | 2 | test | 2 |

严重度：critical 1、high 52、medium 107、low 78。按根因合并去重后处理，不按 238 条逐条打补丁。

#### 35.6.1 本轮确认并修复

- 查询结果语义：`Nl2SqlQueryService` 成功查询显式写 `loadSucceed=true`；端口返回 `success=false`
  或 `errorMessage` 时抛错，不再当成空结果；保留 `limit + 1` 截断哨兵并补“恰好等于上限不算截断”测试。
- 时间线投影：`resultMap` 缺失时不再自引用；规范化前深拷贝可变 Map；`requestId` 缺失时回退 `runId`。
- 流式工具身份：`StreamResponseHandler` 以 `id → itemId → UUID` 兜底；
  `SpringAiResponseMapper` 的 item 序号按 provider 原始位置推进，跳过非法调用后不再错位。
- LLM 失败边界：分类器不再把 provider 原始 message 写入分类结果；新增统一
  `LlmProviderTextSanitizer`，对 URL、鉴权头、`sk-` 密钥、响应体和 request id 做限长脱敏；
  `LlmProviderStreamException` 不再挂原始 cause；`LlmSanitizedProviderException` 二次归一化；
  `LlmUserFacingError` 与 `LlmModelFallback` 优先读结构化状态，脱敏后仍能识别超时、限流、鉴权和证书错误。
- 账本：`retryAttempt` 进入 finish 记录、主/fallback 写入和 mapper `COALESCE`；
  孤儿扫描包含 `stream_completed=1`，并以 `STREAM_COMPLETED` 收口。
- 子 Agent：唤醒早失败返回 `WAITING` 而不是终态 `FAILED`；工作记忆轮次键改为
  `childRequestId:run:<id>`，同一逻辑任务的多次 wake 不再被幂等跳过。
- Inbox：预领取项不再记成本 run 新领取，失败释放只回滚本 run 真正 claim 的行；
  wake 的并发拒绝、收尾轮耗尽、调度失败都会立即释放 claim。
- 失败终态：`ReactTurnCloseSupport.closeFailedTurn` 发送 `status=failed` 的 live result 帧；
  `AgentSessionPrinter` 对失败 result 走渠道失败推送，不再误推成功。
- 配置与迁移：显式空 `apiId` 不再被旧值覆盖，并会重置探测结果；测试 fake DAO 补齐
  账本对账新增方法；基础设施对账测试构造器同步为五参数。
- E2B/Python：`bash_sandbox` 的 `WorkspaceSyncError` 冲突结果始终合并进 `sync_result_out`；
  客户端取消会设置 `cancel_event`；`web_fetcher` 无 validator 时 Markdown alternate 只允许同源。
- 前端：后台控制流在收到任意帧后 EOF 都会重连，避免无关帧消费游标后漏掉结算；
  会话从 RUNNING 变终态时同步刷新 `forceStop/tip`；非终态结算帧不再冻结卡片；
  `new_run` 最多重试一次后抛原错误，避免无限空转；合并重复 import，补 `loadRunReplay` 依赖。
- 评测：断言模式的 `semantic_pass` 要求 `met && evidence_valid`；
  任务完成结论不再采用证据被拒绝的 `task_completion` 维度。

#### 35.6.2 复核为误报或产品契约冲突（不改）

- WebFetch 缓存命中绕过熔断：既有测试
  `WebFetchStructuredResultTest.cachedPageIsUsableWhenNetworkCircuitIsOpen`
  明确要求“源站熔断时仍可读缓存”；按 OCR 修改会破坏产品契约，已回退。
- `Nl2Sql` 的 `limit + 1` 截断判定：端口契约是“最多返回传入 limit 行”，
  传 `resultLimit + 1` 后 `size > resultLimit` 可观测，不是永远 false；本轮补充了
  “合规端口 + 恰好等于上限”测试锁定该语义。
- `ReactImplAgent` 截断恢复未写回 memory：恢复结果在 `appendAssistantMessage` 前已替换
  `response`，memory 保存的是恢复后的终答；截断草稿与纠正指令本就不应进入长期记忆。
- `SpringAiMessageMapper` 的 domain content 与 provider TextPart 互斥：
  既有测试 `providerReasoningIsKeptAndMissingDomainToolCallIsAdded`
  已证明 domain content 仍生成 TextPart，未复现丢失。
- `SpringAiMessageMapper` 空 toolCallId 配对：当前实现会跳过无 id 的 provider part，
  空 id 的 domain 调用各自补齐；未复现“另一个调用被顶替”的路径，保留观察。
- `ExecutionLedgerReconcileRepository` 构造器问题属于本轮改动导致，已修，不再作为既有基线。

#### 35.6.3 记录延期（需要产品/内存预算决策）

- 主对话 canonical timeline 与 `useConversationStream` 并行订阅：该订阅是“账本回放 + 实时增量”
  统一可见轨迹的前提，直接关闭会退回控制流快照语义；需要单独做性能与一致性取舍。
- `buildConversationTaskData` 在 `multiAgent` 引用频繁变化时仍会重算：已有 WeakMap 缓存，
  再按 requestId 建长生命周期缓存需要明确内存上限和失效策略。
- Home 首屏对所有 run（含 RUNNING）拉完整回放：这是中途刷新可恢复的前提；
  要优化需后端提供“仅状态”轻量接口，不能只在前端跳过。
- `hydrateSessionWithRunningReplay` 旧名别名：纯命名收敛，改动会波及测试与调用点，
  价值低于当前风险，留待单独清理。

#### 35.6.4 本轮验证

| 检查 | 结果 |
| --- | --- |
| `mvn -pl Cute-agent-domain,Cute-agent-case,Cute-agent-infrastructure -am -DskipTests compile` | 通过 |
| `mvn -pl Cute-agent-domain,Cute-agent-case -am -Dskip.tests=false test` | domain 1352、case 103，0 失败（跳过 3） |
| Java 定向测试（查询、时间线、对账、LLM 脱敏/重试、子 Agent、工具卡收口、配置更新） | 通过 |
| `mvn -pl Cute-agent-infrastructure -am -Dskip.tests=false -Dtest=ExecutionLedgerReconcileRepositoryTest test` | 1 passed |
| Python `test_bash_sandbox.py` + `test_web_fetcher.py` | 51 passed，6 subtests passed |
| 评测 `semantic_judge` + `task_review` 定向 pytest | 26 passed |
| 前端 `vitest`（会话流、会话历史、后台结算） | 4 文件、67 用例通过 |
| `pnpm tsc -b` | 通过 |
| 改动文件 ESLint | 0 error（5 条既有 exhaustive-deps warning） |
| `scripts/check-docs.ps1` | failures 0；18 条历史架构图 revision warning |

至此，第二次 OCR 已按全维度复核完毕：确认的高/严重问题完成修复，误报有测试或契约证据，
延期项记录了明确原因。本计划标记为 `completed`。

> 全量测试收尾时发现 `ApiConfigApplicationServiceTest.legacyBlankProtocolDefaultsToChatCompletions`
> 是 4d8fd951 将“空协议默认 Responses”写入产品契约后遗留的陈旧断言，与本轮改动无关。
> 已按当前契约改为 `legacyBlankProtocolStaysNullAndDefaultsToResponses`：空协议按 Responses
> 校验（需提供 `responsesPath`），但库中仍保留 NULL，由运行时按 Responses 解释。
