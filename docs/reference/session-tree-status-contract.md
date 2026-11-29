---
title: 会话树批量状态契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: conversation tree status + server restart display
source_zread:
supersedes:
superseded_by:
---

# 会话树批量状态契约

## 它解决什么问题

本文说明会话树接口怎样批量返回最新 run 的 status、errorCode、failureStage，以及前端如何把 `STOPPED + SERVER_RESTART` 显示为“服务重启中断”。

## 适用范围

- 会话列表 / 树的批量状态投影。
- 前端 session 状态显示。
- 服务重启导致的中断识别。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationSessionRespVO.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java`
  - `ui/src/utils/sessionStatus.ts`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ExecutionLedgerQueryServiceBatchStatusTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`
- 补充代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/IExecutionLedgerReadRepository.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerReadRepository.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute/IDialogueRunLedgerDao.java`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml`
  - `ui/src/components/ChatView/SubAgentsPanel.tsx`
  - `ui/src/components/Dialogue/SubAgentDirectoryPanel.tsx`

## 批量查询契约

领域接口提供三个批量方法：

- `queryLatestRunStatusBySessionIds(List<String>)`
- `queryLatestRunErrorCodeBySessionIds(List<String>)`
- `queryLatestFailureStageBySessionIds(List<String>)`

实现层先过滤空白 sessionId 并去重，再调用 `queryLatestRunsBySessionIds`。SQL 用 `session_id IN (...)` 加 `NOT EXISTS` 选出每个 session 最新一条未删除 run，排序为 `session_id ASC, create_time DESC, id DESC`。这替代了逐会话 `queryRecentRunsBySessionId`，避免树节点状态查询产生 N+1。

`failureStage` 还需要按最新 run 的 id 批量调用 `queryLlmInvocationsByRunIds`，再按 `invocationSeq` 取每个 run 最新一次 LLM 调用的失败阶段，不允许逐 run 调 `queryLlmInvocationsByRunId`。

`ExecutionLedgerQueryService.MAX_SESSION_TREE_SIZE = 100` 是查询整棵会话树时的硬上限；超过上限只返回部分树（根优先），调用方无法从返回值判断是否被截断。

## 字段 / 契约来源

批量状态从 ledger 查询最新 run，投影为 session 列表字段。核心字段包括 status、errorCode、failureStage。树节点状态优先取最新 run，不取旧 session status，避免历史 `STOPPED` 污染当前显示。

`STOPPED + SERVER_RESTART` 会在前端显示为“服务重启中断”，这是显示语义，不是新的 run status。

## 默认值与不变量

- 批量查询不能 N+1 拉取每个 session 的最新 run。
- 没有 run 的 session 使用空状态。
- errorCode / failureStage 只在对应状态有语义。
- `STOPPED + SERVER_RESTART` 是显示语义，不是新的 run status。
- 前端显示不能吞掉真实 ledger 状态。
- 输入 sessionIds 必须先去重，空白 id 不进入 SQL。
- status 与 errorCode 读取同一批 latest runs；failureStage 用批量 invocation 查询补齐。
- 树查询的总节点数不能超过 `MAX_SESSION_TREE_SIZE`。

## 修改检查清单

- 是否改变批量查询 SQL？
- 是否新增状态枚举？
- 是否改变前端显示逻辑？
- 是否补 batch status 测试？
- 是否重新引入逐 session 或逐 run 查询？
- 是否让旧 session status 覆盖最新 run status？
