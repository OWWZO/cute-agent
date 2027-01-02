# 长期记忆

独立页 `/memory`：查看与管理 Agent 的长期记忆（034 对齐后
Markdown 分层为真相源、MySQL 存 claim/切块/搜索派生；
搜索只含提炼层+用户输入+Agent 最终回复）。
源码：`ui/src/pages/Memory/index.tsx`；路由 RequireAuth 内
`ROUTES.MEMORY`（router/index.tsx 实查）。

## Sub-features

- `memory-list` 记忆条目列表/分层浏览（分层呈现方式待验（无证据））。
- `memory-search` 关键词搜索命中提炼层内容。
- `memory-edit-forget` 编辑/遗忘一条记忆，遗忘后搜索不再命中
  （历史真 bug：forget 后结算把内容写回索引，已修复测命中 0，待复验）。
- `memory-recall-in-chat` 对话中 Agent 能召回已存记忆回答。

## How to get to it (user POV)

- 直达 `/memory`（需登录）；侧栏入口位置待验（无证据）。
- 对话里让 Agent 记住/回忆某事，间接验证。

## Driving it with browser

Preconditions: 已登录；备一条独特标记的测试记忆
（如随机词组），验完清理。

- **列表。** 打开 `/memory`，条目渲染完整、无乱码、分页/滚动正常。
- **写入。** 在对话让 Agent 记住标记词，回到记忆页能搜到。
- **召回。** 新开会话问标记词相关问题，Agent 答得出。
- **遗忘。** 在记忆页遗忘该条（入口待回填），再搜命中 0，
  新会话问也不再召回。
- **Proof。** 列表帧 + 搜到帧 + 遗忘后搜不到帧。

## Gotchas

- 搜索范围是提炼层+用户输入+最终回复，工具轨迹里的词搜不到是设计，
  不要报漏检。
- 历史会话轨迹在 034 迁移中丢弃，旧会话内容搜不到是预期。
- 待验（无证据）：分层 UI 形态、编辑入口、遗忘确认交互、条目上限提示。

- 实测（2027-01-02 凌晨六项补验收全过，截图 034c-memory-write/search、034d-05/06）：记忆写入后可搜到；forget 后复搜不到。forget 覆盖推理原文整行删除已在本地提交（领先本分支基线，合入后以代码为准）。
