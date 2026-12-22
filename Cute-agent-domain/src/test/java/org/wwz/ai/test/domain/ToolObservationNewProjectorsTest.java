package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 新增投影器：只保留模型需要的业务字段，丢弃信封与传输元数据。
 */
public class ToolObservationNewProjectorsTest {

    @Test
    public void agentListKeepsIdentityAndStatusOnly() {
        Map<String, Object> agent = new LinkedHashMap<>();
        agent.put("agentId", "agent-1");
        agent.put("description", "分析日志");
        agent.put("agentType", "explore");
        agent.put("status", "running");
        agent.put("childSessionId", "child-1");
        agent.put("startedAtMs", 1000L);
        agent.put("canMessage", true);
        agent.put("canResume", false);

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("callerAgentId", "root");
        fields.put("count", 1);
        fields.put("truncated", false);
        fields.put("agents", List.of(agent));
        fields.put("message", "唤醒用 SendMessage");

        String output = format(ToolResultPayload.okData("agent_list", fields));

        Assert.assertTrue(output.contains("agent-1"));
        Assert.assertTrue(output.contains("[running]"));
        Assert.assertTrue(output.contains("分析日志"));
        Assert.assertFalse(output.contains("callerAgentId"));
        Assert.assertFalse(output.contains("child-1"));
        Assert.assertFalse(output.contains("1000"));
        Assert.assertFalse(output.contains("\"ok\""));
    }

    @Test
    public void agentListEmptyIsReadable() {
        Assert.assertEquals("(no child agents)",
                format(ToolResultPayload.okData("agent_list", Map.of("count", 0, "agents", List.of()))));
    }

    @Test
    public void dataSourcesKeepPagingAndDropEmptyColumns() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dataSourceCode", "default");
        row.put("modelCode", "sales_order");
        row.put("modelName", "销售订单");
        row.put("description", "订单明细");
        row.put("type", "table");
        row.put("columnCount", 12);
        row.put("columns", List.of());

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("total", 25);
        fields.put("page", 2);
        fields.put("pageSize", 10);
        fields.put("hasMore", true);
        fields.put("dataSources", List.of(row));

        String output = format(ToolResultPayload.okData("list_data_sources", fields));

        Assert.assertTrue(output.contains("sales_order"));
        Assert.assertTrue(output.contains("12 columns"));
        Assert.assertTrue(output.contains("page 2"));
        Assert.assertTrue(output.contains("more available"));
        Assert.assertFalse(output.contains("default"));
        Assert.assertFalse(output.contains("\"ok\""));
    }

    @Test
    public void dataSourcesEmptyUsesHint() {
        String output = format(ToolResultPayload.okData("list_data_sources",
                Map.of("total", 0, "dataSources", List.of(),
                        "hint", "结果为空时用 query 换关键词，或直接调 recall_schema")));

        Assert.assertTrue(output.contains("换关键词"));
    }

    @Test
    public void recallSchemaKeepsColumnsAndDropsScore() {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("id", "order_id");
        column.put("name", "订单号");
        column.put("type", "string");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("modelCode", "sales_order");
        model.put("modelName", "销售订单");
        model.put("score", 12.34);
        model.put("columns", List.of(column));

        String output = format(ToolResultPayload.okData("recall_schema",
                Map.of("models", List.of(model), "truncated", false)));

        Assert.assertTrue(output.contains("sales_order"));
        Assert.assertTrue(output.contains("order_id(string)"));
        Assert.assertFalse(output.contains("12.34"));
    }

    @Test
    public void modelSchemaKeepsMetricsJoinsAndValuesButDropsEmptyBlocks() {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("id", "amount");
        column.put("name", "金额");
        column.put("type", "decimal");
        column.put("metric", true);
        column.put("formula", "SUM(amount)");

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("modelCode", "sales_order");
        model.put("modelName", "销售订单");
        model.put("columns", List.of(column));
        model.put("metrics", List.of());
        model.put("joinHints", List.of("sales_order.customer_id = customer.id -- 客户"));
        model.put("relations", List.of());
        model.put("columnValues", List.of(
                Map.of("column", "status", "values", List.of("paid", "refunded"))));

        String output = format(ToolResultPayload.okData("get_model_schema",
                Map.of("models", List.of(model))));

        Assert.assertTrue(output.contains("amount (decimal) metric"));
        Assert.assertTrue(output.contains("SUM(amount)"));
        Assert.assertTrue(output.contains("customer.id"));
        Assert.assertTrue(output.contains("paid"));
        Assert.assertFalse(output.contains("metrics:"));
    }

    @Test
    public void toolCallErrorDropsRepeatedParameterSchema() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("error", "ToolCall to 'x' is missing required argument(s): sql");
        fields.put("parameters", Map.of("type", "object", "properties", Map.of("sql", Map.of())));
        fields.put("hint", "Retry ToolCall with 'arguments' matching the schema.");

        String output = ToolObservationFormatter.format("tool_call", fields, true);

        Assert.assertTrue(output.contains("missing required argument"));
        Assert.assertTrue(output.contains("suggestion"));
        Assert.assertFalse(output.contains("\"properties\""));
    }

    @Test
    public void uiComponentsStructuredPayloadKeepsOnlyCatalogText() {
        String output = format(ToolResultPayload.okData("get_ui_components",
                Map.of("index", "### Charts\nBarChart(series, x, y)", "props", Map.of("series", "any"))));

        Assert.assertTrue(output.contains("BarChart"));
        Assert.assertFalse(output.contains("props"));
    }

    @Test
    public void allNewToolsAreRegistered() {
        for (String name : List.of("agent_list", "list_data_sources", "recall_schema",
                "get_model_schema", "tool_call", "get_ui_components")) {
            Assert.assertTrue(name, ToolObservationFormatter.supports(name));
        }
        Assert.assertTrue(ToolObservationFormatter.projectedToolNames().containsAll(List.of(
                "agent_list", "list_data_sources", "recall_schema", "get_model_schema", "tool_call")));
    }

    private static String format(ToolResultPayload payload) {
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        return ToolObservationFormatter.format(String.valueOf(data.get("tool")), data);
    }
}
