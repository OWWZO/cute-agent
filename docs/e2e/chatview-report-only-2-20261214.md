---
title: ChatView 只测不修组合矩阵 2026-12-14 第二轮
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Ego Lite report-only browser matrix round 2, no code fixes
source_zread:
supersedes:
superseded_by:
---

# ChatView 只测不修组合矩阵 2026-12-14 第二轮

## 范围

本轮继续只测试、只记录，不修业务代码。TaskSpace 20，脚本目录
`C:\Users\WWZ\ego\cute-report-only-2-20261214\`。

## 已补测

- 通过搜索 `121` 打开含 `121-a.txt / 121-b.txt` 的旧会话。
- 打开文件卡、页面刷新、右侧预览刷新。
- 观察右侧活动预览标签：打开 `121-a.txt` 后，活动标签文本出现 `121-a.txt`；页面刷新后活动标签回到 `121-b.txt`。
- 点击终答正文里的 `121-a.txt` 链接，会新开原始内容页，不进入右侧预览。

## 记录

- 更新 TL-09：文件预览脚本要用 DOM 精确读取右侧预览区文本；`body.innerText` 会被终答表格中的 `hello-a/hello-b` 干扰。
- 新增 TL-10：正文文件链接打开原始内容新标签，不是右侧预览；右侧预览必须用文件卡“打开”按钮。

## 结论

这一轮没有新增产品 bug。文件预览缓存场景本身没有足够证据判定异常：右侧活动标签在页面刷新后回到 `121-b.txt`，但这是否属于期望的预览会话恢复策略，需要产品定义；当前只记录，不修复。
