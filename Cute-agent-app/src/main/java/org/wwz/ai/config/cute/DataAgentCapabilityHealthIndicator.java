package org.wwz.ai.config.cute;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.rag.capability.CapabilityState;
import org.wwz.ai.domain.agent.rag.capability.CapabilityStatus;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把可选能力的运行状态暴露到 Actuator health。
 */
@Component
@RequiredArgsConstructor
public class DataAgentCapabilityHealthIndicator implements HealthIndicator {

    private final DataAgentCapabilityRegistry capabilityRegistry;

    @Override
    public Health health() {
        Map<String, CapabilityStatus> snapshot = capabilityRegistry.snapshot();
        boolean degraded = snapshot.values().stream()
                .anyMatch(status -> status.state() == CapabilityState.DEGRADED);
        Health.Builder builder = degraded
                ? Health.status("DEGRADED")
                : Health.up();
        snapshot.forEach((name, status) ->
                builder.withDetail(name, toDetail(status)));
        return builder.build();
    }

    private Map<String, Object> toDetail(CapabilityStatus status) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("state", status.state().name());
        detail.put("consecutiveFailures", status.consecutiveFailures());
        detail.put("lastError", status.lastError());
        detail.put("lastAttemptAt", status.lastAttemptAt());
        detail.put("nextRetryAt", status.nextRetryAt());
        return detail;
    }
}
