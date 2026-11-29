---
title: Agent 树可视化布局与交互契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: frontend agent tree dialog + canvas layout + focus interaction
source_zread:
supersedes:
superseded_by:
---

# Agent 树可视化布局与交互契约

## 它解决什么问题

会话树批量状态文档描述数据契约；本文描述首页“Agent 树”弹窗如何加载会话树、计算布局、缩放聚焦、高亮当前节点并在失败时重试。

## 适用范围

- `AgentTreeDialog` 的加载、错误、重试和摘要。
- `layoutAgentTree` 的坐标与边计算。
- `AgentTreeCanvas` 的缩放、滚动定位、聚焦变暗与节点选择。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/pages/Home/AgentTreeDialog.tsx`
  - `ui/src/components/agentTree/AgentTreeCanvas.tsx`
  - `ui/src/components/agentTree/agentTreeLayout.ts`
  - `ui/src/components/agentTree/agentTreeOutline.ts`
- 保护测试：
  - `ui/src/components/agentTree/agentTreeLayout.test.ts`
  - `ui/src/components/agentTree/agentTreeOutline.test.ts`

## 数据加载

弹窗打开且 `sessionId` 存在时调用 `conversationHistoryApi.getSessionTree(sessionId)`。加载期间显示 spinner，失败时显示错误文本和“重新加载”按钮。异步回调用 `alive` 标记避免关闭后写状态。

树根选择规则：在返回的 roots 中找与当前 `sessionId` 相同的节点；找不到时用 `sessionAsRoot(session)` 构造单节点根。标题栏摘要由 `summarizeAgentTree` 给出会话数和最大深度，根算第 1 层。

## 布局算法

`layoutAgentTree` 构造根在上、子节点向下的多叉树：

- 节点尺寸：`184 × 64`。
- 兄弟间距：`18`，层间距：`56`。
- 叶子节点按遍历顺序占用横向槽位。
- 父节点 X 坐标取首尾子节点 X 的中点，保证兄弟子树不重叠。
- 边从父节点底部中点连到子节点顶部中点，使用三次贝塞尔曲线。
- 返回 `nodes`、`edges`、`width`、`height`、`depth`。

## 画布交互

- 缩放范围 `0.3 ~ 1.6`，默认自动适应宽度，最小适应缩放 `0.8`。
- 视口用 `ResizeObserver` 观测宽度；低于最小适应缩放时允许横向滚动。
- 首屏和布局变化后，以当前节点为锚点滚动定位；没有当前节点时定位根节点。
- 点击缩放按钮会退出自动适应，切换到手动缩放；点击百分比按钮恢复自动适应。
- `dimUnfocused` 开启时，不在 `focusIds` 中的节点和两端都未聚焦的边降低透明度；节点仍可 hover 恢复。

节点显示标题或 sessionId、运行状态、子 Agent 类型。当前会话有“当前”角标；根节点使用 GitBranch 图标，普通节点使用 Bot 图标。

## 关键不变量

- 弹窗关闭后不能继续写状态。
- 当前会话不在树接口结果里时仍要有可视根。
- 叶子槽位分配必须稳定，父节点必须居中。
- 缩放与滚动定位不能让当前节点跑出视口。
- 聚焦变暗不能破坏节点可点击性。

## 修改检查清单

- 是否改变节点尺寸或间距？是否同步布局测试？
- 是否改变树根回退规则？是否同步 outline 测试？
- 是否改变缩放范围或锚点定位？
- 是否改变状态色或“当前”角标语义？
- 是否同步 `AgentTreeLayout.test.ts` 与 `agentTreeOutline.test.ts`？

## 相关文档

- `docs/reference/session-tree-status-contract.md`
- `docs/reference/event-catalog.md`
- `docs/architecture/frontend-architecture.md`
