# Java 21 虚拟线程验收手册

## 运行开关

当前 `autobots.execution.virtual-threads-enabled` 默认开启，`dispatch` / `llm` / `task` / `tool` 也默认使用虚拟线程，见 `Cute-agent-app/src/main/resources/application.yml`。压测时以当前默认配置作为候选，并保持每个执行器的 `max-concurrency` 不高于平台线程回滚配置：

```yaml
autobots:
  execution:
    virtual-threads-enabled: true
    dispatch:
      virtual-threads-enabled: true
      max-concurrency: 32
    llm:
      virtual-threads-enabled: true
      max-concurrency: 32
    task:
      virtual-threads-enabled: true
      max-concurrency: 16
    tool:
      virtual-threads-enabled: true
      max-concurrency: 16
```

关闭 `autobots.execution.virtual-threads-enabled` 后，新请求会回到平台线程执行器，不需要回滚代码。

### 默认 profile 与 prod 的容量差异

上面这段是 `application.yml` 的默认值：`dispatch=32`、`llm=32`、`task=16`、`tool=16`。
`application-prod.yml` 使用的是另一套容量：`dispatch=32`、`llm=64`、`task=32`、`tool=128`。
压测对照必须先记录使用的 profile，再记录四个执行器的实际容量；
不能只看“虚拟线程已开启”就默认所有环境容量一致，否则吞吐和排队指标会失去可比性。

## 观测入口

启用 Actuator 后可从 `/actuator/metrics` 和 `/actuator/prometheus` 读取：

- `agent.executor.*`：执行器模式、容量、运行数、队列、拒绝、许可准入耗时、任务耗时和取消数。
- `cute.http.*`：OkHttp 运行/排队调用、全局与单主机上限、连接池总数/空闲数、耗时、连接失败、超时和 429。
- `hikaricp.connections.*`：Hikari active、idle、pending、timeout 等连接池状态。

启动日志中的 `Agent executor started` 记录每个执行器的模式、容量、队列容量和拒绝策略。HTTP 的连接池与 Dispatcher 由 `autobots.http.*` 控制，不能因为虚拟线程开启而自动放大。

## JFR 采集

先完成预热，再采集同一段稳定窗口。采集时至少保留以下事件：

```powershell
jcmd <pid> JFR.start name=agent-vt settings=profile duration=10m filename=agent-vt.jfr
```

在 JFR 中检查 `jdk.VirtualThreadPinned`、`jdk.JavaMonitorWait`、`jdk.ThreadPark`、`jdk.SocketRead`、`jdk.SocketWrite` 和文件阻塞事件。出现 pinned、CPU 长任务或同步锁等待时，先定位调用栈，不得直接提高执行器上限。

## 固定负载对照

基线和候选必须使用同一版本、同一请求集、同一下游限额、同一预热时长和同一稳定窗口。请求集至少包含：

| 场景 | 内容 |
| --- | --- |
| SSE | 长响应流式对话，包含客户端主动断开样本 |
| LLM | 非流式调用、工具函数调用和一次重试 |
| 工具批次 | 并行 MCP/HTTP 工具，包含超时和取消 |
| 子 Agent | 受 `maxConcurrentSubAgents` 约束的嵌套派发 |
| JDBC | 受 Hikari 最大连接数约束的问数请求 |

建议固定为预热 2 分钟、稳定 10 分钟，并记录吞吐、p50/p95/p99、错误、拒绝、CPU、堆/GC、平台/虚拟线程数、Hikari active/idle/pending/timeout、HTTP 复用和供应商限流结果。只有在功能上下文、延迟/错误、资源和下游容量都没有超出团队约定阈值时，才接受候选配置。

## 回滚与证据

每次候选运行保存以下内容：启动配置、请求集版本、压测工具参数、应用日志、Actuator 指标导出和 JFR 文件。发现上下文丢失、取消泄漏、p95/p99 回退、Hikari 等待增长、HTTP 连接失败或供应商 429 增长时，立即关闭总开关，并保留失败证据用于调参。
