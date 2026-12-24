---
title: ChatView 只测不修组合矩阵 2026-12-14
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Ego Lite report-only browser matrix, no code fixes
source_zread:
supersedes:
superseded_by:
---

# ChatView 只测不修组合矩阵 2026-12-14

## 范围

本轮只做真实浏览器测试和问题记录，不修改业务代码。TaskSpace 19，脚本目录
`C:\Users\WWZ\ego\cute-report-only-20261214\`。

## 覆盖路径

- 侧栏搜索：`121`、`验收`、`v3`、`Agent`、不存在关键字、清空恢复。
- 搜索结果点击旧 Agent 会话：主区恢复、执行轨迹、文件卡、工作区预览。
- 搜索态刷新：当前会话恢复、搜索框是否保留、搜索当前会话。
- Agent 树：树入口、3 个会话计数、两个 `general-purpose` 子节点、智能体面板。
- 多标签：标签 A 新发 marker，标签 B 冷启动欢迎页、侧栏同步、搜索。
- 运行中指导：注入队列、刷新后队列短暂不可见、停止后状态。
- HITL：刷新恢复、选项选择、提交后终答。
- 文件预览：文件卡打开、页面刷新、预览刷新；脚本定位多次失败，未形成有效结论。
- 上下文组件：总量、分类百分比、tooltip 文本。

## 结果

### 新记录

- ISSUE-021：侧栏标题截断后，搜索结果可见关键字与完整 marker 不一致。详见
  `docs/e2e/chatview-e2e-issue-ledger.md:337`。

### 已知问题复现

- ISSUE-001：运行中发指导后刷新，队列 marker 在 2.2 秒采样窗口内不可见；主区没有回欢迎页，
  点击停止后 marker 又出现。详见 `docs/e2e/chatview-e2e-issue-ledger.md:112`。

### 测试限制 / 脚本问题

- TL-08：HITL 选项点击不是提交答案，必须再点底部“提交”。
- TL-09：文件预览脚本必须先切回有文件卡的会话；本轮 `12/13/14` 均未有效覆盖缓存场景。
- Ego `page.press` 必须传 selector，不能用当前焦点元素直接按键。
- `page.locator()` 不是 Ego API，不能用 `locator().count()` 做存在性判断。

### 未见明显问题

- 搜索旧会话 `121` / `验收` / `v3` 能命中；不存在关键字显示无匹配；清空后恢复最近列表。
- 点击旧会话后主区恢复终答、文件卡和右侧预览，没有欢迎页。
- 搜索态刷新后主会话仍恢复；搜索框内容不保留属于可接受的页面状态。
- Agent 树入口、3 会话计数、两个子节点和智能体面板可见。
- HITL 刷新后提问和选项恢复；选中蓝色并提交后，终答为“你选择了蓝色。”并包含 marker。
- 上下文组件显示 `19.6K / 1000.0K`，分类百分比和 tooltip 文本正常。

## 结论

本轮没有发现新的阻断性产品 bug。最值得继续盯的是 ISSUE-001 的队列刷新中间态，以及
ISSUE-021 的“搜索命中但标题截断不可确认”。文件预览缓存场景本轮脚本未跑通，下一轮应优先补测。
