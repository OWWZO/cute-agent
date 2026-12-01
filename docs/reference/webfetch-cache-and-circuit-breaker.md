---
title: WebFetch 缓存与熔断
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
verified_commit: 86e17304
scope: java page cache + origin circuit breaker + document routing + structured failures
source_zread:
supersedes:
superseded_by:
---

# WebFetch 缓存与熔断

## 它解决什么问题

本文说明 Java 侧 WebFetch 的进程级页面缓存、按 origin 熔断、PDF/Office 文档路由和结构化失败语义；Python `web_fetcher.py` 的体积/重定向边界见 `cute-tool-runtime-contracts.md`，稳定错误码全集见 `docs/reference/webfetch-error-taxonomy.md`。

## 适用范围

- WebFetch URL 归一化与 fragment 去噪。
- 500 条 / 10 分钟页面缓存。
- 按协议、主机和端口组成的 origin 隔离的熔断。
- 按 URL 后缀、路径段和查询参数路由 PDF/Office。
- 403、提取失败、代理失败的差异化语义。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-30（当前工作区）
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchPageCache.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/access/ToolAccessPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java`
  - `cute-tool/cute_tool/tool/web_fetcher.py`
  - `cute-tool/cute_tool/tool/document_fetch/`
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

| URL 提示 | 路由 |
|---|---|
| path 以 `.pdf` 结尾，或路径段等于 `pdf`/`pdfs`，或查询参数明确指向 PDF | Exa Contents |
| path 以 Office 文档后缀结尾，或查询参数明确指向对应格式 | Jina Reader |
| 其他 | 现有 HTML/Markdown/纯文本下载 |

路由只使用路径段和少量查询参数（`format`、`type`、`file`、`filename`、`download`、`response-content-disposition`），不使用整条 URL 的 `contains("pdf")`，也不匹配域名。

PDF/Office 成功结果和其他网页一样写入 Java 页面缓存；缓存 key 仍是规范化 URL，`contentSource` 和 `metadata.provider` 记录 `exa`/`jina`。缓存命中不调用 Python，也不调用 Exa/Jina。

## 默认值与不变量

- 500 条缓存、10 分钟过期。
- 失败不缓存。
- 非网络失败不触发熔断。
- Exa/Jina 失败不写目标 Origin 的熔断状态。
- 403、内容提取失败、代理失败有不同用户可见语义。
- 熔断状态不能跨 origin 串扰。
- 进程重启后缓存和熔断状态重置。
- 本版不校验 Exa/Jina 返回内容是否为登录页，也不做文件头探测。

## 修改检查清单

- 是否改变缓存容量或 TTL？
- 是否改变 origin key？
- 是否让非网络失败触发熔断？
- 是否保持结构化失败结果稳定？
- 是否同步 Python 侧体积/重定向限制说明？
- 是否改变 PDF/Office 路由规则或 provider 错误语义？
