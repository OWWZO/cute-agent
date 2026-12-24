---
title: ChatView 百轮修复后复验 2026-12-14
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Ego Lite 100-round browser matrix after guidance optimistic-live fix
source_zread:
supersedes:
superseded_by:
---

# ChatView 百轮修复后复验 2026-12-14

## 证据基线

- 代码基线：当前工作区（未提交）
- 核对日期：2026-12-14
- 浏览器：Ego Lite TaskSpace 27
- 脚本目录：`C:\Users\WWZ\ego\cute-hundred-rounds-20261214\`
- 结果文件：`results-final3-001-100.json`（最终全量 100 轮）；
  过程证据：`results-final2-001-100.json`、`results-stop-20.json`、`results-stop-40.json`、
  `results-stop-60.json`、`results-stop-80.json`、`results-stop-100.json`
- 主要代码入口：
  - `ui/src/components/ChatView/useConversationStream.ts`
  - `ui/src/conversation/data/optimisticCommands.ts`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/run/AgentRunInjectApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java`

## 结果

- 总轮次：100
- 无异常：100
- 记录异常：0
- 真实产品问题：0
- 场景分布：`inspect-current` 17、`agent-tree` 10、`search-old` 10、`search-clear` 10、
  `search-current` 10、`open-old-session` 10、`short-prompt` 10、`context` 10、
  `stop-refresh` 5、`burst-light` 5、`queue-draft` 3

## 已修复并复验

- ISSUE-012 快速连发吞中间消息：第 8/28/68/88 轮全部通过。live 页面能看到两条指导，停止刷新后队列摘要也能恢复两条。
- 短提示词刷新：第 5/15/25/35/45/55/65/75/85/95 轮全部通过。
- 队列草稿刷新恢复：第 9/49/89 轮全部通过。
- Agent 树入口、旧会话打开、会话搜索与清空、上下文面板：全部通过。

## 过程记录项（均已在最终全量中清零）

- 中间轮次第 20/40/60/80/100 轮曾出现 `stopped-state-not-visible`：数据库核对对应 run 均为
  `status=4`、`error_code=USER_STOP`。根因是脚本刷新后固定 400ms 采样，早于停止文案出现；
  不是停止失败。`runner.mjs` 已改为刷新后最多等待 20 秒“已停止”，再采样。
- 停止场景专项重跑：第 20/40/60/80/100 轮全部 `anomalies=[]`，`stopped=true`、
  `welcome=false`。
- 首轮第 87 轮曾出现 `script-error`：`page.fill could not verify the result: element is not connected`，
  由搜索框 DOM 重挂载引起；其它同场景 9 轮全部通过，属于脚本竞态，第二轮未复现。
- 最终全量第 1–100 轮：`anomalies=0`，无 `script-error`，含 5 次停止刷新全部通过。

## 结论

最终全量 100 组真实浏览器组合矩阵 `anomalies=0`，未发现新的产品 bug。ISSUE-012 从 4/100
复现降为 0/100。停止刷新 5 个场景在修正脚本采样时机后 5/5 通过。最终结论：真实产品问题 0。
