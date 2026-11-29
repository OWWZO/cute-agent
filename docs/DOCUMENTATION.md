# 文档整理规范

> 适用范围：`docs/`、`specs/`、`openspec/`、`plans/` 以及各模块下的说明文档。
> 版本控制约定：`.gitignore` 仍忽略 `/docs/`，已跟踪文档继续保留在 Git 中；新增或重新纳入的文档必须使用 `git add -f` 显式加入，不能声称所有 `docs/` 文件都已自动纳入。
> 最后更新：2026-11-29

## 1. 分层职责

| 目录 | 放什么 | 不放什么 |
|---|---|---|
| `docs/product/` | 产品定位、设计系统、UI 原则 | 一次性开发计划 |
| `docs/product/capability-map.md` | 用户可见能力、代码入口、验证方式 | 单个类的百科式说明 |
| `docs/architecture/` | 当前架构、运行时链路、协议契约 | 历史方案、未验证推测 |
| `docs/architecture/known-drift.md` | 已知过期图表、旧快照、技术债 | 可以立即修复的代码问题 |
| `docs/guides/` | 上手、开发、部署、排障步骤 | 长篇设计讨论 |
| `docs/guides/tutorials/` | 教程：带读者从零完成一条完整路径 | 设计背景与取舍 |
| `docs/guides/how-to/` | 操作指南：完成一个具体任务 | 大段原理解释 |
| `docs/guides/runbooks/` | 排障手册：按症状排查和恢复 | 功能介绍 |
| `docs/reference/` | API、Schema、工具契约、字段说明 | 过程记录 |
| `docs/rfcs/` | 跨模块设计决策与取舍 | 已完成计划的流水账 |
| `docs/decisions.md` | 轻量决策索引 | 长篇方案正文 |
| `docs/plans/active/` | 还在执行的一次性计划 | 已完成计划 |
| `docs/plans/archive/` | 已完成、已废弃、被替代的计划 | 仍在推进的主计划 |
| `docs/dev-ops/` | 部署模板、运维说明 | 生成出来的 payload |
| `specs/` | 已经落地的特性契约（Spec Kit） | 未完成变更提案 |
| `openspec/changes/` | 未完成变更提案（OpenSpec） | 已落地契约正文 |
| `openspec/changes/archive/` | 已完成变更提案 | 进行中的变更 |

`specs/` 与 `openspec/` 不合并：前者是特性契约，后者是变更流程。

## 2. 命名

- 稳定文档用名词短语，小写 kebab-case，例如 `timeline-render-contract.md`。
- 文档标题、章节标题和正文使用中文；代码名、协议名、工具名和 frontmatter 字段保留原文。
- 一次性计划用日期前缀，例如 `2026-11-22-tool-observation-budget.md`。
- 不再新增全大写 `*_PLAN.md` 到仓库根目录。
- 特性目录继续使用三位编号：`specs/030-example-feature/`；编号只增不改，不复用。
- 教程、指南、参考、解释、排障、决策文档使用 kebab-case，不在文件名里写日期；日期放入 frontmatter。

## 3. 文件头

稳定文档和计划建议在开头写一段 frontmatter：

```yaml
---
title: 请求主链路
type: explanation     # tutorial | how-to | reference | explanation | runbook | decision | plan
status: active        # draft | active | done | superseded | archived
owner: wwz
created: 2026-11-17
last_reviewed: 2026-11-22
verified_commit: 748a4293
scope: cute-tool + domain
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
```

字段说明：

- `type` 只取 `tutorial`、`how-to`、`reference`、`explanation`、`runbook`、`decision`、`plan`。
- `status` 只取 `draft`、`active`、`done`、`superseded`、`archived`。
- `owner` 必填；没有 owner 的稳定文档不能进入 active。
- `verified_commit` 对架构、参考、运行手册、决策类文档必填；计划类文档写 `scope` 即可。
- `scope` 写清适用模块，例如 `ui + trigger + case + domain`。
- `source_zread` 记录 zread 快照 ID；完全人工撰写时留空。
- `supersedes` / `superseded_by` 记录替代关系，避免直接删除旧文档。

### 文档类型

| 类型 | 回答的问题 | 典型目录 |
|---|---|---|
| `tutorial` | 我怎么从零跑通？ | `docs/guides/tutorials/` |
| `how-to` | 我怎么完成某个具体任务？ | `docs/guides/how-to/` |
| `reference` | 某个字段、接口、协议、配置是什么？ | `docs/reference/` |
| `explanation` | 系统是什么、为什么这样工作？ | `docs/product/`、`docs/architecture/` |
| `runbook` | 出问题怎么排查和恢复？ | `docs/guides/runbooks/` |
| `decision` | 为什么这么设计、否决了什么？ | `docs/decisions.md`、`docs/rfcs/` |
| `plan` | 准备怎么做、怎么验收？ | `docs/plans/active/` |

## 3.1 证据卡

架构、运行时、参考和决策类文档不能只写概念。当前强制范围是：

- `docs/architecture/`、`docs/reference/`、`docs/rfcs/` 下非 README / index 的 active 文档；
- `docs/architecture/runtime/` 下的六篇运行时专题；
- `docs/decisions.md`。

runbook 暂不强制证据卡，但建议补代码入口和排障证据。上述强制范围内的 active 文档必须带一个
可机械检查的 `## 证据基线` 小节，至少包含：

```md
## 证据基线
- 代码基线：
- 核对日期：
- 主要代码入口：
- 关键数据表 / 事件字段：
- 保护测试：
- 已知漂移：
```

填写规则：

- `代码基线` 写短 commit；同一轮核对的多篇文档可复用同一基线。
- `主要代码入口` 和 `保护测试` 至少各给一个真实存在的仓库相对路径。
- 结论必须能落到代码路径、测试路径、配置路径或迁移脚本；没有证据的结论标为“待核”，不能写成当前事实。
- “当前系统怎么做”与“代码现状”冲突时，先更新 `docs/architecture/known-drift.md`，再改正文。
- 证据卡模板见 [`_templates/evidence-card.md`](_templates/evidence-card.md)。

## 3.2 RFC / ADR 规范

`docs/rfcs/` 使用轻量 ADR 规范；编号只增不改、不复用。

- 文件名：`NNNN-kebab-case.md`，例如 `0003-dual-llm-protocol-fail-closed.md`。
- Frontmatter 必填：`title`、`type: decision`、`status`、`owner`、`created`、`last_reviewed`、`verified_commit`。
- `status` 使用 `proposed` / `accepted` / `superseded`；轻量索引层可继续用 `active` 表示当前有效。
- 正文必须包含：
  1. ADR 编号；
  2. 决策状态；
  3. 背景；
  4. 证据基线；
  5. 决策；
  6. 备选方案；
  7. 否决了什么，为什么；
  8. 后果与代价；
  9. 关联代码路径；
  10. 关联计划；
  11. 复审日期。

RFC 被替代时写 `superseded_by`，不要直接删除；`docs/rfcs/README.md` 同步更新状态表。

## 3.3 架构图新鲜度

`docs/architecture/*.json` 与 `docs/architecture/runtime/*.sequence.json` 是图源，
`docs/architecture/*.html` 与 `docs/architecture/runtime/*.html` 是交付物。维护规则：

- 图源 JSON 必须存在；交付 HTML 必须存在。
- 顶层架构图使用 `meta.repository.revision` 记录代码基线；runtime 时序图可继承 `docs/architecture/README.md` 的冻结基线。
- 图源 commit 落后当前 HEAD 超过 100 个提交时，检查脚本给出警告。
- 修改核心类后，检查脚本给出“可能需要更新架构图”的提醒；提醒不是失败，owner 负责判断是否真的需要重生成。
- 已确认过期的图必须登记到 [`architecture/known-drift.md`](architecture/known-drift.md)。

## 4. 计划格式

每篇计划至少包含以下小节：

1. 背景与问题
2. 目标与非目标
3. 成功标准
4. 实施步骤
5. 验证方式
6. 结论与遗留项

## 5. 生命周期

```text
draft -> active -> done -> archived
```

- 新计划放 `docs/plans/active/`。
- 完成后补“结论与遗留项”和验证证据。
- 完成满 14 天或被替代后，移到 `docs/plans/archive/YYYY-MM/`。
- 被替代的计划写 `superseded_by`，不要直接删除。
- active 稳定文档超过 30 天未复审时，检查脚本给出警告。

## 6. 维护约定

- 不在文档里复制大段命令；命令以 `README.md` 和 `CLAUDE.md` 为准，文档只写链接和差异。
- 架构文档必须写清证据基线和最后核对日期。
- 架构、参考、决策、运行手册类文档里的结论必须能落到代码路径、测试或配置证据。
- 移动文档时，在 `docs/plans/MIGRATION-MAP.md` 记录“旧路径 -> 新路径”，方便回退。
- 每月检查一次 `docs/plans/active/`，把已完成项移入归档。

## 7. zread 初稿处理

zread 只用于快速发现模块、能力、链路和术语，不作为正式文档真相源。

- 一次性快照已移植到 `docs/zread/<snapshot-id>/`；`.zread/` 仅是初始生成位置，后续不再维护。
- 当前正式快照入口：`docs/zread/README.md`，版本目录 `docs/zread/2026-11-29-111909/`。
- 每篇 zread 页面必须记录处理结果：导入、合并、重写、归档、丢弃。
- 导入正式文档前必须重新核代码，并填写 `verified_commit`。
- 正式文档的 `source_zread` 记录快照 ID，方便回溯。
- 不要把 zread 的导航语、 Sources 链接或旧快照结论原样搬进正式文档。

## 8. 开发计划中的文档影响

每个新计划必须包含：

```md
## 文档影响
- 新增/更新：
- 是否需要更新能力地图：
- 是否需要更新架构文档：
- 是否需要更新参考文档：
- 是否需要写决策记录：
- 是否需要更新 known-drift：
- 是否需要重跑 zread：
- 验证人 / 日期：
```

没有这一小节的计划，不视为完成。

## 9. 本地检查

整理完成后可运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

检查项：

- 根目录 Markdown 数量、重复特性编号、目录体积异常。
- 核心稳定文档的 frontmatter、owner、type、status、verified_commit。
- active 文档超过 30 天未复审。
- `docs/README.md` 中的本地链接。
- `source_zread` 指向的快照目录是否存在。

## 10. 所有权

文档 owner 与复审节奏见 [`ownership.md`](ownership.md)。owner 负责确认文档是否仍然有效、是否需要更新 `verified_commit`、是否需要归档或被替代。
