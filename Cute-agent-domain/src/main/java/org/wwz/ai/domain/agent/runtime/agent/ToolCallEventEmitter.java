package org.wwz.ai.domain.agent.runtime.agent;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.llm.ToolArgumentPreviewSanitizer;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpProgressEvent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具调用的 SSE 事件装配：running / success / cancelled / failed 四个终态。
 * <p>
 * 协议字段集中在这里，前端卡片依赖它渲染工具条；账本与执行逻辑不感知协议细节。
 */
@Slf4j
final class ToolCallEventEmitter {

    private final BaseAgent agent;
    private final ToolTimingTracker timings;
    /** provider 判定复用账本口径，保证前端卡片与 ai_agent_tool_invocation 永远同源。 */
    private final ToolLedgerRecorder ledger;

    ToolCallEventEmitter(BaseAgent agent, ToolTimingTracker timings, ToolLedgerRecorder ledger) {
        this.agent = agent;
        this.timings = timings;
        this.ledger = ledger;
    }

    void emitRunning(List<ToolCall> commands,
                     Map<String, ToolDispatch> dispatches,
                     Map<String, Integer> dispatchIndexMapping) {
        if (commands == null || commands.isEmpty()) {
            return;
        }
        for (ToolCall command : commands) {
            ToolDispatch dispatch = dispatches == null ? null : dispatches.get(command == null ? null : command.getId());
            emit(command, dispatch, dispatchIndexMapping.get(command == null ? null : command.getId()),
                    "running", false, null);
        }
    }

    void emitFinished(ToolCall command,
                      ToolDispatch dispatch,
                      Integer dispatchIndex,
                      ToolExecutionOutcome outcome) {
        String status = outcome != null && outcome.isSuccess()
                ? "success"
                : ToolExecutionPipeline.isUserStop(outcome) ? "cancelled" : "failed";
        emit(command, dispatch, dispatchIndex, status, true, outcome);
    }

    /**
     * MCP 进度沿用同一张 tool_call 卡片的瞬时字段；取消后的迟到进度直接丢弃。
     */
    void emitProgress(ToolCall command,
                      ToolDispatch dispatch,
                      Integer dispatchIndex,
                      McpProgressEvent event) {
        if (event == null || command == null || command.getFunction() == null) {
            return;
        }
        if (!matchesToolCallId(command, event)) {
            log.debug("丢弃不匹配的 MCP progress: commandId={}, eventToolCallId={}, toolName={}",
                    command.getId(), event.toolCallId(), command.getFunction().getName());
            return;
        }
        AgentContext context = agent.getContext();
        if (context != null && context.isRunCancelled()) {
            return;
        }
        Printer printer = agent.getPrinter();
        if (printer == null) {
            return;
        }
        String toolCallId = command.getId();
        String toolName = dispatch == null ? command.getFunction().getName() : dispatch.toolName;
        if (StringUtils.isBlank(toolCallId) || StringUtils.isBlank(toolName)) {
            return;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageType", "tool_call");
        payload.put("status", "running");
        payload.put("toolName", toolName);
        payload.put("toolCallId", toolCallId);
        if (StringUtils.isNotBlank(event.toolItemId())) {
            payload.put("toolItemId", event.toolItemId());
        } else if (StringUtils.isNotBlank(command.getItemId())) {
            payload.put("toolItemId", command.getItemId());
        }
        payload.put("streamToolKey", StringUtils.defaultIfBlank(command.getStreamKey(), toolCallId));
        Long llmInvocationId = context == null || context.getAgentRunState() == null
                ? null
                : context.getAgentRunState().getCurrentLlmInvocationId();
        if (llmInvocationId != null) {
            // 前端按轮次归位正文与工具卡：没有这个字段时只能退回到达顺序。
            payload.put("llmInvocationId", llmInvocationId);
        }
        payload.put("toolProvider", ledger.providerOf(toolName));
        if (dispatchIndex != null) {
            payload.put("dispatchIndex", dispatchIndex);
        }
        if (event.mcpId() != null) {
            payload.put("mcpId", event.mcpId());
        }
        if (StringUtils.isNotBlank(event.message())) {
            payload.put("progressText", event.message());
        }
        if (event.current() != null) {
            payload.put("progressCurrent", event.current());
        }
        if (event.total() != null) {
            payload.put("progressTotal", event.total());
        }
        if (event.percent() != null) {
            payload.put("progressPercent", event.percent());
        }
        payload.put("argsStreaming", false);
        payload.put("summary", "正在调用 " + toolName);
        payload.put("isFinal", false);
        printer.send(toolCallId, "tool_call", payload, false);
    }

    static boolean matchesToolCallId(ToolCall command, McpProgressEvent event) {
        if (command == null || event == null) {
            return false;
        }
        if (StringUtils.isNotBlank(command.getItemId()) || StringUtils.isNotBlank(event.toolItemId())) {
            return StringUtils.isNotBlank(command.getItemId())
                    && StringUtils.equals(command.getItemId(), event.toolItemId());
        }
        return StringUtils.isNotBlank(command.getId())
                && StringUtils.equals(command.getId(), event.toolCallId());
    }

    private void emit(ToolCall command,
                      ToolDispatch dispatch,
                      Integer dispatchIndex,
                      String status,
                      boolean isFinal,
                      ToolExecutionOutcome outcome) {
        Printer printer = agent.getPrinter();
        if (printer == null || command == null || command.getFunction() == null) {
            return;
        }
        String toolCallId = command.getId();
        String toolName = dispatch == null ? command.getFunction().getName() : dispatch.toolName;
        if (StringUtils.isBlank(toolCallId) || StringUtils.isBlank(toolName)) {
            // 终态事件被抑制时前端卡片可能停在 running，至少留下可诊断的日志。
            log.warn("工具事件缺少 toolCallId/toolName，事件被丢弃: status={}, isFinal={}, toolCallId={}, toolName={}",
                    status, isFinal, toolCallId, toolName);
            return;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageType", "tool_call");
        payload.put("status", status);
        payload.put("toolName", toolName);
        payload.put("toolCallId", toolCallId);
        payload.put("streamToolKey", StringUtils.defaultIfBlank(command.getStreamKey(), toolCallId));
        if (outcome != null && StringUtils.isNotBlank(outcome.getChildSessionId())) {
            // 派发卡终态也要自带身份：subagent_start 丢失或断线重连时仍能打开子会话。
            payload.put("childSessionId", outcome.getChildSessionId());
            if (StringUtils.isNotBlank(outcome.getChildRequestId())) {
                payload.put("childRequestId", outcome.getChildRequestId());
            }
        }
        if (StringUtils.isNotBlank(command.getItemId())) {
            payload.put("toolItemId", command.getItemId());
        }
        payload.put("toolProvider", ledger.providerOf(toolName));
        if (dispatchIndex != null) {
            payload.put("dispatchIndex", dispatchIndex);
        }

        AgentContext context = agent.getContext();
        Long toolInvocationId = context == null || context.getAgentRunState() == null
                ? null
                : context.getAgentRunState().resolveToolInvocationId(toolCallId);
        if (toolInvocationId != null) {
            payload.put("toolInvocationId", String.valueOf(toolInvocationId));
        }
        Long llmInvocationId = context == null || context.getAgentRunState() == null
                ? null
                : context.getAgentRunState().getCurrentLlmInvocationId();
        if (llmInvocationId != null) {
            payload.put("llmInvocationId", llmInvocationId);
        }

        // 解包后的入参给前端卡片；Memory 仍保留模型发出的 ToolCall。
        // MCP 展示元数据和账本共用同一份注入，实时卡片与刷新后的卡片才能一致。
        String rawArguments = ledger.enrichInput(
                toolName,
                dispatch == null ? command.getFunction().getArguments() : dispatch.inputJson);
        if (StringUtils.isNotBlank(rawArguments)) {
            // 终态帧与流式帧同一窗口与计数口径，计数才能一路长到终态不回退。
            ToolArgumentPreviewSanitizer.Preview preview =
                    ToolArgumentPreviewSanitizer.preview(toolName, rawArguments);
            payload.put("argumentsText", preview.text());
            payload.put("argumentsRaw", preview.text());
            payload.put("truncated", preview.truncated());
            payload.put("argumentsLength", preview.argumentsLength());
            payload.put("argumentsBodyLength", preview.bodyLength());
            payload.put("argumentsLineCount", preview.bodyLineCount());
        }

        Object input = ToolCallJson.parseOrNull(rawArguments);
        if (input != null) {
            if (input instanceof Map<?, ?> map) {
                Map<String, Object> copied = new LinkedHashMap<>();
                map.forEach((key, value) -> copied.put(String.valueOf(key), value));
                payload.put("input", ToolArgumentPreviewSanitizer.sanitizeMap(copied));
            } else {
                payload.put("input", ToolArgumentPreviewSanitizer.sanitizeValue(input));
            }
        }
        payload.put("argsStreaming", false);

        payload.put("summary", buildSummary(toolName, status));
        payload.put("isFinal", isFinal);

        ReplayTiming timing = outcome == null ? timings.resolve(command) : outcome.getTiming();
        if (timing != null) {
            payload.put("timing", ReplayTiming.copyOf(timing));
        }

        if (outcome != null && StringUtils.isNotBlank(outcome.getErrorMsg())) {
            payload.put("errorMsg", outcome.getErrorMsg());
            if (outcome.getErrorMsg().startsWith("MCP_COOLDOWN")) {
                payload.put("errorCode", "MCP_COOLDOWN");
            }
        }

        printer.send(toolCallId, "tool_call", payload, isFinal);
    }

    private static String buildSummary(String toolName, String status) {
        if ("success".equals(status)) {
            return toolName + " 调用完成";
        }
        if ("cancelled".equals(status)) {
            return toolName + " 已取消";
        }
        if ("failed".equals(status)) {
            return toolName + " 调用失败";
        }
        return "正在调用 " + toolName;
    }
}
