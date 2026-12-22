---
title: 会话 Todo 整表替换与持久化一致性契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: 86e17304
scope: todo_write + session task list + persistence
source_zread:
supersedes:
superseded_by:
---

# 会话 Todo 整表替换与持久化一致性契约

## 它解决什么问题

会话 Todo 不是普通展示文本，而是 Agent 当前任务状态。本文说明 `todo_write` 如何整表校验和替换、持久化失败如何回滚，以及为什么存储层必须物理删除而不是软删除。

## 适用范围

- `todo_write` 工具参数校验和结果语义；旧名 `TodoWrite` 只作为入口 alias，不进入模型 schema。
- `SessionTaskListStore` 的内存替换和持久化。
- `ai_agent_session_todo` 的唯一键与删除策略。
- 首屏 bootstrap 的 Todo 恢复。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/planmode/TodoWriteTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/SessionTaskListStore.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/ISessionTodoDao.java`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/session_todo_mapper.xml`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/planmode/TodoWriteToolValidationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SessionTaskListStoreReplaceAllTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistenceReplaceTest.java`
- 已知漂移：
  - `docs/reference/tool-catalog.md` 只写“维护会话任务列表”，没有覆盖整表替换不变量。

## 工具契约

- `todos` 必须是数组；空数组表示清空列表。
- 每项必须有 `content` 或 `subject`，并且必须有 `status`。
- `status` 允许 `pending`、`in_progress`、`completed`，也兼容 `inprogress`、`done` 等别名。
- 参数 schema 用 `anyOf` 保证 `content` 与 `subject` 至少有一个。
- 所有条目先校验完成，再调用 `replaceAll`，非法条目不能触发破坏性替换。
- 持久化失败时 `replaceAll` 返回 `persisted=false`，工具返回失败文案并明确“已回滚到上一版”。

工具描述明确：`todo_write` 只更新当前会话任务清单，不创建、派发或启动任何 Agent。

## 存储与回滚

`SessionTaskListStore.replaceAll`：

1. 先保存旧快照。
2. 先校验并构造全新列表，重新分配 `1..N` 的 task id。
3. 更新内存 map。
4. 调用 `TasklistPersistencePort.replaceTodos`。
5. 持久化失败则清空内存并恢复旧快照。
6. 返回 `ReplaceResult(previous, persisted)`。

`toClientSnapshot` 只读一次共享 map，按同一份列表计算 total / pending / inProgress / completed，避免并发增删造成计数不一致。

## 数据库边界

`ai_agent_session_todo` 的唯一键是 `(session_id, task_id, deleted)`。`deleteAllBySessionId` 必须物理删除，不能软删除。若沿用软删除，第二次替换会再次删除 `deleted=1` 的行并撞唯一键，导致后续写入静默失败，刷新后回到旧快照。

活动行冲突时更新内容并保持 `deleted=0`；已被软删除的行不会被复用。

## 关键不变量

- Todo 是整表替换，不是增量 patch。
- 先全量校验，后替换。
- 持久化失败必须同时回滚内存和数据库语义。
- 空数组清空列表。
- 物理删除是唯一键约束下的必要选择。
- `todo_write` 不代表 Agent 已派发。
- 首屏必须恢复持久化 Todo，不只是展示文本。

## 修改检查清单

- 是否改变 status 别名规则？
- 是否让非法条目进入 `replaceAll`？
- 持久化失败时是否回滚内存？
- 是否把物理删除改成软删除？
- 是否同步 `session-bootstrap-recovery-contract.md`？
- 是否补最小复现测试？

## 相关文档

- `docs/architecture/plan-mode-and-task-control.md`
- `docs/architecture/session-bootstrap-recovery-contract.md`
- `docs/reference/tool-catalog.md`
