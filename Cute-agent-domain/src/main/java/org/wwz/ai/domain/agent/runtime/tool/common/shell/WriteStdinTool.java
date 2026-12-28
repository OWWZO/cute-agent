package org.wwz.ai.domain.agent.runtime.tool.common.shell;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentOwnershipResolver;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.RemoteHttpShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellInputRequest;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionException;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionIds;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionResult;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellToolSupport;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 对已有 shell 会话轮询、写入 stdin 或继续发送命令。
 */
@Slf4j
@RequiredArgsConstructor
public class WriteStdinTool implements BaseTool {

    public static final String TOOL_NAME = "write_stdin";

    private final SkillRuntimeOptions skillRuntimeOptions;
    private final ShellSessionBackend backend = new RemoteHttpShellSessionBackend();

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(60_000L, 90_000L, true))
                .cancellation(ToolCancellationPolicy.unsupported())
                .outputSchema(ToolOutputSchemas.writeStdin())
                .build();
    }

    @Override
    public String getDescription() {
        return "操作已有 shell 会话：chars 为空时只轮询增量输出；chars 非空时写入 stdin 后继续观察。"
                + "tty 会话在 idle 状态下收到非空 chars 会作为一条新命令执行；"
                + "在 running_command 状态下非空 chars 是当前前台进程的 stdin，不会变成新命令。"
                + "command_id 可选，默认操作当前最新命令；cursor 可选，用于重试同一段增量输出。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> sessionId = new LinkedHashMap<>();
        sessionId.put("type", "string");
        sessionId.put("description", "exec_command 返回的 session_id");
        Map<String, Object> commandId = new LinkedHashMap<>();
        commandId.put("type", "string");
        commandId.put("description", "可选；要操作的逻辑命令 ID，默认当前最新命令");
        Map<String, Object> chars = new LinkedHashMap<>();
        chars.put("type", "string");
        chars.put("description", "要写入的字符；空字符串表示只轮询");
        Map<String, Object> yield = new LinkedHashMap<>();
        yield.put("type", "integer");
        yield.put("description", "最多等待毫秒数，默认 30000，范围 250-30000");
        Map<String, Object> maxOutput = new LinkedHashMap<>();
        maxOutput.put("type", "integer");
        maxOutput.put("description", "本次返回的最大输出 token 数，默认 10000");
        Map<String, Object> cursor = new LinkedHashMap<>();
        cursor.put("type", "integer");
        cursor.put("description", "可选；上次返回的 cursor，用于只取之后的增量");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("session_id", sessionId);
        properties.put("command_id", commandId);
        properties.put("chars", chars);
        properties.put("yield_time_ms", yield);
        properties.put("max_output_tokens", maxOutput);
        properties.put("cursor", cursor);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of(ToolCallIntentSchema.FIELD, "session_id"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            if (!(input instanceof Map<?, ?> raw)) {
                return ToolResultPayload.failureFrom("write_stdin 参数必须是对象", null);
            }
            String sessionId = StringUtils.trimToEmpty(
                    raw.get("session_id") == null ? null : String.valueOf(raw.get("session_id")));
            if (sessionId.isBlank()) {
                return ToolResultPayload.failureFrom("session_id 必填", null);
            }
            sessionId = ShellSessionIds.requireValid(sessionId);
            if (context == null || context.getRuntimeDependencies() == null) {
                return ToolResultPayload.failureFrom("AgentContext 未就绪", null);
            }
            ShellInputRequest request = ShellInputRequest.builder()
                    .sessionId(sessionId)
                    .ownerKey(ShellToolSupport.requireOwner(context))
                    .scopeId(context.fileScopeId())
                    .commandId(raw.get("command_id") == null
                            ? null : String.valueOf(raw.get("command_id")))
                    .chars(StringUtils.defaultString(
                            raw.get("chars") == null ? null : String.valueOf(raw.get("chars"))))
                    .yieldTimeMs(ShellToolSupport.resolveYield(raw.get("yield_time_ms"), 30000))
                    .maxOutputTokens(ShellToolSupport.maxOutputTokens(
                            raw.get("max_output_tokens"), skillRuntimeOptions))
                    .cursor(integerValue(raw.get("cursor")))
                    .build();
            ShellSessionResult result = backend.input(request, context);
            updateBackgroundTask(context, sessionId,
                    StringUtils.trimToEmpty(request.getChars()), result);
            return ToolResultPayload.fromData(
                    ShellToolSupport.resultData(TOOL_NAME, result));
        } catch (ShellSessionException e) {
            if ("SHELL_SESSION_NOT_FOUND".equals(e.getErrorCode())) {
                if (input instanceof Map<?, ?> rawInput) {
                    markLost(context, sessionId(rawInput.get("session_id")));
                }
            }
            return ToolResultPayload.failureFrom("write_stdin 失败: " + e.getMessage(), null);
        } catch (Exception e) {
            log.warn("write_stdin failed error={}", e.getClass().getSimpleName());
            return ToolResultPayload.failureFrom(
                    "write_stdin 失败: " + e.getMessage(), null);
        }
    }

    private void markLost(AgentContext context, String sessionId) {
        if (context == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        context.requireBackgroundTasks().fail(sessionId, "shell session lost after restart");
    }

    private static String sessionId(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private void updateBackgroundTask(AgentContext context, String sessionId,
                                      String chars, ShellSessionResult result) {
        if (!result.isFinished()) {
            // input yield 到期命令转后台（典型：tty 首条短命令后第二条长命令）：
            // 此前只在 exec_command 注册，write_stdin 不注册则 completion
            // 到达时任务不存在、通知被丢。已在跑的任务不重复注册，避免
            // 重置 startedAt / 复活已结算任务。
            RuntimeBackgroundTaskRegistry registry = context.requireBackgroundTasks();
            Optional<RuntimeBackgroundTask> existing = registry.get(sessionId);
            if (existing.isEmpty()
                    || !RuntimeBackgroundTask.STATUS_RUNNING.equals(existing.get().getStatus())) {
                registry.registerShellSession(
                        sessionId,
                        StringUtils.defaultIfBlank(chars, "shell session " + sessionId),
                        context.getSessionId(),
                        context.getRequestId(),
                        context.getCurrentToolArtifactSource() == null
                                ? null : context.getCurrentToolArtifactSource().getToolCallId(),
                        SubAgentOwnershipResolver.currentAgentId(context),
                        StringUtils.defaultIfBlank(context.getRootSessionId(), context.getSessionId()),
                        context.getDelegationDepth());
            }
            return;
        }
        RuntimeBackgroundTaskRegistry registry = context.requireBackgroundTasks();
        Optional<RuntimeBackgroundTask> task = registry.get(sessionId);
        if (task.isEmpty()) {
            return;
        }
        if ("terminated".equals(result.getStatus())) {
            registry.stop(sessionId);
        } else if ("lost".equals(result.getStatus())) {
            registry.fail(sessionId, "shell session lost");
        } else if (result.isTimedOut()) {
            registry.fail(sessionId, "shell command timed out");
        } else {
            Integer exitCode = result.getExitCode() != null
                    ? result.getExitCode() : result.getCommandExitCode();
            if (exitCode == null) {
                // 退出码未知 = 结果不可知，不能按完成结算。
                registry.fail(sessionId, "shell command exit code missing");
            } else {
                // 非零退出码是命令的业务结果：后台任务按完成结算，
                // 退出码附在输出尾部，模型通知里仍能看到它。
                String content = StringUtils.defaultString(result.getOutput());
                if (exitCode != 0) {
                    content = content + "\n[exit_code: " + exitCode + "]";
                }
                registry.complete(sessionId, SubAgentResult.builder()
                        .status(SubAgentResult.STATUS_COMPLETED)
                        .content(content)
                        .build());
            }
        }
    }

    private static Integer integerValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
