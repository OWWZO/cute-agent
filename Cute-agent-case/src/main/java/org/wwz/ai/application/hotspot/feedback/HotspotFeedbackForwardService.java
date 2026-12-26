package org.wwz.ai.application.hotspot.feedback;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository;
import org.wwz.ai.domain.hotspot.feedback.port.HotspotFeedbackRepository.PendingFeedback;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 读者反馈转发到内部通知通道：失败原因写入 forward_error，定时任务在一周内重试。
 */
@Slf4j
@Service
public class HotspotFeedbackForwardService {

    private static final int BATCH = 20;
    private static final Duration NEWER_THAN = Duration.ofMinutes(5);
    private static final Duration RETRY_WINDOW = Duration.ofDays(7);

    private final HotspotFeedbackRepository repository;
    private final HotspotDeliveryService deliveryService;

    public HotspotFeedbackForwardService(HotspotFeedbackRepository repository,
                                         HotspotDeliveryService deliveryService) {
        this.repository = repository;
        this.deliveryService = deliveryService;
    }

    public boolean forward(long id) {
        PendingFeedback feedback = repository.findPendingForward(id).orElse(null);
        return feedback != null && push(feedback);
    }

    public ForwardResult forwardPending(Instant now) {
        List<PendingFeedback> rows = repository.listPendingForward(
                now.minus(NEWER_THAN), now.minus(RETRY_WINDOW), BATCH);
        int sent = 0;
        int failed = 0;
        for (PendingFeedback feedback : rows) {
            try {
                if (push(feedback)) {
                    sent++;
                } else {
                    failed++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("Hotspot feedback {} forward failed: {}", feedback.id(), e.getMessage());
            }
        }
        return new ForwardResult(sent, failed);
    }

    private boolean push(PendingFeedback feedback) {
        String text = message(feedback);
        List<HotspotDeliveryService.DeliveryResult> results = deliveryService.deliver(
                "feedback", "feedback", String.valueOf(feedback.id()),
                "feedback:" + feedback.id(), text);
        if (results.isEmpty()) {
            return false;
        }
        boolean sent = results.stream().anyMatch(r -> "sent".equals(r.status()));
        if (sent) {
            repository.markForwarded(feedback.id(), Instant.now());
            return true;
        }
        String error = results.stream()
                .map(r -> r.target() + ":" + r.status())
                .reduce((a, b) -> a + ", " + b).orElse("no delivery target");
        repository.markForwardError(feedback.id(), error);
        return false;
    }

    private static String message(PendingFeedback feedback) {
        List<String> lines = new ArrayList<>();
        lines.add("反馈 #" + feedback.id());
        lines.add(feedback.content() == null ? "" : feedback.content());
        lines.add("页面：" + (feedback.pageUrl() == null ? "—" : feedback.pageUrl()));
        lines.add("邮箱：" + (feedback.email() == null ? "（未留）" : feedback.email()));
        if (feedback.note() != null && !feedback.note().isBlank()) {
            lines.add(feedback.note());
        }
        return String.join("\n", lines);
    }

    public record ForwardResult(int sent, int failed) {
    }
}
