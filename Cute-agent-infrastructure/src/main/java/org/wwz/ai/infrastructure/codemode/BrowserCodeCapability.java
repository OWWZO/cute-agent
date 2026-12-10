package org.wwz.ai.infrastructure.codemode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.browser.BrowserTool;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeErrorCode;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeInvocationRecorder;
import org.wwz.ai.types.agent.config.OpenCliProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Code Mode 的 {@code browser} capability。
 * <p>
 * <b>不重新拼装 Browser CLI 环境</b>：直接委托现有 {@link BrowserTool}，
 * 因此用户身份校验、Relay 在线检查、OpenCLI 参数重写、Secret 注入、
 * 超时、输出上限、敏感参数脱敏、Viewport 与 artifact 处理全部与 {@code browser} 工具一致。
 * 每次执行持有独立的工具实例，不共享带可变 {@link AgentContext} 的对象。
 * </p>
 * <p>
 * {@code agentBrowser} 不在这里暴露，也不可通过任何参数切换。
 * </p>
 */
public final class BrowserCodeCapability {

    private final AgentContext agentContext;
    private final CodeModeExecutionBudget budget;
    private final int maxOutputChars;
    private BskServeSession serveSession;
    private boolean serveDisabled;

    public BrowserCodeCapability(AgentContext agentContext, CodeModeExecutionBudget budget, int maxOutputChars) {
        this.agentContext = agentContext;
        this.budget = budget;
        this.maxOutputChars = maxOutputChars > 0 ? maxOutputChars : 1_048_576;
    }

    /**
     * JS: {@code await browser.command({ args: [...], timeoutMs: 120000 })}
     */
    public Map<String, Object> command(Map<String, Object> args) {
        budget.beginCall(agentContext);
        Map<String, Object> params = args == null ? new LinkedHashMap<>() : new LinkedHashMap<>(args);
        List<String> argv = toStringList(params.get("args"));
        if (argv.isEmpty()) {
            if (params.size() == 1 && params.get("value") instanceof List<?>) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                        "browser.command 需要对象参数：{ args: [\"navigate\", \"...\"] }");
            }
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "browser.command 需要非空 args 数组");
        }
        long requested = params.get("timeoutMs") instanceof Number number
                ? number.longValue()
                : (params.get("timeout_ms") instanceof Number fallback ? fallback.longValue() : 0L);
        long remaining = budget.remainingMs();
        long timeoutMs = requested > 0 ? Math.min(requested, remaining) : remaining;
        params.put("args", argv);
        params.put("timeout_ms", timeoutMs);

        ToolArtifactSource source = agentContext.getCurrentToolArtifactSource();
        String parentToolCallId = source == null ? null : source.getToolCallId();
        LocalDateTime startedAt = LocalDateTime.now();
        CodeModeInvocationRecorder.InvocationHandle invocation = CodeModeInvocationRecorder.begin(
                agentContext, parentToolCallId, CodeModeInvocationRecorder.TOOL_BROWSER,
                CodeModeInvocationRecorder.summarize(params), startedAt);
        try {
            BrowserTool tool = new BrowserTool();
            BskServeSession session = session();
            if (session != null) {
                tool.withSession(session);
            }
            Map<String, Object> fields = BrowserCodeModeGate.withUserLock(
                    agentContext.getUserId(),
                    () -> invoke(tool, params, agentContext));
            CodeModeInvocationRecorder.end(agentContext, invocation, CodeModeInvocationRecorder.TOOL_BROWSER,
                    fields.get("ok") == Boolean.TRUE
                            ? ExecutionLedgerConstants.STATUS_SUCCESS
                            : ExecutionLedgerConstants.STATUS_FAILED,
                    summarize(fields), null, LocalDateTime.now());
            return fields;
        } catch (RuntimeException e) {
            CodeModeInvocationRecorder.end(agentContext, invocation, CodeModeInvocationRecorder.TOOL_BROWSER,
                    ExecutionLedgerConstants.STATUS_FAILED, null, e.getMessage(), LocalDateTime.now());
            throw e;
        }
    }

    /**
     * 一次 Code Mode 执行复用一个 bsk serve 进程。
     * 不是 bsk 命令面、或找不到 serve 入口时返回 null，走原来的单命令路径。
     */
    private BskServeSession session() {
        if (serveDisabled) {
            return null;
        }
        if (serveSession != null) {
            if (!serveSession.isDead()) {
                return serveSession;
            }
            // 一次执行内只尝试一次常驻；失效后整段回退单命令，避免反复拉起进程。
            serveSession.close();
            serveSession = null;
            serveDisabled = true;
            return null;
        }
        try {
            OpenCliProperties properties = agentContext.getRuntimeDependencies() == null
                    ? null
                    : agentContext.getRuntimeDependencies().getOpenCliProperties();
            if (properties == null || !"bsk".equalsIgnoreCase(properties.getSurface())) {
                return null;
            }
            List<String> prefix = properties.getBskPrefixArgs();
            if (prefix == null || prefix.isEmpty()) {
                return null;
            }
            String cliPath = prefix.stream().filter(StringUtils::isNotBlank).findFirst().orElse(null);
            Path cli = cliPath == null ? null : Path.of(cliPath);
            Path src = cli == null ? null : cli.getParent();
            Path dist = src == null ? null : src.getParent();
            Path adapterRoot = dist == null ? null : dist.getParent();
            if (adapterRoot == null) {
                return null;
            }
            Path script = adapterRoot.resolve("scripts").resolve("bsk-serve.mjs");
            if (!Files.isRegularFile(script)) {
                return null;
            }
            int skip = (int) prefix.stream().filter(StringUtils::isNotBlank).count();
            serveSession = new BskServeSession(script.toString(), skip);
            return serveSession;
        } catch (RuntimeException e) {
            serveDisabled = true;
            return null;
        }
    }

    /** 结束本次 Code Mode 执行时关闭常驻进程；幂等。 */
    public void close() {
        BskServeSession session = this.serveSession;
        this.serveSession = null;
        if (session != null) {
            session.close();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> invoke(BrowserTool tool, Map<String, Object> params, AgentContext context) {
        Object raw = tool.execute(params, context);
        Map<String, Object> fields = new LinkedHashMap<>();
        if (raw instanceof ToolResultPayload payload) {
            if (payload.getLlmData() instanceof Map<?, ?> data) {
                fields.putAll((Map<String, Object>) data);
            } else if (payload.getLlmData() != null) {
                fields.put("output", String.valueOf(payload.getLlmData()));
            }
            fields.put("failed", Boolean.TRUE.equals(payload.getFailed()));
            if (StringUtils.isNotBlank(payload.getErrorMsg())) {
                fields.put("error", payload.getErrorMsg());
            }
        } else if (raw instanceof Map<?, ?> data) {
            fields.putAll((Map<String, Object>) data);
        } else {
            fields.put("output", String.valueOf(raw));
        }
        if (fields.get("ok") == null) {
            fields.put("ok", !Boolean.TRUE.equals(fields.get("failed")));
        }
        return truncate(fields);
    }

    private Map<String, Object> truncate(Map<String, Object> fields) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof String text && text.length() > maxOutputChars) {
                result.put(entry.getKey(), text.substring(0, maxOutputChars) + "...(truncated)");
            } else {
                result.put(entry.getKey(), value);
            }
        }
        return result;
    }

    private static String summarize(Map<String, Object> fields) {
        Object stdout = fields.get("stdout");
        if (stdout == null) {
            return String.valueOf(fields.get("ok"));
        }
        String text = String.valueOf(stdout);
        return text.length() <= 500 ? text : text.substring(0, 500) + "...";
    }

    private static List<String> toStringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> values = new java.util.ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                        "browser.command 的 args 必须是非空字符串数组");
            }
            values.add(text);
        }
        return values;
    }
}
