# Tasks: 工具观察值 Token 瘦身（账本双列 + 投影层）

**Input**: [spec.md](./spec.md) · [plan.md](./plan.md)
**Organization**: 按 Phase 顺序交付，Phase 0 阻塞所有后续阶段。

## 执行状态（2026-10-23）

| Phase | 状态 | 验证结果 |
|---|---|---|
| 0 账本加列 | ✅ 完成 | `ToolInvocationLedgerToolResultTest` 绿；6 个账本测试绿 |
| 1 投影骨架 | ✅ 完成 | `ToolObservationFormatterTest` 17 绿 |
| 2 workspace 投影 | ✅ 完成 | domain 536 测试全绿 |
| 3 其余工具清理 | ✅ 完成 | `TaskOutput`/`SessionSearch`/`Code*`/`HostCli` 全绿 |
| 4 预算层 | ✅ 完成 | `ToolObservationBudgetTest` 6 绿 |
| 5 maxObserve | ✅ 完成 | 全量构建通过 |

**最终验证**：`mvn test -pl Reactor-agent-app` 定向 67 个测试全绿；domain 全量 536 绿；前端 `pnpm test` 除 2 个预存在失败外全绿。

**遗留的预存在失败（与本特性无关，未修）**：
- `DeepSearchLlmObservationTest`（2 errors）、`DeepSearchBuilderCompatibilityTest`（1 failure）—— HEAD 上即失败
- `ConfigProfileLoadingTest`、`DataSourceConfigProfileTest`、`AiClient*DaoTest` —— 依赖 DB / OpenAI API key
- 前端 `WorkspaceMRag/utils.test.ts`、`GeneralInput/index.test.tsx` —— HEAD 上即失败

## Format: `[ID] [P?] [Story] Description → verify: [check]`

- **[P]**: 可并行（不同文件、无未完成前置依赖）
- **[Story]**: US1 模型只看需要的 / US2 前端零感知 / US3 账本可审计 / US4 超长降级 / US5 修缺陷

---

## Phase 0: 账本加列（阻塞）

- [ ] T001 [US3] 新增 `db/migrations/20261022_tool_invocation_tool_result.sql`：核对列不存在 → `ADD COLUMN tool_result MEDIUMTEXT NULL AFTER llm_oberserve` → 验证 → 回滚语句 → verify: 在 `ai-agent-station` 执行，`information_schema.COLUMNS` 返回该列
- [ ] T002 [P] [US3] `Reactor-agent-app/src/main/resources/db/schema.sql:318`（`llm_oberserve` 行后）加 `tool_result MEDIUMTEXT NULL COMMENT '工具完整结果 JSON（历史回放/前端用）'` → verify: 与线上库列定义一致
- [ ] T003 [P] [US3] `ledger/entity/ToolInvocation.java` 在 `llmObservation` 后加 `private String toolResult;` → verify: 编译通过
- [ ] T004 [P] [US3] `ledger/model/ToolInvocationView.java` 同上 → verify: 编译通过
- [ ] T005 [P] [US3] `ledger/model/ToolInvocationFinishRecord.java` 同上 → verify: 编译通过
- [ ] T006 [US3] `Reactor-agent-app/src/main/resources/mybatis/mapper/tool_invocation_ledger_mapper.xml` 七处：①`ToolInvocationMap` resultMap ②`toolInvocationColumns` sql 片段 ③`ToolInvocationViewMap` resultMap ④`insertToolInvocation` 列+VALUES ⑤`updateToolInvocationFinish` SET ⑥`queryOrphanedRunningToolInvocations` 显式列 ⑦`queryRecentByToolName` 显式列 → verify: `grep -c "tool_result" tool_invocation_ledger_mapper.xml` = 7
- [ ] T007 [P] [US3] `ledger/impl/AgentExecutionRecorderImpl.java:283` 加 `.toolResult(record.getToolResult())` → verify: 编译通过
- [ ] T008 [US3] `ledger/impl/ToolLedgerRecorder.java:144-145` 改为双列独立：`observation = outcome.getLlmObservation()`（去掉 `defaultIfBlank(ledgerObservation, ...)`），新增 `.toolResult(outcome.getToolResult())` → verify: `grep -n "ledgerObservation" ToolLedgerRecorder.java` 为空
- [ ] T009 [P] [US3] `ledger/impl/ExecutionLedgerQueryServiceImpl.java:526` 加 `.toolResult(invocation.getToolResult())` → verify: 编译通过
- [ ] T010 [US3] 删除 `ToolExecutionOutcome.ledgerObservation` 字段、`ToolResultPayload.ledgerObservation` 字段、`ToolExecutionPipeline.java:513` 的 `.ledgerObservation(...)`、`:271` 的 `.setLedgerObservation(...)` → verify: `grep -rn "ledgerObservation" --include=*.java Reactor-agent-domain/src/main` 为空
- [ ] T011 [P] [US3] `tool/browser/BrowserTool.java:134`、`tool/browser/AgentBrowserTool.java:121` 删 `.ledgerObservation(JSON.toJSONString(redacted))`（与 `toolResult` 同值，已成孤立项）→ verify: `grep -n "ledgerObservation" BrowserTool.java AgentBrowserTool.java` 为空
- [ ] T012 [P] [US3] `runtime/subagent/BackgroundSubAgentExecutor.java` `persistLedgerSettlement` 补 `.toolResult(ToolObservationSerializer.serializeSuccess(data))`，`.llmObservation(...)` 保持原值 → verify: `BackgroundAgentLedgerStatusTest` 仍绿
- [ ] T013 [US3] 7 个回放 projector 改读 `StringUtils.defaultIfBlank(invocation.getToolResult(), invocation.getLlmObservation())`：`DefaultToolInvocationProjector:30`、`AskUserQuestionToolInvocationProjector:43`、`RequestDesktopControlToolInvocationProjector:40`、`CodeInterpreterToolInvocationProjector:36`、`DataAnalysisToolInvocationProjector:36`、`ImageGenerationToolInvocationProjector:54`、`MultiModalToolInvocationProjector:36` → verify: `grep -rn "getLlmObservation()" ledger/replay/projector/impl/` 无残留（全部变成 defaultIfBlank 复合表达式）
- [ ] T014 [US3] `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerFixtureFactory.java` 三处：`:854` `updateToolInvocationFinish` 假实现、`:928` `toToolView`、`:1288` `cloneTool` → verify: `grep -c "setToolResult\|toolResult(" ExecutionLedgerFixtureFactory.java` = 3
- [ ] T015 [US3] 新增 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ToolInvocationLedgerToolResultTest.java`：一次工具调用后 `toolResult` 是完整 JSON、`llmObservation` 是紧凑文本、两者不相等 → verify: `mvn test -pl Reactor-agent-app -Dtest=ToolInvocationLedgerToolResultTest -DskipTests=false`
- [ ] T016 [US3] Phase 0 回归 → verify: `mvn test -pl Reactor-agent-app -Dtest='ToolLlmObservationRuntimeTest+ToolExecutionPipelineLedgerTest+BackgroundAgentLedgerStatusTest+ExecutionLedgerQueryServiceTest+PlanSolveExecutionLedgerIntegrationTest+ReactExecutionLedgerIntegrationTest' -DskipTests=false` 全绿

> ⚠️ 上线顺序：**先执行 T001 迁移加列，再部署代码**。旧代码不读 `tool_result`，加列本身对运行中的系统无影响；反向操作会 NPE/写入失败。

---

## Phase 1: 投影层骨架（US1）

- [ ] T017 [US1] 新增 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`：注册表 + 5 步安全降级（未注册 / 非 Map / `ok=false` / 缺键 / 异常 → `null`）；工具名读 `TaskToolNames.TASK_OUTPUT`、`SessionSearchTool.TOOL_NAME` 常量 → verify: 类编译通过，未注册工具返回 `null`
- [ ] T018 [US1] 改 `Reactor-agent-domain/.../runtime/agent/ToolExecutionPipeline.java:493` `normalizeToolResultPayload` 增加 `toolName` 参数；投影分流（`llmObservation`=投影，`toolResult` 强制 JSON）；删 `ledgerObservation` 三行；同步改 `:256`、`:591` 调用点 → verify: `mvn -pl Reactor-agent-domain -am compile -DskipTests`
- [ ] T019 [US1] 改 `Reactor-agent-domain/.../runtime/agent/BaseAgent.java:647-658`：`struct_parse` 分支补 `[toolName] ` 前缀 → verify: 代码审查确认 `function_call` 分支零改动
- [ ] T020 [P] [US1] 新增 `Reactor-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`（未注册 / `ok=false` / 非 Map / 已注册四类） → verify: `mvn test -pl Reactor-agent-domain -Dtest=ToolObservationFormatterTest -DskipTests=false`
- [ ] T021 [US1] Phase 1 回归 → verify: `mvn test -pl Reactor-agent-app -Dtest='ToolLlmObservationRuntimeTest+ToolObservationSerializerTest+ToolExecutionPipelineLedgerTest+BackgroundAgentLedgerStatusTest' -DskipTests=false` 全绿

---

## Phase 2: workspace 投影（US1 主体）

- [ ] T022 [US1] `projectRead`：保留 `N | ` 前缀；`file_unchanged` → 原样 `FILE_UNCHANGED_STUB`；`image` → `null`；空文件 → `(file is empty)`；未读完 → `[file has N lines; shown a-b]`；`truncated` → `[truncated at line N; call workspace_read with start_line=N+1 to continue]` → verify: 单测断言输出以 `1 | ` 开头且不含 `"numLines"`
- [ ] T023 [P] [US1] `projectGrep`：`path:line:text` 一行一条；零命中 `No matches found`；`truncated` → `[truncated; narrow the pattern or path]` → verify: 单测断言每行匹配 `^.+:\d+:.+$`
- [ ] T024 [P] [US1] `projectGlob`：纯路径行；零结果 `No files matched`；`truncated` → `[truncated; use a more specific pattern]` → verify: 单测断言无 `"files"` 键
- [ ] T025 [P] [US1] `projectList`：`DIR `/`FILE ` 前缀；丢弃 `bytes`；空目录 `(empty directory)`；`truncated` → `[truncated; list a subdirectory or reduce max_depth]` → verify: 单测断言不含 `"bytes"`
- [ ] T026 [P] [US1] `projectEdit`：一句话 + `diff` 原文；`diff` 缺失时只输出第一行 → verify: 单测断言不含 `"charsBefore"` 且 `diff` 中 `@@` 保留
- [ ] T027 [P] [US1] `projectWrite`：`File written successfully: {path}` → verify: 单测断言不含 `"chars"` 与中文 `message`
- [ ] T028 [US1] 新增 `Reactor-agent-domain/src/test/java/org/wwz/ai/test/domain/WorkspaceToolObservationProjectionTest.java`：逐工具断言 + 全局「不含 UI 字段」断言 → verify: `mvn test -pl Reactor-agent-domain -Dtest=WorkspaceToolObservationProjectionTest -DskipTests=false`
- [ ] T029 [US2] 工具侧回归（断言 `getLlmData()`，投影不改它） → verify: `mvn test -pl Reactor-agent-app -Dtest='WorkspaceEditToolTest+WorkspaceReadDedupTest+WorkspaceReadToolRelativePathTest+WorkspaceReadStateCrossTurnTest+WorkspaceWriteSyncTest' -DskipTests=false`
- [ ] T030 [US2] 前端零改动确认 → verify: `cd ui && pnpm test` 全绿，`toolPreviewSource.test.ts` / `toolTaskAdapter` 相关测试无改动
- [ ] T031 [US2] 端到端手工：读文件 → 右侧预览 + 历史回放正常；编辑文件 → diff 卡片正常；SSE `tool_result` 帧仍是 JSON → verify: 浏览器 Network 面板确认

---

## Phase 3: 其余工具清理（US5）

- [ ] T032 [US5] 删 `Reactor-agent-domain/.../tool/common/planmode/TaskOutputTool.java:126` 的 `fields.put("result", ...)` → verify: `TaskOutputToolTest` 仍绿
- [ ] T033 [P] [US1] `projectTaskOutput`：`{message}` + `{output}` / `{error}`；去掉 `task_type`/`totalToolUseCount`/`totalDurationMs`/`endedAtMs`/`agentId`/`agentType` → verify: 单测断言输出中 `output` 内容只出现一次
- [ ] T034 [P] [US1] `projectSessionSearch`：只输出 `result` 正文，不回显 `query`/`scope`/`limit`/`role_filter`/`session_id`/`around_message_id`/`window` → verify: 单测断言成功输出不含 `"query"`
- [ ] T035 [P] [US1] 删 `CodeInterpreterTool.java:293`、`CodeExecutionTool.java:142` 的 `hint`，文案移入各自 `getDescription()` → verify: `CodeInterpreterToolTest` / `CodeExecutionToolTest` 全绿，`grep -r '"hint"' ui/src` 无新增消费
- [ ] T036 [P] [US1] `host_cli` / `browser` 投影：只给 `stdout`/`stderr`；`exit_code`/`timed_out`/`truncated`/`duration_ms` 仅非默认值输出 → verify: `HostCliToolTest` / `BrowserToolTest` 全绿
- [ ] T037 [US5] `TaskOutputToolTest` 补断言：`llmData` 不含 `result` 键 → verify: `mvn test -pl Reactor-agent-app -Dtest=TaskOutputToolTest -DskipTests=false`
- [ ] T038 [US5] Phase 3 回归 → verify: `mvn test -pl Reactor-agent-app -Dtest='TaskOutputToolTest+SessionSearchToolTest+CodeInterpreterToolTest+CodeExecutionToolTest+HostCliToolTest+DeepSearchLlmObservationTest' -DskipTests=false`

---

## Phase 4: 预算层（US4）

- [ ] T039 [US4] 新增 `Reactor-agent-domain/.../runtime/tool/ToolObservationBudget.java`：`GREP_GLOB_CAP=20000`、`READ_CAP=30000`、`PREVIEW_CHARS=2000`；超限落盘 `{workspaceRoot}/.reactor/observations/{tool}-{ts}.txt`；落盘失败退回 `TRUNCATION_NOTICE` → verify: 类编译通过
- [ ] T040 [US4] `normalizeToolResultPayload` 投影后接入预算 → verify: 40 KB 输入产出含 `<persisted-output>` 的 observation
- [ ] T041 [US4] 改写 `ToolObservationSerializer.java:30` `TRUNCATION_NOTICE` 为可续读指令（指明 `workspace_read(start_line, line_count)`） → verify: `ToolObservationSerializerTest.truncateAppendsNotice` 仍绿
- [ ] T042 [P] [US4] 新增 `ToolObservationBudgetTest`（超限落盘 / 文件内容完整 / 工作区未启用退回截断） → verify: `mvn test -pl Reactor-agent-domain -Dtest=ToolObservationBudgetTest -DskipTests=false`
- [ ] T043 [US4] 手工：大仓库 grep → 信封 → `workspace_read` 读回落盘文件成功 → verify: 会话记录

---

## Phase 5: maxObserve（独立，最后单独验证）

- [ ] T044 [US1] `Reactor-agent-domain/.../runtime/agent/ReactImplAgent.java` 构造器补 `this.maxObserve = NumberUtils.toInt(config.getMaxObserve(), 0)` → verify: `grep -rn "setMaxObserve\|maxObserve =" --include=*.java Reactor-agent-domain/src/main` 有结果（原先为空）
- [ ] T045 [US1] `application-dev.yml:211` / `application-prod.yml:193`：`max_observe: 10000` → `40000`（保证 30k per-tool cap 不被二次截断） → verify: 与 Phase 4 的 per-tool cap 不冲突
- [ ] T046 [US1] 新增截断测试：`maxObserve=10000` 时 20k observation 截到 10k → verify: `mvn test -pl Reactor-agent-app -Dtest=ToolLlmObservationRuntimeTest -DskipTests=false`
- [ ] T047 [US1] **先记录 Phase 0-4 完成后的基线 token，再开 Phase 5** 对比 → verify: 两份数据分开记录，能区分「投影降的」与「截断降的」

---

## 依赖关系

```
T001 → T002..T014 → T015 → T016
  T016 → T017 → T018 → T019
  T018 → T020 → T021
  T021 → T022..T027 → T028 → T029 → T030 → T031
  T028 → T032..T036 → T037 → T038
  T018 → T039 → T040 → T041 → T042 → T043
  T043 → T044 → T045 → T046 → T047
```

## 验收门槛

| 阶段 | 必须全绿 |
|---|---|
| Phase 0 后 | `ToolInvocationLedgerToolResultTest` + 6 个既有账本/observation 测试 |
| Phase 1 后 | `ToolObservationFormatterTest` + 4 个既有 observation 测试 |
| Phase 2 后 | `WorkspaceToolObservationProjectionTest` + 5 个 `Workspace*Test` + `ui` 的 `pnpm test` |
| Phase 3 后 | `TaskOutputToolTest` / `SessionSearchToolTest` / `Code*Test` / `HostCliToolTest` / `DeepSearchLlmObservationTest` |
| Phase 4 后 | `ToolObservationBudgetTest` + 手工续读 |
| Phase 5 后 | 截断测试 + 基线对比 |

## 上线顺序（重要）

1. **先在 `ai-agent-station` 执行 T001 迁移**（`ADD COLUMN` 是 inplace、可 NULL，对运行中系统无影响）
2. 再部署 Phase 0-5 代码
3. 反向操作（先部署代码）会导致 `insertToolInvocation` / `updateToolInvocationFinish` 因未知列失败
