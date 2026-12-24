## Why

当前 `reactor-tool` 的 MRAG 检索链路已经具备文本向量召回、BM25 稀疏召回、文本到图片/页面的跨模态召回、查询扩展、多轮检索与文本 rerank 能力，但仓库内还没有一套可重复执行的召回评测机制。团队现在只能靠主观体验判断“检索是否变好”，无法稳定回答某次改动到底提升了首轮召回、多轮召回，还是只是改变了最终回答措辞。

为了让 MRAG 能持续演进，需要补一套以证据召回为中心的评测闭环：导出当前知识库快照的证据清单、人工标注问题对应的 gold evidence、运行真实内部检索链路并计算分阶段 recall 指标。

## What Changes

- 新增 MRAG 召回评测 capability，支持导出当前知识库的评测 manifest、定义 `queries/qrels` 数据集并运行 recall 评测。
- 在 `AgenticRAG` 中抽取可复用的内部 retrieval trace，暴露首轮、多轮、merge 后、rerank 后的命中结果，避免评测依赖 `/mragQuery` SSE 文本输出。
- 为文本、图片、页面证据生成稳定 `canonical_key`，将评测 gold 与运行时 `file_sorted/image_id/page_id` 解耦，降低重建知识库快照后的标注失效风险。
- 提供 CLI 和最小样例数据，支持本地导出 manifest、回填人工标注后的 `qrels.jsonl` 并输出 recall 报表。

## Capabilities

### New Capabilities
- `mrag-recall-evaluation`: 为 MRAG 主链路提供可导出的证据 manifest、人工标注数据集结构、内部 trace 采集和分阶段 recall 评测能力。

### Modified Capabilities

- None.

## Impact

- 受影响代码集中在 `reactor-tool/reactor_tool/tool/mrag/`，尤其是 `query/aigent.py`、`storage/qdrant_vector_store.py` 以及新增的 `eval/` 子包。
- 新增本地评测数据目录和测试文件，不影响 Java 主链路、前端 UI 或线上 API 契约。
- 评测阶段需要依赖现有 Qdrant 集合和本地 `uv`/`pytest` 执行环境，但不引入新的外部服务。
