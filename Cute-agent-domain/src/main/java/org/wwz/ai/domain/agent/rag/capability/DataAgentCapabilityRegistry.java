package org.wwz.ai.domain.agent.rag.capability;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 进程内的能力状态注册表。
 *
 * <p>{@code enable} 是配置意图，{@code status} 是运行可用性；两者不能互相改写。
 * 状态只在内存里，重启后重新探测。</p>
 */
@Component
public class DataAgentCapabilityRegistry {

    public static final String QDRANT = "qdrant";
    public static final String ES = "es";
    public static final String EMBEDDING = "embedding";

    private final ConcurrentMap<String, CapabilityStatus> statuses = new ConcurrentHashMap<>();
    private volatile int embeddingDimension = 1024;

    @Autowired
    public DataAgentCapabilityRegistry(DataQuerySettings settings) {
        registerConfigured(QDRANT, Boolean.TRUE.equals(settings.getQdrantConfig().getEnable()));
        registerConfigured(EMBEDDING, Boolean.TRUE.equals(settings.getQdrantConfig().getEnable()));
        registerConfigured(ES, Boolean.TRUE.equals(settings.getEsConfig().getEnable()));
    }

    /** 测试/无配置场景使用：所有能力默认不可用。 */
    public DataAgentCapabilityRegistry() {
    }

    public CapabilityStatus status(String capability) {
        return statuses.getOrDefault(capability, CapabilityStatus.configuredOff(capability));
    }

    public boolean isAvailable(String capability) {
        return status(capability).isAvailable();
    }

    public int getEmbeddingDimension() {
        return embeddingDimension;
    }

    public void setEmbeddingDimension(int embeddingDimension) {
        if (embeddingDimension > 0) {
            this.embeddingDimension = embeddingDimension;
        }
    }

    public CapabilityStatus markAvailable(String capability) {
        return statuses.compute(capability, (name, previous) ->
                (previous == null ? CapabilityStatus.pending(name) : previous)
                        .available(Instant.now()));
    }

    public CapabilityStatus markDegraded(String capability, Throwable error, Duration retryDelay) {
        Instant now = Instant.now();
        Instant nextRetryAt = retryDelay == null ? null : now.plus(retryDelay);
        return statuses.compute(capability, (name, previous) ->
                (previous == null ? CapabilityStatus.pending(name) : previous)
                        .degraded(error, now, nextRetryAt));
    }

    public CapabilityStatus markDisabled(String capability, Throwable error) {
        Instant now = Instant.now();
        return statuses.compute(capability, (name, previous) ->
                (previous == null ? CapabilityStatus.pending(name) : previous)
                        .disabled(error, now));
    }

    public Map<String, CapabilityStatus> snapshot() {
        return Collections.unmodifiableMap(new TreeMap<>(statuses));
    }

    private void registerConfigured(String capability, boolean configured) {
        statuses.put(capability, configured
                ? CapabilityStatus.pending(capability)
                : CapabilityStatus.configuredOff(capability));
    }
}
