package org.wwz.ai.trigger.http.agent.mapper;

import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.ingress.AgentIngressMode;
import org.wwz.ai.application.agent.ingress.AgentIngressProtocol;
import org.wwz.ai.application.agent.ingress.AgentIngressResult;
import org.wwz.ai.application.agent.ingress.AgentIngressStatus;
import org.wwz.ai.application.agent.ingress.CommandAckReason;
import org.wwz.ai.application.agent.ingress.CommandAckStatus;
import org.wwz.ai.trigger.http.agent.vo.AgentCommandAckRespVO;
import org.wwz.ai.types.enums.ResponseCode;

/**
 * 统一入站结果到 HTTP JSON 的显式映射。响应是类型化 ACK DTO，
 * 字段裁剪规则（旧协议不下发 mode 等）在这里一处决定。
 */
@Component
public class AgentIngressHttpMapper {

    public Integer protocolVersion(String headerValue) {
        String value = StringUtils.trimToNull(headerValue);
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("X-Agent-Ingress-Version 不是有效版本");
        }
    }

    public AgentCommandAckRespVO data(AgentIngressResult result, boolean protocolFields) {
        AgentCommandAckRespVO.AgentCommandAckRespVOBuilder builder = AgentCommandAckRespVO.builder()
                .accepted(result.isAccepted())
                .sessionId(result.getSessionId())
                .requestId(result.getRequestId())
                .commandId(result.getCommandId());
        if (!protocolFields) {
            return builder.build();
        }
        builder.mode(result.getMode() == null ? null : result.getMode().value())
                .status(CommandAckStatus.fromIngress(result).value())
                .reasonCode(CommandAckStatus.reasonCodeOf(result))
                .activeRequestId(result.getActiveRequestId())
                .clientMessageId(result.getClientMessageId())
                .inboxItemId(result.getInboxItemId())
                .retryable(result.isRetryable())
                .duplicate(result.isDuplicate());
        if (result.getStatus() == AgentIngressStatus.INJECT_FAILED
                || result.getMode() == AgentIngressMode.HELD
                || result.getMode() == AgentIngressMode.QUEUED
                || result.getMode() == AgentIngressMode.INJECTED) {
            builder.queued(result.isQueued())
                    .held(result.isHeld())
                    .wakeScheduled(result.isWakeScheduled())
                    .message(result.getMessage());
        }
        return builder.build();
    }

    public AgentCommandAckRespVO data(AgentIngressResult result) {
        return data(result, true);
    }

    public AgentCommandAckRespVO injectData(AgentIngressResult result) {
        AgentCommandAckRespVO data = data(result);
        data.setAccepted(result.isAccepted());
        data.setQueued(result.isQueued());
        data.setHeld(result.isHeld());
        data.setWakeScheduled(result.isWakeScheduled());
        if (result.getMessage() != null) {
            data.setMessage(result.getMessage());
        }
        return data;
    }

    public ResponseEntity<Response<AgentCommandAckRespVO>> injectFailedResponse(AgentIngressResult result) {
        AgentCommandAckRespVO data = AgentCommandAckRespVO.builder()
                .accepted(false)
                .mode(AgentIngressMode.INJECT_FAILED.value())
                .status(CommandAckStatus.FAILED.value())
                .reasonCode(CommandAckReason.INJECT_FAILED)
                .activeRequestId(result.getActiveRequestId())
                .retryable(true)
                .build();
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Response.<AgentCommandAckRespVO>builder()
                        .code(ResponseCode.UN_ERROR.getCode())
                        .info(result.getMessage())
                        .data(data)
                        .build());
    }

    public boolean isProtocolV1(Integer protocolVersion) {
        return protocolVersion != null && protocolVersion == AgentIngressProtocol.VERSION_1;
    }
}
