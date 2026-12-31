package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamListener;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamSession;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.DeepSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;
import org.wwz.ai.test.support.FsHomeClient;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Java 直读 Home 迁移第二批：DeepSearch 报告流式直写 Home 登记，
 * 以及流式登记统一口径（homePath/带票 previewUrl/超限/撞名/空内容）。
 */
public class DeepSearchHomeStreamTest {

    @Test
    public void finalReportStreamsIntoHomeAndRegistersArtifact() throws Exception {
        Path homeData = Files.createTempDirectory("cute-deep-home");
        Path home = Files.createDirectories(homeData.resolve("1/home"));
        String answer = "# 研究报告\n\n正文内容，含中文与符号 ✓。\n";

        RemoteStreamPort remoteStreamPort = Mockito.mock(RemoteStreamPort.class);
        Mockito.when(remoteStreamPort.openStream(
                        Mockito.any(RemoteStreamRequest.class),
                        Mockito.any(RemoteStreamListener.class)))
                .thenAnswer(inv -> {
                    RemoteStreamListener listener = inv.getArgument(1);
                    listener.onOpen();
                    listener.onLine("data: {\"query\":\"主题\",\"isFinal\":true,"
                            + "\"answer\":\"# 研究报告\\n\\n正文内容，含中文与符号 ✓。\\n\"}");
                    listener.onClosed();
                    return Mockito.mock(RemoteStreamSession.class);
                });

        CuteConfig cuteConfig = new CuteConfig();
        org.springframework.test.util.ReflectionTestUtils.setField(
                cuteConfig, "deepSearchUrl", "http://127.0.0.1:1601");
        org.springframework.test.util.ReflectionTestUtils.setField(
                cuteConfig, "deepSearchPageCount", "5");
        ToolCollection toolCollection = new ToolCollection();
        AgentContext context = AgentContext.builder()
                .requestId("req-deep-1")
                .sessionId("session-deep-1")
                .userId("1").workspaceRoot("home:1")
                .isStream(true)
                .printer(Mockito.mock(Printer.class))
                .toolCollection(toolCollection)
                .runtimeDependencies(CuteRuntimeTestSupport
                        .runtimeDependencies(cuteConfig)
                        .toBuilder()
                        .remoteStreamPort(remoteStreamPort)
                        .homeFileClient(new FsHomeClient(homeData))
                        .build())
                .build();
        toolCollection.setAgentContext(context);
        context.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-deep-1")
                .toolName("deep_search")
                .build());
        try {
            ToolResultPayload payload = (ToolResultPayload) new DeepSearchTool().execute(
                    Map.of("query", "主题", "reportFileName", "研究报告.md"), context);
            Assert.assertFalse(String.valueOf(payload.getErrorMsg())
                    + " llm=" + payload.getLlmData(), payload.getFailed());
        } finally {
            context.clearCurrentToolArtifactSource();
        }

        Path report = home.resolve("研究报告.md");
        try (var walk = Files.walk(homeData)) {
            Assert.assertTrue("home files=" + walk.filter(Files::isRegularFile)
                    .map(p -> homeData.relativize(p).toString()).toList()
                    + " visible=" + context.getVisibleArtifactFiles(),
                    Files.isRegularFile(report));
        }
        Assert.assertEquals(answer, Files.readString(report, StandardCharsets.UTF_8));
        Assert.assertEquals(1, context.getVisibleArtifactFiles().size());
        Assert.assertEquals("研究报告.md",
                context.getVisibleArtifactFiles().get(0).getHomePath());
        String ossUrl = context.getVisibleArtifactFiles().get(0).getOssUrl();
        Assert.assertTrue("ossUrl=" + ossUrl,
                ossUrl != null && ossUrl.contains("&ticket="));
    }

    @Test
    public void streamRegistrationUnifiedContract() throws Exception {
        Path homeData = Files.createTempDirectory("cute-stream-reg");
        Path home = Files.createDirectories(homeData.resolve("1/home"));
        AgentContext context = AgentContext.builder()
                .requestId("req-stream-1")
                .sessionId("session-stream-1")
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(CuteRuntimeTestSupport
                        .runtimeDependencies(new CuteConfig())
                        .toBuilder()
                        .homeFileClient(new FsHomeClient(homeData))
                        .build())
                .build();

        byte[] content = "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8);
        var ok = WorkspaceFileRegistration.registerHomeStream(context,
                "workspace/data/result.csv", new ByteArrayInputStream(content),
                "capture-1", 1024L, true, null);
        Assert.assertTrue(String.valueOf(ok.getMessage()), ok.isSuccess());
        Assert.assertEquals("workspace/data/result.csv", ok.getRelativePath());
        Assert.assertEquals(content.length, ok.getFileSize());
        Assert.assertTrue(ok.getResponse().getOssUrl()
                .contains("path=workspace%2Fdata%2Fresult.csv"));
        Assert.assertTrue(ok.getResponse().getOssUrl().contains("&ticket="));
        Assert.assertArrayEquals(content,
                Files.readAllBytes(home.resolve("workspace/data/result.csv")));

        var exists = WorkspaceFileRegistration.registerHomeStream(context,
                "workspace/data/result.csv",
                new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8)),
                "capture-2", 1024L, true, null);
        Assert.assertFalse(exists.isSuccess());
        Assert.assertEquals(WorkspaceFileRegistration.REASON_EXISTS, exists.getReason());

        var tooLarge = WorkspaceFileRegistration.registerHomeStream(context,
                "workspace/data/big.csv", new ByteArrayInputStream(new byte[2048]),
                "capture-3", 1024L, false, null);
        Assert.assertFalse(tooLarge.isSuccess());
        Assert.assertEquals(WorkspaceFileRegistration.REASON_TOO_LARGE,
                tooLarge.getReason());
        Assert.assertTrue(Files.notExists(home.resolve("workspace/data/big.csv")));

        var empty = WorkspaceFileRegistration.registerHomeStream(context,
                "workspace/data/empty.csv", new ByteArrayInputStream(new byte[0]),
                "capture-4", 1024L, false, null);
        Assert.assertFalse(empty.isSuccess());
        Assert.assertEquals(WorkspaceFileRegistration.REASON_EMPTY_CONTENT,
                empty.getReason());
        Assert.assertTrue(Files.notExists(home.resolve("workspace/data/empty.csv")));
    }
}
