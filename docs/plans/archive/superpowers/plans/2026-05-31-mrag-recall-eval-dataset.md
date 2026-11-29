# MRAG Recall Evaluation Dataset Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为当前 `reactor-tool` 的 MRAG 主链路实现一套可落地的召回评测能力，支持构建 `queries/qrels/chunk_manifest` 数据集，并基于真实内部检索 trace 计算首轮、多轮、merge 后、rerank 后的召回率。

**Architecture:** 本方案不走 `/mragQuery` SSE 黑盒接口，而是在 `AgenticRAG` 内抽取可复用的内部检索 trace，再用独立的 `eval` 包把运行时 payload 映射为稳定 `canonical_key`，最后由 CLI 读取 JSONL 数据集并输出 recall 指标。为了让标注集可长期复用，评测集 gold 不直接依赖 `file_sorted/image_id/page_id`，而统一落到由 payload 派生的稳定键。

**Tech Stack:** Python 3.11、Pydantic v2、Qdrant 1.15.1、pytest、uv、现有 `reactor_tool.tool.mrag` 检索链路

---

## File Structure

### Create

- `reactor-tool/reactor_tool/tool/mrag/eval/__init__.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/models.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/canonical_keys.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/dataset.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/trace.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/metrics.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/runner.py`
- `reactor-tool/reactor_tool/tool/mrag/eval/cli.py`
- `reactor-tool/tests/test_mrag_eval_models.py`
- `reactor-tool/tests/test_mrag_eval_canonical_keys.py`
- `reactor-tool/tests/test_mrag_eval_runner.py`
- `reactor-tool/evals/mrag/README.md`
- `reactor-tool/evals/mrag/sample/queries.jsonl`
- `reactor-tool/evals/mrag/sample/qrels.jsonl`

### Modify

- `reactor-tool/reactor_tool/tool/mrag/query/aigent.py:180-326`
- `reactor-tool/reactor_tool/tool/mrag/storage/qdrant_vector_store.py:533-759`

### Responsibility Map

- `models.py`: 定义 query、qrel、manifest、report 的 Pydantic 模型。
- `canonical_keys.py`: 把 text / image / page / ocr_text / caption payload 统一映射为稳定 `canonical_key`。
- `trace.py`: 定义内部检索 trace DTO，描述每轮 raw hits、merge hits、rerank hits。
- `dataset.py`: 负责 JSONL 读写和 `chunk_manifest` 导出。
- `metrics.py`: 负责 `recall@k` 和按阶段分桶的聚合计算。
- `runner.py`: 负责驱动 `AgenticRAG` 生成 trace，并用 qrels 计算报表。
- `cli.py`: 提供 `export-manifest` 和 `recall` 两个命令。
- `aigent.py`: 从现有 `run()` 中抽取可复用的内部检索 trace，避免评测逻辑重写一套检索流程。
- `qdrant_vector_store.py`: 为文本/图片/页面集合补 `scroll_payloads()`，支撑 manifest 导出。

## Verification Commands

- `cd reactor-tool && uv run pytest tests/test_mrag_eval_models.py tests/test_mrag_eval_canonical_keys.py -q`
- `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py -q`
- `cd reactor-tool && uv run python -m reactor_tool.tool.mrag.eval.cli export-manifest --kb-id kb-test --output evals/mrag/sample/chunk_manifest.jsonl`
- `cd reactor-tool && uv run python -m reactor_tool.tool.mrag.eval.cli recall --kb-id kb-test --dataset-dir evals/mrag/sample`

## Task 1: Define Dataset Schema And Stable Canonical Keys

**Files:**
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/models.py`
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/canonical_keys.py`
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/dataset.py`
- Create: `reactor-tool/tests/test_mrag_eval_models.py`
- Create: `reactor-tool/tests/test_mrag_eval_canonical_keys.py`

- [ ] **Step 1: Write the failing schema and canonical-key tests**

```python
# reactor-tool/tests/test_mrag_eval_models.py
from pydantic import ValidationError

from reactor_tool.tool.mrag.eval.models import GoldEvidence, QueryRecord, QrelRecord


def test_query_record_should_default_to_retrieval_path():
    record = QueryRecord(query_id="q1", kb_id="kb-test", query="审批流程在哪一页")
    assert record.retrieval_required is True
    assert record.direct_image_qa is False
    assert record.requires_multi_round is False


def test_qrel_record_should_require_grade_between_zero_and_two():
    try:
        QrelRecord(
            query_id="q1",
            gold_evidences=[GoldEvidence(type="text", canonical_key="ck1", grade=3)],
        )
    except ValidationError as exc:
        assert "grade" in str(exc)
    else:
        raise AssertionError("grade=3 should fail validation")
```

```python
# reactor-tool/tests/test_mrag_eval_canonical_keys.py
from reactor_tool.tool.mrag.eval.canonical_keys import build_canonical_key


def test_should_fold_image_and_ocr_payload_into_same_key():
    image_payload = {
        "chunk_type": "image",
        "filename": "审批手册.pdf",
        "image_path": "work/images/image_01.png",
    }
    ocr_payload = {
        "chunk_type": "ocr_text",
        "filename": "审批手册.pdf",
        "image_path": "work/images/image_01.png",
        "text": "上传附件按钮位于右上角",
    }
    assert build_canonical_key(image_payload) == build_canonical_key(ocr_payload)


def test_should_generate_different_keys_for_different_text_chunks():
    left = {
        "chunk_type": "text",
        "filename": "审批手册.pdf",
        "split_type": "default",
        "text": "上传附件按钮位于右上角",
    }
    right = {
        "chunk_type": "text",
        "filename": "审批手册.pdf",
        "split_type": "default",
        "text": "审批通过后系统会发送站内信",
    }
    assert build_canonical_key(left) != build_canonical_key(right)
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_models.py tests/test_mrag_eval_canonical_keys.py -q`

Expected: FAIL with `ModuleNotFoundError: No module named 'reactor_tool.tool.mrag.eval'`

- [ ] **Step 3: Implement the dataset models and canonical-key builder**

```python
# reactor-tool/reactor_tool/tool/mrag/eval/models.py
from typing import Literal, Optional

from pydantic import BaseModel, Field

EvidenceType = Literal["text", "image", "page"]


class QueryRecord(BaseModel):
    query_id: str
    kb_id: str
    query: str
    retrieval_required: bool = True
    direct_image_qa: bool = False
    requires_rewrite: bool = False
    requires_multi_round: bool = False
    difficulty: Literal["easy", "medium", "hard"] = "medium"


class GoldEvidence(BaseModel):
    type: EvidenceType
    canonical_key: str
    grade: int = Field(default=2, ge=0, le=2)


class QrelRecord(BaseModel):
    query_id: str
    gold_evidences: list[GoldEvidence]
    gold_answer: Optional[str] = None


class ChunkManifestRecord(BaseModel):
    canonical_key: str
    type: EvidenceType
    title: str
    text_preview: str = ""
    runtime_key: str = ""
    source_file: str = ""
    image_url: str = ""
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/canonical_keys.py
import hashlib
import os
import re


def _normalize_text(text: str) -> str:
    return re.sub(r"\s+", " ", (text or "").strip())


def _hash_key(*parts: str) -> str:
    raw = "|".join(parts)
    return hashlib.sha1(raw.encode("utf-8")).hexdigest()


def build_canonical_key(payload: dict) -> str:
    chunk_type = payload.get("chunk_type", "")
    filename = payload.get("filename", "")

    if chunk_type == "text":
        return _hash_key("text", filename, payload.get("split_type", "default"), _normalize_text(payload.get("text", "")))

    if chunk_type in {"image", "ocr_text", "caption"} and payload.get("image_path"):
        return _hash_key("image", filename, os.path.basename(payload["image_path"]))

    if chunk_type in {"page", "ocr_text", "caption"} and payload.get("page_path"):
        return _hash_key("page", filename, os.path.basename(payload["page_path"]))

    raise ValueError(f"Unsupported payload for canonical key: {payload}")
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/dataset.py
import json
from pathlib import Path
from typing import Iterable, TypeVar

from pydantic import BaseModel

T = TypeVar("T", bound=BaseModel)


def load_jsonl(path: str | Path, model_cls: type[T]) -> list[T]:
    records: list[T] = []
    with open(path, "r", encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line:
                continue
            records.append(model_cls.model_validate(json.loads(line)))
    return records


def dump_jsonl(path: str | Path, records: Iterable[BaseModel]) -> None:
    with open(path, "w", encoding="utf-8") as handle:
        for record in records:
            handle.write(record.model_dump_json(exclude_none=True, ensure_ascii=False) + "\n")
```

- [ ] **Step 4: Run tests to verify the new schema layer passes**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_models.py tests/test_mrag_eval_canonical_keys.py -q`

Expected: PASS with `4 passed`

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/eval/models.py reactor-tool/reactor_tool/tool/mrag/eval/canonical_keys.py reactor-tool/reactor_tool/tool/mrag/eval/dataset.py reactor-tool/tests/test_mrag_eval_models.py reactor-tool/tests/test_mrag_eval_canonical_keys.py
git commit -m "feat: add mrag eval dataset schema"
```

## Task 2: Extract Internal Retrieval Trace From AgenticRAG

**Files:**
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/trace.py`
- Modify: `reactor-tool/reactor_tool/tool/mrag/query/aigent.py:180-326`
- Create: `reactor-tool/tests/test_mrag_eval_runner.py`

- [ ] **Step 1: Write the failing trace collection test**

```python
# reactor-tool/tests/test_mrag_eval_runner.py
from unittest.mock import patch

from reactor_tool.tool.mrag.query.aigent import AgenticRAG


def test_collect_retrieval_trace_should_record_rounds_and_rerank():
    fake_hits = [[
        {"score": 0.91, "payload": {"chunk_type": "text", "filename": "审批手册.pdf", "text": "上传附件按钮位于右上角", "split_type": "default"}},
        {"score": 0.78, "payload": {"chunk_type": "page", "filename": "审批手册.pdf", "page_path": "pages/page_01.png", "image_url": "http://img/1.png"}},
    ]]

    with patch("reactor_tool.tool.mrag.query.aigent.QueryProcessor.simple_query_check", return_value=False), \
         patch("reactor_tool.tool.mrag.query.aigent.QueryProcessor.extend_questions", return_value=[]), \
         patch("reactor_tool.tool.mrag.query.aigent.QueryProcessor.generate_next_instruction", return_value={"is_answer": 1, "rewrite_query": "", "reason": "enough"}), \
         patch("reactor_tool.tool.mrag.query.aigent.get_text_reranker") as reranker:
        reranker.return_value.rerank.return_value = [0.95]
        agent = AgenticRAG(kb_id="kb-test")
        agent.multi_retrieval = lambda questions: fake_hits

        trace = agent.collect_retrieval_trace("附件入口在哪")

    assert trace.rounds[0].queries == ["附件入口在哪"]
    assert trace.merged_text_hits[0].score == 0.95
    assert trace.answer_image_urls == ["http://img/1.png"]
```

- [ ] **Step 2: Run the trace test to verify it fails**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py::test_collect_retrieval_trace_should_record_rounds_and_rerank -q`

Expected: FAIL with `AttributeError: 'AgenticRAG' object has no attribute 'collect_retrieval_trace'`

- [ ] **Step 3: Implement trace DTOs and refactor AgenticRAG**

```python
# reactor-tool/reactor_tool/tool/mrag/eval/trace.py
from pydantic import BaseModel


class TraceHit(BaseModel):
    stage: str
    round_index: int
    query: str
    score: float
    chunk_type: str
    runtime_key: str = ""
    canonical_key: str = ""
    payload: dict


class TraceRound(BaseModel):
    round_index: int
    queries: list[str]
    raw_hits: list[TraceHit]


class RetrievalTrace(BaseModel):
    question: str
    rounds: list[TraceRound]
    merged_text_hits: list[TraceHit]
    merged_image_hits: list[TraceHit]
    merged_page_hits: list[TraceHit]
    answer_image_urls: list[str]
```

```python
# reactor-tool/reactor_tool/tool/mrag/query/aigent.py
from ..eval.canonical_keys import build_canonical_key
from ..eval.trace import RetrievalTrace, TraceHit, TraceRound


def _runtime_key(payload: dict) -> str:
    return payload.get("file_sorted") or payload.get("image_id") or payload.get("page_id") or ""


def _to_trace_hit(stage: str, round_index: int, query: str, item: dict) -> TraceHit:
    payload = item["payload"]
    return TraceHit(
        stage=stage,
        round_index=round_index,
        query=query,
        score=item.get("score", 0.0),
        chunk_type=payload.get("chunk_type", ""),
        runtime_key=_runtime_key(payload),
        canonical_key=build_canonical_key(payload),
        payload=payload,
    )


class AgenticRAG:
    def collect_retrieval_trace(self, question: str, image_urls: list[str] | None = None) -> RetrievalTrace:
        # 复用现有 simple check、子问题扩展、多轮检索、merge、rerank 逻辑；
        # 这里只返回 trace，不做流式回答。
        ...

    def run(self, question: str, image_urls: list[str] | None = None):
        trace = self.collect_retrieval_trace(question, image_urls)
        # 继续复用现有 TEXT_PROMPT / IMAGE_PROMPT 回答路径。
        ...
```

- [ ] **Step 4: Run the trace test to verify the refactor passes without breaking MRAG tests**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py::test_collect_retrieval_trace_should_record_rounds_and_rerank tests/test_mrag_api.py tests/test_mrag_query_processor.py -q`

Expected: PASS with `all tests passed`

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/eval/trace.py reactor-tool/reactor_tool/tool/mrag/query/aigent.py reactor-tool/tests/test_mrag_eval_runner.py
git commit -m "feat: expose mrag retrieval trace for evaluation"
```

## Task 3: Add Manifest Export And Recall Runner

**Files:**
- Modify: `reactor-tool/reactor_tool/tool/mrag/storage/qdrant_vector_store.py:533-759`
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/metrics.py`
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/runner.py`
- Create: `reactor-tool/reactor_tool/tool/mrag/eval/cli.py`
- Modify: `reactor-tool/reactor_tool/tool/mrag/eval/dataset.py`
- Modify: `reactor-tool/tests/test_mrag_eval_runner.py`

- [ ] **Step 1: Write failing tests for manifest export and recall aggregation**

```python
# append to reactor-tool/tests/test_mrag_eval_runner.py
from reactor_tool.tool.mrag.eval.metrics import evidence_recall_at_k


def test_evidence_recall_at_k_should_count_unique_canonical_hits():
    class Hit:
        def __init__(self, canonical_key):
            self.canonical_key = canonical_key

    hits = [Hit("k1"), Hit("k1"), Hit("k2")]
    assert evidence_recall_at_k(hits, {"k1", "k2"}, k=2) == 0.5
    assert evidence_recall_at_k(hits, {"k1", "k2"}, k=3) == 1.0
```

```python
# append to reactor-tool/tests/test_mrag_eval_runner.py
from reactor_tool.tool.mrag.eval.runner import build_report
from reactor_tool.tool.mrag.eval.trace import RetrievalTrace


def test_build_report_should_skip_non_retrieval_queries():
    queries = [{"query_id": "q1", "retrieval_required": False}]
    traces = {"q1": RetrievalTrace(question="你好", rounds=[], merged_text_hits=[], merged_image_hits=[], merged_page_hits=[], answer_image_urls=[])}
    qrels = {"q1": {"gold_evidences": []}}
    report = build_report(queries=queries, qrels=qrels, traces=traces, ks=[1, 3, 5])
    assert report.query_count == 0
```

- [ ] **Step 2: Run the tests to verify the runner layer does not exist yet**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py -q`

Expected: FAIL with `ModuleNotFoundError` or missing symbol errors for `metrics` / `runner`

- [ ] **Step 3: Implement collection scrolling, manifest export, metrics, and runner**

```python
# reactor-tool/reactor_tool/tool/mrag/storage/qdrant_vector_store.py
class QdrantTextVectorStore(BaseCollectionVectorStore):
    def scroll_payloads(self, limit: int = 200, filter_conditions: dict | None = None) -> list[dict]:
        offset = None
        payloads: list[dict] = []
        while True:
            points, offset = self.vector_store.scroll_vectors(
                collection_name=self.collection_name,
                limit=limit,
                offset=offset,
                filter_conditions=filter_conditions,
            )
            payloads.extend(point["payload"] for point in points)
            if offset is None:
                return payloads


class QdrantGenericVectorStore(BaseCollectionVectorStore):
    def scroll_payloads(self, limit: int = 200, filter_conditions: dict | None = None) -> list[dict]:
        offset = None
        payloads: list[dict] = []
        while True:
            points, offset = self.vector_store.scroll_vectors(
                collection_name=self.collection_name,
                limit=limit,
                offset=offset,
                filter_conditions=filter_conditions,
            )
            payloads.extend(point["payload"] for point in points)
            if offset is None:
                return payloads
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/metrics.py
def evidence_recall_at_k(hits, gold_keys: set[str], k: int) -> float:
    ranked_keys: list[str] = []
    for hit in hits:
        if hit.canonical_key not in ranked_keys:
            ranked_keys.append(hit.canonical_key)
        if len(ranked_keys) >= k:
            break
    if not gold_keys:
        return 0.0
    return len(set(ranked_keys) & gold_keys) / len(gold_keys)
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/runner.py
from dataclasses import dataclass

from .dataset import load_jsonl
from .metrics import evidence_recall_at_k
from .models import QueryRecord, QrelRecord
from ..query.aigent import AgenticRAG


@dataclass
class RecallReport:
    query_count: int
    stage_to_recall: dict[str, dict[int, float]]


def build_report(queries, qrels, traces, ks: list[int]) -> RecallReport:
    stage_scores: dict[str, dict[int, list[float]]] = {
        "merged_text": {k: [] for k in ks},
        "merged_page": {k: [] for k in ks},
        "merged_image": {k: [] for k in ks},
        "all_merged": {k: [] for k in ks},
    }
    query_count = 0
    for query in queries:
        if not query.retrieval_required:
            continue
        qrel = qrels[query.query_id]
        trace = traces[query.query_id]
        gold_keys = {item.canonical_key for item in qrel.gold_evidences if item.grade >= 2}
        all_merged_hits = trace.merged_text_hits + trace.merged_page_hits + trace.merged_image_hits
        for k in ks:
            stage_scores["merged_text"][k].append(evidence_recall_at_k(trace.merged_text_hits, gold_keys, k))
            stage_scores["merged_page"][k].append(evidence_recall_at_k(trace.merged_page_hits, gold_keys, k))
            stage_scores["merged_image"][k].append(evidence_recall_at_k(trace.merged_image_hits, gold_keys, k))
            stage_scores["all_merged"][k].append(evidence_recall_at_k(all_merged_hits, gold_keys, k))
        query_count += 1
    return RecallReport(
        query_count=query_count,
        stage_to_recall={stage: {k: sum(values[k]) / len(values[k]) for k in ks} for stage, values in stage_scores.items() if query_count},
    )


def run_recall(dataset_dir: str, kb_id: str, ks: list[int]) -> RecallReport:
    queries = load_jsonl(f"{dataset_dir}/queries.jsonl", QueryRecord)
    qrels = {item.query_id: item for item in load_jsonl(f"{dataset_dir}/qrels.jsonl", QrelRecord)}
    traces = {}
    agent = AgenticRAG(kb_id=kb_id)
    for query in queries:
        traces[query.query_id] = agent.collect_retrieval_trace(query.query)
    return build_report(queries, qrels, traces, ks)
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/cli.py
import argparse
import json

from .runner import run_recall


def main():
    parser = argparse.ArgumentParser()
    subparsers = parser.add_subparsers(dest="command", required=True)

    recall = subparsers.add_parser("recall")
    recall.add_argument("--kb-id", required=True)
    recall.add_argument("--dataset-dir", required=True)
    recall.add_argument("--ks", nargs="+", type=int, default=[1, 3, 5, 10])

    args = parser.parse_args()
    if args.command == "recall":
        report = run_recall(args.dataset_dir, args.kb_id, args.ks)
        print(json.dumps(report.__dict__, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
```

- [ ] **Step 4: Run the runner tests and a local CLI smoke command**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py -q`

Expected: PASS with `all tests passed`

Run: `cd reactor-tool && uv run python -m reactor_tool.tool.mrag.eval.cli recall --kb-id kb-test --dataset-dir evals/mrag/sample`

Expected: 输出包含 `query_count` 和 `stage_to_recall`

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/storage/qdrant_vector_store.py reactor-tool/reactor_tool/tool/mrag/eval/metrics.py reactor-tool/reactor_tool/tool/mrag/eval/runner.py reactor-tool/reactor_tool/tool/mrag/eval/cli.py reactor-tool/tests/test_mrag_eval_runner.py
git commit -m "feat: add mrag recall runner"
```

## Task 4: Add Manifest Export, Sample Dataset, And Operator Docs

**Files:**
- Modify: `reactor-tool/reactor_tool/tool/mrag/eval/dataset.py`
- Modify: `reactor-tool/reactor_tool/tool/mrag/eval/cli.py`
- Create: `reactor-tool/evals/mrag/README.md`
- Create: `reactor-tool/evals/mrag/sample/queries.jsonl`
- Create: `reactor-tool/evals/mrag/sample/qrels.jsonl`

- [ ] **Step 1: Write the failing manifest-export test**

```python
# append to reactor-tool/tests/test_mrag_eval_runner.py
from reactor_tool.tool.mrag.eval.dataset import build_manifest_records


def test_build_manifest_records_should_dedupe_same_canonical_key():
    payloads = [
        {"chunk_type": "image", "filename": "审批手册.pdf", "image_path": "images/a.png", "image_url": "http://img/a.png"},
        {"chunk_type": "ocr_text", "filename": "审批手册.pdf", "image_path": "images/a.png", "text": "按钮在右上角"},
    ]
    records = build_manifest_records(payloads)
    assert len(records) == 1
    assert records[0].type == "image"
```

- [ ] **Step 2: Run the export test to verify manifest helpers are still missing**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py::test_build_manifest_records_should_dedupe_same_canonical_key -q`

Expected: FAIL with missing `build_manifest_records`

- [ ] **Step 3: Implement manifest export and add sample dataset assets**

```python
# reactor-tool/reactor_tool/tool/mrag/eval/dataset.py
from .canonical_keys import build_canonical_key
from .models import ChunkManifestRecord
from ..storage import VectorStore


def build_manifest_records(payloads: list[dict]) -> list[ChunkManifestRecord]:
    seen: set[str] = set()
    records: list[ChunkManifestRecord] = []
    for payload in payloads:
        canonical_key = build_canonical_key(payload)
        if canonical_key in seen:
            continue
        seen.add(canonical_key)
        chunk_type = payload["chunk_type"]
        if chunk_type == "text":
            record_type = "text"
            runtime_key = payload.get("file_sorted", "")
        elif payload.get("page_path"):
            record_type = "page"
            runtime_key = payload.get("page_id", "")
        else:
            record_type = "image"
            runtime_key = payload.get("image_id", "")
        records.append(
            ChunkManifestRecord(
                canonical_key=canonical_key,
                type=record_type,
                title=payload.get("filename", ""),
                text_preview=(payload.get("text", "") or "")[:160],
                runtime_key=runtime_key,
                source_file=payload.get("file_path", ""),
                image_url=payload.get("image_url", ""),
            )
        )
    return records


def export_manifest(kb_id: str) -> list[ChunkManifestRecord]:
    vector_store = VectorStore()
    payloads = []
    payloads.extend(vector_store.text_store.scroll_payloads(filter_conditions={"kb_id": kb_id}))
    payloads.extend(vector_store.image_store.scroll_payloads(filter_conditions={"kb_id": kb_id}))
    payloads.extend(vector_store.page_store.scroll_payloads(filter_conditions={"kb_id": kb_id}))
    return build_manifest_records(payloads)
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/cli.py
from .dataset import dump_jsonl, export_manifest

    export_manifest_cmd = subparsers.add_parser("export-manifest")
    export_manifest_cmd.add_argument("--kb-id", required=True)
    export_manifest_cmd.add_argument("--output", required=True)

    if args.command == "export-manifest":
        records = export_manifest(args.kb_id)
        dump_jsonl(args.output, records)
        return
```

```json
// reactor-tool/evals/mrag/sample/queries.jsonl
{"query_id":"sample-001","kb_id":"kb-test","query":"附件上传入口在哪一页","retrieval_required":true,"requires_rewrite":false,"requires_multi_round":false,"difficulty":"medium"}
{"query_id":"sample-002","kb_id":"kb-test","query":"这个流程图表达了什么","retrieval_required":true,"direct_image_qa":false,"requires_rewrite":true,"requires_multi_round":true,"difficulty":"hard"}
```

```json
// reactor-tool/evals/mrag/sample/qrels.jsonl
{"query_id":"sample-001","gold_evidences":[{"type":"page","canonical_key":"replace-after-export","grade":2}]}
{"query_id":"sample-002","gold_evidences":[{"type":"image","canonical_key":"replace-after-export","grade":2},{"type":"text","canonical_key":"replace-after-export","grade":1}]}
```

```md
# reactor-tool/evals/mrag/README.md

1. 运行 `export-manifest` 导出当前知识库快照的 `chunk_manifest.jsonl`。
2. 人工读取 `chunk_manifest.jsonl`，把命中的 `canonical_key` 填回 `qrels.jsonl`。
3. 执行 `recall` 命令生成阶段性召回率报表。
4. 如果重新切库或重跑入库，只需要重导 `chunk_manifest.jsonl`，不要重写 `queries.jsonl`。
```

- [ ] **Step 4: Run tests and both CLI commands**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py -q`

Expected: PASS

Run: `cd reactor-tool && uv run python -m reactor_tool.tool.mrag.eval.cli export-manifest --kb-id kb-test --output evals/mrag/sample/chunk_manifest.jsonl`

Expected: 生成 `chunk_manifest.jsonl`

Run: `cd reactor-tool && uv run python -m reactor_tool.tool.mrag.eval.cli recall --kb-id kb-test --dataset-dir evals/mrag/sample`

Expected: 控制台打印 JSON 格式 recall 报表

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/eval/dataset.py reactor-tool/reactor_tool/tool/mrag/eval/cli.py reactor-tool/evals/mrag/README.md reactor-tool/evals/mrag/sample/queries.jsonl reactor-tool/evals/mrag/sample/qrels.jsonl reactor-tool/tests/test_mrag_eval_runner.py
git commit -m "feat: add mrag eval dataset assets"
```

## Task 5: Add Regression Coverage For Stage-Level Recall Output

**Files:**
- Modify: `reactor-tool/tests/test_mrag_eval_runner.py`

- [ ] **Step 1: Write a failing regression test for stage-level recall output**

```python
def test_build_report_should_include_all_merged_stage():
    queries = [
        QueryRecord(query_id="q1", kb_id="kb-test", query="附件入口在哪"),
    ]
    qrels = {
        "q1": QrelRecord(query_id="q1", gold_evidences=[GoldEvidence(type="page", canonical_key="page-k1", grade=2)])
    }
    traces = {
        "q1": RetrievalTrace(
            question="附件入口在哪",
            rounds=[],
            merged_text_hits=[],
            merged_image_hits=[],
            merged_page_hits=[TraceHit(stage="merged_page", round_index=1, query="附件入口在哪", score=0.9, chunk_type="page", runtime_key="page-1", canonical_key="page-k1", payload={})],
            answer_image_urls=[],
        )
    }
    report = build_report(queries, qrels, traces, ks=[1])
    assert report.stage_to_recall["all_merged"][1] == 1.0
```

- [ ] **Step 2: Run the regression test**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_runner.py::test_build_report_should_include_all_merged_stage -q`

Expected: FAIL if `all_merged` aggregation is missing or错误

- [ ] **Step 3: Finalize report serialization and stage coverage**

```python
# reactor-tool/reactor_tool/tool/mrag/eval/runner.py
@dataclass
class RecallReport:
    query_count: int
    stage_to_recall: dict[str, dict[int, float]]

    def to_dict(self) -> dict:
        return {
            "query_count": self.query_count,
            "stage_to_recall": self.stage_to_recall,
        }
```

```python
# reactor-tool/reactor_tool/tool/mrag/eval/cli.py
        report = run_recall(args.dataset_dir, args.kb_id, args.ks)
        print(json.dumps(report.to_dict(), ensure_ascii=False, indent=2))
```

- [ ] **Step 4: Run the full MRAG eval regression suite**

Run: `cd reactor-tool && uv run pytest tests/test_mrag_eval_models.py tests/test_mrag_eval_canonical_keys.py tests/test_mrag_eval_runner.py tests/test_mrag_api.py tests/test_mrag_query_processor.py -q`

Expected: PASS with all new and existing MRAG-adjacent tests green

- [ ] **Step 5: Commit**

```bash
git add reactor-tool/reactor_tool/tool/mrag/eval/runner.py reactor-tool/reactor_tool/tool/mrag/eval/cli.py reactor-tool/tests/test_mrag_eval_runner.py
git commit -m "test: lock mrag stage recall reporting"
```

## Self-Review Checklist

- `canonical_key` 已从运行时 id 抽离，避免直接绑定 `file_sorted/image_id/page_id`。
- 评测 runner 直接复用内部检索 trace，不依赖 SSE API 文本输出。
- 数据集 schema、manifest 导出、召回率计算、CLI、测试都被任务覆盖。
- 所有命令都落在 `reactor-tool` 范围内，不跨 Java/UI 模块扩散。
- 计划只实现“召回率可跑通”的最小闭环，不把标注平台、UI 可视化报表、线上定时任务纳入首期。
