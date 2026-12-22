package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.common.SandboxRemoteEndpoint;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Java 控制面：只转发 session_id 级别的操作，不保存 E2B pid / 输出缓冲。
 */
@Slf4j
public class RemoteHttpShellSessionBackend implements ShellSessionBackend {

    @Override
    public ShellSessionResult start(ShellStartRequest request, AgentContext context) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientRequestId", request.getClientRequestId());
        if (StringUtils.isNotBlank(request.getSessionId())) {
            body.put("sessionId", ShellSessionIds.requireValid(request.getSessionId()));
        }
        body.put("ownerKey", request.getOwnerKey());
        body.put("scopeId", request.getScopeId());
        body.put("command", request.getCommand());
        body.put("cwd", StringUtils.defaultIfBlank(request.getCwd(), "."));
        body.put("workspaceRoot", request.getWorkspaceRoot());
        if (StringUtils.isNotBlank(request.getSkillLibraryRoot())) {
            body.put("skillLibraryRoot", request.getSkillLibraryRoot());
        }
        body.put("disabledSkillNames", request.getDisabledSkillNames());
        body.put("tty", request.isTty());
        body.put("yieldTimeMs", request.getYieldTimeMs());
        body.put("maxOutputTokens", request.getMaxOutputTokens());
        body.put("timeoutSec", request.getTimeoutSec());
        // Python bootstrap：单次 attempt deadline 40s，超时等旧 worker
        // 清理释放 owner 锁（上限 30s）后同 clientRequestId 自动重试
        // 一次（再 40s），bootstrap 最坏 110s；再加 yield 观察窗与
        // settle 短等 2s。Java 给 yield+120s（110+2+8 余量），保证
        // Python 先返回带阶段名的结构化 SHELL_START_TIMEOUT，而不是
        // Java 先掐 socket。旧 660s 让假活拖 11 分钟，不要改回去。
        return post(context, "/v1/shell/sessions",
                JSON.toJSONString(body), request.getYieldTimeMs() + 120_000L,
                new AbortTarget(request.getSessionId(),
                        request.getOwnerKey(), request.getScopeId()));
    }

    @Override
    public ShellSessionResult input(ShellInputRequest request, AgentContext context) {
        String sessionId = ShellSessionIds.requireValid(request.getSessionId());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ownerKey", request.getOwnerKey());
        body.put("scopeId", request.getScopeId());
        if (StringUtils.isNotBlank(request.getCommandId())) {
            body.put("commandId", request.getCommandId());
        }
        body.put("chars", StringUtils.defaultString(request.getChars()));
        body.put("yieldTimeMs", request.getYieldTimeMs());
        body.put("maxOutputTokens", request.getMaxOutputTokens());
        if (request.getCursor() != null) {
            body.put("cursor", request.getCursor());
        }
        return post(context, "/v1/shell/sessions/" + sessionId + "/input",
                JSON.toJSONString(body), request.getYieldTimeMs() + 30_000L,
                new AbortTarget(sessionId, request.getOwnerKey(), request.getScopeId()));
    }

    @Override
    public ShellSessionResult terminate(ShellInputRequest request, AgentContext context) {
        String sessionId = ShellSessionIds.requireValid(request.getSessionId());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ownerKey", request.getOwnerKey());
        body.put("scopeId", request.getScopeId());
        body.put("reason", StringUtils.defaultIfBlank(request.getReason(), "task_stop"));
        // terminate 本身不挂 abort hook，避免停止时递归 terminate。
        return post(context, "/v1/shell/sessions/" + sessionId + "/terminate",
                JSON.toJSONString(body), 30_000L, null);
    }

    /** 在途同步调用被用户停止时要 terminate 的 Python 会话。 */
    private record AbortTarget(String sessionId, String ownerKey, String scopeId) {
    }

    private ShellSessionResult post(AgentContext context, String path, String body,
                                    long readTimeoutMs, AbortTarget abortTarget) {
        Runnable unregisterAbort = null;
        try {
            CuteConfig config = context.getRuntimeDependencies().requireCuteConfig();
            String endpoint = SandboxRemoteEndpoint.toolUrl(
                    config.getCodeInterpreterUrl(), path);
            RemoteHttpPort port = context.getRuntimeDependencies().requireRemoteHttpPort();
            if (abortTarget != null && StringUtils.isNotBlank(abortTarget.sessionId())) {
                // 停止语义：cancel OkHttp（经 abortHookRegistrar）+ terminate
                // Python 会话。hook 必须非阻塞，terminate 投到守护线程；
                // start 还在途、会话未创建时 Python 侧记墓碑自清理。
                String terminateUrl = SandboxRemoteEndpoint.toolUrl(
                        config.getCodeInterpreterUrl(),
                        "/v1/shell/sessions/"
                                + ShellSessionIds.requireValid(abortTarget.sessionId())
                                + "/terminate");
                Map<String, Object> terminateBody = new LinkedHashMap<>();
                terminateBody.put("ownerKey", abortTarget.ownerKey());
                terminateBody.put("scopeId", abortTarget.scopeId());
                terminateBody.put("reason", "user_stop_abort");
                String terminateJson = JSON.toJSONString(terminateBody);
                unregisterAbort = context.registerRunAbort(() -> {
                    Thread thread = new Thread(() -> {
                        try {
                            port.execute(RemoteHttpRequest.builder()
                                    .method("POST")
                                    .url(terminateUrl)
                                    .headers(Map.of("Content-Type", "application/json"))
                                    .body(terminateJson)
                                    .connectTimeoutSeconds(10L)
                                    .readTimeoutSeconds(10L)
                                    .writeTimeoutSeconds(10L)
                                    .callTimeoutSeconds(10L)
                                    .build());
                        } catch (Exception e) {
                            log.warn("shell abort terminate failed sessionId={} error={}",
                                    abortTarget.sessionId(), e.getClass().getSimpleName());
                        }
                    }, "shell-abort-terminate");
                    thread.setDaemon(true);
                    thread.start();
                });
            }
            String response = port.execute(
                    RemoteHttpRequest.builder()
                            .method("POST")
                            .url(endpoint)
                            .headers(Map.of("Content-Type", "application/json"))
                            .body(body)
                            .connectTimeoutSeconds(60L)
                            .readTimeoutSeconds(Math.max(30L, readTimeoutMs / 1000L))
                            .writeTimeoutSeconds(60L)
                            .callTimeoutSeconds(Math.max(30L, readTimeoutMs / 1000L))
                            .abortHookRegistrar(
                                    abortTarget == null ? null : context::registerRunAbort)
                            .build());
            JSONObject json = JSON.parseObject(response);
            if (json == null) {
                throw new ShellSessionException("SHELL_BAD_RESPONSE", "shell 服务返回空响应");
            }
            if (StringUtils.isNotBlank(json.getString("errorCode"))) {
                throw new ShellSessionException(
                        json.getString("errorCode"), json.getString("message"));
            }
            return ShellSessionResult.builder()
                    .sessionId(json.getString("sessionId"))
                    .commandId(json.getString("commandId"))
                    .status(json.getString("status"))
                    .commandStatus(json.getString("commandStatus"))
                    .output(StringUtils.defaultString(json.getString("output")))
                    .cursor(json.getIntValue("cursor"))
                    .exitCode(json.getInteger("exitCode"))
                    .commandExitCode(json.getInteger("commandExitCode"))
                    .truncated(Boolean.TRUE.equals(json.getBoolean("truncated")))
                    .bufferTruncated(Boolean.TRUE.equals(json.getBoolean("bufferTruncated")))
                    .timedOut(Boolean.TRUE.equals(json.getBoolean("timedOut")))
                    .backend(json.getString("backend"))
                    .pty(Boolean.TRUE.equals(json.getBoolean("pty")))
                    .cwd(StringUtils.defaultIfBlank(json.getString("cwd"), "."))
                    .syncWarning(json.getString("syncWarning"))
                    .syncPending(Boolean.TRUE.equals(json.getBoolean("syncPending")))
                    .build();
        } catch (ShellSessionException e) {
            throw e;
        } catch (Exception e) {
            log.warn("shell session request failed path={} error={}",
                    path, e.getClass().getSimpleName());
            throw new ShellSessionException(
                    "SHELL_BACKEND_UNAVAILABLE", "shell 会话请求失败: " + e.getMessage());
        } finally {
            if (unregisterAbort != null) {
                unregisterAbort.run();
            }
        }
    }
}
