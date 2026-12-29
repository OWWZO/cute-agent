package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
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

    /**
     * Home 文件服务客户端（阶段1读路径）；为 null 或不可用时 read/list
     * 走旧本地路径（过渡期，测试兼容）。由工具工厂 setter 注入。
     */
    protected HomeFileClient homeFileClient;

    public void setHomeFileClient(HomeFileClient homeFileClient) {
        this.homeFileClient = homeFileClient;
    }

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
        String userId = context == null ? null : context.getUserId();
        return workspaceService.resolveSessionHomeRoot(sessionId, userId);
    }

    /**
     * 是否 Home 模式：有合法 userId 且 workspaceRoot 正是该用户 Home 物理根
     * （或尚未填充、将由 requireWorkspaceRoot 解析为 Home 根）。
     * 显式自定义 workspaceRoot 时不进 Home 模式，沿用旧本地语义。
     */
    protected boolean isHomeMode(AgentContext context) {
        if (context == null || !WorkspaceService.isValidOwnerId(context.getUserId())) {
            return false;
        }
        if (StringUtils.isBlank(context.getWorkspaceRoot())) {
            return true;
        }
        return workspaceService.isHomeRoot(context.getUserId(), context.getWorkspaceRoot());
    }

    /** workspace 工具是否走 HomeFileClient：Home 模式 + client 可用。 */
    protected boolean useHomeClient(AgentContext context) {
        return homeFileClient != null && homeFileClient.isAvailable() && isHomeMode(context);
    }

    /**
     * 相对路径解析基准：Home 模式为 Home/<cwd> 物理目录（过渡期本地工具
     * 与 Home API 读路径共用同一 cwd 语义，阶段2/3 逐个切 API 后删除），
     * 否则为 workspaceRoot 本身。
     */
    protected Path requireCwdRoot(AgentContext context) {
        Path root = requireWorkspaceRoot(context);
        if (!isHomeMode(context)) {
            return root;
        }
        String cwd = WorkspaceService.normalizeCwd(context.getCwd());
        Path cwdRoot = cwd == null ? root.resolve(WorkspacePaths.DEFAULT_CWD)
                : root.resolve(cwd);
        try {
            Files.createDirectories(cwdRoot);
        } catch (Exception ignored) {
            // 目录建不出来时后续路径守卫/IO 会给出具体错误，这里不掩盖。
        }
        return cwdRoot.normalize();
    }

    /** Home API 输入：path 相对 cwd，或已换算为 Home 相对（cwd 为 null）。 */
    protected record HomeInput(String path, String cwd) {
    }

    /**
     * 把工具入参路径换算为 Home API 的 (path, cwd)：相对路径以会话 cwd 为基准；
     * skills/... 虚拟路径原样；Home 内绝对路径换算为 Home 相对；
     * Home 外绝对路径按旧本地语义拒绝（不暴露宿主路径）。
     */
    protected HomeInput toHomeInput(String rawPath, AgentContext context) {
        String raw = StringUtils.trimToEmpty(rawPath);
        String cwd = WorkspaceService.normalizeCwd(context == null ? null : context.getCwd());
        if (cwd == null) {
            cwd = WorkspacePaths.DEFAULT_CWD;
        }
        if (raw.startsWith("skills/") || "skills".equals(raw)) {
            return new HomeInput(raw, cwd);
        }
        Path candidate = Path.of(raw);
        boolean absolute = candidate.isAbsolute() || raw.matches("^[A-Za-z]:.*");
        if (!absolute) {
            return new HomeInput(raw.replace('\\', '/'), cwd);
        }
        Path homeRoot = workspaceService.resolveHomeRoot(context.getUserId());
        Path abs = candidate.toAbsolutePath().normalize();
        if (abs.startsWith(homeRoot)) {
            return new HomeInput(homeRoot.relativize(abs).toString().replace('\\', '/'), null);
        }
        throw new WorkspaceAccessException(
                "path is outside allowed roots. Use a workspace-relative path (for example \"src/app.ts\"); "
                        + "reading also accepts \"skills/<name>/...\".");
    }

    /** Home 逻辑路径 → Agent 可见路径（cwd 基准，与本地 toAgentPath 同语义）。 */
    protected String logicalToAgentPath(String logicalPath, AgentContext context) {
        String logical = StringUtils.defaultString(logicalPath).replace('\\', '/');
        if (logical.startsWith("skills/") || "skills".equals(logical)) {
            return logical;
        }
        String cwd = WorkspaceService.normalizeCwd(context == null ? null : context.getCwd());
        if (cwd == null) {
            cwd = WorkspacePaths.DEFAULT_CWD;
        }
        if (logical.isEmpty() || logical.equals(cwd)) {
            return logical.isEmpty() && !cwd.isEmpty() ? ".." : ".";
        }
        Path rel = Path.of(cwd).relativize(Path.of(logical));
        String text = rel.toString().replace('\\', '/');
        return text.isEmpty() ? "." : text;
    }


    /**
     * 文件身份 homePath（阶段2子段C）：相对用户 Home 的逻辑 POSIX 路径
     * （如 {@code workspace/reports/a.md}），与面板 relativePath、产物
     * relativePath 同一基准。展示层只认它定位文件，不再拿 cwd 相对的
     * filePath 猜。非 Home 模式或 Home 外路径返回 null（不下发假身份）。
     */
    protected String toHomePath(Path absolutePath, AgentContext context) {
        if (absolutePath == null || !isHomeMode(context)) {
            return null;
        }
        Path homeRoot = workspaceService.resolveHomeRoot(context.getUserId());
        Path abs = absolutePath.toAbsolutePath().normalize();
        if (!abs.startsWith(homeRoot) || abs.equals(homeRoot)) {
            return null;
        }
        return homeRoot.relativize(abs).toString().replace('\\', '/');
    }

    /** Home API 返回的逻辑路径即 homePath；只做归一与越界拒绝，不换算基准。 */
    protected static String logicalHomePath(String logicalPath) {
        String logical = StringUtils.defaultString(logicalPath).trim()
                .replace('\\', '/');
        while (logical.startsWith("./")) {
            logical = logical.substring(2);
        }
        if (logical.isEmpty() || logical.startsWith("/")
                || logical.contains("../") || logical.endsWith("/..")
                || "..".equals(logical)) {
            return null;
        }
        return logical;
    }

    /** homePath 为空时不写字段，旧结果形状保持不变。 */
    protected static void putHomePath(Map<String, Object> data, String homePath) {
        if (data != null && StringUtils.isNotBlank(homePath)) {
            data.put("homePath", homePath);
        }
    }

    /** Home 逻辑路径对应的过渡期物理路径（已读登记 key 与本地登记共用）。 */
    protected String homeAbsolutePath(String logicalPath, AgentContext context) {
        String logical = StringUtils.defaultString(logicalPath);
        if (logical.startsWith("skills/") || "skills".equals(logical)) {
            return logical;
        }
        return workspaceService.resolveHomeRoot(context.getUserId())
                .resolve(logical).normalize().toString();
    }

    /** HomeInput 对应的逻辑路径（stat 失败时拼 Agent 可见路径用）。 */
    protected String homeLogicalPath(HomeInput input, AgentContext context) {
        if (input.cwd() == null) {
            return input.path();
        }
        if (input.path() == null || input.path().isBlank() || ".".equals(input.path())) {
            return input.cwd();
        }
        if (input.path().startsWith("skills/") || "skills".equals(input.path())) {
            return input.path();
        }
        return Path.of(input.cwd()).resolve(input.path()).normalize()
                .toString().replace('\\', '/');
    }

    /** 搜索起点 HomeInput：path 缺省为会话 cwd 本身。 */
    protected HomeInput homeSearchInput(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("path");
        String rawPath = pathValue == null ? "" : String.valueOf(pathValue).trim();
        if (rawPath.isBlank()) {
            String cwd = WorkspaceService.normalizeCwd(context.getCwd());
            return new HomeInput("", cwd == null ? WorkspacePaths.DEFAULT_CWD : cwd);
        }
        return toHomeInput(rawPath, context);
    }

    /**
     * Home 错误 → 工具错误：语义错误码原样透传（OLD_STRING_NOT_FOUND 等
     * 与本地路径同码），路径非法转 invalid_path，服务不可用转 unavailable。
     */
    protected ToolResultPayload homeError(String toolPrefix, HomeClientException e,
                                          String suggestion) {
        String code = e.getErrorCode() == null ? toolPrefix + "_execute_failed" : e.getErrorCode();
        if ("HOME_PATH_INVALID".equals(code)) {
            return argumentError(toolPrefix + "_invalid_path", e.getMessage(), suggestion);
        }
        if ("HOME_UNAVAILABLE".equals(code)) {
            return argumentError(toolPrefix + "_unavailable",
                    "Home file service unavailable: " + e.getMessage(),
                    "Retry later; file tools need the cute-tool Home service.");
        }
        if ("HOME_READONLY".equals(code)) {
            return argumentError(toolPrefix + "_readonly", e.getMessage(),
                    "System skills are read-only; write under workspace/ or your own skills/ instead.");
        }
        return argumentError(code, e.getMessage(), suggestion);
    }

    protected Path requireAllowedPath(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.containsKey("path") ? params.get("path") : params.get("file_path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            throw new WorkspaceAccessException(missingPathMessage(params, "[path] or [file_path]"));
        }
        return workspaceService.resolveAllowedPath(
                requireWorkspaceRoot(context), requireCwdRoot(context),
                String.valueOf(pathValue).trim());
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
                ? workspaceService.resolveWritablePath(
                        requireWorkspaceRoot(context), requireCwdRoot(context), raw)
                : workspaceService.resolveAllowedPath(
                        requireWorkspaceRoot(context), requireCwdRoot(context), raw);
    }

    /**
     * Glob/Grep 的搜索起点：缺省为工作区根。
     */
    protected Path resolveSearchPath(Map<String, Object> params, AgentContext context) {
        Object pathValue = params.get("path");
        if (pathValue == null || String.valueOf(pathValue).isBlank()) {
            // glob/grep 阶段1不切 Home API（阶段2语义移植），但 workspaceRoot
            // 已指向共享 Home 物理根、搜索起点为 cwd，天然与其它会话共享。
            return requireCwdRoot(context);
        }
        return workspaceService.resolveAllowedPath(
                requireWorkspaceRoot(context), requireCwdRoot(context),
                String.valueOf(pathValue).trim());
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
            return workspaceService.toAgentVisiblePath(
                    requireWorkspaceRoot(context), requireCwdRoot(context), absolutePath);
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
