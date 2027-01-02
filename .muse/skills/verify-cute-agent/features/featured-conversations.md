# 精品对话

精选对话的浏览与详情回放：工作台内精品视图 + 独立列表页 +
详情页；管理侧有精品管理面板（Home 内 FeaturedConversationAdminPanel）。
源码：`ui/src/pages/FeaturedConversations/`（index/view）、
`ui/src/pages/FeaturedConversationDetail/`、
`ui/src/pages/Home/FeaturedConversationAdminPanel.tsx`；
路由 `/?view=featured`、`/featured-conversations`（免登录列表，
router/index.tsx 实查）、`/featured-conversations/:featuredId`（需登录）。

## Sub-features

- `featured-list` 精品列表浏览（封面、标题、摘要）。
- `featured-detail` 详情回放完整对话，工具轨迹与文件块正常。
- `featured-admin` 管理面板上下架/编辑精品（操作集待验（无证据））。

## How to get to it (user POV)

- 侧栏「工作空间」组精品对话项，或直达 `/featured-conversations`。
- 点列表卡进详情。

## Driving it with browser

Preconditions: 列表面可未登录验；详情与管理需登录；
库里至少一条精品（空库时先分清数据问题）。

- **列表。** 未登录打开列表，卡片渲染、封面不空白破图。
- **详情。** 登录后点开一条，对话回放完整、滚动正常、
  智能界面/文件块不空白。
- **管理。** 打开管理面板，改一条的展示字段再改回，列表同步。
- **Proof。** 列表帧 + 详情帧 + 管理面板帧。

## Gotchas

- 精品封面空白是王划掉不用管的历史项，列表封面空白不报；
  但详情内容空白仍算问题。
- 列表免登录、详情需登录是路由实查的既定分流，不要按 bug 报。
- 待验（无证据）：精品来源（如何把会话设为精品）、排序规则、搜索支持。

- 本轮未驱动。
