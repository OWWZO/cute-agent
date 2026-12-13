package org.wwz.ai.domain.agent.runtime.agent;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolChoice;
import org.wwz.ai.domain.agent.runtime.enums.AgentState;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.llm.LlmCancelledException;
import org.wwz.ai.domain.agent.runtime.llm.LlmUserFacingError;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureInspector;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmProviderBusinessException;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmProviderStreamException;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmSanitizedProviderException;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工具调用代理 - 处理工具/函数调用的基础代理类
 */
@Data
@Slf4j
@EqualsAndHashCode(callSuper = true)
public class ReactImplAgent extends ReActAgent {

    // ===================== 核心状态字段 =====================
    /**
     * 大模型决策出的工具调用指令列表
     * 来源：think阶段调用LLM的askTool方法返回，包含待执行的工具名称、参数、调用ID等信息
     * 用途：act阶段根据该列表执行具体工具，是"思考"到"执行"的核心桥梁
     */
    private List<ToolCall> toolCalls;

    /**
     * 被截断丢弃的工具调用 id；act 阶段命中它时只写失败观测，不真正执行。
     */
    private String truncatedToolCallId;

    /**
     * 本轮 LLM 的 finishReason，用于识别「没有工具调用、但正文被截断」的假完成。
     */
    private String lastFinishReason;

    /**
     * 连续因输出截断失败的次数；用于止损，避免模型反复撞墙空转到 maxSteps。
     */
    private int consecutiveTruncations;

    private static final int MAX_CONSECUTIVE_TRUNCATIONS = 3;
    private static final int MAX_TEXT_TRUNCATION_RECOVERIES = 4;
    private static final int MAX_EMPTY_COMPLETION_ATTEMPTS = 3;

    private static final String TRUNCATED_ANSWER_NOTICE =
            "模型输出达到上限被截断，本次回答不完整。可以让我继续，或把任务拆小后重试。";
    private static final String EMPTY_COMPLETION_NOTICE =
            "模型连续返回空响应，未能生成最终答案。请重试；如持续发生，请检查模型服务。";

    /**
     * 工具结果最大截断长度
     * 用途：避免工具返回超长结果（如大文本、大数据集）导致Token超限或处理异常，仅保留前N个字符
     * 取值：由外部配置设置；{@code <= 0} 表示不截断（内部用 0 作哨兵，字段不会为 null）
     */
    private Integer maxObserve;

    /**
     * 构造方法：初始化ReAct智能体核心配置
     * 核心逻辑：加载配置→构建提示词→初始化核心组件→设置初始状态
     *
     * @param context 智能体上下文（携带请求ID、用户查询、工具集合、文件信息等全量上下文）
     */
    public ReactImplAgent(AgentContext context) {
        CuteConfig cuteConfig = AgentBootstrap.configure(this, context, new AgentBootstrap.Profile(
                "react",
                "an agent that can execute tool calls.",
                config -> Map.of(),
                AgentPrompt.REACT_SYSTEM_PROMPT,
                CuteConfig::getReactModelName,
                CuteConfig::getReactMaxSteps,
                true
        ));
        // maxObserve 之前从未被赋值，yml 里的 max_observe 是死配置，实际只有 96k 序列化兜底生效。
        // 0 表示不截断（truncateForLlm 对 cap<=0 直接返回原文），与字段原本的 null 语义一致。
        String rawMaxObserve = cuteConfig.getMaxObserve();
        this.maxObserve = NumberUtils.toInt(rawMaxObserve, 0);
        if (StringUtils.isNotBlank(rawMaxObserve) && this.maxObserve <= 0) {
            log.warn("invalid max_observe={}, observation truncation is disabled", rawMaxObserve);
        }
    }

    /**
     * 重写思考方法（ReAct核心：Reason阶段）
     * 核心逻辑：
     * 1. 使用固定 system prompt 和当前 Memory 构造模型请求；
     * 2. 补充用户消息，保证对话历史的合法性；
     * 3. 调用大模型生成工具调用指令；
     * 4. 处理大模型响应，更新智能体记忆和工具调用列表；
     * 5. 异常处理：捕获异常并记录，标记智能体为完成状态。
     *
     * @return boolean 思考是否成功：true=成功生成工具调用指令，false=异常失败
     */
    @Override
    public boolean think() {
        // system 固定；nextStep 不注入（prompt cache）。
        ensureQueryMessage();
        try {
            // 正文 delta 走 agent_stream（前端把它增量拼进结论区 → openui 块能流式渐进渲染）。
            // 子 agent / LTM fork 场景由创建方预先设成 tool_thought，这里只在未设置时兜底，
            // 不无条件覆盖 —— 否则子 agent 的终答会流进用户结论区。
            if (StringUtils.isBlank(context.getStreamMessageType())) {
                context.setStreamMessageType("agent_stream");
            }

            Integer configuredTimeout = context.getRuntimeDependencies()
                    .requireCuteConfig()
                    .getLlmTimeoutSeconds();
            int llmTimeoutSeconds = configuredTimeout == null || configuredTimeout <= 0
                    ? 1200
                    : configuredTimeout;

            LLM.ToolCallResponse response = null;
            for (int attempt = 1; attempt <= MAX_EMPTY_COMPLETION_ATTEMPTS; attempt++) {
                response = awaitFuture(
                        getLlm().askTool(
                                context,
                                getMemory().getMessages(),
                                Message.systemMessage(getSystemPrompt(), null),
                                availableTools,
                                ToolChoice.AUTO,
                                null,
                                context.getIsStream(),
                                true,
                                llmTimeoutSeconds,
                                StringUtils.defaultIfBlank(
                                        askToolCallKind,
                                        org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants
                                                .CALL_KIND_ASK_TOOL)
                        )
                );

                if (response == null) {
                    throw new IllegalStateException("LLM askTool returned null response");
                }
                response = recoverTruncatedText(response, llmTimeoutSeconds);
                applyOutputTruncation(response);
                if (!isEmptyCompletion(response)) {
                    break;
                }
                log.warn("{} react returned an empty completion attempt={}/{} "
                                + "finishReason={} llmInvocationId={}",
                        context.getRequestId(), attempt, MAX_EMPTY_COMPLETION_ATTEMPTS,
                        response.getFinishReason(), response.getLlmInvocationId());
                if (context.isRunCancelled()) {
                    setToolCalls(List.of());
                    return false;
                }
            }
            if (isEmptyCompletion(response)) {
                failForEmptyCompletion();
                return false;
            }

            if (!Boolean.TRUE.equals(context.getIsStream())) {
                if (response.getReasoningContent() != null && !response.getReasoningContent().isEmpty()) {
                    sendLlmEvent(org.wwz.ai.domain.agent.runtime.llm.ReasoningContentExtractor.EVENT_TYPE,
                            response.getReasoningContent(), response.getTiming(), response.getLlmInvocationId());
                }
                if (response.getContent() != null
                        && !response.getContent().isEmpty()
                        && response.getToolCalls() != null
                        && !response.getToolCalls().isEmpty()) {
                    sendLlmEvent("tool_thought", response.getContent(), response.getTiming(),
                            response.getLlmInvocationId());
                }
            }

            appendAssistantMessage(response);

        } catch (Exception e) {
            if (LlmCancelledException.isCancellation(e) || (context != null && context.isRunCancelled())) {
                log.info("{} react think cancelled", context == null ? "-" : context.getRequestId());
                setToolCalls(List.of());
                String partial = LlmCancelledException.partialContentOf(e);
                if (partial != null && !partial.isBlank() && getMemory() != null) {
                    getMemory().addMessage(Message.assistantMessage(partial, null));
                }
                return false;
            }
            log.error("{} react think error", context.getRequestId(), e);
            String userMsg = LlmUserFacingError.toUserMessage(e);
            setThinkFailureReason(userMsg);
            setThinkFailureDetail(resolveFailureDetail(e));
            getMemory().addMessage(Message.assistantMessage(userMsg, null));
            // ERROR（非 FINISHED）：上层返回 Terminated: LLM think failed，禁止假成功
            setState(AgentState.ERROR);
            return false;
        }

        return true; // 思考成功
    }

    private LLM.ToolCallResponse recoverTruncatedText(LLM.ToolCallResponse response, int timeoutSeconds) {
        if (!isTextOnlyLengthResponse(response)) {
            return response;
        }
        // 原始截断终答已经作为 agent_stream 终帧发过；恢复调用若继续用
        // agent_stream，会把第二次完整答案当成第二个结论追加。恢复帧降级为
        // tool_thought，最终答案仍由本轮收口统一发送。
        String previousStreamMessageType = context.getStreamMessageType();
        boolean suppressConclusionStream = Boolean.TRUE.equals(context.getIsStream());
        if (suppressConclusionStream) {
            context.setStreamMessageType("tool_thought");
        }
        try {
            return recoverTruncatedTextLoop(response, timeoutSeconds);
        } finally {
            if (suppressConclusionStream) {
                context.setStreamMessageType(previousStreamMessageType);
            }
        }
    }

    private LLM.ToolCallResponse recoverTruncatedTextLoop(
            LLM.ToolCallResponse response, int timeoutSeconds) {
        LLM.ToolCallResponse lastTruncated = response;
        Long originalInvocationId = response.getLlmInvocationId();
        for (int recovery = 1; recovery <= MAX_TEXT_TRUNCATION_RECOVERIES; recovery++) {
            if (context.isRunCancelled()) {
                return lastTruncated;
            }
            List<Message> recoveryMessages = new ArrayList<>(getMemory().getMessages());
            if (StringUtils.isNotBlank(lastTruncated.getContent())) {
                recoveryMessages.add(Message.assistantMessage(lastTruncated.getContent(), null));
            }
            recoveryMessages.add(Message.userMessage(
                    "上一条纯文本终答达到输出长度上限（finish_reason=LENGTH），不能直接结束。"
                            + "请基于已有上下文给出更短且完整的终答，不要调用工具。"
                            + "这是第 " + recovery + " 次恢复尝试。",
                    null));
            try {
                LLM.ToolCallResponse recovered = awaitFuture(getLlm().askTool(
                        context,
                        recoveryMessages,
                        Message.systemMessage(getSystemPrompt(), null),
                        new ToolCollection(),
                        ToolChoice.NONE,
                        null,
                        context.getIsStream(),
                        false,
                        timeoutSeconds,
                        org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants
                                .CALL_KIND_INTERNAL_ASK_TOOL_RECOVERY));
                if (recovered == null) {
                    log.warn("{} text truncation recovery returned null originalInvocationId={} attempt={}/{}",
                            context.getRequestId(), originalInvocationId, recovery,
                            MAX_TEXT_TRUNCATION_RECOVERIES);
                    continue;
                }
                if (!isTextOnlyLengthResponse(recovered)
                        && (recovered.getToolCalls() == null || recovered.getToolCalls().isEmpty())
                        && (recovered.getDroppedToolNames() == null || recovered.getDroppedToolNames().isEmpty())
                        && StringUtils.isNotBlank(recovered.getContent())) {
                    log.info("{} recovered truncated text originalInvocationId={} recoveryInvocationId={} attempt={}/{}",
                            context.getRequestId(), originalInvocationId, recovered.getLlmInvocationId(),
                            recovery, MAX_TEXT_TRUNCATION_RECOVERIES);
                    return recovered;
                }
                if (isTextOnlyLengthResponse(recovered)) {
                    lastTruncated = recovered;
                }
                log.warn("{} text truncation recovery incomplete originalInvocationId={} recoveryInvocationId={} "
                                + "attempt={}/{} finishReason={} hasToolCalls={}",
                        context.getRequestId(), originalInvocationId, recovered.getLlmInvocationId(),
                        recovery, MAX_TEXT_TRUNCATION_RECOVERIES, recovered.getFinishReason(),
                        recovered.getToolCalls() != null && !recovered.getToolCalls().isEmpty());
            } catch (Exception e) {
                if (context.isRunCancelled()) {
                    return lastTruncated;
                }
                throw e;
            }
        }
        log.warn("{} text truncation recovery exhausted originalInvocationId={} attempts={}",
                context.getRequestId(), originalInvocationId, MAX_TEXT_TRUNCATION_RECOVERIES);
        return lastTruncated;
    }

    private static boolean isTextOnlyLengthResponse(LLM.ToolCallResponse response) {
        return response != null
                && (StringUtils.equalsIgnoreCase(response.getFinishReason(), "LENGTH")
                || StringUtils.equalsIgnoreCase(response.getFinishReason(), "MAX_TOKENS"))
                && (response.getToolCalls() == null || response.getToolCalls().isEmpty())
                && (response.getDroppedToolNames() == null || response.getDroppedToolNames().isEmpty());
    }

    private static String resolveFailureDetail(Throwable failure) {
        if (failure == null) {
            return null;
        }
        // provider 原始异常可能携带 URL、请求头或响应体；只给统一的用户可读原因，
        // 不再沿 cause 链把原始文本拼进可见详情。
        if (failure instanceof LlmSanitizedProviderException
                || failure instanceof LlmProviderStreamException
                || failure instanceof LlmProviderBusinessException
                || LlmFailureInspector.statusCode(failure) != null) {
            return LlmUserFacingError.toUserMessage(failure);
        }
        StringBuilder detail = new StringBuilder();
        Throwable current = failure;
        while (current != null && detail.length() < 2000) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                if (detail.length() > 0) {
                    detail.append(": ");
                }
                detail.append(message);
            }
            Throwable next = current.getCause();
            current = next == current ? null : next;
        }
        return detail.length() == 0 ? failure.getClass().getSimpleName() : detail.toString();
    }

    /**
     * 把「输出被截断」转换成一次普通的工具调用失败，让下一轮 while 自然重试。
     * <p>参数不完整时 {@code StreamResponseHandler} 会丢弃 tool call；如果不在这里补回，
     * toolCalls 为空会让 act() 误判成模型主动结束，最终把截断记成成功。</p>
     */
    private void applyOutputTruncation(LLM.ToolCallResponse response) {
        lastFinishReason = response.getFinishReason();
        truncatedToolCallId = null;
        List<String> droppedToolNames = response.getDroppedToolNames();
        if (droppedToolNames == null || droppedToolNames.isEmpty()) {
            setToolCalls(response.getToolCalls());
            return;
        }

        consecutiveTruncations++;
        String toolName = droppedToolNames.get(0);
        String syntheticId = StringUtils.defaultIfBlank(
                response.getDroppedToolCallId(), "truncated-" + UUID.randomUUID());
        // 参数不完整时不重放半截 JSON，用一个空参数占位，仅用于承接这条失败观测。
        ToolCall synthetic = ToolCall.builder()
                .id(syntheticId)
                .type("function")
                .function(ToolCall.Function.builder()
                        .name(toolName)
                        .arguments("{}")
                        .build())
                .build();
        List<ToolCall> merged = new ArrayList<>();
        if (response.getToolCalls() != null) {
            merged.addAll(response.getToolCalls());
        }
        merged.add(synthetic);
        response.setToolCalls(merged);
        setToolCalls(merged);
        truncatedToolCallId = syntheticId;

        log.warn("{} react output truncated: droppedTools={}, argsLength={}, finishReason={}, "
                        + "llmInvocationId={}, consecutive={}",
                context == null ? "-" : context.getRequestId(), droppedToolNames,
                response.getDroppedArgsLength(), response.getFinishReason(),
                response.getLlmInvocationId(), consecutiveTruncations);
    }

    private void sendLlmEvent(String messageType, Object message,
                              org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming timing,
                              Long llmInvocationId) {
        Map<String, Object> extraResultMap = new LinkedHashMap<>();
        if (llmInvocationId != null) {
            extraResultMap.put("llmInvocationId", llmInvocationId);
        }
        if (timing != null) {
            extraResultMap.put("timing", timing);
        }
        if (extraResultMap.isEmpty()) {
            printer.send(messageType, message);
            return;
        }
        printer.sendWithResultMap(null, messageType, message, extraResultMap, true);
    }

    /**
     * 重写执行方法（ReAct核心：Action阶段）
     * 核心逻辑：
     * 1. 校验工具调用列表：无工具则标记完成，返回最后一条消息内容；
     * 2. 执行工具：调用executeTools执行所有工具，获取执行结果；
     * 3. 处理工具结果：流式推送、截断超长结果、更新智能体记忆；
     * 4. 兼容两种工具调用模式：struct_parse（更新现有消息）、function_call（新增工具消息）；
     * 5. 聚合工具结果：返回所有工具结果的拼接字符串。
     *
     * @return String 所有工具执行结果的聚合字符串（换行分隔）
     */
    @Override
    public String act() {
        // 无 tool_calls：本轮 assistant text 即面向用户的终答
        if (toolCalls == null || toolCalls.isEmpty()) {
            if (isLengthFinish()) {
                // 正文被截断时不能当成完整终答，否则 run 会把半句话记成成功。
                Message lastMessage = getMemory().getLastMessage();
                if (lastMessage != null && lastMessage.getRole() == RoleType.ASSISTANT) {
                    // 用可读说明替换半截正文，避免终答解析器把截断内容当成结论。
                    lastMessage.setContent(TRUNCATED_ANSWER_NOTICE);
                } else {
                    getMemory().addMessage(Message.assistantMessage(TRUNCATED_ANSWER_NOTICE, null));
                }
                setState(AgentState.ERROR);
                return "Terminated: model output truncated before final answer (finishReason="
                        + lastFinishReason + ")";
            }
            Message last = getMemory().getLastMessage();
            String finalText = last == null ? null : last.getContent();
            if (StringUtils.isBlank(finalText)) {
                failForEmptyCompletion();
                return "Terminated: empty final answer";
            }
            setState(AgentState.FINISHED);
            return finalText;
        }

        List<ToolCall> executable = new ArrayList<>();
        for (ToolCall command : toolCalls) {
            if (!isTruncatedCall(command)) {
                executable.add(command);
            }
        }
        Map<String, ToolExecutionOutcome> toolOutcomes = executable.isEmpty()
                ? Map.of()
                : executeToolOutcomes(executable);
        List<String> results = new ArrayList<>();

        for (ToolCall command : toolCalls) {
            ToolExecutionOutcome outcome = isTruncatedCall(command)
                    ? truncatedToolOutcome(command)
                    : toolOutcomes.get(command.getId());
            if (outcome == null) {
                // 空/重复 toolCallId 不会写入 outcome 表；这里必须补一个显式失败结果，
                // 否则 function_call 模式会在写 observation 时 NPE，且失败原因被吞掉。
                String message = "工具执行结果缺失: " + StringUtils.defaultIfBlank(command.getId(), "<no-id>");
                outcome = ToolExecutionOutcome.failure(message, message, null, "TOOL_RESULT_MISSING");
            }

            sendToolResult(command, outcome);

            String result = writeToolObservationToMemory(command, outcome);
            results.add(result);
        }

        if (truncatedToolCallId != null && consecutiveTruncations >= MAX_CONSECUTIVE_TRUNCATIONS) {
            // 已经给了模型多次拆分机会仍然撞墙，明确失败，避免空转到 maxSteps。
            getMemory().addMessage(Message.assistantMessage(TRUNCATED_ANSWER_NOTICE, null));
            setState(AgentState.ERROR);
            return "Terminated: model output truncated " + consecutiveTruncations
                    + " times consecutively; raise max_tokens or split the output further";
        }
        if (truncatedToolCallId == null) {
            consecutiveTruncations = 0;
        }
        truncatedToolCallId = null;
        return String.join("\n\n", results);
    }

    private boolean isTruncatedCall(ToolCall command) {
        return command != null
                && truncatedToolCallId != null
                && truncatedToolCallId.equals(command.getId());
    }

    private boolean isLengthFinish() {
        return StringUtils.equalsIgnoreCase(lastFinishReason, "length")
                || StringUtils.equalsIgnoreCase(lastFinishReason, "max_tokens");
    }

    private static boolean isEmptyCompletion(LLM.ToolCallResponse response) {
        return response != null
                && StringUtils.isBlank(response.getContent())
                && (response.getToolCalls() == null || response.getToolCalls().isEmpty())
                && (response.getDroppedToolNames() == null
                || response.getDroppedToolNames().isEmpty());
    }

    private void failForEmptyCompletion() {
        setToolCalls(List.of());
        setThinkFailureReason(EMPTY_COMPLETION_NOTICE);
        setThinkFailureDetail(EMPTY_COMPLETION_NOTICE);
        getMemory().addMessage(Message.assistantMessage(EMPTY_COMPLETION_NOTICE, null));
        setState(AgentState.ERROR);
    }

    /**
     * 截断失败的可行动文案：告诉模型怎么改，而不是只说「失败了」。
     */
    private ToolExecutionOutcome truncatedToolOutcome(ToolCall command) {
        String toolName = command.getFunction() == null ? "tool" : command.getFunction().getName();
        String advice = "workspace_write".equals(toolName)
                ? "请拆分后重写：把大文件拆成多个文件分别写入；"
                        + "或先写含唯一标记的骨架，再用 workspace_edit 逐段替换该标记；"
                        + "单次 content 建议不超过 12,000 字符。"
                : "请缩小单次输出规模，或拆成多次调用后重试。";
        String message = "本次 " + toolName + " 未执行：模型输出达到上限被截断，参数不完整。" + advice;
        return ToolExecutionOutcome.failure(message, message, null, "OUTPUT_TRUNCATED");
    }

    @Override
    protected Integer resolveMaxObserveLength() {
        return maxObserve;
    }

}
