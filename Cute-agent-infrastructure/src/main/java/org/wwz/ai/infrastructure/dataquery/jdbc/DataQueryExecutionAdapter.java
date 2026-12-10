package org.wwz.ai.infrastructure.dataquery.jdbc;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;
import org.wwz.ai.infrastructure.dataquery.provider.jdbc.JdbcDataProvider;
import org.wwz.ai.infrastructure.dataquery.provider.jdbc.JdbcQueryRequest;
import org.wwz.ai.infrastructure.dataquery.util.JdbcUtils;

import java.sql.SQLException;

/**
 * JDBC 数据查询端口实现。
 * 负责把 domain 语义请求翻译为 infrastructure 侧 JDBC 查询请求。
 */
@Component
@RequiredArgsConstructor
public class DataQueryExecutionAdapter implements DataQueryExecutionPort {

    private static final int EXPLAIN_MAX_ROWS = 50;

    private final JdbcDataProvider jdbcDataProvider;
    private final JdbcDataSourceProperties properties;

    @Override
    public SqlExecutionResult query(String sql) {
        return query(sql, 0);
    }

    @Override
    public SqlExecutionResult query(String sql, int limit) {
        // 端口层保持 domain 请求简单；JDBC 方言、连接池和 Statement limit 全部在 infrastructure 请求中补齐。
        JdbcQueryRequest jdbcQueryRequest = new JdbcQueryRequest();
        jdbcQueryRequest.setJdbcConnectionConfig(JdbcUtils.parseJdbcConnectionConfig(properties));
        jdbcQueryRequest.setSql(sql);
        jdbcQueryRequest.setLimit(limit);
        try {
            return jdbcDataProvider.queryData(jdbcQueryRequest);
        } catch (SQLException exception) {
            throw new IllegalStateException("Data query execution failed", exception);
        }
    }

    @Override
    public SqlExecutionResult explain(String sql) {
        if (StringUtils.isBlank(sql)) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        // 只拼固定前缀：调用方无法传入 EXPLAIN ANALYZE，避免把预检变成真实执行。
        return query("explain " + sql, EXPLAIN_MAX_ROWS);
    }
}
