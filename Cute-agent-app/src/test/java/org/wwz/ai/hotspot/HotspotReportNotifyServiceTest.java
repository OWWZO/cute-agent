package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportCitation;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportDetail;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportLead;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.ReportSection;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.application.hotspot.notify.HotspotReportNotifyService;
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.reports.HotspotReportScheduler;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository.Target;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotReportNotifyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T01:00:00Z");
    private static final String DAILY_KEY = "2026-12-26";

    @Test
    public void dueDailyReportIsPushedAsInteractiveCard() {
        Fixture f = new Fixture();
        f.detail = detail(List.of(citation("a-1", "OpenAI 发布新模型", "摘要")), List.of(), List.of());

        Map<String, String> result = f.service.pushDue(NOW);

        Assert.assertEquals("sent", result.get("daily:" + DAILY_KEY));
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(f.delivery).deliverToTarget(eq(f.target), eq("report"), eq("daily:" + DAILY_KEY),
                eq("report:daily:" + DAILY_KEY), payload.capture());
        JSONObject card = JSONObject.parseObject(JSON.toJSONString(payload.getValue()));
        Assert.assertEquals("2.0", card.getString("schema"));
        Assert.assertEquals("AI热点 日报 · " + DAILY_KEY,
                card.getJSONObject("header").getJSONObject("title").getString("content"));
        Assert.assertTrue(card.getJSONObject("body").getJSONArray("elements").toJSONString()
                .contains("OpenAI 发布新模型"));
    }

    @Test
    public void reportOlderThanTargetEnabledAtIsNotBackfilled() {
        Fixture f = new Fixture();
        f.report = Report.builder()
                .kind(ReportKind.DAILY).key(DAILY_KEY)
                .createdAt(NOW.minusSeconds(3600)).build();
        f.target = new Target("feishu-reports", "report", "feishu_webhook", true,
                NOW.minusSeconds(600), "FEISHU_REPORT_WEBHOOK_URL");
        f.service = f.build();

        Map<String, String> result = f.service.pushDue(NOW);

        Assert.assertTrue(result.isEmpty());
        verify(f.delivery, never()).deliverToTarget(any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    public void longDailyIsSplitAcrossCardsAndLastPartKeepsReportDedupeKey() {
        Fixture f = new Fixture();
        List<ReportCitation> items = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            items.add(citation("a-" + i, "标题" + i + " ".repeat(10) + "模型发布",
                    "摘要".repeat(60)));
        }
        f.detail = detail(items, List.of(), List.of());

        f.service.pushDue(NOW);

        ArgumentCaptor<String> dedupeKeys = ArgumentCaptor.forClass(String.class);
        verify(f.delivery, atLeast(2)).deliverToTarget(eq(f.target), eq("report"), anyString(),
                dedupeKeys.capture(), any());
        List<String> keys = dedupeKeys.getAllValues();
        Assert.assertEquals("report:daily:" + DAILY_KEY + ":part:1", keys.get(0));
        Assert.assertEquals("report:daily:" + DAILY_KEY, keys.get(keys.size() - 1));
    }

    private static ReportDetail detail(List<ReportCitation> items, List<ReportCitation> highlights,
                                       List<ReportCitation> flashes) {
        return new ReportDetail("daily", DAILY_KEY, 12, "AI热点 日报 · " + DAILY_KEY,
                "2026-12-26T00:00:00Z", "2026-12-25T16:00:00Z", "2026-12-26T16:00:00Z",
                new ReportLead("今日头条", "今天最重要的事"), null, "总述",
                highlights, List.of(new ReportSection("main", "行业动态", null, items)),
                flashes, null, Map.of(), 5, null, null, List.of());
    }

    private static ReportCitation citation(String id, String title, String summary) {
        return new ReportCitation(id, title, summary, "s-1", "来源", "https://source.test/" + id,
                null, null, true, "2026-12-26T00:00:00Z", true, null, null, null, null);
    }

    private static final class Fixture {
        private final HotspotDeliveryRepository deliveryRepository =
                mock(HotspotDeliveryRepository.class);
        private final HotspotDeliveryService delivery = mock(HotspotDeliveryService.class);
        private final HotspotReportRepository reports = mock(HotspotReportRepository.class);
        private final HotspotReportQueryService reportQuery = mock(HotspotReportQueryService.class);
        private final HotspotReportScheduler scheduler = mock(HotspotReportScheduler.class);
        private final HotspotProperties properties = new HotspotProperties();
        private Report report = Report.builder()
                .kind(ReportKind.DAILY).key(DAILY_KEY)
                .createdAt(NOW.minusSeconds(60)).build();
        private Target target = new Target("feishu-reports", "report", "feishu_webhook", true,
                NOW.minusSeconds(86400), "FEISHU_REPORT_WEBHOOK_URL");
        private ReportDetail detail = detail(List.of(), List.of(), List.of());
        private HotspotReportNotifyService service;

        private Fixture() {
            when(deliveryRepository.findTarget("feishu-reports"))
                    .thenAnswer(inv -> Optional.of(target));
            when(deliveryRepository.findDelivery(anyString(), anyString()))
                    .thenReturn(Optional.empty());
            when(reports.find(ReportKind.DAILY, DAILY_KEY)).thenAnswer(inv -> Optional.of(report));
            when(reportQuery.detail("daily", DAILY_KEY)).thenAnswer(inv -> detail);
            when(scheduler.dueDaily(NOW)).thenReturn(DAILY_KEY);
            when(scheduler.dueWeekly(NOW)).thenReturn("2026-W52");
            when(scheduler.dueMonthly(NOW)).thenReturn("2026-12");
            when(delivery.deliverToTarget(any(), anyString(), anyString(), anyString(), any()))
                    .thenReturn(new HotspotDeliveryService.DeliveryResult(
                            "feishu-reports", "sent", false));
            service = build();
        }

        private HotspotReportNotifyService build() {
            return new HotspotReportNotifyService(deliveryRepository, delivery, reports,
                    reportQuery, scheduler, properties);
        }
    }
}
