---
title: 文档所有权表
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
scope: docs
source_zread:
supersedes:
superseded_by:
---

# 文档所有权表

本表定义文档系统的责任边界。owner 负责复审、纠偏和决定是否归档；没有 owner 的文档不能进入 active。

| 区域 | owner | 复审节奏 | 负责内容 |
|---|---|---|---|
| `docs/DOCUMENTATION.md`、`docs/README.md`、`docs/ownership.md`、`docs/AGENT-DOC-ENTRY.md`、`docs/DOCS-VERSION.md` | wwz | 每月或集中同步后 | 文档规范、入口、所有权、Agent 同步规则、全局文档基线 |
| `docs/product/` | wwz | 每月 | 产品定位、设计系统、能力地图 |
| `docs/architecture/` | wwz | 每月或架构变更后 | 模块边界、主链路、数据模型、漂移登记 |
| `docs/guides/` | wwz | 每月 | 教程、操作指南、runbook |
| `docs/reference/` | wwz | 每月 | 测试、字段、协议、工具参考 |
| `docs/decisions.md`、`docs/rfcs/` | wwz | 决策变更时 | 轻量决策与 RFC |
| `docs/zread-ingestion-map.md` | wwz | 每次重跑 zread 后 | 初稿处理记录 |
| `docs/plans/active/` | 各计划 owner | 每周 | 进行中计划；完成后归档 |

变更流程：

1. 修改文档时同步更新 `last_reviewed`。
2. 架构、参考、决策、runbook 类文档同步更新或复核 `verified_commit`。
2a. 只有集中同步任务由执行同步的 Agent 完成完整检查和自查后，才能提升 `docs/DOCS-VERSION.md` 的 `docs_code_baseline`。
3. 文档被替代时写 `superseded_by`，不要直接删除。
4. 发现过期图表或旧快照，登记到 `docs/architecture/known-drift.md`。
