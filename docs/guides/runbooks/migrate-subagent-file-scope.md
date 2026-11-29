---
title: 子会话产物迁移到主会话
type: runbook
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: one-off migration + subagent artifact scope
source_zread:
supersedes:
superseded_by:
---

# 子会话产物迁移到主会话

## 它解决什么问题

本文记录一次性把子会话文件产物迁移到主会话文件作用域的运行方法和风险边界。

## 适用范围

- 历史数据修复。
- 子 Agent artifact root session scope 修正。
- dry-run、备份、冲突处理。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/scripts/migrate_subagent_file_scope.py`
- 保护测试：
  - `cute-tool/tests/test_migrate_subagent_file_scope.py`

## 执行前检查

- 默认使用 dry-run，必须先看计划输出。
- 确认备份目录可写。
- 确认目标主会话存在。
- 不要在业务低峰以外执行真实写入。

## 步骤

1. 运行 dry-run，生成迁移计划。
2. 检查受影响子会话和目标主会话。
3. 运行备份。
4. 执行真实迁移。
5. 复跑脚本验证幂等。
6. 抽查文件卡和 artifact 归属。

## 不变量

- 内容不同的同名文件不能直接覆盖。
- 冲突必须显式记录并人工处理。
- 迁移必须幂等。
- 备份失败时不能继续写。
- 脚本只修文件作用域，不改业务账本事实。

## 回滚

- 使用执行前备份恢复文件。
- 恢复后重跑 dry-run 确认没有残留迁移项。

## 修改检查清单

- 是否改变 dry-run / apply 语义？
- 是否改变冲突判定？
- 是否影响备份路径？
- 是否同步脚本测试？
