---
title: ChatView 只测不修组合矩阵 2026-12-14 第三轮
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Ego Lite report-only browser matrix round 3, no code fixes
source_zread:
supersedes:
superseded_by:
---

# ChatView 只测不修组合矩阵 2026-12-14 第三轮

## 范围

本轮继续只测试、只记录，不修业务代码。TaskSpace 21，脚本目录
`C:\Users\WWZ\ego\cute-report-only-3-20261214\`。

## 覆盖路径

- 长任务运行中快速连发 3 条指导，观察队列与刷新后保留情况。
- 停止后继续发送，选择“清空后发送”。
- 停止后展开队列、编辑第一条、刷新检查草稿恢复。
- 撤销并编辑后改 prompt 重发。
- 停止后立刻发下一轮，等待完整终答并刷新。

## 结果

### 已知问题复现

- ISSUE-012：快速连发 3 条指导时，第 1/2 条分别显示 `1 条排队`、`2 条排队`，第 3 条后队列和 marker 都消失；live 与刷新后只剩 base marker。

### 未形成产品 bug 证据

- 队列编辑草稿刷新恢复：点“编辑”后输入框载入对应 marker，队列从 `2 条已暂停` 变 `1 条已暂停`，刷新后草稿仍在。
- 停止后新发消息并选择“清空后发送”：旧队列消失，新任务进入运行。
- 停止后立即重发：完整等待后新终答 `STOP2_NEXT...` 正常出现，刷新后保留，没有空轨迹。

### 脚本限制

- TL-11：停止按钮定位必须用 `css:button[aria-label='停止']`，不能只按可见文本“停止”。
- 撤销并编辑脚本未在正确时间点命中入口，本轮不能作为 ISSUE-005 新证据。

## 结论

本轮唯一稳定复现的产品问题仍是 ISSUE-012。队列编辑恢复、停止后清空队列发送、停止后立即重发都没有发现新问题。
