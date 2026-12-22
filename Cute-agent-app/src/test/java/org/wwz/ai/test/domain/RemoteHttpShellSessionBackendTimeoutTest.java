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
    public void startUsesYieldPlusBootstrapTimeoutBudget() {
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

        // yield 1000ms + 120s：Python bootstrap 两次 attempt
        // （40s + 等旧 worker 清理 30s + 重试 40s = 110s）+ settle
        // 短等 2s + 8s 余量。Java 必须晚于 Python 的结构化
        // SHELL_START_TIMEOUT，不能先掐 socket；也不再是 660s 假活窗口。
        Assert.assertEquals(Long.valueOf(121L), captured.get().getReadTimeoutSeconds());
        Assert.assertEquals(Long.valueOf(121L), captured.get().getCallTimeoutSeconds());
        // Java 预生成 sessionId 并挂 abort 注册器，停止时能 cancel + terminate。
        Assert.assertTrue(captured.get().getBody().contains("\"sessionId\":\"sh_"));
        Assert.assertNotNull(captured.get().getAbortHookRegistrar());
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
