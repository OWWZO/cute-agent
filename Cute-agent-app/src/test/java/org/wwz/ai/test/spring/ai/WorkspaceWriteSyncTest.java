package org.wwz.ai.test.spring.ai;

import org.wwz.ai.test.support.FsHomeClient;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.dto.FileRequest;
import org.wwz.ai.domain.agent.runtime.dto.FileResponse;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * workspace_write：Home 写入 + 登记（不 upload content）。
 */
public class WorkspaceWriteSyncTest {

    private Path workspaceRoot;
    private FileArtifactPort fileArtifactPort;
    private Printer printer;
    private WorkspaceWriteTool writeTool;
    private AgentContext agentContext;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(Files.createTempDirectory("cute-workspace-write-sync").resolve("1/home/workspace"));
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspaceRoot.getParent().getParent().getParent().toString())
                .build();
        WorkspaceService workspaceService = new WorkspaceService(options, new WorkspacePathGuard(), null, new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        workspaceService.setHomeFileClient(new FsHomeClient(workspaceRoot.getParent().getParent().getParent()));
        writeTool = new WorkspaceWriteTool(workspaceService, options);

        fileArtifactPort = Mockito.mock(FileArtifactPort.class);
        printer = Mockito.mock(Printer.class);

        CuteConfig cuteConfig = new CuteConfig();
        ReflectionTestUtils.setField(cuteConfig, "codeInterpreterUrl", "http://127.0.0.1:1601");

        CuteRuntimeDependencies base = CuteRuntimeTestSupport.runtimeDependencies(cuteConfig);
        CuteRuntimeDependencies deps = base.toBuilder()
                .fileArtifactPort(fileArtifactPort)
                .homeFileClient(new FsHomeClient(
                        workspaceRoot.getParent().getParent().getParent()))
                .build();

        agentContext = AgentContext.builder()
                .requestId("req-write-001")
                .sessionId("session-write-001")
                .rootSessionId("session-root")
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(deps)
                .printer(printer)
                .build();
        agentContext.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .sessionId("session-write-001")
                .requestId("req-write-001")
                .toolCallId("call-write-1")
                .toolName("workspace_write")
                .build());

        Mockito.when(fileArtifactPort.materializeLocalFile(Mockito.eq("http://127.0.0.1:1601"), Mockito.any(FileRequest.class)))
                .thenReturn(FileResponse.builder()
                        .fileName("report.md")
                        .ossUrl("http://127.0.0.1:1601/v1/file_tool/download/session-write-001/report.md")
                        .fileSize(12)
                        .build());
    }

    @Test
    public void shouldWriteHomeAndRegisterWithoutUpload() throws Exception {
        ToolResultPayload result = (ToolResultPayload) writeTool.execute(Map.of(
                "file_path", "out/report.md",
                "content", "hello sync"
        ), agentContext);

        Assert.assertTrue(result.getLlmData() instanceof Map<?, ?>);
        Map<?, ?> resultData = (Map<?, ?>) result.getLlmData();
        Assert.assertEquals("create", resultData.get("type"));
        Assert.assertEquals("out/report.md", resultData.get("filePath"));
        Assert.assertEquals("hello sync", resultData.get("content"));
        Assert.assertNull(resultData.get("originalFile"));
        Assert.assertTrue(((java.util.List<?>) resultData.get("structuredPatch")).isEmpty());
        Assert.assertEquals(Boolean.FALSE, resultData.get("userModified"));
        Assert.assertFalse(resultData.containsKey("registerNote"));
        Assert.assertTrue(Files.isRegularFile(workspaceRoot.resolve("out/report.md")));
        Assert.assertEquals("hello sync", Files.readString(workspaceRoot.resolve("out/report.md"), StandardCharsets.UTF_8));

        Mockito.verify(fileArtifactPort, Mockito.never()).upload(Mockito.anyString(), Mockito.any());
        Assert.assertFalse(agentContext.getVisibleArtifactFiles().isEmpty());
    }
}
