package org.wwz.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.BootIdProvider;
import org.wwz.ai.domain.agent.ledger.RecoveryDecision;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.reconcile.IExecutionLedgerReconcileRepository;
import org.wwz.ai.domain.agent.ledger.reconcile.RunTaskMismatch;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.settlement.RunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.types.agent.config.AgentExecutorNames;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 窄看门狗：只扫「后台任务已终态、run 还 RUNNING」这一条不变式。
 *
 * <p>多实例安全依赖心跳租约，而不是只看 bootId：</p>
 * <ul>
 *   <li>本实例（bootId 相同）：按任务终态补一次；</li>
 *   <li>历史行（bootId / heartbeat 为 NULL）：按跨进程死亡处理；</li>
 *   <li>其它实例但心跳已过期：说明对端已死，允许写成 {@code SERVER_RESTART}；</li>
 *   <li>其它实例且心跳仍新鲜：跳过，交给对端自己结算。</li>
 * </ul>
 */
@Slf4j
@Component
public class RunSettlementWatchdog {

    private final IExecutionLedgerReconcileRepository reconcileRepository;
    private final RunSettlementService settlementService;
    private final BootIdProvider bootIdProvider;
    private final CuteRuntimeDependencies dependencies;
    private final TaskScheduler scheduler;

    @Value("${autobots.autoagent.run-settlement.watchdog-enabled:true}")
    private boolean enabled;

    @Value("${autobots.autoagent.run-settlement.watchdog-interval-ms:60000}")
    private long intervalMs;

    @Value("${autobots.autoagent.run-settlement.watchdog-batch-size:200}")
    private int batchSize;

    /**
     * 心跳租约长度。超过该窗口没有心跳，才认为所属实例已死。
     * <p>必须显著大于心跳写入间隔，避免一次 GC / 慢查询就把活实例判死。</p>
     */
    @Value("${autobots.autoagent.run-settlement.heartbeat-stale-ms:180000}")
    private long heartbeatStaleMs;

    public RunSettlementWatchdog(IExecutionLedgerReconcileRepository reconcileRepository,
                                 RunSettlementService settlementService,
                                 BootIdProvider bootIdProvider,
                                 CuteRuntimeDependencies dependencies,
                                 @Qualifier(AgentExecutorNames.HEARTBEAT_SCHEDULER) TaskScheduler scheduler) {
        this.reconcileRepository = reconcileRepository;
        this.settlementService = settlementService;
        this.bootIdProvider = bootIdProvider;
        this.dependencies = dependencies;
        this.scheduler = scheduler;
    }

    @PostConstruct
    void start() {
        if (!enabled) {
            log.info("run settlement watchdog disabled");
            return;
        }
        long interval = Math.max(5_000L, intervalMs);
        scheduler.scheduleWithFixedDelay(this::scanSafely, Duration.ofMillis(interval));
        log.info("run settlement watchdog started intervalMs={} bootId={}", interval,
                bootIdProvider.currentBootId());
    }

    void scanSafely() {
        try {
            scan();
        } catch (Exception e) {
            log.warn("run settlement watchdog scan failed", e);
        }
    }

    void scan() {
        String currentBootId = bootIdProvider.currentBootId();
        LocalDateTime now = LocalDateTime.now();
        List<RunTaskMismatch> rows = reconcileRepository.queryRunsWithTerminalTask(
                currentBootId,
                now.minusNanos(Math.max(1L, heartbeatStaleMs) * 1_000_000L),
                Math.max(1, batchSize));
        if (rows == null || rows.isEmpty()) {
            return;
        }
        for (RunTaskMismatch row : rows) {
            if (recoveryDecision(row, currentBootId, now) == RecoveryDecision.CONTINUE) {
                // 其它实例心跳新鲜：原持有者还活着，交给它自己结算。
                continue;
            }
            SettlementRequest request = toSettlement(row, currentBootId);
            if (request == null) {
                continue;
            }
            log.info("run settlement watchdog converging runId={} requestId={} taskStatus={} bootId={} heartbeatAt={}",
                    row.getRunId(), row.getRequestId(), row.getTaskStatus(), row.getBootId(),
                    row.getHeartbeatAt());
            settlementService.settleNow(request);
        }
    }

    /**
     * 恢复判定（与账本共用 RecoveryDecision）：本实例/无归属历史行代际落后
     * 直接接管；其它实例心跳新鲜视为同代际活持有者 CONTINUE，心跳过期或
     * 缺失则 TAKEOVER。SQL 的心跳过滤只是粗筛，这里是权威门控。
     */
    static RecoveryDecision recoveryDecision(RunTaskMismatch row, String currentBootId,
                                             LocalDateTime now) {
        boolean sameBoot = StringUtils.isNotBlank(row.getBootId())
                && row.getBootId().equals(currentBootId);
        int ownerGeneration = sameBoot || StringUtils.isBlank(row.getBootId()) ? 0 : 1;
        return RecoveryDecision.decide("running", null, row.getHeartbeatAt(), now,
                ownerGeneration, 1);
    }

    private SettlementRequest toSettlement(RunTaskMismatch row, String currentBootId) {
        if (row == null || row.getRunId() == null) {
            return null;
        }
        boolean sameBoot = StringUtils.isNotBlank(row.getBootId())
                && row.getBootId().equals(currentBootId);
        if (!sameBoot) {
            // 进程死过：不知道当时执行到哪，统一标服务重启中断，保留 run 原摘要。
            return base(row)
                    .status(ExecutionLedgerConstants.STATUS_STOPPED)
                    .errorCode("SERVER_RESTART")
                    .errorMsg("服务重启中断，未能正常收尾")
                    .build();
        }
        String taskStatus = StringUtils.defaultString(row.getTaskStatus());
        return switch (taskStatus) {
            case RuntimeBackgroundTask.STATUS_COMPLETED -> base(row)
                    .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                    .summary(row.getTaskOutput())
                    .build();
            case RuntimeBackgroundTask.STATUS_STOPPED -> base(row)
                    .status(ExecutionLedgerConstants.STATUS_STOPPED)
                    .errorCode("TASK_STOP")
                    .errorMsg("被父 Agent 通过 task_stop 停止")
                    .build();
            case RuntimeBackgroundTask.STATUS_LOST -> base(row)
                    .status(ExecutionLedgerConstants.STATUS_FAILED)
                    .errorCode("SERVER_RESTART")
                    .errorMsg("执行体随进程消亡，结果未知")
                    .build();
            default -> base(row)
                    .status(ExecutionLedgerConstants.STATUS_FAILED)
                    .errorCode("TASK_FAILED")
                    .errorMsg(StringUtils.defaultIfBlank(row.getTaskErrorMsg(), "后台任务失败"))
                    .build();
        };
    }

    private SettlementRequest.SettlementRequestBuilder base(RunTaskMismatch row) {
        return SettlementRequest.builder()
                .runId(row.getRunId())
                .requestId(row.getRequestId())
                .sessionId(row.getSessionId())
                .taskId(row.getTaskId())
                .rootSessionId(row.getRootSessionId())
                .dependencies(dependencies)
                .replayContextChain(true);
    }
}
