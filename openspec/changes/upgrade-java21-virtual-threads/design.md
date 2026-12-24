## Context

Reactor-agent 是 Java 17、Spring Boot 3.4.3 的 Maven 多模块项目。根 POM 和部分子模块仍显式使用 Java 17 编译目标，但当前运行环境已经具备 Java 21。主 Agent 链路通过 `Reactor-agent-app` 装配 `dispatch`、`llm`、`task`、`tool` 四类执行器，领域层通过 `Executor` 消费它们；`BaseAgent` 会并行提交工具任务，并在批次结束前等待结果。

这些任务大量等待 LLM、MCP、远端 HTTP、文件或 JDBC。现有 `ThreadPoolTaskExecutor` 的固定上限和队列可以保护下游，但平台线程会在等待期间长期占用。与此同时，开发配置允许最多 30 个子 Agent，任务和工具池最大线程数为 50，主 Hikari 连接池最大连接数为 25，因此虚拟线程不能被当成无限容量的线程池。

## Goals / Non-Goals

**Goals:**

- 统一 Maven 编译、测试和部署运行时到 Java 21。
- 增加默认关闭、可回滚的虚拟线程执行器。
- 为每类 Agent 工作设置明确的最大并发和拒绝语义。
- 优先迁移阻塞 I/O 型 `llm`、`dispatch`、`tool`、`task` 工作，保留 CPU 密集型工作使用平台线程。
- 保持现有 Agent 拒绝、超时、取消、SSE 流式输出和上下文传递语义。
- 用 JFR、执行器、Hikari 和 HTTP 指标验证吞吐收益及下游安全边界。

**Non-Goals:**

- 不在本变更中升级 Spring Boot、Spring AI、MyBatis 或 OkHttp 的主版本。
- 不改前端协议、数据库 schema 或 Python `reactor-tool` 的并发模型。
- 不把所有线程池、heartbeat scheduler 或 CPU 密集型任务统一替换成虚拟线程。
- 不承诺固定的吞吐提升百分比；最终容量取决于模型供应商、数据库和 HTTP 下游限制。

## Decisions

### 1. 使用 Java 21 `--release`，不通过语法兼容模式升级

根 POM 和显式配置 Java 编译插件的子模块统一使用 `release=21`，并更新编译插件到支持 Java 21 的版本。部署镜像、CI、IDE 和启动脚本也统一使用 JDK/JRE 21。

选择 `--release` 是为了让编译期 API 与目标运行时一致，避免只修改 `source/target` 后误用更高版本 JDK API。保持当前 Spring Boot 3.4.3 和 Spring AI 1.1.4，降低一次升级中的变量数量。

### 2. 使用显式的 Agent 虚拟线程执行器，不依赖全局开关完成迁移

新增由 app 装配的虚拟线程执行器工厂，领域层只依赖 `java.util.concurrent.Executor`。执行器使用 Java 21 `Thread.ofVirtual()` 和 `newThreadPerTaskExecutor()` 创建任务线程；通过 `Semaphore` 或等价的并发许可控制真实执行中的任务数，许可耗尽时抛出 `RejectedExecutionException`。

现有 `AgentExecutorSupport` 已经把执行器拒绝统一转换成 Agent 忙异常，因此可以复用现有入口错误语义。`queueCapacity` 不再被虚拟线程模式解释为可无限排队；虚拟线程模式使用明确的 `maxConcurrency` 和拒绝策略。

Spring Boot 的 `spring.threads.virtual.enabled` 可以作为后续自动配置线程的独立开关，但不能替代显式 Agent 执行器配置。若启用 Boot 的虚拟线程自动配置，必须同时保留 `spring.main.keep-alive=true`，避免仅有 daemon 虚拟线程时应用意外退出。

### 3. 分阶段迁移执行器

第一阶段只迁移 `llm` 和 `dispatch`，因为它们主要等待远端模型或 Agent 执行，并且已经通过 `Executor` 注入。第二阶段迁移 I/O 型 `tool` 和 `task`，先确认具体工具的阻塞类型、取消行为和下游限额。PDF/OCR、压缩、复杂解析等 CPU 密集型任务继续使用有界平台线程池。

heartbeat scheduler 保持现有平台线程调度器。`maxConcurrentSubAgents`、模型供应商并发、每个下游 HTTP host 的并发和 Hikari 连接池容量继续作为独立限制，不能因为虚拟线程可创建大量任务而自动放大。

### 4. 将内部执行器契约收敛到 `Executor`

Agent 主路径和测试夹具使用 `Executor`，不再让业务代码依赖 `ThreadPoolTaskExecutor` 或 `ThreadPoolExecutor` 的具体类型。现有 legacy bridge 在确认没有生产代码依赖具体线程池 API 后进行适配或隔离；平台线程 fallback 保留原有队列和拒绝策略，确保虚拟线程开关关闭时行为不变。

### 5. 上下文显式传递，避免依赖虚拟线程继承普通 `ThreadLocal`

请求 ID、visitor ID、MDC、LLM 观测快照和 Agent 运行上下文通过任务包装器或现有 `AgentContext` 显式传入。普通 `ThreadLocal` 不作为跨执行器边界的可靠传输机制；每个任务完成后必须清理任务级上下文。

### 6. 以资源边界而不是线程数量调参

执行器指标至少区分执行器名称、是否虚拟线程、运行中任务、拒绝数、等待许可时间和任务耗时。Hikari 需要观察 active、idle、pending 和 timeout；HTTP 客户端需要观察 running、queued、per-host 并发、连接复用和下游错误。远端 HTTP 客户端应优先复用共享连接池，避免虚拟线程扩容后出现连接创建风暴。

## Risks / Trade-offs

- [下游被虚拟线程放大并发压垮] → 所有虚拟线程执行器必须有并发许可；模型、HTTP host、数据库分别设置容量边界，并监控 429、连接超时和 Hikari pending。
- [虚拟线程被 synchronized、native 或 CPU 长任务钉住] → 使用 JFR 的 `jdk.VirtualThreadPinned` 检查；CPU 密集型路径继续使用平台线程池，必要时拆分长临界区。
- [ThreadLocal/MDC/visitor 上下文丢失] → 增加跨 `dispatch`、`llm`、`tool` 边界的上下文测试，并优先从显式 AgentContext 读取业务身份。
- [具体线程池类型被 legacy 代码依赖] → 先全仓扫描生产引用，改为 `Executor` 注入；保留平台 fallback 和兼容适配，完成迁移后再删除无引用 bridge。
- [任务取消无法停止阻塞调用] → 保留现有 FutureTask 取消链，补充 HTTP、JDBC、SSE 和工具超时测试；每个远端调用必须有连接、读取和总调用超时。
- [全局 Spring 虚拟线程开关改变非 Agent 任务行为] → Agent 执行器先使用独立开关，Boot 全局开关默认关闭，经过基线验证后再按部署环境单独启用。

## Migration Plan

1. 更新 Maven、CI、镜像和本地启动环境到 Java 21，只验证编译和回归测试。
2. 添加虚拟线程执行器、配置模型、生命周期关闭和指标，但默认关闭；验证 fallback 行为与当前线程池一致。
3. 在开发环境开启 `llm` 和 `dispatch` 虚拟线程，保持原有或更保守的并发上限，完成 SSE、取消、超时和上下文回归。
4. 按工具分类迁移 I/O 型 `tool`、`task`，CPU 型任务保留平台线程池；验证嵌套子 Agent 不发生资源饥饿。
5. 使用固定负载进行 Java 17/21、平台线程/虚拟线程对照压测，结合 JFR、Hikari 和 HTTP 指标调参。
6. 采用配置开关灰度发布。出现下游限流、延迟回退、上下文丢失或线程 pinned 异常时，关闭虚拟线程开关即可回退到平台线程；Java 21 运行时回退到 17 只作为兼容性故障的最后手段。

## Open Questions

- 生产环境每个 LLM provider/model 的并发上限和限流策略是什么？
- 当前工具中哪些路径属于 CPU 密集型，是否需要单独的 CPU executor 配置？
- 现有指标系统是否已经采集 Hikari 和 HTTP 客户端指标，还是需要补充 Micrometer 绑定？
- 压测使用哪套固定请求集，以及 SSE 长连接、工具批次和 JDBC 问数的权重如何定义？
- 是否在本变更内启用 Spring Boot 全局 `spring.threads.virtual.enabled`，还是仅启用 Agent 自定义执行器？
