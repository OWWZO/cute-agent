---
title: 孤儿运行对账与启动恢复
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-12
verified_commit: 86e17304
scope: ledger reconciliation + startup recovery
source_zread:
supersedes:
superseded_by:
---

# 孤儿运行对账与启动恢复

## 它解决什么问题

本文说明进程被 kill、OOM 或滚动发布后，残留的 RUNNING run、running tool invocation 和 background task 如何被收敛到终态。

## 当前系统怎么做

启动对账由 `BackgroundRunReconciler` 承担，仓储接口是 `ExecutionLedgerReconcileRepository`，配置入口是 `BackgroundRunReconcileConfiguration`。配置项 `autobots.autoagent.background.reconcile-on-start` 在单实例部署下默认 true：重启后必须把上一进程留下的 RUNNING 收敛掉，否则前端会永远显示“正在推进任务”，停止按钮也找不到内存里的执行体。

对账只扫描 `started_at` 早于“启动时刻 - grace window”的行，并按 batch size 分批处理。多实例/滚动发布必须覆盖为 false，否则新实例会把老实例正在跑的任务判成孤儿。

`POST /api/agent/run/stop` 另有一条独立兜底：内存 `ActiveAgentRunRegistry` 找不到 requestId 时，仍会按账本查询该 run；若账本仍是 RUNNING，就写入 `USER_STOP` 终态并刷新投影。这样即使启动对账被关闭或尚未跑完，用户点击停止也能收口。

## 模块边界

- `domain/.../ledger/reconcile/`：领域规则。
- `infrastructure/.../adapter/repository/ExecutionLedgerReconcileRepository.java`：数据库访问。
- `app/.../BackgroundRunReconcileConfiguration.java`：启动配置与开关。

## 主调用链

1. 应用启动。
2. 读取 reconcile 开关、宽限窗、batch size。
3. 扫描过期的 RUNNING run / tool invocation / background task。
4. 按规则标记为终态或失败。
5. 前端和回放通过 ledger 看到一致状态。

## 关键不变量

- 单实例默认开启；多实例必须显式关闭，避免误杀其他实例的活 run。
- 只处理超过 grace window 的孤儿。
- 批处理必须幂等。
- 对账不能把当前进程刚创建的 run 当作孤儿。
- 对账结果必须能被 replay 和 timeline 一致读取。
- stop 必须对“内存无执行体、账本仍 RUNNING”的孤儿做幂等补偿。

## 已知偏差

- 多实例部署仍依赖人工把 `reconcile-on-start` 覆盖为 false；单实例默认值不适用于滚动发布。

## 相关决策

- 对账是恢复兜底，不是正常状态机的一部分。
- 默认关闭优先避免误杀。
- 仓储层按批扫描，避免启动期大事务。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/reconcile/BackgroundRunReconciler.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerReconcileRepository.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/BackgroundRunReconcileConfiguration.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/reconcile/BackgroundRunReconcilerTest.java`
- 修改检查清单：
  - 是否改变默认开关？
  - 是否扩大扫描时间窗？
  - 是否保证幂等？
  - 是否影响 replay / timeline 状态？
