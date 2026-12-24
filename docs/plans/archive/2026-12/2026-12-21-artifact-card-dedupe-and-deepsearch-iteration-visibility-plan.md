---
title: Artifact 文件卡去重与 DeepSearch 迭代过程可视化计划
type: plan
status: implemented
owner: wwz
created: 2026-12-21
last_reviewed: 2026-12-21
scope: domain + case + python + ui + docs
supersedes:
superseded_by:
---

# Artifact 文件卡去重与 DeepSearch 迭代过程可视化计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-12-21
改造范围：`Cute-agent-domain`、`Cute-agent-case`、`cute-tool`、`ui`、`docs`

## 0. 一句话

先把“文件产物该不该单独成卡”从工具名黑名单改成按**父子关系**判断，彻底杜绝
DeepSearch / OCR / 多模态 / 代码执行等工具刷新后凭空多出一张文件卡；
再把 DeepSearch 的 Review → Search → Edit 迭代过程变成可回放的结构化事件，
让用户在右侧章节面板里看到“哪一轮、补了什么、改了什么、为什么停”。

## 1. 背景与当前问题

### 1.1 文件卡重复：黑名单式判断天生不安全

当前判断一个 artifact 行要不要画成文件卡，靠两个条件之一：

- 事件自身带 `fileListOnly=true`；
- 工具名命中 `ConversationRowMapper.INDEX_ONLY_FILE_TOOL_NAMES` 硬编码名单。

现状是“新工具默认会画卡”，只有被手动加进名单才不画。已经暴露或潜在漏网的：

| 工具 | 现状 | 结果 |
|---|---|---|
| `image_ocr` | 走 `AbstractDocRemoteTool.emitFileMessage`，事件不带 `fileListOnly`，名字不在名单 | 必现重复卡 |
| `multimodalagent_tool` | `FileArtifactUploader.upload(..., false, ...)` 登记产物，名字不在名单 | 必现重复卡 |
| `code_execution` | file 事件不带 `fileListOnly`，仅靠名字在名单 | 改个名就复发 |
| `deep_search` | 后端名单没有，前端按名字挡 | 前后端两套规则，易漂移 |
| 任意未来新工具 | 默认画卡 | 每次新增工具都要记得改名单 |

这不是“某个工具忘了加名单”，而是**默认语义错了**：

> 工具执行过程中产生的文件，默认属于“执行细节”，应该只进文件树；
> 只有明确要作为交付物单独展示的产物，才画独立文件卡。

同时，`dropIndexOnlyFileArtifacts` 的父行匹配只认 `tool:` 前缀的 parentRowId，
一旦 artifact 行与工具行的父子关系在冷回放里断开，就只能退回工具名判断。

### 1.2 DeepSearch 迭代过程不可见

Python 侧 `_research_iteratively` 已经完整掌握每轮数据：

- Reviewer 的 `gaps`、`sufficient`、`actions`；
- 本轮实际执行的 search / fetch_url query；
- 新增来源与被丢弃来源（`SourceLedger.add_documents` / `drop_unused`）；
- Editor 的 `ops`、`base_version`、`summary_version`、失败重试；
- 停止原因：`SUFFICIENT / NO_ACTION / NO_NEW_EVIDENCE / EDIT_NOOP /
  NO_SUCCESSFUL_EDIT / MAX_ROUNDS`。

但这些数据只写日志、只影响最终 summary。前端能看到的现象只有“来源变多、
总结被替换”，看不到“第几轮、为什么补搜、补到了什么、改了哪句”。

### 1.3 已确认的边界事实

- Python 的 `chapter_summary` 事件已经带 `chapterId` 与累计 `summary`，
  前端按章节合并，不需要重做章节身份。
- `DeepSearchStage` 目前只有 `extend / search / chapter_summary / report`
  四种阶段，新增迭代信息应作为**章节内的子结构**，不新增顶层阶段，
  避免打乱现有时间线合并逻辑。
- 实时帧与刷新回放必须走同一条投影链：
  `DeepSearchStage → DeepSearchStageEventMapper → ToolDisplayProjector → ToolDisplay.DeepSearch`。

## 2. 成功标准

### 2.1 文件卡

1. 任意工具（含未来新增工具）在同轮存在对应 `toolCall` 行时，其 artifact 行
   不得再生成独立文件卡。
2. 只有“没有父工具卡”的纯文件产物才画文件卡（例如用户上传、系统落盘的独立交付物）。
3. 不依赖任何工具名白名单/黑名单；`INDEX_ONLY_FILE_TOOL_NAMES` 删除或缩到仅剩
   无法建立父子关系的历史数据兜底，并在代码注释里写明原因。
4. 刷新前后卡片数量一致；`image_ocr`、`multimodalagent_tool`、`code_execution`、
   `deep_search` 全部覆盖。

### 2.2 迭代可视化

1. 每个章节卡片显示“已迭代 N 轮”和最终停止原因（人类可读短标签）。
2. 右侧章节面板出现“研究过程”时间线：
   - 每轮一组：`Review`（缺口 + 判定）→ `Search`（query + 新增/丢弃来源）
     → `Edit`（操作 + 前后片段 + 原因 + 版本号）。
   - 默认展开最新一轮，历史轮次折叠；来源可点开跳转。
3. 刷新后历史轮次完整还原，不依赖前端内存。
4. 体积可控：单章迭代数据有硬上限，不把整篇 summary 每轮复制进实时帧。
5. 旧会话（无迭代字段）退化为当前单段展示，不做数据迁移、不报错。

## 3. 方案一：Artifact 文件卡去重

### 3.1 后端：反转默认语义

**目标**：让“执行细节文件”成为默认，让“正式交付物”成为显式例外。

改动点：

1. `WorkspaceFileRegistration.buildFileEvent` 已经默认 `fileListOnly=true`，保留。
2. `AbstractDocRemoteTool.emitFileMessage` 补齐 `fileListOnly=true`；
   文档类工具（OCR、文档解析等）的产物只进文件树。
3. `CodeExecutionTool` 的 file 事件补齐 `fileListOnly=true`。
4. `FileArtifactUploader` / `MultiModalAgent` 的产物默认按 `fileListOnly=true` 发出；
   如确需独立卡片（例如生图结果），由调用方显式传 `false`，并在调用点写一句
   为什么它是交付物。
5. 新增一个统一构造入口（例如 `FileEventPayload.indexOnly(...)`），
   让“默认 true、显式 false”只在一个地方表达，禁止各工具自己拼 Map。

注意：生图工具当前是“工具卡内嵌缩略图”，不应再额外画文件卡；
它的 `file` 事件同样应走 `fileListOnly=true`。

### 3.2 前端/投影：按身份判断，不按名字

`ConversationRowMapper.dropIndexOnlyFileArtifacts` 改为：

```text
收集本批次所有 TOOL_CALL 行的 toolCallId
对每个 ARTIFACT 行：
  1. fileListOnly=true            -> 丢弃
  2. 其 parentRowId 能解析出 toolCallId，且该 toolCallId 在集合中 -> 丢弃
  3. 其 payload.toolCallId 能在集合中命中 -> 丢弃
  4. 否则保留（真正的无父文件卡）
```

配套：

- `parentToolCallId` 不只认 `tool:` 前缀，同时接受 `tool_call:` / 直接 id，
  以覆盖历史数据的不同写法。
- `INDEX_ONLY_FILE_TOOL_NAMES` 与 `CODE_MODE_TOOL_PREFIX` 删除；
  如果冷回放确实存在“artifact 行没有 parent、也没有 toolCallId”的旧数据，
  保留一个**最小**兜底集合，并在注释里标注“仅历史数据，禁止新增”。
- 前端 `ConversationRowView` 不再对 `deep_search` 做特判 `return null`，
  统一由后端投影结果决定；前端只负责渲染。

### 3.3 通用测试（关键）

在 `ConversationRowMapperTest` 增加参数化/循环断言：

```text
for toolName in [deep_search, image_ocr, multimodalagent_tool,
                 code_execution, browser, host_cli, 任意新名字]:
  构造同轮 toolCall 行 + artifact 行
  断言：artifact 行被丢弃
```

再加反向用例：

```text
只有 artifact 行、没有对应 toolCall 行
断言：artifact 行保留（独立交付物仍然成卡）
```

这组测试是本次改造的“防复发锁”：以后新增工具不需要改名单，也不会再出现重复卡。

## 4. 方案二：DeepSearch 迭代过程可视化

### 4.1 数据协议：章节内新增 `iterations`

不新增顶层 `messageType`，在 `chapter_summary` 事件与阶段快照里增加可选字段：

```json
{
  "chapterId": "C1",
  "iterations": [
    {
      "round": 1,
      "review": {
        "sufficient": false,
        "gaps": ["缺少 2025 年产量数据", "缺少政策原文"]
      },
      "search": {
        "queries": ["2025 新能源产量 统计"],
        "addedSources": [
          {"id": "R1-S1", "title": "...", "url": "https://..."}
        ],
        "droppedSourceIds": []
      },
      "edit": {
        "applied": true,
        "baseVersion": 0,
        "summaryVersion": 1,
        "ops": [
          {
            "action": "replace",
            "reason": "补充 2025 年产量",
            "before": "……最多 200 字……",
            "after": "……最多 200 字……"
          }
        ]
      }
    }
  ],
  "stopReason": "MAX_ROUNDS",
  "summaryVersion": 2
}
```

字段约束：

- `round` 从 1 开始，单调递增。
- `gaps` 最多 5 条，每条截断 200 字。
- `queries` 最多 5 条。
- `addedSources` 只带 `id/title/url`，最多 10 条；不带正文。
- `ops[].before/after` 各截断 200 字；`reason` 截断 200 字。
- `droppedSourceIds` 只带 id，最多 20 条。
- `stopReason` 使用固定枚举，前端映射中文短标签。
- 历史轮次只进快照，不进每一帧实时增量；实时帧只带“当前轮”。

### 4.2 Python：在循环里产事件

在 `_research_iteratively` 的现有节点补发数据，不改变研究逻辑：

| 节点 | 现有代码 | 新增动作 |
|---|---|---|
| Reviewer 返回 | `state.gaps = review.gaps` | 记录 `review` |
| 执行 actions 后 | `ledger.add_documents(...)` | 记录 `search.queries/addedSources` |
| Editor 成功 | `state.summary_version = ...` | 记录 `edit.ops/baseVersion/summaryVersion` |
| 每轮结束 | `break` / `continue` | 记录本轮 `stopReason`（若有） |

实现方式：

- 新增轻量 `IterationTrace` 数据结构，挂在 `ChapterState` 上。
- `_dumps_chapter_summary_event` 序列化时带上 `iterations`（可截断）。
- `emit_summary` 在每轮 Edit 后触发一次，保证前端能逐步看到过程；
  实时帧只带最新一轮，避免整章历史反复传输。
- 停止原因在循环结束时补一条最终事件（`chapter_summary` 的终态帧），
  或在最后一次 `emit_summary` 中带上 `stopReason`。

### 4.3 Java：阶段模型与投影

1. `DeepSearchStage` 增加：
   - `List<DeepSearchIteration> iterations`
   - `String stopReason`
   - `Integer summaryVersion`
2. 新增 `DeepSearchIteration` / `DeepSearchIterationReview` /
   `DeepSearchIterationSearch` / `DeepSearchIterationEdit` /
   `DeepSearchIterationOp` 模型（`ledger/model/tooloutput` 包）。
3. `DeepSearchResponse` 增加同名字段，`SearchChapter` 也带上 `iterations/stopReason`，
   保证“单章事件”和“章节列表快照”两条路径都能取到。
4. `DeepSearchStructuredResultBuilder.recordChapterSummary` 把事件里的
   `iterations` 合并进 `DeepSearchChapter`（按 `round` 去重，保留最新）。
5. `DeepSearchStageEventMapper`：
   - `toResponse` 透传 `iterations/stopReason/summaryVersion`；
   - `toResultMap` 序列化到 `searchResult.chapters[].iterations`。
6. `ToolDisplayProjector.deepSearch` 把章节的 `iterations/stopReason/summaryVersion`
   投影进 `ToolDisplay.Chapter`。
7. `ToolDisplay.Chapter` 增加 `iterations`、`stopReason`、`summaryVersion` 字段。

### 4.4 前端：章节卡 + 右侧过程时间线

**对话区章节卡**（`DeepSearchPreviewItem`）：

- 标题右侧增加小徽标：`已迭代 2 轮`（无迭代则不显示）。
- 已完成时副标题显示停止原因短标签，例如“证据充分”“达到轮次上限”。
- 不新增卡片，不把过程内容塞进对话区。

**右侧章节面板**（`DeepSearchChapterPanel`）：

- 顶部保留“本章检索来源”。
- 新增“研究过程”区块，按轮次渲染：
  - 轮次头：`第 1 轮 · 证据不足 → 补搜 1 个方向 → 已改写`
  - Review：缺口列表（最多 5 条）。
  - Search：query 列表 + 新增来源（可点击）。
  - Edit：操作列表（replace/delete + reason + 前后片段折叠）。
- 默认展开最新一轮，历史轮次折叠；全部折叠时只显示轮次摘要行。
- 停止原因作为时间线末尾的状态行。

**类型与工具函数**：

- `ui/src/types/deepSearch.ts` 增加 `DeepSearchIterationView` 等类型。
- `ui/src/types/message.ts` 的 `DeepSearchChapterState` 增加同名字段。
- `ui/src/utils/deepSearch.ts` 负责把后端字段归一化成视图模型，
  对缺失字段、超长文本、未知 `stopReason` 做兜底。
- `panelResolver` 把 `iterations` 传给 `DeepSearchChapterWorkspaceModel`。

### 4.5 回放与实时一致性

- 实时：Python 事件 → Java `DeepSearchStage` → `ToolDisplay` → 前端。
- 回放：ledger 快照里的 `DeepSearchStage` → 同一个
  `DeepSearchStageEventMapper` → 同一个 `ToolDisplayProjector`。
- 两者必须共用同一套截断规则；截断只在 Java 投影层做一次，
  Python 侧只做基础上限，避免“实时和刷新看到的内容不一样”。

## 5. 实施顺序

1. **文件卡去重（先修 bug）**
   - 反转默认语义 + 统一构造入口。
   - `ConversationRowMapper` 改为按父子身份判断。
   - 删除/最小化工具名名单。
   - 补通用测试与反向测试。
2. **迭代数据协议（先数据，后 UI）**
   - Python `IterationTrace` + 事件字段。
   - Java 模型、mapper、projector 透传。
   - 快照与回放测试。
3. **迭代 UI**
   - 章节卡徽标与停止原因。
   - 右侧“研究过程”时间线。
   - 折叠、截断、未知值兜底。
4. **收尾**
   - 同步文档。
   - 跑真实端到端验证。

## 6. 测试与验收

### 6.1 自动化测试

**Java**

- `ConversationRowMapperTest`
  - 参数化：任意工具名 + 同轮 toolCall + artifact → 丢弃。
  - 反向：无父 toolCall 的 artifact → 保留。
  - 历史数据：只有 `tool:` 前缀、只有 payload `toolCallId` 两种形态都能识别。
- `DeepSearchStageEventMapperTest`
  - `iterations/stopReason/summaryVersion` 往返不丢字段。
- `DeepSearchStructuredResultBuilderSnapshotTest`
  - 多轮事件合并后按 `round` 去重，保留最新。
- `ToolDisplayProjectorTest`
  - 章节投影包含迭代字段；旧数据无字段时不影响现有断言。

**Python**

- `cute-tool/tests/test_deepsearch_iterative_flow.py`
  - 断言每轮产生 review/search/edit 三类记录。
  - 断言 `stopReason` 覆盖 `SUFFICIENT / NO_NEW_EVIDENCE / MAX_ROUNDS`。
  - 断言截断上限生效。

**前端**

- `DeepSearchPreviewItem.test.tsx`
  - 有迭代时显示“已迭代 N 轮”；无迭代不显示。
  - 停止原因标签映射正确。
- `DeepSearchChapterPanel` 新增测试
  - 默认展开最新一轮，历史折叠。
  - 缺失字段、未知 stopReason 不崩溃。
- `deepSearch.test.ts`
  - 归一化函数对空值/超长文本/未知枚举的兜底。

### 6.2 端到端验收

1. 用 Orca 一键脚本启动项目，真实 E2B 环境跑一轮包含 DeepSearch 的会话。
2. 触发至少两轮迭代（构造证据不足的 query）。
3. 检查：
   - 对话区只有章节卡，没有额外文件卡；
   - 章节卡显示迭代轮数与停止原因；
   - 右侧能看到每轮 review/search/edit；
   - 刷新后内容一致；
   - 旧会话打开不报错。
4. 用 Ego 操作浏览器截图留证。

## 7. 文档影响面

必须同步：

- `docs/architecture/deepsearch-iterative-evidence-contract.md`
  - 增加“迭代过程对外事件协议”一节。
- `docs/architecture/deep-research.md`
  - 增加章节过程时间线的展示契约。
- `docs/architecture/timeline-render-contract.md`
  - 明确 artifact 行按父子身份丢弃，不再按工具名。
- `docs/reference/artifact-card-contract.md`
  - 更新“哪些产物成卡”的不变量。
- `docs/reference/test-suite-map.md`
  - 登记新增测试。

不提升 `docs/DOCS-VERSION.md` 基线。

## 8. 风险与取舍

| 风险 | 处理 |
|---|---|
| 旧数据 artifact 行没有父关系，误删独立文件卡 | 只有“能确认存在同轮 toolCall”才丢弃；确认不了就保留 |
| 迭代数据让实时帧变大 | 实时帧只带最新一轮；历史轮次只进快照；全字段硬截断 |
| Python/Java 两处截断不一致 | 截断只在 Java 投影层做最终裁决，Python 只做基础保护 |
| 前端旧会话无字段 | 类型全部可选，缺失即退化为当前展示 |
| 生图等真正需要独立卡的产物被误伤 | 调用点显式传 `fileListOnly=false`，并写注释说明交付物身份 |

## 9. 不做的事

- 不新增顶层 `messageType`，不改现有四阶段合并逻辑。
- 不迁移历史会话数据。
- 不把迭代过程塞进对话区正文。
- 不为“可能出现的工具”预留配置项或开关。
- 不提升全局文档基线。

## 10. 落地结果（2026-12-21）

已按计划实现：

- 文件卡去重：`ConversationRowMapper` 改为按 `fileListOnly` + 同轮 `toolCallId` 父子身份判断；
  工具名名单缩为 `LEGACY_INDEX_ONLY_FILE_TOOL_NAMES`，只服务无父关系、无 `toolCallId` 的历史数据。
  `AbstractDocRemoteTool`、`CodeExecutionTool` 补齐 `fileListOnly=true`。
- 通用防复发测试：`ConversationRowMapperTest` 覆盖 DeepSearch / OCR / 多模态 / 代码执行 / 未来工具名，
  以及“无父工具卡的独立文件卡仍保留”的反向用例。
- 迭代数据：Python `IterationTrace` + `chapter_summary` 的 `iterations/stopReason/summaryVersion`；
  Java `DeepSearchIteration` 模型、`DeepSearchChapter/Stage/Response` 字段、builder 合并、
  `DeepSearchStageEventMapper` 往返、`ToolDisplayProjector` 截断。
- 前端：章节卡“已迭代 N 轮”与停止原因短标签；右侧 `DeepSearchChapterPanel` 研究过程时间线，
  默认展开最新一轮、历史折叠；旧会话无字段时退化。

验证：

- `cute-tool/tests/test_deepsearch_iterative_flow.py`：17 passed。
- `DeepSearch*Test` + `ToolDisplayProjectorTest`：通过。
- `ConversationRowMapperTest`：通过。
- `ui`：`tsc -b` 通过；全量 vitest 247 files / 1941 tests 通过。
- `scripts/check-docs.ps1`：`failures: 0`。

## 11. 补充修复：DeepSearch 实时收口（2026-12-21）

- 根因：`tool_result` 收口帧只带最小兜底 `display`，`SessionProjection.mergePayload`
  浅合并 `output` 时覆盖了此前阶段帧累计的完整 `answer/chapters/sources`；
  `DeepSearchStageEventMapper` 的 `report` 分支在无 `queries/results` 时也漏掉了 `chapters`。
- 修复：`SessionProjection` 对 `deep_search` 的 `output.display` 按字段合并；
  `DeepSearchStageEventMapper` 的 `report` 分支只要存在 `chapters` 就输出 `searchResult`；
  `panelResolver` 在 `report` 阶段缺正文但已有章节时展示章节面板，不再停在进度转圈。
- 刷新后出现的两个章节属于同一次 `deep_search` 调用的两个章节（`C1/C2`），不是重复调用。
- 验证：`ConversationLiveProjectorTest` 29 passed、`SessionProjectionTest` 22 passed、
  `DeepSearchStageEventMapperTest` 7 passed、`ToolDisplayProjectorTest` 50 passed、
  `DeepSearchToolInvocationProjectorTest` 3 passed；前端 7 个定向测试文件 81 passed。
