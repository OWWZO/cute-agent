---
title: ChatView 只测不修百轮矩阵 2026-12-14
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Ego Lite 100-round report-only browser matrix, no code fixes
source_zread:
supersedes:
superseded_by:
---

# ChatView 只测不修百轮矩阵 2026-12-14

## 范围

本轮按用户要求连续跑 100 组真实浏览器测试，只记录问题，不修业务代码。
TaskSpace 23，脚本目录 `C:\Users\WWZ\ego\cute-hundred-rounds-20261214\`。

结果文件：

- `results-001-010.json`
- `results-011-020.json`
- `results-021-040.json`
- `results-041-060.json`
- `results-061-080.json`
- `results-081-100.json`

## 统计

- 总轮次：100
- 无异常：85
- 记录异常：15
- 真实产品问题复现：ISSUE-012 共 4 次
- 脚本/时序问题：11 次

## 场景分布

- 搜索旧会话、无结果、清空恢复、搜索当前会话。
- 打开旧 Agent 会话和 Agent 树。
- 短 prompt 提交后刷新。
- 上下文组件打开与分类展示。
- 快速连发两条指导后停止刷新。
- 队列编辑草稿刷新恢复。
- 停止后刷新。

## 产品问题

### ISSUE-012

第 8、28、68、88 组共 4 次复现快速连发吞中间消息：运行中连发两条指导后，
live 采样看不到指导 marker；停止刷新后能看到两条消息进入 `已暂停`，但用户当前视图中中间 marker 曾消失。

## 脚本/时序问题

- `short-prompt-marker-missing-after-refresh`：6 次。刷新发生在终答收口前，不能判定为产品 bug。见 TL-12。
- `stopped-state-not-visible` / `stopped-queue-not-visible`：4 次。单条短任务停止后本来没有队列，断言目标错误。见 TL-13。
- `queue-draft-not-restored`：1 次。第 9 组的 `draftBefore` 采样时草稿还未写入，刷新后反而恢复出 marker，属于采样时序。

## 结论

百轮测试没有发现新的阻断性产品 bug。唯一稳定复现的产品问题仍是 ISSUE-012；
其它异常均为脚本等待或断言口径问题，已记录在问题总账中。
