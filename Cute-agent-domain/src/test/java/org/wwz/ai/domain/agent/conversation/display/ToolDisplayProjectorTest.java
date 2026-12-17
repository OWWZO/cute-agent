package org.wwz.ai.domain.agent.conversation.display;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Map;

public class ToolDisplayProjectorTest {

    @Test
    public void projectsCommandFromStructuredResult() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "bash",
                Map.of("command", "ls -la"),
                Map.of("exit_code", 0, "stdout", "a.txt\nb.txt", "stderr", ""),
                null,
                Map.of(),
                false,
                false
        );

        Assert.assertEquals("command", projection.display().kind());
        ToolDisplay.Command command = (ToolDisplay.Command) projection.display();
        Assert.assertEquals("ls -la", command.command());
        Assert.assertEquals(Integer.valueOf(0), command.exitCode());
        Assert.assertTrue(command.stdoutTail().contains("a.txt"));
    }

    @Test
    public void stripsFileServiceUrlsFromArtifactText() {
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                "code_execution",
                Map.of("command", "generate"),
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
                Map.of("path", "src/app.ts"),
                Map.of("type", "text", "path", "src/app.ts", "content", "const a = 1;"),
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
                Map.of("path", "src/app.ts"),
                Map.of("type", "file_unchanged", "path", "src/app.ts", "message", "文件未变化"),
                null,
                Map.of(),
                false,
                false
        );
        ToolDisplay.Read notice = (ToolDisplay.Read) unchanged.display();
        Assert.assertEquals("文件未变化", notice.notice());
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
    public void projectsArtifactsWithoutInternalUrls() {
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
    }

    @Test
    public void agentListResultStaysGenericTextCard() {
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

        Assert.assertEquals("text", projection.display().kind());
        Assert.assertTrue(projection.display() instanceof ToolDisplay.Text);
    }

    @Test
    public void taskStopResultStaysGenericTextCard() {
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

        Assert.assertEquals("text", projection.display().kind());
        Assert.assertTrue(projection.display() instanceof ToolDisplay.Text);
    }

    @Test
    public void sendMessageOnlyResumedBackgroundBecomesAgentCard() {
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

        Assert.assertEquals("text", queued.display().kind());
        Assert.assertEquals("text", failed.display().kind());
        Assert.assertEquals("agent", resumed.display().kind());
        ToolDisplay.Agent agent = (ToolDisplay.Agent) resumed.display();
        Assert.assertEquals("agent-1", agent.agentId());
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
}
