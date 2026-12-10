package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelSchema;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.data.DataQueryToolNames;
import org.wwz.ai.domain.agent.runtime.tool.data.GetModelSchemaTool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** get_model_schema：字段裁剪、joinHints 双向生成与缺失模型提示。 */
public class GetModelSchemaToolTest {

    private IChatModelMetadataRepository metadataRepository;
    private IChatModelRelationRepository relationRepository;
    private IChatMetricRepository metricRepository;
    private DataAgentQueryService queryService;
    private GetModelSchemaTool tool;

    @Before
    public void setUp() {
        metadataRepository = mock(IChatModelMetadataRepository.class);
        relationRepository = mock(IChatModelRelationRepository.class);
        metricRepository = mock(IChatMetricRepository.class);
        queryService = mock(DataAgentQueryService.class);
        tool = new GetModelSchemaTool();
    }

    @Test
    public void briefReturnsColumnCompactFieldsOnly() {
        mockModels(model("orders", "订单"));
        ChatModelSchema amount = schema("orders", "pay_amount", "销售额", "decimal");
        amount.setMetricFormula("pay_amount - refund_amount");
        amount.setAggregation("sum");
        amount.setDefaultFilter("status <> 'cancelled'");
        amount.setColumnComment("实付金额");
        amount.setSynonyms("金额,营收");
        when(metadataRepository.listDistinctSchemas(List.of("orders")))
                .thenReturn(List.of(amount));
        when(relationRepository.listEnabledByModels(anyCollection())).thenReturn(List.of());

        Map<String, Object> data = execute(Map.of("modelCodes", List.of("orders")));

        Map<String, Object> model = models(data).get(0);
        Map<?, ?> column = (Map<?, ?>) columns(model).get(0);
        Assert.assertEquals("pay_amount", column.get("id"));
        Assert.assertEquals(true, column.get("metric"));
        Assert.assertEquals("pay_amount - refund_amount", column.get("formula"));
        Assert.assertEquals("sum", column.get("aggregation"));
        Assert.assertNull(column.get("comment"));
        Assert.assertNull(column.get("synonyms"));
        Assert.assertEquals(List.of("status <> 'cancelled'"), model.get("defaultFilters"));
    }

    @Test
    public void fullAddsCommentSynonymsAndEnumValues() {
        mockModels(model("orders", "订单"));
        ChatModelSchema status = schema("orders", "status", "状态", "varchar");
        status.setColumnComment("订单状态");
        status.setSynonyms("单据状态");
        status.setFewShot("paid,cancelled");
        when(metadataRepository.listDistinctSchemas(List.of("orders")))
                .thenReturn(List.of(status));
        when(relationRepository.listEnabledByModels(anyCollection())).thenReturn(List.of());

        Map<String, Object> data = execute(Map.of(
                "modelCodes", List.of("orders"), "detail", "full"));

        Map<?, ?> column = (Map<?, ?>) columns(models(data).get(0)).get(0);
        Assert.assertEquals("订单状态", column.get("comment"));
        Assert.assertEquals("单据状态", column.get("synonyms"));
        Assert.assertEquals("paid,cancelled", column.get("fewShot"));
    }

    @Test
    public void joinHintsAppearOnBothSidesWithChineseType() {
        mockModels(model("orders", "订单"), model("customers", "客户"));
        when(metadataRepository.listDistinctSchemas(anyCollection())).thenReturn(List.of());
        when(relationRepository.listEnabledByModels(anyCollection()))
                .thenReturn(List.of(relation("orders", "customer_id", "customers", "id")));

        Map<String, Object> data = execute(Map.of(
                "modelCodes", List.of("orders", "customers")));

        List<Map<String, Object>> models = models(data);
        Assert.assertEquals(1, joinHints(models.get(0)).size());
        Assert.assertEquals("orders.customer_id = customers.id  -- 下单客户，多对一",
                joinHints(models.get(0)).get(0));
        Assert.assertEquals(1, joinHints(models.get(1)).size());
        Assert.assertEquals("orders", relation(models.get(1)).get("to"));
    }

    @Test
    public void duplicateRelationsAreDeduplicatedPerModel() {
        mockModels(model("orders", "订单"), model("customers", "客户"));
        when(metadataRepository.listDistinctSchemas(anyCollection())).thenReturn(List.of());
        ChatModelRelation relation = relation("orders", "customer_id", "customers", "id");
        when(relationRepository.listEnabledByModels(anyCollection()))
                .thenReturn(List.of(relation, relation));

        Map<String, Object> data = execute(Map.of(
                "modelCodes", List.of("orders", "customers")));

        Assert.assertEquals(1, joinHints(models(data).get(0)).size());
    }

    @Test
    public void includeRelationsFalseSkipsRelationQuery() {
        mockModels(model("orders", "订单"));
        when(metadataRepository.listDistinctSchemas(List.of("orders"))).thenReturn(List.of());

        Map<String, Object> data = execute(Map.of(
                "modelCodes", List.of("orders"), "includeRelations", false));

        Map<String, Object> model = models(data).get(0);
        Assert.assertNull(model.get("joinHints"));
        Assert.assertNull(model.get("relations"));
        verify(relationRepository, never()).listEnabledByModels(anyCollection());
    }

    @Test
    public void missingModelsAreReported() {
        mockModels(model("orders", "订单"));
        when(metadataRepository.listDistinctSchemas(anyCollection())).thenReturn(List.of());
        when(relationRepository.listEnabledByModels(anyCollection())).thenReturn(List.of());

        Map<String, Object> data = execute(Map.of(
                "modelCodes", List.of("orders", "nope")));

        Assert.assertEquals(List.of("nope"), data.get("missing"));
    }

    @Test
    public void moreThanEightModelsFails() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("modelCodes", List.of("1", "2", "3", "4", "5", "6", "7", "8", "9")),
                context());

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("最多查 8 个模型"));
    }

    @Test
    public void failsWhenMetadataRepositoryIsNotWired() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("modelCodes", List.of("orders")),
                AgentContext.builder()
                        .requestId("req")
                        .sessionId("session")
                        .runtimeDependencies(CuteRuntimeDependencies.builder().build())
                        .build());

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("未装配问数模型元数据"));
    }

    @Test
    public void usesSharedToolNameConstant() {
        Assert.assertEquals(DataQueryToolNames.GET_MODEL_SCHEMA, tool.getName());
        Assert.assertTrue(DataQueryToolNames.ALL.contains(tool.getName()));
    }

    @Test
    public void returnsMetricDictionaryPerModel() {
        mockModels(model("orders", "订单"));
        when(metadataRepository.listDistinctSchemas(anyCollection())).thenReturn(List.of());
        when(relationRepository.listEnabledByModels(anyCollection())).thenReturn(List.of());
        ChatMetric metric = new ChatMetric();
        metric.setMetricCode("sales_amount");
        metric.setDisplayName("销售额");
        metric.setModelCode("orders");
        metric.setFormula("pay_amount - refund_amount");
        metric.setDefaultFilter("status <> 'cancelled'");
        when(metricRepository.listEnabledByModels(anyCollection())).thenReturn(List.of(metric));

        Map<String, Object> data = execute(Map.of("modelCodes", List.of("orders")));

        Map<?, ?> metricView = (Map<?, ?>) ((List<?>) models(data).get(0).get("metrics")).get(0);
        Assert.assertEquals("sales_amount", metricView.get("code"));
        Assert.assertEquals("pay_amount - refund_amount", metricView.get("formula"));
        Assert.assertEquals("status <> 'cancelled'", metricView.get("defaultFilter"));
    }

    @Test
    public void includeValuesSamplesEnumColumnsOnly() {
        mockModels(model("orders", "订单"));
        ChatModelSchema status = schema("orders", "status", "状态", "varchar");
        ChatModelSchema amount = schema("orders", "pay_amount", "销售额", "decimal");
        amount.setMetricFormula("pay_amount - refund_amount");
        ChatModelSchema createdAt = schema("orders", "created_at", "创建时间", "datetime");
        createdAt.setIsTimeField(1);
        when(metadataRepository.listDistinctSchemas(List.of("orders")))
                .thenReturn(List.of(status, amount, createdAt));
        when(relationRepository.listEnabledByModels(anyCollection())).thenReturn(List.of());
        when(queryService.sampleColumnValues("orders", "status", 10))
                .thenReturn(List.of(Map.of("value", "PAID", "count", 5L)));

        Map<String, Object> data = execute(Map.of(
                "modelCodes", List.of("orders"), "detail", "full", "includeValues", true));

        List<?> columnValues = (List<?>) models(data).get(0).get("columnValues");
        Assert.assertEquals(1, columnValues.size());
        Map<?, ?> sampled = (Map<?, ?>) columnValues.get(0);
        Assert.assertEquals("status", sampled.get("column"));
        Assert.assertEquals(1, ((List<?>) sampled.get("values")).size());
        Assert.assertNull(sampled.get("truncated"));
        verify(queryService, never()).sampleColumnValues("orders", "pay_amount", 10);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Map<String, Object> input) {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(input, context());
        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        return (Map<String, Object>) payload.getLlmData();
    }

    private AgentContext context() {
        return AgentContext.builder()
                .requestId("req-get-model-schema")
                .sessionId("session-get-model-schema")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .chatModelMetadataRepository(metadataRepository)
                        .chatModelRelationRepository(relationRepository)
                        .chatMetricRepository(metricRepository)
                        .dataAgentQueryService(queryService)
                        .build())
                .build();
    }

    private void mockModels(ChatModelInfo... models) {
        when(metadataRepository.listDistinctModels(anyCollection()))
                .thenReturn(new ArrayList<>(List.of(models)));
    }

    private ChatModelInfo model(String code, String name) {
        ChatModelInfo model = new ChatModelInfo();
        model.setCode(code);
        model.setName(name);
        return model;
    }

    private ChatModelSchema schema(String modelCode, String columnId, String name, String type) {
        ChatModelSchema schema = new ChatModelSchema();
        schema.setModelCode(modelCode);
        schema.setColumnId(columnId);
        schema.setColumnName(name);
        schema.setDataType(type);
        return schema;
    }

    private ChatModelRelation relation(String fromModel, String fromColumn,
                                       String toModel, String toColumn) {
        ChatModelRelation relation = new ChatModelRelation();
        relation.setFromModel(fromModel);
        relation.setFromColumn(fromColumn);
        relation.setToModel(toModel);
        relation.setToColumn(toColumn);
        relation.setJoinType("many_to_one");
        relation.setDescription("下单客户");
        return relation;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> models(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("models");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> columns(Map<String, Object> model) {
        return (List<Map<String, Object>>) model.get("columns");
    }

    @SuppressWarnings("unchecked")
    private List<String> joinHints(Map<String, Object> model) {
        return (List<String>) model.get("joinHints");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> relation(Map<String, Object> model) {
        return ((List<Map<String, Object>>) model.get("relations")).get(0);
    }
}
