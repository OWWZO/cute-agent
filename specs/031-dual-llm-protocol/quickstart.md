# Quickstart Validation: Dual LLM Protocol, MCP Modernization & Live Tool Streaming

**Feature**: `031-dual-llm-protocol`

本指南用于实现后的端到端验收，不包含完整测试代码或实现类。

## Prerequisites

- Java 21
- Maven 3.9+
- Node.js 20+ 与 pnpm
- MySQL 8，已执行 `db/migrations/20261122_dual_llm_mcp_streaming.sql`
- 一个 Chat Completions 测试 API
- 一个支持 Responses 的测试模型
- 至少一个旧协议 MCP Server
- 至少一个 MODERN 协议 MCP Server
- 一个会触发 MCP `InputRequiredResult` 的测试工具

## Build Gates

### 1. Platform compile

```powershell
mvn clean test-compile -DskipTests
```

Expected:

- 所有模块 `BUILD SUCCESS`
- 无 Spring AI 2.x / MCP SDK 2.x 编译错误

### 2. Existing regression

```powershell
mvn -pl Cute-agent-domain -am test -DskipTests=false
mvn -pl Cute-agent-app -am test -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false "-Dtest=*Mcp*Test,*StreamResponseHandler*Test,*Fallback*Test,*AskUser*Test"
```

Expected:

- 现有 Chat Completions、工具、HITL、Working Memory、MCP 测试与基线一致
- 无新增失败

### 3. UI checks

```powershell
pnpm --dir ui test
pnpm --dir ui build
```

Expected:

- Vitest 与既有基线相比无新增失败
- TypeScript/Vite 构建成功

## Scenario 1 - Legacy Chat Completions Compatibility

1. 使用未设置 `apiMode` 的旧 API 配置和模型发起普通对话。
2. 执行一次工具调用。
3. 触发一次 AskUserQuestion 并完成 resume。

Expected:

- 请求仍走 Chat Completions。
- 文本、reasoning、工具结果、HITL 恢复和 usage 与升级前一致。
- `provider_state_json` 为空。

## Scenario 2 - Responses Text, Reasoning and Tool Loop

1. 创建 `apiMode=responses` 的 API 连接并填写 `responsesPath`。
2. 对模型执行 Responses 探测，确认 `PASSED`。
3. 发起包含 reasoning、工具调用、工具结果回传和最终文本的流式请求。
4. 检查 `provider_state_json` 只在 Responses assistant 行有值，且不出现在公开历史。

Expected:

- 文本按增量显示。
- 可读推理和完整 reasoning 文本按现有 UI 方式显示。
- opaque 状态原样参与下一轮，用户界面不可见。
- usage 缺失时显示未知而非 0。
- 工具只执行一次。

## Scenario 3 - Responses HITL and Restart

1. 让 Responses 在一个工具调用后触发 HITL。
2. 刷新页面并在服务重启后提交用户答案。

Expected:

- 原 run、toolCallId、reasoning 条目和工具结果顺序保持。
- 若 `provider_state_json` 缺失或损坏，明确失败并停止，不请求供应商。
- 不自动改走 Chat Completions。

## Scenario 4 - Cross-Protocol Fallback

1. 配置 Responses 主模型与显式 fallback 到 Chat Completions 的备用模型。
2. 在工具循环的下一次模型调用中让主模型失败。

Expected:

- fallback 事件记录 from/to model。
- 备用模型使用自己的 Chat Completions 协议。
- 从标准化消息重建请求，不复用 Responses opaque 状态。
- 不重复执行已成功工具。

## Scenario 5 - Old and MODERN MCP

1. 启动旧协议 MCP 和一个 MODERN MCP。
2. 分别列出 Tools / Resources / Prompts。
3. 执行一个直接工具调用。

Expected:

- 两个服务均可用。
- 旧配置无需迁移。
- 工具名、resource、prompt 和调用结果保持正确。

## Scenario 6 - MCP Cooldown and Local Refresh

1. 停止一个 MCP 服务，保留另一个正常服务。
2. 发起 Agent 任务。
3. 恢复服务并等待冷却探测。
4. 修改正常服务的工具列表，让服务端发出 list_changed。

Expected:

- 故障服务进入 COOLDOWN，其他工具继续工作。
- 冷却期间模型无法选择故障工具。
- 明确调用故障工具时返回 retry 时间。
- 通知只刷新对应服务，不重建其他客户端。

## Scenario 7 - MCP InputRequired

1. 调用会返回 `InputRequiredResult` 的 MCP 工具。
2. 打开 HITL 问题，刷新页面，再提交答案。
3. 再制造 requestState 不匹配。

Expected:

- 首次请求保存隐藏 requestState。
- 刷新后继续同一调用。
- 不匹配时 fail closed，不调用不同工具或猜默认值。

## Scenario 8 - Tool Argument Streaming

1. 使用 Chat Completions 触发一个慢生成工具参数。
2. 使用 Responses 触发两个并行工具参数。
3. 在参数中放入 `authorization` / `token` 字段。

Expected:

- `tool_call_delta` 在完整参数生成前持续到达。
- 每个工具独立成卡，真实 toolCallId 到达后无闪烁重绑。
- 原始累计 JSON 可读，完整后显示格式化 JSON。
- 敏感字段被脱敏，超长内容被截断。
- 半截参数不执行。

## Scenario 9 - MCP Progress and Cancel

1. 调用一个会发送 progress 的 MCP 工具。
2. 在 progress 中途停止任务。

Expected:

- progress 文本和百分比在同一 MCP 工具卡中更新。
- 停止后 MCP 调用与订阅被取消。
- 迟到 progress/result 不进入时间线或 Ledger。

## Acceptance Evidence

For each scenario record:

- 实际执行命令
- 关键日志或截图
- 通过的测试类
- 若失败，记录实际错误和首个失败点

不得用“接口可访问”“代码已编译”或“工具列表存在”冒充端到端业务验收。

## Execution Notes (2026-11-23)

本次在本机执行了能够离线复现的构建、单元测试和 UI 验证，真实外部服务场景仍未冒充通过。

| Gate | Actual command | Result |
|---|---|---|
| Backend compile | `mvn.cmd "-Dmaven.repo.local=D:\Cute-agent-m2\repository" test-compile "-Dskip.tests=true"` | `BUILD SUCCESS`，8 个模块通过 |
| Targeted backend (final combined) | `mvn.cmd ... -pl Cute-agent-domain,Cute-agent-case,Cute-agent-infrastructure,Cute-agent-app -am test -Dskip.tests=false -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false -Dtest=...` | 53 tests passed（Domain 9、Case 10、Infrastructure 11、App 23） |
| Added protocol/redaction tests | `... -Dtest=StreamResponseHandlerTest,ToolArgumentPreviewSanitizerTest,LlmModelFallbackTest` | 25 tests passed（Domain 7、App 14，另含新增断言） |
| MCP prompt contract | `... -Dtest=McpPromptApplicationServiceTest,SpringAiProtocolRouterRedactionTest` | 3 tests passed |
| Replay hidden-state contract | `... -Dtest=ReplayProjectorHiddenStateTest` | 1 test passed；历史回放不输出 providerStateJson/requestState/tool_call_delta/MCP progress 字段 |
| Responses HITL resume integration | `... -Dtest=ResponsesHitlResumeIntegrationTest` | 2 tests passed；跨 working memory 恢复 reasoning/tool parts，模型不匹配 fail-closed |
| MCP local refresh/snapshot isolation | `... -Dtest=McpRegistryRefreshTest,McpCapabilitySnapshotTest,McpCooldownManagerTest` | 5 tests passed；单服务 refresh 不重建其他 runtime，在途快照不可变 |
| UI typecheck | `pnpm --dir ui exec tsc -b` | passed |
| UI tests | `pnpm --dir ui test` | 217 files / 1961 tests passed |
| UI production build | `pnpm --dir ui build` | passed；仅保留既有大 chunk 警告 |
| High-risk replay baseline | `... -Dtest=ReplayProjectorTest,McpRegistryPortContractTest` | MCP contract 2/2 passed；`ReplayProjectorTest.nestedSubAgentResultMustNotSuppressMainRunSummary` 仍为 1 个既有失败，相关源码与测试相对 `HEAD` 均未改动 |

**Blocked / not claimed**:

- 需要真实 Chat Completions、Responses、旧 MCP、MODERN MCP 和 InputRequired 服务的端到端场景尚未执行；没有把本地 mock 当成真实服务验收。
- 当前机器没有完成 provider 侧探针与真实 HITL 重启恢复的验收证据，因此 Scenario 1–9 不能标记为端到端通过。
- `T046` 已使用应用层真实的响应捕获 → working memory → 下一轮消息转换链路做离线集成测试；这验证了协议状态与 HITL 恢复的边界，但不替代需要真实供应商的 Scenario 3。
- `T063` 已用受控 runtime factory 验证单服务局部刷新；MCP list_changed 的真实服务端通知仍属于外部服务场景，未冒充通过。
- `T113` 仍保持未完成：当前没有可用的真实 Chat Completions、Responses、旧/MODERN MCP 与 InputRequired 服务，无法执行 Scenario 1–9 的端到端验收。
- `ReplayProjectorTest` 的既有失败已单独记录，没有被算作 031 通过证据，也没有为了让测试变绿修改 Replay 业务行为。
