package org.wwz.ai.infrastructure.dataquery;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.Nl2SqlQueryService;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 取数金标准：H2（MySQL 模式）固定种子数据 + 真实 SQL 解析/重写/执行。
 * <p>判定同时看 SQL 形状（模型编码已重写为物理表）与结果集。</p>
 */
public class DataQueryGoldenCaseTest {

    private static JdbcDataSource dataSource;
    private Nl2SqlQueryService service;

    @BeforeClass
    public static void initDatabase() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:golden_data_query;"
                + "MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customer ("
                    + "id INT PRIMARY KEY, name VARCHAR(64), region VARCHAR(32), level VARCHAR(32))");
            statement.execute("CREATE TABLE sales_detail ("
                    + "id INT PRIMARY KEY, customer_id INT, order_date DATE, region VARCHAR(32),"
                    + " channel VARCHAR(32), pay_amount DECIMAL(12,2),"
                    + " refund_amount DECIMAL(12,2), status VARCHAR(16))");
            statement.execute("CREATE TABLE product ("
                    + "id INT PRIMARY KEY, name VARCHAR(64), category VARCHAR(32), cost DECIMAL(12,2))");
            statement.execute("CREATE TABLE sales_item ("
                    + "id INT PRIMARY KEY, order_id INT, product_id INT,"
                    + " quantity INT, amount DECIMAL(12,2))");

            statement.execute("INSERT INTO customer VALUES "
                    + "(1,'Alice','east','gold'),(2,'Bob','east','silver'),"
                    + "(3,'Carol','west','gold'),(4,'Dave','west','bronze')");
            statement.execute("INSERT INTO sales_detail VALUES "
                    + "(1,1,DATE '2026-01-05','east','online',100.00,10.00,'paid'),"
                    + "(2,1,DATE '2026-02-05','east','online',200.00,0.00,'paid'),"
                    + "(3,2,DATE '2026-01-06','east','store',150.00,50.00,'paid'),"
                    + "(4,3,DATE '2026-02-07','west','online',300.00,0.00,'cancelled'),"
                    + "(5,4,DATE '2026-03-08','west','store',80.00,0.00,'paid'),"
                    + "(6,2,DATE '2026-03-09','east','online',120.00,20.00,'paid')");
            statement.execute("INSERT INTO product VALUES "
                    + "(1,'Widget A','hardware',20.00),(2,'Widget B','hardware',30.00),"
                    + "(3,'Service C','service',50.00)");
            statement.execute("INSERT INTO sales_item VALUES "
                    + "(1,1,1,2,40.00),(2,1,2,1,30.00),(3,2,2,3,90.00),"
                    + "(4,4,3,1,50.00),(5,5,1,4,80.00),(6,6,3,2,100.00)");
        }
    }

    @Before
    public void setUp() {
        DataQuerySettings settings = new DataQuerySettings();
        settings.getDbConfig().setType("mysql");
        service = new Nl2SqlQueryService(settings, new H2ExecutionPort(dataSource), null, null);
    }

    @Test
    public void singleTableAggregations() throws Exception {
        DataQueryResult byRegion = run(
                "SELECT region, SUM(pay_amount - refund_amount) AS amount "
                        + "FROM sales_detail GROUP BY region ORDER BY region");
        assertSql(byRegion, "from sales_detail", "sum(pay_amount - refund_amount)");
        assertRows(byRegion, 2);
        assertDecimal(byRegion, 0, "amount", "490.00");
        assertDecimal(byRegion, 1, "amount", "380.00");

        DataQueryResult byDate = run(
                "SELECT order_date, SUM(pay_amount) AS amount FROM sales_detail "
                        + "GROUP BY order_date ORDER BY order_date");
        assertRows(byDate, 6);
        assertDecimal(byDate, 0, "amount", "100.00");

        DataQueryResult paidCount = run(
                "SELECT COUNT(*) AS cnt FROM sales_detail WHERE status = 'paid'");
        assertRows(paidCount, 1);
        assertDecimal(paidCount, 0, "cnt", "5");

        DataQueryResult byChannel = run(
                "SELECT channel, SUM(pay_amount) AS amount FROM sales_detail "
                        + "GROUP BY channel ORDER BY amount DESC");
        assertRows(byChannel, 2);
        Assert.assertEquals("online", text(byChannel, 0, "channel"));
        assertDecimal(byChannel, 0, "amount", "720.00");

        DataQueryResult average = run(
                "SELECT ROUND(AVG(pay_amount), 2) AS avg_amount FROM sales_detail");
        assertRows(average, 1);
        assertDecimal(average, 0, "avg_amount", "158.33");
    }

    @Test
    public void twoTableJoins() throws Exception {
        DataQueryResult byCustomer = run(
                "SELECT c.name, SUM(s.pay_amount) AS amount FROM sales_detail s "
                        + "JOIN customer c ON s.customer_id = c.id GROUP BY c.name ORDER BY c.name");
        assertSql(byCustomer, "from sales_detail s", "join customer c");
        assertRows(byCustomer, 4);
        Assert.assertEquals("Alice", text(byCustomer, 0, "name"));
        assertDecimal(byCustomer, 1, "amount", "270.00");

        DataQueryResult eastCustomers = run(
                "SELECT c.name, SUM(s.pay_amount - s.refund_amount) AS amount "
                        + "FROM sales_detail s JOIN customer c ON s.customer_id = c.id "
                        + "WHERE c.region = 'east' GROUP BY c.name ORDER BY c.name");
        assertRows(eastCustomers, 2);
        assertDecimal(eastCustomers, 0, "amount", "290.00");
        assertDecimal(eastCustomers, 1, "amount", "200.00");

        DataQueryResult byLevelChannel = run(
                "SELECT c.level, s.channel, SUM(s.pay_amount) AS amount "
                        + "FROM sales_detail s JOIN customer c ON s.customer_id = c.id "
                        + "GROUP BY c.level, s.channel ORDER BY c.level, s.channel");
        assertRows(byLevelChannel, 4);
        Assert.assertEquals("bronze", text(byLevelChannel, 0, "level"));
        assertDecimal(byLevelChannel, 0, "amount", "80.00");
        Assert.assertEquals("gold", text(byLevelChannel, 1, "level"));
        assertDecimal(byLevelChannel, 1, "amount", "600.00");

        DataQueryResult quantityByCategory = run(
                "SELECT p.category, SUM(i.quantity) AS qty FROM sales_item i "
                        + "JOIN product p ON i.product_id = p.id GROUP BY p.category");
        assertRows(quantityByCategory, 2);
        Assert.assertEquals("hardware", text(quantityByCategory, 0, "category"));
        assertDecimal(quantityByCategory, 0, "qty", "10");

        DataQueryResult amountByProduct = run(
                "SELECT p.name, SUM(i.amount) AS amount FROM sales_item i "
                        + "JOIN product p ON i.product_id = p.id GROUP BY p.name ORDER BY p.name");
        assertRows(amountByProduct, 3);
        Assert.assertEquals("Service C", text(amountByProduct, 0, "name"));
        assertDecimal(amountByProduct, 0, "amount", "150.00");
    }

    @Test
    public void threeTableJoins() throws Exception {
        DataQueryResult customerSales = run(
                "SELECT c.name, SUM(i.amount) AS amount FROM customer c "
                        + "JOIN sales_detail s ON s.customer_id = c.id "
                        + "JOIN sales_item i ON i.order_id = s.id "
                        + "GROUP BY c.name ORDER BY c.name");
        assertSql(customerSales, "join sales_detail s", "join sales_item i");
        assertRows(customerSales, 4);
        assertDecimal(customerSales, 0, "amount", "160.00");
        assertDecimal(customerSales, 1, "amount", "100.00");

        DataQueryResult productQuantity = run(
                "SELECT p.category, SUM(i.quantity) AS qty FROM product p "
                        + "JOIN sales_item i ON i.product_id = p.id "
                        + "JOIN sales_detail s ON s.id = i.order_id GROUP BY p.category");
        assertRows(productQuantity, 2);
        Assert.assertEquals("hardware", text(productQuantity, 0, "category"));
        assertDecimal(productQuantity, 0, "qty", "10");

        DataQueryResult regionCategory = run(
                "SELECT s.region, p.category, SUM(i.amount) AS amount "
                        + "FROM sales_detail s JOIN sales_item i ON i.order_id = s.id "
                        + "JOIN product p ON p.id = i.product_id "
                        + "GROUP BY s.region, p.category ORDER BY s.region, p.category");
        assertRows(regionCategory, 4);
        Assert.assertEquals("east", text(regionCategory, 0, "region"));
        assertDecimal(regionCategory, 0, "amount", "160.00");
    }

    @Test
    public void sqlRepairLoopExecutesSecondAttempt() throws Exception {
        Assert.assertThrows(IllegalStateException.class,
                () -> run("SELECT nope FROM sales_detail"));
        DataQueryResult repairedColumn = run("SELECT COUNT(*) AS cnt FROM sales_detail");
        assertRows(repairedColumn, 1);
        assertDecimal(repairedColumn, 0, "cnt", "6");

        Assert.assertThrows(RuntimeException.class,
                () -> run("SELECT COUNT(*) AS cnt FROM missing_table"));
        DataQueryResult repairedTable = run("SELECT COUNT(*) AS cnt FROM customer");
        assertRows(repairedTable, 1);
        assertDecimal(repairedTable, 0, "cnt", "4");

        Assert.assertThrows(IllegalStateException.class,
                () -> run("SELECT c.nickname FROM customer c "
                        + "JOIN sales_detail s ON s.customer_id = c.id"));
        DataQueryResult repairedJoin = run(
                "SELECT c.name, COUNT(*) AS cnt FROM customer c "
                        + "JOIN sales_detail s ON s.customer_id = c.id GROUP BY c.name");
        assertRows(repairedJoin, 4);
    }

    @Test
    public void emptyResultsAndBusinessSemantics() throws Exception {
        DataQueryResult emptyRegion = run(
                "SELECT region FROM sales_detail WHERE region = 'north'");
        assertRows(emptyRegion, 0);

        DataQueryResult emptyLevel = run(
                "SELECT name FROM customer WHERE level = 'platinum'");
        assertRows(emptyLevel, 0);

        DataQueryResult paidOnly = run(
                "SELECT SUM(pay_amount - refund_amount) AS amount FROM sales_detail "
                        + "WHERE status <> 'cancelled'");
        assertRows(paidOnly, 1);
        assertDecimal(paidOnly, 0, "amount", "570.00");

        DataQueryResult dateWindow = run(
                "SELECT order_date, SUM(pay_amount) AS amount FROM sales_detail "
                        + "WHERE order_date >= DATE '2026-02-01' "
                        + "GROUP BY order_date ORDER BY order_date");
        assertRows(dateWindow, 4);
        assertDecimal(dateWindow, 0, "amount", "200.00");
        assertDecimal(dateWindow, 3, "amount", "120.00");
    }

    private DataQueryResult run(String sql) throws Exception {
        Nl2SqlQuery request = new Nl2SqlQuery();
        request.setRequestId("golden");
        request.setTraceId("golden");
        request.setDbType("mysql");
        request.setSchemaInfo(List.of(
                model("customer", "customer", columns(
                        "id", "INT", "name", "VARCHAR", "region", "VARCHAR", "level", "VARCHAR")),
                model("sales_detail", "sales_detail", columns(
                        "id", "INT", "customer_id", "INT", "order_date", "DATE",
                        "region", "VARCHAR", "channel", "VARCHAR", "pay_amount", "DECIMAL",
                        "refund_amount", "DECIMAL", "status", "VARCHAR")),
                model("product", "product", columns(
                        "id", "INT", "name", "VARCHAR", "category", "VARCHAR", "cost", "DECIMAL")),
                model("sales_item", "sales_item", columns(
                        "id", "INT", "order_id", "INT", "product_id", "INT",
                        "quantity", "INT", "amount", "DECIMAL"))));

        Nl2SqlResult result = new Nl2SqlResult();
        Nl2SqlResult.GeneratedQuery generated = new Nl2SqlResult.GeneratedQuery();
        generated.setQuery("golden case");
        generated.setNl2sql(sql);
        result.setData(List.of(generated));

        List<DataQueryResult> results = service.queryData(request, result);
        Assert.assertEquals(1, results.size());
        return results.get(0);
    }

    private void assertSql(DataQueryResult result, String... fragments) {
        String sql = result.getNl2sqlResult().toLowerCase();
        for (String fragment : fragments) {
            Assert.assertTrue("SQL 缺少片段: " + fragment + "\n" + sql,
                    sql.contains(fragment.toLowerCase()));
        }
    }

    private void assertRows(DataQueryResult result, int expected) {
        Assert.assertEquals(expected, result.getDataList().size());
    }

    private void assertDecimal(DataQueryResult result, int row, String column, String expected) {
        Object value = value(result, row, column);
        Assert.assertNotNull("缺少列: " + column, value);
        Assert.assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(value.toString())));
    }

    private String text(DataQueryResult result, int row, String column) {
        Object value = value(result, row, column);
        Assert.assertNotNull("缺少列: " + column, value);
        return value.toString();
    }

    private Object value(DataQueryResult result, int row, String column) {
        Map<String, Object> values = result.getDataList().get(row);
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(column)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private DataQueryModelDescriptor model(String code, String table, List<DataQuerySchema> columns) {
        DataQueryModelDescriptor model = new DataQueryModelDescriptor();
        model.setModelCode(code);
        model.setModelName(code);
        model.setType("table");
        model.setContent(table);
        model.setSchemaList(columns);
        return model;
    }

    private List<DataQuerySchema> columns(String... pairs) {
        List<DataQuerySchema> columns = new ArrayList<>();
        for (int index = 0; index < pairs.length; index += 2) {
            DataQuerySchema column = new DataQuerySchema();
            column.setColumnId(pairs[index]);
            column.setColumnName(pairs[index]);
            column.setDataType(pairs[index + 1]);
            columns.add(column);
        }
        return columns;
    }

    private static final class H2ExecutionPort implements DataQueryExecutionPort {

        private final JdbcDataSource dataSource;

        private H2ExecutionPort(JdbcDataSource dataSource) {
            this.dataSource = dataSource;
        }

        @Override
        public SqlExecutionResult query(String sql) {
            return query(sql, 0);
        }

        @Override
        public SqlExecutionResult query(String sql, int limit) {
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                if (limit > 0) {
                    statement.setMaxRows(limit);
                }
                try (ResultSet resultSet = statement.executeQuery(sql)) {
                    ResultSetMetaData meta = resultSet.getMetaData();
                    List<String> columns = new ArrayList<>();
                    for (int index = 1; index <= meta.getColumnCount(); index++) {
                        columns.add(meta.getColumnLabel(index));
                    }
                    List<Map<String, Object>> rows = new ArrayList<>();
                    while (resultSet.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int index = 1; index <= meta.getColumnCount(); index++) {
                            row.put(meta.getColumnLabel(index), resultSet.getObject(index));
                        }
                        rows.add(row);
                    }
                    return SqlExecutionResult.builder()
                            .querySql(sql)
                            .success(true)
                            .columnList(columns)
                            .columnEnList(columns)
                            .dataList(rows)
                            .dataSize((long) rows.size())
                            .build();
                }
            } catch (SQLException exception) {
                throw new IllegalStateException(exception.getMessage(), exception);
            }
        }

        @Override
        public SqlExecutionResult explain(String sql) {
            return query("explain " + sql, 50);
        }
    }
}
