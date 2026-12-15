---
title: 文档同步版本
type: reference
status: active
owner: wwz
created: 2026-11-30
last_reviewed: 2026-12-14
verified_commit: 86e17304
scope: global documentation baseline
source_zread:
supersedes:
superseded_by:
---

# 文档同步版本

> 本文记录整套文档体系已经完整吸收到的代码基线。
> 它不是单篇文档的 `verified_commit` 替代品；每篇稳定文档仍保留自己的证据版本。

## 当前版本

| 字段 | 值 | 含义 |
|---|---|---|
| `docs_code_baseline` | `86e17304` | 文档内容已经完整核对并吸收到的代码 commit |
| `docs_last_sync_commit` | `95d3b1d5` | 最近一次文档体系/Agent 入口同步提交 |
| `docs_last_audited_at` | `2026-11-30` | 最近一次完整文档核对日期 |
| `audit_conclusion` | 没有新的高价值代码簇需要沉淀 | 最近一次文档完整自查结论 |

## 单篇文档版本一致性

| 检查项 | 当前结果 |
|---|---|
| 扫描口径 | `docs/product/`、`docs/architecture/`、`docs/guides/`、`docs/reference/`、`docs/rfcs/` 下排除 `_templates/`、`archive/`、`README.md`、`index.md` 的稳定 Markdown，加 `docs/decisions.md` |
| `docs_code_baseline` | `86e17304` |
| 稳定文档总数 | 215 |
| 与全局基线一致的稳定文档 | 213 |
| 使用其他显式 `verified_commit` 的稳定文档 | 2 |
| 落后于全局基线的稳定文档 | 0 |

当前两篇使用其他显式版本的稳定文档是历史证据卡，不代表整体文档落后；如果后续出现 `verified_commit` 早于 `docs_code_baseline` 的稳定文档，必须在集中同步任务中逐篇补齐，或登记到 `docs/architecture/known-drift.md` 说明理由。

稳定文档版本由 `scripts/check-docs-extended.ps1` 检查；`DOCS-VERSION.md` 负责解释这些版本号和全局基线的关系。

## 基线如何变化

普通任务不得直接提升 `docs_code_baseline`。

只允许在“集中文档同步任务”中提升该值，并且必须同时满足：

1. 明确目标代码 commit，通常是当前 HEAD。
2. 该 commit 与旧基线之间的代码变化已逐项判断文档影响面。
3. `scripts/check-docs.ps1` 通过：`failures: 0`、破链 `0`、代码锚点错误 `0`。
4. 执行集中同步任务的 Agent 完成覆盖自查，并明确确认“没有新的高价值代码簇需要沉淀”。
5. 自查发现的冲突和缺口都已修复，或明确登记到 `docs/architecture/known-drift.md`。

如果只同步了部分文档，只允许更新对应文档的 `verified_commit`，不得提升本文件的 `docs_code_baseline`。

## 漏同步后的补文档流程

1. 读取本文的 `docs_code_baseline`。
2. 查看从该 commit 到目标 HEAD 的变化：

```powershell
git log --oneline <旧基线>..<目标HEAD>
git diff --stat <旧基线>..<目标HEAD>
```

3. 按代码变化判断哪些功能、工具、接口、配置、事件、测试需要沉淀。
4. 更新文档、索引和 `verified_commit`。
5. 跑 `scripts/check-docs.ps1`。
6. 由本次同步文档的 Agent 自行核对到“没有新的高价值代码簇需要沉淀”。
7. 只有在全部通过后，才更新本文的 `docs_code_baseline`、`docs_last_sync_commit`、`docs_last_audited_at` 和 `audit_conclusion`。

## 相关文档

- `docs/AGENT-DOC-ENTRY.md`
- `docs/README.md`
- `docs/DOCUMENTATION.md`
- `docs/ownership.md`
