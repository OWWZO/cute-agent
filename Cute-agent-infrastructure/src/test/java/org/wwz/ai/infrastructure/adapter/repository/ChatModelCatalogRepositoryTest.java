package org.wwz.ai.infrastructure.adapter.repository;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelCatalogEntry;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.infrastructure.adapter.repository.dataquery.ChatModelMetadataRepository;
import org.wwz.ai.infrastructure.adapter.repository.dataquery.ChatModelRelationRepository;
import org.wwz.ai.infrastructure.dao.cute.chatmodel.ChatModelInfoMapper;
import org.wwz.ai.infrastructure.dao.cute.chatmodel.ChatModelRelationMapper;
import org.wwz.ai.infrastructure.dao.cute.chatmodel.ChatModelSchemaMapper;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelCatalogPO;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelInfoPO;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatModelRelationPO;

import java.util.List;
import java.util.Set;

import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 目录与关系仓储：参数下推、空值与映射。 */
public class ChatModelCatalogRepositoryTest {

    private ChatModelInfoMapper infoMapper;
    private ChatModelMetadataRepository metadataRepository;
    private ChatModelRelationMapper relationMapper;
    private ChatModelRelationRepository relationRepository;

    @Before
    public void setUp() {
        infoMapper = mock(ChatModelInfoMapper.class);
        metadataRepository = new ChatModelMetadataRepository(infoMapper, mock(ChatModelSchemaMapper.class));
        relationMapper = mock(ChatModelRelationMapper.class);
        relationRepository = new ChatModelRelationRepository(relationMapper);
    }

    @Test
    public void mapsCatalogRowsAndTrimsQuery() {
        when(infoMapper.selectCatalogPage("客户", 20, 20)).thenReturn(List.of(catalogRow()));

        List<ChatModelCatalogEntry> entries = metadataRepository.listModelCatalog("  客户 ", 20, 20);

        Assert.assertEquals(1, entries.size());
        Assert.assertEquals("customer", entries.get(0).getModelCode());
        Assert.assertEquals("客户", entries.get(0).getModelName());
        Assert.assertEquals("客户主数据", entries.get(0).getDescription());
        Assert.assertEquals(12, entries.get(0).getColumnCount());
    }

    @Test
    public void blankQueryBecomesNullAndEmptyRowsStayEmpty() {
        when(infoMapper.selectCatalogPage(null, 0, 20)).thenReturn(List.of());

        Assert.assertTrue(metadataRepository.listModelCatalog("   ", 0, 20).isEmpty());
        verify(infoMapper).selectCatalogPage(null, 0, 20);
    }

    @Test
    public void countUsesSameTrimmedQuery() {
        when(infoMapper.countCatalog("客户")).thenReturn(3L);

        Assert.assertEquals(3L, metadataRepository.countModels(" 客户 "));
        verify(infoMapper).countCatalog("客户");
    }

    @Test
    public void relationQuerySkipsBlankCodes() {
        Assert.assertTrue(relationRepository.listEnabledByModels(List.of("  ", "")).isEmpty());
        verify(relationMapper, never()).selectEnabledByModels(anyCollection());
    }

    @Test
    public void relationRowsMapToDomain() {
        ChatModelRelationPO po = new ChatModelRelationPO();
        po.setId(1L);
        po.setFromModel("orders");
        po.setFromColumn("customer_id");
        po.setToModel("customers");
        po.setToColumn("id");
        po.setJoinType("many_to_one");
        po.setDescription("下单客户");
        when(relationMapper.selectEnabledByModels(Set.of("orders"))).thenReturn(List.of(po));

        List<ChatModelRelation> relations = relationRepository.listEnabledByModels(List.of("orders"));

        Assert.assertEquals(1, relations.size());
        Assert.assertEquals("orders", relations.get(0).getFromModel());
        Assert.assertEquals("many_to_one", relations.get(0).getJoinType());
        Assert.assertEquals("下单客户", relations.get(0).getDescription());
    }

    @Test
    public void listModelsByCodesKeepsInputOrderAndSkipsBlankCodes() {
        when(infoMapper.selectList(any())).thenReturn(List.of(
                infoRow(3L, "b"), infoRow(2L, "a"), infoRow(1L, "a")));

        List<ChatModelInfo> models = metadataRepository.listDistinctModels(List.of("a", "b", "missing"));

        Assert.assertEquals(2, models.size());
        Assert.assertEquals("a", models.get(0).getCode());
        Assert.assertEquals(2L, models.get(0).getId().longValue());
        Assert.assertEquals("b", models.get(1).getCode());
    }

    @Test
    public void listModelsByBlankCodesSkipsSql() {
        Assert.assertTrue(metadataRepository.listDistinctModels(List.of("  ", "")).isEmpty());
        verify(infoMapper, never()).selectList(any());
    }

    private ChatModelCatalogPO catalogRow() {
        ChatModelCatalogPO po = new ChatModelCatalogPO();
        po.setModelCode("customer");
        po.setModelName("客户");
        po.setDescription("客户主数据");
        po.setType("table");
        po.setColumnCount(12);
        return po;
    }

    private ChatModelInfoPO infoRow(long id, String code) {
        ChatModelInfoPO po = new ChatModelInfoPO();
        po.setId(id);
        po.setCode(code);
        po.setName(code);
        po.setType("table");
        po.setContent(code);
        po.setYn(1);
        return po;
    }
}
