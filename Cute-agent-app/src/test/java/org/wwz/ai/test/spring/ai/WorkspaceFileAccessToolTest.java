package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.cancel.RunControl;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceGlobTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceGrepTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceListTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceWriteTool;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 会话工作区文件工具测试。
 */
public class WorkspaceFileAccessToolTest {

    private Path workspaceRoot;
    private WorkspaceService workspaceService;
    private WorkspaceRuntimeOptions options;
    private AgentContext agentContext;

    @Before
    public void setUp() throws Exception {
        workspaceRoot = Files.createTempDirectory("cute-workspace-tool-test");
        options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .rootTemplate(workspaceRoot.toString())
                .maxListEntries(50)
                .build();
        workspaceService = new WorkspaceService(options, new WorkspacePathGuard(), null,
                new org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths(
                        org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions.builder().enabled(false).build()));
        agentContext = AgentContext.builder()
                .requestId("req-ws-001")
                .sessionId("session-ws-001")
                .workspaceRoot(workspaceRoot.toString())
                .build();

        Files.writeString(workspaceRoot.resolve("notes.md"), "hello workspace\nline2 gross_margin\n", StandardCharsets.UTF_8);
        Files.createDirectories(workspaceRoot.resolve("docs"));
        Files.writeString(workspaceRoot.resolve("docs/readme.md"), "# readme\n", StandardCharsets.UTF_8);
    }

    @Test
    public void shouldReadAndWriteWithinWorkspace() {
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);
        WorkspaceWriteTool writeTool = new WorkspaceWriteTool(workspaceService, options);

        ToolResultPayload writePayload = (ToolResultPayload) writeTool.execute(Map.of(
                "file_path", "out/report.md",
                "content", "generated content"
        ), agentContext);
        Map<?, ?> writeData = (Map<?, ?>) writePayload.getLlmData();
        Assert.assertEquals("create", writeData.get("type"));
        Assert.assertEquals("out/report.md", writeData.get("filePath"));
        Assert.assertEquals("generated content", writeData.get("content"));

        ToolResultPayload readPayload = (ToolResultPayload) readTool.execute(Map.of(
                "file_path", "notes.md",
                "offset", 1,
                "limit", 10
        ), agentContext);
        Map<?, ?> readData = (Map<?, ?>) readPayload.getLlmData();
        Assert.assertEquals("notes.md", readData.get("filePath"));
        Assert.assertTrue(String.valueOf(readData.get("content")).contains("hello workspace"));
    }

    @Test
    public void shouldListGlobAndGrepWithinWorkspace() {
        WorkspaceListTool listTool = new WorkspaceListTool(workspaceService, options);
        WorkspaceGlobTool globTool = new WorkspaceGlobTool(workspaceService, options);
        WorkspaceGrepTool grepTool = new WorkspaceGrepTool(workspaceService, options);

        Assert.assertTrue(String.valueOf(listTool.execute(Map.of("path", workspaceRoot.toString(), "max_depth", 2), agentContext))
                .contains("notes.md"));
        Assert.assertTrue(String.valueOf(globTool.execute(Map.of(
                "path", workspaceRoot.toString(),
                "pattern", "**/*.md"
        ), agentContext)).contains("docs/readme.md"));
        Assert.assertTrue(String.valueOf(grepTool.execute(Map.of(
                "path", workspaceRoot.toString(),
                "pattern", "gross_margin"
        ), agentContext)).contains("notes.md"));
    }

    @Test
    public void shouldRejectPathsOutsideWorkspace() throws Exception {
        Path outside = Files.createTempFile("outside-workspace", ".md");
        Files.writeString(outside, "secret", StandardCharsets.UTF_8);

        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);
        WorkspaceWriteTool writeTool = new WorkspaceWriteTool(workspaceService, options);

        Assert.assertEquals("read_invalid_path", errorCode(
                readTool.execute(Map.of("file_path", outside.toString()), agentContext)));
        Assert.assertEquals("write_invalid_path", errorCode(writeTool.execute(Map.of(
                "file_path", outside.toString(),
                "content", "x"), agentContext)));
    }

    @Test
    public void shouldSkipVcsDirectoriesInGlobAndGrep() throws Exception {
        Files.createDirectories(workspaceRoot.resolve(".git"));
        Files.writeString(workspaceRoot.resolve(".git/secret.txt"), "gross_margin\n", StandardCharsets.UTF_8);

        WorkspaceGlobTool globTool = new WorkspaceGlobTool(workspaceService, options);
        WorkspaceGrepTool grepTool = new WorkspaceGrepTool(workspaceService, options);

        Assert.assertFalse(String.valueOf(globTool.execute(Map.of(
                "pattern", "**/*.txt"), agentContext)).contains("secret.txt"));
        Assert.assertFalse(String.valueOf(grepTool.execute(Map.of(
                "pattern", "gross_margin", "output_mode", "files_with_matches"), agentContext))
                .contains(".git"));
    }

    @Test
    public void shouldTruncateByTokenCapWithContinuationNotice() throws Exception {
        Files.writeString(workspaceRoot.resolve("large.txt"), "a".repeat(100_000) + "\nsecond\n",
                StandardCharsets.UTF_8);

        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);
        ToolResultPayload payload = (ToolResultPayload) readTool.execute(Map.of(
                "file_path", "large.txt"), agentContext);
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();

        Assert.assertEquals(Boolean.TRUE, data.get("truncated"));
        Assert.assertEquals(Boolean.TRUE, data.get("truncatedByTokenCap"));
        Assert.assertTrue(String.valueOf(data.get("partialViewNotice")).contains("partial view"));
        Assert.assertTrue(String.valueOf(data.get("content")).length() < 100_000);
    }

    @Test
    public void shouldKeepRequestedOffsetAndZeroBasedStartLine() throws Exception {
        Files.writeString(workspaceRoot.resolve("two-lines.txt"), "first\nsecond\n",
                StandardCharsets.UTF_8);
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);

        Map<?, ?> beyondEnd = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "two-lines.txt", "offset", 99), agentContext)).getLlmData();
        Assert.assertEquals(99L, ((Number) beyondEnd.get("startLine")).longValue());
        Assert.assertEquals("", beyondEnd.get("content"));
        Assert.assertEquals(0, ((Number) beyondEnd.get("numLines")).intValue());

        Map<?, ?> zeroOffset = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "two-lines.txt", "offset", 0, "limit", 1), agentContext)).getLlmData();
        Assert.assertEquals(0L, ((Number) zeroOffset.get("startLine")).longValue());
        Assert.assertEquals("first", zeroOffset.get("content"));
    }

    @Test
    public void shouldRejectUnsupportedBinaryAndOversizedExplicitRange() throws Exception {
        Files.writeString(workspaceRoot.resolve("huge-range.txt"), "a".repeat(100_000) + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(workspaceRoot.resolve("archive.zip"), "not really a zip", StandardCharsets.UTF_8);
        Files.writeString(workspaceRoot.resolve("slides.pdf"), "%PDF-1.7\n", StandardCharsets.UTF_8);
        Files.writeString(workspaceRoot.resolve("clip.mp4"), "not really a video", StandardCharsets.UTF_8);
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);

        Map<?, ?> range = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "huge-range.txt", "offset", 1, "limit", 2), agentContext)).getLlmData();
        Assert.assertEquals("read_output_too_many_tokens", range.get("errorCode"));

        Map<?, ?> binary = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "archive.zip"), agentContext)).getLlmData();
        Assert.assertTrue(String.valueOf(binary.get("message")).contains("binary"));

        Map<?, ?> pdf = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "slides.pdf"), agentContext)).getLlmData();
        Assert.assertEquals("read_unsupported_pdf", pdf.get("errorCode"));

        Map<?, ?> video = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "clip.mp4"), agentContext)).getLlmData();
        Assert.assertEquals("read_unsupported_video", video.get("errorCode"));
    }

    @Test
    public void shouldSuggestSimilarFilenameWhenReadTargetIsMissing() throws Exception {
        Files.writeString(workspaceRoot.resolve("report.md"), "content", StandardCharsets.UTF_8);
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);

        Map<?, ?> missing = (Map<?, ?>) ((ToolResultPayload) readTool.execute(Map.of(
                "file_path", "report.mdx"), agentContext)).getLlmData();
        Assert.assertEquals("read_file_not_found", missing.get("errorCode"));
        Assert.assertTrue(String.valueOf(missing.get("message")).contains("report.md"));
        Assert.assertTrue(String.valueOf(missing.get("message"))
                .contains("current working directory is ."));
    }

    @Test
    public void shouldReturnStructuredErrorsForWorkspaceArgumentMistakes() {
        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);
        WorkspaceGlobTool globTool = new WorkspaceGlobTool(workspaceService, options);
        WorkspaceGrepTool grepTool = new WorkspaceGrepTool(workspaceService, options);
        WorkspaceEditTool editTool = new WorkspaceEditTool(workspaceService, options);

        ToolResultPayload readDir = (ToolResultPayload) readTool.execute(
                Map.of("file_path", "docs"), agentContext);
        Map<?, ?> readDetail = (Map<?, ?>) readDir.getLlmData();
        Assert.assertEquals("read_path_is_directory", readDetail.get("errorCode"));
        Assert.assertTrue(String.valueOf(readDetail.get("suggestion")).contains("workspace_glob"));

        ToolResultPayload globFile = (ToolResultPayload) globTool.execute(
                Map.of("path", "notes.md", "pattern", "*.md"), agentContext);
        Map<?, ?> globDetail = (Map<?, ?>) globFile.getLlmData();
        Assert.assertEquals("glob_invalid_path", globDetail.get("errorCode"));
        Assert.assertTrue(String.valueOf(globDetail.get("suggestion")).contains("directory"));

        ToolResultPayload grepMissingPattern = (ToolResultPayload) grepTool.execute(
                Map.of("path", "notes.md"), agentContext);
        Map<?, ?> grepDetail = (Map<?, ?>) grepMissingPattern.getLlmData();
        Assert.assertEquals("grep_invalid_pattern", grepDetail.get("errorCode"));
        Assert.assertNotNull(grepDetail.get("suggestion"));

        Assert.assertEquals("read_invalid_argument", errorCode(readTool.execute(
                Map.of("file_path", "notes.md", "offset", 1.5), agentContext)));
        Assert.assertEquals("glob_invalid_path", errorCode(globTool.execute(
                Map.of("path", "docs/*.md", "pattern", "*.md"), agentContext)));
        Assert.assertEquals("grep_invalid_path", errorCode(grepTool.execute(
                Map.of("path", "docs/*.md", "pattern", "hello"), agentContext)));
        readTool.execute(Map.of("file_path", "notes.md"), agentContext);
        Assert.assertEquals("edit_invalid_argument", errorCode(editTool.execute(Map.of(
                "file_path", "notes.md", "old_string", "hello", "new_string", "hi",
                "replace_all", "maybe"), agentContext)));
    }

    @Test
    public void shouldRejectSymlinkEscapingAllowedRootsForReadTools() throws Exception {
        Path outside = Files.createTempDirectory("cute-outside-symlink");
        Files.writeString(outside.resolve("secret.txt"), "top secret\n", StandardCharsets.UTF_8);
        Path escape = workspaceRoot.resolve("escape-link");
        try {
            Files.createSymbolicLink(escape, outside);
        } catch (Exception e) {
            Assume.assumeNoException("symlink creation unavailable on this host", e);
        }

        WorkspaceReadTool readTool = new WorkspaceReadTool(workspaceService, options);
        WorkspaceGlobTool globTool = new WorkspaceGlobTool(workspaceService, options);
        WorkspaceGrepTool grepTool = new WorkspaceGrepTool(workspaceService, options);
        WorkspaceListTool listTool = new WorkspaceListTool(workspaceService, options);

        Assert.assertEquals("read_symlink_refused", errorCode(readTool.execute(
                Map.of("file_path", "escape-link/secret.txt"), agentContext)));
        Assert.assertEquals("read_symlink_refused", errorCode(readTool.execute(
                Map.of("file_path", "escape-link/missing.txt"), agentContext)));
        Assert.assertEquals("glob_symlink_refused", errorCode(globTool.execute(
                Map.of("path", "escape-link", "pattern", "*.txt"), agentContext)));
        Assert.assertEquals("grep_symlink_refused", errorCode(grepTool.execute(
                Map.of("path", "escape-link", "pattern", "secret"), agentContext)));
        Assert.assertEquals("list_symlink_refused", errorCode(listTool.execute(
                Map.of("path", "escape-link"), agentContext)));
    }

    @Test
    public void shouldReturnStructuredGrepErrorsForCancellationAndTimeout() {
        WorkspaceGrepTool grepTool = new WorkspaceGrepTool(workspaceService, options);
        RunCancellation cancellation = new RunCancellation();
        cancellation.cancel(RunCancellation.REASON_USER_STOP);
        AgentContext cancelledContext = AgentContext.builder()
                .requestId("req-ws-cancel")
                .sessionId("session-ws-001")
                .workspaceRoot(workspaceRoot.toString())
                .control(new RunControl().withCancellation(cancellation))
                .build();

        ToolResultPayload cancelledPayload = (ToolResultPayload) grepTool.execute(
                Map.of("pattern", "hello"), cancelledContext);
        Map<?, ?> cancelledDetail = (Map<?, ?>) cancelledPayload.getLlmData();
        Assert.assertEquals("grep_cancelled", cancelledDetail.get("errorCode"));
        Assert.assertNotNull(cancelledDetail.get("suggestion"));

        String previousTimeout = System.getProperty("cute.workspace.grep.timeoutMs");
        try {
            System.setProperty("cute.workspace.grep.timeoutMs", "0");
            ToolResultPayload timeoutPayload = (ToolResultPayload) grepTool.execute(
                    Map.of("pattern", "hello"), agentContext);
            Map<?, ?> timeoutDetail = (Map<?, ?>) timeoutPayload.getLlmData();
            Assert.assertEquals("grep_timeout", timeoutDetail.get("errorCode"));
            Assert.assertNotNull(timeoutDetail.get("suggestion"));
        } finally {
            if (previousTimeout == null) {
                System.clearProperty("cute.workspace.grep.timeoutMs");
            } else {
                System.setProperty("cute.workspace.grep.timeoutMs", previousTimeout);
            }
        }
    }

    private static Object errorCode(Object raw) {
        ToolResultPayload payload = (ToolResultPayload) raw;
        Assert.assertTrue("expected structured failure payload", payload.getLlmData() instanceof Map<?, ?>);
        return ((Map<?, ?>) payload.getLlmData()).get("errorCode");
    }

    @Test
    public void workspaceDescriptionsIncludeUsageExamples() {
        Assert.assertTrue(new WorkspaceReadTool(workspaceService, options).getDescription()
                .contains("`file_path` is required"));
        Assert.assertTrue(new WorkspaceGlobTool(workspaceService, options).getDescription()
                .contains("`pattern` is required"));
    }
}
