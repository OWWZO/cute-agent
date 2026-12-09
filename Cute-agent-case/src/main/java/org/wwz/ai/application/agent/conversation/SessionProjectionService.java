package org.wwz.ai.application.agent.conversation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.RunCursor;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 会话展示投影服务（方案 A：服务端内存组装，不落库）。
 *
 * <p>两种来源共用同一份 {@link SessionProjection}：</p>
 * <ul>
 *   <li>冷路径：从 Execution Ledger 读取最近若干 run 的回放；</li>
 *   <li>实时路径：从 run 启动起订阅会话事件，按同一套映射写入同一份行集合。</li>
 * </ul>
 *
 * <p>投影可丢弃、可重建，不构成第二套业务真相。鉴权由调用方在进入本服务前完成，
 * 与 {@code ConversationSessionBootstrapApplicationService} 的分层一致。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionProjectionService {

    private static final int DEFAULT_TAIL_RUNS = 8;
    /**
     * 主会话首屏一次性覆盖已加载历史时，允许请求到 100 个 run。
     * 超过上限的会话仍返回 {@code hasOlder=true}，由前端回退旧链，不做截断展示。
     */
    private static final int MAX_TAIL_RUNS = 100;
    private static final int CACHE_LIMIT = 32;
    private static final String RESUME_REQUEST_ID_PREFIX = "resume_";

    private final ExecutionLedgerQueryService executionLedgerQueryService;
    private final ConversationHistoryReplayService conversationHistoryReplayService;
    private final AgentSessionEventBus agentSessionEventBus;

    private final Map<String, SessionProjection> coldCache =
            new LinkedHashMap<>(CACHE_LIMIT, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SessionProjection> eldest) {
                    return size() > CACHE_LIMIT;
                }
            };

    private final ConcurrentHashMap<String, LiveSession> liveSessions = new ConcurrentHashMap<>();

    public ConversationSnapshot querySnapshot(String sessionId, Integer tailRuns) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            return live.projection.snapshot();
        }
        return coldProjection(sessionId, tailRuns).snapshot();
    }

    /**
     * 读取比游标更早的一页 run，供“加载更早记录”使用。
     *
     * <p>返回的 rows 只包含更早的 run，调用方必须按 rowId 合并，不能把整页
     * 当成快照替换当前会话。分页边界会向前扩展到 turn 起点，保证续跑 run
     * 不会跨页后丢掉用户输入或轮次头。</p>
     */
    public ConversationSnapshot queryOlderSnapshot(String sessionId,
                                                   String beforeCursor,
                                                   Integer tailRuns) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        if (StringUtils.isBlank(beforeCursor)) {
            throw new IllegalArgumentException("缺少更早记录的游标");
        }
        RunCursor cursor;
        try {
            cursor = RunCursor.decode(beforeCursor);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("更早记录的游标无效");
        }
        if (!cursor.matchesSession(sessionId)) {
            throw new IllegalArgumentException("游标不属于当前会话");
        }
        int limit = normalizeTailRuns(tailRuns);
        List<DialogueRunView> page = new ArrayList<>(
                executionLedgerQueryService.querySessionRunsBefore(sessionId, cursor, limit));
        if (page.isEmpty()) {
            return emptyProjection(sessionId).snapshot();
        }
        page = expandToTurnStart(sessionId, page);
        DialogueRunView latest = page.get(page.size() - 1);
        return build(
                sessionId,
                page,
                hasOlderBefore(sessionId, page.get(0)),
                latest
        ).snapshot();
    }

    /**
     * 确保该会话有活投影。run 启动时由 {@code SessionProjectionRegistry} 调用，
     * 这样客户端晚于 run 连接也不会丢掉开头几帧。
     */
    public void ensureLive(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return;
        }
        liveFor(sessionId);
    }

    /**
     * HITL 结算（回答/批准/完成）后把同一行刷新成终态并推给所有在线连接。
     *
     * <p>结算只写业务表，不会产生新的 run 事件；不主动补这一帧，客户端就会
     * 一直停在“等待确认”，只有手动刷新才正确。没有活投影时直接跳过——
     * 冷回放本身就会从业务表读到终态。</p>
     */
    public void settleHitl(String sessionId, String identity, Map<String, Object> patch) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(identity)) {
            return;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live == null) {
            return;
        }
        live.settleHitl(identity, patch);
    }

    /**
     * 打开一个观察连接：先 {@code hello}，再完整快照，之后只推增量。
     *
     * <p>增量在快照发送完成前按连接缓冲；快照的 {@code seq} 与增量序号同源，
     * 客户端只应用 {@code seq > 本地 seq} 的增量即可。</p>
     */
    public AutoCloseable openStream(String sessionId,
                                    Integer tailRuns,
                                    Consumer<ConversationFrame> sink) {
        LiveSession session = liveFor(sessionId, tailRuns);
        Sink target = new Sink(sink);
        session.sinks.add(target);

        target.accept(helloFrame(session));
        target.accept(snapshotFrame(session));
        target.flush();
        log.debug("会话行观察流已打开: sessionId={} logEpoch={} rows={} sinks={}",
                sessionId, session.projection.logEpoch(), session.projection.rows().size(),
                session.sinks.size());

        return () -> {
            session.sinks.remove(target);
            teardownIfIdle(sessionId, session);
        };
    }

    private LiveSession liveFor(String sessionId) {
        return liveFor(sessionId, null);
    }

    private LiveSession liveFor(String sessionId, Integer tailRuns) {
        int limit = normalizeTailRuns(tailRuns);
        return liveSessions.compute(sessionId, (id, existing) -> {
            if (existing == null) {
                return startLive(id, limit);
            }
            if (!existing.completed) {
                return existing;
            }
            if (existing.sinks.isEmpty()) {
                closeQuietly(existing);
                return startLive(id, limit);
            }
            // 上一个 run 结束时事件总线会关闭订阅，但客户端连接仍在。
            // 新 run 到来必须重订阅，否则界面会停在上一轮，直到用户手动刷新。
            existing.resume();
            return existing;
        });
    }

    private LiveSession startLive(String sessionId, int tailRuns) {
        SessionProjection projection = coldProjection(sessionId, tailRuns);
        log.debug("会话行活投影创建: sessionId={} rows={} tailRuns={}",
                sessionId, projection.rows().size(), tailRuns);
        ConversationLiveProjector projector = new ConversationLiveProjector(
                sessionId,
                projection,
                executionLedgerQueryService::queryRunPrompt
        );
        LiveSession session = new LiveSession(sessionId, projection, projector);
        try {
            session.subscription = agentSessionEventBus.subscribe(
                    sessionId,
                    session::onFrame,
                    () -> {
                        session.completed = true;
                        teardownIfIdle(sessionId, session);
                    }
            );
        } catch (RuntimeException e) {
            log.warn("会话投影订阅失败，退化为只读快照: sessionId={}", sessionId, e);
        }
        session.finishStartup();
        return session;
    }

    private void teardownIfIdle(String sessionId, LiveSession session) {
        if (session == null || !session.sinks.isEmpty()) {
            return;
        }
        if (!liveSessions.remove(sessionId, session)) {
            return;
        }
        closeQuietly(session);
    }

    private void closeQuietly(LiveSession session) {
        try {
            if (session.subscription != null) {
                session.subscription.close();
            }
        } catch (Exception e) {
            log.debug("关闭会话投影订阅失败: sessionId={}", session.sessionId, e);
        }
    }

    private ConversationFrame helloFrame(LiveSession session) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("connectionId", java.util.UUID.randomUUID().toString());
        payload.put("heartbeatMillis", 10_000L);
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_HELLO)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId(session.sessionId)
                .logEpoch(session.projection.logEpoch())
                .seq(session.projection.seq())
                .sentAt(java.time.Instant.now().toString())
                .payload(payload)
                .build();
    }

    private ConversationFrame snapshotFrame(LiveSession session) {
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_SNAPSHOT)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId(session.sessionId)
                .logEpoch(session.projection.logEpoch())
                .seq(session.projection.seq())
                .sentAt(java.time.Instant.now().toString())
                .payload(session.projection.snapshot())
                .build();
    }

    private SessionProjection coldProjection(String sessionId, Integer tailRuns) {
        int limit = normalizeTailRuns(tailRuns);
        List<DialogueRunView> runs = executionLedgerQueryService
                .queryRecentSessionRuns(sessionId, limit);
        if (runs.isEmpty()) {
            return emptyProjection(sessionId);
        }

        List<DialogueRunView> tail = new ArrayList<>(runs);
        // 查询是 create_time DESC；展示必须按时间正序。
        java.util.Collections.reverse(tail);
        tail = expandToTurnStart(sessionId, tail);
        boolean hasOlder = hasOlderBefore(sessionId, tail.get(0));

        DialogueRunView latest = tail.get(tail.size() - 1);
        String cacheKey = sessionId + "|" + latest.getRequestId() + "|" + hasOlder + "|" + limit;
        SessionProjection cached = lookup(cacheKey);
        if (cached != null) {
            return cached;
        }
        SessionProjection projection = build(sessionId, tail, hasOlder, latest);
        if (ConversationRowStatus.fromRunStatus(latest.getStatus()).terminal()) {
            store(cacheKey, projection);
        }
        return projection;
    }

    private SessionProjection build(String sessionId,
                                    List<DialogueRunView> runs,
                                    boolean hasOlder,
                                    DialogueRunView latest) {
        long startedAt = System.nanoTime();
        List<ConversationRow> rows = new ArrayList<>();
        String currentTurnId = null;
        List<String> currentTurnRunIds = new ArrayList<>();
        DialogueRunView currentTurnRun = null;
        Map<String, ConversationRunReplay> replayByRequestId = loadRunReplays(runs);

        for (DialogueRunView run : runs) {
            boolean continuation = isContinuation(run) && currentTurnId != null;
            if (!continuation) {
                if (currentTurnId != null) {
                    rows.addAll(turnHeaderRows(currentTurnRun, currentTurnId, currentTurnRunIds));
                }
                currentTurnId = run.getRequestId();
                currentTurnRunIds = new ArrayList<>();
                currentTurnRun = run;
            }
            currentTurnRunIds.add(run.getRequestId());
            rows.addAll(runRows(run, currentTurnId, replayByRequestId));
        }
        if (currentTurnId != null) {
            rows.addAll(turnHeaderRows(currentTurnRun, currentTurnId, currentTurnRunIds));
        }

        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
        if (elapsedMs >= 500) {
            log.warn("会话行投影构建较慢: sessionId={} runCount={} rowCount={} elapsedMs={}",
                    sessionId, runs.size(), rows.size(), elapsedMs);
        }
        return SessionProjection.rebuild(
                sessionId,
                rows,
                hasOlder,
                ConversationRowStatus.fromRunStatus(latest.getStatus()),
                latest.getRequestId(),
                hasOlder && !runs.isEmpty() ? RunCursor.from(runs.get(0)).encode() : null
        );
    }

    /**
     * 分页边界落在续跑 run 上时，向前补齐到 turn 起点。
     *
     * <p>否则同一轮会被拆成“更早页的提问 + 当前页的续跑”，轮次头和用户输入
     * 会落到错误的页。续跑 run 很少连续出现，这里按批向前扫，最多 20 批。</p>
     */
    private List<DialogueRunView> expandToTurnStart(String sessionId,
                                                    List<DialogueRunView> runsAsc) {
        if (runsAsc == null || runsAsc.isEmpty()) {
            return runsAsc == null ? List.of() : runsAsc;
        }
        List<DialogueRunView> page = new ArrayList<>(runsAsc);
        int guard = 0;
        while (isContinuation(page.get(0)) && guard++ < 20) {
            List<DialogueRunView> previous = executionLedgerQueryService
                    .querySessionRunsBefore(sessionId, RunCursor.from(page.get(0)), 20);
            if (previous == null || previous.isEmpty()) {
                break;
            }
            int turnStart = previous.size() - 1;
            while (turnStart >= 0 && isContinuation(previous.get(turnStart))) {
                turnStart--;
            }
            if (turnStart < 0) {
                page.addAll(0, previous);
                continue;
            }
            page.addAll(0, previous.subList(turnStart, previous.size()));
            break;
        }
        return page;
    }

    private boolean hasOlderBefore(String sessionId, DialogueRunView run) {
        if (run == null) {
            return false;
        }
        List<DialogueRunView> older = executionLedgerQueryService
                .querySessionRunsBefore(sessionId, RunCursor.from(run), 1);
        return older != null && !older.isEmpty();
    }

    private Map<String, ConversationRunReplay> loadRunReplays(List<DialogueRunView> runs) {
        try {
            Map<String, ConversationRunReplay> replays =
                    conversationHistoryReplayService.queryRunReplaysForRows(runs);
            return replays == null ? Map.of() : replays;
        } catch (RuntimeException e) {
            log.warn("会话投影批量读取 run 回放失败，退化为逐 run: runCount={}",
                    runs == null ? 0 : runs.size(), e);
            return Map.of();
        }
    }

    private List<ConversationRow> runRows(DialogueRunView run,
                                          String turnId,
                                          Map<String, ConversationRunReplay> replayByRequestId) {
        if (run == null || StringUtils.isBlank(run.getRequestId())) {
            return List.of();
        }
        ConversationRunReplay replay = replayByRequestId.get(run.getRequestId());
        if (replay == null) {
            replay = queryRunReplaySafely(run);
        }
        List<TimelineItemView> items = replay == null ? List.of() : replay.getTimelineItems();
        try {
            return ConversationRowMapper.mapRun(turnId, run, items);
        } catch (RuntimeException e) {
            // 单 run 的展示映射失败只丢这个 run，不能让整个会话快照/SSE 500。
            log.warn("会话投影映射 run 失败，跳过该 run: sessionId={} requestId={}",
                    run.getSessionId(), run.getRequestId(), e);
            return List.of();
        }
    }

    private ConversationRunReplay queryRunReplaySafely(DialogueRunView run) {
        try {
            return conversationHistoryReplayService.queryRunReplay(run.getRequestId());
        } catch (RuntimeException e) {
            log.warn("会话投影读取 run 回放失败，跳过该 run: sessionId={} requestId={}",
                    run.getSessionId(), run.getRequestId(), e);
            return null;
        }
    }

    /**
     * 每个用户可见轮次一行 turnHeader + 一行 userInput。
     * 续跑 run 共享同一 turnId，因此不会重复生成用户输入。
     */
    private List<ConversationRow> turnHeaderRows(DialogueRunView turnRun,
                                                 String turnId,
                                                 List<String> runIds) {
        if (turnRun == null || StringUtils.isBlank(turnId)) {
            return List.of();
        }
        long base = orderBase(turnRun);
        LocalDateTime turnTime = turnRun.getStartedAt() != null
                ? turnRun.getStartedAt()
                : turnRun.getCreateTime();
        String timestamp = iso(turnTime);
        String query = StringUtils.defaultString(turnRun.getQueryText());

        Map<String, Object> headerPayload = new LinkedHashMap<>();
        headerPayload.put("title", title(query));
        headerPayload.put("startedAt", timestamp);
        headerPayload.put("status", ConversationRowStatus.fromRunStatus(turnRun.getStatus()).wireValue());
        headerPayload.put("runKind", ExecutionLedgerConstants.resolveRunKind(
                turnRun.getTriggerSource(), query));
        headerPayload.put("runIds", List.copyOf(runIds));
        if (turnRun.getDurationMs() != null) {
            headerPayload.put("durationMs", turnRun.getDurationMs());
        }

        Map<String, Object> inputPayload = new LinkedHashMap<>();
        inputPayload.put("text", query);
        inputPayload.put("attachments", inputAttachments(turnRun));
        inputPayload.put("accepted", true);

        ConversationRowStatus turnStatus =
                ConversationRowStatus.fromRunStatus(turnRun.getStatus());
        List<ConversationRow> rows = new ArrayList<>(2);
        rows.add(row("turn:" + turnId + ":header", turnRun, turnId,
                ConversationRowKind.TURN_HEADER, base - 2, headerPayload, timestamp, turnStatus));
        if (StringUtils.isNotBlank(query)) {
            rows.add(row("turn:" + turnId, turnRun, turnId, ConversationRowKind.USER_INPUT,
                    base - 1, inputPayload, timestamp, ConversationRowStatus.COMPLETED));
        }
        return rows;
    }

    /**
     * 用户上传附件属于 run 的 input artifact，直接投影到 userInput 行；
     * 输出产物仍由工具/产物行表达，避免同一文件出现两张卡。
     */
    private List<Map<String, Object>> inputAttachments(DialogueRunView run) {
        if (run.getArtifactSummaries() == null || run.getArtifactSummaries().isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> attachments = new ArrayList<>();
        for (ArtifactView artifact : run.getArtifactSummaries()) {
            if (!ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT.equals(artifact.getArtifactRole())
                    || !ExecutionLedgerConstants.VISIBILITY_VISIBLE.equals(artifact.getVisibility())) {
                continue;
            }
            Map<String, Object> attachment = new LinkedHashMap<>();
            attachment.put("id", artifact.getId());
            attachment.put("name", StringUtils.defaultIfBlank(
                    artifact.getFileName(), StringUtils.defaultString(artifact.getSourceName())));
            attachment.put("url", StringUtils.defaultString(artifact.getDownloadUrl()));
            attachment.put("previewUrl", StringUtils.defaultString(artifact.getPreviewUrl()));
            attachment.put("downloadUrl", StringUtils.defaultString(artifact.getDownloadUrl()));
            attachment.put("type", StringUtils.defaultString(artifact.getMimeType()));
            attachment.put("size", artifact.getFileSize() == null ? 0L : artifact.getFileSize());
            attachment.put("relativePath", StringUtils.defaultString(artifact.getStorageKey()));
            attachments.add(attachment);
        }
        return attachments;
    }

    private ConversationRow row(String rowId,
                                DialogueRunView run,
                                String turnId,
                                ConversationRowKind kind,
                                long orderKey,
                                Map<String, Object> payload,
                                String timestamp,
                                ConversationRowStatus status) {
        return ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId(rowId)
                .entityId(rowId)
                .sessionId(run.getSessionId())
                .runId(run.getRequestId())
                .turnId(turnId)
                .kind(kind)
                .status(status)
                .orderKey(orderKey)
                .createdAt(timestamp)
                .updatedAt(timestamp)
                .payload(payload)
                .build();
    }

    private SessionProjection emptyProjection(String sessionId) {
        DialogueSessionView session = executionLedgerQueryService.querySession(sessionId);
        return SessionProjection.rebuild(
                sessionId,
                List.of(),
                false,
                session == null
                        ? ConversationRowStatus.COMPLETED
                        : ConversationRowStatus.fromRunStatus(session.getStatus()),
                session == null ? null : session.getLatestRequestId()
        );
    }

    private long orderBase(DialogueRunView run) {
        Long id = run == null ? null : run.getId();
        if (id != null && id > 0 && id < Long.MAX_VALUE / ConversationRowMapper.ORDER_KEY_RUN_WIDTH) {
            return id * ConversationRowMapper.ORDER_KEY_RUN_WIDTH;
        }
        LocalDateTime startedAt = run == null ? null : run.getStartedAt();
        return startedAt == null ? 0L : startedAt.toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
    }

    private boolean isContinuation(DialogueRunView run) {
        return run != null && StringUtils.startsWith(run.getRequestId(), RESUME_REQUEST_ID_PREFIX);
    }

    private SessionProjection lookup(String cacheKey) {
        synchronized (coldCache) {
            return coldCache.get(cacheKey);
        }
    }

    private void store(String cacheKey, SessionProjection projection) {
        synchronized (coldCache) {
            coldCache.put(cacheKey, projection);
        }
    }

    private int normalizeTailRuns(Integer tailRuns) {
        if (tailRuns == null || tailRuns <= 0) {
            return DEFAULT_TAIL_RUNS;
        }
        return Math.min(tailRuns, MAX_TAIL_RUNS);
    }

    private String title(String query) {
        String text = StringUtils.trimToEmpty(query).replaceAll("\\s+", " ");
        if (text.isEmpty()) {
            return "新一轮";
        }
        return text.length() <= 40 ? text : text.substring(0, 40) + "…";
    }

    private String iso(LocalDateTime time) {
        return ConversationRowWireTime.iso(time);
    }

    /**
     * 单条观察连接。快照发出前先缓冲增量，避免客户端先收到增量再收到快照。
     */
    private static final class Sink implements Consumer<ConversationFrame> {

        private final Consumer<ConversationFrame> target;
        private final List<ConversationFrame> pending = new ArrayList<>();
        private boolean live;

        private Sink(Consumer<ConversationFrame> target) {
            this.target = target;
        }

        @Override
        public synchronized void accept(ConversationFrame frame) {
            if (!live) {
                pending.add(frame);
                return;
            }
            target.accept(frame);
        }

        synchronized void flush() {
            for (ConversationFrame frame : pending) {
                target.accept(frame);
            }
            pending.clear();
            live = true;
        }
    }

    /**
     * 一个会话的活投影：订阅、缓冲启动期帧、向所有连接广播增量。
     */
    private final class LiveSession {

        private final String sessionId;
        private final SessionProjection projection;
        private final ConversationLiveProjector projector;
        private final CopyOnWriteArrayList<Consumer<ConversationFrame>> sinks =
                new CopyOnWriteArrayList<>();
        private final Object startupLock = new Object();
        private final List<AgentSessionStreamFrame> startupBuffer = new ArrayList<>();
        private boolean startupDone;
        private volatile boolean completed;
        private AutoCloseable subscription;

        private LiveSession(String sessionId,
                            SessionProjection projection,
                            ConversationLiveProjector projector) {
            this.sessionId = sessionId;
            this.projection = projection;
            this.projector = projector;
        }

        private void onFrame(AgentSessionStreamFrame frame) {
            synchronized (startupLock) {
                if (!startupDone) {
                    startupBuffer.add(frame);
                    return;
                }
            }
            apply(frame);
        }

        private void finishStartup() {
            while (true) {
                List<AgentSessionStreamFrame> batch;
                synchronized (startupLock) {
                    if (startupBuffer.isEmpty()) {
                        startupDone = true;
                        return;
                    }
                    batch = new ArrayList<>(startupBuffer);
                    startupBuffer.clear();
                }
                batch.forEach(this::apply);
            }
        }

        /**
         * 复用已存在的投影与客户端连接，只重建事件订阅。
         *
         * <p>run 之间的空闲期订阅会被总线 complete 掉；如果这里不恢复，
         * 同一会话的下一轮（尤其是子 Agent 续聊）不会再有任何实时行。</p>
         */
        private void resume() {
            synchronized (startupLock) {
                completed = false;
                startupDone = false;
                startupBuffer.clear();
            }
            closeQuietly(this);
            try {
                subscription = agentSessionEventBus.subscribe(
                        sessionId,
                        this::onFrame,
                        () -> {
                            completed = true;
                            teardownIfIdle(sessionId, this);
                        }
                );
            } catch (RuntimeException e) {
                log.warn("会话投影恢复订阅失败，保留只读快照: sessionId={}", sessionId, e);
            }
            finishStartup();
        }

        private void apply(AgentSessionStreamFrame frame) {
            List<ConversationDelta> deltas;
            try {
                deltas = projector.onFrame(frame);
            } catch (RuntimeException e) {
                log.warn("会话投影应用实时帧失败: sessionId={}", sessionId, e);
                return;
            }
            broadcast(deltas);
        }

        private void settleHitl(String identity, Map<String, Object> patch) {
            broadcast(projection.settleHitl(identity, patch));
        }

        private void broadcast(List<ConversationDelta> deltas) {
            for (ConversationDelta delta : deltas) {
                ConversationFrame out = ConversationFrame.builder()
                        .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                        .frameType(ConversationFrame.FRAME_DELTA)
                        .topic(ConversationFrame.TOPIC_CONVERSATION)
                        .sessionId(sessionId)
                        .logEpoch(projection.logEpoch())
                        .seq(projection.nextSeq())
                        .sentAt(java.time.Instant.now().toString())
                        .payload(delta)
                        .build();
                for (Consumer<ConversationFrame> sink : sinks) {
                    try {
                        sink.accept(out);
                    } catch (RuntimeException e) {
                        log.debug("会话投影推送失败: sessionId={}", sessionId, e);
                    }
                }
            }
        }
    }
}
