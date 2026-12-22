package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.common.SandboxOwnerResolver;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ShellToolSupport {

    private ShellToolSupport() {
    }

    public static String requireOwner(AgentContext context) {
        String owner = SandboxOwnerResolver.resolve(context);
        if (StringUtils.isBlank(owner)) {
            throw new ShellSessionException("SHELL_OWNER_MISSING", "缺少用户身份，无法执行命令");
        }
        return owner;
    }

    public static String workspaceRoot(AgentContext context) {
        return WorkspacePaths.resolveSandboxRoot(
                context.getWorkspaceRoot(), context.fileScopeId()).toString();
    }

    public static String skillLibraryRoot(SkillVirtualPaths paths) {
        if (paths == null || !paths.isEnabled()) {
            return null;
        }
        try {
            return paths.requireLibraryRoot().toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static List<String> disabledSkills(AgentContext context) {
        return context == null || context.getDisabledSkillNames() == null
                ? List.of()
                : new ArrayList<>(context.getDisabledSkillNames());
    }

    public static int resolveYield(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(value).trim());
            return Math.max(250, Math.min(parsed, 30000));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static int resolveTimeout(Object value, SkillRuntimeOptions options) {
        int defaultSec = options == null ? 120 : Math.max(1, options.getBashTimeoutSec());
        int maxSec = options == null ? 600 : Math.max(defaultSec, options.getBashMaxTimeoutSec());
        if (value == null) {
            return maxSec;
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(value).trim());
            return parsed <= 0 ? defaultSec : Math.min(parsed, maxSec);
        } catch (NumberFormatException e) {
            return defaultSec;
        }
    }

    public static int maxOutputTokens(Object value, SkillRuntimeOptions options) {
        int fallback = options == null ? 10000 : Math.max(512, options.getBashOutputMaxChars() / 4);
        if (value == null) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(value).trim());
            return Math.max(256, Math.min(parsed, 500000));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static Map<String, Object> resultData(String toolName, ShellSessionResult result) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", toolName);
        data.put("ok", isCommandSuccess(result));
        data.put("status", result.getStatus());
        // exited 但退出码缺失 = 进程被外部 kill / handle 异常：命令状态必须显式
        // 标成 unknown，不能让前端或模型按 done 处理。
        String commandStatus = result.getCommandStatus();
        if (commandStatus == null && "exited".equals(result.getStatus())
                && result.getExitCode() == null) {
            commandStatus = "unknown";
        }
        data.put("command_status", commandStatus);
        if (StringUtils.isNotBlank(result.getSessionId())) {
            data.put("session_id", result.getSessionId());
        }
        if (StringUtils.isNotBlank(result.getCommandId())) {
            data.put("command_id", result.getCommandId());
        }
        data.put("output", StringUtils.defaultString(result.getOutput()));
        data.put("cursor", result.getCursor());
        if (result.getExitCode() != null) {
            data.put("exit_code", result.getExitCode());
        }
        if (result.getCommandExitCode() != null) {
            data.put("command_exit_code", result.getCommandExitCode());
        }
        data.put("truncated", result.isTruncated());
        if (result.isBufferTruncated()) {
            data.put("buffer_truncated", true);
        }
        data.put("timed_out", result.isTimedOut());
        data.put("backend", StringUtils.defaultString(result.getBackend()));
        data.put("pty", result.isPty());
        data.put("cwd", StringUtils.defaultIfBlank(result.getCwd(), "."));
        if (StringUtils.isNotBlank(result.getSyncWarning())) {
            data.put("sync_warning", result.getSyncWarning());
        }
        if (result.isSyncPending()) {
            data.put("sync_pending", true);
        }
        return data;
    }

    private static boolean isCommandSuccess(ShellSessionResult result) {
        if (result == null) {
            return false;
        }
        String status = result.getStatus();
        if ("exited".equals(status)) {
            // 退出码未知（进程被外部 kill / handle 异常）时不能报成功：
            // 模型会基于假成功继续推理，比直接失败更危险。
            if (result.getExitCode() == null) {
                return false;
            }
            return Integer.valueOf(0).equals(result.getExitCode())
                    && (result.getCommandExitCode() == null
                    || result.getCommandExitCode() == 0);
        }
        if ("idle".equals(status) && "done".equals(result.getCommandStatus())) {
            return Integer.valueOf(0).equals(result.getCommandExitCode());
        }
        return false;
    }
}
