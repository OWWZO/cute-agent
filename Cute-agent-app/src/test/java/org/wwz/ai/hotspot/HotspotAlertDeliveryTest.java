package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.application.hotspot.operations.HotspotAlertService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository.CollectionHealth;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository.QueueBacklog;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class HotspotAlertDeliveryTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    private HotspotAdminRepository repository;
    private InMemoryAdminPort adminPort;
    private HotspotReceiptPort receiptPort;
    private HotspotDeliveryService delivery;
    private HotspotAlertService service;

    @Before
    public void setUp() {
        repository = Mockito.mock(HotspotAdminRepository.class);
        adminPort = new InMemoryAdminPort();
        receiptPort = Mockito.mock(HotspotReceiptPort.class);
        delivery = Mockito.mock(HotspotDeliveryService.class);
        Mockito.when(repository.queueBacklog()).thenReturn(List.of());
        Mockito.when(repository.listBudgets()).thenReturn(List.of());
        Mockito.when(receiptPort.countAttemptsSince(Mockito.anyString(), Mockito.any())).thenReturn(0);
        Mockito.when(delivery.deliver(Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                        Mockito.anyString(), Mockito.any()))
                .thenReturn(List.of(new HotspotDeliveryService.DeliveryResult("log", "sent", false)));
        service = new HotspotAlertService(repository, adminPort, receiptPort, delivery);
    }

    @Test
    public void nowAlertIsSentRepeatedHourlyAndRecovered() {
        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofMinutes(400)), false, true, 10, 0));

        HotspotAlertService.CheckResult first = service.checkAlerts(NOW);
        Assert.assertTrue(first.sent().contains("content.collect"));

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(delivery).deliver(Mockito.eq("alert"), Mockito.eq("hotspot-alert"),
                Mockito.eq("content.collect"), Mockito.anyString(), payload.capture());
        String text = String.valueOf(payload.getValue());
        Assert.assertTrue(text.contains("🔴"));
        Assert.assertTrue(text.contains("网站停止收录新文章"));
        Assert.assertTrue(text.contains("影响："));

        HotspotAlertService.CheckResult quiet = service.checkAlerts(NOW.plus(Duration.ofMinutes(10)));
        Assert.assertTrue(quiet.sent().isEmpty());
        Mockito.verify(delivery, Mockito.times(1)).deliver(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyString(), Mockito.anyString(), Mockito.any());

        HotspotAlertService.CheckResult repeat = service.checkAlerts(NOW.plus(Duration.ofHours(61)));
        Assert.assertTrue(repeat.sent().contains("content.collect"));
        ArgumentCaptor<Object> repeatPayload = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(delivery, Mockito.times(2)).deliver(Mockito.eq("alert"),
                Mockito.eq("hotspot-alert"), Mockito.eq("content.collect"), Mockito.anyString(),
                repeatPayload.capture());
        Assert.assertTrue(String.valueOf(repeatPayload.getValue()).contains("仍未恢复"));

        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.plus(Duration.ofHours(61)), false, true, 10, 0));
        HotspotAlertService.CheckResult recovered = service.checkAlerts(NOW.plus(Duration.ofHours(62)));
        Assert.assertTrue(recovered.sent().contains("content.collect:recovered"));
        ArgumentCaptor<Object> recoveryPayload = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(delivery, Mockito.times(3)).deliver(Mockito.eq("alert"),
                Mockito.eq("hotspot-alert"), Mockito.eq("content.collect"), Mockito.anyString(),
                recoveryPayload.capture());
        Assert.assertTrue(String.valueOf(recoveryPayload.getValue()).contains("已恢复"));
        Assert.assertEquals(Map.of(), adminPort.values.get(HotspotAlertService.STATE_KEY));
    }

    @Test
    public void laterAlertsWaitForDailyDigestInsteadOfImmediateDelivery() {
        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofMinutes(10)), false, true, 10, 0));
        Mockito.when(repository.queueBacklog()).thenReturn(List.of(
                new QueueBacklog("content.analyze", "pending", 12, NOW.minus(Duration.ofHours(3)))));

        HotspotAlertService.CheckResult result = service.checkAlerts(NOW);

        Assert.assertTrue(result.open().stream().anyMatch(alert -> "queue.content.analyze".equals(alert.key())));
        Assert.assertTrue(result.sent().isEmpty());
        Mockito.verifyNoInteractions(delivery);
    }

    private static final class InMemoryAdminPort implements HotspotAdminPort {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public void saveAudit(String actor, String action, String subject, String reason,
                              Object before, Object after, String requestId) {
        }

        @Override
        public Optional<Object> findSetting(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public void saveSetting(String key, Object value, String updatedBy) {
            values.put(key, value);
        }
    }
}
