package org.wwz.ai.domain.agent.runtime.tool.common.planmode;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.cancel.PendingInjectMessage;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentOwnershipResolver;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.adapter.port.SubAgentSessionPort;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionAgentMailboxHub;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 主 Agent → 子 Agent：运行中注入 mailbox；已结束则后台续跑。
 */
@Slf4j
public class SendMessageTool implements BaseTool {

    @Override
    public String getName() {
        return TaskToolNames.SEND_MESSAGE;
    }

    @Override
    public String getDescription() {
        return "向后台子 Agent 发送消息。"
                + " to 填 agentId。"
                + " 目标仍在运行或邮箱仍活跃时注入指导，不新开任务。"
                + " 目标已 completed/failed/stopped 时后台唤醒（同一 agentId），完成结果会自动回传。";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> to = new LinkedHashMap<>();
        to.put("type", "string");
        to.put("description", "目标子 Agent 的 agentId");

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "string");
        message.put("description", "指导内容，子 Agent 下一步会看到");

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("type", "string");
        summary.put("description", "可选，5-10 字摘要（展示用）");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("to", to);
        properties.put("message", message);
        properties.put("summary", summary);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("to", "message"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext agentContext) {
        try {
            Map<String, Object> params = ToolArgs.map(input);
            String to = ToolArgs.str(params.get("to"));
            String message = ToolArgs.str(params.get("message"));
            String summary = ToolArgs.str(params.get("summary"));
            if (StringUtils.isBlank(to) || StringUtils.isBlank(message)) {
                return ToolResultPayload.failure(
                        "SendMessage 失败：to 与 message 必填",
                        "SendMessage 失败：to 与 message 必填",
                        null,
                        "missing fields");
            }

            String sessionId = StringUtils.defaultIfBlank(agentContext.getSessionId(), agentContext.getRequestId());
            ResolvedTarget target = resolveTarget(agentContext, to);
            if (target == null || StringUtils.isBlank(target.agentId)) {
                return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                        "ok", false,
                        "to", to,
                        "message", "无法解析目标 agentId。请使用后台 Agent 回执里给出的 agentId。",
                        "hint", "Agent(run_in_background=true) 后使用返回的 agentId"
                ));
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
                        : "请先唤醒/联系直接父 Agent " + owningParent
                                + "，再由父 Agent 转发。";
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("ok", false);
                fields.put("to", to);
                fields.put("agentId", target.agentId);
                fields.put("callerAgentId", callerAgentId);
                fields.put("owningParentAgentId", owningParent);
                fields.put("hint", hint);
                return ToolResultPayload.failure(
                        "SendMessage 失败：agentId=" + target.agentId + " 不是你的直接子 Agent。" + hint,
                        "SendMessage 失败：agentId=" + target.agentId + " 不是你的直接子 Agent。" + hint,
                        null,
                        "not_owned");
            }

            if (isWaitingBackground(target)) {
                return injectWaiting(agentContext, to, target, message, summary);
            }
            if (SessionAgentMailboxHub.isActive(sessionId, target.agentId)
                    || isBackgroundRunning(agentContext, target)) {
                return injectRunning(agentContext, sessionId, to, target, message, summary);
            }
            return resumeStopped(agentContext, to, target, message, summary);
        } catch (Exception e) {
            log.warn("SendMessage failed", e);
            String msg = "SendMessage 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return ToolResultPayload.failureFrom(msg, null);
        }
    }

    private ResolvedTarget resolveTarget(AgentContext agentContext, String to) {
        // 模型侧只有 agentId 一种句柄：先在本会话的后台任务里找该子 Agent 最近一次运行，
        // 取不到就直接当 agentId 用（mailbox 可能仍 active，或该子 Agent 从未落过后台任务）。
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
                                 String to,
                                 ResolvedTarget target,
                                 String message,
                                 String summary) {
        PendingInjectMessage inject = PendingInjectMessage.builder()
                .text(StringUtils.isNotBlank(summary)
                        ? ("[" + summary + "] " + message)
                        : message)
                .source(PendingInjectMessage.SOURCE_COORDINATOR)
                .createdAtMs(System.currentTimeMillis())
                .build();
        int queued = SessionAgentMailboxHub.offer(sessionId, target.agentId, inject);
        if (queued == SessionAgentMailboxHub.MAILBOX_CLOSED) {
            // isActive 检查后邮箱被并发关闭：仍在跑说明处于启动/收尾窗口，显式报错让模型稍后重试；
            // 已结束则回退为后台唤醒，消息不会静默丢失。
            if (isBackgroundRunning(agentContext, target)) {
                return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                        "ok", false,
                        "to", to,
                        "agentId", target.agentId,
                        "message", "目标子 Agent 正在启动或收尾，邮箱暂不可用，请稍后重试。"
                ));
            }
            return resumeStopped(agentContext, to, target, message, summary);
        }
        if (queued < 0) {
            return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                    "ok", false,
                    "to", to,
                    "agentId", target.agentId,
                    "message", "目标子 Agent 邮箱已满，指导未投递。"
            ));
        }
        if (!SessionAgentMailboxHub.isActive(sessionId, target.agentId)) {
            // 投递与子 Agent 收尾并发：邮箱已关闭时队列会被清空，消息不可能被消费。
            // 撤回这条消息并回退为后台续跑，避免「返回成功但消息静默丢失」。
            SessionAgentMailboxHub.withdraw(sessionId, target.agentId, inject);
            return resumeStopped(agentContext, to, target, message, summary);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ok", true);
        fields.put("to", to);
        fields.put("agentId", target.agentId);
        fields.put("queued", queued);
        fields.put("message", "已投递指导，子 Agent 下一步可见。");
        return ToolResultPayload.okData(TaskToolNames.SEND_MESSAGE, fields);
    }

    /**
     * WAITING 没有活动线程/邮箱，不能写内存 mailbox；消息必须落 Session Inbox，
     * 再唤醒同一个 childSessionId 的逻辑任务继续跑。
     */
    private Object injectWaiting(AgentContext agentContext,
                                 String to,
                                 ResolvedTarget target,
                                 String message,
                                 String summary) {
        String childSessionId = StringUtils.defaultIfBlank(
                target.task == null ? null : target.task.getChildSessionId(),
                SubAgentContextFactory.newChildSessionId(target.agentId));
        SessionInboxPort inbox = agentContext.sessionInboxPort();
        if (inbox == null) {
            return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                    "ok", false,
                    "to", to,
                    "agentId", target.agentId,
                    "message", "目标正在等待后台任务，但 Session Inbox 未装配，消息无法持久投递。"
            ));
        }
        String text = StringUtils.isNotBlank(summary)
                ? ("[" + summary + "] " + message)
                : message;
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
            return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                    "ok", false,
                    "to", to,
                    "agentId", target.agentId,
                    "message", "消息写入 Session Inbox 失败。"
            ));
        }
        boolean wakeScheduled = false;
        BackgroundTaskWakePort wakePort = agentContext.getRuntimeDependencies() == null
                ? null
                : agentContext.getRuntimeDependencies().getOptionalBackgroundTaskWakePort();
        if (wakePort != null) {
            try {
                wakeScheduled = wakePort.onInboxChanged(childSessionId);
            } catch (Exception e) {
                log.warn("SendMessage waiting wake failed agentId={}", target.agentId, e);
            }
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ok", true);
        fields.put("to", to);
        fields.put("agentId", target.agentId);
        fields.put("phase", RuntimeBackgroundTask.PHASE_WAITING_BACKGROUND);
        fields.put("wakeScheduled", wakeScheduled);
        fields.put("message", "目标正在等待后台任务，消息已持久入队；完成后会在同一逻辑任务中处理。");
        return ToolResultPayload.okData(TaskToolNames.SEND_MESSAGE, fields);
    }

    private Object resumeStopped(AgentContext agentContext, String to, ResolvedTarget target,
                                 String message, String summary) {
        SubAgentRunner subAgentRunner = agentContext.subAgentRunner();
        ActiveAgentRunRegistry activeAgentRunRegistry = agentContext.activeAgentRunRegistry();
        if (subAgentRunner == null) {
            return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                    "ok", false,
                    "to", to,
                    "agentId", target.agentId,
                    "message", "无法唤醒子 Agent：SubAgentRunner 未注入。"
            ));
        }
        String childSessionId = SubAgentContextFactory.newChildSessionId(target.agentId);
        SubAgentSessionPort sessionPort = agentContext.getRuntimeDependencies() == null
                ? null : agentContext.getRuntimeDependencies().getOptionalSubAgentSessionPort();
        try {
            if (target.task == null && (sessionPort == null || !sessionPort.exists(childSessionId))) {
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("ok", false);
                fields.put("to", to);
                fields.put("agentId", target.agentId);
                fields.put("errorCode", "AGENT_NOT_CREATED");
                fields.put("message", "目标子 Agent 从未成功创建，无法唤醒；请重新调用 Agent。");
                return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, fields);
            }
            if (!subAgentRunner.hasPersistedMemory(childSessionId)) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("ok", false);
            fields.put("to", to);
            fields.put("agentId", target.agentId);
            fields.put("errorCode", "MEMORY_NOT_FOUND");
            fields.put("message", "目标子 Agent 已创建，但没有可恢复工作记忆，无法续跑；请重新调用 Agent。");
            return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, fields);
            }
        } catch (RuntimeException e) {
            log.warn("SendMessage working memory lookup failed agentId={}", target.agentId, e);
            return ToolResultPayload.softFailData(TaskToolNames.SEND_MESSAGE, Map.of(
                    "ok", false,
                    "to", to,
                    "agentId", target.agentId,
                    "errorCode", "MEMORY_LOOKUP_FAILED",
                    "message", "目标子 Agent 的工作记忆读取失败，请稍后重试；不要把读取异常当成记忆不存在。"
            ));
        }
        String description = StringUtils.isNotBlank(summary)
                ? summary
                : "resume-" + target.agentId;
        String parentToolUseId = null;
        if (agentContext.getCurrentToolArtifactSource() != null) {
            parentToolUseId = StringUtils.trimToNull(
                    agentContext.getCurrentToolArtifactSource().getToolCallId());
        }
        String type = target.task == null ? null : target.task.getAgentType();
        return BackgroundSubAgentExecutor.submit(
                agentContext,
                subAgentRunner,
                activeAgentRunRegistry,
                description,
                message,
                type,
                target.agentId,
                parentToolUseId,
                TaskToolNames.SEND_MESSAGE);
    }

    private boolean isBackgroundRunning(AgentContext agentContext, ResolvedTarget target) {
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

    private record ResolvedTarget(String agentId, RuntimeBackgroundTask task) {
    }

}
