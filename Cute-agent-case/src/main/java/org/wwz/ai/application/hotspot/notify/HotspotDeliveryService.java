package org.wwz.ai.application.hotspot.notify;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository.Delivery;
import org.wwz.ai.domain.hotspot.notify.HotspotDeliveryRepository.Target;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier.Result;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier.Status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 通知投递：按 (target_key, dedupe_key) 幂等，发送前抢短租约，网络不确定记为 unknown 不自动重发。
 */
@Service
public class HotspotDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(HotspotDeliveryService.class);
    public static final Duration LEASE_TTL = Duration.ofMinutes(2);
    public static final Duration STALE_AFTER = Duration.ofMinutes(15);

    private final HotspotDeliveryRepository repository;
    private final Map<String, HotspotNotifier> notifiers = new LinkedHashMap<>();
    private final String holder = UUID.randomUUID().toString();

    public HotspotDeliveryService(HotspotDeliveryRepository repository,
                                  List<HotspotNotifier> notifierList) {
        this.repository = repository;
        for (HotspotNotifier notifier : notifierList) {
            notifiers.put(notifier.kind().value(), notifier);
        }
    }

    public List<DeliveryResult> deliver(String purpose, String subjectKind, String subjectId,
                                        String dedupeKey, Object payload) {
        List<DeliveryResult> results = new ArrayList<>();
        for (Target target : repository.enabledTargets(purpose)) {
            results.add(deliverToTarget(target, subjectKind, subjectId, dedupeKey, payload));
        }
        return results;
    }

    public DeliveryResult deliverToTarget(Target target, String subjectKind, String subjectId,
                                          String dedupeKey, Object payload) {
        Optional<Delivery> existing = repository.findDelivery(target.key(), dedupeKey);
        if (existing.isPresent()) {
            return new DeliveryResult(target.key(), existing.get().status(), true);
        }
        Instant now = Instant.now();
        boolean inserted = repository.insertPending(target.key(), subjectKind, subjectId,
                dedupeKey, payload, now);
        if (!inserted) {
            return repository.findDelivery(target.key(), dedupeKey)
                    .map(delivery -> new DeliveryResult(target.key(), delivery.status(), true))
                    .orElseGet(() -> new DeliveryResult(target.key(), "pending", true));
        }
        Delivery delivery = repository.findDelivery(target.key(), dedupeKey).orElse(null);
        if (delivery == null) {
            return new DeliveryResult(target.key(), "pending", false);
        }
        String leaseKey = "delivery:" + delivery.id();
        if (!repository.acquireLease(leaseKey, holder, LEASE_TTL, now)) {
            return new DeliveryResult(target.key(), delivery.status(), true);
        }
        try {
            HotspotNotifier notifier = notifiers.get(target.kind());
            if (notifier == null || !notifier.enabled()) {
                repository.markResult(delivery.id(), "skipped", "channel disabled", null, Instant.now());
                return new DeliveryResult(target.key(), "skipped", false);
            }
            repository.markSending(delivery.id(), Instant.now());
            Result result;
            try {
                result = notifier.send(target.configRef(), target.key(), payload);
            } catch (RuntimeException e) {
                log.warn("Hotspot delivery failed target={} dedupe={}: {}",
                        target.key(), dedupeKey, e.getMessage());
                result = new Result(Status.UNKNOWN, truncate(e.getMessage()));
            }
            Instant sentAt = result.status() == Status.SENT ? Instant.now() : null;
            repository.markResult(delivery.id(), result.status().wire(), result.body(),
                    sentAt, Instant.now());
            return new DeliveryResult(target.key(), result.status().wire(), false);
        } finally {
            repository.releaseLease(leaseKey, holder);
        }
    }

    public int markStaleDeliveries() {
        Instant now = Instant.now();
        return repository.markStaleDeliveries(now.minus(STALE_AFTER), now);
    }

    private static String truncate(String text) {
        if (text == null) {
            return "unknown error";
        }
        return text.length() <= 500 ? text : text.substring(0, 500);
    }

    public record DeliveryResult(String target, String status, boolean deduped) {
    }
}
