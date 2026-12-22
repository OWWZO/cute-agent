---
title: 深度研究与 DeepSearch 工具链
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: 86e17304
scope: deepsearch java tool + python tool + frontend cards
source_zread:
supersedes:
superseded_by:
---

# 深度研究与 DeepSearch 工具链

## 它解决什么问题

本文说明 DeepSearch 从 Java 工具调用、Python 执行到前端阶段卡片展示的端到端链路。

## 当前系统怎么做

Java 侧入口是 `DeepSearchTool.java`，负责阶段事件映射、结构化结果构建和文件命名策略。实际深度检索能力在 `cute-tool/cute_tool/tool/deepsearch.py`。前端 `deep_search` 事件由 `DeepSearchPreviewItem.tsx`、`utils/deepSearch.ts` 投影成搜索方向、来源、章节进展、报告流式正文等多阶段时间线，并在工作区展示报告产物。

`deep_search` 的参数契约把 `query` 和 `reportFileName` 都设为必填。`reportFileName` 必须由模型显式提供，可省略 `.md` 扩展名，系统会自动补全；补全后总长度上限 20 个字符（含 `.md`，例如 `新能源汽车行业报告.md`）；缺失、空白或超长时工具直接失败，不再自动生成 `深度搜索报告-<HHmmssSSS>.md` 默认名。执行入口用 `DeepSearchFileNamePolicy` 校验并归一化合法名称，Schema、AgentPrompt 和运行时校验保持同一语义。

Python 搜索默认使用 `USE_SEARCH_ENGINE=auto`，按与 Java WebSearch 相同的 provider 顺序回退；显式逗号列表才切换为多引擎并发。搜索 provider 与调度器分别在 `search_component/core/registry.py` 和 `search_component/core/router.py`。

### 时间范围、来源元数据与证据标注（2026-12-20）

DeepSearch 不在顶层请求增加日期入参，也不请求图片：

- 大纲模型拿到当前日期/时区后，只为明确提出时间要求的章节生成 search action 的 `start_date/end_date`（`YYYY-MM-DD`，包含边界，`start_date <= end_date`）；`fetch_url` 禁止携带日期。
- 每个 `ChapterState` 保存由 search actions 推导出的 `date_scope`；执行搜索时 action 显式日期优先，但必须落在章节 `date_scope` 内。
- Reviewer 与 light reflection 的新增/改写搜索默认继承章节 `date_scope`，越界日期直接丢弃，不能绕过章节日期范围；所有搜索入口统一走 `_search_actions_and_dedup` → `_search_single_query`。
- DeepSearch 内部搜索固定 `include_images=False`；搜索结果 `Doc.data` 保留 `timeFilter`、`publishedDate`、`author`、`faviconUrl`、`dateScope`、`dateScopeMatch`。
- WebFetch 补抓只补缺失的 `publishedDate/author/faviconUrl`（以及空 `title`），不能覆盖搜索结果原有的 `timeFilter`；合并后按有效 `dateScope` 计算 `dateScopeMatch=inside/outside/unknown/null`（无日期范围时为 `null`），超范围来源保留但只作背景证据。
- 来源账本 `SourceLedger` 记录 `publishedDate/author/dateScopeMatch`；Java `DeepSearchResponse.SearchDoc`、阶段事件映射与结构化结果均透传 `publishedDate/faviconUrl/author`，模型可见 observation 的 `## Sources` 仅在有效年份存在时在标题后附 `(YYYY)`，`unknown` 不伪造年份。

### 多阶段时间线、累计结果与报告产物（2026-12-20）

- 阶段累计：`DeepSearchStructuredResultBuilder.recordExtend/recordSearch/reportStage` 与 `DeepSearchStageEventMapper` 会在实时 `extend/search` 与最终 `report` 阶段保留累计的 `queries/results`（`report` 同时保留 `chapters`），不再只返回本帧增量；`chapter_summary` 会携带累计章节并回填 `chapterSummary`，后续 `search` 帧也保留已完成章节总结，避免前端章节栏被清空或缺项。
- 报告首帧与节流：Python 在 `merge_chapters` 之前先发一条 `messageType=report / isFinal=false / answer=""` 的显式阶段帧，让前端立即进入“正在生成最终报告”；Java 收到报告帧时首帧立即推送，后续按 250ms 时间窗口节流并发送累计全文（`stringBuilderAll`），不再按 `5,20` 帧计数节流导致首段长时间不出现。
- 运行中兜底：`extend/search/chapter_summary/report` 阶段尚无正文、来源或章节时，右侧显示 `DeepSearchProgressPanel`（标题、阶段说明、检索方向），不再出现“暂无内容”；`report` 有正文时优先展示 Markdown 流式正文，不被来源列表占位。
- 实时收口（2026-12-21）：`SessionProjection.mergePayload` 对 `deep_search` 的 `output.display` 按字段合并，后到阶段帧缺少 `answer/chapters/sources/queries` 时保留已到达内容，非空字段覆盖旧值；`tool_result` 收口帧只带最小兜底 display 时不再覆盖完整报告与章节，修复“已调研完成但右侧一直停在深度研究进行中，刷新后才恢复”。`DeepSearchStageEventMapper` 的 `report` 阶段即使没有 `queries/results`，只要已有 `chapters` 也输出 `searchResult`。`report` 阶段缺正文但已有章节时，前端右侧改为展示最后章节面板，不再回退到进度转圈。
- 实时身份：`DeepSearchTool` 发送阶段帧时显式附带 `toolName`、`toolCallId` 与 `toolParam`，`ConversationLiveProjector` / `TimelineItemProjection` 因此把阶段行稳定归到 `tool:<toolCallId>`，与历史回放的同一张工具卡合并，不再另起 `item:` 临时行造成运行态卡住。
- 来源展开：`ToolDisplayProjector.sources()` 递归展开按查询分组的嵌套 docs 数组（`query -> docs`），`display.kind=deep_search` 的 `sources` 不再为空；`chapterStreaming` 透传给时间线卡。
- 对话区 / 右侧分工：对话区只渲染每章一张章节卡（已有章节时不再额外画主卡），搜索方向、来源、章节正文和报告正文全部只在右侧工作区展示。点击章节卡打开 `task:<rowId>:chapter:<chapterId>`，由 `WorkspaceTaskTab.chapterId` 决定右侧展示哪一章，实时数据仍按 `rowId` 回找。
- 去重：`deep_search` 产出的 artifact 行不再在对话区画文件卡，报告统一由 DeepSearch 工具卡/章节卡进入右侧；同一份报告不会同时出现工具卡与 artifact 卡。该规则现在按“同轮是否存在父工具卡”统一判断，不再依赖 `deep_search` 工具名特判。
- 迭代过程可视化（2026-12-21）：Python `_research_iteratively` 每轮记录 `IterationTrace`（review 缺口/判定、search 查询/新增与丢弃来源、edit 操作/前后片段/版本号），随 `chapter_summary` 事件的 `iterations/stopReason/summaryVersion` 发出；Java `DeepSearchIteration` → `DeepSearchStage` → `DeepSearchStageEventMapper` → `ToolDisplay.Chapter` 透传并在投影层统一截断（最多 10 轮、每项 200 字、来源 10 条）；前端章节卡显示“已迭代 N 轮”与停止原因短标签，右侧 `DeepSearchChapterPanel` 的“研究过程”默认展开最新一轮、历史折叠。旧会话没有这些字段时退化为单段展示。
- 报告排版：`merge_chapters` 拼接章节前会剥离章节总结首行与章节标题重复的 Markdown 标题，报告只保留一个 `## N. 标题`。
- 报告落盘语义：最终报告由 `DeepSearchTool.saveFinalReportWithRetry` 写入当前会话真实工作区（优先 `AgentContext.getWorkspaceRoot()`，否则 `WorkspacePaths.skillOutputSessionRoot(fileScopeId)`）并经 `WorkspaceFileRegistration.registerLocalFile(..., false, artifactSource)` 登记产物；只有本地写入与登记都成功才回填 `reportSaved=true`。`ToolObservationFormatter.projectDeepSearch` 在报告正文后追加 `## Output File`，已落盘时提示模型直接引用工作区文件、无需重复写入，未确认时明确提示不得声称已落盘。中间 `*_search_result.txt` 仍走内部文件上传，不作为报告产物。
- 右侧预览：轮次收口时 `ChatView` 触发 `syncSessionWorkspaceFiles` 刷新会话文件清单，并把右侧预览切到最新 DeepSearch 报告（优先使用工具行 `artifacts[].previewUrl`，并按 `reportFileName` 匹配）；`useSessionWorkspaceFiles.syncSessionWorkspaceFiles` 每次都会重新拉取清单，不再因会话未缓存而直接返回。

## 模块边界

- `domain/.../runtime/tool/common/DeepSearchTool.java`：Agent 工具与阶段事件。
- `cute-tool/cute_tool/tool/deepsearch.py`：Python 检索与报告能力。
- `ui/src/utils/deepSearch.ts`、`ui/src/types/deepSearch.ts`、`ui/src/components/Dialogue/DeepSearchPreviewItem.tsx`：前端多阶段时间线投影与渲染。
- `ui/src/components/ChatView/index.tsx`、`ui/src/pages/Home/useSessionWorkspaceFiles.ts`：报告产物右侧预览与工作区文件清单同步。
- `ui/src/components/ActionPanel/SearchListRenderer.tsx`、`DeepSearchChapterPanel.tsx`、`DeepSearchProgressPanel.tsx`：右侧来源卡、章节面板与运行中进度面板。
- `ui/src/components/ActionView/workspaceFiles.ts`、`ui/src/components/ActionPanel/panelResolver.ts`：章节 tab 身份（`chapterId`）与右侧章节定位。

## 主调用链

1. 模型调用 DeepSearch 工具。
2. Java 工具准备查询、阶段事件和文件命名。
3. Python 工具执行搜索、章节总结和报告生成。
4. 阶段事件进入 SSE/timeline。
5. 前端按 `display.kind=deep_search` 依次呈现搜索方向、来源、章节进展与报告流式正文；`report` 阶段继续携带累计结果。
6. 报告流式写入当前会话真实工作区并登记产物；工具行 `artifacts` 带 `previewUrl/downloadUrl`（前端 `rows.ts` 从这些字段恢复预览 URL），轮次收口后会话文件清单刷新，右侧预览自动切到最新报告。

## 关键不变量

- extend / search / report 阶段要复用同一组查询卡身份。
- 章节包含多个关键词时不能拆成多张卡。
- 实时 search 帧携带章节分组时不能再按关键词二次拆分。
- 报告阶段不能覆盖已有搜索完成卡片。
- 历史快照和实时流要产生相同的阶段分工。
- 文件命名要稳定，便于 artifact 映射。
- `reportFileName` 必须由调用方显式提供；不允许 Schema 声明必填后运行时又静默回退成默认名。
- 章节 `date_scope` 是硬边界：reviewer / light reflection 补搜必须继承，显式 action 日期只能收窄不能越界。
- WebFetch 元数据只能补缺，不能覆盖搜索 `timeFilter`；`publishedDate=unknown` 不得声称“最近”或在范围内。
- DeepSearch 不传顶层日期、不请求图片；日期能力差异由搜索结果 `timeFilter` 如实表达。
- 实时 `extend/search` 与 `report` 阶段都必须携带累计 `queries/results`，`report` 还要携带累计 `chapters`，不能退化成只有 `answer` 的普通卡或只剩本帧增量。
- DeepSearch 实时阶段帧必须显式携带 `toolCallId/toolName/toolParam`，保证实时行与回放行都归并到 `tool:<toolCallId>`。
- 来源投影必须递归展开按查询分组的嵌套 docs 数组，不能只扁平一层导致 `sources` 为空。
- 只有最终报告写入当前会话工作区并完成产物登记后才可回填 `reportSaved=true`；observation 的 `## Output File` 只有在确认已落盘时才允许提示“无需重复写入”。
- DeepSearch 报告产物到达后右侧预览必须能切到报告，不依赖会话文件清单是否已缓存。
- 运行中任一阶段右侧都不能出现“暂无内容”；`report` 阶段有正文时必须优先展示流式正文。

## 已知偏差

- `docs/plans/archive/2026-11/2026-11-12-deepsearch-iterative-editing-plan.md` 是演进计划，不是当前契约。
- DeepSearch 大量行为由前端测试固化，修改时优先跑相关测试。

## 相关决策

- Java 负责工具协议，Python 负责检索执行，前端负责阶段卡片语义。
- 查询身份由稳定字段维护，messageTime 不改变身份。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchTool.java`
  - `cute-tool/cute_tool/tool/deepsearch.py`
- 保护测试：
  - `ui/src/utils/deepSearch.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DeepSearchLlmObservationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchStageEventMapperTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchToolSchemaTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchMetadataTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchStructuredResultBuilderSnapshotTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
  - `ui/src/components/Dialogue/DeepSearchPreviewItem.test.tsx`
  - `cute-tool/tests/test_deepsearch_query_process.py`
  - `cute-tool/tests/test_search_time_metadata.py`
- 修改检查清单：
  - 是否改变阶段事件顺序？
  - 是否改变查询卡身份？
  - 是否影响报告 artifact 映射？
  - 是否同步 `reportFileName` 的 Schema、提示词与运行时必填校验？
  - 是否同步实时流与历史回放？
  - 是否保持章节 `date_scope` 对 reviewer / light reflection 补搜的继承与越界校验？
  - 是否同步 `publishedDate/faviconUrl/author` 从 Python → Java stage mapper → 前端来源卡片？
  - 是否保持 `report` 阶段累计 `queries/results/chapters` 与嵌套来源文档展开？
  - 是否同步 `reportFileName/reportSaved` 到 observation 的 `## Output File`？
  - 是否保持报告产物到达后右侧预览自动切换与会话文件清单刷新？
