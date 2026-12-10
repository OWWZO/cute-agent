package org.wwz.ai.domain.agent.rag;

import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.rag.model.column.ColumnValueSearchRequest;
import org.wwz.ai.domain.agent.rag.model.query.ColumnSchemaRecallQuery;
import org.wwz.ai.domain.agent.rag.model.query.DataAgentChatQuery;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgressListener;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;

import java.util.List;
import java.util.Map;

/** Data Query domain operations for schema recall, NL2SQL, and analytical query execution. */
public interface DataAgentQueryService {

    /** 构造一个挂载全部模型 schema 的基础查询上下文（不是返回 schema 列表）。 */
    Nl2SqlQuery buildQueryWithAllSchema();

    /**
     * 向量召回模型字段。
     * <p>载荷结构由向量库 payload 决定，无法在编译期收窄，稳定键只有两个：
     * {@code score}（Float，召回得分）与 {@code _id}（String，向量点 ID）；
     * 其余键为 Qdrant payload 原样透传（当前适配器统一转为 String 值）。
     * 失败时返回空列表，不抛异常。</p>
     */
    List<Map<String, Object>> recallSchemaColumns(ColumnSchemaRecallQuery query);

    /**
     * ES 召回列值样例。
     * <p>载荷结构由索引 {@code _source} 决定，无法在编译期收窄，稳定键只有
     * {@code score}（Float，相关度；上游未返回时该键缺失）；
     * 其余键为 {@code _source} 字段原样透传，保持 ES 返回的原始类型。
     * 失败时返回空列表，不抛异常。</p>
     */
    List<Map<String, Object>> recallColumnValues(ColumnValueSearchRequest query);

    void chatQuery(DataAgentChatQuery query, AgentMessageStream stream) throws Exception;

    /**
     * 同步取数。实现吞掉执行异常并返回空列表以便 HTTP 调用方降级，
     * 失败信息仅记录在服务端日志；调用方无法从返回值区分「无数据」与「查询失败」。
     */
    List<DataQueryResult> apiChatQuery(DataAgentChatQuery query);

    /**
     * 同步取数（严格模式）。
     * <p>与 {@link #apiChatQuery} 不同，执行异常直接向调用方抛出，
     * 让工具层能区分「零行结果」和「查询失败」。</p>
     */
    List<DataQueryResult> apiChatQueryStrict(DataAgentChatQuery query) throws Exception;

    /**
     * 流式取数：在 NL2SQL 的思考、SQL 生成和执行阶段回调进度。
     * <p>实现必须保持 {@link #apiChatQueryStrict} 的异常语义，方便工具层区分
     * 零行结果与查询失败。</p>
     */
    default List<DataQueryResult> apiChatQueryStreaming(DataAgentChatQuery query,
                                                        DataQueryProgressListener progress)
            throws Exception {
        return apiChatQueryStrict(query);
    }

    /** 单次查询可返回的最大行数（已应用配置硬顶）。 */
    int maxResultRows();

    SqlExecutionResult testQuery(DataAgentChatQuery query);

    Nl2SqlQuery buildNl2SqlQuery(String query);

    /**
     * 按自然语言问题召回相关模型与字段。
     * <p>召回为空时返回空列表，<b>不回退全量 schema</b>；调用方需要全量时改走
     * {@link #queryAllModelsWithSchema()}。返回结果按模型召回总分降序。</p>
     */
    List<DataQueryModelDescriptor> recallModels(String question);

    /**
     * 执行 Agent 手写的只读 SQL。
     * <p>依次校验：只读 SELECT、模型已登记、表数 ≤ 3、JOIN 命中
     * {@code chat_model_relation}；通过后复用 {@code queryData} 的表名重写与行数控制。
     * 返回的 {@link DataQueryResult} 中 {@code nl2sqlResult} 是真实执行 SQL，
     * <b>不得直接回传给模型</b>（会泄漏物理表名）。</p>
     */
    List<DataQueryResult> runSql(String sql, Integer maxRows) throws Exception;

    /**
     * 只做静态校验：只读 SELECT、模型已登记、表数上限、JOIN 白名单，不连接数据库。
     */
    void validateSql(String sql);

    /**
     * 静态校验后执行真实 EXPLAIN，返回执行计划行，不返回业务数据。
     * <p>失败抛 {@link IllegalArgumentException}，消息包含数据库原始错误，供模型修复。</p>
     */
    SqlExecutionResult explainSql(String sql);

    /**
     * 采样某列的值分布：按频次倒序返回，最多 {@code limit + 1} 行用于判断是否截断。
     * <p>只读、有界；模型或列不存在时抛 {@link IllegalArgumentException}。</p>
     */
    List<Map<String, Object>> sampleColumnValues(String modelCode, String columnId, int limit);

    List<DataQueryModelDescriptor> queryAllModelsWithSchema();

    SqlExecutionResult previewData(String modelCode);
}
