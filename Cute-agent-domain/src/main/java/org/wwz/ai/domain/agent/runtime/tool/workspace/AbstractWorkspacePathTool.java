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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作区路径类工具公共支持（统一 cwd 约束）。
 */
public abstract class AbstractWorkspacePathTool implements BaseTool {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    protected final WorkspaceService workspaceService;
    protected final WorkspaceRuntimeOptions workspaceRuntimeOptions;

    /**
     * Home 文件服务客户端；为 null 或不可用时文件工具直接报错
     * （阶段6旧本地路径已删除）。由工具工厂 setter 注入。
     */
    protected HomeFileClient homeFileClient;

    public void setHomeFileClient(HomeFileClient homeFileClient) {
        this.homeFileClient = homeFileClient;
    }

    protected AbstractWorkspacePathTool(WorkspaceService workspaceService,
                                        WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        this.workspaceService = workspaceService;
        this.homeFileClient = workspaceService == null ? null
                : workspaceService.getHomeFileClient();
        this.workspaceRuntimeOptions = workspaceRuntimeOptions;
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> requireInputMap(Object input) {
        if (!(input instanceof Map<?, ?> rawMap)) {
            throw new WorkspaceAccessException(getName() + " 参数格式错误，必须传入对象类型参数。");
        }
        return (Map<String, Object>) rawMap;
    }

    /**
     * 是否 Home 模式：有合法 userId 且 workspaceRoot 为空或 Home 逻辑
     * 标识（{@code home:<userId>}）。物理路径形态已退役（第三批），
     * 显式自定义根不进 Home 模式，文件工具直接报错。
     */
    protected boolean isHomeMode(AgentContext context) {
        if (context == null || !WorkspaceService.isValidOwnerId(context.getUserId())) {
            return false;
        }
        String root = StringUtils.trimToEmpty(context.getWorkspaceRoot());
        return root.isEmpty()
                || root.equals(workspaceService.homeLogicalId(context.getUserId()));
    }

    /**
     * Home 不可用统一错误：无合法 userId（visitor/未登录）与 Home 服务
     * 不可用分开报，阶段6起不再降级旧本地路径。
     */
    protected ToolResultPayload homeUnavailable(AgentContext context, String toolPrefix) {
        if (context == null || !WorkspaceService.isValidOwnerId(context.getUserId())) {
            return argumentError(toolPrefix + "_unavailable",
                    "File tools need a logged-in user Home; this session has no Home identity.",
                    "Log in and retry; visitor sessions cannot use workspace file tools.");
        }
        return argumentError(toolPrefix + "_unavailable",
                "Home file service unavailable.",
                "Retry later; file tools need the cute-tool Home service.");
    }

    /** workspace 工具是否走 HomeFileClient：Home 模式 + client 可用。 */
    protected boolean useHomeClient(AgentContext context) {
        return homeFileClient != null && homeFileClient.isAvailable() && isHomeMode(context);
    }

    /** Home API 输入：path 相对 cwd，或已换算为 Home 相对（cwd 为 null）。 */
    protected record HomeInput(String path, String cwd) {
    }

    /**
     * 把工具入参路径换算为 Home API 的 (path, cwd)：相对路径以会话 cwd 为基准；
     * skills/... 虚拟路径原样；宿主绝对路径一律拒绝（第三批起 Java
     * 不再派生 Home 物理根做换算，路径契约只有 Home 相对）。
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
        Path candidate;
        try {
            candidate = Path.of(raw);
        } catch (java.nio.file.InvalidPathException e) {
            throw new WorkspaceAccessException(
                    "path must be a concrete file or directory, not a wildcard pattern: "
                            + raw);
        }
        boolean absolute = candidate.isAbsolute() || raw.matches("^[A-Za-z]:.*");
        if (!absolute) {
            return new HomeInput(raw.replace('\\', '/'), cwd);
        }
        throw new WorkspaceAccessException(
                "path is outside allowed roots. Use a workspace-relative path (for example \"src/app.ts\"); "
                        + "reading also accepts \"skills/<name>/...\".");
    }

    /** Home 逻辑路径 → Agent 可见路径（cwd 基准，与本地 toAgentPath 同语义）。 */
    protected String logicalToAgentPath(String logicalPath, AgentContext context) {
        // Agent-visible paths are Home-relative identities
        // (workspace/..., memory/..., skills/...), never cwd-relative:
        // cwd-relativizing workspace/workspace/x to workspace/x made
        // the model read back a different (missing) file, since
        // workspace/... input resolves from the Home root.
        String logical = StringUtils.defaultString(logicalPath).replace('\\', '/');
        return logical.isEmpty() ? "." : logical;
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

    /** 已读登记 key：owner + Home 相对路径的逻辑身份，不含宿主路径。 */
    protected String homeIdentityPath(String logicalPath, AgentContext context) {
        String logical = StringUtils.defaultString(logicalPath);
        if (logical.startsWith("skills/") || "skills".equals(logical)) {
            return logical;
        }
        return "home:" + context.getUserId() + "/" + logical;
    }

    /** HomeInput 对应的逻辑路径（stat 失败时拼 Agent 可见路径用）。 */
    protected String homeLogicalPath(HomeInput input, AgentContext context) {
        if (input.cwd() == null) {
            return input.path();
        }
        if (input.path() == null || input.path().isBlank() || ".".equals(input.path())) {
            return input.cwd();
        }
        if (isHomeRootRelativeHead(input.path())) {
            return input.path();
        }
        return Path.of(input.cwd()).resolve(input.path()).normalize()
                .toString().replace('\\', '/');
    }


    /** Home 根相对头：与 Python HomeResolver 同规则，永不拼 cwd。 */
    protected static boolean isHomeRootRelativeHead(String path) {
        if (path == null) {
            return false;
        }
        String normalized = path.replace('\\', '/');
        if (normalized.startsWith("./")) {
            return false;
        }
        String head = normalized.split("/", 2)[0];
        return head.equals("workspace") || head.equals("memory")
                || head.equals("skills") || head.equals(".cute")
                || normalized.equals("MEMORY.md");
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
            if (String.valueOf(e.getMessage()).toLowerCase().contains("symlink")) {
                return argumentError(toolPrefix + "_symlink_refused", e.getMessage(),
                        "Resolve the symlink and pass the real target path explicitly.");
            }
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

    /**
     * spec 034 第 4 批：workspace_write/edit 命中记忆路径时发事件并投影
     * claims/entries/search；投影失败不回滚已落盘文件（对账兜底），只记日志。
     * skip_memory 上下文（子 Agent/cron）禁止写用户长期画像：直接拒绝投影
     * 并在结果层由调用方感知——此处只跳过投影，文件写入本身由
     * LtmMemoryGuard 在工具分发层拦截记忆路径。
     */
    /** skip_memory 上下文（子 Agent/cron）禁止写用户长期画像文件。 */
    protected boolean memoryWriteDenied(AgentContext context, String logicalPath) {
        return org.wwz.ai.domain.agent.memory.file.MemoryPaths
                .normalize(logicalHomePath(logicalPath)) != null
                && org.wwz.ai.domain.agent.memory.ltm.LtmMemoryGuard.isSkipMemory(context);
    }

    protected void notifyMemoryProjection(AgentContext context, String logicalPath) {
        try {
            String normalized = org.wwz.ai.domain.agent.memory.file.MemoryPaths
                    .normalize(logicalHomePath(logicalPath));
            if (normalized == null || context == null
                    || context.getRuntimeDependencies() == null) {
                return;
            }
            var port = context.getRuntimeDependencies().getOptionalMemoryIndexPort();
            if (port != null && context.getUserId() != null) {
                port.onMemoryFileWritten(context.getUserId(), normalized,
                        context.getSessionId(), "inline");
            }
        } catch (RuntimeException e) {
            log.warn("memory projection after workspace write failed path={}: {}",
                    logicalPath, e.toString());
        }
    }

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

    protected String withWorkspaceHint(String description) {
        return description
                + "\nPath contract: ALL paths are Home-relative POSIX paths "
                + "(workspace/..., memory/..., skills/..., .cute/...). "
                + "workspace/accept-1230/report.md means exactly that path under the Home root; "
                + "never write workspace/workspace/... unless a real nested directory is intended. "
                + "Bare relative paths resolve under the session cwd (default workspace/). "
                + "Returned paths use the same Home-relative form and can be passed back verbatim. "
                + "Shell/code execution also starts at the Home root, so the same "
                + "workspace/... path works there; do not drop or duplicate the workspace/ prefix. "
                + "workspace_cd only affects workspace_* tools: exec_command/host_cli/code_execution "
                + "always start at the Home root, where a bare filename resolves at the Home root, "
                + "not under workspace/.";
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
}
