package org.wwz.ai.application.agent.stream;

import com.alibaba.fastjson.JSON;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamEvent;
import org.wwz.ai.domain.agent.runtime.stream.PlanStreamPayload;
import org.wwz.ai.domain.agent.runtime.stream.ToolResultStreamPayload;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentPrinter;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.application.agent.channel.outbound.ChannelTerminalPushService;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 基于应用层输出端口的 Printer 适配器。
 * 将 Domain runtime event 映射到 Case 流端口，避免领域层直接依赖 SSE 实现。
 */
@Slf4j
@Setter
public class AgentSessionPrinter implements Printer {

    /** 需要保留独立 stage 子对象的专用卡类型；其余类型直接平铺到载荷顶层。 */
    private static final Set<String> STAGE_PAYLOAD_TYPES = Set.of(
            "deep_search",
            "browser"
    );

    private final AgentSessionStream stream;
    private final AgentExecutionCommand request;
    private Integer agentType;
    /** 终答直推 IM；子 Agent 打印机与单测可为 null。 */
    private final ChannelTerminalPushService terminalPushService;

    public AgentSessionPrinter(AgentSessionStream stream, AgentExecutionCommand request, Integer agentType) {
        this(stream, request, agentType, null);
    }

    public AgentSessionPrinter(AgentSessionStream stream,
                               AgentExecutionCommand request,
                               Integer agentType,
                               ChannelTerminalPushService terminalPushService) {
        this.stream = stream;
        this.request = request;
        this.agentType = agentType;
        this.terminalPushService = terminalPushService;
    }

    /**
     * 挂一条新的浏览器观察流。主聊天路径 stream 为 {@link AgentStreamProjection}，
     * 可同时挂 POST 发消息连接和 GET 续接/旁观；返回应写回 ActiveAgentRunRegistry 的根流。
     *
     * @return 根观察流；无法续绑时返回 null
     */
    public AgentSessionStream attachObserver(AgentSessionStream observer) {
        return attachObserver(observer, 0L);
    }

    public AgentSessionStream attachObserver(AgentSessionStream observer, long lastEventSeq) {
        if (observer == null || stream == null) {
            return null;
        }
        if (stream instanceof AgentStreamProjection projection) {
            projection.rebindDownstream(observer, lastEventSeq);
            return stream;
        }
        log.warn("{} printer stream is not rebindable projection, follow skipped",
                request == null ? "-" : request.getRequestId());
        return null;
    }

    public AgentSessionStream getStream() {
        return stream;
    }

    @Override
    public void send(String messageId, String messageType, Object message, String digitalEmployee, Boolean isFinal) {
        send(messageId, messageType, message, null, digitalEmployee, isFinal);
    }

    @Override
    public void send(String messageId,
                     String messageType,
                     Object message,
                     Map<String, Object> extraResultMap,
                     String digitalEmployee,
                     Boolean isFinal) {
        try {
            // Printer 是领域事件到 Case stream/SSE 的协议适配边界：先建立公共元数据，
            // 再按 messageType 填充专属字段，最后一次性发送，避免领域层依赖传输细节。
            if (Objects.isNull(messageId)) {
                messageId = StringUtil.getUUID();
            }

            if ("tool_call_delta".equals(messageType)) {
                // [tool-stream-diag] 确认 delta 已越过 domain printer → case SSE 边界
                String argsHint = "";
                if (message instanceof Map<?, ?> map) {
                    Object raw = map.get("argumentsRaw");
                    if (raw == null) {
                        raw = map.get("argumentsText");
                    }
                    if (raw != null) {
                        argsHint = " argsLen=" + String.valueOf(raw).length();
                    }
                    Object tn = map.get("toolName");
                    Object tcid = map.get("toolCallId");
                    log.info("{} [tool-stream-diag] AgentSessionPrinter tool_call_delta messageId={} toolName={} toolCallId={}{}",
                            request.getRequestId(), messageId, tn, tcid, argsHint);
                } else {
                    log.info("{} [tool-stream-diag] AgentSessionPrinter tool_call_delta messageId={} msgClass={}",
                            request.getRequestId(), messageId, message == null ? null : message.getClass().getName());
                }
            }
            String messageClass = message == null ? null : message.getClass().getName();
            if ("deep_search".equals(messageType)) {
                log.debug("{} stream send {} messageId={} msgClass={} digitalEmployee={}",
                        request.getRequestId(), messageType, messageId, messageClass, digitalEmployee);
            } else {
                log.info("{} stream send {} messageId={} msgClass={} digitalEmployee={}",
                        request.getRequestId(), messageType, messageId, messageClass, digitalEmployee);
            }

            // 子 Agent 终答也走 messageType=result，但带 parentToolUseId/subAgentId；
            // 不得把主会话投影流标成 finished，否则主 Agent 仍在跑时 SSE 会被提前关闭。
            // plan_approval / ask_user_question 是 HITL 让步终态：信封必须 finished，
            // 否则前端会把随后的 SSE complete 误当成断线 follow。
            // root result 恒打 finish（业务态与传输层解绑，2026-10-16）：前端据此立即收口
            // loading，不再等后台子 Agent。传输层挂起（投影不 complete、等 stream_settle 关流）
            // 由 StreamSettlePolicy 单独控制，保证后台结算 tool_result 有活连接可推。
            boolean nestedSubAgent = isNestedSubAgentEvent(message, extraResultMap);
            boolean finish = ("result".equals(messageType) && !nestedSubAgent)
                    || "stream_settle".equals(messageType)
                    || isHitlYieldMessageType(messageType);
            Map<String, Object> resultMap = new HashMap<>();
            resultMap.put("agentType", agentType);

            AgentStreamEvent response = AgentStreamEvent.builder()
                    .requestId(request.getRequestId())
                    .messageId(messageId)
                    .messageType(messageType)
                    .messageTime(String.valueOf(System.currentTimeMillis()))
                    .resultMap(resultMap)
                    .finish(finish)
                    .isFinal(isFinal)
                    .build();

            if (extraResultMap != null && !extraResultMap.isEmpty()) {
                resultMap.putAll(extraResultMap);
            }
            ReplayTiming timing = toReplayTiming(
                    extraResultMap == null ? null : extraResultMap.get("timing"));
            if (timing == null && message instanceof Map<?, ?> messageMap) {
                timing = toReplayTiming(messageMap.get("timing"));
            }
            response.setTiming(timing);

            if (!StringUtils.isEmpty(digitalEmployee)) {
                response.setDigitalEmployee(digitalEmployee);
                resultMap.put("digitalEmployee", digitalEmployee);
            }

            switch (messageType) {
                case "tool_thought":
                    response.setToolThought((String) message);
                    break;
                case "llm_reasoning":
                    // 原生 CoT：有 tool_call / 无 tool_call 均推
                    response.setReasoningContent(message == null ? null : String.valueOf(message));
                    break;
                case "task":
                    response.setTask(((String) message).replaceAll("^执行顺序(\\d+)\\.\\s?", ""));
                    break;
                case "task_summary":
                    if (message instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> taskSummary = (Map<String, Object>) message;
                        Object summary = taskSummary.get("taskSummary");
                        response.setResultMap(taskSummary);
                        response.setTaskSummary(summary != null ? summary.toString() : null);
                    } else {
                        log.error("agentSessionPrinter task_summary format is illegal");
                    }
                    break;
                case "plan_thought":
                    response.setPlanThought((String) message);
                    break;
                case "plan":
                    PlanStreamPayload plan = new PlanStreamPayload();
                    BeanUtils.copyProperties(message, plan);
                    response.setPlan(PlanStreamPayload.formatSteps(plan));
                    break;
                case "tool_result":
                    response.setToolResult((ToolResultStreamPayload) message);
                    break;
                case "tool_call":
                case "tool_call_delta":
                case "ask_user_question":
                case "desktop_control":
                case "plan_approval":
                case "plan_mode_entered":
                case "session_tasks":
                case "user_brief":
                case "user_inject":
                case "subagent_progress":
                case "llm_retry":
                case "context_usage":
                case "browser":
                case "browser_viewport":
                case "code":
                case "html":
                case "markdown":
                case "ppt":
                case "file":
                case "knowledge":
                case "deep_search":
                    // 专用卡的阶段载荷放进显式 stage 子对象，不再套 resultMap 信封：
                    // 外层 messageType 是卡片类型，阶段类型保留在 stage.messageType。
                    {
                        Map<String, Object> stagePayload = JSON.parseObject(JSON.toJSONString(message));
                        response.setResultMap(stageAwarePayload(
                                agentType, messageType, extraResultMap, stagePayload));
                    }
                    break;
                case "data_analysis":
                case "ui_tree":
                case "ui_patch":
                case "subagent_start":
                case "subagent_end":
                    // 结构化事件统一转为 resultMap；extraResultMap 用于补充父子 Agent
                    // 关联信息，必须在序列化后再合并，防止被 message 内容覆盖。
                    // subagent_start / subagent_end 是父流里的子代理自包含摘要帧，
                    // 同样走这条分支，extra 中的 childSessionId / parentToolCallId 才能
                    // 随帧到达前端（否则只剩 agentType，摘要卡无从下钻子会话）。
                    response.setResultMap(JSON.parseObject(JSON.toJSONString(message)));
                    response.getResultMap().put("agentType", agentType);
                    response.getResultMap().put("messageType", messageType);
                    // 子 Agent 嵌套标签（parentToolUseId 等）经 extraResultMap 传入，
                    // 上面 setResultMap 会覆盖，这里再合并一次。
                    if (extraResultMap != null && !extraResultMap.isEmpty()) {
                        response.getResultMap().putAll(extraResultMap);
                    }
                    break;
                case "agent_stream":
                    response.setResult((String) message);
                    break;
                case "stream_settle":
                    // 后台任务全部结束后关闭 SSE；不覆盖主结论内容。
                    break;
                case "result":
                    // result 是本轮终态事件：兼容字符串、Map 和普通对象三种旧调用形态，
                    // 同时把 taskSummary 提升到 response.result 供历史/前端直接读取。
                    if (message instanceof String) {
                        response.setResult((String) message);
                    } else if (message instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> taskResult = (Map<String, Object>) message;
                        Object summary = taskResult.get("taskSummary");
                        response.setResultMap(taskResult);
                        response.setResult(summary != null ? summary.toString() : null);
                    } else {
                        Map<String, Object> taskResult = JSON.parseObject(JSON.toJSONString(message));
                        response.setResultMap(taskResult == null ? new HashMap<>() : taskResult);
                        Object summary = taskResult == null ? null : taskResult.get("taskSummary");
                        response.setResult(summary == null ? null : summary.toString());
                    }
                    if (response.getResultMap() == null) {
                        response.setResultMap(new HashMap<>());
                    }
                    response.getResultMap().put("agentType", agentType);
                    if (extraResultMap != null && !extraResultMap.isEmpty()) {
                        response.getResultMap().putAll(extraResultMap);
                    }
                    break;
                default:
                    break;
            }

            // HITL 让步是 run 的停驻终态，不是成功完成：实时帧必须与冷回放
            // （run.status=WAITING_USER_INPUT）给出同一个 runStatus，否则实时会
            // 误判成“已结束但没有最终说明”，刷新后才恢复。
            if (isHitlYieldMessageType(messageType)) {
                if (response.getResultMap() == null) {
                    response.setResultMap(new HashMap<>());
                }
                response.getResultMap().put("runStatus", "waiting_input");
            }

            stream.sendRuntimeEvent(response);
            if ("result".equals(messageType) && !nestedSubAgent && terminalPushService != null) {
                Map<String, Object> terminalResultMap = response.getResultMap();
                boolean failed = terminalResultMap != null
                        && "failed".equalsIgnoreCase(String.valueOf(terminalResultMap.get("status")));
                if (failed) {
                    Object errorMsg = terminalResultMap.get("errorMsg");
                    terminalPushService.pushFailure(
                            request.getSessionId(),
                            request.getRequestId(),
                            StringUtils.defaultIfBlank(
                                    errorMsg == null ? null : String.valueOf(errorMsg),
                                    response.getResult()));
                } else {
                    terminalPushService.pushSuccess(
                            request.getSessionId(), request.getRequestId(), response.getResult());
                }
            }
        } catch (Exception e) {
            log.error("stream send error", e);
        }
    }

    @Override
    public void close() {
        stream.complete();
    }

    @Override
    public void updateAgentType(AgentType agentType) {
        this.agentType = agentType.getValue();
    }

    static boolean isHitlYieldMessageType(String messageType) {
        return "ask_user_question".equals(messageType)
                || "desktop_control".equals(messageType)
                || "plan_approval".equals(messageType);
    }

    /**
     * 子 Agent 事件经 {@link SubAgentPrinter} 注入 parentToolUseId / subAgentId。
     * 这类 result 只表示子任务结束，不是主会话终态。
     */
    public static boolean isNestedSubAgentEvent(Object message, Map<String, Object> extraResultMap) {
        if (hasSubAgentScopeTag(extraResultMap)) {
            return true;
        }
        if (message instanceof Map<?, ?> map) {
            return hasSubAgentScopeTag(map);
        }
        return false;
    }

    private static boolean hasSubAgentScopeTag(Map<?, ?> map) {
        if (map == null || map.isEmpty()) {
            return false;
        }
        return hasNonBlankTag(map.get(SubAgentPrinter.KEY_PARENT_TOOL_USE_ID))
                || hasNonBlankTag(map.get(SubAgentPrinter.KEY_SUB_AGENT_ID));
    }

    private static boolean hasNonBlankTag(Object value) {
        return value != null && StringUtils.isNotBlank(String.valueOf(value));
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

    /**
     * 整理阶段载荷：专用卡保留 {@code stage} 子对象，其余类型直接摊到顶层。
     * 结果不再包含 {@code resultMap} 键，读取端无需继续猜嵌套深度。
     */
    private static Map<String, Object> stageAwarePayload(Integer agentType,
                                                         String messageType,
                                                         Map<String, Object> extraResultMap,
                                                         Map<String, Object> stagePayload) {
        Map<String, Object> payload = new HashMap<>();
        if (extraResultMap != null && !extraResultMap.isEmpty()) {
            payload.putAll(extraResultMap);
        }
        if (STAGE_PAYLOAD_TYPES.contains(messageType)) {
            payload.put("stage", stagePayload);
        } else {
            payload.putAll(stagePayload);
        }
        payload.put("agentType", agentType);
        payload.put("messageType", messageType);
        return payload;
    }
}
