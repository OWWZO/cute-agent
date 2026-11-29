---
title: DeepSearch 深度检索
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
DeepSearch 是 Python Tool Runtime 中的重型检索工具，面向“需要先拆解问题、再收集证据、最后形成结构化报告”的复杂信息收集任务；仓库把它列为内置检索能力之一，并通过 FastAPI 的 `POST /deepsearch` 对外提供 SSE 流式结果。[README.md](README.md) 说明它是内置工具，[README.md](README.md) 将其归入 Python Tool Runtime；具体端点在 [tool.py](cute-tool/cute_tool/api/tool.py) 中把 `DeepSearch.run()` 的每次产出包装成 SSE `ServerSentEvent`，最后发送 `[DONE]`。Sources: [README.md](README.md), [README.md](README.md), [tool.py](cute-tool/cute_tool/api/tool.py)

从架构上看，DeepSearch **不是一次“搜索后回答”**，而是一个有边界的章节化研究流水线：先把问题拆成章节与研究动作，再并发执行搜索和受控 URL 抓取，随后逐章总结，最后按章节顺序合并为报告；可选地，它还能进入有界 Review → Search → Edit 迭代来补齐证据缺口。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

## 端到端心智模型

先记住一个核心模型：**章节是调度单元，动作是执行单元，Doc 是证据单元，事件是交互界面**。`ChapterState` 保存单章的查询、动作、文档、总结、状态与来源账本；`ResearchAction` 将模型规划约束为 `search` 或 `fetch_url` 两类动作；`Doc` 统一承载网页正文与元数据；SSE 事件则把“规划、检索、章节总结、最终报告”分阶段推给调用方。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [research.py](cute-tool/cute_tool/model/research.py), [document.py](cute-tool/cute_tool/model/document.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

```mermaid
flowchart LR
    A["DeepSearchRequest<br/>query / searchEngines / streamMode"] --> B["FastAPI /deepsearch"]
    B --> C["DeepSearch.run()"]
    C --> D["query_decompose<br/>章节与动作规划"]
    D --> E["ChapterState[]"]
    E --> F["并发分章研究<br/>CHAPTER_THREAD_NUM"]
    F --> G["_execute_research_actions"]
    G --> H["MixSearch<br/>多引擎搜索"]
    G --> I["UrlFetchCache<br/>受控 URL 抓取"]
    H --> J["Doc[] 证据"]
    I --> J
    J --> K["summarize_chapter_stream<br/>章节流式总结"]
    K --> L{"可选增强"}
    L -->|轻量反思| M["search_reasoning<br/>补搜并重写总结"]
    L -->|有界迭代| N["Review → Search → Edit"]
    M --> O["merge_chapters"]
    N --> O
    K --> O
    O --> P["SSE report 事件"]
    F -.过程中间态.-> Q["search / chapter_summary 事件"]
```

读图时应把 SSE 事件理解为两条并行输出线：一条是过程线，包括初始 `extend`、检索结果 `search`、章节总结 `chapter_summary`；另一条是结果线，按 `stream_mode` 节流输出 `report` 增量，并以 `isFinal=true` 的 `report` 收尾。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

## API 入口与请求协议

`POST /deepsearch` 的请求体由 `DeepSearchRequest` 定义，核心字段包括 `requestId`、`query`、`report_file_name`、`maxLoop`、`search_engines`、`stream` 与 `streamMode`；其中 `search_engines` 可显式指定 `ddg`、`bing`、`jina`、`sogou`、`serp`、`exa`，为空时由 `DeepSearch.__init__()` 读取 `USE_SEARCH_ENGINE`，默认回退到 `ddg`。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

| 字段 | 类型 / 默认值 | 作用 |
|---|---|---|
| `requestId` | `str` | 贯穿 Python 工具、日志与 SSE 事件的请求标识 |
| `query` | `str` | 用户原始问题，可包含显式 URL |
| `report_file_name` | `Optional[str]` | 由 Java 工具侧用于报告产物上传的文件名 |
| `maxLoop` | `int = 1` | 兼容字段；当前主流程显式 `_ = max_loop`，实际增强由环境变量开关控制 |
| `search_engines` | `List[str] = []` | 搜索引擎列表；为空时读取 `USE_SEARCH_ENGINE` |
| `stream` | `bool = true` | 是否输出报告增量事件 |
| `streamMode` | `StreamMode = general` | 支持 `general`、`token`、`time` 三类节流策略 |

Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py), [protocal.py](cute-tool/cute_tool/model/protocal.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

`StreamMode` 对报告正文的节流发生在 `merge_chapters()` 之后：当 `stream=true` 时，`run()` 按 `stream_mode.token` 累计 chunk 后输出非最终 `report` 事件；当 `stream=false` 时，报告正文只在最终事件中一次性返回。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

## 模块交互关系

下面的模块图展示了主要类与函数之间的调用边界：`DeepSearch` 是编排器，`query_process` 负责规划，`search_engine` 与 `url_fetch` 负责证据获取，`source_ledger` 负责证据身份与引用约束，`chapter` 负责总结与终稿拼接，`reviewer` / `editor` / `summary_edit` 负责可选迭代增强。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [query_process.py](cute-tool/cute_tool/tool/search_component/query_process.py), [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py), [url_fetch.py](cute-tool/cute_tool/tool/search_component/url_fetch.py)

```mermaid
classDiagram
    class DeepSearch {
        +run(query, request_id, max_loop, stream, stream_mode)
        +_iter_research_events()
        +_research_one_chapter()
        +_research_iteratively()
        +_execute_research_actions()
        +_search_queries_and_dedup()
    }
    class ChapterState {
        +chapter_id
        +title
        +content
        +queries
        +actions
        +docs
        +summary
        +source_ledger
    }
    class QueryProcess {
        +query_decompose()
        +chapter_research_actions()
        +extract_query_urls()
        +apply_query_url_actions()
    }
    class MixSearch {
        +search()
        +search_and_dedup()
        +parser()
    }
    class UrlFetchCache {
        +get()
        +has_any()
        +fetched_urls
    }
    class SourceLedger {
        +add_documents()
        +source_index()
        +build_evidence_context()
        +mark_used_by_urls()
    }
    class Reviewer {
        +review_research_round()
    }
    class Editor {
        +generate_edit_plan()
    }
    class SummaryEdit {
        +apply_edit_plan()
    }
    class Chapter {
        +summarize_chapter_stream()
        +update_chapter_summary()
        +merge_chapters()
    }

    DeepSearch --> ChapterState : owns
    DeepSearch --> QueryProcess : decompose
    DeepSearch --> MixSearch : search
    DeepSearch --> UrlFetchCache : fetch
    DeepSearch --> SourceLedger : evidence identity
    DeepSearch --> Reviewer : optional review
    DeepSearch --> Editor : optional edit plan
    DeepSearch --> SummaryEdit : apply ops
    DeepSearch --> Chapter : summarize + merge
```

这套分层的关键价值在于**把不确定性 LLM 输出限制在规划与编辑阶段，把证据获取、去重、URL 白名单、编辑应用等副作用放在确定性代码中**。例如 `ResearchAction` 使用 Pydantic 校验动作形态，`apply_edit_plan()` 校验 `base_version`、`old_text` 唯一性与操作区间不重叠，而 `SourceLedger` 只向模型暴露 URL、标题、使用情况等轻量索引，不暴露内部来源编号。Sources: [research.py](cute-tool/cute_tool/model/research.py), [summary_edit.py](cute-tool/cute_tool/tool/search_component/summary_edit.py), [source_ledger.py](cute-tool/cute_tool/tool/search_component/source_ledger.py)

## 查询拆解与研究动作规划

`query_decompose()` 使用 `DEEPSEARCH` 前缀的 OpenAI-compatible LLM 配置，模型优先取 `QUERY_DECOMPOSE_MODEL`，其次 `DEFAULT_MODEL`，默认 `gpt-4.1`；提示词来自 `chapter_structure_prompt`，并把当前日期、最大章节数 `QUERY_DECOMPOSE_MAX_SIZE`、每章最大搜索动作数 `CHAPTER_SEARCH_QUERY_MAX_SIZE` 注入模板。Sources: [query_process.py](cute-tool/cute_tool/tool/search_component/query_process.py), [deepsearch.yaml](cute-tool/cute_tool/prompt/deepsearch.yaml)

提示词要求章节 `title` 是展示标题、`content` 是具体研究任务，`actions` 只能是 `search/web_search` 或 `fetch_url/web_fetch`；用户问题中显式出现的 URL 必须放入 `fetch_url`，不能改写成搜索词，且模型不得猜测 URL。Sources: [deepsearch.yaml](cute-tool/cute_tool/prompt/deepsearch.yaml)

为防止模型漏规划 URL，`apply_query_url_actions()` 会从原始 query 中按出现顺序提取并规范化 `http(s)` URL；若这些 URL 尚未出现在章节动作中，就补到第一章节的 `fetch_url` 动作里，并同步重建该章节的 `search_queries`。Sources: [query_process.py](cute-tool/cute_tool/tool/search_component/query_process.py)

| 动作类型 | 工具 | 必填字段 | 代码约束 |
|---|---|---|---|
| `search` | `web_search` | `query` | 不允许携带 `url`；空 query 会被拒绝 |
| `fetch_url` | `web_fetch` | `url` | 不允许携带 `query`；URL 必须是绝对 `http(s)` 地址 |
| 别名兼容 | — | — | `web_search/search_web` 归一为 `search`，`fetch/webfetch/open_url` 归一为 `fetch_url` |
| 非法动作 | — | — | `normalize_research_actions()` 丢弃非法动作并记录 warning，不静默降级为搜索 |

Sources: [research.py](cute-tool/cute_tool/model/research.py), [query_process.py](cute-tool/cute_tool/tool/search_component/query_process.py)

## 混合检索与正文抽取

DeepSearch 初始化时把引擎开关绑定为 `MixSearch().search_and_dedup` 的偏函数，并显式传入 `use_jina_reader=False`；这意味着默认路径优先走直连正文解析，而不是 Jina Reader。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

`MixSearch.search()` 只并发调用被启用的引擎，并通过 `asyncio.TaskGroup` 汇合结果；子引擎调用 `search_and_dedup(parse_content=False)` 避免重复解析，外层 `MixSearch.search_and_dedup()` 再统一调用 `parser()` 抓取与清洗正文，最后丢弃空正文和重复正文。Sources: [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py), [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py)

正文解析策略是有层级的：若显式开启 Jina Reader，先用 `https://r.jina.ai/` 获取清洗文本；结果为空、异常或未开启时，直连目标 URL，HTML 优先用 `trafilatura` 提取 Markdown，包含表格与链接，失败后回退到 BeautifulSoup 的纯文本抽取。Sources: [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py)

| 引擎类 | 主要环境变量 | 说明 |
|---|---|---|
| `DDGSearch` | `DDG_REGION`、`DDG_SAFESEARCH` | 依赖 `ddgs` 库；缺失时跳过 |
| `BingSearch` | `BING_SEARCH_URL`、`BING_SEARCH_API_KEY` | 支持 JD gateway 与原生 Bing 请求头两种模式 |
| `JinaSearch` | `JINA_SEARCH_URL`、`JINA_SEARCH_API_KEY` | 支持 gateway POST 与原生 GET 路径参数两种模式 |
| `SogouSearch` | `SOGOU_SEARCH_URL`、`SOGOU_SEARCH_API_KEY` | 继承 JinaSearch 的协议实现 |
| `SerperSearch` | `SERPER_SEARCH_URL`、`SERPER_SEARCH_API_KEY` | 使用 `X-API-KEY` 请求头 |
| `ExaSearch` | `EXA_SEARCH_URL`、`EXA_API_KEY` | 默认 URL 为 `https://api.exa.ai/search` |
| 通用请求 | `PROXY`、`SEARCH_COUNT`、`SEARCH_TIMEOUT`、`SEARCH_PARSER_TIMEOUT`、`USE_JD_SEARCH_GATEWAY` | 控制代理、结果数、请求超时、解析超时与 gateway 模式 |

Sources: [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py), [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py)

## 分章并发、事件流与总结

`_iter_research_events()` 使用 `CHAPTER_THREAD_NUM`（缺省回退 `SEARCH_THREAD_NUM`，默认 5）限制章节并发，用一个 `asyncio.Queue` 汇聚各章节产生的 `search` 与 `chapter_summary` 事件；每个章节结束时写入 `done`，主循环等所有章节完成后再汇合 worker。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

单章研究先确保有动作：若规划阶段没有动作，就用章节查询或章节内容构造一个 `web_search`；然后并发执行搜索与 URL 抓取，得到文档后转换为带编号的 HTML，交给 `summarize_chapter_stream()` 流式生成章节总结。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [chapter.py](cute-tool/cute_tool/tool/search_component/chapter.py)

`docs_to_html()` 会根据 `SEARCH_ANSWER_MODEL` 的模型上下文长度，把文档裁剪到约 80% context 后拼成 HTML；章节总结提示词要求中文、客观、基于材料、关键结论使用 `[[编号]](原始URL)` 形式引用，且正文不出现内部来源编号。Sources: [chapter.py](cute-tool/cute_tool/tool/search_component/chapter.py), [deepsearch.yaml](cute-tool/cute_tool/prompt/deepsearch.yaml)

最终合并采用确定性拼接：`merge_chapters()` 按 `order` 排序章节，生成 `# 用户问题` 与 `## 序号. 标题` 的报告结构，并直接拼接每章 summary；它不调用 LLM 改写全文，而是按 `SEARCH_MERGE_CHUNK_SIZE`（默认 800）分块 yield，以兼容前端报告节流。Sources: [chapter.py](cute-tool/cute_tool/tool/search_component/chapter.py)

| SSE 事件 | `messageType` | 主要字段 | 触发点 |
|---|---|---|---|
| 章节规划 | `extend` | `query`、`searchResult.query`、`searchResult.chapters` | `run()` 完成章节拆解后 |
| 检索结果 | `search` | 全部章节的展示 query、docs 分组、chapters | 单章检索完成或迭代补搜后 |
| 章节总结 | `chapter_summary` | `chapterId`、`chapterSummary`、`chapterStreaming`、单章 docs | 章节总结按 token 阈值 flush 或完成时 |
| 报告增量 | `report` | `answer`，`isFinal=false` | `stream=true` 时按节流策略输出 |
| 最终报告 | `report` | `answer`，`isFinal=true` | 合并完成或超时降级 |
| 流结束标记 | — | `[DONE]` | FastAPI 端点在 generator 结束后发送 |

Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [tool.py](cute-tool/cute_tool/api/tool.py)

## 可选增强：轻量反思与有界迭代

默认路径不启用反思和迭代：`DEEPSEARCH_LIGHT_REFLECTION` 与 `DEEPSEARCH_ITERATIVE_EDITOR` 都通过环境变量判定，只有值为 `1/true/yes` 时开启；`max_loop` 参数虽然保留在请求协议中，但当前主流程并未用它驱动循环。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

轻量反思会在章节总结后调用 `search_reasoning()`，把原问题、章节摘要和历史查询交给 LLM 判断是否充分；若判定不足且返回有效 `rewrite_query`，DeepSearch 会补搜、追加查询、去重文档，并用 `update_chapter_summary()` 在保留原总结的基础上更新章节。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [chapter.py](cute-tool/cute_tool/tool/search_component/chapter.py)

有界迭代由 `_research_iteratively()` 实现，轮数被限制在 1 到 2，默认 2，每轮动作数限制在 1 到 3，默认 3；它先为初始文档建立 `SourceLedger` 与 `ResearchState`，再逐轮执行 Reviewer、动作执行、来源登记、证据打包、Editor 生成编辑计划与确定性应用。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

Reviewer 使用结构化输出解析为 `ReviewResult`，并要求 `base_version` 与当前 summary 版本一致；任何未解决的 high priority gap 都会强制 `sufficient=false`，随后代码过滤历史重复 query、已抓取 URL、来源账本中已有 URL 以及不在 `link_candidates` 白名单中的 URL。Sources: [reviewer.py](cute-tool/cute_tool/tool/search_component/reviewer.py)

Editor 不重写整篇章节，而是输出一批 `old_text/new_text` 编辑操作；`apply_edit_plan()` 要求版本匹配、`old_text` 非空且唯一、操作区间不重叠，应用后调用 `strip_internal_source_ids()` 清除内部编号，并通过 `mark_used_by_urls()` 反查哪些来源被真实引用。Sources: [editor.py](cute-tool/cute_tool/tool/search_component/editor.py), [summary_edit.py](cute-tool/cute_tool/tool/search_component/summary_edit.py), [source_ledger.py](cute-tool/cute_tool/tool/search_component/source_ledger.py)

| 停止原因 | 含义 | 触发条件 |
|---|---|---|
| `EMPTY_SUMMARY` | 没有可编辑总结 | 进入迭代时 `chapter.summary` 为空 |
| `SUFFICIENT` | Reviewer 判断已充分 | `review.sufficient=true` |
| `NO_ACTION` | Reviewer 未给出可执行动作 | 过滤后 `actions` 为空 |
| `NO_NEW_EVIDENCE` | 本轮没有新增记录 | `ledger.add_documents()` 返回空列表 |
| `EDIT_NOOP` | Editor 返回空操作 | `plan.ops` 为空 |
| `MAX_ROUNDS` | 达到轮数上限 | 有成功编辑但循环结束 |
| `NO_SUCCESSFUL_EDIT` | 从未成功应用编辑 | 结束时 `summary_version` 仍为 0 |

Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

## URL 抓取边界与来源账本

DeepSearch 对用户显式 URL 采取“先信任规划、执行时再校验”的策略：原始 query 中的 URL 会被补为 `fetch_url`，初次研究时 `allowed_urls` 来自原始 query；进入迭代后，`allowed_urls` 来自章节的 `link_candidates`，也就是后端记录的候选链接白名单。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [query_process.py](cute-tool/cute_tool/tool/search_component/query_process.py)

实际抓取受三层预算约束：每章最大抓取数 `DEEPSEARCH_MAX_URL_FETCHES_PER_CHAPTER` 默认 8，最大链接深度 `DEEPSEARCH_MAX_URL_DEPTH` 默认 1，抓取并发 `DEEPSEARCH_URL_CONCURRENCY` 默认 4；深度来自 `link_candidates`，初始化 URL 的深度为 0，抓取成功后会把页面中的候选链接记录为 `depth + 1`。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

`UrlFetchCache` 在一次 DeepSearch 运行中缓存成功与失败结果：同一规范化 URL 的并发请求通过 per-URL `asyncio.Lock` 合并，失败结果会被复用，避免重复上游请求；返回的 `Doc.data` 会保留 `origin`、`depth`、`original_url`、`final_url`、`parent_url` 与 `link_candidates`。Sources: [url_fetch.py](cute-tool/cute_tool/tool/search_component/url_fetch.py)

安全边界由 `UrlSafetyValidator` 执行：只允许带公网 IP 解析结果的 `http/https` URL，拒绝用户名密码、`localhost`、私网、回环、链路本地和保留地址；这意味着 DeepSearch 的 URL 抓取不是通用内网 HTTP 客户端，而是面向公开网页的证据获取通道。Sources: [url_fetch.py](cute-tool/cute_tool/tool/search_component/url_fetch.py)

`SourceLedger` 负责证据身份与引用生命周期：URL 规范化会移除 fragment 并压缩末尾斜杠，记录通过规范化 URL 与正文 SHA-256 双重去重，来源 ID 形如 `R2-S3`；但给 Reviewer/Editor 的 `source_index()` 与 `build_evidence_context()` 不暴露内部 ID，只暴露 URL、标题、查询、正文等必要信息。Sources: [source_ledger.py](cute-tool/cute_tool/tool/search_component/source_ledger.py), [source_ledger.py](cute-tool/cute_tool/tool/search_component/source_ledger.py), [source_ledger.py](cute-tool/cute_tool/tool/search_component/source_ledger.py)

引用是否“被使用”不是看模型输出的内部编号，而是从正文中的 URL 反查来源记录；未被编辑引用的当轮来源会被标记 `dropped_reason=NOT_REFERENCED_BY_EDIT`，从而在下一轮状态中形成可见的证据取舍。Sources: [source_ledger.py](cute-tool/cute_tool/tool/search_component/source_ledger.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

## 关键配置参考

配置可以分成五组：LLM 网关、搜索引擎、章节并发与总结、URL 抓取、迭代证据预算；其中 LLM 相关调用统一通过 `resolve_openai_compat_env("DEEPSEARCH")`，因此 `DEEPSEARCH_BASE_URL` / `DEEPSEARCH_API_KEY` 优先于全局 OpenAI 默认值。Sources: [query_process.py](cute-tool/cute_tool/tool/search_component/query_process.py), [reviewer.py](cute-tool/cute_tool/tool/search_component/reviewer.py), [test_deepsearch_llm_config.py](cute-tool/tests/test_deepsearch_llm_config.py)

| 环境变量 | 默认值 | 影响 |
|---|---|---|
| `DEEPSEARCH_BASE_URL` / `DEEPSEARCH_API_KEY` | 回退全局 OpenAI 配置 | DeepSearch LLM 调用的 API base 与 key |
| `QUERY_DECOMPOSE_MODEL` / `DEFAULT_MODEL` | `gpt-4.1` | 查询拆解模型 |
| `SEARCH_ANSWER_MODEL` | `gpt-4.1` | 章节总结、Reviewer、Editor 模型 |
| `USE_SEARCH_ENGINE` | `ddg` | 未显式传 `engines` 时启用的搜索引擎 |
| `SEARCH_COUNT` / `SEARCH_TIMEOUT` / `SEARCH_PARSER_TIMEOUT` | `10` / `99999` / `15` | 搜索条数、请求超时、正文解析超时 |
| `PROXY` | 空 | 搜索与网页抓取出站代理 |
| `USE_JD_SEARCH_GATEWAY` | `true` | Bing/Jina/Sogou 请求是否走 gateway 协议 |
| `DEEPSEARCH_TOTAL_TIMEOUT_SECONDS` | `1200` | 单次 DeepSearch 总超时 |
| `CHAPTER_THREAD_NUM` / `SEARCH_THREAD_NUM` | 回退 `5` | 章节并发与查询并发上限 |
| `SINGLE_PAGE_MAX_SIZE` | `200` | SSE docs 中正文截断长度 |
| `SEARCH_CHAPTER_LENGTH` | `1200` | 章节总结提示词期望字数 |
| `SEARCH_MERGE_CHUNK_SIZE` | `800` | 终稿流式合并块大小 |
| `DEEPSEARCH_LIGHT_REFLECTION` | `0` | 是否开启轻量反思补搜 |
| `DEEPSEARCH_ITERATIVE_EDITOR` | `0` | 是否开启有界 Review/Search/Edit |
| `DEEPSEARCH_MAX_RESEARCH_ROUNDS` | `2` | 迭代轮数，代码限制为 1–2 |
| `DEEPSEARCH_MAX_ACTIONS_PER_ROUND` | `3` | 每轮动作数，代码限制为 1–3 |
| `DEEPSEARCH_URL_TIMEOUT_SECONDS` | `30` | URL 抓取超时 |
| `DEEPSEARCH_MAX_URL_FETCHES_PER_CHAPTER` | `8` | 每章最大 URL 抓取数，代码上限 8 |
| `DEEPSEARCH_MAX_URL_DEPTH` | `1` | 链接跳转最大深度 |
| `DEEPSEARCH_URL_CONCURRENCY` | `4` | URL 抓取并发上限 |
| `DEEPSEARCH_EVIDENCE_MAX_CHARS` / `DEEPSEARCH_EVIDENCE_SOURCE_MAX_CHARS` | `16000` / `4000` | 证据上下文总/单源字符预算 |

Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py), [chapter.py](cute-tool/cute_tool/tool/search_component/chapter.py), [chapter.py](cute-tool/cute_tool/tool/search_component/chapter.py)

## 失败处理与降级策略

DeepSearch 的设计偏向“局部失败不阻断整体报告”：总超时会返回降级后的最终事件；单个搜索引擎异常会被吞掉并返回空列表；单个查询异常会被记录为空结果并继续其他查询；单章研究异常会把章节标记为 `failed` 并给出错误摘要。Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

| 异常场景 | 降级行为 | 可观测线索 |
|---|---|---|
| 总流程超时 | 返回 `isFinal=true` 的降级 answer | warning 日志 `deepsearch total timeout` |
| 某搜索引擎请求失败 | 该引擎返回空结果 | warning / exception 日志跳过该引擎 |
| 某查询并发任务失败 | 该查询记为空，其他查询继续 | `search query failed, continue with others` |
| 单章研究失败 | 章节状态 `failed`，summary 写入错误信息 | `chapter=... research failed` |
| Reviewer JSON/协议失败 | 记录 round error 并进入下一轮 | `REVIEW_PARSE_FAILED` |
| Editor 计划失败 | 最多两次尝试；仍失败则标记未使用来源并退出该轮 | `editor attempt=... failed` |

Sources: [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [search_engine.py](cute-tool/cute_tool/tool/search_component/search_engine.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py)

## 测试锚点

现有测试覆盖了 DeepSearch 的关键不变量：默认引擎选择与 Jina Reader 关闭、查询 URL 漏规划兜底、URL 去重与安全边界、来源账本不暴露内部编号、章节流式总结、迭代流程的版本推进与停止原因。Sources: [test_deepsearch_engine_selection.py](cute-tool/tests/test_deepsearch_engine_selection.py), [test_deepsearch_query_process.py](cute-tool/tests/test_deepsearch_query_process.py), [test_url_action_security.py](cute-tool/tests/test_url_action_security.py), [test_source_ledger.py](cute-tool/tests/test_source_ledger.py), [test_deepsearch_iterative_flow.py](cute-tool/tests/test_deepsearch_iterative_flow.py)

| 测试文件 | 锁定的行为 |
|---|---|
| `test_deepsearch_engine_selection.py` | 默认 `ddg`、显式 engines、不阻塞事件循环 |
| `test_deepsearch_query_process.py` | 搜索词去重、旧格式兼容、URL 规范化与补动作 |
| `test_search_engine.py` | DDG 结果映射、代理透传、正文抽取回退、混合搜索委托 |
| `test_source_ledger.py` | URL/hash 去重、证据上下文有界、内部 ID 不暴露 |
| `test_url_action_security.py` | 公网地址允许，本地/私网/链路本地/凭据 URL 拒绝 |
| `test_deepsearch_iterative_flow.py` | 两轮迭代、版本递增、Reviewer sufficient 时停止 |
| `test_deepsearch_refusal.py` | 完整章节后追加拒答文本的裁剪规则 |

Sources: [test_deepsearch_engine_selection.py](cute-tool/tests/test_deepsearch_engine_selection.py), [test_deepsearch_query_process.py](cute-tool/tests/test_deepsearch_query_process.py), [test_search_engine.py](cute-tool/tests/test_search_engine.py), [test_source_ledger.py](cute-tool/tests/test_source_ledger.py), [test_url_action_security.py](cute-tool/tests/test_url_action_security.py), [test_deepsearch_iterative_flow.py](cute-tool/tests/test_deepsearch_iterative_flow.py), [test_deepsearch_refusal.py](cute-tool/tests/test_deepsearch_refusal.py)

如果把 DeepSearch 放回整体系统阅读，下一步建议沿三条线展开：先用 [FastAPI 工具服务结构](./19-fastapi-gong-ju-fu-wu-jie-gou.md) 理解 `/deepsearch` 所在的服务边界，再用 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 对齐前端如何消费这些过程事件；如果需要比较检索能力边界，可继续阅读 [多模态 RAG 与知识库](./21-duo-mo-tai-rag-yu-zhi-shi-ku.md) 与 [浏览器遥控与 OpenCLI](./18-liu-lan-qi-yao-kong-yu-opencli.md)。Sources: [tool.py](cute-tool/cute_tool/api/tool.py), [deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [README.md](README.md)