# MRAG 问数

工作空间 MRAG 视图：知识库/问数库文件管理 + 自然语言问数查询 +
查询历史。源码：`ui/src/pages/WorkspaceMRag/`（index.tsx、view.tsx、
useKnowledgeBaseCatalog.ts、useKnowledgeBaseFiles.ts、useMragQuery.ts、
useMragHistory.ts、knowledgeBaseState.ts）；路由 `/?view=mrag`，
旧地址 `/workspace/mrag` 与 `/workspace` 均重定向至此。

## Sub-features

- `mrag-catalog` 知识库目录列表与切换。
- `mrag-files` 库内文件查看/增删（操作集待验（无证据））。
- `mrag-query` 自然语言提问，返回数据答案（图表呈现待核实）。
- `mrag-history` 查询历史回看与复用。

## How to get to it (user POV)

- 侧栏「工作空间」组 MRAG 项，或直达 `/?view=mrag`。
- 旧地址 `/workspace` 默认落 MRAG（router/index.tsx 实查）。

## Driving it with browser

Preconditions: 已登录；问数库有种子数据（Instabox 曾建 cute_query
销售数据 9959 行、索引 77 向量点，据既往汇报，本轮未复验）；
边车接口鉴权正常（历史出现过两接口 401 静默无提示，根因未查）。

- **目录。** 打开视图，知识库列表渲染，切换库内容随之变。
- **文件。** 打开一个库看文件清单，状态（已索引/处理中）可见。
- **问数。** 提一个种子数据能答的问题（如总销售额），
  答案数值与库内数据对得上，不是泛泛而谈。
- **历史。** 刷新后历史里有刚才的查询，点开能看结果。
- **Proof。** 目录帧 + 问数结果帧（含数值）+ 历史帧。

## Gotchas

- 边车 401 静默无提示是已知未查根因项：页面空白/无数据先查
  接口状态码，不要直接判功能坏。
- 问数索引依赖文本向量模型，向量渠道挂时查询质量/可用性受影响，
  验收报告要注明当时向量状态。
- 待验（无证据）：文件上传路径与大小限制、图表类型、空库空状态文案。

- 本轮未驱动；边车 401 静默仍是已知未查项。
