package org.wwz.ai.domain.agent.runtime.tool.codemode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code code_mode}：让 Agent 写一段 JavaScript，在当前 JVM 内编排 browser / host / workspace。
 * <p>
 * 本类只做参数解析、校验和结果转换，<b>不 import 任何 GraalJS 类型</b>；
 * 真正的执行委托给 {@link CodeModeExecutorPort}（实现在 infrastructure）。
 * </p>
 * <p>
 * 无状态实现：context 与执行器都由 {@link #execute(Object, AgentContext)} 显式传入，
 * 实例本身可被多个 Agent 安全共享。
 * </p>
 */
public class CodeModeTool implements BaseTool {

    public static final String TOOL_NAME = "code_mode";

    private final CodeModeProperties properties;

    public CodeModeTool(CodeModeProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false).toBuilder()
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "代码模式执行已取消"))
                .build();
    }

    @Override
    public String getDescription() {
        return "用 JavaScript（GraalJS）把多次工具调用编排成一次执行。"
                + "入口固定为 async function main({ browser, host, workspace, input })。"
                + "只接受 JavaScript；不用于在真实电脑上执行脚本。执行 shell / Python 请用 exec_command / code_execution。"
                + "source 与 workspaceFile 二选一：source 直接传源码，workspaceFile 执行会话 workspace 内已存在的 .js 脚本。"
                + "支持："
                + "browser.command({ args, timeoutMs })；"
                + "host.exec({ tool, args, timeoutMs })，只接受白名单 CLI 的 argv，不接受 shell 字符串；"
                + "workspace.readText / readBytes / readCsv / writeText / writeBytes / writeCsv / readMany({paths}) / writeMany({files:[{path,content|base64}]})，统一接收对象："
                + "writeText({ path, content })、writeBytes({ path, base64 })、writeCsv({ path, columns, rows })。"
                + "整串读写单文件上限 32MiB；大文件（单文件上限 300MiB）用分片：readChunk({ path, offset, maxBytes, encoding:'text'|'base64' }) 循环 offset=nextOffset 直到 eof，"
                + "writeChunk({ path, content|base64, offset }) 顺序追加（单片上限 8MiB，offset 必须等于已写字节数），写完 commitWrite({ path }) 落盘（不提交则执行结束自动 flush）。"
                + "超限一律显式报错、不静默截断。"
                + "不支持在 code_mode 内调用 workspace_read / workspace_glob / workspace_grep / workspace_edit 等 workspace_* 工具；"
                + "需要它们时直接调用对应工具。"
                + "browser.command 的 argv 语法见 bsk-browser skill，本工具不展开 CLI 参数细节。"
                + "内部命令失败不会中断脚本，也不会让本次调用判失败；失败会记在结果的 failed_calls / failures 里。"
                + "需要“必须成功”时自己检查 !r.ok 后 throw。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("source", Map.of(
                "type", "string",
                "description", "JavaScript 源码，必须包含 async function main(context)。与 workspaceFile 二选一。"
        ));
        properties.put("workspaceFile", Map.of(
                "type", "string",
                "description", "会话 workspace 内的 .js 脚本相对路径。与 source 二选一。"
        ));
        properties.put("inputs", Map.of(
                "type", "object",
                "description", "传入脚本的 JSON 对象，在 main(context) 中通过 context.input 读取。",
                "properties", Map.of(),
                "required", List.of()
        ));
        properties.put("timeoutMs", Map.of(
                "type", "integer",
                "description", "超时毫秒，默认 " + defaultTimeoutMs()
        ));
        // source / workspaceFile 二选一；intent 是每次调用必须给出的意图说明。
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of(ToolCallIntentSchema.FIELD)
        );
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext context) {
        if (context == null) {
            return fail(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT, "缺少 AgentContext");
        }
        CodeModeExecutorPort executorPort = context.requireRuntimeDependencies()
                .getOptionalCodeModeExecutorPort();
        if (executorPort == null) {
            return fail(CodeModeErrorCode.CODE_MODE_CAPABILITY_UNAVAILABLE, "Code Mode 执行器未装配");
        }
        if (context.isRunCancelled()) {
            return fail(CodeModeErrorCode.CODE_MODE_CANCELLED, "工具未执行：用户已停止本轮对话");
        }
        Map<String, Object> params = input instanceof Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map)
                : new LinkedHashMap<>();
        if (input != null && !(input instanceof Map<?, ?>)) {
            return fail(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT, "参数必须是 JSON 对象");
        }

        String source = params.get("source") == null ? null : String.valueOf(params.get("source"));
        String workspaceFile = params.get("workspaceFile") == null ? null : String.valueOf(params.get("workspaceFile"));
        CodeModeRequestValidator.Validation validation = CodeModeRequestValidator.validateSourceTarget(
                source,
                workspaceFile,
                maxSourceChars());
        if (!validation.isValid()) {
            return fail(validation.errorCode(), validation.message());
        }
        Map<String, Object> inputs = CodeModeRequestValidator.normalizeInputs(params.get("inputs"));
        if (inputs == null) {
            return fail(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT, "inputs 必须是 JSON 对象");
        }
        long timeoutMs = CodeModeRequestValidator.resolveTimeoutMs(
                params.get("timeoutMs"), defaultTimeoutMs(), maxTimeoutMs());

        CodeModeRequest request = CodeModeRequest.builder()
                .source(StringUtils.isNotBlank(source) ? source : null)
                .workspaceFile(StringUtils.isNotBlank(workspaceFile) ? workspaceFile.trim() : null)
                .inputs(inputs)
                .timeoutMs(timeoutMs)
                .build();

        CodeModeResult result;
        try {
            result = executorPort.execute(request, context);
        } catch (RuntimeException e) {
            return fail(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "Code Mode 执行失败：" + StringUtils.defaultString(e.getMessage(), e.getClass().getSimpleName()));
        }
        if (result == null) {
            return fail(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR, "Code Mode 执行器未返回结果");
        }
        return toPayload(result);
    }

    private Object toPayload(CodeModeResult result) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ok", result.isSuccess());
        fields.put("duration_ms", result.getDurationMs());
        fields.put("tool_calls", result.getToolCallCount());
        List<CodeModeFailure> failures = result.getFailures() == null ? List.of() : result.getFailures();
        int failedCalls = result.getFailedCallCount() > 0 ? result.getFailedCallCount() : failures.size();
        if (failedCalls > 0) {
            // 内部失败只作附加事实：不参与 ok，也不会让卡片变红。
            fields.put("failed_calls", failedCalls);
            fields.put("failures", failures);
            if (result.isFailuresTruncated() || failedCalls > failures.size()) {
                fields.put("failures_truncated", true);
            }
        }
        if (!result.getProducedFiles().isEmpty()) {
            fields.put("produced_files", result.getProducedFiles());
        }
        if (StringUtils.isNotBlank(result.getSourceHash())) {
            fields.put("source_hash", result.getSourceHash());
        }
        if (!result.getLogs().isEmpty()) {
            fields.put("logs", result.getLogs());
        }
        if (result.isSuccess()) {
            fields.put("result", result.getResult());
            return ToolResultPayload.okData(TOOL_NAME, fields);
        }
        fields.put("error_code", result.getErrorCode());
        fields.put("message", result.getErrorMessage());
        return ToolResultPayload.failureFrom(
                "Code Mode 执行失败：" + StringUtils.defaultString(result.getErrorMessage(), result.getErrorCode()),
                envelope(fields));
    }

    private static Map<String, Object> envelope(Map<String, Object> fields) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "tool_error");
        detail.put("tool", TOOL_NAME);
        detail.putAll(fields);
        return detail;
    }

    private static ToolResultPayload fail(CodeModeErrorCode code, String message) {
        return fail(code.code(), message);
    }

    private static ToolResultPayload fail(String errorCode, String message) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "tool_error");
        detail.put("tool", TOOL_NAME);
        detail.put("error_code", errorCode);
        detail.put("message", message);
        return ToolResultPayload.failureFrom(message, detail);
    }

    private long defaultTimeoutMs() {
        return properties == null || properties.getDefaultTimeoutMs() <= 0
                ? 180_000L
                : properties.getDefaultTimeoutMs();
    }

    private long maxTimeoutMs() {
        return properties == null || properties.getMaxTimeoutMs() <= 0
                ? 540_000L
                : properties.getMaxTimeoutMs();
    }

    private int maxSourceChars() {
        return properties == null || properties.getMaxSourceChars() <= 0
                ? 262_144
                : properties.getMaxSourceChars();
    }

}
