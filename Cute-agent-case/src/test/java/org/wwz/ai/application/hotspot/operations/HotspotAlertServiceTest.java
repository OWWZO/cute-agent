package org.wwz.ai.application.hotspot.operations;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository.CollectionHealth;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository.QueueBacklog;
import org.wwz.ai.domain.hotspot.model.Budget;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert.Level;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class HotspotAlertServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private HotspotAdminRepository repository;
    private InMemoryAdminPort adminPort;
    private HotspotReceiptPort receiptPort;
    private HotspotAlertService service;

    @Before
    public void setUp() {
        repository = Mockito.mock(HotspotAdminRepository.class);
        adminPort = new InMemoryAdminPort();
        receiptPort = Mockito.mock(HotspotReceiptPort.class);
        service = new HotspotAlertService(repository, adminPort, receiptPort, null);
        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofHours(1)), true, true, 10, 0));
        Mockito.when(repository.queueBacklog()).thenReturn(List.of());
        Mockito.when(repository.listBudgets()).thenReturn(List.of());
        Mockito.when(receiptPort.countAttemptsSince(Mockito.anyString(), Mockito.any()))
                .thenReturn(0);
    }

    @Test
    public void healthySiteProducesNoAlerts() {
        Assert.assertTrue(service.scan(NOW).isEmpty());
        Assert.assertEquals(Map.of(), adminPort.values.get(HotspotAlertService.STATE_KEY));
    }

    @Test
    public void contentStallRespectsQuietAndFetchingWindows() {
        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofMinutes(400)), false, true, 10, 0));
        List<HotspotAlert> stalled = service.scan(NOW);
        Assert.assertEquals(1, stalled.size());
        Assert.assertEquals("content.collect", stalled.get(0).key());
        Assert.assertEquals(Level.NOW, stalled.get(0).level());

        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofMinutes(400)), true, true, 10, 0));
        Assert.assertTrue(service.collect(NOW).isEmpty());

        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofMinutes(800)), true, true, 10, 0));
        Assert.assertEquals(1, service.collect(NOW).size());
    }

    @Test
    public void massSourceFailuresRequireMinimumCountAndShare() {
        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofHours(1)), true, true, 100, 10));
        Assert.assertTrue(service.collect(NOW).isEmpty());

        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofHours(1)), true, true, 1000, 100));
        Assert.assertTrue(service.collect(NOW).isEmpty());

        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW.minus(Duration.ofHours(1)), true, true, 100, 60));
        List<HotspotAlert> alerts = service.collect(NOW);
        Assert.assertEquals(1, alerts.size());
        Assert.assertEquals("content.fetch", alerts.get(0).key());
    }

    @Test
    public void staleHeartbeatRaisesSingleAlertWithEarliestTime() {
        Instant stale = NOW.minus(Duration.ofMinutes(31));
        adminPort.values.put("heartbeat.worker", stale.toString());
        adminPort.values.put("heartbeat.api", NOW.minus(Duration.ofSeconds(10)).toString());
        adminPort.values.put("heartbeat.scheduler", NOW.minus(Duration.ofSeconds(20)).toString());

        List<HotspotAlert> alerts = service.collect(NOW);
        Assert.assertEquals(1, alerts.size());
        Assert.assertEquals("heartbeat", alerts.get(0).key());
        Assert.assertEquals(stale, alerts.get(0).since());
        Assert.assertTrue(alerts.get(0).detail().contains("worker"));
    }

    @Test
    public void pendingQueueOlderThanTwoHoursAndDailyBudgetExhaustionAlert() {
        Mockito.when(repository.queueBacklog()).thenReturn(List.of(
                new QueueBacklog("content.analyze", "pending", 12, NOW.minus(Duration.ofHours(3))),
                new QueueBacklog("content.extract-body", "running", 5, NOW.minus(Duration.ofHours(4)))));
        Mockito.when(repository.listBudgets()).thenReturn(List.of(
                Budget.builder().service("llm").perMinute(10).perHour(100).perDay(10).build(),
                Budget.builder().service("embedding").perMinute(10).perHour(100).perDay(0).build()));
        Mockito.when(receiptPort.countAttemptsSince(Mockito.eq("llm"), Mockito.any())).thenReturn(10);

        List<HotspotAlert> alerts = service.collect(NOW);
        Assert.assertEquals(2, alerts.size());
        Assert.assertTrue(alerts.stream().anyMatch(a -> "queue.content.analyze".equals(a.key())));
        Assert.assertTrue(alerts.stream().anyMatch(a -> "budget.day.llm".equals(a.key())));
        Assert.assertFalse(alerts.stream().anyMatch(a -> a.key().contains("embedding")));
    }

    @Test
    public void repeatedScanKeepsFirstSeenTimeUntilRecovery() {
        Instant last = NOW.minus(Duration.ofMinutes(400));
        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(last, false, true, 10, 0));

        List<HotspotAlert> first = service.scan(NOW);
        List<HotspotAlert> second = service.scan(NOW.plus(Duration.ofMinutes(10)));
        Assert.assertEquals(last, first.get(0).since());
        Assert.assertEquals(last, second.get(0).since());

        Mockito.when(repository.collectionHealth(Mockito.any()))
                .thenReturn(new CollectionHealth(NOW, false, true, 10, 0));
        Assert.assertTrue(service.scan(NOW.plus(Duration.ofMinutes(20))).isEmpty());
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
