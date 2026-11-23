package org.wwz.ai.domain.agent.catalog.model;

import java.time.LocalDateTime;

/**
 * 模型级 Responses 探测结果。字段形状对齐管理台契约。
 */
public record ResponsesProbeResult(String modelId,
                                   String apiId,
                                   String status,
                                   LocalDateTime probedAt,
                                   String error,
                                   long ms) {

    public boolean ok() {
        return "PASSED".equalsIgnoreCase(status);
    }
}
