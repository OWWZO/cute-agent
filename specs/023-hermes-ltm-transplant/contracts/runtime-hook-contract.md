# Contract: Runtime / Case LTM Hooks

## 1. 请求前（pre-run）

**调用方**：`Reactor-agent-case` 执行策略（React / PlanSolve enrich 路径）或等价 preflight  

```text
owner = resolveOwner(userId | visitorId)
ltmManager.onTurnStart(turn, userMessage, sessionId, owner)
prefetch = ltmManager.prefetchAll(userMessage, sessionId)
fenced = buildMemoryContextBlock(sanitize(prefetch))
# 将 fenced 附到本轮 user 侧上下文（非 system）
# 并行：SessionWorkingMemoryService.loadReadyMessages + SessionContextCompactionService.applyIfNeeded
```

**失败**：prefetch 异常/超时 → 空注入，主链路继续  

## 2. 系统提示（session 启动）

**调用方**：`BaseAgent` / 稳定 system prompt 构建  

```text
snapshot = curatedStore.snapshot(owner)  # 冻结
system += formatCuratedBlock(snapshot)
system += ltmManager.buildSystemPrompt() # provider 静态块
# 之后 SessionPromptFreeze 冻结，本会话中途写不改 system
```

## 3. 请求后（post-run）

```text
if turnCompletedSuccessfully:
  ltmManager.syncAll(user, assistant, sessionId, messages)
  ltmManager.queuePrefetchAll(user, sessionId)
if shouldBackgroundReview:
  schedule background review (non-blocking)
```

**不调用 sync**：中断 / FAILED 未形成完整 turn / skip_memory 上下文  

## 4. 压缩与 Memory Flush

**调用方**：`SessionContextCompactionService` 实现（或 case preflight 在调用压缩前）

```text
# 4a. Memory Flush（对齐 Hermes flush_min_turns，可选）
if ltm.enabled
   and flushMinTurns > 0
   and sessionUserTurnCount >= flushMinTurns
   and compactionWillRun
   and not skip_memory:
  inject flush nudge（明确：即将压缩，请用 memory tool 保存值得长期保留的事实/偏好）
  # 允许一次短循环或本 turn 内 tool 调用写 curated
  # 失败/超时：记录观测，继续压缩，不阻断

# 4b. Provider 抢救钩子
insight = ltmManager.onPreCompress(messagesAboutToDrop)
# 可将 insight 并入压缩摘要提示（可选）

# 4c. 既有 working memory 压缩
compact working memory as today
# 成功后：async ltmManager 整理/同步；失败不回滚压缩结果
```

**配置**：`memory.ltm.flush-min-turns`（默认 6；0=关闭 flush 回合）

## 5. 情节按需检索（对齐 Hermes session_search 效果）

**真相源**：Execution Ledger（无限原文事实）；working_memory 仅为热窗口投影。  

**效果目标**：Agent 能「按需挖」窗口外历史，而不是把无限原文塞进 prompt。

```text
tool: session_search（或 ledger_search，名称实现自定）
input: query, sessionId?, owner 隔离, limit, window
impl:
  1) 在 ledger 可读投影上做关键词/MySQL FULLTEXT/既有查询（可先 BM25 级，向量可选且非 curated）
  2) 返回摘录 + runId/requestId/toolCallId 引用
  3) 模型可再请求扩大 window 或按引用读工具输出摘要
禁止:
  - 把检索结果伪造成用户新消息（可用围栏或 tool result 角色）
  - 用检索结果替代 ledger 作为 UI 回放源
```

## 6. 会话边界

```text
// 单后台任务串行
ltmManager.onSessionEnd(oldMessages)
ltmManager.onSessionSwitch(newSessionId, parentSessionId, reset=true|false)
// 用户级 curated 不清空
```

## 7. ReactorRuntimeDependencies

新增可选依赖：

```text
LtmManager ltmManager  // getOptionalLtmManager()
```

domain 禁止直接 new Provider 实现类。  

## 8. 观测字段（日志/指标最小集）

- curated_write_success / reject_reason  
- prefetch_hit / prefetch_timeout  
- sync_fail  
- boundary_commit_done  
- provider_rejected_second_external  
- memory_flush_triggered / memory_flush_wrote  
- session_search_hit  
)
