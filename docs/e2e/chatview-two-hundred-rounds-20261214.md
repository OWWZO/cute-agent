---
title: ChatView 200 轮探索性矩阵问题记录 2026-12-14
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-14
verified_commit:
scope: Exploratory 200-round Ego Lite browser matrix after 100-round clean run
source_zread:
supersedes:
superseded_by:
---

# ChatView 200 轮探索性矩阵问题记录 2026-12-14

## 证据基线

- 代码基线：当前工作区（未提交）
- 浏览器：Ego Lite TaskSpace 28
- 服务：通过 `scripts/start-all.ps1` 一键启动，`8100/web/health=200`
- 登录账号：`root1`（沿用既有 E2E 脚本账号）
- 脚本目录：`C:\Users\WWZ\ego\cute-two-hundred-rounds-20261214\`
- 结果文件：`results-001-100.json`、`results-101-200.json`
- 说明：沿用 100 轮 runner，未改产品代码，未修测试脚本。

## 总览

- 总轮次：200
- 无异常：112
- 有断言记录：88
- 原始异常计数：88
- 本轮结论：**没有确认新的产品 bug**；异常来自测试夹具/账号数据错位与一个已知实时采样窗口问题。

## 异常分布

| 异常 | 次数 | 归类 |
| --- | ---: | --- |
| `old-session-search-not-visible` | 20 | 测试夹具前提不成立 |
| `old-session-not-opened` | 20 | 测试夹具前提不成立 |
| `tree-entry-missing` | 20 | 测试夹具前提不成立 |
| `known-recent-session-not-searchable` | 20 | 测试夹具前提不成立 |
| `ISSUE-012-guide-markers-missing-live` | 8 | 已知实时采样窗口观察 |

按场景：`search-old` 20、`open-old-session` 20、`agent-tree` 20、
`search-current` 20、`burst-light` 8。

## 根因分析

### 1. 旧会话/搜索/Agent 树类 80 条

runner 是为此前账号的既有数据写的：脚本搜索 `"121"`，要求打开标题包含
`这是 121 验收测试...` 的会话，并搜索 `TEN_BURST`。本次一键启动后登录的是 `root1`，
数据库核对：

- `root1` 的 `user_id` 为 `4336ccf6-893c-43c1-b560-076ef6d7f014`。
- 该用户下 `title LIKE '%121%'` 的会话数：0。
- 该用户下 `latest_query_text LIKE '%121%'` 的会话数：0。
- 该用户下 `latest_query_text LIKE '%TEN_BURST%'` 的会话数：0。

所以这 4 类共 80 条属于 fixture 前提不成立，不是“搜索坏了/树打不开”。同一批轮次里
`short-prompt`、`context`、`queue-draft`、`stop-refresh`、`inspect-current` 全部通过。

### 2. 快速连发 live 缺失 8 条

第 8/28/68/88/108/148/168/188 轮，`live=[]`，但刷新后 `seenAfterReload` 都能看到两条指导，
且队列摘要为 `2 条已暂停`。这与此前 ISSUE-012 已修后的表现一致：权威队列和刷新恢复正确，
只是脚本在 live 固定等待 1 秒采样，早于乐观/权威投影稳定。上一轮 100 轮最终全量未复现，
本次 8/20 复现，说明这个“live 采样窗口”仍偏窄，但刷新后数据没有丢。

## 已确认通过的场景

- `short-prompt` 20/20：新建短提示词、提交、刷新后 marker 可见、无欢迎页。
- `context` 20/20：上下文面板可打开并可见。
- `queue-draft` 10/10：运行 → 连发指导 → 停止 → 队列编辑 → 刷新，草稿恢复。
- `stop-refresh` 10/10：停止后刷新可见“已停止”，无欢迎页。
- `inspect-current` 30/30：当前会话状态可读，无异常。

## 后续建议（本轮不实施）

1. 若继续用这套 runner，先把旧会话 fixture 迁移到 `root1` 账号，或改用原账号 profile；
   否则 80 条断言会稳定重复，没有测试价值。
2. 把 `burst-light` 的 live 采样改成等待 marker 出现（最多 10 秒），而不是固定 1 秒；
   刷新后断言继续保留。
3. 若产品上希望 live 首帧绝对不闪空，需要单独做一轮“乐观行首帧可见性”专项；
   本轮证据只支持“刷新后不丢”，不支持“live 固定 1 秒一定可见”。

## 结论

本轮 200 次真实浏览器组合没有确认新的产品 bug。88 条异常中 80 条是脚本账号数据错位，
8 条是已知实时采样窗口问题；停止刷新、短提示词刷新、队列草稿恢复、上下文面板均稳定通过。
