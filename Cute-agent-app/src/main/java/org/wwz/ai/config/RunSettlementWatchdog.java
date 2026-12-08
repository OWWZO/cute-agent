package org.wwz.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.BootIdProvider;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.reconcile.IExecutionLedgerReconcileRepository;
import org.wwz.ai.domain.agent.ledger.reconcile.RunTaskMismatch;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.settlement.RunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.types.agent.config.AgentExecutorNames;

import java.time.Duration;
import java.util.List;

/**
 * 窄看门狗：只扫「后台任务已终态、run 还 RUNNING」这一条不变式。
 *
 * <p>同一 bootId 说明是本进程漏结算，按任务终态补一次；跨 bootId 说明进程死过，
 * 标 {@code SERVER_RESTART}，不再把所有孤儿一律写成服务重启。</p>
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
        List<RunTaskMismatch> rows = reconcileRepository.queryRunsWithTerminalTask(
                Math.max(1, batchSize));
        if (rows == null || rows.isEmpty()) {
            return;
        }
        String currentBootId = bootIdProvider.currentBootId();
        for (RunTaskMismatch row : rows) {
            SettlementRequest request = toSettlement(row, currentBootId);
            if (request == null) {
                continue;
            }
            log.info("run settlement watchdog converging runId={} requestId={} taskStatus={} bootId={}",
                    row.getRunId(), row.getRequestId(), row.getTaskStatus(), row.getBootId());
            settlementService.settleNow(request);
        }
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
                    .errorMsg("被父 Agent 通过 TaskStop 停止")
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
                .replayWorkingMemory(true);
    }
}
