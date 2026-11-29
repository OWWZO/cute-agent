---
title: 教程：完成第一次最小改动
type: tutorial
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: ui + trigger + case + domain
source_zread:
supersedes:
superseded_by:
---

# 教程：完成第一次最小改动

## 这篇教程会完成什么

在不改变业务行为的前提下，完成一次“改代码 → 跑最小测试 → 更新文档影响”的闭环。

## 开始前需要什么

- 已完成 `docs/guides/tutorials/quick-start.md`。
- 本地服务可以启动。
- 已确认当前工作区有用户改动，不能 reset、checkout 或覆盖。

## 一步一步操作

1. 从 `docs/product/capability-map.md` 选一个小能力。
2. 通过 `docs/architecture/module-map.md` 找到对应模块。
3. 在对应模块做一处局部改动。
4. 按 `docs/reference/testing-contract.md` 找到保护测试。
5. 运行最小测试，确认行为未破坏。
6. 按 `docs/DOCUMENTATION.md` 的“文档影响”规则判断是否需要更新文档。
7. 如果只是验证流程，回退这次局部改动，保留测试结论。

## 预期结果

- 你知道一个用户能力对应哪些模块。
- 你能找到保护测试。
- 你知道什么时候需要更新能力地图、架构文档或 known-drift。

## 如果失败了先看哪里

- 模块边界：`docs/architecture/module-map.md`
- 测试保护：`docs/reference/testing-contract.md`
- 文档规则：`docs/DOCUMENTATION.md`

## 下一步读什么

- `docs/guides/how-to/run-a-single-test.md`
- `docs/architecture/request-flow.md`
