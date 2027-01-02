# AI 热点

两面：公开站（免登录浏览 AI 资讯：精选、全部、热门、故事、日报/周报/
月报、话题、收藏、英文版、反馈与静态页）与管理后台（信源、运行、
内容、设置，需管理员）。源码：`ui/src/pages/Hotspot/Public/`、
`ui/src/pages/Hotspot/Admin/`、`ui/src/services/hotspot/`；
路由 `ui/src/router/routes.ts` HOTSPOT_* 全族 +
`/workspace/hotspot/{sources,runs,content,settings}`（RequireAdmin）。
布局按 AIHOT 1:1 搬（王既定），品牌「AI热点」。

## Sub-features

- `hotspot-home` 精选首页有内容、卡片可点进详情。
- `hotspot-all-search` 全部动态 + 搜索（含 search-busy 态）。
- `hotspot-detail` 条目详情与原文页，深度调研入口（见 deep-research.md）。
- `hotspot-reports` 日报/周报/月报最新、归档、详情。
- `hotspot-topics-stories` 话题列表/详情分页、故事列表/详情、热门、收藏。
- `hotspot-en` 英文版 `/hotspot/en`。
- `hotspot-admin` 后台四页：信源管理、运行记录、内容管理、设置。
- `hotspot-pipeline` 流水线产出：抓取→embedding→评分→归组→精选
  （后台 runs 页可见任务状态）。

## How to get to it (user POV)

- 公开站直达 `/hotspot` 及各子路径，免登录。
- 后台管理员登录后直达 `/workspace/hotspot`（默认落 sources）。
- 热点详情「深度调研」跳回工作台对话（buildDeepResearchPath）。

## Driving it with browser

Preconditions: 公开面无需登录；后台需管理员账号；
流水线有存量文章（空库时精选为空是数据问题不是页面问题，先分清）。

- **精选。** 打开 `/hotspot`，精选卡片有内容、图片不破、点进详情正常。
- **全部与搜索。** `/hotspot/all` 列表滚动加载；搜一个已知词有结果，
  搜无结果词有空状态。
- **报表。** 日报最新页有当期内容，归档能进历史期。
- **话题/故事/热门/收藏。** 各打开一页，列表与详情跳转正常。
- **英文版。** `/hotspot/en` 渲染英文界面不串中文残留（程度待回填）。
- **后台。** 四页逐个打开：信源列表、runs 任务状态、内容、设置保存。
- **Proof。** 精选帧 + 详情帧 + 日报帧 + 后台 runs 帧。

## Gotchas

- 精选为空的历史根因是 embedding 列宽装不下向量致任务全失败，
  页面空先查 runs 任务状态再判页面。
- 热点流水线并发会打爆模型额度并连累对话验收，验收排期错峰。
- 公开页标题由 SEO 按内容设置（routes.ts resolveDocumentTitle 返回 null），
  切回工作台标题应恢复，不要报标题残留前先看这条。
- 分享海报后端无接口未做（据记忆），不要验不存在的功能。
- 待验（无证据）：收藏是否需登录、反馈提交闭环、后台设置项清单。

- 改名实查（基线 57bce4529）：后端 API 已改名只留 `/api/feed`（`ui/src/services/hotspot/publicApi.ts` BASE=`/api/feed/site`，vite 代理 `/api/feed`），前端公开路由在本基线仍是 `/hotspot/**`。
- 运行实例领先基线（本地含 feed 包名全量改名未推提交）：2027-01-02 实测 `/feed` 精选页正常（6855 字，截图 vmap-06-feed），`/hotspot` 返回 404 页（截图 vmap-05-hotspot）。验收前先确认实例版本再选路径，旧书签失效是改名预期。
- 日报 08:00 首刊已 published（2027-01-02 早晨汇报）；保留期清理首跑待复查。
