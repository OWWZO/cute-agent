package org.wwz.ai.domain.agent.runtime.tool.browser;

import com.alibaba.fastjson.JSON;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.AgentBrowserSession;
import org.wwz.ai.domain.agent.adapter.port.AgentBrowserSessionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliExecutionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliInvocation;
import org.wwz.ai.domain.agent.adapter.port.cli.CliResult;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactCaptureCoordinator;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactCaptureLease;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactCapturePlan;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactMaterialization;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliArtifactMaterializer;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliWorkFolder;
import org.wwz.ai.domain.agent.runtime.tool.cli.OpenCliArgv;
import org.wwz.ai.types.agent.config.OpenCliProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AgentBrowserTool implements BaseTool {

    public static final String TOOL_NAME = "agent_browser";
    private static final String KERNEL_API_KEY = "KERNEL_API_KEY";
    private static final String BROWSER_TIMEOUT_TEXT = "Agent 浏览器操作超时";
    private static final String REBUILT_NOTICE = "Agent 浏览器已重建，之前的页面状态已丢失。";

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false).toBuilder()
                .timeout(BrowserCliSupport.timeoutPolicy(context))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, BROWSER_TIMEOUT_TEXT))
                .build();
    }

    @Override
    public String getDescription() {
        return "远程操作当前用户的 Agent 浏览器。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        return BrowserCliSupport.toParams();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext context) {
        Map<String, Object> params = input instanceof Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map)
                : new LinkedHashMap<>();
        List<String> args = BrowserCliSupport.stringList(params.get("args"));
        if (args.isEmpty()) {
            return ToolResultPayload.failure("args 不能为空", "args 不能为空", null, "missing args");
        }
        if (context == null || context.getRuntimeDependencies() == null) {
            return ToolResultPayload.failure("运行时未装配", "运行时未装配", null, "runtime_unavailable");
        }
        String userId = StringUtils.trimToNull(context.getUserId());
        if (userId == null) {
            return ToolResultPayload.failure("缺少用户身份", "缺少用户身份", null, "missing userId");
        }

        CuteRuntimeDependencies deps = context.getRuntimeDependencies();
        AgentBrowserSessionPort sessionPort = deps.getOptionalAgentBrowserSessionPort();
        if (sessionPort == null || !sessionPort.isConfigured()) {
            return ToolResultPayload.failure("Agent 浏览器未配置", "Agent 浏览器未配置", null,
                    "agent_browser_unavailable");
        }
        CliExecutionPort cli = deps.getOptionalCliExecutionPort();
        OpenCliProperties properties = deps.getOpenCliProperties();
        if (cli == null || properties == null || !properties.isEnabled()) {
            return ToolResultPayload.failure("opencli 未配置", "opencli 未配置", null, "opencli_unavailable");
        }
        long budgetMs = BrowserCliSupport.resolveTimeout(params.get("timeout_ms"), properties);
        long started = System.nanoTime();
        Execution execution = executeForUser(context, args, userId, sessionPort, cli, properties, budgetMs, started);
        if (execution.failure != null) {
            return execution.failure;
        }
        AgentBrowserSession session = execution.session;
        CliResult result = execution.result;
        List<String> rewritten = execution.rewritten;
        Map<String, Object> fields = BrowserCliSupport.toFields(result, session.getCdpWsUrl());
        ImageBlock viewportImage = BrowserCliSupport.publishViewport(
                context, String.valueOf(fields.get("stdout")), fields);
        if (session.isReconstructed()) {
            fields.put("notice", REBUILT_NOTICE);
        }
        BrowserCliSupport.redactFields(fields, session.getCdpWsUrl());
        // 文件产物在脱敏之后合并：downloadUrl 来自文件服务，不需要也不应被 CDP URL 替换逻辑改写。
        BrowserCliSupport.appendArtifacts(fields, execution.materialization);

        boolean sensitive = OpenCliArgv.isSensitive(rewritten);
        ModelContent observation = ToolObservationFormatter.formatContent(TOOL_NAME, fields, !result.isOk());
        if (viewportImage != null) {
            String text = observation == null ? "" : observation.text();
            observation = ModelContent.of(new TextBlock(text), viewportImage);
        }
        if (sensitive) {
            Map<String, Object> redacted = new LinkedHashMap<>();
            redacted.put("redacted", OpenCliArgv.sensitiveKind(rewritten));
            redacted.put("exit_code", result.getExitCode());
            redacted.put("stdout_chars", result.getStdout() == null ? 0 : result.getStdout().length());
            redacted.put("timed_out", result.isTimedOut());
            Object artifacts = fields.get("artifacts");
            if (artifacts != null) {
                redacted.put("artifacts", artifacts);
            }
            Object failures = fields.get("artifact_failures");
            if (failures != null) {
                redacted.put("artifact_failures", failures);
            }
            return ToolResultPayload.builder()
                    .toolResult(JSON.toJSONString(redacted))
                    .modelContent(observation)
                    .llmData(fields)
                    .failed(Boolean.FALSE)
                    .build();
        }
        if (!result.isOk()) {
            ToolResultPayload payload = ToolResultPayload.fromData(fields);
            payload.setModelContent(observation);
            return payload;
        }
        ToolResultPayload payload = ToolResultPayload.okData(TOOL_NAME, fields);
        payload.setModelContent(observation);
        return payload;
    }

    private Execution executeForUser(AgentContext context,
                                            List<String> args,
                                             String userId,
                                             AgentBrowserSessionPort sessionPort,
                                            CliExecutionPort cli,
                                            OpenCliProperties properties,
                                            long budgetMs,
                                            long startedNanos) {
        long remaining = BrowserCliSupport.remainingMillis(budgetMs, startedNanos);
        if (remaining <= 0) {
            return Execution.failed(BrowserCliSupport.browserTimeout(BROWSER_TIMEOUT_TEXT));
        }
        AgentBrowserSession session;
        try {
            session = sessionPort.resolveForUser(userId);
        } catch (RuntimeException e) {
            return Execution.failed(ToolResultPayload.failure(
                    "获取 Agent 浏览器会话失败", "获取 Agent 浏览器会话失败", null,
                    "agent_browser_session_failed"));
        }
        if (session == null || StringUtils.isBlank(session.getCdpWsUrl())) {
            return Execution.failed(ToolResultPayload.failure(
                    "Agent 浏览器会话不可用", "Agent 浏览器会话不可用", null,
                    "agent_browser_session_unavailable"));
        }

        List<String> rewritten = OpenCliArgv.rewrite(args, properties.getExtraArgs());
        List<String> processArgs = new ArrayList<>();
        if (properties.getPrefixArgs() != null) {
            for (String prefix : properties.getPrefixArgs()) {
                if (StringUtils.isNotBlank(prefix)) {
                    processArgs.add(prefix);
                }
            }
        }
        processArgs.addAll(rewritten);
        Map<String, String> env = new LinkedHashMap<>();
        env.put("OPENCLI_CDP_ENDPOINT", session.getCdpWsUrl());
        BrowserCliSupport.applyCacheEnv(env, properties, userId);
        ToolArtifactSource source = context.getCurrentToolArtifactSource();
        CliWorkFolder workFolder;
        try {
            workFolder = CliWorkFolder.createAndPull(context, TOOL_NAME, processArgs);
        } catch (CliWorkFolder.CliWorkFolderException e) {
            return Execution.failed(ToolResultPayload.failure(
                    e.getMessage(), e.getMessage(), null, "cli_work_folder_failed"),
                    rewritten, CliArtifactMaterialization.empty());
        }
        CliArtifactCapturePlan capturePlan = CliArtifactCaptureCoordinator.plan(
                TOOL_NAME,
                processArgs,
                workFolder.rootString(),
                source == null ? null : source.getToolCallId(),
                context.getRequestId());
        if (!capturePlan.isValid()) {
            workFolder.close();
            return Execution.failed(BrowserCliSupport.captureFailure(capturePlan), rewritten, CliArtifactMaterialization.empty());
        }
        try (workFolder; CliArtifactCaptureLease lease = CliArtifactCaptureCoordinator.acquire(capturePlan)) {
            Set<String> baseline = capturePlan.requiresCaptureLease()
                    ? CliArtifactMaterializer.snapshotWorkspace(lease.getCaptureRootAbsolute())
                    : null;
            CliResult result;
            try {
                result = cli.exec(CliInvocation.builder()
                        .tool(properties.getCommand())
                        .args(capturePlan.getRewrittenArgs())
                        .cwd(workFolder.rootString())
                        .env(env)
                        .unsetEnv(List.of(KERNEL_API_KEY))
                        .timeoutMs(remaining)
                        .capture("both")
                        .maxOutputChars(properties.getMaxOutputChars())
                        .build());
            } catch (RuntimeException e) {
                CliArtifactMaterialization materialization = BrowserCliSupport.materialize(
                        context, capturePlan, baseline, List.of(), "agent_browser 执行产物", workFolder);
                return Execution.failed(BrowserCliSupport.cliFailure(materialization), rewritten, materialization);
            }
            if (result == null) {
                CliArtifactMaterialization materialization = BrowserCliSupport.materialize(
                        context, capturePlan, baseline, List.of(), "agent_browser 执行产物", workFolder);
                return Execution.failed(BrowserCliSupport.cliFailure(materialization), rewritten, materialization);
            }
            CliArtifactMaterialization materialization = BrowserCliSupport.materialize(
                    context, capturePlan, baseline, result.getArtifacts(), "agent_browser 执行产物", workFolder);
            return Execution.completed(session, result, rewritten, materialization);
        } catch (CliArtifactCaptureCoordinator.CliArtifactCaptureException e) {
            return Execution.failed(ToolResultPayload.failure(
                    "artifact capture 失败", "artifact capture 失败", null, e.getCode()),
                    rewritten, CliArtifactMaterialization.empty());
        }
    }

    private static final class Execution {
        private final ToolResultPayload failure;
        private final AgentBrowserSession session;
        private final CliResult result;
        private final List<String> rewritten;
        private final CliArtifactMaterialization materialization;

        private Execution(ToolResultPayload failure,
                                 AgentBrowserSession session,
                                CliResult result,
                                List<String> rewritten,
                                CliArtifactMaterialization materialization) {
            this.failure = failure;
            this.session = session;
            this.result = result;
            this.rewritten = rewritten;
            this.materialization = materialization;
        }

        private static Execution failed(ToolResultPayload failure) {
            return failed(failure, List.of(), CliArtifactMaterialization.empty());
        }

        private static Execution failed(ToolResultPayload failure,
                                        List<String> rewritten,
                                        CliArtifactMaterialization materialization) {
            return new Execution(failure, null, null, rewritten, materialization);
        }

        private static Execution completed(AgentBrowserSession session,
                                                 CliResult result,
                                                 List<String> rewritten,
                                                 CliArtifactMaterialization materialization) {
            return new Execution(null, session, result, rewritten, materialization);
        }
    }

}
