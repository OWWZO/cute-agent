# Agent 文档入口与同步规则

> 适用范围：所有在本仓库执行任务的 Codex / Claude / 其他 Agent。
> 本文只负责“先读什么、改完怎么同步文档、怎么验收”，不重复 `docs/README.md` 的完整索引。

## 1. 任务开始前

先读这四类入口，不要一上来只靠 grep 或直接读实现代码：

1. `docs/README.md`：正式文档总入口、按角色阅读路径、目录导航。
2. `docs/DOCUMENTATION.md`：文档分层、命名、frontmatter、证据卡规则。
3. `docs/COVERAGE-MATRIX.md`：哪些代码/功能区域已有文档，最近几轮补充了什么。
4. `docs/architecture/known-drift.md`：哪些图表、zread 初稿、历史计划不能当真相源。
5. `docs/DOCS-VERSION.md`：整套文档已经完整吸收到的代码基线。

然后按任务类型继续读：

| 任务类型 | 优先文档 |
|---|---|
| 新增/修改用户功能 | `docs/product/PRODUCT.md`、`docs/product/feature-matrix.md`、`docs/product/capability-map.md` |
| 改后端主链路、状态机、调用链 | `docs/architecture/module-map.md`、`docs/architecture/request-flow.md`、`docs/architecture/runtime/README.md` 及对应契约文档 |
| 改前端页面、预览、时间线 | `docs/architecture/frontend-architecture.md`、`docs/architecture/timeline-render-contract.md`、`docs/reference/frontend-file-preview-contract.md` |
| 改前端 UI/UX、组件样式、动效与状态反馈 | `docs/product/DESIGN.md`（设计规范唯一来源，§22 为 Vibe Design Tips 沉淀层）、`ui/CLAUDE.md` |
| 改工具 / MCP / Skill / Code Mode | `docs/reference/tool-catalog.md`、`docs/architecture/mcp-tool-runtime.md`、`docs/code-mode.md` 及对应工具契约 |
| 改接口、事件、配置、数据模型 | `docs/reference/api-catalog.md`、`docs/reference/event-catalog.md`、`docs/reference/configuration-catalog.md`、`docs/reference/data-dictionary.md`、`docs/reference/database-schema.md` |
| 改测试或评测 | `docs/reference/test-suite-map.md`、`docs/architecture/evaluation-and-task-review.md` |
| 排障 | `docs/guides/runbooks/README.md` 与对应 runbook |

文档用来定位边界和真相源；代码用来核对实现细节。两者冲突时，以当前代码、配置、测试和已提交的证据卡文档为准，并把冲突登记到 `docs/architecture/known-drift.md`。

## 2. 任务完成后必须判断文档影响面

每次改完代码后，基于当前分支相对 `master` 的 diff 回答：

| 代码变化 | 必须做的文档动作 |
|---|---|
| 新增功能、工具、API、配置、事件、表字段 | 新增或更新对应 reference / architecture 文档 |
| 改变已有行为、状态机、调用链、权限边界 | 更新对应契约文档的“当前系统怎么做 / 主调用链 / 关键不变量 / 证据基线” |
| 删除或退役工具、配置、接口、类 | 更新相关契约、`known-drift.md`、`migration-ledger.md` |
| 新增测试保护 | 更新 `docs/reference/test-suite-map.md` |
| 用户可见能力变化 | 更新 `docs/product/feature-matrix.md` |
| 新增目录或文档类型 | 更新 `docs/README.md`、`docs/DOCUMENTATION.md` |
| 纯内部 bugfix，契约不变 | 可以不改文档，但必须在最终回复里写“文档无影响”及原因 |

新增或修改稳定文档时，只同步确实受影响的索引：

- `docs/README.md`、`docs/COVERAGE-MATRIX.md`：新增文档、目录或覆盖区域时同步。
- `docs/reference/test-suite-map.md`：测试保护关系确实变化时同步。
- `docs/product/feature-matrix.md`：用户可见能力或主文档指针变化时同步。

责任边界见 `docs/ownership.md`，不要为了“一起改”制造空改动。

单篇文档可以更新自己的 `verified_commit`；普通任务不得直接提升 `docs/DOCS-VERSION.md` 中的 `docs_code_baseline`。只有集中同步任务完成完整检查和自查后，才能提升全局基线，避免“改了一半文档却把总版本提上去”。

## 3. 收尾检查

先跑文档检查：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。已知 diagram revision / active plan frontmatter warning 不阻塞，但要在最终回复中说明。

然后由**本次修改代码的 Agent 自己**检查当前 diff，不需要额外派发只读审计子 Agent：

1. 查看 `docs/README.md`、`docs/COVERAGE-MATRIX.md`、`docs/DOCUMENTATION.md`、`docs/architecture/known-drift.md` 中与本次改动相关的部分。
2. 检查当前 diff 涉及的代码是否有未沉淀的功能、工具、接口、配置、事件、测试、Agent 智能能力。
3. 检查文档与代码是否冲突，文档中引用的路径是否真实存在。
4. 发现缺口或冲突时，直接在同一轮改动中补齐文档、更新索引，并重新运行 `scripts/check-docs.ps1`。
5. 直到确认：“没有新的高价值代码簇需要沉淀”后再结束任务。

## 4. 多会话协作规则

- 每个 Codex / Claude 会话使用独立 branch 或 worktree，避免同时改同一份热点文档。
- 代码与文档在同一个分支、同一次提交/PR 中交付。
- PR 描述固定包含“文档影响面”：本次代码变更、受影响文档、已更新文档、不需更新的原因、检查结果、自查结论。
- 合并多个 PR 后，在主分支再跑一次 `scripts/check-docs.ps1`。
- `docs/README.md`、`COVERAGE-MATRIX.md`、`feature-matrix.md`、`test-suite-map.md` 冲突时，默认保留双方新增条目，再人工去重。

## 5. 禁止事项

- 不要把 `docs/zread/2026-11-29-111909/` 当稳定真相源；它只是一次性归档。
- 不要把 `docs/plans/active/` 的未落地计划当当前契约。
- 不要只改代码不改文档，却在最终回复里声称任务完成。
- 不要新增一份与 `docs/README.md` 平行的完整文档索引。
- 不要在 Agent 入口文档里堆长篇架构说明；入口只做导航和完成定义。
- 不要因为改了几篇文档就提升全局文档基线；全局基线必须来自完整自查。
- 不要为了完成文档同步额外派发只读审计子 Agent；文档由本次修改代码的 Agent 自己同步和自查。
