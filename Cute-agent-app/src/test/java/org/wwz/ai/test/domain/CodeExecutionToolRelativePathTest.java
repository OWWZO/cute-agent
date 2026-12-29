package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.CodeExecutionTool;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.util.Map;

public class CodeExecutionToolRelativePathTest {

    @Test
    public void shouldPreserveRelativePathForGeneratedFile() {
        RemoteHttpPort httpPort = request -> """
                {"status":"ok","stdout":"chart created","stderr":"","result":null,
                 "fileInfo":[{"fileName":"chart.png","relativePath":"test-page/screens/chart.png",
                 "domainUrl":"https://file.example.com/preview/chart.png",
                 "ossUrl":"https://file.example.com/download/chart.png","fileSize":42}],
                 "workspaceSync":{"backend":"e2b","status":"ok","deletedLocal":["tmp/old.txt"]},
                 "deletedFiles":[{"relativePath":"tmp/old.txt","status":"synced"}]}
                """;
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-relative")
                .sessionId("session-code-relative")
                .userId("user-code-relative")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-relative")
                .toolName("code_execution")
                .build();

        ToolResultPayload payload;
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            payload = (ToolResultPayload) new CodeExecutionTool()
                    .execute(Map.of("source", "result = 1"), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        Assert.assertFalse(payload.getFailed());
        Assert.assertEquals("test-page/screens/chart.png",
                context.getVisibleArtifactFiles().get(0).getRelativePath());
        Assert.assertTrue(JSON.toJSONString(payload.getLlmData())
                .contains("\"relative_path\":\"test-page/screens/chart.png\""));
        Assert.assertTrue(JSON.toJSONString(payload.getLlmData())
                .contains("\"workspace_sync\""));
        Assert.assertTrue(JSON.toJSONString(payload.getLlmData())
                .contains("\"deleted_files\""));
    }

    @Test
    public void shouldRegisterHomeArtifactWithTicketedContentPreviewUrl() {
        RemoteHttpPort httpPort = request -> """
                {"status":"ok","stdout":"done","stderr":"","result":null,
                 "fileInfo":[{"fileName":"report.md",
                 "relativePath":"workspace/e2e-flow-20261229/report.md",
                 "domainUrl":"http://127.0.0.1:1601/v1/file_tool/preview/session-x/e2e-flow-20261229/report.md?ticket=legacy",
                 "ossUrl":"http://127.0.0.1:1601/v1/file_tool/download/session-x/e2e-flow-20261229/report.md?ticket=legacy",
                 "fileSize":497}]}
                """;
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-code-home")
                .sessionId("session-code-home")
                .userId("user-code-home")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-code-home")
                .toolName("code_execution")
                .build();
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            new CodeExecutionTool().execute(Map.of("source", "result = 1"), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }
        org.wwz.ai.domain.agent.runtime.dto.File file =
                context.getVisibleArtifactFiles().get(0);
        Assert.assertEquals("workspace/e2e-flow-20261229/report.md",
                file.getHomePath());
        Assert.assertEquals("workspace/e2e-flow-20261229/report.md",
                file.getRelativePath());
        Assert.assertTrue(file.getDomainUrl(),
                file.getDomainUrl().startsWith("/api/agent/workspace/"));
        Assert.assertTrue(file.getDomainUrl(),
                file.getDomainUrl().contains(
                        "path=workspace%2Fe2e-flow-20261229%2Freport.md"));
        Assert.assertTrue(file.getDomainUrl(),
                file.getDomainUrl().contains("&ticket="));
        Assert.assertFalse(file.getDomainUrl().contains("file_tool"));
    }
}
