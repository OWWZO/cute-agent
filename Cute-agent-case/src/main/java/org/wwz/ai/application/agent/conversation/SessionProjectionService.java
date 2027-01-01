package org.wwz.ai.application.agent.conversation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.application.agent.stream.SessionEventClock;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.TurnOrigin;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.RunCursor;
import org.wwz.ai.domain.agent.ledger.replay.ArtifactRelativePath;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.ledger.timeline.StreamPayloadResolver;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxChangedEvent;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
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
    private static final int QUEUE_LIMIT = 50;
    private static final int QUEUE_PREVIEW_CHARS = 80;
    /** 补子 Agent 派发卡时最多扫描的会话树节点数，避免异常数据拖慢首屏。 */
    private static final int MAX_SUBAGENT_SESSION_SCAN = 200;
    /**
     * 最后一个观察连接断开后活投影的保留宽限。断线重连携水位回来时，
     * 投影与增量日志还在才能补增量；立即拆掉就只剩换纪元全量快照。
     * 宽限内订阅继续收帧记日志，超期或空闲会话过多时才真正拆解。
     */
    static final long DEFAULT_RESUME_RETENTION_MILLIS = 120_000L;
    /** 同时保留的空闲活投影上限，超出时最久未用的先拆。 */
    private static final int MAX_RETAINED_IDLE_SESSIONS = 32;
    private static final ScheduledExecutorService RETENTION_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "conversation-resume-retention");
                thread.setDaemon(true);
                return thread;
            });
    /** 出帧前合并窗默认长度（毫秒），可用系统属性或 setter 调整。 */
    static final long DEFAULT_COALESCE_FLUSH_MILLIS = 30L;
    /** 合并窗内未发增量条数上限，超限立即 flush，不无限攒。 */
    private static final int MAX_COALESCE_PENDING = 512;
    private static final ScheduledExecutorService COALESCE_SCHEDULER =
            Executors.newScheduledThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "conversation-coalesce-flush");
                thread.setDaemon(true);
                return thread;
            });
    /** 单连接待发帧数上限，超限标记 resync 以快照收口，不无限积压。 */
    static final int DEFAULT_SINK_MAX_PENDING_FRAMES = 512;
    /** 单连接待发估算字节上限，与条数上限双限。 */
    static final long DEFAULT_SINK_MAX_PENDING_BYTES = 4L * 1024 * 1024;
    private static final java.util.concurrent.ExecutorService SINK_DRAIN_EXECUTOR =
            Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "conversation-sink-drain");
                thread.setDaemon(true);
                return thread;
            });

    private final ExecutionLedgerQueryService executionLedgerQueryService;
    private final ConversationHistoryReplayService conversationHistoryReplayService;
    private final AgentSessionEventBus agentSessionEventBus;

    @Autowired(required = false)
    private SessionInboxPort sessionInboxPort;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private SubagentDirectoryApplicationService subagentDirectoryApplicationService;

    /** 单一 SSE 坐标时钟：增量 seq 与流帧 eventSeq 同源发号。 */
    @Autowired(required = false)
    private SessionEventClock sessionEventClock;

    /** 把投影绑定到会话时钟，种子为落库水位，重启/重建不重号。 */
    private SessionProjection bindClock(String sessionId, SessionProjection projection) {
        if (sessionEventClock != null && projection != null) {
            projection.bindSeqAllocator(sessionEventClock.current(sessionId),
                    () -> sessionEventClock.next(sessionId));
        }
        return projection;
    }

    private final Map<String, SessionProjection> coldCache =
            new LinkedHashMap<>(CACHE_LIMIT, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SessionProjection> eldest) {
                    return size() > CACHE_LIMIT;
                }
            };

    private final ConcurrentHashMap<String, LiveSession> liveSessions = new ConcurrentHashMap<>();

    /** 断线保留宽限（毫秒）；测试可调小验证超期拆解。 */
    private volatile long resumeRetentionMillis = DEFAULT_RESUME_RETENTION_MILLIS;

    void setResumeRetentionMillis(long millis) {
        this.resumeRetentionMillis = Math.max(0, millis);
    }

    /** 合并窗长度（毫秒）：流式增量先攒窗合并再下发，终态/审批不攒。 */
    private volatile long coalesceFlushMillis = Long.getLong(
            "cute.conversation.coalesceFlushMillis", DEFAULT_COALESCE_FLUSH_MILLIS);

    void setCoalesceFlushMillis(long millis) {
        this.coalesceFlushMillis = Math.max(0, millis);
    }

    private volatile int sinkMaxPendingFrames = DEFAULT_SINK_MAX_PENDING_FRAMES;
    private volatile long sinkMaxPendingBytes = DEFAULT_SINK_MAX_PENDING_BYTES;

    void setSinkPendingLimits(int maxFrames, long maxBytes) {
        this.sinkMaxPendingFrames = Math.max(1, maxFrames);
        this.sinkMaxPendingBytes = Math.max(1, maxBytes);
    }

    public ConversationSnapshot querySnapshot(String sessionId, Integer tailRuns) {
        return querySnapshot(sessionId, tailRuns, null);
    }

    /**
     * 读取展示行快照。
     *
     * @param detail {@code summary} 只返回轮头、用户输入、最终答复和产物；
     *               运行中的轮次仍返回全量，避免流式正文缺失。空值等同 full。
     */
    public ConversationSnapshot querySnapshot(String sessionId,
                                              Integer tailRuns,
                                              String detail) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        boolean summary = StringUtils.equalsIgnoreCase("summary", StringUtils.trim(detail));
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            ProjectionResumeDecider.Decision decision = ProjectionResumeDecider.decide(
                    true, live.projection.rows().isEmpty(), live.completed);
            if (decision.action() == ProjectionResumeDecider.Action.RESYNC_LIVE) {
                // run 启动时活投影可能先于账本行创建，若之后没有等到任何实时帧，
                // 它会一直是一份空投影；刷新时不能再把这份空投影当成会话真相。
                live.resyncFromLedger(tailRuns, decision.reason());
            }
            // 快照行已含合并窗内增量的效果，先 flush 使 seq 与行一致，
            // 否则客户端拿到快照后还会收到同一段 appendText 重复拼接。
            live.flushPendingDeltas();
            return withDetail(live.projection.snapshot(), summary);
        }
        return withDetail(coldProjection(sessionId, tailRuns).snapshot(), summary);
    }

    /**
     * 按轮读取完整轨迹：首屏 summary 之后，前端展开某一轮时补齐该轮的所有行。
     *
     * <p>仍然复用同一份投影和同一套 rowId，客户端按 rowId 合并即可，
     * 不需要第二套“轨迹”协议。</p>
     */
    public ConversationSnapshot queryTurnRows(String sessionId, String turnId) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(turnId)) {
            return null;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            live.flushPendingDeltas();
        }
        ConversationSnapshot snapshot = live != null
                ? live.projection.snapshot()
                : coldProjection(sessionId, null).snapshot();
        List<ConversationRow> rows = snapshot.getRows().stream()
                .filter(row -> StringUtils.equals(turnId, row.getTurnId()))
                .toList();
        if (!rows.isEmpty()) {
            snapshot.setRows(rows);
            snapshot.setHasOlder(false);
            snapshot.setOldestCursor(null);
            return snapshot;
        }

        // 更早分页加载进来的轮次不在最近窗口里：按 run 顺序定位该轮，
        // 只重建这一轮，避免把整个会话重新回放一遍。
        List<DialogueRunView> turnRuns = findTurnRuns(sessionId, turnId);
        if (turnRuns.isEmpty()) {
            return null;
        }
        DialogueRunView latest = turnRuns.get(turnRuns.size() - 1);
        ConversationSnapshot rebuilt = build(sessionId, turnRuns, false, latest).snapshot();
        rebuilt.setRows(rebuilt.getRows().stream()
                .filter(row -> StringUtils.equals(turnId, row.getTurnId()))
                .toList());
        rebuilt.setHasOlder(false);
        rebuilt.setOldestCursor(null);
        return rebuilt;
    }

    /**
     * 只读回放专用：绕过活投影与冷缓存，从账本重建指定轮次。
     *
     * <p>回放必须看到稳定落库事实，不能读到运行中的临时内存投影；同时只保留
     * 当前轮次的行，避免把其他轮次或整会话状态带入回放。</p>
     */
    public ConversationSnapshot queryTurnRowsCold(String sessionId, String turnId) {
        if (StringUtils.isBlank(sessionId) || StringUtils.isBlank(turnId)) {
            return null;
        }
        List<DialogueRunView> turnRuns = findTurnRuns(sessionId, turnId);
        if (turnRuns.isEmpty()) {
            return null;
        }
        DialogueRunView latest = turnRuns.get(turnRuns.size() - 1);
        ConversationSnapshot snapshot = build(sessionId, turnRuns, false, latest).snapshot();
        List<ConversationRow> rows = snapshot.getRows().stream()
                .filter(row -> StringUtils.equals(turnId, row.getTurnId()))
                .toList();
        if (rows.isEmpty()) {
            return null;
        }
        snapshot.setRows(rows);
        snapshot.setHasOlder(false);
        snapshot.setOldestCursor(null);
        snapshot.setState(ConversationSessionState.fromRows(rows, snapshot.getStatus()));
        return snapshot;
    }

    /**
     * 只读回放专用：按 run 的 requestId 定位所属用户轮次，再冷读整轮。
     */
    public ConversationSnapshot queryTurnRowsByRequestCold(String sessionId,
                                                           String requestId) {
        String turnId = resolveTurnIdForRequest(sessionId, requestId);
        return turnId == null ? null : queryTurnRowsCold(sessionId, turnId);
    }

    /**
     * 解析指定 requestId 所属的用户轮次。
     *
     * <p>正常数据直接按 requestId 读取 run 摘要并取 turnId；只有历史数据缺少
     * turnId 时才回退到有界扫描，避免长会话定位早期轮次时重复翻页。</p>
     */
    public String resolveTurnIdForRequest(String sessionId, String requestId) {
        if (StringUtils.isAnyBlank(sessionId, requestId)) {
            return null;
        }
        DialogueRunView run = executionLedgerQueryService.queryRunSummary(requestId);
        if (run == null || !StringUtils.equals(sessionId, run.getSessionId())) {
            return null;
        }
        String turnId = StringUtils.trimToNull(run.getTurnId());
        if (turnId != null) {
            return turnId;
        }
        return resolveLegacyTurnIdForRequest(sessionId, requestId);
    }

    private String resolveLegacyTurnIdForRequest(String sessionId, String requestId) {
        final int pageSize = 200;
        final int maxRuns = 5_000;
        String currentTurnId = null;
        for (int offset = 0; offset < maxRuns; offset += pageSize) {
            List<DialogueRunView> page =
                    executionLedgerQueryService.querySessionRuns(sessionId, offset, pageSize);
            if (page == null || page.isEmpty()) {
                break;
            }
            for (DialogueRunView run : page) {
                currentTurnId = resolveTurnId(run, currentTurnId);
                if (run != null && StringUtils.equals(requestId, run.getRequestId())) {
                    return currentTurnId;
                }
            }
            if (page.size() < pageSize) {
                break;
            }
        }
        return null;
    }

    /**
     * 按 turnId 直接定位某一轮的全部 run（含 resume 续跑段）。
     *
     * <p>旧账本缺少 turn_id 时，仅对能确认属于当前会话的旧轮次做有界扫描回退。</p>
     */
    private List<DialogueRunView> findTurnRuns(String sessionId, String turnId) {
        List<DialogueRunView> direct =
                executionLedgerQueryService.queryRunsByTurnId(sessionId, turnId);
        if (direct != null && !direct.isEmpty()) {
            return direct;
        }
        DialogueRunView anchor = executionLedgerQueryService.queryRunSummary(turnId);
        if (anchor == null
                || !StringUtils.equals(sessionId, anchor.getSessionId())
                || StringUtils.isNotBlank(anchor.getTurnId())) {
            return List.of();
        }
        return findLegacyTurnRuns(sessionId, turnId);
    }

    private List<DialogueRunView> findLegacyTurnRuns(String sessionId, String turnId) {
        final int pageSize = 200;
        final int maxRuns = 5_000;
        List<DialogueRunView> matched = new ArrayList<>();
        String currentTurnId = null;
        for (int offset = 0; offset < maxRuns; offset += pageSize) {
            List<DialogueRunView> page =
                    executionLedgerQueryService.querySessionRuns(sessionId, offset, pageSize);
            if (page == null || page.isEmpty()) {
                break;
            }
            for (DialogueRunView run : page) {
                currentTurnId = resolveTurnId(run, currentTurnId);
                if (StringUtils.equals(turnId, currentTurnId)) {
                    matched.add(run);
                } else if (!matched.isEmpty()) {
                    return matched;
                }
            }
            if (page.size() < pageSize) {
                break;
            }
        }
        return matched;
    }

    private ConversationSnapshot withDetail(ConversationSnapshot snapshot, boolean summary) {
        if (!summary || snapshot == null) {
            return snapshot;
        }
        snapshot.setRows(summaryRows(snapshot.getRows()));
        return snapshot;
    }

    /**
     * summary 只保留“用户问什么 + 最终答什么”，执行轨迹等展开时再按轮取。
     * 运行中/等待确认的轮次整轮保留，避免把正在流式的正文藏掉。
     */
    private List<ConversationRow> summaryRows(List<ConversationRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Map<String, List<ConversationRow>> byTurn = new LinkedHashMap<>();
        for (ConversationRow row : rows) {
            byTurn.computeIfAbsent(StringUtils.defaultString(row.getTurnId()),
                    key -> new ArrayList<>()).add(row);
        }
        List<ConversationRow> result = new ArrayList<>(rows.size());
        for (List<ConversationRow> turnRows : byTurn.values()) {
            Map<String, String> toolNamesByRowId = new LinkedHashMap<>();
            for (ConversationRow row : turnRows) {
                if (row.getKind() != ConversationRowKind.TOOL_CALL || row.getPayload() == null) {
                    continue;
                }
                String toolName = textValue(row.getPayload().get("toolName"));
                if (StringUtils.isNotBlank(toolName)) {
                    toolNamesByRowId.put(row.getRowId(), toolName);
                }
            }
            ConversationRow header = turnRows.stream()
                    .filter(row -> row.getKind() == ConversationRowKind.TURN_HEADER)
                    .findFirst()
                    .orElse(null);
            boolean liveTurn = header != null
                    && (header.getStatus() == ConversationRowStatus.RUNNING
                    || header.getStatus() == ConversationRowStatus.WAITING_INPUT);
            if (liveTurn) {
                result.addAll(turnRows);
                continue;
            }
            Object conclusionValue = header == null || header.getPayload() == null
                    ? null
                    : header.getPayload().get("conclusionRowId");
            String conclusionRowId = conclusionValue == null
                    ? null
                    : StringUtils.trimToNull(String.valueOf(conclusionValue));
            ConversationRow finalAnswer = null;
            for (ConversationRow row : turnRows) {
                if (row.getKind() != ConversationRowKind.ASSISTANT_TEXT) {
                    continue;
                }
                boolean conclusion = conclusionRowId != null
                        ? StringUtils.equals(row.getRowId(), conclusionRowId)
                        : row.getPayload() != null
                        && "final".equalsIgnoreCase(
                                String.valueOf(row.getPayload().get("phase")));
                if (conclusion) {
                    finalAnswer = row;
                }
            }
            for (ConversationRow row : turnRows) {
                ConversationRowKind kind = row.getKind();
                if (kind == ConversationRowKind.TURN_HEADER
                        || kind == ConversationRowKind.USER_INPUT
                        // 子 Agent 派发卡是名册/会话树的身份来源，summary 不能把它藏掉。
                        || kind == ConversationRowKind.SUBAGENT
                        || kind == ConversationRowKind.SYSTEM_NOTICE
                        || row == finalAnswer) {
                    result.add(row);
                } else if (kind == ConversationRowKind.ARTIFACT) {
                    result.add(withArtifactToolName(row, toolNamesByRowId));
                }
            }
        }
        return result;
    }

    /**
     * summary 隐藏工具行后，产物行仍需保留来源工具，供前端识别报告类产物。
     */
    private ConversationRow withArtifactToolName(ConversationRow row,
                                                 Map<String, String> toolNamesByRowId) {
        if (row == null || row.getPayload() == null) {
            return row;
        }
        if (StringUtils.isNotBlank(textValue(row.getPayload().get("toolName")))) {
            return row;
        }
        String parentToolName = toolNamesByRowId.get(
                StringUtils.defaultString(row.getParentRowId()));
        if (StringUtils.isBlank(parentToolName)) {
            return row;
        }
        Map<String, Object> payload = new LinkedHashMap<>(row.getPayload());
        payload.put("toolName", parentToolName);
        return row.toBuilder().payload(payload).build();
    }

    private static String textValue(Object value) {
        return value == null ? null : StringUtils.trimToNull(String.valueOf(value));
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
        return queryOlderSnapshot(sessionId, beforeCursor, tailRuns, null);
    }

    public ConversationSnapshot queryOlderSnapshot(String sessionId,
                                                   String beforeCursor,
                                                   Integer tailRuns,
                                                   String detail) {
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
        ConversationSnapshot snapshot = build(
                sessionId,
                page,
                hasOlderBefore(sessionId, page.get(0)),
                latest
        ).snapshot();
        return withDetail(
                snapshot,
                StringUtils.equalsIgnoreCase("summary", StringUtils.trim(detail))
        );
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
     * 强制让活投影重新对齐账本。停止、终态补偿等“账本已经变了但实时帧可能
     * 丢失”的场景必须显式调用，不能等下一次客户端重连才恢复。
     */
    public void resync(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            live.resyncFromLedger(null, "explicit");
        }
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
     * 会话标题是 run 结束后仍可能到达的事件（AI 标题异步生成、用户改名）。
     * run 终态会关闭事件总线订阅；如果客户端行观察流还挂着，直接补发一条
     * canonical notice，避免标题只停留在账本里直到下一次手动刷新。
     */
    public void publishSessionTitleNotice(String sessionId, String title, String titleSource) {
        if (StringUtils.isAnyBlank(sessionId, title)) {
            return;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "session.title");
        payload.put("title", title);
        payload.put("titleSource", StringUtils.defaultIfBlank(titleSource, "generated"));
        live.broadcastNotice(payload);
    }

    /**
     * 工作区 watcher 通知直接写入当前会话的 live sinks，不经过 run 事件订阅。
     *
     * <p>run 是否结束、是否处于空闲期都不影响送达；没有观察流时安全忽略，
     * 不落库、不补发，前端重连后通过重新注册 watcher 与刷新目录自行收敛。</p>
     */
    public void publishWorkspaceWatchNotice(String sessionId, Map<String, Object> payload) {
        if (StringUtils.isBlank(sessionId) || payload == null || payload.isEmpty()) {
            return;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live == null) {
            return;
        }
        live.broadcastNotice(new LinkedHashMap<>(payload));
    }

    /**
     * 当前上下文占用：活投影优先，否则冷回放最近一个 run 的最后一帧。
     * 手动压缩据此沿用固定段（system/tools）分段，只换对话段。
     */
    public ConversationSessionState.ContextUsage currentContextUsage(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return null;
        }
        ConversationSnapshot snapshot = querySnapshot(sessionId, null);
        return snapshot == null || snapshot.getState() == null
                ? null : snapshot.getState().getContextUsage();
    }

    /**
     * 发布压缩后的新占用：有活投影走 updateState 增量广播给在线连接；
     * 没有时写进冷缓存投影，刷新快照直接带新值（冷缓存失效重建后
     * 回退账本最近一帧，下一轮 run 的实测占用会覆盖）。
     */
    public void publishContextUsage(String sessionId,
                                    ConversationSessionState.ContextUsage usage) {
        if (StringUtils.isBlank(sessionId) || usage == null) {
            return;
        }
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            live.publishContextUsage(usage);
        } else {
            coldProjection(sessionId, null).setContextUsage(usage);
        }
    }

    /**
     * Inbox 写入后刷新会话队列投影。
     *
     * <p>队列是会话 state 的一部分，不是 conversation row：这里只重读
     * Inbox 并推 {@code updateState}，不新开 SSE、不轮询。没有活投影时
     * 只失效冷缓存，下次快照自然带上最新队列。</p>
     */
    @EventListener
    public void onInboxChanged(SessionInboxChangedEvent event) {
        if (event == null || StringUtils.isBlank(event.sessionId())) {
            return;
        }
        String sessionId = event.sessionId();
        invalidateColdCache(sessionId);
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            live.refreshQueue();
        }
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
        return openStream(sessionId, tailRuns, sink, null);
    }

    public AutoCloseable openStream(String sessionId,
                                    Integer tailRuns,
                                    Consumer<ConversationFrame> sink,
                                    String detail) {
        return openStream(sessionId, tailRuns, sink, detail, null, null);
    }

    /**
     * 打开观察连接，客户端可携已连续应用的水位 {@code base(logEpoch, seq)}。
     *
     * <p>同纪元且水位在增量日志保留窗内时只补
     * {@code (baseSeq, 当前水位]} 的增量帧，不再发完整快照；无水位、
     * 纪元不符、超窗或日志有缺口时走原有 {@code hello → snapshot} 路径。
     * 裁决与连接注册在同一把会话锁内完成，补发期间的新增量按连接缓冲，
     * 初始帧发完后只放行序号衔接的那些，不丢不重。</p>
     */
    public AutoCloseable openStream(String sessionId,
                                    Integer tailRuns,
                                    Consumer<ConversationFrame> sink,
                                    String detail,
                                    String baseLogEpoch,
                                    Long baseSeq) {
        return openStream(sessionId, tailRuns, sink, detail,
                baseLogEpoch, baseSeq, ConversationDelivery.CONTINUOUS);
    }

    /**
     * 同上，另带投递档位：replayable 只流正文与状态级更新，
     * 终态整行收口；缺省 continuous 兼容旧前端。
     */
    public AutoCloseable openStream(String sessionId,
                                    Integer tailRuns,
                                    Consumer<ConversationFrame> sink,
                                    String detail,
                                    String baseLogEpoch,
                                    Long baseSeq,
                                    ConversationDelivery delivery) {
        LiveSession session = liveForStream(sessionId, tailRuns, baseLogEpoch, baseSeq);
        publish(ConversationProjectionTelemetryEvent.Metric.ROWS_STREAM_OPENED, "open");
        boolean summary = StringUtils.equalsIgnoreCase("summary", StringUtils.trim(detail));
        Sink target = new Sink(sink, summary,
                delivery == null ? ConversationDelivery.CONTINUOUS : delivery,
                rowId -> session.projection.row(rowId),
                sinkMaxPendingFrames,
                sinkMaxPendingBytes,
                () -> {
                    // 快照前先收口合并窗，使快照 seq 覆盖已生效行变化，
                    // 之后到达的增量要么序号更大，要么被 coveredSeq 丢弃。
                    session.flushPendingDeltas();
                    return snapshotFrame(session, summary);
                },
                () -> publish(ConversationProjectionTelemetryEvent.Metric.RESYNC,
                        "slow-consumer"));
        List<ConversationFrame> initial = new ArrayList<>();
        String coveredEpoch;
        long coveredSeq;
        boolean resumed;
        synchronized (session) {
            // 先收口合并窗：初始快照/补发的水位必须覆盖已生效的行变化。
            session.flushPendingLocked();
            cancelRetention(session);
            session.sinks.add(target);
            SessionProjection projection = session.projection;
            ProjectionResumeDecider.Decision decision = ProjectionResumeDecider.decideResume(
                    StringUtils.isBlank(baseLogEpoch) ? projection.logEpoch() : baseLogEpoch,
                    baseSeq, projection.logEpoch(),
                    projection.deltaLogEarliestSeq(), projection.seq());
            SessionProjection.DeltaReplay replay =
                    decision.action() == ProjectionResumeDecider.Action.RESUME_DELTAS
                            ? projection.replayAfter(baseSeq)
                            : null;
            if (replay != null) {
                resumed = true;
                coveredEpoch = projection.logEpoch();
                coveredSeq = replay.currentSeq();
                initial.add(helloFrame(session, coveredEpoch, coveredSeq));
                for (SessionProjection.SequencedDelta sequenced : replay.deltas()) {
                    initial.add(deltaFrame(sessionId, coveredEpoch, sequenced));
                }
                publish(ConversationProjectionTelemetryEvent.Metric.ROWS_STREAM_OPENED,
                        "resume:" + decision.reason());
            } else {
                resumed = false;
                ConversationFrame snapshot = snapshotFrame(session, summary);
                coveredEpoch = snapshot.getLogEpoch();
                coveredSeq = snapshot.getSeq();
                initial.add(helloFrame(session, coveredEpoch, coveredSeq));
                initial.add(snapshot);
                if (StringUtils.isNotBlank(baseLogEpoch) || baseSeq != null) {
                    publish(ConversationProjectionTelemetryEvent.Metric.ROWS_STREAM_OPENED,
                            "snapshot:" + decision.reason());
                }
            }
        }
        target.deliverInitial(initial, coveredEpoch, coveredSeq);
        log.debug("会话行观察流已打开: sessionId={} logEpoch={} resumed={} coveredSeq={} sinks={}",
                sessionId, coveredEpoch, resumed, coveredSeq, session.sinks.size());

        return () -> {
            session.sinks.remove(target);
            target.close();
            teardownIfIdle(sessionId, session);
        };
    }

    private ConversationFrame deltaFrame(String sessionId,
                                         String logEpoch,
                                         SessionProjection.SequencedDelta sequenced) {
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_DELTA)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId(sessionId)
                .logEpoch(logEpoch)
                .seq(sequenced.seq())
                .fromSeq(sequenced.seq() - 1)
                .toSeq(sequenced.seq())
                .sentAt(sequenced.sentAt())
                .payload(new ConversationFramePayload.Delta(sequenced.delta()))
                .build();
    }

    private LiveSession liveFor(String sessionId) {
        return liveFor(sessionId, null);
    }

    /**
     * 观察连接专用：已收口但仍在保留宽限内的活投影，若客户端水位能续传，
     * 不按账本重建换纪元，只恢复订阅后补增量；水位不可续时走原有重建路径。
     */
    private LiveSession liveForStream(String sessionId,
                                      Integer tailRuns,
                                      String baseLogEpoch,
                                      Long baseSeq) {
        LiveSession existing = liveSessions.get(sessionId);
        if (existing != null && existing.completed && existing.sinks.isEmpty()
                && baseSeq != null) {
            SessionProjection projection = existing.projection;
            ProjectionResumeDecider.Decision decision = ProjectionResumeDecider.decideResume(
                    StringUtils.isBlank(baseLogEpoch) ? projection.logEpoch() : baseLogEpoch,
                    baseSeq, projection.logEpoch(),
                    projection.deltaLogEarliestSeq(), projection.seq());
            if (decision.action() == ProjectionResumeDecider.Action.RESUME_DELTAS
                    && projection.replayAfter(baseSeq) != null) {
                cancelRetention(existing);
                existing.resume();
                return existing;
            }
        }
        return liveFor(sessionId, tailRuns);
    }

    private LiveSession liveFor(String sessionId, Integer tailRuns) {
        int limit = normalizeTailRuns(tailRuns);
        return liveSessions.compute(sessionId, (id, existing) -> {
            if (existing == null) {
                return startLive(id, limit);
            }
            if (!existing.completed) {
                cancelRetention(existing);
                return existing;
            }
            if (existing.sinks.isEmpty()) {
                cancelRetention(existing);
                closeQuietly(existing);
                return startLive(id, limit);
            }
            // 上一轮结束后，实时订阅已关闭；客户端仍挂着连接时不能直接复用
            // 旧投影。run 启动早于账本行时旧投影可能是空的，必须先按账本重建，
            // 再恢复订阅，否则刷新和实时都会停在空轨迹。
            existing.resyncFromLedger(limit, "completed");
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
                executionLedgerQueryService::queryRunPrompt,
                this::resolveRunTurnId,
                this::resolveRunOrderBase
        );
        LiveSession session = new LiveSession(sessionId, projection, projector);
        try {
            session.subscription = agentSessionEventBus.subscribePersistent(
                    sessionId,
                    session::onFrame,
                    () -> {
                        session.completed = true;
                        teardownIfIdle(sessionId, session);
                    }
            );
            session.subscriptionOpen = true;
        } catch (RuntimeException e) {
            log.warn("会话投影订阅失败，退化为只读快照: sessionId={}", sessionId, e);
        }
        session.finishStartup();
        return session;
    }

    /**
     * 最后一个观察连接离开（或 run 收口且无连接）时不立即拆活投影：
     * 保留一个宽限期供断线客户端携水位回来补增量，超期才真正拆解。
     * 空闲保留数超上限时最久未用的先拆，避免断线会话无限堆积。
     */
    private void teardownIfIdle(String sessionId, LiveSession session) {
        if (session == null || !session.sinks.isEmpty()) {
            return;
        }
        long retention = resumeRetentionMillis;
        if (retention <= 0) {
            teardownNow(sessionId, session);
            return;
        }
        synchronized (session) {
            if (!session.sinks.isEmpty()) {
                return;
            }
            cancelRetentionLocked(session);
            session.idleSinceMillis = System.currentTimeMillis();
            session.retentionTask = RETENTION_SCHEDULER.schedule(
                    () -> teardownNow(sessionId, session),
                    retention, TimeUnit.MILLISECONDS);
        }
        evictExcessRetainedIdle();
    }

    private void evictExcessRetainedIdle() {
        List<Map.Entry<String, LiveSession>> idle = new ArrayList<>();
        liveSessions.forEach((id, session) -> {
            if (session.sinks.isEmpty() && session.retentionTask != null) {
                idle.add(Map.entry(id, session));
            }
        });
        if (idle.size() <= MAX_RETAINED_IDLE_SESSIONS) {
            return;
        }
        idle.sort(java.util.Comparator.comparingLong(
                entry -> entry.getValue().idleSinceMillis));
        for (int i = 0; i < idle.size() - MAX_RETAINED_IDLE_SESSIONS; i++) {
            teardownNow(idle.get(i).getKey(), idle.get(i).getValue());
        }
    }

    private void teardownNow(String sessionId, LiveSession session) {
        if (session == null || !session.sinks.isEmpty()) {
            return;
        }
        if (!liveSessions.remove(sessionId, session)) {
            return;
        }
        cancelRetention(session);
        closeQuietly(session);
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new SessionProjectionIdleEvent(sessionId));
            } catch (RuntimeException e) {
                log.debug("会话观察流空闲事件发布失败: sessionId={}", sessionId, e);
            }
        }
    }

    private void cancelRetention(LiveSession session) {
        if (session == null) {
            return;
        }
        synchronized (session) {
            cancelRetentionLocked(session);
        }
    }

    private void cancelRetentionLocked(LiveSession session) {
        ScheduledFuture<?> task = session.retentionTask;
        session.retentionTask = null;
        session.idleSinceMillis = 0L;
        if (task != null) {
            task.cancel(false);
        }
    }

    private void closeQuietly(LiveSession session) {
        // 订阅关闭前收口合并窗，未发增量进日志供续传补发。
        session.flushPendingDeltas();
        try {
            if (session.subscription != null) {
                session.subscription.close();
            }
        } catch (Exception e) {
            log.debug("关闭会话投影订阅失败: sessionId={}", session.sessionId, e);
        } finally {
            session.subscription = null;
            session.subscriptionOpen = false;
        }
    }

    private ConversationFrame helloFrame(LiveSession session, String logEpoch, long seq) {
        ConversationFramePayload.Hello payload = new ConversationFramePayload.Hello(
                java.util.UUID.randomUUID().toString(),
                10_000L
        );
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_HELLO)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId(session.sessionId)
                .logEpoch(logEpoch)
                .seq(seq)
                .sentAt(java.time.Instant.now().toString())
                .payload(payload)
                .build();
    }

    private ConversationFrame snapshotFrame(LiveSession session, boolean summary) {
        return snapshotFrame(session.sessionId, session.projection, summary);
    }

    private ConversationFrame snapshotFrame(String sessionId,
                                            SessionProjection projection,
                                            boolean summary) {
        ConversationSnapshot snapshot = projection.snapshot();
        if (summary) {
            snapshot.setRows(summaryRows(snapshot.getRows()));
        }
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(ConversationFrame.FRAME_SNAPSHOT)
                .topic(ConversationFrame.TOPIC_CONVERSATION)
                .sessionId(sessionId)
                .logEpoch(snapshot.getLogEpoch())
                .seq(snapshot.getSeq())
                .sentAt(java.time.Instant.now().toString())
                .payload(new ConversationFramePayload.Snapshot(snapshot))
                .build();
    }

    private SessionProjection coldProjection(String sessionId, Integer tailRuns) {
        int limit = normalizeTailRuns(tailRuns);
        List<DialogueRunView> runs = executionLedgerQueryService
                .queryRecentSessionRuns(sessionId, limit);
        if (runs.isEmpty()) {
            return bindClock(sessionId, applyDirectoryState(emptyProjection(sessionId), sessionId));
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
            cached.setQueue(queueItems(sessionId));
            applyDirectoryState(cached, sessionId);
            return bindClock(sessionId, cached);
        }
        SessionProjection projection = bindClock(sessionId,
                build(sessionId, tail, hasOlder, latest));
        projection.setQueue(queueItems(sessionId));
        if (ConversationRowStatus.fromRunStatus(latest.getStatus()).terminal()) {
            store(cacheKey, projection);
        }
        return projection;
    }

    /**
     * 重建时绕过终态缓存：活投影需要的是账本当前事实，不能拿到早先
     * 某个时刻构建的终态快照。
     */
    private SessionProjection coldProjectionFresh(String sessionId, Integer tailRuns) {
        int limit = normalizeTailRuns(tailRuns);
        List<DialogueRunView> runs = executionLedgerQueryService
                .queryRecentSessionRuns(sessionId, limit);
        if (runs.isEmpty()) {
            return bindClock(sessionId, applyDirectoryState(emptyProjection(sessionId), sessionId));
        }
        List<DialogueRunView> tail = new ArrayList<>(runs);
        java.util.Collections.reverse(tail);
        tail = expandToTurnStart(sessionId, tail);
        boolean hasOlder = hasOlderBefore(sessionId, tail.get(0));
        DialogueRunView latest = tail.get(tail.size() - 1);
        SessionProjection projection = bindClock(sessionId,
                build(sessionId, tail, hasOlder, latest));
        projection.setQueue(queueItems(sessionId));
        return projection;
    }

    private SessionProjection build(String sessionId,
                                    List<DialogueRunView> runs,
                                    boolean hasOlder,
                                    DialogueRunView latest) {
        long startedAt = System.nanoTime();
        List<ConversationRow> rows = new ArrayList<>();
        String currentTurnId = null;
        List<DialogueRunView> currentTurnRuns = new ArrayList<>();
        List<ConversationRow> currentTurnRows = new ArrayList<>();
        Map<String, ConversationRunReplay> replayByRequestId = loadRunReplays(runs);

        for (DialogueRunView run : runs) {
            String runTurnId = resolveTurnId(run, currentTurnId);
            boolean sameTurn = currentTurnId != null
                    && StringUtils.equals(runTurnId, currentTurnId);
            if (!sameTurn) {
                if (currentTurnId != null) {
                    rows.addAll(turnHeaderRows(
                            currentTurnRuns, currentTurnId, currentTurnRows));
                }
                currentTurnId = runTurnId;
                currentTurnRuns = new ArrayList<>();
                currentTurnRows = new ArrayList<>();
            }
            currentTurnRuns.add(run);
            List<ConversationRow> runRows =
                    runRows(run, currentTurnId, replayByRequestId);
            currentTurnRows.addAll(runRows);
            rows.addAll(runRows);
        }
        if (currentTurnId != null) {
            rows.addAll(turnHeaderRows(
                    currentTurnRuns, currentTurnId, currentTurnRows));
        }
        appendMissingSubAgentSessionRows(sessionId, runs, rows);
        SubagentDirectoryApplicationService.Snapshot directory =
                loadDirectorySnapshot(sessionId, collectSubAgentChildSessionIds(rows));
        SessionProjection.reconcileSubagentRows(rows, directory.entries());

        Set<String> rowIds = new HashSet<>();
        long duplicates = rows.stream()
                .filter(row -> row != null && StringUtils.isNotBlank(row.getRowId()))
                .filter(row -> !rowIds.add(row.getRowId()))
                .count();
        if (duplicates > 0) {
            publish(ConversationProjectionTelemetryEvent.Metric.DUPLICATE_ROW,
                    "cold", duplicates);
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
                hasOlder && !runs.isEmpty() ? RunCursor.from(runs.get(0)).encode() : null,
                List.of(),
                contextUsageFromReplay(replayByRequestId, runs),
                directory.subagents(),
                directory.backgroundWorks()
        );
    }

    private SessionProjection applyDirectoryState(SessionProjection projection,
                                                  String sessionId) {
        SubagentDirectoryApplicationService.Snapshot directory =
                loadDirectorySnapshot(
                        sessionId,
                        collectSubAgentChildSessionIds(projection.rows()));
        List<ConversationDelta> deltas = new ArrayList<>();
        deltas.addAll(projection.setSubagents(directory.subagents()));
        deltas.addAll(projection.setBackgroundWorks(directory.backgroundWorks()));
        deltas.addAll(projection.reconcileSubagentDirectory(directory.entries()));
        projection.syncState(deltas);
        return projection;
    }

    private SubagentDirectoryApplicationService.Snapshot loadDirectorySnapshot(
            String sessionId,
            Set<String> relevantChildSessionIds) {
        if (subagentDirectoryApplicationService == null) {
            return new SubagentDirectoryApplicationService.Snapshot(
                    ConversationSessionState.Subagents.empty(),
                    List.of(),
                    false
            );
        }
        return subagentDirectoryApplicationService.loadProjectionSnapshot(
                sessionId, relevantChildSessionIds);
    }

    private Set<String> collectSubAgentChildSessionIds(List<ConversationRow> rows) {
        Set<String> childSessionIds = new LinkedHashSet<>();
        if (rows == null) {
            return childSessionIds;
        }
        for (ConversationRow row : rows) {
            if (row == null
                    || row.getKind() != ConversationRowKind.SUBAGENT
                    || row.getPayload() == null) {
                continue;
            }
            Object childSessionId = row.getPayload().get("childSessionId");
            if (childSessionId != null
                    && StringUtils.isNotBlank(String.valueOf(childSessionId))) {
                childSessionIds.add(String.valueOf(childSessionId));
            }
        }
        return childSessionIds;
    }

    /**
     * 子 Agent 的规范身份在会话账本里（{@code parent_session_id}），派发工具行只是
     * 父 run 的展示事实。父 run 因停止或账本写入失败丢掉派发行时，刷新后主轮次会
     * 只剩终答，看起来像整段执行轨迹消失。
     *
     * <p>这里用直接子会话补一张最小派发卡：{@code childSessionId / childRequestId /
     * agentName / description} 都来自会话账本，不伪造工具调用，也不改变 run 的终态。</p>
     */
    private void appendMissingSubAgentSessionRows(String sessionId,
                                                  List<DialogueRunView> runs,
                                                  List<ConversationRow> rows) {
        if (StringUtils.isBlank(sessionId) || rows == null || rows.isEmpty()) {
            return;
        }
        if (!needsSubAgentSessionBackfill(rows)) {
            return;
        }
        List<DialogueSessionView> tree;
        try {
            tree = executionLedgerQueryService.querySessionTree(
                    sessionId, MAX_SUBAGENT_SESSION_SCAN);
        } catch (RuntimeException e) {
            log.warn("会话子 Agent 名册读取失败，保留现有轨迹: sessionId={}", sessionId, e);
            return;
        }
        if (tree == null || tree.size() <= 1) {
            return;
        }

        Set<String> knownChildSessions = new HashSet<>();
        Set<String> knownSubAgentIdentities = new HashSet<>();
        for (ConversationRow row : rows) {
            if (row.getKind() != ConversationRowKind.SUBAGENT || row.getPayload() == null) {
                continue;
            }
            Object childSessionId = row.getPayload().get("childSessionId");
            if (childSessionId != null && StringUtils.isNotBlank(String.valueOf(childSessionId))) {
                knownChildSessions.add(String.valueOf(childSessionId));
            }
            String rowId = StringUtils.defaultString(row.getRowId());
            if (StringUtils.startsWith(rowId, "subagent:")) {
                knownSubAgentIdentities.add(StringUtils.removeEnd(
                        StringUtils.removeStart(rowId, "subagent:"), ":final"));
            }
        }

        Map<String, DialogueRunView> runsByRequestId = new LinkedHashMap<>();
        for (DialogueRunView run : runs) {
            if (run != null && StringUtils.isNotBlank(run.getRequestId())) {
                runsByRequestId.put(run.getRequestId(), run);
            }
        }

        for (DialogueSessionView child : tree) {
            if (child == null
                    || !StringUtils.equals(sessionId, child.getParentSessionId())
                    || StringUtils.isBlank(child.getSessionId())
                    || knownChildSessions.contains(child.getSessionId())
                    || knownSubAgentIdentities.contains(
                            StringUtils.removeStart(child.getSessionId(), "sub_"))) {
                continue;
            }
            ConversationRow header = turnHeaderFor(child.getStartedAt(), rows);
            if (header == null) {
                continue;
            }
            DialogueRunView parentRun = runsByRequestId.get(header.getRunId());
            if (parentRun == null) {
                continue;
            }

            ConversationRowStatus status =
                    ConversationRowStatus.fromRunStatus(child.getStatus());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("childSessionId", child.getSessionId());
            if (StringUtils.isNotBlank(child.getLatestRequestId())) {
                payload.put("childRequestId", child.getLatestRequestId());
            }
            payload.put("agentName", StringUtils.defaultIfBlank(
                    child.getSubAgentType(), "general-purpose"));
            payload.put("description", StringUtils.defaultString(child.getTitle()));
            payload.put("state", status.wireValue());

            rows.add(row("subagent:" + child.getSessionId(),
                    parentRun,
                    header.getTurnId(),
                    ConversationRowKind.SUBAGENT,
                    subAgentOrderKey(rows, header),
                    payload,
                    ConversationRowWireTime.iso(child.getStartedAt()),
                    status));
            knownChildSessions.add(child.getSessionId());
            knownSubAgentIdentities.add(
                    StringUtils.removeStart(child.getSessionId(), "sub_"));
        }
    }

    /**
     * 只为“停止/失败且没有派发卡”的轮次补查子会话名册。
     * 正常轮次已有派发行，不需要为每次快照多查一棵会话树。
     */
    private boolean needsSubAgentSessionBackfill(List<ConversationRow> rows) {
        Set<String> turnsWithSubAgent = new HashSet<>();
        for (ConversationRow row : rows) {
            if (row.getKind() == ConversationRowKind.SUBAGENT) {
                turnsWithSubAgent.add(row.getTurnId());
            }
        }
        for (ConversationRow row : rows) {
            if (row.getKind() != ConversationRowKind.TURN_HEADER || row.getPayload() == null) {
                continue;
            }
            Object outcome = row.getPayload().get("runOutcome");
            boolean terminalBad = "stopped".equals(outcome) || "failed".equals(outcome);
            if (!terminalBad
                    || turnsWithSubAgent.contains(row.getTurnId())) {
                continue;
            }
            return true;
        }
        return false;
    }

    /**
     * 子会话开始时间落在哪一轮：取开始时间不晚于它的最后一个轮次头。
     * 背景子 Agent 可能在后续轮次才回传，但它仍属于最初派发的那一轮。
     */
    private ConversationRow turnHeaderFor(LocalDateTime childStartedAt,
                                          List<ConversationRow> rows) {
        if (childStartedAt == null) {
            return null;
        }
        Instant target = childStartedAt.atZone(ZoneId.systemDefault()).toInstant();
        ConversationRow best = null;
        Instant bestStartedAt = null;
        for (ConversationRow row : rows) {
            if (row.getKind() != ConversationRowKind.TURN_HEADER) {
                continue;
            }
            Instant startedAt = parseInstant(row.getCreatedAt());
            if (startedAt == null || startedAt.isAfter(target)) {
                continue;
            }
            if (best == null || startedAt.isAfter(bestStartedAt)) {
                best = row;
                bestStartedAt = startedAt;
            }
        }
        return best;
    }

    /**
     * 派发卡插在该轮终答之前，保证终答仍然留在结论位；没有终答时放在用户输入之后。
     */
    private long subAgentOrderKey(List<ConversationRow> rows, ConversationRow header) {
        long conclusionOrderKey = Long.MIN_VALUE;
        for (ConversationRow row : rows) {
            if (!StringUtils.equals(header.getTurnId(), row.getTurnId())
                    || row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || row.getPayload() == null
                    || !"final".equalsIgnoreCase(
                            String.valueOf(row.getPayload().get("phase")))) {
                continue;
            }
            conclusionOrderKey = Math.max(conclusionOrderKey, row.getOrderKey());
        }
        if (conclusionOrderKey != Long.MIN_VALUE) {
            return conclusionOrderKey - 1;
        }
        return header.getOrderKey() + 2;
    }

    private Instant parseInstant(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 冷回放里 {@code context_usage} 同样被行投影丢弃；上下文用量必须取
     * 最近一个 run 的最后一帧，保证刷新前后一致。
     */
    private ConversationSessionState.ContextUsage contextUsageFromReplay(
            Map<String, ConversationRunReplay> replayByRequestId,
            List<DialogueRunView> runs) {
        if (replayByRequestId == null || runs == null) {
            return null;
        }
        for (int runIndex = runs.size() - 1; runIndex >= 0; runIndex--) {
            DialogueRunView run = runs.get(runIndex);
            ConversationRunReplay replay = run == null
                    ? null : replayByRequestId.get(run.getRequestId());
            if (replay == null) {
                continue;
            }
            org.wwz.ai.domain.agent.runtime.llm.ContextUsagePayload usage =
                    replay.getContextUsage();
            if (usage != null && usage.getUsed() > 0) {
                return ConversationSessionState.ContextUsage.builder()
                        .max(usage.getMax())
                        .used(usage.getUsed())
                        .promptTokens(usage.getPromptTokens())
                        .completionTokens(usage.getCompletionTokens())
                        .sys(usage.getSys())
                        .tools(usage.getTools())
                        .history(usage.getHistory())
                        .source(usage.getSource())
                        .breakdown(usage.getBreakdown())
                        .method(usage.getMethod())
                        .confidence(usage.getConfidence())
                        .tokenizer(usage.getTokenizer())
                        .build();
            }
        }
        return null;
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
        while (needsTurnStart(page.get(0)) && guard++ < 20) {
            List<DialogueRunView> previous = executionLedgerQueryService
                    .querySessionRunsBefore(sessionId, RunCursor.from(page.get(0)), 20);
            if (previous == null || previous.isEmpty()) {
                break;
            }
            String turnId = StringUtils.trimToNull(page.get(0).getTurnId());
            if (turnId != null) {
                int turnStart = previous.size() - 1;
                while (turnStart >= 0
                        && StringUtils.equals(turnId, StringUtils.trimToNull(
                                previous.get(turnStart).getTurnId()))) {
                    turnStart--;
                }
                page.addAll(0, previous.subList(turnStart + 1, previous.size()));
                break;
            }
            int legacyTurnStart = previous.size() - 1;
            while (legacyTurnStart >= 0 && isContinuation(previous.get(legacyTurnStart))) {
                legacyTurnStart--;
            }
            if (legacyTurnStart < 0) {
                page.addAll(0, previous);
                continue;
            }
            page.addAll(0, previous.subList(legacyTurnStart, previous.size()));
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
            List<ConversationRow> rows =
                    new ArrayList<>(ConversationRowMapper.mapRun(turnId, run, items));
            if (shouldMarkReplayUnavailable(run, items)) {
                rows.add(replayUnavailableRow(run, turnId, rows));
            }
            return rows;
        } catch (RuntimeException e) {
            // 单 run 的展示映射失败只丢这个 run，不能让整个会话快照/SSE 500。
            log.warn("会话投影映射 run 失败，跳过该 run: sessionId={} requestId={}",
                    run.getSessionId(), run.getRequestId(), e);
            return List.of();
        }
    }

    /**
     * 终态 run 只有用户输入、没有任何可回放时间线项时，明确告诉用户轨迹不可用，
     * 而不是留下一个看起来“什么都没发生”的空轮次。
     */
    private boolean shouldMarkReplayUnavailable(DialogueRunView run,
                                                List<TimelineItemView> items) {
        if (run == null || (items != null && !items.isEmpty())) {
            return false;
        }
        Integer status = run.getStatus();
        if (status == null || Objects.equals(status, ExecutionLedgerConstants.STATUS_RUNNING)) {
            return false;
        }
        return StringUtils.isNotBlank(run.getQueryText()) || hasContinuationMarker(run);
    }

    private ConversationRow replayUnavailableRow(DialogueRunView run,
                                                 String turnId,
                                                 List<ConversationRow> existing) {
        long orderKey = existing.stream()
                .mapToLong(ConversationRow::getOrderKey)
                .max()
                .orElse(0L) + 1;
        String timestamp = run.getFinishedAt() != null
                ? run.getFinishedAt().toString()
                : String.valueOf(run.getStartedAt());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("message", "这一轮的执行轨迹无法重建：账本里缺少可回放的执行记录。");
        payload.put("code", "run.replay.unavailable");
        return row("notice:" + run.getRequestId() + ":replay-unavailable",
                run, turnId, ConversationRowKind.SYSTEM_NOTICE, orderKey, payload,
                timestamp, ConversationRowStatus.COMPLETED);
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
     * 实时帧不携带 turnId 时回读账本，续跑归属以持久化的 turn_id 为准。
     */
    private String resolveRunTurnId(String requestId) {
        if (StringUtils.isBlank(requestId)) {
            return null;
        }
        try {
            DialogueRunView run = executionLedgerQueryService.queryRunSummary(requestId);
            return run == null ? null : StringUtils.trimToNull(run.getTurnId());
        } catch (RuntimeException e) {
            log.warn("会话投影回读 run turnId 失败: requestId={}", requestId, e);
            return null;
        }
    }

    /**
     * 实时行的排序号段基址与冷回放共用账本 run 数据库 id 公式。
     * run 在派发前已落库，首帧即可查到；查不到返回 null，投影器
     * 先用临时号段、后续帧再纠正。
     */
    private Long resolveRunOrderBase(String requestId) {
        if (StringUtils.isBlank(requestId)) {
            return null;
        }
        try {
            DialogueRunView run = executionLedgerQueryService.queryRunSummary(requestId);
            long base = ConversationRowMapper.orderBaseForRunDbId(
                    run == null ? null : run.getId());
            return base > 0 ? base : null;
        } catch (RuntimeException e) {
            log.warn("会话投影回读 run 排序基址失败: requestId={}", requestId, e);
            return null;
        }
    }

    /**
     * 每个用户可见轮次一行 turnHeader + 一行 userInput。
     * 续跑 run 共享同一 turnId，因此不会重复生成用户输入。
     */
    private List<ConversationRow> turnHeaderRows(List<DialogueRunView> turnRuns,
                                                 String turnId,
                                                 List<ConversationRow> turnRows) {
        if (turnRuns == null || turnRuns.isEmpty() || StringUtils.isBlank(turnId)) {
            return List.of();
        }
        DialogueRunView turnRun = turnRuns.get(0);
        DialogueRunView latestRun = turnRuns.get(turnRuns.size() - 1);
        ConversationRowStatus turnStatus =
                ConversationRowStatus.fromRunStatus(latestRun.getStatus());
        long base = ConversationRowMapper.orderBase(turnRun);
        LocalDateTime turnTime = turnRun.getStartedAt() != null
                ? turnRun.getStartedAt()
                : turnRun.getCreateTime();
        String timestamp = iso(turnTime);
        String query = StringUtils.defaultString(turnRun.getQueryText());
        String origin = turnOrigin(turnRun);
        TurnOriginMeta originMeta = turnOriginMeta(turnRun, origin);
        // 运行中的轮次不下发 activeMs；前端运行态用 startedAt + now 显示，
        // 避免续跑轮把上一段的结束时间当成整轮时长。
        Long activeMs = turnStatus.terminal()
                ? turnActiveMs(turnRuns, turnTime)
                : null;

        Map<String, Object> headerPayload = new LinkedHashMap<>();
        String headerTitle = originMeta != null && StringUtils.isNotBlank(originMeta.getTitle())
                ? originMeta.getTitle()
                : TurnOrigin.BACKGROUND_RESULT.equals(origin)
                ? "后台任务结果"
                : title(query);
        headerPayload.put("title", headerTitle);
        headerPayload.put("startedAt", timestamp);
        headerPayload.put("state", turnStatus.wireValue());
        headerPayload.put("status", turnStatus.wireValue());
        boolean hasAnswer = ConversationRunOutcomes.hasUserFacingAnswer(turnRows)
                || ConversationRunOutcomes.hasUserFacingAnswer(latestRun.getFinalSummaryText());
        boolean closed = turnStatus.terminal();
        String conclusionRowId = closed
                ? ConversationRowMapper.resolveTurnConclusionRowId(
                        turnRows, latestRun.getRequestId())
                : null;
        int demoted = ConversationRowMapper.demoteNonConclusionFinals(
                turnRows, conclusionRowId);
        if (demoted > 0) {
            log.debug("轮次终答降级: turnId={} conclusionRowId={} demoted={}",
                    turnId, conclusionRowId, demoted);
        }
        headerPayload.put("closed", closed);
        headerPayload.put("conclusionRowId", conclusionRowId);
        headerPayload.put("runOutcome",
                ConversationRunOutcomes.resolve(turnStatus, hasAnswer));
        headerPayload.put("runKind", ExecutionLedgerConstants.resolveRunKind(
                turnRun.getTriggerSource(), query));
        headerPayload.put("origin", origin);
        if (originMeta != null) {
            headerPayload.put("originMeta", originMetaMap(originMeta));
        }
        headerPayload.put("runIds", turnRuns.stream()
                .map(DialogueRunView::getRequestId)
                .filter(StringUtils::isNotBlank)
                .toList());
        long toolCount = turnRows == null ? 0 : turnRows.stream()
                .filter(row -> row.getKind() == ConversationRowKind.TOOL_CALL)
                .count();
        long reasoningCount = turnRows == null ? 0 : turnRows.stream()
                .filter(row -> row.getKind() == ConversationRowKind.REASONING)
                .count();
        headerPayload.put("hasToolFailure", ConversationRunOutcomes.hasToolFailure(turnRows));
        headerPayload.put("toolCount", toolCount);
        headerPayload.put("stepCount", turnRows == null ? 0 : turnRows.size());
        headerPayload.put("hasTrajectory", toolCount > 0 || reasoningCount > 0);
        headerPayload.put("workSegments", workSegments(turnRuns));
        LocalDateTime endedAt = latestRun.getFinishedAt();
        if (endedAt != null) {
            headerPayload.put("endedAt", iso(endedAt));
        }
        if (activeMs != null) {
            headerPayload.put("activeMs", activeMs);
            headerPayload.put("durationMs", activeMs);
        } else if (turnRun.getDurationMs() != null) {
            headerPayload.put("durationMs", turnRun.getDurationMs());
        }

        Map<String, Object> inputPayload = new LinkedHashMap<>();
        inputPayload.put("text", query);
        inputPayload.put("attachments", inputAttachments(turnRun));
        inputPayload.put("accepted", true);

        List<ConversationRow> rows = new ArrayList<>(2);
        rows.add(row("turn:" + turnId + ":header", turnRun, turnId,
                ConversationRowKind.TURN_HEADER, base - 2, headerPayload, timestamp, turnStatus));
        if (TurnOrigin.USER_INPUT.equals(origin) && StringUtils.isNotBlank(query)) {
            rows.add(row("turn:" + turnId, turnRun, turnId, ConversationRowKind.USER_INPUT,
                    base - 1, inputPayload, timestamp, ConversationRowStatus.COMPLETED));
        }
        return rows;
    }

    private static String turnOrigin(DialogueRunView run) {
        if (run == null) {
            return TurnOrigin.USER_INPUT;
        }
        if (StringUtils.isNotBlank(run.getTurnOrigin())) {
            return TurnOrigin.normalize(run.getTurnOrigin());
        }
        String query = StringUtils.trimToEmpty(run.getQueryText());
        boolean background = ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK
                .equalsIgnoreCase(StringUtils.trimToEmpty(run.getTriggerSource()))
                && (query.isEmpty()
                || ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY.equals(query));
        return background ? TurnOrigin.BACKGROUND_RESULT : TurnOrigin.USER_INPUT;
    }

    private static TurnOriginMeta turnOriginMeta(DialogueRunView run, String origin) {
        if (!TurnOrigin.BACKGROUND_RESULT.equals(origin) || run == null) {
            return null;
        }
        String raw = StringUtils.trimToNull(run.getTurnOriginMetaJson());
        if (raw == null) {
            return null;
        }
        try {
            JSONObject json = JSON.parseObject(raw);
            if (json == null) {
                return null;
            }
            return TurnOriginMeta.builder()
                    .backgroundSource(StringUtils.trimToNull(
                            json.getString("backgroundSource")))
                    .workId(StringUtils.trimToNull(json.getString("workId")))
                    .title(StringUtils.trimToNull(json.getString("title")))
                    .build();
        } catch (RuntimeException e) {
            log.warn("后台结果轮元数据解析失败: requestId={}", run.getRequestId());
            return null;
        }
    }

    private static Map<String, Object> originMetaMap(TurnOriginMeta meta) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(meta.getBackgroundSource())) {
            map.put("backgroundSource", meta.getBackgroundSource());
        }
        if (StringUtils.isNotBlank(meta.getWorkId())) {
            map.put("workId", meta.getWorkId());
        }
        if (StringUtils.isNotBlank(meta.getTitle())) {
            map.put("title", meta.getTitle());
        }
        return map;
    }

    /**
     * 轮次的真实工作时长：从首 run 开始到最后一个 run 收口。
     * 运行中或账本缺结束时间时返回 null，前端只在运行中才用 now 计算。
     */
    private Long turnActiveMs(List<DialogueRunView> turnRuns,
                              LocalDateTime startedAt) {
        if (startedAt == null) {
            return null;
        }
        LocalDateTime endedAt = null;
        for (DialogueRunView run : turnRuns) {
            LocalDateTime finishedAt = run.getFinishedAt();
            if (finishedAt != null && (endedAt == null || finishedAt.isAfter(endedAt))) {
                endedAt = finishedAt;
            }
        }
        if (endedAt == null) {
            return null;
        }
        long ms = Duration.between(startedAt, endedAt).toMillis();
        return ms >= 0 ? ms : null;
    }

    /** 每个 run 一段工作区间；续跑轮只是追加一段，不改写前一段。 */
    private List<Map<String, Object>> workSegments(List<DialogueRunView> turnRuns) {
        List<Map<String, Object>> segments = new ArrayList<>(turnRuns.size());
        for (DialogueRunView run : turnRuns) {
            Map<String, Object> segment = new LinkedHashMap<>();
            segment.put("runId", run.getRequestId());
            segment.put("state",
                    ConversationRowStatus.fromRunStatus(run.getStatus()).wireValue());
            LocalDateTime startedAt = run.getStartedAt() != null
                    ? run.getStartedAt()
                    : run.getCreateTime();
            if (startedAt != null) {
                segment.put("startedAt", iso(startedAt));
            }
            if (run.getFinishedAt() != null) {
                segment.put("endedAt", iso(run.getFinishedAt()));
            }
            segments.add(segment);
        }
        return segments;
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
            attachment.put("relativePath", StringUtils.defaultIfBlank(
                    ArtifactRelativePath.resolve(artifact),
                    StringUtils.defaultString(artifact.getStorageKey())));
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
        SessionProjection projection = SessionProjection.rebuild(
                sessionId,
                List.of(),
                false,
                session == null
                        ? ConversationRowStatus.COMPLETED
                        : ConversationRowStatus.fromRunStatus(session.getStatus()),
                session == null ? null : session.getLatestRequestId()
        );
        projection.setQueue(queueItems(sessionId));
        return projection;
    }

    private List<ConversationSessionState.QueueItem> queueItems(String sessionId) {
        if (sessionInboxPort == null || StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        List<SessionInboxItem> items;
        try {
            items = sessionInboxPort.listOutstandingUserMessages(sessionId, QUEUE_LIMIT);
        } catch (RuntimeException e) {
            log.warn("会话队列读取失败，按空队列降级: sessionId={}", sessionId, e);
            return List.of();
        }
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<ConversationSessionState.QueueItem> queue = new ArrayList<>(items.size());
        for (SessionInboxItem item : items) {
            if (item == null || item.getId() == null || !item.isQueueVisible()) {
                continue;
            }
            String text = StringUtils.defaultString(
                    SessionInboxPayloads.userText(item.getPayloadJson()));
            boolean failed = SessionInboxItem.STATE_FAILED.equals(item.getState());
            queue.add(ConversationSessionState.QueueItem.builder()
                    .itemId(String.valueOf(item.getId()))
                    .clientMessageId(item.getIdempotencyKey())
                    .state(item.getState())
                    .preview(preview(text))
                    .createdAt(item.getCreatedAtMs() == null
                            ? null
                            : java.time.Instant.ofEpochMilli(item.getCreatedAtMs()).toString())
                    .canCancel(SessionInboxItem.STATE_PENDING.equals(item.getState())
                            || SessionInboxItem.STATE_HELD.equals(item.getState())
                            || failed)
                    .canResume(SessionInboxItem.STATE_HELD.equals(item.getState()))
                    .canRetry(failed)
                    .attemptCount(item.attemptCount())
                    .lastErrorCode(item.getLastErrorCode())
                    .lastErrorMsg(item.getLastErrorMsg())
                    .build());
        }
        return queue;
    }

    private static String preview(String text) {
        String value = StringUtils.trimToEmpty(text).replaceAll("\\s+", " ");
        if (value.length() <= QUEUE_PREVIEW_CHARS) {
            return value;
        }
        return value.substring(0, QUEUE_PREVIEW_CHARS) + "…";
    }

    /**
     * 会话诊断：只返回身份、状态、计数与耗时，不返回任何正文。
     */
    public Map<String, Object> diagnostics(String sessionId) {
        LiveSession live = liveSessions.get(sessionId);
        if (live != null) {
            live.flushPendingDeltas();
        }
        SessionProjection projection = live != null
                ? live.projection
                : coldProjection(sessionId, null);
        List<ConversationRow> rows = projection.rows();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sessionId);
        result.put("logEpoch", projection.logEpoch());
        result.put("seq", projection.seq());
        result.put("watermark", projection.seq());
        result.put("status", projection.status());
        result.put("rowCount", rows.size());

        Map<String, Object> liveInfo = new LinkedHashMap<>();
        liveInfo.put("active", live != null);
        liveInfo.put("sinks", live == null ? 0 : live.sinks.size());
        liveInfo.put("liveSessions", liveSessions.size());
        liveInfo.put("startedAt", live == null ? null : live.startedAt);
        liveInfo.put("lastFrameAt", live == null ? null : live.lastFrameAt);
        liveInfo.put("completed", live == null || live.completed);
        liveInfo.put("retainedIdle", live != null && live.sinks.isEmpty()
                && live.retentionTask != null);
        result.put("live", liveInfo);
        Map<String, Object> deltaLog = new LinkedHashMap<>();
        deltaLog.put("size", projection.deltaLogSize());
        deltaLog.put("estimatedBytes", projection.deltaLogEstimatedBytes());
        deltaLog.put("earliestSeq", projection.deltaLogEarliestSeq());
        result.put("deltaLog", deltaLog);
        result.put("queue", queueCounts(sessionId));

        List<String> duplicateRowIds = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<String> missingOrderKeys = new ArrayList<>();
        List<String> rowsWithoutIdentity = new ArrayList<>();
        for (ConversationRow row : rows) {
            if (!seen.add(row.getRowId())) {
                duplicateRowIds.add(row.getRowId());
            }
            if (row.getOrderKey() <= 0) {
                missingOrderKeys.add(row.getRowId());
            }
            if (StringUtils.isBlank(row.getRunId()) || StringUtils.isBlank(row.getTurnId())) {
                rowsWithoutIdentity.add(row.getRowId());
            }
        }
        Map<String, Object> inconsistencies = new LinkedHashMap<>();
        inconsistencies.put("duplicateRowIds", duplicateRowIds);
        inconsistencies.put("missingOrderKeys", missingOrderKeys);
        inconsistencies.put("rowsWithoutIdentity", rowsWithoutIdentity);
        result.put("inconsistencies", inconsistencies);
        return result;
    }

    /**
     * 当前进程里仍持有观察连接的会话数。用于连接预算诊断，
     * 不参与投影语义。
     */
    public int liveSessionCount() {
        return liveSessions.size();
    }

    /**
     * live / cold 逐行对比。字段只比较 kind / status / orderKey / payloadHash。
     */
    public Map<String, Object> diff(String sessionId, Integer tailRuns) {
        SessionProjection cold = coldProjectionFresh(sessionId, tailRuns);
        LiveSession live = liveSessions.get(sessionId);
        List<ConversationRow> liveRows = live == null ? cold.rows() : live.projection.rows();

        Map<String, ConversationRow> coldById = byRowId(cold.rows());
        Map<String, ConversationRow> liveById = byRowId(liveRows);
        List<String> missingInLive = new ArrayList<>();
        List<String> extraInLive = new ArrayList<>();
        List<Map<String, Object>> fieldDiffs = new ArrayList<>();
        int compared = 0;
        for (Map.Entry<String, ConversationRow> entry : coldById.entrySet()) {
            ConversationRow liveRow = liveById.get(entry.getKey());
            if (liveRow == null) {
                missingInLive.add(entry.getKey());
                continue;
            }
            compared++;
            ConversationRow coldRow = entry.getValue();
            addFieldDiff(fieldDiffs, entry.getKey(), "kind",
                    coldRow.getKind(), liveRow.getKind());
            addFieldDiff(fieldDiffs, entry.getKey(), "status",
                    coldRow.getStatus(), liveRow.getStatus());
            addFieldDiff(fieldDiffs, entry.getKey(), "orderKey",
                    coldRow.getOrderKey(), liveRow.getOrderKey());
            addFieldDiff(fieldDiffs, entry.getKey(), "payloadHash",
                    payloadHash(coldRow), payloadHash(liveRow));
        }
        for (String rowId : liveById.keySet()) {
            if (!coldById.containsKey(rowId)) {
                extraInLive.add(rowId);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("same", missingInLive.isEmpty()
                && extraInLive.isEmpty() && fieldDiffs.isEmpty());
        result.put("comparedRows", compared);
        result.put("missingInLive", missingInLive);
        result.put("extraInLive", extraInLive);
        result.put("fieldDiffs", fieldDiffs);
        return result;
    }

    private Map<String, Object> queueCounts(String sessionId) {
        List<ConversationSessionState.QueueItem> items = queueItems(sessionId);
        int pending = 0;
        int claimed = 0;
        int held = 0;
        for (ConversationSessionState.QueueItem item : items) {
            if (SessionInboxItem.STATE_PENDING.equals(item.getState())) {
                pending++;
            } else if (SessionInboxItem.STATE_CLAIMED.equals(item.getState())) {
                claimed++;
            } else if (SessionInboxItem.STATE_HELD.equals(item.getState())) {
                held++;
            }
        }
        int cancelled = sessionInboxPort == null
                ? 0
                : sessionInboxPort.countCancelledUserMessages(sessionId);
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("pending", pending);
        counts.put("claimed", claimed);
        counts.put("held", held);
        counts.put("cancelled", cancelled);
        counts.put("total", items.size());
        return counts;
    }

    private static Map<String, ConversationRow> byRowId(List<ConversationRow> rows) {
        Map<String, ConversationRow> map = new LinkedHashMap<>();
        for (ConversationRow row : rows) {
            map.put(row.getRowId(), row);
        }
        return map;
    }

    private static void addFieldDiff(List<Map<String, Object>> diffs,
                                     String rowId,
                                     String field,
                                     Object cold,
                                     Object live) {
        if (java.util.Objects.equals(cold, live)) {
            return;
        }
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("rowId", rowId);
        diff.put("field", field);
        diff.put("cold", cold);
        diff.put("live", live);
        diffs.add(diff);
    }

    private static String payloadHash(ConversationRow row) {
        Map<String, Object> payload = row.getPayload() == null
                ? Map.of()
                : new java.util.TreeMap<>(row.getPayload());
        return Integer.toHexString(String.valueOf(payload).hashCode());
    }

    private boolean isContinuation(DialogueRunView run) {
        return run != null && StringUtils.startsWith(run.getRequestId(), RESUME_REQUEST_ID_PREFIX);
    }

    /**
     * 新数据用显式 turnId 表达续跑；resume_ 前缀只服务旧账本只读回放。
     */
    private boolean hasContinuationMarker(DialogueRunView run) {
        if (run == null) {
            return false;
        }
        String explicit = StringUtils.trimToNull(run.getTurnId());
        if (explicit != null) {
            return !StringUtils.equals(explicit, run.getRequestId());
        }
        return isContinuation(run);
    }

    /**
     * 结构化 turnId 优先；旧数据没有 turnId 时才退回 resume_ 前缀。
     */
    private String resolveTurnId(DialogueRunView run, String currentTurnId) {
        if (run == null) {
            return currentTurnId;
        }
        String explicit = StringUtils.trimToNull(run.getTurnId());
        if (explicit != null) {
            return explicit;
        }
        if (isContinuation(run) && StringUtils.isNotBlank(currentTurnId)) {
            return currentTurnId;
        }
        return run.getRequestId();
    }

    private boolean needsTurnStart(DialogueRunView run) {
        if (run == null) {
            return false;
        }
        String explicit = StringUtils.trimToNull(run.getTurnId());
        return explicit != null
                ? !StringUtils.equals(explicit, run.getRequestId())
                : isContinuation(run);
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

    private void invalidateColdCache(String sessionId) {
        String prefix = sessionId + "|";
        synchronized (coldCache) {
            coldCache.keySet().removeIf(key -> key.startsWith(prefix));
        }
    }

    private void publish(ConversationProjectionTelemetryEvent.Metric metric, String reason) {
        publish(metric, reason, 1L);
    }

    private void publish(ConversationProjectionTelemetryEvent.Metric metric,
                         String reason,
                         long count) {
        if (eventPublisher == null) {
            return;
        }
        try {
            eventPublisher.publishEvent(
                    new ConversationProjectionTelemetryEvent(metric, reason, count));
        } catch (RuntimeException e) {
            log.debug("会话投影遥测事件发布失败: metric={} reason={}", metric, reason, e);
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
     * 单个观察连接。初始帧同步下发，实时帧进单连接有界待发队列
     * 异步排空：慢消费者只堵自己，不堵广播线程与其他连接。
     * 待发条数/估算字节双上限，超限清队列并标记 resync，
     * 排空到标记时以最新快照收口，期间增量丢弃（快照覆盖）。
     * continuous 直通队列（会话级合并窗已节流），replayable
     * 先攒约 120ms 窗过滤，终态/审批/通知立即 flush 进队列。
     */
    private static final class Sink implements Consumer<ConversationFrame> {

        /** 队列条目：frame 为 null 表示 resync 标记，排空时生成快照。 */
        private record Queued(ConversationFrame frame, long bytes) {
        }

        private final Consumer<ConversationFrame> target;
        private final List<ConversationFrame> pending = new ArrayList<>();
        private final boolean summary;
        private final ConversationDelivery delivery;
        private final ConversationDeliveryFilter filter;
        private final int maxPendingFrames;
        private final long maxPendingBytes;
        private final java.util.function.Supplier<ConversationFrame> resyncSnapshot;
        private final Runnable onResync;
        private final List<ConversationFrame> replayBuffer = new ArrayList<>();
        private final java.util.ArrayDeque<Queued> queue = new java.util.ArrayDeque<>();
        private long pendingBytes;
        private long replayBytes;
        private boolean draining;
        private boolean resyncPending;
        private String coveredEpoch;
        private long coveredSeq = -1L;
        private ScheduledFuture<?> replayTask;
        private boolean live;
        private boolean closed;

        private Sink(Consumer<ConversationFrame> target,
                     boolean summary,
                     ConversationDelivery delivery,
                     java.util.function.Function<String, ConversationRow> rowLookup,
                     int maxPendingFrames,
                     long maxPendingBytes,
                     java.util.function.Supplier<ConversationFrame> resyncSnapshot,
                     Runnable onResync) {
            this.target = target;
            this.summary = summary;
            this.delivery = delivery;
            this.filter = new ConversationDeliveryFilter(delivery, summary, rowLookup);
            this.maxPendingFrames = maxPendingFrames;
            this.maxPendingBytes = maxPendingBytes;
            this.resyncSnapshot = resyncSnapshot;
            this.onResync = onResync;
        }

        @Override
        public synchronized void accept(ConversationFrame frame) {
            if (closed) {
                return;
            }
            if (!live) {
                pending.add(frame);
                return;
            }
            if (!filter.isReplayable()) {
                enqueue(frame);
                return;
            }
            replayBuffer.add(frame);
            replayBytes += estimateFrameBytes(frame);
            if (isImmediateFrame(frame)
                    || replayBuffer.size() >= maxPendingFrames
                    || replayBytes > maxPendingBytes) {
                flushReplayBufferLocked();
            } else if (replayTask == null) {
                replayTask = COALESCE_SCHEDULER.schedule(
                        this::flushReplayBuffer,
                        delivery.sinkFlushMillis(), TimeUnit.MILLISECONDS);
            }
        }

        private boolean isImmediateFrame(ConversationFrame frame) {
            if (!ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())) {
                return true;
            }
            return frame.getPayload() instanceof ConversationFramePayload.Delta payload
                    && ConversationDeltaCoalescer.isImmediate(payload.delta());
        }

        private synchronized void flushReplayBuffer() {
            flushReplayBufferLocked();
        }

        private void flushReplayBufferLocked() {
            if (replayTask != null) {
                replayTask.cancel(false);
                replayTask = null;
            }
            if (replayBuffer.isEmpty() || closed) {
                replayBuffer.clear();
                replayBytes = 0;
                return;
            }
            List<ConversationFrame> batch = new ArrayList<>(replayBuffer);
            replayBuffer.clear();
            replayBytes = 0;
            for (ConversationFrame frame : filter.transform(batch)) {
                enqueue(frame);
            }
        }

        /** 入有界队列；调用方持本 Sink 锁。 */
        private void enqueue(ConversationFrame frame) {
            if (closed) {
                return;
            }
            if (ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())) {
                // 快照收口：清掉被它覆盖的待发帧，只留快照本身。
                queue.clear();
                pendingBytes = 0;
                resyncPending = false;
                coveredEpoch = frame.getLogEpoch();
                coveredSeq = frame.getSeq();
                queue.addLast(new Queued(frame, estimateFrameBytes(frame)));
                pendingBytes += estimateFrameBytes(frame);
                scheduleDrainLocked();
                return;
            }
            if (resyncPending
                    && ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())) {
                // resync 快照生成时覆盖这些增量，丢弃防积压。
                return;
            }
            long bytes = estimateFrameBytes(frame);
            boolean overflow = !queue.isEmpty()
                    && (queue.size() + 1 > maxPendingFrames
                    || pendingBytes + bytes > maxPendingBytes);
            if (overflow) {
                queue.clear();
                pendingBytes = 0;
                resyncPending = true;
                queue.addLast(new Queued(null, 0));
                onResync.run();
                scheduleDrainLocked();
                return;
            }
            queue.addLast(new Queued(frame, bytes));
            pendingBytes += bytes;
            scheduleDrainLocked();
        }

        private void scheduleDrainLocked() {
            if (draining || closed) {
                return;
            }
            draining = true;
            SINK_DRAIN_EXECUTOR.execute(this::drain);
        }

        /** 单连接串行排空；慢消费者只堵本线程。 */
        private void drain() {
            while (true) {
                Queued next;
                synchronized (this) {
                    next = queue.pollFirst();
                    if (next == null || closed) {
                        draining = false;
                        if (closed) {
                            queue.clear();
                            pendingBytes = 0;
                        }
                        return;
                    }
                    pendingBytes = Math.max(0, pendingBytes - next.bytes());
                }
                try {
                    if (next.frame() == null) {
                        ConversationFrame snapshot = resyncSnapshot.get();
                        synchronized (this) {
                            resyncPending = false;
                            coveredEpoch = snapshot.getLogEpoch();
                            coveredSeq = snapshot.getSeq();
                        }
                        for (ConversationFrame frame
                                : filter.transform(List.of(snapshot))) {
                            target.accept(frame);
                        }
                        continue;
                    }
                    ConversationFrame frame = next.frame();
                    synchronized (this) {
                        if (coveredSeq >= 0
                                && ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())
                                && StringUtils.equals(frame.getLogEpoch(), coveredEpoch)
                                && frame.getSeq() <= coveredSeq) {
                            continue;
                        }
                    }
                    target.accept(frame);
                } catch (RuntimeException e) {
                    log.debug("会话投影下发失败: frameType={}",
                            next.frame() == null ? "resync" : next.frame().getFrameType(), e);
                }
            }
        }

        synchronized void close() {
            closed = true;
            if (replayTask != null) {
                replayTask.cancel(false);
                replayTask = null;
            }
            replayBuffer.clear();
            replayBytes = 0;
            pending.clear();
            queue.clear();
            pendingBytes = 0;
            resyncPending = false;
        }

        private static long estimateFrameBytes(ConversationFrame frame) {
            if (frame.getPayload() instanceof ConversationFramePayload.Delta payload) {
                return 128 + ConversationDeltaLog.estimateDelta(payload.delta());
            }
            if (frame.getPayload() instanceof ConversationFramePayload.Snapshot payload
                    && payload.snapshot() != null
                    && payload.snapshot().getRows() != null) {
                long total = 1024;
                for (ConversationRow row : payload.snapshot().getRows()) {
                    total += ConversationDeltaLog.estimateDelta(
                            ConversationDelta.builder()
                                    .op(ConversationDelta.OP_UPSERT_ROW).row(row).build());
                }
                return total;
            }
            if (frame.getPayload() instanceof ConversationFramePayload.Notice payload) {
                return 256 + String.valueOf(payload.notice()).length() * 2L;
            }
            return 256;
        }

        /**
         * 先发初始帧（hello + 快照或补发增量），再放行缓冲的实时帧；
         * 已被初始帧覆盖的同纪元增量直接丢弃，避免快照后重复应用。
         * 通知帧不占序号，照常送达。整段先过投递档位过滤，同步下发
         * 建立基线，之后实时帧走有界队列。
         */
        synchronized void deliverInitial(List<ConversationFrame> initial,
                                         String coveredEpoch,
                                         long coveredSeq) {
            List<ConversationFrame> sequence = new ArrayList<>(initial);
            for (ConversationFrame frame : pending) {
                if (ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())
                        && (!StringUtils.equals(frame.getLogEpoch(), coveredEpoch)
                        || frame.getSeq() <= coveredSeq)) {
                    continue;
                }
                sequence.add(frame);
            }
            pending.clear();
            this.coveredEpoch = coveredEpoch;
            this.coveredSeq = coveredSeq;
            live = true;
            for (ConversationFrame frame : filter.transform(sequence)) {
                target.accept(frame);
            }
        }
    }

    private final class LiveSession {

        private final String sessionId;
        private volatile SessionProjection projection;
        private volatile ConversationLiveProjector projector;
        private final CopyOnWriteArrayList<Sink> sinks =
                new CopyOnWriteArrayList<>();
        private final Object startupLock = new Object();
        private final List<AgentSessionStreamFrame> startupBuffer = new ArrayList<>();
        private final String startedAt = java.time.Instant.now().toString();
        private volatile String lastFrameAt;
        private boolean startupDone;
        private volatile boolean completed;
        private AutoCloseable subscription;
        private boolean subscriptionOpen;
        /** 断线保留宽限的拆解任务；有连接或被复用时取消。 */
        private ScheduledFuture<?> retentionTask;
        /** 合并窗内尚未下发的增量，只在持有本会话锁时读写。 */
        private final List<ConversationDelta> pendingDeltas = new ArrayList<>();
        private ScheduledFuture<?> coalesceTask;
        private long idleSinceMillis;

        private LiveSession(String sessionId,
                            SessionProjection projection,
                            ConversationLiveProjector projector) {
            this.sessionId = sessionId;
            this.projection = projection;
            this.projector = projector;
        }

        private void onFrame(AgentSessionStreamFrame frame) {
            lastFrameAt = java.time.Instant.now().toString();
            synchronized (startupLock) {
                if (!startupDone) {
                    startupBuffer.add(frame);
                    return;
                }
            }
            apply(frame);
        }

        /**
         * 用账本重建活投影，并给已有观察连接补一份同源快照。
         *
         * <p>活投影只是展示缓存；当它落后于账本（尤其是启动期创建的空气投影）
         * 时，必须以账本为准整体替换，而不是继续在空集合上等后续帧。</p>
         */
        private void resyncFromLedger(Integer tailRuns, String reason) {
            publish(ConversationProjectionTelemetryEvent.Metric.RESYNC, reason);
            SessionProjection rebuilt;
            try {
                rebuilt = coldProjectionFresh(sessionId, tailRuns);
            } catch (RuntimeException e) {
                log.warn("会话活投影按账本重建失败，保留现有快照: sessionId={}", sessionId, e);
                return;
            }
            if (rebuilt == null || rebuilt.rows().isEmpty()) {
                return;
            }
            List<Sink> targets;
            synchronized (this) {
                // 旧投影的未发增量先下发并进旧日志，再换投影发快照收口。
                flushPendingLocked();
                if (!projection.rows().isEmpty()
                        && projection.rows().size() >= rebuilt.rows().size()
                        && !completed) {
                    // 正常实时投影已经不比账本少，避免每个快照请求都重建。
                    return;
                }
                projection = rebuilt;
                projector = new ConversationLiveProjector(
                        sessionId,
                        rebuilt,
                        executionLedgerQueryService::queryRunPrompt,
                        SessionProjectionService.this::resolveRunTurnId,
                        SessionProjectionService.this::resolveRunOrderBase
                );
                targets = new ArrayList<>(sinks);
            }
            if (targets.isEmpty()) {
                return;
            }
            for (Sink target : targets) {
                try {
                    target.accept(snapshotFrame(sessionId, rebuilt, target.summary));
                } catch (RuntimeException e) {
                    log.debug("会话投影补发快照失败: sessionId={}", sessionId, e);
                }
            }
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
            if (subscriptionOpen) {
                finishStartup();
                return;
            }
            closeQuietly(this);
            try {
                subscription = agentSessionEventBus.subscribePersistent(
                        sessionId,
                        this::onFrame,
                        () -> {
                            completed = true;
                            teardownIfIdle(sessionId, this);
                        }
                );
                subscriptionOpen = true;
            } catch (RuntimeException e) {
                log.warn("会话投影恢复订阅失败，保留只读快照: sessionId={}", sessionId, e);
            }
            finishStartup();
        }

        private synchronized void apply(AgentSessionStreamFrame frame) {
            Map<String, Object> notice = noticePayload(frame);
            if (notice != null) {
                // 通知先于增量：工作区失效信号不能因为后续投影异常而丢失。
                broadcastNotice(notice);
            }
            List<ConversationDelta> deltas;
            try {
                deltas = new ArrayList<>(projector.onFrame(frame));
            } catch (RuntimeException e) {
                log.warn("会话投影应用实时帧失败: sessionId={}", sessionId, e);
                return;
            }
            deltas.addAll(refreshDirectoryDeltas(frame));
            deltas.addAll(projection.syncState(deltas));
            broadcast(deltas);
        }

        /**
         * 名册与后台任务状态是会话级事实，生命周期帧到达时必须在同一把会话锁里
         * 同步刷新，不能异步 fire-and-forget，否则并发子 Agent 的查询时序会覆盖新状态。
         */
        private List<ConversationDelta> refreshDirectoryDeltas(AgentSessionStreamFrame frame) {
            if (subagentDirectoryApplicationService == null
                    || !isDirectoryLifecycleFrame(frame)) {
                return List.of();
            }
            try {
                SubagentDirectoryApplicationService.Snapshot snapshot =
                        subagentDirectoryApplicationService.loadProjectionSnapshot(
                                sessionId,
                                collectSubAgentChildSessionIds(projection.rows()));
                List<ConversationDelta> deltas = new ArrayList<>();
                deltas.addAll(projection.setSubagents(snapshot.subagents()));
                deltas.addAll(projection.setBackgroundWorks(snapshot.backgroundWorks()));
                deltas.addAll(projection.reconcileSubagentDirectory(snapshot.entries()));
                return deltas;
            } catch (RuntimeException e) {
                log.warn("会话实时名册刷新失败，保留现有状态: sessionId={}", sessionId, e);
                return List.of();
            }
        }

        private boolean isDirectoryLifecycleFrame(AgentSessionStreamFrame frame) {
            if (frame == null) {
                return false;
            }
            String packageType = StringUtils.defaultString(frame.getPackageType());
            if ("run_wake".equals(packageType)
                    || "run_wake_failed".equals(packageType)
                    || "background_task_settled".equals(packageType)
                    || frame.isFinished()) {
                return true;
            }
            Map<String, Object> resultMap = frame.getResultMap();
            if (resultMap == null || resultMap.isEmpty()) {
                return false;
            }
            Object eventData = resultMap.get("eventData");
            Map<String, Object> source;
            if (eventData instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((key, value) -> {
                    if (key != null) {
                        copy.put(String.valueOf(key), value);
                    }
                });
                source = copy;
            } else {
                source = resultMap;
            }
            String logicalType = StreamPayloadResolver.resolve(source).logicalType();
            return "subagent_start".equals(logicalType)
                    || "subagent_end".equals(logicalType);
        }

        /**
         * 把控制帧翻译成轻量通知。未知类型返回 {@code null}，由调用方忽略。
         */
        private Map<String, Object> noticePayload(AgentSessionStreamFrame frame) {
            if (frame == null) {
                return null;
            }
            String packageType = StringUtils.defaultString(frame.getPackageType());
            Map<String, Object> source = frame.getResultMap() == null
                    ? Map.of()
                    : frame.getResultMap();
            Map<String, Object> payload = new LinkedHashMap<>();
            switch (packageType) {
                case "run_wake" -> {
                    payload.put("kind", "background.wake");
                    for (String key : List.of("requestId", "taskId", "triggerSource", "query",
                            "sessionId", "sourceRunId", "parentRequestId", "previousRequestId")) {
                        copyText(payload, key, source);
                    }
                    payload.putIfAbsent("requestId",
                            StringUtils.defaultString(frame.getRunId(), frame.getReqId()));
                }
                case "run_wake_failed" -> {
                    payload.put("kind", "background.wake_failed");
                    copyText(payload, "requestId", source);
                    payload.putIfAbsent("requestId",
                            StringUtils.defaultString(frame.getRunId(), frame.getReqId()));
                    if (StringUtils.isNotBlank(frame.getErrorMsg())) {
                        payload.put("errorMsg", frame.getErrorMsg());
                    }
                }
                case "background_task_settled" -> {
                    payload.put("kind", "background.settled");
                    for (String key : List.of("parentRequestId", "parentToolUseId", "taskId",
                            "status", "errorMsg", "childSessionId", "childRequestId",
                            "finishedAt")) {
                        copyText(payload, key, source);
                    }
                }
                default -> {
                    return null;
                }
            }
            return payload;
        }

        private void copyText(Map<String, Object> target, String key, Object source) {
            if (!(source instanceof Map<?, ?> map)) {
                return;
            }
            Object value = map.get(key);
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                target.put(key, value);
            }
        }

        private synchronized void broadcastNotice(Map<String, Object> payload) {
            // 通知不占序号，但不能越过合并窗里先到的增量。
            flushPendingLocked();
            ConversationFrame out = ConversationFrame.notice(
                    sessionId,
                    projection.logEpoch(),
                    projection.seq(),
                    new ConversationFramePayload.Notice(payload)
            );
            for (Consumer<ConversationFrame> sink : sinks) {
                try {
                    sink.accept(out);
                } catch (RuntimeException e) {
                    log.debug("会话通知推送失败: sessionId={}", sessionId, e);
                }
            }
        }

        private synchronized void settleHitl(String identity, Map<String, Object> patch) {
            List<ConversationDelta> deltas =
                    new ArrayList<>(projection.settleHitl(identity, patch));
            deltas.addAll(projection.syncState(deltas));
            broadcast(deltas);
        }

        private synchronized void refreshQueue() {
            List<ConversationDelta> deltas = projection.setQueue(queueItems(sessionId));
            broadcast(deltas);
        }

        private synchronized void publishContextUsage(
                ConversationSessionState.ContextUsage usage) {
            broadcast(projection.setContextUsage(usage));
        }

        /**
         * 广播增量：先进合并窗，终态/审批/错误/remove 立即 flush，
         * 其余流式增量攒满一个合并窗后合并下发。合并后的帧才编号、
         * 进增量日志，补发与实时一致，水位语义不变。
         */
        private synchronized void broadcast(List<ConversationDelta> deltas) {
            if (deltas == null || deltas.isEmpty()) {
                return;
            }
            pendingDeltas.addAll(deltas);
            boolean immediate = deltas.stream()
                    .anyMatch(ConversationDeltaCoalescer::isImmediate);
            if (immediate || pendingDeltas.size() >= MAX_COALESCE_PENDING
                    || coalesceFlushMillis <= 0) {
                flushPendingLocked();
                return;
            }
            if (coalesceTask == null) {
                coalesceTask = COALESCE_SCHEDULER.schedule(
                        this::flushPendingDeltas,
                        coalesceFlushMillis, TimeUnit.MILLISECONDS);
            }
        }

        /** 收口合并窗（可重入调用方须已持锁时用 {@link #flushPendingLocked}）。 */
        private synchronized void flushPendingDeltas() {
            flushPendingLocked();
        }

        /** 调用方须持有本会话锁。合并、编号、进日志、下发一气呵成。 */
        private void flushPendingLocked() {
            if (coalesceTask != null) {
                coalesceTask.cancel(false);
                coalesceTask = null;
            }
            if (pendingDeltas.isEmpty()) {
                return;
            }
            List<ConversationDelta> merged =
                    ConversationDeltaCoalescer.coalesce(pendingDeltas);
            pendingDeltas.clear();
            for (ConversationDelta delta : merged) {
                String sentAt = java.time.Instant.now().toString();
                SessionProjection.SequencedDelta sequenced =
                        projection.recordDelta(delta, sentAt);
                ConversationFrame out = deltaFrame(
                        sessionId, projection.logEpoch(), sequenced);
                for (Consumer<ConversationFrame> sink : sinks) {
                    try {
                        sink.accept(out);
                    } catch (RuntimeException e) {
                        log.debug("会话投影下发失败: sessionId={}", sessionId, e);
                    }
                }
            }
        }
    }
}
