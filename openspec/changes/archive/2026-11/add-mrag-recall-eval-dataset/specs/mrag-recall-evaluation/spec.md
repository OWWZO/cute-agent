## ADDED Requirements

### Requirement: Export MRAG evidence manifest for manual labeling
The system SHALL export a manifest for a specified MRAG knowledge base that enumerates the evidence units eligible for recall evaluation.

#### Scenario: Export manifest for an existing knowledge base
- **WHEN** an operator runs the MRAG evaluation manifest export command with a valid `kb_id`
- **THEN** the system SHALL read text, image, and page payloads from the current MRAG vector stores for that knowledge base
- **AND** the system SHALL emit a JSONL manifest containing one record per deduplicated evidence unit
- **AND** each manifest record SHALL include a stable `canonical_key`, evidence type, title, source reference, and preview fields needed for manual labeling

### Requirement: Capture MRAG retrieval trace for recall evaluation
The system SHALL expose an internal retrieval trace for MRAG queries that preserves phase-specific evidence hits without changing the public SSE response contract.

#### Scenario: Collect trace for a retrieval-backed query
- **WHEN** evaluation logic runs a query through the MRAG agent
- **THEN** the system SHALL execute the same retrieval orchestration used by the production agent, including question expansion, multi-round retrieval, merge, and text rerank
- **AND** the system SHALL return trace data for each retrieval round and each merged evidence stage
- **AND** each trace hit SHALL include the original payload, runtime key, stable `canonical_key`, score, stage, and originating query

#### Scenario: Preserve existing answer streaming behavior
- **WHEN** normal MRAG answering runs through the public API after trace support is introduced
- **THEN** the system SHALL keep the current SSE answer contract unchanged
- **AND** the answer path SHALL continue to reuse the same retrieval decisions captured by the internal trace

#### Scenario: Preserve non-retrieval fast paths
- **WHEN** a query is classified by the existing MRAG logic as a direct-answer request that does not require retrieval
- **THEN** the system SHALL preserve the current short-circuit behavior for that request
- **AND** the evaluation trace support SHALL NOT force the request through retrieval, merge, or rerank steps only for observability

### Requirement: Evaluate recall against labeled MRAG datasets
The system SHALL read labeled MRAG evaluation datasets and compute recall metrics against manually labeled gold evidence.

#### Scenario: Run recall on retrieval-required queries
- **WHEN** an operator runs the MRAG recall evaluation command on a dataset directory containing `queries.jsonl` and `qrels.jsonl`
- **THEN** the system SHALL evaluate only queries marked as requiring retrieval
- **AND** the system SHALL compare traced evidence hits against gold evidence whose grade is strong enough to count toward recall
- **AND** the system SHALL output aggregated recall metrics for configured cutoffs such as top 1, top 3, top 5, and top 10

#### Scenario: Report phase-level recall views
- **WHEN** recall evaluation completes successfully
- **THEN** the system SHALL report recall for a fixed stage set containing `round1_raw`, `all_rounds_raw`, `merged_text`, `merged_image`, `merged_page`, `merged_all`, and `rerank_text`
- **AND** each stage SHALL include recall values for `top1`, `top3`, `top5`, and `top10`
- **AND** each stage SHALL also include `matched_queries` and `evaluated_queries` counts
- **AND** the report SHALL be serializable as structured JSON for downstream analysis

### Requirement: Use stable labeling keys in evaluation datasets
The system SHALL separate manual labeling identifiers from unstable runtime ids generated during ingestion.

#### Scenario: Build qrels with stable evidence keys
- **WHEN** an operator labels a query against the exported manifest
- **THEN** the labeled `qrels.jsonl` SHALL store gold evidence by `canonical_key` instead of direct runtime ids such as `file_sorted`, `image_id`, or `page_id`
- **AND** the evaluation runner SHALL match runtime trace hits back to those stable keys before computing recall

#### Scenario: Reuse the same labeled dataset on a rebuilt knowledge base snapshot
- **WHEN** the runtime collection ids change after re-ingestion but the underlying source evidence remains the same
- **THEN** the evaluation runner SHALL still be able to compare trace hits to the existing qrels by recomputing the same `canonical_key`
