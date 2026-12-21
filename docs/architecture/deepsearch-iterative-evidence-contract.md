---
title: DeepSearch 迭代研究证据链
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-20
verified_commit: 86e17304
scope: cute-tool deep search
source_zread:
supersedes:
superseded_by:
---

# DeepSearch 迭代研究证据链

## 结论

DeepSearch 不是“搜一次再总结”，而是 Reviewer 判断证据是否足够、Editor 按轮改写章节、SourceLedger 追踪来源使用情况的闭环。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/search_component/search_engine.py`
  - `cute-tool/cute_tool/tool/search_component/core/router.py`
  - `cute-tool/cute_tool/tool/search_component/reviewer.py`
  - `cute-tool/cute_tool/tool/search_component/source_ledger.py`
- 保护测试：
  - `cute-tool/tests/test_deepsearch_iterative_flow.py`
  - `cute-tool/tests/test_deepsearch_query_process.py`
  - `cute-tool/tests/test_search_time_metadata.py`
- 已知漂移：
  - 搜索 provider 的环境变量和 key 不在本文展开，配置口径以代码为准。

## 搜索与正文抓取

搜索引擎包括 Exa、Tavily、Firecrawl、AnySearch、LangSearch、Diffbot、Tavily keyless、DDG、Exa MCP、Parallel MCP、Brave、Grok、GPT；Bing/Jina/Sogou/Serper 保留为显式模式。provider 只负责发请求和解析 `Doc`。DeepSearch 默认 `USE_SEARCH_ENGINE=auto`，通过 `SearchRouter.fallback()` 按与 Java WebSearch 相同的顺序逐个回退；显式逗号列表才通过 `SearchRouter.fanout()` 并发调用。`MixSearch` 仅保留为兼容壳。

正文抓取规则：

- 搜索 provider 返回的 `Doc.content` 先作为候选正文；`content_truncated=true` 或正文长度低于 `DEEPSEARCH_PROVIDER_CONTENT_MIN_CHARS`（默认 `1200`）视为不足，需要补抓。
- 每个搜索结果 URL 都进入补抓判断：正文足够且未截断时直接复用，不再抓取；正文为空、过短或带截断标记时全部经 `UrlFetchCache → WebFetcher` 补抓，不设置 top-N 上限，仅用 `DEEPSEARCH_URL_CONCURRENCY`（默认 `4`）控制并发。
- 搜索结果补抓与显式 URL 抓取（初始 URL、候选取证链接、Reviewer 的 `fetch_url`）统一走 `UrlFetchCache → WebFetcher`，与普通 WebFetch 共用 PDF/Office 文档路由和 HTML 失败后的第三方抓取回退链：搜索侧后端按 Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP 排序，Jina Reader（有/无 Key）固定最后；初始 URL 在交给第三方 provider 前通过 `UrlSafetyValidator` 校验。
- 补抓成功时用 WebFetch 正文替换 `Doc.content`，并记录 `content_source/content_format/word_count/status_code/final_url/link_candidates`；补抓失败时保留 provider 正文并记录 `fetch_error`，不阻断整章。
- 单次 DeepSearch 运行共享一个 `UrlFetchCache`：按规范化 URL 缓存成功和失败结果，并用 per-URL `asyncio.Lock` 合并并发章节的同一 URL 抓取；每次 `run()` 重新创建，不跨运行、也不与 Java `WebFetchPageCache` 共享。
- 旧的 `SearchBase.parser` 搜索侧批量解析路径已移除；DeepSearch 不再走独立于 WebFetch 的正文抓取链。
- `SearchRouter.fallback()` 在 auto 模式下按固定顺序续试，异常或 0 条结果继续下一个；`fanout()` 用于显式多引擎并发，并隔离单个 provider 失败。
- 两种调度都只保留有正文、URL 未重复且正文未重复的文档；单个 provider 请求失败时降级为空，不中断整个流程。
- `SearchBase.search_and_dedup()` 保留为单 provider 兼容入口，内部同样委托 `SearchRouter.fanout([self])`。

## Reviewer 契约

Reviewer 用结构化 `ReviewResult` 输出：

- `base_version` 必须等于当前 `summary_version`，否则视为过期审查。
- 高优先级且未解决的 gap 会强制 `sufficient=false`。
- `sufficient=true` 时清空 actions，避免无意义搜索。
- actions 会去重：search 按规范化 query，fetch_url 按规范化 URL，并排除已搜、已抓、已在 ledger 的 URL。
- 每轮 actions 有上限，默认最多 3 个。
- 日期范围继承：章节有 `date_scope` 时，reviewer 新增 search action 默认继承章节范围，显式覆盖只能收窄到范围内；越界日期被拒绝，不能借补搜绕过时间约束。

解析时使用 `json_repair` 做 JSON repair；空响应重试两次仍为空才报 `ReviewParseError`。异常文本中的 markdown code fence 会被剥离。

## SourceLedger

`SourceLedger` 追踪来源发现、去重、使用和丢弃：

- URL 规范化：去 fragment、统一 scheme/host 小写、统一末尾斜杠。
- 去重：按规范化 URL 和正文 SHA-256 hash 双重去重。
- source id 形如 `R<round>-S<n>`，只用于内部追踪。
- `mark_used_by_urls()` 从正文 URL 反查来源，避免把内部编号交给模型。
- 未被引用来源由 `drop_unused(..., reason="NOT_REFERENCED_BY_EDIT")` 标记丢弃。
- `strip_internal_source_ids()` 清除正文中残留的内部来源编号，只保留可点击 URL。
- 来源记录保留 `publishedDate` / `author` / `dateScopeMatch`；`dateScopeMatch` 按有效 `dateScope` 与合并后的 `publishedDate` 计算为 `inside / outside / unknown / null`，unknown/outside 来源不能当作范围内证据。
- 搜索 `Doc.data` 的 `timeFilter` 由搜索结果决定；WebFetch 补抓只补缺失的 `publishedDate/author/faviconUrl/title`，不能覆盖 `timeFilter`。

## 证据上下文边界

`build_evidence_context()` 默认：

- 总字符上限 `16000`。
- 单来源字符上限 `4000`。

超出边界时截断正文，避免把整站正文塞进模型上下文。

## 迭代停止原因

测试覆盖的停止原因包括：

- `MAX_ROUNDS`：达到 `max_research_rounds`。
- `SUFFICIENT`：Reviewer 判断证据足够。
- `NO_ACTION`：没有可执行新动作。
- `NO_NEW_EVIDENCE`：动作没有带来新证据。
- `NO_SUCCESSFUL_EDIT`：Editor 未成功改写正文。
- `EDIT_NOOP`：编辑无变化。

典型多轮流程锁定：Reviewer 指出缺口 → 搜索新来源 → Editor 改写章节 → `summary_version` 与 `iteration` 增长 → 达到上限后 `stop_reason = MAX_ROUNDS`。

## 迭代过程对外事件协议（2026-12-21）

迭代过程不只写日志，还随 `chapter_summary` 事件发给前端，供章节卡与右侧“研究过程”时间线展示。

Python 侧：

- `ResearchState.iterations` 保存有界 `IterationTrace` 列表；`_research_iteratively` 在 Reviewer 返回、actions 执行后、Editor 成功/失败、停止分支记录本轮数据。
- `_dumps_chapter_summary_event` 输出可选字段：`iterations`、`stopReason`、`summaryVersion`；`iterations` 是整章累计快照，不是单轮增量。
- 上限默认：`DEEPSEARCH_ITERATION_DETAIL_LIMIT=10`、`DEEPSEARCH_ITERATION_GAP_LIMIT=5`、`DEEPSEARCH_ITERATION_QUERY_LIMIT=5`、`DEEPSEARCH_ITERATION_SOURCE_LIMIT=10`、`DEEPSEARCH_ITERATION_SNIPPET_LIMIT=200`。
- 每轮字段：`review.sufficient/gaps`、`search.queries/addedSources/droppedSourceIds`、`edit.applied/baseVersion/summaryVersion/ops[action,reason,before,after]`。
- 空 `iterations` 不能覆盖已收到的历史轮次；后续只带总结增量的帧必须保留原轨迹。

Java 侧：

- `DeepSearchIteration` 是唯一模型；`DeepSearchChapter`、`DeepSearchStage`、`DeepSearchResponse` 都携带 `iterations/stopReason/summaryVersion`。
- `DeepSearchStructuredResultBuilder` 按 `round` 合并去重；`DeepSearchStageEventMapper` 同时投影到 `searchResult.chapters[]` 与阶段顶层。
- `ToolDisplayProjector` 做最终截断裁决：最多 10 轮、每轮 5 个缺口/查询、10 条来源、5 个编辑操作、每段 200 字；前端不再二次裁剪。

前端：

- `DeepSearchChapterView` / `DeepSearchChapterWorkspaceModel` 增加 `iterations/stopReason/summaryVersion`；`normalizeDeepSearchIterations` 对缺失、未知枚举和超长文本兜底。
- 对话区章节卡显示“已迭代 N 轮”和停止原因短标签；右侧 `DeepSearchChapterPanel` 默认展开最新一轮，历史轮次折叠。
- 旧会话没有迭代字段时退化为当前单段展示，不迁移历史数据。

## 关键不变量

- 搜索失败不能拖垮整个 DeepSearch。
- Jina 是增强项，不是正文可得性的唯一来源。
- Reviewer 必须基于当前 summary version，不能使用旧快照。
- 来源去重既要防同一 URL，也要防同文不同 URL。
- 证据包必须有字符上限。
- 正文只保留真实 URL，不保留内部 source id。
- light reflection 的 `rewrite_query` 与 reviewer 补搜必须走统一搜索执行函数并继承章节 `date_scope`。
- 搜索结果 `publishedDate=unknown` 时不得声称资料在指定范围内或属于近期。
- 展示/观测层的 `report` 阶段必须保留累计 `queries/results/chapters`，嵌套 docs 来源必须递归展开；报告落盘状态由 `reportSaved` 驱动 observation 的 `## Output File`，未确认上传不得声称已落盘。

## 变更记录

- 2026-11-29：根据第 30 轮只读审计新增。
- 2026-12-01：搜索调度从 `MixSearch` 迁到 `SearchRouter`；provider 集合与 DeepSearch 事件协议不变。
- 2026-12-14：DeepSearch URL 抓取与普通 WebFetch 共用文档/Reader 回退链；搜索侧抓取 provider 按搜索优先级排序并接入 AnySearch/Tavily keyless/Exa MCP/Parallel MCP；补充运行级 `UrlFetchCache` 缓存边界。
- 2026-12-20：搜索引擎结果正文统一按“正文足够复用、不足走 WebFetch”处理；移除 `SearchBase.parser`，所有搜索结果 URL 均进入 `UrlFetchCache → WebFetcher` 补抓判断。
- 2026-12-20：DeepSearch 接入章节 `date_scope`、search action 精确日期、reviewer/light reflection 继承与越界校验；搜索结果与 WebFetch 合并保留 `publishedDate/author/faviconUrl/timeFilter` 并计算 `dateScopeMatch`。
- 2026-12-20：补齐报告阶段累计结果、嵌套来源展开、`reportFileName/reportSaved` observation 与前端多阶段时间线/右侧报告预览联动；迭代证据链本身不改变。
