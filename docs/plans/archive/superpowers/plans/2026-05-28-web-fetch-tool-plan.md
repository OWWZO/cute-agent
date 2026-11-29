# Web Fetch Tool Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a single-URL `web_fetch` capability end-to-end: `reactor-tool` exposes `/v1/tool/web_fetch` backed by `trafilatura`, and the Java agent runtime adds a thin `WebFetchTool` that sends one HTTP request, receives the result, always persists the parsed content as a workspace file artifact, registers that file, and provides a concise observation to the main agent.

**Architecture:** Split the work into two layers. Python `reactor-tool` owns all page downloading, `trafilatura` extraction, fallback parsing, truncation, and file artifact generation, and every successful fetch must upload the parsed result file into the same workspace-oriented artifact flow used by `deep_search`. Java does not duplicate fetch logic and does not introduce a new execution kernel or client abstraction; instead, `WebFetchTool` follows the same “tool class directly calls remote service” direction as `DeepSearchTool`, but uses synchronous `RemoteHttpPort` because `web_fetch` is a one-shot request/response tool rather than a stream. This change is standalone: the existing `deep_search` implementation and behavior stay untouched in this plan.

**Tech Stack:** Python 3.11, FastAPI, `aiohttp`, `trafilatura`, `beautifulsoup4`, Java 17, Spring Boot 3.4.3, existing `RemoteHttpPort`, existing tool artifact registry, `unittest`, JUnit 4

---

## File Map

### Python (`reactor-tool`)

- Modify: `reactor-tool/pyproject.toml`
  责任：引入 `trafilatura` 依赖，保持现有 Python 工具栈不变。
- Modify: `reactor-tool/reactor_tool/model/protocal.py`
  责任：新增 `WebFetchRequest` 请求模型，校验 URL、输出格式、超时和内联长度阈值。
- Modify: `reactor-tool/reactor_tool/api/tool.py`
  责任：新增 `/web_fetch` 路由，调用 `WebFetcher`，返回与现有 tool 统一的 `code/data/fileInfo/requestId` 结构。
- Create: `reactor-tool/reactor_tool/tool/search_component/web_fetcher.py`
  责任：封装下载、提取、fallback、metadata 归一化、截断、文件产物输出。
- Modify: `reactor-tool/reactor_tool/tool/search_component/__init__.py`
  责任：暴露 `WebFetcher`。
- Modify: `reactor-tool/README.md`
  责任：补充 `web_fetch` 的能力说明、请求参数和返回值说明。
- Create: `reactor-tool/tests/test_web_fetcher.py`
  责任：覆盖 URL 校验、`trafilatura` 提取成功、提取失败 fallback、超长正文截断、自动保存文件、metadata 归一化。
- Create: `reactor-tool/tests/test_web_fetch_api.py`
  责任：覆盖 FastAPI `/v1/tool/web_fetch` 路由协议和文件产物透传。

### Java (`Reactor-agent-domain` / `Reactor-agent-app`)

- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java`
  责任：实现 `BaseTool`，直接调用 `reactor-tool /v1/tool/web_fetch`，注册返回文件，拼接 observation。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
  责任：按配置把 `web_fetch` 装配进默认工具集合。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java`
  责任：补充 `web_fetch` 的描述、参数 schema 覆盖配置、远端 URL 与 observation 截断长度配置。
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchToolTest.java`
  责任：覆盖 `WebFetchTool` 的远端调用、参数透传、文件注册和 observation 生成。
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`
  责任：覆盖默认工具装配时包含 `web_fetch`。

## Constraints

- 本次只支持单个 URL，不支持批量抓取，也不在服务端做多 URL 聚合。
- 本计划不修改 `deep_search` 的执行逻辑、SSE 协议、文件落盘逻辑或主智能体调用路径；`web_fetch` 独立新增。
- Java 端不引入 `IWebFetchExecutionKernel`、`WebFetchClient` 等额外抽象。
- Java 端 `WebFetchTool` 只做“发请求、收结果、存文件、产 observation”，不复制 Python 的网页抓取逻辑。
- 本次不新增 Java 侧专用 tool-output 表、reader/writer、projector 或 replay 卡片能力。
- `web_fetch` 面向主智能体正文消费，默认输出 `markdown`，不返回原始 HTML。
- Python 端每次成功抓取后都必须把解析正文落成文件产物，行为与 `deep_search` 最终结果文件一致，不提供关闭开关。
- 动态渲染站点不做首期承诺；如果页面必须依赖浏览器执行 JS，本次只返回明确失败或提取为空后的 fallback 结果。
- 非 HTML 文档（如 PDF、图片、zip、二进制下载）不纳入首期支持范围，必须返回可诊断错误而不是静默失败。
- 必须保留 `BeautifulSoup.get_text()` fallback，避免 `trafilatura` 单点失败导致工具完全不可用。

## Verification Commands

### Python

- `cd reactor-tool && uv run python -m unittest tests.test_web_fetcher -v`
- `cd reactor-tool && uv run python -m unittest tests.test_web_fetch_api -v`
- `cd reactor-tool && uv run python -m unittest tests.test_web_fetcher tests.test_web_fetch_api -v`

### Java

- `mvn test -pl Reactor-agent-app -Dtest=WebFetchToolTest -DskipTests=false`
- `mvn test -pl Reactor-agent-app -Dtest=AgentToolCollectionFactoryTest -DskipTests=false`
- `mvn test -pl Reactor-agent-app -Dtest=WebFetchToolTest,AgentToolCollectionFactoryTest -DskipTests=false`

## Response Contract

`reactor-tool /v1/tool/web_fetch` 返回结构统一为：

```json
{
  "code": 200,
  "data": {
    "success": true,
    "url": "https://example.com/article",
    "finalUrl": "https://example.com/article",
    "title": "Example Article",
    "content": "# Heading\n\nArticle body",
    "contentFormat": "markdown",
    "truncated": false,
    "wordCount": 321,
    "metadata": {
      "siteName": "Example",
      "author": "Alice",
      "publishedDate": "2026-05-28",
      "language": "en",
      "statusCode": 200
    },
    "error": ""
  },
  "fileInfo": [
    {
      "fileName": "Example Article_web_fetch.md",
      "domainUrl": "https://file.example.com/preview/Example Article_web_fetch.md"
    }
  ],
  "requestId": "req-1"
}
```

Java `WebFetchTool` 对主智能体的返回策略：

- 不回传整篇正文
- 只返回简洁 observation：标题、最终 URL、关键信息、截断正文摘要、以及“完整内容已保存为文件产物”的提示
- 若远端调用失败，则返回可解释失败文本，避免主智能体拿到空 observation

## Task 1: Lock Python Request/Response and Fetcher Regression Tests First

**Files:**
- Create: `reactor-tool/tests/test_web_fetcher.py`
- Create: `reactor-tool/tests/test_web_fetch_api.py`

- [ ] **Step 1: Write the failing `WebFetcher` regression test**

```python
import unittest
from unittest.mock import AsyncMock, patch

from reactor_tool.tool.search_component.web_fetcher import WebFetcher


class WebFetcherTest(unittest.IsolatedAsyncioTestCase):

    @patch.object(WebFetcher, "_download_page", new_callable=AsyncMock)
    @patch.object(WebFetcher, "_extract_with_trafilatura")
    async def test_should_return_markdown_content_and_metadata_when_extraction_succeeds(
        self,
        mock_extract,
        mock_download,
    ):
        mock_download.return_value = {
            "url": "https://example.com/a",
            "final_url": "https://example.com/a",
            "status_code": 200,
            "content_type": "text/html",
            "html": "<html><body><h1>Hello</h1></body></html>",
        }
        mock_extract.return_value = {
            "title": "Hello",
            "content": "# Hello",
            "metadata": {
                "siteName": "Example",
                "author": "Alice",
                "publishedDate": "2026-05-28",
                "language": "en",
            },
        }

        result = await WebFetcher().fetch(
            url="https://example.com/a",
            request_id="req-1",
            output_format="markdown",
            max_inline_chars=5000,
        )

        self.assertTrue(result["success"])
        self.assertEqual("Hello", result["title"])
        self.assertEqual("# Hello", result["content"])
        self.assertEqual("markdown", result["contentFormat"])
        self.assertEqual(200, result["metadata"]["statusCode"])
        self.assertEqual(1, len(result["fileInfo"]))
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd reactor-tool && uv run python -m unittest tests.test_web_fetcher -v`

Expected: FAIL with `ModuleNotFoundError` or `ImportError` because `web_fetcher.py` and `WebFetcher` do not exist yet

- [ ] **Step 3: Write the failing API route regression test**

```python
import unittest
from unittest.mock import AsyncMock, patch

from fastapi.testclient import TestClient

from server import app


class WebFetchApiTest(unittest.TestCase):

    @patch("reactor_tool.api.tool.WebFetcher")
    def test_should_return_tool_response_shape(self, mock_fetcher_cls):
        mock_fetcher = mock_fetcher_cls.return_value
        mock_fetcher.fetch = AsyncMock(return_value={
            "success": True,
            "url": "https://example.com/a",
            "finalUrl": "https://example.com/a",
            "title": "Hello",
            "content": "# Hello",
            "contentFormat": "markdown",
            "truncated": False,
            "wordCount": 1,
            "metadata": {"statusCode": 200},
            "fileInfo": [],
            "error": "",
        })

        client = TestClient(app)
        response = client.post("/v1/tool/web_fetch", json={
            "requestId": "req-1",
            "url": "https://example.com/a",
            "outputFormat": "markdown",
            "maxInlineChars": 5000,
            "timeoutSeconds": 15
        })

        self.assertEqual(200, response.status_code)
        payload = response.json()
        self.assertEqual(200, payload["code"])
        self.assertEqual("req-1", payload["requestId"])
        self.assertTrue(payload["data"]["success"])
```

- [ ] **Step 4: Run test to verify it fails**

Run: `cd reactor-tool && uv run python -m unittest tests.test_web_fetch_api -v`

Expected: FAIL because `/v1/tool/web_fetch` route does not exist

- [ ] **Step 5: Commit the failing Python tests**

```bash
git add reactor-tool/tests/test_web_fetcher.py reactor-tool/tests/test_web_fetch_api.py
git commit -m "test: lock python web fetch regression cases"
```

## Task 2: Implement Python `reactor-tool` Endpoint

**Files:**
- Modify: `reactor-tool/pyproject.toml`
- Modify: `reactor-tool/reactor_tool/model/protocal.py`
- Create: `reactor-tool/reactor_tool/tool/search_component/web_fetcher.py`
- Modify: `reactor-tool/reactor_tool/tool/search_component/__init__.py`
- Modify: `reactor-tool/reactor_tool/api/tool.py`
- Test: `reactor-tool/tests/test_web_fetcher.py`
- Test: `reactor-tool/tests/test_web_fetch_api.py`

- [ ] **Step 1: Add dependency and request protocol**

```toml
dependencies = [
    # ...
    "trafilatura>=1.12.2",
]
```

```python
class WebFetchRequest(BaseModel):
    request_id: str = Field(alias="requestId", description="Request ID")
    url: str = Field(description="待抓取网页地址")
    output_format: Literal["markdown", "text"] = Field(default="markdown", alias="outputFormat")
    max_inline_chars: int = Field(default=12000, alias="maxInlineChars", ge=500, le=50000)
    timeout_seconds: int = Field(default=15, alias="timeoutSeconds", ge=3, le=120)
```

- [ ] **Step 2: Run the focused Python tests**

Run: `cd reactor-tool && uv run python -m unittest tests.test_web_fetcher tests.test_web_fetch_api -v`

Expected: FAIL because the fetcher and route are still incomplete

- [ ] **Step 3: Implement `WebFetcher` with download, `trafilatura`, fallback, truncation, and file output**

```python
class WebFetcher:
    async def fetch(
        self,
        url: str,
        request_id: str,
        output_format: str = "markdown",
        max_inline_chars: int = 12000,
        timeout_seconds: int = 15,
    ) -> dict:
        ...
```

实现要求：

- `_download_page()` 记录 `final_url/status_code/content_type/html`
- `trafilatura.extract()` 默认输出 `markdown`
- `trafilatura` 为空时 fallback 到 `BeautifulSoup.get_text()`
- 每次成功抓取都调用 `upload_file()` 把完整解析结果落成文件
- 文件名按网页标题优先生成，标题为空时回退 URL slug，后缀与输出格式一致，例如 `OpenAI API Guide_web_fetch.md`
- 非 HTML 内容返回 `success=false`

- [ ] **Step 4: Expose `/v1/tool/web_fetch` route**

```python
@router.post("/web_fetch")
async def post_web_fetch(body: WebFetchRequest):
    fetcher = WebFetcher()
    result = await fetcher.fetch(
        url=body.url,
        request_id=body.request_id,
        output_format=body.output_format,
        max_inline_chars=body.max_inline_chars,
        timeout_seconds=body.timeout_seconds,
    )
    return {
        "code": 200,
        "data": {
            "success": result["success"],
            "url": result["url"],
            "finalUrl": result["finalUrl"],
            "title": result["title"],
            "content": result["content"],
            "contentFormat": result["contentFormat"],
            "truncated": result["truncated"],
            "wordCount": result["wordCount"],
            "metadata": result["metadata"],
            "error": result["error"],
        },
        "fileInfo": result.get("fileInfo", []),
        "requestId": body.request_id,
    }
```

- [ ] **Step 5: Run the Python regression suite and commit**

Run:
- `cd reactor-tool && uv run python -m unittest tests.test_web_fetcher -v`
- `cd reactor-tool && uv run python -m unittest tests.test_web_fetch_api -v`

Expected: PASS

```bash
git add reactor-tool/pyproject.toml reactor-tool/reactor_tool/model/protocal.py reactor-tool/reactor_tool/tool/search_component/web_fetcher.py reactor-tool/reactor_tool/tool/search_component/__init__.py reactor-tool/reactor_tool/api/tool.py reactor-tool/tests/test_web_fetcher.py reactor-tool/tests/test_web_fetch_api.py
git commit -m "feat: add reactor-tool web fetch endpoint"
```

## Task 3: Lock Java `WebFetchTool` Behavior with Tests First

**Files:**
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchToolTest.java`
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`

- [ ] **Step 1: Write the failing `WebFetchTool` execution test**

```java
@Test
public void shouldCallRemoteWebFetchAndRegisterReturnedFile() throws Exception {
    RecordingWebFetchHandler handler = new RecordingWebFetchHandler();
    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext("/v1/tool/web_fetch", handler);
    server.start();

    try {
        ReactorConfig reactorConfig = buildConfig("http://127.0.0.1:" + server.getAddress().getPort());
        AgentContext context = buildContext(reactorConfig);
        WebFetchTool tool = new WebFetchTool();
        tool.setAgentContext(context);

        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-web-fetch-001")
                .toolName("web_fetch")
                .build();

        ToolResultPayload payload;
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            payload = (ToolResultPayload) tool.execute(JSONObject.parseObject("""
                    {"url":"https://example.com/a"}
                    """));
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        Assert.assertFalse(payload.getFailed());
        Assert.assertTrue(payload.getToolResult().contains("Hello"));
        Assert.assertEquals(1, context.getTaskProductFiles().size());
        Assert.assertEquals("web_fetch_result.md", context.getTaskProductFiles().get(0).getFileName());
        Assert.assertEquals("https://example.com/a", handler.getLastRequest().getString("url"));
    } finally {
        server.stop(0);
    }
}
```

- [ ] **Step 2: Run the focused Java tool test**

Run: `mvn test -pl Reactor-agent-app -Dtest=WebFetchToolTest -DskipTests=false`

Expected: FAIL because `WebFetchTool` does not exist yet

- [ ] **Step 3: Write the failing tool collection registration assertion**

```java
Assert.assertEquals(
        Arrays.asList(
                "file_tool",
                "code_interpreter",
                "report_tool",
                "deep_search",
                "web_fetch",
                "multimodalagent_tool",
                "skill_tool",
                "read_tool",
                "list_directory_tool",
                "glob_tool",
                "grep_tool",
                "script_runner_tool"
        ),
        new ArrayList<>(toolCollection.getToolMap().keySet())
);
```

- [ ] **Step 4: Run the focused factory test**

Run: `mvn test -pl Reactor-agent-app -Dtest=AgentToolCollectionFactoryTest -DskipTests=false`

Expected: FAIL because `web_fetch` is not yet registered

- [ ] **Step 5: Commit the failing Java tests**

```bash
git add Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchToolTest.java Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java
git commit -m "test: lock java web fetch tool behavior"
```

## Task 4: Implement Thin Java `WebFetchTool`

**Files:**
- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
- Test: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchToolTest.java`
- Test: `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java`

- [ ] **Step 1: Add the failing `WebFetchTool` skeleton**

```java
public class WebFetchTool implements BaseTool {

    private AgentContext agentContext;

    @Override
    public String getName() {
        return "web_fetch";
    }

    @Override
    public String getDescription() {
        return "这是一个网页抓取工具，用于抓取单个网页正文内容。";
    }

    @Override
    public Map<String, Object> toParams() {
        ...
    }

    @Override
    public Object execute(Object input) {
        throw new UnsupportedOperationException("not implemented");
    }
}
```

- [ ] **Step 2: Run the focused Java test**

Run: `mvn test -pl Reactor-agent-app -Dtest=WebFetchToolTest -DskipTests=false`

Expected: FAIL because `execute()` is still a stub

- [ ] **Step 3: Implement direct remote call and file registration**

实现要求：

- 直接在 `WebFetchTool.execute()` 中通过 `agentContext.getRuntimeDependencies().requireRemoteHttpPort()` 调用远端
- 请求 URL 形如 `reactorConfig.getWebFetchUrl() + "/v1/tool/web_fetch"`
- 用 `JSONObject` 组装请求体和解析响应，不引 `WebFetchClient` / `IWebFetchExecutionKernel`
- 如果响应里有 `fileInfo`，转成 `File` 并 `agentContext.registerGeneratedArtifact(...)`
- `ToolResultPayload` 返回简洁 observation，不返回整篇正文
- 不向 Python 端传 `saveFile` 之类可关闭文件落盘的参数；文件产物是必选行为

核心示例：

```java
String responseText = requireRemoteHttpPort().execute(RemoteHttpRequest.builder()
        .method("POST")
        .url(requireReactorConfig().getWebFetchUrl() + "/v1/tool/web_fetch")
        .headers(Map.of("Content-Type", "application/json"))
        .body(requestBody.toJSONString())
        .connectTimeoutSeconds(timeoutSeconds + 5L)
        .readTimeoutSeconds(timeoutSeconds + 10L)
        .writeTimeoutSeconds(timeoutSeconds + 10L)
        .callTimeoutSeconds(timeoutSeconds + 10L)
        .build());
```

- [ ] **Step 4: Register `web_fetch` in the tool factory**

```java
if (agentToolList.contains("web_fetch")) {
    WebFetchTool webFetchTool = new WebFetchTool();
    webFetchTool.setAgentContext(agentContext);
    toolCollection.addTool(webFetchTool);
}
```

- [ ] **Step 5: Add ReactorConfig fields and commit**

至少补以下配置入口：

- `webFetchToolDesc`
- `webFetchToolParams`
- `webFetchUrl`
- `webFetchObservationTruncateLen`

Run:
- `mvn test -pl Reactor-agent-app -Dtest=WebFetchToolTest -DskipTests=false`
- `mvn test -pl Reactor-agent-app -Dtest=AgentToolCollectionFactoryTest -DskipTests=false`

Expected: PASS

```bash
git add Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/reactor/config/ReactorConfig.java Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/WebFetchToolTest.java Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/AgentToolCollectionFactoryTest.java
git commit -m "feat: add thin java web fetch tool"
```

## Task 5: Final Verification and Documentation Sync

**Files:**
- Modify: `reactor-tool/README.md`

- [ ] **Step 1: Update operator documentation**

```markdown
## Web Fetch 工具说明

- 路由：`POST /v1/tool/web_fetch`
- 用途：抓取单个网页，抽取适合主智能体消费的正文内容
- 默认输出：`markdown`
- Java 主链路通过本地 `web_fetch` 工具发起远端调用
- 每次成功抓取都会把完整正文保存为工作区文件产物
```

- [ ] **Step 2: Run the full verification commands**

Run:
- `cd reactor-tool && uv run python -m unittest tests.test_web_fetcher tests.test_web_fetch_api -v`
- `mvn test -pl Reactor-agent-app -Dtest=WebFetchToolTest,AgentToolCollectionFactoryTest -DskipTests=false`

Expected: PASS

- [ ] **Step 3: Commit the final doc sync**

```bash
git add reactor-tool/README.md
git commit -m "docs: document web fetch tool flow"
```

## Final Verification Checklist

- [ ] `reactor-tool` 已提供 `/v1/tool/web_fetch`
- [ ] Python 端默认输出 `markdown`，支持 `text`
- [ ] Python 端每次成功抓取都返回 `fileInfo`
- [ ] Java `WebFetchTool` 只做远端调用、结果解析、artifact 注册和 observation 生成
- [ ] Java 端没有引入 `IWebFetchExecutionKernel`
- [ ] Java 端没有引入 `WebFetchClient`
- [ ] `web_fetch` 已注册到默认工具集合
- [ ] observation 不会内联整篇网页正文
- [ ] 非 HTML 内容返回明确失败信息
- [ ] `deep_search` 逻辑、协议和文件落盘行为未被改动

## Out of Scope

- 批量 URL 抓取
- 浏览器渲染型抓取（Playwright、crawl4ai 动态渲染）
- PDF、图片、Office 文件正文抽取
- Java 主链路新增专用 tool-output 持久化投影
- 将 `deepsearch` 立即切换为复用 `web_fetcher`
