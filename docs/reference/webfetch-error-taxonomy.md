---
title: cute-tool WebFetch 结构化错误边界
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: 86e17304
scope: cute-tool WebFetch + document provider fallback chain + FastAPI error response + middleware fallback
source_zread:
supersedes:
superseded_by:
---

# cute-tool WebFetch 结构化错误边界

## 它解决什么问题

WebFetch 的失败不只是“请求失败”：上游 403、下载超时、TLS、代理、DNS、内容提取失败、重定向异常和响应体过大都有不同诊断价值。本文说明 `cute-tool` 如何把这些失败编码成稳定的 `errorCode`、`stage`、`upstreamStatus` 和 HTTP 响应。

## 适用范围

- `POST /v1/tool/web_fetch` 的结构化失败响应。
- Python `WebFetcher` 的下载、提取、重定向与体积边界。
- FastAPI 未捕获异常的统一 500 兜底。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/web_fetcher.py`
  - `cute-tool/cute_tool/tool/document_fetch/`
  - `cute-tool/cute_tool/util/middleware_util.py`
  - `cute-tool/cute_tool/api/tool.py`
- 保护测试：
  - `cute-tool/tests/test_web_fetcher.py`
  - `cute-tool/tests/test_web_fetch_api.py`
  - `cute-tool/tests/test_document_url_router.py`
  - `cute-tool/tests/test_document_providers.py`
- 已知漂移：
  - Java 侧页面缓存与按 origin 熔断见 `docs/reference/webfetch-cache-and-circuit-breaker.md`；本文只写 Python 工具边界。

## HTTP 上游错误码

| HTTP 状态 | errorCode |
|---|---|
| 401 | `HTTP_UNAUTHORIZED` |
| 402 | `HTTP_PAYMENT_REQUIRED` |
| 403 | `HTTP_FORBIDDEN` |
| 404 | `HTTP_NOT_FOUND` |
| 408 | `HTTP_TIMEOUT` |
| 429 | `HTTP_RATE_LIMITED` |
| 5xx | `REMOTE_5XX` |
| 其他 HTTP 错误 | `HTTP_ERROR` |

API 会保留上游状态码：`WebFetchError.status_code` 同时作为响应 HTTP status 和 body 的 `code`，`upstream_status` 写入 `upstreamStatus`。

## 客户端下载错误码

| 异常来源 | errorCode |
|---|---|
| `asyncio.TimeoutError` | `DOWNLOAD_TIMEOUT` |
| `ssl.SSLError` | `TLS_FAILED` |
| `aiohttp.ClientProxyConnectionError` | `PROXY_CONNECT_FAILED` |
| DNS 解析失败 | `DNS_FAILED` |
| `ConnectionResetError` / 连接失败 | `CONNECTION_FAILED` |
| `aiohttp.ClientPayloadError` | `DOWNLOAD_FAILED` |

用户可见中文提示只覆盖 DNS、代理、TLS、连接和下载超时等稳定语义；其他失败由上层使用通用提示。

## 内容与重定向错误码

| 失败阶段 | errorCode | 说明 |
|---|---|---|
| 正文提取 | `CONTENT_EXTRACTION_FAILED` | HTTP 成功但无法提取正文；可带 `details` 诊断字段 |
| 类型检查 | `CONTENT_TYPE_UNSUPPORTED` | 非 HTML / Markdown / 纯文本 / JSON |
| 内容为空 | `CONTENT_EMPTY` | 页面内容为空 |
| 重定向 | `UPSTREAM_REDIRECT_LIMIT` | 上游重定向超过限制 |
| 重定向 | `UPSTREAM_REDIRECT_INVALID` | 重定向目标不合法 |
| 体积 | `RESPONSE_TOO_LARGE` | 响应体超过工具限制 |

`CONTENT_TYPE_UNSUPPORTED` 的 `details` 现在包含 `contentType`、`detectedType`、`finalUrl`。`detectedType` 只根据 `Content-Type` 映射为 `pdf/doc/docx/xls/xlsx/ppt/pptx/image/xml_rss/unknown`（`csv` 只来自 URL 文档路由，不属于该 415 details），不读文件头，也不触发二次请求。`application/json`、`text/json` 与 `application/*+json` 按文本接受，不再返回 415。XML/RSS（如 `application/atom+xml`、`application/rss+xml`、`text/xml`）映射为 `xml_rss`，图片映射为 `image`；Java 侧 hint 会提示改用脚本解析或下载后交给专门工具，避免 Agent 重复 WebFetch 同一地址。

`CONTENT_EXTRACTION_FAILED` 的 `details` 可包含 `pageStatusCode`、`contentType`、`responseBytes`、`extractor`、`extractorChars`、`markdownAlternate`。这些字段用于诊断，不是面向最终用户的文案。

响应体读取按块循环到 EOF，再校验 2MB 上限；`responseBytes` 表示完整解码后的正文大小。`Transfer-Encoding: chunked` 页面只调用一次 `content.read()` 会导致 HTML 在头部被截断，表现为正文提取 0 字符，不能把这种情况误判为纯前端渲染。

HTML 直连下载优先；下载阶段失败（403/404/401/402/5xx、超时、连接失败、空响应等，`image`/`xml_rss` 的 415 除外）或正文提取为空时，继续尝试 `Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有/无 Key）`。普通 API WebFetch 与 DeepSearch（带 `url_validator`）共用同一链；DeepSearch 在把初始 URL 交给第三方 provider 前先经过 `UrlSafetyValidator` 校验。

全部 Reader 失败时，下载类失败保留原始 HTTP/传输错误码、状态码、`stage=download` 和 `upstreamStatus`，仅在 `details` 中增加 `readerFallback`、`readerProvidersTried` 和 `readerFallbackAttempts`；正文提取为空仍返回 `422 CONTENT_EXTRACTION_FAILED`，并带提取诊断和 Reader 尝试记录。成功结果在 metadata 中记录 `readerFallback=true` 和实际 `readerProvider`；下载失败后由 Reader 兜底成功时还记录 `originalError`（原状态码、`errorCode`、`stage`、`upstreamStatus`、`message`），正文提取为空后兜底成功时保留 `originalExtractor`。

Java 侧对 `CONTENT_EXTRACTION_FAILED` 的 `hint` 会明确提示：页面可能是 JavaScript 动态渲染，不要重复 WebFetch 同一地址；应使用 `exec_command` 在沙箱内打开浏览器，或改用 `browser`/`agent_browser` 工具，仍失败再换信息源。

## 文档读取 provider 错误码

搜索侧抓取 provider 的顺序与搜索 auto 优先级保持一致：`Exa → Tavily → Firecrawl → AnySearch → Diffbot → Tavily keyless → Exa MCP → Parallel MCP`；不属于 auto 搜索链的 Jina Reader 作为最后的独立兜底（有 Key → 无 Key）。不同文档格式只保留支持该格式的 provider：

- HTML / PDF：Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key）。
- Office（DOC/DOCX、XLS/XLSX、PPT/PPTX）：Exa Contents → Firecrawl Scrape → Exa MCP → Jina Reader（有 Key）→ Jina Reader（无 Key）。
- CSV/TSV：Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key）。

每个 provider 使用以下稳定错误码：

| errorCode | HTTP | 说明 |
|---|---:|---|
| `DOCUMENT_PROVIDER_NOT_CONFIGURED` | 503 | provider key 或地址未配置 |
| `DOCUMENT_PROVIDER_FAILED` | 502 | provider 网络失败、非 2xx、响应无法解析或正文为空 |

全部 provider 失败时，`details` 至少包含：

```json
{
  "detectedType": "pdf",
  "provider": "exa",
  "providersTried": ["exa", "tavily", "firecrawl", "anysearch", "diffbot", "tavily-keyless", "exa-mcp", "parallel-mcp", "jina-key", "jina-no-key"],
  "attempts": [
    {
      "provider": "exa",
      "errorCode": "DOCUMENT_PROVIDER_FAILED",
      "statusCode": 502,
      "upstreamStatus": 402,
      "message": "Exa 文档读取失败",
      "details": {"responseStatus": 402}
    }
  ]
}
```

`provider` 是该路由的首选 provider；`providersTried` 按实际尝试顺序列出链上的 provider，`attempts` 与之一一对应。全部 provider 都未配置时，顶层 `errorCode` 为 `DOCUMENT_PROVIDER_NOT_CONFIGURED`。

Java 侧把这两个错误统一映射为 `document_provider_failed`，`retryable=false`，并给出一句“用 `exec_command` 下载到 workspace，再用对应 reader 阅读”的提示。provider 失败不写目标 Origin 的熔断状态。

## 响应体契约

`WebFetchError` 在 `/v1/tool/web_fetch` 中映射为：

- HTTP status：`status_code`
- body `code`：`status_code`
- body `message`：工具错误文案
- body `errorCode`：稳定错误码
- body `stage`：失败阶段，如 `download`、`extract`、`provider`
- body `upstreamStatus`：上游状态码（存在时）
- body `details`：可选诊断对象

`INVALID_WEB_FETCH_REQUEST` 用于请求参数校验失败，例如 `requestId` 为空；不支持的 content type 走 `415 CONTENT_TYPE_UNSUPPORTED`。

## 中间件兜底

`UnknownException` 捕获未被业务代码处理的异常：

- 完整堆栈只写入日志。
- HTTP 响应固定为 500。
- body 为 `code: 500`、`message: "Internal server error"`、`requestId`。
- 不把异常堆栈或实现细节返回给调用方。

`RequestHandlerRoute` 只记录 POST 请求的 content type / length，不记录正文；`HTTPProcessTimeMiddleware` 生成 request id 并写 `X-Process-Time`。

## 关键不变量

- 错误码是稳定契约，不能直接用异常类名替代。
- 上游 HTTP 状态码要尽量原样保留。
- 提取失败与下载失败必须区分。
- HTML Reader 回退不得覆盖原始下载错误码与 `upstreamStatus`；Reader 尝试记录只补充到 `details`。
- 搜索侧抓取链顺序必须保持为搜索 auto 顺序的子序列；调整搜索优先级时必须同步调整 `URL_FETCH_PROVIDER_ORDER`。
- DeepSearch 复用文档/Reader 回退链前必须校验初始 URL 是公开地址，安全校验失败不发送给第三方 provider。
- 堆栈只进日志，不进入响应。
- 诊断字段只补充解释，不改变错误码。

## 修改检查清单

- 是否新增 errorCode？是否同步 `test_web_fetcher.py` 和 `test_web_fetch_api.py`？
- 是否改变 HTTP status 与 body `code` 的一致性？
- 是否保留 `stage` / `upstreamStatus` / `details`？
- 是否让中间件兜底泄露实现细节？
- 是否同步 Java 侧结构化结果消费逻辑？

## 相关文档

- `docs/reference/webfetch-cache-and-circuit-breaker.md`
- `docs/reference/cute-tool-runtime-contracts.md`
- `docs/reference/api-reference.md`
