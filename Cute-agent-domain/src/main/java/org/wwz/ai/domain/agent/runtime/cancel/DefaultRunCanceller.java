package org.wwz.ai.domain.agent.runtime.cancel;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.settlement.RunSettlementService;
import org.wwz.ai.domain.agent.runtime.settlement.SettlementRequest;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一停止实现：取消信号 + 资源中止钩子（由 {@link RunCancellation} 触发）+ 异步结算。
 *
 * <p><b>不调用 {@code future.cancel(true)}。</b> Agent 逻辑线程只通过取消检查点
 * 与资源中止自然退出，收尾写入不会被中断。</p>
 */
@Slf4j
@Component
public class DefaultRunCanceller implements RunCanceller {

    private final ActiveAgentRunRegistry activeRunRegistry;
    private final ObjectProvider<RunSettlementService> settlementProvider;
    private final ObjectProvider<ISubagentLedgerRepository> subagentLedgerProvider;

    @Autowired
    public DefaultRunCanceller(ActiveAgentRunRegistry activeRunRegistry,
                               ObjectProvider<RunSettlementService> settlementProvider,
                               ObjectProvider<ISubagentLedgerRepository> subagentLedgerProvider) {
        this.activeRunRegistry = activeRunRegistry;
        this.settlementProvider = settlementProvider;
        this.subagentLedgerProvider = subagentLedgerProvider;
    }

    public DefaultRunCanceller(ActiveAgentRunRegistry activeRunRegistry,
                               ObjectProvider<RunSettlementService> settlementProvider) {
        this(activeRunRegistry, settlementProvider, null);
    }

    @Override
    public CancelResult cancel(CancelRequest request) {
        if (request == null || request.reason() == null) {
            return new CancelResult(false, 0, "停止请求无效");
        }
        List<ActiveAgentRunRegistry.ActiveRun> targets = resolveTargets(request);
        if (targets.isEmpty()) {
            return new CancelResult(false, 0, "未找到进行中的 run");
        }
        int cancelled = 0;
        for (ActiveAgentRunRegistry.ActiveRun run : targets) {
            CancelReason reason = resolveTargetReason(run, request);
            if (activeRunRegistry.cancel(run.getRequestId(), reason.cancellationReason())) {
                cancelled++;
            }
            submitSettlement(run, request, reason);
        }
        log.info("cancel run scope={} reason={} targets={} firstCancel={}",
                request.scope(), request.reason().errorCode(), targets.size(), cancelled);
        return new CancelResult(cancelled > 0, cancelled,
                cancelled > 0 ? "已请求停止" : "run 已在停止中");
    }

    private List<ActiveAgentRunRegistry.ActiveRun> resolveTargets(CancelRequest request) {
        Map<String, ActiveAgentRunRegistry.ActiveRun> targets = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(request.requestId())) {
            activeRunRegistry.find(request.requestId()).ifPresent(run -> targets.put(run.getRequestId(), run));
        } else if (StringUtils.isNotBlank(request.sessionId())) {
            activeRunRegistry.findBySessionId(request.sessionId())
                    .ifPresent(run -> targets.put(run.getRequestId(), run));
        }
        // TaskStop 按 agentId 定位：子会话 id 由 agentId 确定性派生。
        if (StringUtils.isNotBlank(request.agentId())) {
            String childSessionId = SubAgentContextFactory.newChildSessionId(request.agentId());
            activeRunRegistry.findBySessionId(childSessionId)
                    .ifPresent(run -> targets.put(run.getRequestId(), run));
        }
        if (request.scope() == CancelScope.SUBTREE
                && StringUtils.isNotBlank(request.agentId())) {
            // 整树取消范围以 ancestors 闭包为准，逐个后代 run 显式取消结算，
            // 不依赖取消令牌沿父链透传（task_stop 令牌本就不级联）。
            for (String descendantId : descendantIds(request.agentId())) {
                String descendantSessionId =
                        SubAgentContextFactory.newChildSessionId(descendantId);
                activeRunRegistry.findBySessionId(descendantSessionId)
                        .ifPresent(run -> targets.putIfAbsent(run.getRequestId(), run));
            }
        }
        if (request.scope() == CancelScope.ROOT) {
            String rootSessionId = targets.values().stream()
                    .map(activeRunRegistry::resolveRootSessionId)
                    .filter(StringUtils::isNotBlank)
                    .findFirst()
                    .orElse(request.sessionId());
            for (ActiveAgentRunRegistry.ActiveRun run
                    : activeRunRegistry.findByRootSessionId(rootSessionId)) {
                targets.putIfAbsent(run.getRequestId(), run);
            }
        }
        return new ArrayList<>(targets.values());
    }

    /**
     * 根 run 用入口原因（USER_STOP / TASK_STOP），同树的其他 run 统一记为
     * PARENT_CANCELLED，前端才能区分“用户停的”和“被父 run 连带的”。
     */
    private CancelReason resolveTargetReason(ActiveAgentRunRegistry.ActiveRun run,
                                             CancelRequest request) {
        if (request.scope() == CancelScope.AGENT) {
            return request.reason();
        }
        boolean rootTarget = StringUtils.isNotBlank(request.requestId())
                ? request.requestId().equals(run.getRequestId())
                : StringUtils.equals(request.sessionId(), run.getSessionId())
                        || (StringUtils.isNotBlank(request.agentId())
                                && SubAgentContextFactory.newChildSessionId(request.agentId())
                                        .equals(run.getSessionId()));
        return rootTarget ? request.reason() : CancelReason.PARENT_CANCELLED;
    }

    private List<String> descendantIds(String agentId) {
        ISubagentLedgerRepository ledger = subagentLedgerProvider == null
                ? null : subagentLedgerProvider.getIfAvailable();
        if (ledger == null) {
            return List.of();
        }
        try {
            List<String> ids = ledger.descendantAgentIds(agentId);
            return ids == null ? List.of() : ids;
        } catch (RuntimeException e) {
            log.warn("descendant lookup failed agentId={}", agentId, e);
            return List.of();
        }
    }

    private void submitSettlement(ActiveAgentRunRegistry.ActiveRun run,
                                  CancelRequest request,
                                  CancelReason reason) {
        RunSettlementService settlement = settlementProvider == null
                ? null
                : settlementProvider.getIfAvailable();
        if (settlement == null) {
            return;
        }
        AgentContext context = run.getAgentContext();
        Long runId = context == null || context.getAgentRunState() == null
                ? null
                : context.getAgentRunState().getRunId();
        settlement.settle(SettlementRequest.builder()
                .runId(runId)
                .requestId(run.getRequestId())
                .sessionId(run.getSessionId())
                .status(ExecutionLedgerConstants.STATUS_STOPPED)
                .errorCode(reason.errorCode())
                .errorMsg(reason.message())
                .summary(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY)
                .taskId(request.taskId())
                .rootSessionId(context == null ? null : context.getRootSessionId())
                .dependencies(context == null ? null : context.getRuntimeDependencies())
                .replayContextChain(false)
                .build());
    }
}
