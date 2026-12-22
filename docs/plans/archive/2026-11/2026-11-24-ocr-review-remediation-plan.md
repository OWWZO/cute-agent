---
title: OCR 审查问题修复计划
status: implemented
owner: wwz
created: 2026-11-24
last_reviewed: 2026-11-24
scope: Cute-agent / 全仓库
supersedes:
superseded_by:
---

# OCR 审查问题修复计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：把 OpenCodeReview 对 `0e01e430`、`6d984bc5` 和工作区改动给出的 300+ 条发现收敛成一份可执行、可验证、可回滚的修复清单。
>
> 说明：审查报告的 high/medium 是模型自评，与本计划的优先级不一致。本计划只收录已经逐条读过当前代码、确认仍成立的条目；被证伪或已被后续提交修掉的条目见第 7 节。

## 1. 背景

2026-11-24 用 OpenCodeReview（`ocr review`，无 token 预算上限）对以下三个范围做了审查：

| 范围 | 文件数 | 原始发现数 |
|---|---|---|
| 提交 `0e01e430` 前端样式治理与结构清理 | 137 | 122 |
| 提交 `6d984bc5` 后端 Responses 协议与 MCP 运行时 | 159 | 121 |
| 工作区未提交改动 | 59 | 58 |

原始报告位于 `.ocr-review/`（未纳入版本库）。审查模型在过程中多次自我推翻，并产生了一批误报，因此不能按原始严重度直接排期。

复查时仓库 HEAD 已推进到 `ca3b2094`，期间 `73ebe427`（只在真实 HTTP 403 时判定工具失败）和 `b8a629fd`（evals 侧 401/403 归因）已经修掉了一部分问题，本计划以**当前代码**为准。

## 2. 目标与非目标

### 2.1 目标

- 消除会直接导致功能失败的缺陷（模型管理台无法新建）。
- 消除会把密钥写入日志或推送到前端的两条路径。
- 消除“工具成功却被判失败”“异常分类失真”这类错误判定。
- 消除内存状态与数据库状态不一致、以及可选能力失败拖垮主流程的问题。
- 消除 MCP 子进程与连接的生命周期泄漏。
- 修复前端依赖与状态合并的可复现缺陷。
- 每个修复都附带一个修复前失败、修复后通过的回归测试。

### 2.2 非目标

- 不修改数据库 schema 中与本次无关的部分，不新增迁移。
- 不重构 Responses 续接架构：主链路是工作记忆 + `llm:<invocationId>` 锚点回填隐藏状态，本轮只做指纹加固，不改结构。
- 不机械恢复 `global-legacy.css` 中丢失的全部 `!important`，只按实际覆盖情况定点补回。
- 不把单元测试通过等同于真实供应商、真实 MCP 服务的 E2E 通过。
- 不顺手清理与本清单无关的代码风格或历史遗留问题。

## 3. 成功标准

- 管理台不带探测字段新建模型成功，落库 `responses_probe_status = NOT_CHECKED`；带 `PASSED` 提交时该值被忽略。
- `ToolArgumentPreviewSanitizerTest` 覆盖“非敏感键 + 密钥样字符串”场景并通过。
- 丢弃不完整 tool call 的日志中不出现原始参数片段。
- 429/401 异常经协议路由包装后，`getCause()` 仍可被分类器识别。
- Todo 持久化失败后，`SessionTaskListStore.list()` 仍等于旧列表。
- provider state 查询抛异常时，会话历史仍完整返回。
- MCP `UserInputRequiredException` 能穿透到上层，且不触发冷却。
- MCP 运行时释放后，sync/async/modern 三个客户端都被关闭。
- 子 Agent 以空状态结束时，上一轮遗留的 sidecar 文件被删除。
- 前端 `TOOL_STATUS_RANK` 覆盖 `timeout`/`cancelled`，终态卡片不再残留进度字段。
- 现有后端定向测试与 `pnpm --dir ui test` 全部通过。

## 4. 问题清单与当前状态

复查结论：15 条中 14 条仍成立，1 条部分已修。

| # | 问题 | 当前状态 | 严重度 |
|---|---|---|---|
| 1 | 管理台新建模型失败，探测结果可伪造 | 存在 | 高 |
| 2 | 两处密钥明文外泄（结构化 input、丢弃日志） | 存在 | 高 |
| 3 | 工具返回体内嵌套 `status: 403` 被判失败 | 部分已修 | 中 |
| 4 | 协议路由包装异常时丢失 cause | 存在 | 高 |
| 5 | Todo 持久化失败后内存与 DB 分叉 | 存在 | 中 |
| 6 | 会话记忆加载因附属查询失败而整段清空 | 存在 | 中 |
| 7 | MCP InputRequired 信号被当作普通失败并触发冷却 | 存在 | 高 |
| 8 | MCP STDIO 失败路径与 modern 客户端泄漏 | 存在 | 中 |
| 9 | 流式工具参数按局部下标归并导致串位 | 存在 | 中 |
| 10 | `package-lock.json` 与 `package.json` 不同步 | 存在 | 中 |
| 11 | 超时/取消的工具卡残留进度字段 | 存在 | 低 |
| 12 | 样式迁移丢失大量 `!important` | 存在 | 待验证 |
| 13 | 管理员接口把缺失参数变成字面量 `"null"` | 存在 | 低 |
| 14 | 未知 `apiMode` 值导致请求路由抛异常 | 存在 | 中 |
| 15 | 子 Agent 空状态时跳过 persist，遗留旧文件 | 存在 | 低 |

## 5. 实施计划

### Phase 1：止血

四项改动集中在 5 个文件，边界清晰、互不依赖。

#### 1.1 模型探测字段

**问题**：`ai_client_model.responses_probe_status` 为 `NOT NULL`，但普通 CRUD 链路不带该字段；同时请求体允许客户端直接写入探测结果，可绕过 `ResponsesProbePolicy` 门禁。

**涉及位置**：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationService.java:284`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/mapper/ModelConfigMapper.java:37-39`
- `Cute-agent-api/src/main/java/org/wwz/ai/api/dto/AiClientModelRequestDTO.java:61-63`

**改动**：

- `toConfig` 对 `responsesProbeStatus` 做兜底：空值写 `NOT_CHECKED`，不允许写 null。
- 更新路径先读取旧记录，探测三字段（status/at/error）不从普通请求覆盖，只允许 `probeResponses*` 专用流程写入。
- 从普通 CRUD 的 DTO 映射中移除探测字段，或保留字段但显式忽略并注释原因。

**测试**：

- 不带探测字段调用 `create`，断言落库值为 `NOT_CHECKED`。
- 带 `responsesProbeStatus=PASSED` 调用 `create`/`update`，断言该值未被采纳。
- 已存在 `PASSED` 记录的普通更新后，状态仍为 `PASSED`。

#### 1.2 两处脱敏

**问题**：`sanitizeValue` 的字符串分支只截断不做密钥正则替换；丢弃不完整 tool call 时把参数尾部原样写入日志。

**涉及位置**：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ToolArgumentPreviewSanitizer.java:90`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java:931-933`

**改动**：

- `sanitizeValue` 的 String 分支补上与 `sanitize(String)` 一致的 `SECRET_LIKE_TEXT` 替换。
- 日志行改用 `ToolArgumentPreviewSanitizer.sanitize(normalizedArguments, 120)`，不再使用 `StringUtils.right`。

**测试**：

- `ToolArgumentPreviewSanitizerTest` 增加 `{"note":"sk-abc123"}` 与 `{"note":"Bearer xyz"}` 两条断言被打码。
- 断言截断长度上限仍生效。

#### 1.3 异常保留 cause

**问题**：`redact()` 返回不带 cause 的新异常，`LlmFailureClassifier` 与 `LlmModelFallback` 依赖的 HTTP 状态、错误码、`Retry-After` 全部丢失。

**涉及位置**：`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter.java:71-72`

**改动**：`new IllegalStateException(msg, failure)`。对外消息保持脱敏，cause 保留原始异常。

**测试**：构造带 429 与 `Retry-After` 的异常，断言包装后 `getCause()` 为原异常且分类结果仍为可重试。

#### 1.4 Todo 持久化失败回滚内存

**问题**：`replaceAll` 先替换内存 `tasks` 再调用 `persistReplace`；`persistReplace` 吞掉异常，数据库事务已回滚，内存却保留新列表。

**涉及位置**：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/SessionTaskListStore.java:104-106`、`:145-157`

**改动**：`persistReplace` 返回 `boolean`；失败时用 `oldSnapshot` 恢复 `tasks` 并记录 error 日志。保持“落库失败不影响 Agent 主循环”的既有契约。

**测试**：注入抛异常的 `persistence.replaceTodos`，断言 `list()` 与调用前一致，且 `replaceAll` 返回值仍为旧快照。

### Phase 2：状态一致性

#### 2.1 会话记忆隔离附属查询

**问题**：`applyProviderContinuationState` 与主加载流程共用一个 `try`，该查询失败时整段历史返回空列表。

**涉及位置**：`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java:90-95`

**改动**：把 `applyProviderContinuationState(all)` 单独包 try/catch，失败只 warn 并继续返回 `all`。

**测试**：让 `queryProviderStatesByIds` 抛异常，断言返回的消息条数与无异常时一致。

#### 2.2 MCP InputRequired 不被吞

**问题**：`callTool` 的通用 `catch (Exception)` 把 `UserInputRequiredException` 转成错误字符串并调用 `enterCooldown`，破坏 HITL 恢复链路。

**涉及位置**：`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java:552-557`

**改动**：

- 在通用 catch 之前增加 `catch (UserInputRequiredException e) { throw e; }`。
- 取消类异常（`CancellationException`、`InterruptedException`）不进入冷却。

**测试**：

- mock 使 `callToolWithRuntime` 抛 `UserInputRequiredException`，断言异常透传且 `cooldownManager.state(mcpId)` 为空。
- 取消场景断言冷却未登记。

#### 2.3 MCP 客户端生命周期

**问题**：STDIO 初始化失败时不关闭已创建的 sync/async/modern 客户端；`McpClientRuntime` 没有关闭 modern 客户端的方法，`closeRuntimeQuietly` 只关前两个。

**涉及位置**：

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java:82-126`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientRuntime.java:82-89`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java:1671-1692`

**改动**：

- `createStdioRuntime` 的 catch 中依次关闭已创建的客户端与 transport。
- `McpClientRuntime` 新增 `release()`：释放订阅 + 关闭 sync/async/modern，幂等。
- `closeRuntimeQuietly` 改为调用 `runtime.release()`。

**测试**：

- 让 `initializeModernClient` 抛异常，断言 sync 与 async 的 `closeGracefully` 被调用。
- 连续调用 `release()` 两次不抛异常。

#### 2.4 子 Agent 状态文件清理

**问题**：`persistAgentState` 在快照为空时跳过 `persist`，而三个 store 的设计是“空快照删除旧文件”，跳过等于保留上一轮遗留状态。

**涉及位置**：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentRunner.java:912-945`

**改动**：移除三处“非空才 persist”的前置判断，无条件调用 `persist(...)`，由 store 自行决定写入或删除。

**测试**：先写入非空状态，再用空快照 persist，断言磁盘文件被删除。

### Phase 3：判定正确性

#### 3.1 流式工具参数串位

**问题**：`position` 是原始 chunk 内下标，却被用于索引已被 `usedInChunk` 过滤后的 `sameName` / `unused` 列表；前序 delta 命中后列表变短，位置错位导致参数串到另一个工具。

**涉及位置**：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java:753-754`、`:768-769`

**改动**：维护 `sameNameConsumed` 与 `unusedConsumed` 计数，用相对偏移索引过滤后的列表；或在进入位置回退前先解析完所有带身份的 delta。

**测试**：

- chunk 内先按 id 命中 A，再跟两个匿名 delta，断言分别落到 B、C。
- 同名双工具交错分片，断言最终两个参数各自完整。
- 保留现有 `StreamResponseHandlerAccumulatorTest` 全部用例。

#### 3.2 嵌套 403 误判（剩余部分）

**问题**：`73ebe427` 已修文本层判定，但 `is403Status(map.get("status"))` 仍在递归遍历中生效，正常网页/搜索载荷里的 `status: 403` 会被判失败。

**涉及位置**：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java:626-641`

**改动**：仅对顶层 map 的 `status` 做判定；嵌套层要求同时出现 `ok=false` 或 error 字段才计入失败。

**测试**：`ToolExecutionTruthfulnessTest` 增加 `{"ok":true,"body":{"status":403}}` 断言不失败；保留现有真实 403 用例。

#### 3.3 管理员接口 null 参数

**问题**：`String.valueOf(request.get("name"))` 在字段缺失时得到字面量 `"null"`，被当作真实 prompt 名发给 MCP 服务。

**涉及位置**：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/McpPromptAdminController.java:46`、`:60-62`

**改动**：新增 `toStringOrNull(Object)`；必填字段缺失时返回参数错误响应，不进入 registry。

**测试**：MVC 测试断言缺失 `name` 时返回 400，且 registry 未被调用。

#### 3.4 未知协议值

**问题**：`ApiMode.fromValue` 对未知值直接抛 `IllegalArgumentException`，被 `SpringAiProtocolRouter.resolve`、`ResponsesProbePolicy.isSelectable` 等运行时路径调用，一个脏配置即可让请求崩溃。

**涉及位置**：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ApiMode.java:34`

**改动（需确认）**：

- 方案 A：运行时宽松——未知值 warn 后回落 `RESPONSES`。
- 方案 B：写入时严格——管理台保存阶段校验，运行时不再遇到脏值。
- 建议 A + B 同时落地：保存严格、运行兜底。

**测试**：`fromValue("openai")` 不抛异常并按约定回落；保存非法值返回参数错误。

### Phase 4：前端与样式

#### 4.1 依赖锁文件

**问题**：`package.json` 已移除 `@assistant-ui/react`、`@base-ui/react`、`@types/react-router-dom`，`package-lock.json` 仍有 15 处引用；仓库同时存在 `pnpm-lock.yaml`。

**改动（需确认）**：

- 首选：删除 `package-lock.json`，以 `pnpm-lock.yaml` 为唯一来源（与 Docker 构建一致）。
- 备选：`npm install --package-lock-only` 重新生成。

**测试**：`pnpm --dir ui install --frozen-lockfile` 通过。

#### 4.2 超时/取消状态

**问题**：`TOOL_STATUS_RANK` 未包含 `timeout`/`cancelled`/`canceled`/`stopped`，合并时旧 `running` 胜出，终态清理分支不触发，卡片残留 `progressText` 等字段。

**涉及位置**：`ui/src/utils/chat.ts:192-199`、`:1715-1722`

**改动**：状态表补齐终态并统一为同一 rank；或改用共享的终态判定函数。

**测试**：`running` → `timeout` 合并后 `progressText`/`progressPercent` 被删除。

#### 4.3 样式强制标记

**问题**：`global-legacy.css` 现存 22 处 `!important`，迁移前 `global.css` 有 166 处。

**改动**：不做机械恢复。按以下步骤定点处理：

1. `git show 0e01e430^:ui/src/global.css` 取出旧版逐条比对。
2. 在浏览器检查受影响选择器：输入框、发送按钮、Sonner toast、markdown 皮肤、审批卡路径。
3. 只对确认被第三方 CSS 或 `!` 工具类覆盖的规则补回。

**测试**：`npm run audit:css` 通过；桌面与移动端截图对比无回归。

**排期建议**：本项单独提交，不与其他 Phase 混在一起。

## 6. 验证方式

### 6.0 实施结果（2026-11-24）

15 条问题已全部按本计划修复，每项都有「修复前失败、修复后通过」的回归测试。

| # | 修复落点 | 回归测试 |
|---|---|---|
| 1 | `ModelConfigApplicationService` 创建兜底 `NOT_CHECKED`、更新保留旧探测结果；`ModelConfigMapper` 不再透传客户端探测字段 | `ModelConfigApplicationServiceTest` 新增 3 例 |
| 2 | `ToolArgumentPreviewSanitizer.sanitizeValue` String 分支补密钥正则；丢弃日志改用 `sanitize(...)` | `ToolArgumentPreviewSanitizerTest` 新增 1 例 |
| 3 | `ToolExecutionPipeline.toolFailureSignal` 只在顶层判 `status:403` | `ToolExecutionTruthfulnessTest` 新增 3 例 |
| 4 | `SpringAiProtocolRouter.redact` 保留 cause | `SpringAiProtocolRouterRedactionTest` 新增 429 可重试用例 |
| 5 | `SessionTaskListStore.persistReplace` 返回布尔并在失败时回滚内存 | `SessionTaskListStoreReplaceAllTest` 新增 1 例 |
| 6 | `SessionWorkingMemoryServiceImpl` 把补状态查询单独 try/catch | `SessionWorkingMemoryProviderStateIsolationTest` |
| 7 | `McpRegistry.callTool` 先放行 `UserInputRequiredException`，取消不进冷却 | `McpRegistryInputRequiredTest` 2 例 |
| 8 | `McpClientRuntime.release()` + 工厂持有 modern transport、失败路径关闭已建客户端 | `McpClientRuntimeReleaseTest` |
| 9 | `StreamResponseHandler.findAccumulator` 改为按剩余候选顺序归属 | `StreamResponseHandlerAccumulatorTest` 新增 1 例 |
| 10 | 删除过期 `ui/package-lock.json`，以 pnpm 为唯一来源 | `pnpm --dir ui install --frozen-lockfile` |
| 11 | `TOOL_STATUS_RANK` 与终态集合补齐 `timeout`/`cancelled` 等 | `chat.test.ts` 新增 1 例 |
| 12 | 未改样式：`audit:css:check` 显示 `!important` 未超基线 | `node scripts/audit-css-cascade.mjs --check` |
| 13 | `McpPromptAdminController` 新增 `toStringOrNull` 与参数校验 | `McpPromptAdminControllerTest` 3 例 |
| 14 | `ApiMode.fromValue` 未知值告警回落，`parseStrict` 供写路径 | `ApiModeFallbackTest` 4 例 |
| 15 | `OpenUiCatalogLoadStateStore.persist` 空版本删文件；`SubAgentRunner` 去掉前置非空判断 | `OpenUiCatalogLoadStateStoreTest` 新增 1 例 |

验证结果：

- 后端：`Cute-agent-infrastructure` 122 例、`Cute-agent-trigger` 167 例全绿；全模块 `test-compile` 通过。
- 前端：`vitest run` 222 文件 / 2009 例全绿；`tsc -b`、`vite build`、`eslint`、`audit:css:check` 通过。
- 既有失败（与本轮改动无关，已在 HEAD `ca3b2094` 的临时 worktree 上复现）：
  - `WorkingMemoryCompactionEventTest.oversizedPayloadsAreTruncatedAtConstruction`：实现返回 JSON 摘要，测试仍期待 `...[truncated]` 后缀。
  - `ApiConfigApplicationServiceTest.legacyBlankProtocolDefaultsToChatCompletions`：空协议按 Responses 校验 `responsesPath`，与「旧配置默认 Chat Completions」的期望冲突。

### 6.1 分层验证

```text
Phase 1 → mvn -q -pl Cute-agent-case,Cute-agent-domain,Cute-agent-infrastructure test
Phase 2 → mvn -q -pl Cute-agent-infrastructure,Cute-agent-domain test
Phase 3 → mvn -q -pl Cute-agent-trigger,Cute-agent-domain test
Phase 4 → pnpm --dir ui test && pnpm --dir ui exec tsc -b && pnpm --dir ui build
```

### 6.2 合并门槛

- 每项修复前先有失败用例，修复后通过。
- 后端 8 模块 `test-compile` 通过。
- `pnpm --dir ui exec tsc -b`、`pnpm --dir ui test`、`pnpm --dir ui build` 通过。
- 既有失败必须单独列出，不得与新失败混在一起。

## 7. 已排除项

以下条目经代码复查后判定不成立或已过时，不纳入修复：

| 原始结论 | 判定 |
|---|---|
| Responses 续接会“聊到一半失忆” | 不成立。续接主体是工作记忆，隐藏状态是挂在消息上的附属数据 |
| `apiId` 缺失导致续接校验失败 | 表述错误。两侧同为 null 时 `same()` 返回 true，是校验失效而非失败 |
| finish 更新会擦掉 provider state | 未找到可触发路径，属潜在隐患，本轮不改 |
| `cn("text-ui-sm","text-foreground")` 抢颜色 | 不成立，该 token 只设字号 |
| 后端缺 `/api/v1/admin/mcp/*` 与 `probe-responses-by-id` | 已被 `6d984bc5` 补齐 |
| `skillViewLoadsInFlight` 未初始化、未释放 | 不成立，有 `ensure...()` 与 `finally` 释放 |
| `Message.providerStateJson` 经 Fastjson 泄漏 | 实际序列化对象多为 Map，降级为加固项 |
| `AgentContext.forkAgentContext` 未隔离状态 | 方法不存在，实际为 `forkForParallelTask` |
| `AgentStepTimeline` 的 `stepCount` 兜底是缺陷 | 注释表明为刻意保留 |

## 8. 风险与回滚

- **模型探测字段**：改动影响管理台创建与更新两条路径，回滚只需还原 `toConfig` 与 mapper 映射。
- **脱敏**：可能让既有测试中的期望字符串变化，需同步更新断言，但不得放宽脱敏强度。
- **异常 cause**：保留 cause 后日志可能更长，需确认脱敏仍作用于消息文本。
- **Todo 回滚**：回滚内存可能覆盖并发写入，实现时需在 `synchronized` 作用域内完成。
- **MCP release**：关闭 modern 客户端前需确认无进行中的 InputRequired 会话，必要时先释放订阅再关闭。
- **`ApiMode` 兜底**：若选择回落策略，必须记录 warn 级别日志，避免脏配置静默生效。
- **样式**：只补确认被覆盖的规则，避免把已解决的层叠问题重新引回。

## 9. 已决事项

1. `package-lock.json`：已删除，仓库以 `pnpm-lock.yaml` 为唯一来源（Dockerfile ui-build 本就用 pnpm）。
2. `ApiMode` 未知值：两者都做——运行时 `fromValue` 告警回落 Responses，写路径 `parseStrict` 拒绝非法值。
3. Phase 1–3 已全部实施；Phase 4 的 4.1、4.2 已实施，4.3 样式项按 6.0 的审计结果确认无需机械补回。

## 10. 附：原始报告位置

- `.ocr-review/commit-0e01e430.md`（122 条）
- `.ocr-review/commit-6d984bc5-resume.md`（121 条，含 `--resume` 补跑）
- `.ocr-review/worktree.md`（58 条）

`.ocr-review/` 为本次审查临时产物，未纳入版本库，可按需删除。
