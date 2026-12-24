---
title: 未提交改动 OCR 审查修复方案（2026-12-14）
type: plan
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
scope: Cute-agent 工作区未提交改动（2026-12-14）
supersedes:
superseded_by:
---

# 未提交改动 OCR 审查修复方案（2026-12-14）

> 2026-12-22 王确认免验收，直接归档。

> 来源：OpenCodeReview 对本仓库 2026-12-14 工作区未提交改动执行的 `ocr review`。
> 原始结果：74 个选中文件、68 条意见（bug 56、security 3、performance 1、maintainability 5、style 3）。
> 按用户要求，**性能项 #17 不纳入本方案**，其余 67 条全部纳入；重复项按根因合并，已核伪报的条目单独列出。
>
> **执行状态（2026-12-14）**：除 `#17` 按要求排除、`#5/#34/#38/#51/#54/#56` 已核不成立、
> `#7` 有意保留低价值测试重载、`#45` 由现有会话观察流与启动对账覆盖外，其余问题均已修复并完成定向回归。
> `#10` 对应的 `Cute-BrowserStack` 子模块改动已通过测试，但按“不擅自 commit”约束尚未提交，详见第 9 节。

## 0. 审查基线与判定口径

### 0.1 运行信息

| 项目 | 值 |
|---|---|
| 命令 | `ocr review --audience agent --format json --timeout 30 --output C:\Users\WWZ\AppData\Local\Temp\opencode\ocr-review-uncommitted.json` |
| 模型 / 服务 | `magpie/group/hy` |
| 会话 ID | `ea361d31-dceb-4031-82d1-9b7d9a5ccaa0` |
| 变更规模 | 105 个变更文件，实际选中 74 个进行审查 |
| 结果状态 | `partial`（部分完成） |
| 覆盖缺口 | 3 个条目达到工具轮次上限未完成：`IExecutionLedgerReadRepository.java`、`ExecutionLedgerQueryService.java`、`ConversationHistoryPage.java`；子模块 `Cute-BrowserStack` 无法按文件读取；28 次工具调用失败（多数是行号范围不合法） |

### 0.2 状态标签

| 标签 | 含义 |
|---|---|
| 已核实-必修 | 对照当前代码确认问题成立，按本方案修改 |
| 已核实-加固 | 现象存在但触发概率低或属于防御性补强，可与同批一起改 |
| 待复核 | 需要先补一个可复现用例确认行为，再决定是否改 |
| 不成立（不修） | 对照当前代码后确认 OCR 判断有误，只需补测试锁住现有行为 |
| 重复 | 与另一条意见指向同一根因，合并处理 |

### 0.3 重复项说明

以下 OCR 编号内容完全重复或指向同一处代码，文档中合并为一个修复项：

- `#13` 与 `#25`：聊天区 `new_run` 回退丢失 `productType`
- `#15` 与 `#26`：guidance/held 分支未清 `dropOptimisticCommand`
- `#16` 与 `#27`：inject fallback 终态分支未清 `dropOptimisticCommand`
- `#22` 与 `#28`：inject 被拒仅打印日志
- `#42` 与 `#52`：命令对账不区分 accepted/rejected
- `#43` 与 `#57`：检查视图工具组复用聊天区 storageKey
- `#39` 与 `#53`（跨维度）：乐观命令的 `createdAt` 忽略原始 `issuedAt`

## 1. 修复总览

### 1.1 批次划分

| 批次 | 目标 | 覆盖条目 |
|---|---|---|
| Batch 0 | 先让测试可编译、子模块改动可复现 | `#23`、`#68`、`#10` |
| Batch 1 | 后端事实正确性：标题、撤销、账本、搜索、窗口会话 | `#1`、`#2`（后端部分）、`#4`、`#6`、`#8`、`#9`、`#11`、`#14`、`#19`、`#24`、`#29`、`#30`、`#31`、`#32`、`#33`、`#35`、`#36`、`#45`、`#67`、`#7` |
| Batch 2 | 前端乐观命令、投影对账与流式交互 | `#3`、`#12`、`#13/#25`、`#15/#26`、`#16/#27`、`#22/#28`、`#37`、`#39/#53`、`#40`、`#41`、`#42/#52`、`#43/#57`、`#55` |
| Batch 3 | 前端标题合并、重命名、草稿与恢复 | `#2`（前端部分）、`#20`、`#21`、`#46`、`#47`、`#48`、`#49`、`#58`、`#59`、`#60`、`#61`、`#62`、`#64`、`#65`、`#66` |
| Batch 4 | 安全、样式与低价值清理 | `#18`、`#44`、`#50`、`#63` |
| 不成立 / 既有机制覆盖 | 代码已正确、OCR 判断有误或由既有恢复链路覆盖 | `#5`、`#34`、`#38`、`#45`、`#51`、`#54`、`#56` |

### 1.2 已核伪报 / 无需修改

| OCR 编号 | 位置 | 核查结论 |
|---|---|---|
| `#5` | `Cute-agent-app/src/main/resources/db/migrations/20261214_session_title_source.sql:3` | 本仓库所有 `db/migrations/*.sql` 均使用 MySQL 的 `AFTER` / `COMMENT` 语法，H2 集成测试不会执行这些迁移文件；不按跨库脚本修，避免制造与既有迁移风格不一致的改动。 |
| `#34` | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java:1165` | OCR 认为未知 `title_source` 会回落 `default` 并覆盖原来源；但 `upsertSessionOnRunStart` 的判断以**库里原值** `title_source` 为准（只有 `default` 或 `run_count=0 AND first_input` 才覆盖），未知值不会被自动覆盖。补一条 mapper 集成测试锁住即可。 |
| `#38` | `ui/src/conversation/data/conversationProjectionStore.ts:472` | 当前 `applyDelta` 的 `set` 已调用 `reconcileOptimisticCommands(working.rowsById, working.state)`，并非未对账。补测试防止后续删除即可。 |
| `#51` | `ui/src/pages/Home/index.tsx:259` | `readInitialViewedSessionId(scope, restoreReason)` 只在 `restoreReason === "reload"` 时读指针，冷启动返回 `null`；OCR 的“冷启动误显示旧会话”不成立。 |
| `#54` | `ui/src/conversation/data/conversationProjectionStore.ts:437` | `set` 与 `get` 之间是同步执行的；被拒绝时返回原 state 对象，`applied` 与 `before` 为同一引用，不会广播。若未来加并发写入再考虑 generation 校验。 |
| `#56` | `ui/src/conversation/data/conversationProjectionSync.ts:179` | `subscribeSessionsIndexChanged` 已被 `ui/src/pages/Home/useRecentSessions.ts:167` 使用；真正的问题是搜索缓存不刷新（见 `#47`），不是广播没人消费。 |
| `#45` | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java:162` | 幂等命中只返回 `accepted`，但前端收到 ACK 后会重建会话连接并重新拉快照；本进程仍活着的 run 由 `AgentRunFollowApplicationService` 绑定 live projection，进程已死亡的 `RUNNING` 孤儿由 `BackgroundRunReconciler` 收敛到 `SERVER_RESTART`。因此不需要在幂等分支重复 dispatch 或新造恢复机制，补文档与单测锁住语义即可。 |

## 2. Batch 0 — 先恢复可编译与可复现

### F0-1 `#23` 更新 `list` 的两参数测试调用
- 位置：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java:143`；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java:335、369、487`
- 根因：`list` 新增 `query` 参数后没有保留两参重载，测试仍以 `controller.list(1, null)` / `controller.list(null, null)` 调用，模块测试编译失败。已核对 `ConversationHistoryControllerTest` 确实存在 3 处两参调用。
- 修复方式：
  1. 不为了测试给生产 Controller 增加两参重载（Controller 只有 HTTP 入口，保留一个三参方法更清晰）。
  2. 把测试中 3 处调用改为 `controller.list(limit, null, null)`，并补一条带 `query` 的测试：`controller.list(10, null, "关键词")` 走搜索分支且返回 `hasMore=false`。
  3. 全仓搜索 `controller.list(` 的其他调用方确认没有遗漏。
- 验证：`mvn -pl Cute-agent-app -am test-compile` 通过；`ConversationHistoryControllerTest` 通过。

### F0-2 `#68` 测试 fake 补齐 `rewindTurn`
- 位置：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerWriteRepository.java:98`；`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentSessionPortRaceTest.java:58`
- 根因：接口新增抽象方法 `rewindTurn`，测试内部类 `ConcurrentDialogueSessionRepository` 没有实现，测试编译失败。已核对实现类只有生产实现与该测试 fake 两处。
- 修复方式：
  1. 在 `ConcurrentDialogueSessionRepository` 中补 `rewindTurn` 和 `lockSessionForRewind` 的测试实现（分别返回 `0` / `true`），保证并发测试编译与执行不依赖真实数据库。
  2. 不把接口方法改成 `default`，避免生产实现漏写时静默无操作。
- 验证：`mvn -pl Cute-agent-app -am test-compile` 通过。

### F0-3 `#10` 提交子模块改动并更新 gitlink
- 位置：`Cute-BrowserStack:0`（父仓库 gitlink）
- 根因：`git -C Cute-BrowserStack status` 显示子模块内有大量未提交修改（`BrowserSkill/apps/extension/...` 等），父仓库记录的仍是旧提交 `c57584f...`；新克隆或切分支会丢失这些浏览器侧改动。
- 修复方式：
  1. 在 `Cute-BrowserStack` 内跑对应测试（至少 `BrowserSkill` 受影响的扩展测试），确认无误后在子模块内提交，得到新的 commit SHA。
  2. 在父仓库 `git add Cute-BrowserStack`，确认 diff 从 `-dirty` 变成新的 `Subproject commit <sha>`。
  3. 若这批浏览器侧改动不属于本次任务，则在交付说明里明确列出，不要用 `-dirty` 状态冒充已提交。
- 验证：`git -C Cute-BrowserStack status --short` 为空；`git diff -- Cute-BrowserStack` 显示新旧 SHA 变化。

## 3. Batch 1 — 后端事实正确性

### F1-1 `#4`、`#6` 标题规范化与 Unicode 截断
- 位置：
  - `Cute-agent-app/src/main/resources/db/migrations/20261214_session_title_source.sql:12`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/SessionTitlePolicy.java:41`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/GeneratedTitleParser.java:96`（同类问题一并处理）
- 根因：
  - 迁移脚本判断占位标题时没有 `TRIM`，`'  新对话  '` 会被回填成 `first_input`，与 `SessionTitlePolicy.isMeaningful` 的判定不一致。
  - `SessionTitlePolicy.truncate` 与 `GeneratedTitleParser.truncate` 使用 `length()/substring()`，按 UTF-16 code unit 截断，可能把 emoji 等代理对切成非法字符。
- 修复方式：
  1. 迁移 SQL 改为：`WHEN title IS NULL OR TRIM(title) = '' OR TRIM(title) = '新对话' THEN 'default'`，与 Java 的 `trim()` 口径一致；该迁移尚未提交，直接修改原文件。
  2. 在 `SessionTitlePolicy` 增加统一的按 code point 截断实现，例如：用 `codePointCount(0, len)` 判断长度，用 `offsetByCodePoints(0, maxChars)` 取子串；`GeneratedTitleParser.truncate` 复用同一套逻辑（或抽一个小工具方法），保证标题重复逻辑不分裂。
  3. 不再保留两处各自实现的 `substring(0, maxChars)`。
- 验证：单测覆盖 `' 新对话 '`、纯空白、30 个边界字符、含 emoji 的 30 字符标题；迁移脚本用一条临时 SQL 验证回填结果。

### F1-2 `#8`、`#9` 控制器错误语义修正
- 位置：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionInboxController.java:48`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java:94`
- 根因：
  - `String.valueOf(body.get("requestId"))` 在字段缺失或为 `null` 时生成字符串 `"null"`，绕过下游的 `isBlank` 校验，报错变成“该请求不属于当前会话”。
  - 重命名接口把所有异常都映射成 `UN_ERROR` 并透出 `e.getMessage()`；会话不归属时，前端无法区分 403 与普通错误。
- 修复方式：
  1. `AgentSessionInboxController.rewind` 改为安全取值：
     ```java
     Object rawRequestId = body == null ? null : body.get("requestId");
     String requestId = rawRequestId == null ? null : String.valueOf(rawRequestId);
     ```
     并把 `body` 改为可空处理或新增 `RewindSessionReqVO`（与 `RenameSessionReqVO` 保持一致），避免 `Map<String, Object>` 手工取值。
  2. `AgentConversationHistoryController.rename` 在通用 `catch (Exception e)` 之前增加 `catch (SessionOwnershipDeniedException e)`，返回 `ResponseCode.FORBIDDEN`（参考 `AgentSessionInboxController.forbidden`）；通用异常返回统一文案，详细异常写日志。
  3. 两个接口的测试补：缺 `requestId`、非 owner、会话不存在三种情况，断言错误码与文案。
- 验证：对应 Controller 测试通过；手工调用缺字段请求不再出现 `"null"`。

### F1-3 `#11`、`#67`、`#2`（后端语义） 撤销的并发与状态守卫
- 位置：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRewindApplicationService.java:43`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRewindApplicationService.java:49`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerWriteRepository.java:60`
- 根因：
  - 只校验“传入 requestId 对应 run”的状态；续跑（HITL resume）共享同一 `turnId` 时，旧 run 已结束、新 run 仍 RUNNING/WAITING_INPUT，当前校验会放行，随后 `softDeleteRunsByTurn` 把活动 run 一起删掉。
  - “仅最后一轮”校验和 soft-delete 分属独立读写，事务内没有锁，两个并发请求或“撤销同时新起一轮”可能撤销已被覆盖的轮次。
- 修复方式：
  1. 在 `ConversationRewindApplicationService.rewindLastTurn` 里**先按会话查最新 run**（按 `create_time DESC, id DESC`），由最新 run 推导 `turnId`，不再以传入 run 的 `turnId` 为准；若最新 run 的 turn 与传入 requestId 所属 turn 不一致，直接返回“只能撤销最后一轮”。
  2. 校验该 `turnId` 下**所有未删除 run** 的状态：任一为 `RUNNING` 或 `WAITING_INPUT` 都拒绝。查询方法放到 `IExecutionLedgerReadRepository`（例如 `queryRunsByTurnId`）或 mapper 里，避免只看一行。
  3. 消除 TOCTOU：在 `rewindTurn` 开始时对会话行加行锁（新增 mapper `SELECT session_id FROM ai_agent_dialogue_session WHERE session_id = #{sessionId} AND deleted = 0 FOR UPDATE`），再在同一事务内做最新轮校验与删除；或者让 `softDeleteRunsByTurn` 带条件 `AND NOT EXISTS (SELECT 1 FROM ai_agent_dialogue_run r2 WHERE r2.session_id = ... AND r2.turn_id = ... AND r2.status IN (RUNNING, WAITING_INPUT) AND r2.deleted = 0)` 并检查受影响行数。推荐行锁 + 受影响行数双重保护。
  4. `rewindTurn` 改为返回受影响行数或布尔值，Service 在受影响为 0 时抛异常，不打印“撤销成功”。
  5. 前端传入的 requestId 见 F3-7：优先使用该轮用户输入行的稳定 `runId`（首个请求），后端靠 `turnId` 归并续跑。
- 验证：新增并发/续跑单测：① 同 turn 有活动续跑 run 时返回拒绝；② 查询最新轮后另一个线程插入新 run 时，撤销要么等锁后发现最新轮变化而拒绝，要么因条件更新影响 0 行而失败；③ 普通单 run 撤销仍成功。

### F1-4 `#1`、`#14` 撤销后的会话汇总重算
- 位置：`Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml:373`、`:378`
- 根因：
  - `recomputeSessionAfterRewind` 重算了 `run_count`、`status`、`latest_*`、`last_active_at`，但没有重算 `title/title_source`（OCR 描述为“恢复了标题但没清 `title_request_id`”，实际 SQL 连标题都没恢复），撤销首轮后生成的 AI 标题会残留；`title_request_id`/`title_generated_at` 也保留旧值。
  - `last_active_at` 从剩余 run 重算，但 `update_time = NOW()`，导致列表按 `last_active_at` 排序与更新时间不一致。
- 修复方式：
  1. 在 `recomputeSessionAfterRewind` 里先把 `last_active_at` 的子查询结果抽成同一个表达式，`update_time` 也赋同一个值（或使用 MySQL 用户变量/派生表 join），保证二者一致。
  2. 按剩余 run 重算标题（仅当当前 `title_source IN ('default','first_input','generated')` 时）：
     - 剩余 run 为空：`title = '新对话'`、`title_source = 'default'`，清空 `title_request_id`、`title_generated_at`；
     - 剩余 run 存在：取剩余 run 中首个非空 `query_text` 生成 `first_input` 标题，`title_source = 'first_input'`，清空 `title_request_id`、`title_generated_at`；
     - `custom` / `delegated` 标题及来源保持不变。
     实现上可以在 Service 里先查剩余首个 query，再把计算好的字段传给 update；或单条 SQL 用子查询完成。推荐单 SQL，避免一次额外往返。
  3. 对应 mock/集成测试覆盖：撤销首轮 generated 标题 → 回到 default；撤销非首轮 → 标题保留；自定义标题撤销后保留。
- 验证：`dialogue_run_ledger_mapper` 集成测试 + 撤销接口测试。

### F1-5 `#19` 标题生成去重改为按 requestId
- 位置：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionTitleApplicationService.java:47`
- 根因：`IN_FLIGHT` 以 `sessionId` 为 key；撤销后旧生成任务可能仍在跑，新首轮请求因 `IN_FLIGHT.add(sessionId)` 失败而被静默跳过，永远拿不到 AI 标题。
- 修复方式：
  1. 将去重 key 改为 `sessionId + ":" + requestId`（或直接 `requestId`），`generateAndPersist` 的 `finally` 移除同一个 key。
  2. `eligible` 已有 `latestRequestId == requestId` 的二次校验，因此旧任务写回会被 SQL 守卫拒绝，不会回写旧标题。
  3. 如需在撤销时立刻释放旧任务占位，可加 `forget(sessionId, requestId)`，但按 requestId 隔离后不是必需。
- 验证：单测模拟“旧任务未结束 → 撤销 → 新首轮提交”，断言新 requestId 可以调度；旧任务结束写回被来源/requestId 守卫拒绝。

### F1-6 `#30` `createRun` 的 requestId 幂等竞态
- 位置：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java:135`
- 根因：`queryRunByRequestId` 返回 `null` 后执行 `insertRun`，并发请求（提交与派发）可能同时通过查询，第二个 insert 命中 `uk_dialogue_request_id` 唯一键；异常被 catch 后返回 `null`，外层 `persistAcceptedRun` 认为账本写入失败，可能留下接受但无 run 事实的窗口。
- 修复方式：
  1. 把“插入或复用”收敛为原子操作：mapper 提供 `insertRunIfAbsent`，使用 `INSERT ... ON DUPLICATE KEY UPDATE id = id`（或 `INSERT IGNORE`），返回受影响行数；受影响 0 表示已存在。
  2. `createRun` 流程：先 `insertRunIfAbsent`；若已存在则按 requestId 查询既有 run，校验 sessionId 一致后直接返回 `existing.getId()`；只有本次真正插入（受影响 1）才执行 `upsertSessionOnRunStart`，避免 `run_count` 被重复累加。
  3. 去掉“先查后插”的窗口；保留现有事务与失败补偿，但补偿只针对本次插入后后续步骤失败的情况。
  4. 说明：不建议在 `@Transactional` 方法内部 catch `DuplicateKeyException` 后继续同一事务（部分数据库/驱动会把事务标记为只回滚），SQL 层的 `ON DUPLICATE KEY` 更稳。
- 验证：并发测试（10 个线程用同一 requestId 调 `createRun`）断言只产生 1 行 run、`run_count == 1`、所有调用都拿到同一个 id；不同会话复用 requestId 仍返回失败。

### F1-7 `#29`、`#45` accepted run 的失败/重放路径（已复核 + 加固）
- 位置：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java:162`、`:195`
- 现状分析：
  - `scheduleDispatch` 的外层 catch 已经调用 `activeAgentRunRegistry.end`，但 `persistAcceptedRun` 返回 `false` 时当前代码仍会继续释放队列并调度派发；如果后续 `initializeRun` 也失败，就可能出现“已返回 accepted、账本没有 run / run 停在 RUNNING”的状态。
  - 重放同一 requestId 且 run 已落库时直接返回 accepted，不再挂流；前端提交成功后会 `resyncSessionConnection` 重连快照，因此前端主链路影响有限，但服务端接口语义需要明确。
- 修复方式（先补用例再定）：
  1. 为 `persistAcceptedRun=false` 与 `scheduleDispatch` 抛异常写单测，确认 `activeAgentRunRegistry` 中该 requestId 被清理、会话可立即重新提交。
  2. 把失败快路径收紧：`persistAcceptedRun` 失败时不要先释放 held messages；在 `tryClaimDispatch` 后的整个失败路径统一 `end(requestId)`（包括 `persistAcceptedRun` 返回 false 且不再调度的分支）。
  3. 对已存在 run 的幂等返回，增加状态字段（如 `status`)或文档说明调用方应走快照/SSE 续流；服务端补“RUNNING 但无活跃进程”的恢复/收口策略（可在现有重启恢复任务里处理，不在本方案新造机制）。
- 验证：新增单测/集成测覆盖重复提交、持久化失败、调度失败三个场景，观察 registry 与账本状态一致。

**执行结论**：
- `#29` 已按根因收紧：`persistAcceptedRun` 返回 false 或调度抛异常时立即 `activeAgentRunRegistry.end(requestId)`，且失败快路径不释放 held 消息、不调度派发；新增单测覆盖持久化失败、同 requestId 重试、投影登记失败与 deferred dispatch 失败。
- `#45` 经核对不成立：幂等命中的价值是避免重复执行，不是重播执行；前端 `resume` 后通过 `resyncSessionConnection` 重新拉会话快照并重连观察流，后端 `AgentRunFollowApplicationService` 会按 session 绑定 live projection，`BackgroundRunReconciler` 负责处理进程重启遗留的 `RUNNING` 孤儿。因此保留 `accepted` 幂等语义，不增加第二条执行路径。

### F1-8 `#31`、`#36` 标题来源字段一致性
- 位置：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java:771`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java:144`
- 根因：
  - 查询时从首轮 query 恢复了 `first_input` 标题，但 `titleSource` 仍可能是 `default`（迁移后的历史数据），前端按来源优先级比较时会继续采用本地旧标题。
  - Replay 直接把 `session.getTitleSource()` 透传出去，历史行可能是 `null` 或未知值，前端无法排序。
- 修复方式：
  1. `applyRestoredTitle`：当 `titleSource` 为空或解析为 `DEFAULT` 时，把 `titleSource` 规范化为 `FIRST_INPUT`；`CUSTOM`/`DELEGATED`/`GENERATED` 保留原来源。标题与来源必须成对更新。
  2. `ConversationHistoryReplayService` 输出前统一经 `SessionTitleSource.fromCode(...).code()` 规范化；当标题是空白/占位时回落 `DEFAULT`，保证返回值永不为 `null` 或未知字符串。
  3. 对比 `ExecutionLedgerQueryServiceImpl.restoreSessionTitle`（单个恢复）与 `restoreSessionTitles`（分页批量恢复），两处走同一个规范化方法。
- 验证：单测覆盖 source 为空/`default`/未知/`custom` 四种输入，断言 `titleSource` 与标题一致；前端合并逻辑复用同一比较函数（见 F3-3）。

### F1-9 `#35` 后台唤醒轮不覆盖最近问题预览
- 位置：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/AgentExecutionRecorderImpl.java:1128`
- 根因：`existingMeaningful` 分支直接 `defaultIfBlank(queryText, existing.getLatestQueryText())`，没有排除 `TRIGGER_SOURCE_BACKGROUND_TASK`；后台唤醒的内部 prompt 会替换会话列表中展示的“最近问题”。
- 修复方式：
  1. 把 `backgroundWake` 的判断提前到方法开头（在 `existingMeaningful` 分支之前）。
  2. `existingMeaningful` 分支在 `backgroundWake == true` 时保留 `existing.getLatestQueryText()`，只在普通用户轮用当前 `queryText` 更新。
  3. 检查 `upsertSessionOnRunStart` 的 `latest_query_text = VALUES(latest_query_text)` 是否需要同样守卫；由于 Java 侧传入的就是旧值，SQL 无需再改。
- 验证：单测：已有标题的会话收到后台唤醒 query，`latestQueryText` 不变；普通轮次会更新。

### F1-10 `#32`、`#33` 会话搜索 LIKE 通配符转义
- 位置：
  - `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml:366`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java:688`
- 根因：搜索词直接拼进 `LIKE CONCAT('%', #{query}, '%')`，用户输入 `%` 会匹配该用户全部会话、`_` 会变成任意字符，既偏离搜索语义，也会在大数据量下触发无谓扫描。
- 修复方式：
  1. 采用固定转义字符 `!`（避免反斜杠在 SQL/XML 中的转义问题）：
     - Service 层：`query.trim()` 后先替换 `!` → `!!`、`%` → `!%`、`_` → `!_`；
     - Mapper 层：`title LIKE CONCAT('%', #{query}, '%') ESCAPE '!' OR latest_query_text LIKE CONCAT('%', #{query}, '%') ESCAPE '!'`。
  2. 如果搜索词 trim 后为空，Service 直接返回空列表（当前已判断 `isAnyBlank`，保持）。
  3. 只改这一处搜索入口，不顺手改其他无关 LIKE 查询。
- 验证：mapper 集成测试用 `%`、`_`、`!`、普通中文关键词分别查询，断言按字面量匹配；CI 数据库同时覆盖 MySQL 和 H2 MySQL 模式。

### F1-11 `#24` `tool.window_close` 后同步清理网关会话表
- 位置：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelay.java:57`；`BskFrameRelay.java:799`
- 根因（已核对扩展实现）：扩展的 `tool.window_close` 返回 `stopped_session_ids`；扩展在主动关闭窗口时会设置 `expectedClose` 并跳过 `session.window_closed` 事件，因此网关不能只依赖事件，必须处理 `tool.window_close` 的成功响应。当前 `trackSessionOutcome` 只处理 `tool.session_ensure` 与 `tool.session_stop`，关窗后 `session.list` 仍残留已停止会话。
- 修复方式：
  1. 扩展 `BskCliRelay.trackSessionOutcome`：当方法为 `METHOD_TOOL_WINDOW_CLOSE` 且结果为成功时，读取响应中的 `stopped_session_ids` 数组，交给 `BskFrameRelay` 新增方法 `unregisterSessions(connectionId, List<String> sessionIds)` 逐条移除并通知 `SessionEventListener`。
  2. 若响应缺少 `stopped_session_ids`（旧扩展版本），退化处理：从请求帧读取 `window_id`/`window_name`，按 `TrackedSession` 的 `agentWindowId`/`windowName` 匹配同连接下的会话并移除。
  3. 不清空其他窗口的会话；只移除属于本次关闭窗口的 session。
- 验证：`BskCliRelayTest` 增加 “window_close 响应带 stopped_session_ids 后 session.list 为空”；再补一条旧扩展无 ids 时按 window_name 匹配的用例。

### F1-12 `#7` 未使用的 `registerSession` 四参重载（低价值清理，可选）
- 位置：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskFrameRelay.java:799`
- 现状：生产代码只走六参重载，四参重载目前仅被 `BskCliRelayTest` / `BskFrameRelayTest` 中约 15 处测试调用；不是正确性缺陷。
- 建议：如要清理，先把测试统一改成六参（后两位传 `null, null`），再删除四参重载；若想减少无谓 diff，可批注 `@VisibleForTesting` 后保留。不单独为此开修复批次。

**执行结论**：保留四参测试重载，不为低价值 maintainability 项扩大约 15 处测试调用 diff；生产路径已统一走六参重载，不影响行为。

## 4. Batch 2 — 前端乐观命令、投影与流式交互

### F2-1 `#3` `resume` 失败时不得继续发送
- 位置：`ui/src/components/ChatView/useConversationStream.ts:2664`
- 根因：“保留并发送”按钮使用 `sessionInboxApi.resume(...).finally(() => sendMessage(...))`；resume 被拒绝或抛异常时仍会发送，队列与当前 run 状态不一致。
- 修复方式：
  1. 改为 `async` 处理：`try { const result = await sessionInboxApi.resume(sessionId); if (result?.accepted === false) throw new Error(result.message || "恢复队列失败"); sendMessage(inputInfo, injectRetryDepth, undefined, "keep"); } catch (e) { toast.error(...); }`。
  2. 取消按钮的 `for` 循环同理：单条取消失败时停止并提示，不要继续发送。
  3. 发送期间可给按钮加 busy 态防止重复触发（如果现有 toast action 支持）。
- 验证：`useConversationStream` 现有测试补两条：resume reject → 不调用 sendMessage 且提示错误；resume 成功 → 调用一次。

### F2-2 `#15/#26`、`#16/#27`、`#22/#28` 统一乐观命令收口
- 位置：`ui/src/components/ChatView/useConversationStream.ts:2566`、`:3214`、`:3304`
- 根因：同一条命令在不同终态分支中，有的只调 `pendingCommandRegistry.resolveRejected`，有的只调 `dropOptimisticCommand`，还有的只 `console.warn`。漏掉 store 清理会留下永久 RUNNING 的占位轮次；漏掉 registry 清理会在刷新后水合出幽灵轮次；被拒时无 toast 则用户不知道消息未送达。
- 修复方式：
  1. 在 `useConversationStream` 内新增一个本地 helper（不新增公共抽象）：
     ```ts
     const settleOptimisticCommand = (sessionId: string, commandId: string, accepted: boolean) => {
       if (accepted) pendingCommandRegistry.resolveAccepted(sessionId, commandId);
       else pendingCommandRegistry.resolveRejected(sessionId, commandId);
       useConversationProjectionStore.getState().dropOptimisticCommand(commandId);
     };
     ```
     仅在服务端**已给出终态**的分支调用；正常 accepted 且 run 已同步到快照的路径保留现有对账逻辑即可。
  2. `isAgentGuidanceMode` / `isAgentHeldMode` 分支：入队成功或已送达时 `pendingCommandRegistry.resolveAccepted` + `dropOptimisticCommand`；held 时 `resolveRejected` + `dropOptimisticCommand` + warning toast。
  3. inject fallback 的 `new_run` / `held` / `accepted` / catch 分支全部走同一 helper；`accepted===true` 用 accepted 语义，其余用 rejected 语义。
  4. inject 主动调用被拒或抛异常时，`console.warn` 之外补 `toast.warning(data?.message || "消息未被接受，请重试")` / `toast.error("消息注入失败，请重试")`。
  5. 直接 `injectActiveRun` 的 accepted 分支也已统一走 helper，避免注入不产生新 turn 时留下无法被快照回收的乐观占位。
- 验证：单测覆盖 guidance、held、fallback 的 new_run/held/accepted/异常四条分支，断言 `optimistic` 中无残留且 `pendingCommandRegistry.list(sessionId)` 为空。

### F2-3 `#37` `userInput` 归一化保留对账字段
- 位置：`ui/src/conversation/protocol/rows.ts:516`
- 根因：`normalizeRowPayload` 的 `userInput` 分支只保留 `text/attachments/accepted`，丢掉 `sourceCommandId` 与 `provisional`；服务端行即使带这两个字段也无法参与乐观命令回收。
- 修复方式：
  1. 在 `UserInputPayload` 归一化中补：
     ```ts
     sourceCommandId: optionalString(source.sourceCommandId),
     provisional: optionalBoolean(source.provisional),
     ```
  2. 确认 `reconcileOptimisticCommands` 读取字段的路径与此一致（`optimisticCommands.ts:27` 已读取 `sourceCommandId`）。
- 验证：给 `rows.ts` 协议归一化测试补含 `sourceCommandId` 的行，断言归一化后字段仍在，且 `reconcileOptimisticCommands` 能回收对应 command。

### F2-4 `#39/#53` 乐观命令保留原始提交时间
- 位置：
  - `ui/src/conversation/data/conversationProjectionStore.ts:691`、`:718`
  - `ui/src/conversation/data/useConversationProjection.ts:117`
  - `ui/src/conversation/data/pendingCommandRegistry.ts`
- 根因：`pendingCommandRegistry.add` 写入 `issuedAt`，但 `hydrateOptimisticCommands` 使用 `Date.now()`，`addOptimisticCommand` 也强制覆盖 `createdAt`；刷新后多个 pending 命令都变成“刚刚提交”，排序与展示顺序错乱。
- 修复方式：
  1. `addOptimisticCommand` 接受调用方传入的 `createdAt`（缺省才用 `Date.now()`），不要无条件覆盖。
  2. `hydrateOptimisticCommands` 的入参增加 `createdAt`（映射自 `item.issuedAt`），store 内写入 `createdAt: command.createdAt ?? Date.now()`。
  3. `useConversationProjection` 水合时传 `createdAt: item.issuedAt`；发送时 `addOptimisticCommand` 也传同一个时间戳（与 `pendingCommandRegistry.add` 保持同一时钟值）。
- 验证：单测：两个不同 `issuedAt` 的 pending 命令水合后顺序与时间戳保持；`buildOptimisticRows` 仍按 `createdAt` 升序。

### F2-5 `#40` delta 改变会话状态时广播会话索引
- 位置：`ui/src/conversation/data/conversationProjectionStore.ts:441`（`applyDelta` / `applyDeltas`）
- 根因：只有 `applySnapshot` 在状态变化时调用 `publishSessionsIndexChanged()`；delta 路径修改 `status` 后其他标签页不会重取会话列表，侧栏运行态滞后。
- 修复方式：
  1. 在 `applyDelta` / `applyDeltas` 应用前后记录 `beforeStatus = current.status`，成功 `set` 后若 `get().sessions[sessionId]?.status !== beforeStatus`，调用 `publishSessionsIndexChanged()`。
  2. 保持现有防抖（`publishSessionsIndexChanged` 内部已有 debounce），避免每个 delta 都广播。
  3. 考虑抽一个本地函数 `notifySessionStatusChanged(sessionId, previousStatus)`，snapshot/delta 共用同一判断，防止以后新增路径再漏。
- 验证：store 单测：delta 把 status 从 RUNNING 改为 SUCCESS 时调用一次广播；状态没变时不调用。

### F2-6 `#41` `inputRouting` 安全兜底
- 位置：`ui/src/conversation/protocol/rows.ts:698`
- 根因：未知 `mode` 落到 `startNow`，异常/版本不匹配的响应可能绕过 `guide/choice/reject` 语义直接开新 run；`queueSize: Number(x) || 0` 会接受负数、`Infinity` 等值。
- 修复方式：
  1. 未知 mode 改为 `"reject"`（或 `"guide"`，但推荐拒绝，宁可不发也不错误启动新 run），同时把 `reasonCode` 兜底为 `"ROUTING_UNSUPPORTED"`，便于前端提示。
  2. `queueSize` 规范为有限非负整数：`const size = Number(inputRoutingRaw.queueSize); queueSize: Number.isFinite(size) && size > 0 ? Math.floor(size) : 0`。
  3. 同步检查 `useConversationStream` 对 `inputRouting.mode` 的分支是否覆盖所有枚举值（当前有 resolve/clear 弹窗逻辑）。
- 验证：协议单测：未知 mode → reject；`queueSize` 为 `-1`/`Infinity`/`"abc"` → 0，`"3"` → 3。

### F2-7 `#42/#52` 刷新后的命令对账正确收口
- 位置：`ui/src/conversation/data/useConversationProjection.ts:126`；服务端 `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentCommandController.java:44`
- 根因：服务端对每个请求的 commandId 返回 `{ commandId, accepted, requestId?, status? }`；前端不论 `accepted` 真假都调 `resolveAccepted`，且 `optimistic` store 中不清理，导致被拒/未受理命令刷新后仍渲染假 RUNNING 轮次。
- 修复方式：
  1. 对账结果按 `commandId` 建立 Map；对每个 pending 命令：
     - `item?.accepted === true`：`pendingCommandRegistry.resolveAccepted`，`optimistic` 交由快照/delta 对账（不提前删，避免消息闪断）；
     - `item?.accepted === false`：`pendingCommandRegistry.resolveRejected` + `dropOptimisticCommand`；
     - 响应缺失该 commandId：按 rejected 收口并 `dropOptimisticCommand`（服务端当前总会返回，这里只是防御）。
  2. 对账失败（网络异常）保持 pending 不动，下次刷新重试；仍受 24h 过期清理。
  3. 同时更新 `pendingCommandRegistry` 的注释：`resolveAccepted` 表示服务端已确认接受，而不是“两种结果都收口”。
- 验证：单测：accepted=true 保留 optimistic 等待快照/由快照回收；accepted=false 与缺失项被 reject+drop；`.catch` 保留 pending。

### F2-8 `#43/#57` 检查视图强制展开工具组
- 位置：`ui/src/conversation/render/ConversationTurnView.tsx:498`；`ui/src/components/Dialogue/tools/useToolCardOpen.ts:22`
- 根因：`defaultToolGroupsOpen` 只作为“无持久值时的种子”，但检查视图仍复用聊天区同一个 `storageKey`，之前折叠过的组在检查视图仍保持折叠。
- 修复方式：
  1. 当 `defaultToolGroupsOpen` 为 true 时，传 `storageKey=""`（`useToolCardOpen` 对空 key 退化为纯 `useState(defaultOpen)`），或使用独立命名空间 `tool-group-inspect:${sessionId}:${rowId}`。
  2. 若用户期望在检查视图也能手动折叠，使用独立命名空间更合适；若期望“检查视图始终展开”，用空 key 最直接。二选一，不要两种机制叠加。
- 验证：`ConversationTurnView` 渲染测试：先以聊天模式折叠该组，再以 `defaultToolGroupsOpen=true` 渲染，断言组展开；切换 session 不串状态。

### F2-9 `#55` 清理不活跃会话时同步清理乐观命令
- 位置：`ui/src/conversation/data/conversationProjectionStore.ts:337`
- 根因：`evictInactiveSessions` 只删除 `sessions`，`optimistic` 里的命令只在显式 drop/reset/对账时移除；长驻标签页可能累积，丢失 ACK 的命令会长期占位。
- 修复方式：
  1. 在 `evictInactiveSessions` 返回被淘汰的 sessionId 列表，或在 `set` 回调里同时裁剪 `optimistic` 中 `sessionId` 已被淘汰且 `activeConsumers <= 0` 的条目。
  2. 同时清理超过 24h 的 optimistic 条目（与 `pendingCommandRegistry` 的 `MAX_AGE_MS` 对齐），避免另一个标签页的 pending 被误删：只有没有对应 localStorage pending 的 store 条目才按年龄清理。
- 验证：store 单测：超过 `MAX_INACTIVE_SESSION_PROJECTIONS` 时旧 session 的 optimistic 被清理，活动 session 不受影响。

### F2-10 `#12` 子代理名册采用投影的权威运行态
- 位置：`ui/src/utils/chat/subAgentRoster.ts:49`
- 根因：`mergeSubAgentProjection` 对已有条目直接 `merged.push(existing)`，忽略 `projection.running`；服务端已结束/仍在运行的子代理状态与本地旧名册不一致。
- 修复方式：
  1. 已有条目按投影校正状态：`const isRunning = running.has(childId);` 若 `existing.state` 与 `isRunning` 不一致，生成新对象 `{ ...existing, state: isRunning ? "run" : (existing.state === "run" ? "done" : existing.state) }`；已结束原因（failed/stopped）保留。
  2. 同步更新计数：运行数由合并后的条目计算，或直接以 `projection.running.length` 为准。
  3. 保持占位分支不变（无已有条目时仍用占位）。
- 验证：`subAgentRoster` 单测：已有 run 条目在投影中已不在 running → 变为 done；已有 done 条目在 running → 变 run。

### F2-11 `#13/#25` `new_run` 回退复用正常发送载荷
- 位置：`ui/src/components/ChatView/index.tsx:1955`
- 根因：inject 返回 `new_run` 时直接 `sendMessage({ message, collaborationMode, agentKey })`，缺少正常输入路径携带的 `productType` 等上下文字段。
- 修复方式：
  1. 抽出 `buildMessageInput(text)`：与 `GeneralInput.send` 使用同一份字段组装（包含 `productType`、当前附件/上下文、`collaborationMode`、`agentKey` 等，具体以正常路径 `send` 为准），`new_run` 回退处调用它。
  2. 不要把 `GeneralInput` 的内部状态复制到这里；只复用已有 `inputInfo` 构造逻辑。
- 验证：组件测试：inject 返回 `new_run` 时 `sendMessage` 入参包含当前 `productType`，与正常发送一致。

## 5. Batch 3 — 前端标题、侧栏、草稿与恢复

### F3-1 `#46`、`#62`、`#64` 重命名状态机
- 位置：`ui/src/pages/Home/ConversationSidebar.tsx:401`、`:439`、`:457`、`:466`
- 根因：
  - 失焦/回车提交时先清空编辑态，再异步调用重命名；失败只 `console.error`，草稿丢失且不能重试。
  - `renamingOriginalTitleRef` 是单例 ref，重命名请求未完成时开始编辑另一个会话会覆盖原始标题。
  - `onRenameSession` 是可选属性，未传时用户输入被静默丢弃。
- 修复方式：
  1. 把“正在编辑的对象”收敛为一个 state：`renaming: { sessionId, originalTitle, draft } | null`，提交时闭包捕获当前对象，不再依赖全局 ref。
  2. 增加 `renameSubmitting` 状态；提交期间禁用输入；防止 Enter 触发提交后又 blur 再提交（用 ref 标记或仅在 `renaming` 匹配时提交一次）。
  3. `commitRename` 变为 async：先 `await onRenameSession(sessionId, nextTitle)`，成功后才清空编辑态；失败 `toast.error` 并保留编辑态/草稿，让用户可重试。
  4. 入口处校验 `onRenameSession` 是否存在；不存在时不进入编辑态或保留原输入并提示，不静默丢弃。
  5. 顺带修正 `handleRecentSessionsWheel` 中 `searching ||` 的缩进（对应 `#63`，见 F4-4）。
- 验证：组件测试：成功提交后才清空；失败保留草稿且显示错误；快速切换编辑对象时提交的是各自原始标题；未传回调时不丢输入。

### F3-2 `#47` 搜索视图跟随重命名/标题更新/跨标签刷新
- 位置：`ui/src/pages/Home/useRecentSessions.ts:166`
- 根因：`searchResults` 是独立缓存，`subscribeSessionsIndexChanged` 的回调只调 `refreshRecentSessions()`；搜索面板打开时标题或会话列表变化不会更新搜索结果。
- 修复方式：
  1. 在 hook 内保存 `activeSearchQueryRef`（`searchSessions` 每次调用时记录 trim 后的 query，空 query 置空）。
  2. 抽出 `refreshSearchIfActive`：若 `activeSearchQueryRef.current` 非空则按当前 query 重新请求（复用现有 220ms 防抖与版本号），空则跳过。
  3. 在 `subscribeSessionsIndexChanged` 的 300ms 防抖回调里同时调用 `refreshRecentSessions()` 与 `refreshSearchIfActive()`；`handleRenameSession` 成功后如果侧栏搜索由父级控制，则由父级刷新列表触发同一广播/刷新。
  4. 组件卸载时清理 timer。
- 验证：hook 测试：搜索 `"foo"` 后触发 index 事件，断言再次以 `"foo"` 调用 `listSessions`；无搜索词时不额外请求。

### F3-3 `#48`、`#58`、`#59`、`#65` 标题合并统一优先级与回写
- 位置：
  - `ui/src/pages/Home/homeState.ts:194`、`:238`、`:244`
  - `ui/src/utils/conversationHistory.ts:194`、`:524`
  - `ui/src/pages/Home/index.tsx:1081`
- 根因：
  - `shouldAdoptRemoteTitle` 只比较来源 rank；远端 rank 更高但标题仍是空/“新对话”时会覆盖有效本地标题。
  - `mergeConversationHistoryPage` 的 `keepLocalTitle` 只看本地标题非空，不看来源 rank，本地 `first_input` 会永久压住服务端 `generated`。
  - `merge...summary` 无条件采用 `summary.titleSource`，旧响应可把高优先级标题降级。
  - `applyRemoteSessionTitle` 只改 `title/titleSource`，没有同步 `chatTitle`；流式/结算阶段仍可能用旧 `chatTitle` 重新生成标题。
- 修复方式：
  1. 抽一个纯函数（放在 `homeState.ts` 或新的小工具文件）：
     ```ts
     resolveTitleAdoption(localTitle, localSource, remoteTitle, remoteSource): {
       title: string; titleSource: SessionTitleSource; adopt: boolean
     }
     ```
     规则：远端为空或仍是占位标题 → 不采用；否则 rank 高者胜；rank 相同仅当本地为占位且远端非占位时采用。所有页面/工具合并统一调用它，不再各写一套 if。
  2. `mergeConversationHistoryPage` 用 `resolveTitleAdoption` 决定 `title` 与 `titleSource`（替代 `keepLocalTitle`）；`merge...summary` 同样替换无条件赋值。
  3. `applyRemoteSessionTitle` 采用时同时写 `title`、`titleSource`、`chatTitle`；并让 `toRecentSessionItem` 与 `deriveConversationTitle` 读取同一份有效标题，避免旧 `chatTitle` 回流。若本地还有未提交草稿，保持草稿逻辑不动。
  4. 不在 `conversationHistory.ts` 与 `homeState.ts` 各自维护一份 rank 表，统一 import 同一个 rank/比较实现。
- 验证：单测覆盖：远端占位 title + 高 rank 不覆盖；本地 custom 不被 generated 覆盖；本地 first_input 被 generated 覆盖；旧 summary 不降级 custom/generated；SSE 标题通知后 `title/chatTitle/titleSource` 三者一致。

### F3-4 `#49` 草稿存储按账号隔离
- 位置：`ui/src/pages/Home/index.tsx:306`；`ui/src/pages/Home/conversationDraftStorage.ts`
- 根因：草稿以 `cute.conversationDraft.v1:${productType}` 为 key 存 sessionStorage，不包含账号；同标签页登出再登录其他账号会读到上一个用户的草稿，删除会话也不清理对应条目。
- 修复方式：
  1. `viewedSessionScope` 改为包含稳定用户标识（`auth.user.id` 或 account，优先 id；不要用可能变化的昵称），例如 `scope = `${userId || "anonymous"}:${productType}``；`readConversationDrafts`/`writeConversationDrafts` 使用该 scope。
  2. 在 auth 用户切换/登出时重新初始化 `conversationDrafts`（丢弃旧 scope 的 state），或用 `useMemo` 按 scope 重建并写入新 scope；确认首帧 auth 未就绪时不会误写 anonymous。
  3. 删除会话或服务端确认会话不存在时，调用 `setConversationDraft(prev, sessionId, "")` 清掉该会话草稿（同时清 `toolTaskFilesBySession`）。
- 验证：切账号后草稿为空；同账号刷新后保留；删除会话后 sessionStorage 不再有该 sessionId 条目。

### F3-5 `#60`、`#66`、`#61` 首帧恢复会话的输入绑定与草稿清理
- 位置：`ui/src/pages/Home/index.tsx:392`、`:622`、`:819`
- 根因：
  - `currentConversation` 首帧直接带 `initialViewedSessionRef`，但 `draftRef` 仍为 `null`，`resetInput()` 也未调用；首帧输入/草稿可能绑定到错误目标或产生孤儿草稿。
  - 清理 viewed session 的路径没有同步清理 `conversationDrafts` 中的条目，重复失效会话会累积陈旧 key。
- 修复方式：
  1. 抽一个 `createDraftForConversation(conversation)`（与 `createNewChat` 中构造 `draftRef` 的字段一致），在 `currentConversation` 的 `useState` 初始化后同步设置 `draftRef.current`；或在同一个初始化函数中返回 `{ conversation, draft }`，避免首帧两套状态。
  2. 首帧恢复的是已有会话时，确保输入区使用该会话的 input/draft（调用 `resetInput()` 或在 `useEffect([currentConversation.sessionId])` 中重置 inputInfo，不要沿用上一次草稿）。
  3. 在所有“清空 viewed session”的路径（bootstrap 失效、会话不存在、`createNewChat` 替换旧草稿）里，对旧 `sessionId` 调 `setConversationDraft(prev, oldId, "")` 并清对应 pending files；`createNewChat` 已有部分逻辑，统一复用。
  4. 当前仓库没有真正的删除会话接口（侧栏 delete 仅打日志）；若后续补删除 API，必须走同一清理 helper。
- 验证：单测/手工：刷新停在已有会话 → 输入并发送，目标 sessionId 与当前会话一致；引导完成前输入不会写到临时新 id；bootstrap 失败后 sessionStorage 无残留草稿。

### F3-6 `#20`、`#21` 撤销回填输入与加载态
- 位置：`ui/src/components/ChatView/index.tsx:1199`、`:1230`
- 根因：
  - 撤销成功只 `setComposerDraft(query)`，没有调用 `onInputDraftChange`，受控的 `inputDraft` 可能仍是旧值。
  - 判断“没有可撤销轮次”只等 `loading`（流式加载），没等 `mainProjection.ready`；快照未到就误报。
- 修复方式：
  1. `handleUndoLastTurn` 开头加 `if (!mainProjection.ready) return;`（或禁用按钮），确保快照已到再读取 `turns`。
  2. 撤销成功回填时同时调用 `setComposerDraft(query)` 与 `onInputDraftChange?.(query)`，与队列编辑路径（`index.tsx:1898`）保持一致；确认 `GeneralInput` 收到后光标与输入框状态正确。
  3. 若 `mainProjection.reload()` 之后旧轮次短暂仍显示，可在 reload 前设置局部 `undoing` 防止重复点击（可选，先按现有 UI 验证）。
- 验证：组件测试：未 ready 时不弹“没有可撤销”；撤销成功回填后 `inputDraft` 同步更新。

### F3-7 `#2` 前端撤销使用稳定的轮次身份
- 位置：`ui/src/components/ChatView/index.tsx:1203`
- 根因：撤销取 `lastTurn?.runId || header?.runId || userInput?.runId`；一轮有多个 run（HITL 续跑）时 `lastTurn.runId` 是最后一个 run，可能与后端要求的稳定请求身份不一致。后端已经按同一 `turnId` 删除整轮，用该轮首个用户请求的 requestId 更稳。
- 修复方式：
  1. 优先顺序改为：`lastTurn?.userInput?.runId || lastTurn?.header?.runId || lastTurn?.runId`（以投影实际字段为准；若 `userInput` 行的 `runId` 是首个请求）。
  2. 与 F1-3 配合：后端按 turnId 校验最新轮，允许传入该 turn 下任一已结束 run 的 requestId，不依赖前端猜测。
  3. 如投影为空但 `ready` 为 true，明确提示无轮次；不发送空字符串。
- 验证：用带 HITL 续跑的会话构造投影，点击撤销，断言 API 收到的是该轮 userInput 行的 requestId 且后端成功删除整轮。

### F3-8 `#38`、`#51`、`#54`、`#56` 伪报项的行为锁定（可选测试）
- 位置：见 1.2 表。
- 修复方式：不改生产代码；如要防止回退，补 4 条小测试：
  1. `applyDelta` 收到能匹配 optimistic 的行/状态更新时，占位立即被回收（对应 `#38`）；
  2. `readInitialViewedSessionId(scope, "cold_start")` 返回 `null`（对应 `#51`）；
  3. 同纪元更短快照被拒绝时 `publishConversationProgress` 不触发旧水位（对应 `#54`）；
  4. `subscribeSessionsIndexChanged` 回调触发 `refreshRecentSessions`（对应 `#56`）。
- 验证：上述单测通过即可；不需要改实现。

## 6. Batch 4 — 安全、样式与低价值清理

### F4-1 `#18` 标题解析改用严格 JSON
- 位置：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/GeneratedTitleParser.java:60`
- 根因：对模型输出直接调用 fastjson 1.x 的 `JSON.parseObject`，模型输出受用户输入影响，存在 autoType/反序列化面。
- 修复方式：
  1. 改用 `Cute-agent-domain` 已有的 Jackson `ObjectMapper`（`com.fasterxml.jackson.databind`）读取 `JsonNode`：`ObjectMapper.readTree(text.substring(start, end + 1))`，只取 `root.path("title").asText(null)`；不绑定任意类型。
  2. 为解析加输入长度上限（例如复用标题 prompt 的最大输出长度或 4KB），超限直接返回 empty。
  3. 保留纯文本首行回退与现有清洗/通用标题过滤逻辑，不改变对正常输出的兼容性。
- 验证：现有 `GeneratedTitleParser` 测试全部通过；新增 `{"@type":"..."}` 与超长输入用例，确认只按普通 JSON 文本处理、无异常外泄。

### F4-2 `#44` 去除 `as ConversationRow` 盲断言
- 位置：`ui/src/conversation/data/optimisticCommands.ts:154`
- 根因：两个临时行构造使用 `as ConversationRow`，绕过 TypeScript 结构检查，协议新增必填字段时不会报错。
- 修复方式：
  1. 给 turnHeader / userInput 的对象字面量使用 `satisfies ConversationRow`；若类型定义对 payload 是联合类型导致推不出，先给局部对象显式标注 `ConversationRow` 或改用工厂函数返回 `ConversationRow`。
  2. 不引入任何运行时 normalize 开销，只为类型安全。
- 验证：`pnpm --filter ui exec tsc --noEmit`（或项目实际类型检查命令）通过；删掉一个必填字段时编译应报错。

### F4-3 `#50` 搜索参数去魔数
- 位置：`ui/src/pages/Home/useRecentSessions.ts:140`
- 根因：搜索 limit `100`、防抖 `220`、列表刷新防抖 `300` 散落为数字，和 `RECENT_SESSION_PAGE_SIZE` 风格不一致。
- 修复方式：在文件顶部补命名常量：`SEARCH_DEBOUNCE_MS = 220`、`INDEX_REFRESH_DEBOUNCE_MS = 300`、`SEARCH_RESULT_LIMIT = 100`，替换对应字面量；不改行为。
- 验证：无关单测通过，diff 仅常量替换。

### F4-4 `#63` 修复 `searching ||` 缩进
- 位置：`ui/src/pages/Home/ConversationSidebar.tsx:401`
- 修复方式：把 `searching ||` 改为与相邻条件相同的两空格续行缩进；只改这一行格式。
- 验证：Prettier/ESLint 对该文件通过。

## 7. 验证与收尾清单

### 7.1 建议执行顺序
1. Batch 0（编译恢复 + 子模块提交）：先跑 `mvn -pl Cute-agent-app -am test-compile` 确认基线可编译。
2. Batch 1（后端）：改完跑对应模块单测与 mapper 集成测试；重点执行 `ConversationHistoryControllerTest`、`ConversationRewind*`、`SessionTitle*`、`AgentExecutionRecorder*`、`BskCliRelayTest`。
3. Batch 2（前端数据层）：改完跑 `ui` 下 `conversationProjectionStore.test.ts`、`optimisticCommands.test.ts`、`useConversationProjection`、`subAgentRoster`、`rows` 相关测试与类型检查。
4. Batch 3（前端交互）：跑 `homeState.test.ts`、`conversationHistory`、`ConversationSidebar`、`Home` 对应测试；补一次手工刷新/切会话/重命名走查。
5. Batch 4（安全/样式）：跑解析器单测与 lint/format。

### 7.2 文档影响
- 新增：本计划文档；同步 `docs/README.md` 的计划索引。
- 代码改动如果改变会话标题来源、撤销语义、输入路由或草稿存储契约，需要同步检查：
  - `docs/architecture/session-bootstrap-recovery-contract.md`
  - `docs/reference/history-pagination-cursor-contract.md`
  - `docs/reference/database-schema.md`
  - `docs/product/feature-matrix.md`
- 文档检查命令：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`。

### 7.3 成功标准
- 所有“已核实-必修”条目有对应修复和至少一条回归测试；
- `mvn test-compile` 与相关模块单测通过；
- `ui` 类型检查与相关 vitest 通过；
- `Cute-BrowserStack` 不再处于 `-dirty`；
- 本计划附录中的 68 条 OCR 编号均有明确去向（已修 / 合并 / 不修 / 排除）。

## 8. 附录：OCR 编号覆盖索引

| OCR # | 维度/级别 | 去向 |
|---|---|---|
| 1 | bug/medium | F1-4 |
| 2 | bug/high | F1-3（后端语义）、F3-7（前端身份） |
| 3 | bug/medium | F2-1 |
| 4 | bug/medium | F1-1 |
| 5 | bug/medium | 不成立（1.2） |
| 6 | bug/low | F1-1 |
| 7 | maintainability/low | F1-12（有意保留测试重载） |
| 8 | bug/medium | F1-2 |
| 9 | security/medium | F1-2 |
| 10 | maintainability/high | F0-3（子模块测试通过；提交待授权） |
| 11 | bug/medium | F1-3 |
| 12 | bug/high | F2-10 |
| 13 | bug/medium | F2-11（与 25 重复） |
| 14 | bug/medium | F1-4 |
| 15 | bug/high | F2-2（与 26 重复） |
| 16 | bug/high | F2-2（与 27 重复） |
| 17 | performance/medium | 按用户要求排除，不纳入本方案 |
| 18 | security/medium | F4-1 |
| 19 | bug/medium | F1-5 |
| 20 | bug/medium | F3-6 |
| 21 | bug/medium | F3-6 |
| 22 | bug/medium | F2-2（与 28 重复） |
| 23 | bug/high | F0-1 |
| 24 | bug/high | F1-11 |
| 25 | bug/medium | F2-11（与 13 重复） |
| 26 | bug/high | F2-2（与 15 重复） |
| 27 | bug/high | F2-2（与 16 重复） |
| 28 | bug/medium | F2-2（与 22 重复） |
| 29 | bug/high | F1-7（已复核并加固） |
| 30 | bug/high | F1-6 |
| 31 | bug/medium | F1-8 |
| 32 | bug/medium | F1-10 |
| 33 | bug/medium | F1-10 |
| 34 | bug/low | 不成立（1.2） |
| 35 | bug/medium | F1-9 |
| 36 | bug/low | F1-8 |
| 37 | bug/high | F2-3 |
| 38 | bug/high | 不成立（1.2 / F3-8） |
| 39 | bug/medium | F2-4 |
| 40 | bug/medium | F2-5 |
| 41 | security/medium | F2-6 |
| 42 | bug/medium | F2-7（与 52 重复） |
| 43 | bug/medium | F2-8（与 57 重复） |
| 44 | style/low | F4-2 |
| 45 | bug/low | 已复核：现有会话观察流与启动对账覆盖，不另造恢复机制 |
| 46 | bug/medium | F3-1 |
| 47 | bug/medium | F3-2 |
| 48 | bug/medium | F3-3 |
| 49 | bug/medium | F3-4 |
| 50 | style/low | F4-3 |
| 51 | bug/medium | 不成立（1.2） |
| 52 | bug/high | F2-7（与 42 重复） |
| 53 | maintainability/medium | F2-4（与 39 同根） |
| 54 | bug/medium | 不成立（1.2） |
| 55 | maintainability/low | F2-9 |
| 56 | maintainability/low | 不成立（1.2） |
| 57 | bug/medium | F2-8（与 43 重复） |
| 58 | bug/medium | F3-3 |
| 59 | bug/low | F3-3 |
| 60 | bug/high | F3-5 |
| 61 | bug/low | F3-5 |
| 62 | bug/medium | F3-1 |
| 63 | style/low | F4-4 |
| 64 | bug/low | F3-1 |
| 65 | bug/medium | F3-3 |
| 66 | bug/low | F3-5 |
| 67 | bug/high | F1-3 |
| 68 | bug/high | F0-2 |

## 9. 执行结果与验证记录（2026-12-14）

### 9.1 全维度结果

| OCR 维度 | 总数 | 最终结果 |
|---|---|---|
| Bug | 56 | 50 条已修复（含 6 条重复项），5 条不成立（`#5/#34/#38/#51/#54`），`#45` 由既有会话观察流与启动对账覆盖 |
| Security | 3 | `#9`、`#18`、`#41` 全部修复 |
| Performance | 1 | `#17` 按用户要求明确排除，未改标题生成执行器 |
| Maintainability | 5 | `#53/#55` 已修复；`#56` 不成立；`#7` 有意保留低价值测试重载；`#10` 子模块测试通过但提交待授权 |
| Style | 3 | `#44`、`#50`、`#63` 全部修复 |

合计：68 条中 58 条已修复并验证（按根因合并后为 51 个独立修复项）；6 条不成立；
1 条性能按要求排除；`#7` 有意保留；`#45` 现有机制覆盖；`#10` 仅剩子模块提交动作待用户授权。

### 9.2 关键实现补充

- `#29`：`GptQueryApplicationService` 在账本持久化失败、投影登记失败或 deferred dispatch 失败时统一结束 `ActiveAgentRunRegistry` 占用；失败快路径不再释放 held 消息或继续调度。
- `#30`：`AgentExecutionRecorderImpl.createRun` 改为 `insertRunIfAbsent`（`ON DUPLICATE KEY UPDATE id = id`）原子插入/复用，只有真正插入的请求才累加会话计数。
- `#67/#2`：撤销以会话最新 run 推导 turn，校验同 turn 全部存活 run 状态；`rewindTurn` 前增加会话行锁，并与 `createRun` 共用该锁，避免“撤销校验后插入新 run”的竞态。
- `#15/#16/#22/#28` 与同类补漏：`useConversationStream` 统一通过 `settleOptimisticCommand` 收口 guidance/held/inject 终态，包含直接 `injectActiveRun` accepted 分支；被拒或异常给出 toast，避免残留永久 RUNNING 的假轮次。
- `#42/#52`：刷新对账按 `commandId` 区分 accepted / rejected；只有 accepted 保留乐观行，rejected 或缺失项同时清理 pending 与 optimistic store。
- `#49/#60/#61/#66`：草稿、最近会话指针统一按“账号标识:productType”隔离；首帧恢复绑定 `draftRef`，账号切换、会话不存在与 bootstrap 失效时清理旧草稿/附件。
- `#45`：幂等命中不重复 dispatch，前端通过 `resyncSessionConnection` 重连会话观察流；活 run 由 `AgentRunFollowApplicationService` 绑定 projection，重启遗留的 `RUNNING` 孤儿由 `BackgroundRunReconciler` 收敛为 `SERVER_RESTART`。

### 9.3 验证命令与结果

- 后端定向回归（Maven `-pl Cute-agent-app -am test`，覆盖撤销、标题、历史、账本、输入路由、子 Agent 竞态）：
  `Cute-agent-domain` 29 passed、`Cute-agent-case` 26 passed、`Cute-agent-app` 50 passed。
- 浏览器网关定向回归：
  `mvn -B -pl Cute-agent-trigger -am test -DskipTests=false -Dskip.tests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BskCliRelayTest` → 39 passed。
- UI 类型检查：
  `npx tsc --noEmit -p tsconfig.json` → 通过。
- UI 全量测试：
  `npx vitest run` → **263 files / 2196 tests passed**。
- BrowserStack adapter-host 受影响测试：
  `npx vitest run src/bsk-cli.test.ts src/bsk/commands/session.test.ts src/bsk/effects.test.ts src/bsk/methods.test.ts src/bsk/mock-server.test.ts src/bsk/transport.test.ts src/bsk/local/cli-local.integration.test.ts` → **7 files / 111 tests passed**。
- BrowserStack 扩展受影响测试：
  `npx vitest run src/tools/__tests__ src/session-manager/__tests__ src/cooperation/controller.test.ts` → **64 files / 1892 tests passed**（另有 27 files / 341 tests 因环境条件跳过）。
- 文档检查：
  `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1` → `failures: 0`、`broken links: 0`、`broken code anchors: 0`（仅有既有 stale `verified_commit` 与 active plan frontmatter 警告）。

### 9.4 未完成项与已知基线问题

- `#10`（Maintainability/High）：`Cute-BrowserStack` 子模块仍有未提交改动，父仓 gitlink 仍为旧提交 `c57584f...`；按“不擅自 commit/push”约束本次未提交。子模块测试已通过，需要用户授权后在子模块提交并在父仓更新 gitlink。
- `#7`（Maintainability/Low）：保留四参 `registerSession` 测试重载，避免为低价值清理扩大约 15 处测试 diff；生产路径只走六参重载。
- 既有基线失败（2026-12-15 已修复）：`Cute-agent-domain` 的 `ConversationHistoryReplayServiceBatchTest` 曾在本次修改前与 `queryRunReplaysForRows` 返回 `queryRunReplays(runs, true)` 的实现相冲突（旧测试要求从不调用 `queryRunContextUsage`）。2026-12-15 测试基线修复已把断言对齐为单次批量查询 context usage 并回填用量，不再作为未完成项保留。

### 9.5 同步文档清单

- 本计划文档（状态、逐项结论、验证记录）。
- `docs/architecture/frontend-architecture.md`（乐观命令收口、guidance/held/inject 语义）。
- `docs/architecture/agent-ingress-protocol.md`（`inputRouting`、`clientMessageId`、无新轮次 ACK 语义）。
- `docs/architecture/session-bootstrap-recovery-contract.md`（账号+产品草稿隔离、刷新恢复与清理）。
- `docs/architecture/timeline-render-contract.md`（检查视图独立工具组展开态）。
- `docs/reference/test-suite-map.md`（新增测试保护关系）。
- 工作区已同步的标题来源、接口、数据库、事件、配置、浏览器窗口池相关文档：`docs/reference/database-schema.md`、`docs/reference/api-catalog.md`、`docs/reference/api-reference.md`、`docs/reference/event-catalog.md`、`docs/reference/configuration-catalog.md`、`docs/architecture/browser-relay.md`、`docs/product/feature-matrix.md`。
