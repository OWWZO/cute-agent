package org.wwz.ai.domain.agent.runtime.tool.cli;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.cli.CliExecutionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliInvocation;
import org.wwz.ai.domain.agent.adapter.port.cli.CliResult;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.types.agent.config.HostCliProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 在镜像 Home 相对结构的独立工作夹里调用宿主机已装 CLI，不经 shell。
 *
 * <p>无状态实现：context 由 {@link #execute(Object, AgentContext)} 显式传入，
 * 只有 {@code availableTools} 是构造期白名单。</p>
 */
public class HostCliTool implements BaseTool {

    public static final String TOOL_NAME = "host_cli";

    private final List<String> availableTools;

    public HostCliTool(List<String> availableTools) {
        this.availableTools = availableTools == null ? List.of() : List.copyOf(availableTools);
    }

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(120_000L, 300_000L, true))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "宿主机命令已取消"))
                .build();
    }

    @Override
    public String getDescription() {
        return "在镜像 Home 相对结构的独立工作夹里调用宿主机已装 CLI，不经 shell。当前可用：" + String.join(", ", availableTools)
                + "。cwd 契约：cwd 为镜像 Home 根的工作夹，裸文件名在 Home 根找，不在 workspace/ 下；本工具没有 cwd 参数，workspace 下的文件在 args 里写 workspace/ 前缀。workspace_cd 只影响 workspace_* 工具，不影响本工具；twitter 和 rdt 仅允许只读命令。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("tool", Map.of(
                "type", "string",
                "description", "二进制名，必须是：" + String.join(", ", availableTools),
                "enum", availableTools
        ));
        properties.put("args", Map.of(
                "type", "array",
                "items", Map.of("type", "string"),
                "description", "argv 数组，禁止整段 shell"
        ));
        properties.put("timeout_ms", Map.of(
                "type", "integer",
                "description", "超时毫秒"
        ));
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of(ToolCallIntentSchema.FIELD, "tool", "args")
        );
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext context) {
        Map<String, Object> params = input instanceof Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map)
                : new LinkedHashMap<>();
        String tool = params.get("tool") == null ? null : String.valueOf(params.get("tool")).trim();
        List<String> args = HostCliPolicy.stringList(params.get("args"));
        if (StringUtils.isBlank(tool)) {
            return ToolResultPayload.failure("tool 不能为空", "tool 不能为空", null, "missing tool");
        }
        if (!HostCliPolicy.isAllowed(tool, availableTools)) {
            return ToolResultPayload.failure("不允许的 CLI: " + tool, "不允许的 CLI: " + tool, null, "host_cli_denied");
        }
        String deniedCommand = HostCliPolicy.deniedSocialCommand(tool, args);
        if (deniedCommand != null) {
            return ToolResultPayload.failure(
                    "不允许的只读 CLI 操作: " + tool + " " + deniedCommand,
                    "不允许的只读 CLI 操作: " + tool + " " + deniedCommand,
                    null,
                    "host_cli_denied");
        }
        if (context == null || context.getRuntimeDependencies() == null) {
            return ToolResultPayload.failure("运行时未装配", "运行时未装配", null, "runtime_unavailable");
        }
        CuteRuntimeDependencies deps = context.getRuntimeDependencies();
        CliExecutionPort cli = deps.getOptionalCliExecutionPort();
        HostCliProperties properties = deps.getHostCliProperties();
        if (cli == null || properties == null || !properties.isEnabled() || !cli.isResolvable(tool)) {
            return ToolResultPayload.failure("CLI 不可用: " + tool, "CLI 不可用: " + tool, null, "host_cli_unavailable");
        }
        // 第三批：子进程 cwd 改 Java 独立临时工作夹（镜像 Home 相对结构），
        // 不再直读直写用户 Home；引用到的已有文件按需拉取，产物 diff 登记
        // 后删工作夹。diff 只扫会话 cwd 子树，超出部分靠回同步/对账记账。
        CliWorkFolder workFolder;
        try {
            workFolder = CliWorkFolder.createAndPull(context, TOOL_NAME, args);
        } catch (CliWorkFolder.CliWorkFolderException e) {
            return ToolResultPayload.failure(e.getMessage(), e.getMessage(), null,
                    "cli_work_folder_failed");
        }
        String cwd = workFolder.rootString();
        String diffRoot = cwd;
        try {
            java.nio.file.Path sub = workFolder.root()
                    .resolve(context.getCwd()).normalize();
            if (sub.startsWith(workFolder.root())
                    && java.nio.file.Files.isDirectory(sub)) {
                diffRoot = sub.toString();
            }
        } catch (RuntimeException ignored) {
            // cwd 不可用时回退工作夹根
        }
        long timeoutMs = HostCliPolicy.resolveTimeout(
                params.get("timeout_ms"), properties.getDefaultTimeoutMs(), properties.getMaxTimeoutMs());
        String proxy = StringUtils.trimToNull(deps.requireCuteConfig().getWebFetchProxy());
        try (workFolder) {
            Set<String> before = CliArtifactMaterializer.snapshotWorkspace(diffRoot);
            CliResult result;
            try {
                result = cli.exec(CliInvocation.builder()
                        .tool(tool)
                        .args(args)
                        .cwd(cwd)
                        .env(HostCliPolicy.processEnvironment(proxy))
                        .unsetEnv(HostCliPolicy.proxyUnsetVariables(proxy))
                        .timeoutMs(timeoutMs)
                        .capture("both")
                        .maxOutputChars(properties.getMaxOutputChars())
                        .build());
            } catch (RuntimeException e) {
                return cliFailure(materialize(context, workFolder, cwd, diffRoot,
                        List.of(), before));
            }
            if (result == null) {
                return ToolResultPayload.failure("CLI 未返回结果", "CLI 未返回结果", null, "host_cli_execution_failed");
            }
            CliArtifactMaterialization materialization = materialize(
                    context, workFolder, cwd, diffRoot, result.getArtifacts(), before);
            return buildResult(tool, result, materialization);
        }
    }

    /** 先回同步拉取的已有文件（改/删），再 diff 登记新产物，失败合并透传。 */
    private static CliArtifactMaterialization materialize(
            AgentContext context, CliWorkFolder workFolder, String cwd, String diffRoot,
            List<org.wwz.ai.domain.agent.adapter.port.cli.CliArtifact> reported,
            Set<String> before) {
        List<CliArtifactFailure> syncFailures =
                workFolder.syncBackPulled("host_cli 执行产物");
        CliArtifactMaterialization materialization = CliArtifactMaterializer.materialize(
                CliArtifactMaterializeCommand.builder()
                        .agentContext(context)
                        .workspaceRoot(cwd)
                        .captureRootAbsolute(diffRoot)
                        .reportedArtifacts(reported)
                        .commandLabel("host_cli 执行产物")
                        .baselineFiles(before)
                        .excludedRelativePaths(workFolder.pulledRelativePaths())
                        .build());
        if (syncFailures.isEmpty()) {
            return materialization;
        }
        List<CliArtifactFailure> failures = new java.util.ArrayList<>(syncFailures);
        failures.addAll(materialization.getFailures());
        return CliArtifactMaterialization.builder()
                .artifacts(materialization.getArtifacts())
                .failures(failures)
                .build();
    }

    private static ToolResultPayload buildResult(String tool,
                                                 CliResult result,
                                                 CliArtifactMaterialization materialization) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ok", result.isOk());
        fields.put("tool", tool);
        fields.put("exit_code", result.getExitCode());
        fields.put("stdout", result.getStdout());
        fields.put("stderr", result.getStderr());
        fields.put("duration_ms", result.getDurationMs());
        fields.put("timed_out", result.isTimedOut());
        fields.put("truncated", result.isTruncated());
        if (!materialization.getArtifacts().isEmpty()) {
            fields.put("artifacts", materialization.artifactMaps());
        }
        if (!materialization.getFailures().isEmpty()) {
            fields.put("artifact_failures", materialization.failureMaps());
        }
        return result.isOk()
                ? ToolResultPayload.okData(TOOL_NAME, fields)
                : ToolResultPayload.fromData(fields);
    }

    private static ToolResultPayload cliFailure(CliArtifactMaterialization materialization) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("error", "opencli 执行失败");
        detail.put("error_code", "opencli_execution_failed");
        if (materialization != null && !materialization.getArtifacts().isEmpty()) {
            detail.put("artifacts", materialization.artifactMaps());
        }
        if (materialization != null && !materialization.getFailures().isEmpty()) {
            detail.put("artifact_failures", materialization.failureMaps());
        }
        return ToolResultPayload.builder()
                .toolResult("opencli 执行失败")
                .llmData(detail)
                .failed(Boolean.TRUE)
                .errorMsg("opencli_execution_failed")
                .build();
    }

}
