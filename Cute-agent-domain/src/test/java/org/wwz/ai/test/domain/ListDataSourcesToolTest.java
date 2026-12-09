package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelCatalogEntry;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelSchema;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.data.DataQueryToolNames;
import org.wwz.ai.domain.agent.runtime.tool.data.ListDataSourcesTool;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** list_data_sources：目录分页、字段裁剪与降级。 */
public class ListDataSourcesToolTest {

    private IChatModelMetadataRepository repository;
    private ListDataSourcesTool tool;

    @Before
    public void setUp() {
        repository = mock(IChatModelMetadataRepository.class);
        tool = new ListDataSourcesTool();
    }

    @Test
    public void returnsCatalogPageWithoutColumnsByDefault() {
        when(repository.countModels("客户")).thenReturn(60L);
        when(repository.listModelCatalog("客户", 20, 20)).thenReturn(List.of(entry("customer", 12)));

        Map<String, Object> data = execute(Map.of("query", "客户", "page", 2), true);

        Assert.assertEquals(60L, ((Number) data.get("total")).longValue());
        Assert.assertEquals(2, data.get("page"));
        Assert.assertEquals(20, data.get("pageSize"));
        Assert.assertEquals(true, data.get("hasMore"));
        List<Map<String, Object>> dataSources = dataSources(data);
        Assert.assertEquals("customer", dataSources.get(0).get("modelCode"));
        Assert.assertEquals(12, ((Number) dataSources.get(0).get("columnCount")).intValue());
        Assert.assertEquals("default", dataSources.get(0).get("dataSourceCode"));
        Assert.assertTrue(((List<?>) dataSources.get(0).get("columns")).isEmpty());
        verify(repository, never()).listDistinctSchemas(anyCollection());
    }

    @Test
    public void includesColumnsWhenRequested() {
        when(repository.countModels("")).thenReturn(1L);
        when(repository.listModelCatalog("", 0, 20)).thenReturn(List.of(entry("customer", 1)));
        ChatModelSchema schema = new ChatModelSchema();
        schema.setModelCode("customer");
        schema.setColumnId("id");
        schema.setColumnName("客户ID");
        schema.setDataType("varchar");
        when(repository.listDistinctSchemas(List.of("customer"))).thenReturn(List.of(schema));

        Map<String, Object> data = execute(Map.of("includeColumns", true), true);

        List<?> columns = (List<?>) dataSources(data).get(0).get("columns");
        Assert.assertEquals(1, columns.size());
        Assert.assertEquals("id", ((Map<?, ?>) columns.get(0)).get("id"));
    }

    @Test
    public void clampsPageAndPageSizeToServerBounds() {
        when(repository.countModels("")).thenReturn(0L);
        when(repository.listModelCatalog("", 0, 50)).thenReturn(List.of());

        Map<String, Object> data = execute(Map.of("page", 0, "pageSize", 500), true);

        Assert.assertEquals(1, data.get("page"));
        Assert.assertEquals(50, data.get("pageSize"));
        Assert.assertEquals(false, data.get("hasMore"));
        Assert.assertEquals("结果为空时用 query 换关键词，或直接调 recall_schema", data.get("hint"));
    }

    @Test
    public void failsWhenRepositoryIsNotWired() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(), context(null));

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("未装配问数模型元数据"));
    }

    @Test
    public void failsWhenContextIsMissing() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(), null);

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("缺少 AgentContext"));
    }

    @Test
    public void usesSharedToolNameConstant() {
        Assert.assertEquals(DataQueryToolNames.LIST_DATA_SOURCES, tool.getName());
        Assert.assertTrue(DataQueryToolNames.ALL.contains(tool.getName()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Map<String, Object> input, boolean withRepository) {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                input, context(withRepository ? repository : null));
        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        return (Map<String, Object>) payload.getLlmData();
    }

    private AgentContext context(IChatModelMetadataRepository repo) {
        return AgentContext.builder()
                .requestId("req-list-data-sources")
                .sessionId("session-list-data-sources")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .chatModelMetadataRepository(repo)
                        .build())
                .build();
    }

    private ChatModelCatalogEntry entry(String code, int columnCount) {
        ChatModelCatalogEntry entry = new ChatModelCatalogEntry();
        entry.setModelCode(code);
        entry.setModelName("客户");
        entry.setDescription("客户主数据");
        entry.setType("table");
        entry.setColumnCount(columnCount);
        return entry;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> dataSources(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("dataSources");
    }
}
