---
title: 工具入参流式与 MCP 运行时加固计划
status: completed
owner: wwz
created: 2026-11-23
last_reviewed: 2026-11-23
scope: Cute-agent / 031-dual-llm-protocol
supersedes:
superseded_by:
---

# 工具入参流式与 MCP 运行时加固计划

> 2026-12-22 王确认免验收，直接归档。

> 目标：在不回退已经落地的工具入参流式展示主链路的前提下，补齐 MCP InputRequired 恢复、并行工具参数归并、MODERN MCP 动态刷新、冷却恢复探测、Responses 模型门禁和 progress 事件契约。
>
> 说明：用户已确认“旧配置默认 Chat Completions 与当前代码默认 Responses 的规格冲突”不在本轮处理，本文不修改协议默认值、数据库 schema 或相关迁移。

## 1. 背景与问题

`031-dual-llm-protocol` 的工具入参流式展示主链已经落地并有测试覆盖：

- 后端累计参数 delta、50ms 节流、稳定 `streamToolKey` 和 `argsStreaming`。
- 完整 JSON 参数才生成可执行 `ToolCall`。
- 前端合并 `tool_call_delta` 与最终 `tool_call`，并接入 Read/Edit/Generic/MCP 工具卡。
- 现有 `tasks.md` 的 `T079-T089` 已勾选，`T113` 仍待真实外部服务验收。

独立代码审查仍发现以下运行时缺口：

1. MCP InputRequired resume 没有对 fingerprint、toolCallId 和原始参数做完整一致性校验。
2. 并行工具参数累加使用当前 chunk 内的局部位置作为 key，存在参数串卡风险。
3. MODERN MCP 客户端未订阅 Tools/Resources/Prompts 变更通知。
4. MCP 冷却只有惰性过期判断，没有主动异步恢复探测。
5. 管理端、模型目录和运行时对 Responses probe 状态的门禁口径不一致。
6. 经典 MCP progress 注册把工具名误当成 toolCallId。

## 2. 目标与非目标

### 2.1 目标

- InputRequired 恢复必须 fail closed：上下文、参数、工具身份或 fingerprint 任一不一致时停止，不发起 MCP 调用。
- 并行工具调用在 Chat Completions 和 Responses 两种协议下都能按稳定身份独立累计参数。
- MODERN MCP 的列表变更只触发目标服务的局部刷新。
- MCP 冷却到期后由后台探测恢复，不依赖用户下一次请求触发。
- Responses 模型选择规则在管理端、目录层和运行时统一。
- progress 事件始终携带真实 toolCallId，迟到/错误事件不会污染其他工具卡。
- 每个修复都有可独立运行的回归测试；没有真实外部服务的场景继续保持明确阻塞。

### 2.2 非目标

- 不处理旧配置协议默认值冲突，不改 `schema.sql`、迁移脚本或 `ApiMode` 默认策略。
- 不重写已经落地的工具入参流式 UI 主结构。
- 不新增 MCP Server 能力，不改变 MCP 配置的公开字段语义。
- 不把 mock、单元测试或本地假服务宣称为真实 E2E 通过。
- 不顺手重构无关的 Agent、Memory、权限或 UI 模块。

## 3. 成功标准

- 失败恢复测试证明：InputRequired 任一快照字段不匹配时，`McpToolExecutor.resumeTool` 调用次数为 0。
- 双工具交错流测试证明：两个工具各自的 arguments 完整且互不拼接。
- MODERN 订阅测试证明：事件只刷新目标服务，其他 runtime 不被重建。
- 冷却测试证明：到期 probe 只作用于目标服务，成功清理冷却，失败按策略重试。
- Responses 门禁矩阵测试证明：`NOT_CHECKED`、`FAILED`、空状态和不当的 `NOT_REQUIRED` 均不可选。
- progress 测试证明：两个同名并行工具的进度只更新对应 toolCallId。
- 现有 `T079-T089` 的 UI/后端回归仍通过。
- `T113` 继续保持未完成，直到真实 Chat Completions、Responses、旧/MODERN MCP 和 InputRequired 服务完成验收。

## 4. 实施顺序

### Phase 1：MCP InputRequired resume fail-closed

#### 问题

当前 `McpInput` 已有 `toolCallId` 和 `requestFingerprint`，但恢复服务仍从 working memory 重新查找参数；没有校验 fingerprint、toolCallId 和实际参数是否与首次 yield 时一致。

#### 改动

- 在 `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/McpInput.java` 增加隐藏的 `argumentsJson` 字段。
- 在 `McpRegistry` 生成 `InputRequiredResult` 时保存规范化参数和 fingerprint。
- 将 fingerprint 计算抽成 domain 公共工具，避免 application 和 infrastructure 复制算法。
- 调整 `McpToolExecutor.resumeTool` 契约，显式传递或校验完整 resume 快照；保留旧签名作为兼容入口，但实际实现必须走新校验。
- 在 `AskUserResumeApplicationService.appendMcpResumeObservation` 调用 MCP 前校验：
  - `mcpId` 非空且一致
  - `toolName` 非空且一致
  - record 与 input 的 `toolCallId` 一致
  - `requestState` 非空
  - `argumentsJson` 可解析且 fingerprint 一致
- 删除“找不到参数就返回 `Map.of()` 继续执行”的行为；改为明确失败。

#### 测试

- 正常同一调用恢复成功，工具只调用一次。
- toolCallId 不一致时不调用 executor。
- mcpId/toolName 不一致时不调用 executor。
- arguments 或 fingerprint 被篡改时不调用 executor。
- requestState 为空、argumentsJson 损坏、working memory 缺失时不调用 executor。
- 错误信息不包含 requestState、API Key 或完整敏感参数。

### Phase 2：并行工具参数累加键

#### 问题

`StreamResponseHandler` 使用当前 chunk 数组的局部下标 `idx#N` 作为累加器 key。两个工具交错到达时，后一个 chunk 可能只有一个工具，局部下标会重新从 0 开始，导致参数串卡。

#### 改动

- 在 `LlmToolCall` 增加可空的 provider index 或稳定流式调用键。
- 从 Spring AI 适配层保留供应商提供的工具索引；若 SA 2.1 的 `AssistantMessage.ToolCall` 不暴露 index，则在协议适配层增加流式索引元数据，不允许下游用局部数组位置猜测。
- `SpringAiResponseMapper` 不要给每个空白 ID 的 delta 生成新的随机 UUID；只有最终完整调用才需要稳定 ID。
- 重构 `StreamResponseHandler.mergeToolCalls`：
  - provider index 优先
  - 真实 toolCallId 次优先
  - ID 缺省时使用稳定流键，并维护 index/ID 到流键的 rebinding 映射
  - 禁止多个 active 工具在没有身份信息时共享一个累加器
- 最终 `tool_call` 事件复用同一个 `streamToolKey`，真实 ID 到达后原地重绑。

#### 测试

- 两个工具按 A/B 顺序分片到达。
- 两个工具参数交错到达。
- A 先有 ID、B 后到 ID。
- 同一 name 的两个工具并行。
- 最终分别生成两个完整参数和两个工具卡，不出现 A+B 拼接。
- Chat Completions 和 Responses 各至少一组等价测试。

### Phase 3：MODERN MCP 动态变更订阅

#### 问题

经典同步客户端注册了 tools/resources/prompts change consumer；MODERN 客户端创建后没有建立订阅，因此 MODERN MCP 的列表变更不会触发局部刷新。

#### 改动

- 在 `McpClientFactory.initializeModernClient()` 创建客户端后，使用 MODERN SDK 的 `listen()`：
  - `toolsChanged()`
  - `promptsChanged()`
  - `resourcesChanged()`
- 将 `events()` 订阅保存为 runtime 生命周期资源。
- 事件回调只调用目标 `mcpId` 的 `requestServiceRefresh` / `refreshService`，禁止全量 reload。
- 在 `McpClientRuntime` 增加订阅句柄字段；`closeRuntimeQuietly`、服务移除和刷新旧 runtime 时释放订阅。
- 订阅建立失败要记录脱敏原因，并保留经典客户端可用性，不阻断启动。

#### 测试

- MODERN 客户端订阅注册成功。
- tools/prompts/resources 事件分别触发目标服务刷新。
- 非目标服务 runtime 不被重建。
- 旧 runtime 被替换时订阅被释放。
- 真实 MODERN `list_changed` 留给 `T113`。

### Phase 4：MCP 冷却异步恢复探测

#### 问题

当前 cooldown manager 只记录 retryAt，并在查询时删除过期状态；没有独立 probe，所以“冷却后自动恢复”并未闭环。

#### 改动

- 增加单服务冷却探测组件，使用项目已有的并发/调度基础设施；不引入全局无界线程池。
- `markFailure` 后按 retryAt 调度一次目标服务 probe。
- probe 只调用 `refreshService(mcpId)`，不触发全局 `reload()`。
- 成功后 `cooldownManager.clear(mcpId)`。
- 失败后按有上限的退避策略重新调度。
- 以 `mcpId` 做去重和 generation token，防止重复 mark 产生多个 probe。
- 服务移除、成功恢复、应用关闭时取消任务。

#### 测试

- 一个失败服务只调度一个 probe。
- probe 成功清理该服务冷却。
- probe 失败按退避重排。
- 其他服务状态不受影响。
- 重复失败不会叠加重复任务。
- 关闭/移除时任务被取消。

### Phase 5：Responses 模型可选门禁统一

#### 问题

管理端 `isSelectable`、模型目录和运行时 `isResponsesSelectable` 对 `PASSED`、`NOT_REQUIRED`、空状态的处理不一致，可能产生“管理台可选但运行时不可用”。

#### 改动

- 提取 `ResponsesProbePolicy` 作为单一领域规则。
- 统一规则：
  - Chat Completions：不受 Responses probe 状态限制。
  - Responses：只有 `PASSED` 可选。
  - `NOT_REQUIRED` 只允许非 Responses 协议。
  - `NOT_CHECKED`、`FAILED`、空值不可选。
- `ModelConfigApplicationService`、`LlmModelCatalog` 和面向管理端的可选性投影统一调用该策略。
- 不在本阶段修改协议默认值。

#### 测试

- 对 `null`、空字符串、`NOT_CHECKED`、`FAILED`、`NOT_REQUIRED`、`PASSED` 做矩阵测试。
- 分别验证 Chat Completions 与 Responses。
- 验证管理端可选状态与运行时目录结果一致。

### Phase 6：MCP progress toolCallId 修复

#### 问题

`McpRegistry.java:1376-1380` 注册经典 MCP progress 时，第三个参数传入了 `request.name()`，而 `McpProgressRouter.register` 期望的是 toolCallId。

#### 改动

- 改为传入本次真实 `toolCallId`；为空时生成临时调用 ID，但不得使用工具名代替。
- `ToolCallEventEmitter` 校验 progress event 的 toolCallId 与当前 command 一致；不一致时丢弃并记录诊断。
- 保持 progress 只是实时展示事件，不进入账本或工作记忆。

#### 测试

- 两个同名工具并行时，progress 只更新各自 toolCallId。
- toolCallId 缺失时不错误绑定到工具名。
- 迟到 progress 不写入其他工具卡。

## 5. 文件范围

### 5.1 主要生产代码

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/askuser/McpInput.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmToolCall.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmStreamEvent.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolCallEventEmitter.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/mcp/port/McpToolExecutor.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationService.java`
- `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationService.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelCatalog.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpCooldownManager.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientRuntime.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/client/McpClientFactory.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper.java`

### 5.2 测试代码

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/askuser/AskUserResumeApplicationServiceTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/StreamResponseHandlerTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/McpRegistryPortContractTest.java`
- `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/` 下的 registry/client 测试
- `Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java`
- `ui/src/utils/chat.test.ts`
- `ui/src/components/Dialogue/tools/toolStreamPreview.test.ts`
- 相关 `ToolArgStreamPreview` / `toolRegistry` 测试

## 6. 验证方式

### 6.1 分阶段验证

- Phase 1：case 层 resume 测试 + infrastructure `McpRegistry` 契约测试，重点断言“失败时不调用”。
- Phase 2：`StreamResponseHandlerTest` 双工具交错测试，并补前端合并测试。
- Phase 3：MODERN runtime 订阅适配测试 + 局部刷新测试。
- Phase 4：cooldown manager/probe 调度测试。
- Phase 5：probe 状态矩阵测试。
- Phase 6：`McpProgressRouterTest` 和工具卡绑定测试。

### 6.2 合并门槛

- `mvn.cmd "-Dmaven.repo.local=D:\Cute-agent-m2\repository" test-compile "-Dskip.tests=true"`：8 个模块通过。
- 后端定向测试全部通过，且新增失败用例在修复前能复现。
- `pnpm --dir ui exec tsc -b` 通过。
- `pnpm --dir ui test` 通过；允许保留的既有失败必须单独列出，不得混入新失败。
- `pnpm --dir ui build` 通过。

### 6.3 外部验收

以下场景继续归入 `T113`，没有真实服务时不得宣称通过：

- 真实 Chat Completions / Responses 双协议。
- 真实旧协议与 MODERN MCP。
- MODERN MCP 的 `list_changed`。
- 真实 MCP InputRequired 的刷新/重启恢复。
- 真实 progress 中途取消及迟到结果丢弃。

## 7. 风险与回滚

- **并行流风险**：如果 Spring AI 无法提供 provider index，不能继续用局部数组下标冒充稳定身份；应显式记录该限制，并用 ID/流键匹配至少保证不会合并到错误工具。
- **MCP resume 风险**：旧历史数据可能没有 `argumentsJson`，恢复时应 fail closed，不做兼容性猜测；必要时提供一次性上下文迁移脚本，但不通过运行时兜底。
- **MODERN 订阅风险**：订阅建立失败不能阻断经典 MCP；释放订阅必须幂等。
- **冷却探测风险**：调度器必须可关闭，且不能因重复失败无限创建任务；所有 probe 必须限制在目标服务。
- **门禁风险**：统一策略会改变一部分现有可选模型，需要以产品确认的 `PASSED` 规则为准；本计划不处理协议默认值。

## 8. 结论与遗留项

本计划完成时，工具入参流式展示主链保持不变，只补齐运行时一致性和失败边界。完成标准是“代码、单元测试和可离线集成测试通过”，不是“T113 真实 E2E 通过”。

遗留项：

- `T113` 继续未完成，等待真实供应商与 MCP 服务。
- 旧配置协议默认值问题按用户确认不在本轮处理。
- 若真实 MODERN MCP 不支持某个变更订阅类型，应记录服务端能力差异，不得用本地 mock 替代服务端验收。

## 9. 执行结果（2026-11-23）

Phase 1-6 均已落地并有定向回归测试：

- InputRequired resume 已校验 toolCallId、mcpId、toolName、规范化参数、requestState 与 fingerprint，任何不一致都不调用 MCP executor。
- 并行工具流式参数已按 provider index、toolCallId、name 和 chunk 内未使用累加器归并；单个无身份 delta 在多个 active 工具下 fail closed。
- MODERN MCP 已订阅 tools/prompts/resources list_changed，只排队刷新目标 mcpId，并在 runtime 替换/移除时释放订阅。
- 冷却状态已接入单服务异步 probe 调度；成功后清冷却，失败后重新按冷却时间登记，重复失败不会叠加任务。
- Responses 可选门禁已收口到 `ResponsesProbePolicy`：Chat Completions 不受探测状态限制，Responses 只有 `PASSED` 可选。
- 经典 MCP progress 已使用真实 toolCallId 注册，事件发射端会丢弃 toolCallId 不匹配或缺失的迟到进度。

验证结果：

- `mvn.cmd "-Dmaven.repo.local=D:\Cute-agent-m2\repository" test-compile "-Dskip.tests=true"`：8 个模块通过。
- 后端定向测试：Phase 1-6 相关 16 个测试类、75 个测试全部通过，无失败或跳过的目标用例。
- `pnpm --dir ui exec tsc -b`：通过。
- `pnpm --dir ui test`：219 个测试文件、1977 个测试全部通过。
- `pnpm --dir ui build`：生产构建通过（仅保留 Vite 的大 chunk 警告）。

`T113` 仍需真实 Chat Completions、Responses、旧/MODERN MCP 与 InputRequired 服务验收，本轮没有伪称通过。
