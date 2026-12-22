package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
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

    /**
     * 五工具统一入口：只接受 {@code file_path}，不再兼容旧 path 别名。
     */
    protected Path requireFilePath(Map<String, Object> params, AgentContext context, boolean writable) {
        Object pathValue = params.get("file_path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            throw new WorkspaceAccessException(missingPathMessage(params, "[file_path]"));
        }
        String raw = String.valueOf(pathValue).trim();
        return writable
                ? workspaceService.resolveWritablePath(requireWorkspaceRoot(context), raw)
                : workspaceService.resolveAllowedPath(requireWorkspaceRoot(context), raw);
    }

    /**
     * Glob/Grep 的搜索起点：缺省为工作区根。
     */
    protected Path resolveSearchPath(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            return requireWorkspaceRoot(context);
        }
        return workspaceService.resolveAllowedPath(requireWorkspaceRoot(context), String.valueOf(pathValue).trim());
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

    protected ToolResultPayload accessError(String toolPrefix, WorkspaceAccessException e,
                                            String pathSuggestion) {
        String message = e == null ? "Invalid workspace path" : String.valueOf(e.getMessage());
        String normalized = message.toLowerCase();
        if (normalized.contains("symlink")) {
            return argumentError(toolPrefix + "_symlink_refused", message,
                    "Resolve the symlink and pass the real target path explicitly.");
        }
        if (normalized.contains("must be an integer") || normalized.contains("must be a boolean")
                || normalized.contains("is required")) {
            return argumentError(toolPrefix + "_invalid_argument", message,
                    "Check the argument type and pass a valid value.");
        }
        if (normalized.contains("disabled") || normalized.contains("not configured")
                || normalized.contains("未启用")) {
            return argumentError(toolPrefix + "_unavailable", message,
                    "Enable the workspace/skill configuration, then retry.");
        }
        return argumentError(toolPrefix + "_invalid_path", message, pathSuggestion);
    }

    protected String missingFileMessage(Path filePath) {
        StringBuilder message = new StringBuilder(
                "File does not exist. Note: your current working directory is .");
        String suggestion = findSimilarFilename(filePath);
        if (suggestion != null) {
            message.append(" Did you mean ").append(suggestion).append('?');
        }
        return message.toString();
    }

    private String findSimilarFilename(Path filePath) {
        try {
            Path parent = filePath.getParent();
            if (parent == null || !Files.isDirectory(parent)) {
                return null;
            }
            String targetName = filePath.getFileName().toString();
            String targetStem = stem(targetName);
            List<String> names = new ArrayList<>();
            try (var stream = Files.list(parent)) {
                stream.filter(path -> Files.isRegularFile(path) || Files.isSymbolicLink(path))
                        .map(path -> path.getFileName().toString())
                        .filter(name -> !name.equals(targetName))
                        .forEach(names::add);
            }
            names.sort(Comparator.naturalOrder());
            for (String name : names) {
                if (stem(name).equals(targetStem)) {
                    return name;
                }
            }
            for (String name : names) {
                if (WorkspaceEditMatcher.levenshtein(name, targetName) <= 3) {
                    return name;
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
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
        // 不注入宿主绝对 cwd；契约：相对路径=工作区根，工作区内绝对路径可用，skills/=全局技能库
        return description
                + "\nPath contract: prefer paths relative to the session workspace; absolute paths inside the "
                + "workspace are accepted, paths outside it are rejected; reading and writing also accept "
                + "skills/<name>/... (the global skill library). Returned paths are workspace-relative POSIX "
                + "paths or skills/...";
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
        if (value instanceof Boolean bool) {
            return bool;
        }
        String normalized = String.valueOf(value).trim().toLowerCase();
        if ("true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized)
                || "y".equals(normalized) || "on".equals(normalized)) {
            return true;
        }
        if ("false".equals(normalized) || "0".equals(normalized) || "no".equals(normalized)
                || "n".equals(normalized) || "off".equals(normalized)) {
            return false;
        }
        throw new WorkspaceAccessException(fieldName + " must be a boolean (true/false)");
    }

    protected Integer readOptionalInteger(Map<String, Object> params, String fieldName) {
        Object value = params.get(fieldName);
        if (value == null || (value instanceof String text && text.isBlank())) {
            return null;
        }
        if (value instanceof Number number) {
            double doubleValue = number.doubleValue();
            if (!Double.isFinite(doubleValue) || doubleValue != Math.rint(doubleValue)) {
                throw new WorkspaceAccessException(fieldName + " must be an integer");
            }
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new WorkspaceAccessException(fieldName + " must be an integer");
        }
    }

    protected Long readOptionalLong(Map<String, Object> params, String fieldName) {
        Object value = params.get(fieldName);
        if (value == null || (value instanceof String text && text.isBlank())) {
            return null;
        }
        if (value instanceof Number number) {
            double doubleValue = number.doubleValue();
            if (!Double.isFinite(doubleValue) || doubleValue != Math.rint(doubleValue)) {
                throw new WorkspaceAccessException(fieldName + " must be an integer");
            }
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new WorkspaceAccessException(fieldName + " must be an integer");
        }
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
