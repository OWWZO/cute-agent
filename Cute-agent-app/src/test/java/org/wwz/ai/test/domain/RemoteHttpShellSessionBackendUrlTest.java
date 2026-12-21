package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.RemoteHttpShellSessionBackend;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellInputRequest;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellSessionException;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.ArrayList;
import java.util.List;

public class RemoteHttpShellSessionBackendUrlTest {

    @Test
    public void traversalSessionIdNeverReachesHttpPort() {
        List<RemoteHttpRequest> calls = new ArrayList<>();
        RemoteHttpPort port = request -> {
            calls.add(request);
            return "{}";
        };
        RemoteHttpShellSessionBackend backend = new RemoteHttpShellSessionBackend();
        ShellInputRequest request = ShellInputRequest.builder()
                .sessionId("../completions/1/ack?")
                .ownerKey("user:1")
                .scopeId("scope-1")
                .chars("")
                .yieldTimeMs(250)
                .maxOutputTokens(1000)
                .build();

        try {
            backend.input(request, context(port));
            Assert.fail("expected SHELL_SESSION_ID_INVALID");
        } catch (ShellSessionException e) {
            Assert.assertEquals("SHELL_SESSION_ID_INVALID", e.getErrorCode());
        }
        Assert.assertTrue(calls.isEmpty());
    }

    @Test
    public void validSessionIdKeepsSinglePathSegment() {
        List<RemoteHttpRequest> calls = new ArrayList<>();
        RemoteHttpPort port = request -> {
            calls.add(request);
            return "{\"sessionId\":\"sh_ok\",\"status\":\"idle\"}";
        };
        RemoteHttpShellSessionBackend backend = new RemoteHttpShellSessionBackend();
        ShellInputRequest request = ShellInputRequest.builder()
                .sessionId("sh_ok")
                .ownerKey("user:1")
                .scopeId("scope-1")
                .chars("")
                .yieldTimeMs(250)
                .maxOutputTokens(1000)
                .build();

        backend.input(request, context(port));

        Assert.assertEquals(1, calls.size());
        Assert.assertEquals(
                "http://cute-tool/v1/shell/sessions/sh_ok/input",
                calls.get(0).getUrl());
    }

    private static AgentContext context(RemoteHttpPort port) {
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        return AgentContext.builder()
                .requestId("req-shell-url")
                .sessionId("session-shell-url")
                .userId("user-shell")
                .workspaceRoot("C:/tmp/shell-ws")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, port))
                .build();
    }
}
