package org.wwz.ai.domain.agent.runtime.handler;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.enums.ResponseTypeEnum;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.dto.DeepSearchResponse;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamEvent;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamResult;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.ledger.replay.ReplayProjector;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.wwz.ai.domain.agent.cute.model.constant.Constants.RUNNING;
import static org.wwz.ai.domain.agent.cute.model.constant.Constants.SUCCESS;

/**
 * Agent 增量响应兼容处理器。
 * <p>
 * 把运行时事件转换为旧前端协议，同时复用历史回放 projector 的 canonical event 结构。
 */
@Slf4j
public class BaseAgentStreamEventHandler {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * 只回传 resultMap + 子 Agent 嵌套标签的消息类型。
     * 这些类型的展示载荷完全由上游按 resultMap 提供，handler 不解释其内容。
     */
    private static final Set<String> RESULT_MAP_AND_NESTING_TYPES = Set.of(
            "tool_call",
            "tool_call_delta",
            "ask_user_question",
            "desktop_control",
            "plan_approval",
            "plan_mode_entered",
            "session_tasks",
            "llm_retry",
            "subagent_progress",
            "browser",
            "browser_viewport",
            "code",
            "html",
            "markdown",
            "ppt",
            "file",
            "knowledge",
            "deep_search",
            "data_analysis",
            "ui_tree",
            "ui_patch"
    );

    /**
     * 这些工具事件的新写入必须同时带扁平字段：工具身份不允许只存在于
     * {@code resultMap.resultMap} 里，否则行投影和前端只能继续猜深度。
     * 旧信封仍保留给历史数据与专用卡读取。
     */
    private static final Set<String> FLAT_TOOL_PAYLOAD_TYPES = Set.of(
            "tool_call",
            "tool_call_delta"
    );

    private final ReplayProjector replayProjector;

    protected BaseAgentStreamEventHandler(ReplayProjector replayProjector) {
        this.replayProjector = replayProjector;
    }

    protected AgentStreamResult buildCanonicalIncrResult(AgentExecutionCommand request, AgentStreamAccumulator eventResult, AgentStreamEvent agentResponse) {
        // 实时输出和历史回放必须共享同一种 eventData 结构，避免两条链路产生不同前端协议。
        AgentStreamResult streamResult = buildIncrResult(request, eventResult, agentResponse);
        return streamResult;
    }

    protected AgentStreamResult buildIncrResult(AgentExecutionCommand request, AgentStreamAccumulator eventResult, AgentStreamEvent agentResponse) {
        AgentStreamResult streamResult = new AgentStreamResult();
        streamResult.setContentType(ResponseTypeEnum.TEXT.getValue());
        // finish 是可空 Boolean：只拆箱一次，无 finish 的帧按"未结束"处理。
        boolean finished = Boolean.TRUE.equals(agentResponse.getFinish());
        streamResult.setStatus(finished ? SUCCESS : RUNNING);
        String runStatus = resolveRunStatus(agentResponse.getResultMap());
        if (StringUtils.isNotBlank(runStatus)) {
            streamResult.setStatus(runStatus);
        }
        streamResult.setComplete(finished);
        if ("result".equals(agentResponse.getMessageType())) {
            streamResult.setContentDelta(agentResponse.getResult());
            streamResult.setContent(agentResponse.getResult());
        }
        streamResult.setRequestId(request.getRequestId());

        String agentType = (Objects.nonNull(agentResponse.getResultMap())
                && agentResponse.getResultMap().containsKey("agentType"))
                ? String.valueOf(agentResponse.getResultMap().get("agentType")) : null;

        Map<String, Object> resultMap = new HashMap<>();
        resultMap.put("agentType", agentType);
        resultMap.put("multiAgent", new HashMap<>());
        ProjectedReplayEvent projectedEvent = buildProjectedEvent(eventResult, agentResponse);
        if (projectedEvent == null) {
            resultMap.put("eventData", new HashMap<>());
            streamResult.setEventData(resultMap);
            return streamResult;
        }

        AgentStreamResult projectedFrame = replayProjector.projectFrame(
                request.getRequestId(),
                projectedEvent,
                agentResponse.getFinish() != null ? agentResponse.getFinish() : streamResult.isComplete(),
                streamResult.getStatus()
        );
        if (projectedFrame.getEventData() != null
                && projectedFrame.getEventData().containsKey("eventData")) {
            // 实时链路只复用 projector 收口后的 eventData，不能把 history 的顶层 agentType 覆盖回实时结果。
            resultMap.put("eventData", projectedFrame.getEventData().get("eventData"));
        }
        streamResult.setEventData(resultMap);
        return streamResult;
    }

    private String resolveRunStatus(Map<String, Object> resultMap) {
        if (resultMap == null) {
            return null;
        }
        Object value = resultMap.get("runStatus");
        return value == null ? null : String.valueOf(value);
    }

    private ProjectedReplayEvent buildProjectedEvent(AgentStreamAccumulator eventResult, AgentStreamEvent agentResponse) {
        // 先同步 planner round 和公共 payload，再按 messageType 投影为 canonical event；
        // eventResult 保存当前任务的聚合状态，ProjectedReplayEvent 只描述本次可回放事件。
        // 因此实时增量和历史 replay 可以共享同一套事件结构，而不共享可变状态对象。
        if (eventResult == null) {
            // 缺少聚合状态时无法投影；返回 null 让上层输出空 eventData，而不是继续访问聚合对象。
            return null;
        }
        boolean isFinal = Boolean.TRUE.equals(agentResponse.getIsFinal());
        boolean isFilterFinal = (Objects.nonNull(agentResponse.getResultMap())
                && "deep_search".equals(agentResponse.getMessageType())
                && agentResponse.getResultMap().containsKey("messageType")
                && Objects.equals(agentResponse.getResultMap().get("messageType"), DeepSearchResponse.MESSAGE_TYPE_EXTEND));
        syncPlannerRoundId(eventResult, agentResponse);
        Map<String, Object> payload = buildAgentResponsePayload(agentResponse);
        if (payload == null) {
            return null;
        }
        appendPlannerRoundId(payload, eventResult == null ? null : eventResult.getPlannerRoundId());
        ReplayTiming timing = resolveRuntimeTiming(agentResponse);

        switch (agentResponse.getMessageType()) {
            case "plan_thought":
                if (isFinal && !eventResult.getResultMap().containsKey("plan_thought")) {
                    eventResult.getResultMap().put("plan_thought", agentResponse.getPlanThought());
                }
                return ProjectedReplayEvent.builder()
                        .taskId(eventResult.getTaskId())
                        .taskOrder(eventResult.getTaskOrder().getAndIncrement())
                        .messageId(agentResponse.getMessageId())
                        .messageType("plan_thought")
                        .messageOrder(eventResult.getAndIncrOrder("plan_thought"))
                        .resultMap(payload)
                        .timing(timing)
                        .build();
            case "plan":
                if (eventResult.markPlanInitialized()) {
                    if (isFinal) {
                        eventResult.getResultMap().put("plan", agentResponse.getPlan());
                    }
                    return ProjectedReplayEvent.builder()
                            .taskId(eventResult.getTaskId())
                            .taskOrder(eventResult.getTaskOrder().getAndIncrement())
                            .messageId(agentResponse.getMessageId())
                            .messageType("plan")
                            .messageOrder(1)
                            .resultMap(buildPlanPayload(agentResponse, eventResult == null ? null : eventResult.getPlannerRoundId()))
                            .timing(timing)
                            .build();
                }
                return buildTaskEvent(eventResult, agentResponse, payload, isFinal);
            case "task":
                eventResult.renewTaskId();
                if (isFinal) {
                    List<Object> task = new ArrayList<>();
                    task.add(payload);
                    eventResult.setResultMapTask(task);
                }
                return ProjectedReplayEvent.builder()
                        .taskId(eventResult.getTaskId())
                        .taskOrder(eventResult.getTaskOrder().getAndIncrement())
                        .messageId(agentResponse.getMessageId())
                        .messageType("task")
                        .messageOrder(1)
                        .resultMap(payload)
                        .timing(timing)
                        .build();
            default:
                return buildTaskEvent(eventResult, agentResponse, payload, isFinal && !isFilterFinal);
        }
    }

    private ProjectedReplayEvent buildTaskEvent(AgentStreamAccumulator eventResult,
                                                AgentStreamEvent agentResponse,
                                                Map<String, Object> payload,
                                                boolean appendToState) {
        String taskId = eventResult.getTaskId();
        int messageOrder = 1;
        if (eventResult.getStreamTaskMessageType().contains(agentResponse.getMessageType())) {
            messageOrder = eventResult.getAndIncrOrder(taskId + ":" + agentResponse.getMessageType());
        }
        if (appendToState) {
            eventResult.setResultMapSubTask(payload);
        }
        ReplayTiming timing = resolveRuntimeTiming(agentResponse);
        return ProjectedReplayEvent.builder()
                .taskId(taskId)
                .taskOrder(eventResult.getTaskOrder().getAndIncrement())
                .messageId(agentResponse.getMessageId())
                .messageType("task")
                .messageOrder(messageOrder)
                .resultMap(payload)
                .timing(timing)
                .build();
    }

    private ReplayTiming resolveRuntimeTiming(AgentStreamEvent agentResponse) {
        if (agentResponse == null) {
            return null;
        }
        if (agentResponse.getTiming() != null) {
            return agentResponse.getTiming();
        }
        if (agentResponse.getResultMap() == null) {
            return null;
        }
        return toReplayTiming(findTiming(agentResponse.getResultMap(), 0));
    }

    private Object findTiming(Object value, int depth) {
        if (value == null || depth > 4) {
            return null;
        }
        if (value instanceof ReplayTiming) {
            return value;
        }
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Object timing = map.get("timing");
        if (timing != null) {
            return timing;
        }
        return findTiming(map.get("resultMap"), depth + 1);
    }

    private ReplayTiming toReplayTiming(Object value) {
        if (value instanceof ReplayTiming timing) {
            return timing;
        }
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        LocalDateTime startedAt = toLocalDateTime(map.get("startedAt"));
        LocalDateTime firstTokenAt = toLocalDateTime(map.get("firstTokenAt"));
        LocalDateTime finishedAt = toLocalDateTime(map.get("finishedAt"));
        Long durationMs = toLong(map.get("durationMs"));
        String source = map.get("source") == null ? null : String.valueOf(map.get("source"));
        if (startedAt == null && firstTokenAt == null && finishedAt == null
                && durationMs == null && StringUtils.isBlank(source)) {
            return null;
        }
        return ReplayTiming.builder()
                .startedAt(startedAt)
                .firstTokenAt(firstTokenAt)
                .finishedAt(finishedAt)
                .durationMs(durationMs)
                .source(source)
                .build();
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime;
        }
        if (value == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(String.valueOf(value));
        } catch (Exception ignored) {
            return null;
        }
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Map<String, Object> buildPlanPayload(AgentStreamEvent agentResponse, String fallbackPlannerRoundId) {
        if (agentResponse == null || agentResponse.getPlan() == null) {
            return Map.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", agentResponse.getPlan().getTitle());
        payload.put("stages", agentResponse.getPlan().getStages());
        payload.put("steps", agentResponse.getPlan().getSteps());
        payload.put("stepStatus", agentResponse.getPlan().getStepStatus());
        payload.put("notes", agentResponse.getPlan().getNotes());
        copyIfPresent(payload, agentResponse.getResultMap(), "llmInvocationId");
        appendPlannerRoundId(payload, agentResponse == null ? null : agentResponse.getResultMap());
        appendPlannerRoundId(payload, fallbackPlannerRoundId);
        return payload;
    }

    private Map<String, Object> buildAgentResponsePayload(AgentStreamEvent agentResponse) {
        if (agentResponse == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", agentResponse.getRequestId());
        payload.put("messageId", agentResponse.getMessageId());
        payload.put("messageType", agentResponse.getMessageType());
        payload.put("messageTime", agentResponse.getMessageTime());
        payload.put("isFinal", Boolean.TRUE.equals(agentResponse.getIsFinal()));
        payload.put("finish", Boolean.TRUE.equals(agentResponse.getFinish()));
        payload.put("semanticRole", resolveSemanticRole(agentResponse.getMessageType()));
        payload.put("visibility", "USER_VISIBLE");
        payload.put("conclusionEligible", "result".equals(agentResponse.getMessageType()));
        payload.put("producerToolCallId", agentResponse.getResultMap() == null
                ? null
                : agentResponse.getResultMap().get("producerToolCallId"));
        if (StringUtils.isNotBlank(agentResponse.getDigitalEmployee())) {
            payload.put("digitalEmployee", agentResponse.getDigitalEmployee());
        }

            switch (agentResponse.getMessageType()) {
            case "tool_thought":
                payload.put("toolThought", agentResponse.getToolThought());
                copyIfPresent(payload, agentResponse.getResultMap(), "llmInvocationId");
                appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                break;
            case "llm_reasoning":
                // 仅原生 CoT；禁止再塞进 toolThought（避免被当过程文/假思考）
                payload.put("reasoningContent", agentResponse.getReasoningContent());
                copyIfPresent(payload, agentResponse.getResultMap(), "llmInvocationId");
                appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                break;
            case "task":
                payload.put("task", agentResponse.getTask());
                break;
            case "task_summary":
                payload.put("taskSummary", agentResponse.getTaskSummary());
                if (agentResponse.getResultMap() != null) {
                    payload.put("resultMap", new LinkedHashMap<>(agentResponse.getResultMap()));
                }
                break;
            case "plan_thought":
                payload.put("planThought", agentResponse.getPlanThought());
                copyIfPresent(payload, agentResponse.getResultMap(), "llmInvocationId");
                break;
            case "plan":
                if (agentResponse.getPlan() != null) {
                    payload.put("title", agentResponse.getPlan().getTitle());
                    payload.put("stages", agentResponse.getPlan().getStages());
                    payload.put("steps", agentResponse.getPlan().getSteps());
                    payload.put("stepStatus", agentResponse.getPlan().getStepStatus());
                    payload.put("notes", agentResponse.getPlan().getNotes());
                }
                copyIfPresent(payload, agentResponse.getResultMap(), "llmInvocationId");
                break;
            case "tool_result":
                // 行投影与前端只消费 wire 形状（Map/List/标量）。
                // 这里若直接放 ToolResultStreamPayload，内存实时帧里的 toolName/toolParam
                // 会被 ConversationRowMapper 当成非 Map 跳过，工具卡退化成 “tool”。
                payload.put("toolResult", plainValue(agentResponse.getToolResult()));
                // 子 Agent 嵌套标签在 resultMap（SubAgentPrinter），需透传到前端
                appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                break;
            case "agent_stream":
                payload.put("result", agentResponse.getResult());
                // StreamResponseHandler 通过 resultMap 附带 moreRounds（本轮之后是否还有模型轮），
                // 前端据此把中间轮发言封口成时间线独立的助手文本行，终轮留给 result 收口。
                // 这里必须透传，否则实时链路的中间轮插不进工具卡片之间。
                copyIfPresent(payload, agentResponse.getResultMap(), "moreRounds");
                copyIfPresent(payload, agentResponse.getResultMap(), "llmInvocationId");
                // 子 agent（SubAgentPrinter 透传回退路径）的正文流也要带嵌套标签：
                // 前端据此区分主/子 —— 子的挂嵌套时间线，不写主对话结论区。
                appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                break;
            case "subagent_start":
            case "subagent_end":
                appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                break;
            case "stream_settle":
                // 仅关闭观察流，不带结论正文
                break;
            case "result":
                payload.put("result", agentResponse.getResult());
                if (agentResponse.getResultMap() != null) {
                    if (agentResponse.getResultMap().containsKey("taskSummary")) {
                        payload.put("taskSummary", agentResponse.getResultMap().get("taskSummary"));
                    }
                    if (agentResponse.getResultMap().containsKey("fileList")) {
                        payload.put("fileList", agentResponse.getResultMap().get("fileList"));
                    }
                    if (agentResponse.getResultMap().containsKey("artifactRefs")) {
                        payload.put("artifactRefs", agentResponse.getResultMap().get("artifactRefs"));
                    }
                    if (agentResponse.getResultMap().containsKey("artifactKeys")) {
                        payload.put("artifactKeys", agentResponse.getResultMap().get("artifactKeys"));
                    }
                }
                appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                break;
            default:
                if (RESULT_MAP_AND_NESTING_TYPES.contains(agentResponse.getMessageType())) {
                    if (agentResponse.getResultMap() != null) {
                        payload.put("resultMap", new LinkedHashMap<>(agentResponse.getResultMap()));
                    }
                    // 子 Agent 嵌套标签需同时出现在外层 envelope 与内层 resultMap，
                    // 否则前端 resolveParentToolUseId 在部分结构下读不到 parentToolUseId。
                    appendSubAgentNestingTags(payload, agentResponse.getResultMap());
                } else if (agentResponse.getResultMap() != null) {
                    payload.put("resultMap", new LinkedHashMap<>(agentResponse.getResultMap()));
                }
                if (FLAT_TOOL_PAYLOAD_TYPES.contains(agentResponse.getMessageType())
                        && agentResponse.getResultMap() != null) {
                    flattenStagePayload(payload, agentResponse.getResultMap());
                }
                break;
        }
        appendPlannerRoundId(payload, agentResponse.getResultMap());
        return payload;
    }

    /**
     * 把打印器 wrapper 里的业务载荷平铺到顶层。只补缺失字段，不覆盖
     * handler 已经确定的类型/身份；旧 {@code resultMap} 继续保留。
     */
    @SuppressWarnings("unchecked")
    private void flattenStagePayload(Map<String, Object> payload,
                                     Map<String, Object> wrapper) {
        Object stage = wrapper.get("resultMap");
        Map<String, Object> source = stage instanceof Map<?, ?>
                ? (Map<String, Object>) stage
                : wrapper;
        source.forEach(payload::putIfAbsent);
    }

    private static Object plainValue(Object value) {
        if (value == null
                || value instanceof Map<?, ?>
                || value instanceof String
                || value instanceof Number
                || value instanceof Boolean) {
            return value;
        }
        try {
            return OBJECT_MAPPER.convertValue(value, Map.class);
        } catch (RuntimeException e) {
            log.debug("agent stream payload 转 Map 失败，保留原对象: type={}",
                    value.getClass().getName(), e);
            return value;
        }
    }

    @SuppressWarnings("unchecked")
    private void appendSubAgentNestingTags(Map<String, Object> payload, Map<String, Object> resultMap) {
        if (payload == null || resultMap == null || resultMap.isEmpty()) {
            return;
        }
        copyIfPresent(payload, resultMap, "parentToolUseId");
        copyIfPresent(payload, resultMap, "subAgentId");
        copyIfPresent(payload, resultMap, "subAgentType");
        copyIfPresent(payload, resultMap, "subAgentDescription");
        // 前端 resolveParentToolUseId 读 resultMap.parentToolUseId，
        // tool_result 顶层也放一份，并镜像进 resultMap 字段以便 buildTaskFromEventData 展开。
        if (resultMap.containsKey("parentToolUseId")) {
            Map<String, Object> nested = payload.get("resultMap") instanceof Map
                    ? new LinkedHashMap<>((Map<String, Object>) payload.get("resultMap"))
                    : new LinkedHashMap<>();
            nested.putAll(resultMap);
            payload.put("resultMap", nested);
        }
        copyIfPresent(payload, resultMap, "childSessionId");
        copyIfPresent(payload, resultMap, "childRequestId");
    }

    private void copyIfPresent(Map<String, Object> target, Map<String, Object> source, String key) {
        // agent_stream 纯文本帧的 resultMap 为 null；逐键拷贝必须容忍空源。
        if (source == null) {
            return;
        }
        if (source.containsKey(key) && source.get(key) != null) {
            target.put(key, source.get(key));
        }
    }

    private String resolveSemanticRole(String messageType) {
        if ("result".equals(messageType)) {
            return "ASSISTANT_FINAL";
        }
        if ("agent_stream".equals(messageType)
                || "tool_thought".equals(messageType)
                || "plan_thought".equals(messageType)
                || "llm_reasoning".equals(messageType)
                || "task_summary".equals(messageType)) {
            return "ASSISTANT_INTERMEDIATE";
        }
        return "SYSTEM_NOTICE";
    }

    private void syncPlannerRoundId(AgentStreamAccumulator eventResult, AgentStreamEvent agentResponse) {
        if (eventResult == null || agentResponse == null || agentResponse.getResultMap() == null) {
            return;
        }
        Object plannerRoundId = agentResponse.getResultMap().get(AgentStreamAccumulator.PLANNER_ROUND_ID_KEY);
        if (plannerRoundId == null) {
            return;
        }
        eventResult.setPlannerRoundId(String.valueOf(plannerRoundId));
    }

    private void appendPlannerRoundId(Map<String, Object> payload, Map<String, Object> resultMap) {
        if (payload == null || resultMap == null) {
            return;
        }
        Object plannerRoundId = resultMap.get(AgentStreamAccumulator.PLANNER_ROUND_ID_KEY);
        if (plannerRoundId != null) {
            payload.put(AgentStreamAccumulator.PLANNER_ROUND_ID_KEY, String.valueOf(plannerRoundId));
        }
    }

    private void appendPlannerRoundId(Map<String, Object> payload, String plannerRoundId) {
        if (payload == null || plannerRoundId == null || plannerRoundId.isBlank()) {
            return;
        }
        payload.putIfAbsent(AgentStreamAccumulator.PLANNER_ROUND_ID_KEY, plannerRoundId);
    }
}
