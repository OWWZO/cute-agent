package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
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
        return post(context, "/v1/shell/sessions",
                JSON.toJSONString(body), 660_000L);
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
                JSON.toJSONString(body), request.getYieldTimeMs() + 30_000L);
    }

    @Override
    public ShellSessionResult terminate(ShellInputRequest request, AgentContext context) {
        String sessionId = ShellSessionIds.requireValid(request.getSessionId());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ownerKey", request.getOwnerKey());
        body.put("scopeId", request.getScopeId());
        body.put("reason", StringUtils.defaultIfBlank(request.getReason(), "task_stop"));
        return post(context, "/v1/shell/sessions/" + sessionId + "/terminate",
                JSON.toJSONString(body), 30_000L);
    }

    private ShellSessionResult post(AgentContext context, String path, String body,
                                    long readTimeoutMs) {
        try {
            CuteConfig config = context.getRuntimeDependencies().requireCuteConfig();
            String endpoint = SandboxRemoteEndpoint.toolUrl(
                    config.getCodeInterpreterUrl(), path);
            String response = context.getRuntimeDependencies().requireRemoteHttpPort().execute(
                    RemoteHttpRequest.builder()
                            .method("POST")
                            .url(endpoint)
                            .headers(Map.of("Content-Type", "application/json"))
                            .body(body)
                            .connectTimeoutSeconds(60L)
                            .readTimeoutSeconds(Math.max(30L, readTimeoutMs / 1000L))
                            .writeTimeoutSeconds(60L)
                            .callTimeoutSeconds(Math.max(30L, readTimeoutMs / 1000L))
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
                    .build();
        } catch (ShellSessionException e) {
            throw e;
        } catch (Exception e) {
            log.warn("shell session request failed path={} error={}",
                    path, e.getClass().getSimpleName());
            throw new ShellSessionException(
                    "SHELL_BACKEND_UNAVAILABLE", "shell 会话请求失败: " + e.getMessage());
        }
    }
}
