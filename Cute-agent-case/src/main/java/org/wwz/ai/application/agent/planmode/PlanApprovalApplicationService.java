package org.wwz.ai.application.agent.planmode;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.ingress.CommandAckReason;
import org.wwz.ai.application.agent.ingress.CommandAckStatus;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalDecision;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalObservationSupport;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRecord;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalStatuses;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 用户批准 / 拒绝 ExitPlanMode：CAS 写库并返回 resumeRequestId（不启动 Run B）。
 */
@Service
@RequiredArgsConstructor
public class PlanApprovalApplicationService {

    private final IPlanApprovalRepository planApprovalRepository;
    private final SessionProjectionService sessionProjectionService;

    public Map<String, Object> approve(String approvalId, String editedPlanContent, String feedback) {
        return decide(approvalId, PlanApprovalDecision.builder()
                .approved(true)
                .editedPlanContent(editedPlanContent)
                .feedback(feedback)
                .build());
    }

    public Map<String, Object> reject(String approvalId, String feedback) {
        return decide(approvalId, PlanApprovalDecision.builder()
                .approved(false)
                .feedback(feedback)
                .build());
    }

    private Map<String, Object> decide(String approvalId, PlanApprovalDecision decision) {
        if (StringUtils.isBlank(approvalId)) {
            throw new IllegalArgumentException("approvalId 不能为空");
        }
        String userId = UserRequestContext.currentUserId();
        PlanApprovalRecord existing = planApprovalRepository.findByApprovalId(approvalId.trim()).orElse(null);
        if (existing == null) {
            return rejected(approvalId, "批准请求不存在", CommandAckReason.NOT_FOUND);
        }
        if (StringUtils.isNotBlank(existing.getUserId())
                && StringUtils.isNotBlank(userId)
                && !existing.getUserId().equals(userId)) {
            return rejected(approvalId, "无权操作该审批", CommandAckReason.FORBIDDEN);
        }
        if (PlanApprovalStatuses.RESUME_PENDING.equals(existing.getStatus())
                || PlanApprovalStatuses.RESUMING.equals(existing.getStatus())
                || PlanApprovalStatuses.ANSWERED.equals(existing.getStatus())) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("approvalId", approvalId);
            result.put("accepted", true);
            result.put("idempotent", true);
            result.put("ackStatus", CommandAckStatus.NOOP.value());
            result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
            result.put("resumeRequestId", existing.getResumeRequestId());
            result.put("status", existing.getStatus());
            result.put("decision", decision.isApproved() ? "approved" : "rejected");
            result.put("message", "决策已存在，请连接 resume SSE 继续");
            return result;
        }
        if (!PlanApprovalStatuses.PENDING.equals(existing.getStatus())) {
            return noop(approvalId, existing.getStatus());
        }

        String resumeRequestId = "resume_" + UUID.randomUUID().toString().replace("-", "");
        boolean ok = planApprovalRepository.casDecidePending(
                approvalId.trim(), userId, decision, resumeRequestId);
        if (!ok) {
            PlanApprovalRecord latest = planApprovalRepository.findByApprovalId(approvalId.trim()).orElse(existing);
            if (StringUtils.isNotBlank(latest.getResumeRequestId())) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("approvalId", approvalId);
                result.put("accepted", true);
                result.put("idempotent", true);
            result.put("ackStatus", CommandAckStatus.NOOP.value());
            result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
                result.put("resumeRequestId", latest.getResumeRequestId());
                result.put("status", latest.getStatus());
                result.put("decision", decision.isApproved() ? "approved" : "rejected");
                result.put("message", "决策已存在，请连接 resume SSE 继续");
                return result;
            }
            return noop(approvalId, latest.getStatus());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("approvalId", approvalId);
        result.put("accepted", true);
        result.put("idempotent", false);
        result.put("ackStatus", CommandAckStatus.ACCEPTED.value());
        result.put("resumeRequestId", resumeRequestId);
        result.put("status", PlanApprovalStatuses.RESUME_PENDING);
        result.put("sessionId", existing.getSessionId());
        result.put("decision", decision.isApproved() ? "approved" : "rejected");
        result.put("message", decision.isApproved()
                ? "计划已批准，请连接 resume SSE 继续执行"
                : "计划已拒绝，请连接 resume SSE 继续修订");
        sessionProjectionService.settleHitl(
                existing.getSessionId(), approvalId, decidedPatch(existing, decision));
        return result;
    }

    public List<Map<String, Object>> listPending(String sessionId) {
        return planApprovalRepository.listOpenBySessionId(sessionId).stream()
                .map(PlanApprovalObservationSupport::toClientPayload)
                .collect(Collectors.toList());
    }

    public Map<String, Object> cancel(String approvalId, String reason) {
        String userId = UserRequestContext.currentUserId();
        var existing = StringUtils.isBlank(approvalId)
                ? null
                : planApprovalRepository.findByApprovalId(approvalId.trim()).orElse(null);
        boolean ok = planApprovalRepository.casCancel(approvalId, userId);
        if (ok) {
            planApprovalRepository.findByApprovalId(approvalId).ifPresent(record ->
                    sessionProjectionService.settleHitl(
                            record.getSessionId(), approvalId,
                            Map.of("hitlStatus", "cancelled")));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("approvalId", approvalId);
        result.put("cancelled", ok);
        // 取消被拒不假装成功：已决议回 noop+already_resolved，不存在回 rejected+not_found。
        result.put("ackStatus", ok
                ? CommandAckStatus.ACCEPTED.value()
                : existing != null
                        ? CommandAckStatus.NOOP.value()
                        : CommandAckStatus.REJECTED.value());
        if (!ok) {
            result.put("reasonCode", existing != null
                    ? CommandAckReason.ALREADY_RESOLVED
                    : CommandAckReason.NOT_FOUND);
        }
        result.put("reason", reason);
        return result;
    }

    private static Map<String, Object> decidedPatch(PlanApprovalRecord record,
                                                    PlanApprovalDecision decision) {
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("hitlStatus", PlanApprovalObservationSupport.toClientStatus(
                PlanApprovalStatuses.RESUME_PENDING));
        patch.put("approved", decision.isApproved());
        if (StringUtils.isNotBlank(decision.getFeedback())) {
            patch.put("feedback", decision.getFeedback());
        }
        String planContent = StringUtils.defaultIfBlank(
                decision.getEditedPlanContent(), record.getPlanContent());
        if (StringUtils.isNotBlank(planContent)) {
            patch.put("planContent", planContent);
        }
        return patch;
    }

    public boolean hasOpenApproval(String sessionId) {
        return planApprovalRepository.hasOpenBySessionId(sessionId);
    }

    /**
     * 先到先得的晚到回包：目标已被决议（答复 / 审批 / 取消 / 超时），
     * 回 noop + already_resolved，不报错、不产生新的 resumeRequestId，
     * 前端收到后正常收起 dock、不再派发 resume。
     */
    private static Map<String, Object> noop(String approvalId, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("approvalId", approvalId);
        result.put("accepted", true);
        result.put("idempotent", true);
        result.put("ackStatus", CommandAckStatus.NOOP.value());
        result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
        result.put("status", status);
        result.put("message", "已被先到者处理，本次无新效果");
        return result;
    }

    private static Map<String, Object> rejected(String approvalId, String message, String reasonCode) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("approvalId", approvalId);
        result.put("accepted", false);
        result.put("ackStatus", CommandAckStatus.REJECTED.value());
        result.put("reasonCode", reasonCode);
        result.put("message", message);
        return result;
    }
}
