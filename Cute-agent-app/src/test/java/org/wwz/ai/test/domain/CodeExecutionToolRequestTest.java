package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.tool.common.CodeExecutionTool;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.Map;

public class CodeExecutionToolRequestTest {

    @Test
    public void memoryBytesIsNeitherExposedNorForwarded() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"status":"ok","stdout":"","stderr":"","result":null,"fileInfo":[]}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-memory-bytes")
                .sessionId("session-code-memory-bytes")
                .userId("user-code-memory-bytes")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-memory-bytes")
                .toolName("code_execution")
                .build();
        CodeExecutionTool tool = new CodeExecutionTool();

        Map<?, ?> properties = (Map<?, ?>) tool.toParams().get("properties");
        Assert.assertFalse("memoryBytes 不应再暴露给模型", properties.containsKey("memoryBytes"));

        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            tool.execute(Map.of(
                    "intent", "验证无效内存参数不会透传",
                    "source", "print(1)",
                    "memoryBytes", 0
            ), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        com.alibaba.fastjson.JSONObject request = JSON.parseObject(capturedBody.get());
        Assert.assertFalse("memoryBytes 不应转发给 cute-tool", request.containsKey("memoryBytes"));
    }

    @Test
    public void workspaceFileRequestAlwaysIncludesNonBlankStringSource() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"status":"ok","stdout":"","stderr":"","result":null,"fileInfo":[]}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-workspace-file")
                .sessionId("session-code-workspace-file")
                .userId("user-code-workspace-file")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-workspace-file")
                .toolName("code_execution")
                .build();

        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            new CodeExecutionTool().execute(Map.of(
                    "intent", "运行工作区脚本并生成结果文件",
                    "workspaceFile", "scripts/run.py"
            ), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        com.alibaba.fastjson.JSONObject request = JSON.parseObject(capturedBody.get());
        Assert.assertTrue("source 必须是必填字段", request.containsKey("source"));
        Assert.assertTrue("source 必须是字符串", request.get("source") instanceof String);
        Assert.assertFalse("source 必须满足远端 min_length=1", request.getString("source").isBlank());
        Assert.assertEquals("scripts/run.py", request.getString("workspaceFile"));
        Assert.assertFalse("intent 只属于工具调用元数据，不能传给沙箱", request.containsKey("intent"));
    }

    @Test
    public void modelCannotSmuggleServerOnlyFields() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"status":"ok","stdout":"","stderr":"","result":null,"fileInfo":[]}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-smuggle")
                .sessionId("session-code-smuggle")
                .userId("user-code-smuggle")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-smuggle")
                .toolName("code_execution")
                .build();

        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            new CodeExecutionTool().execute(Map.of(
                    "intent", "尝试夹带服务端字段",
                    "source", "print(1)",
                    "skillLibraryRoot", "/etc",
                    "fileNames", java.util.List.of("secret.txt"),
                    "importTier", "full",
                    "resetWorkspace", Boolean.TRUE
            ), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        com.alibaba.fastjson.JSONObject request = JSON.parseObject(capturedBody.get());
        Assert.assertFalse("技能库目录不再传物理路径", request.containsKey("skillLibraryRoot"));
        Assert.assertFalse("Home 物理路径不再传给 Python", request.containsKey("workspaceRoot"));
        Assert.assertEquals("user-code-smuggle", request.getString("ownerId"));
        Assert.assertFalse(request.containsKey("fileNames"));
        Assert.assertFalse(request.containsKey("importTier"));
        Assert.assertFalse(request.containsKey("resetWorkspace"));
        Assert.assertEquals("session-code-smuggle", request.getString("sessionId"));
        Assert.assertEquals("print(1)", request.getString("source"));
    }
}
