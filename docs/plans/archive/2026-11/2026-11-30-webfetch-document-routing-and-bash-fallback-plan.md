# WebFetch 文档路由与 Bash 兜底修复计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-11-30
范围：`D:\Java Code\ai-agent\Cute-agent`
状态：已实施（2026-11-30）
关联问题：WebFetch 遇到 PDF、DOCX、XLSX、PPTX 等二进制文档时只能返回 415，Agent 不知道下一步该换什么工具。

> 2026-12-02 更新：本文描述的是第一版“PDF→Exa、Office→Jina”单 provider 路由。
> 当前实现已扩展为 PDF/Office/CSV 多 provider 优先级回退链；
> 现行契约以 `docs/reference/webfetch-cache-and-circuit-breaker.md` 和
> `docs/reference/webfetch-error-taxonomy.md` 为准。

## 1. 背景与用户决策

当前 WebFetch 只接受 HTML、Markdown 和纯文本：

- `cute-tool/cute_tool/tool/web_fetcher.py` 的 `_is_supported_content_type()` 只允许 HTML、`text/plain`、`text/markdown`。
- PDF、DOCX、XLSX、PPTX 会返回 `415 CONTENT_TYPE_UNSUPPORTED`。
- Java 侧 `FetchFailureKind.contentTypeUnsupported()` 目前只提示“不是可提取的 HTML/Markdown/纯文本”，没有告诉 Agent 下一步怎么做。
- Exa 目前只接在 WebSearch 的 `/search`，没有接 `/contents`。
- Jina Reader 目前只接在搜索结果的正文清洗，没有接 WebFetch。

用户已确认的决策：

1. WebFetch 继续只负责 HTML、纯文本、Markdown，不把它升级成万能文件抓取器。
2. PDF 直链或明显 PDF 路径交给 WebFetch 内部的 Exa Contents。
3. DOCX/XLSX/PPTX 直链交给 WebFetch 内部的 Jina Reader。
4. 第一版只按 URL 后缀、路径段、少量查询参数做路由，不做文件头探测，不做 HEAD/Range 预检。
5. Exa/Jina 失败或未配置时，只给 Agent 一句“用 Bash 下载到 workspace，再用对应 reader 阅读”的提示。
6. 不检查 Exa 返回内容是不是登录页 HTML；如果 Exa 把登录页当正文返回，这是本版接受的盲区。
7. 不在错误提示里写完整 `curl` 命令、HTTP 状态检查、浏览器兜底等细节。
8. 不因为 415 自动改走 Exa/Jina；没有 URL 提示的二进制文档，直接返回 415 + Bash 提示。
9. 保留现有 Java 页面缓存、同 URL 并发去重和按 Origin 熔断。

## 2. 目标

### 2.1 业务目标

1. 普通 HTML/文本/Markdown 继续走本地 WebFetch，免费、快、不依赖第三方。
2. `.pdf`、路径段为 `pdf`/`pdfs`、查询参数明确指向 PDF 的 URL，走 Exa Contents。
3. `.docx/.xlsx/.pptx` URL 走 Jina Reader。
4. Exa/Jina 失败时，Agent 能收到明确、可执行的 Bash 下载提示。
5. 不改变现有 WebFetch 缓存、熔断和 prompt 抽取语义。
6. 不新增 Agent 需要理解的新工具；路由发生在 WebFetch 内部。

### 2.2 成功标准

- `https://arxiv.org/pdf/2401.12345` 走 Exa，不返回 415。
- `https://example.com/report.pdf` 走 Exa。
- `https://example.com/files/report.docx` 走 Jina。
- `https://example.com/files/budget.xlsx` 走 Jina。
- `https://example.com/files/deck.pptx` 走 Jina。
- 普通 HTML 页面仍然走本地 WebFetch，Python 不调用 Exa/Jina。
- `/pdf-editor`、`/blog/pdf-to-word`、`?q=pdf` 不会被误判为 PDF。
- 没有 PDF/Office 提示的 415 仍然返回结构化错误，并带一句 Bash 下载提示。
- Exa/Jina 未配置或失败时，不打开目标站点的 Origin 熔断。
- 缓存命中时不调用 Python，也不调用 Exa/Jina。
- 错误文案不再出现重复的 `WebFetch 失败：WebFetch 失败：`。

## 3. 非目标

本计划明确不做：

- 不做 HEAD、Range、首 4KB 探测。
- 不做 `Content-Type` 二次探测或文件头 magic bytes 判断。
- 不做 Exa 返回内容的 HTML/登录页识别。
- 不在错误提示里写完整 `curl` 命令、状态码检查、浏览器兜底。
- 不新增 `head`、`probe`、`detect` 之类的新工具。
- 不新增 PPTX 专用 reader；PPTX 只保证被抓到并返回正文，后续本地阅读能力另立计划。
- 不做扫描件 PDF 的 OCR。
- 不修改 WebSearch 的 Exa/Tavily 逻辑。
- 不恢复同一 URL 次数上限，不新增 WebFetch 全局预算。
- 不把 Exa/Jina 的失败计入目标 Origin 的网络熔断。

## 4. 路由设计

### 4.1 路由类型

新增一个轻量分类结果，只区分三类：

```text
HTML_OR_TEXT
PDF_HINT
OFFICE_HINT(subtype=docx|xlsx|pptx)
```

分类器只看 URL，不发请求。

### 4.2 PDF 判定规则

按以下优先级判断，命中任意一条即 `PDF_HINT`：

1. URL path 以 `.pdf` 结尾。
2. URL path 按 `/` 切分后，存在完整路径段等于 `pdf` 或 `pdfs`。
3. 查询参数满足以下任一条件：
   - `format=pdf`
   - `type=pdf`
   - `file` 的值以 `.pdf` 结尾
   - `filename` 的值以 `.pdf` 结尾
   - `download` 的值以 `.pdf` 结尾
   - `response-content-disposition` 的值包含 `filename=*.pdf`

明确不做：

- 不匹配整个 URL 的 `contains("pdf")`。
- 不匹配域名里的 `pdf`。
- 不匹配 `q`、`query`、`search` 等搜索参数。

这样：

```text
/pdf/2401.12345       -> PDF_HINT
/pdfs/2401.12345      -> PDF_HINT
/report.pdf           -> PDF_HINT
/pdf-editor           -> HTML_OR_TEXT
/blog/pdf-to-word     -> HTML_OR_TEXT
/pdf.js/viewer.html   -> HTML_OR_TEXT
?q=pdf                -> HTML_OR_TEXT
pdf.example.com/      -> HTML_OR_TEXT
```

### 4.3 Office 判定规则

按以下优先级判断：

1. path 以 `.docx`、`.xlsx`、`.pptx` 结尾。
2. 查询参数 `format` 或 `type` 等于 `docx`、`xlsx`、`pptx`。
3. 查询参数 `file`、`filename`、`download` 的值以对应后缀结尾。

第一版只覆盖 OOXML 三兄弟：

```text
.docx -> OFFICE_HINT(docx)
.xlsx -> OFFICE_HINT(xlsx)
.pptx -> OFFICE_HINT(pptx)
```

`.doc`、`.xls`、`.ppt` 老格式不进入第一版路由，继续走 415 + Bash 提示。

### 4.4 路由优先级

```text
PDF_HINT      -> Exa Contents
OFFICE_HINT   -> Jina Reader
其他          -> 本地 WebFetch
```

路由发生在 Python `WebFetcher` 内部，对 Agent 来说仍然只是一次 WebFetch 调用。

### 4.5 没有命中的情况

URL 没有任何 PDF/Office 提示时：

1. 继续调用现有 Python 下载链路。
2. 如果实际返回 PDF/Office，Python 仍返回 `415 CONTENT_TYPE_UNSUPPORTED`。
3. 415 的 details 增加 `contentType`、`detectedType`、`finalUrl`。
4. Java 侧不自动改走 Exa/Jina，只把错误提示改成 Bash 下载。

这是用户明确选择的行为：没有 URL 提示就报错，让 Agent 换 Bash，不在 WebFetch 里继续加检测。

## 5. 总体链路

```text
WebFetch(url, prompt)
  ↓
Java 页面缓存命中？
  ├─ 是 -> 直接走 prompt 抽取
  └─ 否 -> 调用 Python WebFetch
             ↓
           URL 分类器
             ├─ PDF_HINT    -> Exa Contents
             ├─ OFFICE_HINT -> Jina Reader
             └─ 其他        -> 现有 HTML/文本抓取
             ↓
           成功：返回统一 FetchedPage
           失败：返回结构化错误 + Bash 提示
  ↓
Java 写入页面缓存 -> prompt 抽取
```

关键原则：

1. Agent 不需要知道 Exa/Jina 的存在。
2. Exa/Jina 只是 WebFetch 内部的文档读取实现。
3. 失败时 Agent 只需要知道“用 Bash 下载，再用哪个 reader 阅读”。

## 6. 代码改动清单

### 6.1 Python cute-tool

新增：

```text
cute-tool/cute_tool/tool/document_fetch/models.py
cute-tool/cute_tool/tool/document_fetch/url_router.py
cute-tool/cute_tool/tool/document_fetch/exa_contents.py
cute-tool/cute_tool/tool/document_fetch/jina_reader.py
cute-tool/cute_tool/tool/document_fetch/__init__.py
```

修改：

```text
cute-tool/cute_tool/tool/web_fetcher.py
cute-tool/cute_tool/api/tool.py
```

#### `url_router.py`

职责：

- 解析 URL。
- 只做 PDF/Office 提示判断。
- 不访问网络。
- 不读文件头。

建议接口：

```python
class DocumentRoute(Enum):
    HTML_OR_TEXT = "html_or_text"
    PDF = "pdf"
    DOCX = "docx"
    XLSX = "xlsx"
    PPTX = "pptx"


def classify_document_url(url: str) -> DocumentRoute:
    ...
```

#### `exa_contents.py`

职责：

- 调用 `POST https://api.exa.ai/contents`。
- 使用环境变量 `EXA_API_KEY`。
- 使用环境变量 `EXA_CONTENTS_URL` 覆盖默认地址。
- 请求体只取正文：

```json
{
  "urls": ["https://example.com/report.pdf"],
  "text": {"maxCharacters": 100000}
}
```

- 读取 `results[0].text`。
- 返回统一的 `ExtractedContent`：
  - `content`
  - `content_format="text"`
  - `content_source="exa"`
  - `metadata.provider="exa"`
- 不调用 `summary`、`highlights`、`subpages`。
- 超时沿用 WebFetch 的 30 秒。

#### `jina_reader.py`

职责：

- 复用现有 `search_engine.py` 中 Jina Reader 的请求形状。
- 调用 `POST https://r.jina.ai/`。
- 请求体：

```json
{"url": "https://example.com/files/report.docx"}
```

- 请求头：
  - `X-Return-Format: text`
  - 可选 `Authorization: Bearer <JINA_API_KEY>`
- 读取返回文本。
- 返回统一的 `ExtractedContent`：
  - `content`
  - `content_format="markdown"`
  - `content_source="jina"`
  - `metadata.provider="jina"`
- 超时沿用 WebFetch 的 30 秒。

#### `web_fetcher.py`

修改 `fetch()`：

1. 先调用 `classify_document_url(request.url)`。
2. `PDF` 走 `ExaContentsFetcher`。
3. `DOCX/XLSX/PPTX` 走 `JinaReaderFetcher`。
4. `HTML_OR_TEXT` 走现有 `_download_page()`。
5. 统一组装 `WebFetchResult`。
6. 失败时抛 `WebFetchError`，details 至少包含：

```json
{
  "detectedType": "pdf",
  "provider": "exa",
  "contentType": "application/pdf"
}
```

新增错误码：

```text
DOCUMENT_PROVIDER_NOT_CONFIGURED
DOCUMENT_PROVIDER_FAILED
```

说明：

- Exa/Jina 返回空正文，归为 `DOCUMENT_PROVIDER_FAILED`。
- Exa/Jina 网络异常，归为 `DOCUMENT_PROVIDER_FAILED`。
- 不把 Exa/Jina 的失败包装成目标站点 502。
- 不校验返回内容是不是 HTML；这是本版接受的盲区。

#### `api/tool.py`

保持现有 `details` 透传；确认新增错误码和 details 能到达 Java。

### 6.2 Java domain

修改：

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java
```

只做错误映射和提示，不做 URL 分类：

1. `classifyFailure()` 识别：
   - `DOCUMENT_PROVIDER_NOT_CONFIGURED`
   - `DOCUMENT_PROVIDER_FAILED`
2. 新增 `FetchFailureKind.documentFallback(String detectedType)`：
   - `retryable=false`
   - `networkInfrastructure=false`
   - `failureClass="document_provider_failed"`
   - `hint` 按类型给一句 Bash 提示
3. `recordAccessFailure()` 遇到 `document_provider_*` 直接返回，不写目标 Origin 的熔断状态。
4. 415 的 hint 改为通用 Bash 提示。
5. 保留现有缓存、Origin 熔断、prompt 抽取逻辑。
6. 不新增 Java 侧 Exa/Jina HTTP 客户端。

提示文案：

```text
PDF：PDF 抓取失败：建议用 Bash 下载到 workspace，再用 pdf_reader 阅读。
DOCX：DOCX 抓取失败：建议用 Bash 下载到 workspace，再用 word_reader 阅读。
XLSX：XLSX 抓取失败：建议用 Bash 下载到 workspace，再用 excel_reader 阅读。
PPTX：PPTX 抓取失败：建议用 Bash 下载到 workspace，再用现有文档解析工具阅读。
未知：该地址不是 HTML/文本：建议用 Bash 下载到 workspace 后阅读。
```

不写：

- `curl -fSL`
- HTTP 状态检查
- 浏览器兜底
- 重试次数

是否重试由 `retryable=false` 表达，不写进提示。

### 6.3 缓存与熔断

缓存：

- 继续使用 Java `WebFetchPageCache`。
- 缓存层位于 `WebFetchTool.loadPage()`，在 Python/Exa/Jina 之上，因此三条链路天然共用同一层缓存。
- key 仍为规范化 URL。
- 因为路由由 URL 决定，同一 URL 的 provider 是稳定的。
- Exa/Jina 成功结果必须返回 `statusCode=200` 和非空 `content`，才能进入现有缓存准入。
- `FetchedPage.contentSource` 和 `metadata.provider` 记录 `exa`/`jina`/`python`。
- 失败结果不写入缓存。
- 缓存命中不调用 Python，也不调用 Exa/Jina。

熔断：

- Exa/Jina 失败不调用 `recordWebFetchFailure()`，不写目标 Origin 的熔断状态。
- 不打开、也不重置目标 Origin 的熔断。
- 目标站点本身的 DNS/代理/TLS/连接失败，仍按现有规则处理。

### 6.4 配置

Python 侧复用现有环境变量：

```text
EXA_API_KEY
EXA_CONTENTS_URL      # 可选，默认 https://api.exa.ai/contents
JINA_API_KEY          # 可选，免费额度可不配
JINA_READER_URL       # 可选，默认 https://r.jina.ai/
```

不新增 Java 配置项，不把 Exa/Jina 的 key 写进 WebFetchTool。

## 7. 错误契约

### 7.1 Exa/Jina 未配置

```json
{
  "code": 503,
  "message": "文档读取服务未配置",
  "errorCode": "DOCUMENT_PROVIDER_NOT_CONFIGURED",
  "stage": "provider",
  "details": {
    "detectedType": "pdf",
    "provider": "exa"
  }
}
```

### 7.2 Exa/Jina 失败

```json
{
  "code": 502,
  "message": "文档读取失败",
  "errorCode": "DOCUMENT_PROVIDER_FAILED",
  "stage": "provider",
  "details": {
    "detectedType": "docx",
    "provider": "jina"
  }
}
```

### 7.3 没有 URL 提示的 415

```json
{
  "code": 415,
  "message": "web_fetch 仅支持 HTML、Markdown 或纯文本内容",
  "errorCode": "CONTENT_TYPE_UNSUPPORTED",
  "stage": "download",
  "details": {
    "contentType": "application/pdf",
    "detectedType": "pdf",
    "finalUrl": "https://example.com/download?id=123"
  }
}
```

Java 把上述错误统一映射为一句 Bash 提示，不自动改走 Exa/Jina。

## 8. 测试计划

### 8.1 URL 分类器测试

新增：

```text
cute-tool/tests/test_document_url_router.py
cute-tool/tests/test_document_providers.py
```

用例：

1. `/report.pdf` -> PDF。
2. `/pdf/2401.12345` -> PDF。
3. `/pdfs/2401.12345` -> PDF。
4. `?format=pdf` -> PDF。
5. `?file=report.pdf` -> PDF。
6. `/pdf-editor` -> HTML_OR_TEXT。
7. `/blog/pdf-to-word` -> HTML_OR_TEXT。
8. `/pdf.js/viewer.html` -> HTML_OR_TEXT。
9. `?q=pdf` -> HTML_OR_TEXT。
10. `pdf.example.com` -> HTML_OR_TEXT。
11. `/report.docx` -> DOCX。
12. `/budget.xlsx` -> XLSX。
13. `/deck.pptx` -> PPTX。
14. 大小写混写仍然正确。
15. 无后缀 URL -> HTML_OR_TEXT。

### 8.2 Python 路由测试

修改：

```text
cute-tool/tests/test_web_fetcher.py
cute-tool/tests/test_web_fetch_api.py
```

用例：

1. PDF hint 调用 Exa，不调用本地 `_download_page()`。
2. Office hint 调用 Jina，不调用本地 `_download_page()`。
3. HTML 页面不调用 Exa/Jina。
4. Exa 返回空正文 -> `DOCUMENT_PROVIDER_FAILED`。
5. Exa 抛网络异常 -> `DOCUMENT_PROVIDER_FAILED`。
6. Jina 返回空正文 -> `DOCUMENT_PROVIDER_FAILED`。
7. 未配置 key -> `DOCUMENT_PROVIDER_NOT_CONFIGURED`。
8. API 响应透传 `details.detectedType` 和 `details.provider`。
9. 415 响应包含 `contentType` 和 `finalUrl`。
10. 错误消息不出现重复的 `WebFetch 失败：`。

### 8.3 Java 测试

修改：

```text
Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java
Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java
```

用例：

1. `DOCUMENT_PROVIDER_FAILED` 映射为 `document_provider_failed`。
2. `retryable=false`。
3. `networkInfrastructure=false`，不增加 Origin 失败计数。
4. PDF 提示包含 `pdf_reader`。
5. DOCX 提示包含 `word_reader`。
6. XLSX 提示包含 `excel_reader`。
7. 415 提示包含 Bash，不包含 Exa/Jina。
8. 缓存命中时不调用 Python。
9. 失败结果不进入缓存。
10. `DOCUMENT_PROVIDER_FAILED` 不改变已有 Origin 熔断状态。
11. PDF 经 Exa 成功后，第二次请求命中 Java 缓存，不再调用 Exa。
12. DOCX/XLSX/PPTX 经 Jina 成功后，第二次请求命中 Java 缓存，不再调用 Jina。
13. 缓存命中后 `contentSource` 仍为 `exa`/`jina`，`metadata.provider` 不丢失。

## 9. 文档同步

实施代码后必须同步：

```text
docs/reference/webfetch-cache-and-circuit-breaker.md
docs/reference/webfetch-error-taxonomy.md
docs/reference/cute-tool-runtime-contracts.md
docs/product/feature-matrix.md
```

至少补充：

- WebFetch 支持 HTML/文本/Markdown。
- PDF 走 Exa，Office 走 Jina。
- URL 后缀/路径段/查询参数的路由规则。
- 没有 URL 提示时的 415 + Bash 提示。
- Exa/Jina 失败不计入目标 Origin 熔断。
- 本版不校验登录页、不做 OCR、不做文件头探测。

## 10. 实施顺序

1. 新增 `url_router.py` 和纯单元测试。
2. 新增 `exa_contents.py` 和 `jina_reader.py`。
3. 接入 `WebFetcher.fetch()`，保留 HTML/文本原逻辑。
4. 增加错误码和 details 透传。
5. Java 侧增加错误映射和一句 Bash 提示。
6. 补 Python API 测试和 Java 结构化结果测试。
7. 更新上述文档。
8. 跑定向测试和编译。

## 11. 验证命令

```powershell
cd cute-tool
uv run python -m pytest tests/test_document_url_router.py tests/test_web_fetcher.py tests/test_web_fetch_api.py -q
```

```powershell
mvn -q -pl Cute-agent-domain -am -DskipTests compile
```

```powershell
mvn -q -pl Cute-agent-domain -am `
  '-DskipTests=false' `
  '-Dsurefire.failIfNoSpecifiedTests=false' `
  '-Dtest=ToolAccessPolicyTest,WebFetchPageCacheTest,WebFetchStructuredResultTest' test
```

```powershell
git diff --check
```

## 12. 风险与已接受项

### 12.1 已接受

- URL 后缀/路径段会漏掉没有提示的 PDF；这类 URL 返回 415 + Bash 提示。
- URL 后缀/路径段会偶发误判；用路径段和查询参数白名单降低概率。
- Exa 可能把登录页、反爬页当正文返回；本版不检测，按用户要求接受。
- Exa/Jina 都可能受免费额度、限流和第三方可用性影响。
- PPTX 只保证抓到正文，不保证本地有一键 `pptx_reader`；后续另立计划。

### 12.2 不接受

- 不把 415 静默改成成功。
- 不把 Exa/Jina 失败算成目标网站网络失败。
- 不缓存失败结果。
- 不在日志里输出完整网页正文、Cookie、Authorization 或代理凭据。

## 13. 验收清单

- [x] `.pdf` URL 走 Exa。
- [x] `/pdf/`、`/pdfs/` 路径走 Exa。
- [x] `.docx/.xlsx/.pptx` URL 走 Jina。
- [x] HTML/文本/Markdown 不调用 Exa/Jina。
- [x] `/pdf-editor`、`?q=pdf` 不被误判。
- [x] 没有 URL 提示的 PDF 返回 415 + Bash 提示。
- [x] Exa/Jina 失败返回 `DOCUMENT_PROVIDER_FAILED` + Bash 提示。
- [x] Exa/Jina 未配置返回 `DOCUMENT_PROVIDER_NOT_CONFIGURED` + Bash 提示。
- [x] Exa/Jina 失败不增加目标 Origin 熔断计数。
- [x] 缓存命中不调用 Python/Exa/Jina。
- [x] 错误文案没有重复前缀。
- [x] 相关文档已同步。

## 14. 实施结果

2026-11-30 已完成：

- Python 定向测试：`37 passed, 32 subtests passed`。
- `Cute-agent-domain` 编译通过。
- `Cute-agent-domain` 的 `ToolAccessPolicyTest`、`WebFetchPageCacheTest`、`WebFetchStructuredResultTest` 通过。
- `Cute-agent-app -am -DskipTests compile` 通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。
- 已知告警：active plan frontmatter warning 和既有 diagram revision 告警，不是本次改动引入。
