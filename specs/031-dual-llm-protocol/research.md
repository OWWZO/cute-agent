# Phase 0 Research: Dual LLM Protocol, MCP Modernization & Live Tool Streaming

**Feature**: `031-dual-llm-protocol`

**Date**: 2026-11-22

## R1 - Platform Version Matrix

**Decision**:

- Java 21 保持不变。
- Spring Boot 从 `3.4.3` 升级到 `4.2`。
- Spring AI BOM 从 `1.1.4` 升级到 `2.1.0`。
- MyBatis、MyBatis-Plus 和 MySQL connector 在平台升级首任务中解析到 Spring Boot 4 兼容线，并以依赖树和干净编译结果锁定具体版本。

**Rationale**:

Spring AI 2.1 是项目已确认的 Responses 和 MCP 新能力来源；Spring Boot 4.2 是其运行平台。Java 21 已满足 Spring Boot 4 的基线，无需再升 JDK。

**Alternatives considered**:

- 保留 Spring Boot 3.4 只升级 Spring AI：放弃，版本兼容风险更高。
- 直接升级到后续 Boot/Spring AI 快照：放弃，目标版本已明确且需要稳定基线。

## R2 - Protocol Configuration Ownership

**Decision**:

协议属于 API 连接配置：

- `api_mode = chat_completions | responses`
- 保留 `completions_path`
- 新增 `responses_path`
- 旧数据 `api_mode` 默认 `chat_completions`

模型绑定只引用 API 连接，协议由所属 API 继承。

**Rationale**:

Base URL、凭证、请求路径和协议属于同一连接契约。旧配置可无迁移继续工作；同一供应商可用两条 API 配置并存两种协议。

**Alternatives considered**:

- 协议放在每个模型绑定：放弃，路径和连接仍是 API 级，容易出现同一 API 下协议/路径不一致。
- 按模型名猜测协议：放弃，不符合显式选择与可预测性。

## R3 - Protocol Adapter Boundary

**Decision**:

保留 `LlmCompletionPort` 作为 domain 出口，在 infrastructure 内建立协议无关门面和两个内部适配器：

- Chat Completions adapter
- Responses adapter

`OpenAiChatModel` 与 `OpenAiResponsesChatModel`、对应 options、MessagePart 转换只存在于 infrastructure。

**Rationale**:

当前 `SpringAiLlmCompletionAdapter` 直接绑定 `OpenAiChatModel`。继续在单类中加条件分支会把流式、reasoning、工具调用和缓存生命周期耦合得更深。

**Alternatives considered**:

- 单适配器内大量 if/else：放弃，测试和故障定位边界不清。
- domain 直接使用 Spring AI MessagePart：放弃，破坏供应商无关端口。

## R4 - Spring AI 2.x Migration Hotspots

**Decision**:

平台升级首任务显式处理：

- 删除 `OpenAiChatOptions.Builder.internalToolExecutionEnabled(false)`，工具循环继续由 Cute Agent 自己管理。
- 更新 MCP Java SDK 2.x 引用和 API 差异。
- 用 `mvn clean test-compile` 先暴露全部编译破坏，再按模块修复。

**Rationale**:

`SpringAiOptionsMapper` 当前调用已在 Spring AI 2.x 删除的 API，属于确定编译破坏点；MCP 当前同步客户端 API 也可能受 SDK 2.x 影响。

**Alternatives considered**:

- 在叠加新功能后一次性修编译：放弃，错误来源无法区分平台升级回归与业务新代码。

## R5 - Responses Model-Level Probe

**Decision**:

Responses 探测按模型绑定执行，并保存：

- `responses_probe_status`
- `responses_probe_at`
- `responses_probe_error`（脱敏）

只有 Responses API 下且探测通过的启用模型可进入正式选择。

**Rationale**:

API 可达不代表具体模型支持 Responses；探测必须用实际模型、最小无工具真实请求验证路径、鉴权、模型名和响应格式。

**Alternatives considered**:

- 按 API 探测一次：放弃，会产生模型级假阳性。
- 首次真实任务才验证：放弃，坏配置进入正式任务。

## R6 - Responses Continuation State

**Decision**:

在工作记忆消息链路增加隐藏 `provider_state_json`：

- 仅 assistant 消息可非空
- 由 Responses adapter 写入，Chat Completions 保持 null
- hydrate 时恢复到供应商无关隐藏元数据
- 只在下一次调用的 `model + apiId + protocol` 均匹配时复用
- run 终态清空

**Rationale**:

Responses 无状态工具轮次可能要求原样回传 reasoning item、签名、加密载荷、item id 与顺序。现有 `reasoning_content` 是对用户可见的 reasoning 文本，`tool_calls_json` 只保存标准化工具调用，均不足以保存 opaque 状态。

**Alternatives considered**:

- 新增独立命令状态表：放弃，工作记忆已经承担跨轮 hydrate。
- 塞入 reasoning/tool calls 字段：放弃，语义污染且无法保持顺序。

## R7 - Model Switching and Cross-Protocol Fallback

**Decision**:

保留当前按 LLM 调用触发的 fallback：

- 同一 run 可切换模型。
- 工具循环中允许 fallback。
- 协议变化时从标准化消息重建请求。
- opaque 状态不得跨模型、API 或协议复用。

**Rationale**:

现有 `LLM.ask` / `askTool` 已在每次调用外层执行 fallback。冻结 run 级模型配置或禁止工具循环 fallback 都会改变现有行为。

**Alternatives considered**:

- run 开始冻结协议：放弃，违反现有自由切换行为。
- 工具循环跨协议一律失败：放弃，改变既有 fallback 语义。

## R8 - MCP Client Runtime

**Decision**:

以异步客户端为主，支持：

- `SHARED`：默认复用连接
- `PER_REQUEST`：请求级客户端
- `CUSTOM`：服务配置指定的生命周期

保留同步兼容门面，现有业务端口不直接依赖 SDK。

**Rationale**:

当前每服务一个同步客户端并加全局锁，无法自然支持并发、progress、取消和动态订阅。异步客户端能将这些能力收敛在 infrastructure。

**Alternatives considered**:

- 继续同步客户端：放弃，无法满足取消与 progress 要求。
- 所有调用 PER_REQUEST：放弃，会丢失共享连接性能。

## R9 - MCP Protocol Compatibility and Failure Isolation

**Decision**:

- 旧协议与 MODERN 协议自动协商。
- 保留 SSE、STDIO、Streamable HTTP。
- 必需能力在发现阶段校验。
- 失败服务进入服务级冷却，其他 MCP 与本地工具继续工作。

**Rationale**:

现网配置不能因 SDK 升级强制迁移；单个外部服务不应成为整个 Agent 的故障点。

**Alternatives considered**:

- 只支持 MODERN：放弃，破坏现网。
- 任一服务失败则工具装配失败：放弃，级联故障不可接受。

## R10 - MCP Capability Snapshot and Notifications

**Decision**:

能力快照包含 Tools / Resources / Prompts / Completions。变更通知按 `mcpId` 去抖、合并、局部刷新并原子替换；在途任务持有旧快照。

**Rationale**:

当前 `McpRegistry` 缺失项会触发全局 `reload()`。动态订阅若沿用全局刷新，会让一个 MCP 的变化扰动所有服务和在途调用。

**Alternatives considered**:

- 任何通知均全局 reload：放弃。
- 只手动 reload：放弃，不符合新版 MCP 动态能力。

## R11 - MCP InputRequired and Cancellation

**Decision**:

- `InputRequiredResult` 复用现有 AskUserQuestion/HITL。
- requestState、mcpId、toolCallId、工具参数和用户归属存入隐藏 resume context。
- 停止任务时取消异步调用与 progress 订阅，并通过 run/cancellation token 丢弃迟到回调。

**Rationale**:

现有 HITL 已具备持久化、CAS 恢复、刷新和归属校验；另造多轮输入生命周期会重复状态机。

**Alternatives considered**:

- 将 InputRequired 当普通工具错误：放弃，模型无法正确继续同一次调用。
- 仅内存保存 requestState：放弃，无法跨刷新或重启恢复。

## R12 - Live Tool Argument Streaming

**Decision**:

- `StreamResponseHandler` 在参数增量到达时按稳定 stream key 发送累计 `tool_call_delta`。
- Chat Completions 与 Responses 共用该输出。
- 高频 delta 约 50ms 合并，不逐帧入库。
- 参数完整后才进入工具执行。

**Rationale**:

当前后端已经累计 `LlmToolCall.arguments`，前端也已有 `ToolArgStreamPreview` 与多卡身份合并；缺口是后端没有在生成期间发送事件。

**Alternatives considered**:

- 等完整后一次发送：放弃，无法满足实时展示。
- 每 provider chunk 立即发送并入库：放弃，事件风暴和账本噪声。

## R13 - Safe Tool Argument Preview

**Decision**:

- 前端只接收脱敏、限额参数预览。
- 执行链路保留完整参数。
- 敏感字段名匹配 `password/token/secret/apiKey/authorization/cookie` 等。
- 超长内容截断并显示截断提示。

**Rationale**:

MCP/本地工具参数可能携带凭证或大段文件内容。实时预览不应成为新增泄漏面。

**Alternatives considered**:

- 原样展示：放弃，安全风险。
- 完全不展示参数：放弃，失去可观测性。

## R14 - Testing Strategy

**Decision**:

验证分四层：

1. 平台升级门禁：依赖树、`clean test-compile`、现有定向回归。
2. 协议适配单测：配置路由、probe、Responses mapping、fallback、opaque state 匹配。
3. MCP runtime 集成：旧/MODERN、冷却、局部刷新、InputRequired、progress、cancel。
4. UI contract：累计 delta、并行卡、脱敏、截断、最终格式化、历史 replay。

**Rationale**:

平台升级、协议适配、MCP runtime 与 UI 事件是四个不同失败域；分层验证能在首个失败点停止，避免在大量无关失败中丢失真实原因。

**Alternatives considered**:

- 最后一次性跑全量测试：放弃，定位成本过高。

## Sources

- Spring AI 2.1.0 announcement: https://spring.io/blog/2026/06/12/spring-ai-2-1-0-released
- Spring AI 2.0 upgrade notes: https://docs.spring.io/spring-ai/reference/2.0/upgrade-notes.html
- Spring Boot 4.2 release notes: https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.2-Release-Notes
- Spring Blog on Spring Boot 4.2 / Spring Framework 8: https://spring.io/blog/2026/11/20/spring-boot-4-2-0-available-now
- MyBatis Spring Boot Starter 4.0.0 announcement: https://mybatis.org/spring-boot-starter/mybatis-spring-boot-autoconfigure/
- Spring AI MCP client features: https://docs.spring.io/spring-ai/reference/api/mcp/mcp-client-boot-starter-docs.html
