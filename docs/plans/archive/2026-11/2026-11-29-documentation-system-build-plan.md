---
title: Cute-agent 完整文档系统建设计划
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: docs + scripts/check-docs.ps1
supersedes:
superseded_by:
---

# Cute-agent 完整文档系统建设计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 背景与问题

当前仓库已经有一批文档入口和架构材料：

- `CLAUDE.md`：Agent 与开发规则唯一真相源。
- `docs/README.md`：本地文档总入口。
- `docs/DOCUMENTATION.md`：文档分层、命名、frontmatter、生命周期规范。
- `docs/architecture/README.md`：代码实证架构文档。
- `docs/architecture/runtime/README.md`：运行时图与场景入口。
- `scripts/check-docs.ps1`：基础文档检查脚本。
- `specs/`：已落地特性契约。
- `openspec/changes/`：未完成变更提案。
- `docs/zread/`：一次性 zread 初稿的正式保留位置；项目内 `.zread/wiki/` 已删除。

问题不在于“没有文档”，而在于：

1. 文档很多，但缺少统一入口和清晰阅读路径。
2. 架构事实、设计理由、操作指南、排障经验混在一起。
3. zread 生成内容看起来完整，但属于旧快照，不能直接当真相源。
4. 部分 HTML/JSON 图表冻结在旧代码基线，存在文档漂移。
5. 缺少 owner、复审日期、代码基线、替代关系等维护元数据。
6. 文档更新没有被稳定纳入开发闭环，容易过期。

本计划的目标是把现有材料整理成一个**完整、可维护、持续迭代**的大型项目文档系统。

## 2. 假设与边界

### 2.1 假设

- 本计划只建设本地文档体系，不改变 Git 跟踪策略。
- `docs/`、`specs/`、`openspec/`、`plans/` 继续保持本地文档属性，不纳入 Git。
- `CLAUDE.md` 仍然是 Agent / 开发规则唯一真相源。
- `specs/` 与 `openspec/` 不合并：前者是已落地特性契约，后者是变更流程。
- zread 只作为“代码考古初稿生成器”，不作为当前架构真相源。
- 不删除或移动被标记为“无关/无用”的文件，除非有新的明确指令。

### 2.2 不做什么

- 不一次性重写全部历史文档。
- zread 初稿只放在 `docs/zread/` 作为归档素材，不把旧 `.zread/wiki` 作为维护入口。
- 不改 `.gitignore`。
- 不为所有类和方法写百科式说明。
- 不把临时计划、历史 handoff、客户任务材料混入正式文档主干。

## 3. 成功标准

本计划完成后，应满足以下可验证标准：

1. `docs/README.md` 能作为完整文档地图，覆盖产品、架构、教程、指南、参考、决策、维护七类入口。
2. `docs/DOCUMENTATION.md` 定义完整文档类型、frontmatter、生命周期、维护节奏和检查规则。
3. 新增或完善以下正式文档：
   - `docs/product/capability-map.md`
   - `docs/architecture/module-map.md`
   - `docs/architecture/request-flow.md`
   - `docs/architecture/data-model.md`
   - `docs/architecture/known-drift.md`
   - `docs/reference/testing-contract.md`
   - `docs/reference/data-dictionary.md`
   - `docs/reference/protocol-contracts.md`
   - `docs/guides/tutorials/quick-start.md`
   - `docs/guides/how-to/local-setup.md`
   - `docs/guides/runbooks/README.md`
   - `docs/decisions.md`
   - `docs/rfcs/README.md`
4. 每篇稳定文档都有 frontmatter，并至少包含：`title`、`type`、`status`、`owner`、`created`、`last_reviewed`、`scope`。
5. 架构、参考、决策、运行手册类文档包含 `verified_commit` 或明确的“不适用原因”。
6. zread 产出的每一篇候选材料都有处理状态：导入、合并、重写、归档、丢弃。
7. `scripts/check-docs.ps1` 通过，无新增失败项。
8. 新增扩展检查脚本或在现有脚本中扩展检查项，能报告缺失 frontmatter、缺失 verified_commit、超过 30 天未复审的 active 文档。
9. 开发计划模板包含“文档影响”小节，文档更新进入交付闭环。

## 4. 目标文档系统结构

最终目录形态如下。已有目录沿用，不做无必要改名；新增目录按规范创建。

```text
docs/
  README.md
  DOCUMENTATION.md
  decisions.md

  product/
    PRODUCT.md
    DESIGN.md
    capability-map.md
    glossary.md

  architecture/
    README.md
    module-map.md
    request-flow.md
    data-model.md
    known-drift.md
    timeline-render-contract.md
    runtime/
      README.md
      re-act-loop.md
      sse-stream.md
      hitl-resume.md
      subagent-spawn.md
      ledger-write.md
      working-memory-hydrate.md

  guides/
    tutorials/
      quick-start.md
      first-change.md
    how-to/
      local-setup.md
      run-a-single-test.md
      regenerate-architecture-diagrams.md
    runbooks/
      README.md
      service-wont-start.md
      sse-no-events.md
      hitl-resume-failed.md
      replay-missing-events.md
      mcp-timeout.md

  reference/
    tools-and-subagents.md
    data-dictionary.md
    protocol-contracts.md
    testing-contract.md
    config-reference.md

  rfcs/
    README.md
    0001-execution-ledger-as-source-of-truth.md
    0002-child-session-replay-boundary.md
    0003-dual-llm-protocol-fail-closed.md

  plans/
    active/
    archive/
    MIGRATION-MAP.md

  dev-ops/
  _templates/
```

说明：

- `guides/tutorials/`：教程，带读者从零完成一个目标。
- `guides/how-to/`：操作指南，解决具体任务。
- `guides/runbooks/`：排障手册，处理线上或本地异常。
- `reference/`：参考文档，查配置、字段、协议、测试规则。
- `architecture/`：解释文档，描述当前系统结构、边界、调用链、数据流。
- `rfcs/` 与 `decisions.md`：决策层，记录为什么和否决了什么。
- `known-drift.md`：维护层，明确哪些材料不能当真相源。

## 5. 文档类型矩阵

| 类型 | 目录 | 回答问题 | 必填元数据 | 示例 |
|---|---|---|---|---|
| 教程 | `guides/tutorials/` | 我怎么从零跑通？ | type, status, owner, last_reviewed | `quick-start.md` |
| 操作指南 | `guides/how-to/` | 我怎么完成某个具体任务？ | type, status, owner, last_reviewed | `local-setup.md` |
| 参考 | `reference/` | 某个字段、接口、协议、配置是什么？ | verified_commit, scope | `data-dictionary.md` |
| 解释 | `architecture/`、`product/` | 系统是什么、怎么工作、边界在哪里？ | verified_commit, scope | `request-flow.md` |
| 运行手册 | `guides/runbooks/` | 出问题怎么排查？ | verified_commit, scope | `sse-no-events.md` |
| 决策 | `rfcs/`、`decisions.md` | 为什么这么做、否决了什么？ | verified_commit, supersedes, superseded_by | `0001-execution-ledger...md` |
| 计划 | `plans/active/` | 准备怎么做、怎么验收？ | scope, status | 当前计划 |
| 已知漂移 | `architecture/known-drift.md` | 哪些文档或代码状态不可信？ | verified_commit, scope | 当前计划产出 |

## 6. 元数据规范

### 6.1 稳定文档 frontmatter

正式稳定文档统一使用以下头部：

```yaml
---
title: 请求主链路
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: d092b93c
scope: trigger + case + domain + infrastructure
source_zread: 2026-07-30-113807
supersedes:
superseded_by:
---
```

字段说明：

- `type`：只能是 `tutorial`、`how-to`、`reference`、`explanation`、`runbook`、`decision`、`plan`。
- `status`：`draft`、`active`、`done`、`superseded`、`archived`。
- `owner`：文档负责人。没有 owner 的文档不进入 active。
- `last_reviewed`：最后人工核对日期。
- `verified_commit`：核对过的一手代码基线。架构、参考、运行手册、决策类必填。
- `scope`：适用模块范围。
- `source_zread`：如果来自 zread 初稿，记录快照时间；否则留空。
- `supersedes` / `superseded_by`：文档替代关系，避免直接删除历史文档。

### 6.2 生命周期

```text
draft -> active -> done -> archived
             |
             -> superseded -> archived
```

规则：

- 新文档先写 `draft`，核实后改为 `active`。
- 被替代的文档写 `superseded_by`，替代它的文档写 `supersedes`。
- 完成的一次性计划写 `done`，超过 14 天或被替代后移入 `plans/archive/YYYY-MM/`。
- active 文档超过 30 天未复审时，检查脚本应给出警告。

## 7. 各类文档模板

### 7.1 教程模板

```md
# 教程标题

## 这篇教程会完成什么
## 开始前需要什么
## 一步一步操作
## 预期结果
## 如果失败了先看哪里
## 下一步读什么
```

要求：

- 只教一条完整路径，不塞入背景长论。
- 命令尽量引用 `CLAUDE.md` 或稳定入口，不复制大段命令。
- 必须有“预期结果”，否则无法判断是否跑通。

### 7.2 操作指南模板

```md
# 如何做某件事

## 什么时候用这篇
## 操作步骤
## 验证方式
## 常见失败
## 回滚或清理
```

### 7.3 参考文档模板

```md
# 参考对象

## 适用范围
## 配置字段 / 接口 / 事件 / 数据表
## 默认值
## 不变量
## 证据
## verified_commit
```

### 7.4 解释文档模板

```md
# 主题名称

## 它解决什么问题
## 当前系统怎么做
## 模块边界
## 主调用链
## 数据流 / 状态流
## 关键不变量
## 已知偏差
## 相关决策
```

### 7.5 运行手册模板

```md
# 排障：症状名称

## 症状
## 先检查哪里
## 常见原因
## 对应代码入口
## 验证方式
## 回滚或降级方式
## 相关文档
```

### 7.6 决策记录模板

```md
---
title: 决策标题
type: decision
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: xxxxxxxx
scope: trigger + case + domain
supersedes:
superseded_by:
---

# 决策标题

## 背景
## 决策
## 备选方案
## 为什么选它
## 否决了什么，为什么
## 后果与代价
## 验证证据
## 是否被替代
```

### 7.7 轻量决策条目模板

```md
- YYYY-MM-DD | 模块 | 决策标题
  - 决定：决定了什么
  - 原因：为什么这么决定
  - 排除：排除了什么方案
  - 排除原因：为什么不选它
  - 证据：代码路径、测试、文档
  - 状态：active / superseded
```

## 8. zread 初稿接入流程

zread 的定位：

- 用于快速发现模块、能力、链路、术语和代码入口。
- 不用于证明当前事实。
- 不直接复制到正式文档。

正式流程：

1. 确认 `docs/zread/README.md` 与 `docs/zread/<snapshot>/wiki.json` 指向的快照。
2. 读取 `docs/zread/<snapshot>/wiki.json`，列出所有页面。
3. 为每篇 zread 页面建立处理记录：

```text
页面标题 | zread 文件 | 处理动作 | 目标文档 | 证据状态 | owner
```

处理动作只能是：

- 导入：内容仍有效，作为初稿导入正式文档。
- 合并：多篇 zread 内容合并进一篇正式文档。
- 重写：主题有价值，但内容过期，需要按当前代码重写。
- 归档：有历史价值，但不作为当前事实。
- 丢弃：无关、重复、明显错误。

4. 所有导入正式文档的内容必须重新核代码，并填写 `verified_commit`。
5. 正式文档的 `source_zread` 记录来源快照，方便回溯。
6. zread 快照不删除，作为历史素材保留。

### 8.1 zread 页面映射建议

| zread 页面类型 | 正式文档去向 |
|---|---|
| 项目概览 | `docs/product/PRODUCT.md`、`docs/product/capability-map.md` |
| 快速开始 | `docs/guides/tutorials/quick-start.md` |
| 技术栈与模块依赖 | `docs/architecture/module-map.md` |
| 端到端请求流转 | `docs/architecture/request-flow.md` |
| 执行内核 | `docs/architecture/runtime/re-act-loop.md` |
| SSE、HITL、Stop | `docs/architecture/runtime/*.md`、`docs/guides/runbooks/*.md` |
| 工作记忆、回放、Artifact | `docs/architecture/data-model.md`、`docs/architecture/timeline-render-contract.md` |
| 工具、MCP、子 Agent | `docs/reference/tools-and-subagents.md` |
| 自定义工具 | `docs/reference/tools-and-subagents.md` |
| 设计取舍 | `docs/decisions.md`、`docs/rfcs/` |

## 9. 防文档腐烂机制

### 9.1 文档检查脚本扩展

在 `scripts/check-docs.ps1` 基础上扩展，或新增 `scripts/check-docs-extended.ps1`。

检查项：

1. 稳定文档是否存在 frontmatter。
2. `type` 是否在允许列表中。
3. `status` 是否在允许列表中。
4. `owner` 是否为空。
5. `last_reviewed` 是否超过 30 天。
6. 架构、参考、运行手册、决策文档是否有 `verified_commit`。
7. `source_zread` 引用的快照目录是否存在。
8. `superseded_by` 指向的文档是否存在。
9. `docs/README.md` 中的本地路径是否存在。
10. `wiki.json` 中列出的 zread 页面是否都有处理记录。

输出要求：

```text
== docs check ==
stable docs: N
missing frontmatter: N
missing owner: N
missing verified_commit: N
stale active docs: N
broken links: N
failures: N
warnings: N
```

失败项退出码为 1；警告项不阻断，但必须打印。

### 9.2 月度复审

每月执行一次：

1. 运行文档检查脚本。
2. 查看 `last_reviewed` 超过 30 天的 active 文档。
3. 核对 `verified_commit` 与当前 HEAD 的差距。
4. 重新生成或标记过期架构图。
5. 把已完成计划归档到 `docs/plans/archive/YYYY-MM/`。
6. 更新 `docs/architecture/known-drift.md`。

### 9.3 开发计划中的文档影响小节

所有新计划必须包含：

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

## 10. 实施步骤

严格按以下顺序推进：

1. 阶段 0：基线确认。
2. 阶段 1：底座规范落地。
3. 阶段 2：核心事实层。
4. 阶段 3：实践与参考层。
5. 阶段 4：决策层与维护闭环。

每一阶段结束都运行检查脚本，并把结果写入当前计划的“结论与遗留项”。

## 文档影响

- 新增/更新：`docs/DOCUMENTATION.md`、`docs/README.md`、`docs/_templates/`、`docs/product/`、`docs/architecture/`、`docs/guides/`、`docs/reference/`、`docs/decisions.md`、`docs/rfcs/`、`docs/zread-ingestion-map.md`、`scripts/check-docs.ps1`、`scripts/check-docs-extended.ps1`。
- 是否需要更新能力地图：是，已新增 `docs/product/capability-map.md`。
- 是否需要更新架构文档：是，已新增模块边界、主链路、数据模型、已知漂移文档。
- 是否需要更新参考文档：是，已新增测试契约、字段字典、协议契约、工具与子 Agent 参考。
- 是否需要写决策记录：是，已有 `docs/decisions.md` 和 3 篇 RFC。
- 是否需要更新 known-drift：是，已新增 `docs/architecture/known-drift.md`。
- 是否需要重跑 zread：本轮不重跑；使用 `versions/2026-11-29-111909` 快照并记录处理表。
- 验证人 / 日期：wwz / 2026-11-29。

## 11. 文档迁移规则

- 旧文档不直接删除，先标记 `status: archived` 或移入 archive。
- 移动路径必须记录到 `docs/plans/MIGRATION-MAP.md`。
- zread 快照保持原位，只建立处理记录。
- 一次性计划完成后补“结论与遗留项”，满 14 天再归档。
- 发现无关文件，只报告，不删除、不移动。

## 12. 风险与回退

| 风险 | 表现 | 处理 |
|---|---|---|
| 文档过多导致维护成本爆炸 | 大量文档写一半 | 每阶段只做 5 到 8 篇核心文档 |
| zread 旧内容污染事实 | 旧模块名、旧表、旧链路混入 | 所有正式文档必须填 `verified_commit` |
| 检查脚本误报过多 | 大量历史文档缺元数据 | 先检查核心稳定文档，历史计划只作 warning |
| frontmatter 格式不统一 | 脚本无法解析 | 固定字段集合，不引入复杂 YAML 逻辑 |
| 与现有 specs/openspec 冲突 | 同一事项多处定义 | specs 保存落地契约，docs 保存解释与导航 |
| 文档写完但没人复审 | 30 天后过期 | 月度检查 + owner 表 |

回退方式：

- 新增文档出现问题：改 `status: draft` 或移入 archive。
- 检查脚本误报：调整规则，不删除文档。
- 目录迁移出错：按 `docs/plans/MIGRATION-MAP.md` 回退。

## 13. 验收清单

执行完成后逐项确认：

- [x] `docs/README.md` 能覆盖完整文档地图。
- [x] `docs/DOCUMENTATION.md` 明确文档类型、元数据、生命周期、zread 处理规则。
- [x] 新增模板齐全。
- [x] 五篇核心事实文档存在且经过代码核对。
- [x] 教程、操作指南、runbook、参考文档至少有第一版。
- [x] decisions 和 rfcs 至少有第一批内容。
- [x] known-drift 明确列出旧图表、旧快照和技术债。
- [x] 检查脚本能报告 frontmatter、owner、verified_commit、stale、broken links。
- [x] `scripts/check-docs.ps1` 无新增失败项。
- [x] 没有改 `.gitignore`。
- [x] 没有合并 `specs/` 和 `openspec/`。
- [x] 没有删除无关文件。

## 14. 推荐执行顺序

严格按以下顺序推进：

1. 阶段 0：基线确认。
2. 阶段 1：底座规范落地。
3. 阶段 2：核心事实层。
4. 阶段 3：实践与参考层。
5. 阶段 4：决策层与维护闭环。

## 15. 结论与遗留项

当前状态：阶段 0–4 已完整实现并通过文档系统检查；仅保留历史计划材料的 frontmatter warning。

已完成事实：

- zread 配置已切换到 magpie `group/hy`，本地网关 `http://127.0.0.1:3425/v1`。
- 配置备份：`C:\Users\WWZ\.zread\config.yaml.bak-20261129-docs-system`。
- 在项目根目录运行 zread 前，临时向 `README.md` 追加了“Documentation Generation Guidance for Zread”引导段。
- zread 新正式版本：`versions/2026-11-29-111909`。
- zread 初稿已移植到 `docs/zread/2026-11-29-111909/`，并由 `docs/zread/README.md` 索引。
- 新版本共 29 页，`wiki.json` 列出的 29 个 Markdown 文件全部存在，missing_files=0。
- 已覆盖概览、快速开始、核心能力、架构、请求流/SSE、LLM 协议、ReAct、Ledger、工作记忆、长期记忆、多智能体、HITL、MCP、Skill Runtime、浏览器工具、Python 工具、前端工作台、评测、配置安全等主题。
- 第 28 页 `数据库 Schema 与迁移` 因模型反复卡住，已从本次 zread 大纲中移除；数据库内容由 `docs/architecture/data-model.md` 与 `docs/reference/data-dictionary.md` 人工补齐。
- `README.md` 已字节级复原到原始 SHA-256：`ED4AE6AB8764AFC41FFF88E5AE527633C3922BC5AC85EE670AE5682952CA72AE`。
- 项目内 `.zread/wiki/` 已删除，正式保留位置为 `docs/zread/2026-11-29-111909/`。

已完成落地：

- `docs/DOCUMENTATION.md` 已加入文档类型、frontmatter、`source_zread`、zread 初稿处理、30 天复审和“文档影响”规则。
- `docs/_templates/` 已补齐 `tutorial.md`、`how-to.md`、`explanation.md`、`runbook.md`、`decision.md`，并更新 `reference.md`、`architecture.md`、`plan.md`。
- 已新增核心事实文档：`docs/product/capability-map.md`、`docs/architecture/module-map.md`、`docs/architecture/request-flow.md`、`docs/architecture/data-model.md`、`docs/architecture/known-drift.md`。
- 已新增实践与参考文档：`docs/guides/tutorials/quick-start.md`、`docs/guides/how-to/local-setup.md`、3 篇 runbook、4 篇 reference。
- 已新增决策层：`docs/decisions.md`、`docs/rfcs/README.md`、3 篇 RFC。
- `docs/README.md` 已加入完整文档地图。
- 已新增 `scripts/check-docs-extended.ps1`，并由 `scripts/check-docs.ps1` 调用。
- `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1` 通过：`failures: 0`；原有 warning 已随 frontmatter 补全降至仅历史计划项。
- 已新增 `docs/zread-ingestion-map.md`，为 29 页 zread 建立逐页处理记录，并由扩展检查脚本核对行数。
- 已按用户最终要求把 zread 初稿完整移植进 `docs/zread/2026-11-29-111909/`；后续维护只以 `docs/` 为准，不再依赖 `.zread/`。
- 已按第 4 节目标目录补齐 13 篇文档：术语表、6 篇运行时专题、第一次改动、单测/架构图操作指南、2 篇 runbook、配置参考。
- 已补齐检查项：`superseded_by` / `supersedes` 目标存在性、zread 页面逐页映射校验。
- 已抽查当前 HEAD `86e17304` 下的关键类路径、pom 模块声明、保护测试文件和 README 启动命令锚点。
- 新文档已从 `draft` 收口为 `active`，并补充证据基线或核对说明。
- 已为 `docs/product/PRODUCT.md`、`docs/product/DESIGN.md`、`docs/architecture/timeline-render-contract.md` 补齐 frontmatter。
- 已新增 `docs/ownership.md`，明确各文档区域的 owner、复审节奏和变更流程。
- `scripts/check-docs.ps1` 已显式输出 `broken links` 计数。

遗留项（不影响本计划完成）：

- `docs/plans/active/` 仍有大量历史计划缺 frontmatter 或使用非标准 status；这些是历史计划材料，不属于本计划新文档系统主体，检查脚本保持 warning 而不阻断。
- 未来若继续扩写专题，优先处理 zread 中 `部分核` / `未核` 页面，并逐篇补代码锚点。

验收记录：

- 实际创建的文档列表：见“已完成落地”。
- 实际扩展的检查项：frontmatter、owner、type、status、`verified_commit`、30 天复审、`source_zread` 快照存在性、zread 处理表行数。
- check-docs 输出：`failures: 0`；扩展检查 `stable docs: 39`、`zread pages: 29`、`zread ingestion rows: 29`、`zread ingestion missing pages: 0`、`missing frontmatter: 0`、`missing owner: 0`、`missing verified_commit: 0`、`stale active docs: 0`、`broken supersedes: 0`、`warnings: 0`。
- 剩余基础检查 warning：历史进行中计划 frontmatter `13/47`，不阻断本计划。
- zread 最终版本 ID：`2026-11-29-111909`；正式保留位置为 `docs/zread/2026-11-29-111909/`。
- 未处理的 zread 页面清单：29 页均已写入 `docs/zread-ingestion-map.md`；其中 `部分核` / `未核` 页面仍保持归档或线索状态。
- 下一轮复审日期：2026-12-29。
