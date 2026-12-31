package org.wwz.ai.domain.agent.runtime.tool.browser;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.BrowserRelayPort;
import org.wwz.ai.domain.agent.adapter.port.BrowserBskConnectionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliExecutionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliInvocation;
import org.wwz.ai.domain.agent.adapter.port.cli.CliResult;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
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

public class BrowserTool implements BaseTool {

    public static final String TOOL_NAME = "browser";
    private static final String BROWSER_TIMEOUT_TEXT = "浏览器操作超时";

    private volatile CliExecutionPort sessionOverride;

    /**
     * 让本次调用复用一条常驻 CLI 会话（Code Mode 一次执行内有效）。
     * 会话失效时 {@link #execute} 会自动回退到普通单命令执行。
     */
    public BrowserTool withSession(CliExecutionPort session) {
        this.sessionOverride = session;
        return this;
    }

    /** opencli 命令面的参数说明（改造前原样保留）。 */
    private static final String OPENCLI_ARGS_DESCRIPTION =
            "CLI argv 参数数组。先用 list 查看可用命令，再用 <site> --help 或 <site> <command> --help 查询参数；下载命令必须传入当前任务专属的 --output 目录，并行下载使用不同目录；每项命令行参数分别传入。";

    /**
     * bsk 命令面的参数说明。
     *
     * <p>只列 bsk 的原生命令，并显式否掉 opencli 的站点适配器词汇——
     * 模型在两套命令之间串台的根源就是工具描述里同时出现两套说法。</p>
     */
    private static final String BSK_ARGS_DESCRIPTION =
            "bsk CLI 的参数数组（不要加 bsk 前缀）。可用命令：navigate <url>、navigate-back、navigate-forward、reload、"
            + "click [target]、hover [target]、focus [target]、blur [target]、fill [target] --value <text>、press <key>、"
            + "select [target]、scroll-to [target]、observe、snapshot、get-html、frames、evaluate <expression>、screenshot、"
            + "wait-for-navigation、wait-ms <duration>、tab list|create|close|select、"
            + "window create|list|close、session list|stop、"
            + "dialog status|accept <dialog-id> [--text <text>]|dismiss <dialog-id>、"
            + "operation await <operation-id> [--wait-ms <duration>]|cancel <operation-id>。"
            + "target 用 observe/snapshot 输出的元素引用（如 @e3），也可以用 --selector <css> 定位。"
            + "每一条浏览器命令都必须带 --session <名字>：这个名字就是你要操作的那个浏览器上下文的身份，"
            + "同一批操作要始终传同一个名字，@eN 引用才连得上。名字由你自己取，建议用有意义的词"
            + "（如 --session xiaohongshu）；名字不存在时第一条命令会自动在默认窗口里创建标签组，"
            + "没有 session start 这个命令。"
            + "用不同的名字就能开多个互不干扰的会话；用之前的名字就能切回那个会话继续操作。"
            + "默认所有会话共用一个 Agent Window；需要独立窗口时先用 window create --name <名字>，"
            + "之后在每条命令前加 --window <名字>。同一个命名窗口里也可以放多个 --session。"
            + "每个会话有一个\"当前标签\"：tab select <id> 会把它固定到该标签，之后不带 --tab-id 的命令都作用于它，"
            + "用户自己切换标签不会改变这个目标；tab create 只新建标签、不改变当前标签，要操作新标签请再 tab select <id> 或带 --tab-id。"
            + "当前标签被关掉后，不带 --tab-id 的命令会报错并提示重新选择，不会自行改到别的标签。"
            + "要操作 iframe 里的内容：先用 frames 列出帧并记下 frame_id，再给命令加 --frame-id <id>（evaluate 支持）。"
            + "如果命令返回 dialog_pending，绝对不要重放原动作；用 dialog status 查看弹窗，"
            + "再用 dialog accept/dismiss 决策，最后用返回的 operation_id 调 operation await 取回原动作结果。"
            + "要按指定尺寸截图（例如移动端宽度）：screenshot --width <像素> --height <像素>，两者必须一起给；"
            + "这只影响这一次截图，不会改变页面原本的显示状态。"
            + "screenshot 会把 PNG 写进工作区并返回相对路径（默认 screenshot-<时间戳>.png，可用 --out 指定），"
            + "截图本身不会直接作为图片回给你；需要看图时用 workspace_read 读那个路径。"
            + "任务完成后不要关闭会话或浏览器窗口：保留窗口，用户才能回看这次操作打开了哪些页面。"
            + "只有用户明确要求关闭浏览器时，才调用 session stop。"
            + "只使用上面这些命令，不要使用列表之外的命令。";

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
        return getDescription(null);
    }

    /** 描述按命令面切换：bsk 与 opencli 的词汇不能混在一份描述里。 */
    @Override
    public String getDescription(AgentContext context) {
        String description = isBskSurface(context)
                ? "远程操作用户的浏览器（bsk 命令面）。"
                : "远程操作用户的浏览器。";
        return description + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        return toParams(null);
    }

    /** 参数说明同样按命令面切换，与 {@link #getDescription(AgentContext)} 保持一致。 */
    @Override
    public Map<String, Object> toParams(AgentContext context) {
        return BrowserCliSupport.toParams(
                isBskSurface(context) ? BSK_ARGS_DESCRIPTION : OPENCLI_ARGS_DESCRIPTION);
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
        CuteRuntimeDependencies deps = context.getRuntimeDependencies();
        String userId = StringUtils.trimToNull(context.getUserId());
        if (userId == null) {
            return ToolResultPayload.failure("缺少用户身份", "缺少用户身份", null, "missing userId");
        }
        CliExecutionPort session = this.sessionOverride;
        CliExecutionPort cli = session != null ? session : deps.getOptionalCliExecutionPort();
        OpenCliProperties properties = deps.getOpenCliProperties();
        if (cli == null || properties == null || !properties.isEnabled()) {
            return ToolResultPayload.failure("opencli 未配置", "opencli 未配置", null, "opencli_unavailable");
        }
        long budgetMs = BrowserCliSupport.resolveTimeout(params.get("timeout_ms"), properties);
        long started = System.nanoTime();
        Execution execution = executeCli(context, deps, args, userId, cli, properties, budgetMs, started);
        if (session != null && execution.result != null
                && execution.result.getExitCode() == CliExecutionPort.SESSION_DEAD_EXIT) {
            // 常驻会话失效时退回单命令执行，避免一次进程异常拖垮整段 Code Mode。
            this.sessionOverride = null;
            CliExecutionPort fallback = deps.getOptionalCliExecutionPort();
            if (fallback != null) {
                execution = executeCli(context, deps, args, userId, fallback, properties, budgetMs, started);
            }
        }
        if (execution.failure != null) {
            return execution.failure;
        }
        CliResult result = execution.result;
        List<String> rewritten = execution.rewritten;
        Map<String, Object> fields = BrowserCliSupport.toFields(result, null);
        BrowserCliSupport.appendArtifacts(fields, execution.materialization);
        ImageBlock viewportImage = BrowserCliSupport.publishViewport(context, result.getStdout(), fields);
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
            // 敏感命令也保留文件产物引用：URL 由文件服务生成，不含 Cookie 或 relay 信息。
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
            // `fromData` 把 failed 写死成 FALSE，CLI 失败会被当成成功。
            // 这里显式标记，agent 才能从 failed 标志上判断这次调用没成功。
            return ToolResultPayload.builder()
                    .llmData(fields)
                    .modelContent(observation)
                    .failed(Boolean.TRUE)
                    .errorMsg(executionErrorCode(fields))
                    .build();
        }
        ToolResultPayload payload = ToolResultPayload.okData(TOOL_NAME, fields);
        payload.setModelContent(observation);
        return payload;
    }

    private Execution executeCli(AgentContext context,
                                       CuteRuntimeDependencies deps,
                                       List<String> args,
                                       String userId,
                                       CliExecutionPort cli,
                                       OpenCliProperties properties,
                                       long budgetMs,
                                       long started) {
        long remaining = BrowserCliSupport.remainingMillis(budgetMs, started);
        if (remaining <= 0) {
            return Execution.failed(BrowserCliSupport.browserTimeout(BROWSER_TIMEOUT_TEXT));
        }
        BrowserRelayPort relay = deps.getOptionalBrowserRelayPort();
        // 021：backend=bsk 时扩展连的是 bsk WS 网关而非老 Cute relay，
        // relay.isOnline(userId) 必然为 false——不能用老守卫拦截 bsk 调用。
        // bsk 链路有自己的在线状态端口（BrowserBskConnectionPort）。
        //
        // surface=bsk（browser 工具只暴露 bsk 命令）时底层必然是 bsk 网关，
        // 与 backend 无关：opencli 进程根本不参与。
        boolean bskSurface = isBskSurface(properties);
        boolean bskBackend = bskSurface || "bsk".equalsIgnoreCase(properties.getBackend());
        if (bskBackend) {
            BrowserBskConnectionPort bsk = deps.getOptionalBrowserBskConnectionPort();
            if (bsk != null && !bsk.isOnline(userId)) {
                // 与老链路同一个口径：离线是运行期事实，必须给出可执行的下一步，
                // 否则模型只会重试同一条命令。
                String offline = "浏览器未连接：用户的本机浏览器 relay 当前不在线。"
                        + "请提示用户打开并登录浏览器连接后重试；在用户确认已连接前不要重复调用本工具。";
                return Execution.failed(ToolResultPayload.failure(
                        offline, offline, null, "browser_offline"));
            }
        } else if (relay == null || !relay.isOnline(userId)) {
            // browser 常驻挂载：relay 离线是运行期事实，不能靠 tools[] 消失来表达。
            // 这里必须给出可执行的下一步，否则模型只会重试同一条命令。
            String offline = "浏览器未连接：用户的本机浏览器 relay 当前不在线。"
                    + "请提示用户打开并登录浏览器连接后重试；在用户确认已连接前不要重复调用本工具。";
            return Execution.failed(ToolResultPayload.failure(
                    offline, offline, null, "browser_offline"));
        }
        List<String> rewritten;
        List<String> processArgs = new ArrayList<>();
        if (bskSurface) {
            // bsk 命令面：参数原样交给 bsk CLI，**不**追加 opencli 的 "-f json"
            // （那是 opencli 的输出格式开关，bsk CLI 不认）。
            // "--json" 必须放在子命令之前：commander 只在子命令前识别全局选项。
            if (properties.getBskPrefixArgs() == null || properties.getBskPrefixArgs().isEmpty()) {
                return Execution.failed(ToolResultPayload.failure(
                        "bsk 命令面未配置 bsk-prefix-args", "bsk 命令面未配置 bsk-prefix-args",
                        null, "bsk_surface_unavailable"));
            }
            rewritten = new ArrayList<>(args);
            for (String prefix : properties.getBskPrefixArgs()) {
                if (StringUtils.isNotBlank(prefix)) {
                    processArgs.add(prefix);
                }
            }
            // "--json" 跟在脚本路径之后、子命令之前：commander 只在子命令前识别全局选项。
            processArgs.add("--json");
            processArgs.addAll(rewritten);
        } else {
            rewritten = OpenCliArgv.rewrite(args, properties.getExtraArgs());
            if (properties.getPrefixArgs() != null) {
                for (String prefix : properties.getPrefixArgs()) {
                    if (StringUtils.isNotBlank(prefix)) {
                        processArgs.add(prefix);
                    }
                }
            }
            processArgs.addAll(rewritten);
        }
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
        Map<String, String> env = new LinkedHashMap<>();
        // 021 双后端开关：backend=bsk 时整条解析执行链路由 CLI 内部切换到
        // CutePage（bsk 后端）。
        //
        // 注意 bsk 模式**不注入** OPENCLI_RELAY_URL：那个变量在 opencli 侧是
        // relay 的 HTTP 语义（POST /internal/browser/rpc），在 bsk 侧却是
        // WS 网关语义——同一变量两套语义会互相打断（specs/021 KNOWN-FIXES P0-3）。
        // bsk 用新变量 OPENCLI_BSK_RELAY_URL，user_id 用 OPENCLI_BSK_VISITOR_ID。
        if (bskBackend) {
            env.put("OPENCLI_BSK_RELAY_URL", resolveBskRelayUrl(properties, deps));
            env.put("OPENCLI_BSK_VISITOR_ID", userId);
            if (bskSurface) {
                // bsk 命令面**不注入 session id**：会话由 agent 用 --session <名字> 自己指定，
                // 对齐 OpenCLI 的交互模型（名字即身份，不存在就自动建）。Java 不替 agent
                // 决定用哪个会话，否则 agent 永远只能挤在注入的那一个里。
            } else {
                // opencli 命令面 + bsk 后端：解析执行链路由 CLI 内部切到 CutePage。
                env.put("BROWSER_BACKEND", "bsk");
            }
        } else {
            env.put("OPENCLI_RELAY_URL", resolveRelayUrl(properties, deps));
            env.put("OPENCLI_RELAY_VISITOR_ID", userId);
        }
        String secret = resolveSecret(deps);
        if (StringUtils.isNotBlank(secret)) {
            env.put("OPENCLI_RELAY_SECRET", secret);
        }
        BrowserCliSupport.applyCacheEnv(env, properties, userId);
        try (workFolder; CliArtifactCaptureLease lease = CliArtifactCaptureCoordinator.acquire(capturePlan)) {
            Set<String> baseline = capturePlan.requiresCaptureLease()
                    ? CliArtifactMaterializer.snapshotWorkspace(lease.getCaptureRootAbsolute())
                    : null;
            CliResult result;
            try {
                result = cli.exec(CliInvocation.builder()
                        .tool(resolveToolCommand(properties, bskSurface))
                        .args(capturePlan.getRewrittenArgs())
                        .cwd(workFolder.rootString())
                        .env(env)
                        .timeoutMs(remaining)
                        .capture("both")
                        .maxOutputChars(properties.getMaxOutputChars())
                        .build());
            } catch (RuntimeException e) {
                CliArtifactMaterialization materialization = BrowserCliSupport.materialize(
                    context, capturePlan, baseline, List.of(), "browser 执行产物", workFolder);
                return Execution.failed(BrowserCliSupport.cliFailure(materialization), rewritten, materialization);
            }
            if (result == null) {
                CliArtifactMaterialization materialization = BrowserCliSupport.materialize(
                    context, capturePlan, baseline, List.of(), "browser 执行产物", workFolder);
                return Execution.failed(BrowserCliSupport.cliFailure(materialization), rewritten, materialization);
            }
            CliArtifactMaterialization materialization = BrowserCliSupport.materialize(
                    context, capturePlan, baseline, result.getArtifacts(), "browser 执行产物", workFolder);
            return Execution.completed(result, rewritten, materialization);
        } catch (CliArtifactCaptureCoordinator.CliArtifactCaptureException e) {
            return Execution.failed(ToolResultPayload.failure(
                    "artifact capture 失败", "artifact capture 失败", null, e.getCode()),
                    rewritten, CliArtifactMaterialization.empty());
        }
    }

    private static final class Execution {
        private final ToolResultPayload failure;
        private final CliResult result;
        private final List<String> rewritten;
        private final CliArtifactMaterialization materialization;

        private Execution(ToolResultPayload failure,
                          CliResult result,
                          List<String> rewritten,
                          CliArtifactMaterialization materialization) {
            this.failure = failure;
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
            return new Execution(failure, null, rewritten, materialization);
        }

        private static Execution completed(CliResult result,
                                           List<String> rewritten,
                                           CliArtifactMaterialization materialization) {
            return new Execution(null, result, rewritten, materialization);
        }
    }

    /** 失败时优先保留 bsk CLI 返回的结构化错误码，最后才退回通用错误码。 */
    private static String executionErrorCode(Map<String, Object> fields) {
        Object stderr = fields.get("stderr");
        if (stderr != null) {
            String text = String.valueOf(stderr);
            String jsonCode = jsonErrorCode(text);
            if (jsonCode != null) {
                return jsonCode;
            }
            String first = BrowserCliSupport.stderrLine(text, "Error: ");
            if (first != null) {
                int colon = first.indexOf(':');
                if (colon > 0) {
                    String code = first.substring(0, colon).trim();
                    if (!code.isEmpty()) {
                        return code;
                    }
                }
            }
        }
        return "opencli_execution_failed";
    }

    private static String jsonErrorCode(String stderr) {
        String text = StringUtils.trimToNull(stderr);
        if (text == null || !text.startsWith("{")) {
            return null;
        }
        try {
            JSONObject error = JSON.parseObject(text).getJSONObject("error");
            return error == null ? null : StringUtils.trimToNull(error.getString("code"));
        } catch (RuntimeException ignore) {
            return null;
        }
    }

    private static String resolveRelayUrl(OpenCliProperties properties, CuteRuntimeDependencies deps) {
        if (StringUtils.isNotBlank(properties.getRelayUrl())) {
            return properties.getRelayUrl().trim();
        }
        return "http://127.0.0.1:" + resolvePort(deps) + "/internal/browser/rpc";
    }

    /**
     * bsk 模式下 CLI 该连的网关地址。
     *
     * <p>没显式配置时按本机端口 + CLI 侧端点路径拼出来：本机部署（CLI 由
     * Java 拉起、扩展在同一台机器）零配置即可跑通。</p>
     */
    private static String resolveBskRelayUrl(OpenCliProperties properties, CuteRuntimeDependencies deps) {
        String configured = StringUtils.trimToNull(properties.getBskRelayUrl());
        if (configured != null) {
            return configured;
        }
        return "ws://127.0.0.1:" + resolvePort(deps) + properties.getBskCliPath();
    }

    private static String resolvePort(CuteRuntimeDependencies deps) {
        if (deps.getEnvironment() != null) {
            return deps.getEnvironment().getProperty("local.server.port",
                    deps.getEnvironment().getProperty("server.port", "8100"));
        }
        return "8100";
    }

    private static String resolveSecret(CuteRuntimeDependencies deps) {
        if (deps.getEnvironment() != null) {
            return StringUtils.defaultString(deps.getEnvironment().getProperty("cute.browser-relay.internal-rpc-secret"));
        }
        return "";
    }

    /** browser 工具当前是否走 bsk 命令面。 */
    private static boolean isBskSurface(AgentContext context) {
        if (context == null || context.getRuntimeDependencies() == null) {
            return false;
        }
        return isBskSurface(context.getRuntimeDependencies().getOpenCliProperties());
    }

    private static boolean isBskSurface(OpenCliProperties properties) {
        return properties != null && "bsk".equalsIgnoreCase(properties.getSurface());
    }

    /** bsk 命令面下执行的命令；未单独配置时复用 {@link OpenCliProperties#getCommand()}。 */
    private static String resolveToolCommand(OpenCliProperties properties, boolean bskSurface) {
        if (bskSurface) {
            String configured = StringUtils.trimToNull(properties.getBskCommand());
            if (configured != null) {
                return configured;
            }
        }
        return properties.getCommand();
    }

}
