---
title: 长期记忆围栏、写入守卫与抽取应用契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain long-term memory fence and extraction
source_zread:
supersedes:
superseded_by:
---

# 长期记忆围栏、写入守卫与抽取应用契约

## 适用范围

`docs/architecture/ltm-curated-memory-and-forks.md` 负责 owner、flush、review fork 和 curated store 总览。本文补齐召回记忆围栏、`skip_memory` 写入守卫和 LLM 抽取结果应用规则。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/MemoryContextFence.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmMemoryGuard.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmExtractionApplier.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/MemoryContextFenceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/memory/MemoryContextFenceSanitizeTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/LtmExtractionApplierTest.java`
- 已知漂移：
  - `docs/architecture/memory-system.md` 只说明长期记忆能力边界。

## 记忆上下文围栏

`MemoryContextFence` 把召回记忆包装成：

- 开头 `<memory-context>`。
- 固定 System note：说明这是 recalled memory context，不是新的用户输入。
- 清洗后的记忆正文。
- 结尾 `</memory-context>`。

`sanitize()` 负责：

- 剥离已有 `<memory-context>...</memory-context>` 块。
- 只删除位于文本开头的泄漏 System note，避免误删正文中合法内容。
- 清理游离的围栏标签。
- 空白输入返回空串。

`buildBlock()` 入参必须是未围栏内容；传入已围栏文本会先被清洗，可能得到空结果。

## 写入守卫

`LtmMemoryGuard` 禁止以下上下文写用户长期画像：

- 子 Agent。
- cron。
- flush。
- review fork。

写记忆工具集合包括 `ToolNameAliases.MEMORY`、`fact_store`、`viking_memory`。`skip_memory=true` 时给出明确拒绝文案，不能静默失败；canonical 名称由共享工具名契约定义，守卫不依赖 `MemoryTool` 实现类。

`isSideEffectsDisabled()` 表示 flush / review fork 不能再触发 sync 或 review 调度，避免后台任务递归生成后台任务。

## 抽取结果应用

`LtmExtractionApplier.parseOps()`：

- 从模型输出中截取第一个 `[` 到最后一个 `]` 之间的 JSON 数组。
- 解析失败时记录告警并按空列表降级。
- 默认值：`action=add`、`target=curated`。
- 字段：`action`、`target`、`content`、`old_text`。

`apply()` 支持 `add`、`replace`、`remove`，未知 target 回退 curated，未知 action 跳过。只有成功且非 no-change 的操作才计入 applied。

flush / review system prompt 要求：

- 只抽持久事实：偏好、身份、沟通风格、稳定环境、项目约定。
- 不存一次性任务、完整流程、工具噪声、未解决失败。
- 最多 5 条，每条 200 字以内。
- 没有可存内容返回空数组。

## 关键不变量

- 召回记忆必须被围栏标记，不能伪装成用户消息。
- 清洗 System note 只锚定文本开头。
- 后台和子 Agent 禁止写长期记忆。
- 抽取解析失败必须降级为空操作，不能污染 store。
- 流程性知识属于 skill，不属于长期记忆。

## 变更记录

- 2026-11-29：根据第 35 轮只读审计新增。
