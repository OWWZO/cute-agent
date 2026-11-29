---
title: 如何重新生成架构图
type: how-to
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: docs/architecture
source_zread:
supersedes:
superseded_by:
---

# 如何重新生成架构图

## 什么时候用这篇

`docs/architecture/*.html/json` 或 `docs/architecture/runtime/*.html/json` 被标记为旧基线，需要重新生成时。

## 操作步骤

1. 先读 `docs/architecture/README.md` 与 `docs/architecture/runtime/README.md`，确认图表基线。
2. 记录当前 HEAD。
3. 修改对应 JSON 规格，而不是直接改 HTML。
4. 使用仓库现有的 `archify` 流程校验和交付。
5. 重新生成后更新 README 中的基线说明。
6. 如果暂时不能重生成，在 `docs/architecture/known-drift.md` 标记冻结状态。

## 验证方式

- 校验结果为 0 错误、0 警告。
- 图表内容与当前代码路径一致。
- README 中的图表清单、基线和核查状态同步更新。

## 常见失败

- JSON 路径指向旧类。
- 图表使用旧模块名。
- 只更新 HTML，没有更新 JSON 规格。
- 图表通过视觉检查，但事实基线过期。

## 回滚或清理

- 保留旧图作为历史材料时，先改名或登记到 `known-drift.md`。
- 不直接删除无法确认来源的图表。
- 回退时恢复对应 JSON、HTML 和 README 说明。
