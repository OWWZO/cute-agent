package org.wwz.ai.domain.agent.runtime.tool.common.shell;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCallIntentSchema;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.tool.common.SandboxOwnerResolver;
import org.wwz.ai.domain.agent.runtime.tool.common.SandboxRemoteEndpoint;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * bash 工具：只负责发请求到 cute-tool 沙箱（与 code_execution 同形态）。
 *
 * <p>本机不执行命令。skill 物化 / 执行 / skills/** 回写均在 cute-tool 完成。
 */
@Slf4j
@RequiredArgsConstructor
public class BashTool implements BaseTool {

    public static final String TOOL_NAME = "bash";

    private final SkillRuntimeOptions skillRuntimeOptions;
    private final SkillVirtualPaths skillVirtualPaths;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        int defaultSec = skillRuntimeOptions == null ? 120 : skillRuntimeOptions.getBashTimeoutSec();
        int maxSec = skillRuntimeOptions == null ? 600 : skillRuntimeOptions.getBashMaxTimeoutSec();
        return ToolContracts.mutating(ToolSideEffectScope.SYSTEM, true, false, false).toBuilder()
                .aliases(java.util.Map.of("timeout", "timeout_sec"))
                .timeout(ToolTimeoutPolicy.timed(defaultSec * 1000L, maxSec * 1000L, true))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "命令已取消"))
                .outputSchema(ToolOutputSchemas.bash())
                .build();
    }

    @Override
    public String getDescription() {
        int defaultSec = skillRuntimeOptions == null ? 120 : skillRuntimeOptions.getBashTimeoutSec();
        int maxSec = skillRuntimeOptions == null ? 600 : skillRuntimeOptions.getBashMaxTimeoutSec();
        return "在远端沙箱执行 shell（cute-tool /v1/tool/bash；"
                + "与 code_execution 相同 CODE_SANDBOX_BACKEND：local 或 e2b）。"
                + "cwd 为当前会话工作区，命令路径使用该目录下的相对路径；skills/ 位于该目录下。"
                + "命令示例：python skills/<name>/scripts/xxx.py。"
                + "抓取 HTTP 时使用 curl -fSL --show-error，并检查 %{http_code}；不要直接把未校验的响应交给 JSON 解析。"
                + "沙箱内对 skills/** 的修改会回写全局 skill 库（注册表本轮不刷新）。"
                + "不要使用宿主绝对路径。"
                + "默认超时 " + defaultSec + "s，上限 " + maxSec + "s。"
                + ToolCallIntentSchema.descriptionSuffix();
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> command = new LinkedHashMap<>();
        command.put("type", "string");
        command.put("description", "要执行的 shell 命令（沙箱 cwd 为会话工作区）");

        Map<String, Object> timeoutSec = new LinkedHashMap<>();
        timeoutSec.put("type", "integer");
        timeoutSec.put("description", "超时秒数，默认 "
                + (skillRuntimeOptions == null ? 120 : skillRuntimeOptions.getBashTimeoutSec())
                + "，上限 "
                + (skillRuntimeOptions == null ? 600 : skillRuntimeOptions.getBashMaxTimeoutSec()));

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ToolCallIntentSchema.FIELD, ToolCallIntentSchema.property());
        properties.put("command", command);
        properties.put("timeout_sec", timeoutSec);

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
                return ToolResultPayload.failureFrom("bash 参数必须是对象", null);
            }
            String command = raw.get("command") == null ? "" : String.valueOf(raw.get("command")).trim();
            if (command.isBlank()) {
                return ToolResultPayload.failureFrom("command 不能为空", null);
            }
            // .cute 是本地控制目录，E2B 同步会跳过所有点目录；直接给可执行提示，避免白跑一次云端。
            if (command.contains(".cute/") || command.contains(".cute\\")) {
                return ToolResultPayload.failureFrom(
                        "This path is a local observation file under .cute/. Use workspace_read instead; "
                                + "the E2B sandbox does not sync dot-directories. Example: "
                                + "workspace_read({ path: \".cute/observations/<name>.txt\" })",
                        null);
            }
            if (context == null || context.getRuntimeDependencies() == null) {
                return ToolResultPayload.failureFrom("AgentContext 未就绪", null);
            }

            CuteConfig config = context.getRuntimeDependencies().requireCuteConfig();
            String endpoint;
            try {
                endpoint = SandboxRemoteEndpoint.toolUrl(
                        config.getCodeInterpreterUrl(), "/v1/tool/bash");
            } catch (IllegalStateException e) {
                return ToolResultPayload.failureFrom(e.getMessage(), null);
            }

            String fileScopeId = context.fileScopeId();
            String workspaceRoot = WorkspacePaths.resolveSandboxRoot(
                    context.getWorkspaceRoot(), fileScopeId).toString();
            String skillLibraryRoot = null;
            if (skillVirtualPaths != null && skillVirtualPaths.isEnabled()) {
                try {
                    skillLibraryRoot = skillVirtualPaths.requireLibraryRoot().toString();
                } catch (Exception e) {
                    log.warn("{} skill library root unavailable: {}", context.getRequestId(), e.getMessage());
                }
            }

            String ownerKey = SandboxOwnerResolver.resolve(context);
            if (ownerKey == null) {
                return ToolResultPayload.failureFrom("缺少用户身份，无法执行命令", null);
            }
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("requestId", fileScopeId);
            request.put("sessionId", fileScopeId);
            request.put("ownerKey", ownerKey);
            request.put("command", command);
            request.put("workspaceRoot", workspaceRoot);
            if (skillLibraryRoot != null) {
                request.put("skillLibraryRoot", skillLibraryRoot);
            }
            request.put("disabledSkillNames", disabledSkillNames(context));
            request.put("timeoutSeconds", resolveTimeoutSec(raw.get("timeout_sec")));
            request.put("maxOutputChars",
                    skillRuntimeOptions == null ? 64000 : skillRuntimeOptions.getBashOutputMaxChars());

            String body = context.getRuntimeDependencies().requireRemoteHttpPort().execute(
                    RemoteHttpRequest.builder()
                            .method("POST")
                            .url(endpoint)
                            .headers(Map.of("Content-Type", "application/json"))
                            .body(JSON.toJSONString(request))
                            .connectTimeoutSeconds(60L)
                            .readTimeoutSeconds(660L)
                            .writeTimeoutSeconds(60L)
                            .callTimeoutSeconds(660L)
                            .build());

            JSONObject response = JSON.parseObject(body);
            if (response == null) {
                return ToolResultPayload.failureFrom("bash 沙箱返回空响应", null);
            }
            if (StringUtils.isNotBlank(response.getString("message"))
                    && response.get("exitCode") == null
                    && response.get("exit_code") == null) {
                // FastAPI 错误体 {"message": "..."}
                return ToolResultPayload.failureFrom(
                        response.getString("message"), null);
            }

            Object exitCode = firstNonNull(response.get("exitCode"), response.get("exit_code"));
            boolean timedOut = Boolean.TRUE.equals(
                    firstNonNull(response.getBoolean("timedOut"), response.getBoolean("timed_out")));
            // 非零退出/超时是命令的业务结果（不是通道错误），但绝不能标记成成功执行。
            boolean ok = !timedOut && exitCode != null && "0".equals(String.valueOf(exitCode).trim());

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tool", TOOL_NAME);
            data.put("ok", ok);
            data.put("exit_code", exitCode);
            data.put("stdout", StringUtils.defaultString(response.getString("stdout")));
            data.put("stderr", StringUtils.defaultString(response.getString("stderr")));
            data.put("truncated", Boolean.TRUE.equals(response.getBoolean("truncated")));
            data.put("timed_out", timedOut);
            data.put("duration_ms", firstNonNull(response.get("durationMs"), response.get("duration_ms"), 0));
            data.put("cwd", ".");
            Object workspaceSync = firstNonNull(
                    response.get("workspaceSync"), response.get("workspace_sync"));
            if (workspaceSync != null) {
                data.put("workspace_sync", workspaceSync);
            }
            Object deletedFiles = firstNonNull(
                    response.get("deletedFiles"), response.get("deleted_files"));
            if (deletedFiles != null) {
                data.put("deleted_files", deletedFiles);
            }
            Object fileInfo = firstNonNull(response.get("fileInfo"), response.get("file_info"));
            if (fileInfo instanceof List<?> files && !files.isEmpty()) {
                List<Map<String, Object>> produced = new ArrayList<>();
                List<Map<String, Object>> eventFileInfo = new ArrayList<>();
                ToolArtifactSource artifactSource = context.getCurrentToolArtifactSource();
                for (Object item : files) {
                    if (!(item instanceof Map<?, ?> rawFile)) {
                        continue;
                    }
                    Map<String, Object> file = new LinkedHashMap<>();
                    Object fileName = firstNonNull(rawFile.get("fileName"), rawFile.get("file_name"));
                    Object relativePathValue = firstNonNull(
                            rawFile.get("relativePath"), rawFile.get("relative_path"));
                    Object fileSize = firstNonNull(rawFile.get("fileSize"), rawFile.get("file_size"));
                    if (fileName != null && StringUtils.isNotBlank(String.valueOf(fileName))) {
                        file.put("file_name", fileName);
                    }
                    String relativePath = stringValue(relativePathValue);
                    if (StringUtils.isBlank(relativePath)) {
                        relativePath = stringValue(fileName);
                    }
                    if (StringUtils.isNotBlank(relativePath)) {
                        file.put("relative_path", relativePath);
                    }
                    if (fileSize != null) {
                        file.put("file_size", fileSize);
                    }
                    if (file.isEmpty()) {
                        continue;
                    }
                    produced.add(file);

                    if (fileName != null && StringUtils.isNotBlank(String.valueOf(fileName))) {
                        String previewUrl = stringValue(firstNonNull(
                                rawFile.get("previewUrl"), rawFile.get("preview_url"),
                                rawFile.get("domainUrl"), rawFile.get("domain_url")));
                        String downloadUrl = stringValue(firstNonNull(
                                rawFile.get("downloadUrl"), rawFile.get("download_url"),
                                rawFile.get("ossUrl"), rawFile.get("oss_url")));
                        Integer size = integerValue(fileSize);
                        if (artifactSource != null) {
                            context.registerGeneratedArtifact(artifactSource, File.builder()
                                    .fileName(String.valueOf(fileName))
                                    .ossUrl(downloadUrl)
                                    .domainUrl(previewUrl)
                                    .fileSize(size)
                                    .relativePath(relativePath)
                                    .description(relativePath)
                                    .isInternalFile(false)
                                    .build());
                        }

                        Map<String, Object> eventFile = new LinkedHashMap<>();
                        eventFile.put("fileName", fileName);
                        if (StringUtils.isNotBlank(relativePath)) {
                            eventFile.put("relativePath", relativePath);
                        }
                        if (StringUtils.isNotBlank(downloadUrl)) {
                            eventFile.put("ossUrl", downloadUrl);
                            eventFile.put("downloadUrl", downloadUrl);
                        }
                        if (StringUtils.isNotBlank(previewUrl)) {
                            eventFile.put("domainUrl", previewUrl);
                            eventFile.put("previewUrl", previewUrl);
                        }
                        if (size != null) {
                            eventFile.put("fileSize", size);
                        }
                        eventFileInfo.add(eventFile);
                    }
                }
                if (!produced.isEmpty()) {
                    data.put("produced_files", produced);
                }
                if (!eventFileInfo.isEmpty() && context.getPrinter() != null) {
                    Map<String, Object> event = new LinkedHashMap<>();
                    event.put("command", "bash 执行产物");
                    event.put("requestId", fileScopeId);
                    event.put("sessionId", fileScopeId);
                    if (artifactSource != null) {
                        event.put("toolCallId", artifactSource.getToolCallId());
                        event.put("toolName", artifactSource.getToolName());
                    }
                    event.put("fileInfo", eventFileInfo);
                    context.getPrinter().send("file", event, null);
                }
            }
            return ToolResultPayload.fromData(data);
        } catch (Exception e) {
            // 命令里常内联 token / Authorization 头，ERROR 日志只留 requestId 与异常类型。
            log.error("{} bash remote execute error: {}",
                    context == null ? "unknown" : context.getRequestId(),
                    e.getClass().getSimpleName());
            log.debug("{} bash remote execute error detail, input={}",
                    context == null ? "unknown" : context.getRequestId(),
                    input,
                    e);
            return ToolResultPayload.failureFrom(
                    "bash 执行失败: " + e.getMessage(),
                    null);
        }
    }

    private List<String> disabledSkillNames(AgentContext context) {
        if (context == null || context.getDisabledSkillNames() == null) {
            return List.of();
        }
        return new ArrayList<>(context.getDisabledSkillNames());
    }

    private int resolveTimeoutSec(Object timeoutSecValue) {
        int defaultSec = skillRuntimeOptions == null ? 120 : Math.max(1, skillRuntimeOptions.getBashTimeoutSec());
        int maxSec = skillRuntimeOptions == null ? 600 : Math.max(defaultSec, skillRuntimeOptions.getBashMaxTimeoutSec());
        if (timeoutSecValue == null) {
            return defaultSec;
        }
        try {
            int requested = Integer.parseInt(String.valueOf(timeoutSecValue).trim());
            if (requested <= 0) {
                return defaultSec;
            }
            return Math.min(requested, maxSec);
        } catch (NumberFormatException e) {
            return defaultSec;
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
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
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        if (values == null) {
            return null;
        }
        for (T v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }
}
