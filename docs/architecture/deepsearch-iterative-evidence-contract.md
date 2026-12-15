---
title: DeepSearch 迭代研究证据链
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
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
- 已知漂移：
  - 搜索 provider 的环境变量和 key 不在本文展开，配置口径以代码为准。

## 搜索与正文抓取

搜索引擎包括 Exa、Tavily、Firecrawl、AnySearch、LangSearch、Diffbot、Tavily keyless、DDG、Exa MCP、Parallel MCP、Brave、Grok、GPT；Bing/Jina/Sogou/Serper 保留为显式模式。provider 只负责发请求和解析 `Doc`。DeepSearch 默认 `USE_SEARCH_ENGINE=auto`，通过 `SearchRouter.fallback()` 按与 Java WebSearch 相同的顺序逐个回退；显式逗号列表才通过 `SearchRouter.fanout()` 并发调用。`MixSearch` 仅保留为兼容壳。

正文抓取规则：

- 默认直连抓取；显式开启时才使用 Jina Reader。
- Jina 失败或返回空正文时，必须回退直连，不能丢掉搜索命中。
- 直连支持 HTML、XHTML、text、XML、JSON、octet-stream。
- HTML 先用 trafilatura 提取 markdown，失败后用 BeautifulSoup 取文本。
- 显式 URL 抓取（初始 URL、候选取证链接、Reviewer 的 `fetch_url`）通过 `UrlFetchCache → WebFetcher` 与普通 WebFetch 共用 PDF/Office 文档路由和 HTML 失败后的第三方抓取回退链：搜索侧后端按 Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP 排序，Jina Reader（有/无 Key）固定最后；初始 URL 在交给第三方 provider 前通过 `UrlSafetyValidator` 校验。
- 单次 DeepSearch 运行共享一个 `UrlFetchCache`：按规范化 URL 缓存成功和失败结果，并用 per-URL `asyncio.Lock` 合并并发章节的同一 URL 抓取；每次 `run()` 重新创建，不跨运行、也不与 Java `WebFetchPageCache` 共享。搜索结果正文解析 `SearchBase.parser` 是独立的批量轻量路径，不走 `UrlFetchCache`。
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

解析时使用 `json_repair` 做 JSON repair；空响应重试两次仍为空才报 `ReviewParseError`。异常文本中的 markdown code fence 会被剥离。

## SourceLedger

`SourceLedger` 追踪来源发现、去重、使用和丢弃：

- URL 规范化：去 fragment、统一 scheme/host 小写、统一末尾斜杠。
- 去重：按规范化 URL 和正文 SHA-256 hash 双重去重。
- source id 形如 `R<round>-S<n>`，只用于内部追踪。
- `mark_used_by_urls()` 从正文 URL 反查来源，避免把内部编号交给模型。
- 未被引用来源由 `drop_unused(..., reason="NOT_REFERENCED_BY_EDIT")` 标记丢弃。
- `strip_internal_source_ids()` 清除正文中残留的内部来源编号，只保留可点击 URL。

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

## 关键不变量

- 搜索失败不能拖垮整个 DeepSearch。
- Jina 是增强项，不是正文可得性的唯一来源。
- Reviewer 必须基于当前 summary version，不能使用旧快照。
- 来源去重既要防同一 URL，也要防同文不同 URL。
- 证据包必须有字符上限。
- 正文只保留真实 URL，不保留内部 source id。

## 变更记录

- 2026-11-29：根据第 30 轮只读审计新增。
- 2026-12-01：搜索调度从 `MixSearch` 迁到 `SearchRouter`；provider 集合与 DeepSearch 事件协议不变。
- 2026-12-14：DeepSearch URL 抓取与普通 WebFetch 共用文档/Reader 回退链；搜索侧抓取 provider 按搜索优先级排序并接入 AnySearch/Tavily keyless/Exa MCP/Parallel MCP；补充运行级 `UrlFetchCache` 缓存边界。
