package org.wwz.ai.domain.agent.runtime.planmode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.yield.PendingYieldToolCalls;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ExitPlanMode observation 与客户端卡片载荷的统一构造。
 */
public final class PlanApprovalObservationSupport {

    private PlanApprovalObservationSupport() {
    }

    public static String buildWaitingObservation(String planContent, String approvalId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("message", "Waiting for user to approve exit_plan_mode plan.");
        fields.put("status", "waiting_user_input");
        fields.put("approvalId", approvalId);
        fields.put("plan", planContent);
        ToolResultPayload payload = ToolResultPayload.okData(TaskToolNames.EXIT_PLAN_MODE, fields);
        return ToolObservationSerializer.serializeSuccess(payload.getLlmData());
    }

    public static String resolveExitPlanToolCallId(List<Message> messages, String preferredToolCallId) {
        return PendingYieldToolCalls.resolve(messages, preferredToolCallId,
                TaskToolNames.EXIT_PLAN_MODE, true);
    }

    public static boolean hasToolResult(List<Message> messages, String toolCallId) {
        return PendingYieldToolCalls.hasToolResult(messages, toolCallId);
    }

    public static String buildDecisionObservation(PlanApprovalRecord record) {
        if (record == null) {
            return ToolObservationSerializer.serializeSuccess(Map.of(
                    "approved", false,
                    "message", "Plan approval record missing."));
        }
        PlanApprovalDecision decision = record.getDecision();
        boolean approved = decision != null && decision.isApproved();
        String planContent = record.getPlanContent();
        String planFilePath = record.getPlanFilePath();
        if (approved && StringUtils.isNotBlank(decision.getEditedPlanContent())) {
            planContent = decision.getEditedPlanContent();
        }

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("approved", approved);
        fields.put("approvalId", record.getApprovalId());
        if (approved) {
            String restored = "default";
            PlanApprovalResumeContext resumeContext =
                    PlanApprovalResumeContext.fromJson(record.getResumeContextJson());
            if (resumeContext.getPlanMode() != null
                    && StringUtils.isNotBlank(resumeContext.getPlanMode().getPrePlanMode())) {
                restored = resumeContext.getPlanMode().getPrePlanMode();
            }
            // 计划正文只保留在 message（## Approved Plan）里；再放一份 plan 字段会让
            // observation 体积翻倍，并可能把 96k 截断切在 JSON 中间。
            fields.put("message", PlanModePromptInjector.buildApprovedPlanToolResult(
                    planContent, planFilePath, restored));
            fields.put("restoredMode", restored);
            fields.put("filePath", planFilePath);
        } else {
            String feedback = decision == null ? null : decision.getFeedback();
            fields.put("message", PlanModePromptInjector.buildRejectedPlanToolResult(feedback));
            fields.put("feedback", feedback);
            fields.put("stillInPlanMode", Boolean.TRUE);
        }
        ToolResultPayload payload = ToolResultPayload.okData(TaskToolNames.EXIT_PLAN_MODE, fields);
        return ToolObservationSerializer.serializeSuccess(payload.getLlmData());
    }

    public static Map<String, Object> toClientPayload(PlanApprovalRecord record) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("messageType", "plan_approval");
        if (record == null) {
            return map;
        }
        map.put("approvalId", record.getApprovalId());
        map.put("sessionId", record.getSessionId());
        map.put("requestId", record.getSourceRequestId());
        map.put("toolCallId", record.getToolCallId());
        map.put("planContent", record.getPlanContent());
        // 客户端只暴露逻辑文件名：record 里存的是服务器落盘路径，不能回传浏览器。
        map.put("planFilePath", StringUtils.isBlank(record.getPlanFilePath())
                ? null
                : PlanArtifactStore.RELATIVE_PLAN_PATH);
        map.put("status", toClientStatus(record.getStatus()));
        map.put("persistenceStatus", record.getStatus());
        if (record.getExpiresAt() != null) {
            map.put("expiresAt", record.getExpiresAt().toString());
        }
        map.put("resumeRequestId", record.getResumeRequestId());
        if (record.getDecision() != null) {
            map.put("approved", record.getDecision().isApproved());
            map.put("feedback", record.getDecision().getFeedback());
            map.put("editedPlanContent", record.getDecision().getEditedPlanContent());
        }
        return map;
    }

    public static String toClientStatus(String status) {
        if (PlanApprovalStatuses.ANSWERED.equals(status)
                || PlanApprovalStatuses.RESUMING.equals(status)
                || PlanApprovalStatuses.RESUME_PENDING.equals(status)) {
            return "decided";
        }
        if (PlanApprovalStatuses.TIMEOUT.equals(status)) {
            return "timeout";
        }
        if (PlanApprovalStatuses.CANCELLED.equals(status) || PlanApprovalStatuses.FAILED.equals(status)) {
            return "cancelled";
        }
        return "pending";
    }
}
