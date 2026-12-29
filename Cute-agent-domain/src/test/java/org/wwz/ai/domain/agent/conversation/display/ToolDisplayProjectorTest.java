package org.wwz.ai.domain.agent.conversation.display;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ToolDisplayProjectorTest {

    @Test
    public void projectsExecCommandFromStructuredResult() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "exec_command",
                Map.of("command", "ls -la", "cwd", "src", "tty", true),
                Map.of(
                        "exit_code", 0,
                        "output", "a.txt\nb.txt",
                        "session_id", "sess-1",
                        "status", "exited",
                        "cwd", "src",
                        "pty", true
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("exec_command", projection.display().kind());
        ToolDisplay.ExecCommand exec = (ToolDisplay.ExecCommand) projection.display();
        Assert.assertEquals("ls -la", exec.command());
        Assert.assertEquals("a.txt\nb.txt", exec.output());
        Assert.assertEquals("sess-1", exec.sessionId());
        Assert.assertEquals("exited", exec.status());
        Assert.assertEquals(Integer.valueOf(0), exec.exitCode());
        Assert.assertEquals("src", exec.cwd());
        Assert.assertEquals(Boolean.TRUE, exec.tty());
        Assert.assertNull(exec.truncated());
        Assert.assertNull(exec.bufferTruncated());
    }

    @Test
    public void execCommandProjectsUnknownExitCodeAndBufferTruncation() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "exec_command",
                Map.of("command", "sleep 60"),
                Map.of(
                        "status", "exited",
                        "command_status", "unknown",
                        "output", "partial",
                        "buffer_truncated", true
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.ExecCommand exec = (ToolDisplay.ExecCommand) projection.display();
        Assert.assertNull(exec.exitCode());
        Assert.assertEquals(Boolean.TRUE, exec.bufferTruncated());
        Assert.assertEquals(Boolean.TRUE, exec.truncated());
    }

    @Test
    public void execCommandFailureUsesErrorTextAndTruncationFlag() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "exec_command",
                Map.of("command", "exit 1"),
                Map.of("exit_code", 1, "stderr", "permission denied", "timed_out", true),
                null,
                Map.of(),
                false,
                true
        );

        ToolDisplay.ExecCommand exec = (ToolDisplay.ExecCommand) projection.display();
        Assert.assertEquals("exit 1", exec.command());
        Assert.assertEquals("permission denied", exec.output());
        Assert.assertEquals(Boolean.TRUE, exec.truncated());
    }

    @Test
    public void projectsWriteStdinWithSessionAndChars() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "write_stdin",
                Map.of("session_id", "sess-1", "chars", "echo hi\n"),
                Map.of(
                        "session_id", "sess-1",
                        "command_id", "cmd-2",
                        "output", "hi\n",
                        "status", "idle",
                        "exit_code", 0
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("write_stdin", projection.display().kind());
        ToolDisplay.WriteStdin write = (ToolDisplay.WriteStdin) projection.display();
        Assert.assertEquals("sess-1", write.sessionId());
        Assert.assertEquals("cmd-2", write.commandId());
        Assert.assertEquals("echo hi\n", write.chars());
        Assert.assertEquals("hi", write.output());
        Assert.assertEquals("idle", write.status());
        Assert.assertEquals(Integer.valueOf(0), write.exitCode());
    }

    @Test
    public void projectsCodeExecutionSourceAndOutput() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "print(1)"),
                Map.of("status", "ok", "stdout", "1\n", "stderr", ""),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("code_execution", projection.display().kind());
        ToolDisplay.CodeExecution display = (ToolDisplay.CodeExecution) projection.display();
        Assert.assertEquals("print(1)", display.source());
        Assert.assertEquals("1", display.stdout());
        Assert.assertEquals("ok", display.status());
    }

    @Test
    public void projectsCodeExecutionAssertionWithExitCodeAndStderr() {
        // 断言失败是业务结果：详情要有 stderr 输出，退出码中性展示。
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "assert 1 == 2"),
                Map.of("status", "error", "error_type", "runtime", "exit_code", 1,
                        "stdout", "", "stderr", "Traceback (most recent call last):\nAssertionError"),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeExecution display = (ToolDisplay.CodeExecution) projection.display();
        Assert.assertEquals(Integer.valueOf(1), display.exitCode());
        Assert.assertTrue(display.stderr().contains("AssertionError"));
    }

    @Test
    public void projectsCodeExecutionDiagnosticStdoutAsFinalOutput() {
        String stdout = "{'python': '3.13.18', 'platform': 'Linux', "
                + "'cwd_name': 'session-1', 'git_returncode': 128, "
                + "'git_stdout': '', "
                + "'git_stderr': 'fatal: not a git repository (or any of the parent directories): .git\\n'}\n";
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "print(result)"),
                Map.of("status", "ok", "stdout", stdout, "stderr", ""),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeExecution display = (ToolDisplay.CodeExecution) projection.display();
        Assert.assertEquals(
                "fatal: not a git repository (or any of the parent directories): .git",
                display.stdout());
    }

    @Test
    public void projectsCodeExecutionPlainMappingWithoutJsonCharacters() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "print(result)"),
                Map.of(
                        "status", "ok",
                        "stdout", "{'squares': [1, 4, 9], 'sum': 55, 'joined': '1-4-9'}",
                        "stderr", ""
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeExecution display = (ToolDisplay.CodeExecution) projection.display();
        Assert.assertEquals(
                "squares: 1, 4, 9\nsum: 55\njoined: 1-4-9",
                display.stdout());
    }

    @Test
    public void projectsCodeExecutionJsonEnvelopeAsFinalOutput() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "print(result)"),
                Map.of(
                        "status", "ok",
                        "stdout", "{\"stdout\":\"hello\",\"exit_code\":0,\"truncated\":false}",
                        "stderr", ""
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeExecution display = (ToolDisplay.CodeExecution) projection.display();
        Assert.assertEquals("hello", display.stdout());
    }

    @Test
    public void projectsCodeExecutionPythonLiteralsWithoutJsonCharacters() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "print(result)"),
                Map.of(
                        "status", "ok",
                        "stdout", "{'ok': True, 'value': None, 'stdout': 'done'}",
                        "stderr", ""
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeExecution display = (ToolDisplay.CodeExecution) projection.display();
        Assert.assertEquals("done", display.stdout());
    }

    @Test
    public void projectsCodeModeSourceResultAndLogs() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_mode",
                Map.of("source", "async function main() { return 1; }"),
                Map.of(
                        "ok", true,
                        "tool_calls", 2,
                        "logs", List.of("started", "done"),
                        "result", "ok"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("code_mode", projection.display().kind());
        ToolDisplay.CodeMode display = (ToolDisplay.CodeMode) projection.display();
        Assert.assertEquals("async function main() { return 1; }", display.source());
        Assert.assertEquals("ok", display.result());
        Assert.assertEquals("started\ndone", display.logs());
        Assert.assertEquals(Integer.valueOf(2), display.toolCalls());
        Assert.assertNull(display.failedCalls());
    }

    @Test
    public void projectsCodeModeHostExecStdoutWithoutJsonEnvelope() {
        Map<String, Object> hostExec = new LinkedHashMap<>();
        hostExec.put("tool", "lark-cli");
        hostExec.put("ok", true);
        hostExec.put("exit_code", 0);
        hostExec.put("stdout", "lark-cli version 1.0.96\n");
        hostExec.put("stderr", "");
        hostExec.put("duration_ms", 201);
        hostExec.put("timed_out", false);
        hostExec.put("truncated", false);
        hostExec.put("failed", false);

        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_mode",
                Map.of("source", "return { hostExecLark: await host.exec(...) }"),
                Map.of(
                        "ok", true,
                        "tool_calls", 1,
                        "result", Map.of("hostExecLark", hostExec)
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeMode display = (ToolDisplay.CodeMode) projection.display();
        Assert.assertEquals("lark-cli version 1.0.96", display.result());
    }

    @Test
    public void projectsCodeModeResultWithoutJsonEscapes() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tool", "code_mode");
        result.put("hostExecOk", true);
        result.put(
                "preview",
                "{\"tool\":\"rdt\",\"ok\":true,\"exit_code\":0,"
                        + "\"stdout\":\"Usage: rdt [OPTIONS] COMMAND [ARGS]...\\r\\nRead a ");
        result.put("localSum", 10);
        result.put("time", "2026-12-20T05:33:29.727Z");

        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_mode",
                Map.of("source", "return { preview: JSON.stringify(r).slice(0, 800) }"),
                Map.of("ok", true, "tool_calls", 1, "result", result),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.CodeMode display = (ToolDisplay.CodeMode) projection.display();
        Assert.assertEquals(
                "Usage: rdt [OPTIONS] COMMAND [ARGS]...\nRead a",
                display.result());
        Assert.assertFalse(display.result().contains("tool:"));
        Assert.assertFalse(display.result().contains("hostExecOk"));
        Assert.assertFalse(display.result().contains("localSum"));
        Assert.assertFalse(display.result().contains("time:"));
        Assert.assertFalse(display.result().contains("{\\\""));
        Assert.assertFalse(display.result().contains("\\\"stdout\\\""));
        Assert.assertEquals(display.result(), projection.text());
    }

    @Test
    public void projectsHostCliArgsAndOutput() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "host_cli",
                Map.of("tool", "git", "args", List.of("status", "--short")),
                Map.of(
                        "tool", "git",
                        "exit_code", 0,
                        "stdout", "M a.ts",
                        "stderr", ""
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("host_cli", projection.display().kind());
        ToolDisplay.HostCli display = (ToolDisplay.HostCli) projection.display();
        Assert.assertEquals("git", display.tool());
        Assert.assertEquals(List.of("status", "--short"), display.args());
        Assert.assertEquals("M a.ts", display.stdout());
        Assert.assertEquals(Integer.valueOf(0), display.exitCode());
        Assert.assertEquals("completed", display.status());
    }

    @Test
    public void stripsFileServiceUrlsFromArtifactText() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("source", "print('generate')"),
                Map.of(
                        "stdout", "done",
                        "produced_files", List.of(Map.of(
                                "file_name", "a.pdf",
                                "relative_path", "data/a.pdf",
                                "url", "https://files.example.com/a.pdf"
                        )),
                        "ok", true,
                        "tool", "code_execution"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertFalse(projection.text().contains("https://files.example.com"));
        Assert.assertFalse(projection.text().contains("\"ok\""));
        Assert.assertFalse(projection.text().contains("\"tool\""));
        Assert.assertTrue(projection.text().contains("data/a.pdf"));
    }

    @Test
    public void projectsReadSnippetAndNotice() {
        ToolDisplayProjector.Projection snippet = ToolDisplayProjector.project(
                "workspace_read",
                Map.of("file_path", "src/app.ts"),
                Map.of("type", "text", "filePath", "src/app.ts", "content", "const a = 1;"),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplay.Read read = (ToolDisplay.Read) snippet.display();
        Assert.assertEquals("src/app.ts", read.path());
        Assert.assertEquals("const a = 1;", read.snippet());

        ToolDisplayProjector.Projection unchanged = ToolDisplayProjector.project(
                "workspace_read",
                Map.of("file_path", "src/app.ts"),
                Map.of("type", "file_unchanged", "filePath", "src/app.ts"),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplay.Read notice = (ToolDisplay.Read) unchanged.display();
        Assert.assertEquals("src/app.ts", notice.path());
        Assert.assertNull(notice.snippet());
        Assert.assertNull(notice.notice());
    }

    @Test
    public void projectsHomePathAsFileIdentityOverCwdRelativeFilePath() {
        // 子段C：display.path 是 homePath 身份，cwd 相对 filePath 只作回放兜底。
        ToolDisplayProjector.Projection readProjection = ToolDisplayProjector.project(
                "workspace_read",
                Map.of("file_path", "reports/a.md"),
                Map.of("type", "text", "filePath", "reports/a.md",
                        "homePath", "workspace/reports/a.md", "content", "hi"),
                null, Map.of(), false, false);
        Assert.assertEquals("workspace/reports/a.md",
                ((ToolDisplay.Read) readProjection.display()).path());

        ToolDisplayProjector.Projection writeProjection = ToolDisplayProjector.project(
                "workspace_write",
                Map.of("file_path", "../shared/b.md"),
                Map.of("type", "create", "filePath", "../shared/b.md",
                        "homePath", "workspace/shared/b.md", "content", "hi"),
                null, Map.of(), false, false);
        Assert.assertEquals("workspace/shared/b.md",
                ((ToolDisplay.FileDiff) writeProjection.display()).path());
    }

    @Test
    public void projectsProducedFilesRelativePathAsHomePathIdentity() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_interpreter",
                Map.of("code", "plot()"),
                Map.of("produced_files", List.of(Map.of(
                        "file_name", "chart.png",
                        "relative_path", "workspace/reports/chart.png",
                        "file_size", 2048,
                        "url", "https://files.example.com/chart.png"
                ))),
                null, Map.of(), false, false);
        ToolDisplay.Artifacts display = (ToolDisplay.Artifacts) projection.display();
        Assert.assertEquals(1, display.files().size());
        Assert.assertEquals("chart.png", display.files().get(0).name());
        Assert.assertEquals("workspace/reports/chart.png", display.files().get(0).path());
        Assert.assertEquals(Long.valueOf(2048), display.files().get(0).size());
    }

    @Test
    public void projectsDeepSearchStageFacts() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "deep_search",
                Map.of("query", "AI agent"),
                "报告正文",
                null,
                Map.of(
                        "messageType", "search",
                        "searchResult", Map.of(
                                "query", List.of("AI agent"),
                                "docs", List.of(Map.of(
                                        "title", "Agent 综述",
                                        "link", "https://example.com/a"
                                ))
                        )
                ),
                false,
                false
        );

        ToolDisplay.DeepSearch display = (ToolDisplay.DeepSearch) projection.display();
        Assert.assertEquals("AI agent", display.query());
        Assert.assertEquals("search", display.stage());
        Assert.assertEquals(1, display.sources().size());
        Assert.assertEquals("https://example.com/a", display.sources().get(0).link());
    }

    @Test
    public void projectsDeepSearchNestedDocsAcrossQueries() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "deep_search",
                Map.of("query", "AI agent"),
                "报告正文",
                null,
                Map.of(
                        "messageType", "search",
                        "searchResult", Map.of(
                                "query", List.of("方向一", "方向二"),
                                "docs", List.of(
                                        List.of(Map.of(
                                                "title", "来源一",
                                                "link", "https://example.com/a"
                                        )),
                                        List.of(
                                                Map.of(
                                                        "title", "来源二",
                                                        "link", "https://example.com/b"
                                                ),
                                                Map.of(
                                                        "title", "来源三",
                                                        "link", "https://example.com/c"
                                                )
                                        )
                                )
                        )
                ),
                false,
                false
        );

        ToolDisplay.DeepSearch display = (ToolDisplay.DeepSearch) projection.display();
        Assert.assertEquals(3, display.sources().size());
        Assert.assertEquals("https://example.com/a", display.sources().get(0).link());
        Assert.assertEquals("https://example.com/c", display.sources().get(2).link());
    }

    @Test
    public void projectsDeepSearchChapterStreamingFlag() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "deep_search",
                Map.of("query", "AI agent"),
                "章节正文",
                null,
                Map.of(
                        "messageType", "chapter_summary",
                        "chapterStreaming", true,
                        "chapterTitle", "第一章"
                ),
                true,
                false
        );

        ToolDisplay.DeepSearch display = (ToolDisplay.DeepSearch) projection.display();
        Assert.assertEquals(Boolean.TRUE, display.chapterStreaming());
    }

    @Test
    public void projectsDeepSearchChapterIterationsAndStopReason() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "deep_search",
                Map.of("query", "AI agent"),
                "章节正文",
                null,
                Map.of(
                        "messageType", "chapter_summary",
                        "chapterId", "C1",
                        "chapterTitle", "第一章",
                        "stopReason", "MAX_ROUNDS",
                        "summaryVersion", 2,
                        "searchResult", Map.of(
                                "query", List.of("方向一"),
                                "docs", List.of(List.of()),
                                "chapters", List.of(Map.of(
                                        "chapterId", "C1",
                                        "chapterTitle", "第一章",
                                        "chapterSummary", "章节正文",
                                        "stopReason", "MAX_ROUNDS",
                                        "summaryVersion", 2,
                                        "iterations", List.of(
                                                Map.of(
                                                        "round", 1,
                                                        "review", Map.of(
                                                                "sufficient", false,
                                                                "gaps", List.of("缺少 2025 年数据")
                                                        ),
                                                        "search", Map.of(
                                                                "queries", List.of("2025 年产量"),
                                                                "addedSources", List.of(Map.of(
                                                                        "id", "R1-S1",
                                                                        "title", "统计公报",
                                                                        "url", "https://example.com/a"
                                                                ))
                                                        ),
                                                        "edit", Map.of(
                                                                "applied", true,
                                                                "baseVersion", 0,
                                                                "summaryVersion", 1,
                                                                "ops", List.of(Map.of(
                                                                        "action", "replace",
                                                                        "reason", "补充数据",
                                                                        "before", "旧句",
                                                                        "after", "新句"
                                                                ))
                                                        )
                                                )
                                        )
                                ))
                        )
                ),
                false,
                false
        );

        ToolDisplay.DeepSearch display = (ToolDisplay.DeepSearch) projection.display();
        Assert.assertEquals(1, display.chapters().size());
        ToolDisplay.Chapter chapter = display.chapters().get(0);
        Assert.assertEquals("MAX_ROUNDS", chapter.stopReason());
        Assert.assertEquals(Integer.valueOf(2), chapter.summaryVersion());
        Assert.assertEquals(1, chapter.iterations().size());
        Assert.assertEquals("缺少 2025 年数据", chapter.iterations().get(0).getReview().getGaps().get(0));
        Assert.assertEquals("2025 年产量", chapter.iterations().get(0).getSearch().getQueries().get(0));
        Assert.assertEquals("补充数据", chapter.iterations().get(0).getEdit().getOps().get(0).getReason());
    }

    @Test
    public void projectsImageArtifactsWithPreviewUrl() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "image_generation",
                Map.of("prompt", "cat"),
                Map.of("produced_files", List.of(Map.of(
                        "fileName", "cat.png",
                        "relativePath", "data/cat.png",
                        "mimeType", "image/png",
                        "fileSize", 1200,
                        "url", "https://files.example.com/cat.png"
                ))),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Artifacts display = (ToolDisplay.Artifacts) projection.display();
        Assert.assertEquals(1, display.files().size());
        Assert.assertEquals("cat.png", display.files().get(0).name());
        Assert.assertEquals("data/cat.png", display.files().get(0).path());
        Assert.assertEquals("https://files.example.com/cat.png", display.files().get(0).url());
        Assert.assertNull(display.text());
        Assert.assertEquals("", projection.text());
    }

    @Test
    public void projectsCanvasPublishAsArtifactFileWithoutRawJson() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "canvas_publish",
                Map.of("html_path", "pages/index.html"),
                Map.of(
                        "tool", "canvas_publish",
                        "ok", true,
                        "message", "Canvas published.",
                        "title", "工具实测预览页",
                        "mode", "html",
                        "fileName", "index.html",
                        "relativePath", "pages/index.html",
                        "openInPanel", false,
                        "salvaged", false
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("artifacts", projection.display().kind());
        ToolDisplay.Artifacts display = (ToolDisplay.Artifacts) projection.display();
        Assert.assertEquals("工具实测预览页", display.summary());
        Assert.assertEquals(1, display.files().size());
        Assert.assertEquals("pages/index.html", display.files().get(0).path());
        Assert.assertNull(display.text());
        Assert.assertEquals("", projection.text());
    }

    @Test
    public void legacyBashProjectsAsExecCommandWithoutRawJson() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "Bash",
                Map.of("command", "echo hi"),
                Map.of(
                        "tool", "bash",
                        "ok", true,
                        "exit_code", 0,
                        "stdout", "hi\n",
                        "stderr", "",
                        "workspace_sync", Map.of("status", "ok")
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("exec_command", projection.display().kind());
        ToolDisplay.ExecCommand display = (ToolDisplay.ExecCommand) projection.display();
        Assert.assertEquals("echo hi", display.command());
        Assert.assertEquals("hi", display.output());
        Assert.assertFalse(projection.text().contains("workspace_sync"));
    }

    @Test
    public void unknownToolFallsBackToTextWithoutEnvelope() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "SomeUnknownTool",
                null,
                Map.of("ok", true, "tool", "SomeUnknownTool", "message", "done"),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("text", projection.display().kind());
        ToolDisplay.Text text = (ToolDisplay.Text) projection.display();
        Assert.assertEquals("done", text.summary());
        Assert.assertFalse(projection.text().contains("\"ok\""));
    }

    @Test
    public void mcpNameSplitsServerAndTool() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "mcp__filesystem__read_file",
                Map.of("path", "a.ts"),
                "contents",
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Mcp display = (ToolDisplay.Mcp) projection.display();
        Assert.assertEquals("filesystem", display.serverName());
        Assert.assertEquals("read_file", display.toolName());
        Assert.assertEquals(Map.of("path", "a.ts"), display.parameters());
        Assert.assertEquals("contents", display.result());
    }

    @Test
    public void mcpUsesLedgerDescriptionMetadataAndKeepsItOutOfParameters() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "mcp__filesystem__read_file",
                Map.of(
                        "path", "a.ts",
                        "__toolDescription", "读取工作区文件内容"
                ),
                "contents",
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Mcp display = (ToolDisplay.Mcp) projection.display();
        Assert.assertEquals("读取工作区文件内容", display.description());
        Assert.assertEquals(Map.of("path", "a.ts"), display.parameters());
    }

    @Test
    public void mcpUsesLedgerServerNameMetadataForDisplay() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "mcp__s1a2b3c__maps_weather",
                Map.of(
                        "city", "杭州",
                        "__mcpServerName", "高德地图"
                ),
                "晴",
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Mcp display = (ToolDisplay.Mcp) projection.display();
        Assert.assertEquals("高德地图", display.serverName());
        Assert.assertEquals("maps_weather", display.toolName());
        Assert.assertEquals(Map.of("city", "杭州"), display.parameters());
    }

    @Test
    public void mcpNameWithCollapsedServerSegmentDoesNotLeakIntoServerLabel() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "mcp_____maps_weather",
                Map.of(),
                "晴",
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Mcp display = (ToolDisplay.Mcp) projection.display();
        Assert.assertEquals("", display.serverName());
        Assert.assertEquals("maps_weather", display.toolName());
    }

    @Test
    public void agentListResultProjectsToListCard() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "AgentList",
                Map.of(),
                Map.of(
                        "callerAgentId", "agent-main",
                        "count", 0,
                        "truncated", false,
                        "agents", List.of(),
                        "message", "只列出当前 Agent 直接派发的子 Agent；唤醒用 SendMessage，停止用 TaskStop。"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("list", projection.display().kind());
        ToolDisplay.ListView list = (ToolDisplay.ListView) projection.display();
        Assert.assertEquals("暂无子智能体", list.summary());
        Assert.assertTrue(list.items().isEmpty());
    }

    @Test
    public void projectsSkillSearchToListCard() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "skills_search",
                Map.of("query", "excel"),
                Map.of(
                        "query", "excel",
                        "total", 1,
                        "items", List.of(Map.of(
                                "name", "spreadsheets",
                                "description", "处理表格",
                                "category", "office"
                        ))
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("list", projection.display().kind());
        ToolDisplay.ListView list = (ToolDisplay.ListView) projection.display();
        Assert.assertEquals("spreadsheets", list.items().get(0).title());
        Assert.assertEquals("office", list.items().get(0).subtitle());
        Assert.assertTrue(list.summary().contains("1 个结果"));
    }

    @Test
    public void projectsModelSchemaToSchemaCard() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "get_model_schema",
                Map.of(),
                Map.of("models", List.of(Map.of(
                        "modelCode", "sales",
                        "modelName", "销售",
                        "columns", List.of(Map.of(
                                "id", "amount",
                                "name", "金额",
                                "type", "decimal",
                                "metric", true
                        ))
                ))),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("schema", projection.display().kind());
        ToolDisplay.Schema schema = (ToolDisplay.Schema) projection.display();
        Assert.assertEquals("sales", schema.models().get(0).code());
        Assert.assertEquals("amount", schema.models().get(0).columns().get(0).id());
        Assert.assertEquals(Boolean.TRUE, schema.models().get(0).columns().get(0).metric());
    }

    @Test
    public void projectsToolDescribeWithParameters() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "ToolDescribe",
                Map.of("name", "send_message"),
                Map.of(
                        "name", "send_message",
                        "source", "agent",
                        "source_name", "内置",
                        "description", "向子 Agent 发送消息",
                        "parameters", Map.of("to", "string")
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("describe", projection.display().kind());
        ToolDisplay.Describe describe = (ToolDisplay.Describe) projection.display();
        Assert.assertEquals("send_message", describe.name());
        Assert.assertEquals("内置", describe.sourceName());
        Assert.assertNotNull(describe.parameters());
    }

    @Test
    public void projectsOcrDataAsArtifactText() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "image_ocr",
                Map.of(),
                Map.of(
                        "message", "识别完成",
                        "data", "发票金额：￥1250"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("artifacts", projection.display().kind());
        ToolDisplay.Artifacts artifacts = (ToolDisplay.Artifacts) projection.display();
        Assert.assertEquals("发票金额：￥1250", artifacts.text());
    }

    @Test
    public void projectsOcrMapDataAsTextAndKeepsOnlyFilePathParameters() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "image_ocr",
                Map.of(
                        "file_path", "tooltest/cat.png",
                        "lang", "ch",
                        "prompt", "描述图片内容并识别其中文字"
                ),
                Map.of(
                        "tool", "image_ocr",
                        "ok", true,
                        "message", "ok",
                        "data", Map.of(
                                "file_path", "D:/workspace/tooltest/cat.png",
                                "file_name", "cat.png",
                                "char_count", 116,
                                "text", "<div><img src=\"imgs/a.jpg\" alt=\"Image\" /></div>",
                                "source", "mrag.ocr_utils",
                                "lang", "ch",
                                "ocr_type", "paddleocr-vl"
                        )
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("artifacts", projection.display().kind());
        ToolDisplay.Artifacts artifacts = (ToolDisplay.Artifacts) projection.display();
        Assert.assertEquals("识别完成", artifacts.summary());
        Assert.assertEquals("[图片: Image]", artifacts.text());
        Assert.assertEquals(Map.of("file_path", "tooltest/cat.png"), artifacts.parameters());
        Assert.assertEquals("[图片: Image]", projection.text());
    }

    @Test
    public void projectsBrowserCommandAndConcreteFailureReason() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "browser",
                Map.of("args", List.of("tab", "list"), "intent", "查看标签页"),
                Map.of(
                        "tool_ok", false,
                        "error", "opencli_execution_failed",
                        "detail", Map.of(
                                "ok", false,
                                "tool", "node",
                                "exit_code", 2,
                                "stdout", "",
                                "stderr", "{\n  \"error\": {\n    \"message\": "
                                        + "\"tab list requires --session <name>\"\n  }\n}\n"
                        )
                ),
                null,
                Map.of(),
                false,
                true
        );

        ToolDisplay.Browser browser = (ToolDisplay.Browser) projection.display();
        Assert.assertEquals("tab list", browser.command());
        Assert.assertEquals("tab list requires --session <name>", browser.output());
        Assert.assertEquals("tab list requires --session <name>", projection.text());
    }

    @Test
    public void projectsBrowserStdoutAsOutput() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "browser",
                Map.of("args", List.of("tab", "list", "--session", "tooltest")),
                Map.of(
                        "tool", "node",
                        "ok", true,
                        "exit_code", 0,
                        "stdout", "{\n  \"tabs\": []\n}"
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Browser browser = (ToolDisplay.Browser) projection.display();
        Assert.assertEquals("tab list --session tooltest", browser.command());
        Assert.assertTrue(browser.output().contains("\"tabs\""));
        Assert.assertTrue(projection.text().contains("\"tabs\""));
    }

    @Test
    public void projectsTaskStopFields() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "TaskStop",
                Map.of("agent_id", "agent-1"),
                Map.of(
                        "message", "Successfully stopped task: agent-1 (local_agent)",
                        "agentId", "agent-1",
                        "task_type", "local_agent"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("task_stop", projection.display().kind());
        ToolDisplay.TaskStop display = (ToolDisplay.TaskStop) projection.display();
        Assert.assertEquals("agent-1", display.taskId());
        Assert.assertEquals("local_agent", display.taskType());
        Assert.assertEquals("Successfully stopped task: agent-1", display.message());
    }

    @Test
    public void sendMessageProjectsMessageCardForAllDeliveryModes() {
        ToolDisplayProjector.Projection queued = ToolDisplayProjector.project(
                "SendMessage",
                Map.of("to", "agent-1", "summary", "指导", "message", "继续"),
                Map.of(
                        "status", "success",
                        "messageId", "msg-1",
                        "agentId", "agent-1",
                        "delivery", "queued",
                        "message", "Message queued for delivery to agent-1 at its next tool round."
                ),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplayProjector.Projection failed = ToolDisplayProjector.project(
                "SendMessage",
                Map.of("to", "agent-1", "summary", "指导", "message", "继续"),
                Map.of(
                        "status", "failed",
                        "agentId", "agent-1",
                        "delivery", "resumed_background",
                        "error", "目标子 Agent 不存在"
                ),
                null,
                Map.of(),
                false,
                true
        );
        ToolDisplayProjector.Projection resumed = ToolDisplayProjector.project(
                "SendMessage",
                Map.of("to", "agent-1", "summary", "续跑", "message", "继续"),
                Map.of(
                        "status", "success",
                        "messageId", "msg-2",
                        "agentId", "agent-1",
                        "delivery", "resumed_background",
                        "message", "Agent \"agent-1\" resumed in the background.",
                        "taskId", "agent-1"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("message", queued.display().kind());
        ToolDisplay.Message queuedMessage = (ToolDisplay.Message) queued.display();
        Assert.assertEquals("agent-1", queuedMessage.to());
        Assert.assertEquals("指导", queuedMessage.summary());
        Assert.assertEquals("继续", queuedMessage.message());
        Assert.assertEquals("queued", queuedMessage.status());

        ToolDisplay.Message failedMessage = (ToolDisplay.Message) failed.display();
        Assert.assertEquals("目标子 Agent 不存在", failedMessage.error());

        Assert.assertEquals("message", resumed.display().kind());
        ToolDisplay.Message resumedMessage = (ToolDisplay.Message) resumed.display();
        Assert.assertEquals("resumed_background", resumedMessage.status());
        Assert.assertEquals("agent-1", resumedMessage.to());
    }

    @Test
    public void projectsSearchCardsWithoutResultPayload() {
        ToolDisplay.Search glob = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_glob",
                Map.of("path", "src", "pattern", "**/*.ts"),
                Map.of("files", List.of("src/app.ts")),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertEquals("find", glob.mode());
        Assert.assertEquals("**/*.ts", glob.query());
        Assert.assertEquals("src", glob.path());
        Assert.assertEquals(1, glob.items().size());
        Assert.assertEquals("src/app.ts", glob.items().get(0).path());
        Assert.assertEquals(Integer.valueOf(1), glob.totalCount());
    }

    @Test
    public void projectsGlobFilenamesWithCountAndTruncation() {
        java.util.List<String> filenames = new java.util.ArrayList<>();
        for (int i = 0; i < 60; i++) {
            filenames.add("src/file-" + i + ".ts");
        }
        ToolDisplay.Search glob = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_glob",
                Map.of("path", "src", "pattern", "**/*.ts"),
                Map.of("tool", "workspace_glob", "ok", true,
                        "numFiles", 60, "filenames", filenames, "truncated", false),
                null, Map.of(), false, false
        ).display();

        Assert.assertEquals(50, glob.items().size());
        Assert.assertEquals(Integer.valueOf(60), glob.totalCount());
        Assert.assertEquals(Boolean.TRUE, glob.truncated());
    }

    @Test
    public void projectsGrepContentLinesWithLineNumbers() {
        ToolDisplay.Search grep = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_grep",
                Map.of("pattern", "Controller", "path", "src"),
                Map.of("tool", "workspace_grep", "ok", true, "mode", "content",
                        "numFiles", 2, "filenames", java.util.List.of(),
                        "content", "src/A.java:12:public class AController {\n"
                                + "src/B.java:3:// Controller 入口",
                        "numLines", 2, "numMatches", 2, "truncated", false),
                null, Map.of(), false, false
        ).display();

        Assert.assertEquals(2, grep.items().size());
        Assert.assertEquals("src/A.java", grep.items().get(0).path());
        Assert.assertEquals(Integer.valueOf(12), grep.items().get(0).line());
        Assert.assertEquals("public class AController {", grep.items().get(0).text());
        Assert.assertEquals(Integer.valueOf(2), grep.totalCount());
        Assert.assertEquals(Integer.valueOf(2), grep.matchCount());
        Assert.assertNull(grep.truncated());
    }

    @Test
    public void projectsGrepFilesAndCountModes() {
        ToolDisplay.Search files = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_grep",
                Map.of("pattern", "TODO"),
                Map.of("mode", "files_with_matches", "numFiles", 2,
                        "filenames", java.util.List.of("a.ts", "b.ts"),
                        "numMatches", 5, "truncated", false),
                null, Map.of(), false, false
        ).display();
        Assert.assertEquals(2, files.items().size());
        Assert.assertEquals(Integer.valueOf(5), files.matchCount());

        ToolDisplay.Search count = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_grep",
                Map.of("pattern", "TODO", "output_mode", "count"),
                Map.of("mode", "count", "content", "a.ts:3\nb.ts:2",
                        "numMatches", 5, "truncated", false),
                null, Map.of(), false, false
        ).display();
        Assert.assertEquals(Integer.valueOf(3), count.items().get(0).count());
        Assert.assertEquals("b.ts", count.items().get(1).path());
        Assert.assertEquals(Integer.valueOf(2), count.totalCount());
    }

    @Test
    public void projectsWorkspaceListEntriesAndEmptyResult() {
        ToolDisplay.Search list = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_list",
                Map.of("path", "src"),
                Map.of("path", "src", "entries", java.util.List.of(
                        Map.of("type", "DIR", "path", "components"),
                        Map.of("type", "FILE", "path", "app.ts", "bytes", 1234))),
                null, Map.of(), false, false
        ).display();
        Assert.assertEquals("list", list.mode());
        Assert.assertEquals(2, list.items().size());
        Assert.assertEquals("DIR", list.items().get(0).type());
        Assert.assertEquals(Long.valueOf(1234L), list.items().get(1).bytes());
        Assert.assertEquals(Integer.valueOf(2), list.totalCount());

        ToolDisplay.Search empty = (ToolDisplay.Search) ToolDisplayProjector.project(
                "workspace_glob",
                Map.of("pattern", "**/*.rs"),
                Map.of("numFiles", 0, "filenames", java.util.List.of(), "truncated", false),
                null, Map.of(), false, false
        ).display();
        Assert.assertNotNull(empty.items());
        Assert.assertTrue(empty.items().isEmpty());
        Assert.assertEquals(Integer.valueOf(0), empty.totalCount());
    }

    @Test
    public void projectsWebFetchAsReadableLink() {
        ToolDisplay.WebFetch display = (ToolDisplay.WebFetch) ToolDisplayProjector.project(
                "WebFetch",
                Map.of("url", "https://example.com/news", "prompt", "要点"),
                Map.of(
                        "url", "https://www.sgpjbg.com/baogao/123.html",
                        "durationMs", 5800
                ),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertEquals("web_fetch", display.kind());
        Assert.assertEquals("https://www.sgpjbg.com/baogao/123.html", display.url());
        Assert.assertEquals("sgpjbg.com", display.domain());
        Assert.assertEquals(Long.valueOf(5800L), display.durationMs());

        ToolDisplay.WebFetch fallback = (ToolDisplay.WebFetch) ToolDisplayProjector.project(
                "web_fetch",
                Map.of("url", "https://ai.info/zh/news/x"),
                Map.of(),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertEquals("https://ai.info/zh/news/x", fallback.url());
        Assert.assertEquals("ai.info", fallback.domain());
        Assert.assertNull(fallback.durationMs());
    }

    @Test
    public void projectsWebSearchHitsForFrontendList() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", Boolean.TRUE);
        result.put("query", "中国人平均每天工作时间");
        result.put("durationSec", 14.0);
        Map<String, Object> detailedHit = new LinkedHashMap<>();
        detailedHit.put("title", "2025各国平均工作时长");
        detailedHit.put("url", "https://www.xiaohongshu.com/explore/1");
        detailedHit.put("snippet", "忽略");
        detailedHit.put("faviconUrl", "https://cdn.example.com/xhs.png");
        detailedHit.put("publishedDate", "2026-12-18");
        detailedHit.put("author", "隐藏作者");
        detailedHit.put("timeFilter", Map.of("mode", "provider"));
        detailedHit.put("images", List.of(
                Map.of("imageUrl", "https://cdn.example.com/a.png"),
                Map.of("imageUrl", "https://cdn.example.com/b.png"),
                Map.of("imageUrl", "https://cdn.example.com/c.png"),
                Map.of("imageUrl", "https://cdn.example.com/d.png")
        ));
        result.put("hits", List.of(
                detailedHit,
                Map.of("title", "世界各国的周工作时长", "url", "https://mp.weixin.qq.com/s/abc",
                        "publishedDate", "unknown"),
                Map.of("title", "坏链接", "url", "http://[invalid")
        ));

        ToolDisplay.WebSearch display = (ToolDisplay.WebSearch) ToolDisplayProjector.project(
                "WebSearch",
                Map.of("query", "中国人平均每天工作时间"),
                result,
                null,
                Map.of(),
                false,
                false
        ).display();

        Assert.assertEquals("web_search", display.kind());
        Assert.assertEquals("中国人平均每天工作时间", display.query());
        Assert.assertEquals(Double.valueOf(14.0), display.durationSec());
        Assert.assertEquals(3, display.hits().size());
        Assert.assertEquals("2025各国平均工作时长", display.hits().get(0).title());
        Assert.assertEquals("https://www.xiaohongshu.com/explore/1", display.hits().get(0).url());
        Assert.assertEquals("xiaohongshu.com", display.hits().get(0).domain());
        Assert.assertEquals("https://cdn.example.com/xhs.png", display.hits().get(0).faviconUrl());
        Assert.assertEquals("2026-12-18", display.hits().get(0).publishedDate());
        Assert.assertEquals(List.of(
                "https://cdn.example.com/a.png",
                "https://cdn.example.com/b.png",
                "https://cdn.example.com/c.png"
        ), display.hits().get(0).imageUrls());
        Assert.assertEquals("mp.weixin.qq.com", display.hits().get(1).domain());
        Assert.assertNull(display.hits().get(1).faviconUrl());
        Assert.assertNull(display.hits().get(1).publishedDate());
        Assert.assertNull(display.hits().get(2).domain());
        String serialized = JSON.toJSONString(display);
        Assert.assertFalse(serialized.contains("隐藏作者"));
        Assert.assertFalse(serialized.contains("timeFilter"));
    }

    @Test
    public void projectsTodoStepsFromResultBeforeInput() {
        ToolDisplay.Todo display = (ToolDisplay.Todo) ToolDisplayProjector.project(
                "TodoWrite",
                Map.of("todos", List.of(Map.of("content", "旧标题", "status", "pending"))),
                Map.of("tasks", List.of(
                        Map.of("id", "1", "subject", "写计划", "status", "completed"),
                        Map.of("id", "2", "subject", "开始实现", "status", "in_progress")
                )),
                null,
                Map.of(),
                false,
                false
        ).display();

        Assert.assertEquals(2, display.steps().size());
        Assert.assertEquals("写计划", display.steps().get(0).title());
        Assert.assertEquals("completed", display.steps().get(0).status());
        Assert.assertEquals("开始实现", display.steps().get(1).title());
        Assert.assertEquals("in_progress", display.steps().get(1).status());
    }

    @Test
    public void projectsPlanGuidanceAndPlanPreview() {
        ToolDisplay.PlanGuidance guidance = (ToolDisplay.PlanGuidance) ToolDisplayProjector.project(
                "EnterPlanMode",
                Map.of(),
                Map.of("instructions", "## 计划模式\n先只读探索。"),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertTrue(guidance.markdown().contains("先只读探索"));

        ToolDisplay.Plan plan = (ToolDisplay.Plan) ToolDisplayProjector.project(
                "ExitPlanMode",
                Map.of("plan", "# 方案\n- 步骤一", "planFilePath", ".cute/plan.md"),
                Map.of(),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertEquals("# 方案\n- 步骤一", plan.markdown());
        Assert.assertEquals(".cute/plan.md", plan.planFilePath());
    }

    @Test
    public void projectsAskUserQuestionAndSkillText() {
        ToolDisplay.AskUser ask = (ToolDisplay.AskUser) ToolDisplayProjector.project(
                "AskUserQuestion",
                Map.of("questions", List.of(Map.of(
                        "question", "继续吗？",
                        "header", "确认",
                        "options", List.of(
                                Map.of("label", "是", "description", "继续"),
                                Map.of("label", "否", "description", "停止")
                        )
                ))),
                Map.of("answers", Map.of("继续吗？", "是")),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertEquals(1, ask.questions().size());
        Assert.assertEquals("继续吗？", ask.questions().get(0).question());
        Assert.assertEquals("是", ask.questions().get(0).answer());

        ToolDisplay.Skill skill = (ToolDisplay.Skill) ToolDisplayProjector.project(
                "skill_view",
                Map.of("name", "sql-analysis", "file_path", "references/metrics.md"),
                Map.of("name", "sql-analysis", "content", "# 指标定义"),
                null,
                Map.of(),
                false,
                false
        ).display();
        Assert.assertEquals("sql-analysis", skill.name());
        Assert.assertEquals("references/metrics.md", skill.args());
        Assert.assertEquals("# 指标定义", skill.output());
    }

    @Test
    public void agentDispatchRequiresRealIdentity() {
        ToolDisplayProjector.Projection rejected = ToolDisplayProjector.project(
                "Agent",
                Map.of("prompt", "scan"),
                Map.of("status", "failed", "agentId", "agent-candidate", "error", "配额不足"),
                null,
                Map.of(),
                false,
                true
        );
        ToolDisplayProjector.Projection completed = ToolDisplayProjector.project(
                "Agent",
                Map.of("prompt", "scan", "subagent_type", "Explore"),
                Map.of(
                        "status", "completed",
                        "agentId", "agent-real",
                        "agentType", "Explore",
                        "content", List.of(Map.of("type", "text", "text", "完成"))
                ),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplayProjector.Projection task = ToolDisplayProjector.project(
                "Task",
                Map.of("prompt", "scan"),
                Map.of(
                        "status", "async_launched",
                        "agentId", "agent-bg",
                        "childSessionId", "sub_agent-bg"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("text", rejected.display().kind());
        Assert.assertEquals("agent", completed.display().kind());
        Assert.assertEquals("agent-real", ((ToolDisplay.Agent) completed.display()).agentId());
        Assert.assertEquals("agent", task.display().kind());
        Assert.assertEquals("sub_agent-bg", ((ToolDisplay.Agent) task.display()).childSessionId());
    }

    @Test
    public void projectsReadMcpResourceAsReadCard() {
        ToolDisplayProjector.Projection ok = ToolDisplayProjector.project(
                "ReadMcpResource",
                Map.of("server", "docs", "uri", "file:///README.md"),
                Map.of(
                        "server", "docs",
                        "uri", "file:///README.md",
                        "content", "# 标题\n正文"
                ),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplayProjector.Projection error = ToolDisplayProjector.project(
                "ReadMcpResource",
                Map.of("server", "docs", "uri", "file:///README.md"),
                Map.of(
                        "server", "docs",
                        "uri", "file:///README.md",
                        "content", "Resource read Error. Server does not provide the resources capability"
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.Read read = (ToolDisplay.Read) ok.display();
        Assert.assertEquals("read", ok.display().kind());
        Assert.assertEquals("file:///README.md", read.path());
        Assert.assertEquals("# 标题\n正文", read.snippet());
        Assert.assertNull(read.notice());
        ToolDisplay.Read failed = (ToolDisplay.Read) error.display();
        Assert.assertNull(failed.snippet());
        Assert.assertTrue(failed.notice().contains("does not provide"));
    }

    @Test
    public void projectsListMcpResourceTemplatesAsListCard() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "ListMcpResourceTemplates",
                Map.of("server", "docs"),
                Map.of(
                        "resourceTemplates", List.of(Map.of(
                                "uriTemplate", "docs://{path}",
                                "name", "DocTemplate",
                                "title", "Doc template",
                                "description", "Read a document by path",
                                "mimeType", "text/markdown",
                                "server", "docs"
                        )),
                        "count", 1
                ),
                null,
                Map.of(),
                false,
                false
        );

        ToolDisplay.ListView list = (ToolDisplay.ListView) projection.display();
        Assert.assertEquals("list", projection.display().kind());
        Assert.assertEquals("MCP 资源模板 · 1 个", list.summary());
        Assert.assertEquals(1, list.items().size());
        ToolDisplay.ListItem item = list.items().get(0);
        Assert.assertEquals("Doc template", item.title());
        Assert.assertEquals("docs", item.subtitle());
        Assert.assertTrue(item.description().contains("docs://{path}"));
        Assert.assertEquals("text/markdown", item.meta());
    }

    @Test
    public void projectsMemoryToKeyValueWithoutInternalFields() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "memory",
                Map.of("action", "add", "target", "user"),
                Map.of(
                        "success", true,
                        "message", "added",
                        "used_chars", 1301,
                        "limit_chars", 1375,
                        "staged", false,
                        "store", "MyBatisCuratedMemoryStore",
                        "owner_id", "bd6d94ad",
                        "owner_type", "USER"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("keyvalue", projection.display().kind());
        ToolDisplay.KeyValue keyValue = (ToolDisplay.KeyValue) projection.display();
        Assert.assertTrue(keyValue.summary().contains("新增记忆"));
        Assert.assertTrue(keyValue.fields().stream()
                .anyMatch(field -> "用量".equals(field.label())
                        && field.value().equals("1301 / 1375 字符")));
        Assert.assertFalse(keyValue.fields().stream()
                .anyMatch(field -> "owner_id".equals(field.label())
                        || "store".equals(field.label())));
    }

    @Test
    public void projectsRunSqlToTableWithPreviewAndCsv() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "run_sql",
                Map.of("sql", "select amount from sales"),
                Map.of(
                        "columns", List.of(
                                Map.of("name", "采购总价格", "type", "DECIMAL"),
                                Map.of("name", "采购量", "type", "DECIMAL")
                        ),
                        "rows", List.of(
                                Map.of("采购总价格", 1250.5, "采购量", 3)
                        ),
                        "rowCount", 1,
                        "truncated", false,
                        "csvPath", "test-tools/sql_probe.csv"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("table", projection.display().kind());
        ToolDisplay.Table table = (ToolDisplay.Table) projection.display();
        Assert.assertEquals(2, table.columns().size());
        Assert.assertEquals(List.of("1250.5", "3"), table.rows().get(0));
        Assert.assertEquals("test-tools/sql_probe.csv", table.file().path());
        Assert.assertTrue(table.summary().contains("1 行"));
    }

    @Test
    public void projectsRunSqlDryRunPlan() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "run_sql",
                Map.of("sql", "select 1", "dryRun", true),
                Map.of(
                        "status", "ok",
                        "dryRun", true,
                        "planRows", List.of("Project [amount]"),
                        "hint", "静态校验与执行计划均通过，未取数"
                ),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("table", projection.display().kind());
        ToolDisplay.Table table = (ToolDisplay.Table) projection.display();
        Assert.assertEquals(List.of("Project [amount]"), table.planRows());
        Assert.assertTrue(table.summary().contains("未取数"));
    }

    @Test
    public void projectsSessionSearchAndUiComponentsAsLists() {
        ToolDisplayProjector.Projection search = ToolDisplayProjector.project(
                "session_search",
                Map.of("query", "报销"),
                Map.of(
                        "mode", "discover",
                        "results", List.of(Map.of(
                                "session_id", "s-1",
                                "title", "差旅报销",
                                "snippet", "报销流程如下",
                                "last_active_at", "2026-12-17"
                        ))
                ),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplayProjector.Projection components = ToolDisplayProjector.project(
                "get_ui_components",
                Map.of(),
                "### Charts\nBarChart(series, x, y)\nLineChart(series, x)",
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("list", search.display().kind());
        ToolDisplay.ListView searchList = (ToolDisplay.ListView) search.display();
        Assert.assertEquals("差旅报销", searchList.items().get(0).title());
        Assert.assertEquals("list", components.display().kind());
        ToolDisplay.ListView componentList = (ToolDisplay.ListView) components.display();
        Assert.assertEquals(2, componentList.items().size());
        Assert.assertEquals("BarChart", componentList.items().get(0).title());
    }

    @Test
    public void browserDoesNotTreatRawJsonAsPreviewSummary() {
        ToolDisplayProjector.Projection raw = ToolDisplayProjector.project(
                "browser",
                Map.of(),
                "{\"unknown\":true}",
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplayProjector.Projection viewport = ToolDisplayProjector.project(
                "browser",
                Map.of(),
                Map.of("stdout", "{\"tree\":\"button: 登录\",\"url\":\"https://example.com\"}"),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("text", raw.display().kind());
        Assert.assertEquals("浏览器操作完成", ((ToolDisplay.Text) raw.display()).summary());
        Assert.assertEquals("", raw.text());
        Assert.assertEquals("browser", viewport.display().kind());
        ToolDisplay.Browser browser = (ToolDisplay.Browser) viewport.display();
        Assert.assertEquals("https://example.com", browser.url());
        Assert.assertEquals("button: 登录", browser.summary());
    }
}
