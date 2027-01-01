package org.wwz.ai.domain.agent.runtime.tool.common.planmode;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.CancelReason;
import org.wwz.ai.domain.agent.runtime.cancel.CancelRequest;
import org.wwz.ai.domain.agent.runtime.cancel.CancelScope;
import org.wwz.ai.domain.agent.runtime.cancel.RunCanceller;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentOwnershipResolver;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.RemoteHttpShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellInputRequest;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionException;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellToolSupport;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 停止后台运行任务。操作 RuntimeBackgroundTaskRegistry，不是 Todo 列表。
 * 只能停止自己的直接子 Agent，并整树级联停止其后代；模型面按 agent_id 定位。
 */
@Slf4j
public class TaskStopTool implements BaseTool {

    private final ShellSessionBackend shellSessionBackend = new RemoteHttpShellSessionBackend();

    @Override
    public String getName() {
        return TaskToolNames.TASK_STOP;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SESSION, true, true, true).toBuilder()
                .outputSchema(ToolOutputSchemas.taskStop())
                // 旧会话里模型学到的参数名是 task_id；别名归一化让它继续可用，
                // 新 schema 仍只暴露 agent_id / session_id。
                .aliases(Map.of("task_id", "agent_id"))
                .build();
    }

    @Override
    public String getDescription() {
        return """

                - Stops a running child Agent by its agentId, or a running shell session by its session_id
                - Provide exactly one of agent_id / session_id
                - Returns a success or failure status
                - Use this tool when you need to terminate a long-running child Agent or exec_command session
                """;
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> agentId = new LinkedHashMap<>();
        agentId.put("type", "string");
        agentId.put("description", "The agentId of the child Agent to stop");

        Map<String, Object> sessionId = new LinkedHashMap<>();
        sessionId.put("type", "string");
        sessionId.put("description", "The session_id returned by exec_command");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("agent_id", agentId);
        properties.put("session_id", sessionId);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("oneOf", List.of(
                Map.of("required", List.of("agent_id")),
                Map.of("required", List.of("session_id"))));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = ToolArgs.map(input);
            String legacyTaskId = ToolArgs.str(params.get("task_id"));
            if (StringUtils.isNotBlank(legacyTaskId)) {
                log.warn("task_stop task_id is deprecated; use agent_id instead. task_id={}", legacyTaskId);
            }
            String requestedAgentId = StringUtils.firstNonBlank(
                    ToolArgs.str(params.get("agent_id")), legacyTaskId);
            String requestedSessionId = ToolArgs.str(params.get("session_id"));
            boolean hasAgent = StringUtils.isNotBlank(requestedAgentId);
            boolean hasSession = StringUtils.isNotBlank(requestedSessionId);
            if (hasAgent == hasSession) {
                return ToolResultPayload.failure(
                        "task_stop 失败：agent_id 与 session_id 必须二选一",
                        "task_stop 失败：agent_id 与 session_id 必须二选一",
                        null,
                        "invalid arguments");
            }
            if (hasSession) {
                return stopShellSession(requestedSessionId, context);
            }
            Optional<RuntimeBackgroundTask> existing =
                    context.requireBackgroundTasks().findLatestByAgentId(requestedAgentId);
            if (existing.isEmpty()) {
                String message = "task_stop 失败：没有 agent_id=" + requestedAgentId + " 的后台子 Agent";
                return ToolResultPayload.failure(message, message, null, "not_found");
            }
            RuntimeBackgroundTask before = existing.get();
            String targetAgentId = StringUtils.defaultIfBlank(before.getAgentId(), requestedAgentId);
            if (!SubAgentOwnershipResolver.ownsDirectChild(context, before, targetAgentId)
                    && !SubAgentOwnershipResolver.ownsLegacyChild(context, before, targetAgentId)) {
                String owningParent = SubAgentOwnershipResolver.findOwningParentAgentId(
                        context, before, targetAgentId);
                String hint = StringUtils.isBlank(owningParent)
                        ? "请先唤醒/联系派发该 Agent 的父 Agent，再由父 Agent 停止。"
                        : "请先唤醒/联系直接父 Agent " + owningParent + "，再由父 Agent 停止。";
                String message = "task_stop 失败：agentId=" + targetAgentId + " 不是你的直接子 Agent。" + hint;
                return ToolResultPayload.failure(message, message, null, "not_owned");
            }
            if (!RuntimeBackgroundTask.STATUS_RUNNING.equals(before.getStatus())) {
                String message = "task_stop 失败：该子 Agent 非 running 状态（" + before.getStatus() + "）";
                return ToolResultPayload.failure(message, message, null, "not_running");
            }
            Optional<RuntimeBackgroundTask> stopResult =
                    context.requireBackgroundTasks().stopIfRunning(before.getId());
            if (stopResult.isEmpty()) {
                String message = "task_stop 失败：agentId=" + targetAgentId + " 的任务已不存在（可能已被并发清理）";
                return ToolResultPayload.failure(message, message, null, "not_found");
            }
            RuntimeBackgroundTask stopped = stopResult.get();
            // 整树取消：后代后台任务一并停止（ancestors 闭包定范围），
            // 不留孤儿任务继续运行；父与兄弟不受影响。
            java.util.List<String> descendantIds = descendantIds(context, targetAgentId);
            for (String descendantId : descendantIds) {
                context.requireBackgroundTasks().findLatestByAgentId(descendantId)
                        .filter(task -> RuntimeBackgroundTask.STATUS_RUNNING.equals(task.getStatus()))
                        .ifPresent(task -> context.requireBackgroundTasks().stopIfRunning(task.getId()));
            }
            RunCanceller canceller = context.getRuntimeDependencies() == null
                    ? null
                    : context.getRuntimeDependencies().getOptionalRunCanceller();
            if (canceller != null) {
                canceller.cancel(CancelRequest.builder()
                        .scope(CancelScope.SUBTREE)
                        .reason(CancelReason.TASK_STOP)
                        .sessionId(stopped.getChildSessionId())
                        .requestId(stopped.getChildRequestId())
                        .agentId(targetAgentId)
                        .taskId(stopped.getId())
                        .build());
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            String taskType = StringUtils.defaultIfBlank(
                    stopped.getType(), RuntimeBackgroundTask.TYPE_LOCAL_AGENT);
            String command = RuntimeBackgroundTask.TYPE_LOCAL_AGENT.equals(taskType)
                    ? null
                    : StringUtils.trimToNull(stopped.getCommand());
            fields.put("message", "Successfully stopped task: " + targetAgentId
                    + " (" + StringUtils.defaultIfBlank(command, taskType) + ")");
            fields.put("agentId", targetAgentId);
            fields.put("descendantAgentIds", descendantIds);
            fields.put("task_type", taskType);
            if (command != null) {
                fields.put("command", command);
            }
            return ToolResultPayload.fromData(fields);
        } catch (Exception e) {
            log.warn("TaskStop failed", e);
            String msg = "task_stop 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return ToolResultPayload.failureFrom(msg, null);
        }
    }

    private static java.util.List<String> descendantIds(AgentContext context, String agentId) {
        if (context.getRuntimeDependencies() == null
                || context.getRuntimeDependencies().getOptionalSubagentLedgerRepository() == null) {
            return java.util.List.of();
        }
        try {
            java.util.List<String> ids = context.getRuntimeDependencies()
                    .getOptionalSubagentLedgerRepository().descendantAgentIds(agentId);
            return ids == null ? java.util.List.of() : ids;
        } catch (RuntimeException e) {
            log.warn("descendant lookup failed agentId={}", agentId, e);
            return java.util.List.of();
        }
    }

    private Object stopShellSession(String sessionId, AgentContext context) {
        Optional<RuntimeBackgroundTask> existing =
                context.requireBackgroundTasks().get(sessionId);
        if (existing.isEmpty()) {
            String message = "task_stop 失败：没有 session_id=" + sessionId + " 的 shell 会话";
            return ToolResultPayload.failure(message, message, null, "not_found");
        }
        RuntimeBackgroundTask task = existing.get();
        if (!RuntimeBackgroundTask.TYPE_LOCAL_SHELL.equalsIgnoreCase(task.getType())) {
            String message = "task_stop 失败：session_id=" + sessionId + " 不是 shell 会话";
            return ToolResultPayload.failure(message, message, null, "not_shell");
        }
        if (StringUtils.isNotBlank(task.getParentSessionId())
                && !StringUtils.equals(task.getParentSessionId(), context.getSessionId())) {
            String message = "task_stop 失败：该 shell 会话不属于当前会话";
            return ToolResultPayload.failure(message, message, null, "not_owned");
        }
        if (!RuntimeBackgroundTask.STATUS_RUNNING.equals(task.getStatus())) {
            String message = "task_stop 失败：该 shell 会话非 running 状态（"
                    + task.getStatus() + "）";
            return ToolResultPayload.failure(message, message, null, "not_running");
        }
        try {
            shellSessionBackend.terminate(ShellInputRequest.builder()
                    .sessionId(sessionId)
                    .ownerKey(ShellToolSupport.requireOwner(context))
                    .scopeId(context.fileScopeId())
                    .reason("task_stop")
                    .build(), context);
        } catch (ShellSessionException e) {
            String message = "task_stop 失败：无法停止 shell 会话: " + e.getMessage();
            return ToolResultPayload.failure(message, message, null, e.getErrorCode());
        }
        context.requireBackgroundTasks().stop(sessionId);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("message", "Successfully stopped shell session: " + sessionId);
        fields.put("sessionId", sessionId);
        fields.put("task_type", RuntimeBackgroundTask.TYPE_LOCAL_SHELL);
        String command = StringUtils.trimToNull(task.getCommand());
        if (command != null) {
            fields.put("command", command);
        }
        return ToolResultPayload.fromData(fields);
    }
}
