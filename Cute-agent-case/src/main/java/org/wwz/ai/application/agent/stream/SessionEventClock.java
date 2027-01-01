package org.wwz.ai.application.agent.stream;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 会话内单一 SSE 坐标：流帧 eventSeq 与会话行增量 seq 共用同一时钟发号，
 * 断线水位 last_event_seq 与 baseSeq 是同一个数，不再双序号。
 *
 * <p>重启不重号：占号按块预留——首次越过预留边界时先把
 * {@code seq + BLOCK} 高水位落库再发号，崩溃重启从落库水位继续，
 * 只跳号不重号。durable 帧的 persist 仍回写精确水位。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionEventClock {

    static final long RESERVE_BLOCK = 1024L;

    private final ConcurrentHashMap<String, AtomicLong> bySession = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> reservedUntil = new ConcurrentHashMap<>();
    private final IExecutionLedgerReadRepository executionLedgerReadRepository;
    private final IExecutionLedgerWriteRepository executionLedgerWriteRepository;

    public long next(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return 0L;
        }
        String key = sessionId.trim();
        long seq = counter(key).incrementAndGet();
        AtomicLong reserved = reservedUntil.computeIfAbsent(key, k -> new AtomicLong(0L));
        if (seq > reserved.get()) {
            long until = seq + RESERVE_BLOCK;
            if (reserved.compareAndSet(reserved.get(), until)) {
                persist(key, until);
            }
        }
        return seq;
    }

    /** 当前已发最大序号（未发过号时为落库水位），不占号。 */
    public long current(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return 0L;
        }
        return counter(sessionId.trim()).get();
    }

    public void persist(String sessionId, long eventSeq) {
        if (StringUtils.isBlank(sessionId) || eventSeq <= 0) {
            return;
        }
        try {
            executionLedgerWriteRepository.bumpSessionEventSeq(sessionId.trim(), eventSeq);
        } catch (RuntimeException e) {
            log.warn("persist session event_seq failed sessionId={} seq={}", sessionId, eventSeq, e);
        }
    }

    private AtomicLong counter(String sessionId) {
        return bySession.computeIfAbsent(sessionId, this::loadWatermark);
    }

    private AtomicLong loadWatermark(String sessionId) {
        try {
            DialogueSession session = executionLedgerReadRepository.querySessionEntity(sessionId);
            long watermark = session == null || session.getEventSeq() == null ? 0L : session.getEventSeq();
            return new AtomicLong(Math.max(watermark, 0L));
        } catch (RuntimeException e) {
            log.warn("load session event_seq failed sessionId={}", sessionId, e);
            return new AtomicLong(0L);
        }
    }
}
