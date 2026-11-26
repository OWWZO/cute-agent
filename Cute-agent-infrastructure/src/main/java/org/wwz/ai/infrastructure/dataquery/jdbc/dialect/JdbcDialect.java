package org.wwz.ai.infrastructure.dataquery.jdbc.dialect;



import org.wwz.ai.infrastructure.dataquery.provider.jdbc.JdbcQueryRequest;

import java.sql.*;
import java.util.Properties;

/**
 * JDBC 方言能力抽象。
 *
 * <p>方言负责驱动标识、连接校验 SQL、语句游标参数和分页/限流 SQL 的差异；查询
 * 上层只依赖这些能力，不直接判断 MySQL、H2 或 ClickHouse。默认实现提供通用查询
 * 上限和分页行为，特殊数据库可覆盖相关方法。</p>
 */
public interface JdbcDialect {

    public static final int DEFAULT_FETCH_SIZE = 10000;
    public static final int DEFAULT_EXPORT_FETCH_SIZE = 1000;
    public static final int EXPORT_MAX_SIZE = 1000000;
    /** setMaxRows 的硬顶，与领域层 max-result-rows 的硬顶保持一致。 */
    public static final int MAX_RESULT_ROWS = 100000;
    public static final int QUERY_MAX_TIME = 300;

    DialectEnum dialectName();

    String driverName();

    default String testSql() {
        return "SELECT 1";
    }

    default PreparedStatement createPreparedStatement(Connection connection, String queryTemplate, Integer fetchSize) throws SQLException {
        return createPreparedStatement(connection, queryTemplate, fetchSize, fetchSize);
    }

    /**
     * 查询语句使用只读、正向游标。
     *
     * <p>{@code fetchSize} 只控制单次网络批量，{@code maxRows} 才是结果行数上限。
     * 两者混用时 20000 行的配置会被 fetchSize 的 10000 上限静默砍半。</p>
     */
    default PreparedStatement createPreparedStatement(Connection connection, String queryTemplate,
                                                      Integer fetchSize, Integer maxRows) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(queryTemplate, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        statement.setFetchSize(normalizeFetchSize(fetchSize));
        statement.setMaxRows(normalizeMaxRows(maxRows, fetchSize));
        statement.setQueryTimeout(QUERY_MAX_TIME);
        return statement;
    }

    default Statement createStatement(Connection connection, Integer fetchSize) throws SQLException {
        return createStatement(connection, fetchSize, fetchSize);
    }

    default Statement createStatement(Connection connection, Integer fetchSize, Integer maxRows) throws SQLException {
        Statement statement = connection.createStatement();
        statement.setFetchSize(normalizeFetchSize(fetchSize));
        statement.setMaxRows(normalizeMaxRows(maxRows, fetchSize));
        statement.setQueryTimeout(QUERY_MAX_TIME);
        return statement;
    }

    private static int normalizeFetchSize(Integer fetchSize) {
        if (fetchSize == null || fetchSize <= 0 || fetchSize > DEFAULT_FETCH_SIZE) {
            return DEFAULT_FETCH_SIZE;
        }
        return fetchSize;
    }

    private static int normalizeMaxRows(Integer maxRows, Integer fetchSize) {
        Integer requested = maxRows != null ? maxRows : fetchSize;
        if (requested == null || requested <= 0) {
            return DEFAULT_FETCH_SIZE;
        }
        return Math.min(requested, MAX_RESULT_ROWS);
    }

    default Statement createStreamStatement(Connection connection, Integer fetchSize) throws SQLException {
        // 导出流采用驱动约定的最小 fetch 值，并设置独立的导出最大行数。
        Statement statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        statement.setFetchSize(Integer.MIN_VALUE);
        statement.setMaxRows(EXPORT_MAX_SIZE);
        statement.setQueryTimeout(QUERY_MAX_TIME);
        return statement;
    }


    default String pagingHead(int start, int pageSize) {
        return "";
    }

    static String stripTrailingSemicolon(String sql) {
        if (sql == null) {
            return "";
        }
        String stripped = sql.strip();
        while (stripped.endsWith(";")) {
            stripped = stripped.substring(0, stripped.length() - 1).strip();
        }
        return stripped;
    }

    default String pagingEnd(int start, int pageSize) {
        return " LIMIT " + ((long) start * pageSize) + "," + pageSize;
    }

    /**
     * 分页 SPI：由方言或单测显式调用；主执行路径当前只使用 {@link #formatSql(String)}。
     */
    default String formatPagingSql(int start, int pageSize, String sql) {
        // 外部页码按 1 开始；0 或负数都收敛到第 1 页，避免拼出 LIMIT -N。
        if (start < 1) {
            start = 1;
        }
        return pagingHead(start - 1, pageSize)
                + stripTrailingSemicolon(sql)
                + pagingEnd(start - 1, pageSize);
    }

    default Properties defaultProperties() {
        return new Properties();
    }

    default String formatSql(String sql) {
        return sql;
    }

    /**
     * 默认方言不追加分页限制；需要该能力的方言应覆盖此方法。
     */
    default String setLimit(JdbcQueryRequest request) {
        return request.getSql();
    }

    default boolean hasLimit(String sql) {
        // 先去除注释再判断 LIMIT，避免用户 SQL 中的注释文本触发重复分页。
        // 移除注释
        String newSql = sql.toUpperCase()
                .replaceAll("/\\*.*?\\*/", "")
                .replaceAll("--[^\\r\\n]*", " ")
                .replaceAll("#[^\\r\\n]*", " ")
                .replaceAll("\\s+", " ")
                .trim();
        //LIMIT n 或 LIMIT m,n 或 LIMIT n OFFSET m
        return newSql.matches("(?s).*\\bLIMIT\\s+\\d+\\s*(,\\s*\\d+\\s*)?(\\s|;|$).*") ||
                newSql.matches("(?s).*\\bLIMIT\\s+\\d+\\s+OFFSET\\s+\\d+\\s*(\\s|;|$).*");
    }

    /**
     * 限流分页 SPI：由方言或单测显式调用；主执行路径当前只使用 {@link #formatSql(String)}。
     */
    default String formatLimitSql(int start, int pageSize, String sql) {
        // 已经带 LIMIT 的 SQL 原样保留，否则追加当前方言的分页片段。
        String newSql = formatSql(sql);
        if (hasLimit(newSql)) {
            return newSql;
        }
        return formatPagingSql(start, pageSize, newSql);
    }

}
