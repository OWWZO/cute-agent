---
title: PR OpenCodeReview 自动化契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: GitHub Actions pull request code review automation
source_zread:
supersedes:
superseded_by:
---

# PR OpenCodeReview 自动化契约

## 它解决什么问题

`.github/workflows/ocr-review.yml` 不是普通 CI 脚本，而是一套以 PR 为触发点的自动代码审查入口。本文记录触发条件、权限、固定版本、增量审查、sticky 总结和提示词边界，便于排障和审计。

## 适用范围

- master 分支上的 PR opened / synchronize / reopened / ready_for_review。
- OpenCodeReview GitHub Action。
- PR 评论中的 sticky 审查总结。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `.github/workflows/ocr-review.yml`
  - `docs/dev-ops/observability.md`
- 保护测试：
  - 无单元测试；排障入口是 Actions 运行日志与 workflow 文件本身。
- 已知漂移：
  - observability 文档此前只把该文件当 CI 名称索引，没有展开行为契约。

## 触发与权限

workflow 使用 `pull_request_target`，只对 `master` 分支的以下事件触发：`opened`、`synchronize`、`reopened`、`ready_for_review`。

权限被限制为：

- `contents: read`
- `pull-requests: write`

这是为了允许写 PR 评论，同时避免 checkout 与执行 PR 分支代码带来的提权风险。当前 workflow 没有 checkout PR 代码步骤。

并发组按 PR number 隔离，`cancel-in-progress: true`；同一 PR 多次 push 时旧审查任务会被取消。

## 固定版本与参数

- Action pin 到固定 commit：`alibaba/open-code-review@189be5b024d3309dd10fdc8cd8ee31b2530c210b`。
- `ocr_version` 固定为 `1.12.5`。
- `llm_url`、`llm_auth_token` 来自 Actions secrets。
- `llm_model` 来自 Actions vars。
- `llm_use_anthropic=false`，`language=Chinese`。
- 并发审查 4，单任务超时 30，effort 为 medium。
- `stream_progress=true`、`upload_artifacts=true`、`sticky_summary=true`、`incremental=true`。

固定 commit 和固定 OCR 版本是结果可复现的一部分；不要随手改成 floating tag。

## 审查边界

background 提示词要求优先检查：

- 正确性；
- 安全性；
- 并发；
- 数据完整性；
- API 兼容性；
- 意外泄露密钥。

提示词明确项目是 Java Spring Boot 多模块、React 和 Python 混合项目。它不替代人工审查，也不应被当作自动合并依据。

incremental 表示按 PR 增量审查；sticky summary 会让总结评论在同一 PR 上更新，而不是每次 push 都刷屏。

## 关键不变量

- 只跑 master 目标 PR。
- 不 checkout 并执行 PR 分支代码。
- 权限最小化，只给读代码和写 PR 评论。
- action 与 OCR 版本固定。
- 同一 PR 并发运行互相取消。
- 密钥只来自 secrets，不写在 workflow 里。
- incremental + sticky summary 避免重复评论。

## 修改检查清单

- 是否改变触发事件或目标分支？
- 是否新增 checkout PR 代码步骤？
- 是否扩大 permissions？
- 是否改变 action pin 或 OCR 版本？
- 是否改变 sticky / incremental 设置？
- 是否把密钥写进普通变量或日志？
- 是否同步 observability 入口说明？

## 相关文档

- `docs/dev-ops/observability.md`
- `docs/reference/testing-contract.md`
