---
title: 未提交改动 OCR 审查修复计划
status: draft
owner: wwz
created: 2026-11-26
last_reviewed: 2026-11-26
scope: Cute-agent / 2026-11-26 工作区未提交改动
supersedes:
superseded_by:
---

# 未提交改动 OCR 审查修复计划

> 目标：把 OpenCodeReview 对 2026-11-26 工作区未提交改动给出的 67 条意见，以及两组补审意见，
> 收敛成一份可执行、可验证、可回滚的修复清单。
>
> 结论先行：67 条里真正需要改代码的是 6 类根因——安全门禁绕过、迁移改坏老数据、
> 失败被当成成功、状态过期仍生效、配置/名单不同步、UI 显示错位。其余是清理和测试覆盖。
> 本计划只收录已经逐条读过当前代码、确认成立的条目；被证伪的条目见第 8 节。

## 1. 审查范围与结果

### 1.1 主审核

| 项目 | 结果 |
|---|---|
| 命令 | `ocr review --max-tokens-budget 0 --timeout 0 --audience agent --format text` |
| 变更规模 | 261 个文件，+17102 / -33876 |
| 实际审核 | 140 个条目 |
| 产出 | 67 条意见，7 个条目超时 |
| 会话 | `00c23d9d-3892-43ba-9088-3cad3b7ad462` |
| 报告 | `.ocr-review/worktree-20261126.md`（未纳入版本库） |

### 1.2 补审

| 补审范围 | 文件数 | 产出 | 报告 |
|---|---|---|---|
| 工具/执行链路 | 7 | 19 条 | `.ocr-review/scan-domain-tools-20261126.md` |
| UI 会话导航 | 7 | 52 条 | `.ocr-review/scan-ui-navigator-20261126.md` |

补审使用 `ocr scan`（全文件扫描），因此包含大量历史问题。本计划只把与本次改动相关、
且能在当前代码中复现的条目纳入修复范围。

### 1.3 覆盖缺口

- 主审核超时的 4 组中，bash/e2b 执行链路和 UI 工具预览仍有部分意见产出；
- UI 会话导航组已定向补审，但 `conversationNavigator` 的索引错位需要在真实页面复现后再定性；
- 4 组之外的其余文件未做二次全量复核。

## 2. 判定原则

1. **先验证再修**：只修能在当前代码中定位、能说明触发条件的问题；模型自评的 high/medium 不作为排期依据。
2. **修根因，不打补丁**：路径检查与路径解析用同一份规范化结果；工具名只保留一个真相源；
   “空”和“全部”在类型上分开表达。
3. **失败必须可见**：不允许“数据库失败但回复成功”“同步失败但命令成功”“关闭失败但日志为空”。
4. **老数据必须能升级**：任何 `INSERT IGNORE` 的种子变更，都必须配一条幂等的 forward migration。
5. **三批提交，各自可回滚**：安全与迁移、状态与配置、清理与 UI 分开提交，不混在一起。
6. **不顺手重构**：不优化相邻代码、不改历史死路径、不动与本次无关的格式。

## 3. 成功标准

- [ ] 模型无法通过 tool 参数夹带 `skillLibraryRoot`，`code_execution` 请求体只包含白名单字段。
- [ ] `get_data` 的 `outputPath` 无法通过 `./skills/`、反斜杠、绝对路径写进全局技能库。
- [ ] 空白名单不再被解释为“允许全部工具”，并有单元测试锁定。
- [ ] 老数据库执行迁移后，`data-analyst` 拿到 `get_data`，提示词与新工具一致。
- [ ] `TodoWrite` 持久化失败时返回失败，不再返回“修改成功”。
- [ ] `ApiMode` 旧脏值不会导致“已写库却报失败、缓存不刷新”。
- [ ] 模型切换 `apiId` / `modelId` 后，旧探测结果被重置为 `NOT_CHECKED`。
- [ ] `max-result-rows: 20000` 的配置真实生效，`truncated` 标记与真实行数一致。
- [ ] 生产 PlanSolve 主 Agent 的提示词与工具白名单一致，包含 `get_ui_components`。
- [ ] 两个“不许调工具”的评测用例能拦住 `code_execution` / `get_data`。
- [ ] E2B 远端生成超大文件后，会话不会在后续快照中永久失败。
- [ ] UI 读取片段兜底显示真实起始行号；编辑/写入的文件名 chip 不再丢失 diff 入口。
- [ ] 根目录不再出现 `$null`、Playwright 快照、`.smoke` 结果等临时产物。
- [ ] 相关 Maven 模块测试、`ui` 的 vitest 通过。

## 4. 问题总表

| ID | 问题 | 位置 | 级别 | 结论 | 批次 |
|---|---|---|---|---|---|
| S1 | 模型可夹带 `skillLibraryRoot` | `CodeExecutionTool.java:106` | 高 | 成立 | 一 |
| S2 | `./skills/` 绕过技能库写保护 | `GetDataTool.java:271` | 高 | 成立 | 一 |
| S3 | Plan 模式可借 `get_data` 写文件 | `PlanModeToolPolicy.java:60` | 中 | 成立 | 一 |
| M1 | 白名单删空后变成“全部允许” | `20261124_remove_retired_tools.sql:56` | 高 | 成立 | 一 |
| M2 | 迁移只删不加，老库丢 `get_data` | 同文件 `:1-3` | 高 | 成立 | 一 |
| M3 | 退休名单漏 `get_html_canvas_guide` / `data_analysis` | 同文件 `:19` | 低 | 成立 | 一 |
| M4 | `done` 被内层查询误触 | 同文件 `:29` | 中 | 成立 | 一 |
| M5 | `JSON_SEARCH` 把 `_` 当通配符 | 同文件 `:49` | 低 | 成立 | 一 |
| D1 | 旧脏值导致“写成功却报失败” | `ApiConfigApplicationService.java:225` | 中 | 成立 | 二 |
| D2 | 换端点后旧探测结果仍生效 | `ModelConfigApplicationService.java:186` | 中 | 成立 | 二 |
| D3 | 取数上限被 JDBC 静默砍半 | `Nl2SqlQueryService.java:202` | 中 | 成立 | 二 |
| D4 | Todo 持久化失败仍返回成功 | `SessionTaskListStore.java:106` | 中 | 成立 | 二 |
| D5 | `get_data` 失败信息丢失错误码/建议 | `ToolObservationFormatter.java:110` | 中 | 成立 | 二 |
| D6 | MCP 关闭失败无日志 | `McpClientRuntime.java:107` | 中 | 成立 | 二 |
| D7 | 长参数日志尾部只剩截断标记 | `StreamResponseHandler.java:931` | 低 | 成立 | 二 |
| C1 | 生产 `task.tool_list` 是死配置 | `application-prod.yml:207` | 中 | 成立 | 二 |
| C2 | PlanSolve 白名单缺 `get_ui_components` | `application-prod.yml:209` | 中 | 成立 | 二 |
| C3 | 管理端工具目录过期 | `SubAgentDefinitionAdminController.java:101` | 中 | 成立 | 二 |
| C4 | 延迟工具名单保留已下线工具 | `LocalToolDeferralPolicy.java:35` | 低 | 成立 | 二 |
| C5 | 禁止调工具的评测用例失去约束 | `10-no-tool-control.yaml:23` | 中 | 成立 | 二 |
| E1 | 远端超大文件导致会话卡死 | `e2b_session_sync.py:412` | 高 | 成立 | 二 |
| E2 | LRU 保护期短于最长执行时间 | `e2b_sandbox_backend.py:455` | 中 | 成立 | 二 |
| E3 | 同步失败被降级为成功 | `bash_sandbox.py:582` | 中 | 成立 | 二 |
| U1 | 兜底片段行号从 1 开始 | `ToolPreviewPanel.tsx:232` | 中 | 成立 | 三 |
| U2 | 编辑/写入 chip 丢掉 diff 入口 | `toolPreviewSource.ts:278` | 中 | 成立 | 三 |
| U3 | `useMemo` 依赖未使用的 `arg` | `ReadToolCall.tsx:64` | 低 | 成立 | 三 |
| U4 | 每帧重建行数组，缓存失效 | `ReadInlineContent.tsx:93` | 低 | 成立 | 三 |
| U5 | `intent=file` 下 `text` 分支不可达 | `ChatView/index.tsx:957` | 低 | 成立 | 三 |
| U6 | 样式 token / cursor / 描述残留 | `global.css`、`global-legacy.css`、`toolCatalog.ts` | 低 | 成立 | 三 |
| P1 | `transform_data` 不校验 `measure_type` | `cute_analysis_ops.py:34` | 低 | 成立 | 三 |
| P2 | 常量 measure 列被删后 `KeyError` | `cute_analysis_ops.py:124` | 中 | 成立 | 三 |
| P3 | 占比总和为 0 产生 `inf/NaN` | `cute_analysis_ops.py:41` | 低 | 成立 | 三 |
| P4 | 显著性可能为 `NaN` | `cute_insights.py:219` | 中 | 成立 | 三 |
| P5 | `constract` 拼写错误 | `cute_data_model.py:203` | 低 | 成立 | 三 |
| P6 | checklist 约 100 行死代码 | `checklist.py:3` | 低 | 成立 | 三 |
| P7 | 京东评论脚本多处健壮性问题 | `jd_review_collector_drission_5cols.py` | 高 | 成立 | 三 |
| H1 | 根目录临时产物 | `$null`、`test.bustub` 等 | 中 | 成立 | 一 |
| H2 | `.ocr-review` / `.smoke` / Playwright 快照未忽略 | `.gitignore` | 低 | 成立 | 一 |
| X1 | `provider_state_json` 未写入 insert | `llm_invocation_ledger_mapper.xml` | — | 误报 | — |
| X2 | `LlmProviderStateMap` 缺 `deleted` | 同文件 | — | 误报 | — |
| X3 | `Timeline` memo 漏回调 | `Timeline.tsx:389` | — | 死路径 | — |
| X4 | 兜底内容“无条件覆盖整文件” | `ToolPreviewPanel.tsx:232` | — | 基本不可达 | — |
| X5 | 会话导航索引错位 | `conversationNavigator.ts:136` | — | 待复现 | — |
| X6 | `schema.sql` 缩进不一致 | `schema.sql:295` | — | 仅格式 | — |

## 5. 批次一：安全与迁移

### S1. `code_execution` 请求体改为显式白名单

**现象**：`request` 从模型参数整包复制，只删 `intent` / `memoryBytes`；
技能库目录只在可用时覆盖写入，不可用时模型夹带的值会漏到远端。

**根因**：请求体构造方式是“复制全部，再删已知字段”，不是“只放允许字段”。

**修法**：

1. 在 `CodeExecutionTool` 中改为 `new LinkedHashMap<>()` 显式构造；
2. 只放：`requestId`、`sessionId`、`ownerKey`、`workspaceRoot`、`permissionProfile`、
   `disabledSkillNames`、`source`、`workspaceFile`、`timeoutSeconds`、`skillLibraryRoot`；
3. `skillLibraryRoot` 只由服务端写入，模型提供的同名键一律丢弃；
4. 顺手丢弃 `fileNames`、`importTier`、`resetWorkspace` 等历史键。

**验证**：

- 新增单测：模型参数带 `skillLibraryRoot=/etc`，断言发往远端的 JSON 中该字段等于服务端目录或不存在；
- 新增单测：模型参数带未知键，断言不会出现在请求体。

### S2. `get_data` 路径先规范化再检查

**现象**：`outputPath="./skills/x.csv"` 能绕过 `skills/` 守卫，最终写进全局技能库。

**根因**：守卫检查原始字符串，实际解析会剥掉开头的 `./`。

**修法**：

1. 新增一个内部方法 `normalizeOutputPath(String)`：`\` 转 `/`，循环剥掉 `./`；
2. 用规范化后的值判断 `skills` / `skills/`；
3. 调用 `resolveWritablePath` 后，再断言结果在会话工作区根目录下；
4. 把 `resolveOutputPath` 的检查和使用统一到同一个变量。

**验证**：

- `GetDataToolTest` 新增 `./skills/x.csv`、`././skills/x.csv`、`skills\\x.csv` 三个用例，均返回参数错误；
- 新增 `sales/./out.csv` 正常通过的对照用例。

### S3. Plan 模式拦 `get_data`

**现象**：`get_data` 会生成 CSV，但 `PlanModeToolPolicy.MUTATING` 里还是已下线的 `data_analysis`。

**修法**：

1. `MUTATING` 删除 `"data_analysis"`，加入 `GetDataTool.TOOL_NAME`；
2. 补一条单测：plan 模式调用 `get_data` 被拒绝，提示退出 plan mode。

### M1. 空白名单不再等于“全部允许”

**现象**：迁移把白名单删成 `[]` 后，`parseToolSet` 返回 `null`，`allowsAllTools()` 返回 true。

**根因**：`[]` 和“未配置”在解析层没有区分。

**修法**：

1. `SubAgentDefinitionRepository.parseToolSet`：
   - `null` / 空白 → `null`（未配置）；
   - `[]` → 空 `LinkedHashSet`（明确没有工具）；
2. `SubAgentDefinition.allowsAllTools()` 保持“只有 `null` 或包含 `*` 才允许全部”；
3. 迁移脚本里 `UPDATE` 增加 `AND JSON_LENGTH(tools) > 0`，避免把空数组写回库；
4. 补单测：`[]` → `allowsAllTools()` 为 false。

### M2. 迁移补 forward-only 变更

**现象**：`data.sql` 用 `INSERT IGNORE`，老库不会拿到新白名单和新提示词；迁移只删旧名。

**修法**：

1. 在 `20261124_remove_retired_tools.sql` 末尾追加幂等 UPDATE：
   - 给 `data-analyst` 追加 `get_data`（`JSON_CONTAINS` 判断避免重复）；
   - 更新 `data-analyst`、`doc-writer` 的 `system_prompt`、`when_to_use`，内容与 `data.sql` 保持一致；
2. 提示词内容不要手写第二份：从 `data.sql` 的同一段文本生成，或在迁移里用变量拼接；
3. 数据量小，直接整段 `UPDATE` 即可，不需要存储过程。

**验证**：

- 在空库上执行 `data.sql` + 迁移，与只执行 `data.sql` 的结果一致；
- 在旧库快照上执行迁移，`data-analyst` 的 `allowed_tools_json` 同时包含 `get_data` 且不含 `data_analysis`。

### M3. 补全退休名单

**修法**：`retired_tools` 数组补 `get_html_canvas_guide`、`data_analysis`。

### M4. 分离游标 `done` 标志

**修法**：在 `read_loop` 里，`IF done = 1 THEN LEAVE read_loop` 之后立即 `SET done = 0`，
让只有真正的 `FETCH` 失败才能结束循环；或者把内层 `SELECT ... INTO` 放进独立 `BEGIN ... END` 块，
使用独立的 `CONTINUE HANDLER`。

### M5. `JSON_SEARCH` 精确匹配

**修法**：

```sql
IF JSON_CONTAINS(tools, JSON_QUOTE(retired)) THEN
    SET tool_path = JSON_UNQUOTE(JSON_SEARCH(tools, 'one', retired));
ELSE
    SET tool_path = NULL;
END IF;
```

### H1 / H2. 先清临时产物

**修法**：

1. 删除：`$null`、`test.bustub`、`META-INF/spring.factories`、
   `Cute-agent-api/scripts/.classpath-probe.txt`、`Cute-agent-types/scripts/.classpath-probe.txt`、
   `scripts/.classpath-probe.txt`、`evals/agent/.run/task-review.pid`；
2. 删除或忽略：`ui/.playwright-cli/`、`cute-tool/.smoke/`；
3. `.gitignore` 增加：`.ocr-review/`、`.playwright-cli/`、`.smoke/`、`$null`、`test.bustub`；
4. `jd_review_collector_drission_5cols.py` 如果只是本地脚本，不提交；如果要保留，按 P7 修完再提交。

## 6. 批次二：状态、配置与测试

### D1. `ApiMode` 旧值比较改用宽松解析

**现象**：`normalizeApiMode` 用 `parseStrict`，但唯一调用方是“比较库里的旧值”；
旧值非法时会在写库之后抛异常，导致接口报失败、缓存不刷新。

**修法**：

1. `normalizeApiMode` 改回 `ApiMode.fromValue(value).value()`，只用于比较；
2. `assertApiContract` 继续用 `parseStrict`，负责拦截非法新值；
3. 补单测：库中旧值为 `openai`，更新其他字段不抛异常。

### D2. 探测结果与端点绑定

**现象**：`preserveProbeResult` 无条件保留旧结果，换 `apiId` / `modelId` 后仍是 `PASSED`。

**修法**：

1. `preserveProbeResult` 接收 `command` 或目标配置，比较 `apiId`、`modelId`；
2. 任一变化 → `NOT_CHECKED`、`probeAt=null`、`probeError=null`；
3. 都不变 → 保留旧值；
4. 补单测：换 `apiId` 后状态为 `NOT_CHECKED`；只改名称时保留 `PASSED`。

### D3. 取数上限与截断标记

**现象**：配置 20000，`JdbcDialect` 把 `setMaxRows` 也钳到 10000；`truncated` 按 20000 计算，报 false。

**修法**：

1. `JdbcDialect.createStatement` / `createPreparedStatement` 增加独立的 `maxRows` 参数；
2. `fetchSize` 继续限制在 10000，`setMaxRows` 允许到 `HARD_MAX_RESULT_ROWS`；
3. `JdbcDataProvider` 调用时把 `request.getLimit()` 同时传给两者；
4. `GetDataTool.truncated` 用“实际返回行数 >= 生效上限”判断；
5. 补单测：limit=20000 时 `setMaxRows(20000)`；返回 20000 行时 `truncated=true`。

### D4. `TodoWrite` 持久化失败必须返回失败

**修法**：

1. `SessionTaskListStore.replaceAll` 返回 `ReplaceResult`（列表 + `persisted` 标志），或增加 `lastPersistFailed()`；
2. 回滚内存后，`TodoWriteTool` 检测到失败 → `ToolResultPayload.failureFrom("Todo 持久化失败，已回滚", detail)`；
3. 补单测：持久化抛异常时，工具返回 failed，且 `list()` 等于旧列表。

### D5. `get_data` 失败信息保留错误码和建议

**修法**：`ToolObservationFormatter` 的 `isSimpleFailureDetail` 分支里，除了 `message`，
再读 `errorCode` / `suggestion`，输出格式：

```
Error: <code>: <message>
suggestion: <suggestion>
```

补 `ToolObservationFormatterTest` 用例。

### D6. MCP 关闭失败保留日志

**修法**：`McpClientRuntime` 加 `@Slf4j`，三个 `catch (Exception ignored)` 改为记录
`warn`，带上 `mcpId`、关闭阶段、异常消息，仍然不向上抛。

### D7. 长参数日志先取尾部再脱敏

**修法**：

```java
String tail = StringUtils.right(normalizedArguments, ToolArgumentPreviewSanitizer.DEFAULT_MAX_LENGTH);
String sanitized = ToolArgumentPreviewSanitizer.sanitize(tail);
log.warn(..., StringUtils.right(sanitized, 120));
```

### C1. 生产 `tool_list` 移到正确层级

**修法**：`application-prod.yml` 把 `task.tool_list` 改为 `tool_list`（与 `autobots.autoagent` 同级），
或删除该键，由 `AgentToolCollectionFactory` 的默认值接管。二选一，不保留死配置。

### C2. PlanSolve 白名单补 `get_ui_components`

**修法**：`application-prod.yml` 的 `plan-solve-main-tool-list` 末尾补 `get_ui_components`，
与 `CuteConfig` 默认值保持一致。

### C3. 管理端工具目录改为注册表派生

**修法**：

1. 首选：`SubAgentDefinitionAdminController#toolCatalog` 从 `AgentToolCollectionFactory` 已注册的工具名生成；
2. 如果暂时不能注入工厂，则手工删除 `data_analysis`、补 `get_data`，并加注释说明必须与工厂同步；
3. 补一条测试：目录里的每个名字都能在测试工具池中找到。

### C4. 清理延迟工具名单

**修法**：`LocalToolDeferralPolicy` 删除 `DataAnalysisTool.TOOL_NAME`；
`PlanModeToolPolicy` 删除 `"data_analysis"`（已在 S3 处理）。

### C5. 评测用例补违规工具

**修法**：`10-no-tool-control.yaml`、`20-no-artifact-control.yaml` 的 `forbiddenTools`
补 `code_execution`、`get_data`；再补 `workspace_write`、`document_generate` 等可能生成产物的工具。

### E1. E2B 下载路径加大小保护

**修法**：

1. `_recover_remote_changes` / `apply_remote_changes` 下载前读取远端快照里的 size；
2. 超过 `E2B_SYNC_MAX_FILE_BYTES` → 跳过下载，写入 `result.warnings`，不抛异常；
3. 本地后端保留原有限制；远端文件不再把会话卡死；
4. 补单测：远端 500MB 文件只产生 warning，下一次 `snapshot_local_files` 不失败。

### E2. LRU 保护窗口覆盖最长执行

**修法**：

```python
protect_sec = max(_CONTEXT_LRU_PROTECT_SEC, self._timeout_seconds + 30.0)
```

补单测：timeout=600 时，60 秒内的上下文不会被淘汰。

### E3. bash 同步失败不再伪装成功

**修法**：`apply_remote_changes` 的 `except WorkspaceSyncError` 只处理 `result.conflicts`；
真正的 `WorkspaceSyncError` 重新抛出，或把结果标记为 `failed` 并带上错误码。

## 7. 批次三：清理、UI 与脚本

### U1. 兜底片段显示真实行号

**修法**：

1. `toolPreviewSource.ts` 的 read `intent=file` 分支补 `startLine: result.startLine ?? parseReadStartLine(arg)`；
2. `ToolPreviewPanel` 的 `fallbackContent` 分支改用 `SnippetCodeView`，传入 `startLine`、`tone="read"`；
3. 调整渲染顺序：`loading` → `data` → `error` → `fallback` → `unavailable`，
   只有整文件确实拿不到时才显示兜底。

### U2. 编辑/写入 chip 保留 diff 入口

**修法**：`buildToolPreviewSource` 中，`intent === "file"` 只对 read 生效；
edit / write 仍然返回 patch source。这样文件不在产物里时，至少还能看 diff。

### U3. `ReadToolCall` 依赖清理

**修法**：`useMemo` 依赖数组删除 `arg`；如果确实需要 `arg`，把 `parseReadStartLine(arg)` 移进回调。

### U4. `ReadInlineContent` 行数组 memo

**修法**：

```ts
const lines = useMemo(
  () => code.split("\n").map((line) => ` ${line}`),
  [code]
);
```

### U5. `ChatView` 死分支

**修法**：`intent === "file"` 时只判断 `source.type === "file"`；
如果保留 `text` 判断，加注释说明是防御性兼容。

### U6. 样式与描述清理

**修法**：

1. `--ease-tick` 要么在 `TurnNavigatorMarks` 使用 `var(--ease-tick)`，要么删除声明；
2. `.kimi-inline-diff-expand` 补 `cursor: pointer`；
3. `transition: color 150ms ease-out` 改为 `var(--duration-press) var(--ease-out)`；
4. 删除无消费者的 `--color-diff-added` / `--color-diff-removed`，或加注释标记保留；
5. `toolCatalog.ts` 的 `base-data-analysis` 描述改为只讲 `data_analysis`；
6. `codeViewerSource.buildFileCodeViewerSource` 委托给 `buildReadCodeViewerSource({ path })`。

### U7. 抽取 `useShikiTokens`（可选）

**修法**：把 `SnippetCodeView`、`ReadInlineContent`、`EditInlineDiffContent` 的
tokenize effect 和 `MAX_HIGHLIGHT_CHARS` 抽成共用 hook / 常量。
本项不阻塞功能，放在批次三最后做。

### P1. `transform_data` 校验 `measure_type`

**修法**：在 `cute-tool` 和 `runtime/skills` 两份 `analysis_ops` 中都加：

```python
if measure_type not in {"quantity", "ratio"}:
    raise ValueError("measure_type 只支持 quantity 或 ratio")
```

### P2. 常量 measure 列

**修法**（二选一，优先第一种）：

1. `DataModel.validate_data` 不再删除 `measure` 列；
2. 或在 `_validate_input` 中前置检查 `df[measure].nunique() < 2`，抛出可读的 `ValueError`。

两份副本同步修改，并补测试：`y = [100, 10, 10, 10]` 返回 `ValueError`，不是 `KeyError`。

### P3. 占比总和为 0

**修法**：`rate` 变换先算 `total`，`total == 0` 时抛 `ValueError`。

### P4. 显著性 `NaN`

**修法**：`OutstandingFirst` / `OutstandingLast` 在 `norm.fit` 后判断
`np.isnan(p_value)` 或 `scale == 0`，回退到 `p_value = 0.05`。

### P5. `constract` 改名

**修法**：改为 `construct_from_data_model`，同步修改两份副本和所有调用点。

### P6. checklist 死代码

**修法**：删除 `checklist_to_dict`、`parse_workflow_checklist`、`parse_rules_checklist`、
`build_checklist_block` 及其只被它们使用的加载路径；如果保留，补 `__all__` 和调用方说明。

### P7. 京东评论脚本

**修法**：

1. 星级图 URL 补 `https:`；
2. 请求失败不写缓存、不吞异常，至少打印一条日志；
3. `chr()` 加 `0 <= code <= 0x10FFFF` 范围检查；
4. 文件名过滤 `\/:*?"<>|` 并截断到 60 字符；
5. 日期正则支持 `YYYY-MM-DD`、`YYYY年M月D日`、`MM-DD`；
6. pandas 读入时把 `编号` 当字符串，`商品名称` 空值单独处理，避免 `1.0` / `nan`。

如果这个脚本不打算提交，直接删除，不进入本批次。

## 8. 明确不做 / 误报

| 条目 | 结论 | 理由 |
|---|---|---|
| `provider_state_json` 未写入 `insertLlmInvocation` | 误报 | 插入发生在调用开始，续接状态在 finish 阶段写入 |
| `LlmProviderStateMap` 缺 `deleted` | 误报 | 该查询只补 `id + providerStateJson`，不复用实体 |
| `Timeline` memo 比较器漏回调 | 不改 | `Timeline` 未接入对话主链路，props 也未传入，属于死路径 |
| `ToolPreviewPanel` 兜底覆盖整文件 | 不改 | 文件在产物里时直接打开文件 tab，兜底路径基本不可达 |
| `conversationNavigator` 索引错位 | 待复现 | 需要空提问/后台唤醒轮次才能触发，先用真实页面验证 |
| `schema.sql` 缩进 | 不改 | 纯格式 |
| 历史遗留的 `data_analysis` 类本身 | 不删 | 类与账本输出暂时保留，只清名单引用 |

## 9. 实施顺序与提交策略

### 提交 1：security + migration

- S1、S2、S3；
- M1–M5；
- H1、H2。

提交信息：`fix(security): 收口工具参数与迁移权限边界`

### 提交 2：state + config + test

- D1–D7；
- C1–C5；
- E1–E3。

提交信息：`fix(runtime): 修正状态一致性、配置名单与沙箱失败语义`

### 提交 3：cleanup + UI + scripts

- U1–U7；
- P1–P7。

提交信息：`fix(ui): 修复预览行号与入口回退，清理死代码和脚本`

> 每个提交只包含本批文件；不 amend、不 rebase、不 push。

## 10. 验证命令

后端（按改动模块选择）：

```powershell
mvn -q -pl Cute-agent-domain -am test
mvn -q -pl Cute-agent-case -am test
mvn -q -pl Cute-agent-infrastructure -am test
mvn -q -pl Cute-agent-trigger -am test
```

前端：

```powershell
pnpm --dir ui test
pnpm --dir ui exec tsc --noEmit
```

Python：

```powershell
python -m pytest cute-tool/tests/test_analysis_ops.py cute-tool/tests/test_bash_sandbox.py
python -m pytest cute-tool/tests/test_e2b_session_sync.py
```

迁移：

```powershell
# 空库：data.sql + 迁移
# 旧库快照：仅迁移
# 断言 data-analyst 同时包含 get_data、且不含 data_analysis
```

## 11. 风险与回滚

| 风险 | 应对 |
|---|---|
| 把 `[]` 改成“空集合”影响现有自定义 Agent | 先在测试库跑一遍；如果有依赖“空即全部”的数据，迁移时显式改成 `["*"]` |
| 请求体白名单漏字段导致远端报错 | 对照 `CodeExecutionRequest` 字段清单逐项核对；先跑现有 `test_direct_code_execution.py` |
| `maxRows` 放开后内存升高 | 保留 `fetchSize` 上限；只放开 `setMaxRows`，并补大结果集测试 |
| UI chip 行为回退不符合新设计 | U2 先按“read 看整文件、edit/write 看 diff”落地，后续再讨论统一交互 |
| 迁移在已有数据上重复执行 | 所有 UPDATE 加 `JSON_CONTAINS` / `WHERE` 幂等条件 |

回滚方式：三个提交分别 revert；迁移脚本保留 `DROP PROCEDURE` 和幂等 UPDATE，
不执行不可逆的 `DROP COLUMN`。

## 12. 待确认

1. `jd_review_collector_drission_5cols.py` 是否要提交？不提交则直接删除，不修。
2. `cute-tool/.smoke/` 是否要保留为团队调试脚本？保留则移入 `scripts/` 并去硬编码，否则删除。
3. `get_data` 的 20000 行上限是否真的需要？如果只是想要“比 500 大”，可以统一到 10000，省掉 D3 的方言改动。
4. 编辑/写入 chip 的最终交互：是“文件名看整文件、展开看 diff”，还是恢复“文件名看 diff”？
   本计划按前者设计、按后者兜底；如果产品上只需要一种，U2 可以进一步简化。
