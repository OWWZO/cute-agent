---
title: 工作区五文件工具审核问题修复计划
type: plan
status: active
owner: wwz
created: 2026-12-22
last_reviewed: 2026-12-22
scope: domain + app + ui + docs
---

# 工作区五文件工具审核问题修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。 尾巴：check-docs 文档验收未实测，跑一遍收尾。

日期：2026-12-22
工作区：`C:\Users\WWZ\orca\workspaces\Cute-agent\zcode-file-tools-parity`
分支：`OWWZO/zcode-file-tools-parity`
基线：`master@8a8e45de`
参考实现：`D:\zcode\zcode\ZCode-main`（2026-12-21 工作快照）
关联计划：`docs/plans/active/2026-12-21-zcode-workspace-file-tools-parity-plan.md`

> 本计划是“工作区五文件工具对齐 ZCode”计划在独立审核后的收口修复方案。
> 它只定义修复方案，不修改代码；实施时按批次落地，不保留旧参数或旧结构兼容链路。

## 0. 一句话结论

五文件工具的核心移植已经成形，但当前不能判定为完成：还有 3 个阻塞项、5 个高严重度项、12 个中低严重度项和一组文档验收失败。
本轮的目标不是继续扩展功能，而是把“取消/超时、解码、流式读、真实路径校验、diff 超时、错误契约、输出 schema、文档事实源”收干净，使实现、测试和文档达到一致且可验收的状态。

用户已经明确拍板：

1. **旧历史数据不迁移，不再管旧数据**：删除历史迁移 SQL、备份/回滚设计和迁移测试；不做运行时兼容读，也不承诺旧会话的旧 `diff` 能完整展示。
2. **`workspace_write` / `workspace_edit` 保留写 `skills/...` 的能力**：这是当前行为，不改代码去禁止；只修正文档和已知漂移描述。
3. **其余审核问题按推荐方案修复**；不统一全局模型可见 envelope，不改 `session_search`、`TaskStop`、`image_generation_tool` 等范围外工具。
4. **Grep 的 `context` 与 `glob` 语义以 ZCode 当前源码为 golden**：不为了“看起来一致”擅自改造 ZCode 的 fallback 行为，差异在契约文档中写清楚。
5. **P7 能力继续后置**：PDF/视频/notebook 解析、`supportsPdf`/`supportsVideo`、Poppler、`gitDiff`/`perf`、冷门编码、图片压缩不算本轮缺陷。

## 1. 背景与审核结论

独立审核确认，五文件工具的核心功能 P0–P6 基本完成，但存在以下不能放行的问题。

### 1.1 阻塞项

| 编号 | 问题 | 当前证据 | 处理决定 |
|---|---|---|---|
| B1 | Grep 没有真正接入取消和超时 | `WorkspaceGrepTool.execute` 调用 `WorkspaceTextSearchEngine.search(request, false)` 时没有传入取消信号；Java fallback 是同步遍历，没有截止时间检查；ripgrep 只有 `waitFor(timeout)`，取消时不能及时终止进程；缺少取消/超时回归测试 | 本轮修复 |
| B2 | ripgrep 输出按 8192 字节分块后分别用 UTF-8 解码 | `WorkspaceTextSearchEngine.StreamCollector` 对每块直接 `new String(chunk, 0, read, UTF_8)`，中文/emoji 跨块会变成乱码 | 本轮修复 |
| B3 | 历史迁移 SQL 会拼错 Grep 文件起点路径 | 旧 `path=src/a.txt`、`matches[].path=a.txt` 会被迁成 `src/a.txt/a.txt` | **直接删除迁移，不再修 SQL** |

### 1.2 高严重度项

| 编号 | 问题 | 当前证据 | 处理决定 |
|---|---|---|---|
| H1 | Read 显式传 `offset/limit` 时仍整文件读入内存 | `WorkspaceReadTool` 在 `limit != null` 时调用 `WorkspaceTextCodec.readText(path, null)`，内部仍 `Files.readAllBytes(path)`，大文件有 OOM 风险 | 本轮改为有界流式范围读取 |
| H2 | `structuredPatch` 的 5 秒 timeout 不是真正可中断超时 | `WorkspaceStructuredPatch` 先同步执行 `DiffUtils.diff(oldLines, newLines)`，只在事后生成 hunk 时检查耗时；大输入会先阻塞再返回 | 本轮改为在 diff 算法内部检查截止时间 |
| H3 | 读路径没有解析真实路径，工作区内 symlink 可逃逸到工作区外 | `WorkspaceService.resolveAllowedPath` 与 `WorkspacePathGuard` 只做 normalize + 前缀比较；写入路径才有 `ensureNoSymlinkBelow` | 本轮补读路径的真实路径校验 |
| H4 | 迁移 SQL 的备份/回滚范围过宽、事务边界不清 | 备份表覆盖未迁移或迁移后被修改的行，最终 UPDATE 才进事务 | **随历史迁移整体删除** |
| H5 | P6 文档验收未通过 | `check-docs.ps1` 返回 exit 1；`file-and-image-tools.md` 仍写文件读取已退役；部署模板残留旧配置；`configuration-catalog.md` 表格被插入小节打断；`workspace-browse-tool-contract.md` 仍有过期描述 | 本轮统一修复 |

### 1.3 中低严重度项

| 编号 | 问题 | 当前证据 | 处理决定 |
|---|---|---|---|
| M1 | Read state 的 `offset/limit` 使用 `Integer` | 模型允许的最大安全整数远大于 `2^31-1`，当前 `intValue()` 会截断或碰撞 | 改为 `Long` |
| M2 | BOM 行为与 ZCode 不一致 | 当前 Cute 解码时剥离 UTF-8/UTF-16LE BOM，编码时再额外补回；ZCode 当前实现把 BOM 保留在内容中并按内容编码 | 对齐 ZCode 当前行为 |
| M3 | Read/Write/Edit/Glob 的部分路径错误丢失结构化信息 | 多处 catch `WorkspaceAccessException` 后只调用 `failResult(e.getMessage())`，没有 `errorCode/suggestion`；Grep 已有结构化错误 | 统一走结构化参数错误 |
| M4 | 缺失文件提示把 cwd 固定写成 `.` | `WorkspaceReadTool.missingFileMessage`、`WorkspaceEditTool.missingFileMessage` 各自拼字符串 | 收敛到统一的 cwd 提示 helper，保持不暴露宿主绝对路径 |
| M5 | Grep 的 `entries` 被重新排序 | `WorkspaceTextSearchEngine.finishResult` 对 content/count entries 再按路径和行号排序；ZCode 保留搜索引擎返回顺序 | 本轮修复 |
| M6 | Java fallback 正则语义与 ripgrep/JS 不一致且没有能力边界说明 | Java `Pattern` 接受 lookahead、部分 inline flag，ripgrep Rust regex 不接受；当前主要靠测试隐式证明引擎不同 | 文档明确边界并补诊断测试；不强行模拟 Rust regex |
| M7 | 文档说禁止写 `skills/`，代码实际支持写虚拟 `skills/...` | `WorkspaceService.resolveWritablePath` 通过 `SkillVirtualPaths.tryResolve` 映射到 skill 库，`SkillVirtualPathWorkspaceTest` 也保护该行为 | **保留代码行为，只改文档和已知漂移** |
| M8 | Grep `glob` 拆分和 `context` 优先级在计划、代码、ZCode 之间存在冲突 | ZCode `addRipgrepContextArgs`：`context !== undefined` 时只传 `-C` 并返回，忽略 `-A/-B`；Java fallback 的 `createGlobMatcher` 匹配整个 `glob`，ripgrep 路径才按空白/逗号拆分 | 以 ZCode 当前源码为 golden，代码、测试、文档统一 |
| M9 | 迁移测试只检查 SQL 字符串包含关系 | `WorkspaceToolResultContractMigrationSqlTest` 没有真正执行迁移 | **随迁移删除** |
| M10 | 输出 schema 偏松，旧图片迁移还多写了字段 | `ToolOutputSchemas.obj()` 没有 `additionalProperties: false`；旧图片迁移结果曾多写 `filePath` | 迁移删除后，给输出 schema 加业务字段白名单校验 |
| M11 | `tool-contract-baseline.json` 带 WebSearch 范围外变化 | 基线中的 WebSearch hash 已变化，原因与本次工作区工具无关 | 单独核对/说明，不把范围外变化混入工作区工具修复 |
| L1 | 迁移 SQL 的 hunk 头匹配和旧图片迁移字段不严 | 迁移逻辑自身问题；旧图片迁移额外字段 | **随迁移删除** |
| L2 | Glob 同 mtime tie-break 使用 `String.compareTo` | ZCode 使用 `localeCompare` | 统一路径比较器语义，并加同名/大小写测试 |
| L3 | `AbstractWorkspacePathTool.requireWritablePath` 是无人调用的旧辅助方法 | 当前五工具走 `requireFilePath` | 删除死代码，保留仍在使用的 `requireAllowedPath`/`requireFilePath` |

### 1.4 审核未列为缺陷、本轮不做的事

- P7 的 PDF/视频/notebook 解析、`supportsPdf`/`supportsVideo`、Poppler、`gitDiff`、`perf`、冷门编码检测表/别名、图片自动缩放和压缩。
- 全局模型可见输出 `{ok, tool, data, error}` envelope 统一；账本和前端现有协议保持不动。
- `session_search`、`TaskStop`、`image_generation_tool` 等范围外工具。
- 旧历史数据的迁移、备份表、回滚脚本、运行时兼容读。
- 工具命名全局改造；五工具继续使用 `workspace_*`。

## 2. 本轮目标与非目标

### 2.1 目标

1. Grep 在 Java fallback 和 ripgrep 两条路径都能响应取消和超时，并且不留下僵尸进程或悬挂线程。
2. ripgrep 输出跨字节块解码正确，中文和 emoji 不损坏。
3. Read 对显式 `offset/limit` 使用流式范围读取，大文件不会整文件读入内存；大整数 offset/limit 不截断、不碰撞。
4. Write/Edit 的 `structuredPatch` 超时能够在算法内部中止，超时返回空数组而不是半截 patch。
5. 读路径的真实 symlink 目标不能逃出允许根；写路径继续拒绝 symlink；虚拟 `skills/...` 的读写边界保持当前产品决定。
6. Grep 的 entries 顺序、context 优先级、fallback glob 语义与 ZCode 当前源码对齐；正则能力边界在工具契约和文档中写明。
7. 五工具失败输出保留稳定的 `errorCode`、`message`、`suggestion`；输出 schema 对业务字段严格，不再允许任意字段混入。
8. 删除历史迁移产物和全部文档引用，避免后续 Agent 继续误以为存在历史数据迁移承诺。
9. 五工具契约文档、配置文档、测试地图、已知漂移和部署模板与代码一致；`check-docs.ps1` 通过。

### 2.2 非目标

- 不新增旧参数别名，不恢复 `path/start_line/line_count/regex/case_sensitive` 等旧入口。
- 不新增运行时旧历史结构兼容读；旧历史数据损坏或展示不完整由用户接受。
- 不引入新的外部依赖或 Node sidecar；继续使用 JDK、`java-diff-utils` 和随应用打包的 ripgrep。
- 不修改 `ToolResultPayload` 既有账本协议，不改变前端工具卡现有数据结构。
- 不为了“五个工具全量一致”实现 P7 功能。

## 3. 成功标准

满足以下条件才可判定本计划完成：

1. `WorkspaceGrepTool` 声明取消策略，调用链传入取消/截止时间；Java fallback 和 ripgrep 都有取消、超时回归测试。
2. ripgrep stdout/stderr 使用流式字符解码；跨 8192 字节边界的中文/emoji 测试通过。
3. Read 显式 `limit` 不执行无界 `Files.readAllBytes`；大文件范围读取测试通过；`offset/limit` 超过 `Integer.MAX_VALUE` 时行为正确。
4. `WorkspaceStructuredPatch` 超时不依赖事后检查，测试能证明超时输入快速返回空数组。
5. 读路径 symlink 越界测试被拒绝；工作区内正常文件、`skills/...` 读写测试保持通过。
6. Grep context、glob、entries 顺序和 ZCode golden 行为一致，相关旧测试按新语义更新而不是保留错误断言。
7. Read/Write/Edit/Glob 的路径/访问失败都有结构化错误码和建议；输出 schema 对未知业务字段失败。
8. 历史迁移 SQL、迁移测试及其文档引用全部删除；`20261221_ai_client_model_supports_image.sql` 保留。
9. 相关 Java/UI 测试、构建和 `scripts/check-docs.ps1` 通过；最终文档检查满足 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 4. 实施批次

> 实施顺序固定为 1 → 2 → 3 → 4。阻塞项未清零前，不开始大范围文档润色或无关清理。

### 批次 1：阻塞项——Grep 取消/超时、ripgrep 解码、删除历史迁移

#### 1.1 Grep 接入真实取消与超时

当前问题：

- `WorkspaceGrepTool.execute(input, context)` 把 `context` 丢掉，只调用 `WorkspaceTextSearchEngine.search(request, false)`。
- `WorkspaceTextSearchEngine.search` 没有接收取消信号或截止时间。
- `runProcess` 只执行 `process.waitFor(timeoutMs, MILLISECONDS)`，等待期间无法响应 run 取消。
- Java fallback 的 `walkFileTree`、文件读取和逐行正则匹配没有取消点。
- 工具契约没有声明 Grep 支持取消。

修复设计：

1. 在 `WorkspaceTextSearchEngine` 内部引入一个轻量的搜索控制对象，至少包含：
   - `BooleanSupplier cancelled`；
   - `long deadlineNanos` 或等价的可注入截止时间；
   - 统一的 `check()`，取消时抛 `SearchException("grep_cancelled", ...)`，超时时抛 `SearchException("grep_timeout", ...)`。
   不需要把整个 `AgentContext` 塞进搜索引擎，保持引擎只关心“搜索是否还能继续”。
2. `WorkspaceGrepTool` 在执行前先检查 `context.isRunCancelled()`；把 `context.isRunCancelled()` 包装为取消信号传入搜索引擎。工具契约补上 `ToolCancellationPolicy.supported(Cleanup.BEST_EFFORT, "Grep 已取消")`。
3. `WorkspaceTextSearchEngine.runProcess`：
   - 使用同一个截止时间，不再把超时只放在 `waitFor` 的最后一个参数上；
   - 使用短间隔轮询或结合 `context.registerRunAbort` 的进程销毁钩子；
   - 取消时 `process.destroyForcibly()`，等待进程退出并关闭 stdout/stderr 流，抛 `grep_cancelled`；
   - 超时时同样 `destroyForcibly()`，等待退出后抛 `grep_timeout`；
   - 在 finally 中注销 abort hook，避免 run 生命周期持有进程引用。
4. Java fallback：
   - `collectCandidates` 的目录 visitor 和 `visitFile` 定期调用 `control.check()`；
   - 每个候选文件读取前后调用 `control.check()`；
   - 单行、多行和 `onlyMatching` 循环中按固定步数调用 `control.check()`；
   - 取消/超时直接中断搜索，不返回半截结果。
5. `WorkspaceGrepTool` 的异常处理把 `grep_cancelled`、`grep_timeout` 映射成带 `errorCode`、`message`、`suggestion` 的 `argumentError`，不要只返回笼统的 `workspace_grep execute failed`。

测试与验收：

- `WorkspaceTextSearchEngineTest` 增加确定性取消测试：注入立即/条件取消的 `SearchControl`，验证 Java fallback 返回 `grep_cancelled` 且不继续扫描。
- 增加 Java fallback 超时测试：注入极短截止时间，验证返回 `grep_timeout`。
- 增加 ripgrep 进程控制测试：通过可注入的进程启动/等待层或可控 fake process，验证取消和超时都会调用 `destroyForcibly` 并快速返回；正常 ripgrep 搜索仍然通过。
- 增加工具层测试，验证失败 payload 含稳定 `errorCode/suggestion`。
- 不在 Agent 逻辑线程上调用 `Thread.interrupt`；只通过取消信号和进程销毁实现，符合项目 Stop/settlement 约束。

#### 1.2 ripgrep 输出改为流式 UTF-8 解码

当前问题：

- `StreamCollector` 每次读 8192 字节后单独解码，UTF-8 多字节字符跨块时会被截断。
- stdout 和 stderr 都受影响，尤其 JSON 内容中的中文标题、路径和 emoji。

修复设计：

- 用 `InputStreamReader`（明确 UTF-8）或 `CharsetDecoder` 做增量解码，不再对每个字节块单独 `new String(...)`。
- 保持 stdout/stderr 分别收集，进程结束后等待读取线程完成，再返回完整字符串。
- 保留现有超时/取消时的流关闭逻辑，确保进程被终止时读取线程不会永久阻塞。

测试与验收：

- 构造一个匹配结果，使 UTF-8 多字节字符正好跨越 8192 字节边界；ripgrep 路径和流式读取器单测都要验证输出文本和 JSON 解析正确。
- 增加中文路径、emoji、stderr 中文字符的测试。

#### 1.3 删除历史迁移方案

用户决定：旧历史数据不再迁移、不再关心，直接删除迁移产物，不做兼容读。

具体动作：

1. 删除：
   - `Cute-agent-app/src/main/resources/db/migrations/20261221_workspace_tool_result_contract_migration.sql`
   - `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/WorkspaceToolResultContractMigrationSqlTest.java`
2. 不新增备份表、回滚脚本、迁移测试或旧数据修复逻辑。
3. 保留 `Cute-agent-app/src/main/resources/db/migrations/20261221_ai_client_model_supports_image.sql`，它是模型能力字段迁移，不是历史工具结果迁移。
4. 在所有相关文档中明确：
   - 旧历史工具结果不做迁移；
   - 前端/后端不做旧 `path/start_line/line_count/matches/diff/patch` 兼容读；
   - 旧会话的旧 diff 可能无法按新结构完整展示，这是已接受的取舍。

验收：

- 全仓搜索 `20261221_workspace_tool_result_contract_migration`、`WorkspaceToolResultContractMigrationSqlTest`、迁移备份表名、历史迁移说明，结果不得再出现在当前契约和测试中。
- 不再修改或验证旧历史 SQL 的路径拼接、hunk 头匹配、图片 `filePath` 迁移等问题；这些问题随迁移文件一起消失。

### 批次 2：高严重度——Read 流式范围读取、diff 真超时、读路径 symlink、文档主链路

#### 2.1 Read 显式 `offset/limit` 流式读取

当前问题：

- `WorkspaceReadTool` 读取时，`limit != null` 传入 `maxBytes = null`，`WorkspaceTextCodec.readText` 内部 `Files.readAllBytes(path)`，大文件直接占满内存。
- 现有 `offset/limit` 校验是 `Long`，但切片和 read-state 仍转成 `Integer`，超过 `Integer.MAX_VALUE` 会截断。

修复设计：

- 在 `WorkspaceTextCodec` 增加文本范围读取能力，行为参考 ZCode `text-range-reader.ts`：
  1. 文件不超过快速路径阈值（建议沿用 ZCode 的 10MB）时，允许读取完整字节后解码并切片；
  2. 超过阈值时，按块流式读取，使用增量 `CharsetDecoder`，按 `\n` 切行并保留跨块 carry；
  3. 只缓存选中的行，不把全文或所有行留在内存；
  4. 从文件头部探测编码（建议 4096 字节，沿用 ZCode 当前实现），支持 UTF-8、UTF-16LE、GB2312、GBK、GB18030；
  5. 同时统计总行数、选中行数、实际读取字节数、原换行风格和编码；
  6. 保留当前 `offset=0` 在输出中 `startLine=0` 的边界语义，不因内部类型改动而漂移。
- `WorkspaceReadTool`：
  - 显式传 `limit` 时不套整文件 256KB 上限，但仍受 25,000 token 估算上限约束；
  - 默认整文件读取仍保留 256KB 上限，防止默认读大文件直接进入慢路径；
  - `bytesRead` 返回本次范围读取实际读取的字节数，不再无条件等于 `sizeBytes`；
  - `offset/limit` 全程使用 `long` 计算，不对 `long` 调 `intValue()`。
- `WorkspaceTextCodec` 的错误继续区分 `too_large`、`unsupported`、IO 错误，并映射为结构化工具错误。

测试与验收：

- 创建超过快速路径阈值的文本文件（覆盖中文 UTF-8 和 GBK），用小范围 `offset/limit` 读取，验证内容、`totalLines`、`startLine`、`numLines`、`bytesRead` 正确。
- 验证 UTF-8 多字节字符、CRLF 和 GBK 双字节字符跨越流式块边界时不乱码。
- 验证 `offset/limit` 大于 `Integer.MAX_VALUE` 时不会溢出，文件较短时按当前契约返回空范围/提示。
- 保持现有 `WorkspaceReadDedupTest`、`WorkspaceReadStateCrossTurnTest` 通过。

#### 2.2 `WorkspaceStructuredPatch` 真可中断超时

当前问题：

- `WorkspaceStructuredPatch.create` 同步调用 `DiffUtils.diff(oldLines, newLines)`，5 秒检查只在 hunk 组装循环中发生。
- 大文本或对抗性输入会在 `DiffUtils.diff` 内部长时间运行，无法在 5 秒时返回。

修复设计：

- 使用 `java-diff-utils` 已提供的 `DiffAlgorithmListener`：
  - 在 `diffStep` 中检查 deadline 和线程中断；
  - 超时或取消时抛出内部受控异常，终止 Myers 计算；
  - `WorkspaceStructuredPatch.create` 捕获该异常并返回空数组。
- 保留现有的输入长度上限、异常兜底、3 行上下文、1-based 行号和空数组降级规则。
- 不在外部线程里跑不可终止的 diff，也不使用可能残留后台计算的做法。
- 文档中把“超时在 diff 计算过程中检查”写清楚，不再描述为事后统计。

测试与验收：

- 增加可注入超时/监听器的测试，验证超时输入不会等待完整 diff 计算，返回空数组。
- 保留现有 `WorkspaceStructuredPatchTest` 的小 diff、插入、删除、无尾换行和超长输入测试。
- 验证正常 diff 的 hunk 结构不变；不要求与 npm diff 逐字节一致。

#### 2.3 读路径真实路径与 symlink 防逃逸

当前问题：

- 读路径（Read/Glob/Grep/List 的允许路径解析）只做 `toAbsolutePath().normalize()` 和根前缀比较。
- 工作区内 symlink 指向工作区外时，`Files.readAllBytes`/目录遍历会跟随目标，绕过根边界。
- 写入路径有 `ensureNoSymlinkBelow`，但读路径没有等价校验。

修复设计：

- 在 `WorkspacePathGuard` / `WorkspaceService` 中把“允许根校验”和“真实路径校验”收敛：
  1. 对已存在的读目标，使用 `toRealPath()` 解析真实路径；
  2. 允许根也按真实路径（存在时）比较，确保目标真实路径仍在 workspace 或允许的 skill 根内；
  3. 对不存在的目标，解析最近的已存在父目录的真实路径后再校验，避免通过父目录 symlink 逃逸；
  4. 虚拟 `skills/...` 路径映射到 skill 库后也执行同样的真实路径校验；
  5. 展示路径仍使用 `toAgentVisiblePath` 的工作区相对路径或 `skills/...`，不把宿主真实路径暴露给模型。
- 读路径策略：目标真实路径越出允许根时拒绝；工作区内正常的非越界路径保持可用。
- 写入路径保持更严格的 `ensureNoSymlinkBelow`，不改变写路径拒绝 symlink 的既有安全规则；`skills/...` 虚拟路径继续可写。
- 统一 `WorkspaceAccessException` 的路径错误信息，确保越界、symlink、非法路径能映射到结构化错误。

测试与验收：

- 工作区内文件 symlink 指向工作区外：`workspace_read`、`workspace_glob`、`workspace_grep` 的搜索起点和 `workspace_list` 均应拒绝。
- 工作区内目录 symlink 指向外部目录：遍历和读取都不得跟随。
- 工作区内真实文件仍可读写；`skills/...` 虚拟路径读写通过；`SkillVirtualPathWorkspaceTest` 保持通过。
- 写入通过 symlink 继续拒绝；绝对宿主路径位于允许根外继续拒绝。
- 覆盖“目标不存在但父目录是 symlink”的场景，防止用不存在文件的错误分支绕过检查。

#### 2.4 P6 文档主链路同步

这一步不是简单改几行，而是清理“代码已变、文档仍按旧结论描述”的事实源冲突。

必须更新：

1. `docs/reference/workspace-browse-tool-contract.md`
   - 删除迁移 SQL 和“历史迁移”承诺；
   - 明确 `workspace_write` / `workspace_edit` 可通过虚拟 `skills/...` 写技能库，工作区外宿主绝对路径仍拒绝；
   - 补读路径真实路径/symlink 校验；
   - 补 Grep 取消、超时、`entries` 顺序、Java fallback 正则边界、`context`/`glob` 的 ZCode golden 语义；
   - 补结构化 `errorCode/suggestion` 约束。
2. `docs/architecture/known-drift.md`
   - 删除 `20261221_workspace_tool_result_contract_migration.sql` 迁移说明；
   - 修正“写入禁止 skills/”的过期描述；
   - 登记“旧历史工具结果不做迁移、旧 diff 不保证完整展示”的已接受事实；
   - 保留并校准与 ZCode 的有意差异表。
3. `docs/architecture/workspace-edit-diff-contract.md`
   - 删除“历史账本迁移”整节和备份/回滚说明；
   - 将 diff 超时描述改为算法内检查。
4. `docs/reference/frontend-file-preview-contract.md`
   - 删除历史迁移语句，改为“新结构直接消费；旧历史不迁移、不做兼容读”。
5. `docs/architecture/workspace-and-artifacts.md`
   - 删除历史迁移引用；修正 skills 写入和五工具行为摘要。
6. `docs/reference/file-and-image-tools.md`
   - 把“文件读取已退役”改成当前真实能力：`workspace_read` 支持文本与图片基础能力；PDF/视频/notebook 仍后置并明确失败。
7. `docs/reference/configuration-catalog.md`
   - 修复被“工作区五文件工具配置”小节打断的表格，确保 `autobots.data-agent` 等后续行仍在同一张顶层配置表中；
   - 保留 `max-list-entries`，确认不出现已删除的 `max-read-chars`、`max-glob-results`、`max-grep-matches`、`max-write-chars` 作为当前配置。
8. 部署模板：
   - `docs/dev-ops/ubuntu/server-bundle/templates/application-prod.yml.tmpl`
   - `docs/dev-ops/ubuntu/env/reactor-agent-prod.yml.example`
   删除旧 `max-read-chars`、`max-glob-results`、`max-grep-matches` 配置。
9. 其他引用同步：
   - `docs/reference/database-schema.md`
   - `docs/reference/migration-ledger.md`
   - `docs/reference/tool-contract.md`
   - `docs/reference/test-suite-map.md`
   - `docs/zcode-tool-ui/README.md`
   - `docs/reference/tool-catalog.md`
   - 视需要同步 `docs/README.md`、`docs/COVERAGE-MATRIX.md`

`docs/reference/tool-catalog.md` 应补足五工具的当前入参、出参、错误码与最小示例，不能只有一行摘要；README/COVERAGE 只更新确实受影响的索引，不制造空改动。

### 批次 3：中低严重度——Read state、BOM、错误结构、Grep 语义、输出 schema、清理

#### 3.1 Read state 使用 `Long`

修改范围：

- `WorkspaceFileReadState` 的 `offset`、`limit` 从 `Integer` 改为 `Long`；
- `WorkspaceReadStateStore` 的持久化字段和读取/写入路径改为 `Long`；
- `WorkspaceFileReadState.key` 直接拼接 `long`，不再通过 `intValue()`；
- `WorkspaceReadFreshness.isStrictFullRead` 使用 `Long` 判断；
- `WorkspaceReadTool` 不再调用 `offset.intValue()` 或 `limitInt`。

验收：

- 相同文件、不同大整数 offset/limit 生成不同 read-state key。
- 超过 `Integer.MAX_VALUE` 的合法 JSON 整数不会被截断或与低值碰撞。
- 跨轮 read-state 持久化/恢复测试通过；旧 v2 状态中兼容的数字按数值读取，不新增历史业务兼容逻辑。

#### 3.2 BOM 行为对齐 ZCode

当前 Cute：

- `WorkspaceTextCodec.decode` 对 UTF-8/UTF-16LE 剥离 `\uFEFF`；
- `WorkspaceTextCodec.encode` 用 `byteOrderMark` 标记重新补 BOM；
- `DecodedText` 和 Write/Edit 调用链都携带该标记。

ZCode 当前实现：

- `decodeBufferWithEncoding` 直接按编码解码，BOM 留在内容字符串中；
- `encodeTextContent` 只按内容和编码生成字节，不额外维护 BOM 标记。

修复设计：

- `WorkspaceTextCodec` 检测编码时仍读取 BOM 字节来判断 UTF-8/UTF-16LE；
- 解码后不剥离 BOM 字符；`DecodedText` 不再维护单独的 `byteOrderMark` 字段；
- `encode` 删除额外 `prependBom` 行为，完全按传入内容和编码生成字节；
- Write/Edit 继续保留原编码、换行风格和原子写；编辑时因为原内容本身含 BOM，未触碰 BOM 的局部编辑会自然保留；全量 `workspace_write` 不再凭空补 BOM，这是与 ZCode 对齐后的预期行为；
- Read state 的 content hash 按实际返回内容计算。

验收：

- 更新 `WorkspaceTextCodecTest`：UTF-8 BOM、UTF-16LE BOM、GBK 文件的解码内容、编码、换行和写回字节符合新契约。
- 更新 Write/Edit 相关测试，确认不会重复插入 BOM，也不会因为旧 `byteOrderMark` 字段被误用。

#### 3.3 统一路径/参数错误结构

问题：

- `WorkspaceReadTool`、`WorkspaceWriteTool`、`WorkspaceEditTool`、`WorkspaceGlobTool` 捕获 `WorkspaceAccessException` 后调用 `failResult(e.getMessage())`；
- `readBoolean`、`readOptionalInteger`、`readOptionalLong` 抛出的参数错误也可能丢失 `errorCode/suggestion`；
- Grep 已有 `argumentError`，但仅 Grep 稳定。

修复设计：

- 让 `WorkspaceAccessException` 能携带或映射结构化错误信息（或增加统一映射 helper），至少覆盖：
  - 路径不存在/不是目录/不是文件；
  - 路径越界；
  - symlink 拒绝；
  - 非法通配符路径；
  - 工作区未启用/根未配置；
  - 非法整数/布尔参数；
  - 编码不支持、文件过大。
- 五工具的 `catch (WorkspaceAccessException e)` 统一调用 `argumentError(...)`，返回 `errorCode`、`message`、`suggestion`；不要在 Read/Write/Edit/Glob 里继续使用只带文本的 `failResult`。
- 错误码保持工具前缀稳定，例如 `read_invalid_path`、`write_invalid_path`、`edit_invalid_path`、`glob_invalid_path`、`grep_invalid_path`；具体子原因可放进 message/suggestion。

验收：

- 覆盖路径越界、symlink、把文件当 Glob 目录、把通配符写进 Grep `path`、非法 offset/limit、非法 bool 等错误；
- 断言失败 payload 的 `detail` 中包含 `type=tool_error`、`tool`、`errorCode`、`message`、`suggestion`，不再只有 `Error: ...`。

#### 3.4 缺失文件 cwd helper

- 在 `AbstractWorkspacePathTool` 增加统一的 cwd/缺失文件提示 helper，Read 和 Edit 共用。
- 当前工作区模型对模型暴露的是工作区相对路径，因此 helper 默认输出 `.`（不会暴露宿主绝对目录）；这样未来 cwd 规则调整时只改一处。
- 保留按扩展名/同 stem 查找相近文件名并给出 `Did you mean ...?` 的行为。
- 测试 Read/Edit 缺失文件消息和相似文件名建议。

#### 3.5 Grep 顺序、context、glob 与正则边界

按 ZCode 当前源码作为 golden：

1. **entries 顺序**
   - `WorkspaceTextSearchEngine.finishResult` 不再对 content/count entries 重新按路径排序；
   - 搜索引擎返回什么顺序，就按什么顺序应用 `offset/head_limit` 并输出；
   - `files_with_matches` 继续按 mtime 降序、路径比较器升序；
   - 更新当前测试中依赖“entries 被重排”的断言。
2. **context 优先级**
   - 有效 context = `params.context ?? params["-C"]`；
   - 有效 context 不为空时，只传 `-C <n>`，忽略 `-B`/`-A`（与 ZCode `addRipgrepContextArgs` 一致）；
   - 有效 context 为空时，才解析 `-B` 和 `-A`；
   - Java fallback 的 before/after context 使用同样语义；
   - 更新 `WorkspaceTextSearchEngineTest` 中“后/前上下文覆盖 context”的旧断言，改为 context 优先。
3. **glob 语义**
   - ripgrep 路径按 ZCode `splitRipgrepGlobPatterns`：空白拆分；含 `{}` 的模式整体保留；否则按逗号拆分并 trim；
   - Java fallback 按 ZCode `createGlobMatcher(request.glob())`：整个 `glob` 字符串作为一个模式匹配，不拆顶层逗号/空格；
   - 在契约文档和工具描述中明确这是 ZCode 当前引擎差异，不能宣称两条路径在所有 `glob` 输入上逐字等价；
   - 测试分别覆盖 ripgrep 多模式 glob、brace glob、fallback 整 pattern 行为。
4. **正则能力边界**
   - ripgrep 主引擎走 Rust regex；Java fallback 走 `java.util.regex.Pattern`；
   - 文档明确二者差异（如 lookahead、inline flag 等），不伪造完全一致；
   - 保留/补充诊断测试证明主引擎与 fallback 的行为边界；
   - fallback 编译失败返回 `grep_invalid_pattern`，不抛出未包装异常。

#### 3.6 输出 schema 严格化

问题：

- `ToolOutputSchemas.obj()` 没有 `additionalProperties: false`；
- 当前 validator 支持 `additionalProperties`，但旧图片迁移曾把 schema 外字段塞进成功结果；
- `ToolSchemaNormalizer` 会移除 schema 中的 `additionalProperties`，需要确认它只用于输入 schema，不会破坏内部 output schema 校验。

修复设计：

- 给 `ToolOutputSchemas.obj()` 生成的业务对象加 `additionalProperties: false`；
- 保留传输字段 `tool`/`ok` 作为显式允许的顶层字段（或在校验业务对象前剥离传输字段），不能因为加严 schema 误伤 `ToolResultPayload.okData`；
- 确认 output schema 校验不经过 `ToolSchemaNormalizer`；如果以后共用规范化入口，输出校验必须保留 `additionalProperties`；
- 旧图片迁移已删除，不再为旧迁移结果保留 `filePath` 等 schema 外字段；
- 加测试：未知业务字段（如 image 结果里多余 `filePath`）被拒绝，五工具真实成功输出全部通过其声明的 output schema。

#### 3.7 其他低风险清理

1. **Glob tie-break**：`WorkspaceGlobSupport` 及 Grep 路径比较器统一采用与 ZCode `localeCompare` 对齐的比较语义，不再混用裸 `String.compareTo`；测试覆盖同 mtime、大小写不同和中文路径。
2. **dead code**：删除 `AbstractWorkspacePathTool.requireWritablePath`（无调用方）；保留实际使用的 `requireFilePath`、`requireAllowedPath`、`resolveSearchPath`。
3. **WebSearch baseline**：检查 `Cute-agent-domain/src/test/resources/tool-contract-baseline.json`，确认 WebSearch hash 变化来自既有提交而非本计划；不要在本轮继续静默改它。若最终必须更新基线，在验收说明中单列原因，不混入工作区工具改动。
4. **配置与部署**：确认 `AiAgentWorkspaceProperties` 和 `AiAgentSkillProperties` 不再声明旧上限字段，部署模板和配置文档同步；不重新引入旧配置兼容。

### 批次 4：测试补全与全量验收

#### 4.1 测试补全清单

Domain：

- `WorkspaceTextSearchEngineTest`：取消、超时、跨块 UTF-8、context 优先级、glob 两引擎语义、entries 顺序、lookahead 能力边界。
- `WorkspaceTextCodecTest`：大文件流式范围读取、流式多字节边界、BOM 新语义、编码检测、写回字节。
- `WorkspaceStructuredPatchTest`：真实超时中止、超大输入空数组、正常 hunk。
- `ToolOutputSchemaTest`：严格 `additionalProperties`、五工具真实输出、未知字段拒绝。
- 新增/补充路径与错误结构测试：越界、symlink、非法参数、ReadState long。

App/集成：

- `WorkspaceFileAccessToolTest`、`WorkspaceEditToolTest`、`WorkspaceWriteSyncTest`、`WorkspaceReadDedupTest`、`WorkspaceReadImageLimitTest`、`WorkspaceReadStateCrossTurnTest`、`WorkspaceReadToolRelativePathTest`。
- `SkillVirtualPathWorkspaceTest`、`SkillFileAccessToolTest`：明确虚拟 `skills/...` 可写、越界绝对路径拒绝。
- 删除迁移测试后，`docs/reference/test-suite-map.md` 同步删除其条目，不留下不存在的测试路径。

UI：

- 现有 `toolDiff.test.ts`、`toolPreviewSource.test.ts`、`toolCardModel.test.ts`、`ToolRegistry` 相关测试继续验证 `structuredPatch`、`filePath` 新结构；不新增旧结构兼容读测试。

#### 4.2 验收命令

先在 `C:\Users\WWZ\orca\workspaces\Cute-agent\zcode-file-tools-parity` 运行：

```powershell
# 领域层定向测试
mvn test -pl Cute-agent-domain -am -DskipTests=false `
  -Dtest=WorkspaceTextCodecTest,WorkspaceStructuredPatchTest,WorkspaceTextSearchEngineTest,ToolOutputSchemaTest

# 应用层相关工具测试
mvn test -pl Cute-agent-app -DskipTests=false `
  -Dtest='Workspace*Test,SkillVirtualPathWorkspaceTest,SkillFileAccessToolTest'

# UI 定向测试（至少覆盖 diff 和工具卡）
pnpm --dir ui test -- src/components/Dialogue/tools/toolDiff.test.ts `
  src/components/Dialogue/tools/toolPreviewSource.test.ts `
  src/components/Dialogue/tools/toolCardModel.test.ts
pnpm --dir ui lint

# 文档验收
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1

# 代码差异检查
git diff --check
```

如果当前环境可运行完整模块测试，再补跑：

```powershell
mvn test -pl Cute-agent-domain -am -DskipTests=false
mvn test -pl Cute-agent-app -DskipTests=false
```

#### 4.3 文档验收收口

当前 `scripts/check-docs.ps1` 还报告 10 个 broken code anchors 和 34 个 broken local links，主要包括：

- `docs/reference/api-catalog.md` 指向不存在的 `docs/reference/shell-session-contract.md`；
- `docs/reference/browserstack-capability-boundary.md` 指向尚未拉取的 `Cute-BrowserStack` 子模块文档和脚本；
- `docs/reference/e2b-session-context-verification-contract.md` 指向不存在的 `cute-tool/.env`；
- `docs/reference/sop-workspace-and-recall-contract.md` 指向不存在的 `ui/src/services/sopWorkspace.ts`；
- `docs/README.md` 指向不存在的 e2e 文档和若干 active plan。

处理原则：

1. 本轮先修与工作区五工具相关的所有文档冲突。
2. 对其余 broken code anchors，先核实真实文件位置：
   - 子模块文件先初始化/确认子模块（`Cute-BrowserStack`）后再决定是否保留路径；
   - 不存在的契约文档改为指向真正存在的代码/契约文档，不创建空文档冒充证据；
   - `.env` 这种敏感/本地文件改为指向 `.env.example`、配置说明或文档中的环境变量表；
   - 不存在的 `sopWorkspace.ts` 改为实际 service 文件，或删除错误引用。
3. 清理 `docs/README.md` 中指向不存在 active plan/e2e 文档的链接；只保留真实存在或已归档的正确路径。
4. 最终验收必须看到：

```text
failures: 0
broken links: 0
broken code anchors: 0
```

允许保留的仅是非阻塞的 `stale verified commit`、active plan frontmatter 等 warning；不得以“历史问题”为由留下坏锚点或坏链接。

## 5. 风险、边界与回滚

### 5.1 主要风险

| 风险 | 缓解措施 |
|---|---|
| Grep 取消后进程未退出或解析线程悬挂 | 取消/超时都 `destroyForcibly` + waitFor + join；finally 注销 abort hook；测试覆盖取消和超时 |
| Read 流式读取改变换行、编码或截断结果 | 用快速路径和流式路径对照测试同一组 UTF-8/UTF-16LE/GBK/CRLF 样本；保持现有输出字段和续读提示 |
| 真实路径校验误伤 Windows junction、临时目录或 skills 虚拟路径 | 区分已存在/不存在目标；对父目录真实路径校验；保留 `skills/...` 测试并补越界测试 |
| 输出 schema 加严导致现有工具输出不通过 | 明确允许 `tool/ok` 传输字段；先跑 `ToolOutputSchemaTest` 和真实五工具输出测试，再把未知字段错误暴露出来 |
| Grep context/glob 语义调整让旧测试失败 | 以 ZCode 当前源码为 golden，同一批更新测试、工具描述、契约文档和计划说明，不保留双套语义 |
| 删除迁移后旧会话展示退化 | 用户已明确接受旧数据不再关心；在已知漂移中如实登记，不偷偷恢复兼容读或迁移逻辑 |

### 5.2 回滚

- 本计划不新增数据库迁移，不改 Execution Ledger 结构，不修改账本写入协议；回滚只需按批次撤回代码/测试/文档变更。
- 历史迁移删除后没有任何线上迁移状态需要回滚；保留 `20261221_ai_client_model_supports_image.sql`，不碰既有模型能力字段。
- 不提交、不推送；如后续需要提交，按批次拆分，迁移删除与工具修复分别说明，WebSearch baseline 单独列证据。

## 6. 已确认的假设与需要明确的行为

1. **Grep 取消/超时错误是失败结果**：不是静默空结果；模型应看到 `grep_cancelled` 或 `grep_timeout` 及下一步建议。
2. **读路径 symlink 策略**：本计划采用“解析真实路径，越出允许根即拒绝”；工作区内正常的非越界访问继续可用。写入继续采用更严格的“拒绝任意 symlink 组件”。如果后续产品要求读也一律拒绝 symlink，另行单列策略变更。
3. **BOM 策略**：按 ZCode 当前实现保留在内容中；因此全量 `workspace_write` 不会凭空补回一个模型未提供的 BOM，局部 `workspace_edit` 在未触碰 BOM 时自然保留。该行为变化需在契约文档中明确。
4. **Grep fallback 不等同于 ripgrep**：Java fallback 保留完整 Java 搜索路径，但不承诺 Rust regex 与 Java regex 的所有语法一致；文档和测试必须显式说明，而不是隐藏差异。
5. **`skills/...` 写入保留**：虚拟 `skills/...` 仍映射到全局 skill 库；工作区外宿主绝对路径仍拒绝；不删除 `SkillVirtualPathWorkspaceTest` 的可写保护。
6. **旧历史数据不迁移**：旧 `tool_result` 旧字段、旧 diff、旧图片 base64 不做转换，也不做读取兼容；只保证新运行写入新结构。

## 7. 完成定义

- 所有阻塞项、高严重度项和中低严重度项按本计划关闭，或明确记录为范围外且有用户决定依据。
- 相关测试全部通过，新增回归测试确实能复现修复前的问题。
- 五工具文档、配置文档、测试地图、已知漂移、部署模板与代码一致。
- `scripts/check-docs.ps1` 达到 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。
- 最终差异中没有历史迁移 SQL/测试/文档承诺，没有旧结构兼容分支，没有新增旧配置项，也没有未说明的范围外 baseline 变化。
