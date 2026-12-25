---
title: WebSearch 多 Provider 路由契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-20
verified_commit: 86e17304
scope: WebSearchTool provider routing and credential fallback
source_zread:
supersedes:
superseded_by:
---

# WebSearch 多 Provider 路由契约

## 它解决什么问题

说明 WebSearch 工具如何在 Grok、GPT、Exa、AnySearch、LangSearch、Diffbot、Firecrawl、Tavily（Key / 官方 keyless）、Brave，以及 DDGS、Exa MCP、Parallel MCP 之间选择 provider、处理凭证缺失和失败续试，并把搜索结果规范成统一结构。

## 适用范围

- `WebSearchTool`。
- `cute-tool` 的 `/v1/tool/web_search` 与 DeepSearch 搜索调度。
- `autobots.autoagent.web-search.*` 配置。
- Provider 搜索结果解析与引用输出。
- 搜索工具的保护测试。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebSearchTool.java`
  - `Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/WebSearchProperties.java`
  - `cute-tool/cute_tool/tool/search_component/core/registry.py`
  - `cute-tool/cute_tool/tool/search_component/core/router.py`
  - `cute-tool/cute_tool/api/tool.py`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ShellAndWebSearchToolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/websearch/KeylessWebSearchProviderTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/websearch/WebSearchProviderFallbackTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/websearch/WebSearchFaviconFieldTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/websearch/WebSearchDateRangeTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/websearch/WebSearchToolDescriptionTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/websearch/WebSearchImageTest.java`
  - `cute-tool/tests/test_search_registry.py`
  - `cute-tool/tests/test_web_search_providers.py`
  - `cute-tool/tests/test_web_search_api.py`
  - `cute-tool/tests/test_search_time_metadata.py`

## 字段 / 契约来源

`WebSearchProperties` 的 prefix 是 `autobots.autoagent.web-search`，yml 中可以写 `web_search`，relaxed binding 会归一化。

`mode` 支持 `auto`、`grok`、`xai`、`gpt`、`openai`、`exa`、`anysearch`、`langsearch`、`diffbot`、`keenable`、`firecrawl`、`tavily`、`tavily-keyless`、`brave`、`ddgs`、`exa-mcp`、`parallel-mcp`、`firecrawl-public`、`disabled`。`auto` 按 Exa → Tavily Key → Firecrawl → AnySearch → LangSearch → Diffbot → Keenable → Tavily keyless → DDGS → Exa MCP → Parallel MCP → Brave → Grok → GPT 顺序尝试；强制模式只尝试指定 provider。

## Python 对等实现

`cute-tool` 不再维护独立的搜索顺序。`core/registry.py` 的 `AUTO_PROVIDER_ORDER` 与 Java 的 auto 顺序逐项一致：

```text
exa → tavily → firecrawl → anysearch → langsearch → diffbot → keenable
→ tavily-keyless → ddg → exa-mcp → parallel-mcp → brave → grok → gpt
```

- `/v1/tool/web_search` 默认 `mode=auto`，用 `SearchRouter.fallback()` 顺序回退；`mode=ddgs` 只跑本地 DDGS；其他 provider 走显式模式。
- `allowedDomains` / `blockedDomains` 不能同时指定；DDGS、Firecrawl、AnySearch、LangSearch、Diffbot、Brave 使用 site 查询语法，Tavily 和 Exa 优先使用原生域名字段，Keenable 单个白名单域名用原生 `site`、黑名单用原生 `exclude_domains`、多个白名单退回 site 查询语法。
- 单个 provider 的异常、非 2xx、0 条结果都不会中断链路；全部为空返回空结果，全部失败返回统一错误。
- DeepSearch 的 `USE_SEARCH_ENGINE=auto` 走与 `/web_search` 相同的顺序回退，并继续对命中结果抓取正文；显式逗号列表（如 `ddg,exa`）才使用 `fanout()` 并发。
- WebFetch 的搜索侧抓取链复用同一优先级，只保留支持 URL 抓取的 provider：`exa → tavily → firecrawl → anysearch → diffbot → keenable → tavily-keyless → exa-mcp → parallel-mcp`；Jina Reader 不属于 auto 搜索链，固定作为最后的独立兜底。Java `WebFetchTool` 本身不抓网页、只委托 Python `/v1/tool/web_fetch`，因此 Keenable 抓取只接 Python `document_fetch/keenable_extract.py` 一处，Java web_fetch 与 DeepSearch fetch_url 自动受益；Office/CSV 路由不含 Keenable。搜索顺序变化时需同步 `web_fetcher.py` 的 `URL_FETCH_PROVIDER_ORDER` 并由 `test_web_fetcher.py` 校验仍是 `AUTO_PROVIDER_ORDER` 的子序列。
- Java `DdgsSearchProvider` 显式发送 `"mode": "ddgs"`，避免 Java 的 DDGS 回退再次进入 Python auto 链形成嵌套回退。
- Firecrawl Public 仍不进入 Python auto；它只在 Java 显式 `mode=firecrawl-public` 保留。

AnySearch 使用 `autobots.autoagent.web-search.anysearch-api-key`（推荐通过环境变量
`AUTOBOTS_AUTOAGENT_WEB_SEARCH_ANYSEARCH_API_KEY` 注入）和可选的
`anysearch-search-url`（默认 `https://api.anysearch.com/v1/search`）。请求使用
`Authorization: Bearer <key>`，提交 `query` 与 `max_results`；响应读取
`data.results[].title/url/snippet`，没有 `snippet` 时回退 `content`。官方接口还支持
`tag`、`zone`、`language` 等能力，但当前通用 WebSearch 不自动猜测这些垂直参数。

LangSearch 使用 `LANGSEARCH_API_KEY` 注入 `langsearch-api-key`，由 `LangSearchProvider.java` 发起 Web Search 请求并发送 `Authorization: Bearer <key>`，结果读取 `data.webPages.value[].name/url/snippet`。LangSearch 的免费额度按账户每日重置 token 额度计量，不等于无限使用。

Diffbot 使用 `DIFFBOT_API_KEY` 注入 `diffbot-api-key`，由 `DiffbotSearchProvider.java` 发起带 `text` 和 `size` 参数的 Web Search 请求，发送 `Authorization: Bearer <key>`，结果读取 `search_results[].title/pageUrl/content`。Diffbot Free 额度由服务方账户计划控制，当前官方计划口径为每月有限 Web Search 次数。

Keenable 使用 `KEENABLE_API_KEY` 注入 `keenable-api-key`（可选 `keenable-search-url`，默认 `https://api.keenable.ai/v1/search`），作为备用链排在其他有 Key 后端之后、keyless 之前。请求发送 `X-API-Key`，只提交官方字段 `query` / `max_results` / `snippet_max_length` / `site` / `exclude_domains` / `published_after` / `published_before`（未知参数返回 400），结果读取 `results[].title/url/snippet/published_at`；不提供图片与 favicon。抓取走 Python `POST https://api.keenable.ai/v1/fetch`（可选 `KEENABLE_FETCH_URL` 覆盖），单 URL、`content.max_chars=100000`，结果读 `results[0].content/title/favicon`；本机/内网/带凭据 URL 在发给 Keenable 前被拦截。

Firecrawl 使用 `autobots.autoagent.web-search.firecrawl-api-key`（推荐通过环境变量
`FIRECRAWL_API_KEY` 注入）和可选的 `firecrawl-search-url`（默认
`https://api.firecrawl.dev/v2/search`）。请求使用 `Authorization: Bearer <key>`，提交
`query` 与 `limit`；v2 响应读取 `data.web[].title/url/description`，同时兼容旧版
`data[]`，没有 `description` 时回退 `snippet` 或 `markdown`。当前仅使用搜索结果，
不自动开启额外的全文抓取，避免无意增加 credits 消耗。

`ddgs` 通过 `cute-tool/cute_tool/api/tool.py` 暴露的本地 HTTP 搜索端点调用已有 DDGS 实现，由 Python `DDGS` 包执行，不需要 Key。`exa-mcp` 与 `parallel-mcp` 分别直接远程 POST 到 `https://mcp.exa.ai/mcp` 和 `https://search.parallel.ai/mcp`，调用 `web_search_exa` / `web_search` JSON-RPC 工具，不部署本地 MCP Server。`firecrawl-public` 使用 `https://mcp.firecrawl.dev/v2/mcp` Hosted MCP，按 Streamable HTTP 的初始化、会话通知、工具调用三步流程调用 `firecrawl_search`；该 endpoint 是无状态 MCP，`initialize` 可能不返回 `Mcp-Session-Id`，缺失时按无状态继续而不是报错。该 provider 当前只用于显式 `mode=firecrawl-public`，不进入 `auto` 链。

Firecrawl 对匿名 keyless 层做出口 IP 风控：走被判定为 VPN/代理的机房 IP 时，REST 返回 `403`，MCP 返回 `Anonymous keyless access is unavailable for this request`；直连住宅/本地出口则可用。Java/OkHttp 默认 `ProxySelector` 是 `DIRECT`，但若 JVM 显式配置了 `https.proxyHost` 或运行环境强制代理，就会命中该限制。带 Firecrawl API Key 的请求不受这条匿名风控影响。

结果 data 包含 `tool`、`ok`、`query`、`provider`、`durationSec`、`timeFilter?`、`imageResult`、`hits` 和引用提示；存在 summary 时也返回 summary。`hits[]` 包含 `title`、`url`、`snippet?`、`publishedDate`（缺失写 `unknown`）、`author`（缺失写 `unknown`）、`faviconUrl?`、`images?[]`（每项含 `imageUrl`，可带 `thumbnailUrl/pageUrl/title/sourceDomain`）。Tavily（请求带 `include_favicon=true`）、Exa（`favicon`）与 Brave（`meta_url.favicon`）的图标 URL 归一化后写入 `hits[].faviconUrl`，只接受 http/https；其余 provider 不提供该字段，前端回退到后端 `/api/agent/favicon` 解析。

`ToolExecutionPipeline` 对 `WebSearch` / `web_search` 只按顶层 `ok`、`status` 和明确错误字段判断调用失败，不递归扫描 `hits[].title/snippet/url` 或 `summary`。搜索命中内容出现 `HTTP 403`、`403 Forbidden` 时，不应把成功的搜索调用标成失败；真实 provider 全失败仍由 `WebSearchTool` 的失败 payload 表达。

## 时间筛选、图片与来源元数据（2026-12-20）

WebSearch 模型入参只暴露精确日期，不暴露 `time_range` 等相对枚举：

- `start_date` / `end_date`：可选，`YYYY-MM-DD`，按文章发布时间筛选且包含边界；可只传一端，两端同时存在时必须 `start_date <= end_date`，否则工具直接报参数错误。
- 工具描述注入运行时当前日期和时区；用户说“最近一周/一个月”时由模型自行换算成起止日期。
- `include_images` 默认 `false`；为 `true` 时返回图片 URL，不下载图片二进制。
- `allowed_domains` 与 `blocked_domains` 互斥；不支持原生域名过滤的 provider 转成 `site:` / `-site:` 查询语法。

Provider 能力由 `SearchProviderCapabilities`（Java）与 `time_filter.py`（Python）的同一套能力表声明，覆盖精确日期范围、相对日期窗口、query 日期提示、图片、favicon、author、publishedDate。当前能力表声明精确日期原生支持：Tavily、Tavily keyless、Exa、Brave、Firecrawl、Keenable；只看相对窗口：LangSearch、DDGS；其余走 query 日期提示或 `unsupported`。图片 URL 支持：Tavily、Tavily keyless、Exa、Firecrawl；其他 provider 返回 `imageResult.applied=false`。Firecrawl 等 provider 的日期与图片参数随账户和 endpoint 能力变化，失败时降级并如实写 `applied/mode`，不能把未生效能力标成原生生效。

`timeFilter` 描述最终产出结果的 provider，不是第一个尝试的 provider：

- `mode=provider` + `applied=true`：provider 原生参数已生效（精确范围或匹配的相对窗口）。
- `mode=query` + `applied=true`：只能把日期词拼进 query，不是硬过滤。
- `mode=unsupported` + `applied=false`：最终 provider 无法表达日期范围。
- fallback 时优先尝试支持精确日期或匹配相对窗口的 provider；原生 provider 全失败后才允许降级到 query 模式，结果字段必须如实降级，不能悄悄放宽时间语义。
- `imageResult` 是整次搜索的图片能力状态（`requested/applied/mode/reason`），不表示图片数量；图片在 `hits[].images[]` 中，可多张。

模型可见文本由 `ToolObservationFormatter.projectWebSearch()` 生成：整次搜索开头最多出现一次 `Time filter` 与 `Image results`；每条 hit 显示标题、URL、截断后的 snippet、`Published`（缺失写 `unknown`）、有值时的 `Author`，以及最多 6 条图片 URL。`faviconUrl`、`canonicalUrl`、`normalizedUrl` 不进入模型文本，只保留在账本/展示数据中。

去重由 `SearchSupport` 使用 `UrlIdentity`：优先 `canonicalUrl`，否则对 URL 做 scheme/host 小写、去默认端口、去 fragment 与跟踪参数后得到 `normalizedUrl`，再回退原始 URL；点击与引用仍保留原始 `url`。搜索默认只返回 snippet 预览，不默认抓取全文，需要原文时由模型对选中 URL 调 `WebFetch`。

## 默认值与不变量

- `mode` 默认 `auto`。
- Grok 没有独立 key 时回退 `llm.default` / `llm.settings`。
- 非 Grok 模型不能误发 Grok 搜索参数。
- `allowed_domains` 与 `blocked_domains` 不能同时使用。
- 时间筛选模型入参只有 `start_date/end_date`，不恢复 `time_range`；非法日期或 `start_date > end_date` 直接报错。
- `publishedDate` 缺失写 `unknown`，不能用当前时间冒充，也不能把“provider 不支持时间筛选”写进 `publishedDate`。
- `timeFilter` / `imageResult` 只在结果顶层表达一次；模型文本与前端卡片不得逐条重复这两个对象。
- 图片只返回 URL；`include_images` 默认 `false`。
- provider 失败的续试不能污染已成功结果。
- 搜索结果正文中的 403 是数据，不是本次 WebSearch 调用失败。
- provider 成功但返回 0 条时视为不可用，继续尝试下一个；只有所有 provider 都成功且都为 0 条时，才返回 `ok=true` 的空结果。
- AnySearch 的域名过滤通过通用查询语法转换，保持与不支持原生域名过滤的 provider 一致。
- Firecrawl 的域名过滤通过通用查询语法转换；当前不自动启用 `scrapeOptions`。
- Tavily 有 Key 时发送 `Authorization: Bearer <key>`；没有 Key 且 `tavily-keyless-enabled=true` 时发送官方要求的 `X-Tavily-Access-Mode: keyless`。keyless 是匿名免费层，不是无限免费服务，仍受 Tavily 的限流、额度和可用性策略约束；不带该 Header 会收到未登录错误。
- 最终回答需要带 markdown 链接的 Sources 段。
- 所有 provider 都不可用时返回明确“未配置”错误，而不是空成功。
- Tavily keyless 只能在显式 Header 存在时启用，不得裸调 `/search`。
- `keyless-fallback-enabled=false` 时不尝试 Tavily keyless、DDGS、Exa MCP 和 Parallel MCP。
- MCP provider 遇到非 2xx、JSON-RPC error、空文本或空结果时继续回退。
- LangSearch / Diffbot Key 只从环境变量注入，不写入仓库配置。

## 修改检查清单

- 是否改变 provider 顺序或强制模式别名？
- 是否改变凭证回退？
- 是否同步 provider 请求/响应解析？
- 是否保持域名过滤互斥？
- 是否补充 provider 优先级测试？
- 是否保持 Firecrawl v2 `data.web` 与旧版 `data[]` 双形态解析？
- 是否同步 AnySearch 的请求字段、鉴权头和 `data.results` 响应解析？
- 是否同步 Tavily Key 与 keyless 的鉴权分支、匿名开关和回退顺序？
- 是否保持 DDGS 本地端点、MCP JSON-RPC 工具名/解析、Firecrawl Public 无鉴权头和无状态会话处理？
- 是否同步 LangSearch 的 `data.webPages.value`、Diffbot 的 `search_results` 解析和环境变量鉴权？
- 是否保持 WebSearch 失败判定只看顶层状态，不误伤命中内容？
