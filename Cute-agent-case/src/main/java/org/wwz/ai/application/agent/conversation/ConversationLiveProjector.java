package org.wwz.ai.application.agent.conversation;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.TurnOrigin;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.timeline.StreamPayloadResolver;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemProjection;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 实时帧 → 会话行增量。
 *
 * <p>与冷回放共用 {@link TimelineItemProjection} 和 {@link ConversationRowMapper}：
 * 实时链路只多负责“轮次归属”和“增量还是整行”，不重新解释事件语义。</p>
 */
@Slf4j
public final class ConversationLiveProjector {

    private static final String RESUME_REQUEST_ID_PREFIX = "resume_";
    private static final Set<String> NON_RENDERABLE_PACKAGE_TYPES = Set.of(
            "heartbeat",
            "follow_pending",
            "follow_idle",
            "stream_settle",
            "background_task_settled",
            "run_wake",
            "run_wake_failed"
    );

    private final String sessionId;
    private final SessionProjection projection;
    /**
     * 事件帧没有携带 query 时，从 Execution Ledger 回读 run 的原始提示词。
     * 用户输入是账本事实，不是瞬时帧的可选字段。
     */
    private final Function<String, String> runPromptResolver;
    /**
     * 续跑语义以账本持久化的 turnId 为准；只有旧 run 缺 turnId 时才回退
     * {@code resume_} 前缀，不能再把请求 ID 形状当成轮次事实。
     */
    private final Function<String, String> turnIdResolver;
    /**
     * run 数据库 id 号段基址（runDbId×10⁶），与冷回放同一公式。
     * 实时行不再用到达顺序流水号，否则与冷号混排必然错序。
     */
    private final Function<String, Long> runOrderBaseResolver;
    private final Map<String, Long> runOrderBases = new HashMap<>();
    private final Set<String> provisionalOrderBaseRuns = new HashSet<>();
    private final Set<String> initializedTurns = new HashSet<>();
    /** run_wake 是控制帧，但它的来源语义要留给后续内容帧建轮次头。 */
    private final Map<String, String> runKinds = new HashMap<>();
    private final Map<String, String> runOrigins = new HashMap<>();
    private final Map<String, TurnOriginMeta> runOriginMeta = new HashMap<>();
    private String currentRunId;
    private String currentTurnId;

    public ConversationLiveProjector(String sessionId, SessionProjection projection) {
        this(sessionId, projection, null);
    }

    public ConversationLiveProjector(String sessionId,
                                     SessionProjection projection,
                                     Function<String, String> runPromptResolver) {
        this(sessionId, projection, runPromptResolver, null);
    }

    public ConversationLiveProjector(String sessionId,
                                     SessionProjection projection,
                                     Function<String, String> runPromptResolver,
                                     Function<String, String> turnIdResolver) {
        this(sessionId, projection, runPromptResolver, turnIdResolver, null);
    }

    public ConversationLiveProjector(String sessionId,
                                     SessionProjection projection,
                                     Function<String, String> runPromptResolver,
                                     Function<String, String> turnIdResolver,
                                     Function<String, Long> runOrderBaseResolver) {
        this.sessionId = sessionId;
        this.projection = projection;
        this.runPromptResolver = runPromptResolver;
        this.turnIdResolver = turnIdResolver;
        this.runOrderBaseResolver = runOrderBaseResolver;
        // 从已有行恢复游标：mid-run 连接时第一帧不能把已经落好的轮次
        // 当成“新的一轮”再生成一份 turnHeader/userInput。
        List<ConversationRow> rows = projection.rows();
        if (!rows.isEmpty()) {
            ConversationRow last = rows.get(rows.size() - 1);
            this.currentTurnId = last.getTurnId();
            this.currentRunId = last.getRunId();
        }
    }

    public SessionProjection projection() {
        return projection;
    }

    /**
     * 消费一帧实时事件，返回需要推给客户端的增量。
     */
    public synchronized List<ConversationDelta> onFrame(AgentSessionStreamFrame frame) {
        List<ConversationDelta> deltas = new ArrayList<>();
        ConversationSessionState.ContextUsage usage = contextUsage(frame);
        if (usage != null) {
            deltas.addAll(projection.setContextUsage(usage));
        }
        deltas.addAll(projectFrame(frame));
        deltas.addAll(advanceSessionState(frame));
        return deltas;
    }

    /**
     * {@code context_usage} 是会话级状态，不是一行；行投影会把它当噪音丢弃，
     * 这里必须在丢弃前截获，否则上下文用量永远停在 0。
     */
    private ConversationSessionState.ContextUsage contextUsage(
            AgentSessionStreamFrame frame) {
        if (frame == null) {
            return null;
        }
        Map<String, Object> eventData = eventData(frame);
        if (eventData.isEmpty()) {
            return null;
        }
        StreamPayloadResolver.Resolved resolved =
                StreamPayloadResolver.resolve(eventData);
        if (!"context_usage".equals(resolved.logicalType())) {
            return null;
        }
        return ConversationSessionState.ContextUsage.fromPayload(
                resolved.flattened());
    }

    /**
     * 会话级状态只在这里推进：活投影不会因为新 run 启动而重建，
     * 所以 status/latestRequestId 必须跟着帧走，不能停在创建时。
     */
    private List<ConversationDelta> advanceSessionState(AgentSessionStreamFrame frame) {
        if (frame == null) {
            return List.of();
        }
        String packageType = StringUtils.defaultString(frame.getPackageType());
        if (!"run_wake".equals(packageType)
                && NON_RENDERABLE_PACKAGE_TYPES.contains(packageType)) {
            return List.of();
        }
        String runId = firstText(frame.getRunId(), frame.getReqId());
        if (StringUtils.isBlank(runId) || StringUtils.equals(runId, sessionId)) {
            return List.of();
        }
        return projection.advanceRun(runId, runStatus(frame));
    }

    private List<ConversationDelta> projectFrame(AgentSessionStreamFrame frame) {
        if (frame == null || StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        if (StringUtils.equals("run_wake", frame.getPackageType())) {
            String wakeRunId = firstText(frame.getRunId(), frame.getReqId());
            if (StringUtils.isNotBlank(wakeRunId)) {
                runKinds.put(wakeRunId, ExecutionLedgerConstants.RUN_KIND_BACKGROUND_WAKE);
                Map<String, Object> resultMap = frame.getResultMap();
                String origin = resultMap == null
                        ? TurnOrigin.BACKGROUND_RESULT
                        : StringUtils.defaultIfBlank(
                                firstText(resultMap.get("origin")),
                                TurnOrigin.BACKGROUND_RESULT);
                runOrigins.put(wakeRunId, TurnOrigin.normalize(origin));
                TurnOriginMeta meta = parseOriginMeta(
                        resultMap == null ? null : resultMap.get("originMeta"));
                if (meta != null) {
                    runOriginMeta.put(wakeRunId, meta);
                }
            }
            return List.of();
        }
        if (NON_RENDERABLE_PACKAGE_TYPES.contains(
                StringUtils.defaultString(frame.getPackageType()))) {
            return List.of();
        }
        Map<String, Object> eventData = eventData(frame);
        if (eventData.isEmpty()) {
            if (!frame.isFinished()) {
                return List.of();
            }
            // 终态帧绕过空检查：失败帧曾因 resultMap 为空被整帧丢弃，
            // 轮头收口永不执行、计时假活。生产者已补 eventData，这里再兜一层，
            // 用帧级 errorMsg/response 合成最小 result 事件走正常收口。
            eventData = new LinkedHashMap<>();
            eventData.put("messageType", "result");
            String terminalText = firstText(frame.getErrorMsg(), frame.getResponse(),
                    frame.getResponseAll());
            if (StringUtils.isNotBlank(terminalText)) {
                eventData.put("result", terminalText);
                eventData.put("errorMsg", terminalText);
            }
            eventData.put("status", StringUtils.defaultIfBlank(frame.getStatus(), "failed"));
            eventData.put("isFinal", true);
        }
        String runId = firstText(frame.getRunId(), eventData.get("runId"), frame.getReqId());
        if (StringUtils.isBlank(runId)) {
            return List.of();
        }
        if (StringUtils.equals(runId, sessionId)) {
            // run 与 session 是两套身份；控制帧若把作用域 ID 塞进 runId，
            // 不能让它长出一个永远 RUNNING 的“幽灵轮次”。
            log.debug("忽略以会话 ID 冒充 run 的帧: sessionId={} packageType={}",
                    sessionId, frame.getPackageType());
            return List.of();
        }

        if ("subagent_progress".equals(
                StreamPayloadResolver.resolve(eventData).logicalType())) {
            // 与 ZCode v4 对齐：progress 只补已有派发行的运行态，
            // 不创建 row、不创建 turn。子会话自己的心跳找不到派发行时直接丢弃。
            // progress 的 phase/status 在旧信封链的最内层，必须先摊平再读。
            return projection.applySubAgentProgress(
                    StreamPayloadResolver.resolve(eventData).flattened());
        }

        List<ConversationDelta> deltas = new ArrayList<>();
        // 临时号段的 run 每帧重试账本基址，查到即整轮平移纠正。
        orderBase(runId, deltas);
        deltas.addAll(ensureTurn(runId, frame));
        // 轮次头是实时创建的唯一“轮级状态”载体；run 收口时必须同步收敛，
        // 否则前端会一直显示“已工作 X”，即使所有工具和正文都已经结束。
        ConversationRowStatus terminal =
                frame.isFinished() && StringUtils.isNotBlank(currentTurnId)
                        ? runStatus(frame)
                        : null;
        if (terminal != null) {
            deltas.addAll(projection.finishRun(runId, terminal));
        }

        try {
            TimelineItemView item;
            try {
                item = TimelineItemProjection.projectEvent(
                        runId,
                        sessionId,
                        frame.getEventSeq(),
                        eventData,
                        frame.getStatus(),
                        frame.isFinished()
                );
            } catch (RuntimeException e) {
                log.warn("实时行投影失败，跳过该帧: sessionId={} runId={} eventSeq={}",
                        sessionId, runId, frame.getEventSeq(), e);
                return deltas;
            }

            ConversationRow row = ConversationRowMapper.mapItem(
                    currentTurnId,
                    runId,
                    sessionId,
                    runStatus(frame),
                    0L,
                    java.time.Instant.now().toString(),
                    item
            );
            if (row == null) {
                return deltas;
            }
            // 只给新行分配 run 号段内位置；已有行更新保留首见号，
            // 流式帧再多也不会把位置号段耗穿。
            ConversationRow existingRow = projection.row(row.getRowId());
            row.setOrderKey(existingRow != null
                    ? existingRow.getOrderKey()
                    : projection.reserveOrderKey(runId, orderBase(runId, deltas)));
            if (row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                    && StringUtils.isBlank(text(row))) {
                // 终态帧常常只带状态、不带正文；正文已经在流式帧里进过行集合。
                return deltas;
            }

            deltas.addAll(removeDispatchToolRow(row, eventData));
            deltas.addAll(removeSupersededHitlToolRow(row));
            List<ConversationDelta> toolInput = toolInputDeltas(row, eventData);
            if (!toolInput.isEmpty()) {
                deltas.addAll(toolInput);
            } else if (isAppend(eventData) && projection.row(row.getRowId()) != null) {
                deltas.addAll(projection.appendText(row.getRowId(), text(row)));
            } else {
                deltas.addAll(projection.upsert(row));
                noteToolInputStable(row, eventData);
            }
            return deltas;
        } finally {
            // 终答行必须先落进投影，轮次头才能判断这轮是 success 还是 incomplete。
            if (terminal != null) {
                deltas.addAll(updateTurnHeader(runId, terminal));
            }
        }
    }

    /**
     * 新 run 出现时补轮次头与用户输入；续跑 run 复用上一轮，不重复生成。
     */
    private List<ConversationDelta> ensureTurn(String runId, AgentSessionStreamFrame frame) {
        if (StringUtils.equals(runId, currentRunId)) {
            // 首帧可能只带正文、不带 query。后续帧仍是同一 run 时，不能直接早退：
            // 否则这一轮的 userInput 会永远缺失，只有刷新后的冷回放才补回来。
            return ensureUserInputIfMissing(runId, frame);
        }
        currentRunId = runId;
        String resolvedTurnId = resolveTurnId(runId, frame);
        boolean legacyContinuation = resolvedTurnId == null && isLegacyContinuation(runId);
        boolean continuation = StringUtils.isNotBlank(currentTurnId)
                && (StringUtils.equals(resolvedTurnId, currentTurnId)
                || legacyContinuation);
        List<ConversationDelta> turnDeltas = new ArrayList<>();
        if (!continuation) {
            if (legacyContinuation) {
                log.debug("续跑帧缺少所属轮次，退化为独立轮次: sessionId={} runId={} rows={}",
                        sessionId, runId, projection.rows().size());
            }
            currentTurnId = StringUtils.defaultIfBlank(resolvedTurnId, runId);
        } else {
            // 续跑 run 开始时，轮次头要从上一段终态重新打开；否则服务端状态
            // 会一直停在 COMPLETED，前端只能靠行状态猜“还在跑”。
            turnDeltas.addAll(reopenTurnHeader(runId));
        }
        if (!initializedTurns.add(currentTurnId)) {
            return turnDeltas;
        }

        String timestamp = java.time.Instant.now().toString();
        String query = resolveQuery(runId, frame);
        String origin = resolveOrigin(runId, frame);
        TurnOriginMeta originMeta = resolveOriginMeta(runId, frame, origin);
        boolean backgroundResult = TurnOrigin.BACKGROUND_RESULT.equals(origin);
        List<ConversationDelta> deltas = new ArrayList<>(turnDeltas);

        // 冷快照已经生成过这一轮的头部时，实时帧只允许补缺失的用户输入，
        // 不允许用“新一轮/空 query”覆盖账本里已经确定的事实。
        String headerRowId = "turn:" + currentTurnId + ":header";
        ConversationRow existingHeader = projection.row(headerRowId);
        if (existingHeader != null) {
            if (!backgroundResult
                    && StringUtils.isNotBlank(query)
                    && projection.row("turn:" + currentTurnId) == null) {
                deltas.addAll(projection.upsert(userInputRow(
                        runId, currentTurnId, query, timestamp,
                        existingHeader.getOrderKey() + 1)));
            }
            return deltas;
        }

        Map<String, Object> headerPayload = new LinkedHashMap<>();
        headerPayload.put("title", backgroundResult
                ? StringUtils.defaultIfBlank(
                originMeta == null ? null : originMeta.getTitle(), "后台任务结果")
                : title(query));
        headerPayload.put("startedAt", timestamp);
        headerPayload.put("state", ConversationRowStatus.RUNNING.wireValue());
        headerPayload.put("status", ConversationRowStatus.RUNNING.wireValue());
        headerPayload.put("runOutcome", ConversationRunOutcomes.RUNNING);
        headerPayload.put("closed", false);
        headerPayload.put("conclusionRowId", null);
        headerPayload.put("hasToolFailure", false);
        headerPayload.put("runKind", resolveRunKind(runId, frame, query));
        headerPayload.put("origin", origin);
        if (originMeta != null) {
            headerPayload.put("originMeta", originMetaMap(originMeta));
        }
        headerPayload.put("runIds", List.of(runId));
        Map<String, Object> segment = new LinkedHashMap<>();
        segment.put("runId", runId);
        segment.put("state", ConversationRowStatus.RUNNING.wireValue());
        segment.put("startedAt", timestamp);
        headerPayload.put("workSegments", List.of(segment));
        deltas.addAll(projection.upsert(ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId("turn:" + currentTurnId + ":header")
                .entityId("turn:" + currentTurnId + ":header")
                .sessionId(sessionId)
                .runId(runId)
                .turnId(currentTurnId)
                .kind(ConversationRowKind.TURN_HEADER)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(orderBase(runId, deltas) - 2)
                .createdAt(timestamp)
                .updatedAt(timestamp)
                .payload(headerPayload)
                .build()));

        if (!backgroundResult && StringUtils.isNotBlank(query)) {
            deltas.addAll(projection.upsert(userInputRow(
                    runId, currentTurnId, query, timestamp,
                    orderBase(runId, deltas) - 1)));
        }
        return deltas;
    }

    /**
     * run 的排序号段基址：优先账本数据库 id 公式（与冷回放同尺）；
     * 查不到时先用临时号段（现有最大值下一号段），后续帧查到真实
     * 基址再整轮平移纠正并广播 rekey 增量。
     */
    private long orderBase(String runId, List<ConversationDelta> deltas) {
        Long cached = runOrderBases.get(runId);
        if (cached != null && !provisionalOrderBaseRuns.contains(runId)) {
            return cached;
        }
        Long resolved = null;
        if (runOrderBaseResolver != null) {
            try {
                resolved = runOrderBaseResolver.apply(runId);
            } catch (RuntimeException e) {
                log.warn("实时投影回读 run 排序基址失败，先用临时号段: sessionId={} runId={}",
                        sessionId, runId, e);
            }
        }
        if (resolved != null && resolved > 0) {
            if (cached != null && provisionalOrderBaseRuns.remove(runId)) {
                deltas.addAll(projection.rekeyRunRows(runId, cached, resolved));
            }
            runOrderBases.put(runId, resolved);
            return resolved;
        }
        if (cached != null) {
            return cached;
        }
        long provisional = projection.provisionalOrderBase();
        runOrderBases.put(runId, provisional);
        provisionalOrderBaseRuns.add(runId);
        return provisional;
    }

    /** 续跑 run 开始：把轮次头从上一段终态重新打开，并追加一段工作区间。 */
    private List<ConversationDelta> reopenTurnHeader(String runId) {
        String headerRowId = "turn:" + currentTurnId + ":header";
        ConversationRow header = projection.row(headerRowId);
        if (header == null) {
            return List.of();
        }
        String now = java.time.Instant.now().toString();
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("state", ConversationRowStatus.RUNNING.wireValue());
        patch.put("status", ConversationRowStatus.RUNNING.wireValue());
        patch.put("runOutcome", ConversationRunOutcomes.RUNNING);
        patch.put("closed", false);
        patch.put("conclusionRowId", null);
        patch.put("endedAt", null);
        patch.put("activeMs", null);
        patch.put("workSegments", mergeWorkSegment(
                header, runId, ConversationRowStatus.RUNNING, now));
        List<ConversationDelta> deltas = new ArrayList<>(demoteRunFinals(null));
        deltas.addAll(projection.updatePayload(headerRowId, patch));
        deltas.addAll(projection.updateStatus(headerRowId, ConversationRowStatus.RUNNING));
        return deltas;
    }

    /**
     * 只保留 {@code keepRowId} 指向的终答，其余 final 助手行降级为过程回复。
     *
     * <p>轮次未收口或续跑 run 开始时 {@code keepRowId} 为空，全部降级；
     * 否则前一段会被画成“最终回复”，后一段的工具卡再出现在它下面。</p>
     */
    private List<ConversationDelta> demoteRunFinals(String keepRowId) {
        List<ConversationDelta> deltas = new ArrayList<>();
        for (ConversationRow row : projection.rows()) {
            if (!StringUtils.equals(row.getTurnId(), currentTurnId)
                    || row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || row.getPayload() == null
                    || StringUtils.equals(row.getRowId(), keepRowId)
                    || !"final".equalsIgnoreCase(
                            String.valueOf(row.getPayload().get("phase")))) {
                continue;
            }
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("phase", "intermediate");
            deltas.addAll(projection.updatePayload(row.getRowId(), patch));
        }
        return deltas;
    }

    /** run 收口：轮次头的 state / endedAt / activeMs / workSegments 一起收敛。 */
    private List<ConversationDelta> updateTurnHeader(String runId,
                                                     ConversationRowStatus state) {
        String headerRowId = "turn:" + currentTurnId + ":header";
        ConversationRow header = projection.row(headerRowId);
        if (header == null) {
            return projection.updateStatus(headerRowId, state);
        }
        String now = java.time.Instant.now().toString();
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("state", state.wireValue());
        patch.put("status", state.wireValue());
        patch.put("endedAt", now);
        List<ConversationRow> turnRows = projection.rows().stream()
                .filter(row -> StringUtils.equals(currentTurnId, row.getTurnId()))
                .toList();
        boolean closed = state.terminal();
        String conclusionRowId = closed
                ? ConversationRowMapper.resolveTurnConclusionRowId(turnRows, runId)
                : null;
        patch.put("runOutcome", ConversationRunOutcomes.resolve(state, turnRows));
        // 工具失败被终答吸收时 run 仍 SUCCESS：状态判定不动，只在轮头留失败提示信号。
        // 与已有轮头取或：续跑段的实时行可能不含上一段工具行，不能把提示抹掉。
        patch.put("hasToolFailure", ConversationRunOutcomes.hasToolFailure(turnRows)
                || Boolean.TRUE.equals(header.getPayload() == null
                        ? null : header.getPayload().get("hasToolFailure")));
        patch.put("closed", closed);
        patch.put("conclusionRowId", conclusionRowId);
        Long activeMs = activeMs(header, now);
        if (activeMs != null) {
            patch.put("activeMs", activeMs);
            patch.put("durationMs", activeMs);
        }
        patch.put("workSegments", mergeWorkSegment(header, runId, state, now));
        List<ConversationDelta> deltas = new ArrayList<>(demoteRunFinals(conclusionRowId));
        deltas.addAll(projection.updatePayload(headerRowId, patch));
        deltas.addAll(projection.updateStatus(headerRowId, state));
        return deltas;
    }

    /**
     * 续跑轮在已有 segments 末尾追加一段；同一 run 的重复收口只更新末段，
     * 不重复追加，避免实时重连把工作区间越叠越多。
     */
    private List<Map<String, Object>> mergeWorkSegment(ConversationRow header,
                                                       String runId,
                                                       ConversationRowStatus state,
                                                       String at) {
        List<Map<String, Object>> segments = new ArrayList<>();
        Object raw = header.getPayload() == null
                ? null
                : header.getPayload().get("workSegments");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    continue;
                }
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() != null) {
                        copy.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
                segments.add(copy);
            }
        }
        Map<String, Object> last = segments.isEmpty()
                ? null
                : segments.get(segments.size() - 1);
        if (last != null
                && StringUtils.equals(String.valueOf(last.get("runId")), runId)) {
            last.put("state", state.wireValue());
            if (state.terminal()) {
                last.put("endedAt", at);
            } else {
                last.remove("endedAt");
            }
            return segments;
        }
        Map<String, Object> segment = new LinkedHashMap<>();
        segment.put("runId", runId);
        segment.put("state", state.wireValue());
        segment.put("startedAt", at);
        if (state.terminal()) {
            segment.put("endedAt", at);
        }
        segments.add(segment);
        return segments;
    }

    private Long activeMs(ConversationRow header, String now) {
        Object startedAt = header.getPayload() == null
                ? null
                : header.getPayload().get("startedAt");
        Long startMs = parseTimestampMs(startedAt);
        Long endMs = parseTimestampMs(now);
        if (startMs == null || endMs == null) {
            return null;
        }
        long ms = endMs - startMs;
        return ms >= 0 ? ms : null;
    }

    private Long parseTimestampMs(Object value) {
        if (!(value instanceof String text) || StringUtils.isBlank(text)) {
            return null;
        }
        try {
            return java.time.Instant.parse(text).toEpochMilli();
        } catch (RuntimeException ignored) {
            // 冷回放写的是带时区的 ISO，继续尝试下一种格式。
        }
        try {
            return java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli();
        } catch (RuntimeException ignored) {
            // 最后兼容不带时区的 LocalDateTime。
        }
        try {
            return java.time.LocalDateTime.parse(text)
                    .atZone(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private List<ConversationDelta> ensureUserInputIfMissing(String runId,
                                                             AgentSessionStreamFrame frame) {
        if (TurnOrigin.BACKGROUND_RESULT.equals(resolveOrigin(runId, frame))) {
            return List.of();
        }
        String query = resolveQuery(runId, frame);
        if (StringUtils.isBlank(currentTurnId) || StringUtils.isBlank(query)) {
            return List.of();
        }
        String headerRowId = "turn:" + currentTurnId + ":header";
        ConversationRow header = projection.row(headerRowId);
        if (header == null
                || projection.row("turn:" + currentTurnId) != null) {
            return List.of();
        }
        return projection.upsert(userInputRow(
                currentRunId,
                currentTurnId,
                query,
                java.time.Instant.now().toString(),
                header.getOrderKey() + 1
        ));
    }

    private String resolveQuery(String runId, AgentSessionStreamFrame frame) {
        String query = StringUtils.defaultString(frame.getQuery());
        if (StringUtils.isNotBlank(query) || runPromptResolver == null) {
            return query;
        }
        try {
            return StringUtils.defaultString(runPromptResolver.apply(runId));
        } catch (RuntimeException e) {
            log.warn("实时投影回读 run 提示词失败，保留空用户输入: sessionId={} runId={}",
                    sessionId, runId, e);
            return "";
        }
    }

    private String resolveRunKind(String runId,
                                  AgentSessionStreamFrame frame,
                                  String query) {
        String wakeKind = runKinds.get(runId);
        if (StringUtils.isNotBlank(wakeKind)) {
            return wakeKind;
        }
        String triggerSource = frame.getResultMap() == null
                ? null
                : firstText(frame.getResultMap().get("triggerSource"));
        return ExecutionLedgerConstants.resolveRunKind(triggerSource, query);
    }

    private String resolveOrigin(String runId, AgentSessionStreamFrame frame) {
        String explicit = runOrigins.get(runId);
        if (StringUtils.isNotBlank(explicit)) {
            return TurnOrigin.normalize(explicit);
        }
        Map<String, Object> resultMap = frame == null ? null : frame.getResultMap();
        if (resultMap != null && resultMap.get("origin") != null) {
            return TurnOrigin.normalize(firstText(resultMap.get("origin")));
        }
        String triggerSource = resultMap == null
                ? null
                : firstText(resultMap.get("triggerSource"));
        if (ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK.equalsIgnoreCase(
                StringUtils.defaultString(triggerSource))) {
            return TurnOrigin.BACKGROUND_RESULT;
        }
        return TurnOrigin.USER_INPUT;
    }

    private TurnOriginMeta resolveOriginMeta(String runId,
                                             AgentSessionStreamFrame frame,
                                             String origin) {
        if (!TurnOrigin.BACKGROUND_RESULT.equals(origin)) {
            return null;
        }
        TurnOriginMeta stored = runOriginMeta.get(runId);
        if (stored != null) {
            return stored;
        }
        Map<String, Object> resultMap = frame == null ? null : frame.getResultMap();
        return parseOriginMeta(resultMap == null ? null : resultMap.get("originMeta"));
    }

    private TurnOriginMeta parseOriginMeta(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        String backgroundSource = mapText(map, "backgroundSource");
        String workId = mapText(map, "workId");
        String title = mapText(map, "title");
        if (backgroundSource == null && workId == null && title == null) {
            return null;
        }
        return TurnOriginMeta.builder()
                .backgroundSource(backgroundSource)
                .workId(workId)
                .title(title)
                .build();
    }

    private Map<String, Object> originMetaMap(TurnOriginMeta meta) {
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

    private static String mapText(Map<?, ?> map, String key) {
        Object value = map.get(key);
        return value == null || StringUtils.isBlank(String.valueOf(value))
                ? null
                : String.valueOf(value);
    }

    private ConversationRow userInputRow(String runId,
                                         String turnId,
                                         String query,
                                         String timestamp,
                                         long orderKey) {
        Map<String, Object> inputPayload = new LinkedHashMap<>();
        inputPayload.put("text", query);
        inputPayload.put("attachments", List.of());
        inputPayload.put("accepted", true);
        return ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId("turn:" + turnId)
                .entityId("turn:" + turnId)
                .sessionId(sessionId)
                .runId(runId)
                .turnId(turnId)
                .kind(ConversationRowKind.USER_INPUT)
                .status(ConversationRowStatus.COMPLETED)
                .orderKey(orderKey)
                .createdAt(timestamp)
                .updatedAt(timestamp)
                .payload(inputPayload)
                .build();
    }

    /**
     * 子 Agent 摘要行出现后，父会话不再保留同一派发的工具行。
     */
    private List<ConversationDelta> removeDispatchToolRow(ConversationRow row,
                                                          Map<String, Object> eventData) {
        if (row.getKind() != ConversationRowKind.SUBAGENT) {
            return List.of();
        }
        Map<String, Object> payload = row.getPayload();
        boolean identified = payload != null
                && (StringUtils.isNotBlank(String.valueOf(payload.get("childSessionId")))
                || StringUtils.isNotBlank(String.valueOf(payload.get("toolCallId"))));
        if (!identified) {
            // 没有身份摘要行不能反过来删掉唯一一张可下钻的 Agent 工具卡。
            return List.of();
        }
        String parentToolUseId = StreamPayloadResolver.resolve(eventData)
                .text("parentToolUseId", "parentToolCallId");
        if (StringUtils.isBlank(parentToolUseId)) {
            return List.of();
        }
        return projection.removeRow("tool:" + parentToolUseId);
    }

    /**
     * HITL 行出现后，它已经承接对应工具调用的完整事实；被让出信号打断的
     * 运行工具行不能继续留在时间线里变成第二张卡。
     */
    private List<ConversationDelta> removeSupersededHitlToolRow(
            ConversationRow row) {
        if (row == null
                || row.getKind() != ConversationRowKind.HITL
                || row.getPayload() == null) {
            return List.of();
        }
        String toolCallId = String.valueOf(row.getPayload().get("toolCallId"));
        if (StringUtils.isBlank(toolCallId) || "null".equals(toolCallId)) {
            return List.of();
        }
        return projection.removeRow("tool:" + toolCallId);
    }

    /**
     * 只有流式正文类事件携带的是增量；其余实时项都是截至当前的完整快照。
     */
    /**
     * 工具入参增量帧：坐标连续时只发片段；首帧、reset、身份变化、
     * 投影重建等一律返回空走整行 upsert 窗口回退，坐标随之重建。
     */
    private List<ConversationDelta> toolInputDeltas(
            ConversationRow row, Map<String, Object> eventData) {
        if (row.getKind() != ConversationRowKind.TOOL_CALL) {
            return List.of();
        }
        StreamPayloadResolver.Resolved resolved =
                StreamPayloadResolver.resolve(eventData);
        if (!"tool_call_delta".equals(resolved.logicalType())
                || !resolved.booleanValue("argsStreaming")
                || resolved.booleanValue("argumentsDeltaReset")) {
            return List.of();
        }
        Object fragment = resolved.value("argumentsDelta");
        Object from = resolved.value("argumentsDeltaFrom");
        if (!(fragment instanceof String text) || !(from instanceof Number number)) {
            return List.of();
        }
        return projection.appendToolInput(row, text, number.longValue());
    }

    private void noteToolInputStable(ConversationRow row,
                                     Map<String, Object> eventData) {
        if (row.getKind() != ConversationRowKind.TOOL_CALL) {
            return;
        }
        StreamPayloadResolver.Resolved resolved =
                StreamPayloadResolver.resolve(eventData);
        if (!"tool_call_delta".equals(resolved.logicalType())) {
            return;
        }
        Object stable = resolved.value("argumentsStableLength");
        if (stable instanceof Number number) {
            projection.noteToolInputStable(row.getRowId(), number.longValue());
        }
    }

    private boolean isAppend(Map<String, Object> eventData) {
        StreamPayloadResolver.Resolved resolved = StreamPayloadResolver.resolve(eventData);
        if (resolved.booleanValue("isFinal")) {
            // 末帧带的是完整正文快照，不是新的增量；再 append 会把终答拼成两遍。
            return false;
        }
        String logicalType = resolved.logicalType();
        return "agent_stream".equals(logicalType)
                || "llm_reasoning".equals(logicalType)
                || "tool_thought".equals(logicalType);
    }

    private ConversationRowStatus runStatus(AgentSessionStreamFrame frame) {
        if (!frame.isFinished()) {
            return ConversationRowStatus.RUNNING;
        }
        String status = StringUtils.lowerCase(StringUtils.defaultString(frame.getStatus()));
        return switch (status) {
            case "success", "completed", "ok" -> ConversationRowStatus.COMPLETED;
            case "failed", "error", "timeout" -> ConversationRowStatus.FAILED;
            case "cancelled", "canceled", "stopped" -> ConversationRowStatus.CANCELLED;
            case "waiting_input", "waiting" -> ConversationRowStatus.WAITING_INPUT;
            default -> ConversationRowStatus.COMPLETED;
        };
    }

    private boolean isContinuation(String runId) {
        return StringUtils.startsWith(runId, RESUME_REQUEST_ID_PREFIX);
    }

    private boolean isLegacyContinuation(String runId) {
        return isContinuation(runId);
    }

    private String resolveTurnId(String runId, AgentSessionStreamFrame frame) {
        Map<String, Object> resultMap = frame == null ? null : frame.getResultMap();
        String explicit = resultMap == null
                ? null
                : firstText(resultMap.get("turnId"), resultMap.get("turn_id"));
        if (StringUtils.isNotBlank(explicit)) {
            return explicit.trim();
        }
        if (turnIdResolver == null || StringUtils.isBlank(runId)) {
            return null;
        }
        try {
            return StringUtils.trimToNull(turnIdResolver.apply(runId));
        } catch (RuntimeException e) {
            log.warn("实时投影回读 run 的 turnId 失败: sessionId={} runId={}",
                    sessionId, runId, e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> eventData(AgentSessionStreamFrame frame) {
        Map<String, Object> resultMap = frame.getResultMap();
        if (resultMap == null) {
            return Map.of();
        }
        Object eventData = resultMap.get("eventData");
        if (eventData instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return resultMap;
    }

    private String title(String query) {
        String text = StringUtils.trimToEmpty(query).replaceAll("\\s+", " ");
        if (text.isEmpty()) {
            return "新一轮";
        }
        return text.length() <= 40 ? text : text.substring(0, 40) + "…";
    }

    private String text(ConversationRow row) {
        if (row.getPayload() == null) {
            return null;
        }
        Object value = row.getPayload().get("text");
        return value == null ? null : String.valueOf(value);
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                return String.valueOf(value);
            }
        }
        return null;
    }
}
