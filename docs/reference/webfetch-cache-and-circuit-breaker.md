---
title: WebFetch 缓存与熔断
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-02
verified_commit: 86e17304
scope: java page cache + origin circuit breaker + PDF/Office/CSV document fallback chain + HTML reader fallback + structured failures
source_zread:
supersedes:
superseded_by:
---

# WebFetch 缓存与熔断

## 它解决什么问题

本文说明 Java 侧 WebFetch 的进程级页面缓存、按 origin 熔断、PDF/Office/CSV 文档回退链、HTML Reader 回退链和结构化失败语义；Python `web_fetcher.py` 的体积/重定向边界见 `cute-tool-runtime-contracts.md`，稳定错误码全集见 `docs/reference/webfetch-error-taxonomy.md`。

## 适用范围

- WebFetch URL 归一化与 fragment 去噪。
- 500 条 / 10 分钟页面缓存。
- 按协议、主机和端口组成的 origin 隔离的熔断。
- 按 URL 后缀、路径段和查询参数路由 PDF/Office/CSV。
- HTML 正文提取为空时的 Firecrawl/Jina Reader 回退。
- 403、提取失败、代理失败的差异化语义。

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
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchPageCacheTest.java`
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

### 文档路由

`WebFetcher.fetch()` 在下载前只做 URL 提示判断，不发 HEAD、不读文件头：

| URL 提示 | 抓取优先级 |
|---|---|
| PDF | Exa Contents → Tavily Extract → Diffbot Extract → Firecrawl Scrape → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| DOC/DOCX/DOCM、XLS/XLSX/XLSM、PPT/PPTX/PPTM、CSV/TSV | Firecrawl Scrape → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| HTML 下载成功但正文提取为空 | Firecrawl Scrape → Jina Reader（有 Key）→ Jina Reader（无 Key） |
| 其他 | 现有 HTML/Markdown/纯文本/JSON 下载 |

路由只使用路径段和少量查询参数（`format`、`type`、`file`、`filename`、`download`、`response-content-disposition`），不使用整条 URL 的 `contains("pdf")`，也不匹配域名。

每个 provider 都接收同一个总超时预算，单次尝试最多 30 秒；任一 provider 抛错、未配置或返回空正文时继续下一个。全部失败时错误 `details` 包含 `providersTried` 和 `attempts`，每个 attempt 保留 `provider`、`errorCode`、`statusCode`、`upstreamStatus`、`message` 和 provider 自己的 `details`。

Jina Reader 的“有 Key”和“无 Key”是两个独立尝试：有 Key 阶段要求 `JINA_API_KEY`，未配置或失败后再尝试无 Key Reader。PDF 的 Tavily/Diffbot/Firecrawl 阶段未配置对应 Key 时记为 `DOCUMENT_PROVIDER_NOT_CONFIGURED` 并继续下一个。

PDF/Office/CSV 成功结果和其他网页一样写入 Java 页面缓存；缓存 key 仍是规范化 URL，`contentSource` 记录实际 provider，`metadata.provider` 记录 provider 系列（`exa`/`tavily`/`diffbot`/`firecrawl`/`jina`），`metadata.documentProvider` 记录文档链上的具体尝试名（如 `jina-key`）。HTML Reader 回退成功时记录 `readerFallback=true` 和 `readerProvider`。缓存命中不调用 Python，也不调用任何文档 reader。

## 默认值与不变量

- 500 条缓存、10 分钟过期。
- 失败不缓存。
- 非网络失败不触发熔断。
- 文档 provider 和 HTML Reader 回退失败不写目标 Origin 的熔断状态。
- 403、内容提取失败、代理失败有不同用户可见语义。
- 200 但只返回 JS 空壳、登录页、Cookie 墙或导航内容时不做自动判定；由 WebFetch 工具描述引导模型用 Bash 沙箱浏览器复核。
- 熔断状态不能跨 origin 串扰。
- 进程重启后缓存和熔断状态重置。
- 本版不校验文档 provider 返回内容是否为登录页，也不做文件头探测。

## 修改检查清单

- 是否改变缓存容量或 TTL？
- 是否改变 origin key？
- 是否让非网络失败触发熔断？
- 是否保持结构化失败结果稳定？
- 是否同步 Python 侧体积/重定向限制说明？
- 是否改变 PDF/Office 路由规则或 provider 错误语义？
