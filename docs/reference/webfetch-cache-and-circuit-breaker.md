---
title: WebFetch 缓存与熔断
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: java page cache + deepsearch run cache + origin circuit breaker + PDF/Office/CSV document fallback chain + HTML reader fallback + structured failures
source_zread:
supersedes:
superseded_by:
---

# WebFetch 缓存与熔断

## 它解决什么问题

本文说明 Java 侧 WebFetch 的进程级页面缓存、按 origin 熔断、PDF/Office/CSV 文档回退链、HTML Reader 回退链、结构化失败语义和智能提炼开关；Python `web_fetcher.py` 的体积/重定向边界见 `cute-tool-runtime-contracts.md`，稳定错误码全集见 `docs/reference/webfetch-error-taxonomy.md`。

## 适用范围

- WebFetch URL 归一化与 fragment 去噪。
- 500 条 / 10 分钟页面缓存。
- 按协议、主机和端口组成的 origin 隔离的熔断。
- 按 URL 后缀、路径段和查询参数路由 PDF/Office/CSV。
- HTML 直连下载失败或正文提取为空时，按搜索优先级回退第三方抓取后端，最后尝试 Jina Reader。
- DeepSearch 运行级 `UrlFetchCache` 与 WebFetch 共用的文档/Reader 回退链。
- 403、提取失败、代理失败的差异化语义。
- `smart-extract` 开启时抓正文后再用内部模型按 prompt 提炼；关闭时直接把抓取正文作为 `content` 返回。

## 证据基线

- 代码基线：`86e17304` + 2026-12-02 工作区改动（未提交）
- 核对日期：2026-12-02（当前工作区）
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchPageCache.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/access/ToolAccessPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java`
  - `cute-tool/cute_tool/tool/web_fetcher.py`
  - `cute-tool/cute_tool/tool/document_fetch/`
  - `cute-tool/cute_tool/tool/document_fetch/tavily_extract.py`
  - `cute-tool/cute_tool/tool/document_fetch/diffbot_extract.py`
  - `cute-tool/cute_tool/tool/document_fetch/firecrawl_scrape.py`
  - `cute-tool/cute_tool/tool/document_fetch/anysearch_extract.py`
  - `cute-tool/cute_tool/tool/document_fetch/mcp_fetch.py`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchPageCacheTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchSmartExtractToggleTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolAccessPolicyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java`
  - `cute-tool/tests/test_document_url_router.py`
  - `cute-tool/tests/test_document_providers.py`
  - `cute-tool/tests/test_web_fetcher.py`
  - `cute-tool/tests/test_web_fetch_api.py`

## 字段 / 契约来源

缓存 key 来自归一化后的 URL，fragment 不参与 key。并发同 key 只允许一次加载。失败结果不进入缓存。

熔断按协议、主机和端口组成的 origin 隔离，30 秒起步、300 秒上限，状态机为 CLOSED / OPEN / HALF_OPEN，HALF_OPEN 只允许单探测。

### 智能提炼开关

`autobots.autoagent.web_fetch.smart-extract` 默认 `false`：WebFetch 只要求 `url`，抓到正文后直接返回，`content` 是页面原文，不调用二次模型。

设为 `true` 后恢复智能提炼：

- 工具 schema 包含 `url` 和必填 `prompt`；
- 抓取正文截断后再交给内部模型处理，`content` 是模型提炼结果；
- 会写入 `CALL_KIND_INTERNAL_TOOL_EXTRACT` 账本行；
- 缓存、熔断、Reader/文档 provider 回退和结构化失败语义在两种模式下都不变。

### 文档路由

`WebFetcher.fetch()` 在下载前只做 URL 提示判断，不发 HEAD、不读文件头：

| URL 提示 | 抓取优先级 |
|---|---|
| PDF | Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| DOC/DOCX/DOCM、XLS/XLSX/XLSM、PPT/PPTX/PPTM | Exa Contents → Firecrawl Scrape → Exa MCP → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| CSV/TSV | Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| HTML 直连下载失败（403/404/401/402/5xx、超时、连接失败等；`image`/`xml_rss` 的 415 除外）或正文提取为空 | 先直连；失败后 Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| 其他 | 现有 HTML/Markdown/纯文本/JSON 下载 |

路由只使用路径段和少量查询参数（`format`、`type`、`file`、`filename`、`download`、`response-content-disposition`），不使用整条 URL 的 `contains("pdf")`，也不匹配域名。

搜索侧抓取后端顺序必须保持为搜索 auto 顺序（`AUTO_PROVIDER_ORDER`）的子序列：Exa → Tavily → Firecrawl → AnySearch → Diffbot → Tavily keyless → Exa MCP → Parallel MCP；没有 URL 抓取能力的 LangSearch/DDG/Brave/Grok/GPT 不进入链。Jina Reader 不属于 auto 搜索链，固定排在所有搜索侧抓取后端之后作为最后兜底。

每次 `WebFetcher.fetch()` 使用同一个总超时预算：HTML 直连占用约 2/3，其余留给失败后的 Reader 链；单次 provider 尝试最多 30 秒。任一 provider 抛错、未配置或返回空正文时继续下一个。全部失败时错误 `details` 包含 `providersTried` 和 `attempts`，每个 attempt 保留 `provider`、`errorCode`、`statusCode`、`upstreamStatus`、`message` 和 provider 自己的 `details`。HTML 下载失败后若全部 Reader 失败，保留原始下载错误码与 `upstreamStatus`；正文提取为空仍返回 `422 CONTENT_EXTRACTION_FAILED`。

Jina Reader 的“有 Key”和“无 Key”是两个独立尝试：有 Key 阶段要求 `JINA_API_KEY`，未配置或失败后再尝试无 Key Reader。Exa Contents 使用 `EXA_API_KEY`；Exa MCP 与 Parallel MCP 默认使用官方远程 MCP 地址，可分别用 `EXA_MCP_URL`、`PARALLEL_MCP_URL` 覆盖；Tavily Extract 使用 `TAVILY_API_KEY`，Tavily keyless 使用 `X-Tavily-Access-Mode: keyless`；Firecrawl Scrape、AnySearch Extract、Diffbot Article、Keenable Fetch 分别使用 `FIRECRAWL_API_KEY`、`ANYSEARCH_API_KEY`、`DIFFBOT_API_KEY`、`KEENABLE_API_KEY`。任一 provider 未配置或失败时记为 `DOCUMENT_PROVIDER_NOT_CONFIGURED` / `DOCUMENT_PROVIDER_FAILED` 并继续下一个。

PDF/Office/CSV 成功结果和其他网页一样写入 Java 页面缓存；缓存 key 仍是规范化 URL，`contentSource` 记录实际 provider，`metadata.provider` 记录 provider 系列（`exa`/`tavily`/`tavily-keyless`/`firecrawl`/`anysearch`/`diffbot`/`exa-mcp`/`parallel-mcp`/`jina`），`metadata.documentProvider` 记录文档链上的具体尝试名（如 `jina-key`）。HTML Reader 回退成功时记录 `readerFallback=true` 和 `readerProvider`，下载失败后兜底成功还记录 `originalError`。缓存命中不调用 Python，也不调用任何文档 reader。

### DeepSearch 运行级缓存

DeepSearch 的搜索结果补抓与显式 URL 抓取（初始 URL、候选取证链接和 Reviewer 的 `fetch_url`）都通过 `UrlFetchCache` 调用同一个 `WebFetcher(url_validator=UrlSafetyValidator())`：provider 正文足够且无截断标记时直接复用；正文为空、过短或带截断标记时，所有对应搜索结果 URL 都经这条链补抓。PDF/Office 路由和 HTML 失败后的 Reader 链与普通 WebFetch 共用，但初始 URL 在交给第三方 provider 前必须通过公网地址校验；第三方 provider 自行跟随重定向，无法沿用直连的逐跳校验，这是已知残余风险。`UrlFetchCache` 在单次 DeepSearch 运行内按规范化 URL 缓存成功与失败结果，并用 per-URL `asyncio.Lock` 合并并发章节的同一 URL 抓取；每次 `DeepSearch.run()` 重新创建，不跨运行持久化，也不与 Java 进程级 `WebFetchPageCache` 共享。

## 默认值与不变量

- 500 条缓存、10 分钟过期。
- 失败不缓存。
- 非网络失败不触发熔断。
- 文档 provider 路由失败与 HTML 提取失败（422）不写目标 Origin 的熔断状态；Reader 兜底成功按成功重置，全部失败且保留原始网络类下载错误时沿用原有网络失败计数。
- Reader 回退成功时 `metadata.originalError` 只保留直连失败诊断，不参与 Java 侧工具失败判定；顶层 `ok=true`、`status=200` 且正文非空的结果保持成功，不被其中的 403 / 连接失败文案染红。
- 403、内容提取失败、代理失败有不同用户可见语义。
- 200 但只返回 JS 空壳、登录页、Cookie 墙或导航内容时不做自动判定；由 WebFetch 工具描述引导模型用 `exec_command` 沙箱浏览器复核。
- 熔断状态不能跨 origin 串扰。
- 进程重启后缓存和熔断状态重置。
- 本版不校验文档 provider 返回内容是否为登录页，也不做文件头探测。

## 修改检查清单

- 是否改变缓存容量或 TTL？
- 是否改变 origin key？
- 是否让非网络失败触发熔断？
- 是否保持结构化失败结果稳定？
- 是否避免把 `metadata.originalError` 当成整次抓取失败？
- 是否同步 Python 侧体积/重定向限制说明？
- 是否改变 PDF/Office 路由规则或 provider 错误语义？
- 是否保持 `smart-extract=false` 时零二次模型调用、入参只有 `url`？
