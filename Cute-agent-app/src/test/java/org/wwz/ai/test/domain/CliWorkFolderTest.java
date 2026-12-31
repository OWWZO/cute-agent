package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.cli.CliWorkFolder;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;
import org.wwz.ai.test.support.FsHomeClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 第三批 CLI 工作夹：按需拉取已有文件、改/删回同步、拉不到显式
 * 报错、输出选项不拉取、关闭删夹。
 */
public class CliWorkFolderTest {

    private AgentContext context(Path homeData) {
        return AgentContext.builder()
                .requestId("req-1").sessionId("session-1").userId("user-1")
                .cwd("workspace")
                .runtimeDependencies(CuteRuntimeTestSupport
                        .runtimeDependencies(new CuteConfig()).toBuilder()
                        .homeFileClient(new FsHomeClient(homeData)).build())
                .build();
    }

    private Path seedHome(Path homeData, String logical, String content) throws Exception {
        Path file = homeData.resolve("user-1/home").resolve(logical);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    public void pullsReferencedFileAndSyncsBackModification() throws Exception {
        Path homeData = Files.createTempDirectory("cli-work-home-");
        Path homeFile = seedHome(homeData, "workspace/input.txt", "before\n");
        Path folderRoot;
        try (CliWorkFolder folder = CliWorkFolder.createAndPull(
                context(homeData), "host_cli",
                List.of("workspace/input.txt", "--output", "workspace/out.txt"))) {
            folderRoot = folder.root();
            Assert.assertTrue(folderRoot.toString().contains("cute-cli-work"));
            Path pulled = folderRoot.resolve("workspace/input.txt");
            Assert.assertEquals("before\n", Files.readString(pulled));
            Assert.assertFalse(Files.exists(folderRoot.resolve("workspace/out.txt")));
            Files.writeString(pulled, "after\n", StandardCharsets.UTF_8);
            Assert.assertTrue(folder.syncBackPulled("test").isEmpty());
        }
        Assert.assertEquals("after\n", Files.readString(homeFile));
        Assert.assertFalse(Files.exists(folderRoot));
    }

    @Test
    public void syncsBackDeletionOfPulledFile() throws Exception {
        Path homeData = Files.createTempDirectory("cli-work-home-");
        Path homeFile = seedHome(homeData, "workspace/gone.txt", "x\n");
        try (CliWorkFolder folder = CliWorkFolder.createAndPull(
                context(homeData), "host_cli", List.of("workspace/gone.txt"))) {
            Files.delete(folder.root().resolve("workspace/gone.txt"));
            Assert.assertTrue(folder.syncBackPulled("test").isEmpty());
        }
        Assert.assertFalse(Files.exists(homeFile));
    }

    @Test
    public void missingHomeHeadReferenceFailsExplicitly() throws Exception {
        Path homeData = Files.createTempDirectory("cli-work-home-");
        Files.createDirectories(homeData.resolve("user-1/home/workspace"));
        try {
            CliWorkFolder.createAndPull(context(homeData), "browser",
                    List.of("workspace/nope.txt"));
            Assert.fail("引用不存在的 Home 文件必须显式报错");
        } catch (CliWorkFolder.CliWorkFolderException expected) {
            Assert.assertTrue(expected.getMessage().contains("workspace/nope.txt"));
        }
    }

    @Test
    public void nonHomeTokensAreIgnored() throws Exception {
        Path homeData = Files.createTempDirectory("cli-work-home-");
        Files.createDirectories(homeData.resolve("user-1/home/workspace"));
        try (CliWorkFolder folder = CliWorkFolder.createAndPull(
                context(homeData), "browser",
                List.of("xiaohongshu", "feed", "https://example.com/a/b",
                        "--out", ".cute/artifacts/browser/x/screenshot.png"))) {
            Assert.assertTrue(Files.isDirectory(folder.root().resolve("workspace")));
            Assert.assertTrue(Files.isDirectory(
                    folder.root().resolve(".cute/artifacts")));
        }
    }
}
