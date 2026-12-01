---
title: cute-tool WebFetch 结构化错误边界
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
verified_commit: 86e17304
scope: cute-tool WebFetch + FastAPI error response + middleware fallback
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
| 类型检查 | `CONTENT_TYPE_UNSUPPORTED` | 非 HTML / Markdown / 纯文本 |
| 内容为空 | `CONTENT_EMPTY` | 页面内容为空 |
| 重定向 | `UPSTREAM_REDIRECT_LIMIT` | 上游重定向超过限制 |
| 重定向 | `UPSTREAM_REDIRECT_INVALID` | 重定向目标不合法 |
| 体积 | `RESPONSE_TOO_LARGE` | 响应体超过工具限制 |

`CONTENT_TYPE_UNSUPPORTED` 的 `details` 现在包含 `contentType`、`detectedType`、`finalUrl`。`detectedType` 只根据 `Content-Type` 映射为 `pdf/docx/xlsx/pptx/doc/xls/ppt/unknown`，不读文件头，也不触发二次请求。

`CONTENT_EXTRACTION_FAILED` 的 `details` 可包含 `pageStatusCode`、`contentType`、`responseBytes`、`extractor`、`extractorChars`、`markdownAlternate`。这些字段用于诊断，不是面向最终用户的文案。

## 文档读取 provider 错误码

PDF 走 Exa Contents、DOCX/XLSX/PPTX 走 Jina Reader 时使用以下稳定错误码：

| errorCode | HTTP | 说明 |
|---|---:|---|
| `DOCUMENT_PROVIDER_NOT_CONFIGURED` | 503 | provider key 或地址未配置 |
| `DOCUMENT_PROVIDER_FAILED` | 502 | provider 网络失败、非 2xx、响应无法解析或正文为空 |

`details` 至少包含：

```json
{
  "detectedType": "pdf",
  "provider": "exa"
}
```

Java 侧把这两个错误统一映射为 `document_provider_failed`，`retryable=false`，并给出一句“用 Bash 下载到 workspace，再用对应 reader 阅读”的提示。provider 失败不写目标 Origin 的熔断状态。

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
