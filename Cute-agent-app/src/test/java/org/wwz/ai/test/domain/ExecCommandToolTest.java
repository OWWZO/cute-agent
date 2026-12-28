package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.ExecCommandTool;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.WriteStdinTool;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskStopTool;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class ExecCommandToolTest {

    @Test
    public void startRegistersShellSessionAndPassesNoIntent() {
        AtomicReference<String> url = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        RemoteHttpPort port = request -> {
            url.set(request.getUrl());
            body.set(request.getBody());
            return """
                    {"sessionId":"sh_1","commandId":"cmd_1","status":"running",
                     "output":"building","cursor":8,"backend":"e2b-pipe","pty":false}
                    """;
        };
        AgentContext context = context(port);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "intent", "跑构建",
                "command", "npm run build",
                "yield_time_ms", 1000
        ), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(url.get().endsWith("/v1/shell/sessions"));
        JSONObject request = JSON.parseObject(body.get());
        Assert.assertFalse(request.containsKey("intent"));
        Assert.assertEquals("npm run build", request.getString("command"));
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("running", data.get("status"));
        // ok 是执行通道成功：进程还在跑、通道是通的，不是失败。
        Assert.assertEquals(Boolean.TRUE, data.get("ok"));
        Assert.assertEquals("sh_1", data.get("session_id"));
        RuntimeBackgroundTask task = context.requireBackgroundTasks().get("sh_1").orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.TYPE_LOCAL_SHELL, task.getType());
        // 主 Agent 派的 shell 归主 Agent 名下，收尾查账才能查到它还在跑。
        Assert.assertEquals("session-shell", task.getOwnerAgentId());
        Assert.assertEquals("session-shell", task.getParentAgentId());
        Assert.assertTrue(context.requireBackgroundTasks()
                .listRunningOwnedBy("session-shell").stream()
                .anyMatch(t -> "sh_1".equals(t.getId())));
    }

    @Test
    public void subAgentShellTaskIsOwnedBySubAgent() {
        // 中间子 Agent A 后台跑 shell：任务必须记在 A 名下，
        // 否则 A 写最终回复时查不到未完 shell、会抢先回传主 Agent。
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_sub","commandId":"cmd_sub","status":"running",
                 "output":"working","cursor":7,"backend":"e2b-pipe","pty":false}
                """;
        AgentContext context = context(port);
        context.setSubAgentIdentity("agent-a", "general-purpose", "sub_agent-a", "tool-1");
        context.setTreeIdentity("session-root", 1, "session-root", "task-a");
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "command", "sleep 60",
                "yield_time_ms", 1000
        ), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        RuntimeBackgroundTask task = context.requireBackgroundTasks().get("sh_sub").orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.TYPE_LOCAL_SHELL, task.getType());
        Assert.assertEquals("agent-a", task.getOwnerAgentId());
        Assert.assertEquals("agent-a", task.getParentAgentId());
        Assert.assertEquals("session-root", task.getRootSessionId());
        Assert.assertEquals(Integer.valueOf(1), task.getDelegationDepth());
        Assert.assertTrue(context.requireBackgroundTasks()
                .listRunningOwnedBy("agent-a").stream()
                .anyMatch(t -> "sh_sub".equals(t.getId())));
    }

    @Test
    public void userStopDuringStartCancelsCallAndTerminatesSession() throws Exception {
        RunCancellation token = new RunCancellation();
        AtomicBoolean callCancelled = new AtomicBoolean(false);
        AtomicReference<String> terminateUrl = new AtomicReference<>();
        AtomicReference<String> terminateBody = new AtomicReference<>();
        CountDownLatch terminated = new CountDownLatch(1);
        RemoteHttpPort port = request -> {
            if (request.getUrl().endsWith("/terminate")) {
                terminateUrl.set(request.getUrl());
                terminateBody.set(request.getBody());
                terminated.countDown();
                return "{\"sessionId\":\"sh_x\",\"status\":\"terminated\"}";
            }
            // 模拟 OkHttp 适配器把 Call.cancel 挂到注册器上，然后用户点停止。
            Assert.assertNotNull(request.getAbortHookRegistrar());
            request.getAbortHookRegistrar().apply(() -> callCancelled.set(true));
            token.cancel(RunCancellation.REASON_USER_STOP);
            return """
                    {"sessionId":"sh_x","commandId":"cmd_x","status":"running_command",
                     "output":"","cursor":0,"backend":"e2b-pipe","pty":false}
                    """;
        };
        AgentContext context = context(port);
        context.control().bindCancellation(token);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));

        tool.execute(Map.of("command", "sleep 60", "yield_time_ms", 1000), context);

        Assert.assertTrue("停止必须 cancel 在途 OkHttp call", callCancelled.get());
        Assert.assertTrue("停止必须 terminate Python 会话",
                terminated.await(2, TimeUnit.SECONDS));
        Assert.assertTrue(terminateUrl.get().contains("/v1/shell/sessions/sh_"));
        Assert.assertTrue(terminateBody.get().contains("user_stop_abort"));
    }

    @Test
    public void writeStdinRegistersBackgroundTaskWhenCommandStillRunning() {
        // tty 首条短命令同步完成不注册；第二条长命令 write_stdin yield 到期
        // 转后台时必须注册，否则 completion 到达时任务不存在、通知被丢。
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_tty_second","commandId":"cmd_second","status":"running_command",
                 "commandStatus":"running","output":"working","cursor":7,
                 "backend":"e2b-pty","pty":true,"syncPending":true}
                """;
        AgentContext context = context(port);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();

        ToolResultPayload payload = (ToolResultPayload) new WriteStdinTool(options).execute(
                Map.of("session_id", "sh_tty_second", "chars", "sleep 60\n"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        RuntimeBackgroundTask task = context.requireBackgroundTasks()
                .get("sh_tty_second").orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_RUNNING, task.getStatus());
        Assert.assertEquals(RuntimeBackgroundTask.TYPE_LOCAL_SHELL, task.getType());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(Boolean.TRUE, data.get("sync_pending"));
    }

    @Test
    public void writeStdinCompletesBackgroundTaskOnExit() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_2","commandId":"cmd_2","status":"exited",
                 "output":"done","exitCode":0,"cursor":4,"backend":"e2b-pipe","pty":false}
                """;
        AgentContext context = context(port);
        context.requireBackgroundTasks().registerShellSession(
                "sh_2", "echo done", context.getSessionId(), context.getRequestId(), null, context.getSessionId(), context.getSessionId(), 0);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();

        ToolResultPayload payload = (ToolResultPayload) new WriteStdinTool(options).execute(
                Map.of("session_id", "sh_2", "chars", ""), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        RuntimeBackgroundTask task = context.requireBackgroundTasks().get("sh_2").orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, task.getStatus());
    }

    @Test
    public void writeStdinSettlesTtyCommandWhenCallbackWasLost() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_tty_poll","commandId":"cmd_tty","status":"idle",
                 "commandStatus":"done","commandExitCode":3,
                 "output":"failed","cursor":6,"backend":"e2b-pty","pty":true}
                """;
        AgentContext context = context(port);
        context.requireBackgroundTasks().registerShellSession(
                "sh_tty_poll", "pytest", context.getSessionId(), context.getRequestId(), null, context.getSessionId(), context.getSessionId(), 0);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();

        ToolResultPayload payload = (ToolResultPayload) new WriteStdinTool(options).execute(
                Map.of("session_id", "sh_tty_poll", "chars", ""), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        RuntimeBackgroundTask task = context.requireBackgroundTasks()
                .get("sh_tty_poll").orElseThrow();
        // 非零退出码是业务结果：后台任务按完成结算，退出码附在输出尾部。
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, task.getStatus());
        Assert.assertNull(task.getErrorMsg());
        Assert.assertTrue(task.getOutput().contains("[exit_code: 3]"));
    }

    @Test
    public void foregroundExitedResponseDoesNotRegisterBackgroundTask() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_fg","commandId":"cmd_fg","status":"exited",
                 "output":"ok","exitCode":0,"cursor":2,"backend":"e2b-pipe","pty":false}
                """;
        AgentContext context = context(port);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "command", "echo ok",
                "yield_time_ms", 1000
        ), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(context.requireBackgroundTasks().get("sh_fg").isEmpty());
    }

    @Test
    public void writeStdinCompletesBackgroundTaskOnNonZeroExit() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_2b","commandId":"cmd_2b","status":"exited",
                 "output":"boom","exitCode":2,"cursor":4,"backend":"e2b-pipe","pty":false}
                """;
        AgentContext context = context(port);
        context.requireBackgroundTasks().registerShellSession(
                "sh_2b", "false", context.getSessionId(), context.getRequestId(), null, context.getSessionId(), context.getSessionId(), 0);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();

        ToolResultPayload payload = (ToolResultPayload) new WriteStdinTool(options).execute(
                Map.of("session_id", "sh_2b", "chars", ""), context);

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        // 通道成功即 ok=true，退出码 2 经 exit_code 交给模型判断。
        Assert.assertEquals(Boolean.TRUE, data.get("ok"));
        Assert.assertEquals(2, data.get("exit_code"));
        RuntimeBackgroundTask task = context.requireBackgroundTasks().get("sh_2b").orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_COMPLETED, task.getStatus());
        Assert.assertNull(task.getErrorMsg());
        Assert.assertTrue(task.getOutput().contains("[exit_code: 2]"));
    }

    @Test
    public void unknownExitCodeIsNotReportedAsSuccess() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_unknown","commandId":"cmd_unknown","status":"exited",
                 "output":"killed","cursor":6,"backend":"e2b-pipe","pty":false}
                """;
        AgentContext context = context(port);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("command", "sleep 100"), context);
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();

        Assert.assertEquals(Boolean.FALSE, data.get("ok"));
        Assert.assertFalse("退出码未知时不能写 0", data.containsKey("exit_code"));
        Assert.assertEquals("unknown", data.get("command_status"));
    }

    @Test
    public void ptyIdleNonZeroExitIsChannelSuccessWithExitCode() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_pty","commandId":"cmd_pty","status":"idle",
                 "commandStatus":"done","output":"failed","commandExitCode":1,
                 "cursor":6,"backend":"e2b-pty","pty":true}
                """;
        AgentContext context = context(port);
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().enabled(false).build();
        ExecCommandTool tool = new ExecCommandTool(options, new SkillVirtualPaths(options));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "command", "false",
                "tty", true,
                "yield_time_ms", 1000
        ), context);

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(Boolean.TRUE, data.get("ok"));
        Assert.assertEquals("idle", data.get("status"));
        Assert.assertEquals("done", data.get("command_status"));
        Assert.assertEquals(1, data.get("command_exit_code"));
        Assert.assertTrue(context.requireBackgroundTasks().get("sh_pty").isEmpty());
    }

    @Test
    public void taskStopStopsShellSession() {
        RemoteHttpPort port = request -> """
                {"sessionId":"sh_3","status":"terminated","output":"","backend":"e2b-pty","pty":true}
                """;
        AgentContext context = context(port);
        context.requireBackgroundTasks().registerShellSession(
                "sh_3", "bash", context.getSessionId(), context.getRequestId(), null, context.getSessionId(), context.getSessionId(), 0);

        ToolResultPayload payload = (ToolResultPayload) new TaskStopTool().execute(
                Map.of("session_id", "sh_3"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        RuntimeBackgroundTask task = context.requireBackgroundTasks().get("sh_3").orElseThrow();
        Assert.assertEquals(RuntimeBackgroundTask.STATUS_STOPPED, task.getStatus());
    }

    @Test
    public void taskStopRejectsBothArguments() {
        AgentContext context = context(request -> "{}");
        ToolResultPayload payload = (ToolResultPayload) new TaskStopTool().execute(
                Map.of("agent_id", "a1", "session_id", "sh_4"), context);

        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
    }

    private static AgentContext context(RemoteHttpPort port) {
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        return AgentContext.builder()
                .requestId("req-shell")
                .sessionId("session-shell")
                .userId("user-shell")
                .workspaceRoot("C:/tmp/shell-ws")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, port))
                .build();
    }
}
