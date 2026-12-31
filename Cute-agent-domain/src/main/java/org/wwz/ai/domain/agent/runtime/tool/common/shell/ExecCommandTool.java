package org.wwz.ai.domain.agent.runtime.tool.common.shell;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentOwnershipResolver;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.RemoteHttpShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionException;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionResult;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellStartRequest;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellToolSupport;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Codex 式 exec_command：启动后最多观察 yield_time_ms；未结束则返回 session_id。
 */
@Slf4j
@RequiredArgsConstructor
public class ExecCommandTool implements BaseTool {

    public static final String TOOL_NAME = "exec_command";

    private final SkillRuntimeOptions skillRuntimeOptions;
    private final SkillVirtualPaths skillVirtualPaths;
    private final ShellSessionBackend backend = new RemoteHttpShellSessionBackend();

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(120_000L, 600_000L, true))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "命令已转入后台会话"))
                .outputSchema(ToolOutputSchemas.execCommand())
                .build();
    }

    @Override
    public String getDescription() {
        return "在远端沙箱启动 shell 会话（Codex 式 Exec → Session → Write/Poll → Exit）。"
                + "先最多观察 yield_time_ms；若进程未结束则返回 session_id，"
                + "之后用 write_stdin 轮询输出、写入 stdin 或继续输入命令；用 task_stop 停止会话。"
                + "exec_command 总是创建新会话，不会复用已有会话。"
                + "cwd 契约：本工具 cwd 默认为 Home 根，裸文件名在 Home 根找，不在 workspace/ 下；workspace 下的文件写 workspace/ 前缀（如 workspace/<任务子目录>/report.md，不要写 workspace/workspace/...），或传 cwd=workspace。workspace_cd 只影响 workspace_* 工具，不影响本工具；skills/ 也在 Home 根下。"
                + "tty=true 时启动持久 shell（bash），可用 write_stdin 连续执行命令（cd、环境变量保留）；"
                + "tty=false 适合一次性构建、测试和需要 stdin 的脚本。"
                + "想并行执行多条命令时请开多个会话，不要往正在运行的前台命令里塞新命令。"
                + "用 Python/matplotlib 生成图表时与 code_execution 同一规范：数值轴上限至少为数据最大值 1.15 倍（ax.set_ylim(0, max(values) * 1.15)，横向条形对 xlim 同理），禁止手写小于最大值的上限把柱顶裁掉；柱顶必须标数值 bars = ax.bar(...); ax.bar_label(bars, padding=3)；figsize=(8, 5)、savefig dpi=150 且 bbox_inches='tight'、保存前 tight_layout()。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> command = new LinkedHashMap<>();
        command.put("type", "string");
        command.put("description", "要执行的 shell 命令");
        Map<String, Object> cwd = new LinkedHashMap<>();
        cwd.put("type", "string");
        cwd.put("description", "工作目录（Home 相对路径，如 workspace/projects/x），默认 Home 根");
        Map<String, Object> tty = new LinkedHashMap<>();
        tty.put("type", "boolean");
        tty.put("description", "true 启动持久交互 shell（bash）；false（默认）启动一次性命令会话");
        Map<String, Object> yield = new LinkedHashMap<>();
        yield.put("type", "integer");
        yield.put("description", "首次返回前最多观察的毫秒数，默认 10000，范围 250-30000");
        Map<String, Object> maxOutput = new LinkedHashMap<>();
        maxOutput.put("type", "integer");
        maxOutput.put("description", "本次返回的最大输出 token 数，默认 10000");
        Map<String, Object> timeout = new LinkedHashMap<>();
        timeout.put("type", "integer");
        timeout.put("description", "会话级最长运行秒数，默认取 exec_command 上限");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("command", command);
        properties.put("cwd", cwd);
        properties.put("tty", tty);
        properties.put("yield_time_ms", yield);
        properties.put("max_output_tokens", maxOutput);
        properties.put("timeout_sec", timeout);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of(ToolCallIntentSchema.FIELD, "command"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        try {
            if (!(input instanceof Map<?, ?> raw)) {
                return ToolResultPayload.failureFrom("exec_command 参数必须是对象", null);
            }
            String command = raw.get("command") == null
                    ? "" : String.valueOf(raw.get("command")).trim();
            if (command.isBlank()) {
                return ToolResultPayload.failureFrom("command 不能为空", null);
            }
            if (command.contains(".cute/") || command.contains(".cute\\")) {
                return ToolResultPayload.failureFrom(
                        ".cute/ 是本地观察目录，不会同步到沙箱；请用 workspace_read。", null);
            }
            if (context == null || context.getRuntimeDependencies() == null) {
                return ToolResultPayload.failureFrom("AgentContext 未就绪", null);
            }
            ShellStartRequest request = ShellStartRequest.builder()
                    .clientRequestId(UUID.randomUUID().toString())
                    .sessionId("sh_" + UUID.randomUUID().toString().replace("-", ""))
                    .ownerKey(ShellToolSupport.requireOwner(context))
                    .scopeId(context.fileScopeId())
                    .command(command)
                    .cwd(StringUtils.defaultIfBlank(
                            raw.get("cwd") == null ? null : String.valueOf(raw.get("cwd")), "."))
                    .workspaceRoot(ShellToolSupport.workspaceRoot(context))
                    .skillLibraryRoot(ShellToolSupport.skillLibraryRoot(skillVirtualPaths))
                    .disabledSkillNames(ShellToolSupport.disabledSkills(context))
                    .tty(Boolean.TRUE.equals(raw.get("tty")))
                    .yieldTimeMs(ShellToolSupport.resolveYield(raw.get("yield_time_ms"), 10000))
                    .maxOutputTokens(ShellToolSupport.maxOutputTokens(
                            raw.get("max_output_tokens"), skillRuntimeOptions))
                    .timeoutSec(ShellToolSupport.resolveTimeout(
                            raw.get("timeout_sec"), skillRuntimeOptions))
                    .build();
            ShellSessionResult result = backend.start(request, context);
            registerIfRunning(context, command, result);
            return ToolResultPayload.fromData(
                    ShellToolSupport.resultData(TOOL_NAME, result));
        } catch (ShellSessionException e) {
            return ToolResultPayload.failureFrom("exec_command 失败: " + e.getMessage(), null);
        } catch (Exception e) {
            log.warn("exec_command failed error={}", e.getClass().getSimpleName());
            return ToolResultPayload.failureFrom(
                    "exec_command 失败: " + e.getMessage(), null);
        }
    }

    private void registerIfRunning(AgentContext context, String command,
                                   ShellSessionResult result) {
        if (StringUtils.isBlank(result.getSessionId()) || result.isFinished()) {
            return;
        }
        RuntimeBackgroundTask task = context.requireBackgroundTasks().registerShellSession(
                result.getSessionId(),
                command,
                context.getSessionId(),
                context.getRequestId(),
                context.getCurrentToolArtifactSource() == null
                        ? null : context.getCurrentToolArtifactSource().getToolCallId(),
                SubAgentOwnershipResolver.currentAgentId(context),
                StringUtils.defaultIfBlank(context.getRootSessionId(), context.getSessionId()),
                context.getDelegationDepth());
        log.info("registered shell session task id={} type={}", task.getId(), task.getType());
    }
}
