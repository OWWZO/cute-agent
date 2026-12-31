package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.common.SandboxOwnerResolver;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;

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

    /** 本地 Bash/Shell 的 Home 物理根（第三批范围外，王明确先不管）；无 Home 身份直接报错。 */
    public static String workspaceRoot(AgentContext context) {
        if (context == null || context.homePhysicalRoot() == null) {
            throw new ShellSessionException("SHELL_OWNER_MISSING", "缺少用户 Home，无法执行命令");
        }
        return context.homePhysicalRoot().toString();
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
        data.put("ok", isChannelSuccess(result));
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

    /**
     * {@code ok} 只表示执行通道成功，不表示命令本身成功。
     *
     * <p>断言失败、grep 无命中、测试红这类非零退出码是命令的业务结果：
     * 通道把输出和退出码完整带回来了，工具调用就是成功的，退出码经
     * {@code exit_code} / {@code command_exit_code} 交给模型判断。把非零
     * 退出码写成 {@code ok=false} 会被管线升级成账本失败、前端爆红，
     * 一次正常探活就刷一串红。
     *
     * <p>通道失败仍是 {@code ok=false}：超时被杀、会话 lost/terminated、
     * 退出码未知（进程被外部 kill / handle 异常，模型会基于假成功继续
     * 推理，比直接失败更危险）、工作区同步失败（sync_warning）。
     * 运行中（还没退出）通道是通的，同样 {@code ok=true}。
     */
    private static boolean isChannelSuccess(ShellSessionResult result) {
        if (result == null || result.isTimedOut()
                || StringUtils.isNotBlank(result.getSyncWarning())) {
            return false;
        }
        String status = result.getStatus();
        if ("exited".equals(status)) {
            return result.getExitCode() != null;
        }
        if ("idle".equals(status) && "done".equals(result.getCommandStatus())) {
            return result.getCommandExitCode() != null;
        }
        return switch (status == null ? "" : status) {
            case "starting", "running", "running_command", "queued",
                    "syncing", "exiting", "idle" -> true;
            default -> false;
        };
    }
}
