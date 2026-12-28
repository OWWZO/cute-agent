package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.CodeExecutionTool;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.ArrayList;
import java.util.Map;

public class CodeExecutionToolTest {

    @Test
    public void shouldExposeUploadedArtifactUrlToLlm() {
        RemoteHttpPort httpPort = request -> """
                {"status":"ok","stdout":"chart created","stderr":"","result":null,
                 "fileInfo":[{"fileName":"chart.png","domainUrl":"https://file.example.com/preview/chart.png","ossUrl":"https://file.example.com/download/chart.png","fileSize":42}]}
                """;
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-001")
                .sessionId("session-code-001")
                .userId("user-code-001")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-001")
                .toolName("code_execution")
                .build();
        CodeExecutionTool tool = new CodeExecutionTool();

        ToolResultPayload payload;
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            payload = (ToolResultPayload) tool.execute(Map.of("source", "result = 1"), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        Assert.assertFalse(payload.getFailed());
        Assert.assertTrue(JSON.toJSONString(payload.getLlmData())
                .contains("https://file.example.com/preview/chart.png"));
        Assert.assertEquals("chart.png", context.getVisibleArtifactFiles().get(0).getFileName());
    }

    @Test
    public void shouldPreserveAbsolutePathsInOutputAndErrors() {
        String windowsPath = "C:\\Users\\WWZ\\project\\output.csv";
        String unixPath = "/home/agent/workspace/error.log";
        String resultPath = "/tmp/generated/chart.png";
        String errorPath = "D:\\runtime\\python\\script.py";
        RemoteHttpPort httpPort = request -> JSON.toJSONString(Map.of(
                "status", "error",
                "stdout", windowsPath,
                "stderr", unixPath,
                "result", resultPath,
                "error", errorPath,
                "fileInfo", java.util.List.of()));
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-paths")
                .sessionId("session-code-paths")
                .userId("user-code-paths")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-paths")
                .toolName("code_execution")
                .build();
        CodeExecutionTool tool = new CodeExecutionTool();

        ToolResultPayload payload;
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            payload = (ToolResultPayload) tool.execute(Map.of("source", "result = 1"), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();

        Assert.assertTrue(payload.getFailed());
        Assert.assertEquals(windowsPath, data.get("stdout"));
        Assert.assertEquals(unixPath, data.get("stderr"));
        Assert.assertEquals(resultPath, data.get("result"));
        Assert.assertEquals(errorPath, data.get("error"));
        Assert.assertEquals(errorPath, payload.getErrorMsg());
    }

    @Test
    public void shouldTreatAssertionFailureAsBusinessResult() {
        // assert 1 == 2：边车 status=error + error_type=runtime + 退出码 1，
        // 与 shell 同口径不记工具失败，详情保留 stderr，模型拿到 exit_code。
        RemoteHttpPort httpPort = request -> JSON.toJSONString(Map.of(
                "status", "error",
                "error_type", "runtime",
                "returncode", 1,
                "exit_code", 1,
                "stdout", "before assert",
                "stderr", "Traceback (most recent call last):\nAssertionError",
                "error", "",
                "fileInfo", java.util.List.of()));
        ToolResultPayload payload = executeWith(httpPort, "assert 1 == 2");
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();

        Assert.assertFalse(payload.getFailed());
        Assert.assertNull(payload.getErrorMsg());
        Assert.assertEquals(Boolean.TRUE, data.get("ok"));
        Assert.assertEquals(1, data.get("exit_code"));
        Assert.assertEquals("before assert", data.get("stdout"));
        Assert.assertTrue(String.valueOf(data.get("stderr")).contains("AssertionError"));
        Assert.assertFalse(data.containsKey("error"));
    }

    @Test
    public void shouldTreatTimeoutAsChannelFailure() {
        RemoteHttpPort httpPort = request -> JSON.toJSONString(Map.of(
                "status", "timeout",
                "error_type", "timeout",
                "stdout", "",
                "stderr", "",
                "error", "execution timed out after 120s",
                "fileInfo", java.util.List.of()));
        ToolResultPayload payload = executeWith(httpPort, "while True: pass");

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("timed out"));
    }

    private static ToolResultPayload executeWith(RemoteHttpPort httpPort, String source) {
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-business")
                .sessionId("session-code-business")
                .userId("user-code-business")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-business")
                .toolName("code_execution")
                .build();
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            return (ToolResultPayload) new CodeExecutionTool()
                    .execute(Map.of("source", source), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }
    }

    @Test
    public void shouldSendAgentContextWorkspaceRootToSandbox() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"status":"ok","stdout":"","stderr":"","result":null,"fileInfo":[]}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        String workspaceRoot = java.nio.file.Path.of(
                        System.getProperty("java.io.tmpdir"), "cute-ws-align", "session-code-001")
                .toAbsolutePath()
                .normalize()
                .toString();
        AgentContext context = AgentContext.builder()
                .requestId("req-code-001")
                .sessionId("session-code-001")
                .userId("user-code-001")
                .workspaceRoot(workspaceRoot)
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-001")
                .toolName("code_execution")
                .build();
        CodeExecutionTool tool = new CodeExecutionTool();

        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            tool.execute(Map.of("source", "result = 1"), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        com.alibaba.fastjson.JSONObject request = JSON.parseObject(capturedBody.get());
        Assert.assertEquals(workspaceRoot, request.getString("workspaceRoot"));
        Assert.assertEquals("session-code-001", request.getString("sessionId"));
        Assert.assertEquals("user:user-code-001", request.getString("ownerKey"));
    }
}
