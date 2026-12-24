---
title: ChatView 只测不修十轮矩阵 2026-12-14
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Ego Lite ten-round report-only browser matrix, no code fixes
source_zread:
supersedes:
superseded_by:
---

# ChatView 只测不修十轮矩阵 2026-12-14

## 范围

本轮按用户要求连续测试 10 组真实浏览器场景，只记录问题，不改业务代码。
TaskSpace 22，脚本目录 `C:\Users\WWZ\ego\cute-ten-rounds-20261214\`。

## 十组结果

| 组 | 场景 | 结果 |
|---:|---|---|
| 1 | 搜索旧关键字 `121` | 命中旧会话，未见异常 |
| 2 | 搜索不存在关键字 | 正确显示“未找到匹配的会话” |
| 3 | 清空搜索 | 恢复最近会话列表；默认列表不含 `121` 属于分页范围，不是搜索失败 |
| 4 | 打开旧 Agent 会话 | 重试后成功打开，主区显示文件卡和终答 |
| 5 | 打开 Agent 树 | 树计数可见，未见异常 |
| 6 | HITL 刷新恢复 | 提问恢复，没有欢迎页 |
| 7 | HITL 选择蓝色并提交 | marker 终答出现，HITL 状态收口 |
| 8 | 快速连发 3 条指导 | 复现 ISSUE-012：live 只剩 base marker，三条指导 marker 不可见 |
| 9 | 停止后刷新 | 显示 `3 条已暂停`，三条指导摘要完整 |
| 10 | 上下文组件 | 弹层显示总量、分类百分比，`对话 <0.1%` 正常展开 |

## 记录

- ISSUE-012 再次稳定复现，证据：`04-rounds-6-10.mjs`。
- 第 3 组说明：搜索清空后只恢复普通最近列表，旧会话不一定在第一页；这与全量搜索命中不矛盾。
- 第 4/5 组第一次脚本没等到搜索结果，重试脚本 `03-rounds-4-5-retry.mjs` 通过；属于脚本等待时序，不是产品 bug。

## 结论

十轮中没有发现新的阻断性问题。唯一稳定复现的产品问题仍是 ISSUE-012；HITL、停止后队列恢复、上下文组件表现正常。
