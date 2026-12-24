## 1. Evaluation Schema And Stable Keys

- [x] 1.1 Create `reactor_tool.tool.mrag.eval.models` with query, qrel, manifest, and report models.
- [x] 1.2 Create `reactor_tool.tool.mrag.eval.canonical_keys` to derive stable keys for text, image, and page evidence.
- [x] 1.3 Add schema and canonical-key unit tests under `reactor-tool/tests/`.

## 2. Internal Retrieval Trace

- [x] 2.1 Create `reactor_tool.tool.mrag.eval.trace` to describe per-round and per-stage retrieval hits.
- [x] 2.2 Refactor `reactor_tool.tool.mrag.query.aigent.AgenticRAG` to expose `collect_retrieval_trace()` while preserving existing `run()` behavior.
- [x] 2.3 Add regression coverage proving trace collection records rounds, merged hits, rerank results, and answer image urls.
- [x] 2.4 Add regression coverage proving `simple_query_check` and `simple_image_query_check` fast paths still short-circuit without entering retrieval trace.

## 3. Manifest Export And Recall Runner

- [x] 3.1 Extend MRAG Qdrant stores with payload scrolling helpers needed for manifest export.
- [x] 3.2 Implement `reactor_tool.tool.mrag.eval.dataset` helpers to load/dump JSONL datasets and build deduplicated manifest records.
- [x] 3.3 Implement `reactor_tool.tool.mrag.eval.metrics` and `runner` to compute stage-level recall from labeled datasets.
- [x] 3.4 Lock the recall report JSON schema to `round1_raw`, `all_rounds_raw`, `merged_text`, `merged_image`, `merged_page`, `merged_all`, and `rerank_text`, each with `top1/top3/top5/top10/matched_queries/evaluated_queries`.
- [x] 3.5 Add pytest coverage for manifest deduplication, query filtering, recall aggregation, and fixed report-schema serialization.

## 4. CLI And Operator Assets

- [x] 4.1 Implement `reactor_tool.tool.mrag.eval.cli` with `export-manifest` and `recall` subcommands.
- [x] 4.2 Add sample `queries.jsonl` and `qrels.jsonl` assets under `reactor-tool/evals/mrag/sample/`.
- [x] 4.3 Document the manual labeling and evaluation flow in `reactor-tool/evals/mrag/README.md`, including the fixed JSON report schema and its stage meanings.

## 5. End-To-End Verification

- [x] 5.1 Run MRAG evaluation unit tests together with existing MRAG-adjacent regression tests.
- [x] 5.2 Smoke test manifest export against a local knowledge base snapshot.
- [x] 5.3 Smoke test recall evaluation against the sample dataset and verify JSON report output matches the fixed stage/top-k schema.
- [x] 5.4 Smoke test one non-retrieval query path and one simple image-query path to verify no answer-path regression after trace refactor.
