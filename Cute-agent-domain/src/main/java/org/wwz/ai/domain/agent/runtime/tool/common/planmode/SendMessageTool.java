package org.wwz.ai.domain.agent.runtime.tool.common.planmode;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionPort;
import org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.PendingInjectMessage;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentOwnershipResolver;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolInputSchemaValidator;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolInputValidator;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 主 Agent → 子 Agent：运行中注入 mailbox；等待/已结束后台续跑。
 */
@Slf4j
public class SendMessageTool implements BaseTool {

    private static final int MAX_TO_CHARS = 200;
    private static final int MAX_SUMMARY_CHARS = 200;
    private static final int MAX_MESSAGE_CHARS = 20_000;

    /**
     * 长度上限在这里已经是硬约束（{@link #validate} 会拒绝），执行管线提前按同一组常量拒绝，
     * 模型因此拿到结构化的 invalid_arguments，而不是执行到一半才失败。
     */
    private static final ToolInputValidator INPUT_VALIDATOR = args -> {
        String to = ToolArgs.str(args.get("to"));
        String summary = ToolArgs.str(args.get("summary"));
        String message = ToolArgs.str(args.get("message"));
        if (StringUtils.isBlank(to) || StringUtils.isBlank(summary) || StringUtils.isBlank(message)) {
            return ToolInputSchemaValidator.Result.fail("$",
                    "to、summary、message 均必填");
        }
        if (to.length() > MAX_TO_CHARS) {
            return ToolInputSchemaValidator.Result.fail("$.to",
                    "to 长度不能超过 " + MAX_TO_CHARS);
        }
        if (summary.length() > MAX_SUMMARY_CHARS) {
            return ToolInputSchemaValidator.Result.fail("$.summary",
                    "summary 长度不能超过 " + MAX_SUMMARY_CHARS);
        }
        if (message.length() > MAX_MESSAGE_CHARS) {
            return ToolInputSchemaValidator.Result.fail("$.message",
                    "message 长度不能超过 " + MAX_MESSAGE_CHARS);
        }
        return ToolInputSchemaValidator.Result.ok();
    };

    @Override
    public String getName() {
        return TaskToolNames.SEND_MESSAGE;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SESSION, false, true, true).toBuilder()
                .inputValidator(INPUT_VALIDATOR)
                .outputSchema(ToolOutputSchemas.sendMessage())
                .build();
    }

    @Override
    public String getDescription() {
        return """
                # send_message

                Send a message to another agent.

                ```json
                {"to": "agent_<uuid>", "summary": "assign task 1", "message": "start on task #1"}
                ```

                Your plain text output is NOT visible to other agents — to communicate, you MUST call this tool. Messages from agents are delivered automatically; you don't check an inbox. Refer to local agents by the `agentId` returned in the Agent spawn result. To resume a completed agent, use its `agentId`; it resumes in the background and you'll be notified when it finishes.""";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> to = new LinkedHashMap<>();
        to.put("type", "string");
        to.put("description", "Recipient: local agent ID returned by agent (format agent_<uuid>).");
        to.put("minLength", 1);
        to.put("maxLength", MAX_TO_CHARS);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("type", "string");
        summary.put("description", "A 5-10 word summary shown as a preview in the UI.");
        summary.put("minLength", 1);
        summary.put("maxLength", MAX_SUMMARY_CHARS);

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "string");
        message.put("description", "Plain text message content");
        message.put("minLength", 1);
        message.put("maxLength", MAX_MESSAGE_CHARS);

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("to", to);
        properties.put("summary", summary);
        properties.put("message", message);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("to", "summary", "message"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext agentContext) {
        String messageId = newMessageId();
        try {
            Map<String, Object> params = ToolArgs.map(input);
            String to = ToolArgs.str(params.get("to"));
            String summary = ToolArgs.str(params.get("summary"));
            String message = ToolArgs.str(params.get("message"));
            String invalid = validate(to, summary, message);
            if (invalid != null) {
                return failure(messageId, StringUtils.defaultIfBlank(to, null), invalid);
            }

            String sessionId = StringUtils.defaultIfBlank(agentContext.getSessionId(), agentContext.getRequestId());
            ResolvedTarget target = resolveTarget(agentContext, to);
            if (target == null || StringUtils.isBlank(target.agentId)) {
                return failure(messageId, to, "无法解析目标 agentId。请使用 Agent 回执里给出的 agentId。");
            }
            String callerAgentId = SubAgentOwnershipResolver.currentAgentId(agentContext);
            boolean directChild = SubAgentOwnershipResolver.ownsDirectChild(
                    agentContext, target.task, target.agentId);
            boolean legacyTask = SubAgentOwnershipResolver.ownsLegacyChild(
                    agentContext, target.task, target.agentId);
            if (target.task != null && !directChild && !legacyTask) {
                String owningParent = SubAgentOwnershipResolver.findOwningParentAgentId(
                        agentContext, target.task, target.agentId);
                String hint = StringUtils.isBlank(owningParent)
                        ? "请先唤醒/联系派发该 Agent 的父 Agent，再由父 Agent 转发。"
                        : "请先唤醒/联系直接父 Agent " + owningParent + "，再由父 Agent 转发。";
                String error = "agentId=" + target.agentId + " 不是你的直接子 Agent。" + hint;
                return failure(messageId, target.agentId, error);
            }

            if (isWaitingBackground(target)) {
                return injectWaiting(agentContext, messageId, target, message, summary);
            }
            if (SessionAgentMailboxHub.isActive(sessionId, target.agentId)
                    || isBackgroundRunning(agentContext, target)) {
                return injectRunning(agentContext, sessionId, messageId, target, message, summary);
            }
            return resumeStopped(agentContext, messageId, target, message, summary);
        } catch (Exception e) {
            log.warn("SendMessage failed", e);
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return failure(messageId, null, error);
        }
    }

    private static String validate(String to, String summary, String message) {
        if (StringUtils.isBlank(to) || StringUtils.isBlank(summary) || StringUtils.isBlank(message)) {
            return "to、summary、message 均必填";
        }
        if (to.length() > MAX_TO_CHARS) {
            return "to 长度不能超过 " + MAX_TO_CHARS;
        }
        if (summary.length() > MAX_SUMMARY_CHARS) {
            return "summary 长度不能超过 " + MAX_SUMMARY_CHARS;
        }
        if (message.length() > MAX_MESSAGE_CHARS) {
            return "message 长度不能超过 " + MAX_MESSAGE_CHARS;
        }
        return null;
    }

    private ResolvedTarget resolveTarget(AgentContext agentContext, String to) {
        Optional<RuntimeBackgroundTask> latest =
                agentContext.requireBackgroundTasks().findLatestByAgentId(to);
        if (latest.isPresent()) {
            RuntimeBackgroundTask task = latest.get();
            return new ResolvedTarget(task.getAgentId(), task);
        }
        return new ResolvedTarget(to, null);
    }

    private Object injectRunning(AgentContext agentContext,
                                 String sessionId,
                                 String messageId,
                                 ResolvedTarget target,
                                 String message,
                                 String summary) {
        String merged = mergeQueuedGuidance(agentContext, sessionId, target.agentId,
                "[" + summary + "] " + message);
        PendingInjectMessage inject = PendingInjectMessage.builder()
                .text(merged)
                .source(PendingInjectMessage.SOURCE_COORDINATOR)
                .createdAtMs(System.currentTimeMillis())
                .build();
        int queued = SessionAgentMailboxHub.offer(sessionId, target.agentId, inject);
        if (queued == SessionAgentMailboxHub.MAILBOX_CLOSED) {
            if (isBackgroundRunning(agentContext, target)) {
                return failure(messageId, target.agentId,
                        "目标子 Agent 正在启动或收尾，邮箱暂不可用，请稍后重试。");
            }
            return resumeStopped(agentContext, messageId, target, message, summary);
        }
        if (queued < 0) {
            return failure(messageId, target.agentId, "目标子 Agent 邮箱已满，指导未投递。");
        }
        if (!SessionAgentMailboxHub.isActive(sessionId, target.agentId)) {
            SessionAgentMailboxHub.withdraw(sessionId, target.agentId, inject);
            return resumeStopped(agentContext, messageId, target, message, summary);
        }
        return success(messageId, target.agentId, "queued",
                queuedMessage(target.agentId), target.agentId,
                childSessionIdOf(target.task), childRequestIdOf(target.task));
    }

    private Object injectWaiting(AgentContext agentContext,
                                 String messageId,
                                 ResolvedTarget target,
                                 String message,
                                 String summary) {
        String childSessionId = StringUtils.defaultIfBlank(
                target.task == null ? null : target.task.getChildSessionId(),
                SubAgentContextFactory.newChildSessionId(target.agentId));
        SessionInboxPort inbox = agentContext.sessionInboxPort();
        if (inbox == null) {
            return failure(messageId, target.agentId,
                    "目标正在等待后台任务，但 Session Inbox 未装配，消息无法持久投递。");
        }
        String text = mergeQueuedGuidance(agentContext, agentContext.getSessionId(),
                target.agentId, "[" + summary + "] " + message);
        SessionInboxItem queued = inbox.offer(SessionInboxItem.builder()
                .sessionId(childSessionId)
                .kind(SessionInboxItem.KIND_USER_MESSAGE)
                .visibility(SessionInboxItem.VISIBILITY_MODEL_ONLY)
                .state(SessionInboxItem.STATE_PENDING)
                .idempotencyKey("coordinator:" + UUID.randomUUID())
                .payloadJson(SessionInboxPayloads.userMessage(text))
                .sourceRunId(agentContext.getRequestId())
                .build());
        if (queued == null) {
            return failure(messageId, target.agentId, "消息写入 Session Inbox 失败。");
        }
        BackgroundTaskWakePort wakePort = agentContext.getRuntimeDependencies() == null
                ? null
                : agentContext.getRuntimeDependencies().getOptionalBackgroundTaskWakePort();
        if (wakePort != null) {
            try {
                wakePort.onInboxChanged(childSessionId);
            } catch (Exception e) {
                log.warn("SendMessage waiting wake failed agentId={}", target.agentId, e);
            }
        }
        return success(messageId, target.agentId, "resumed_background",
                queuedMessage(target.agentId), target.agentId,
                childSessionId, childRequestIdOf(target.task));
    }

    private Object resumeStopped(AgentContext agentContext,
                                 String messageId,
                                 ResolvedTarget target,
                                 String message,
                                 String summary) {
        SubAgentRunner subAgentRunner = agentContext.subAgentRunner();
        if (subAgentRunner == null) {
            return failure(messageId, target.agentId, "无法唤醒子 Agent：SubAgentRunner 未注入。");
        }
        String childSessionId = SubAgentContextFactory.newChildSessionId(target.agentId);
        SubAgentSessionPort sessionPort = agentContext.getRuntimeDependencies() == null
                ? null : agentContext.getRuntimeDependencies().getOptionalSubAgentSessionPort();
        try {
            if (target.task == null && (sessionPort == null || !sessionPort.exists(childSessionId))) {
                return failure(messageId, target.agentId,
                        "目标子 Agent 从未成功创建，无法唤醒；请重新调用 Agent。");
            }
            if (!subAgentRunner.hasPersistedMemory(childSessionId)) {
                return failure(messageId, target.agentId,
                        "目标子 Agent 已创建，但没有可恢复工作记忆，无法续跑；请重新调用 Agent。");
            }
        } catch (RuntimeException e) {
            log.warn("SendMessage working memory lookup failed agentId={}", target.agentId, e);
            return failure(messageId, target.agentId,
                    "目标子 Agent 的工作记忆读取失败，请稍后重试；不要把读取异常当成记忆不存在。");
        }
        String parentToolUseId = null;
        if (agentContext.getCurrentToolArtifactSource() != null) {
            parentToolUseId = StringUtils.trimToNull(
                    agentContext.getCurrentToolArtifactSource().getToolCallId());
        }
        String type = target.task == null ? null : target.task.getAgentType();
        // 排队指导（HTTP guidance 入口）在唤醒时合并为一轮，不丢失不乱序。
        String wakeMessage = mergeQueuedGuidance(agentContext, agentContext.getSessionId(),
                target.agentId, message);
        ToolResultPayload launched = subAgentRunner.start(
                agentContext,
                summary,
                wakeMessage,
                type,
                target.agentId,
                parentToolUseId,
                TaskToolNames.SEND_MESSAGE);
        if (Boolean.TRUE.equals(launched.getFailed())) {
            return failure(messageId, target.agentId,
                    StringUtils.defaultIfBlank(launched.getErrorMsg(), "后台唤醒失败"));
        }
        Map<?, ?> data = launched.getLlmData() instanceof Map<?, ?> map ? map : Map.of();
        if (!AgentOutputFormatter.STATUS_ASYNC_LAUNCHED.equals(StringUtils.defaultString(
                data.get("status") == null ? null : String.valueOf(data.get("status"))))) {
            return failure(messageId, target.agentId, "后台唤醒失败");
        }
        String taskId = StringUtils.firstNonBlank(
                text(data.get("backgroundTaskId")), text(data.get("agentId")), target.agentId);
        String previousStatus = target.task == null
                ? "unknown"
                : StringUtils.defaultIfBlank(target.task.getStatus(), "unknown");
        // 唤醒记新轮次并沿用上一轮审批：不新建审批交互，旧报告保持不变。
        int runNo = recordWake(agentContext, target, type, wakeMessage,
                launched.getChildSessionId(), launched.getChildRequestId());
        Map<String, Object> extra = new LinkedHashMap<>();
        if (runNo > 0) {
            extra.put("runNo", runNo);
            extra.put("approvalReuseFromRunNo", runNo > 1 ? runNo - 1 : null);
        }
        return success(messageId, target.agentId, "resumed_background",
                resumedMessage(target.agentId, previousStatus), taskId,
                launched.getChildSessionId(), launched.getChildRequestId(), extra);
    }

    private static ISubagentLedgerRepository ledgerOf(AgentContext agentContext) {
        return agentContext == null || agentContext.getRuntimeDependencies() == null
                ? null
                : agentContext.getRuntimeDependencies().getOptionalSubagentLedgerRepository();
    }

    /** 消费排队指导并与本条合并；账本不可用时原样返回，不阻断投递。 */
    private static String mergeQueuedGuidance(AgentContext agentContext, String parentSessionId,
                                              String targetAgentId, String text) {
        ISubagentLedgerRepository ledger = ledgerOf(agentContext);
        if (ledger == null || StringUtils.isBlank(parentSessionId)) {
            return text;
        }
        try {
            String drained = ledger.drainMergedGuidance(parentSessionId, targetAgentId);
            return StringUtils.isBlank(drained) ? text : drained + "\n" + text;
        } catch (RuntimeException e) {
            log.warn("drain queued guidance failed agentId={}", targetAgentId, e);
            return text;
        }
    }

    private static int recordWake(AgentContext agentContext, ResolvedTarget target, String type,
                                  String wakeMessage, String childSessionId, String childRequestId) {
        ISubagentLedgerRepository ledger = ledgerOf(agentContext);
        if (ledger == null) {
            return 0;
        }
        try {
            return ledger.wakeSpawn(agentContext.getUserId(),
                    SubAgentOwnershipResolver.currentAgentId(agentContext),
                    target.agentId, agentContext.getSessionId(),
                    StringUtils.defaultIfBlank(childSessionId,
                            SubAgentContextFactory.newChildSessionId(target.agentId)),
                    agentContext.getRequestId(), childRequestId, type, wakeMessage);
        } catch (RuntimeException e) {
            log.warn("record wake spawn failed agentId={}", target.agentId, e);
            return 0;
        }
    }

    private static boolean isBackgroundRunning(AgentContext agentContext, ResolvedTarget target) {
        if (target.task != null) {
            return RuntimeBackgroundTask.STATUS_RUNNING.equals(target.task.getStatus());
        }
        if (StringUtils.isBlank(target.agentId)) {
            return false;
        }
        for (RuntimeBackgroundTask task : agentContext.requireBackgroundTasks().listRunning()) {
            if (target.agentId.equals(task.getAgentId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWaitingBackground(ResolvedTarget target) {
        return target != null && target.task != null
                && RuntimeBackgroundTask.STATUS_RUNNING.equals(target.task.getStatus())
                && RuntimeBackgroundTask.PHASE_WAITING_BACKGROUND.equals(target.task.getPhase());
    }

    private static ToolResultPayload success(String messageId,
                                             String agentId,
                                             String delivery,
                                             String message,
                                             String taskId) {
        return success(messageId, agentId, delivery, message, taskId, null, null);
    }

    private static ToolResultPayload success(String messageId,
                                             String agentId,
                                             String delivery,
                                             String message,
                                             String taskId,
                                             String childSessionId,
                                             String childRequestId) {
        return success(messageId, agentId, delivery, message, taskId,
                childSessionId, childRequestId, null);
    }

    private static ToolResultPayload success(String messageId,
                                             String agentId,
                                             String delivery,
                                             String message,
                                             String taskId,
                                             String childSessionId,
                                             String childRequestId,
                                             Map<String, Object> extra) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "success");
        data.put("messageId", messageId);
        if (StringUtils.isNotBlank(agentId)) {
            data.put("agentId", agentId);
        }
        data.put("delivery", delivery);
        data.put("message", message);
        if (StringUtils.isNotBlank(taskId)) {
            data.put("taskId", taskId);
        }
        if (extra != null) {
            data.putAll(extra);
        }
        return ToolResultPayload.builder()
                .llmData(data)
                .childSessionId(StringUtils.trimToNull(childSessionId))
                .childRequestId(StringUtils.trimToNull(childRequestId))
                .failed(Boolean.FALSE)
                .build();
    }

    private static ToolResultPayload failure(String messageId, String agentId, String error) {
        String resolvedError = StringUtils.defaultIfBlank(error, "send_message 失败");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "failed");
        data.put("messageId", messageId);
        if (StringUtils.isNotBlank(agentId)) {
            data.put("agentId", agentId);
        }
        data.put("error", resolvedError);
        data.put("message", resolvedError);
        return ToolResultPayload.failureFrom(resolvedError, data);
    }

    private static String queuedMessage(String agentId) {
        return "Message queued for delivery to " + StringUtils.defaultString(agentId)
                + " at its next tool round.";
    }

    private static String resumedMessage(String agentId, String previousStatus) {
        return "Agent \"" + StringUtils.defaultString(agentId) + "\" was stopped ("
                + StringUtils.defaultString(previousStatus)
                + "); resumed it in the background with your message. You'll be notified when it finishes.";
    }

    private static String childSessionIdOf(RuntimeBackgroundTask task) {
        return task == null ? null : task.getChildSessionId();
    }

    private static String childRequestIdOf(RuntimeBackgroundTask task) {
        return task == null ? null : task.getChildRequestId();
    }

    private static String newMessageId() {
        return "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private record ResolvedTarget(String agentId, RuntimeBackgroundTask task) {
    }
}
