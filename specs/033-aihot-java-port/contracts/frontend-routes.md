# Contract: AI热点前端路由与页面约定

**Feature**: `033-aihot-java-port`  
**Frontend**: 现有 `ui/`（React 19 + TypeScript + Vite + React Router DOM 7 + Ant Design + Tailwind CSS + Zustand）  
**Design source**: `docs/product/DESIGN.md`、`docs/product/feature-matrix.md`  
**Related**: [site-api-and-feeds.md](./site-api-and-feeds.md)、[agent-mcp-and-admin.md](./agent-mcp-and-admin.md)、[public-api-v1.md](./public-api-v1.md)

## 1. 路由总则

- 公开热点站统一挂在 `/hotspot/**`，匿名可访问，使用独立的公共阅读布局，不套工作台侧栏、会话列表或登录态导航。
- 后台统一挂在 `/workspace/hotspot/**`，复用现有 Cute-agent 登录态；所有写操作和后台查询都要求 `ADMIN` 角色。
- Cute-agent 现有工作台 `/`、`/?view=...`、`/workspace/mrag` 等路由保持不变；热点站不占用根路径，也不改写现有登录页。
- `/hotspot` 是公开站首页；`/hotspot/` 规范化为 `/hotspot`。不存在的公开地址进入热点站自己的 404 页面，不落到工作台首页。
- 公开页使用同源 API 前缀 `/api/hotspot`；开发期通过 `SERVICE_BASE_URL` 访问 Java API（默认 `http://127.0.0.1:8100`），生产由 Nginx 同域反代。

## 2. 公开页面映射

### 2.1 主内容路由

| AIHOT 原路径 | AI热点路径 | 页面组件建议 | 数据来源 / 行为 |
|---|---|---|---|
| `/` | `/hotspot` | `pages/Hotspot/Public/Home` | 时间线、热点条带、日期计数；无筛选时展示热点 |
| `/all` | `/hotspot/all` | `pages/Hotspot/Public/All` | 全部动态池、搜索、频道/分类/标签筛选、分页 |
| `/all/search-busy` | `/hotspot/all/search-busy` | `pages/Hotspot/Public/SearchBusy` | 搜索过载提示页，显示重试与返回全部动态 |
| `/search-busy` | `/hotspot/search-busy` | `pages/Hotspot/Public/SearchBusy` | 与上同一组件，兼容不同入口 |
| `/items/:id` | `/hotspot/items/:id` | `pages/Hotspot/Public/ItemDetail` | 条目详情、正文/摘要、时间线关联、收藏、导出 Markdown |
| `/items/:id/original` | `/hotspot/items/:id/original` | `pages/Hotspot/Public/ItemDetail`（`original` 子视图） | 原文视图；仅允许展示的原文来源，规则同详情 |
| `/hot` | `/hotspot/hot` | `pages/Hotspot/Public/Hot` | 当前热点榜、趋势、参与者、徽章、事件入口 |
| `/stories` | `/hotspot/stories` | `pages/Hotspot/Public/Stories` | 事件归档第 1 页 |
| `/stories/page/:page` | `/hotspot/stories/page/:page` | `pages/Hotspot/Public/Stories` | 事件归档分页；非法 page 404，超出末页 307 到末页 |
| `/story/:publicId` | `/hotspot/story/:publicId` | `pages/Hotspot/Public/StoryDetail` | 事件最新进展、综述、报道时间线、关联事件；旧 ID 308 跳转 |
| `/daily` | `/hotspot/daily` | `pages/Hotspot/Public/ReportLatest`（`daily`） | 最新日报 |
| `/daily/archive` | `/hotspot/daily/archive` | `pages/Hotspot/Public/ReportArchive`（`daily`） | 日报归档 |
| `/daily/:key` | `/hotspot/daily/:key` | `pages/Hotspot/Public/ReportDetail`（`daily`） | 指定日期日报；非法 key 404 |
| `/weekly` | `/hotspot/weekly` | `pages/Hotspot/Public/ReportLatest`（`weekly`） | 最新周报 |
| `/weekly/:key` | `/hotspot/weekly/:key` | `pages/Hotspot/Public/ReportDetail`（`weekly`） | 指定 ISO 周周报；非法 key 404 |
| `/monthly` | `/hotspot/monthly` | `pages/Hotspot/Public/ReportLatest`（`monthly`） | 最新月报 |
| `/monthly/:key` | `/hotspot/monthly/:key` | `pages/Hotspot/Public/ReportDetail`（`monthly`） | 指定月份月报；非法 key 404 |
| `/topics` | `/hotspot/topics` | `pages/Hotspot/Public/Topics` | 主题列表 |
| `/topics/:slug` | `/hotspot/topics/:slug` | `pages/Hotspot/Public/Topic` | 主题首页 |
| `/topics/:slug/page/:page` | `/hotspot/topics/:slug/page/:page` | `pages/Hotspot/Public/Topic` | 主题分页 |

### 2.2 读者工具与静态页

| AIHOT 原路径 | AI热点路径 | 页面组件建议 | 说明 |
|---|---|---|---|
| `/starred` | `/hotspot/starred` | `pages/Hotspot/Public/Starred` | 本地收藏、已读筛选、导出/导入 JSON |
| `/agent` | `/hotspot/agent` | `pages/Hotspot/Public/AgentConnect` | 展示 MCP、RSS、公开 API 和 Agent Markdown 接入方式 |
| `/about` | `/hotspot/about` | `pages/Hotspot/Public/About` | 站点介绍、信源说明、联系信息 |
| `/feedback` | `/hotspot/feedback` | `pages/Hotspot/Public/Feedback` | 反馈表单、截图上传、限流提示 |
| `/more` | `/hotspot/more` | `pages/Hotspot/Public/More` | 移动端/辅助导航入口 |
| `/changelog` | `/hotspot/changelog` | `pages/Hotspot/Public/Changelog` | 更新日志 |
| `/terms` | `/hotspot/terms` | `pages/Hotspot/Public/Legal`（`terms`） | 使用规则；中文正文 |
| `/privacy` | `/hotspot/privacy` | `pages/Hotspot/Public/Legal`（`privacy`） | 隐私说明；中文正文 |

AIHOT 的 `/topics/:slug/page/:page` 在现有站点实际以主题页分页存在；路由表中的动态参数必须编码后再请求，禁止把用户输入直接拼进 HTML 或路径。分享图、条目图片和 Markdown 导出分别使用站点 API 契约中的 `/api/hotspot/og/**`、`/api/hotspot/img-proxy` 和 `/api/hotspot/site/items/{id}/markdown`。

## 3. 后台页面映射

后台第一版只做 4 块，路由与能力如下；其余后台能力先通过 `/api/hotspot/admin/**` 接口提供。

| 路径 | 页面 | 第一版能力 |
|---|---|---|
| `/workspace/hotspot/sources` | 信源管理 | 列表、筛选、新建、编辑、启停、删除未使用信源、试抓、立即抓取、查看抓取记录和健康状态 |
| `/workspace/hotspot/runs` | 运行记录/队列 | 进程心跳、任务时间线、队列积压、失败任务重试、归组等待项、滞后信源、回执/投递问题、外部推送记录 |
| `/workspace/hotspot/content` | 内容诊断与人工纠正 | 搜索资料、查看分析/发布/归组全链路、人工改标题摘要评分精选、设可见性、设置 SEO、重跑步骤、归组纠正、合并事件、重写综述 |
| `/workspace/hotspot/settings` | 预算与模型设置 | 预算列表和修改、模型能力映射与切换、用量/成本查看、通知目标启停、联系二维码替换 |

后台路由使用 `RequireAuth` 包住，并增加 `RequireAdmin`（或等价的路由守卫）；非 `ADMIN` 用户进入后台路由时显示无权限提示或跳转到工作台，不得调用后台接口。后台页面用现有工作台壳层和导航样式，不复制 AIHOT 的后台视觉。

## 4. 公共阅读布局与设计系统

### 4.1 布局

- 公共阅读页使用 `ui/src/pages/Hotspot/Public` 下的独立 `PublicLayout`：顶部站点标识“AI热点”、主导航（首页、全部动态、热点、事件、日报、主题、更多）、搜索入口、主题/字体切换和移动端菜单。
- 不显示工作台侧栏、当前会话、模型选择器和 Agent 工具栏；登录按钮只在需要进入后台时出现，读者浏览不需要登录。
- 条目详情、事件页、报告页和主题页提供面包屑/返回路径；移动端使用底部或抽屉导航，正文保持单栏可读。
- 所有页面复用现有 `ui/` 的 Ant Design、Tailwind 和共享组件；不引入第二套组件库、图标库、状态库或动画库。

### 4.2 视觉与交互

- 严格沿用 `docs/product/DESIGN.md` 的苹果风设计 token：表面色阶、圆角、阴影、间距、强调色、状态色、排版双轨和动效预算。
- 图标统一使用 Lucide；动效统一使用 Motion，并尊重 `prefers-reduced-motion`；不新增自定义动画运行时。
- 状态管理使用 Zustand（只在需要跨页面共享的阅读偏好、筛选或后台会话状态使用）；服务端数据通过现有请求封装获取，不复制第二套全局缓存。
- 深浅色和字体切换只影响热点公共布局与后台热点页面，不破坏工作台现有设置；字体切换至少提供系统默认、无衬线、衬线三档。
- 列表、卡片和报告页使用骨架屏/空状态/错误状态；加载中不得布局跳动到不可读状态。

## 5. 数据获取与本地存储

### 5.1 服务层

- 新增 `ui/src/services/hotspot/`：
  - 公开读取服务调用 `/api/hotspot/v1/**`、`/api/hotspot/site/**`、`/api/hotspot/feed*.xml`。
  - 后台服务调用 `/api/hotspot/admin/**`，复用现有登录态和 `request` 客户端；对 `Response<T>` 包装按项目统一方式解包。
  - MCP 和 Agent Markdown 不由浏览器页面直接调用；接入说明页只展示地址、示例和复制按钮。
- 公开 API 响应支持 `ETag` / `304`；浏览器或请求层按 `Cache-Control` 做条件请求，不自行延长缓存时间。
- 搜索过载返回 `503` 时，页面跳转或展示 `/hotspot/search-busy` / `/hotspot/all/search-busy` 的重试状态，不影响普通列表浏览。
- 图片代理和分享图使用站点 API 返回的签名 URL，不把上游图片地址直接暴露给读者。

### 5.2 本地状态

读者数据只保存在浏览器本地，不要求登录、不上传账号数据：

| 键建议 | 内容 | 行为 |
|---|---|---|
| `hotspot:favorites` | 收藏条目 ID、标题快照、收藏时间 | 详情/列表可收藏；收藏页打开时调用 availability 接口刷新状态 |
| `hotspot:read` | 已读条目 ID 与时间 | 支持全部/未读筛选；可清空 |
| `hotspot:theme` | `light` / `dark` / `system` | 仅作用于热点公共页和热点后台页 |
| `hotspot:font` | `system` / `sans` / `serif` | 仅作用于热点阅读正文 |
| `hotspot:recent-searches` | 最近搜索词（最多 10 条） | 搜索框建议；可一键清空 |
| `hotspot:feedback-draft` | 反馈表单草稿 | 提交成功或用户清除后删除 |

收藏导出为 JSON 文件，导入时校验结构、去重并给出成功/跳过数量；损坏文件不得覆盖已有收藏。导入导出不包含登录凭证或服务端数据。

## 6. SEO 预渲染与静态发现

### 6.1 预渲染范围

- 需要预渲染的公开路由：`/hotspot`、`/hotspot/all`、`/hotspot/items/:id`、`/hotspot/hot`、`/hotspot/stories`、`/hotspot/story/:publicId`、`/hotspot/daily`、`/hotspot/daily/:key`、`/hotspot/weekly`、`/hotspot/monthly`、`/hotspot/topics`、`/hotspot/topics/:slug`，以及关于、条款、隐私、更新日志等静态页。
- 内容发布、修订、撤回、报告生成或站点文案变化后，由 worker 对受影响 URL 重新预渲染；失败不阻塞发布，但记录告警并保留上一次可用快照。
- 预渲染只读取公开读取层，不触发模型、归组或报告生成。撤回内容必须从预渲染产物和 sitemap 中移除。

### 6.2 HTML 元数据

每个可索引页面输出：

- `<title>`、`<meta name="description">`、`<link rel="canonical">`；
- Open Graph 和 Twitter Card（标题、描述、分享图、类型、站点名）；
- 首页/报告/事件按需输出 JSON-LD 结构化数据；
- `lang="zh-CN"`、移动端 viewport、深浅色初始主题防闪烁脚本；
- `robots` 与 `indexable` 一致；仅摘要或撤回页按接口结果设置 noindex。

预渲染失败或爬虫访问未预渲染的动态路由时，Nginx 返回现有 SPA `index.html` 作为降级；页面挂载后仍能通过站点 API 读取内容。SEO 预渲染不能成为唯一内容来源。

### 6.3 发现文件

`/api/hotspot/sitemap.xml`、`/api/hotspot/llms.txt`、`/api/hotspot/robots.txt`、`/api/hotspot/openapi-v1.json` 由 Java 后端生成，内容与公开读取层一致；前端不硬编码信源、事件或报告清单。`robots.txt` 允许 `/api/hotspot/v1/`、`/api/hotspot/mcp`，禁止 `/api/hotspot/admin/`、`/api/hotspot/ingest/`、`/workspace/hotspot/`、`/hotspot/starred`、`/hotspot/feedback`。

## 7. 路由行为与验收

### 7.1 错误页

- 公开未知路径：热点 404 页，提供返回 `/hotspot` 和搜索入口。
- 条目/事件/报告不存在：由 API 返回 404，页面展示“没有找到”而不是空白页。
- 条目已撤回：API 返回 410，页面展示撤回说明，不展示缓存正文。
- 后台 401：复用现有登录跳转；403：展示无权限；409 版本冲突：提示刷新后重试。

### 7.2 桌面与移动端

- 断点至少覆盖 375px、768px、1280px；移动端不出现横向滚动，导航可操作，报告正文和代码块可读。
- 深浅色、字体切换后刷新不丢失；键盘可完成导航、搜索、收藏、筛选和反馈提交。
- 关键页面在桌面与移动端各保留截图验收记录；设计 token 检查、ESLint、Vitest、构建必须通过。

### 7.3 路由清单

实现完成后，逐项确认以下入口可访问且行为正确：

1. 首页、全部动态、搜索过载、条目详情、原文、热点、事件归档、事件详情。
2. 日报最新/归档/指定日期、周报最新/指定周、月报最新/指定月。
3. 主题列表、主题页、主题分页、收藏、Agent 接入、关于、条款、隐私、更新日志、反馈、更多。
4. 信源管理、运行记录/队列、内容诊断与人工纠正、预算与模型设置 4 个后台页面。
