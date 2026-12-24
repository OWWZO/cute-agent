# 黄金样本（Golden Samples）

本目录是 AIHOT → Java 移植的对拍基线，对应 `specs/033-aihot-java-port/tasks.md` 的 T152。

## 文件

| 文件 | 规模 | 用途 |
|---|---|---|
| `manifest.json` | — | 版本、计数、采集时阈值、标注审核状态 |
| `selection.jsonl` | 120 条（select 55 / reject 50 / either 15） | 对比预筛、双评分和精选结果；格式兼容 AIHOT `scripts/eval-selection.ts` |
| `relations.jsonl` | 120 对（四分类各 30） | 对比事件关系四分类和合并决策；格式兼容 AIHOT `scripts/eval-relations.ts` |
| `heat-top20.json` | 20 个事件 | 对比 48 小时窗口、24 小时半衰期、Top 20 排序 |
| `daily-reports.json` | 4 个自然日 | 对比日报头条、栏目、同事件单条、跟进与空期行为 |
| `public-outlets.json` | 24 条 | 覆盖 API、RSS、Agent Markdown、MCP、站点 API、ETag/304 与撤回可见性 |

## 生成与版本

- 生成脚本：`scripts/hotspot/build-golden.mjs`（仅使用 Node 内置模块，确定性输出）。
- 重新生成：`node scripts/hotspot/build-golden.mjs`。
- 样本由 AI 辅助初标，`manifest.json` 中 `labelReviewStatus` 保持 `ai-drafted-pending-user-spot-check`，
  待用户抽检确认后再更新为已确认。
- 模型、提示词、精选阈值、归组阈值任一变化后，都必须重跑本样本并记录版本差异。

## 对拍约定

- 参照站：`D:\aihot\AIHOT-main` 通过 Docker 运行，路径前缀 `/api/v1`、`/api`、`/feed`。
- Java 站：热点路由前缀 `/api/hotspot/v1`、`/api/hotspot/site`、`/api/hotspot`。
- 两边使用同一个本地假模型服务（`scripts/hotspot/fake-openai`），不调用付费模型。
- 对拍输出写入带时间戳的报告，不直接修改本目录样本。
