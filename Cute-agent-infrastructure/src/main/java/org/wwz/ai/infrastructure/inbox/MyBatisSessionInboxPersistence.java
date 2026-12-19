package org.wwz.ai.infrastructure.inbox;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxChangedEvent;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.infrastructure.dao.cute.ISessionInboxDao;
import org.wwz.ai.infrastructure.dao.cute.po.SessionInboxPO;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Session Inbox 持久化实现。认领使用行锁，ACK 只接受本次 run 持有的 CLAIMED 行。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MyBatisSessionInboxPersistence implements SessionInboxPort {

    private static final long CLAIM_LEASE_MS = 30_000L;
    private static final int CLAIM_BATCH_LIMIT = 100;
    private static final int QUEUE_READ_LIMIT = 50;

    private final ISessionInboxDao sessionInboxDao;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Override
    public SessionInboxItem offer(SessionInboxItem item) {
        if (item == null || StringUtils.isBlank(item.getSessionId())
                || StringUtils.isBlank(item.getIdempotencyKey())
                || StringUtils.isBlank(item.getKind())
                || StringUtils.isBlank(item.getVisibility())) {
            return null;
        }
        String sessionId = StringUtils.trim(item.getSessionId());
        String idempotencyKey = StringUtils.trim(item.getIdempotencyKey());
        if (sessionId.length() > 128 || idempotencyKey.length() > 160
                || StringUtils.length(StringUtils.trim(item.getSourceRunId())) > 64) {
            log.warn("session inbox offer rejected: value too long sessionId={} keyLength={}",
                    sessionId, idempotencyKey.length());
            return null;
        }
        String kind = StringUtils.trim(item.getKind());
        String visibility = StringUtils.trim(item.getVisibility());
        boolean invalidKind = !SessionInboxItem.KIND_USER_MESSAGE.equals(kind)
                && !SessionInboxItem.KIND_BACKGROUND_NOTIFICATION.equals(kind)
                && !SessionInboxItem.KIND_EXTERNAL_EVENT.equals(kind);
        boolean invalidVisibility = !SessionInboxItem.VISIBILITY_ALL.equals(visibility)
                && !SessionInboxItem.VISIBILITY_MODEL_ONLY.equals(visibility);
        if (invalidKind || invalidVisibility) {
            log.warn("session inbox offer rejected: invalid kind/visibility sessionId={} kind={} visibility={}",
                    sessionId, kind, visibility);
            return null;
        }
        SessionInboxPO row = toPo(item);
        int inserted = sessionInboxDao.insertIfAbsent(row);
        SessionInboxItem stored = toDomain(sessionInboxDao.selectByKey(
                sessionId,
                idempotencyKey));
        if (inserted > 0) {
            publishChanged(sessionId);
        }
        return stored;
    }

    @Override
    @Transactional
    public List<SessionInboxItem> claimPending(String sessionId, String runId, String kind, int limit) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(runId) || StringUtils.isBlank(kind)) {
            return List.of();
        }
        int actualLimit = limit <= 0 ? CLAIM_BATCH_LIMIT : Math.min(limit, CLAIM_BATCH_LIMIT);
        long now = System.currentTimeMillis();
        int maxAttempts = SessionInboxItem.maxAttempts(StringUtils.trim(kind));
        sessionInboxDao.failExhausted(
                StringUtils.trim(sessionId), StringUtils.trim(kind), maxAttempts, now);
        List<SessionInboxPO> rows = sessionInboxDao.selectClaimableForUpdate(
                StringUtils.trim(sessionId), kind, StringUtils.trim(runId),
                now, maxAttempts, actualLimit);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(SessionInboxPO::getId).toList();
        int claimedCount = sessionInboxDao.markClaimed(
                ids, StringUtils.trim(runId), now + CLAIM_LEASE_MS, now, maxAttempts);
        if (claimedCount != ids.size()) {
            throw new IllegalStateException("session inbox claim changed concurrently");
        }
        publishChanged(sessionId);
        List<SessionInboxItem> claimed = new ArrayList<>(rows.size());
        for (SessionInboxPO row : rows) {
            row.setState(SessionInboxItem.STATE_CLAIMED);
            row.setClaimedByRunId(StringUtils.trim(runId));
            row.setLeaseUntilMs(now + CLAIM_LEASE_MS);
            row.setAttemptCount(row.getAttemptCount() == null
                    ? 1 : row.getAttemptCount() + 1);
            row.setLastAttemptAtMs(now);
            row.setNextAttemptAtMs(null);
            claimed.add(toDomain(row));
        }
        return claimed;
    }

    @Override
    public int ackDelivered(String sessionId, Collection<Long> itemIds, String runId) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(runId)
                || itemIds == null || itemIds.isEmpty()) {
            return 0;
        }
        int affected = sessionInboxDao.ackDelivered(
                itemIds, StringUtils.trim(runId), System.currentTimeMillis());
        if (affected > 0) {
            publishChanged(sessionId);
        }
        return affected;
    }

    @Override
    public int releaseClaims(String sessionId, String runId) {
        return releaseClaimsForRetry(
                sessionId, runId, null, "RUN_INTERRUPTED", "run 未成功投递 Inbox 消息");
    }

    @Override
    public int releaseClaims(String sessionId, String runId, Collection<Long> itemIds) {
        return releaseClaimsForRetry(
                sessionId, runId, itemIds, "RUN_INTERRUPTED", "run 未成功投递 Inbox 消息");
    }

    @Override
    public int releaseClaimsForRetry(String sessionId,
                                     String runId,
                                     Collection<Long> itemIds,
                                     String errorCode,
                                     String errorMsg) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(runId)
                || (itemIds != null && itemIds.isEmpty())) {
            return 0;
        }
        String sid = StringUtils.trim(sessionId);
        String rid = StringUtils.trim(runId);
        List<SessionInboxPO> claimed = sessionInboxDao.selectClaimedByRun(
                sid, rid, itemIds, CLAIM_BATCH_LIMIT);
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int affected = 0;
        for (SessionInboxPO row : claimed) {
            if (row == null || row.getId() == null) {
                continue;
            }
            int attempts = row.getAttemptCount() == null ? 0 : row.getAttemptCount();
            int maxAttempts = SessionInboxItem.maxAttempts(row.getKind());
            boolean exhausted = attempts >= maxAttempts;
            String state = exhausted
                    ? SessionInboxItem.STATE_FAILED
                    : SessionInboxItem.STATE_PENDING;
            Long nextAttemptAtMs = exhausted
                    ? null
                    : now + SessionInboxItem.retryDelayMs(attempts);
            affected += sessionInboxDao.releaseClaimForRetry(
                    row.getId(), sid, rid, state, nextAttemptAtMs,
                    StringUtils.trimToNull(errorCode), StringUtils.trimToNull(errorMsg));
        }
        if (affected > 0) {
            publishChanged(sid);
        }
        return affected;
    }

    @Override
    public int releaseClaimsForStop(String sessionId,
                                    String runId,
                                    Collection<Long> itemIds) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(runId)
                || (itemIds != null && itemIds.isEmpty())) {
            return 0;
        }
        String sid = StringUtils.trim(sessionId);
        String rid = StringUtils.trim(runId);
        List<SessionInboxPO> claimed = sessionInboxDao.selectClaimedByRun(
                sid, rid, itemIds, CLAIM_BATCH_LIMIT);
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        int affected = 0;
        for (SessionInboxPO row : claimed) {
            if (row == null || row.getId() == null) {
                continue;
            }
            affected += sessionInboxDao.releaseClaimForStop(row.getId(), sid, rid);
        }
        if (affected > 0) {
            publishChanged(sid);
        }
        return affected;
    }

    @Override
    public boolean retryFailed(String sessionId, long itemId) {
        if (StringUtils.isBlank(sessionId) || itemId <= 0) {
            return false;
        }
        boolean retried = sessionInboxDao.retryFailed(
                StringUtils.trim(sessionId), itemId) > 0;
        if (retried) {
            publishChanged(sessionId);
        }
        return retried;
    }

    @Override
    public int holdPendingUserMessages(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return 0;
        }
        int affected = sessionInboxDao.holdPendingUserMessages(StringUtils.trim(sessionId));
        if (affected > 0) {
            publishChanged(sessionId);
        }
        return affected;
    }

    @Override
    public int releaseHeldUserMessages(String sessionId, String idempotencyKey) {
        if (StringUtils.isBlank(sessionId)) {
            return 0;
        }
        int affected = sessionInboxDao.releaseHeldUserMessages(
                StringUtils.trim(sessionId),
                StringUtils.trimToNull(idempotencyKey));
        if (affected > 0) {
            publishChanged(sessionId);
        }
        return affected;
    }

    @Override
    public boolean hasOutstanding(String sessionId) {
        return StringUtils.isNotBlank(sessionId)
                && sessionInboxDao.countOutstanding(StringUtils.trim(sessionId)) > 0;
    }

    @Override
    public boolean hasDeliverableKind(String sessionId, String kind) {
        return StringUtils.isNotBlank(sessionId)
                && StringUtils.isNotBlank(kind)
                && sessionInboxDao.countDeliverableKind(
                        StringUtils.trim(sessionId), kind, System.currentTimeMillis(),
                        SessionInboxItem.maxAttempts(kind)) > 0;
    }

    @Override
    public boolean hasDeliverableKindExceptRun(String sessionId, String kind, String runId) {
        return StringUtils.isNotBlank(sessionId)
                && StringUtils.isNotBlank(kind)
                && StringUtils.isNotBlank(runId)
                && sessionInboxDao.countDeliverableKindExceptRun(
                        StringUtils.trim(sessionId), StringUtils.trim(kind),
                        StringUtils.trim(runId), System.currentTimeMillis(),
                        SessionInboxItem.maxAttempts(kind)) > 0;
    }

    @Override
    public long nextDeliverableAtMs(String sessionId, String kind) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(kind)) {
            return 0L;
        }
        Long next = sessionInboxDao.selectNextDeliverableAtMs(
                StringUtils.trim(sessionId), StringUtils.trim(kind),
                System.currentTimeMillis(), SessionInboxItem.maxAttempts(kind));
        return next == null ? 0L : next;
    }

    @Override
    public boolean hasHeldUserMessage(String sessionId) {
        return StringUtils.isNotBlank(sessionId)
                && sessionInboxDao.countHeldUserMessages(StringUtils.trim(sessionId)) > 0;
    }

    @Override
    public String peekFirstDeliverableUserText(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        SessionInboxPO row = sessionInboxDao.selectFirstDeliverableUser(
                StringUtils.trim(sessionId), System.currentTimeMillis(),
                SessionInboxItem.USER_MESSAGE_MAX_ATTEMPTS);
        return row == null ? null : SessionInboxPayloads.userText(row.getPayloadJson());
    }

    @Override
    public List<SessionInboxItem> listOutstandingUserMessages(String sessionId, int limit) {
        if (StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        int actualLimit = limit <= 0 ? QUEUE_READ_LIMIT : Math.min(limit, QUEUE_READ_LIMIT);
        List<SessionInboxPO> rows = sessionInboxDao.selectOutstandingUserMessages(
                StringUtils.trim(sessionId), actualLimit);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream().map(MyBatisSessionInboxPersistence::toDomain).toList();
    }

    @Override
    public SessionInboxItem findItem(String sessionId, long itemId) {
        if (StringUtils.isBlank(sessionId) || itemId <= 0) {
            return null;
        }
        return toDomain(sessionInboxDao.selectByIdAndSession(
                StringUtils.trim(sessionId), itemId));
    }

    @Override
    public boolean cancelPending(String sessionId, long itemId) {
        if (StringUtils.isBlank(sessionId) || itemId <= 0) {
            return false;
        }
        boolean cancelled = sessionInboxDao.cancelPending(
                StringUtils.trim(sessionId), itemId) > 0;
        if (cancelled) {
            publishChanged(sessionId);
        }
        return cancelled;
    }

    @Override
    public int countCancelledUserMessages(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return 0;
        }
        return sessionInboxDao.countCancelledUserMessages(StringUtils.trim(sessionId));
    }

    private void publishChanged(String sessionId) {
        if (eventPublisher == null || StringUtils.isBlank(sessionId)) {
            return;
        }
        eventPublisher.publishEvent(new SessionInboxChangedEvent(sessionId.trim()));
    }

    private static SessionInboxPO toPo(SessionInboxItem item) {
        SessionInboxPO row = new SessionInboxPO();
        row.setSessionId(StringUtils.trim(item.getSessionId()));
        row.setKind(StringUtils.trim(item.getKind()));
        row.setVisibility(StringUtils.trim(item.getVisibility()));
        row.setState(StringUtils.defaultIfBlank(item.getState(), SessionInboxItem.STATE_PENDING));
        row.setIdempotencyKey(StringUtils.trim(item.getIdempotencyKey()));
        row.setPayloadJson(item.getPayloadJson());
        row.setSourceRunId(StringUtils.trimToNull(item.getSourceRunId()));
        row.setAttemptCount(item.getAttemptCount() == null ? 0 : item.getAttemptCount());
        row.setNextAttemptAtMs(item.getNextAttemptAtMs());
        row.setLastAttemptAtMs(item.getLastAttemptAtMs());
        row.setLastErrorCode(StringUtils.trimToNull(item.getLastErrorCode()));
        row.setLastErrorMsg(StringUtils.trimToNull(item.getLastErrorMsg()));
        row.setCreatedAtMs(item.getCreatedAtMs() == null
                ? System.currentTimeMillis() : item.getCreatedAtMs());
        return row;
    }

    private static SessionInboxItem toDomain(SessionInboxPO row) {
        if (row == null) {
            return null;
        }
        return SessionInboxItem.builder()
                .id(row.getId())
                .sessionId(row.getSessionId())
                .kind(row.getKind())
                .visibility(row.getVisibility())
                .state(row.getState())
                .idempotencyKey(row.getIdempotencyKey())
                .payloadJson(row.getPayloadJson())
                .sourceRunId(row.getSourceRunId())
                .claimedByRunId(row.getClaimedByRunId())
                .leaseUntilMs(row.getLeaseUntilMs())
                .attemptCount(row.getAttemptCount())
                .nextAttemptAtMs(row.getNextAttemptAtMs())
                .lastAttemptAtMs(row.getLastAttemptAtMs())
                .lastErrorCode(row.getLastErrorCode())
                .lastErrorMsg(row.getLastErrorMsg())
                .createdAtMs(row.getCreatedAtMs())
                .deliveredAtMs(row.getDeliveredAtMs())
                .build();
    }
}
