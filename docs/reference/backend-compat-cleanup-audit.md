---
title: 后端兼容逻辑与旧链路清理审计清单
type: reference
status: active
owner: wwz
created: 2026-12-18
last_reviewed: 2026-12-18
verified_commit: e4881846f
scope: Cute-agent 后端 Java 模块（app/case/domain/infrastructure/trigger/api/types）
source_zread:
supersedes:
superseded_by:
---

# 后端兼容逻辑与旧链路清理审计清单

## 审计范围补充（2026-12-18 符号级扫描）

首版清单只覆盖显式 `Deprecated` / `legacy` / “兼容”关键词。用户追问后，又补做了后端 Java 符号级扫描：

- 扫描范围：`Cute-agent-app`、`Cute-agent-case`、`Cute-agent-domain`、`Cute-agent-infrastructure`、`Cute-agent-trigger`、`Cute-agent-api`、`Cute-agent-types` 的 `src/main/java` 与 `src/test/java`，共 2278 个文本文件（其中 1511 个 main Java、767 个 test Java）。
- 解析结果：1867 个顶层/嵌套类型声明、8842 个方法声明、9 个 `@Deprecated` 标记。
- 原始扫描报告：`C:/Users/WWZ/ego/backend-audit-20261218/`，包含 `types-zero.txt`、`types-test-only.txt`、`methods-zero.txt`、`methods-test-only.txt`、`deprecated-all.txt` 及 JSON 明细。
- 结论：**关键词清单不是整个后端实现的穷尽审计**；符号级扫描补出了大量“零引用/仅测试引用”候选，但其中相当多是 Spring/Jackson/MyBatis 反射装配或私有 helper 的误报，不能直接按列表删除。

### 符号级扫描结果的使用边界

- `types-zero.txt` 共 207 项、`methods-zero.txt` 共 2477 项：只能作为候选池。配置类、Controller、Mapper、Spring `@Bean`、`@ConfigurationProperties`、Jackson/DTO、枚举、内部 record 常通过反射或框架按类型装配，源码层零引用不等于无用。
- `types-test-only.txt` 共 109 项、`methods-test-only.txt` 共 296 项：多数是被测试直接实例化的生产类或测试 seam，不代表可删；只有同时满足“无生产引用、无框架入口、无历史数据/外部协议语义”才进入删除清单。
- `@Deprecated` 精确扫描只得到 9 个符号，其中 `runMemoryOnlyFork`、`ensureMaterialized`、`rematerialize` 确认零引用；其余多数仍在内部或测试调用，需要按本文 A/B 分类处理。

## 结论摘要

本轮只读审计覆盖后端 7 个 Java 模块，按“是否有生产调用”“是否为外部协议/历史数据兼容”“删除影响面”分类。

- **建议直接删**：旧 API 已经没有任何调用方，或只服务测试替身；删除不改用户可见行为。
- **改调用后删**：兼容重载仍被内部或测试调用，但参数已经无效；先改调用点，再删签名。
- **谨慎评估**：标了 `Deprecated` / `legacy`，但仍挂在取消回退、配置开关或测试装配路径上；不能按名字盲删。
- **必须保留**：历史账本读取、外部 provider 协议差异、跨版本客户端协议、故障降级。它们不是“内部旧链路”，删了会导致历史数据不可读或线上兼容性退化。

## A. 建议直接删

| 编号 | 位置 | 候选 | 证据 | 建议 |
|---|---|---|---|---|
| A1 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMaterializer.java:137` | `ensureMaterialized(...)` | 全仓仅方法定义，无调用；方法体转调 `materializeForSandbox` | 删除方法 |
| A2 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMaterializer.java:144` | `rematerialize(...)` | 全仓仅方法定义，无调用；方法体转调 `materializeForSandbox` | 删除方法 |
| A3 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java:123` | `begin(requestId, sessionId)` | `@Deprecated`；全仓无两参调用，实际生产/测试均用三参或四参 | 删除重载 |
| A4 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmForkParity.java:55` | `LtmForkParity.of(...)` | `@Deprecated`；唯一调用点是 A5 | 与 A5 一起删除 |
| A5 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmAgentForkSupport.java:70` | `runMemoryOnlyFork(...)` | `@Deprecated`；无外部生产/测试调用；生产已走 `runParityFork` | 删除方法，并让其内部不再调用 A4 |
| A6 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/BrowserRelaySocketAdapter.java:13` | 旧包路径兼容类 | 仅测试 import 旧包；生产 import 新包 `infrastructure.browserrelay.adapter.*` | 把 6 个测试 import 改到新包后删除文件 |
| A7 | `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/memory/WorkingMemorySessionSearchTermBatchTestAccessor.java:17` | `legacyDiscover(...)` 反射重放 | 只被一个测试调用，用于重放旧的逐词查询路径；当前生产已使用批量 DAO | 删除该 helper；对应对照测试改为直接断言当前 `search(...)`，或删除该对照 |
| A8 | `Cute-agent-app/src/main/java/org/wwz/ai/config/ThreadPoolConfig.java:20` | `legacyThreadPoolExecutor` + `ThreadPoolConfigProperties` | 仅定义，无按名注入；`AgentExecutorConfiguration.threadPoolExecutor(...)` 已提供 bridge | 删除 `ThreadPoolConfig` 和配置属性类；保留 `AgentExecutorConfiguration` 的 bridge |
| A9 | `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelayTest.java:413` | `windowCloseFallsBackToWindowNameForLegacyExtension` | 测的是旧扩展窗口名回退；当前 bsk 主链路已独立登记窗口 | 先核对是否仍有老扩展输入；若产品确认无需兼容，删除回退与测试 |

## B. 改调用点后删

| 编号 | 位置 | 候选 | 当前调用 | 处理办法 |
|---|---|---|---|---|
| B1 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java:79` | 7 参 `handleStringStreamWithUsage(..., ReplayTiming)` | 内部旧重载和测试仍调用 | 把内部调用改成 9 参正式签名；测试传 `null, null`，再删旧重载 |
| B2 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/StreamResponseHandler.java:251` | 6 参 `handleToolCallStream(..., ReplayTiming)` | 内部旧重载仍调用 | 把内部调用改成 8 参正式签名，再删旧重载 |
| B3 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/TaskSummaryResult.java:21` | `@Deprecated files` | 生产不读不写，测试里 3 处断言为空 | 删字段，并删测试中的空值断言 |
| B4 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/TaskSummaryArtifactProtocol.java:44` | `parse(llmResponse, visibleBindings)` | `visibleBindings` 注释明确“仅为签名兼容保留”，测试使用 | 改用 `parse(llmResponse)`；删两参重载 |
| B5 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/TaskSummaryArtifactProtocol.java:65` | `resolveForDelivery(llmResponse, visibleBindings)` | 生产两处仍传 bindings，但实际内部转调 `parse(llmResponse)` | 生产改调 `parse(llmResponse)`；删该方法 |
| B6 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryFlushService.java:18` | 4 参 `flushBeforeCompact` 默认重载 | 测试调用；生产使用 6 参 `FlushResult` | 测试改调 6 参并断言 `written()`，删默认重载 |
| B7 | `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/ModelConfigCommand.java:27` | 旧 9 参构造器 | 测试与 mapper 使用；新字段默认 null | mapper 改调 canonical 构造器，测试同步后删旧构造器 |
| B8 | `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/api/ApiConfigCommand.java:27` | 旧 7 参构造器 | 测试与 mapper 使用 | mapper/测试改 canonical 构造器后删 |
| B9 | `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/mcp/McpConfigCommand.java:18` | 旧 7 参构造器 | 测试、当前服务内部、mapper 使用 | 全部改 canonical 构造器后删 |
| B10 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunStopApplicationService.java:65` | 两参构造入口 | 测试和一个 reliability 测试使用；生产用完整构造器 | 测试补齐依赖参数或 mock 后删 |
| B11 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BackgroundReviewServiceImpl.java:77` | 4 参 `configure(...)` | 注释“兼容旧签名”；需查具体测试/装配调用 | 改成 4 参 canonical 后删旧签名 |
| B12 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiLlmCompletionAdapter.java:31` | 四参数兼容构造器 | 注释“兼容历史单元测试/手工装配”；生产使用协议路由器构造器 | 测试/手工装配改新构造器后删 |
| B13 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PendingPlanApprovalRegistry.java:19` | 整个旧计划审批 registry | 仍被 `AgentToolCollectionFactory` 构造器字段和 `ActiveAgentRunRegistry.cancel()` 调用 | 先确认持久化 `IPlanApprovalRepository` 已完全承接取消语义；再删 bean、字段、测试 mock 与 parity 测试 |
| B14 | `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/AgentSessionQueryReqVO.java:42` | `@Deprecated deepThink` | 兼容旧客户端，映射为 collaborationMode | 若确认 API 已无旧客户端，删字段、getter/setter、映射分支；否则保留 |
| B15 | `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/GptQueryRequestVO.java:28` | `@Deprecated deepThink` | 同上 | 同 B14 |
| B16 | `Cute-agent-case/src/main/java/org/wwz/ai/application/auth/command/AuthLoginCommand.java:10` | `account` 备用登录名 | 兼容旧登录调用方；测试覆盖 | 确认前端/app 不再发送 `account` 后删 |
| B17 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/dispatch/IAgentDispatchService.java:25` | 接口 `throws Exception` | 注释“兼容现有执行树” | 需全链路改异常边界，成本高；只在大重构中做 |
| B18 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionEventBus.java:25` | 默认空实现 `subscribe(...)` | 注释“保持旧测试替身兼容”；生产 Hub 有真实实现 | 若所有测试替身补齐 subscribe，可删默认实现 |

## C. 谨慎评估，不建议立即删

| 编号 | 位置 | 内容 | 为什么不能盲删 |
|---|---|---|---|
| C1 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PlanSolvePrompt.java:121` | `stripLegacyOrchestration` | 老 prompt/session 仍可能含旧 marker；删掉会污染 system prompt |
| C2 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/AgentPrompt.java:284` | `stripLegacyCoordinatorReplyContract` / `stripLegacyUserFacingContract` | 同上，历史 prompt 兼容 |
| C3 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/Memory.java:22` | `LEGACY_REACT_CONTINUATION_PREFIX` | 历史 working_memory 行需要过滤 |
| C4 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionPrompt.java:25` | `LEGACY_CONTINUATION` | 历史压缩摘要需要识别 |
| C5 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/tooloutput/ToolOutputNames.java:14` | 旧 tool output 名 | 注释明确：旧 ledger 行仍需可读 |
| C6 | `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java:765` | `moreRounds` 缺失时按本轮结束 | 历史账本行兼容 |
| C7 | `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tooloutput/ToolOutputReaderImpl.java:51` | 缺 `toolInvocationId` 时按 request/toolCall 回退 | 历史数据兼容；生产当前仍有老行 |
| C8 | `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskFrameKind.java:25` | `CUTE_LEGACY` | 帧分类边界；BSK 端点目前忽略旧帧但仍需识别，避免错发给旧 relay |
| C9 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/browser/BrowserRelayApplicationService.java:220` | 老 relay 在线优先返回老状态 | 仍承载 tabUrl/tabTitle；删除会改变在线状态信息 |

## D. 必须保留的外部协议/故障降级兼容

这些地方虽然名字里有 `legacy` / `fallback` / `兼容`，但它们是外部系统差异或故障恢复能力，不属于“旧链路清理”：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureClassifier.java:33`：provider 文本/状态码兼容兜底。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmFailureInspector.java:72`：OpenAI-compatible provider 只用 400 文本报告超窗。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/websearch/provider/FirecrawlSearchProvider.java:21`：Firecrawl v2/v1 响应形状兼容。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/websearch/provider/GrokSearchProvider.java:25`：xAI 新旧接口兼容。
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/imagegeneration/ImageGenerationClient.java:456`：OpenAI images / responses / chat 三类响应形状兼容。
- `Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/ImageGenerationProperties.java:48`：旧配置键 `url` 作为 base_url 兜底。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationProtocol.java:18`：客户端协议版本兼容。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskHandshakeGateway.java:61`：bsk 握手协议兼容判定。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolArgumentNormalizer.java:23`：模型常把参数写成旧别名，属于工具调用鲁棒性。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolContractRegistry.java:31`：旧工具名预算上限，防止预算突变。

## E. 推荐执行顺序

1. **第一批低风险**：A1–A8。只删无调用或与主链路无耦合的旧 API/配置，跑定向测试和 `tsc`/文档检查。
2. **第二批签名收敛**：B1–B12。逐个改调用点后删除旧重载，注意不要一次跨太多模块。
3. **第三批协议确认**：B13–B18、C9。需要产品/接口边界确认，优先级低于前两批。
4. **不要执行**：D 类。除非外部协议或历史数据迁移策略明确变更。

## F. 验收口径

- 每删一个符号，先 `rg` 全仓确认引用数为 0 或只剩被同步修改的测试。
- Java 编译与定向测试必须通过；涉及 app/case/domain 的改动至少跑对应模块 `-am` 编译和关键测试类。
- 前端若未改不跑 E2E；若删的是 trigger VO 字段，需要跑接口/浏览器链路验证旧客户端不再依赖。
- 同步更新相关 `docs/reference/*`、`docs/architecture/*` 与模块 `CLAUDE.md`；历史 `docs/plans/archive/` 不改。
