---
title: Agent 执行器容量、拒绝与可观测性契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: bounded virtual thread executor + agent executor metrics
source_zread:
supersedes:
superseded_by:
---

# Agent 执行器容量、拒绝与可观测性契约

## 它解决什么问题

虚拟线程降低阻塞等待成本，但不能无限放大模型、HTTP 和数据库并发。`BoundedVirtualThreadExecutor` 用 semaphore 做显式 in-flight 上限，满载立即拒绝；`AgentExecutorMetrics` 把这些状态和历史计数暴露为 Actuator 指标。

## 适用范围

- dispatch / llm / task / tool 四类命名执行器。
- 有界虚拟线程执行器的许可、取消、关闭与指标。
- 平台线程回滚执行器的拒绝计数与队列指标。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/executor/BoundedVirtualThreadExecutor.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/executor/AgentExecutorMetrics.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/BoundedVirtualThreadExecutorTest.java`

## 有界准入

构造器要求 name 和 threadNamePrefix 非空、`maxConcurrency > 0`。底层是 `Executors.newThreadPerTaskExecutor(Thread.ofVirtual()...)`，但每个请求在提交前必须先 `permits.tryAcquire()`。

- 许可耗尽或已 shutdown：立即 `RejectedExecutionException`，不排队等待；拒绝计数加一并写 warn 日志。
- 许可在任务真正执行前占用，因此“已提交但尚未启动”的任务也计入 in-flight。
- `delegate.execute` 再抛拒绝时，任务走 `cancelBeforeStart()` 释放许可。

启动日志 `Agent executor started` 记录 name、mode、capacity 和 rejection 策略。

## 任务生命周期

每个任务是 `TrackedTask`，用 `started` / `released` 两个 AtomicBoolean 保证并发下只有一个终态路径。

- 启动前取消：从 pending 集合移除，cancelledTasks +1，幂等释放许可。
- 启动后执行：runningTasks +1，尊重线程中断标记；不强行终止用户命令，避免破坏 HTTP / 模型调用自身清理协议。
- 正常完成 / Future 已取消 / 异常：分别计入 completedTasks 或 cancelledTasks；异常包装成 RuntimeException 继续向上抛出。
- finally 总是 runningTasks -1、累计 taskDurationNanos，并释放许可。

`shutdownNow` 会主动取消尚未启动的 pending 任务并释放许可，再合并 delegate 返回的未启动任务；`releasePermit` 的幂等保护避免容量被错误放大。

## 指标口径

`AgentExecutorMetrics` 为 dispatch、llm、task、tool 四类执行器注册标签 `executor=<name>` 与 `mode=virtual|platform`：

- `agent.executor.capacity`：虚拟执行器 capacity，平台执行器 maximumPoolSize。
- `agent.executor.running`：虚拟运行任务数，平台 activeCount。
- `agent.executor.rejections`：虚拟累计拒绝；平台从 `CountingRejectedExecutionHandler` 读取。
- `agent.executor.permit.wait`：虚拟许可准入累计纳秒，平台为 0。
- `agent.executor.task.duration`：虚拟任务累计纳秒，平台为 0。
- `agent.executor.cancellations`：虚拟累计取消，平台为 0。
- `agent.executor.queue`：仅平台 ThreadPoolTaskExecutor 注册队列长度。

## 关键不变量

- 虚拟线程不能绕过 semaphore 限额。
- 满载必须立即拒绝，不能无限排队。
- 许可在异常 / 取消 / 超时 / shutdownNow 下必须释放且只释放一次。
- shutdownNow 后监控计数与容量状态保持一致。
- 平台回滚路径仍有拒绝与队列指标。

## 修改检查清单

- 是否改变 semaphore / 拒绝策略？
- 是否改变任务取消与许可释放的幂等路径？
- 是否改变四类执行器名称或标签？
- 是否新增指标？是否同步压测手册？
- 是否同步 `BoundedVirtualThreadExecutorTest`？

## 相关文档

- `docs/dev-ops/java21-virtual-threads.md`
- `docs/dev-ops/http-client-capacity-and-metrics-contract.md`
- `docs/reference/configuration-catalog.md`
