package org.wwz.ai.application.agent.askuser;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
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
            return rejected(questionId, "问题不存在");
        }
        if (StringUtils.isNotBlank(existing.getUserId())
                && StringUtils.isNotBlank(userId)
                && !existing.getUserId().equals(userId)) {
            return rejected(questionId, "无权回答该问题");
        }
        if (UserQuestionStatuses.RESUME_PENDING.equals(existing.getStatus())
                || UserQuestionStatuses.RESUMING.equals(existing.getStatus())
                || UserQuestionStatuses.ANSWERED.equals(existing.getStatus())) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("questionId", questionId);
            result.put("accepted", true);
            result.put("idempotent", true);
            result.put("resumeRequestId", existing.getResumeRequestId());
            result.put("status", existing.getStatus());
            result.put("message", "答案已存在，请连接 resume SSE 继续");
            return result;
        }
        if (!UserQuestionStatuses.PENDING.equals(existing.getStatus())) {
            return rejected(questionId, "问题不存在或已结束（已回答/超时/取消）");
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
                result.put("resumeRequestId", latest.getResumeRequestId());
                result.put("status", latest.getStatus());
                result.put("message", "答案已存在，请连接 resume SSE 继续");
                return result;
            }
            return rejected(questionId, "问题不存在或已结束（已回答/超时/取消）");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questionId", questionId);
        result.put("accepted", true);
        result.put("idempotent", false);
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
        result.put("reason", reason);
        return result;
    }

    public boolean hasOpenQuestion(String sessionId) {
        return userQuestionRepository.hasOpenBySessionId(sessionId);
    }

    private static Map<String, Object> rejected(String questionId, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("questionId", questionId);
        result.put("accepted", false);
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
