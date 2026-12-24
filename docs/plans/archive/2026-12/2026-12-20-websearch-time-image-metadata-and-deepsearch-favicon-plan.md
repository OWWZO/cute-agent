---
title: WebSearch 时间筛选、图片 URL、来源元数据与 DeepSearch 对齐计划
type: plan
status: active
owner: wwz
created: 2026-12-20
last_reviewed: 2026-12-20
scope: domain + types + infra + python + ui + docs
supersedes:
superseded_by:
---

# WebSearch 时间筛选、图片 URL、来源元数据与 DeepSearch 对齐计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-12-20  
改造范围：Java WebSearch、Python `cute-tool` WebSearch/DeepSearch/WebFetch、前端工具卡、文档与测试。

## 0. 一句话

把 WebSearch 从“标题 + URL + 摘要”升级为带**精确发布时间范围筛选、发布时间、作者、标题、站点图标、可选图片 URL**的完整搜索结果协议；
Python 搜索与 DeepSearch 同步同一套字段；不支持的 provider 不伪造能力，只明确写出 `unknown` 或 `applied=false`。

## 1. 背景与当前问题

当前 Java `WebSearchTool` 的入参只有：

- `query`
- `allowed_domains`
- `blocked_domains`

结果主要是：

- `title`
- `url`
- `snippet`
- `faviconUrl`（本轮前刚补上）

当前问题：

1. 用户问“最近一周/一个月/今年”或给出精确起止日期时，模型无法传入结构化的发布时间范围，只能把时间词拼进 query，搜索后端并不一定能正确理解。
2. 搜索结果的 `publishedDate`、`author`、图片链接等字段被 provider 返回后丢弃或从未请求。
3. Python `cute-tool` 的 WebSearch/DeepSearch 仍没有同步 Java 侧 favicon 链路。
4. DeepSearch 的来源账本 `Doc.data` 只保存 `search_engine`、`origin`、`depth`、`source_id` 等少量字段，无法做时效判断和来源可信度判断。
5. WebFetch 的 metadata 字段已预留，但各 provider 元数据没有统一收口。

## 2. 成功标准

### 2.1 工具入参

WebSearch 支持：

```json
{
  "query": "...",
  "allowed_domains": [],
  "blocked_domains": [],
  "start_date": "2026-12-14",
  "end_date": "2026-12-20",
  "include_images": false
}
```

- `start_date` / `end_date` 可选，格式 `YYYY-MM-DD`，按文章发布时间筛选，包含边界。
- 模型不接收 `time_range` 等相对时间枚举；用户说“最近一周/最近一个月”时，由模型根据工具描述里的当前日期和时区换算成起止日期。
- 可以只传 `start_date` 或只传 `end_date`；同时传时必须 `start_date <= end_date`。
- `include_images` 默认 `false`。
- `allowed_domains` 与 `blocked_domains` 互斥：前者只在这些域名内搜索，后者排除这些域名。
- 时间字段与 `include_images` 不进入普通前端工具卡正文，只作为模型入参显示在二级调用详情，避免卡片变脏。
- 工具描述必须带运行时当前日期和时区，否则模型无法稳定换算“最近一周/一个月”。

域名过滤用途：

- `allowed_domains`：只搜索指定网站，例如官方文档、GitHub、政府或学术站点。
- `blocked_domains`：排除指定网站，例如内容农场、搬运站或用户不想看的来源。
- provider 原生支持域名过滤时直接透传；不支持时转成 `site:` / `-site:` 查询语法。

### 2.1.1 工具描述草案

运行时英文描述（不写“时间筛选是尽力而为”，不暴露 `time_range`）：

```text
Search the web. Returns titles, URLs, snippets, and available metadata.
Current date: {currentDate} ({timeZone}).

- start_date / end_date: optional, YYYY-MM-DD, filters by published date, inclusive.
  Convert relative requests such as "last week" into dates.
- include_images: when true, returns image URLs (not image files); default false.
- allowed_domains: only search these domains.
- blocked_domains: exclude these domains; cannot be used with allowed_domains.

Cite sources with markdown hyperlinks.
```

### 2.2 模型可见结果

模型可见内容由 `ToolObservationFormatter.projectWebSearch()` 投影成紧凑文本，不是完整后端 JSON。

整次搜索在开头最多显示一次：

- 有时间范围时：`Time filter: 2026-12-14..2026-12-20 (applied by provider | query hint only | not applied)`
- 请求图片时：`Image results: returned as URLs | not supported by provider`

每条 hit 给模型看：

- `title`
- `url`（引用和点击使用原始链接）
- `snippet`（截断后的预览摘要，不当作全文）
- `publishedDate`（ISO 日期；缺失写 `unknown`）
- `author`（有值才显示；缺失可省略）
- `images`（仅 `include_images=true` 且有图时显示图片 URL 和来源页 URL）

后端 `llmData` / `SearchHit` 可以保留更多字段（`canonicalUrl/normalizedUrl/faviconUrl/thumbnailUrl/sourceDomain` 等），供去重、账本和前端投影使用，但不要投给模型。`timeFilter` 和 `imageResult` 属于整次搜索：当前一次搜索只由一个最终 provider 产出结果，放顶层一次即可，不在每条 hit 重复。

`imageResult` 顶层放一次表示的是整次搜索的图片能力状态（`requested/applied/mode`），不是图片数量；具体图片仍在每条 hit 的 `images[]`，一条 hit 可以包含多张图片 URL。`timeFilter` 同理，是整次搜索的日期过滤状态。

约束：

- `publishedDate` 缺失或无法解析时写 `unknown`，不要使用当前时间冒充；**禁止把“provider 不支持时间筛选”塞进 `publishedDate`**。
- `author` 缺失不要伪造。
- 不支持图片搜索的 provider，`images` 为空或省略，并通过顶层 `imageResult.applied=false` 说明。
- 图片返回的是 URL 和元数据，不是图片二进制；模型要分析图片必须后续调用 `exec_command` 下载，再用 `image_ocr` 或视觉模型。
- `title` 缺失时回退 URL，不能空字符串。
- `canonicalUrl` 是 provider 或网页声明的规范链接；没有时为空。`normalizedUrl` 是项目按统一规则清洗后的链接，用于去重和 source ledger 归并。
- WebSearch 默认不返回网页全文。`snippet` 只用于判断相关性；需要原文细节、代码、表格或完整上下文时，模型再对选中的 URL 调 `WebFetch`。
- provider 返回的全文/长正文（例如 Exa 的 `contents.text`）如被解析，不能默认整段塞进模型；仍按 snippet 截断，避免 token 膨胀。

### 2.2.1 时间语义如何表达

工具描述不写“时间筛选是尽力而为”的说明；时间语义通过结果字段表达：

- `timeFilter.mode=provider`：后端原生时间参数生效。
- `timeFilter.mode=query`：只能把日期词拼进 query，不是硬过滤。
- `timeFilter.mode=unsupported`：最终 provider 不支持，`applied=false`。
- `publishedDate=unknown` 时模型不能把该来源描述为“最近”。

如果最终结果是 fallback 到不支持精确日期的 provider，结果里写：

```json
"timeFilter": {
  "startDate": "2026-12-14",
  "endDate": "2026-12-20",
  "applied": false,
  "mode": "unsupported",
  "reason": "fallback provider does not support date range filter"
}
```

- 如果最终 provider 只能通过 query 加时间词，结果里写：

```json
"timeFilter": {
  "startDate": "2026-12-14",
  "endDate": "2026-12-20",
  "applied": true,
  "mode": "query",
  "reason": "date phrase added to query; provider has no native date filter"
}
```

### 2.3 前端展示

沿用现有 `web_search` 专用卡片：

- 折叠态仍只显示“聚合检索「query」”和耗时。
- 展开态显示 favicon、标题链接、域名。
- 若有 `publishedDate && publishedDate != "unknown"`，在域名后显示很短的日期标签。
- 不默认显示 author、image URL、score、全文 metadata。
- `include_images=true` 时最多显示 3 个小缩略图，点击打开原图 URL；默认搜索不显示图片墙。

### 2.4 DeepSearch

- Java `DeepSearchTool`、Java `DeepSearchRequest`、Python `DeepSearchRequest` 均不新增日期入参；不做 DeepSearch 顶层日期兜底。
- DeepSearch 不暴露 `include_images`，也不请求图片结果；图片不在 DeepSearch 对齐范围。
- 时间范围下沉到 DeepSearch 内部的大纲与搜索动作：大纲生成阶段从用户 query 中识别明确时间要求，为每个 `search` action 生成可选的 `start_date/end_date`。
- 大纲生成 prompt 必须提供当前日期和时区；日期格式统一 `YYYY-MM-DD`、包含边界、校验 `start_date <= end_date`。用户没有明确指定时间范围时，不生成日期，不默认附加时间筛选。
- 每个章节在章节状态中保存默认 `date_scope`；每个 `search` action 可以用自己的 `start_date/end_date` 覆盖章节范围。
- 后续 reviewer / iterative 补搜默认继承章节 `date_scope`；如果 reviewer 为补搜指定日期，不能超出章节 `date_scope`，避免补搜跑出用户要求的时间范围。
- Python WebSearch / `search_component` 必须支持 `start_date/end_date`，与 Java WebSearch 使用同一套 provider 能力矩阵和 `timeFilter` 语义；DeepSearch 合并多个来源时 `Doc.data["timeFilter"]` 保留每条来源自己的状态。
- Python 直接 WebSearch 仍支持 `include_images`，并把 `publishedDate/author/faviconUrl/images/timeFilter/imageResult` 写入 `Doc.data`；DeepSearch 不请求图片字段。
- `fetch_url` action 不增加日期入参；DeepSearch 的搜索文档仍可在 provider 正文不足时经 `_enrich_search_docs` / WebFetch 补齐正文（搜索正文补齐链路，不是 `fetch_url` action 日期筛选），抓取结果保留 `publishedDate/timeFilter`，供报告判断时效。
- 搜索结果卡片 favicon 与 Java 保持一致：provider 优先，后端 `/api/agent/favicon` 兜底；来源卡片透传 `faviconUrl/publishedDate`，显示短日期/年份，`author` 保留在数据层但不进一级卡片。
- WebFetch/正文补齐后的来源按 `dateScopeMatch` 采用“保留但标注”：`inside` 作为范围内证据，`outside` 只作背景资料并标注，`unknown` 不声称在范围内或属于近期。
- DeepSearch 生成报告时，`publishedDate` 参与证据排序：优先引用时间明确且较新的来源；`publishedDate=unknown` 的来源不得被描述成“近期资料”。
- DeepSearch 最终 Sources 段在来源标题后显示短年份，例如 `OpenAI 官方博客 (2026)`；只显示年份，不显示 author、score、timeFilter 或完整 metadata。

## 3. 为什么只暴露精确日期

模型入参只保留 `start_date` / `end_date`，不再暴露 `time_range` 等相对枚举：

- schema 更小，模型只学一套时间表达。
- 用户给相对时间（最近一周/一个月）时，模型按工具描述里的当前日期和时区换算成起止日期；用户给精确日期时直接填入。
- 统一用 `YYYY-MM-DD`、包含边界、校验 `start_date <= end_date`。
- 后端负责映射 provider：
  - 支持精确日期的直接用原生字段；
  - 只支持相对窗口的，按起止区间长度匹配 `day/week/month/year`，匹配不了退到 query 提示；
  - 完全不支持的标 `unsupported`。
- 这样避免在模型侧同时维护 `time_range` 和日期两套字段，也不会出现两者冲突。

风险控制：

- 工具描述必须提供当前日期和时区，减少模型算“最近一周”差一天。
- 日期边界统一按包含当天计算，例如 `2026-12-20` 的“最近一周”可填 `2026-12-14` 到 `2026-12-20`。
- 日期筛选按文章发布时间，不按正文提到的日期。

## 4. Provider 日期范围映射

### 4.1 Java WebSearch

| Provider | 映射方式 | mode |
|---|---|---|
| Tavily | `start_date` / `end_date`；支持单边日期 | provider |
| Exa | `startPublishedDate` / `endPublishedDate`，ISO-8601；支持单边日期 | provider |
| Brave | `freshness=YYYY-MM-DDtoYYYY-MM-DD`；只支持双边范围时，单边日期退到 query | provider / query |
| LangSearch | `freshness` 只有相对窗口；仅当起止区间恰好匹配 `day/week/month/year` 时映射，否则 query | provider / query |
| Jina | 当前 endpoint 支持时用 `tbs=cdr:1,cd_min:...,cd_max:...`；否则 query | provider / query / unsupported |
| Diffbot | 当前 API 支持时传 `from/to`；否则 query | provider / query |
| Firecrawl | 当前 endpoint 支持时用 `tbs=cdr:1,cd_min:...,cd_max:...`；否则 query | provider / query |
| AnySearch | query 追加日期短语 | query |
| DDGS | `timelimit` 只有相对窗口；匹配时映射，否则 query | provider / query |
| Grok / GPT | query 追加日期短语；依赖模型 web search 工具理解 | query |
| Exa MCP / Parallel MCP | 当前 MCP 工具没有日期参数，query 追加日期短语 | query |

规则：

- `mode=provider`：后端有原生日期范围参数，或相对窗口与起止区间精确匹配。
- `mode=query`：只能把日期短语拼进 query，仍返回 `applied=true`，但 `mode=query`。
- `mode=unsupported`：完全不能表达日期范围，`applied=false`，`reason` 明确说明。

### 4.2 Python WebSearch / DeepSearch

- Python `/web_search` 与 `search_component` 支持 `start_date/end_date`，provider 映射与 Java 保持同一套，避免行为漂移。
- DeepSearch 不通过顶层请求传日期；由大纲生成的 search action `start_date/end_date` 进入 Python search router。
- DeepSearch 不请求 `include_images`；直接 WebSearch 仍可传 `include_images`。

### 4.3 Provider fallback 日期语义

当前 `WebSearchTool` 会在 provider 失败或空结果时继续尝试下一个 provider。加入精确日期范围后，fallback 不能悄悄放宽时间语义：

1. 优先使用支持精确日期范围的 provider。
2. 支持原生相对窗口的 provider 只有在区间精确匹配时才允许映射，否则进入 query 模式。
3. 原生 provider 全失败后，才允许 fallback 到 query 模式 provider，结果标 `mode=query`。
4. 只有完全无法表达日期范围的 provider 才标 `mode=unsupported`、`applied=false`。
5. 最终结果的 `timeFilter` 描述最终产出结果的 provider，不是第一个尝试过的 provider。

禁止行为：

- 不能因为第一个 provider 支持精确日期，就给 fallback 到不支持日期筛选的 provider 的结果也标 `applied=true`。
- 不能把“provider 不支持时间筛选”写进 `publishedDate`。
- 不能在 `applied=false` 时仍然让模型输出“这些结果都在指定日期范围内”这种确定性表述。
- 工具描述不写“时间筛选是尽力而为”的说明；实际是否生效由 `timeFilter` 结果字段表达。

### 4.4 Provider 能力矩阵

新增统一能力表，作为 provider 能力的单一事实源：

```text
provider -> supportsExactDateRange
         -> supportsRelativeDateRange
         -> timeFilterMode
         -> supportsImages / imageMode
         -> supportsFavicon
         -> supportsAuthor
         -> supportsPublishedDate
```

用途：

- provider 适配器根据能力表填 `timeFilter` / `imageResult`，不在每个 provider 里散落布尔判断。
- `WebSearchTool` 根据能力表决定 fallback 时是否允许继续尝试。
- 工具描述只说明日期入参和当前日期，不罗列 provider 差异；实际生效情况由结果字段表达。
- 测试直接断言能力表，新增 provider 时漏配会失败，避免悄悄退化。
- 以后新增 provider 只需要填一行能力，不需要到处改提示词和 result 组装。

能力表必须覆盖 Java 与 Python 两套 provider，并保持同名同义。

### 4.5 canonicalUrl / normalizedUrl 去重原理

当前 `SearchSupport.dedupeHits()` 只按原始 URL 字符串去重。搜索结果里常见这些噪声：

- `utm_source`、`utm_medium`、`utm_campaign` 等跟踪参数。
- `spm`、`from`、`ref`、`share_token` 等平台参数。
- `http` / `https`、大小写 host、默认端口差异。
- fragment 和空查询参数。
- provider 跳转链接与真实文章链接同时出现。

去重规则：

1. 如果 provider 返回 `canonicalUrl`，优先用它作为去重身份。
2. 否则对 `url` 做归一化得到 `normalizedUrl`：
   - scheme/host 小写；
   - 去掉默认端口；
   - 去掉 fragment；
   - 去掉安全可删除的跟踪参数；
   - 保留会影响内容身份的普通查询参数。
3. 去重 key 用 `canonicalUrl > normalizedUrl > 原始 url`。
4. 点击和引用保留原始 `url`；source ledger 与去重使用 `canonicalUrl/normalizedUrl`。

这样同一篇文章不会因为跟踪参数重复出现，DeepSearch 的 source ledger 也更稳定。

### 4.6 Provider 精确日期实测

计划中写“当前 endpoint 支持时”的 provider，实现前必须用真实 key 实测，不能靠假设写能力表。至少覆盖：

- 已确认原生支持：Tavily、Exa、Brave。
- 待实测确认：Firecrawl、Jina、Diffbot、AnySearch。
- 只支持相对窗口或需要查询词兜底：LangSearch、DDGS、Grok/GPT、Exa MCP、Parallel MCP 等。

判定标准：

1. 请求参数被 provider 接受，不返回参数错误；
2. 当结果带 `publishedDate` 时，日期确实落在请求范围内；
3. provider 没有静默忽略日期参数；
4. 忽略参数的 provider 必须降级为 `mode=query` 或 `mode=unsupported`，不能标成 `mode=provider`。

实测结果回填 provider 能力矩阵，并作为后续测试和文档的依据。

## 5. Provider 图片能力映射

### 5.1 同一搜索请求即可返回图片 URL

| Provider | 参数/字段 | 本计划处理 |
|---|---|---|
| Tavily | `include_images=true`；返回 `images` 列表 | Java 和 Python 都接；默认关 |
| Exa | `contents.imageLinks` / `richImageLinks` 或结果中的 `image` | Java 和 Python 都接；默认关 |
| Firecrawl | `sources:["images"]`（如当前账户支持） | 接；失败或不支持时 fallback 到普通 web 搜索，`imageResult.applied=false` |

### 5.2 独立图片搜索端点，暂不接

- Brave Images：`/res/v1/images/search`
- Serper Images：`/images`
- Bing Image Search：`/v7.0/images/search`
- Sogou 图片：非稳定公开接口

这些以后单独做 `image_search` 工具，本计划不引入。

### 5.3 不做的事

- 不返回图片二进制。
- 不把图片 base64 塞进模型上下文。
- 不自动下载所有图片。
- 不默认开启图片。
- 不把 favicon 当图片搜索结果。

## 6. 数据结构改造

### 6.1 Java domain

新增：

- 移除 `SearchTimeRange` 枚举；模型侧不再有相对时间枚举。
- `SearchDateRange` record：`startDate/endDate`（`LocalDate`，均可为空）。
- `SearchTimeFilter` record：`startDate/endDate/applied/mode/reason`
- `SearchImageResult` record：`requested/applied/mode/reason`
- `SearchImage` record：`imageUrl/thumbnailUrl/pageUrl/title/sourceDomain`
- `SearchBundle`：`hits/summary/timeFilter/imageResult`（一次搜索一个最终 provider，时间/图片状态放结果集顶层）
- 扩展 `SearchHit`：`title/url/snippet/faviconUrl/publishedDate/author/images/canonicalUrl/normalizedUrl`
- 扩展 `SearchRequest`：`query/allowedDomains/blockedDomains/startDate/endDate/includeImages/config`

调用点要求：

- 统一更新所有 provider 的 `SearchHit` / `SearchBundle` / `SearchRequest` 构造点，不保留旧构造重载。
- `SearchSupport.normalizeHit` 同步改为接收元数据对象，不保留“旧签名 + 空元数据”兼容层。

### 6.2 Java tool result

`WebSearchTool.buildSuccess()`：

- 顶层输出 `timeFilter` / `imageResult`，每个搜索结果集只输出一次。
- 每条 hit 的 `llmData` 输出 `title/url/snippet/publishedDate/author/images`，保留已有 `faviconUrl` 供前端投影。
- `canonicalUrl/normalizedUrl` 只留在 `SearchHit` 内部用于去重和 source ledger，不写进 `llmData`，也不给模型看。
- `ToolOutputSchemas.webSearch()` 同步声明新增字段，避免契约校验失败。
- `ToolObservationFormatter.projectWebSearch()` 按 2.2 的紧凑文本投影，不把完整 llmData JSON 塞给模型：顶层显示一次时间/图片状态；每条 hit 只显示 title、url、snippet、publishedDate、非空 author 和请求到的图片 URL。

空值策略：

- `publishedDate` 空：统一写 `"unknown"`，模型投影也明确显示 `unknown`，避免误判为近期。
- `author` 空：`llmData` 写 `"unknown"`；模型投影只在有真实作者时显示 `Author:`。
- `images` 空：省略数组或空数组；是否支持图片由顶层 `imageResult` 说明。
- `timeFilter` 在未传日期时可以为空；传了日期就必须有 `startDate/endDate/applied/mode`。

### 6.3 Java display projector

`ToolDisplay.WebSearchHit` 增加：

- `publishedDate`
- `faviconUrl`（已有）
- `imageUrls`（最多 3 个）

`ToolDisplayProjector.webSearch()` 从顶层读取时间/图片状态但不展示；不把 `author`、`timeFilter`、`imageResult` 塞进一级展示。`faviconUrl` 只用于前端，不进入模型文本。

### 6.4 Python `Doc.data`

统一字段：

```python
{
  "search_engine": "...",
  "publishedDate": "... | unknown",
  "author": "... | unknown",
  "faviconUrl": "... | null",
  "canonicalUrl": "... | null",
  "normalizedUrl": "... | null",
  "images": [],
  "timeFilter": {
    "startDate": "2026-12-14",
    "endDate": "2026-12-20",
    "applied": true,
    "mode": "provider|query|unsupported"
  },
  "dateScope": {"startDate": "2026-12-14", "endDate": "2026-12-20"},
  "dateScopeMatch": "inside|outside|unknown",
  "imageResult": {"requested": false, "applied": false, "mode": "unsupported"}
}
```

`Doc.data` 保留每条来源自己的 `timeFilter`，因为 DeepSearch 会合并多次搜索、多个 provider 的文档；`dateScope` 记录该来源用于判断的章节/搜索日期范围，`dateScopeMatch` 在 WebFetch 合并后根据 `publishedDate` 派生：`inside`、`outside` 或 `unknown`，没有日期范围时为 `null`。`normalize_doc()` 增加 `extra` 参数调用点，所有 provider 把解析出的元数据写入 `extra`。

### 6.5 Python DeepSearch 内部结构

- `ResearchAction` 增加可选 `start_date/end_date`：仅 `type=search` 合法；`fetch_url` 必须为空。
- `ChapterState` 增加可选 `date_scope`，表示该章节的默认日期范围。章节下有多个日期时，`date_scope` 取覆盖所有 search action 的最小外包围（最早 `start_date`、最晚 `end_date`）。
- 大纲生成 schema 的章节 `actions[]` 允许 search action 带 `start_date/end_date`；章节解析统一从 `actions` 读取 search 日期范围，不新增第二套日期字段链路。
- `ResearchState` 携带当前章节的 `date_scope` 给 reviewer。reviewer 新增 search action 未填日期时继承章节 `date_scope`；显式填写日期时必须在 `date_scope` 内，越界校验失败，不能静默放宽。
- 大纲生成、reviewer 和 reflection 的 prompt 都注入当前日期和时区；只有用户 query 明确指定时间范围时才生成日期，用户没提时间时不默认附加筛选。
- 所有搜索入口（大纲初搜、reviewer 补搜、light reflection 的 `rewrite_query`）统一走同一个 search 执行函数，日期优先级固定为：action 显式日期 > 章节 `date_scope` > 不加日期。light reflection 不生成新日期参数，直接继承章节 `date_scope`；章节没有 `date_scope` 时保持无日期。
- `search_reasoning` prompt 同样注入当前日期/时区和章节 `date_scope`，避免 reflection 重写 query 时脱离时间约束。
- `search` action 的日期最终进入 Python search router 的搜索请求；`fetch_url` action 不传日期，只保留抓取来源的 `publishedDate/timeFilter` 元数据。
- WebFetch 合并/正文补齐后，按有效 `dateScope` 与合并后的 `publishedDate` 计算 `dateScopeMatch`：范围内 `inside`、范围外 `outside`、未知 `unknown`；没有日期范围时为 `null`。

## 7. Provider 解析细节

### 7.1 Tavily

请求：

- `include_favicon=true`（已有）
- `include_images=includeImages`
- `start_date` / `end_date`：仅在模型传入对应日期时发送
- 不请求 `include_raw_content`；`content` 继续作为 snippet 来源，避免默认拉全文

解析：

- `title` → title
- `url` → url
- `content` → snippet
- `favicon` → faviconUrl
- `published_date` / `publishedDate` → publishedDate
- `author` → author
- `images[]` 或 hit 内 `images[]` → images

日期范围：传了日期时 `mode=provider`。

### 7.2 Exa

请求：

- `favicon` 已有结果字段
- `startPublishedDate/endPublishedDate`：仅在模型传入对应日期时发送
- `contents.imageLinks/richImageLinks` 需要在 `contents` 中请求

解析：

- `title/url/text/summary`
- `favicon`
- `publishedDate`
- `author`
- `imageLinks/richImageLinks`

日期范围：传了日期时 `mode=provider`。`contents.text` 当前已请求 2000 字符，只截为 snippet 给模型，不把整段正文塞进模型；需要原文时由模型对选中的 URL 调 `WebFetch`。

### 7.3 Brave

请求：

- `freshness=YYYY-MM-DDtoYYYY-MM-DD`：双边日期时使用
- 只有单边日期且当前 endpoint 不支持时，退到 query 日期短语
- `extra_snippets=true` 本计划不开，避免 token 膨胀

解析：

- `title/url/description`
- `meta_url.favicon`
- `page_age` 或 `age` → publishedDate（若字段存在）
- author 通常无，写 `unknown`

日期范围：双边日期 `mode=provider`，单边退到 `mode=query`。图片：favicon 已有；图片搜索不接。

### 7.4 Firecrawl

请求：

- 当前 endpoint 支持时用 `tbs=cdr:1,cd_min:...,cd_max:...`；否则 query 追加日期短语
- `sources:["images"]` 仅当 `include_images=true`

解析：

- `title/url/description`
- metadata 中 `publishedDate/author/favicon/sourceURL`
- 图片结果字段按实际响应兼容解析

日期范围优先 `mode=provider`，不支持则 `mode=query`。

### 7.5 LangSearch / AnySearch / Diffbot / DDGS / Bing / Jina / Sogou / Serper / Grok / GPT / MCP

- 统一从响应中尽量解析 `publishedDate/author/faviconUrl`。
- 没有就写 `unknown`，不要伪造。
- 能原生传精确日期或精确匹配相对窗口的，标 `mode=provider`；只能拼 query 的标 `mode=query`；完全不能表达的标 `mode=unsupported`。
- 图片只解析 favicon 或结果里明确给出的图片 URL；没有就 `imageResult.applied=false`。

## 8. WebFetch 元数据补全

WebSearch 负责“找候选 + 返回 snippet”，WebFetch 负责对选中的 URL 抓取正文和抽取结果；不把每条搜索结果默认抓成全文。

本计划只补三项：`publishedDate`、`author`、`title`。

### 8.1 数据来源

- Exa Contents：已有 `author/publishedDate`，保留并规范化。
- Firecrawl Scrape：从 `data.metadata` 中取 `title`、`author`、`publishedDate`、`sourceURL`。
- Tavily Extract：从 result 中取 `title`；若有 `publishedDate/author` 则保留。
- Diffbot / AnySearch / Jina：有则取，无则写 `unknown`。

### 8.2 Java WebFetch 结果

`WebFetchTool` 继续把 metadata 作为结构化字段给模型；前端展示不改，仍只显示“阅读 域名 + 耗时”。

### 8.3 Python DeepSearch WebFetch 元数据回填

- DeepSearch 的 `_enrich_search_docs`、`_merge_fetched_content`、`UrlFetchCache` 和文档抓取 provider 同样解析 `publishedDate/author/faviconUrl/title`。
- 合并时以搜索结果的 `Doc.data` 为基础，WebFetch 返回的 `Doc.data` 只补缺失字段：
  - 缺失 `publishedDate` 时用抓取结果补；
  - 缺失 `author` 时用抓取结果补；
  - 缺失 `faviconUrl` 时用抓取结果补；
  - `title` 为空时用抓取结果补。
- **不能覆盖搜索 action 原来的 `timeFilter`**；`timeFilter` 描述的是这次搜索是否真正按日期过滤，WebFetch 没有这个语义。
- 合并后统一归一化：`publishedDate` ISO 或 `unknown`，`author` 缺失写 `unknown`，`faviconUrl` 缺失为 `null`。
- 合并后根据有效 `dateScope` 与 `publishedDate` 计算 `dateScopeMatch`：
  - `inside`：发布日期在范围内；
  - `outside`：发布日期明确在范围外；
  - `unknown`：没有可解析的发布日期；
  - 没有日期范围时为 `null`。
- 抓回来源采用“保留但标注”，不直接删除：`inside` 可作为范围内证据；`outside` 只能作为背景资料并明确标注超出范围；`unknown` 不能声称在范围内或属于近期。

## 9. 前端改造

### 9.1 `rows.ts`

`web_search.hits[]` 增加：

- `publishedDate?: string`
- `imageUrls?: string[]`
- `faviconUrl?: string`

### 9.2 `WebSearchToolCall.tsx`

- favicon 优先 `hit.faviconUrl`，失败回退 `/api/agent/favicon?domain=...`。
- 标题链接与域名保持现状。
- 有有效发布时间时显示小日期标签。
- `imageUrls` 有值时显示最多 3 个缩略图，点击新标签打开原图；默认无图片时不显示。

### 9.3 DeepSearch 来源卡片

- `MESSAGE.Doc` 增加可选字段：`publishedDate`、`faviconUrl`、`author`；DeepSearch 阶段事件 payload 必须把后端这些字段透传到前端。
- `DeepSearchCardItem` 增加 `faviconUrl?: string`、`publishedDate?: string`。
- `normalizeDeepSearchDocs()` / `buildDeepSearchResultItems()` 透传 `faviconUrl`、`publishedDate`，不要只保留 `link/title/content`。
- `SearchListRenderer` 复用 WebSearch 的 favicon 逻辑：优先 `faviconUrl`，失败回退 `/api/agent/favicon?domain=...`，再失败显示域名首字母。
- 有有效 `publishedDate` 时显示很短的日期/年份标签；`author`、`score`、`timeFilter` 不进入一级来源卡片。
- DeepSearch 报告里的 Sources 段短年份由 Python 报告生成层处理，和来源卡片是两条展示链路。

### 9.4 不动的部分

- 不改 JSON 高亮代码块。
- 不展开 author、score、timeFilter、imageResult 到一级展示。
- 不改 WebFetch 卡片形态。

## 10. 测试计划

### 10.1 Java

新增/扩展：

- `SearchProviderCapabilities` / 等价能力表：集中声明时间、图片、favicon、author、publishedDate 能力。
- `UrlIdentity` 归一化工具：生成 `normalizedUrl` 和去重 key。
- `WebSearchFaviconFieldTest`：改为覆盖完整元数据字段。
- `WebSearchDateRangeTest`：schema 只暴露 `start_date/end_date`、日期校验、Tavily/Exa/Brave/Firecrawl 映射、相对窗口匹配、query/unsupported 回退。
- `WebSearchToolDescriptionTest`：描述包含当前日期/时区和精确日期入参，不包含“时间筛选是尽力而为”的冗长说明。
- `ToolObservationFormatterTest`：WebSearch 模型文本只投影必要字段；`timeFilter/imageResult` 顶层一次；每条 hit 不重复，不泄露 favicon/canonicalUrl。
- `WebSearchImageTest`：`include_images=true` 时 Tavily/Exa/Firecrawl 图片 URL 解析；默认关闭。
- `ToolDisplayProjectorTest`：投影 `publishedDate/imageUrls/faviconUrl`，不泄露 author/timeFilter。
- `WebSearchToolQueryValidationTest`：非法日期、`start_date > end_date`、域名过滤互斥校验。
- Provider 精确日期实测记录：按 4.6 对 Tavily/Exa/Brave/Firecrawl/Jina/Diffbot/AnySearch 等真实 endpoint 验证，结果回填能力矩阵。

### 10.2 Python

- Tavily/Exa/Firecrawl provider 单测：请求参数与 `Doc.data` 元数据。
- WebSearch 日期范围单测：`start_date/end_date` 映射、fallback 后 `timeFilter` 的 provider/query/unsupported 语义。
- DeepSearch 大纲单测：prompt 注入当前日期/时区；用户明确指定时间范围时才生成 search action 的 `start_date/end_date`，未指定时不生成；章节 `date_scope` 正确生成。
- DeepSearch research action 校验单测：`search` action 日期合法、`fetch_url` 不允许带日期、`start_date <= end_date`。
- DeepSearch reviewer 继承单测：新增 search action 默认继承章节 `date_scope`；显式覆盖必须在 `date_scope` 内，越界拒绝。
- DeepSearch 搜索链路单测：search action 日期进入 Python search router，`Doc.data.timeFilter` 正确落账；DeepSearch 不请求图片。
- DeepSearch light reflection 单测：`rewrite_query` 走统一搜索执行函数并继承章节 `date_scope`，不能绕过日期范围。
- DeepSearch WebFetch 元数据合并单测：搜索 `Doc.data` 的 `timeFilter/publishedDate/author/faviconUrl` 不被覆盖；抓取结果只补缺失字段。
- DeepSearch 日期归属单测：根据有效 `dateScope` 和合并后的 `publishedDate` 计算 `dateScopeMatch` 为 `inside/outside/unknown/null`。
- 统一 `normalize_doc()` 单测：元数据不丢、未知字段为 `unknown`。
- DeepSearch source ledger 单测：publishedDate/author/favicon/images/timeFilter 落到记录和报告证据。
- web_fetch provider 单测：Exa/Firecrawl/Tavily 的 `publishedDate/author/title`。
- Sources 段单测：标题带短年份，`publishedDate=unknown` 时不伪造年份。
- 直接 WebSearch 不默认返回全文：provider 返回长正文时只保留 snippet，需要原文走 WebFetch；DeepSearch 内部仍可按 `_enrich_search_docs` 补齐正文。

### 10.3 前端

- `rows.test.ts`：新增字段白名单。
- `toolRegistry.test.ts`：WebSearch 卡片显示日期标签和缩略图，默认不显示图片。
- `WebSearchToolCall.test.tsx`：favicon 优先 provider URL，失败回退后端，再失败回退首字母。
- `deepSearch.test.ts`：`MESSAGE.Doc` → `DeepSearchCardItem` 透传 `faviconUrl/publishedDate`。
- `SearchListRenderer.test.tsx`：DeepSearch 来源卡片显示 favicon 回退和短日期标签，不展示 author/timeFilter。

## 11. 执行顺序

1. **定义统一协议**：Java `SearchHit/SearchRequest` + Python `Doc.data/ResearchAction/ChapterState` + provider 能力矩阵 + URL 归一化规则。
2. **Java WebSearch provider 全量改造**：精确日期范围 + 元数据 + 图片可选。
3. **Java display projector / 前端卡片**：WebSearch 卡片 + DeepSearch 来源卡片的 favicon/日期透传与展示。
4. **Python WebSearch provider 改造**：与 Java 同协议，补 favicon、日期范围、图片、元数据。
5. **DeepSearch 接入**：大纲生成 search action 日期、章节 `date_scope`、reviewer + light reflection 统一继承、越界校验、WebFetch 元数据合并、`dateScopeMatch` 与报告证据。
6. **WebFetch 元数据补全**：Java 与 Python DeepSearch 只补 `publishedDate/author/title`。
7. **测试与文档同步**：跑定向测试 + 文档检查。

## 12. 验证命令

```powershell
mvn -q -o -pl Cute-agent-domain -am "-Dskip.tests=false" "-Dtest=WebSearchFaviconFieldTest,WebSearchDateRangeTest,WebSearchToolDescriptionTest,ToolObservationFormatterTest,WebSearchImageTest,ToolDisplayProjectorTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -q -o -pl Cute-agent-app -am "-Dskip.tests=false" "-Dtest=ShellAndWebSearchToolTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
cd ui
pnpm exec vitest run src/conversation/protocol/rows.test.ts src/conversation/render/toolCardModel.test.ts src/utils/deepSearch.test.ts src/components/ActionPanel/SearchListRenderer.test.tsx src/components/Dialogue/tools
pnpm exec tsc -b
pnpm exec eslint src/components/Dialogue/tools/WebSearchToolCall.tsx src/conversation/protocol/rows.ts src/utils/deepSearch.ts src/components/ActionPanel/SearchListRenderer.tsx
cd ..
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 13. 风险与边界

- **模型算相对日期可能差一天**：工具描述必须给当前日期和时区；日期边界统一按包含当天计算。
- **DeepSearch 不做顶层日期兜底**：依赖用户 query 保留明确时间要求；调用方概括 query 时不能丢掉时间条件。
- **DeepSearch 大纲可能漏生成或编日期**：大纲 prompt 必须注入当前日期/时区，只有用户明确指定时才生成日期，结构化 schema 校验格式与边界。
- **DeepSearch 后续补搜可能越界**：章节 `date_scope` 是硬边界，reviewer 新增搜索默认继承，显式覆盖只能在范围内。
- **Light reflection 可能绕过日期范围**：所有搜索入口必须走统一执行函数，`rewrite_query` 继承章节 `date_scope`。
- **WebFetch 抓回来源可能超范围**：采用“保留但标注”，`dateScopeMatch=outside/unknown` 不得当作范围内证据或近期资料。
- **Provider 精确日期能力可能被高估**：按 4.6 用真实 provider 实测，忽略参数的必须降级到 query/unsupported。
- **精确日期不是所有 provider 都支持**：必须在 `timeFilter` 里区分 provider/query/unsupported，不能假装全部硬过滤。
- **fallback 不能放宽日期语义**：最终 `timeFilter` 必须描述最终产出结果的 provider，而不是曾经尝试过的 provider。
- **WebSearch 默认不返回全文**：snippet 只做相关性预览；需要原文时由模型对选中 URL 调 WebFetch。
- **canonicalUrl 不等于展示 URL**：点击和引用保留原始链接；去重和 source ledger 使用规范链接。
- **publishedDate 格式不统一**：模型可见值统一 ISO-8601；无法解析时用 `unknown`。
- **图片 URL 可能过期**：只返回 URL，不保证永久可用；模型需要下载到 workspace 才能稳定使用。
- **token 成本**：`include_images` 默认关；图片元数据最多 6 条，前端最多 3 张。
- **provider 兼容**：Firecrawl/Exa 的图片与日期参数随账户和 endpoint 能力变化，失败时降级到 query 或普通搜索并明确 `applied/mode`。
- **不要污染 publishedDate**：provider 不支持时间筛选不等于文章没有发布时间，两者必须分开表达。

## 14. 文档影响面

完成后同步：

- `docs/reference/websearch-provider-routing-contract.md`
- `docs/reference/tool-catalog.md`
- `docs/reference/api-catalog.md`
- `docs/reference/configuration-catalog.md`
- `docs/reference/test-suite-map.md`
- `docs/architecture/frontend-architecture.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/deep-research.md`
- `docs/product/feature-matrix.md`
- `docs/zcode-tool-ui/README.md`
