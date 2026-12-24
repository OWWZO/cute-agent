## Why

Reactor-agent 的构建配置仍以 Java 17 为目标，而当前 Agent 主链路包含大量 LLM、MCP、HTTP、文件和 JDBC 阻塞等待。升级到 Java 21 并在受控范围内使用虚拟线程，可以提高 I/O 等待期间的线程利用率和可承载并发，同时保留对数据库、模型供应商和其他下游系统的并发保护。

## What Changes

- 将 Maven 多模块项目、测试环境和部署运行时统一升级到 Java 21。
- 增加可关闭的虚拟线程执行器能力，支持按执行器设置最大并发和拒绝语义。
- 分阶段将 `llm`、`dispatch` 以及 I/O 型 `tool`、`task` 工作切换到虚拟线程。
- 保留 CPU 密集型任务和 heartbeat 调度使用平台线程池。
- 将 Agent 执行器依赖收敛到 `Executor` 抽象，适配现有 `ThreadPoolTaskExecutor` 和 legacy bridge 的内部消费者。**BREAKING**
- 增加虚拟线程启用状态、执行器并发、拒绝、数据库连接等待和远端 HTTP 连接等运行时观测。
- 建立 Java 21 升级前后可重复的吞吐、延迟、资源和下游限流验收基线。

## Capabilities

### New Capabilities

- `java21-build-runtime`: 统一 Java 21 编译、测试、部署和启动约束。
- `virtual-thread-executors`: 提供默认关闭、带并发边界的虚拟线程执行器，并定义不同 Agent 工作类型的迁移规则。
- `throughput-observability`: 提供虚拟线程、执行器、Hikari、HTTP 连接和 JFR 压测验收所需的观测与验证标准。

### Modified Capabilities

无。现有 `openspec/specs/` 当前没有能力规格，本变更不修改已有规格要求。

## Impact

- Maven 根配置及各 Java 模块的编译插件配置。
- `Reactor-agent-app` 的执行器装配、Spring Boot 配置和部署脚本/镜像。
- `Reactor-agent-types` 的执行器配置模型，以及 `domain`、`case`、`trigger` 中的执行器注入和异步提交测试。
- LLM、Agent dispatch、工具批处理、子 Agent 并发控制和 CPU 型任务执行路径。
- 基于 MySQL/Hikari、OkHttp/Apache HTTP、SSE 和外部 `reactor-tool` 的运行时容量验证。
- 不新增数据库表，不改变前端协议，不改变 `reactor-tool` 的 Python 执行模型。
