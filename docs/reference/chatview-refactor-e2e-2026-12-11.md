---
title: ChatView 重构真实浏览器 E2E 结果（2026-12-11）
type: reference
status: active
owner: wwz
created: 2026-12-11
last_reviewed: 2026-12-12
verified_commit:
scope: ui + local E2E
source_zread:
supersedes:
superseded_by:
---

# ChatView 重构真实浏览器 E2E 结果（2026-12-11）

## 结论

连续发消息的主阻塞不是后端并发槽，而是前端 canonical 终态没有覆盖旧 `RUNNING` 壳和残留 follow context；修复后连续 5 轮能独立发送并全部展示。

## 证据基线

- 代码基线：ec64d0195
- 核对日期：2026-12-11
- 主要代码入口：
  - `ui/src/components/ChatView/useConversationStream.ts`
  - `ui/src/components/ChatView/stream/streamStateHelpers.ts`
  - `ui/src/services/conversationProjection.ts`
- 关键数据表 / 事件字段：canonical turnHeader.state、control.canStop、requestId
- 保护测试：
  - `ui/src/components/ChatView/useConversationStream.test.ts`
  - `ui/src/services/conversationProjection.test.ts`
- 已知漂移：500 行压测使用本地构造的 500 run fixture；页面内可见行仍由虚拟列表按窗口挂载，
  不应把“DOM 中只看到十几行”误判为数据丢失。

## 代码证据表

| 结论 | 代码入口 | 证据说明 |
|---|---|---|
| 旧 RUNNING 壳不再阻断下一轮 | `ui/src/components/ChatView/useConversationStream.ts` | 发送前用 canonical 终态和 requestId 做身份级收口判断 |
| 残留 follow context 不再把新消息变指导 | `ui/src/components/ChatView/stream/streamStateHelpers.ts` | `isChatSettledByCanonical` 同时检查 canonical requestId 与 follow requestId |

## 关键分支与失败模式

| 分支 | 结果 | 排障入口 |
|---|---|---|
| canonical 已收口且 requestId 匹配 | 正常开新 run | `r49-retest-continuous.mjs` |
| canonical 未收口或 requestId 不匹配 | 保留旧运行态，不误放行 | `useConversationStream.test.ts` |

本文记录 2026-12-11 在 Ego 任务空间 22、23 中进行的真实浏览器验证。服务为本地后端 `:8100` 与前端 `:3000`。空间 22 为只读验证；空间 23 在长会话复测中发现并修复了一处前端连续发消息收口 bug。

## 已通过

| 场景 | 脚本 | 结果 |
|---|---|---|
| 运行中刷新（长文本任务） | `r02-running-refresh.mjs` | 运行中 1.2 秒后刷新，恢复完整 `1...30`，无身份/会话/超时错误 |
| 三层 Agent 派发 | `r04-three-level-wait.mjs` | 根、子、孙三层均完成，孙 Agent 写出并回读 `e2e-three-level.txt` |
| 三层 Agent tab 链路 | `r05-grandchild-new.mjs`、`r19-agent-chain-continue.mjs` | 从子面板进入孙 Agent，独立会话 ID、提示词、轨迹、终答均正常，无「历史身份缺失」 |
| 孙 Agent 文件预览 | `r06-file-tree-left.mjs` | 文件卡打开后显示 `E2E_THREE_LEVEL_OK`，未出现“不在会话产物中” |
| 会话树入口 | `r07-session-tree-entry.mjs` | 左侧会话树进入孙会话，显示独立提示词、终答和文件卡 |
| 多标签页同会话 | `r16-list-click.mjs`、`r19-agent-chain-continue.mjs` | 第二个标签页打开同一三层会话后根/子/孙内容一致，无身份错误 |
| 运行中刷新三层 Agent | `r29-home-submit.mjs`、`r31-observe-after-wait.mjs`、`r32-click-grandchild-refresh.mjs` | 运行中刷新后完整恢复三层 Agent 树、终答和孙 Agent 文件，可从子轨迹继续进入孙 Agent |
| HITL 刷新恢复 | `r33-hitl-refresh.mjs`、`r35-observe-hitl-after-answer.mjs` | 刷新后 pending 提问仍在；确认后源 run 与待确认 UI 一起收口，出现终答 `HITL_REFRESH_OK` |
| 连续 5 轮会话 | `r49-retest-continuous.mjs` | 修复收口 bug 后，5 轮均独立发送、依次完成，页面同时显示 5 条终答；无并发拒绝/身份错误 |
| 长会话向上滚动 | `r52-final-scroll.mjs` | 5 轮会话滚动容器从 `scrollTop=397` 滚到 `0`，内容未丢失、无错误；未发现重复终答 |
| 500 行首屏 | r68-open-click-500.mjs | 构造 perf-e2e-500-20261211（500 run / 500 llm invocation），点击会话到首批行可见 872ms；首屏展示最后 10 轮，`hasOlder=true` |
| 500 行分页 | r75-load-all-500.mjs、r78-scroll-end-500.mjs、r80-final-state-500.mjs | 37 次“加载更早记录”后 `hasOlder=false`；导航轨改为全量虚拟化后，轨道总高度覆盖全部 500 轮，DOM 只渲染视口附近刻度；无错误文案 |

## 非通过项 / 注意项

- r03-three-level.mjs 曾因提示词内 marker 提前出现在提示词里导致假阳性，不作为通过依据。
- r36-long-scroll.mjs 和前几次长会话尝试暴露了真实 bug：canonical 已确认 run 收口后，旧 chatList 的 `RUNNING` 壳和残留 follow context 仍会让下一轮消息走“指导注入”，前端显示“已有任务在进行中”。已在 useConversationStream.ts 用 canonical 终态做身份级收口修复；r49 连续 5 轮已通过。
- 500 行首屏 2 秒指标已有浏览器实测：872ms（点击会话到 PERF0499 与“加载更早记录”同时可见）；服务端冷构建此前实测 516 行 304ms / 热快照 192ms。
- 500 行 fixture 初始 create_time 全相同，导致 `hasOlder=false`；重建为 500 个递增 create_time 后服务端 /rows 与 /rows/older 均返回 `hasOlder=true`。这是 fixture 问题，不是分页代码 bug。
- r75 结束时 document.body.innerText 只剩最早 16 个 marker，因为虚拟列表卸载了离屏行；r78 把导航轨滚到 119 刻度后虚拟行切到对应轮次，证明分页数据已加载、innerText 不是全量数据集的证据。
- 导航轨现在用 `@tanstack/react-virtual` 做全量虚拟化：轨道总高度 = 轮次数 × 行高，DOM 只保留视口附近的虚拟行。不能把“DOM 中只有几十个刻度”误判成轮次缺失；轨道可以滚动到任意轮次。
- 点击“加载更早记录”需要实际把按钮滚进视口；button.click() 在离屏虚拟头槽上不会走真实用户路径，不能作为分页验收结果。
- 多标签页通过的是“第二个标签页手动打开同一会话后数据收敛”，并未验证 BroadcastChannel 式的自动实时同步。

## 错误检测

脚本统一检测：

```text
历史身份缺失|当前会话不存在|timeout of 10000ms exceeded|该文件不在会话产物中|正在建立子会话|已有任务在进行中
```

上述已通过场景均未命中这些错误。

## 2026-12-11 后续修复复验（P0 刷新恢复 / P1 导航轨）

验证基线：工作区未提交改动（父提交 `ec64d0195`）；修复提交后再补 `verified_commit`。

- P0-02：提交首条消息后、乐观 UI 出现约 350ms 即刷新，命中“session 已建、run 未建”的
  0-run 窗口；刷新后主区自动恢复并继续显示运行中的轨迹，`welcomeOnly=false`。
  库内证据：`session-1797003892992-4681` 的 session 行创建于 `23:44:53`，
  run 行创建于 `23:44:55`。
- P1-02：500 行会话加载完成后，导航轨虚拟总高度 `16032px`（500×32+padding）；
  从第 0 轮跳到第 499 轮后，活动刻度 `activeIndex=499`，会话滚到最后一轮，
  无错误文案。
- 边界：新建任务后刷新回欢迎页；已有会话刷新自动恢复；连续两轮发送均正常。
- 脚本目录：`C:\Users\WWZ\ego\chatview-p0p1-20261211\`；
  关键脚本 `round-07-p0-refresh-fast.mjs`、`round-11-load-all.mjs`、
  `round-13-p1-user-jump.mjs`、`round-16-boundaries-2.mjs`。
- Ego 任务空间：26。

2026-12-12 审计后补丁复验（空会话回滚、文件树判定对齐、跟随滚动居中）：
P0-02 仍 `autoRestored=true`；P1 跳转 `activeIndex=499`、`error=false`；
边界用例通过。Ego 任务空间 27（26 已失效）。
