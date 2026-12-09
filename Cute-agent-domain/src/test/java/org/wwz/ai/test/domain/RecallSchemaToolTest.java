package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.data.DataQueryToolNames;
import org.wwz.ai.domain.agent.runtime.tool.data.RecallSchemaTool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** recall_schema：召回结果投影、条数上限与空召回提示。 */
public class RecallSchemaToolTest {

    private DataAgentQueryService queryService;
    private RecallSchemaTool tool;

    @Before
    public void setUp() {
        queryService = mock(DataAgentQueryService.class);
        tool = new RecallSchemaTool();
    }

    @Test
    public void returnsModelsWithScoresAndColumns() {
        when(queryService.recallModels("上月销售额")).thenReturn(List.of(
                model("sales_detail", "销售明细",
                        column("pay_amount", "销售额", "decimal", 0.5f),
                        column("region", "区域", "varchar", 0.3f))));

        Map<String, Object> data = execute(Map.of("question", "上月销售额"));

        List<Map<String, Object>> models = models(data);
        Assert.assertEquals(1, models.size());
        Assert.assertEquals("sales_detail", models.get(0).get("modelCode"));
        Assert.assertEquals("销售明细", models.get(0).get("modelName"));
        Assert.assertEquals(0.8D, ((Number) models.get(0).get("score")).doubleValue(), 0.001D);
        List<?> columns = (List<?>) models.get(0).get("columns");
        Assert.assertEquals(2, columns.size());
        Assert.assertEquals("pay_amount", ((Map<?, ?>) columns.get(0)).get("id"));
        Assert.assertEquals("decimal", ((Map<?, ?>) columns.get(0)).get("type"));
        Assert.assertEquals(false, data.get("truncated"));
    }

    @Test
    public void capsModelsByLimit() {
        when(queryService.recallModels("订单")).thenReturn(List.of(
                model("m1", "模型一", column("c1", "列一", "varchar", 1)),
                model("m2", "模型二", column("c2", "列二", "varchar", 1)),
                model("m3", "模型三", column("c3", "列三", "varchar", 1))));

        Map<String, Object> data = execute(Map.of("question", "订单", "limit", 2));

        Assert.assertEquals(2, models(data).size());
        Assert.assertEquals(true, data.get("truncated"));
    }

    @Test
    public void defaultLimitIsEight() {
        List<DataQueryModelDescriptor> many = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            many.add(model("m" + i, "模型" + i, column("c" + i, "列" + i, "varchar", 1)));
        }
        when(queryService.recallModels("全部")).thenReturn(many);

        Map<String, Object> data = execute(Map.of("question", "全部"));

        Assert.assertEquals(8, models(data).size());
        Assert.assertEquals(true, data.get("truncated"));
    }

    @Test
    public void emptyRecallReturnsHintInsteadOfFullSchema() {
        when(queryService.recallModels("客户复购")).thenReturn(List.of());

        Map<String, Object> data = execute(Map.of("question", "客户复购"));

        Assert.assertTrue(models(data).isEmpty());
        Assert.assertTrue(String.valueOf(data.get("hint")).contains("list_data_sources"));
    }

    @Test
    public void blankQuestionFailsWithoutCallingService() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("question", "  "), context(queryService));

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("question 不能为空"));
        verify(queryService, never()).recallModels(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    public void failsWhenQueryServiceIsNotWired() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("question", "订单"), context(null));

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("未装配问数服务"));
    }

    @Test
    public void usesSharedToolNameConstant() {
        Assert.assertEquals(DataQueryToolNames.RECALL_SCHEMA, tool.getName());
        Assert.assertTrue(DataQueryToolNames.ALL.contains(tool.getName()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Map<String, Object> input) {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(input, context(queryService));
        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        return (Map<String, Object>) payload.getLlmData();
    }

    private AgentContext context(DataAgentQueryService service) {
        return AgentContext.builder()
                .requestId("req-recall-schema")
                .sessionId("session-recall-schema")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .dataAgentQueryService(service)
                        .build())
                .build();
    }

    private DataQueryModelDescriptor model(String code, String name, DataQuerySchema... columns) {
        DataQueryModelDescriptor model = new DataQueryModelDescriptor();
        model.setModelCode(code);
        model.setModelName(name);
        model.setSchemaList(new ArrayList<>(List.of(columns)));
        return model;
    }

    private DataQuerySchema column(String id, String name, String type, float score) {
        DataQuerySchema schema = new DataQuerySchema();
        schema.setColumnId(id);
        schema.setColumnName(name);
        schema.setDataType(type);
        schema.setScore(score);
        return schema;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> models(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("models");
    }
}
