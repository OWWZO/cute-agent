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
import org.wwz.ai.types.enums.ResponseCode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一入站结果到 HTTP JSON 的显式映射。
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

    public Map<String, Object> data(AgentIngressResult result, boolean protocolFields) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("accepted", result.isAccepted());
        putIfNotNull(data, "sessionId", result.getSessionId());
        putIfNotNull(data, "requestId", result.getRequestId());
        putIfNotNull(data, "commandId", result.getCommandId());
        if (!protocolFields) {
            return data;
        }
        putIfNotNull(data, "mode", result.getMode() == null ? null : result.getMode().value());
        putIfNotNull(data, "activeRequestId", result.getActiveRequestId());
        putIfNotNull(data, "clientMessageId", result.getClientMessageId());
        putIfNotNull(data, "inboxItemId", result.getInboxItemId());
        data.put("retryable", result.isRetryable());
        data.put("duplicate", result.isDuplicate());
        if (result.getStatus() == AgentIngressStatus.INJECT_FAILED
                || result.getMode() == AgentIngressMode.HELD
                || result.getMode() == AgentIngressMode.QUEUED
                || result.getMode() == AgentIngressMode.INJECTED) {
            data.put("queued", result.isQueued());
            data.put("held", result.isHeld());
            data.put("wakeScheduled", result.isWakeScheduled());
            putIfNotNull(data, "message", result.getMessage());
        }
        return data;
    }

    public Map<String, Object> data(AgentIngressResult result) {
        return data(result, true);
    }

    public Map<String, Object> injectData(AgentIngressResult result) {
        Map<String, Object> data = data(result);
        data.put("accepted", result.isAccepted());
        data.put("queued", result.isQueued());
        data.put("held", result.isHeld());
        data.put("wakeScheduled", result.isWakeScheduled());
        putIfNotNull(data, "message", result.getMessage());
        return data;
    }

    public ResponseEntity<Response<Map<String, Object>>> injectFailedResponse(AgentIngressResult result) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("accepted", false);
        data.put("mode", AgentIngressMode.INJECT_FAILED.value());
        data.put("activeRequestId", result.getActiveRequestId());
        data.put("retryable", true);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Response.<Map<String, Object>>builder()
                        .code(ResponseCode.UN_ERROR.getCode())
                        .info(result.getMessage())
                        .data(data)
                        .build());
    }

    public boolean isProtocolV1(Integer protocolVersion) {
        return protocolVersion != null && protocolVersion == AgentIngressProtocol.VERSION_1;
    }

    private static void putIfNotNull(Map<String, Object> data, String key, Object value) {
        if (value != null) {
            data.put(key, value);
        }
    }
}
