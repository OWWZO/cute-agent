---
title: 排障手册索引
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: 全项目
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 排障手册索引

| 症状 | Runbook |
|---|---|
| 服务起不来 | [`service-wont-start.md`](service-wont-start.md) |
| POST 成功但没有 SSE 事件 | [`sse-no-events.md`](sse-no-events.md) |
| HITL 决策后续跑失败 | [`hitl-resume-failed.md`](hitl-resume-failed.md) |
| 回放缺事件 | [`replay-missing-events.md`](replay-missing-events.md) |
| MCP 超时 | [`mcp-timeout.md`](mcp-timeout.md) |
| E2B 沙箱绑定丢失 / 需要人工回切 | [`e2b-sandbox-binding-recovery.md`](e2b-sandbox-binding-recovery.md) |

新增 runbook 时必须包含：症状、先检查哪里、常见原因、对应代码入口、验证方式、回滚或降级方式、相关文档。
