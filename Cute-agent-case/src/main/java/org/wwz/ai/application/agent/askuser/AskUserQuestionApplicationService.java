package org.wwz.ai.application.agent.askuser;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.ingress.CommandAckReason;
import org.wwz.ai.application.agent.ingress.CommandAckStatus;
import org.wwz.ai.domain.agent.runtime.askuser.AskUserQuestionObservationSupport;
import org.wwz.ai.domain.agent.runtime.askuser.IUserQuestionRepository;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionRecord;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionStatuses;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 用户回答 AskUserQuestion：CAS 写库并返回 resumeRequestId（不启动 Run B）。
 */
@Service
@RequiredArgsConstructor
public class AskUserQuestionApplicationService {

    private final IUserQuestionRepository userQuestionRepository;
    private final SessionProjectionService sessionProjectionService;

    public Map<String, Object> answer(String questionId, Map<String, String> answers) {
        if (StringUtils.isBlank(questionId)) {
            throw new IllegalArgumentException("questionId 不能为空");
        }
        String userId = UserRequestContext.currentUserId();
        UserQuestionRecord existing = userQuestionRepository.findByQuestionId(questionId.trim())
                .orElse(null);
        if (existing == null) {
            return rejected(questionId, "问题不存在", CommandAckReason.NOT_FOUND);
        }
        if (StringUtils.isNotBlank(existing.getUserId())
                && StringUtils.isNotBlank(userId)
                && !existing.getUserId().equals(userId)) {
            return rejected(questionId, "无权回答该问题", CommandAckReason.FORBIDDEN);
        }
        if (UserQuestionStatuses.RESUME_PENDING.equals(existing.getStatus())
                || UserQuestionStatuses.RESUMING.equals(existing.getStatus())
                || UserQuestionStatuses.ANSWERED.equals(existing.getStatus())) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("questionId", questionId);
            result.put("accepted", true);
            result.put("idempotent", true);
            result.put("ackStatus", CommandAckStatus.NOOP.value());
            result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
            result.put("resumeRequestId", existing.getResumeRequestId());
            result.put("status", existing.getStatus());
            result.put("message", "答案已存在，请连接 resume SSE 继续");
            return result;
        }
        if (!UserQuestionStatuses.PENDING.equals(existing.getStatus())) {
            return noop(questionId, existing.getStatus());
        }

        String resumeRequestId = "resume_" + UUID.randomUUID().toString().replace("-", "");
        boolean ok = userQuestionRepository.casAnswerPending(
                questionId.trim(), userId, answers, resumeRequestId);
        if (!ok) {
            UserQuestionRecord latest = userQuestionRepository.findByQuestionId(questionId.trim()).orElse(existing);
            if (StringUtils.isNotBlank(latest.getResumeRequestId())) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("questionId", questionId);
                result.put("accepted", true);
                result.put("idempotent", true);
            result.put("ackStatus", CommandAckStatus.NOOP.value());
            result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
                result.put("resumeRequestId", latest.getResumeRequestId());
                result.put("status", latest.getStatus());
                result.put("message", "答案已存在，请连接 resume SSE 继续");
                return result;
            }
            return noop(questionId, latest.getStatus());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questionId", questionId);
        result.put("accepted", true);
        result.put("idempotent", false);
        result.put("ackStatus", CommandAckStatus.ACCEPTED.value());
        result.put("resumeRequestId", resumeRequestId);
        result.put("status", UserQuestionStatuses.RESUME_PENDING);
        result.put("sessionId", existing.getSessionId());
        result.put("message", "答案已提交，请连接 resume SSE 继续执行");
        sessionProjectionService.settleHitl(
                existing.getSessionId(), questionId, answeredPatch(answers));
        return result;
    }

    public List<Map<String, Object>> listPending(String sessionId) {
        return userQuestionRepository.listOpenBySessionId(sessionId).stream()
                .map(AskUserQuestionObservationSupport::toClientPayload)
                .collect(Collectors.toList());
    }

    public Map<String, Object> cancel(String questionId, String reason) {
        String userId = UserRequestContext.currentUserId();
        var existing = StringUtils.isBlank(questionId)
                ? null
                : userQuestionRepository.findByQuestionId(questionId.trim()).orElse(null);
        boolean ok = userQuestionRepository.casCancel(questionId, userId);
        if (ok) {
            userQuestionRepository.findByQuestionId(questionId).ifPresent(record ->
                    sessionProjectionService.settleHitl(
                            record.getSessionId(), questionId,
                            Map.of("hitlStatus", "cancelled")));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questionId", questionId);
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

    public boolean hasOpenQuestion(String sessionId) {
        return userQuestionRepository.hasOpenBySessionId(sessionId);
    }

    /**
     * 先到先得的晚到回包：目标已被决议（答复 / 审批 / 取消 / 超时），
     * 回 noop + already_resolved，不报错、不产生新的 resumeRequestId，
     * 前端收到后正常收起 dock、不再派发 resume。
     */
    private static Map<String, Object> noop(String questionId, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questionId", questionId);
        result.put("accepted", true);
        result.put("idempotent", true);
        result.put("ackStatus", CommandAckStatus.NOOP.value());
        result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
        result.put("status", status);
        result.put("message", "已被先到者处理，本次无新效果");
        return result;
    }

    private static Map<String, Object> rejected(String questionId, String message, String reasonCode) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questionId", questionId);
        result.put("accepted", false);
        result.put("ackStatus", CommandAckStatus.REJECTED.value());
        result.put("reasonCode", reasonCode);
        result.put("message", message);
        return result;
    }

    private static Map<String, Object> answeredPatch(Map<String, String> answers) {
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("hitlStatus", AskUserQuestionObservationSupport.toClientStatus(
                UserQuestionStatuses.RESUME_PENDING));
        if (answers != null) {
            patch.put("answers", answers);
        }
        return patch;
    }
}
