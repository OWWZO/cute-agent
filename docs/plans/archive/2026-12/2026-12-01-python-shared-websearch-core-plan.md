# Python 搜索后端统一改造计划

> 2026-12-22 计划审计确认已完成，归档。

> 状态：Phase 0–4 已实施（2026-12-01）
> 日期：2026-12-01
> 范围：`cute-tool` 的搜索内核、`/v1/tool/web_search`、DeepSearch
> 目标：只保留一套 provider 实现和一套结果模型，DeepSearch 与 `/web_search` 共用；两者只在调度策略上不同

## 0. 背景与问题

当前 Python 端有两套搜索路径：

- `/v1/tool/web_search` 直接实例化 `DDGSearch`，只支持 DDGS。
- `DeepSearch` 通过 `MixSearch().search_and_dedup` 并发调用 DDG/Bing/Jina/Sogou/Serper/Exa，自己维护引擎开关、并发和去重。
- Java 端已经有 Exa、Tavily、Firecrawl、AnySearch、LangSearch、Diffbot、Tavily Keyless、DDGS、Exa MCP、Parallel MCP、Brave 等 provider，但 Python 端没有对应实现。

如果按“给 `/web_search` 再加一套 provider”的方式做，会变成三套逻辑：DeepSearch 的 MixSearch、`/web_search` 的新链路、Java 的链路。维护和排障都会失控。

本计划的目标是：

- provider 只实现一次，放在共享 registry 里。
- 结果模型只保留一套，沿用现有 `SearchBase` 和 `Doc`。
- DeepSearch 与 `/web_search` 共用 provider，但使用不同调度器。
- 不引入长期双实现开关；通过分阶段 PR 和测试保证可回滚。

## 1. 目标架构

```text
/web_search  ──> SearchRouter.fallback()   顺序、失败续试、空结果续试
DeepSearch   ──> SearchRouter.fanout()     并发、多引擎、合并去重
                         │
                  SearchRegistry
                         │
   DDG / Bing / Jina / Sogou / Serper / Exa
   Tavily / Firecrawl / AnySearch / LangSearch / Diffbot / Brave
   Exa MCP / Parallel MCP
```

两种调度模式的职责：

- `fallback`：按优先级顺序调用 provider，异常或 0 条就继续；适合交互式 `/web_search`。
- `fanout`：并发调用多个 provider，合并结果后按 URL/正文去重；适合 DeepSearch 的广度检索。

两种模式都只调用 `provider.search()`，不复制 provider 的请求和解析逻辑。

## 2. 共享契约

### 2.1 Provider 契约

沿用 `cute_tool/tool/search_component/search_engine.py` 里的 `SearchBase` 和 `cute_tool/model/document.py` 里的 `Doc`：

```python
class SearchBase(ABC):
    async def search(
        self,
        query: str,
        request_id: str | None = None,
        limit: int | None = None,
        *args,
        **kwargs,
    ) -> list[Doc]:
        ...
```

- `Doc.link` 是 URL，`Doc.title` 是标题，`Doc.content` 是摘要或正文。
- `limit` 为空时使用 provider 自己的默认条数，保持现有 `SEARCH_COUNT` 行为。
- provider 只负责“发请求 + 解析成 Doc”，不负责回退、并发、去重。
- 新 provider 用项目已有的 `httpx`，测试用 `httpx.MockTransport`；现有 `aiohttp` 引擎不强制迁移。

### 2.2 Router 契约

新增 `SearchRouter`：

```python
@dataclass
class SearchAttempt:
    provider: str
    status: str          # ok | empty | error
    hits: int
    duration_ms: int
    error: str = ""

@dataclass
class SearchResult:
    docs: list[Doc]
    provider: str
    attempts: list[SearchAttempt]

class SearchRouter:
    async def fallback(
        self,
        query: str,
        providers: list[str],
        request_id: str | None = None,
        limit: int | None = None,
    ) -> SearchResult: ...

    async def fanout(
        self,
        query: str,
        providers: list[str],
        request_id: str | None = None,
        limit: int | None = None,
        parse_content: bool = False,
        use_jina_reader: bool = False,
    ) -> list[Doc]: ...
```

### 2.3 结果与去重

- `fallback`：第一个返回非空 `docs` 的 provider 即返回；全部为空返回空 `docs`；全部异常抛统一错误。
- `fanout`：并发执行，任一 provider 异常不影响其他 provider。
- 去重只在 router 做一次：先按归一化 URL，再按正文内容；保留首次出现的 `Doc`。
- `Doc.content` 保持 provider 返回的摘要；需要长正文的调用方自己走现有的 URL 抓取流程。
- 端点返回前把 snippet 截断到 500 字符，避免 Exa 长文本撑爆响应。

### 2.4 错误语义

- 新 provider 抛 `SearchProviderError`，包含 `provider`、`kind`、`retryable`。
- `kind` 至少区分：`auth`、`quota`、`rate_limit`、`network`、`parse`、`empty`。
- 现有引擎仍然可能自己吞异常返回空列表；router 把空列表记为 `empty` 并继续，不强行改所有旧引擎。
- 日志记录 provider、状态、耗时、命中数；Authorization 必须脱敏。

## 3. 文件改动清单

| 文件 | 改动 | 阶段 |
|---|---|---|
| `cute-tool/cute_tool/tool/search_component/core/base.py` | 新增；薄封装 `SearchBase`/`Doc` 导入，避免循环依赖 | 0 |
| `cute-tool/cute_tool/tool/search_component/core/registry.py` | 新增；provider 工厂、可用性、默认顺序 | 0 |
| `cute-tool/cute_tool/tool/search_component/core/router.py` | 新增；`fallback`/`fanout`、超时、attempts | 0 |
| `cute-tool/cute_tool/tool/search_component/core/normalize.py` | 新增；URL 归一、去重、snippet 截断 | 0 |
| `cute-tool/cute_tool/tool/search_component/search_engine.py` | 注册现有引擎；`MixSearch` 改为 router 兼容壳；`search_and_dedup` 委托 router | 1 |
| `cute-tool/cute_tool/tool/deepsearch.py` | `_search_single_query` 改为 router.fanout | 1 |
| `cute-tool/cute_tool/model/protocal.py` | `WebSearchRequest` 增加 `mode`、`allowed_domains`、`blocked_domains` | 2 |
| `cute-tool/cute_tool/api/tool.py` | `/web_search` 改为 router.fallback；保持响应兼容 | 2 |
| `cute-tool/cute_tool/tool/search_component/providers/*.py` | 新增 REST/MCP provider | 2/3 |
| `cute-tool/.env_template` | 增加新 provider 的空占位 | 2 |
| `cute-tool/tests/test_search_router.py` | 新增；fallback/fanout/去重/空结果/全失败 | 0/1 |
| `cute-tool/tests/test_web_search_providers.py` | 新增；各 provider 解析与错误 | 2/3 |
| `cute-tool/tests/test_search_engine.py` | 更新 MixSearch 相关 mock 目标 | 1 |
| `cute-tool/tests/test_api_tool_router_contract.py` | 补 `/web_search` mode 和响应兼容用例 | 2 |

## 4. 分阶段实施

### Phase 0：搭内核，不改行为

- [x] 新增 `core/` 四个文件。
- [x] `SearchRouter.fallback` 支持顺序、异常续试、空结果续试、单 provider 超时。
- [x] `SearchRouter.fanout` 支持并发、异常隔离、URL/正文去重。
- [x] `SearchRegistry` 登记现有引擎；Phase 1 一次接入 DDG/Bing/Jina/Sogou/Serper/Exa。
- [x] 用假 provider 写 router 单测，不访问网络。

验收：

```powershell
pytest -q cute-tool/tests/test_search_router.py
```

### Phase 1：现有 6 个引擎接进 registry

- [x] 注册 `ddg`、`bing`、`jina`、`sogou`、`serp`、`exa`。
- [x] `SearchBase.search` 增加可选 `limit`，各引擎优先使用传入值。
- [x] `MixSearch` 保留类名和构造参数，但内部改为 `router.fanout(providers=...)`。
- [x] `SearchBase.search_and_dedup` 保留为兼容方法，内部委托 `router.fanout([self], ...)`。
- [x] `DeepSearch.__init__` 把 `partial(MixSearch().search_and_dedup, ...)` 换成 `partial(router.fanout, providers=selected)`。
- [x] `USE_SEARCH_ENGINE` 继续支持 `ddg,bing,jina,sogou,serp,exa`，并允许逗号分隔。
- [x] 更新 `test_search_engine.py` 中 patch `search_and_dedup` 的用例，改为 patch `search` 或 fake provider。

已执行（2026-12-01）：

- `pytest -q tests/test_search_router.py tests/test_search_engine.py tests/test_deepsearch_engine_selection.py` → `22 passed`
- `pytest -q` DeepSearch 迭代/查询/章节流/拒绝/LLM 配置 + 搜索内核 → `57 passed`
- 修复了 `partial(router.fanout, providers=...)` 被位置参数调用时的参数冲突，并在 `_search_queries_and_dedup` 中改为显式关键字调用。

验收：

```powershell
pytest -q cute-tool/tests/test_search_engine.py cute-tool/tests/test_deepsearch_iterative_flow.py cute-tool/tests/test_deepsearch_query_process.py
```

额外人工对比：

- `USE_SEARCH_ENGINE=exa` 跑一条 DeepSearch smoke，确认章节数、docs 字段、SSE 事件与改造前一致。
- `USE_SEARCH_ENGINE=ddg` 跑同一条，确认结果形态一致。

### Phase 2：新增 REST providers

- [x] 新增 `providers/tavily.py`：Key 和 Keyless 两种模式。
- [x] 新增 `providers/firecrawl.py`：兼容 `data.web[]` 和旧版 `data[]`。
- [x] 新增 `providers/anysearch.py`、`langsearch.py`、`diffbot.py`、`brave.py`。
- [x] 注册到 registry，auto 顺序与 Java 对齐。
- [x] `/web_search` 增加 `mode`：
  - `auto`：默认值，按 Java auto 顺序回退。
  - `ddgs`：显式只跑本地 DDGS，保持旧行为。
  - `<provider>`：只跑指定 provider。
- [x] `/web_search` 响应增加 `provider`、`attempts`，保留 `code`、`data`、`requestId`。
- [x] `.env_template` 增加空占位；真实 Key 只写 `cute-tool/.env`。

验收：

```powershell
pytest -q cute-tool/tests/test_web_search_providers.py cute-tool/tests/test_api_tool_router_contract.py
```

live smoke（需要 Key，默认不跑）：

```powershell
$env:RUN_LIVE_SEARCH="1"; pytest -q cute-tool/tests/test_web_search_live.py
```

### Phase 3：新增 MCP providers

- [x] `providers/mcp.py`：Exa MCP `https://mcp.exa.ai/mcp` + `web_search_exa`。
- [x] `providers/mcp.py`：Parallel MCP `https://search.parallel.ai/mcp` + `web_search`。
- [x] 不接 Firecrawl Public：已决定不使用，且 Python 默认代理出口会被匿名风控拒绝。
- [x] MCP provider 只实现 `search()`，超时和失败由 router 统一处理。

验收：

```powershell
pytest -q cute-tool/tests/test_web_search_providers.py
```

### Phase 4：切换默认值并清理

- [x] `/web_search` 默认模式切到 `auto`。
- [x] Java `DdgsSearchProvider` 请求体显式加 `"mode": "ddgs"`。
- [x] 删除 `MixSearch` 内部调度逻辑，只保留兼容壳。
- [x] 确认没有调用方再直接用 `search_and_dedup` 做业务调度。
- [x] 更新 `docs/reference/websearch-provider-routing-contract.md` 和 `docs/reference/tool-catalog.md`。

验收：

```powershell
pytest -q cute-tool/tests/test_search_router.py cute-tool/tests/test_search_engine.py cute-tool/tests/test_web_search_providers.py cute-tool/tests/test_api_tool_router_contract.py
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 5. Provider 接入清单

| 名称 | 类型 | 鉴权 | 结果路径 | 阶段 |
|---|---|---|---|---|
| `ddg` | 本地库 | 无 | `title/href/body` | 1 |
| `bing` | REST | `BING_SEARCH_API_KEY` | `webPages.value[]` | 1 |
| `jina` | REST | `JINA_SEARCH_API_KEY` | 现有解析 | 1 |
| `sogou` | REST | 现有配置 | 现有解析 | 1 |
| `serp` | REST | `SERPER_SEARCH_API_KEY` | `organic[]` | 1 |
| `exa` | REST | `EXA_API_KEY` | `results[].title/url/text` | 1 |
| `tavily` | REST | `TAVILY_API_KEY` | `results[].title/url/content` | 2 |
| `tavily-keyless` | REST | `X-Tavily-Access-Mode: keyless` | 同上 | 2 |
| `firecrawl` | REST | `FIRECRAWL_API_KEY` | `data.web[]` / `data[]` | 2 |
| `anysearch` | REST | `ANYSEARCH_API_KEY` | `data.results[]` | 2 |
| `langsearch` | REST | `LANGSEARCH_API_KEY` | `data.webPages.value[]` | 2 |
| `diffbot` | REST | `DIFFBOT_API_KEY` | `search_results[]` | 2 |
| `brave` | REST | `BRAVE_SEARCH_API_KEY` | `web.results[]` | 2 |
| `exa-mcp` | MCP | 无 | JSON-RPC text | 3 |
| `parallel-mcp` | MCP | 无 | JSON-RPC JSON | 3 |
| `grok` | LLM | `GROK_API_KEY` + `GROK_BASE_URL` | Chat Completions citations | 4 |
| `gpt` | LLM | `GPT_API_KEY` | Responses API url_citation | 4 |

`auto` 顺序：

```text
exa
→ tavily
→ firecrawl
→ anysearch
→ langsearch
→ diffbot
→ tavily-keyless
→ ddg
→ exa-mcp
→ parallel-mcp
→ brave
→ grok
→ gpt
```

## 6. 配置

- `cute-tool/.env` 已 gitignore；真实 Key 只写这里。
- `server.py` 使用 `load_dotenv(override=True)`，只在 Windows 环境变量里配 Key 会被 `.env` 的空值覆盖。
- 复用现有 `PROXY`；所有新 provider 与现有引擎使用同一个出站代理配置。
- 新增 `SEARCH_PROVIDER_TIMEOUT_SECONDS=15`，避免沿用 `SEARCH_TIMEOUT=100000` 导致回退链卡死。
- `TAVILY_KEYLESS_ENABLED=true` 控制 keyless 层是否参与。
- `KEYLESS_FALLBACK_ENABLED=true` 控制 Tavily keyless、DDG、Exa MCP、Parallel MCP 是否进入 auto。
- `USE_SEARCH_ENGINE=auto` 时 DeepSearch 走同一条顺序回退；显式逗号列表（如 `ddg,exa`）保留并发 fanout。

## 7. 测试与验收

必须通过：

```powershell
pytest -q cute-tool/tests/test_search_router.py
pytest -q cute-tool/tests/test_search_engine.py
pytest -q cute-tool/tests/test_deepsearch_iterative_flow.py cute-tool/tests/test_deepsearch_query_process.py
pytest -q cute-tool/tests/test_web_search_providers.py
pytest -q cute-tool/tests/test_api_tool_router_contract.py
```

行为验收：

- `/web_search` 默认 `mode=auto`；显式 `mode=ddgs` 保持旧行为。
- `/web_search mode=auto` 在第一个 provider 失败或空结果时会继续。
- DeepSearch 在 `USE_SEARCH_ENGINE=auto` 下走与 Java 相同的顺序回退；显式多引擎列表仍走 fanout。
- 任一 provider 的 401/402/429/解析失败都不会中断整条链路。
- 日志能看到 `provider/status/hits/duration_ms`，没有 Key 泄漏。

2026-12-01 live smoke（`OpenAI latest news`，limit=3）：

| Provider | 结果 |
|---|---|
| Tavily / Firecrawl / AnySearch / LangSearch / Diffbot | 各 3 条 |
| Tavily keyless / DDG / Exa MCP / Parallel MCP | 各 3 条 |
| Exa Key | 402 额度超限；router 记为 empty 并继续 |
| Grok | 2 条（本地 LLM 网关） |
| GPT | 0 条（网关响应无 url_citation；排在最后，不阻断链路） |
| Brave | 未配置 Key，不在当前 auto_order |

`/web_search mode=auto` 实测 attempts：`exa(empty)` → `tavily(ok, 3)`；`mode=ddgs` 返回 `ddg(ok)`。当前 auto_order：`exa,tavily,firecrawl,anysearch,langsearch,diffbot,tavily-keyless,ddg,exa-mcp,parallel-mcp,grok,gpt`。

## 8. 上线与回滚

- Phase 0+1 单独一个 PR，只做重构，不加新 provider；这个 PR 必须让 DeepSearch 回归全过。
- Phase 2、Phase 3 分别独立 PR，每个 PR 只加 provider，不改调度语义。
- Phase 4 才切换 `/web_search` 默认模式。
- 回滚以 PR 为单位；不引入长期双实现开关。
- 如果 Phase 1 出现 DeepSearch 行为漂移，直接回滚 Phase 1，不影响现有搜索后端。

## 9. 风险

- DeepSearch 的召回和去重语义变化：用 `USE_SEARCH_ENGINE=exa/ddg` 两条 smoke 对比，不能只看单测。
- `MixSearch` 测试大量 patch `search_and_dedup`：迁移时要同步改测试目标，不能为了过测试保留第二套调度。
- 现有引擎自己吞异常：router 只能把空列表当 `empty`，错误分类不完整；新 provider 必须抛类型化错误。
- `SEARCH_TIMEOUT=100000` 过长：必须引入 provider 级超时，否则 fallback 遇到挂起会拖死请求。
- DeepSearch 与 `/web_search` 并发时可能同时消耗同一 provider 配额：后续可加 per-provider semaphore，本计划先不做。
- Java 的 DDGS provider 如果继续不带 `mode`，Python 默认切 auto 后会形成嵌套回退；Phase 4 必须先改 Java。

## 10. 工作量

| 阶段 | 估算 |
|---|---|
| Phase 0 + 1 | 1～1.5 天 |
| Phase 2 | 1～1.5 天 |
| Phase 3 | 约 1 天 |
| Phase 4 | 约 0.5 天 |
| 合计 | 4～5 天 |

建议先只做 Phase 0 + 1，确认 DeepSearch 通过新 router 跑通，再开始加新 provider。
