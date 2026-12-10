package org.wwz.ai.application.agent.dataquery;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 指标管理：编码/模型/聚合校验与更新语义。 */
public class ChatMetricAdminApplicationServiceTest {

    private IChatMetricRepository metricRepository;
    private IChatModelMetadataRepository metadataRepository;
    private ChatMetricAdminApplicationService service;

    @Before
    public void setUp() {
        metricRepository = mock(IChatMetricRepository.class);
        metadataRepository = mock(IChatModelMetadataRepository.class);
        when(metadataRepository.listDistinctModels(anyCollection()))
                .thenReturn(List.of(model("orders")));
        service = new ChatMetricAdminApplicationService(metricRepository, metadataRepository);
    }

    @Test
    public void createNormalizesAndDefaultsStatus() {
        when(metricRepository.findByCode("sales_amount")).thenReturn(Optional.empty());
        when(metricRepository.insert(any())).thenReturn(true);

        boolean created = service.create(metric(null, " sales_amount ", " SUM "));

        Assert.assertTrue(created);
        ArgumentCaptor<ChatMetric> captor = ArgumentCaptor.forClass(ChatMetric.class);
        verify(metricRepository).insert(captor.capture());
        Assert.assertEquals("sales_amount", captor.getValue().getMetricCode());
        Assert.assertEquals("sum", captor.getValue().getAggregation());
        Assert.assertEquals(Integer.valueOf(1), captor.getValue().getStatus());
        Assert.assertEquals("pay_amount - refund_amount", captor.getValue().getFormula());
    }

    @Test
    public void createRejectsDuplicateCode() {
        when(metricRepository.findByCode("sales_amount")).thenReturn(Optional.of(metric(1L, "sales_amount", "sum")));

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.create(metric(null, "sales_amount", "sum")));

        Assert.assertTrue(error.getMessage().contains("已存在"));
        verify(metricRepository, never()).insert(any());
    }

    @Test
    public void createRejectsUnknownModel() {
        when(metricRepository.findByCode("sales_amount")).thenReturn(Optional.empty());
        when(metadataRepository.listDistinctModels(anyCollection())).thenReturn(List.of());

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.create(metric(null, "sales_amount", "sum")));

        Assert.assertTrue(error.getMessage().contains("未登记的模型"));
    }

    @Test
    public void createRejectsInvalidCodeOrAggregation() {
        when(metricRepository.findByCode(any())).thenReturn(Optional.empty());

        Assert.assertThrows(IllegalArgumentException.class,
                () -> service.create(metric(null, "1bad-code", "sum")));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> service.create(metric(null, "sales_amount", "median")));
    }

    @Test
    public void updateKeepsExistingStatusWhenOmitted() {
        ChatMetric existing = metric(7L, "sales_amount", "sum");
        existing.setStatus(0);
        when(metricRepository.findById(7L)).thenReturn(Optional.of(existing));
        when(metricRepository.update(any())).thenReturn(true);

        ChatMetric update = metric(7L, "sales_amount", "sum");
        update.setStatus(null);

        Assert.assertTrue(service.update(update));
        ArgumentCaptor<ChatMetric> captor = ArgumentCaptor.forClass(ChatMetric.class);
        verify(metricRepository).update(captor.capture());
        Assert.assertEquals(Integer.valueOf(0), captor.getValue().getStatus());
    }

    @Test
    public void updateRejectsMissingIdOrUnknownRow() {
        Assert.assertThrows(IllegalArgumentException.class,
                () -> service.update(metric(null, "sales_amount", "sum")));

        when(metricRepository.findById(9L)).thenReturn(Optional.empty());
        Assert.assertThrows(IllegalArgumentException.class,
                () -> service.update(metric(9L, "sales_amount", "sum")));
    }

    @Test
    public void deleteRejectsMissingRow() {
        when(metricRepository.findById(3L)).thenReturn(Optional.empty());

        IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                () -> service.delete(3L));

        Assert.assertTrue(error.getMessage().contains("不存在"));
    }

    private ChatMetric metric(Long id, String code, String aggregation) {
        ChatMetric metric = new ChatMetric();
        metric.setId(id);
        metric.setMetricCode(code);
        metric.setDisplayName("销售额");
        metric.setModelCode("orders");
        metric.setFormula("pay_amount - refund_amount");
        metric.setAggregation(aggregation);
        return metric;
    }

    private ChatModelInfo model(String code) {
        ChatModelInfo model = new ChatModelInfo();
        model.setCode(code);
        model.setName(code);
        model.setType("table");
        model.setContent("t_" + code);
        return model;
    }
}
