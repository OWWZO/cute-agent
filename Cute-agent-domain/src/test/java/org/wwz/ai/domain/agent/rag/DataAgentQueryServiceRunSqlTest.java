package org.wwz.ai.domain.agent.rag;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRecoveryService;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlResult;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.domain.agent.rag.service.ChatModelInfoService;
import org.wwz.ai.domain.agent.rag.service.ChatModelSchemaService;
import org.wwz.ai.domain.agent.rag.service.SchemaRecallService;

import java.util.List;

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
    private DataAgentQueryServiceImpl service;

    @Before
    public void setUp() {
        DataQuerySettings settings = new DataQuerySettings();
        settings.getDbConfig().setType("mysql");
        chatModelInfoService = mock(ChatModelInfoService.class);
        chatModelSchemaService = mock(ChatModelSchemaService.class);
        nl2SqlQueryService = mock(Nl2SqlQueryService.class);
        relationRepository = mock(IChatModelRelationRepository.class);
        when(chatModelInfoService.listDistinctModels()).thenReturn(List.of(
                modelInfo("orders"), modelInfo("customers")));
        when(chatModelSchemaService.querySchemas(any())).thenReturn(List.of());

        service = new DataAgentQueryServiceImpl(
                settings,
                new DataAgentCapabilityRegistry(),
                mock(DataAgentCapabilityRecoveryService.class),
                mock(TableRagService.class),
                chatModelInfoService,
                chatModelSchemaService,
                nl2SqlQueryService,
                mock(DataQueryExecutionPort.class),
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
