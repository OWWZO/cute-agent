package org.wwz.ai.domain.agent.runtime.llm;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassification;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassifier;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureInspector;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureReason;

import java.time.LocalDateTime;

/**
 * LLM invocation 账本写入：开一条、收一条。
 * <p>
 * 所有写入都以「有活跃 run + 当前线程有 agentName」为闸门，缺失时 fail-open 返回
 * {@link Handle#disabled}，不让可选持久化阻断模型调用。
 * <p>
 * 时序不变量：prompt 观测快照必须在 {@link #start} 之前写入，
 * {@link #start} 从 {@link LlmPromptObservability#current()} 读取估算值。
 */
@Slf4j
final class LlmInvocationLedger {

    private final AgentContext context;
    private final String model;

    LlmInvocationLedger(AgentContext context, String model) {
        this.context = context;
        this.model = model;
    }

    /**
     * 开一条 invocation 账本行。
     *
     * @return 句柄；不可写账本时返回 disabled 句柄（携带计时但不含 invocationId）
     */
    Handle start(String callKind, boolean stream) {
        ReplayTiming runtimeTiming = ReplayTiming.startRuntime();
        ReplayTiming.CurrentLlmDiagnostics diagnostics = ReplayTiming.startCurrentLlmDiagnostics();
        if (context == null || !context.hasActiveLedgerRun() || context.getAgentRunState() == null) {
            ReplayTiming.clearCurrentLlmDiagnostics();
            return Handle.disabled(runtimeTiming, stream, callKind);
        }
        // invocation 的 prompt 估算和观测快照来自当前线程上下文，必须在异步切换前捕获。
        LocalDateTime startedAt = runtimeTiming.getStartedAt();
        int invocationSeq = context.getAgentRunState().nextInvocationSeq();
        String agentName = context.getAgentRunState().getCurrentAgentName();
        Integer stepNo = context.getAgentRunState().getCurrentStepNo();
        if (StringUtils.isBlank(agentName)) {
            log.error("{} skip llm invocation ledger insert: blank agentName, seq={}, stepNo={}, model={}, callKind={}, thread={}",
                    context.getRequestId(), invocationSeq, stepNo, model, callKind, Thread.currentThread().getName());
            ReplayTiming.clearCurrentLlmDiagnostics();
            return Handle.disabled(runtimeTiming, stream, callKind);
        }
        log.info("{} start llm invocation seq={} agentName={} stepNo={} model={} callKind={} stream={} thread={}",
                context.getRequestId(), invocationSeq, agentName, stepNo, model, callKind, stream,
                Thread.currentThread().getName());
        LlmPromptObservability.ObservationBundle obs = LlmPromptObservability.current();
        TokenCounter.PromptEstimate est = obs == null ? null : obs.getEstimate();
        Long invocationId;
        try {
            invocationId = context.getExecutionRecorder().createLlmInvocation(LlmInvocationStartRecord.builder()
                    .runId(context.getAgentRunState().getRunId())
                    .requestId(ExecutionLedgerRunSupport.ledgerRequestId(context))
                    .sessionId(context.getSessionId())
                    .invocationSeq(invocationSeq)
                    .agentName(agentName)
                    .agentId(StringUtils.defaultIfBlank(context.getSubAgentId(), "main"))
                    .stepNo(stepNo)
                    .callKind(callKind)
                    .streaming(stream)
                    .modelName(model)
                    .startedAt(startedAt)
                    .systemFingerprint(obs == null ? null : obs.getSystemFingerprint())
                    .estTotalTokens(est == null ? null : est.getEstimatedTotalTokens())
                    .estSystemTokens(est == null ? null : est.getSystemTokens())
                    .estMessageTokens(est == null ? null : est.getMessageTokens())
                    .estToolTokens(est == null ? null : est.getToolTokens())
                    .messageCount(est == null ? null : est.getMessageCount())
                    .toolCount(est == null ? null : est.getToolCount())
                    .cacheStatus(LlmPromptObservability.cacheStatusForLedger(obs))
                    .cacheRiskFlags(LlmPromptObservability.cacheRiskFlagsForLedger(obs))
                    .contextBreakdownJson(ContextUsageBreakdownCodec.toJson(
                            obs == null ? null : obs.getBreakdown()))
                    .build());
        } catch (RuntimeException e) {
            log.warn("{} llm invocation ledger start failed, model={}, callKind={}",
                    context.getRequestId(), model, callKind, e);
            if (context.getAgentRunState().isStrictLedgerWrites()) {
                throw new IllegalStateException(
                        "strict ledger write failed: createLlmInvocation", e);
            }
            context.getAgentRunState().bindCurrentLlmInvocationId(null);
            ReplayTiming.clearCurrentLlmDiagnostics();
            return Handle.disabled(runtimeTiming, stream, callKind);
        }
        context.getAgentRunState().bindCurrentLlmInvocationId(invocationId);
        return new Handle(invocationId, obs, runtimeTiming, diagnostics, stream, callKind);
    }

    /** 成功收口：从响应里取正文、推理正文、工具数、用量、结束原因。 */
    void finish(Handle handle, LLM.ToolCallResponse response) {
        restoreObservation(handle);
        completeTiming(handle);
        if (response != null) {
            response.setTiming(ReplayTiming.copyOf(handle.runtimeTiming()));
            if (handle.enabled()) {
                response.setLlmInvocationId(handle.invocationId());
            }
        }
        long durationMs = handle.runtimeTiming() == null || handle.runtimeTiming().getDurationMs() == null
                ? 0L
                : handle.runtimeTiming().getDurationMs();
        LlmUsageSnapshot usage = response == null ? LlmUsageSnapshot.empty() : response.toUsageSnapshot();
        LlmPromptObservability.logResponse(
                context,
                model,
                ExecutionLedgerConstants.CALL_KIND_ASK_TOOL,
                usage,
                durationMs
        );
        write(handle,
                ExecutionLedgerConstants.STATUS_SUCCESS,
                response == null ? null : response.getContent(),
                response == null ? null : response.getReasoningContent(),
                response == null ? null : response.getProviderStateJson(),
                response == null || response.getToolCalls() == null ? 0 : response.getToolCalls().size(),
                usage,
                response == null ? null : response.getFinishReason(),
                null);
    }

    /** 失败收口：状态按取消/超时/普通失败区分。 */
    void finish(Handle handle, Throwable throwable) {
        restoreObservation(handle);
        recordFailureDiagnostics(handle, throwable);
        write(handle,
                resolveFailureStatus(throwable),
                LlmCancelledException.partialContentOf(throwable),
                null,
                null,
                0,
                null,
                null,
                // 账本 error_msg 会进回放和 UI；provider 原始文本可能带 URL/请求体，
                // 这里只落统一的用户可读原因。
                throwable == null ? null : LlmUserFacingError.toUserMessage(throwable));
    }

    private void recordFailureDiagnostics(Handle handle, Throwable throwable) {
        if (handle == null || handle.diagnostics() == null || throwable == null) {
            return;
        }
        LlmFailureClassification classification = LlmFailureClassifier.classify(throwable, false);
        String failureCode = classification.reason() == LlmFailureReason.UNKNOWN
                ? classification.code().name()
                : classification.reason().name();
        handle.diagnostics()
                .failureCode(failureCode)
                .providerRequestId(LlmFailureInspector.providerRequestId(throwable))
                .failureStage(resolveFailureStage(handle));
    }

    private static String resolveFailureStage(Handle handle) {
        if (handle == null || handle.runtimeTiming() == null) {
            return null;
        }
        if (!handle.streaming()) {
            return null;
        }
        if (handle.runtimeTiming().getFirstTokenAt() == null) {
            return "BEFORE_FIRST_TOKEN";
        }
        return handle.diagnostics() != null
                && Integer.valueOf(1).equals(handle.diagnostics().streamCompleted())
                ? "STREAM_COMPLETED"
                : "AFTER_FIRST_TOKEN";
    }

    /** 不带 reasoningContent 的收口，等价于传 null。 */
    void finish(Handle handle,
                Integer status,
                String responseText,
                Integer toolCallCount,
                LlmUsageSnapshot usage,
                String finishReason,
                String errorMsg) {
        write(handle, status, responseText, null, null, toolCallCount, usage, finishReason, errorMsg);
    }

    /**
     * 账本终态的唯一写入口。
     *
     * @param status           ExecutionLedgerConstants.STATUS_*
     * @param responseText     已产出正文；失败/超时为 null
     * @param reasoningContent 模型原生 CoT
     * @param providerStateJson Responses 隐藏续接状态；Chat Completions 为 null
     * @param toolCallCount    本次响应解析出的工具数
     * @param usage            供应商返回的用量；null 视为空
     */
    void write(Handle handle,
               Integer status,
               String responseText,
               String reasoningContent,
               String providerStateJson,
               Integer toolCallCount,
               LlmUsageSnapshot usage,
               String finishReason,
               String errorMsg) {
        completeTiming(handle);
        LlmUsageSnapshot snapshot = usage == null ? LlmUsageSnapshot.empty() : usage;
        if (context == null || handle == null) {
            LlmPromptObservability.clear();
            return;
        }
        // 预算必须按真实供应商用量累计；即使账本句柄因观测失败被禁用，
        // 也不能漏掉这次调用对 run 总成本的影响。
        if (context.getRunBudget() != null && snapshot.getTotalTokens() != null) {
            context.getRunBudget().recordTokens(snapshot.getTotalTokens());
        }
        if (context.getAgentRunState() != null) {
            context.getAgentRunState().recordTokenUsage(snapshot.getTotalTokens());
        }
        if (!handle.enabled()) {
            LlmPromptObservability.clear();
            return;
        }
        try {
            // 完成时重新取回 invocation 创建阶段的观测快照，合并最终 token/cache 信息后一次性落账本。
            // 清理当前线程观测是必要的，否则复用线程会把本次模型调用的数据带进下一请求。
            restoreObservation(handle);
            LlmPromptObservability.ObservationBundle obs = LlmPromptObservability.current();
            if (obs == null || obs.getUsage() == null || obs.getUsage().isEmpty()) {
                if (!snapshot.isEmpty()) {
                    LlmPromptObservability.logResponse(
                            context, model, handle.callKind(), snapshot, 0L);
                    obs = LlmPromptObservability.current();
                }
            }
            LlmInvocationFinishRecord record = LlmInvocationFinishRecord.builder()
                    .llmInvocationId(handle.invocationId())
                    .requestId(ExecutionLedgerRunSupport.ledgerRequestId(context))
                    .sessionId(context.getSessionId())
                    .status(status)
                    .responseText(responseText)
                    .reasoningContent(reasoningContent)
                    .providerStateJson(providerStateJson)
                    .toolCallCount(toolCallCount)
                    .retryAttempt(handle.diagnostics() == null
                            ? null
                            : handle.diagnostics().retryAttempt())
                    .promptTokens(snapshot.getPromptTokens())
                    .completionTokens(snapshot.getCompletionTokens())
                    .totalTokens(snapshot.getTotalTokens())
                    .cachedPromptTokens(snapshot.getCachedPromptTokens())
                    .cacheWritePromptTokens(snapshot.getCacheWritePromptTokens())
                    .promptTextTokens(snapshot.getPromptTextTokens())
                    .promptAudioTokens(snapshot.getPromptAudioTokens())
                    .promptImageTokens(snapshot.getPromptImageTokens())
                    .completionTextTokens(snapshot.getCompletionTextTokens())
                    .completionAudioTokens(snapshot.getCompletionAudioTokens())
                    .reasoningTokens(snapshot.getReasoningTokens())
                    .cacheStatus(LlmPromptObservability.cacheStatusForLedger(obs))
                    .cacheRiskFlags(LlmPromptObservability.cacheRiskFlagsForLedger(obs))
                    .finishReason(finishReason)
                    .errorMsg(errorMsg)
                    .firstTokenAt(handle.runtimeTiming() == null
                            ? null
                            : handle.runtimeTiming().getFirstTokenAt())
                    .lastChunkAt(handle.diagnostics() == null ? null : handle.diagnostics().lastChunkAt())
                    .chunkCount(handle.diagnostics() == null ? null : handle.diagnostics().chunkCount())
                    .streamCompleted(handle.diagnostics() == null ? null : handle.diagnostics().streamCompleted())
                    .toolCallStarted(handle.diagnostics() == null ? null : handle.diagnostics().toolCallStarted())
                    .partialArgumentsLength(handle.diagnostics() == null
                            ? null
                            : handle.diagnostics().partialArgumentsLength())
                    .failureCode(handle.diagnostics() == null ? null : handle.diagnostics().failureCode())
                    .failureStage(handle.diagnostics() == null ? null : handle.diagnostics().failureStage())
                    .providerRequestId(handle.diagnostics() == null
                            ? null
                            : handle.diagnostics().providerRequestId())
                    .finishedAt(handle.runtimeTiming() == null || handle.runtimeTiming().getFinishedAt() == null
                            ? LocalDateTime.now()
                            : handle.runtimeTiming().getFinishedAt())
                    .build();
            context.getExecutionRecorder().finishLlmInvocation(record);
        } catch (RuntimeException e) {
            log.warn("{} llm invocation ledger finish failed, invocationId={}",
                    context == null ? "-" : context.getRequestId(),
                    handle == null ? null : handle.invocationId(), e);
            if (context != null && handle != null && handle.invocationId() != null) {
                try {
                    LlmInvocationFinishRecord fallback = LlmInvocationFinishRecord.builder()
                            .llmInvocationId(handle.invocationId())
                            .requestId(ExecutionLedgerRunSupport.ledgerRequestId(context))
                            .sessionId(context.getSessionId())
                            .status(status)
                            .responseText(responseText)
                            .reasoningContent(reasoningContent)
                            .providerStateJson(providerStateJson)
                            .toolCallCount(toolCallCount)
                            .retryAttempt(handle.diagnostics() == null
                                    ? null
                                    : handle.diagnostics().retryAttempt())
                            .promptTokens(snapshot.getPromptTokens())
                            .completionTokens(snapshot.getCompletionTokens())
                            .totalTokens(snapshot.getTotalTokens())
                            .cachedPromptTokens(snapshot.getCachedPromptTokens())
                            .cacheWritePromptTokens(snapshot.getCacheWritePromptTokens())
                            .promptTextTokens(snapshot.getPromptTextTokens())
                            .promptAudioTokens(snapshot.getPromptAudioTokens())
                            .promptImageTokens(snapshot.getPromptImageTokens())
                            .completionTextTokens(snapshot.getCompletionTextTokens())
                            .completionAudioTokens(snapshot.getCompletionAudioTokens())
                            .reasoningTokens(snapshot.getReasoningTokens())
                            .finishReason(finishReason)
                            .errorMsg(errorMsg)
                            .firstTokenAt(handle.runtimeTiming() == null
                                    ? null
                                    : handle.runtimeTiming().getFirstTokenAt())
                            .lastChunkAt(handle.diagnostics() == null ? null : handle.diagnostics().lastChunkAt())
                            .chunkCount(handle.diagnostics() == null ? null : handle.diagnostics().chunkCount())
                            .streamCompleted(handle.diagnostics() == null ? null : handle.diagnostics().streamCompleted())
                            .toolCallStarted(handle.diagnostics() == null ? null : handle.diagnostics().toolCallStarted())
                            .partialArgumentsLength(handle.diagnostics() == null
                                    ? null
                                    : handle.diagnostics().partialArgumentsLength())
                            .failureCode(handle.diagnostics() == null ? null : handle.diagnostics().failureCode())
                            .failureStage(handle.diagnostics() == null ? null : handle.diagnostics().failureStage())
                            .providerRequestId(handle.diagnostics() == null
                                    ? null
                                    : handle.diagnostics().providerRequestId())
                            .finishedAt(handle.runtimeTiming() == null
                                    || handle.runtimeTiming().getFinishedAt() == null
                                    ? LocalDateTime.now()
                                    : handle.runtimeTiming().getFinishedAt())
                            .build();
                    context.getExecutionRecorder().finishLlmInvocationWithoutTimeline(fallback);
                } catch (RuntimeException fallbackError) {
                    log.warn("{} llm invocation ledger fallback failed, invocationId={}",
                            context.getRequestId(), handle.invocationId(), fallbackError);
                }
            }
        } finally {
            // fail-open（无 run / 空 agentName / 无 context）同样要清理：否则线程复用时
            // 下一次调用会把本次的 cacheStatus/usage 当成自己的观测快照。
            LlmPromptObservability.clear();
            ReplayTiming.clearCurrentLlmDiagnostics();
        }
    }

    /** 用户停止优先于异常类型，避免停止被记成 FAILED。 */
    private int resolveFailureStatus(Throwable throwable) {
        if (context != null && context.isRunCancelled()) {
            return ExecutionLedgerConstants.STATUS_STOPPED;
        }
        return ExecutionLedgerConstants.resolveFailureStatus(throwable);
    }

    private static void restoreObservation(Handle handle) {
        if (handle == null || handle.observationBundle() == null) {
            return;
        }
        if (LlmPromptObservability.current() == null) {
            LlmPromptObservability.restore(handle.observationBundle());
        }
    }

    private static void completeTiming(Handle handle) {
        if (handle != null) {
            ReplayTiming.finishRuntime(handle.runtimeTiming());
        }
    }

    /**
     * 一次 invocation 的账本句柄：ID、创建时的观测快照、墙钟计时和真实 callKind。
     */
    record Handle(Long invocationId,
                  LlmPromptObservability.ObservationBundle observationBundle,
                  ReplayTiming runtimeTiming,
                  ReplayTiming.CurrentLlmDiagnostics diagnostics,
                  boolean streaming,
                  String callKind) {

        static Handle disabled(ReplayTiming runtimeTiming, boolean streaming, String callKind) {
            return new Handle(null, null, runtimeTiming, null, streaming, callKind);
        }

        static Handle disabled(ReplayTiming runtimeTiming) {
            return new Handle(null, null, runtimeTiming, null, false, null);
        }

        boolean enabled() {
            return invocationId != null;
        }
    }
}
