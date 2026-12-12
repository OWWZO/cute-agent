---
title: ChatView 产品操作矩阵回归结果（2026-12-11）
type: reference
status: active
owner: wwz
created: 2026-12-11
last_reviewed: 2026-12-12
verified_commit:
scope: Ego 真实浏览器 + 本地服务
source_zread:
supersedes:
superseded_by:
---

# ChatView 产品操作矩阵回归结果（2026-12-11）

## 证据基线

- 主要代码入口：
  - `ui/src/components/ChatView/index.tsx`
  - `ui/src/components/ChatView/useConversationStream.ts`
  - `ui/src/services/conversationProjection.ts`
- 保护测试：
  - `ui/src/components/ChatView/useConversationStream.test.ts`
  - `ui/src/services/conversationProjection.test.ts`
- 代码基线：`ec64d0195`
- 用例库：`e2e/cases/chatview/README.md`
- 服务：后端 `8100`，前端 `3000`
- 浏览器：Ego Lite
- 500 行 fixture：`perf-e2e-500-20261211`

## 本轮结论

共执行 P0 五项、P1 四项。结论：

- 连续发送、三层 Agent 链路、HITL 刷新与回答、500 行首屏/分页、多标签页、文件预览、工具首帧与思考折叠均通过。
- 发现 1 个高优先级产品 bug：新建任务发首条消息后立刻刷新，页面回到欢迎页，虽然左侧出现该会话标题，但主区没有自动恢复。
- 发现 1 个中优先级产品 bug：500 行会话滚动到顶部后，右侧会话导航轨在窗口内只有 0–119 刻度；跳到 119 不生效。当前实现以 `activeIndex` 为窗口锚点，顶部阅读位置无法把窗口滚到 380–499，导致会话后半段的导航刻度不可达。
- 1 个脚本限制：导航锚点是 `hidden` 容器里的 span，Ego 对不可见锚点 click 会超时；这不是产品 bug，测试脚本不应点击该 span，而应 hover 轨道后 click 对应 `a[data-tick]`。

## 执行记录

| 用例 | 操作序列 | 结果 | 证据 |
|---|---|---|---|
| P0-01 新建任务连续发送 | 新建任务 → 依次发送 MATRIX01/02/03 → 等每条终答 | 通过。3 轮均独立发送并展示，无“已有任务在进行中” | `m01-p0-continuous.mjs`：三条耗时 7065/5290/4871ms，错误文案 false |
| P0-02 运行中刷新 | 新建任务 → 发首条消息 → 乐观 UI 出现后立刻刷新 → 等待 | **已修复**。刷新后主区自动恢复，运行中的轨迹继续显示，不再回欢迎页 | `round-07-p0-refresh-fast.mjs`：autoRestored=true，welcomeOnly=false，error=false；库内 session 23:44:53 建行、run 23:44:55 建行，确认命中 0-run 窗口 |
| P0-03 三层 Agent 链路 | 从左侧根会话 → 查看 Agent 树 → 点孙会话 → 看文件卡/工作区 | 通过。Agent 树显示 3 会话 3 层；孙会话提示词、终答、文件卡、右侧预览均正常 | `m03b-p0-agent-chain.mjs`、`m03c-p0-agent-chain.mjs`：无身份/轨迹错误，文件内容 E2E_MATRIX_REFRESH_OK |
| P0-04 HITL 刷新恢复 | 新建任务 → 发需确认任务 → 刷新 → 确认卡仍在 → 选择确认 → 提交 | 通过。刷新后 pending 卡存在；回答后源 run 收口并出现 MATRIX_HITL_OK | `m04*.mjs`：error false，hasDone true |
| P0-05 500 行首屏与分页 | 打开 PERF E2E 500 → 记录首屏 → 连续加载更早 → 检查导航/虚拟窗口 | 通过。42 次加载到最早页；首屏 898ms | `m05-p0-500.mjs`：firstMs 898，hasOldest true，error false |
| P1-01 多标签页同会话 | 标签 A 停在 500 行顶部 → 标签 B 打开同会话尾部 → 比较 | 通过但**视口不同步符合当前设计**：A 显示最早页，B 显示最近页，二者数据一致 | `m06-p1-multitab.mjs` |
| P1-02 长会话滚动导航 | 500 行会话 → 从导航轨跳第 0 轮 → 再从导航轨跳第 499 轮 | **已修复**。导航轨总高度覆盖 500 轮，尾部刻度 470–499 可达；跳转后活动刻度为 499，会话滚到最后一轮 | `round-11-load-all.mjs`、`round-13-p1-user-jump.mjs`：railScrollHeight=16032，activeIndex=499，error=false |
| P1-03 工作区文件实时可见 | 打开根会话 → 查看当前会话文件 → 确认子 Agent 写的文件 | 通过。左侧/工作区显示 e2e-matrix-refresh.txt | `m08-p1-files.mjs`：fileVisible true，error false |
| P1-04 工具首帧与思考折叠 | 新建任务 → 发深度思考+工具任务 → 采样工具/思考 → 等终答 | 通过。工具卡出现早于终答，思考结束后折叠；终答 MATRIX_TOOL_STREAM_OK | `m09-p1-tool-stream.mjs`：firstToolSeen 0，thinkingCollapsed true，error false |

## 已修复问题（2026-12-11 复验）

验证基线：工作区未提交改动（父提交 `ec64d0195`）。P0/P1 修复提交后再补 `verified_commit`。

### P0-BUG-01 新建任务首条消息后刷新不恢复主区会话

- 用户操作：新建任务 → 发首条消息 → 运行/完成后刷新。
- 现象：页面回到欢迎页；左侧列表有该会话标题；必须手动点左侧会话才能进入。
- 根因：后端先建 session 行、再建 run 行，中间存在约 2 秒的“session 已存在、runs 为空”窗口。`Home/index.tsx` 用 `isHistoryDetailEmpty(detail)`（只看 `runs.length`）判断会话是否为空，于是把这个窗口当成“会话不存在”，清掉 `cute.viewedSession.v1:*` 并回欢迎页。`chatList.length` 的写入门禁只是次要因素。
- 修复：
  - `viewedSession` 改为由显式已提交会话状态维护；用户提交首条消息时立即写入，不再等 `chatList`。
  - 恢复判定只认 `detail.sessionId`：`isRestorableSessionDetail` 认为 0 个 run 的会话仍可恢复。
  - `canRenderChatView` / `currentConversationHasContent` 改用已提交会话状态；0-run 会话继续渲染 ChatView 的“正在加载会话轨迹…”，由 rows stream 补齐。

### P1-BUG-02 500 行会话的导航轨窗口锚点错误

- 用户操作：500 行会话一直向上翻到最早页 → 想用右侧导航跳回较晚轮次。
- 现象：导航轨只显示 0–119；点击/聚焦末尾刻度仍停在窗口 0–119，无法跳到 380–499。
- 根因：`TurnNavigatorMarks` 用 `resolveMarkWindow` 手写 120 条窗口，窗口外的刻度根本没有 DOM；导航轨自身也只有 120 行高度，滚到底仍是 119，形成“要跳 380 必须先点到 380”的死锁。
- 修复：按 ZCode 的设计改为 `@tanstack/react-virtual` 全量虚拟化。轨道总高度覆盖全部轮次，DOM 只渲染视口附近刻度；`activeIndex` 滚出视口时按 `resolveTickCenter` 居中跟随（首次直跳、之后平滑），`Home/End` 可跨窗口跳转，每个真实刻度带 `data-turn-index`。删除 `resolveMarkWindow` 及其测试。

### 本轮复验脚本

- P0：`C:\Users\WWZ\ego\chatview-p0p1-20261211\round-07-p0-refresh-fast.mjs`
- P1：`C:\Users\WWZ\ego\chatview-p0p1-20261211\round-11-load-all.mjs`、`round-13-p1-user-jump.mjs`
- 边界：`round-14-boundaries.mjs`、`round-16-boundaries-2.mjs`
- Ego 任务空间：26

### 2026-12-12 复验（审计后补丁）

审计后补了三处：空会话回滚已提交状态、文件树 `hasContent` 与已提交语义对齐、
跟随滚动恢复居中/平滑。复验结果：

- P0-02-fast：`autoRestored=true`、`welcomeOnly=false`、`error=false`。
- P1 全量：500 轮 `spacerHeight=16032`，尾部刻度 462–499。
- P1 跳转：第 0 轮 → 第 499 轮，`activeIndex=499`、`conversationScrollTop=63112`、
  `hasLastTurnText=true`、`error=false`。
- 跟随居中抽查：跳第 250 轮后刻度中心距轨道顶部 553px（视口高 779px），
  仍在视口内时按旧规则不强制回中。
- 边界：新建任务刷新仍回欢迎页、已有会话刷新可恢复、均无错误文案。
- Ego 任务空间：27（26 已随浏览器重启失效）。

### 2026-12-12 三层多 Agent 树验收（Ego 空间 28）

场景：新建任务后派发一棵 5 会话树（根 → BranchA / BranchB 两个二层，
每个二层再前台派发一个三层孙 Agent）。提示词要求四个文件分别为
`e2e-tree-a-l2.txt=A2`、`e2e-tree-a-l3.txt=A3`、
`e2e-tree-b-l2.txt=B2`、`e2e-tree-b-l3.txt=B3`。

结果：

- 根任务约 59 秒完成，停止按钮消失；终答包含 `TREE_E2E_DONE`，
  并明确四个文件、两条三层终答均已核验。
- 页首“2 个智能体”，会话树面板显示“共 5 个会话 · 当前子树 5 个”，
  5 个节点均 `已完成`。
- 从右侧二层面板下钻 B 三层：提示词、`我是B三层`、`e2e-tree-b-l3.txt`
  和工具轨迹均可见，无 `历史身份缺失 / 当前会话不存在 / 正在建立子会话`。
- 从会话树面板直接打开 A 三层节点
  `sub_d7d0f1bd0b9249d7`：显示 A3 提示词、`我是A三层`、文件卡和工具轨迹；
  B 三层节点 `sub_50eaa8df57ce48c4` 同样可见。
- 文件预览：点击 `e2e-tree-a-l3.txt` 直接显示内容 `A3`，
  无 `该文件不在会话产物中`。
- 刷新根会话后自动恢复根会话与终答；新开标签页按冷启动设计进入欢迎页，
  旧标签页仍保留当前树会话。
- 本场景未发现产品级 bug。注意：左侧会话列表当前只展示根 + 两个二层子节点；
  第三个孙层可通过顶部/会话树面板和右侧下钻查看，本轮未把它记为 FAIL。
