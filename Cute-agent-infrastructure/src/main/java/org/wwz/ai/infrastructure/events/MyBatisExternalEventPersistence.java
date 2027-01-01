package org.wwz.ai.infrastructure.events;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventPort;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventRecord;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventSubscription;
import org.wwz.ai.infrastructure.dao.cute.IEventSubscriptionDao;
import org.wwz.ai.infrastructure.dao.cute.IExternalEventDao;
import org.wwz.ai.infrastructure.dao.cute.po.EventSubscriptionPO;
import org.wwz.ai.infrastructure.dao.cute.po.ExternalEventPO;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 外部事件与订阅的 MyBatis 实现（spec 034 第 9 批收编）：
 * 事件状态落 runtime_work_items（work_class=external_event）+ runtime_events 审计，
 * 订阅落 scheduler_jobs（job_kind=event_subscription），投递走 agent_message_mailbox。
 */
@Service
@RequiredArgsConstructor
public class MyBatisExternalEventPersistence implements ExternalEventPort {

    private final IExternalEventDao externalEventDao;
    private final IEventSubscriptionDao eventSubscriptionDao;

    @Override
    public boolean insertIfAbsent(ExternalEventRecord record) {
        if (record == null || StringUtils.isBlank(record.getEventId())) {
            return false;
        }
        boolean inserted = externalEventDao.insertIfAbsent(toPo(record)) > 0;
        if (inserted) {
            audit(record.getEventId(), record.getEventType(), record.getSource(),
                    record.getStatus(), record.getTargetSessionId(), record.getSummary());
        }
        return inserted;
    }

    /** runtime_events 审计追加；审计失败不阻断事件主链路。 */
    private void audit(String eventId, String eventType, String source, String status,
                       String targetSessionId, String summary) {
        try {
            externalEventDao.insertAuditEvent(eventId, eventType,
                    StringUtils.defaultIfBlank(source, "system"),
                    StringUtils.defaultIfBlank(status, "RECEIVED"), targetSessionId, summary,
                    "ext-event:" + eventId + ":" + java.util.UUID.randomUUID());
        } catch (RuntimeException ignored) {
            // 审计是派生留痕，主状态已落 runtime_work_items
        }
    }

    @Override
    public Optional<ExternalEventRecord> findByEventId(String eventId) {
        if (StringUtils.isBlank(eventId)) {
            return Optional.empty();
        }
        return Optional.ofNullable(toDomain(externalEventDao.selectByEventId(eventId.trim())));
    }

    @Override
    public Optional<ExternalEventRecord> findBySourceAndIdempotencyKey(String source, String idempotencyKey) {
        if (StringUtils.isBlank(source) || StringUtils.isBlank(idempotencyKey)) {
            return Optional.empty();
        }
        return Optional.ofNullable(toDomain(
                externalEventDao.selectBySourceAndKey(source.trim(), idempotencyKey.trim())));
    }

    @Override
    public void updateStatus(String eventId, String status, String targetSessionId, String errorMsg) {
        if (StringUtils.isBlank(eventId)) {
            return;
        }
        externalEventDao.updateStatus(
                eventId.trim(),
                StringUtils.trimToNull(status),
                StringUtils.trimToNull(targetSessionId),
                StringUtils.trimToNull(errorMsg));
        audit(eventId.trim(), null, "system", status,
                StringUtils.trimToNull(targetSessionId), errorMsg);
    }

    @Override
    public boolean claimForRetry(String eventId, long expectedVersion) {
        if (StringUtils.isBlank(eventId)) {
            return false;
        }
        return externalEventDao.reopenForRetry(eventId.trim(), expectedVersion) > 0;
    }

    @Override
    public boolean markSuperseded(String eventId, String supersededByEventId) {
        if (StringUtils.isBlank(eventId) || StringUtils.isBlank(supersededByEventId)) {
            return false;
        }
        return externalEventDao.markSuperseded(eventId.trim(), supersededByEventId.trim()) > 0;
    }

    @Override
    public void markFailureIfPending(String eventId, String status, String errorMsg) {
        if (StringUtils.isBlank(eventId) || StringUtils.isBlank(status)) {
            return;
        }
        externalEventDao.markFailureIfPending(
                eventId.trim(), status.trim(), StringUtils.trimToNull(errorMsg));
    }

    @Override
    public int incrementReplayCount(String eventId, long expectedVersion) {
        if (StringUtils.isBlank(eventId)) {
            return 0;
        }
        if (externalEventDao.incrementReplayCount(eventId.trim(), expectedVersion) <= 0) {
            return 0;
        }
        ExternalEventPO row = externalEventDao.selectByEventId(eventId.trim());
        return row == null || row.getReplayCount() == null ? 0 : row.getReplayCount();
    }

    @Override
    public List<ExternalEventSubscription> listEnabledSubscriptions(String source) {
        if (StringUtils.isBlank(source)) {
            return List.of();
        }
        List<EventSubscriptionPO> rows = eventSubscriptionDao.selectEnabledBySource(source.trim());
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<ExternalEventSubscription> result = new ArrayList<>(rows.size());
        for (EventSubscriptionPO row : rows) {
            if (row == null || StringUtils.isBlank(row.getTargetSessionId())) {
                continue;
            }
            result.add(ExternalEventSubscription.builder()
                    .id(row.getId())
                    .source(row.getSource())
                    .filterJson(row.getFilterJson())
                    .targetSessionId(row.getTargetSessionId().trim())
                    .deliveryMode(row.getDeliveryMode())
                    .enabled(row.getEnabled() != null && row.getEnabled() != 0)
                    .build());
        }
        return result;
    }

    private static ExternalEventPO toPo(ExternalEventRecord record) {
        ExternalEventPO po = new ExternalEventPO();
        po.setEventId(record.getEventId());
        po.setSource(record.getSource());
        po.setEventType(record.getEventType());
        po.setIdempotencyKey(record.getIdempotencyKey());
        po.setTargetSessionId(record.getTargetSessionId());
        po.setDeliveryMode(record.getDeliveryMode());
        po.setTrustLevel(record.getTrustLevel());
        po.setSummary(record.getSummary());
        po.setPayloadJson(record.getPayloadJson());
        po.setOccurredAtMs(record.getOccurredAtMs());
        po.setReceivedAtMs(record.getReceivedAtMs());
        po.setStatus(record.getStatus());
        po.setErrorMsg(record.getErrorMsg());
        po.setDeleted(0);
        return po;
    }

    private static ExternalEventRecord toDomain(ExternalEventPO po) {
        if (po == null) {
            return null;
        }
        return ExternalEventRecord.builder()
                .id(po.getId())
                .eventId(po.getEventId())
                .source(po.getSource())
                .eventType(po.getEventType())
                .idempotencyKey(po.getIdempotencyKey())
                .targetSessionId(po.getTargetSessionId())
                .deliveryMode(po.getDeliveryMode())
                .trustLevel(po.getTrustLevel())
                .summary(po.getSummary())
                .payloadJson(po.getPayloadJson())
                .occurredAtMs(po.getOccurredAtMs() == null ? 0L : po.getOccurredAtMs())
                .receivedAtMs(po.getReceivedAtMs() == null ? 0L : po.getReceivedAtMs())
                .status(po.getStatus())
                .errorMsg(po.getErrorMsg())
                .replayCount(po.getReplayCount() == null ? 0 : po.getReplayCount())
                .version(po.getVersion() == null ? 0L : po.getVersion())
                .supersededByEventId(po.getSupersededByEventId())
                .build();
    }
}
