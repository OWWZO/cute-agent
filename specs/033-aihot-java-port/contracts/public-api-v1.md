# Contract: 公开 API v1

**Base path**: `/api/hotspot/v1`  
**Auth**: 匿名只读；不读取 Cookie，不要求 API Key  
**Reference**: AIHOT `apps/api/src/routes/v1.ts`、`packages/backend/src/publication/v1.ts`、`site/public/openapi-v1.json`  
**Related data model**: [../data-model.md](../data-model.md)

## 1. 通用约定

### 1.1 方法与 CORS

- 仅允许 `GET`、`HEAD`、`OPTIONS`。
- 其他方法返回 `405 application/problem+json`，`Allow: GET, HEAD, OPTIONS`。
- `OPTIONS` 返回 `204`，`Cache-Control: public, max-age=86400`。
- CORS 与 AIHOT 一致：
  - `Access-Control-Allow-Origin: *`
  - `Access-Control-Allow-Methods: GET, HEAD, OPTIONS`
  - `Access-Control-Allow-Headers: Accept, If-None-Match, If-Modified-Since`
  - `Access-Control-Expose-Headers: ETag, Last-Modified, Retry-After, X-Request-Id, Link`
  - `Access-Control-Max-Age: 86400`

### 1.2 查询参数

- 严格解析：只接受本节列出的参数；未知参数、重复参数、含 NUL 的参数返回 `400 invalid_request`。
- 枚举值大小写敏感，非法值返回 `400 invalid_request`。
- `limit` 必须是范围内的整数；非法值返回 `400 invalid_request`。
- `cursor` 是不透明 token，客户端不得解析或自行构造；不属于当前查询的 cursor 返回 `400 invalid_cursor`。

### 1.3 错误格式

所有错误返回 `Content-Type: application/problem+json`：

```json
{
  "type": "/problems/invalid-request",
  "title": "Bad request",
  "status": 400,
  "detail": "q must contain 2 to 200 characters.",
  "code": "invalid_request",
  "requestId": "…",
  "retryAfter": 30
}
```

固定错误码：

| HTTP | `code` | 场景 |
|---:|---|---|
| 400 | `invalid_request` | 参数缺失、非法、重复或未知 |
| 400 | `invalid_cursor` | cursor 格式错误或与当前查询不匹配 |
| 404 | `not_found` | 事件、报告或路径不存在 |
| 405 | `method_not_allowed` | 非只读方法 |
| 409 | `snapshot_required` | 缺少或无效的同步 cursor |
| 503 | `temporarily_unavailable` | 搜索容量耗尽或服务暂不可用 |

错误响应默认 `Cache-Control: no-store`；带 `retryAfter` 时同时返回 `Retry-After` 响应头。

### 1.4 ETag 与缓存

- 所有成功 JSON 响应返回弱 ETag：`W/"<prefix>-<sha256 前 16 位>"`。
- 请求带 `If-None-Match` 且匹配时返回 `304`，空响应体。
- 成功响应返回 `Vary: Accept-Encoding`。
- 每个端点的 `Cache-Control` 按下表固定；响应缓存必须重算剩余 TTL，不得把旧内容寿命延长。
- 响应压缩支持 Gzip；Brotli 可用时优先，保留 Gzip 降级。

### 1.5 公开读取规则

- 所有端点只读取 `hotspot_publication` 的公开投影，不现场触发模型、归组、热度计算或报告生成。
- 撤回内容在所有出口不可见；`summary-only` 不返回全文；报告中的撤回引文移除或标记不可用，不继续作为正文内容展示。
- `selected` 模式只返回精选席位；`all` 模式返回公开动态池，并按 `browseFloor` 过滤（未评分资料保留）。
- 旧文 48 小时归档规则和 `backfill` 规则与 AIHOT 一致。

## 2. 端点

### 2.1 `GET /api/hotspot/v1/items`

最近公开条目列表。

查询参数：

| 参数 | 类型/默认 | 约束 |
|---|---|---|
| `mode` | `selected` / `all`，默认 `selected` | 精选或全部公开动态 |
| `window` | `24h` / `7d`，默认 `7d` | 滚动时间窗 |
| `by` | `timeline` / `published`，默认 `timeline` | 时间口径与排序 |
| `category` | 公开分类 key，可空 | 只接受 `PUBLIC_API_CATEGORY_KEYS` |
| `q` | 字符串，可空 | 2～200 字符；搜索标题、摘要、正文 |
| `limit` | 整数，默认 50 | 1～100 |
| `cursor` | 不透明字符串，可空 | 必须属于当前查询 |

响应：

```json
{
  "schemaVersion": 1,
  "query": {
    "mode": "selected",
    "category": null,
    "window": "7d",
    "q": null,
    "by": "timeline",
    "ordering": "timelineDesc"
  },
  "items": [
    {
      "id": "article-id",
      "title": "中文标题",
      "originalTitle": "Original title",
      "summary": "答案先行摘要",
      "source": { "name": "公开来源名" },
      "links": {
        "aihot": "https://site/hotspot/items/article-id",
        "original": "https://source.example/article"
      },
      "publishedAt": "2026-12-22T01:00:00.000Z",
      "discoveredAt": "2026-12-22T01:05:00.000Z",
      "category": "ai-models",
      "score": 86,
      "selected": true,
      "reason": "推荐理由",
      "attribution": { "name": "AI热点", "url": "https://site/hotspot/items/article-id" }
    }
  ],
  "page": { "count": 1, "hasMore": false, "nextCursor": null }
}
```

缓存：`public, max-age=60, s-maxage=60, must-revalidate`。

错误：

- `q` 不在 2～200 字符 → `400 invalid_request`
- `cursor` 与查询条件不匹配，或滚动窗口已越过 cursor → `400 invalid_cursor`
- 搜索并发过载 → `503 temporarily_unavailable` + `Retry-After`

说明：公开 API 不提供 `GET /items/{id}` 单篇正文端点；条目详情走站点 API。

### 2.2 `GET /api/hotspot/v1/hot-topics`

当前热点榜 Top 10。不返回内部热度数值。

响应：

```json
{
  "schemaVersion": 1,
  "count": 1,
  "items": [
    {
      "rank": 1,
      "id": "representative-article-id-or-story-public-id",
      "storyPublicId": "uuid",
      "title": "事件标题",
      "source": { "name": "代表来源" },
      "links": {
        "aihot": "https://site/hotspot/items/article-id",
        "original": "https://source.example/article",
        "story": "https://site/hotspot/story/uuid"
      },
      "sourceCount": 3,
      "signalCount": 1,
      "participantCount": 4,
      "sourceNames": ["来源 A", "来源 B", "来源 C"],
      "latestAt": "2026-12-22T02:00:00.000Z"
    }
  ]
}
```

缓存：`public, max-age=60, s-maxage=60, must-revalidate`。

### 2.3 `GET /api/hotspot/v1/stories/{publicId}`

事件详情，包含报道时间线、综述和关联事件。

路径参数：`publicId` 长度 ≤ 128，只能来自 `hot-topics` 的 `storyPublicId` 或事件关联。

行为：

- 若 `publicId` 是被合并事件的旧 ID，返回 `308`，`Location: /api/hotspot/v1/stories/{survivor}`；
- 不存在或不可公开 → `404 not_found`。

响应：

```json
{
  "schemaVersion": 1,
  "story": {
    "publicId": "uuid",
    "title": "事件标题",
    "status": "active",
    "sourceCount": 3,
    "reportCount": 5,
    "firstReportAt": "2026-12-20T01:00:00.000Z",
    "latestAt": "2026-12-22T02:00:00.000Z",
    "latest": "最新进展",
    "digest": "AI 综述",
    "digestUpdatedAt": "2026-12-22T02:10:00.000Z",
    "links": { "aihot": "https://site/hotspot/story/uuid" },
    "reports": [
      {
        "id": "article-id",
        "title": "报道标题",
        "summary": "摘要",
        "source": { "id": "source-id", "name": "来源", "firstParty": true },
        "publishedAt": "2026-12-22T01:00:00.000Z",
        "links": {
          "aihot": "https://site/hotspot/items/article-id",
          "original": "https://source.example/article"
        }
      }
    ],
    "storyline": [],
    "related": []
  }
}
```

缓存：`public, max-age=60, s-maxage=60, must-revalidate`。

### 2.4 日报

| 端点 | 参数 | 说明 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/v1/dailies` | `limit` 1～180，默认 30 | 日报索引，按日期倒序 | `public, max-age=60, s-maxage=60, must-revalidate` |
| `GET /api/hotspot/v1/dailies/latest` | 无 | 最新一期；不存在返回 404 | 同上 |
| `GET /api/hotspot/v1/dailies/{date}` | `date` 为真实 `YYYY-MM-DD` | 指定日期；不存在返回 404，不替换为其他日期 | `public, max-age=300, s-maxage=3600, must-revalidate` |

索引响应：

```json
{
  "schemaVersion": 1,
  "count": 1,
  "items": [
    {
      "date": "2026-12-22",
      "generatedAt": "2026-12-22T00:05:00.000Z",
      "leadTitle": "今日头条",
      "leadParagraph": "导语",
      "links": { "aihot": "https://site/hotspot/daily/2026-12-22" },
      "attribution": { "name": "AI热点", "url": "https://site/hotspot/daily/2026-12-22" }
    }
  ]
}
```

详情响应：

```json
{
  "schemaVersion": 1,
  "report": {
    "date": "2026-12-22",
    "generatedAt": "2026-12-22T00:05:00.000Z",
    "windowStart": "2026-12-21T00:00:00.000Z",
    "windowEnd": "2026-12-22T00:00:00.000Z",
    "links": { "aihot": "https://site/hotspot/daily/2026-12-22" },
    "attribution": { "name": "AI热点", "url": "https://site/hotspot/daily/2026-12-22" },
    "lead": { "title": "今日头条", "leadParagraph": "导语" },
    "sections": [
      {
        "label": "模型与产品",
        "items": [
          {
            "id": "article-id",
            "title": "条目标题",
            "summary": "摘要",
            "source": { "id": "source-id", "name": "来源" },
            "links": {
              "aihot": "https://site/hotspot/items/article-id",
              "original": "https://source.example/article"
            },
            "attribution": { "name": "AI热点", "url": "https://site/hotspot/items/article-id" }
          }
        ]
      }
    ],
    "flashes": [],
    "highlights": []
  }
}
```

### 2.5 周报与月报

周报：

| 端点 | 参数 | 说明 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/v1/weeklies` | `limit` 1～60，默认 12 | 周报索引 | `public, max-age=300, s-maxage=600, must-revalidate` |
| `GET /api/hotspot/v1/weeklies/latest` | 无 | 最新周报 | 同上 |
| `GET /api/hotspot/v1/weeklies/{week}` | 真实 ISO 周，如 `2026-W39` | 指定周报 | `public, max-age=300, s-maxage=3600, must-revalidate` |

月报：

| 端点 | 参数 | 说明 | 缓存 |
|---|---|---|---|
| `GET /api/hotspot/v1/monthlies` | `limit` 1～60，默认 12 | 月报索引 | `public, max-age=300, s-maxage=600, must-revalidate` |
| `GET /api/hotspot/v1/monthlies/latest` | 无 | 最新月报 | 同上 |
| `GET /api/hotspot/v1/monthlies/{month}` | 真实 `YYYY-MM` | 指定月报 | `public, max-age=300, s-maxage=3600, must-revalidate` |

索引项字段：`week` 或 `month`、`periodStart`、`periodEnd`、`generatedAt`、`headline`、`links`、`attribution`。

详情响应 `report` 字段：

- `week` 或 `month`
- `periodStart`、`periodEnd`
- `generatedAt`、`windowStart`、`windowEnd`
- `links`、`attribution`
- `headline`、`overview`
- `sections[]`：`label`、`summary`、`items[]`（`id`、`title`、`summary`、`source`、`links`、`publishedAt`、`attribution`）

### 2.6 精选同步

#### `GET /api/hotspot/v1/selected/snapshot`

首次完整快照；后续用返回的 `cursor` 调 `selected/changes`。

查询参数：

| 参数 | 类型/默认 | 约束 |
|---|---|---|
| `fields` | `default` / `minimal`，默认 `default` | `minimal` 只返回精简字段 |
| `limit` | 整数，默认 500 | 1～1000 |
| `page` | 不透明 page token，可空 | 续页 token |

响应：

```json
{
  "schemaVersion": 1,
  "asOf": "2026-12-22T03:00:00.000Z",
  "fields": "default",
  "cursor": "opaque-sync-cursor",
  "count": 100,
  "hasMore": false,
  "nextPage": null,
  "items": []
}
```

`minimal` 项字段：`id`、`title`、`source`、`publishedAt`、`discoveredAt`、`category`、`score`、`selected`、`links.aihot`。

缓存：`public, max-age=300, s-maxage=300, must-revalidate`；ETag 不包含每次请求变化的 `asOf`。

错误：

- 无效 page token、跨 ledger epoch、watermark 超前 → `409 snapshot_required`
- `fields` 与 page token 投影不一致 → `400 invalid_cursor`

#### `GET /api/hotspot/v1/selected/changes`

查询参数：`cursor`（必填）、`limit`（1～100，默认 100）。

响应：

```json
{
  "schemaVersion": 1,
  "fields": "default",
  "cursor": "opaque-next-cursor",
  "count": 2,
  "hasMore": false,
  "changes": [
    { "op": "upsert", "changedAt": "…", "item": {} },
    { "op": "remove", "changedAt": "…", "id": "article-id" }
  ]
}
```

缓存：`public, max-age=60, s-maxage=60, must-revalidate`。

行为：

- 缺少 `cursor`、cursor 无效或来自其他 epoch → `409 snapshot_required`；
- `remove` 必须反映当前公开投影：已撤回、撤选或失去席位的条目不能继续下发旧载荷；
- 不使用发布时间窗口推断增量。

### 2.7 未定义路径

- `/api/hotspot/v1` 与 `/api/hotspot/v1/**` 下未定义路径返回 `404 application/problem+json`，`code: not_found`；
- 错误详情可提示最近的入口和 OpenAPI 文档地址 `/api/hotspot/openapi-v1.json`；
- 不暴露内部异常、SQL、模型 key 或堆栈。

