---
title: 多模态 RAG 与知识库
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
本页位于文档目录的“Python 工具运行时 / 多模态 RAG 与知识库”，聚焦 `cute-tool` 中 MRAG（Multimodal RAG）子系统的知识库入库、混合检索、生成与会话持久化链路；其代码边界由 `cute_tool/tool/mrag` 包自身定义，包含 `query`、`document`、`embedding`、`retrieval`、`rerank`、`generation`、`storage`、`api`、`eval` 等子包。Sources: [__init__.py](cute-tool/cute_tool/tool/mrag/__init__.py)

从第一性原理看，这套系统被拆成三个平面：**离线写入平面**把文档/网页解析为文本、图片、页面三类资产并建立稠密/稀疏/跨模态索引；**在线查询平面**用查询扩展、多路召回、重排和 LLM/VLM 生成答案；**元数据平面**用 SQLite 维护知识库、文件、canonical 全文、会话与轮次。FastAPI 服务通过统一 `build_api_router()` 注册路由，而 MRAG 的查询端点落在通用工具路由中，知识库管理路由则位于 MRAG 子包内。Sources: [server.py](cute-tool/server.py), [api/tool.py](cute-tool/cute_tool/api/tool.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

## 1. 架构全景与模块关系

下面用一张概念关系图先建立心智模型：图中实线表示运行时调用，虚线表示持久化读写；标题中的“文档平面”“检索平面”“状态平面”只是为了分离关注点，并不对应独立进程。Sources: [__init__.py](cute-tool/cute_tool/tool/mrag/__init__.py)

```mermaid
flowchart LR
    subgraph Ingest["离线写入平面"]
        U["upload / add_files / add_web_url"] --> P["DocumentParser"]
        P --> S["SplitSentence / text splitter"]
        P --> I["images/ + pages/"]
        S --> E1["text embedding + BM25"]
        I --> E2["image embedding / OCR / caption"]
        E1 --> VS["Qdrant text collection"]
        E2 --> VS2["Qdrant image/page collections"]
    end

    subgraph Query["在线查询平面"]
        Q["POST /mragQuery"] --> AR["AgenticRAG"]
        AR --> QP["QueryProcessor"]
        QP --> BR["BaseRetriever"]
        BR --> TR["TextRetriever: dense + sparse"]
        BR --> IR["ImageRetriever: t2i + t2page"]
        TR --> VS
        IR --> VS2
        AR --> RR["TextReranker"]
        RR --> GEN["LLM / VLM generation"]
    end

    subgraph State["状态与元数据平面"]
        KB["KB / KBFile / KBDoc SQLite"] 
        HS["MRagSession / MRagTurn SQLite"]
    end

    U --> KB
    Q --> HS
    GEN --> HS
    KB -.-> P
    KB -.-> U
```

图中最关键的非对称性是：**Qdrant 负责可召回的向量块，SQLite 负责可管理的文件/会话事实**。删除文件时必须同时清理文件元数据、canonical 文档以及文本/图片向量；代码注释明确说明三类存储没有事务包裹，因此采用固定顺序并由各 store 负责幂等删除。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

模块类图进一步展示了主要对象的组合关系：`AgenticRAG` 组合 `BaseRetriever`、`QueryProcessor`、reranker 与生成客户端；`DocumentProcessor` 组合解析器、切分器、embedding、OCR 与向量存储；`VectorStore` 是文本、图片、页面三类索引的统一门面。Sources: [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py), [processor.py](cute-tool/cute_tool/tool/mrag/document/processor.py), [vector_store.py](cute-tool/cute_tool/tool/mrag/storage/vector_store.py)

```mermaid
classDiagram
    class AgenticRAG {
        +kb_id: str | list[str]
        +retrieval(questions)
        +iter_retrieval(question, image_urls)
        +merge_retrieval_results(resp)
        +build_ref_context(docs)
    }
    class QueryProcessor {
        +extend_questions(question)
        +expand_question_with_images(question, image_descs)
        +summarize_subquery(question, chunks)
        +generate_next_instruction(...)
    }
    class BaseRetriever {
        +retrieval_by_texts(kb_id, queries)
    }
    class TextRetriever {
        +vector_search(...)
        +sparse_search(...)
    }
    class ImageRetriever {
        +text2image_search(...)
        +text2page_search(...)
    }
    class DocumentProcessor {
        +pre_process()
        +process()
    }
    class VectorStore {
        +text_store
        +image_store
        +page_store
        +add_text_chunks(...)
        +add_image_chunks(...)
        +add_page_chunks(...)
    }

    AgenticRAG --> QueryProcessor
    AgenticRAG --> BaseRetriever
    AgenticRAG --> VectorStore
    BaseRetriever --> TextRetriever
    BaseRetriever --> ImageRetriever
    DocumentProcessor --> VectorStore
```

## 2. 知识库入库链路

入库入口同时支持文件上传与网页 URL：文件先经 `/documents/upload` 落到 S3 或本地文件服务，随后 `/documents/add_files` 只登记后台任务；网页则通过 `/documents/add_web_url` 抓取为 Markdown 后复用同一 `DocumentProcessor`。因此调用方收到 HTTP 200 只代表任务已排队，代码注释明确要求前端轮询 `list_kb_files` 获取最终状态。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

以下流程图展示一次文档从上传到可检索的闭环：图中 `PROCESSING`、`SUCCESS`、`FAILED` 来自文件状态字段，`RUNNING` 任务还会写入 `worker_pid` 用于崩溃检测。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

```mermaid
flowchart TD
    A["上传文件 / 提交 URL"] --> B["创建 KBFileModel: PENDING"]
    B --> C["BackgroundTasks 入队"]
    C --> D["下载文件/抓取网页到临时目录"]
    D --> E["标记 RUNNING 并写入 worker_pid"]
    E --> F["DocumentProcessor.process()"]
    F --> G["解析: md + images/ + pages/"]
    G --> H["切分与 embedding"]
    H --> I["写入 Qdrant + SQLite"]
    I --> J["标记 SUCCESS"]
    F -->|异常| K["标记 FAILED 并记录 error_message"]
    D -->|异常| K
    K --> L["list/get_full_content 展示失败原因"]
```

`DocumentParser` 定义了稳定的中间产物协议：每个文档解析为 `<name>.md`、`images/` 与 `pages/` 三个位置，后续阶段只依赖这个约定读取正文、插图和页截图；解析器还会从 Markdown/HTML 引用中识别真正被正文使用的图片，忽略 MinerU 裁出但未被正文引用的碎片。Sources: [parser.py](cute-tool/cute_tool/tool/mrag/document/parser.py), [parser.py](cute-tool/cute_tool/tool/mrag/document/parser.py)

PDF/复杂文档解析通过 `MinerUClient` 对接 MinerU 官方托管 API：先申请批量上传地址，再 PUT 本地文件，最后轮询 `/extract-results/batch/{batch_id}`，按 `data_id` 或文件名匹配结果并返回 `full_zip_url`；配置兼容 `MINERU_API_BASE_URL` 与历史 `MINERU_BASE_URL`。Sources: [mineru_client.py](cute-tool/cute_tool/tool/mrag/document/mineru_client.py)

`DocumentProcessor.pre_process()` 在切分前先把解析出的图片和页面截图上传为稳定 URL，并用相对资源路径作为 key 改写 Markdown 中的图片引用，确保后续 chunk 保存的是可访问资源链接，而不是工作目录中的临时路径。Sources: [processor.py](cute-tool/cute_tool/tool/mrag/document/processor.py)

文本切分采用“中文分句 → 按 `chunk_size/overlap` 合并 → 硬长度兜底”的策略；`SplitSentence` 会保护引号配对和 URL 不被切断，`enforce_chunk_hard_limit()` 保证任何分支返回的块都不超过 `CHUNK_HARD_MAX_SIZE`。Sources: [splitter.py](cute-tool/cute_tool/tool/mrag/document/splitter.py), [splitter.py](cute-tool/cute_tool/tool/mrag/document/splitter.py)

主文本块会同时计算 dense text embedding 与 BM25 sparse vector；可选 sub chunk 通过 `ENABLE_SUB_CHUNK_ENHANCE` 开启，只增加细粒度检索入口，原始主块仍保留为展示和回链数据。Sources: [processor.py](cute-tool/cute_tool/tool/mrag/document/processor.py)

图片与页面处理存在两种模式：在 `multimodal` 模式下分别写入 `chunk_type=image` 与 `chunk_type=page` 的视觉向量；在 `text_proxy` 模式下跳过图片/页面向量，但图片仍生成 OCR 与 caption 文本代理，页面截图则不重复做整页 OCR/caption。Sources: [processor.py](cute-tool/cute_tool/tool/mrag/document/processor.py)

## 3. 查询与 Agentic RAG 管线

`/mragQuery` 是 Java 工具服务调用 MRAG 的 SSE 端点。请求协议支持 `kb_id`、`kb_ids`、图片 URL、会话 ID 与 `includeRetrievalTrace`；知识库范围解析优先级为 `kb_ids > kb_id > DEFAULT_KB_ID`。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py), [api/tool.py](cute-tool/cute_tool/api/tool.py)

如果带 `session_id`，端点会确保会话存在并创建一条 `RUNNING` turn，流中持续累积答案文本、过程事件与原始 chunk；最终在 `finally` 中统一写入 turn 状态、错误、raw chunks 以及会话摘要，因此成功、超时、异常和无有效输出四种终态都会落库。Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py), [api/tool.py](cute-tool/cute_tool/api/tool.py)

查询侧的核心是 `AgenticRAG.iter_retrieval()`：若有查询图片，先把图片 URL 转为描述并与问题合并进行子问题扩展；每轮并发多路检索，随后并发总结子问题，再由规划模型输出 `is_answer` 与 `rewrite_query` 决定停止或进入下一轮，最多执行 3 轮。Sources: [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py), [query_processor.py](cute-tool/cute_tool/tool/mrag/query/query_processor.py)

下面的时序图把在线查询压缩成一条可追踪链路：虚线表示 Chroma/Qdrant 等向量召回之外的过程产物，如 stage 事件和 RetrievalTrace。Sources: [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py), [api/tool.py](cute-tool/cute_tool/api/tool.py)

```mermaid
sequenceDiagram
    participant C as Client
    participant API as /mragQuery
    participant AR as AgenticRAG
    participant QP as QueryProcessor
    participant BR as BaseRetriever
    participant TR as TextRetriever
    participant IR as ImageRetriever
    participant RR as Reranker
    participant ST as Session/Turn Store

    C->>API: question, image_urls, kb_scope, session_id
    API->>ST: create RUNNING turn
    API->>AR: run(question, image_urls)
    AR->>QP: expand / summarize / plan next
    loop up to 3 rounds
        AR->>BR: retrieval_by_texts(kb_scope, sub_questions)
        par dense text
            BR->>TR: vector_search
        and sparse BM25
            BR->>TR: sparse_search
        and text-to-image/page
            BR->>IR: search image/page vectors
        end
        AR-->>API: stage=retrieve_round / summarize / plan_next
    end
    AR->>RR: rerank merged text chunks
    AR-->>API: stage=merge / rerank / answer tokens
    API-->>C: SSE JSON chunks + [DONE]
    API->>ST: update turn + session summary
```

`QueryProcessor` 在规划协议上做了较强容错：`_parse_json_object()` 同时兼容 fenced JSON、裸 JSON、夹带解释文本和 `json_repair` 修复，避免模型轻微格式漂移打断检索主流程。Sources: [query_processor.py](cute-tool/cute_tool/tool/mrag/query/query_processor.py)

检索门面 `BaseRetriever` 用线程池并发执行 dense text、BM25、text-to-image、text-to-page 四路召回，并按 query 下标合并结果；图片/页面召回是否启用由 `MRAG_IMAGE_INDEX_MODE` 决定，关闭时返回与 query 数量对齐的空槽位，保持上层合并稳定。Sources: [retriever.py](cute-tool/cute_tool/tool/mrag/retrieval/retriever.py), [image_retriever.py](cute-tool/cute_tool/tool/mrag/retrieval/image_retriever.py)

多轮结果按 `chunk_type` 归并：文本、OCR、caption 进入文本候选；图片与页面命中按稳定 asset id 去重；`build_ref_context()` 为文本 chunk 生成 `[ref n]` 引用块，并在上下文中写入 `image_url` 或 `file_url`，最终答案因此具备可点击回链所需的信息。Sources: [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py)

合并后的文本候选经过 `get_text_reranker().rerank()`，代码以 `score > 0.3` 作为保留阈值；同时从 page/image chunk 中提取 `image_url` 生成回答附图 Markdown，并将 page 结果裁剪到 1 条。Sources: [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py)

当 `includeRetrievalTrace=true` 时，`/mragQuery` 会调用带 trace 的 `agent.run(...)`；`AgenticRAG` 在管线末尾产出 `RetrievalTrace`，包含 `round1_raw`、`all_rounds_raw`、`merged_text/image/page/all` 与 `rerank_text` 等阶段，供评测或回归分析使用。Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py), [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py)

## 4. 存储、索引与会话模型

`VectorStore` 是线程安全单例，配置在首次初始化时固定；`text_store`、`image_store`、`page_store` 均为懒加载，只有实际访问时才创建 collection，并在 `text_proxy` 模式下拒绝创建 image/page 索引。Sources: [vector_store.py](cute-tool/cute_tool/tool/mrag/storage/vector_store.py), [vector_store.py](cute-tool/cute_tool/tool/mrag/storage/vector_store.py)

Qdrant 客户端通过共享配置解析 URL/host/port/api_key/grpc 偏好，创建 collection 时按向量维度配置 named vector `vector`，文本集合可在客户端支持时启用 `sparse_vector` 与 IDF modifier；写入时按 1000 点切批并等待 upsert 完成。Sources: [qdrant_vector_store.py](cute-tool/cute_tool/tool/mrag/storage/qdrant_vector_store.py), [qdrant_vector_store.py](cute-tool/cute_tool/tool/mrag/storage/qdrant_vector_store.py), [qdrant_vector_store.py](cute-tool/cute_tool/tool/mrag/storage/qdrant_vector_store.py)

SQLite 元数据仓储通过注册表按 `STORE_TYPE` 选择实现，仓库中当前只有 `sqlite`；五个仓储共享同一个 engine，数据库路径由 `SQLITE_PATH` 指定，默认为 `kb_file.db`。Sources: [store_factory.py](cute-tool/cute_tool/tool/mrag/storage/store_factory.py)

`t_kb_doc` 既承载文档块元数据，也承载 canonical 全文行；`upsert_canonical_doc()` 按 `kb_id + file_id + canonical chunk_type` 覆盖同一文件的最新正文记录，`get_canonical_doc()` 则读取未软删除的最新记录供全文回显使用。Sources: [kb_doc_store_sqlite_impl.py](cute-tool/cute_tool/tool/mrag/storage/kb_doc_store_sqlite_impl.py), [kb_doc_store_sqlite_impl.py](cute-tool/cute_tool/tool/mrag/storage/kb_doc_store_sqlite_impl.py)

会话历史把 session 与 turn 分开持久化：session 固化 `kb_scope` 与封面知识库，避免用户后续修改选择导致历史漂移；turn 保存问题、答案 Markdown、请求图片、答案图片、raw chunks 与错误信息。Sources: [history.py](cute-tool/cute_tool/tool/mrag/api/routes/history.py), [history.py](cute-tool/cute_tool/tool/mrag/api/routes/history.py)

`/mrag/sessions` 路由提供 create/list/detail/delete 四个端点；列表只返回会话摘要，detail 才展开 turns，delete 先删 session 再按 session ID 清理 turns。Sources: [history.py](cute-tool/cute_tool/tool/mrag/api/routes/history.py)

## 5. API 表面与参数语义

| 端点 | 作用 | 关键输入 | 输出特征 |
|---|---|---|---|
| `POST /mragQuery` | MRAG 查询主入口 | `question`、`image_urls`、`kb_ids`、`session_id`、`includeRetrievalTrace` | SSE JSON chunk，末尾 `[DONE]` |
| `POST /documents/upload` | 上传文档或图片 | `UploadFile`，最大 50MB | permanent/presigned/preview URL 与 storage_type |
| `POST /documents/add_files` | 异步文件入库 | `files[].file_url`、`kb_id` | 立即返回，状态需轮询 |
| `POST /documents/add_web_url` | 异步网页入库 | `url`、`kb_id` | 抓取为 Markdown 后复用文档处理链路 |
| `POST /documents/list_kb_files` | 查看文件处理状态 | `kb_id`、分页 | 会补标失联的 RUNNING 任务 |
| `POST /documents/get_file_full_content` | 读取 canonical 全文 | `kb_id`、`file_id` | `PROCESSING/FAILED/UNAVAILABLE/READY` 四态 |
| `POST /mrag/sessions/*` | 会话与轮次管理 | session ID、kb scope | session 摘要或 turn 明细 |
| `POST /embedding/text` | 复用 MRAG 文本向量模型 | `inputs`、`normalize` | vectors、dimension、model |

Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [history.py](cute-tool/cute_tool/tool/mrag/api/routes/history.py), [api/tool.py](cute-tool/cute_tool/api/tool.py)

支持上传的当前文件类型被明确限定为 PDF、DOCX、TXT、Markdown 以及 JPG/JPEG/PNG/GIF/BMP/WEBP/TIFF；接口先按 `content_type` 判断，无法识别时回退到文件后缀，避免“上传成功但后台解析失败”。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

`get_file_full_content()` 把状态分为 `PROCESSING`、`FAILED`、`UNAVAILABLE`、`READY`，其中 `UNAVAILABLE` 表示任务成功但 canonical 正文为空或缺失，从而把“尚未生成”“生成失败”“成功但无正文”三类情况区分开。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

## 6. 模式与配置矩阵

| 配置 | 默认值/取值 | 影响点 |
|---|---|---|
| `MRAG_IMAGE_INDEX_MODE` | `multimodal`；可选 `text_proxy` | 控制 image/page 向量是否启用；非法值在读取时抛错 |
| `CHUNK_SIZE` / `CHUNK_OVERLAP` | `500` / `100` | 默认文本切块大小与重叠 |
| `CHUNK_HARD_MAX_SIZE` | `8000` | 所有切分分支的最终长度上限 |
| `ENABLE_SUB_CHUNK_ENHANCE` / `SUB_CHUNK_SIZE` | 未设置 / `100` | 是否生成 sub chunk 及子块粒度 |
| `RETRIEVAL_TEXT_THRESHOLD` | 无默认，代码直接读取 | dense text 检索阈值 |
| `RETRIEVAL_IMAGE_THRESHOLD` / `RETRIEVAL_PAGE_THRESHOLD` | 无默认，代码直接读取 | image/page 跨模态检索阈值 |
| `STORE_TYPE` / `SQLITE_PATH` | `sqlite` / `kb_file.db` | 元数据仓储类型与 SQLite 路径 |
| `DEFAULT_KB_ID` | 启动时环境变量 | 请求未显式指定 kb scope 时的默认库 |
| `MINERU_API_KEY` / `MINERU_API_BASE_URL` | 无默认 | MinerU 托管解析 API |
| `LLM_API_KEY` / `LLM_MODEL_NAME` / `LLM_MODEL_BASE_URL` | 无默认 | 查询扩展、总结、规划与回答生成 |
| `VLM_API_KEY` / `VLM_MODEL_NAME` / `VLM_MODEL_BASE_URL` | 无默认 | 视觉语言模型客户端 |

Sources: [runtime_mode.py](cute-tool/cute_tool/tool/mrag/runtime_mode.py), [splitter.py](cute-tool/cute_tool/tool/mrag/document/splitter.py), [retriever.py](cute-tool/cute_tool/tool/mrag/retrieval/retriever.py), [store_factory.py](cute-tool/cute_tool/tool/mrag/storage/store_factory.py), [api/tool.py](cute-tool/cute_tool/api/tool.py), [mineru_client.py](cute-tool/cute_tool/tool/mrag/document/mineru_client.py), [llm.py](cute-tool/cute_tool/tool/mrag/generation/llm.py), [vlm.py](cute-tool/cute_tool/tool/mrag/generation/vlm.py)

两种图片索引模式的取舍如下：`multimodal` 模式保留真实视觉向量和 image/page collection；`text_proxy` 模式避免视觉向量索引，以 OCR 与 caption 作为文本代理，同时跳过 page 的 OCR/caption 代理以减少重复处理。Sources: [runtime_mode.py](cute-tool/cute_tool/tool/mrag/runtime_mode.py), [processor.py](cute-tool/cute_tool/tool/mrag/document/processor.py)

| 模式 | 启用内容 | 召回能力 | 代码约束 |
|---|---|---|---|
| `multimodal` | image/page embedding、视觉 collection、OCR/caption 文本代理 | dense text、BM25、text-to-image、text-to-page | image/page store 可创建并参与检索 |
| `text_proxy` | 仅 OCR/caption 文本代理，页面截图只作回链资源 | dense text、BM25；跨模态召回返回空槽位 | 访问 image/page store 会直接抛错 |

Sources: [vector_store.py](cute-tool/cute_tool/tool/mrag/storage/vector_store.py), [image_retriever.py](cute-tool/cute_tool/tool/mrag/retrieval/image_retriever.py), [processor.py](cute-tool/cute_tool/tool/mrag/document/processor.py)

## 7. 运行不变量与故障定位

**不变量一：HTTP 成功不等于入库完成。** `/documents/add_files` 与 `/documents/add_web_url` 都通过 `BackgroundTasks` 调度，状态最终写回 `KBFileModel.task_status`；前端必须以 `list_kb_files` 与 `get_file_full_content` 为准。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

**不变量二：RUNNING 可能被修复为 FAILED。** 入库任务启动时写入 `worker_pid`，列表/全文读取时若发现进程不存在或不是 `server.py`、`multiprocessing.spawn`、`uvicorn`，会把孤立 RUNNING 记录补标为 FAILED，并写入“入库进程已退出，请重新入库”。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

**不变量三：实时流与历史回放共享同一事实。** `/mragQuery` 在流式输出时累积 `answer_parts` 与 `raw_chunks`，最终把两者写入 turn；因此 SSE 中出现的 stage 事件和答案 token 可以在会话详情中按同一轮次复查。Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py), [api/tool.py](cute-tool/cute_tool/api/tool.py)

**不变量四：Qdrant 与 SQLite 不是单事务。** 删除文件按“文件元数据 → canonical 文档 → 向量索引”的顺序执行；任一存储失败时，调用方需要结合列表状态与向量清理结果排查残留。Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py)

| 现象 | 优先检查 | 代码依据 |
|---|---|---|
| 上传成功但检索不到 | 文件是否从 PENDING/RUNNING 到 SUCCESS；Qdrant collection 是否创建 | `add_files` 只排队；`VectorStore` 懒建集合 |
| 图片召回为空 | `MRAG_IMAGE_INDEX_MODE` 是否为 `text_proxy`；阈值是否过高 | `text_proxy` 下 image/page 检索直接返回空槽位 |
| 查询过程很慢 | 子问题数量、每轮总结并发、`RETRIEVAL_*_THRESHOLD` | `iter_retrieval` 最多 3 轮，每轮并发总结 |
| 全文回显失败 | `get_file_full_content` 返回的四态与 `error_message` | canonical 正文缺失会返回 `UNAVAILABLE` |
| 历史中 turn 缺失 | 请求是否传 `session_id`；流是否异常终止 | 只有带 session_id 才创建 turn，`finally` 统一落库 |
| MinerU 解析失败 | API key、base URL、batch 结果与 `full_zip_url` | 客户端轮询到 failed/error 会直接抛错 |

Sources: [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [vector_store.py](cute-tool/cute_tool/tool/mrag/storage/vector_store.py), [image_retriever.py](cute-tool/cute_tool/tool/mrag/retrieval/image_retriever.py), [aigent.py](cute-tool/cute_tool/tool/mrag/query/aigent.py), [document.py](cute-tool/cute_tool/tool/mrag/api/routes/document.py), [api/tool.py](cute-tool/cute_tool/api/tool.py), [mineru_client.py](cute-tool/cute_tool/tool/mrag/document/mineru_client.py)

## Next steps

需要理解 MRAG 嵌入在 Python 工具服务中的位置，可继续阅读 [FastAPI 工具服务结构](./19-fastapi-gong-ju-fu-wu-jie-gou.md)。如果关注另一种检索链路，可跳转到 [DeepSearch 深度检索](./20-deepsearch-shen-du-jian-suo.md) 或 [NL2SQL 与 Table RAG](./22-nl2sql-yu-table-rag.md)。若要利用 `includeRetrievalTrace` 做回归与指标评估，可结合 [Agent 评测框架](./29-agent-ping-ce-kuang-jia.md)。