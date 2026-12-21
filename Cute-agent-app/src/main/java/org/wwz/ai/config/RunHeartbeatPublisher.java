package org.wwz.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.BootIdProvider;
import org.wwz.ai.domain.agent.ledger.reconcile.IExecutionLedgerReconcileRepository;
import org.wwz.ai.types.agent.config.AgentExecutorNames;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 心跳续约：把自己名下仍在运行的 run 打上时间戳。
 *
 * <p>这是多实例结算安全的前提，必须和结算看门狗解耦：看门狗可以按部署需要关闭，
 * 但心跳一旦停更，别的实例就会把本实例正在跑的 run 判成「实例已死」并覆盖成
 * {@code SERVER_RESTART}。</p>
 */
@Slf4j
@Component
public class RunHeartbeatPublisher {

    private final IExecutionLedgerReconcileRepository reconcileRepository;
    private final BootIdProvider bootIdProvider;
    private final TaskScheduler scheduler;

    @Value("${autobots.autoagent.run-settlement.heartbeat-enabled:true}")
    private boolean enabled;

    /**
     * 心跳间隔必须小于看门狗的租约窗口（默认 180s），否则活实例会被判死。
     */
    @Value("${autobots.autoagent.run-settlement.heartbeat-interval-ms:30000}")
    private long intervalMs;

    public RunHeartbeatPublisher(IExecutionLedgerReconcileRepository reconcileRepository,
                                 BootIdProvider bootIdProvider,
                                 @Qualifier(AgentExecutorNames.HEARTBEAT_SCHEDULER) TaskScheduler scheduler) {
        this.reconcileRepository = reconcileRepository;
        this.bootIdProvider = bootIdProvider;
        this.scheduler = scheduler;
    }

    @PostConstruct
    void start() {
        if (!enabled) {
            log.info("run heartbeat disabled");
            return;
        }
        long interval = Math.max(5_000L, intervalMs);
        scheduler.scheduleWithFixedDelay(this::publishSafely, Duration.ofMillis(interval));
        log.info("run heartbeat started intervalMs={} bootId={}", interval,
                bootIdProvider.currentBootId());
    }

    void publishSafely() {
        try {
            publish();
        } catch (Exception e) {
            log.warn("run heartbeat publish failed", e);
        }
    }

    void publish() {
        int touched = reconcileRepository.touchRunningRunHeartbeats(
                bootIdProvider.currentBootId(), LocalDateTime.now());
        if (touched > 0) {
            log.debug("run heartbeat renewed runs={}", touched);
        }
    }
}
