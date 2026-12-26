package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.feedback.HotspotFeedbackForwardService;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.application.hotspot.operations.HotspotAlertService;
import org.wwz.ai.application.hotspot.operations.HotspotOpsDigestService;
import org.wwz.ai.application.hotspot.operations.HotspotSourceHealthReportService;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository.PendingFeedback;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert.Level;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.ArticleWeekSummary;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.SourceChange;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.SourceHealthSummary;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public class HotspotOpsServicesTest {

    private static final Instant NOW = Instant.parse("2026-12-28T01:00:00Z");

    @Test
    public void opsDigestOnlySendsLaterItems() {
        HotspotAlertService alerts = Mockito.mock(HotspotAlertService.class);
        HotspotDeliveryService delivery = Mockito.mock(HotspotDeliveryService.class);
        Mockito.when(alerts.collect(NOW)).thenReturn(List.of(
                new HotspotAlert("now", Level.NOW, "立即处理", "", "", "", "", NOW),
                new HotspotAlert("queue.a", Level.LATER, "后台任务排队", "", "", "", "2 个任务等待", NOW)));
        Mockito.when(delivery.deliver(Mockito.eq("alert"), Mockito.eq("ops-digest"),
                        Mockito.anyString(), Mockito.anyString(), Mockito.any()))
                .thenReturn(List.of(new HotspotDeliveryService.DeliveryResult("log", "sent", false)));
        HotspotOpsDigestService service = new HotspotOpsDigestService(alerts, delivery);

        HotspotOpsDigestService.DigestResult result = service.run(NOW);

        Assert.assertEquals(1, result.items());
        Assert.assertTrue(result.sent());
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(delivery).deliver(Mockito.eq("alert"), Mockito.eq("ops-digest"),
                Mockito.anyString(), Mockito.anyString(), payload.capture());
        String text = String.valueOf(payload.getValue());
        Assert.assertTrue(text.contains("系统日报"));
        Assert.assertTrue(text.contains("1. 后台任务排队"));
        Assert.assertFalse(text.contains("立即处理"));
    }

    @Test
    public void sourceHealthWeeklyFormatsCountsAndChanges() {
        HotspotOperationsRepository repository = Mockito.mock(HotspotOperationsRepository.class);
        HotspotDeliveryService delivery = Mockito.mock(HotspotDeliveryService.class);
        Mockito.when(repository.sourceHealthSummary(Mockito.any()))
                .thenReturn(new SourceHealthSummary(5, 1, 2, 1, List.of()));
        Mockito.when(repository.articleWeekSummary(Mockito.any(), Mockito.any()))
                .thenReturn(new ArticleWeekSummary(12, 10, 3));
        Mockito.when(repository.sourceChangesSince(Mockito.any())).thenReturn(List.of(
                new SourceChange("s-1", "某信源", false, false, List.of(), "admin:1",
                        "长期失败", NOW, "{\"enabled\":true}", "{\"enabled\":false}")));
        Mockito.when(delivery.deliver(Mockito.eq("alert"), Mockito.eq("source-health"),
                        Mockito.anyString(), Mockito.anyString(), Mockito.any()))
                .thenReturn(List.of(new HotspotDeliveryService.DeliveryResult("log", "sent", false)));
        HotspotSourceHealthReportService service =
                new HotspotSourceHealthReportService(repository, delivery);

        HotspotSourceHealthReportService.ReportResult result = service.run(NOW);

        Assert.assertEquals(1, result.failing());
        Assert.assertTrue(result.sent());
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(delivery).deliver(Mockito.eq("alert"), Mockito.eq("source-health"),
                Mockito.anyString(), Mockito.anyString(), payload.capture());
        String text = String.valueOf(payload.getValue());
        Assert.assertTrue(text.contains("本周收录 12 条（上周 10，+20%），其中精选 3 条"));
        Assert.assertTrue(text.contains("在用信源 5 个，本周新增 1 个；抓取失败 1 个，不太稳定 2 个"));
        Assert.assertTrue(text.contains("本周停用、现在仍停着的信源 1 个"));
        Assert.assertTrue(text.contains("后台"));
        Assert.assertTrue(text.contains("长期失败"));
    }

    @Test
    public void feedbackForwardMarksSentOrFailure() {
        HotspotFeedbackRepository repository = Mockito.mock(HotspotFeedbackRepository.class);
        HotspotDeliveryService delivery = Mockito.mock(HotspotDeliveryService.class);
        PendingFeedback feedback = new PendingFeedback(7L, "页面打不开", "a@b.c",
                "https://example.test/hotspot", "/hotspot", "bug", null, null, NOW);
        Mockito.when(repository.findPendingForward(7L)).thenReturn(Optional.of(feedback));
        Mockito.when(delivery.deliver(Mockito.eq("feedback"), Mockito.eq("feedback"),
                        Mockito.eq("7"), Mockito.eq("feedback:7"), Mockito.any()))
                .thenReturn(List.of(new HotspotDeliveryService.DeliveryResult("feishu", "sent", false)));
        HotspotFeedbackForwardService service =
                new HotspotFeedbackForwardService(repository, delivery);

        Assert.assertTrue(service.forward(7L));
        Mockito.verify(repository).markForwarded(Mockito.eq(7L), Mockito.any());

        Mockito.reset(repository, delivery);
        Mockito.when(repository.findPendingForward(7L)).thenReturn(Optional.of(feedback));
        Mockito.when(delivery.deliver(Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                        Mockito.anyString(), Mockito.any()))
                .thenReturn(List.of(new HotspotDeliveryService.DeliveryResult("feishu", "failed", false)));

        Assert.assertFalse(service.forward(7L));
        Mockito.verify(repository).markForwardError(Mockito.eq(7L), Mockito.contains("failed"));
    }
}
