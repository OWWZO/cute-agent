---
title: NL2SQL 与 Table RAG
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
本文只讨论“问数”链路中的两个紧耦合能力：**Table RAG** 负责把自然语言问题映射到最小可信的表结构/列值子集，**NL2SQL** 负责在该子集上生成可被后端解析、校验和执行的 SQL。可以先建立一条架构假设：Table RAG 解决“看哪些表、哪些字段”的召回问题，NL2SQL 解决“如何把问题变成 SQL”的生成问题，Java domain 层负责降级、SSE 协议消费、模型占位符替换、只读校验、执行和结果投影。 Sources: [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py), [DataAgentQueryServiceImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

## 架构定位：召回层与生成层的职责边界

从调用边界看，Python 工具服务暴露两个独立 HTTP 入口：`/v1/tool/table_rag` 返回表/列召回结果，`/v1/tool/nl2sql` 以一次性 JSON 或 SSE 返回思考过程与生成 SQL；Java 侧 `TableRagService` 和 `Nl2SqlQueryService` 分别封装这两个远端调用，并在 `DataAgentQueryServiceImpl` 中把它们编排成完整问数流程。 Sources: [tool.py](cute-tool/cute_tool/api/tool.py), [tool.py](cute-tool/cute_tool/api/tool.py), [TableRagService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/TableRagService.java), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

下表给出两个能力的职责拆分；注意 Table RAG 本身不执行 SQL，NL2SQL 生成端点本身也不执行 SQL，真正的执行边界在 Java domain 层。 Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py), [protocal.py](cute-tool/cute_tool/model/protocal.py), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

| 能力 | HTTP 入口 | 核心输入 | 核心输出 | 明确边界 |
|---|---|---|---|---|
| Table RAG | `/v1/tool/table_rag` | `query`、`modelCodeList`、`schemaInfo`、`useVector`、`useElastic`、`recallType` | 召回后的表与列 schema 列表 | 只做 schema/列值召回与列过滤，不执行查询 |
| NL2SQL | `/v1/tool/nl2sql` | `query`、`modelCodeList`、`schemaInfo`、`currentDateInfo`、`dbType` | 问题拆解与 SQL pair，含思考事件 | 只生成 SQL 文本，不负责执行结果 |
| Java 编排 | domain service | `Nl2SqlQuery` | `DataQueryResult` 列表 | 负责降级、解析、表名重写、只读校验、限流执行 |

阅读下图前，只需记住两个方向：**召回方向**从用户问题走向最小 schema 子集，**生成方向**从最小 schema 子集走向 SQL，再由 Java 侧把模型编码替换成真实表或子查询。 Sources: [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

```mermaid
flowchart LR
    Q[用户自然语言问题] --> J[DataAgentQueryServiceImpl]
    J --> TR[TableRagService]
    TR -->|POST /v1/tool/table_rag| PYTR[TableRAGAgent]
    PYTR --> ES[ES 列值召回]
    PYTR --> QD[Qdrant schema 召回]
    PYTR --> CF[ColumnFilterModule]
    CF --> S[召回后的 schema 子集]
    S --> N[Nl2SqlQuery.schemaInfo]
    J --> NL[Nl2SqlQueryService]
    NL -->|POST /v1/tool/nl2sql| PYNL[NL2SQLAgent]
    PYNL --> SQL[Generated SQL]
    SQL --> P[SQL 解析与模型编码重写]
    P --> G[只读 SELECT 校验]
    G --> E[数据源执行与行数截断]
```

## Table RAG：向量召回、列值召回与融合排序

`TableRAGAgent.choose_schema()` 是召回主入口：当 `use_vector=true` 时，先用 jieba 抽取关键词与整句问题做 Qdrant schema 召回，再用 `extract_column_prompt` 让 LLM 生成候选字段名并继续召回，最后对 Qdrant 结果按 `modelCode-columnId` 去重并累加分数排序；当 `use_elastic=true` 时，用 jieba 词与 `extract_cell_prompt` 生成的类别值走 ES 列值召回。 Sources: [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [table_rag.yaml](cute-tool/cute_tool/prompt/table_rag.yaml)

两条召回通道解决的问题不同：Qdrant 面向“列名/字段语义”，ES 面向“列值中出现过的业务词”。`Retriever.qd_merge_rerank()` 把同一列的多次命中合并为一个列级候选，`Retriever.qd_es_merge()` 再把 ES 命中的 `value` 注入 schema 的 `fewShot`，使后续列过滤与 SQL 生成都能看到更贴近用户表达的采样值。 Sources: [retriever.py](cute-tool/cute_tool/tool/table_rag/retriever.py), [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py)

| 通道 | 检索目标 | 触发条件 | 关键实现 | 结果形态 |
|---|---|---|---|---|
| Qdrant 向量召回 | schema/字段名语义 | `useVector=true` 且启用向量配置 | `qdrant_recall()`、`QdrantRecall.search()` | 带 `score` 的列 schema 列表 |
| ES 列值召回 | 单元格采样值 | `useElastic=true` 且 ES 客户端可用 | `es_recall()`、`ElasticsearchClient.search_body()` | `modelCode-columnId` 到 `_source` 的映射 |
| LLM 关键词扩展 | 消歧与同义词 | 向量/ES 分支内调用 | `extract_column_prompt`、`extract_cell_prompt` | JSON 字符串数组 |

ES 查询默认使用 `ik_max_word` analyzer，但如果索引不存在该 analyzer，会在一次失败后关闭自定义 analyzer 并回退到索引默认分析器；ES 客户端未配置 host 时不会抛错，而是返回空召回，这让 Table RAG 在缺少 ES 的环境里仍可依赖 Qdrant 或上层降级路径。 Sources: [es_client.py](cute-tool/cute_tool/tool/table_rag/es_client.py), [es_client.py](cute-tool/cute_tool/tool/table_rag/es_client.py), [retriever.py](cute-tool/cute_tool/tool/table_rag/retriever.py)

`recallType` 决定召回深度：`only_recall` 只执行粗排召回，适合快速拿回候选 schema；其他值进入完整 `run()`，在候选 schema 上继续做表过滤与列过滤。Java 侧如果 ES 与 Qdrant 都没开启，会直接跳过 Table RAG；若远端报错或返回空数据，则降级为空列表，由上游决定是否回退到全量 schema。 Sources: [tool.py](cute-tool/cute_tool/api/tool.py), [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [TableRagService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/TableRagService.java)

```mermaid
flowchart TD
    A[query + modelCodeList] --> B[get_jieba_queries]
    B --> C{use_vector}
    C -->|是| D[Qdrant 关键词召回]
    C -->|否| F
    D --> E[extract_column_prompt LLM 扩展]
    E --> G[qd_merge_rerank]
    F{use_elastic} -->|是| H[ES jieba 列值召回]
    F -->|否| K
    H --> I[extract_cell_prompt LLM 扩展]
    I --> J[更多 ES 列值召回]
    G --> K[qd_es_merge]
    J --> K
    K --> L[按表累加 score 并截断]
    L --> M[candidate schema list]
```

## ColumnFilterModule：两阶段高召回筛选

`ColumnFilterModule` 是 Table RAG 精排和 NL2SQL schema 整理共用的关键组件。它采用“先粗筛表、再逐表筛列”的策略：表数量小于阈值或关闭首阶段时，直接并发做单表列筛选；否则先按批次调用 `table_filter_prompt` 选出相关表编号，再用 `as_completed` 在首批结果到达后立即提交单表列筛选任务，两级使用独立 `Semaphore` 隔离并发预算。 Sources: [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [table_rag.yaml](cute-tool/cute_tool/prompt/table_rag.yaml)

单表列筛选要求 LLM 返回严格 JSON：`relatedFlag` 表示表是否与问题相关，`columnIndexes` 表示保留列编号。实现上，`columnIndex` 是在 prompt 生成前按列顺序写入的，随后从返回 indexes 中恢复列；`defaultRecall=1` 的列即使未被 LLM 选中也会被保留，这是防止业务规则要求的维度或必选字段被语义筛选误删的关键策略。 Sources: [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [table_rag.yaml](cute-tool/cute_tool/prompt/table_rag.yaml)

| 阶段 | Prompt | 模型输出 | 失败处理 | 设计意图 |
|---|---|---|---|---|
| 表粗筛 | `table_filter_prompt` | 表编号数组，如 `[1,2,3]` | batch 异常被记录后跳过 | 宁可多选表，避免早期漏表 |
| 列精筛 | `column_filter_prompt` | `{"relatedFlag":true,"columnIndexes":[...]}` | JSON 解析失败后带错误信息重试 3 次 | 宁可多保留列，避免漏掉业务规则字段 |

JSON 容错不是简单的 `json.loads`：实现先尝试提取 ` ```json ... ``` `，再尝试解析整串，最后尝试截取首个 `{` 到最后一个 `}` 的片段；每次重试都会清空本次 `llm_response`，避免把前一次非法响应拼接到下一次输入。测试覆盖了“第一次非法 JSON、第二次合法 JSON”的重试路径，确保列筛选不会因为一次模型格式漂移直接失败。 Sources: [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [test_table_column_filter.py](cute-tool/tests/test_table_column_filter.py)

## NL2SQL：从问题改写、思考到 SQL 生成

`NL2SQLAgent.run()` 的并发点是 **rank 与 rewrite 互不依赖**：一边启动 `ColumnFilterModule.batch_get_result()` 做 schema 精排，一边调用 rewrite 模型改写问题；两者都完成后格式化 schema，再进入 `think` 流式阶段，最后调用 SQL 生成模型。这个顺序把“字段集合确定”与“问题语义稳定”放在 SQL 生成之前，避免生成器在不确定 schema 上自由发挥。 Sources: [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py)

`rewrite_prompt` 遵循最小改动原则，只补充业务规则、时间约束和专业名词解释，明确禁止改变用户语义；`think_prompt` 要求基于字段信息拆解核心指标、维度、字段匹配和回答逻辑，并禁止输出“信息不足”“无法查询”等结论性语句；`nl2sql_prompt` 则要求按 `问题###SQL@@@问题###SQL` 输出多个子问题，禁止 JOIN，要求使用字段 ID，并规定非统计查询用 `DISTINCT` 去重、聚合字段使用别名。 Sources: [nl2sql.yaml](cute-tool/cute_tool/prompt/nl2sql.yaml), [nl2sql.yaml](cute-tool/cute_tool/prompt/nl2sql.yaml), [nl2sql.yaml](cute-tool/cute_tool/prompt/nl2sql.yaml)

`m_schema_trans()` 把召回到的列转换为 SQL 生成器可读的 schema 文本，包含字段 ID、字段名、类型、描述、别名、fewShot，并追加业务规则、时间规则和数据表使用规范。提示词中明确要求“只能使用当前表给出的字段”，因此 Table RAG 的列过滤结果直接决定 NL2SQL 能否遵循字段边界。 Sources: [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py), [nl2sql.yaml](cute-tool/cute_tool/prompt/nl2sql.yaml)

```mermaid
sequenceDiagram
    participant J as Java / Client
    participant A as NL2SQLAgent
    participant R as ColumnFilterModule
    participant L as LLM Gateway
    participant Q as asyncio.Queue

    J->>A: run(NL2SQLRequest, stream?)
    par schema rank
        A->>R: batch_get_result()
        R->>L: table/column filter prompts
        R-->>A: filtered schema
    and query rewrite
        A->>L: rewrite_prompt
        L-->>A: rewritten query
    end
    A->>A: m_schema_format()
    A->>L: think_prompt(stream=true)
    loop stream chunks
        L-->>A: chunk
        A->>Q: status=nl2sql_think
    end
    A->>Q: status=finished_stream
    A->>L: nl2sql_prompt(stream=false)
    L-->>A: query###sql@@@...
    A->>Q: status=data
    A->>Q: [DONE]
```

SSE 事件协议由 `asyncio.Queue` 串起：`nl2sql_think` 携带累计思考文本，`finished_stream` 标志思考阶段结束，`data` 携带拆解后的 SQL 列表，`finished` 与 `[DONE]` 用于结束消费；Java 的 `Nl2SqlSseListener` 显式处理 `nl2sql_think`、`finished_stream` 和 `data`，并忽略 `[DONE]`、heartbeat 与空行。 Sources: [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py), [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py), [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

| 事件 `status` | 发送方 | 载荷 | Java 侧处理 |
|---|---|---|---|
| `nl2sql_think` | Python think 阶段 | `nl2sql_think` 累计文本 | 转成 `THINK` 流式事件 |
| `finished_stream` | Python think 阶段 | 空 `data` | 转成 `FINISHED_STREAM` |
| `data` | Python SQL 生成阶段 | `[{"query":..., "nl2sql":...}]` | 保存为 `Nl2SqlResult` |
| `finished` / `[DONE]` | Python 收尾 | 空载荷或字符串 | `[DONE]` 被 listener 忽略并作为连接结束信号 |

流式端点通过后台线程持有复制的 `contextvars` 上下文，再在线程内 `asyncio.run(NL2SQLAgent(queue=queue).run(body))`，这让 FastAPI SSE 生成器可以边消费队列边向客户端发事件；非流式端点直接 `await NL2SQLAgent().run(body)`，适合同步问数调用。 Sources: [tool.py](cute-tool/cute_tool/api/tool.py)

## Java 执行闭环：SQL 不是终点，而是受控查询计划

Java 侧在构建 `Nl2SqlQuery` 时先调用 `enrichNl2Sql()`：若 Table RAG 召回为空，读取全量 schema；若召回非空，则查询 `defaultRecall` 字段并合并到召回结果，再按 `modelCode` 写回每个模型的 `schemaList`。这意味着 Table RAG 输出不是最终不可变输入，Java 仍会补齐业务上必须保留的字段。 Sources: [DataAgentQueryServiceImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java)

拿到 NL2SQL 结果后，`Nl2SqlQueryService` 会先用 `replaceFirstMatchedOrThrow()` 给未反引号包裹的模型编码加反引号，再解析 SELECT SQL，定位 `FROM` 的模型编码，按模型类型把编码替换为真实表名或 `(subquery) t`，并在替换后再次执行只读 SELECT 校验。这里的二次校验非常关键，因为真正执行的是替换后的 `realSql`，而不是模型最初生成的 SQL 文本。 Sources: [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

执行层还设置了行数上限：默认 20,000 行、硬上限 100,000 行，配置值会被夹到 `[1, 硬顶]`；数据源侧按上限查询后，Java 再截断一次，避免提示词注入诱导的全表扫描把结果集读爆内存。 Sources: [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)

| 责任点 | Python 工具服务 | Java domain 层 |
|---|---|---|
| schema 召回 | 向量、ES、LLM 关键词扩展、列过滤 | 开关判断、空召回降级、defaultRecall 合并 |
| SQL 生成 | 改写、思考、SQL 文本生成、事件推送 | SSE 消费、结果反序列化 |
| SQL 安全 | 提示词约束字段与单表 | Calcite 解析、模型编码替换、二次只读校验 |
| 执行预算 | 不执行 SQL | 行数上限、硬顶、结果截断 |

## 配置与请求契约

请求契约使用 Java camelCase 别名兼容：`TableRAGRequest` 接受 `modelCodeList`、`schemaInfo`、`useVector`、`useElastic`、`recallType`；`NL2SQLRequest` 接受同一批 schema 字段，并额外使用 `dbType` 映射到 SQL 方言，默认 `mysql`。Java 的 `Nl2SqlQuery` 序列化字段与这些别名对齐，测试也断言了请求必须包含 `schemaInfo`、`currentDateInfo`、`recallType` 等字段。 Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py), [protocal.py](cute-tool/cute_tool/model/protocal.py), [Nl2SqlQuery.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/model/query/Nl2SqlQuery.java), [DataQueryWireContractTest.java](Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQueryWireContractTest.java)

配置分成三组：ES/Qdrant 连接、Table RAG 召回与过滤参数、NL2SQL 三个模型名。尤其要注意 Table RAG 直连 Qdrant 只读取 `DATA_AGENT_QDRANT_*`，不会回退到共享的 `QDRANT_*`，也不接受 `TR_QDRANT_HOST/PORT/API_KEY` 覆盖；`TR_QDRANT_URL` 只在存在时切换到 HTTP 向量召回服务。 Sources: [.env_template](cute-tool/.env_template), [.env_template](cute-tool/.env_template), [qdrant_utils.py](cute-tool/cute_tool/util/qdrant_utils.py), [retriever.py](cute-tool/cute_tool/tool/table_rag/retriever.py), [test_table_rag_shared_config.py](cute-tool/tests/test_table_rag_shared_config.py)

| 配置组 | 关键变量 | 作用 |
|---|---|---|
| ES 连接 | `DATA_AGENT_ES_HOST`、`DATA_AGENT_ES_SCHEME`、`DATA_AGENT_ES_API_KEY`、`TR_ES_CONFIGS_INDEX`、`TR_ES_RECALL_TOP_K` | 列值召回索引、认证与 topK |
| Qdrant 连接 | `DATA_AGENT_QDRANT_ENABLE`、`DATA_AGENT_QDRANT_URL/HOST/PORT/API_KEY`、`TR_QDRANT_URL` | 直连向量库或 HTTP 向量服务 |
| 召回/精排 | `TR_QD_RECALL_TOP_K`、`TR_QD_THRESHHOLD`、`TR_IS_FIRST_FILTER_TABLE`、`TR_TABLE_FILTER_BATCH_SIZE` | 向量阈值、两阶段过滤开关、批大小 |
| Prompt 截断 | `TR_SCHEMA_LIST_MAX_LENGTH`、`TR_BUSINESS_PROMPT_MAX_LENGTH`、`TR_USE_PROMPT_MAX_LENGTH` | 控制列过滤 prompt 体积 |
| NL2SQL 模型 | `NL2SQL_MODEL_NAME`、`REWRITE_MODEL_NAME`、`THINK_MODEL_NAME` | 分别控制生成、改写、思考模型 |

代码中存在两套截断配置读取点：`TableRAGAgent` 用 `TABLE_RAG_*` 读取表描述截断长度，而 `ColumnFilterModule` 用 `TR_*` 读取列过滤 prompt 截断长度；`model_code_topk` 与 `schema_topk` 在构造器中默认为 `None`，最终由 `all_table_schema_list2model_code_schema()` 转成“不截断”。高级排障时应以实际构造对象里的值为准，而不是只看 `.env_template` 中声明的变量名。 Sources: [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [table_rag.py](cute-tool/cute_tool/tool/table_rag/table_rag.py), [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [.env_template](cute-tool/.env_template)

## 失败路径与可观测性

失败路径的设计重点是“不把局部召回失败放大成整条问数失败”。Table RAG 远端异常会在 Java 侧重试一次，仍失败或空数据则返回空列表；上游随后回退到数据库全量 schema；列过滤 LLM 在多轮非法 JSON 后才会抛出带错误上下文的异常；NL2SQL 异常会通过同一队列写入 `code=6001` 的响应，并在 `finally` 中追加 `[DONE]`，保证 SSE 客户端不会永远等待。 Sources: [TableRagService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/TableRagService.java), [DataAgentQueryServiceImpl.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/DataAgentQueryServiceImpl.java), [table_column_filter.py](cute-tool/cute_tool/tool/table_rag/table_column_filter.py), [nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py)

| 症状 | 优先检查层 | 证据点 |
|---|---|---|
| Table RAG 返回空 `data` | Java 配置开关或 Python ES/Qdrant 是否启用 | Java 未开启 ES/Qdrant 时直接返回空；Python 未配置 ES host 时跳过 ES |
| 召回很多无关列 | 列过滤 prompt 与 `defaultRecall` | prompt 强制高召回，`defaultRecall=1` 必保留 |
| SSE 长时间不结束 | NL2SQL 队列收尾与 Java 超时 | Python `finally` 推 `[DONE]`；Java 设置 120 秒有界等待 |
| SQL 中出现未预期表名 | 模型编码重写与只读校验 | Java 只重写当前查询 `FROM` 的模型并二次校验 final SQL |

现有测试覆盖了几类关键回归：列过滤重试必须清空上一轮响应；Table RAG Qdrant 配置不得回退共享配置或接受 `TR_*` 地址覆盖；Java `TableRagService` 遇到空 `data` 必须返回空列表；wire contract 必须兼容 Python 返回的 snake_case 字段如 `nl2sql_think`、`err_msg`。这些测试共同锁定了召回、协议和降级三条边界。 Sources: [test_table_column_filter.py](cute-tool/tests/test_table_column_filter.py), [test_table_rag_shared_config.py](cute-tool/tests/test_table_rag_shared_config.py), [TableRagServiceFallbackTest.java](Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/TableRagServiceFallbackTest.java), [DataQueryWireContractTest.java](Cute-agent-app/src/test/java/org/wwz/ai/test/domain/dataagent/DataQueryWireContractTest.java)

## 下一步

如果要继续沿着请求链路上溯或下探，可以按目录顺序阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 理解事件如何进入前端，按 [LLM 调用与协议路由](./9-llm-diao-yong-yu-xie-yi-lu-you.md) 理解多模型调用的统一出口，按 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md) 核对 ES/Qdrant 与模型配置，按 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi) 理解模型元数据来源。若关注的是结果如何进入工作台，则继续到 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md)；若要与另一类检索能力对照，可阅读 [多模态 RAG 与知识库](./21-duo-mo-tai-rag-yu-zhi-shi-ku.md)。 Sources: [tool.py](cute-tool/cute_tool/api/tool.py), [tool.py](cute-tool/cute_tool/api/tool.py), [Nl2SqlQueryService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/rag/Nl2SqlQueryService.java)