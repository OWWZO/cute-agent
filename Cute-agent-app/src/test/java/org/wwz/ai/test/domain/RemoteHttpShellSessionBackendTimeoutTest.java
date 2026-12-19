package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.ExecCommandTool;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class RemoteHttpShellSessionBackendTimeoutTest {

    @Test
    public void startUsesColdStartTimeoutBudget() {
        AtomicReference<RemoteHttpRequest> captured = new AtomicReference<>();
        RemoteHttpPort port = request -> {
            captured.set(request);
            return "{\"sessionId\":\"sh_timeout\",\"status\":\"running\"}";
        };
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));
        tool.execute(Map.of(
                "command", "echo hi",
                "yield_time_ms", 1000
        ), context(port));

        Assert.assertEquals(Long.valueOf(660L), captured.get().getReadTimeoutSeconds());
        Assert.assertEquals(Long.valueOf(660L), captured.get().getCallTimeoutSeconds());
    }

    private static AgentContext context(RemoteHttpPort port) {
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        return AgentContext.builder()
                .requestId("req-shell-timeout")
                .sessionId("session-shell-timeout")
                .userId("user-shell")
                .workspaceRoot("C:/tmp/shell-ws")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, port))
                .build();
    }
}
