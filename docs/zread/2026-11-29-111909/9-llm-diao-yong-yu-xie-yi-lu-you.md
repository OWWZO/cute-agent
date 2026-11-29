---
title: LLM 调用与协议路由
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
当前页面是 **LLM 调用与协议路由**（[You are currently here]）。本文只解释系统中的模型出站调用边界、Chat Completions/Responses 协议选择、工具调用协议、流式与失败恢复，以及 Python 工具运行时内的独立 LLM 客户端；入口层 SSE 投递、ReAct 循环和工具业务实现分别属于相邻页面。Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [SpringAiProtocolRouter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter), [llm_util.py](cute-tool/cute_tool/util/llm_util.py)

## 1. 调用边界：Domain 只认端口，Infrastructure 决定协议

系统的第一性边界是把“**请求编排**”与“**供应商 SDK / HTTP / 协议映射**”拆开：Domain 侧通过不可变的 `LlmRequest` / `LlmResponse` 表达供应商无关契约，并通过 `LlmCompletionPort` 发起非流式和流式补全；`stream()` 被定义为惰性调用，订阅前不得连接供应商，且每次订阅最多收到一次终态回调，`cancel()` 幂等且不触发终态回调。Sources: [LlmCompletionPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmCompletionPort), [LlmRequest.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequest.java), [LlmResponse.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmResponse.java)

理解下面的代码关系时，先把三个角色分开：`LLM` 是领域门面，负责组装请求、重试、账本和结果归一化；`SpringAiLlmCompletionAdapter` 是端口兼容层；`SpringAiProtocolRouter` 才是运行时协议分叉点，并把请求交给 Chat Completions 或 Responses 适配器。Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [SpringAiLlmCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiLlmCompletionAdapter), [SpringAiProtocolRouter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter)

```mermaid
classDiagram
    class LLM {
        +ask(...)
        +askTool(...)
        -REQUEST_ASSEMBLER
        -completionPort
    }
    class LlmRequestAssembler {
        +build(...)
        +buildToolDefinitions(...)
    }
    class LlmCompletionPort {
        <<interface>>
        +complete(request)
        +stream(request)
    }
    class SpringAiLlmCompletionAdapter {
        +complete(request)
        +stream(request)
        +invalidateAll()
    }
    class SpringAiProtocolRouter {
        +complete(request)
        +stream(request)
        -resolve(request)
    }
    class SpringAiChatCompletionAdapter
    class SpringAiResponsesAdapter

    LLM --> LlmRequestAssembler : build LlmRequest
    LLM --> LlmCompletionPort : complete / stream
    SpringAiLlmCompletionAdapter ..|> LlmCompletionPort
    SpringAiLlmCompletionAdapter --> SpringAiProtocolRouter : delegate
    SpringAiProtocolRouter --> SpringAiChatCompletionAdapter : chat_completions
    SpringAiProtocolRouter --> SpringAiResponsesAdapter : responses
```

装配层面，`SpringAiLlmCompletionAdapter` 同时实现 `LlmCompletionPort` 与 `LlmChatModelResolver`，生产构造只注入协议路由器并把 `complete/stream/invalidateAll` 委托给它；应用启动配置又在 `CuteLlmDependencies` 中用 `LlmResilientCompletionPort.wrap(completionPort)` 包一层韧性装饰器，因此所有经过领域端口的出站调用统一获得空补全重试，连接测试等场景仍可注入裸端口。Sources: [SpringAiLlmCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiLlmCompletionAdapter), [CuteRuntimeAutoConfiguration.java](Cute-agent-app/src/main/java/org/wwz/ai/config/cute/CuteRuntimeAutoConfiguration)

## 2. 协议选择：由 API 连接显式决定，不靠模型名猜测

协议被建模为 **API 连接的属性**，不是单次请求属性：`ApiMode` 只有 `chat_completions` 与 `responses` 两个值，运行时遇到空值或未知值会兜底为 `RESPONSES` 并告警，而写入期通过 `parseStrict` 拒绝非法值；`LLMSettings`、`LlmModelBinding` 和 API 配置 DTO 都保留了 `apiMode`、`responsesPath` 等字段，数据库迁移把新 API 连接默认值设为 `responses`。Sources: [ApiMode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ApiMode), [LLMSettings.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLMSettings), [LlmModelBinding.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelBinding), [AiClientApiRequestDTO.java](Cute-agent-api/src/main/java/org/wwz/ai/api/dto/AiClientApiRequestDTO), [20261123_default_responses_protocol.sql](Cute-agent-app/src/main/resources/db/migrations/20261123_default_responses_protocol.sql)

协议路由器明确规定：不根据模型名、URL 或请求内容猜测协议，也不在协议失败时隐式切换；`resolve()` 读取 `request.getSettings().getApiMode()`，经 `ApiMode.fromValue()` 解析后仅选择 `responsesAdapter` 或 `chatAdapter`，并在异常对外消息上做脱敏但保留 cause，以便重试策略和鉴权归因读取原始状态码/类型。Sources: [SpringAiProtocolRouter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter), [SpringAiProtocolRouter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter)

下面的流程图把“配置值 → 枚举解析 → 适配器 → 具体 HTTP 路径”压缩成一条判读链；排查线上协议问题时，应先确认 API 连接上的 `api_mode`，而不是先看模型名。Sources: [ApiMode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ApiMode), [SpringAiProtocolRouter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter)

```mermaid
flowchart LR
    A[LLMSettings.apiMode] --> B[ApiMode.fromValue]
    B -->|chat_completions| C[SpringAiChatCompletionAdapter]
    B -->|responses 或空值/未知值| R[SpringAiResponsesAdapter]
    C --> C1[interfaceUrl 缺省 /v1/chat/completions]
    C --> C2[OpenAiChatModel + OpenAiChatOptions]
    R --> R1[responsesPath 缺省 /responses]
    R --> R2[OpenAiResponsesChatModel + OpenAiResponsesChatOptions]
    R2 --> R3[capture providerStateJson]
```

两条协议路径共享供应商无关的请求/响应模型，但选项映射、默认路径、消息部件处理和续接状态能力不同；其中 Responses 适配器还会再次校验 `apiMode`，非 `responses` 时直接拒绝创建模型实例。Sources: [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [SpringAiResponsesAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesAdapter), [SpringAiOptionsMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiOptionsMapper), [SpringAiResponsesOptionsMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesOptionsMapper)

| 维度 | Chat Completions | Responses |
|---|---|---|
| 配置值 | `chat_completions` | `responses`，空值/未知值运行时也按此处理 |
| 适配器 | `SpringAiChatCompletionAdapter` | `SpringAiResponsesAdapter` |
| 默认路径 | `/v1/chat/completions` | `/responses` |
| 选项类型 | `OpenAiChatOptions` | `OpenAiResponsesChatOptions` |
| 特有映射 | `maxTokens`、`topP`、`stop` 等 | `maxOutputTokens`、`reasoningSummary`、`promptCacheKey`、`include` 等 |
| 续接状态 | 无专门捕获 | 写入 `providerStateJson` 并绑定 API/模型指纹 |
| 端点重写 | 拦截 `/chat/completions` 结尾 URL | 拦截 `/responses` 结尾 URL |

Sources: [ApiMode.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ApiMode), [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [SpringAiResponsesAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesAdapter), [SpringAiOptionsMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiOptionsMapper), [SpringAiResponsesOptionsMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesOptionsMapper)

模型实例缓存也按协议隔离：Chat 缓存键包含模型、base URL、completions path、API Key 的 SHA-256 和代理配置；Responses 缓存键额外带 `"responses"` 前缀并使用 responses path，避免切换协议时混用两种 SDK 模型实例。Sources: [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [SpringAiResponsesAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesAdapter), [LlmChatModelResolver.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmChatModelResolver)

## 3. 请求装配与工具调用协议

`LLM` 构造时从运行时依赖解析 `LLMSettings`，得到上游模型名、token 预算、温度、base URL、接口路径和 `functionCallType`；真正出站前由 `LlmRequestAssembler` 把 system/messages、工具集合、`toolChoice`、session 元数据转换为不可变的 `LlmRequest`。Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LlmRequestAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestAssembler.java), [LlmRequestAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestAssembler.java)

工具调用还存在一层与传输协议正交的“调用协议”：`function_call` 使用原生 `tools[]`，`struct_parse` 把 schema 写进 system 文本并解析模型输出中的 JSON，`text` 表示无工具纯文本；`fromCode()` 对未知码回退到 `function_call`。Sources: [LlmAskToolProtocol.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmAskToolProtocol), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM)

| 工具协议 | 请求形态 | 结果解析 | 适用场景 |
|---|---|---|---|
| `function_call` | Adapter 下发原生 `tools[]` 与 `tool_choice` | `SpringAiResponseMapper` 映射 `LlmToolCall` | 默认路径，两端协议均支持 |
| `struct_parse` | 工具 schema 合并进 system，请求不带 `tools[]` | 解析 ` ```json ... ``` ` 代码块，提取 `function_name` 与其余字段为参数 | 无原生 tools 能力的兼容模型 |
| `text` | 无 tools 的纯文本 ask | 返回文本 | 摘要、压缩、内部问答等 |

Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [SpringAiResponseMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper)

下面的序列图展示 `askTool` 的主分叉：原生 `function_call` 和非流式/流式响应处理器直接对接，而 `struct_parse` 先构造带 schema 的 system 消息，再把文本响应解析回 `ToolCallResponse`。Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM)

```mermaid
sequenceDiagram
    participant Caller as ReAct/调用方
    participant LLM as LLM 门面
    participant Assembler as LlmRequestAssembler
    participant Port as LlmCompletionPort
    participant Router as ProtocolRouter
    participant Handler as StreamResponseHandler

    Caller->>LLM: askTool(messages, tools, toolChoice)
    LLM->>LLM: resolveAskToolProtocol()
    alt struct_parse
        LLM->>LLM: buildStructParseSystemMessage()
        LLM->>Assembler: build(system with schema, no tools)
    else function_call
        LLM->>Assembler: buildToolDefinitions(local + MCP)
        LLM->>Assembler: build(tools, toolChoice)
    end
    Assembler-->>LLM: LlmRequest
    alt stream
        LLM->>Port: stream(request)
        Port->>Router: stream(request)
        Router-->>Handler: StreamCall
        Handler-->>LLM: ToolCallResponse
    else complete
        LLM->>Port: complete(request)
        Port->>Router: complete(request)
        Router-->>LLM: LlmResponse
    end
    LLM-->>Caller: ToolCallResponse
```

本地工具与 MCP 工具在 `LlmRequestAssembler` 中被统一转换为 `LlmToolDefinition`，并按工具名大小写不敏感排序以稳定 prompt cache；`SpringAiToolCallbackProvider` 进一步按 session 和工具名签名缓存 `ToolCallback` 列表，`SpringAiToolCallbackAdapter` 则把领域工具定义映射为 Spring AI `ToolDefinition`，调用时只接收 JSON 输入并序列化领域 invoker 的返回值。Sources: [LlmRequestAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestAssembler.java), [SpringAiToolCallbackProvider.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiToolCallbackProvider), [SpringAiToolCallbackAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiToolCallbackAdapter), [SpringAiToolCallbackAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiToolCallbackAdapter)

消息进入具体 SDK 前，`SpringAiMessageMapper` 负责防腐层转换：缺失 `toolCallId` 索引的 tool 消息会被跳过，assistant 消息会合并 domain tool calls 与 provider parts；当领域消息已有完整工具调用清单时，provider state 中匹配不上的旧调用不会被回放成孤儿调用，而 HITL resume 等仅存在于 provider state 的工具调用会被保留。Sources: [SpringAiMessageMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiMessageMapper), [SpringAiMessageMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiMessageMapper), [SpringAiResponsesMessageMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesMessageMapper)

## 4. Responses 续接状态：同一协议内回传，跨协议必须清除

Responses 适配器在非流式完成时把 `ResponsesContinuationCodec.capture()` 的结果写入 `LlmResponse.metadata["providerStateJson"]`，流式时则写入每个 `LlmStreamEvent.providerStateJson`；该状态只保存 Spring AI 已识别的有序 provider parts，包括 text、reasoning、tool_call 和 unknown 部件。Sources: [SpringAiResponsesAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesAdapter), [ResponsesContinuationCodec.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/ResponsesContinuationCodec), [ResponsesContinuationCodec.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/ResponsesContinuationCodec)

续接状态采用 fail-closed 恢复：根对象必须带版本 `1`、协议 `responses`，并且 `apiId` 与 `model` 必须匹配当前设置，否则直接抛错；非 Responses 请求尝试恢复状态也会被拒绝。Sources: [ResponsesContinuationCodec.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/ResponsesContinuationCodec)

模型 fallback 是 **模型切换**，不是协议切换：主模型重试耗尽后，`LlmModelFallback` 从模型目录解析备用模型并按资格顺序执行；由于 Responses 的 opaque continuation 只能回传给同一协议，`LLM.ask()` 和 `askTool()` 在构造 fallback 调用前都会用 `withoutProviderState()` 复制一份不含 `providerStateJson` 的消息。Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LlmModelFallback.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelFallback)

响应归一化由 `SpringAiResponseMapper` 完成：非流式 `toResponse()` 输出正文、reasoning、工具调用、finish reason 与 usage；流式 `toStreamEvent()` 输出增量部件。reasoning 处理刻意区分非流式和流式：非流式优先读 generation metadata，流式优先读 `ReasoningPart` 增量，避免用累计快照覆盖增量。Sources: [SpringAiResponseMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper), [SpringAiResponseMapper.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponseMapper)

## 5. 流式、重试与失败路由

流式调用在 Adapter 层以 Reactor `Flux<ChatResponse>` 实现：`SpringAiStreamCall` 订阅后把每个响应映射为 `LlmStreamEvent`，错误包装为 `LlmProviderStreamException`，`cancel()` 通过 `Disposable.dispose()` 释放底层订阅；因此上层看到的仍是领域端口定义的惰性 `StreamCall`。Sources: [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [LlmCompletionPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmCompletionPort)

失败恢复分成三层，且作用点不同：空补全重试位于端口装饰器，请求级重试包裹每次 `complete/stream`，模型 fallback 位于主模型 Future 失败之后；三者叠加时，先补“成功但无产出”，再按错误类型重试同一调用，最后才进入备用模型链。Sources: [LlmResilientCompletionPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmResilientCompletionPort), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LlmModelFallback.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelFallback)

| 层级 | 触发条件 | 处理动作 | 关键边界 |
|---|---|---|---|
| 空补全重试 | 上游成功但无正文、无 reasoning、无工具调用 | 非流式重新 `complete`，流式在未出现有效输出时重新打开一次尝试 | 一旦看到正文/reasoning/toolCalls 就不再重试，避免重复输出 |
| 请求级重试 | 失败分类器判定为可重试 | 按 `LlmRequestRetry` 预算重试同一模型调用 | 重试进度通过 `llm_retry` 事件推送，但不写最终聚合/回放 |
| 模型 fallback | 主模型重试耗尽后仍失败且错误具备资格 | 切换到模型目录中的备用模型 | 取消、上下文超限不切换；fallback 消息清除 provider state |

Sources: [LlmResilientCompletionPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmResilientCompletionPort), [LlmResilientCompletionPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmResilientCompletionPort), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LlmModelFallback.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelFallback)

失败分类的判定顺序具有语义意义：本域显式非法响应/请求码、取消、provider 业务码、超时、429、529、401/403、400/422、上下文超限、5xx、TLS/代理/网络、provider 显式可重试，最后才是旧英文文案兼容兜底；这保证鉴权失败、上下文超限、取消等不会被误当作普通瞬态错误重试。Sources: [LlmFailureClassifier.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureClassifier), [LlmFailureClassifier.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureClassifier)

## 6. Python 工具运行时中的独立 LLM 调用栈

Python 工具服务并不复用 Java 的 `LlmCompletionPort`，而是由 `cute_tool/util/llm_util.py` 封装 litellm 的 OpenAI 兼容协议调用，主入口为 `ask_llm` 与 `ask_llm_sync_iter`，同时内置敏感词过滤；该模块关闭 litellm aiohttp transport 对 `HTTP(S)_PROXY` 的读取，使 LLM 请求直连，其他工具仍可自行管理代理。Sources: [llm_util.py](cute-tool/cute_tool/util/llm_util.py), [llm_util.py](cute-tool/cute_tool/util/llm_util.py)

Python 侧的“协议路由”主要是 OpenAI-compatible 网关选择：`resolve_openai_compat_env(prefix)` 先读前缀化环境变量，再回退到全局 `OPENAI_*`；`_normalize_openai_compat_api_base()` 会剥离 `/chat/completions`、`/responses` 等端点尾巴，再统一规范到 `/v1`，但 `bigmodel.cn` 风格 base path 保持原样。Sources: [llm_util.py](cute-tool/cute_tool/util/llm_util.py), [llm_util.py](cute-tool/cute_tool/util/llm_util.py)

| Python 侧配置点 | 行为 | 边界 |
|---|---|---|
| DashScope 模型别名 | `qwen-*`、`qwen3.5-*` 等走 DashScope OpenAI 兼容端点 | 默认 base 为 `https://dashscope.aliyuncs.com/compatible-mode/v1` |
| 前缀化环境变量 | `<PREFIX>_BASE_URL` / `<PREFIX>_API_KEY` 优先，回退 `OPENAI_*` | 空前缀直接读全局 `OPENAI_*` |
| base URL 规范化 | 去掉常见 completions/responses 后缀并补 `/v1` | `bigmodel.cn` 不补 `/v1` |
| 请求头 | 为 OpenAI 兼容网关补稳定 `User-Agent` | 可通过 `OPENAI_COMPAT_USER_AGENT` 覆盖 |

Sources: [llm_util.py](cute-tool/cute_tool/util/llm_util.py), [llm_util.py](cute-tool/cute_tool/util/llm_util.py), [llm_util.py](cute-tool/cute_tool/util/llm_util.py), [llm_util.py](cute-tool/cute_tool/util/llm_util.py)

## 7. 排障时的判读顺序

排查“为什么走了某个协议/端点”时，应按固定顺序核对：先看 API 连接的 `api_mode`，再看 `responsesPath` 或 `interfaceUrl`，随后确认缓存键中的 base URL、path、API Key 指纹和代理，最后才看模型名和工具协议；因为路由器不按模型名或 URL 猜协议，而模型缓存会在管理配置变化后通过 `invalidateAll()` 失效。Sources: [SpringAiProtocolRouter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiProtocolRouter), [SpringAiChatCompletionAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiChatCompletionAdapter), [SpringAiResponsesAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiResponsesAdapter), [LlmChatModelResolver.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmChatModelResolver)

排查“为什么工具调用失败”时，要区分原生工具协议和文本兼容协议：`function_call` 看 `tools[]`、`tool_choice` 和 `ToolCallback` 是否正确生成；`struct_parse` 看 system 中的 schema、模型是否输出 ` ```json ` 代码块，以及解析后是否至少得到可见正文或工具调用，否则会抛“Empty or invalid response from LLM”。Sources: [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM)

排查“为什么 fallback 后上下文异常”时，重点检查 `providerStateJson`：同模型、同协议续接允许恢复 Responses provider parts；跨模型 fallback 必须先清除该字段，否则 Responses 私有 item 会被错误带到另一条连接或另一协议上。Sources: [ResponsesContinuationCodec.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/ResponsesContinuationCodec), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM)

## 后续阅读

向前可回到 [Java 后端 DDD 分层](./7-java-hou-duan-ddd-fen-ceng.md) 理解端口与适配器为何这样切分；向后建议阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 观察模型增量如何进入前端事件流，以及 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md) 观察 `askTool()` 返回的工具调用如何进入执行阶段；若关注 Python 侧独立调用栈，可继续阅读 [FastAPI 工具服务结构](./19-fastapi-gong-ju-fu-wu-jie-gou.md)。Sources: [LlmCompletionPort.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmCompletionPort), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [LLM.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM), [llm_util.py](cute-tool/cute_tool/util/llm_util.py)