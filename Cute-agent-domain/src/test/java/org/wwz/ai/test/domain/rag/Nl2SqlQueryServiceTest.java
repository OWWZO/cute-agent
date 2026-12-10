package org.wwz.ai.test.domain.rag;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.rag.Nl2SqlQueryService;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryPhase;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgress;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * NL2SQL 执行前必须对替换表名后的最终 SQL 重新做只读校验，并强制行数上限。
 */
public class Nl2SqlQueryServiceTest {

    private static final String MODEL_CODE = "sales_model";

    @Test
    public void rejectsSqlThatBecomesNonSelectAfterModelCodeRewrite() {
        RecordingExecutionPort port = new RecordingExecutionPort();
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);

        Nl2SqlQuery request = request("sql", "SELECT * FROM sales_data WHERE 1=0; DROP TABLE users");
        Nl2SqlResult result = result();

        RuntimeException exception = Assert.assertThrows(RuntimeException.class,
                () -> service.queryData(request, result));

        Assert.assertTrue(exception.getMessage().contains("只读 SELECT"));
        Assert.assertNull("非法 SQL 不得进入执行端口", port.sql);
    }

    @Test
    public void executesSelectWithRowCapAndTruncatesOverflow() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        port.rows = rows(Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS + 100);
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);

        List<DataQueryResult> results = service.queryData(request("table", "sales_data"), result());

        Assert.assertEquals("SELECT * FROM sales_data", port.sql);
        Assert.assertEquals("端口多取一行用于判断 truncated",
                Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS + 1, port.limit);
        Assert.assertEquals(1, results.size());
        Assert.assertEquals("成功执行的查询必须显式标记 loadSucceed=true",
                Boolean.TRUE, results.get(0).getLoadSucceed());
        Assert.assertEquals("超过上限的结果必须截断",
                Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS,
                results.get(0).getDataList().size());
    }

    @Test
    public void unsupportedComparisonOperatorDoesNotAbortQuery() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);

        Nl2SqlResult result = result("SELECT * FROM sales_model WHERE NOT (id = 1)");

        List<DataQueryResult> results = service.queryData(request("table", "sales_data"), result);

        Assert.assertEquals(1, results.size());
        Assert.assertEquals("NOT", results.get(0).getFilters().get(0).getOptName());
        Assert.assertEquals("SELECT * FROM sales_data WHERE NOT (id = 1)", port.sql);
    }

    @Test
    public void configuredRowLimitIsClampedToHardCap() {
        Nl2SqlQueryService service =
                new Nl2SqlQueryService(new DataQuerySettings(), new RecordingExecutionPort(), null, null);
        ReflectionTestUtils.setField(service, "configuredMaxResultRows", 200_000);

        Assert.assertEquals(Nl2SqlQueryService.HARD_MAX_RESULT_ROWS, service.maxResultRows());
    }

    @Test
    public void compliantPortTruncationIsStillDetectedByExtraRow() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        port.capToLimit = true;
        port.rows = rows(Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS + 1);
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);

        List<DataQueryResult> results = service.queryData(request("table", "sales_data"), result());

        Assert.assertEquals(Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS + 1, port.limit);
        Assert.assertTrue(results.get(0).isTruncated());
        Assert.assertEquals(Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS,
                results.get(0).getDataList().size());
    }

    @Test
    public void exactRowLimitIsNotMarkedTruncated() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        port.capToLimit = true;
        port.rows = rows(Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS);
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);

        List<DataQueryResult> results = service.queryData(request("table", "sales_data"), result());

        Assert.assertFalse(results.get(0).isTruncated());
        Assert.assertEquals(Nl2SqlQueryService.DEFAULT_MAX_RESULT_ROWS,
                results.get(0).getDataList().size());
    }

    @Test
    public void executionFailureIsNotReportedAsEmptyResult() {
        RecordingExecutionPort port = new RecordingExecutionPort();
        port.errorMessage = "connection reset";
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);

        IllegalStateException exception = Assert.assertThrows(IllegalStateException.class,
                () -> service.queryData(request("table", "sales_data"), result()));

        Assert.assertTrue(exception.getMessage().contains("connection reset"));
    }

    @Test
    public void progressReportsExecuteSqlWithFinalStatement() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        Nl2SqlQueryService service = new Nl2SqlQueryService(
                new DataQuerySettings(), port, null, null);
        List<DataQueryProgress> events = new ArrayList<>();

        service.queryData(request("table", "sales_data"), result(), events::add);

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataQueryPhase.EXECUTE_SQL, events.get(0).phase());
        Assert.assertEquals("SELECT * FROM sales_data", events.get(0).sql());
    }

    @Test
    public void sseListenerReportsAccumulatedThinkText() {
        List<DataQueryProgress> events = new ArrayList<>();
        Nl2SqlQueryService.Nl2SqlSseListener listener =
                new Nl2SqlQueryService.Nl2SqlSseListener(
                        null, "req-test", "trace-test", events::add);

        listener.onLine("data:{\"status\":\"nl2sql_think\","
                + "\"nl2sql_think\":\"先确认渠道和销售额\"}");

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(DataQueryPhase.GENERATE_SQL, events.get(0).phase());
        Assert.assertEquals("先确认渠道和销售额", events.get(0).think());
    }

    @Test
    public void rewritesEveryModelInJoinAndResolvesQualifiedColumns() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);
        String sql = "SELECT o.customer_id, c.name, SUM(o.pay_amount) AS total "
                + "FROM orders o JOIN customers c ON o.customer_id = c.id "
                + "GROUP BY o.customer_id, c.name";

        List<DataQueryResult> results = service.queryData(joinRequest(), result(sql));

        Assert.assertEquals("SELECT o.customer_id, c.name, SUM(o.pay_amount) AS total "
                        + "FROM t_orders o JOIN t_customers c ON o.customer_id = c.id "
                        + "GROUP BY o.customer_id, c.name",
                port.sql);
        List<org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn> columns =
                results.get(0).getColumnList();
        Assert.assertEquals(3, columns.size());
        Assert.assertEquals("客户ID", columns.get(0).getName());
        Assert.assertEquals("客户名称", columns.get(1).getName());
        Assert.assertEquals("total", columns.get(2).getName());
    }

    @Test
    public void rewritesLongerModelCodeFirst() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);
        String sql = "SELECT a.id FROM sale a JOIN sale_detail b ON a.id = b.sale_id";

        service.queryData(prefixRequest(), result(sql));

        Assert.assertEquals("SELECT a.id FROM t_sale a JOIN t_sale_detail b ON a.id = b.sale_id",
                port.sql);
    }

    @Test
    public void ambiguousBareColumnDoesNotResolveToWrongModel() throws Exception {
        RecordingExecutionPort port = new RecordingExecutionPort();
        Nl2SqlQueryService service = new Nl2SqlQueryService(new DataQuerySettings(), port, null, null);
        String sql = "SELECT id FROM orders JOIN customers ON orders.customer_id = customers.id";

        List<DataQueryResult> results = service.queryData(joinRequest(), result(sql));

        // 两个模型都有 id，裸列名歧义时不猜，只保留原始列名。
        Assert.assertEquals("id", results.get(0).getColumnList().get(0).getName());
    }

    private static Nl2SqlQuery joinRequest() {
        DataQueryModelDescriptor orders = model("orders", "t_orders",
                column("id", "订单ID", "BIGINT"),
                column("customer_id", "客户ID", "VARCHAR"),
                column("pay_amount", "销售额", "DECIMAL"));
        DataQueryModelDescriptor customers = model("customers", "t_customers",
                column("id", "客户ID", "BIGINT"),
                column("name", "客户名称", "VARCHAR"));
        Nl2SqlQuery request = new Nl2SqlQuery();
        request.setRequestId("req-join");
        request.setTraceId("trace-join");
        request.setDbType("mysql");
        request.setSchemaInfo(List.of(orders, customers));
        return request;
    }

    private static Nl2SqlQuery prefixRequest() {
        DataQueryModelDescriptor order = model("sale", "t_sale", column("id", "订单ID", "BIGINT"));
        DataQueryModelDescriptor detail = model("sale_detail", "t_sale_detail",
                column("id", "明细ID", "BIGINT"),
                column("sale_id", "订单ID", "BIGINT"));
        Nl2SqlQuery request = new Nl2SqlQuery();
        request.setRequestId("req-prefix");
        request.setTraceId("trace-prefix");
        request.setDbType("mysql");
        request.setSchemaInfo(List.of(order, detail));
        return request;
    }

    private static DataQueryModelDescriptor model(String code, String content, DataQuerySchema... schemas) {
        DataQueryModelDescriptor model = new DataQueryModelDescriptor();
        model.setModelCode(code);
        model.setType("table");
        model.setContent(content);
        model.setSchemaList(List.of(schemas));
        return model;
    }

    private static DataQuerySchema column(String id, String name, String type) {
        DataQuerySchema schema = new DataQuerySchema();
        schema.setModelCode("unused");
        schema.setColumnId(id);
        schema.setColumnName(name);
        schema.setDataType(type);
        return schema;
    }

    private static Nl2SqlQuery request(String modelType, String modelContent) {
        DataQuerySchema schema = new DataQuerySchema();
        schema.setColumnId("id");
        schema.setColumnName("id");
        schema.setDataType("BIGINT");

        DataQueryModelDescriptor model = new DataQueryModelDescriptor();
        model.setModelCode(MODEL_CODE);
        model.setType(modelType);
        model.setContent(modelContent);
        model.setSchemaList(List.of(schema));

        Nl2SqlQuery request = new Nl2SqlQuery();
        request.setRequestId("req-test");
        request.setTraceId("trace-test");
        request.setDbType("mysql");
        request.setSchemaInfo(List.of(model));
        return request;
    }

    private static Nl2SqlResult result() {
        return result("SELECT * FROM " + MODEL_CODE);
    }

    private static Nl2SqlResult result(String sql) {
        Nl2SqlResult.GeneratedQuery generated = new Nl2SqlResult.GeneratedQuery();
        generated.setQuery("销售额");
        generated.setNl2sql(sql);

        Nl2SqlResult result = new Nl2SqlResult();
        result.setCode(200);
        result.setData(List.of(generated));
        return result;
    }

    private static List<Map<String, Object>> rows(int count) {
        List<Map<String, Object>> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", i);
            rows.add(row);
        }
        return rows;
    }

    private static final class RecordingExecutionPort implements DataQueryExecutionPort {
        private String sql;
        private int limit;
        private List<Map<String, Object>> rows = List.of();
        private boolean capToLimit;
        private String errorMessage;

        @Override
        public SqlExecutionResult query(String sql) {
            return query(sql, 0);
        }

        @Override
        public SqlExecutionResult query(String sql, int limit) {
            this.sql = sql;
            this.limit = limit;
            SqlExecutionResult result = new SqlExecutionResult(sql);
            if (errorMessage != null) {
                result.setSuccess(false);
                result.setErrorMessage(errorMessage);
                result.setDataList(List.of());
                return result;
            }
            result.setDataList(capToLimit && limit > 0 && rows.size() > limit
                    ? new ArrayList<>(rows.subList(0, limit))
                    : rows);
            result.setDataSize((long) rows.size());
            return result;
        }

        @Override
        public SqlExecutionResult explain(String sql) {
            return query("explain " + sql, 50);
        }
    }
}
