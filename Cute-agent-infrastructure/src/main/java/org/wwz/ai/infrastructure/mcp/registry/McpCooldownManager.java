package org.wwz.ai.infrastructure.mcp.registry;

import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单服务冷却状态。冷却只影响故障服务，不阻断本地工具或其它 MCP。
 */
@Component
public class McpCooldownManager {

    private final Clock clock;
    private final Map<String, CooldownState> states = new ConcurrentHashMap<>();

    public McpCooldownManager() {
        this(Clock.systemUTC());
    }

    McpCooldownManager(Clock clock) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public CooldownState state(String mcpId) {
        if (StringUtils.isBlank(mcpId)) {
            return null;
        }
        CooldownState state = states.get(mcpId);
        if (state != null && !state.retryAt().isAfter(clock.instant())) {
            states.remove(mcpId, state);
            return null;
        }
        return state;
    }

    public CooldownState markFailure(String mcpId, String reasonCode, String reason, Integer cooldownSeconds) {
        if (StringUtils.isBlank(mcpId)) {
            return null;
        }
        int seconds = cooldownSeconds == null || cooldownSeconds < 0 ? 60 : cooldownSeconds;
        if (seconds == 0) {
            return null;
        }
        CooldownState state = new CooldownState(
                StringUtils.defaultIfBlank(reasonCode, "CONNECT_FAILED"),
                StringUtils.defaultString(reason),
                clock.instant().plusSeconds(seconds));
        states.put(mcpId, state);
        return state;
    }

    public void clear(String mcpId) {
        if (StringUtils.isNotBlank(mcpId)) {
            states.remove(mcpId);
        }
    }

    public record CooldownState(String reasonCode, String reason, Instant retryAt) {
    }
}
