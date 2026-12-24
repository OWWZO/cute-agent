# Contract: 站点 API、RSS、搜索与媒体

**Base paths**:
- 站点 API：`/api/hotspot/site`
- 信息流：`/api/hotspot/feed*.xml`
- 发现与静态文件：`/api/hotspot/sitemap.xml`、`/api/hotspot/llms.txt` 等
- 媒体：`/api/hotspot/img-proxy`、`/api/hotspot/og/**`

**Auth**: 公开读接口匿名；反馈提交匿名但受限流/封禁保护  
**Reference**: AIHOT `apps/api/src/routes/site.ts`、`feeds.ts`、`static.ts`、`media.ts`、`og.ts`、`feedback.ts`

## 1. 通用约定

- 站点 API 与公开 API v1 共用同一个 `publication` 公开读取层；任何可见性、撤回、精选席位、全文许可和事件证据规则必须一致。
- 站点 API 不是对外稳定版本 API，但本计划要求其字段、排序、分页和缓存语义与 AIHOT 对齐。
- 成功 JSON 返回弱 ETag，支持 `If-None-Match` → `304`；返回 `Vary: Accept-Encoding`。
- 错误格式与公开 API 相同：`application/problem+json`，包含 `type`、`title`、`status`、`detail`、`code`、`requestId`。
- 站点 API 对未知查询参数宽容（忽略），但含 NUL 返回 `400`；公开 API v1 仍使用严格解析。
- 所有公开读接口不触发模型调用；搜索结果只来自 `hotspot_search_document` 与当前公开投影。

## 2. 站点 API

### 2.1 元信息与站点数据

| 端点 | 参数 | 响应 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/site/meta` | 无 | `{ changelogVersion }` | `public, max-age=60, s-maxage=60` |
| `GET /api/hotspot/site/contact` | 无 | `{ wechatQr, feishuQr, makerAvatar }` | `public, max-age=300, s-maxage=300` |
| `GET /api/hotspot/site/changelog` | 无 | `{ latestVersion, releases[] }`，`releases` 按时间倒序 | `public, max-age=300, s-maxage=300` |
| `GET /api/hotspot/site/stats` | 无 | 信源数、类型分布、资料数、精选数、日报数、24 小时统计、示例信源、最新精选 | `public, max-age=300, s-maxage=300` |

`releases[]` 字段：`id?`、`date`、`time`、`kind`（`更新` / `优化` / `公告` / `下线`）、`title`、`body[]`、`urgent?`、`feature?`。

### 2.2 时间线与全部动态

#### `GET /api/hotspot/site/timeline`

首页和“全部动态”时间线。

查询参数：

| 参数 | 默认 | 约束 |
|---|---|---|
| `channel` | `all` | `all` / `news` / `x` / `firstParty` |
| `category` | 空 | 站点分类 key |
| `tag` | 空 | 去空格后截断 60 字符 |
| `cursor` | 空 | 不透明分页 cursor |
| `limit` | 20 | 1～40 |

响应 `TimelineResponse`：

```json
{
  "filters": { "channel": "all", "category": null, "tag": null },
  "cards": [
    {
      "key": "card-key",
      "anchorAt": "2026-12-22T02:00:00.000Z",
      "item": {
        "id": "article-id",
        "title": "标题",
        "summary": "摘要",
        "reason": "推荐理由",
        "source": { "id": "source-id", "name": "来源" },
        "publishedAt": "2026-12-22T01:00:00.000Z",
        "timelineAt": "2026-12-22T02:00:00.000Z",
        "category": "ai-models",
        "tags": [],
        "score": 86,
        "selected": true,
        "channel": "news",
        "x": null,
        "sameEvent": null
      },
      "group": {
        "factId": "fact-public-id",
        "alsoFactIds": [],
        "additionalSourceCount": 2,
        "reportCount": 3,
        "memberIds": ["article-id"]
      },
      "developments": []
    }
  ],
  "nextCursor": null,
  "hot": [],
  "dayCounts": { "2026-12-22": 12 }
}
```

- 无筛选且无 cursor 时返回 `hot` 热点条带；有筛选时不返回 `hot`。
- 首页时间线按事件聚合，同一天同一事件只占一行；已撤回或失去公开资格的报道不出现。
- 响应头可带 `X-Accel-Expires`，与响应缓存共享同一绝对截止时间。
- 缓存：`public, max-age=60, s-maxage=60`。

#### `GET /api/hotspot/site/pool`

“全部动态”池列表，支持搜索和翻页。

查询参数：

| 参数 | 默认 | 约束 |
|---|---|---|
| `channel` | `all` | `all` / `news` / `x` / `firstParty` |
| `category` | 空 | 站点分类 key |
| `tag` | 空 | 最多 60 字符 |
| `q` | 空 | 最多 200 字符；空值不搜索 |
| `tab` | `time` | `time` / `relevance` |
| `page` | 1 | 1～50 |

响应：

- `filters`：`channel`、`category`、`tag`、`q`、`tab`
- `items[]`：`FeedItemSummary`
- `tagTopics?`：标签 → 主题 slug
- `page`、`pageCount`、`total`、`todayCount`、`freshness`

搜索过载返回 `503 temporarily_unavailable`，`Retry-After` 可取 1～10 秒；不影响普通列表。

缓存：`public, max-age=60, s-maxage=60`。

### 2.3 条目详情与导出

#### `GET /api/hotspot/site/items/{id}`

条目详情（中文/译文）。

- `id` 不符合 `^[a-zA-Z0-9_-]{1,80}$` → `404 not_found`。
- 已确认撤回或隔离信源 → `410 withdrawn`，响应 `Cache-Control: public, max-age=60, s-maxage=3600`。
- 不存在或未审核 → `404 not_found`。

响应字段：

- `ItemSummary` 全部字段；
- `publishedDay`、`x`、`sameEvent?`；
- `readingMode`：`full` / `summary-only`；
- `author`；
- `body`：`{ zh, original, zhKind, complete }`，只包含当前允许展示的一种正文；
- `outline[]`、`relatedStories[]`、`topics[]`、`tagTopics`；
- `daily`：`{ key, lead }` 或 `null`；
- `indexable`、`googleNoindex`、`markdownAvailable`；
- `group`、`developments?`、`followups?`；
- `hasTranslation`、`bodyLanguage`、`mentions[]`。

缓存：

- 内容发布时间在 24 小时内：`public, max-age=60, s-maxage=300, must-revalidate`；
- 超过 24 小时：`public, max-age=300, s-maxage=3600, must-revalidate`；
- 410 撤回：`public, max-age=60, s-maxage=3600`。

#### `GET /api/hotspot/site/items/{id}/original`

条目原文视图；只允许 editorial 来源且未撤回，规则同详情页。返回 `SiteItemDetail` 的原文版本。缓存语义同详情页。

#### `GET /api/hotspot/site/items/{id}/markdown`

导出 Markdown 附件。

- 内容不可导出 → `404 text/plain`。
- 成功响应：
  - `Content-Type: text/markdown; charset=utf-8`
  - `Content-Disposition: attachment; filename="<安全文件名>.md"`
  - `Cache-Control: public, max-age=300, s-maxage=3600, must-revalidate`
  - `X-Robots-Tag: noindex`
  - `Link: <canonical-item-url>; rel="canonical"`
- 正文必须经过与页面相同的全文许可、撤回和清洗规则。

### 2.4 事件、后续与阅读组

| 端点 | 参数 | 行为 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/site/hot` | 无 | 当前热点榜；`entries[]` 含 `rank`、`story`、`heat`、`trend`、`trendPct`、`badges`、`participantCount`、`sourceCount`、`sourceNames`、`participants`、`spark`、`summary`、`latest`、`cover` | `public, max-age=30, s-maxage=30` |
| `GET /api/hotspot/site/stories` | `page`，默认 1 | 事件归档；非法 page 返回 404；超出末页 307 到末页 | 首页 `public, max-age=60, s-maxage=300`；后续页 `60, 60` |
| `GET /api/hotspot/site/stories/{publicId}` | 无 | 事件详情；被合并 ID 返回 308 到存活事件 | `public, max-age=60, s-maxage=60` |
| `GET /api/hotspot/site/stories/{publicId}/followups` | `exclude` 逗号分隔 ID，最多 7 个 | 事件后续列表；不存在 404 | `no-store` |
| `GET /api/hotspot/site/groups/{factId}/reports` | `also`、`channel`、`category`、`tag` | 同一事实的其他公开报道 | `no-store` |
| `GET /api/hotspot/site/items/availability` | `ids` 逗号分隔，最多 500 个 | 收藏可用性；返回 `public` / `summary-only` / `unavailable`、当前标题摘要和来源名 | `no-store` |

`StoryDetail` 字段与公开 API 基本一致，站点版额外提供：

- `excerpt`、`whyHot`（48h 参与者、6h 新参与者、24h 报道数、观测完整性、排名）；
- `developments[]`、`officialReports[]`、`timeline[]`、`heat[]`、`related[]`、`topics[]`、`mentions[]`。

### 2.5 主题与搜索建议

| 端点 | 参数 | 响应 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/site/topics` | 无 | `{ groups[], topics[] }`；主题含 `slug`、`name`、`group`、`definition`、`brand`、`total`、`recent`、`indexable`、`latest` | `public, max-age=300, s-maxage=300` |
| `GET /api/hotspot/site/topics/{slug}` | `page`，默认 1 | 主题页；不存在 404；超出末页 307 到末页 | 第 1 页 `public, max-age=300, s-maxage=3600`；后续页 `60, 300` |
| `GET /api/hotspot/site/search/suggestions` | 无 | `{ topics[], hot[] }`，供搜索框建议 | `public, max-age=30, s-maxage=30, must-revalidate` |

主题页响应：`topic`（含 `groupName`、`poolTotal`）、`modules`、`items[]`、`rows?`、`tagTopics?`、`page`、`pageCount`、`pageSize`。

### 2.6 报告

| 端点 | 参数 | 响应 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/site/reports/{kind}` | `kind` = `daily` / `weekly` / `monthly` | `{ kind, items[] }`，按 `key` 倒序 | `public, max-age=60, s-maxage=60` |
| `GET /api/hotspot/site/reports/{kind}/latest-page` | 无 | `{ index[], report }`，一次请求拿到归档选择器与最新报告 | `public, max-age=60, s-maxage=60` |
| `GET /api/hotspot/site/reports/{kind}/navigation/{key}` | 合法 key | `{ items[] }` 归档导航 | `public, max-age=60, s-maxage=60` |
| `GET /api/hotspot/site/reports/daily/months/{month}` | `YYYY-MM` | `{ items[] }` 某月日报列表 | `public, max-age=60, s-maxage=60` |
| `GET /api/hotspot/site/reports/{kind}/{key}` | 合法 key | `ReportDetail` | 生成 24h 内 `public, max-age=120, s-maxage=300, must-revalidate`；超过 24h `public, max-age=300, s-maxage=3600, must-revalidate` |

`ReportDetail` 字段：

- `kind`、`key`、`issueNumber`、`title`、`generatedAt`、`windowStart?`、`windowEnd?`
- `lead`、`leadItemId`、`overview`、`highlights[]`
- `sections[]`：`key?`、`label`、`summary`、`items[]`
- `flashes[]`、`cover`、`metrics`、`readingMinutes`、`prev`、`next`、`mentions[]`
- 每条 `ReportCitation`：`itemId`、`title`、`summary`、`sourceId?`、`sourceName`、`sourceUrl`、`sourceIconUrl`、`firstParty`、`publishedAt`、`available`、`otherSources?`、`storyId?`、`related?`、`followUp?`

报告中的撤回引用必须移除或 `available: false`，不得把撤回正文继续作为内容下发。

### 2.7 反馈

#### `POST /api/hotspot/site/feedback`

`multipart/form-data`，字段：

| 字段 | 约束 |
|---|---|
| `content` | 必填，去空格后 2～5000 字符 |
| `email` | 可选，≤200 字符且格式合法 |
| `pageUrl` | 可选，站内路径或 `http(s)` URL，最多 500 字符；危险协议丢弃但保留反馈 |
| `screenshot` | 可选，PNG/JPEG/WebP/GIF，最大 8 MiB，必须真实可解码 |

行为：

- 成功：`201 { "id": 123 }`，`Cache-Control: no-store`；
- 同内容重试幂等，返回同一 ID；
- 按来源（IP + UA 家族的 HMAC）和网络限流；不同来源每小时最多 3 条、最多 20 次尝试；
- 被封禁：`403 forbidden` 或 `429 rate_limited` + `Retry-After`；
- 图片不信任客户端 MIME，按文件头识别并完整解码；
- 原始 IP 不落库，只存不可逆 HMAC。

## 3. RSS 信息流

### 3.1 路由

| 端点 | 内容 | 条数 |
|---|---|---:|
| `GET /api/hotspot/feed.xml` | 最新精选摘要 | 50 |
| `GET /api/hotspot/feed/full.xml` | 精选全文；仅允许转载的信源附全文，其余摘要 | 50 |
| `GET /api/hotspot/feed/all.xml` | 最近 7 天全部公开动态，按发布时间倒序 | 50 |
| `GET /api/hotspot/feed/daily.xml` | 最近日报 | 30 期 |
| `GET /api/hotspot/feed/weekly.xml` | 最近周报 | 12 期 |
| `GET /api/hotspot/feed/monthly.xml` | 最近月报 | 12 期 |
| `GET /api/hotspot/feed/category/{slug}.xml` | 指定公开分类的精选 | 50 |
| `GET /api/hotspot/feed/full/category/{slug}.xml` | 指定公开分类的精选全文 | 50 |

分类 slug 只接受公开分类 key；非法或缺少 `.xml` 返回 `404 text/plain`。

### 3.2 XML 契约

- RSS 2.0，`xmlns:atom="http://www.w3.org/2005/Atom"`、`xmlns:content="http://purl.org/rss/1.0/modules/content/"`。
- `<channel>` 包含 `title`、`link`、`description`、`language`、`atom:link rel="self"`、`ttl`、`generator`。
- 条目 `<guid isPermaLink="false">` 使用稳定 article id；`<link>` 指向站内页面；`<pubDate>` 使用原文发布时间，未知则不填。
- 摘要 feed 永不输出 `content:encoded`；全文 feed 只对 `syndicate_fulltext = 1` 且 `body_mode = 'full'` 的信源输出正文。
- 撤回、未发布、摘要受限内容不出现在 feed；报告引用撤回条目时同步移除。
- 成功响应：`Content-Type: application/rss+xml; charset=utf-8`，`Cache-Control: public, max-age=300, s-maxage=300, must-revalidate`，弱 ETag，`Vary: Accept-Encoding`。
- 不发送 CORS 头；`OPTIONS` 返回 `204` + `Allow: GET, HEAD, OPTIONS`。
- 生成失败：`503 text/plain` + `Retry-After: 60` + `Cache-Control: no-store`。

## 4. 发现文件与静态入口

| 端点 | 说明 | 缓存 |
|---|---|---|
| `GET /api/hotspot/sitemap.xml` | sitemap 索引 | 按剩余有效期 `public, max-age=0, s-maxage=<remaining>, must-revalidate`；无剩余则 `no-store` |
| `GET /api/hotspot/sitemaps/{file}` | 分片 sitemap | 同上 |
| `GET /api/hotspot/llms.txt` | 给 Agent 的站点说明 | `public, max-age=300, must-revalidate` |
| `GET /api/hotspot/robots.txt` | 爬虫规则，包含 sitemap 地址 | `public, max-age=3600` |
| `GET /api/hotspot/openapi-v1.json` | 公开 API v1 OpenAPI 3.1 文档 | `public, max-age=300, must-revalidate` |
| `GET /api/hotspot/manifest.webmanifest` | 站点 manifest | `public, max-age=2592000, stale-while-revalidate=604800` |
| `GET /api/hotspot/contact/{file}` | 关于页联系二维码/头像，文件名白名单 | 带 hash 文件名 `immutable`，否则 `max-age=3600` |

规则：

- `llms.txt`、`openapi-v1.json` 中的地址必须使用 `/api/hotspot/**` 和 `/hotspot/**` 前缀。
- `robots.txt` 允许 `/api/hotspot/v1/`、`/api/hotspot/mcp`，禁止 `/api/hotspot/admin/`、`/api/hotspot/ingest/`、`/workspace/hotspot/`、`/hotspot/starred`、`/hotspot/feedback`。
- sitemap 只包含可索引公开页：首页、列表、事件（来源数 ≥ 2）、主题、可索引条目、报告、关于等；撤回和不索引内容立即移除。
- 静态文件缺失返回 `404 text/plain`；sitemap 生成失败返回 `503` + `Retry-After: 300` + `no-store`。

## 5. 媒体代理与分享图

### 5.1 签名图片代理

`GET /api/hotspot/img-proxy?u=<url>&mode=<mode>&exp=<unix-seconds>&sig=<hex>`

- 签名：`hex(HMAC-SHA256(IMG_PROXY_SIGN_SECRET, "<u>|<mode>|<exp>"))` 取前 16 位；兼容旧版完整长度签名；
- 有效期窗口 30 天；只服务本站签发的 URL；
- `mode`：`avatar-48`、`avatar`、`card`、`thumb`、`reading`、`full`、`image-1200`，以及视频模式 `gif-video`、`x-video`；`-avif` 后缀为兼容入口；
- 先验签、再查撤回、再读缓存/回源；任何失败不得绕过签名；
- 重复参数、缺参、坏 URL → `400`；签名错误/过期 → `403`；已撤回 → `410 no-store`；上游不可用 → `502`，失败缓存按错误类型；
- 缓存头按绝对 `exp` 计算剩余 TTL：`public, max-age=<remaining>, s-maxage=<remaining>`，最长 30 天；
- 视频支持单段 `Range` 请求，返回 `206` / `416`，带 `Accept-Ranges: bytes`；
- 响应头：`X-Content-Type-Options: nosniff`、`Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; sandbox`、`X-Img-Proxy-Sig: valid|invalid|expired|revoked`；
- 支持 `ETag`、`If-None-Match` → `304`；
- 上游并发/流量预算耗尽 → `503` + `Retry-After: 60`；
- 磁盘缓存 7 天、总软上限 4 GiB；Nginx 可用 `X-Accel-Redirect` 零拷贝。

Windows 首版支持 JPEG/PNG/WebP 读取、缩放、缓存和透传；AVIF/动图转码在 Linux 检测到 `vips`/`ffmpeg` 后启用，不可用时自动降级，不阻塞主流程。

### 5.2 分享图 / OG / 海报

| 端点 | 尺寸 | 说明 |
|---|---|---|
| `GET /api/hotspot/og/site.png` | 1200×630 | 站点默认分享图 |
| `GET /api/hotspot/og/pages/{name}.png` | 1200×630 | 静态页分享图 |
| `GET /api/hotspot/og/items/{id}.png` | 1200×630 | 条目分享图 |
| `GET /api/hotspot/og/posters/{id}.png` | 1080×1440 | 手机分享海报 |
| `GET /api/hotspot/og/reports/{kind}/{key}.png` | 1200×630 | 报告分享图 |
| `GET /api/hotspot/og/topics/{slug}.png` | 1200×630 | 主题分享图 |
| `GET /api/hotspot/og/stories/{publicId}.png` | 1200×630 | 事件分享图 |

规则：

- 只对公开内容生成；不存在或已撤回返回 `404`（或事件合并返回 308）；
- 响应 `image/png`、强 ETag、`If-None-Match` → `304`；
- 内容图默认 `public, max-age=300, s-maxage=3600, must-revalidate`；超过 24 小时的历史内容 `public, max-age=300, s-maxage=604800, must-revalidate`；
- 品牌图 `max-age=86400`；
- 渲染并发上限 3，内存 LRU 最多 400 张 / 32 MiB；磁盘缓存同样受 7 天和 4 GiB 约束；
- 撤回/人工更正必须按精确 URL 失效并清除缓存。

## 6. 搜索与并发隔离

- 搜索文档写入 `hotspot_search_document`，查询前先按 `hotspot_publication` 当前公开范围过滤。
- 中文使用 MySQL `FULLTEXT ... WITH PARSER ngram`；英文/数字按原词匹配；标题权重 3、摘要权重 2、正文权重 1。
- 支持实体别名扩展；结果按相关度、时间、article id 稳定排序。
- 搜索并发信号量：最多 4 个并发、8 个排队；超过排队上限立即返回 `503 temporarily_unavailable` + `Retry-After`。
- 普通列表/详情不受搜索信号量影响；搜索过载只影响带 `q` 的请求。

