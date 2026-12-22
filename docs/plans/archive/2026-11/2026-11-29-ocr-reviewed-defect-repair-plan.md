---
title: 2026-11-26 提交与当前工作区审核问题修复总计划
status: in_progress
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: Cute-agent / 2026-11-26 提交与当前未提交改动的人工复核结果
supersedes:
superseded_by:
---

# 2026-11-26 提交与当前工作区审核问题修复总计划

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

## 1. 文档目的

这份文档把 Open Code Review OCR 输出的意见，和人工回到当前源码后的复核结果合并成一份可执行计划。

OCR 的结果只作为排查线索，不直接作为缺陷结论。只有满足下面条件的问题才进入本计划：

1. 能在当前工作区源码中找到明确的触发路径；
2. 能说明用户可见后果或数据风险；
3. 能设计一个自动化测试，证明修复前失败、修复后通过。

本计划只描述修复方案，暂不修改业务代码，不提交、不推送，也不覆盖当前已有的未提交改动。

## 2. 审核范围与当前结论

### 2.1 审核范围

- 2026-11-26 的提交范围：`0fbafb8c^..86e17304`，共 16 个提交；
- 当前工作区未提交改动；
- OCR 报告：`.ocr-review/commits-20261126.md`、`.ocr-review/worktree-20261127-verify.md`、
  `.ocr-review/worktree-20261127-critical.md` 等；
- 当前已确认：`pnpm exec tsc -b --force` 通过，`mvn -pl Cute-agent-domain -am compile -DskipTests -q` 通过；
- 当前工作区有 206 处未提交改动，修复时必须先区分既有改动和本计划新增改动。

### 2.2 总体判断

问题主要集中在五条链路：

| 链路 | 主要风险 |
| --- | --- |
| 子 Agent 身份和工具权限 | 权限扩大、任务结果挂错会话 |
| 文件作用域和 E2B 同步 | 文件找不到、错误删除、重复记录 |
| LLM 账本和失败语义 | 正常请求被判超时、取消被重试、错误类型失真 |
| 前端 SSE 和任务卡 | 任务已结束但页面仍显示运行中、事件丢失、连接泄漏 |
| 配置与依赖治理 | 配置漂移、依赖重复、后续维护成本增加 |

## 3. 目标与非目标

### 3.1 目标

- 明确区分“未配置工具限制”和“明确禁止所有工具”；
- 保证一次子 Agent 运行只使用一套稳定的会话身份；
- 保证共享工作区中的文件使用统一的文件作用域；
- 让 E2B 老 manifest、作用域变化和文件迁移安全且幂等；
- 让 LLM 对账依据真实的最后活动时间，并保留完整失败诊断；
- 区分用户取消、模型失败、工具失败和输出截断；
- 让后台 SSE 连接可关闭、可恢复，任务卡终态不会被旧状态覆盖；
- 用批量查询替换会话树中的重复数据库查询；
- 清理确认成立的前端失败展示、导航高亮和重复依赖问题。

### 3.2 非目标

- 不根据 OCR 的误报修改代码；
- 不重构没有问题的相邻模块；
- 不恢复已经被删除、且没有备份的历史文件实体；
- 不把父子会话合并成同一个账本会话；
- 不在本计划中重新设计整个 SSE 协议；
- 不自动删除当前工作区里已有的“无关”或“无用”文件；
- 不提交、不推送、不回滚用户已有的未提交改动。

## 4. 修复优先级总表

级别说明：

- **P0**：可能扩大权限、丢失文件、破坏身份一致性，应优先修复；
- **P1**：会造成错误状态、错误重试或用户看不到真实结果；
- **P2**：性能、维护性或低概率显示问题；
- **单独治理**：不是本批次的核心运行故障，但应另开小任务处理。

| 编号 | 问题 | 级别 | 主要位置 | 计划批次 |
| --- | --- | --- | --- | --- |
| A1 | 空白工具白名单重新加载后变成允许全部 | P0 | `SubAgentDefinitionRepository`、白名单迁移 | 一 |
| A2 | 后台子 Agent 生成两个 `childRequestId` | P0 | `BackgroundSubAgentExecutor`、`SubAgentRunner` | 一 |
| A3 | `background_task` upsert 用空值覆盖已有子请求 ID | P0 | `background_task_mapper.xml` | 一 |
| A4 | 模型端点变化后继续保留旧探测成功状态 | P1 | `ModelConfigApplicationService`、模型 Mapper | 一 |
| A5 | 文件上传器覆盖调用方传入的文件作用域 | P0 | `FileArtifactUploader` | 一 |
| A6 | 生产共享目录无法反推出文件作用域 | P1 | `WorkspacePaths` | 一 |
| B1 | 老 E2B manifest 缺 scope 时仍被信任 | P1 | `e2b_session_sync.py` | 二 |
| B2 | scope 变化时把旧工作区基线注入新工作区 | P1 | `e2b_session_sync.py` | 二 |
| B3 | 文件作用域迁移遇到冲突后留下来源重复记录 | P1 | `migrate_subagent_file_scope.py` | 二 |
| C1 | LLM 孤儿对账只看开始时间，可能误杀活跃长流 | P1 | `llm_invocation_ledger_mapper.xml`、`BackgroundRunReconciler` | 三 |
| C2 | 对账会再次处理已完成流，且不写失败码/阶段 | P1 | 同上 | 三 |
| C3 | LLM 对账查询缺少匹配索引 | P2 | 数据库迁移 | 三 |
| C4 | 任意 `AgentState.ERROR` 都被解释为 LLM 思考失败 | P1 | React / PlanSolve Run 节点 | 三 |
| C5 | 用户取消被“连接重置”规则抢先识别为可重试错误 | P1 | `LlmFailureClassifier` | 三 |
| C6 | 会话树查询产生重复的 N+1 查询 | P2 | `ExecutionLedgerQueryServiceImpl` | 三 |
| D1 | 后台 SSE 连接不完整清理、无限快速重连 | P1 | `useConversationStream.ts` | 四 |
| D2 | 后台结算只更新嵌套结果，父卡仍显示运行中 | P1 | `backgroundSettlement.ts`、子 Agent 展示逻辑 | 四 |
| D3 | `completed` / `lost` 未进入工具终态排序 | P1 | `ui/src/utils/chat.ts` | 四 |
| D4 | Read 工具失败时不展示具体错误 | P1 | `ReadToolCall.tsx`、`ToolRow` | 四 |
| D5 | SSE 游标在消息确认处理前推进 | P1 | `querySSE.ts`、调用方 | 四 |
| D6 | 会话导航键盘高亮混用局部和全局索引 | P2 | `TurnNavigatorMarks.tsx` | 四 |
| E1 | 前端同时保留 `framer-motion` 和 `motion` | 单独治理 | `ui/package.json` | 五 |
| E2 | 生产子 Agent 工具名单与当前工具目录漂移 | 单独治理 | 生产配置、工具目录 | 五 |

## 5. 批次一：权限、身份和文件作用域

目标：先保证“谁在运行、能用什么、文件归谁”不会错。这一批不依赖前端改动，适合先独立回归。

### 5.1 A1：区分 `null` 和 `[]` 工具白名单

#### 当前问题

保存子 Agent 配置时，空集合被写成 `null`；读取时 `null` 又代表“未配置限制”，因此“明确不允许任何工具”会变成“允许全部工具”。数据库迁移删除最后一个工具时也可能跳过写回，保留旧白名单。

#### 根因

数据模型没有把两种含义分开：

- `null`：管理员没有设置白名单限制；
- `[]`：管理员明确把所有工具都禁用。

#### 修复方案

1. `toToolJson`：区分 `null` 和空集合；只有输入为 `null` 时返回 SQL `NULL`，空集合写成 JSON `[]`。
2. `parseToolSet`：空白/SQL `NULL` 返回 `null`，JSON `[]` 返回空的有序集合。
3. 检查 `allowsAllTools`、工具过滤器和管理端 DTO，保证只有 `null` 或明确的通配符才表示全部工具。
4. 修改退休工具迁移：删除后即使剩余数组为空，也写回 `[]`。
5. 对历史数据只做 forward migration，不直接重写用户未涉及的配置。

#### 测试与验收

- repository round-trip：`null`、`[]`、`["workspace_read"]` 三种值读写后语义不变；
- 工具过滤测试：空集合不能通过业务工具，`null` 保持原有“未限制”语义；
- SQL 迁移测试：白名单只含一个退休工具时，迁移后为 `[]` 而不是旧值或 `NULL`；
- 安全验收：空白名单不能调用任意业务工具。

### 5.2 A2：后台子 Agent 统一 childRequestId

#### 当前问题

后台入口先生成一个 `childRequestId`，`SubAgentRunner` 进入真正执行路径后又生成第二个。任务表、账本、注册表和 SSE 可能分别使用不同值。

#### 根因

子 Agent 身份生成责任分散在“后台调度层”和“实际运行层”，没有明确的单一所有者。

#### 修复方案

1. 由一次运行的最外层入口生成 `childRequestId`。
2. 通过现有的 override 参数传入 `SubAgentRunner` / `SubAgentContextFactory`。
3. Runner 只有在调用方没有传入身份时才生成默认值；后台路径禁止再次生成。
4. 同一值必须写入：`RuntimeBackgroundTask`、子 `AgentContext`、Execution Ledger、ActiveRunRegistry、父流开始帧、终态帧和结算帧。
5. 在日志中同时输出 `taskId`、`childSessionId`、`childRequestId`，便于线上核对。

#### 测试与验收

- 后台执行测试断言任务、子上下文、注册表和结算事件的 request ID 相同；
- 并发启动同一 agent 的测试仍保持单实例占位语义；
- 终态和失败路径都不能生成第二个 ID；
- 前端通过结算帧中的 ID 能定位到同一个子会话。

### 5.3 A3：防止 background task upsert 清空身份

#### 当前问题

upsert 的更新段直接把 `child_request_id` 设置为传入值。某些只更新状态的调用没有带该字段时，会用 `NULL` 覆盖原有 ID。

#### 修复方案

1. 在 Mapper 更新段对身份字段使用“新值非空才覆盖”的 SQL 语义，例如 `COALESCE(VALUES(child_request_id), child_request_id)`。
2. 对 `child_session_id` 和其他不可丢失的父子关联字段做同样审计，但只修改已确认存在覆盖风险的字段。
3. 在仓储层增加状态更新与身份更新的契约测试。

#### 测试与验收

- 先插入带 ID 的任务，再用 `childRequestId=null` 更新状态，ID 保持不变；
- 传入新 ID 时仍能按预期更新；
- 重复结算不会清空身份。

### 5.4 A4：模型探测结果绑定具体配置

#### 当前问题

用户修改模型端点后，旧的 `PASSED` 可能继续保留；原因是应用层把空字段理解为“未修改”，但 Mapper 又执行了全量覆盖。

#### 修复方案

1. 更新前读取数据库中的完整模型配置。
2. 对命令中未提供的字段执行显式合并，避免把旧值意外写成 `NULL`。
3. 比较有效的 `apiId` 和 `modelId`：任一发生变化，就清空 `responsesProbeStatus`、`responsesProbeAt` 和 `responsesProbeError`，状态设为 `NOT_CHECKED`。
4. 只有绑定没有变化时，才继承旧探测结果。
5. 普通 CRUD 不允许直接伪造 `PASSED`；只有真实探测流程可以写入探测结果。

#### 测试与验收

- 只改显示名：接口和模型不变，旧探测结果保留；
- 修改接口 ID：探测状态清空；
- 修改模型 ID：探测状态清空；
- 明确传空值与未传字段的语义固定，并在 command 层测试；
- Mapper 最终写入值与应用层判定一致。

### 5.5 A5/A6：统一文件作用域并支持生产目录

#### 当前问题

文件上传器覆盖调用方传入的共享 `fileScopeId`，子 Agent 文件可能归到子会话；`WorkspacePaths` 又只识别本地仓库路径，生产 `/data/skilloutput` 无法反推出作用域。

#### 修复方案

1. 文件上传器遵循优先级：调用方显式 request ID > `agentContext.fileScopeId()` > session/request 的兼容回退。
2. 不再无条件用 `sessionId` 覆盖已有 request ID。
3. 将 `fileScopeIdFromWorkspaceRoot` 改为根据实际 workspace root、配置模板或统一的 skilloutput 根解析，不写死开发机目录。
4. 保持会话身份和文件作用域分离：子会话仍有独立 run/账本，但共享工作区文件归根会话作用域。
5. 同步审计 `WorkspaceFileRegistration`、`BashTool`、`CodeExecutionTool`、文件预览 URL 生成，保证同一规则贯穿 Java 和 Python。

#### 测试与验收

- 子会话共享父工作区时，产物登记、预览 URL、下载 URL 使用根 scope；
- 调用方显式传入 scope 时，上传器不覆盖；
- 本地 `cute-tool/skilloutput` 和生产 `/data/skilloutput` 都能解析 scope；
- 独立会话仍使用自己的 scope；
- 旧文件记录不会被本次修复自动伪造恢复，缺失文件必须明确返回 404/缺失状态。

## 6. 批次二：E2B 同步和文件迁移

目标：避免跨工作区误删、误推文件，并让迁移脚本重复执行不产生重复记录。

### 6.1 B1：老 manifest 缺少 scope 时安全降级

#### 修复方案

1. `workspaceScopeId` 缺失或为空时，manifest 标记为 legacy/不可直接信任。
2. 当前 reconcile 禁用删除同步，重新建立当前本地和远端快照。
3. 重建完成后写入当前 scope，后续调用恢复正常判断。
4. 日志和 `SyncResult.warnings` 明确告诉调用方“已重建基线”，不把空值当作当前 scope。

#### 测试与验收

- 旧 manifest 第一次同步不删除本地文件；
- 新 manifest 写入当前 scope；
- 第二次同步使用新基线，不再重复告警；
- 远端新增文件仍按既有安全规则处理。

### 6.2 B2：scope 变化时不混用旧基线

#### 修复方案

1. 一旦发现旧 scope 与当前 scope 不同，旧 local/remote baseline 不得直接并入新 scope。
2. 新 scope 只使用当前本地快照和当前远端快照建立基线。
3. 首次跨 scope reconcile 禁止删除同步；需要保留删除意图时，使用显式迁移状态，而不是复制旧文件指纹。
4. 记录 scope change 事件，便于线上判断为何本次没有执行删除。

#### 测试与验收

- A scope 的文件不会因为切换到 B scope 被误删；
- B scope 的新增/修改可以正常推送；
- 不会把 A scope 的文件作为 B scope 的删除或上传候选；
- scope 稳定后删除同步按新基线正常工作。

### 6.3 B3：文件作用域迁移冲突时合并来源记录

#### 修复方案

1. 计算目标 `file_id` 后，先查目标和来源记录。
2. 目标已存在且文件内容/路径已确认一致时，保留目标记录，来源记录软删除或标记迁移完成。
3. 目标存在但内容不一致时，不静默覆盖；写冲突报告并停止该条迁移。
4. 迁移操作使用事务，避免只更新一半。
5. 重复运行时只扫描仍需迁移的记录，保证幂等。

#### 测试与验收

- 无冲突迁移后只有目标记录；
- 有冲突时来源和目标都保留，报告明确；
- 连续执行两次，第二次没有额外修改；
- 迁移中途失败可以安全重试。

## 7. 批次三：LLM 账本、对账和失败语义

目标：系统只有在确实失联时才把模型调用判为超时，并把失败原因准确写入账本。

### 7.1 C1/C2：按最后活跃时间对账并保护终态

#### 当前问题

孤儿扫描只按 `started_at`，可能误杀仍在流式输出的长请求；更新 SQL 也没有充分保护已完成流，并且对账结果没有补齐失败代码和阶段。

#### 修复方案

1. 计算最后活动时间：优先 `last_chunk_at`，其次 `first_token_at`，最后 `started_at`。
2. 查询条件要求：仍是运行中、未结束、最后活动时间早于 cutoff；`stream_completed=1` 的记录排除。
3. 对账收口写入：`status=TIMEOUT`、`finish_reason=TIMEOUT`、`failure_code`、`failure_stage`、`error_msg`、`finished_at`。
4. 更新 SQL 增加状态和未完成条件，防止与正常收口并发时覆盖终态。
5. 对账扫描使用稳定排序和游标/ID 进度；单条更新失败记录错误后继续处理，不因一页无更新就停止整个扫描。
6. 给查询增加匹配索引，索引设计以线上真实表为准，并同步 `schema.sql` 与增量 migration。

#### 测试与验收

- 长时间运行但近期有 `last_chunk_at` 的 invocation 不会被判超时；
- `stream_completed=1` 不会进入孤儿列表；
- 对账写入 failure code/stage；
- 并发正常完成后，对账更新影响行数为 0，不覆盖成功状态；
- 一页首条更新失败但后续仍可继续扫描；
- EXPLAIN 能命中新增索引。

### 7.2 C4：只把明确的 LLM 失败认作 LLM 失败

#### 修复方案

1. 删除 React 和 PlanSolve 中“只要 `AgentState.ERROR` 就是 LLM 失败”的判断。
2. 只认固定的 LLM 失败终止标记、非空 think failure reason，或专门的失败类型。
3. 输出截断、工具执行失败、结果整理失败保留各自的错误码和用户提示。
4. 如果未来需要新增 LLM 失败状态，优先增加明确枚举/原因，不再扩大通用 `ERROR` 的含义。

#### 测试与验收

- 模型请求失败仍写入 `LLM_THINK_FAILED`；
- 输出截断不再被改写成 `LLM_THINK_FAILED`；
- 工具失败不触发 LLM 失败收口；
- 用户取消不触发 LLM 失败收口。

### 7.3 C5：取消判断优先于网络错误判断

#### 修复方案

1. `LlmFailureClassifier.classify(error, aborted)` 首先判断 `aborted` 和取消异常。
2. 连接重置、超时、502 等规则只有在未取消时执行。
3. 保留 provider stream reset 的可重试语义，但不覆盖用户主动停止。

#### 测试与验收

- `aborted=true` + connection reset → cancelled、不可重试；
- `aborted=false` + connection reset → network error、按策略可重试；
- 用户停止后不创建新的 retry invocation。

### 7.4 C6：合并会话树状态查询

#### 修复方案

1. 增加批量查询接口，一次按 `session_id IN (...)` 查询每个会话最新 run。
2. 在同一批结果中返回 status、error code 和 run ID。
3. failure stage 根据批量得到的 run ID 一次性查询 invocation，再按 run 分组取最后一条。
4. 保持空 ID、重复 ID、没有 run 的返回语义不变。

#### 测试与验收

- 结果与当前逐会话查询完全一致；
- 100 个会话的数据库查询次数不再随会话数量线性增长；
- 空列表、重复 ID、无错误码、无 invocation 均有明确结果。

## 8. 批次四：前端 SSE 生命周期和工具卡状态

目标：后台任务结束消息可靠到达，前端终态不会被旧帧覆盖，用户能看见真实错误。

### 8.1 D1：后台 SSE 连接可关闭、可恢复

#### 修复方案

1. 保存 `conversationId -> AbortController` 映射，并在会话切换、组件卸载时统一 abort 和删除。
2. 区分主动关闭、服务端正常结束、网络异常；主动关闭不重连。
3. 网络异常使用指数退避和最大等待时间，设置最大尝试次数或会话存活期限。
4. 未收到第一张卡片帧不再代表“无需重连”；只要不是主动关闭，就进入恢复流程。
5. 重连前重新读取当前事件游标，避免使用已经失效的旧闭包状态。

#### 测试与验收

- 卸载后不会创建新的重连定时器；
- 会话切换后旧会话连接被 abort；
- 连续断线的等待时间逐步增加且最终停止；
- 首帧之前断线仍能恢复；
- 同一会话同时只有一个控制连接。

### 8.2 D2：后台结算统一更新顶层和嵌套结果

#### 修复方案

1. 用统一的 `resolveTaskToolResult` 找到任务结果的真实承载位置。
2. 结算时同步更新顶层 `toolResult`、嵌套 `resultMap.toolResult`、status 和 `isFinal`。
3. 不直接使用字符串替换作为唯一状态更新方式；结构化结果优先更新，旧字符串只做兼容。
4. 子 Agent 展示状态优先使用结算后的结构化终态，不再被旧 observation 文本中的 `running` 覆盖。

#### 测试与验收

- 顶层 `toolResult` 为 running，收到 completed 结算后显示 completed；
- 嵌套结果同样能结算；
- 没有 observation 的任务也会正确结束；
- 已完成任务收到迟到的 running 帧不会倒退。

### 8.3 D3：完善工具终态排序

#### 修复方案

1. 在状态秩中加入 `completed` 和 `lost`，与终态集合保持一致。
2. 对状态统一做小写和别名归一化，避免 `canceled` / `cancelled` 分裂。
3. 终态一旦落地，不允许旧的 streaming/running 覆盖。

#### 测试与验收

- running → completed 保持 completed；
- running → lost 保持 lost；
- completed 后收到 running 不倒退；
- 历史状态别名仍能正确显示。

### 8.4 D4：Read 工具失败显示具体原因

#### 修复方案

1. Read 工具失败时保留后端返回的错误文本。
2. 将错误文本传给 `ToolRow.statusTitle` / `ToolFailureTip`。
3. 不把失败结果误当成可展开的文件片段；错误提示应支持复制。
4. 成功读取、空文件、`file_unchanged` 继续使用现有片段/提示逻辑。

#### 测试与验收

- 文件不存在时显示具体错误；
- 权限或行号错误可复制；
- 成功 Read 不出现失败提示；
- 失败卡不生成空白展开区。

### 8.5 D5：确认处理成功后再推进 SSE 游标

#### 修复方案

1. 调整 `querySSE` 的事件处理契约，使调用方能返回“已接受/已处理”。
2. 只有 JSON 解析成功、协议类型可识别、处理函数成功完成后才保存 event ID。
3. 对未知但可安全跳过的协议帧，定义明确的“已消费”语义；不能把解析失败和未知帧混为一谈。
4. 对无法处理的帧触发 replay/resync，而不是静默推进游标。

#### 测试与验收

- JSON 解析失败不会推进游标；
- 未知帧按协议策略处理，不会无声丢失；
- 正常卡片帧仍只推进一次；
- 断线重连从正确的最后已确认事件开始。

### 8.6 D6：修正导航键盘高亮索引

> 2026-12-12 注记：`markWindow` / `resolveMarkWindow` 已退役，导航轨改为
> `@tanstack/react-virtual` 全量虚拟化；`keyboardLitIndex` 仍然保存全局 index，
> 但不再做窗口 offset 换算（窗口本身已不存在）。

#### 修复方案

1. `keyboardLitIndex` 始终保存全局 index，不能保存当前窗口内的 offset。
2. `handleFocus` 把窗口 offset 转换成 `markWindow.start + offset`。
3. 键盘移动后保存 `markWindow.start + next`，或直接保存目标 item key。
4. 渲染时继续和全局 `index` 比较。

#### 测试与验收

- 未滚动列表上下移动高亮正确；
- 滚动窗口后上下移动高亮仍对应实际会话；
- Home/End、鼠标和触摸操作不会产生错误高亮。

## 9. 批次五：依赖和配置治理

这一批不阻塞前四批核心修复，必须单独确认使用情况后再动。

### 9.1 E1：统一动画依赖

1. 搜索 `framer-motion` 和 `motion` 的真实 import；
2. 统计每套依赖的组件数量和 API 差异；
3. 选定一套作为项目标准；
4. 仅在确认另一套没有运行时使用，或完成对应迁移后删除依赖；
5. 运行前端构建和视觉相关测试，避免只改 package.json 造成运行时缺包。

验收：依赖树只保留约定的动画库，所有 import 可解析，构建通过。

### 9.2 E2：同步生产子 Agent 工具名单

1. 导出当前实际注册工具目录；
2. 对照开发、测试、生产子 Agent 白名单；
3. 按安全原则逐项确认哪些资源工具允许哪些 Agent 使用；
4. 为白名单建立配置契约测试；
5. 配置变更通过 forward migration 或发布配置完成，不直接改线上数据。

验收：配置差异有明确解释，允许的工具在各环境一致，不允许的工具不会被隐式放开。

## 10. 实施顺序与变更隔离

每一批都遵循“先测试、再修根因、最后跑回归”的顺序。不要把五批混成一个大改动。

### 已完成：批次一和批次二

2026-11-29 已完成批次一和批次二的代码修复与定向验证，未提交、未推送，且没有覆盖工作区已有改动。

批次二的实际修复如下：

- `e2b_session_sync.py`：旧 manifest 缺少 `workspaceScopeId`，或当前 scope 与 manifest 不一致时，视为不可信任的旧基线；本次只建立当前本地/远端快照，不执行删除同步，也不把旧 scope 的缺失文件带入新基线。
- `e2b_session_sync.py`：保留“显式临时关闭删除同步”时延后删除意图的原有语义，但不再把该语义错误套用到基线重建场景。
- `migrate_subagent_file_scope.py`：迁移目标已存在且内容一致时，保留目标记录并将来源记录置为无效；目标内容不一致时输出冲突并跳过，不静默覆盖；来源记录停用后不会被重复扫描，脚本可重复执行。
- 新增 `cute-tool/tests/test_migrate_subagent_file_scope.py`，覆盖无冲突迁移、同内容目标冲突、不同内容冲突和重复执行幂等性。
- 扩展 `cute-tool/tests/test_workspace_mirror.py`，覆盖旧 manifest 缺 scope 和 scope 变化时不复用旧基线。

验证结果：`uv run pytest -q tests/test_workspace_mirror.py tests/test_e2b_session_sync.py tests/test_e2b_session_sync_security.py tests/test_migrate_subagent_file_scope.py`，35 passed；相关 Python 文件 `py_compile` 通过；`git diff --check` 通过。未启动真实 E2B，未执行线上 SQLite 数据迁移。

### 已完成：批次三

2026-11-29 已完成批次三的代码修复与定向验证，未提交、未推送，且没有覆盖工作区已有改动。

批次三的实际修复如下：

- `BackgroundRunReconciler`：LLM 孤儿对账不再只看 `started_at`，改为优先使用 `last_chunk_at`、其次 `first_token_at`、最后 `started_at`；已经观察到完整流结束事件的记录不进入孤儿列表，避免把仍在输出的长请求误判为超时。
- LLM 对账收口同时写入 `failure_code` 和 `failure_stage`，区分“首 token 前无响应”和“已经输出后流中断”。Mapper 的终态更新保留运行态与未结束守卫，避免并发正常收口被覆盖。
- `LlmFailureClassifier`：用户取消/中断优先于 provider 的“connection lost mid-reply”网络错误，取消不会再进入重试。
- ReAct 和 Plan-Solve 的执行树：不再把通用 `AgentState.ERROR` 直接当成 LLM 思考失败；输出截断、工具失败等错误保留自己的错误语义，只认明确的 think failure 标记。
- 会话树状态查询：新增按 session 批量取最新 run 的 DAO/仓储查询；状态、错误码不再对每个 session 单独查库，失败阶段改为一次批量读取 LLM invocation，消除 N+1 查询。
- 新增 `ExecutionLedgerQueryServiceBatchStatusTest`，验证重复 session 去重、批量调用和不再调用逐 session 查询；扩展对账与失败分类测试验证上述失败场景。

验证结果：

- `mvn -pl Cute-agent-domain -am '-Dtest=ExecutionLedgerQueryServiceBatchStatusTest,BackgroundRunReconcilerTest,LlmFailureClassifierTest' -DskipTests=false test -q` 通过；
- 同一组第三批核心回归共 35 项通过；
- `mvn -pl Cute-agent-domain -am compile -DskipTests -q` 通过；
- `mvn -pl Cute-agent-app -am -DskipTests compile -q` 已执行完成；
- 相关改动 `git diff --check` 通过。

未启动真实模型、未连接线上数据库，未执行完整 `Cute-agent-app` 测试；工作区原有未提交测试兼容问题仍按前述说明保留。

### 批次一：P0 身份、权限、文件作用域

范围：A1–A6。

建议先修改/新增的测试：

- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentDefinitionRepositoryTest.java`；
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/*`；
- `Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java`；
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`；
- `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/adapter/port/CuteToolFileArtifactAdapterContainmentTest.java`。

完成标准：身份、权限、文件 scope 的单元测试和相关 Maven 测试通过。

### 批次二：P1 E2B 和迁移

范围：B1–B3。

建议测试目录：

- `cute-tool/tests/` 中现有 E2B session sync 测试；
- `cute-tool` 的文件迁移脚本测试或临时 SQLite fixture；
- 不启动真实 E2B 也能覆盖 manifest 和迁移幂等逻辑。

完成标准：旧 manifest、scope 变化、冲突迁移均有可重复测试。

### 批次三：P1/P2 LLM 账本

范围：C1–C6。

建议测试：

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/reconcile/BackgroundRunReconcilerTest.java`；
- `LlmFailureClassifierTest`；
- LLM invocation Mapper/DAO 集成测试；
- 会话树查询 service 测试和查询次数断言。

完成标准：对账不误杀活跃流，失败字段齐全，取消不重试，批量查询结果与旧语义一致。

### 已完成：批次四

2026-11-29 已完成批次四的代码修复与定向验证，未提交、未推送，且没有覆盖工作区已有改动。

本批人工复核后确认并修复的问题如下：

- `querySSE`：事件 ID 只在 JSON 解析和业务处理成功后推进；解析失败或处理函数明确返回 `false` 时保留旧游标，避免断线重连跳过未处理事件。
- `useConversationStream`：会话切换时释放旧会话的前台观察流和后台控制流，并清理后台控制流的重连定时器；后台控制流重连定时器改为可追踪、可取消，避免卸载后继续创建连接。
- `backgroundSettlement`：后台任务结算同时更新顶层 `toolResult`、嵌套 `resultMap` 和字符串/对象形式的结果，并保护 `completed`、`lost` 等终态不被迟到的运行态覆盖。
- 工具状态合并：把 `completed`、`lost` 纳入终态排序，旧 `running` 不会重新覆盖已结束状态。
- `Read` 工具：失败卡片保留 `errorMsg` / `error_message` 等结构化错误原因，用户可以通过失败提示查看和复制具体原因，而不是只看到“执行失败”。
- 会话导航：键盘焦点和上下移动保存全局索引，不再把当前窗口内的局部位置直接和全局索引比较。

验证结果：

- `cd ui; pnpm exec vitest run src/utils/querySSE.test.ts src/utils/chat.test.ts src/utils/chat/backgroundSettlement.test.ts src/components/ChatView/useConversationStream.test.ts src/components/Dialogue/tools/toolPreviewSource.test.ts src/components/Dialogue/tools/toolRegistry.test.ts --reporter=dot`：6 个文件、204 项通过；
- `cd ui; pnpm exec tsc -b --force --pretty false`：通过；
- 相关文件 `git diff --check`：通过。

未启动真实浏览器、未连接线上 SSE 服务；前端完整测试套件和视觉回归不属于本批定向验证范围。

### 批次四：P1/P2 前端

范围：D1–D6。

建议测试：

- `ui/src/components/ChatView/useConversationStream` 相关测试；
- `ui/src/utils/querySSE.test.ts`；
- `ui/src/utils/chat/backgroundSettlement.test.ts`；
- `ui/src/utils/chat.test.ts`；
- 工具卡片、`ReadToolCall`、`TurnNavigatorMarks` 组件测试。

完成标准：`pnpm exec vitest run` 相关测试通过，`pnpm exec tsc -b --force` 通过。

### 已完成：批次五（代码侧）

2026-11-29 已完成第五批能够在当前工作区安全落地的代码治理，未提交、未推送。

本批人工复核结论：

- `framer-motion` 不是完全未使用：`ContextMeter` 曾直接引用它；项目其余动画代码统一使用 `motion/react`。
- 已将 `ContextMeter` 迁移到 `motion/react`，并从 `ui/package.json` 删除直接依赖；锁文件中仍保留 `framer-motion` 的传递依赖，这是 `motion` 当前依赖树的一部分，不能误删。
- 生产子 Agent 工具名单确实存在“配置别名、工具分组和实际注册名”三套命名，需要治理；但它属于产品/安全策略，当前没有足够证据决定哪些生产工具应该新增或删除，因此没有擅自改生产白名单。现有 `AgentToolCollectionFactoryTest` 已覆盖 dev/prod PlanSolve 主工具名单和 eval 工具名单的基本契约。

验证结果：

- `cd ui; pnpm exec vitest run src/components/GeneralInput/ContextMeter.test.tsx src/utils/querySSE.test.ts src/utils/chat/backgroundSettlement.test.ts --reporter=dot`：2 个实际匹配测试文件、13 项通过（仓库当前没有单独的 `ContextMeter.test.tsx`）；
- `cd ui; pnpm exec tsc -b --force --pretty false`：通过；
- `pnpm why framer-motion`：确认其仅作为 `motion` 的传递依赖保留；
- `ui` 相关改动 `git diff --check`：通过。

Java 白名单契约测试未能执行到目标测试：`mvn -pl Cute-agent-app -am ...` 在既有 `Cute-agent-infrastructure` 测试编译错误处停止，具体是 `ExecutionLedgerReconcileRepositoryTest` 构造参数过时，以及测试 double 未实现新增的 `queryOrphanedRunningLlmInvocations(LocalDateTime, int)`。这与本批改动无关，未修改。

第五批剩余治理项：生产工具名单需由产品/安全侧确认后单独变更，不能凭 OCR 报告直接放宽能力。

后续只读审计补充结论：

- `db/data.sql` 中当前五种可配置 SubAgent（`report_agent`、`deep-search`、`code-executor`、`doc-writer`、`data-analyst`）的工具名，均能与当前代码注册名对上；没有发现会把已有生产能力静默过滤掉的硬错误。
- `data-analyst` 的 `image_generation_tool` 是条件能力：只有图片生成服务地址和密钥都配置时，工厂才会注册它；生产配置当前未配置图片服务，因此这是“白名单声明但运行时不可用”，不是权限扩大或名称漂移。
- 原有 `SubAgentDefinitionToolNameContractTest` 只覆盖前三种类型，导致 `doc-writer` 和 `data-analyst` 后续改名时没有测试保护；已扩展为覆盖全部五种种子类型，并验证新增名单通过。

验证结果：`mvn -pl Cute-agent-domain -Dtest=SubAgentDefinitionToolNameContractTest -DskipTests=false test -q` 通过。

### 批次五：依赖和配置

范围：E1–E2。

完成标准：有实际 import 和配置差异证据后再改；不能只凭 OCR 意见删除依赖或放宽白名单。

## 11. 验证命令

### 后端快速验证

```powershell
mvn -pl Cute-agent-domain -am compile -DskipTests
mvn -pl Cute-agent-domain test -DskipTests=false
mvn -pl Cute-agent-case -am test -DskipTests=false
mvn -pl Cute-agent-app -Dtest=SubAgentDefinitionRepositoryTest,ModelConfigApplicationServiceTest -DskipTests=false test
```

### 前端验证

```powershell
pnpm exec tsc -b --force
pnpm exec vitest run ui/src/utils/querySSE.test.ts ui/src/utils/chat.test.ts ui/src/utils/chat/backgroundSettlement.test.ts
pnpm lint
```

命令应在仓库根目录或 `ui` 目录按实际 package 配置执行；不得因为方便而新增不相关参数。

### Python 验证

```powershell
Set-Location cute-tool
pytest -q
```

若 Python 测试依赖真实 E2B 或外部服务，应明确标记为未执行，不用本地 mock 结果冒充线上验证。

### 数据库验证

- 在临时 MySQL 数据库执行新增 migration；
- 在旧版本 fixture 上执行 migration，检查前后数据；
- 对查询使用 `EXPLAIN`；
- 确认 `schema.sql`、PO、DAO、Mapper XML、migration 和测试数据同步。

## 12. 风险、回滚与上线注意事项

| 风险 | 应对 |
| --- | --- |
| 现有工作区已有大量未提交改动 | 修改前记录目标文件状态，只触碰本计划相关文件，不做 reset/stash/checkout 覆盖 |
| 老白名单中 `NULL` 语义不明确 | 先统计线上数据，再执行 forward migration；未知数据不自动扩大权限 |
| 子 Agent 旧数据含错误 request ID | 新代码只保证新运行一致；历史数据通过只读兼容和专项迁移修复，不在运行时猜测 |
| E2B scope 变化触发删除 | 首次跨 scope 禁止删除同步，确认基线后再恢复 |
| LLM 对账与正常收口并发 | SQL 使用状态/完成时间守卫，更新影响行数为 0 时视为已被其他流程收口 |
| SSE 重连产生重复事件 | 依赖事件 ID 幂等合并，不通过重复 dispatch 解决恢复问题 |
| 删除动画依赖导致构建失败 | 先完成 import 清点和构建验证，再删除 package 依赖 |

回滚原则：每一批保持独立，优先回滚该批新增代码和 migration；数据库 migration 不做破坏性回滚，必要时提供 forward correction migration。

## 13. 不纳入修复的问题

以下 OCR 结论已人工复核，不作为本计划任务：

- `framer-motion@14.14.0` 不存在；实际依赖已安装；
- `React.CSSProperties` 未导入导致 TypeScript 错误；当前 TypeScript 构建通过；
- `autobots.data-query.max-result-rows` 路径不匹配；当前配置可匹配；
- `AgentExecutorSupport.withTimeout` 丢弃返回值；当前 `orTimeout` 语义和测试均支持现状；
- 数据库迁移使用 `DELIMITER`；这是仓库已有约定；
- 并行同名工具调用必然串参数；当前实现已有 ID/序号归并和歧义保护；
- `retry_attempt` 必然为空；主要创建路径已设置为 1；
- `shouldSettleParentStream` 空指针；当前已先判空；
- 生产白名单缺资源工具；这是历史配置漂移，单独治理，不归因于本批提交。

## 14. 文档影响

- 新增：本文件；
- 已有专项计划：继续保留，实施时在对应计划中记录已完成的子任务，避免重复修复；
- 本计划不新增 API、工具或 Agent 类型，因此暂不新增 spec；
- 数据库变更时必须同步更新 `schema.sql`、migration、PO/DAO/Mapper 和测试；
- 前端协议行为变化时，需同步更新 `docs/reference/protocol-contracts.md` 或相关 SSE 文档；
- 需要在每批完成后补充真实执行的测试命令和结果；
- 本计划不要求更新能力地图或重新运行 zread。

## 15. 结论与遗留项

当前建议先执行批次一。批次一完成前，不建议继续扩大 E2B 删除同步、子 Agent 文件迁移或前端身份兼容逻辑的范围。

尚未在本计划中自动修复的事项：

1. 已经丢失的磁盘文件，需要从备份或 E2B 远端恢复；
2. 线上历史重复文件记录，需要先导出统计再决定合并策略；
3. 生产子 Agent 工具白名单，需要产品/安全侧确认后再改；
4. 两套动画库的最终取舍，需要完成 import 清点后决定；
5. OCR 未能稳定复现的低置信度意见，不应直接转成代码改动。

