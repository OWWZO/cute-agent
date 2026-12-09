package org.wwz.ai.application.agent.conversation;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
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
            "workspace_file",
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
    private final Set<String> initializedTurns = new HashSet<>();
    /** run_wake 是控制帧，但它的来源语义要留给后续内容帧建轮次头。 */
    private final Map<String, String> runKinds = new HashMap<>();
    private String currentRunId;
    private String currentTurnId;

    public ConversationLiveProjector(String sessionId, SessionProjection projection) {
        this(sessionId, projection, null);
    }

    public ConversationLiveProjector(String sessionId,
                                     SessionProjection projection,
                                     Function<String, String> runPromptResolver) {
        this.sessionId = sessionId;
        this.projection = projection;
        this.runPromptResolver = runPromptResolver;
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
        if (frame == null || StringUtils.isBlank(sessionId)) {
            return List.of();
        }
        if (StringUtils.equals("run_wake", frame.getPackageType())) {
            String wakeRunId = firstText(frame.getRunId(), frame.getReqId());
            if (StringUtils.isNotBlank(wakeRunId)) {
                runKinds.put(wakeRunId, ExecutionLedgerConstants.RUN_KIND_BACKGROUND_WAKE);
            }
            return List.of();
        }
        if (NON_RENDERABLE_PACKAGE_TYPES.contains(
                StringUtils.defaultString(frame.getPackageType()))) {
            return List.of();
        }
        Map<String, Object> eventData = eventData(frame);
        if (eventData.isEmpty()) {
            return List.of();
        }
        String runId = firstText(frame.getRunId(), eventData.get("runId"));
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

        List<ConversationDelta> deltas = new ArrayList<>();
        deltas.addAll(ensureTurn(runId, frame));
        // 轮次头是实时创建的唯一“轮级状态”载体；run 收口时必须同步收敛，
        // 否则前端会一直显示“已工作 X”，即使所有工具和正文都已经结束。
        if (frame.isFinished() && StringUtils.isNotBlank(currentTurnId)) {
            ConversationRowStatus terminal = runStatus(frame);
            deltas.addAll(projection.finishRun(runId, terminal));
            deltas.addAll(projection.updateStatus(
                    "turn:" + currentTurnId + ":header",
                    terminal));
        }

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
                projection.reserveOrderKey(),
                java.time.Instant.now().toString(),
                item
        );
        if (row == null) {
            return deltas;
        }
        if (row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                && StringUtils.isBlank(text(row))) {
            // 终态帧常常只带状态、不带正文；正文已经在流式帧里进过行集合。
            return deltas;
        }

        deltas.addAll(removeDispatchToolRow(row, eventData));
        if (isAppend(eventData) && projection.row(row.getRowId()) != null) {
            deltas.addAll(projection.appendText(row.getRowId(), text(row)));
        } else {
            deltas.addAll(projection.upsert(row));
        }
        return deltas;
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
        boolean continuation = isContinuation(runId) && StringUtils.isNotBlank(currentTurnId);
        if (!continuation) {
            if (isContinuation(runId)) {
                log.debug("续跑帧缺少所属轮次，退化为独立轮次: sessionId={} runId={} rows={}",
                        sessionId, runId, projection.rows().size());
            }
            currentTurnId = runId;
        }
        if (!initializedTurns.add(currentTurnId)) {
            return List.of();
        }

        String timestamp = java.time.Instant.now().toString();
        String query = resolveQuery(runId, frame);
        List<ConversationDelta> deltas = new ArrayList<>(2);

        // 冷快照已经生成过这一轮的头部时，实时帧只允许补缺失的用户输入，
        // 不允许用“新一轮/空 query”覆盖账本里已经确定的事实。
        String headerRowId = "turn:" + currentTurnId + ":header";
        if (projection.row(headerRowId) != null) {
            if (StringUtils.isNotBlank(query)
                    && projection.row("turn:" + currentTurnId) == null) {
                deltas.addAll(projection.upsert(userInputRow(runId, currentTurnId, query, timestamp)));
            }
            return deltas;
        }

        Map<String, Object> headerPayload = new LinkedHashMap<>();
        headerPayload.put("title", title(query));
        headerPayload.put("startedAt", timestamp);
        headerPayload.put("status", ConversationRowStatus.RUNNING.wireValue());
        headerPayload.put("runKind", resolveRunKind(runId, frame, query));
        headerPayload.put("runIds", List.of(runId));
        deltas.addAll(projection.upsert(ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId("turn:" + currentTurnId + ":header")
                .entityId("turn:" + currentTurnId + ":header")
                .sessionId(sessionId)
                .runId(runId)
                .turnId(currentTurnId)
                .kind(ConversationRowKind.TURN_HEADER)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(projection.reserveOrderKey())
                .createdAt(timestamp)
                .updatedAt(timestamp)
                .payload(headerPayload)
                .build()));

        if (StringUtils.isNotBlank(query)) {
            deltas.addAll(projection.upsert(userInputRow(runId, currentTurnId, query, timestamp)));
        }
        return deltas;
    }

    private List<ConversationDelta> ensureUserInputIfMissing(String runId,
                                                             AgentSessionStreamFrame frame) {
        String query = resolveQuery(runId, frame);
        if (StringUtils.isBlank(currentTurnId) || StringUtils.isBlank(query)) {
            return List.of();
        }
        String headerRowId = "turn:" + currentTurnId + ":header";
        if (projection.row(headerRowId) == null
                || projection.row("turn:" + currentTurnId) != null) {
            return List.of();
        }
        return projection.upsert(userInputRow(
                currentRunId,
                currentTurnId,
                query,
                java.time.Instant.now().toString()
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

    private ConversationRow userInputRow(String runId,
                                         String turnId,
                                         String query,
                                         String timestamp) {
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
                .orderKey(projection.reserveOrderKey())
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
        String parentToolUseId = StreamPayloadResolver.resolve(eventData)
                .text("parentToolUseId", "parentToolCallId");
        if (StringUtils.isBlank(parentToolUseId)) {
            return List.of();
        }
        return projection.removeRow("tool:" + parentToolUseId);
    }

    /**
     * 只有流式正文类事件携带的是增量；其余实时项都是截至当前的完整快照。
     */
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
