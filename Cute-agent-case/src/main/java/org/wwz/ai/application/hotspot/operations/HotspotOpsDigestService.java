package org.wwz.ai.application.hotspot.operations;

import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert;
import org.wwz.ai.domain.hotspot.operations.HotspotAlert.Level;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 每日 09:00 运营日报：把待跟进级别的开放事项汇总成一条内部通知。
 */
@Service
public class HotspotOpsDigestService {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    private final HotspotAlertService alertService;
    private final HotspotDeliveryService deliveryService;

    public HotspotOpsDigestService(HotspotAlertService alertService,
                                   HotspotDeliveryService deliveryService) {
        this.alertService = alertService;
        this.deliveryService = deliveryService;
    }

    public DigestResult run(Instant now) {
        List<HotspotAlert> later = alertService.collect(now).stream()
                .filter(alert -> alert.level() == Level.LATER)
                .toList();
        if (later.isEmpty()) {
            return new DigestResult(0, false);
        }
        String date = LocalDate.ofInstant(now, BEIJING).toString();
        List<String> lines = new ArrayList<>();
        lines.add("以下事项需要跟进，具体影响见各条说明；可把整条转给 AI 处理。");
        int index = 1;
        for (HotspotAlert alert : later) {
            String detail = alert.detail() == null ? "" : alert.detail();
            lines.add(index + ". " + alert.title() + (detail.isBlank() ? "" : "\n   " + detail));
            index++;
        }
        String text = "📋 系统日报 · " + date + "\n" + String.join("\n", lines);
        List<HotspotDeliveryService.DeliveryResult> results = deliveryService.deliver(
                "alert", "ops-digest", "digest:" + date, "ops-digest:" + date, text);
        boolean sent = results.stream().anyMatch(result -> "sent".equals(result.status()));
        return new DigestResult(later.size(), sent);
    }

    public record DigestResult(int items, boolean sent) {
    }
}
