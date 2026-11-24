package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 工作区路径类工具公共支持（统一 cwd 约束）。
 */
public abstract class AbstractWorkspacePathTool implements BaseTool {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    protected final WorkspaceService workspaceService;
    protected final WorkspaceRuntimeOptions workspaceRuntimeOptions;

    protected AbstractWorkspacePathTool(WorkspaceService workspaceService,
                                        WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        this.workspaceService = workspaceService;
        this.workspaceRuntimeOptions = workspaceRuntimeOptions;
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> requireInputMap(Object input) {
        if (!(input instanceof Map<?, ?> rawMap)) {
            throw new WorkspaceAccessException(getName() + " 参数格式错误，必须传入对象类型参数。");
        }
        return (Map<String, Object>) rawMap;
    }

    protected Path requireWorkspaceRoot(AgentContext context) {
        if (context != null && StringUtils.isNotBlank(context.getWorkspaceRoot())) {
            return Path.of(context.getWorkspaceRoot()).toAbsolutePath().normalize();
        }
        String sessionId = context == null ? null : context.getSessionId();
        return workspaceService.resolveAndEnsureRoot(sessionId);
    }

    protected Path requireAllowedPath(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.containsKey("path") ? params.get("path") : params.get("file_path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            throw new WorkspaceAccessException(missingPathMessage(params, "[path] or [file_path]"));
        }
        return workspaceService.resolveAllowedPath(requireWorkspaceRoot(context), String.valueOf(pathValue).trim());
    }

    protected Path requireWritablePath(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            throw new WorkspaceAccessException(missingPathMessage(params, "[path]"));
        }
        return workspaceService.resolveWritablePath(requireWorkspaceRoot(context), String.valueOf(pathValue).trim());
    }

    private static String missingPathMessage(Map<String, Object> params, String required) {
        return "path is required (received keys: " + params.keySet() + "; required: " + required + ")";
    }

    /**
     * 工具描述尾部追加 cwd。
     */
    /** 成功：结构化 llmData，由中央 serialize_for_llm 输出 JSON。 */
    protected ToolResultPayload okResult(Map<String, Object> fields) {
        return ToolResultPayload.okData(getName(), fields);
    }

    /** 失败：使用 Error 前缀并保留原始错误消息。 */
    protected ToolResultPayload failResult(String message) {
        Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("type", "tool_error");
        detail.put("tool", getName());
        detail.put("message", message);
        return ToolResultPayload.failureFrom(message, detail);
    }

    /** 参数误用：保留错误码和建议动作，让 Agent 下一步直接换工具/换参数。 */
    protected ToolResultPayload argumentError(String errorCode, String message, String suggestion) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "tool_error");
        detail.put("tool", getName());
        detail.put("errorCode", errorCode);
        detail.put("message", message);
        detail.put("suggestion", suggestion);
        return ToolResultPayload.failureFrom(message, detail);
    }

    /** Agent 可见路径：skills/... 或会话相对路径。 */
    protected String toAgentPath(Path absolutePath, AgentContext context) {
        try {
            return workspaceService.toAgentVisiblePath(requireWorkspaceRoot(context), absolutePath);
        } catch (Exception e) {
            return absolutePath == null ? null : absolutePath.toString();
        }
    }

    protected String withWorkspaceHint(String description) {
        // 不注入宿主绝对 cwd；契约：无前缀=会话工作区相对路径，skills/=全局技能库
        return description
                + "\nPath contract: paths are relative to the session workspace unless they start with skills/ "
                + "(skills/<name>/... is the global skill library). Never use host absolute paths.";
    }

    protected int readInt(Map<String, Object> params, String fieldName, int defaultValue) {
        Object value = params.get(fieldName);
        if (value == null || String.valueOf(value).isBlank()) {
            return defaultValue;
        }
        return Integer.parseInt(String.valueOf(value).trim());
    }

    protected boolean readBoolean(Map<String, Object> params, String fieldName, boolean defaultValue) {
        Object value = params.get(fieldName);
        if (value == null || String.valueOf(value).isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(String.valueOf(value).trim());
    }

    protected String requestId(AgentContext context) {
        return context == null ? "unknown" : context.getRequestId();
    }

    protected Pattern buildGlobPattern(String pattern) {
        String normalized = pattern.replace("\\", "/");
        StringBuilder regex = new StringBuilder("^");
        for (int index = 0; index < normalized.length(); index++) {
            char currentChar = normalized.charAt(index);
            if (currentChar == '*') {
                boolean doubleStar = index + 1 < normalized.length() && normalized.charAt(index + 1) == '*';
                if (doubleStar) {
                    boolean followedBySlash = index + 2 < normalized.length() && normalized.charAt(index + 2) == '/';
                    if (followedBySlash) {
                        regex.append("(?:.*/)?");
                        index++;
                    } else {
                        regex.append(".*");
                    }
                    index++;
                } else {
                    regex.append("[^/]*");
                }
            } else if (currentChar == '?') {
                regex.append("[^/]");
            } else if ("\\.[]{}()+-^$|".indexOf(currentChar) >= 0) {
                regex.append('\\').append(currentChar);
            } else {
                regex.append(currentChar);
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }

    protected String toRelativePath(Path basePath, Path filePath) {
        return basePath.relativize(filePath).toString().replace('\\', '/');
    }
}
