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
 * 只能停止自己的直接子 Agent；模型面只使用 task_id。
 */
@Slf4j
public class TaskStopTool implements BaseTool {

    @Override
    public String getName() {
        return TaskToolNames.TASK_STOP;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SESSION, true, true, true).toBuilder()
                // 旧调用方仍传 agent_id；模型面只暴露 task_id。
                .aliases(Map.of("agent_id", "task_id"))
                .outputSchema(ToolOutputSchemas.taskStop())
                .build();
    }

    @Override
    public String getDescription() {
        return """

                - Stops a running background task by its ID
                - Takes a task_id parameter identifying the task to stop
                - Returns a success or failure status
                - Use this tool when you need to terminate a long-running task
                """;
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> taskId = new LinkedHashMap<>();
        taskId.put("type", "string");
        taskId.put("description", "The ID of the background task to stop");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("task_id", taskId);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("task_id"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            Map<String, Object> params = ToolArgs.map(input);
            // 仅内部兼容旧参数；模型 schema 只暴露 task_id。
            String requestedTaskId = StringUtils.firstNonBlank(
                    ToolArgs.str(params.get("task_id")),
                    ToolArgs.str(params.get("agent_id")));
            if (StringUtils.isBlank(requestedTaskId)) {
                return ToolResultPayload.failure(
                        "TaskStop 失败：task_id 必填",
                        "TaskStop 失败：task_id 必填",
                        null,
                        "missing task_id");
            }
            Optional<RuntimeBackgroundTask> existing = resolveTask(context, requestedTaskId);
            if (existing.isEmpty()) {
                String message = "TaskStop 失败：没有 task_id=" + requestedTaskId + " 的后台子 Agent";
                return ToolResultPayload.failure(message, message, null, "not_found");
            }
            RuntimeBackgroundTask before = existing.get();
            String targetAgentId = StringUtils.defaultIfBlank(before.getAgentId(), requestedTaskId);
            if (!SubAgentOwnershipResolver.ownsDirectChild(context, before, targetAgentId)
                    && !SubAgentOwnershipResolver.ownsLegacyChild(context, before, targetAgentId)) {
                String owningParent = SubAgentOwnershipResolver.findOwningParentAgentId(
                        context, before, targetAgentId);
                String hint = StringUtils.isBlank(owningParent)
                        ? "请先唤醒/联系派发该 Agent 的父 Agent，再由父 Agent 停止。"
                        : "请先唤醒/联系直接父 Agent " + owningParent + "，再由父 Agent 停止。";
                String message = "TaskStop 失败：agentId=" + targetAgentId + " 不是你的直接子 Agent。" + hint;
                return ToolResultPayload.failure(message, message, null, "not_owned");
            }
            if (!RuntimeBackgroundTask.STATUS_RUNNING.equals(before.getStatus())) {
                String message = "TaskStop 失败：该子 Agent 非 running 状态（" + before.getStatus() + "）";
                return ToolResultPayload.failure(message, message, null, "not_running");
            }
            Optional<RuntimeBackgroundTask> stopResult =
                    context.requireBackgroundTasks().stop(before.getId());
            if (stopResult.isEmpty()) {
                String message = "TaskStop 失败：task_id=" + requestedTaskId + " 的任务已不存在（可能已被并发清理）";
                return ToolResultPayload.failure(message, message, null, "not_found");
            }
            RuntimeBackgroundTask stopped = stopResult.get();
            RunCanceller canceller = context.getRuntimeDependencies() == null
                    ? null
                    : context.getRuntimeDependencies().getOptionalRunCanceller();
            if (canceller != null) {
                canceller.cancel(CancelRequest.builder()
                        .scope(CancelScope.AGENT)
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
            fields.put("task_id", targetAgentId);
            fields.put("task_type", taskType);
            if (command != null) {
                fields.put("command", command);
            }
            return ToolResultPayload.fromData(fields);
        } catch (Exception e) {
            log.warn("TaskStop failed", e);
            String msg = "TaskStop 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return ToolResultPayload.failureFrom(msg, null);
        }
    }

    private static Optional<RuntimeBackgroundTask> resolveTask(AgentContext context, String taskId) {
        Optional<RuntimeBackgroundTask> direct = context.requireBackgroundTasks().get(taskId)
                .filter(task -> StringUtils.isNotBlank(task.getAgentId()));
        if (direct.isPresent()) {
            return direct;
        }
        return context.requireBackgroundTasks().findLatestByAgentId(taskId);
    }
}
