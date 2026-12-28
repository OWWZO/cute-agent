package org.wwz.ai.domain.agent.runtime.agent;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.budget.RunBudget;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.planmode.PlanModeToolPolicy;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationBudget;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolArgumentNormalizer;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContractRegistry;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolInputRules;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolInputSchemaValidator;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemaValidator;
import org.wwz.ai.domain.agent.runtime.tool.canvas.CanvasPublishArgSalvage;
import org.wwz.ai.domain.agent.runtime.tool.common.WebFetchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;
import org.wwz.ai.domain.agent.runtime.askuser.UserInputRequiredException;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRequiredException;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRequiredException;
import org.wwz.ai.domain.agent.runtime.tool.common.mcp.McpToolNames;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.AskUserQuestionTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.RequestDesktopControlTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCall;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentExecutionScope;
import org.wwz.ai.types.agent.exception.AgentExecutorBusyException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 工具执行管线：预登记 → 执行 → observation 收口 → 账本/产物/SSE 终态。
 * <p>
 * 协作方：{@link ToolLedgerRecorder} 写账本，{@link ToolBatchRunner} 管并发与取消，
 * {@link ToolCallEventEmitter} 装配 SSE 协议，{@link ToolTimingTracker} 记墙钟。
 * 本类只保留编排顺序与单工具执行语义。
 */
@Slf4j
final class ToolExecutionPipeline {

    /** DEBUG 日志中工具入参/结果的最大字符数，避免超大载荷刷爆日志。 */
    private static final int LOG_PAYLOAD_LIMIT = 2048;

    /** 常见凭证字段名；DEBUG 打印工具入参时把这些字段的值替换为 ***。 */
    private static final Pattern SENSITIVE_LOG_FIELD = Pattern.compile(
            "(?i)(\\b(?:api[_-]?key|apikey|access[_-]?token|token|secret|password|authorization)"
                    + "[\\\"']?\\s*[=:]\\s*[\\\"']?)([^\\\"',}\\]]+)");

    private final BaseAgent agent;
    private final ToolTimingTracker timings = new ToolTimingTracker();
    private final ToolLedgerRecorder ledger;
    private final ToolBatchRunner batchRunner;
    private final ToolCallEventEmitter events;

    ToolExecutionPipeline(BaseAgent agent) {
        this.agent = agent;
        this.ledger = new ToolLedgerRecorder(agent, timings);
        this.batchRunner = new ToolBatchRunner(agent);
        this.events = new ToolCallEventEmitter(agent, timings, ledger);
    }

    ToolExecutionOutcome executeOne(ToolCall command) {
        List<ToolCall> commands = command == null ? List.of() : List.of(command);
        timings.start(commands);
        Map<String, ToolDispatch> dispatches = resolveAll(commands);
        Map<String, Long> toolInvocationIds = ensureToolInvocationIds(dispatches, commands);
        AgentContext context = agent.getContext();
        if (context != null && context.getAgentRunState() != null && !toolInvocationIds.isEmpty()) {
            context.getAgentRunState().bindToolInvocationIds(toolInvocationIds);
        }
        Map<String, Integer> dispatchIndexMapping = buildDispatchIndexMapping(commands);
        events.emitRunning(commands, dispatches, dispatchIndexMapping);
        ToolDispatch dispatch = dispatches.get(command == null ? null : command.getId());
        ToolExecutionOutcome outcome = finalizeOutcome(command, executeInternal(dispatch, command));
        settle(command, dispatch, dispatchIndexMapping.get(command == null ? null : command.getId()), outcome);
        return outcome;
    }

    Map<String, ToolExecutionOutcome> executeBatch(List<ToolCall> commands) {
        Map<String, ToolExecutionOutcome> result = new ConcurrentHashMap<>();
        if (commands == null || commands.isEmpty()) {
            return result;
        }

        timings.start(commands);

        AgentContext context = agent.getContext();
        if (context != null && context.isRunCancelled()) {
            return finishCancelledBeforeStart(commands);
        }

        String soleYieldViolation = detectSoleYieldToolViolation(commands);
        if (soleYieldViolation != null) {
            return rejectMixedYieldBatch(commands, soleYieldViolation);
        }

        Map<String, Integer> dispatchIndexMapping = buildDispatchIndexMapping(commands);
        Map<String, ToolDispatch> dispatches = resolveAll(commands);
        Map<String, Long> toolInvocationIds = ensureToolInvocationIds(dispatches, commands);
        if (context != null && context.getAgentRunState() != null) {
            context.getAgentRunState().bindToolInvocationIds(toolInvocationIds);
        }
        events.emitRunning(commands, dispatches, dispatchIndexMapping);

        AtomicReference<RuntimeException> yieldSignal = new AtomicReference<>();
        List<CompletableFuture<Void>> futures = new ArrayList<>(commands.size());
        List<CompletableFuture<?>> executionFutures = new ArrayList<>(commands.size());
        for (ToolCall toolCall : commands) {
            Executor executor = batchRunner.executorFor(toolCall);
            String scene = batchRunner.isAgentDispatchTool(toolCall) ? "subAgentBatch" : "toolBatch";
            CompletableFuture<ToolExecutionOutcome> executionFuture = AgentExecutorSupport
                    .supplyAsync(executor, scene, context,
                            () -> finalizeOutcome(toolCall, executeInternal(dispatches.get(toolCall.getId()), toolCall)));
            if (batchRunner.isAgentDispatchTool(toolCall) && rejectedBecauseBusy(executionFuture)) {
                // Agent 工具本身必须拥有 CallerRuns 语义：task 池满时不是把失败写回模型，
                // 而是在当前 ReAct 线程继续执行同一个工具，避免父子树互相等线程。
                log.warn("{} Agent tool task pool busy, falling back to caller-runs",
                        context == null ? "-" : context.getRequestId());
                executionFuture = CompletableFuture.completedFuture(
                        SubAgentExecutionScope.runInline(
                                () -> finalizeOutcome(toolCall,
                                        executeInternal(dispatches.get(toolCall.getId()), toolCall))));
            }
            executionFutures.add(executionFuture);
            futures.add(executionFuture.handle((outcome, error) -> {
                if (ToolBatchRunner.isCancellation(error)) {
                    return null;
                }
                if (error != null) {
                    Throwable root = ToolBatchRunner.unwrap(error);
                    // 让出类工具的异常不是失败，而是本轮执行要中断的信号，交给上层收口。
                    if (root instanceof UserInputRequiredException
                            || root instanceof DesktopControlRequiredException
                            || root instanceof PlanApprovalRequiredException) {
                        yieldSignal.compareAndSet(null, (RuntimeException) root);
                        return null;
                    }
                    String msg = root.getMessage() == null
                            ? root.getClass().getSimpleName()
                            : root.getMessage();
                    completeToolOutcome(result, toolCall, dispatches,
                            toolFailureOutcome("Tool execution error: " + msg, msg),
                            dispatchIndexMapping, true);
                    return null;
                }
                completeToolOutcome(result, toolCall, dispatches, outcome, dispatchIndexMapping, true);
                return null;
            }));
        }

        batchRunner.await(futures, executionFutures, commands);
        if (yieldSignal.get() != null) {
            throw yieldSignal.get();
        }
        for (ToolCall command : commands) {
            if (command == null || StringUtils.isBlank(command.getId()) || result.containsKey(command.getId())) {
                continue;
            }
            boolean cancelled = context != null && context.isRunCancelled();
            completeToolOutcome(
                    result,
                    command,
                    dispatches,
                    cancelled
                            ? userStopOutcome("工具执行已取消：用户停止本轮对话")
                            : toolFailureOutcome("工具执行超时，已终止等待", "TOOL_BATCH_TIMEOUT"),
                    dispatchIndexMapping,
                    false);
        }
        return orderedOutcomes(commands, result);
    }

    Map<String, Object> parseToolParam(ToolCall command) {
        if (command == null || command.getFunction() == null) {
            return Map.of();
        }
        String toolName = command.getFunction().getName();
        try {
            Object parsed = parseToolArguments(toolName, command.getFunction().getArguments());
            if (parsed instanceof Map<?, ?> parsedMap) {
                Map<String, Object> map = new LinkedHashMap<>(parsedMap.size());
                for (Map.Entry<?, ?> entry : parsedMap.entrySet()) {
                    map.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                return map;
            }
        } catch (Exception e) {
            AgentContext context = agent.getContext();
            log.warn("{} invalid tool arguments, fallback empty map. tool={}, args={}",
                    context == null ? "-" : context.getRequestId(), toolName,
                    command.getFunction().getArguments());
        }
        return Map.of();
    }

    Map<String, Long> ensureToolInvocationIds(List<ToolCall> commands) {
        return ensureToolInvocationIds(resolveAll(commands), commands);
    }

    private Map<String, Long> ensureToolInvocationIds(Map<String, ToolDispatch> dispatches, List<ToolCall> commands) {
        return ledger.ensureIds(dispatches, commands);
    }

    Map<String, Long> preRegisterToolInvocations(List<ToolCall> commands) {
        return ledger.preRegister(commands, resolveAll(commands));
    }

    void awaitToolBatch(List<CompletableFuture<Void>> futures,
                        List<CompletableFuture<?>> executionFutures,
                        List<ToolCall> commands) {
        batchRunner.await(futures, executionFutures, commands);
    }

    private ToolExecutionOutcome executeInternal(ToolDispatch dispatch, ToolCall command) {
        AgentContext context = agent.getContext();
        if (command == null || command.getFunction() == null
                || StringUtils.isBlank(command.getFunction().getName())) {
            return ToolExecutionOutcome.failure(
                    "Error: Invalid function call format",
                    "Error: Invalid function call format",
                    null,
                    "Invalid function call format"
            );
        }
        if (dispatch != null && dispatch.earlyOutcome != null) {
            return dispatch.earlyOutcome;
        }

        String toolName = dispatch == null ? command.getFunction().getName() : dispatch.toolName;
        if (context != null && context.isRunCancelled()) {
            return userStopOutcome("工具未执行：用户已停止本轮对话");
        }
        if (context != null && context.getRunBudget() != null) {
            RunBudget.ToolDecision decision = context.getRunBudget().tryAcquireTool();
            if (!decision.allowed()) {
                String code = decision.hardLimit()
                        ? "EVAL_BUDGET_EXCEEDED"
                        : "EVAL_BUDGET_RESERVE";
                return ToolExecutionOutcome.failure(
                        decision.message(),
                        decision.message(),
                        null,
                        code
                );
            }
        }
        try {
            Object args;
            try {
                args = dispatch != null && dispatch.argsReady
                        ? dispatch.args
                        : parseToolArguments(toolName, command.getFunction().getArguments());
            } catch (Exception parseError) {
                // 模型输出的 arguments 不是合法 JSON：这是入参问题，不是工具执行失败，
                // 必须给模型一个可自我修正的结构化结果，而不是笼统的 "Tool X Error."。
                log.warn("{} invalid tool arguments JSON: tool={} reason={}",
                        context == null ? "-" : context.getRequestId(), toolName, parseError.getMessage());
                return invalidArgumentsOutcome(context, toolName, "$",
                        "arguments is not a valid JSON object");
            }
            ToolInputRules inputRules = ToolContractRegistry.resolveInputRules(toolName, context);
            // 只有对象入参才做别名归一；字符串/数组形态必须原样透传，否则会改写工具收到的载荷。
            if (args instanceof Map<?, ?>) {
                args = ToolArgumentNormalizer.normalize(args, inputRules.aliases());
            }
            ToolExecutionOutcome invalidArgs = validateToolArguments(context, toolName, args, inputRules);
            if (invalidArgs != null) {
                return invalidArgs;
            }
            String planDeny = PlanModeToolPolicy.denyReason(context, toolName, args);
            if (planDeny != null) {
                return ToolExecutionOutcome.failure(planDeny, planDeny, null, "PLAN_MODE_DENY");
            }

            ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                    .sessionId(context.getSessionId())
                    .requestId(context.getRequestId())
                    .toolCallId(command.getId())
                    .toolItemId(command.getItemId())
                    .toolName(toolName)
                    .build();

            Object resultObject;
            context.bindCurrentToolArtifactSource(artifactSource);
            try {
                resultObject = agent.getAvailableTools().executeResolved(
                        toolName,
                        args,
                        context,
                        event -> events.emitProgress(command, dispatch, null, event));
            } finally {
                context.clearCurrentToolArtifactSource();
            }

            // 工具入参/结果可能含凭证、PII 或超大载荷：INFO 只留结构信息，完整内容截断后进 DEBUG。
            log.info("{} execute tool: {} argsType={} resultType={} resultLength={}",
                    context.getRequestId(), toolName, typeName(args), typeName(resultObject),
                    lengthOf(resultObject));
            if (log.isDebugEnabled()) {
                log.debug("{} execute tool detail: {} args={} result={}",
                        context.getRequestId(), toolName, abbreviate(args), abbreviate(resultObject));
            }

            if (resultObject == null) {
                return ToolExecutionOutcome.failure(
                        "Tool " + toolName + " Error.",
                        "Tool " + toolName + " Error.",
                        null,
                        "Tool returned null"
                );
            }

            ToolResultPayload payload = normalizeToolResultPayload(context, toolName, resultObject);
            String toolResult = StringUtils.defaultString(payload.getToolResult());
            ModelContent modelContent = payload.getModelContent() == null
                    ? ModelContent.text(toolResult)
                    : payload.getModelContent();
            if (Boolean.TRUE.equals(payload.getFailed())) {
                return attachSubAgentIdentity(ToolExecutionOutcome.failure(
                        toolResult,
                        modelContent,
                        payload.getStructuredOutput(),
                        StringUtils.defaultIfBlank(payload.getErrorMsg(), toolResult)
                ), payload);
            }
            return attachSubAgentIdentity(
                    ToolExecutionOutcome.success(toolResult, modelContent, payload.getStructuredOutput()),
                    payload);
        } catch (UserInputRequiredException yield) {
            throw yield;
        } catch (DesktopControlRequiredException yield) {
            throw yield;
        } catch (PlanApprovalRequiredException yield) {
            throw yield;
        } catch (Exception e) {
            if (context != null && context.isRunCancelled()) {
                Thread.interrupted();
                return userStopOutcome("工具执行已取消：用户停止本轮对话");
            }
            log.error("{} execute tool {} failed ", context == null ? "-" : context.getRequestId(), toolName, e);
            return ToolExecutionOutcome.failure(
                    "Tool " + toolName + " Error.",
                    "Tool " + toolName + " Error.",
                    null,
                    e.getMessage()
            );
        }
    }

    /**
     * 让出类工具必须独占一轮，否则模型会把用户答复和其他工具的结果混在一起。
     *
     * @return "ASK_USER" / "EXIT_PLAN_MODE" / "DESKTOP_CONTROL"；未违规返回 null
     */
    private String detectSoleYieldToolViolation(List<ToolCall> commands) {
        boolean hasAsk = false;
        boolean hasExit = false;
        boolean hasDesktop = false;
        int total = 0;
        for (ToolCall command : commands) {
            if (command == null || command.getFunction() == null) {
                continue;
            }
            total++;
            String name = command.getFunction().getName();
            if (AskUserQuestionTool.NAME.equals(name)) {
                hasAsk = true;
            }
            if (RequestDesktopControlTool.NAME.equals(name)) {
                hasDesktop = true;
            }
            if (TaskToolNames.EXIT_PLAN_MODE.equals(name)) {
                hasExit = true;
            }
        }
        if ((hasAsk || hasExit || hasDesktop) && total > 1) {
            if (hasExit) {
                return "EXIT_PLAN_MODE";
            }
            if (hasDesktop) {
                return "DESKTOP_CONTROL";
            }
            return "ASK_USER";
        }
        return null;
    }

    private Map<String, ToolExecutionOutcome> rejectMixedYieldBatch(List<ToolCall> commands, String violation) {
        String code;
        String msg;
        if ("EXIT_PLAN_MODE".equals(violation)) {
            code = "EXIT_PLAN_MODE_MUST_BE_SOLE";
            msg = "exit_plan_mode 必须是本轮唯一 tool call，不能与其他工具并行";
        } else if ("DESKTOP_CONTROL".equals(violation)) {
            code = "DESKTOP_CONTROL_MUST_BE_SOLE";
            msg = "request_desktop_control 必须是本轮唯一 tool call，不能与其他工具并行";
        } else {
            code = "ASK_USER_QUESTION_MUST_BE_SOLE";
            msg = "ask_user_question 必须是本轮唯一 tool call，不能与其他工具并行";
        }
        Map<String, Integer> dispatchIndexMapping = buildDispatchIndexMapping(commands);
        // 拒绝也要走正常的预登记 + running 事件：否则前端只收到 finished 而没有对应 running，
        // 账本里也查不到这些被拒绝的调用。
        Map<String, ToolDispatch> dispatches = resolveAll(commands);
        Map<String, Long> toolInvocationIds = ensureToolInvocationIds(dispatches, commands);
        AgentContext context = agent.getContext();
        if (context != null && context.getAgentRunState() != null) {
            context.getAgentRunState().bindToolInvocationIds(toolInvocationIds);
        }
        events.emitRunning(commands, dispatches, dispatchIndexMapping);
        Map<String, ToolExecutionOutcome> collected = new ConcurrentHashMap<>();
        for (ToolCall command : commands) {
            if (command == null || StringUtils.isBlank(command.getId())) {
                continue;
            }
            completeToolOutcome(collected, command, dispatches,
                    toolFailureOutcome(msg, code), dispatchIndexMapping, true);
        }
        return orderedOutcomes(commands, collected);
    }

    void completeToolOutcome(Map<String, ToolExecutionOutcome> result,
                             ToolCall toolCall,
                             Map<String, ToolDispatch> dispatches,
                             ToolExecutionOutcome outcome,
                             Map<String, Integer> dispatchIndexMapping,
                             boolean recordArtifacts) {
        if (toolCall == null || StringUtils.isBlank(toolCall.getId()) || outcome == null) {
            return;
        }
        // handler 回写与超时/取消兜底会并发收口同一 toolCallId：只有原子占位成功的线程
        // 才能 settle，否则会重复写账本终态、重复发 SSE finished。
        if (result.putIfAbsent(toolCall.getId(), outcome) != null) {
            return;
        }
        ToolDispatch dispatch = dispatches == null ? null : dispatches.get(toolCall.getId());
        settle(toolCall, dispatch, dispatchIndexMapping.get(toolCall.getId()), outcome, recordArtifacts);
    }

    /** 单次工具调用的收口顺序：计时 → 账本终态 → 产物 → SSE 终态 → 释放计时。 */
    private void settle(ToolCall command, ToolDispatch dispatch, Integer dispatchIndex, ToolExecutionOutcome outcome) {
        settle(command, dispatch, dispatchIndex, outcome, true);
    }

    private void settle(ToolCall command,
                        ToolDispatch dispatch,
                        Integer dispatchIndex,
                        ToolExecutionOutcome outcome,
                        boolean recordArtifacts) {
        timings.attachFinished(command, outcome);
        ledger.finish(command, dispatch, outcome);
        if (recordArtifacts) {
            ledger.recordArtifacts(command);
        }
        events.emitFinished(command, dispatch, dispatchIndex, outcome);
        timings.clear(command);
    }

    private static Map<String, ToolExecutionOutcome> orderedOutcomes(List<ToolCall> commands,
                                                                     Map<String, ToolExecutionOutcome> result) {
        Map<String, ToolExecutionOutcome> ordered = new LinkedHashMap<>(commands.size());
        for (ToolCall command : commands) {
            if (command != null && StringUtils.isNotBlank(command.getId())) {
                ordered.put(command.getId(), result.get(command.getId()));
            }
        }
        return ordered;
    }

    private static ToolExecutionOutcome toolFailureOutcome(String message, String errorMsg) {
        return ToolExecutionOutcome.failure(message, message, null, errorMsg);
    }

    private static ToolExecutionOutcome userStopOutcome(String message) {
        return toolFailureOutcome(message, "USER_STOP");
    }

    static boolean isUserStop(ToolExecutionOutcome outcome) {
        return outcome != null && "USER_STOP".equals(outcome.getErrorMsg());
    }

    static int ledgerStatus(ToolExecutionOutcome outcome) {
        if (outcome != null && outcome.isSuccess()) {
            return ExecutionLedgerConstants.STATUS_SUCCESS;
        }
        if (isUserStop(outcome)) {
            return ExecutionLedgerConstants.STATUS_STOPPED;
        }
        return ExecutionLedgerConstants.STATUS_FAILED;
    }

    private static boolean rejectedBecauseBusy(CompletableFuture<?> future) {
        if (future == null || !future.isCompletedExceptionally()) {
            return false;
        }
        try {
            future.getNow(null);
            return false;
        } catch (CompletionException e) {
            return e.getCause() instanceof AgentExecutorBusyException;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Map<String, ToolExecutionOutcome> finishCancelledBeforeStart(List<ToolCall> commands) {
        timings.start(commands);
        Map<String, ToolDispatch> dispatches = resolveAll(commands);
        Map<String, Long> toolInvocationIds = ensureToolInvocationIds(dispatches, commands);
        AgentContext context = agent.getContext();
        if (context != null && context.getAgentRunState() != null) {
            context.getAgentRunState().bindToolInvocationIds(toolInvocationIds);
        }
        Map<String, Integer> dispatchIndexMapping = buildDispatchIndexMapping(commands);
        // 与被取消工具对应的 running 事件必须补齐，前端才能把后续 cancelled 终态挂到同一张卡片上。
        events.emitRunning(commands, dispatches, dispatchIndexMapping);
        Map<String, ToolExecutionOutcome> result = new LinkedHashMap<>();
        ToolExecutionOutcome cancelled = userStopOutcome("工具未执行：用户已停止本轮对话");
        for (ToolCall command : commands) {
            completeToolOutcome(result, command, dispatches, cancelled, dispatchIndexMapping, false);
        }
        return orderedOutcomes(commands, result);
    }

    private Map<String, Integer> buildDispatchIndexMapping(List<ToolCall> commands) {
        Map<String, Integer> dispatchIndexMapping = new LinkedHashMap<>();
        if (commands == null || commands.isEmpty()) {
            return dispatchIndexMapping;
        }
        int dispatchIndex = 1;
        for (ToolCall command : commands) {
            if (command == null || StringUtils.isBlank(command.getId())) {
                continue;
            }
            dispatchIndexMapping.put(command.getId(), dispatchIndex++);
        }
        return dispatchIndexMapping;
    }

    private Object parseToolArguments(String toolName, String arguments) throws Exception {
        String rawPayload = StringUtils.defaultString(arguments);
        // 先解析原始参数：normalize 会把非法 JSON 静默变成 "{}"，先归一等于让抢救路径永远走不到。
        try {
            return ToolCallJson.MAPPER.readValue(rawPayload, Object.class);
        } catch (Exception parseError) {
            Map<String, Object> salvaged = trySalvageToolArguments(toolName, rawPayload, parseError);
            if (salvaged != null) {
                return salvaged;
            }
            String normalizedPayload = ToolCallJson.normalize(arguments);
            try {
                return ToolCallJson.MAPPER.readValue(normalizedPayload, Object.class);
            } catch (Exception ignored) {
                throw parseError;
            }
        }
    }

    private Map<String, Object> trySalvageToolArguments(String toolName,
                                                        String normalizedPayload,
                                                        Exception parseError) {
        AgentContext context = agent.getContext();
        if (CanvasPublishArgSalvage.isCanvasPublish(toolName)) {
            Map<String, Object> salvaged = CanvasPublishArgSalvage.parseOrSalvage(normalizedPayload);
            if (salvaged != null && !salvaged.isEmpty()) {
                log.warn("{} canvas_publish args salvaged after parse failure: {}",
                        context == null ? "-" : context.getRequestId(),
                        parseError.getMessage());
                return salvaged;
            }
        }
        return null;
    }

    static ToolResultPayload normalizeToolResultPayload(AgentContext context, String toolName, Object rawResult) {
        if (rawResult instanceof ToolResultPayload payload) {
            boolean failed = Boolean.TRUE.equals(payload.getFailed());
            String failure = failed ? null : toolFailureSignal(toolName, payload.getLlmData(), payload.getToolResult());
            if (failure != null) {
                failed = true;
            }
            String toolResult = StringUtils.defaultString(payload.getToolResult());
            ModelContent modelContent = payload.getModelContent();
            if (modelContent == null) {
                // 失败也先尝试状态感知投影；只有未登记 failure projector 的工具才回退完整 JSON。
                ModelContent compact = ToolObservationFormatter.formatContent(toolName, payload.getLlmData(), failed);
                if (compact != null) {
                    modelContent = compact;
                } else if (payload.getLlmData() != null || failed) {
                    // 未登记投影器的工具（MCP / Python / legacy）同样要过预算：
                    // 否则它们只能靠全局 maxObserve 兜底，单次几十 KB 的结果照样反复重放进上下文。
                    // 模型通道额外剥掉 okData/softFailData 注入的 tool + ok 信封；账本仍保留。
                    modelContent = ModelContent.text(ToolObservationSerializer.serializeModelPayload(payload));
                } else {
                    // 只有 toolResult、没有 llmData 的 payload 同样可能很大，不能绕过预算。
                    modelContent = ModelContent.text(toolResult);
                }
            }
            // 预填的紧凑文本也必须走同一个预算；这里集中执行一次，避免工具和 pipeline 双重落盘。
            modelContent = ToolObservationBudget.apply(context, toolName, modelContent);
            if (failed) {
                // 失败结果只保留可读占位与资源链接，禁止把图片/视频二进制回传给模型。
                modelContent = modelContent.withoutBinary();
            }
            if (StringUtils.isBlank(toolResult)) {
                // 完整结果落 tool_result 列：优先结构化 JSON，绝不落到紧凑投影文本。
                toolResult = payload.getLlmData() != null || failed
                        ? ToolObservationSerializer.serializePayload(payload)
                        : modelContent.text();
            }
            return applyOutputSchemaValidation(context, toolName, ToolResultPayload.builder()
                    .toolResult(toolResult)
                    .modelContent(modelContent)
                    .llmData(payload.getLlmData())
                    .structuredOutput(payload.getStructuredOutput())
                    .childSessionId(payload.getChildSessionId())
                    .childRequestId(payload.getChildRequestId())
                    .failed(failed)
                    .enveloped(payload.getEnveloped())
                    .errorMsg(StringUtils.defaultIfBlank(payload.getErrorMsg(), failure))
                    .build());
        }
        if (rawResult instanceof String textResult) {
            String failure = toolFailureSignal(toolName, textResult, textResult);
            ModelContent modelContent = ToolObservationBudget.apply(
                    context, toolName, ModelContent.text(ToolObservationSerializer.serializeSuccess(textResult)));
            return applyOutputSchemaValidation(context, toolName, ToolResultPayload.builder()
                    .toolResult(textResult)
                    .modelContent(modelContent)
                    .llmData(textResult)
                    .failed(failure != null)
                    .errorMsg(failure)
                    .build());
        }
        String serialized = ToolObservationSerializer.serializeSuccess(rawResult);
        String failure = toolFailureSignal(toolName, rawResult, serialized);
        ModelContent modelContent = ToolObservationBudget.apply(
                context, toolName, ModelContent.text(serialized));
        return applyOutputSchemaValidation(context, toolName, ToolResultPayload.builder()
                .toolResult(serialized)
                .modelContent(modelContent)
                .llmData(rawResult)
                .failed(failure != null)
                .errorMsg(failure)
                .build());
    }

    /**
     * 按契约 outputSchema 校验成功结果；失败只记告警并打标记，不改写载荷与模型可见文本。
     */
    static ToolResultPayload applyOutputSchemaValidation(AgentContext context,
                                                         String toolName,
                                                         ToolResultPayload payload) {
        if (payload == null || Boolean.TRUE.equals(payload.getFailed())) {
            return payload;
        }
        Map<String, Object> schema = ToolContractRegistry.resolveOutputSchema(toolName, context);
        if (schema == null || schema.isEmpty()) {
            return payload;
        }
        Object data = payload.getLlmData() != null ? payload.getLlmData() : payload.getToolResult();
        ToolOutputSchemaValidator.Result result = ToolOutputSchemaValidator.validate(schema, data);
        if (!result.valid()) {
            log.warn("{} tool output schema mismatch: tool={} error={}",
                    context == null ? "-" : context.getRequestId(), toolName, result.error());
        }
        return payload.toBuilder().outputSchemaValidated(result.valid()).build();
    }

    /**
     * 执行前的入参校验：先按契约 inputSchema 做结构校验，再跑工具声明的语义校验。
     *
     * <p>只拦“结构不成立”的调用（缺必填、类型不对、枚举越界），
     * 取值边界（超长、超范围）仍由工具自己 clamp 或截断，避免把原本能跑的调用提前拒掉。
     * 校验器自身抛异常视为契约实现缺陷：记告警后放行，不能因为校验器坏了让工具不可用。</p>
     *
     * @return null 表示通过；非 null 为可直接返回的结构化失败结果
     */
    static ToolExecutionOutcome validateToolArguments(AgentContext context,
                                                      String toolName,
                                                      Object args,
                                                      ToolInputRules rules) {
        if (rules == null) {
            return null;
        }
        if (rules.hasSchema()) {
            if (!(args instanceof Map<?, ?>)) {
                return invalidArgumentsOutcome(context, toolName, "$", "arguments must be a JSON object");
            }
            ToolInputSchemaValidator.Result result =
                    ToolInputSchemaValidator.validateStructure(rules.schema(), args);
            if (!result.valid()) {
                return invalidArgumentsOutcome(context, toolName, result.field(), result.error());
            }
        }
        if (rules.inputValidator() == null) {
            return null;
        }
        try {
            ToolInputSchemaValidator.Result result =
                    rules.inputValidator().validate(ToolArgs.map(args));
            if (result != null && !result.valid()) {
                return invalidArgumentsOutcome(context, toolName, result.field(), result.error());
            }
        } catch (Exception e) {
            log.warn("{} tool input validator failed, skip validation: tool={} reason={}",
                    context == null ? "-" : context.getRequestId(), toolName, e.getMessage());
        }
        return null;
    }

    /** 非法入参的统一失败形态：错误码固定为 invalid_arguments，并带出字段与修正建议。 */
    private static ToolExecutionOutcome invalidArgumentsOutcome(AgentContext context,
                                                               String toolName,
                                                               String field,
                                                               String detailMessage) {
        String message = "Invalid arguments for " + toolName + ": " + detailMessage;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "tool_error");
        detail.put("tool", toolName);
        detail.put("errorCode", "invalid_arguments");
        detail.put("message", message);
        if (StringUtils.isNotBlank(field)) {
            detail.put("field", field);
        }
        detail.put("suggestion",
                "Fix the arguments to match the tool schema and call " + toolName + " again.");
        ToolResultPayload payload = normalizeToolResultPayload(
                context, toolName, ToolResultPayload.failureFrom(message, detail));
        ModelContent modelContent = payload.getModelContent() == null
                ? ModelContent.text(message)
                : payload.getModelContent();
        return ToolExecutionOutcome.failure(
                StringUtils.defaultString(payload.getToolResult()),
                modelContent,
                null,
                "invalid_arguments");
    }

    /** 正文已经承认失败时，status=SUCCESS 不能继续把工具洗白。 */
    static String toolFailureSignal(Object data, String rawText) {
        return toolFailureSignal(null, data, rawText);
    }

    static String toolFailureSignal(String toolName, Object data, String rawText) {
        if (isShellTool(toolName)) {
            return shellFailureSignal(data);
        }
        if ("code_execution".equalsIgnoreCase(toolName)) {
            return codeExecutionFailureSignal(data);
        }
        if (isWebSearchTool(toolName) || isWebFetchTool(toolName)) {
            return topLevelFailureSignal(data, rawText);
        }
        return toolFailureSignal(data, rawText, true);
    }

    private static boolean isShellTool(String toolName) {
        return "exec_command".equalsIgnoreCase(toolName)
                || "write_stdin".equalsIgnoreCase(toolName);
    }

    /**
     * Shell 工具名感知判定：非零退出码是命令的业务结果，不是工具失败。
     *
     * <p>{@code ok} 的语义是执行通道成功（见 ShellToolSupport），但历史
     * 账本行和旧生产者仍可能带 {@code ok=false + exit_code=1}，管线不能
     * 再把这类行升级成账本失败。命令输出同样是数据：输出里出现
     * {@code connection failed} / HTTP 403 文案不代表本次调用失败，
     * 因此只看顶层通道字段，不递归扫描 output。
     *
     * <p>通道失败仍判失败：超时、同步失败、lost/terminated、退出码未知，
     * 以及没有退出码证据的顶层 {@code ok=false}。
     */
    private static String shellFailureSignal(Object data) {
        if (!(data instanceof Map<?, ?> map)) {
            return null;
        }
        String status = map.get("status") == null
                ? "" : String.valueOf(map.get("status")).toLowerCase(Locale.ROOT);
        String commandStatus = map.get("command_status") == null
                ? "" : String.valueOf(map.get("command_status")).toLowerCase(Locale.ROOT);
        if (Boolean.TRUE.equals(map.get("timed_out"))) {
            return "shell command timed out";
        }
        Object syncWarning = map.get("sync_warning");
        if (syncWarning != null && StringUtils.isNotBlank(String.valueOf(syncWarning))) {
            return "shell workspace sync failed: " + summarizeFailureDetail(syncWarning);
        }
        boolean businessResult = switch (status) {
            case "starting", "running", "running_command", "queued",
                    "syncing", "exiting" -> true;
            case "idle" -> !"done".equals(commandStatus)
                    || map.get("command_exit_code") != null;
            case "exited" -> map.get("exit_code") != null;
            default -> false;
        };
        if (businessResult) {
            return null;
        }
        if ("lost".equals(status) || "terminated".equals(status)) {
            return "shell session " + status;
        }
        if ("exited".equals(status)
                || ("idle".equals(status) && "done".equals(commandStatus))) {
            return "shell command exit code missing";
        }
        if (Boolean.FALSE.equals(map.get("ok"))) {
            return failureSummary(map, "tool result ok=false");
        }
        return null;
    }


    /**
     * code_execution 工具名感知判定：与 shell 同口径，非零退出码是用户代码的
     * 业务结果（断言失败、运行时异常、语法错误），不是工具失败。
     *
     * <p>只看顶层通道字段，不递归扫描 stdout/stderr——traceback 里出现
     * {@code connection failed} / HTTP 403 文案是代码输出数据。历史行
     * {@code ok=false} 但带已知退出码、且 error_type 为 runtime/syntax 或缺失时，
     * 不升级账本失败。通道失败仍判失败：超时、权限拒绝、技能不存在、
     * 工作区同步冲突、边车内部错误/崩溃，以及没有退出码证据的 ok=false。
     */
    private static String codeExecutionFailureSignal(Object data) {
        if (!(data instanceof Map<?, ?> map)) {
            return null;
        }
        String status = map.get("status") == null
                ? "" : String.valueOf(map.get("status")).toLowerCase(Locale.ROOT);
        String errorType = map.get("error_type") == null
                ? "" : String.valueOf(map.get("error_type")).toLowerCase(Locale.ROOT);
        boolean hasExitCode = map.get("exit_code") != null || map.get("returncode") != null;
        if ("timeout".equals(status) || "timeout".equals(errorType)
                || Boolean.TRUE.equals(map.get("timed_out"))) {
            return "code_execution timed out";
        }
        switch (errorType) {
            case "permission", "skill_not_found", "workspace_sync", "internal", "crash" -> {
                return failureSummary(map, "code_execution channel failure: " + errorType);
            }
            case "runtime", "syntax" -> {
                return null;
            }
            default -> {
                // 无 error_type：继续按 status / 退出码证据判定。
            }
        }
        if ("error".equals(status) && hasExitCode) {
            return null;
        }
        // 无业务证据时，顶层 error/message 的明确失败信号（HTTP 403、连接失败）
        // 仍是通道失败；stdout/stderr 正文不扫描。
        for (String key : List.of("error", "errorMsg", "message")) {
            Object value = map.get(key);
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                String signal = toolFailureSignal(String.valueOf(value), null, false);
                if (signal != null) {
                    return signal;
                }
            }
        }
        if ("ok".equals(status)) {
            return null;
        }
        if ("crash".equals(status)) {
            return failureSummary(map, "code_execution sandbox crashed");
        }
        if (Boolean.FALSE.equals(map.get("ok"))) {
            return failureSummary(map, "tool result ok=false");
        }
        if ("error".equals(status)) {
            return failureSummary(map, "code_execution failed");
        }
        return null;
    }

    /**
     * WebSearch 的 hits 和 WebFetch 的正文/metadata 都是工具数据，不是本次调用状态。
     * 只检查顶层 ok/status 和明确错误字段，避免命中搜索结果里的 HTTP 403、
     * 或 WebFetch 直连失败后由 Reader 回退成功时留下的 metadata.originalError，
     * 被误判为工具失败。
     */
    private static String topLevelFailureSignal(Object data, String rawText) {
        if (!(data instanceof Map<?, ?> map)) {
            String text = data == null ? rawText : String.valueOf(data);
            return StringUtils.startsWith(text, "MCP_COOLDOWN:") ? text : null;
        }
        if (Boolean.FALSE.equals(map.get("ok"))) {
            return failureSummary(map, "tool result ok=false");
        }
        if (is403Status(map.get("status"))) {
            return "tool result reports HTTP 403";
        }
        for (String key : List.of("error", "errorMsg", "error_message")) {
            Object value = map.get(key);
            if (StringUtils.isBlank(value == null ? null : String.valueOf(value))) {
                continue;
            }
            String signal = toolFailureSignal(value, null, false);
            return signal != null ? signal : "tool result reports: " + summarizeFailureDetail(value);
        }
        return null;
    }

    private static boolean isWebSearchTool(String toolName) {
        return StringUtils.equalsAnyIgnoreCase(toolName, WebSearchTool.TOOL_NAME, "web_search");
    }

    private static boolean isWebFetchTool(String toolName) {
        return StringUtils.equalsAnyIgnoreCase(toolName, WebFetchTool.TOOL_NAME, "web_fetch");
    }

    private static String toolFailureSignal(Object data, String rawText, boolean topLevel) {
        if (data instanceof Map<?, ?> map) {
            if (Boolean.FALSE.equals(map.get("ok"))) {
                return failureSummary(map, "tool result ok=false");
            }
            // 只有最外层的 status 才代表本次调用；抓网页/搜索返回体里的 status:403
            // 是被抓到的数据，不能当成工具失败。
            if (topLevel && is403Status(map.get("status"))) {
                return "tool result reports HTTP 403";
            }
            for (Object value : map.values()) {
                String nested = toolFailureSignal(value, null, false);
                if (nested != null) {
                    return nested;
                }
            }
            return null;
        }
        if (data instanceof Iterable<?> values) {
            for (Object value : values) {
                String nested = toolFailureSignal(value, null, false);
                if (nested != null) {
                    return nested;
                }
            }
            return null;
        }
        String text = data == null ? rawText : String.valueOf(data);
        if (StringUtils.isBlank(text)) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("\"ok\":false") || lower.contains("'ok':false")) {
            return "tool result ok=false: " + summarizeFailureDetail(text);
        }
        if (text.startsWith("MCP_COOLDOWN:")) {
            return text;
        }
        if (looksLikeHttp403(text, lower)) {
            return "tool result reports HTTP 403";
        }
        if (lower.contains("connection failed") || text.contains("连接失败")) {
            return "tool result reports connection failure";
        }
        if ((lower.contains("pytest") || text.contains("pytest"))
                && (lower.contains("not executed") || text.contains("未执行"))) {
            return "tool result reports pytest was not executed";
        }
        return null;
    }

    private static String failureSummary(Map<?, ?> map, String fallback) {
        for (String key : List.of("error", "errorMsg", "message", "stderr")) {
            Object value = map.get(key);
            if (StringUtils.isNotBlank(value == null ? null : String.valueOf(value))) {
                String summary = summarizeFailureDetail(value);
                String detail = fallback + ": " + summary;
                return looksLikeTmpFileNotFound(summary) ? detail + TMP_FILE_PERSISTENCE_HINT : detail;
            }
        }
        return fallback;
    }

    private static String summarizeFailureDetail(Object value) {
        String text = StringUtils.trimToEmpty(value == null ? null : String.valueOf(value))
                .replaceAll("\\s+", " ");
        if (text.length() <= FAILURE_DETAIL_LIMIT) {
            return text;
        }
        return "..." + text.substring(text.length() - FAILURE_DETAIL_LIMIT);
    }

    private static boolean looksLikeTmpFileNotFound(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("/tmp/")
                && (lower.contains("filenotfounderror") || lower.contains("no such file or directory"));
    }

    private static final int FAILURE_DETAIL_LIMIT = 500;
    private static final String TMP_FILE_PERSISTENCE_HINT =
            "（提示：/tmp 不是持久目录，沙箱暂停或重建后会丢失；需要跨调用保留的文件请写入 /home/user/workspace。）";
    private static final Pattern HTTP_403 = Pattern.compile("(?i)\\bhttp(?:/[\\d.]+)?[\\s:]*403\\b");
    private static final Pattern STATUS_403 = Pattern.compile("(?i)\\bstatus[\"']?\\s*[:=]\\s*[\"']?403\\b");
    private static final Pattern FORBIDDEN_403 = Pattern.compile("(?i)\\b403\\s+forbidden\\b");

    /** 正文里的裸数字 403 不等于 HTTP 403；只有带协议/状态字段/原因短语才算失败。 */
    private static boolean looksLikeHttp403(String text, String lower) {
        return HTTP_403.matcher(text).find()
                || STATUS_403.matcher(text).find()
                || FORBIDDEN_403.matcher(text).find()
                || (text.contains("403") && lower.contains("access denied"));
    }

    private static boolean is403Status(Object value) {
        if (value instanceof Number number) {
            return number.intValue() == 403;
        }
        return "403".equals(StringUtils.trim(value == null ? null : String.valueOf(value)));
    }

    private ToolExecutionOutcome finalizeOutcome(ToolCall command, ToolExecutionOutcome outcome) {
        if (outcome == null) {
            return null;
        }
        String toolCallId = command == null ? null : command.getId();
        ModelContent modelContent = outcome.getModelContent();
        String text = modelContent == null ? "" : modelContent.text();
        String finalText = agent.buildFinalLlmObservation(text, toolCallId);
        if (modelContent != null && modelContent.hasMedia()
                && StringUtils.isBlank(text) && StringUtils.isBlank(finalText)) {
            // 图片等媒体结果只保留媒体块，不额外拼一个空文本块。
            return outcome;
        }
        return outcome.setModelContent(modelContent == null || !modelContent.hasMedia()
                ? ModelContent.text(finalText)
                : modelContent.withText(finalText));
    }

    private Map<String, ToolDispatch> resolveAll(List<ToolCall> commands) {
        Map<String, ToolDispatch> resolved = new LinkedHashMap<>();
        if (commands == null) {
            return resolved;
        }
        for (ToolCall command : commands) {
            if (command == null || StringUtils.isBlank(command.getId())) {
                continue;
            }
            resolved.put(command.getId(), resolveDispatch(command));
        }
        return resolved;
    }

    private ToolDispatch resolveDispatch(ToolCall command) {
        if (command == null || command.getFunction() == null
                || StringUtils.isBlank(command.getFunction().getName())) {
            return new ToolDispatch(null, null, false, "{}", null);
        }
        String originalName = command.getFunction().getName();
        String originalArgs = command.getFunction().getArguments();
        if (!McpToolNames.TOOL_CALL.equals(originalName)) {
            DeferredToolCatalog catalog = agent.getAvailableTools() == null
                    ? null
                    : agent.getAvailableTools().getDeferredToolCatalog();
            if (catalog != null && catalog.contains(originalName)) {
                String message = "Tool " + originalName
                        + " is deferred. Invoke it via ToolCall.";
                return new ToolDispatch(originalName, null, true, ToolCallJson.normalize(originalArgs),
                        ToolExecutionOutcome.failure(message, message, null, "DEFERRED_TOOL_DIRECT_CALL"));
            }
            // 展示元数据在派发解析时固化：running / 终态 / 账本共用同一份入参，
            // 终态到达时工具可能已从注册表移除，届时再查就只剩归一化片段。
            return new ToolDispatch(originalName, null, false,
                    ledger.enrichInput(originalName, ToolCallJson.normalize(originalArgs)), null);
        }
        Object parsed;
        try {
            parsed = parseToolArguments(originalName, originalArgs);
        } catch (Exception e) {
            return new ToolDispatch(originalName, Map.of(), true, ToolCallJson.normalize(originalArgs),
                    ToolExecutionOutcome.failure(
                            "Error: Invalid function call format",
                            "Error: Invalid function call format",
                            null,
                            "Invalid function call format"));
        }
        DeferredToolCall.Result result = DeferredToolCall.resolve(agent.getAvailableTools(), parsed);
        if (!result.ok()) {
            ToolResultPayload payload = normalizeToolResultPayload(
                    agent.getContext(), originalName, result.errorPayload());
            String toolResult = StringUtils.defaultString(payload.getToolResult());
            ModelContent modelContent = payload.getModelContent() == null
                    ? ModelContent.text(toolResult)
                    : payload.getModelContent();
            ToolExecutionOutcome early = Boolean.TRUE.equals(payload.getFailed())
                    ? attachSubAgentIdentity(ToolExecutionOutcome.failure(
                            toolResult, modelContent, payload.getStructuredOutput(),
                            StringUtils.defaultIfBlank(payload.getErrorMsg(), toolResult)), payload)
                    : attachSubAgentIdentity(ToolExecutionOutcome.success(
                            toolResult, modelContent, payload.getStructuredOutput()), payload);
            return new ToolDispatch(originalName, parsed, true, ToolCallJson.normalize(originalArgs), early);
        }
        return new ToolDispatch(result.name(), result.arguments(), true,
                ledger.enrichInput(result.name(), ToolCallJson.write(result.arguments())), null);
    }

    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static int lengthOf(Object value) {
        return value instanceof CharSequence text ? text.length() : -1;
    }

    /**
     * Agent/SendMessage 的 observation 是结构化 JSON，身份就在顶层字段里。
     * 这里把身份提升到 outcome，终态 tool_call / tool_result 不必再解析文本。
     */
    static ToolExecutionOutcome attachSubAgentIdentity(ToolExecutionOutcome outcome,
                                                       ToolResultPayload payload) {
        if (outcome == null || payload == null) {
            return outcome;
        }
        Object childSessionId = payload.getChildSessionId();
        Object childRequestId = payload.getChildRequestId();
        if ((childSessionId == null || childRequestId == null)
                && payload.getLlmData() instanceof Map<?, ?> data) {
            if (childSessionId == null) {
                childSessionId = data.get("childSessionId");
            }
            if (childRequestId == null) {
                childRequestId = data.get("childRequestId");
            }
        }
        if (childSessionId != null) {
            outcome.setChildSessionId(String.valueOf(childSessionId));
        }
        if (childRequestId != null) {
            outcome.setChildRequestId(String.valueOf(childRequestId));
        }
        return outcome;
    }

    static String abbreviate(Object value) {
        if (value == null) {
            return "null";
        }
        String text = value instanceof CharSequence sequence ? sequence.toString() : String.valueOf(value);
        text = SENSITIVE_LOG_FIELD.matcher(text).replaceAll("$1***");
        return text.length() <= LOG_PAYLOAD_LIMIT
                ? text
                : text.substring(0, LOG_PAYLOAD_LIMIT) + "...(truncated, total=" + text.length() + ")";
    }
}
