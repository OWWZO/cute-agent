# Research: Hermes-Style Full Context Compaction

## Decision 1: Align full compact only; skip microcompact and tool prune

- **Decision**: 本期只改造 full LLM compaction；microcompact 保持现状（默认关闭）；不移植 Hermes 压缩前 `_prune_old_tool_results`。
- **Rationale**: Spec / 澄清明确 Out of Scope；降低变更面，避免与实验性 micro 路径纠缠。
- **Alternatives considered**:
  - 同步移植 tool prune：用户明确排除
  - 先开 microcompact：仍属实验，不在本期验收

## Decision 2: Disable session-memory fast path as primary strategy

- **Decision**: `session-memory-enabled` 默认 `false`；超阈值且已有摘要时走 iterative LLM update，而不是「旧摘要 + 新 tail 丢 middle」。
- **Rationale**: Spec US2 / FR-005；现网快路径会静默丢失中间轮次。
- **Alternatives considered**:
  - 保留快路径作默认：与 Hermes 全量路径冲突
  - 删除代码：无必要；可留作显式调试开关

## Decision 3: Structured checkpoint prompt + reference-only handoff wrap

- **Decision**: 用 Hermes 风格 sections（Historical Task Snapshot / Goal / … / Critical Context）替换 `<analysis>/<summary>`；注入使用 `[CONTEXT COMPACTION — REFERENCE ONLY]` 前缀 + END marker；持久记忆措辞改为本产品 curated LTM / prompt memory。
- **Rationale**: 减少 summarizer 人格泄漏与“继续摘要任务”；对齐 Spec FR-006/013/022。
- **Alternatives considered**:
  - 只改 wrap 不改 sections：任务保真不足
  - 原样拷贝 MEMORY.md/USER.md 文案：本仓库无对应文件语义

## Decision 4: Window = protected head + summarized middle + recent tail

- **Decision**:
  - 首次压缩：`protect-first-n=3` 早期非 system 消息 verbatim
  - 已有 handoff 后：额外 head 保护衰减为 0
  - 尾部预算：`threshold * summary-target-ratio`（默认 0.20），软顶 1.5x，消息地板 `protect-last-n`（硬顶 8）
  - 强制把最新可行动 user 与最新可见 assistant 拉入 tail
- **Rationale**: Spec US3；避免当前任务与最后可见回复只存在于不透明摘要。
- **Alternatives considered**:
  - 继续 keep-min/max tokens 选尾：无法强制锚点
  - 永久保护早期 head：导致化石化（Hermes #11996）

## Decision 5: Serialize middle as labeled text with size caps

- **Decision**: 摘要输入序列化为 `[USER]/` / `[ASSISTANT]:` / `[TOOL RESULT id]:`；单条 6000（头 4000 + 尾 1500）；tool args 截断；整段 160000 保头尾；图片→`[image]`；不序列化 `reasoningContent`。
- **Rationale**: 对齐 Hermes summarizer 输入形态，控制摘要模型上下文。
- **Alternatives considered**:
  - 直接把 Message 列表当 chat 发给摘要模型：角色/工具结构更难控且更费 token
  - 仅 4000 硬截断无尾部：丢失结尾错误信息

## Decision 6: Ground Historical Task Snapshot deterministically

- **Decision**: 摘要生成后，用真实最新可行动 user 原文覆写 `## Historical Task Snapshot`（含 reverse signal 取消在途任务）。
- **Rationale**: Spec FR-014；不信任 LLM 复述当前任务。
- **Alternatives considered**:
  - 只靠提示词：仍会改写/漏写
  - 把最新 user 永远留在 tail 且不写 snapshot：尾部预算压力大时仍可能丢语义锚点

## Decision 7: Dynamic handoff role or merge-into-tail

- **Decision**: 按模板可见角色（跳过 TOOL、纯 tool_calls ASSISTANT）选择 USER/ASSISTANT；两边冲突则 merge 进合适 tail 消息，使用 PRIOR CONTEXT / delimiter / END marker。
- **Rationale**: Spec US5 / FR-015；避免严格交替校验毒化会话。
- **Alternatives considered**:
  - 永远 USER：实现简单，但部分模板会 user→user 失败
  - 永远 ASSISTANT：零 user 存活时部分后端拒绝

## Decision 8: Failure taxonomy — fallback vs abort vs drop-oldest

- **Decision**:
  - 瞬时失败 / 超时（>120s）/ 熔断打开 → `local-fallback`
  - 永久鉴权/配额失败 → `abort-unchanged`（不改写、不 fallback、不 drop）
  - handoff 后仍超阈值 → `drop-oldest`
  - 成功 LLM → `full-llm`
- **Rationale**: Spec 澄清五项决策；兼顾连续性与不可恢复失败安全。
- **Alternatives considered**:
  - 失败一律 drop-oldest：丢失 handoff
  - 永久失败也 fallback：可能在配额耗尽时继续改写投影

## Decision 9: Prompt-only secret guidance (no scanner this milestone)

- **Decision**: 提示词要求不要保留原始密钥；本期不做确定性密钥扫描/替换。
- **Rationale**: Spec 澄清明确选择；降低实现与误杀风险。
- **Alternatives considered**:
  - Hermes 式规则脱敏：可后续 hardening
  - 压缩前剔除疑似含密消息：上下文损失大

## Decision 10: Audit must distinguish four outcome strategies

- **Decision**: `ai_agent_working_memory_compaction.strategy`（及日志）必须能区分 `full-llm` / `local-fallback` / `abort-unchanged` / `drop-oldest`；`abort-unchanged` 即使不持久化投影也要可观测。
- **Rationale**: Spec FR-026 / SC-009。
- **Alternatives considered**:
  - 只记 success/fail：无法区分降级路径
  - 仅日志不入审计表：排障弱

## Decision 11: No schema change; reuse working-memory projection

- **Decision**: 不新增表；继续 INVALID 旧 READY turns + 写 compaction turn + audit 行。
- **Rationale**: 项目硬约束与现网闭环已足够；本期是算法/提示词对齐。
- **Alternatives considered**:
  - 为 handoff 单独加 metadata 列：可用内容前缀识别，避免迁移
  - 改 ledger：违反持久化硬约束
