---
title: 本地京东评论采集脚本契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: standalone local collector script outside agent runtime
source_zread:
supersedes:
superseded_by:
---

# 本地京东评论采集脚本契约

## 它解决什么问题

`jd_review_collector_drission_5cols.py` 是一个已经纳入 Git 的独立本地采集脚本。它不属于 Agent 主运行链路，也不是 `cute-tool` 工具目录的一部分；沉淀它的输入输出和边界，是为了避免后续维护者误把它当服务代码修改。

## 适用范围

- 从本地商品链接清单批量采集京东评价。
- 输出五列 CSV，供离线分析使用。
- 不作为 Agent 工具、HTTP API、定时任务或评测链路依赖。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `./jd_review_collector_drission_5cols.py`
- 保护测试：
  - 无独立测试文件；人工保护入口：`./jd_review_collector_drission_5cols.py`，按本契约检查输入输出、去重键和 CSV 列。
  - 语法检查：py_compile 目标同上。
- 已知漂移：
  - 该脚本依赖京东页面选择器与星级图片，页面结构变化时需要人工修正。

## 输入与输出

| 项目 | 值 |
|---|---|
| 输入文件 | `商品链接清单.csv` |
| 必需列 | `编号`、`商品链接` |
| 可选列 | `商品名称` |
| 输出目录 | `京东评论CSV输出` |
| 单商品上限 | 600 条评论 |
| CSV 列 | `用户id`、`评价时间`、`评价内容`、`评价评分`、`是否追评` |
| Chrome 调试端口 | `8890` |

输入也支持 `.xlsx` / `.xls`，由 `pandas.read_excel` 读取；CSV 使用 `utf-8-sig` 编码。

## 处理流程

1. 读取商品清单，提取 `item.jd.com/<sku>.html` 中的 SKU。
2. 用 DrissionPage 连接本地 Chrome 调试端口 `8890`。
3. 打开商品页，点击“全部评价”，定位 `#rateList` 滚动容器。
4. 从 `.jdc-pc-rate-card` 卡片中提取用户、日期、内容、星级和追评标记。
5. 星级图片通过 `requests` + `PIL` 统计红色列组，缓存到内存。
6. 按 `(用户id, 评价时间, 评价内容)` 去重。
7. 每累计 30 条保存一次；连续 10 次滚动没有新增数据则结束该商品。
8. 输出文件名包含编号、SKU、商品名和时间戳。

## 过滤规则

- 用户 id 不能为空。
- 日期必须规整为 `YYYY-MM-DD`。
- 评价内容至少 2 个字符，且不能是“此用户未...”模板。
- 星级必须解析为 1–5。
- 追评通过“购后 N 天追评”或“追评：”等文本判断。

## 依赖

- `DrissionPage`
- `pandas`
- `requests`
- `PIL`

## 关键不变量

- 这是独立脚本，Agent 主链路不得直接依赖它。
- 输出 CSV 使用 `utf-8-sig`，便于 Excel 打开。
- 去重键固定为 `(用户id, 评价时间, 评价内容)`。
- 单商品最多 600 条，避免无限滚动。
- 页面解析失败只打印失败原因，不中止其他商品。

## 修改检查清单

- 是否改变输入列名或输出列名？
- 是否改变去重键？
- 是否改变 Chrome 调试端口？
- 是否改变每商品上限或保存频率？
- 页面选择器变化时是否同步更新提取逻辑？
- 是否误把该脚本接入 Agent 运行链路？

## 相关文档

- `docs/COVERAGE-MATRIX.md`
- `docs/reference/tool-catalog.md`
