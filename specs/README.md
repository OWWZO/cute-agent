# Specs 索引

> `specs/` 是已经落地的特性契约目录（spec-kit 编号功能规格），2026-12-24 架构降熵 P1 起纳入 Git。
> 未完成的变更请放 `openspec/changes/`，两者不合并、一起用，分工见根目录 `CLAUDE.md` 的 Specs and Plans 一节。
> 最后整理：2026-11-22

## 编号规则

- 目录名固定为 `三位编号-短横线描述`。
- 编号只增不改、不复用。
- 本次整理把重复编号改为：
  - `021-speckit-vibecoding-principles` -> `022-speckit-vibecoding-principles`
  - `025-rename-reactor-to-cute` -> `030-rename-reactor-to-cute`
- `025-tool-observation-token-frugality` 保持不动，因为数据库迁移注释引用了它。

## 目录

| 编号 | 特性 |
|---|---|
| 001 | `001-fix-role-library` |
| 002 | `002-agent-skill-mechanism` |
| 004 | `004-conversation-history-refactor` |
| 005 | `005-fix-history-replay` |
| 006 | `006-session-context-memory` |
| 007 | `007-freecode-session-compaction` |
| 008 | `008-fix-summary-markdown` |
| 009 | `009-mrag-capability-port` |
| 010 | `010-unify-cloud-vector-env` |
| 011 | `011-transcript-fact-persistence` |
| 012 | `012-transcript-block-refactor` |
| 013 | `013-dialogue-persistence` |
| 014 | `014-tool-output-refactor` |
| 015 | `015-session-image-edit-bridge` |
| 017 | `017-conversation-history-projector-replay` |
| 019 | `019-agent-ddd-convergence` |
| 020 | `020-prune-agent-bridges` |
| 021 | `021-browser-adapter-pipeline-bsk-backend` |
| 022 | `022-speckit-vibecoding-principles` |
| 023 | `023-hermes-ltm-transplant` |
| 024 | `024-hermes-full-compact` |
| 025 | `025-tool-observation-token-frugality` |
| 026 | `026-stateless-tool-contract-convergence` |
| 027 | `027-im-channel-qq` |
| 028 | `028-agent-timeline-item-protocol` |
| 029 | `029-agent-timeline-consolidation` |
| 030 | `030-rename-reactor-to-cute` |
