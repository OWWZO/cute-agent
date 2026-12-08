package org.wwz.ai.domain.agent.rag.capability;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.rag.port.DataAgentInitializerPort;

import java.time.Duration;

/**
 * 能力失败上报与恢复的唯一入口。
 *
 * <p>启动初始化、查询链路和索引同步都通过这里进入 DEGRADED，避免“只有启动时
 * 才降级、运行中依赖挂掉却继续报 AVAILABLE”的状态失真。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DataAgentCapabilityRecoveryService {

    private final DataAgentCapabilityRegistry registry;
    private final DataAgentInitializerPort initializerPort;
    private final CapabilityRetryScheduler retryScheduler;

    /**
     * 查询链路失败：只有当前仍标记为 AVAILABLE 时才降级，避免并发失败把
     * 已经安排好的重试次数不断重置。
     */
    public void reportRuntimeFailure(String capability, Throwable error) {
        if (registry.status(capability).state() != CapabilityState.AVAILABLE) {
            return;
        }
        handleFailure(capability, error);
    }

    public void handleFailure(String capability, Throwable error) {
        if (CapabilityFailureClassifier.classify(error)
                == CapabilityFailureClassifier.Kind.PERMANENT) {
            registry.markDisabled(capability, error);
            log.error("{} capability disabled permanently: {}", capability, error.getMessage(), error);
            return;
        }
        int failures = registry.status(capability).consecutiveFailures() + 1;
        Duration delay = CapabilityBackoff.delay(failures);
        registry.markDegraded(capability, error, delay);
        log.warn("{} capability degraded, retry in {}s: {}",
                capability, delay.toSeconds(), error.getMessage(), error);
        retryScheduler.schedule(capability, delay, () -> recover(capability));
    }

    /**
     * 依赖恢复后重新探测；成功即回到 AVAILABLE，无需重启 Java。
     */
    public void recover(String capability) {
        try {
            if (DataAgentCapabilityRegistry.QDRANT.equals(capability)) {
                initializerPort.initializeVectorIndex(
                        false, registry.getEmbeddingDimension());
                registry.markAvailable(DataAgentCapabilityRegistry.QDRANT);
                registry.markAvailable(DataAgentCapabilityRegistry.EMBEDDING);
            } else if (DataAgentCapabilityRegistry.ES.equals(capability)) {
                initializerPort.initializeColumnValueIndex(false);
                registry.markAvailable(DataAgentCapabilityRegistry.ES);
            } else {
                log.warn("unknown capability retry ignored: {}", capability);
                return;
            }
            log.info("{} capability recovered", capability);
        } catch (Exception e) {
            handleFailure(capability, e);
        }
    }
}
