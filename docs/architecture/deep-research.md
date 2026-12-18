---
title: 深度研究与 DeepSearch 工具链
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-02
verified_commit: 86e17304
scope: deepsearch java tool + python tool + frontend cards
source_zread:
supersedes:
superseded_by:
---

# 深度研究与 DeepSearch 工具链

## 它解决什么问题

本文说明 DeepSearch 从 Java 工具调用、Python 执行到前端阶段卡片展示的端到端链路。

## 当前系统怎么做

Java 侧入口是 `DeepSearchTool.java`，负责阶段事件映射、结构化结果构建和文件命名策略。实际深度检索能力在 `cute-tool/cute_tool/tool/deepsearch.py`。前端 `deep_search` 事件由 `utils/chat.ts` 投影成查询分解、搜索、章节总结、报告等卡片，并在工作区展示报告产物。

`deep_search` 的参数契约只把 `query` 设为必填；`reportFileName` 可选，不传时由 `DeepSearchFileNamePolicy` 生成 `深度搜索报告-<HHmmssSSS>.md` 的唯一默认名，长度上限 20 个字符（含扩展名）。执行入口继续用 `DeepSearchFileNamePolicy` 统一清洗非法名称，Schema、AgentPrompt 和运行时回退保持同一语义。

Python 搜索默认使用 `USE_SEARCH_ENGINE=auto`，按与 Java WebSearch 相同的 provider 顺序回退；显式逗号列表才切换为多引擎并发。搜索 provider 与调度器分别在 `search_component/core/registry.py` 和 `search_component/core/router.py`。

## 模块边界

- `domain/.../runtime/tool/common/DeepSearchTool.java`：Agent 工具与阶段事件。
- `cute-tool/cute_tool/tool/deepsearch.py`：Python 检索与报告能力。
- `ui/src/utils/chat.ts`、`ui/src/utils/deepSearch.test.ts`：前端投影。
- `ui/src/components/ActionPanel/`：报告预览。

## 主调用链

1. 模型调用 DeepSearch 工具。
2. Java 工具准备查询、阶段事件和文件命名。
3. Python 工具执行搜索、章节总结和报告生成。
4. 阶段事件进入 SSE/timeline。
5. 前端合并同组查询卡并切换阶段状态。
6. 报告产物进入工作区预览。

## 关键不变量

- extend / search / report 阶段要复用同一组查询卡身份。
- 章节包含多个关键词时不能拆成多张卡。
- 实时 search 帧携带章节分组时不能再按关键词二次拆分。
- 报告阶段不能覆盖已有搜索完成卡片。
- 历史快照和实时流要产生相同的阶段分工。
- 文件命名要稳定，便于 artifact 映射。
- `reportFileName` 的 Schema 必填项与执行回退不能冲突；当前契约是可选并默认带时间戳的唯一名，避免同会话多次研究同名覆盖。

## 已知偏差

- `docs/plans/active/2026-11-12-deepsearch-iterative-editing-plan.md` 是演进计划，不是当前契约。
- DeepSearch 大量行为由前端测试固化，修改时优先跑相关测试。

## 相关决策

- Java 负责工具协议，Python 负责检索执行，前端负责阶段卡片语义。
- 查询身份由稳定字段维护，messageTime 不改变身份。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchTool.java`
  - `cute-tool/cute_tool/tool/deepsearch.py`
- 保护测试：
  - `ui/src/utils/deepSearch.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DeepSearchLlmObservationTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchStageEventMapperTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/DeepSearchToolSchemaTest.java`
- 修改检查清单：
  - 是否改变阶段事件顺序？
  - 是否改变查询卡身份？
  - 是否影响报告 artifact 映射？
  - 是否同步 `reportFileName` 的 Schema、提示词与运行时回退？
  - 是否同步实时流与历史回放？
