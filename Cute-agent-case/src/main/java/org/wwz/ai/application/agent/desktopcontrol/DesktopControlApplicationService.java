package org.wwz.ai.application.agent.desktopcontrol;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.ingress.CommandAckReason;
import org.wwz.ai.application.agent.ingress.CommandAckStatus;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlObservationSupport;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRecord;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlStatuses;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopSessionRemote;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.IDesktopControlRepository;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DesktopControlApplicationService {

    private final IDesktopControlRepository desktopControlRepository;
    private final RemoteHttpPort remoteHttpPort;
    private final CuteConfig cuteConfig;
    private final SessionProjectionService sessionProjectionService;

    public Map<String, Object> complete(String controlId) {
        if (StringUtils.isBlank(controlId)) {
            throw new IllegalArgumentException("controlId 不能为空");
        }
        String userId = UserRequestContext.currentUserId();
        DesktopControlRecord existing = desktopControlRepository.findByControlId(controlId.trim())
                .orElse(null);
        if (existing == null) {
            return rejected(controlId, "桌面控制不存在", CommandAckReason.NOT_FOUND);
        }
        if (StringUtils.isNotBlank(existing.getUserId())
                && StringUtils.isNotBlank(userId)
                && !existing.getUserId().equals(userId)) {
            return rejected(controlId, "无权完成该桌面控制", CommandAckReason.FORBIDDEN);
        }
        if (DesktopControlStatuses.RESUME_PENDING.equals(existing.getStatus())
                || DesktopControlStatuses.RESUMING.equals(existing.getStatus())
                || DesktopControlStatuses.COMPLETED.equals(existing.getStatus())) {
            closeQuietly(existing);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("controlId", controlId);
            result.put("accepted", true);
            result.put("idempotent", true);
            result.put("ackStatus", CommandAckStatus.NOOP.value());
            result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
            result.put("resumeRequestId", existing.getResumeRequestId());
            result.put("status", existing.getStatus());
            result.put("message", "桌面操作已完成，请连接 resume SSE 继续");
            return result;
        }
        if (!DesktopControlStatuses.PENDING.equals(existing.getStatus())) {
            return noop(controlId, existing.getStatus());
        }

        String resumeRequestId = "resume_" + UUID.randomUUID().toString().replace("-", "");
        boolean ok = desktopControlRepository.casResumePending(
                controlId.trim(), userId, resumeRequestId);
        if (!ok) {
            DesktopControlRecord latest = desktopControlRepository.findByControlId(controlId.trim()).orElse(existing);
            if (StringUtils.isNotBlank(latest.getResumeRequestId())) {
                closeQuietly(latest);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("controlId", controlId);
                result.put("accepted", true);
                result.put("idempotent", true);
            result.put("ackStatus", CommandAckStatus.NOOP.value());
            result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
                result.put("resumeRequestId", latest.getResumeRequestId());
                result.put("status", latest.getStatus());
                result.put("message", "桌面操作已完成，请连接 resume SSE 继续");
                return result;
            }
            return noop(controlId, latest.getStatus());
        }
        closeQuietly(existing);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("controlId", controlId);
        result.put("accepted", true);
        result.put("idempotent", false);
        result.put("ackStatus", CommandAckStatus.ACCEPTED.value());
        result.put("resumeRequestId", resumeRequestId);
        result.put("status", DesktopControlStatuses.RESUME_PENDING);
        result.put("sessionId", existing.getSessionId());
        result.put("message", "桌面操作已完成，请连接 resume SSE 继续执行");
        sessionProjectionService.settleHitl(
                existing.getSessionId(), controlId,
                Map.of("hitlStatus", DesktopControlObservationSupport.toClientStatus(
                        DesktopControlStatuses.RESUME_PENDING)));
        return result;
    }

    public List<Map<String, Object>> listPending(String sessionId) {
        return desktopControlRepository.listOpenBySessionId(sessionId).stream()
                .map(DesktopControlObservationSupport::toClientPayload)
                .collect(Collectors.toList());
    }

    public Map<String, Object> cancel(String controlId, String reason) {
        String userId = UserRequestContext.currentUserId();
        DesktopControlRecord existing = StringUtils.isBlank(controlId)
                ? null
                : desktopControlRepository.findByControlId(controlId.trim()).orElse(null);
        boolean ok = desktopControlRepository.casCancel(controlId, userId);
        if (ok && existing != null) {
            closeQuietly(existing);
            sessionProjectionService.settleHitl(
                    existing.getSessionId(), controlId, Map.of("hitlStatus", "cancelled"));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("controlId", controlId);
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

    private void closeQuietly(DesktopControlRecord record) {
        if (record == null) {
            return;
        }
        DesktopSessionRemote.closeQuietly(
                remoteHttpPort,
                cuteConfig,
                record.getSourceRequestId(),
                record.getSessionId(),
                record.getOwnerKey());
    }

    /**
     * 先到先得的晚到回包：目标已被决议（答复 / 审批 / 取消 / 超时），
     * 回 noop + already_resolved，不报错、不产生新的 resumeRequestId，
     * 前端收到后正常收起 dock、不再派发 resume。
     */
    private static Map<String, Object> noop(String controlId, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("controlId", controlId);
        result.put("accepted", true);
        result.put("idempotent", true);
        result.put("ackStatus", CommandAckStatus.NOOP.value());
        result.put("reasonCode", CommandAckReason.ALREADY_RESOLVED);
        result.put("status", status);
        result.put("message", "已被先到者处理，本次无新效果");
        return result;
    }

    private static Map<String, Object> rejected(String controlId, String message, String reasonCode) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("controlId", controlId);
        result.put("accepted", false);
        result.put("ackStatus", CommandAckStatus.REJECTED.value());
        result.put("reasonCode", reasonCode);
        result.put("message", message);
        return result;
    }
}
