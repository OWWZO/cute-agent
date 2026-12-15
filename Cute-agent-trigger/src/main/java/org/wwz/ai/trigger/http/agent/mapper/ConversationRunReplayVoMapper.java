package org.wwz.ai.trigger.http.agent.mapper;

import org.wwz.ai.application.agent.stream.AgentStreamFrameMapper;
import org.wwz.ai.domain.agent.ledger.model.ConversationRunReplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemProjection;
import org.wwz.ai.domain.agent.conversation.TurnOrigin;
import org.wwz.ai.domain.agent.conversation.TurnOriginMeta;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamResult;
import org.wwz.ai.trigger.http.agent.vo.AgentStreamResponseVO;
import org.wwz.ai.trigger.http.agent.vo.ConversationRunReplayRespVO;

import java.util.List;

/**
 * Shared HTTP mapping for conversation run replay responses.
 */
public final class ConversationRunReplayVoMapper {

    private static final AgentStreamFrameMapper FRAME_MAPPER = new AgentStreamFrameMapper();
    private static final AgentStreamResponseMapper RESPONSE_MAPPER = new AgentStreamResponseMapper();

    private ConversationRunReplayVoMapper() {
    }

    public static ConversationRunReplayRespVO toRespVO(ConversationRunReplay replay) {
        DialogueRunView run = replay == null ? null : replay.getRun();
        if (run == null) {
            return null;
        }
        return ConversationRunReplayRespVO.builder()
                .runUid(run.getRunUid())
                .requestId(run.getRequestId())
                .turnId(run.getTurnId())
                .sessionId(run.getSessionId())
                .entryAgent(run.getEntryAgent())
                .status(toStatusLabel(run.getStatus()))
                .runKind(toRunKind(run.getTriggerSource()))
                .turnOrigin(resolveTurnOrigin(run))
                .originMeta(resolveOriginMeta(run))
                .queryText(run.getQueryText())
                .finalSummaryText(run.getFinalSummaryText())
                .llmCallCount(run.getLlmCallCount())
                .toolCallCount(run.getToolCallCount())
                .artifactCount(run.getArtifactCount())
                .errorCode(run.getErrorCode())
                .errorMsg(run.getErrorMsg())
                .startedAt(run.getStartedAt())
                .finishedAt(run.getFinishedAt())
                .durationMs(run.getDurationMs())
                .contextUsage(replay.getContextUsage())
                .replayFrames(TimelineItemProjection.hasRenderableEventData(replay.getTimelineItems())
                        ? List.of()
                        : toResponseFrames(replay.getReplayFrames()))
                .timelineItems(replay.getTimelineItems())
                .build();
    }

    private static String toRunKind(String triggerSource) {
        return ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK.equals(
                triggerSource == null ? null : triggerSource.trim())
                ? ExecutionLedgerConstants.RUN_KIND_BACKGROUND_WAKE
                : ExecutionLedgerConstants.RUN_KIND_USER;
    }

    private static String resolveTurnOrigin(DialogueRunView run) {
        if (run == null) {
            return TurnOrigin.USER_INPUT;
        }
        if (run.getTurnOrigin() != null && !run.getTurnOrigin().isBlank()) {
            return TurnOrigin.normalize(run.getTurnOrigin());
        }
        String query = run.getQueryText() == null ? "" : run.getQueryText().trim();
        boolean background = ExecutionLedgerConstants.TRIGGER_SOURCE_BACKGROUND_TASK
                .equalsIgnoreCase(run.getTriggerSource() == null
                        ? null : run.getTriggerSource().trim())
                && (query.isEmpty()
                || ExecutionLedgerConstants.BACKGROUND_WAKE_DISPLAY_QUERY.equals(query));
        return background ? TurnOrigin.BACKGROUND_RESULT : TurnOrigin.USER_INPUT;
    }

    private static TurnOriginMeta resolveOriginMeta(DialogueRunView run) {
        if (!TurnOrigin.BACKGROUND_RESULT.equals(resolveTurnOrigin(run))) {
            return null;
        }
        return TurnOriginMeta.parseJson(run.getTurnOriginMetaJson());
    }

    public static String toStatusLabel(Integer status) {
        int normalized = status == null ? ExecutionLedgerConstants.STATUS_RUNNING : status;
        return switch (normalized) {
            case ExecutionLedgerConstants.STATUS_SUCCESS -> "SUCCESS";
            case ExecutionLedgerConstants.STATUS_FAILED -> "FAILED";
            case ExecutionLedgerConstants.STATUS_TIMEOUT -> "TIMEOUT";
            case ExecutionLedgerConstants.STATUS_STOPPED -> "STOPPED";
            case ExecutionLedgerConstants.STATUS_WAITING_INPUT -> "WAITING_INPUT";
            default -> "RUNNING";
        };
    }

    private static List<AgentStreamResponseVO> toResponseFrames(List<AgentStreamResult> frames) {
        if (frames == null) {
            return List.of();
        }
        return frames.stream()
                .map(FRAME_MAPPER::toFrame)
                .map(RESPONSE_MAPPER::toResponse)
                .toList();
    }
}
