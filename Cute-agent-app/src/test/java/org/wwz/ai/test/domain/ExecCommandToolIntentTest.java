package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.ExecCommandTool;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class ExecCommandToolIntentTest {

    @Test
    public void intentDoesNotEnterSandboxRequest() {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"sessionId":"sh_1","commandId":"cmd_1","status":"exited",
                     "output":"ok","exitCode":0,"cursor":2,"backend":"e2b-pipe","pty":false}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-exec-intent")
                .sessionId("session-exec-intent")
                .userId("user-exec-intent")
                .workspaceRoot("C:/tmp/exec-ws")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(skillOptions, new SkillVirtualPaths(skillOptions));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "intent", "确认 exec_command 只发送命令本身",
                "command", "echo ok"
        ), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertFalse(JSON.parseObject(capturedBody.get()).containsKey("intent"));
    }
}
