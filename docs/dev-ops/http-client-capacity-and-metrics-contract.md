---
title: 共享 OkHttp 客户端容量与指标契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: infrastructure shared OkHttp dispatcher + connection pool + metrics
source_zread:
supersedes:
superseded_by:
---

# 共享 OkHttp 客户端容量与指标契约

## 它解决什么问题

虚拟线程扩容时，如果每个请求都新建 OkHttp 资源，很容易把下游连接数打爆。本文说明基础设施如何共享 Dispatcher 和连接池、默认值是什么，以及当前真实指标前缀。

## 适用范围

- `CuteHttpClientConfiguration` 的共享 Bean。
- `CuteHttpClientMetrics` 的容量 Gauge。
- `CuteHttpObservationEventListener` 的调用观测。
- `autobots.http.*` 配置与 Actuator 指标。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/config/CuteHttpClientConfiguration.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/config/CuteHttpObservationEventListener.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/config/CuteHttpClientMetrics.java`
  - `Cute-agent-app/src/main/resources/application.yml`
- 保护测试：
  - 无独立测试；验收入口是 Actuator 指标导出与虚拟线程压测手册。
- 已知漂移：
  - `docs/dev-ops/java21-virtual-threads.md` 旧写 `reactor.http.*`，当前代码发出的是 `cute.http.*`。

## 共享资源

`CuteHttpClientConfiguration` 声明三个共享 Bean：

- `ConnectionPool`：destroyMethod=`evictAll`。
- `Dispatcher`：destroyMethod 由 lifecycle Bean 统一 close。
- `OkHttpClient`：复用同一个连接池和 Dispatcher。

各适配器可以基于共享客户端克隆出带独立超时的轻量配置，但不能替换连接池或 Dispatcher。

默认容量：

- `autobots.http.max-idle-connections=32`
- `autobots.http.keep-alive-minutes=5`
- `autobots.http.max-requests=128`
- `autobots.http.max-requests-per-host=32`

所有值在装配时至少为 1，避免误配成 0 导致请求无法调度。

## 指标

当前 Gauge 前缀是 `cute.http.*`，tag 为 `client=cute-http`：

| 指标 | 含义 |
|---|---|
| `cute.http.calls.running` | 当前运行中的同步 / 异步调用数 |
| `cute.http.calls.queued` | 等待 Dispatcher 调度的调用数 |
| `cute.http.calls.max` | 全局最大运行调用数 |
| `cute.http.calls.max_per_host` | 单主机最大运行调用数 |
| `cute.http.connections.total` | 连接池总连接数 |
| `cute.http.connections.idle` | 连接池空闲连接数 |

`CuteHttpObservationEventListener` 记录失败、超时、429 等调用结果指标。确切后缀以当前代码为准；排查时从 `/actuator/metrics` 中按 `cute.http` 前缀枚举。

## 生命周期

- 应用关闭时连接池 `evictAll`，Dispatcher 通过 lifecycle Bean 关闭。
- MeterRegistry 不可用时仍创建 OkHttpClient，只是不装配 EventListener 和 Gauge。
- 虚拟线程开关不能自动放大 `autobots.http.*`；容量变化必须显式配置。

## 关键不变量

- 连接池和 Dispatcher 全局共享。
- 容量配置至少为 1。
- 指标前缀是 `cute.http.*`，不是 `reactor.http.*`。
- 没有 MeterRegistry 时工具链仍可用。
- 关闭时释放连接池和 Dispatcher。
- 虚拟线程只改执行器模型，不改 HTTP 下游容量。

## 修改检查清单

- 是否改变共享 Bean 的所有权？
- 是否改变默认容量或最小值？
- 是否改变指标前缀或 tag？
- 是否让虚拟线程自动放大 HTTP 容量？
- 是否同步虚拟线程验收手册中的指标名？

## 相关文档

- `docs/dev-ops/java21-virtual-threads.md`
- `docs/dev-ops/observability.md`
- `docs/reference/configuration-catalog.md`
