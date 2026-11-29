---
title: MRAG 召回评测与检索韧性契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool mrag eval rerank retry
source_zread:
supersedes:
superseded_by:
---

# MRAG 召回评测与检索韧性契约

## 适用范围

本文覆盖 MRAG 的 recall 评测、向量后端、文本 reranker 和瞬态重试策略。`docs/reference/mrag-workspace-contract.md` 负责工作台 API 与图片索引模式。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/mrag/eval/runner.py`
  - `cute-tool/cute_tool/tool/mrag/eval/metrics.py`
  - `cute-tool/cute_tool/tool/mrag/eval/trace.py`
  - `cute-tool/cute_tool/tool/mrag/eval/models.py`
  - `cute-tool/cute_tool/tool/mrag/storage/vector_store_factory.py`
  - `cute-tool/cute_tool/tool/mrag/rerank/text_reranker.py`
  - `cute-tool/cute_tool/tool/mrag/utils/retry_utils.py`
- 保护测试：
  - `cute-tool/tests/test_mrag_eval_runner.py`
  - `cute-tool/tests/test_mrag_eval_trace.py`
  - `cute-tool/tests/test_mrag_eval_models.py`
  - `cute-tool/tests/test_vector_store_delete_contract.py`
  - `cute-tool/tests/test_mrag_rerank.py`
  - `cute-tool/tests/test_mrag_retry_utils.py`
- 已知漂移：
  - 工作台文档不展开评测和重试口径。

## 召回评测

- 固定上报 top1、top3、top5、top10。
- 评测 trace 包含 7 个检索阶段的命中。
- 只有 `requires_retrieval=true` 的 query 进入评测。
- qrel 只有 `grade >= min_recall_grade` 才进入 gold set。
- 命中用 `canonical_key` 归一比较，避免同一证据不同表示造成假阴性。

## 向量后端与 rerank

- 当前仓库只有 Qdrant 一种向量后端；工厂直接构造，不再保留多后端插件假象。
- rerank 前统一裁剪文档长度，避免上游服务拒绝。
- `top_n` 默认返回全部候选，可通过环境变量收紧。

## 重试策略

- LLM 与 Embedding 的瞬态错误走统一 `call_with_retry()`。
- 流式调用在首包前失败才重试；首包后失败不能重放已发送给用户的 token。
- 重试次数、基础延迟、最大延迟可由配置控制。

## 关键不变量

- recall 指标口径固定，不能临时换 k。
- 不需要检索的 query 不能拉低或抬高分数。
- canonical key 是命中比较的稳定身份。
- Qdrant 是唯一后端事实。
- 流式首包后不重试。

## 变更记录

- 2026-11-29：根据第 37 轮只读审计新增。
