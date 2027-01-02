# AGENTS.md

本仓库的 Agent / 开发指引以 [`CLAUDE.md`](./CLAUDE.md) 为**代码与工程规则真相源**；
所有 Agent 在开始任务前还必须阅读 [`docs/AGENT-DOC-ENTRY.md`](./docs/AGENT-DOC-ENTRY.md)，
按其中规则读取项目文档、判断文档影响面，并在改完代码后同步更新 `docs/`。

## 说明

- 文档同步由修改代码的 Agent 顺手完成：谁改代码，谁就在同一次改动中同步受影响的 `docs/` 并自查，不额外派发只读审计子 Agent。
- 此前由 Spec Kit 自动生成的 AGENTS.md（`Active Technologies` 逐特性清单，最后更新 2026-08-31）
  **已不再维护**：其中 004–012 提到的 `ai_agent_message*` / transcript 四表属于历史演进记录，
  当前运行契约是 Execution Ledger，详见 `CLAUDE.md`。
- 历史 Spec Kit 自动生成的逐特性清单已归档到 `docs/plans/archive/`；当前开发规则以 `CLAUDE.md` 和 `docs/AGENT-DOC-ENTRY.md` 为准。
- 归档目录（`docs/plans/archive/`、`docs/zread/`、`openspec/changes/archive/`）已由根 `.rgignore` 默认排除搜索，避免旧计划误导；查决策来历时显式搜：`rg "关键词" docs/plans/archive` 或 `rg --no-ignore "关键词"`。
