package org.wwz.ai.infrastructure.adapter.repository;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.infrastructure.adapter.repository.dataquery.ChatMetricRepository;
import org.wwz.ai.infrastructure.dao.cute.chatmodel.ChatMetricMapper;
import org.wwz.ai.infrastructure.dao.po.cute.chatmodel.ChatMetricPO;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 指标仓储：空集合短路与 PO→领域映射。 */
public class ChatMetricRepositoryTest {

    private ChatMetricMapper mapper;
    private ChatMetricRepository repository;

    @Before
    public void setUp() {
        mapper = mock(ChatMetricMapper.class);
        repository = new ChatMetricRepository(mapper);
    }

    @Test
    public void blankCodesShortCircuit() {
        Assert.assertTrue(repository.listEnabledByModels(List.of("  ", "")).isEmpty());
        Assert.assertTrue(repository.listEnabledByCodes(List.of("  ")).isEmpty());

        verify(mapper, never()).selectEnabledByModels(anyCollection());
        verify(mapper, never()).selectEnabledByCodes(anyCollection());
    }

    @Test
    public void mapsMetricRowsToDomain() {
        when(mapper.selectEnabledByModels(anyCollection())).thenReturn(List.of(row()));

        List<ChatMetric> metrics = repository.listEnabledByModels(List.of("orders"));

        Assert.assertEquals(1, metrics.size());
        ChatMetric metric = metrics.get(0);
        Assert.assertEquals("sales_amount", metric.getMetricCode());
        Assert.assertEquals("销售额", metric.getDisplayName());
        Assert.assertEquals("orders", metric.getModelCode());
        Assert.assertEquals("pay_amount - refund_amount", metric.getFormula());
        Assert.assertEquals("sum", metric.getAggregation());
        Assert.assertEquals("CNY", metric.getUnit());
        Assert.assertEquals("order_date", metric.getTimeColumn());
        Assert.assertEquals("status <> 'cancelled'", metric.getDefaultFilter());
    }

    @Test
    public void emptyRowsReturnEmptyList() {
        when(mapper.selectEnabledByCodes(anyCollection())).thenReturn(List.of());

        Assert.assertTrue(repository.listEnabledByCodes(List.of("nope")).isEmpty());
    }

    private ChatMetricPO row() {
        ChatMetricPO po = new ChatMetricPO();
        po.setId(1L);
        po.setMetricCode("sales_amount");
        po.setDisplayName("销售额");
        po.setModelCode("orders");
        po.setFormula("pay_amount - refund_amount");
        po.setAggregation("sum");
        po.setUnit("CNY");
        po.setTimeColumn("order_date");
        po.setDefaultFilter("status <> 'cancelled'");
        po.setStatus(1);
        return po;
    }
}
