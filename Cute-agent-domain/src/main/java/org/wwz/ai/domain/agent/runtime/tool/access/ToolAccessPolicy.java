package org.wwz.ai.domain.agent.runtime.tool.access;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.net.URI;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;

/**
 * WebFetch 访问策略：按目标 Origin 隔离网络熔断。
 *
 * <p>子 Agent 共享父实例，但每个 scheme://host:port 独立计数；一个站点故障时
 * 不影响其他站点的抓取。</p>
 */
public final class ToolAccessPolicy {

    public static final int NETWORK_CIRCUIT_FAILURE_THRESHOLD = 3;
    public static final long INITIAL_COOLDOWN_MILLIS = 30_000L;
    public static final long MAX_COOLDOWN_MILLIS = 300_000L;

    private static final int MAX_TRACKED_ORIGINS = 256;
    private static final String LEGACY_ORIGIN = "legacy://run";

    public enum CircuitState {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    public record WebFetchDecision(boolean allowed,
                                   String reason,
                                   String hint,
                                   String origin,
                                   CircuitState circuitState,
                                   long retryAfterMs,
                                   boolean retryable) {
    }

    public record CircuitSnapshot(String origin,
                                  CircuitState circuitState,
                                  int consecutiveFailures,
                                  long retryAfterMs) {
    }

    private final Cache<String, OriginState> origins = CacheBuilder.newBuilder()
            .maximumSize(MAX_TRACKED_ORIGINS)
            .build();
    private final Clock clock;

    public ToolAccessPolicy() {
        this(Clock.systemUTC());
    }

    public ToolAccessPolicy(Clock clock) {
        this.clock = clock;
    }

    public WebFetchDecision beforeWebFetch(String url) {
        String origin = originOf(url);
        if (origin.isEmpty()) {
            return allowed(origin, CircuitState.CLOSED);
        }
        OriginState state = state(origin);
        synchronized (state) {
            long now = clock.millis();
            if (state.circuitState == CircuitState.OPEN) {
                if (now < state.openUntilMillis) {
                    return denied(
                            origin,
                            CircuitState.OPEN,
                            "origin_circuit_open",
                            "该站点最近连续抓取失败，暂时停止访问该站点。请改用本地工作区信息、换信息源或稍后再试。",
                            state.openUntilMillis - now,
                            false
                    );
                }
                state.circuitState = CircuitState.HALF_OPEN;
                state.probeInFlight = true;
                return allowed(origin, CircuitState.HALF_OPEN);
            }
            if (state.circuitState == CircuitState.HALF_OPEN) {
                if (state.probeInFlight) {
                    return denied(
                            origin,
                            CircuitState.HALF_OPEN,
                            "origin_probe_in_progress",
                            "同一站点正在进行一次恢复探测，请稍后再试或换信息源。",
                            0L,
                            false
                    );
                }
                state.probeInFlight = true;
                return allowed(origin, CircuitState.HALF_OPEN);
            }
            return allowed(origin, CircuitState.CLOSED);
        }
    }

    public void recordWebFetchSuccess(String url) {
        reset(originOf(url));
    }

    public void recordWebFetchFailure(String url, boolean networkFailure) {
        recordFailure(originOf(url), networkFailure);
    }

    public CircuitSnapshot snapshot(String url) {
        String origin = originOf(url);
        OriginState state = origins.getIfPresent(origin);
        if (state == null) {
            return new CircuitSnapshot(origin, CircuitState.CLOSED, 0, 0L);
        }
        synchronized (state) {
            long retryAfterMs = state.circuitState == CircuitState.OPEN
                    ? Math.max(0L, state.openUntilMillis - clock.millis())
                    : 0L;
            return new CircuitSnapshot(
                    origin,
                    state.circuitState,
                    state.consecutiveFailures,
                    retryAfterMs
            );
        }
    }

    public boolean isWebFetchCircuitOpen(String url) {
        return snapshot(url).circuitState() == CircuitState.OPEN;
    }

    public int getConsecutiveNetworkFailures(String url) {
        return snapshot(url).consecutiveFailures();
    }

    public void recordWebFetchSuccess() {
        origins.invalidateAll();
    }

    public void recordWebFetchFailure(boolean networkFailure) {
        recordFailure(LEGACY_ORIGIN, networkFailure);
    }

    public boolean isWebFetchCircuitOpen() {
        return origins.asMap().values().stream()
                .anyMatch(state -> {
                    synchronized (state) {
                        return state.circuitState == CircuitState.OPEN;
                    }
                });
    }

    public int getConsecutiveNetworkFailures() {
        return origins.asMap().values().stream()
                .mapToInt(state -> {
                    synchronized (state) {
                        return state.consecutiveFailures;
                    }
                })
                .max()
                .orElse(0);
    }

    public static String originOf(String url) {
        String value = url == null ? "" : url.trim();
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme() == null
                    ? ""
                    : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null
                    ? ""
                    : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme) || host.isEmpty()) {
                return "";
            }
            String port = uri.getPort() >= 0 ? ":" + uri.getPort() : "";
            return scheme + "://" + host + port;
        } catch (Exception ignored) {
            return "";
        }
    }

    private OriginState state(String origin) {
        ConcurrentMap<String, OriginState> map = origins.asMap();
        return map.computeIfAbsent(origin, ignored -> new OriginState());
    }

    private void reset(String origin) {
        if (origin.isEmpty()) {
            return;
        }
        OriginState state = origins.getIfPresent(origin);
        if (state == null) {
            return;
        }
        synchronized (state) {
            resetState(state);
        }
    }

    private void recordFailure(String origin, boolean networkFailure) {
        if (origin.isEmpty()) {
            return;
        }
        OriginState state = state(origin);
        synchronized (state) {
            if (!networkFailure) {
                resetState(state);
                return;
            }
            state.consecutiveFailures++;
            if (state.circuitState == CircuitState.HALF_OPEN
                    || state.consecutiveFailures >= NETWORK_CIRCUIT_FAILURE_THRESHOLD) {
                open(state);
            }
        }
    }

    private void open(OriginState state) {
        long cooldown = Math.min(
                MAX_COOLDOWN_MILLIS,
                INITIAL_COOLDOWN_MILLIS << Math.min(state.cooldownRound, 4)
        );
        state.circuitState = CircuitState.OPEN;
        state.probeInFlight = false;
        state.openUntilMillis = clock.millis() + cooldown;
        state.cooldownRound++;
    }

    private static void resetState(OriginState state) {
        state.circuitState = CircuitState.CLOSED;
        state.consecutiveFailures = 0;
        state.cooldownRound = 0;
        state.openUntilMillis = 0L;
        state.probeInFlight = false;
    }

    private static WebFetchDecision allowed(String origin, CircuitState circuitState) {
        return new WebFetchDecision(true, null, null, origin, circuitState, 0L, true);
    }

    private static WebFetchDecision denied(String origin,
                                           CircuitState circuitState,
                                           String reason,
                                           String hint,
                                           long retryAfterMs,
                                           boolean retryable) {
        return new WebFetchDecision(false, reason, hint, origin, circuitState, retryAfterMs, retryable);
    }

    private static final class OriginState {
        private CircuitState circuitState = CircuitState.CLOSED;
        private int consecutiveFailures;
        private int cooldownRound;
        private long openUntilMillis;
        private boolean probeInFlight;
    }
}
