package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.tool.common.CodeInterpreterTool;
import org.wwz.ai.test.support.FsHomeClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class CodeInterpreterToolTest {

    @Test
    public void shouldAppendUploadedArtifactUrlToLlmObservation() {
        CodeInterpreterTool tool = new CodeInterpreterTool();
        String observation = ReflectionTestUtils.invokeMethod(
                tool,
                "appendArtifactUrls",
                "图表已生成",
                List.of(CodeInterpreterResponse.FileInfo.builder()
                        .fileName("chart.png")
                        .domainUrl("https://file.example.com/preview/chart.png")
                        .ossUrl("https://file.example.com/download/chart.png")
                        .build())
        );

        Assert.assertTrue(observation.contains("chart.png"));
        Assert.assertTrue(observation.contains("https://file.example.com/preview/chart.png"));
    }

    @Test
    public void shouldListTopLevelHomeFileNamesInOrder() throws Exception {
        // 列 Home 根走 Home API list，不再本地 Files.list 物理根。
        Path homeData = Files.createTempDirectory("cute-code-interpreter-home");
        Path home = homeData.resolve("user-1").resolve("home");
        Files.createDirectories(home.resolve("nested"));
        Files.writeString(home.resolve("b.csv"), "b");
        Files.writeString(home.resolve("a.xlsx"), "a");
        Files.writeString(home.resolve("nested/deep.csv"), "deep");

        AgentContext context = AgentContext.builder()
                .userId("user-1")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .homeFileClient(new FsHomeClient(homeData))
                        .build())
                .build();
        Assert.assertEquals(
                List.of("a.xlsx", "b.csv"),
                ReflectionTestUtils.invokeMethod(
                        new CodeInterpreterTool(),
                        "listWorkspaceTopLevelFileNames",
                        context
                )
        );
    }

    @Test
    public void shouldReturnEmptyListWithoutHomeIdentityOrClient() {
        // 无 Home 身份/服务不可用是降级路径：返回空列表，不抛异常
        Assert.assertEquals(
                List.of(),
                ReflectionTestUtils.invokeMethod(
                        new CodeInterpreterTool(),
                        "listWorkspaceTopLevelFileNames",
                        AgentContext.builder().build()
                )
        );
        Assert.assertEquals(
                List.of(),
                ReflectionTestUtils.invokeMethod(
                        new CodeInterpreterTool(),
                        "listWorkspaceTopLevelFileNames",
                        AgentContext.builder().userId("user-1").build()
                )
        );
    }
}
