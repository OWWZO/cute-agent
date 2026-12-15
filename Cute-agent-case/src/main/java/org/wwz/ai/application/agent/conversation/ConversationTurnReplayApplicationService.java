package org.wwz.ai.application.agent.conversation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.SubagentDispatchView;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentTreeLimits;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单轮展示回放树的只读装配。
 *
 * <p>根轮次与子会话都复用 {@link SessionProjectionService} 的冷读行投影；
 * 本服务只做范围收敛（按 turnId 与派发关系）和树形装配，不重新执行任何
 * 模型、工具或写操作。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationTurnReplayApplicationService {

    private static final int DISPATCH_LOAD_LIMIT = 500;

    private final ExecutionLedgerQueryService executionLedgerQueryService;
    private final SessionProjectionService sessionProjectionService;

    public ConversationTurnReplay query(String sessionId, String turnId) {
        if (StringUtils.isAnyBlank(sessionId, turnId)) {
            return null;
        }
        ConversationSnapshot root =
                sessionProjectionService.queryTurnRowsCold(sessionId, turnId);
        if (root == null || root.getRows() == null || root.getRows().isEmpty()) {
            return null;
        }

        BuildContext context = new BuildContext();
        Set<String> visited = new HashSet<>();
        visited.add(sessionId);
        List<ConversationTurnReplay.SubSession> subSessions = loadSubSessions(
                sessionId,
                root.getRows(),
                runRequestIds(root.getRows()),
                1,
                context,
                visited
        );
        applySubagentState(root, subSessions);

        return ConversationTurnReplay.builder()
                .protocolVersion(ConversationProtocol.VERSION)
                .sessionId(sessionId)
                .turnId(turnId)
                .requestId(root.getLatestRequestId())
                .root(root)
                .subSessions(subSessions)
                .meta(ConversationTurnReplay.Meta.builder()
                        .truncated(context.truncated)
                        .omittedSubSessionIds(List.copyOf(context.omitted))
                        .missingSubSessionIds(List.copyOf(context.missing))
                        .build())
                .build();
    }

    private List<ConversationTurnReplay.SubSession> loadSubSessions(
            String parentSessionId,
            List<ConversationRow> parentRows,
            Set<String> parentRunRequests,
            int depth,
            BuildContext context,
            Set<String> visited) {
        List<Candidate> candidates = collectCandidates(
                parentSessionId, parentRows, parentRunRequests);
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<ConversationTurnReplay.SubSession> nodes = new ArrayList<>();
        for (Candidate candidate : candidates) {
            String childSessionId = StringUtils.trimToNull(candidate.childSessionId);
            if (childSessionId == null || visited.contains(childSessionId)) {
                continue;
            }
            if (depth > SubAgentTreeLimits.MAX_DELEGATION_DEPTH
                    || context.nodeCount >= ExecutionLedgerQueryService.MAX_SESSION_TREE_SIZE) {
                context.truncated = true;
                context.omitted.add(childSessionId);
                continue;
            }

            visited.add(childSessionId);
            context.nodeCount++;

            ConversationSnapshot childSnapshot = resolveChildSnapshot(
                    childSessionId, candidate.childRequestId);
            if (childSnapshot == null
                    || childSnapshot.getRows() == null
                    || childSnapshot.getRows().isEmpty()) {
                context.missing.add(childSessionId);
                continue;
            }

            List<ConversationTurnReplay.SubSession> nested = loadSubSessions(
                    childSessionId,
                    childSnapshot.getRows(),
                    runRequestIds(childSnapshot.getRows()),
                    depth + 1,
                    context,
                    visited
            );
            applySubagentState(childSnapshot, nested);

            nodes.add(ConversationTurnReplay.SubSession.builder()
                    .childSessionId(childSessionId)
                    .childRequestId(StringUtils.defaultIfBlank(
                            candidate.childRequestId, childSnapshot.getLatestRequestId()))
                    .parentToolCallId(candidate.parentToolCallId)
                    .subAgentType(StringUtils.defaultIfBlank(
                            candidate.subAgentType, "general-purpose"))
                    .description(StringUtils.defaultIfBlank(
                            candidate.description, candidate.parentToolCallId))
                    .status(childSnapshot.getStatus() == null
                            ? ConversationRowStatus.COMPLETED
                            : childSnapshot.getStatus())
                    .snapshot(childSnapshot)
                    .subSessions(nested)
                    .build());
        }
        return nodes;
    }

    private List<Candidate> collectCandidates(String parentSessionId,
                                              List<ConversationRow> parentRows,
                                              Set<String> parentRunRequests) {
        Map<String, DialogueSessionView> childrenById = new LinkedHashMap<>();
        try {
            List<DialogueSessionView> children =
                    executionLedgerQueryService.queryDirectSubagents(
                            parentSessionId, DISPATCH_LOAD_LIMIT);
            if (children != null) {
                for (DialogueSessionView child : children) {
                    if (child != null && StringUtils.isNotBlank(child.getSessionId())) {
                        childrenById.put(child.getSessionId(), child);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("回放读取直接子会话失败，保留派发行事实: sessionId={}",
                    parentSessionId, e);
        }

        Map<String, SubagentDispatchView> dispatchByToolCall = new LinkedHashMap<>();
        List<SubagentDispatchView> dispatches = List.of();
        try {
            List<SubagentDispatchView> loaded =
                    executionLedgerQueryService.queryDirectSubagentDispatches(
                            parentSessionId, DISPATCH_LOAD_LIMIT);
            if (loaded != null) {
                dispatches = loaded;
            }
        } catch (RuntimeException e) {
            log.warn("回放读取直接派发失败，保留时间线派发卡: sessionId={}",
                    parentSessionId, e);
        }
        for (SubagentDispatchView dispatch : dispatches) {
            if (dispatch == null) {
                continue;
            }
            String toolCallId = firstNonBlank(
                    dispatch.getToolCallId(), dispatch.getParentToolCallId());
            if (toolCallId != null) {
                dispatchByToolCall.putIfAbsent(toolCallId, dispatch);
            }
        }

        Map<String, Candidate> candidates = new LinkedHashMap<>();

        // 先按父时间线的派发卡顺序收集，确保回放树顺序与用户看到的卡片一致。
        for (ConversationRow row : parentRows) {
            if (row == null || row.getKind() != ConversationRowKind.SUBAGENT) {
                continue;
            }
            Map<String, Object> payload =
                    row.getPayload() == null ? Map.of() : row.getPayload();
            String toolCallId = text(payload.get("toolCallId"));
            SubagentDispatchView dispatch = toolCallId == null
                    ? null : dispatchByToolCall.get(toolCallId);
            String childSessionId = firstNonBlank(
                    text(payload.get("childSessionId")),
                    dispatch == null ? null : dispatch.getChildSessionId());
            if (childSessionId == null) {
                continue;
            }
            Candidate candidate = candidates.computeIfAbsent(
                    childSessionId, Candidate::new);
            fillCandidate(candidate, dispatch, row, childrenById.get(childSessionId));
        }

        // 父时间线缺少派发卡时，用本轮的派发账本补齐子会话入口。
        for (SubagentDispatchView dispatch : dispatches) {
            if (dispatch == null
                    || StringUtils.isBlank(dispatch.getRequestId())
                    || !parentRunRequests.contains(dispatch.getRequestId())) {
                continue;
            }
            String childSessionId = StringUtils.trimToNull(dispatch.getChildSessionId());
            if (childSessionId == null) {
                continue;
            }
            Candidate candidate = candidates.computeIfAbsent(
                    childSessionId, Candidate::new);
            fillCandidate(candidate, dispatch, null, childrenById.get(childSessionId));
        }

        return new ArrayList<>(candidates.values());
    }

    private void fillCandidate(Candidate candidate,
                               SubagentDispatchView dispatch,
                               ConversationRow row,
                               DialogueSessionView childSession) {
        if (dispatch != null) {
            candidate.childRequestId = firstNonBlank(
                    candidate.childRequestId, dispatch.getChildRequestId());
            candidate.parentToolCallId = firstNonBlank(
                    candidate.parentToolCallId,
                    firstNonBlank(dispatch.getToolCallId(),
                            dispatch.getParentToolCallId()));
            candidate.subAgentType = firstNonBlank(
                    candidate.subAgentType, dispatch.getSubAgentType());
            candidate.description = firstNonBlank(
                    candidate.description, dispatch.getSubAgentDescription());
        }
        if (row != null && row.getPayload() != null) {
            Map<String, Object> payload = row.getPayload();
            candidate.childRequestId = firstNonBlank(
                    candidate.childRequestId, text(payload.get("childRequestId")));
            candidate.parentToolCallId = firstNonBlank(
                    candidate.parentToolCallId, text(payload.get("toolCallId")));
            candidate.subAgentType = firstNonBlank(
                    candidate.subAgentType,
                    firstNonBlank(text(payload.get("agentName")),
                            text(payload.get("agentId"))));
            candidate.description = firstNonBlank(
                    candidate.description, text(payload.get("description")));
            if (candidate.rowStatus == null) {
                candidate.rowStatus = row.getStatus();
            }
        }
        if (childSession != null) {
            candidate.childRequestId = firstNonBlank(
                    candidate.childRequestId, childSession.getLatestRequestId());
            candidate.subAgentType = firstNonBlank(
                    candidate.subAgentType, childSession.getSubAgentType());
            candidate.description = firstNonBlank(
                    candidate.description, childSession.getTitle());
        }
    }

    private ConversationSnapshot resolveChildSnapshot(String childSessionId,
                                                      String childRequestId) {
        String requestId = StringUtils.trimToNull(childRequestId);
        if (requestId != null) {
            ConversationSnapshot snapshot =
                    sessionProjectionService.queryTurnRowsByRequestCold(
                            childSessionId, requestId);
            if (snapshot != null) {
                return snapshot;
            }
        }
        try {
            List<DialogueRunView> recent = executionLedgerQueryService
                    .queryRecentSessionRuns(childSessionId, 1);
            if (recent == null || recent.isEmpty()) {
                return null;
            }
            String latestRequestId = recent.get(0).getRequestId();
            if (StringUtils.isBlank(latestRequestId)
                    || StringUtils.equals(latestRequestId, requestId)) {
                return null;
            }
            return sessionProjectionService.queryTurnRowsByRequestCold(
                    childSessionId, latestRequestId);
        } catch (RuntimeException e) {
            log.warn("回放定位子会话轮次失败: childSessionId={} childRequestId={}",
                    childSessionId, childRequestId, e);
            return null;
        }
    }

    private Set<String> runRequestIds(List<ConversationRow> rows) {
        Set<String> result = new LinkedHashSet<>();
        if (rows == null) {
            return result;
        }
        for (ConversationRow row : rows) {
            if (row == null) {
                continue;
            }
            if (row.getKind() == ConversationRowKind.TURN_HEADER
                    && row.getPayload() != null) {
                Object raw = row.getPayload().get("runIds");
                if (raw instanceof List<?> list) {
                    for (Object item : list) {
                        String requestId = text(item);
                        if (requestId != null) {
                            result.add(requestId);
                        }
                    }
                }
            }
            if (StringUtils.isNotBlank(row.getRunId())) {
                result.add(row.getRunId());
            }
        }
        return result;
    }

    private void applySubagentState(ConversationSnapshot snapshot,
                                    List<ConversationTurnReplay.SubSession> children) {
        if (snapshot == null) {
            return;
        }
        ConversationSessionState state = snapshot.getState();
        if (state == null) {
            ConversationRowStatus fallback = snapshot.getStatus() == null
                    ? ConversationRowStatus.COMPLETED
                    : snapshot.getStatus();
            state = ConversationSessionState.fromRows(snapshot.getRows(), fallback);
        }

        List<String> childSessionIds = new ArrayList<>();
        List<ConversationSessionState.RunningSubagent> running = new ArrayList<>();
        int endedTotal = 0;
        for (ConversationTurnReplay.SubSession child : children) {
            if (child == null || StringUtils.isBlank(child.getChildSessionId())) {
                continue;
            }
            childSessionIds.add(child.getChildSessionId());
            ConversationRowStatus status = child.getStatus() == null
                    ? ConversationRowStatus.RUNNING
                    : child.getStatus();
            if (status.terminal()) {
                endedTotal++;
                continue;
            }
            running.add(ConversationSessionState.RunningSubagent.builder()
                    .childSessionId(child.getChildSessionId())
                    .toolCallId(child.getParentToolCallId())
                    .subagentType(StringUtils.defaultIfBlank(
                            child.getSubAgentType(), "general-purpose"))
                    .title(StringUtils.defaultIfBlank(
                            child.getDescription(), child.getChildSessionId()))
                    .status(status == ConversationRowStatus.WAITING_INPUT
                            ? "waiting" : "running")
                    .build());
        }
        state.setSubagents(ConversationSessionState.Subagents.builder()
                .revision(childSessionIds.isEmpty() ? 0 : 1)
                .childSessionIds(childSessionIds)
                .running(running)
                .endedTotal(endedTotal)
                .degraded(false)
                .build());
        snapshot.setState(state);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static final class BuildContext {
        private int nodeCount = 1;
        private boolean truncated;
        private final Set<String> omitted = new LinkedHashSet<>();
        private final Set<String> missing = new LinkedHashSet<>();
    }

    private static final class Candidate {
        private final String childSessionId;
        private String childRequestId;
        private String parentToolCallId;
        private String subAgentType;
        private String description;
        private ConversationRowStatus rowStatus;

        private Candidate(String childSessionId) {
            this.childSessionId = childSessionId;
        }
    }
}
