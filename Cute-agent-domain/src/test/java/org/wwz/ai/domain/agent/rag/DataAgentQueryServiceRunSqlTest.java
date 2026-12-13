package org.wwz.ai.domain.agent.rag;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRecoveryService;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.domain.agent.rag.service.ChatModelInfoService;
import org.wwz.ai.domain.agent.rag.service.ChatModelSchemaService;
import org.wwz.ai.domain.agent.rag.service.SchemaRecallService;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** run_sql：模型白名单、JOIN 白名单与执行内核委托。 */
public class DataAgentQueryServiceRunSqlTest {

    private ChatModelInfoService chatModelInfoService;
    private ChatModelSchemaService chatModelSchemaService;
    private Nl2SqlQueryService nl2SqlQueryService;
    private IChatModelRelationRepository relationRepository;
    private DataQueryExecutionPort dataQueryExecutionPort;
    private DataAgentQueryServiceImpl service;

    @Before
    public void setUp() {
        DataQuerySettings settings = new DataQuerySettings();
        settings.getDbConfig().setType("mysql");
        chatModelInfoService = mock(ChatModelInfoService.class);
        chatModelSchemaService = mock(ChatModelSchemaService.class);
        nl2SqlQueryService = mock(Nl2SqlQueryService.class);
        relationRepository = mock(IChatModelRelationRepository.class);
        dataQueryExecutionPort = mock(DataQueryExecutionPort.class);
        when(chatModelInfoService.listDistinctModels()).thenReturn(List.of(
                modelInfo("orders"), modelInfo("customers")));
        when(chatModelSchemaService.querySchemas(any())).thenReturn(List.of());
        when(nl2SqlQueryService.getTableName(any())).thenAnswer(invocation -> {
            Object argument = invocation.getArgument(0);
            return "t_" + ((org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor) argument)
                    .getModelCode();
        });

        service = new DataAgentQueryServiceImpl(
                settings,
                new DataAgentCapabilityRegistry(),
                mock(DataAgentCapabilityRecoveryService.class),
                mock(TableRagService.class),
                chatModelInfoService,
                chatModelSchemaService,
                nl2SqlQueryService,
                dataQueryExecutionPort,
                mock(SchemaRecallService.class),
                relationRepository);
    }

    @Test
    public void rejectsUnregisteredModel() {
        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.runSql("SELECT * FROM nope", null));

        Assert.assertTrue(error.getMessage().contains("未登记的模型"));
    }

    @Test
    public void rejectsNonSelect() {
        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.runSql("DELETE FROM orders", null));

        Assert.assertTrue(error.getMessage().contains("只允许只读 SELECT"));
    }

    @Test
    public void rejectsUndeclaredJoin() {
        when(relationRepository.listEnabledByModels(any())).thenReturn(List.of());

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.runSql(joinSql(), null));

        Assert.assertTrue(error.getMessage().contains("JOIN 未在 chat_model_relation 中登记"));
    }

    @Test
    public void delegatesDeclaredJoinToExecutionKernel() throws Exception {
        when(relationRepository.listEnabledByModels(any())).thenReturn(List.of(relation()));
        when(nl2SqlQueryService.queryData(any(), any(), isNull())).thenReturn(List.of());

        service.runSql(joinSql(), 100);

        ArgumentCaptor<Nl2SqlQuery> request = ArgumentCaptor.forClass(Nl2SqlQuery.class);
        ArgumentCaptor<Nl2SqlResult> result = ArgumentCaptor.forClass(Nl2SqlResult.class);
        verify(nl2SqlQueryService).queryData(request.capture(), result.capture(), isNull());
        Assert.assertEquals(100, request.getValue().getMaxResultRows().intValue());
        Assert.assertEquals(2, request.getValue().getSchemaInfo().size());
        Assert.assertEquals(joinSql(), result.getValue().getData().get(0).getNl2sql());
    }

    @Test
    public void dryRunDoesNotExecute() throws Exception {
        when(relationRepository.listEnabledByModels(any())).thenReturn(List.of(relation()));

        service.validateSql(joinSql());

        verify(nl2SqlQueryService, never()).queryData(any(), any(), isNull());
    }

    @Test
    public void explainSqlValidatesBeforeTouchingDatabase() {
        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.explainSql("DELETE FROM orders"));

        Assert.assertTrue(error.getMessage().contains("只允许只读 SELECT"));
        verify(dataQueryExecutionPort, never()).explain(any());
    }

    @Test
    public void explainSqlSurfacesDatabaseError() {
        when(dataQueryExecutionPort.explain(any()))
                .thenThrow(new IllegalStateException("Data query execution failed",
                        new java.sql.SQLException("Unknown column 'nope'")));

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.explainSql("SELECT nope FROM orders"));

        Assert.assertTrue(error.getMessage().contains("Unknown column 'nope'"));
    }

    @Test
    public void explainSqlRewritesModelCodeBeforeExplain() {
        service.explainSql("SELECT * FROM orders");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataQueryExecutionPort).explain(sql.capture());
        Assert.assertEquals("SELECT * FROM t_orders", sql.getValue());
    }

    @Test
    public void sampleColumnValuesBuildsBoundedQuery() {
        DataQuerySchema status = new DataQuerySchema();
        status.setModelCode("orders");
        status.setColumnId("status");
        when(chatModelSchemaService.querySchemas(any())).thenReturn(List.of(status));
        when(dataQueryExecutionPort.query(any())).thenReturn(
                SqlExecutionResult.builder()
                        .success(true)
                        .dataList(List.of(Map.of("c_value", "PAID", "c_count", 5L)))
                        .build());

        List<Map<String, Object>> values = service.sampleColumnValues("orders", "status", 50);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataQueryExecutionPort).query(sql.capture());
        Assert.assertTrue(sql.getValue().contains("from t_orders"));
        Assert.assertTrue(sql.getValue().contains("group by status"));
        Assert.assertTrue(sql.getValue().contains("order by c_count desc"));
        Assert.assertTrue(sql.getValue(), sql.getValue().contains("limit 21"));
        Assert.assertEquals("PAID", values.get(0).get("value"));
        Assert.assertEquals(5L, values.get(0).get("count"));
    }

    private String joinSql() {
        return "SELECT o.customer_id, c.name FROM orders o "
                + "JOIN customers c ON o.customer_id = c.id";
    }

    private ChatModelInfo modelInfo(String code) {
        ChatModelInfo model = new ChatModelInfo();
        model.setCode(code);
        model.setName(code);
        model.setType("table");
        model.setContent("t_" + code);
        return model;
    }

    private ChatModelRelation relation() {
        ChatModelRelation relation = new ChatModelRelation();
        relation.setFromModel("orders");
        relation.setFromColumn("customer_id");
        relation.setToModel("customers");
        relation.setToColumn("id");
        relation.setJoinType("many_to_one");
        return relation;
    }
}
