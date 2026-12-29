package org.wwz.ai.domain.agent.runtime.tool.factory;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.ExecCommandTool;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.WriteStdinTool;
import org.wwz.ai.domain.agent.runtime.tool.common.skill.SkillViewTool;
import org.wwz.ai.domain.agent.runtime.tool.common.skill.SkillsSearchTool;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContractRegistry;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemaValidator;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.DefaultSkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillMarkdownParser;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPathGuard;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeLayout;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillScriptDiscoverer;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 核心工具输出契约：声明非空 outputSchema，代表性成功返回通过校验，
 * 校验器能识别缺字段与类型错误。
 */
public class ToolOutputSchemaTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static final List<String> CORE_TOOLS = List.of(
            "workspace_read",
            "workspace_write",
            "workspace_edit",
            "workspace_list",
            "workspace_glob",
            "workspace_grep",
            "exec_command",
            "write_stdin",
            "web_search",
            "web_fetch",
            "todo_write",
            "agent",
            "agent_list",
            "task_stop",
            "send_message",
            "ask_user_question",
            "skill_view",
            "skills_search"
    );

    @Test
    public void coreToolsDeclareNonEmptyOutputSchema() {
        ToolCollection tools = coreToolCollection();
        for (String name : CORE_TOOLS) {
            ToolContract contract = ToolContractRegistry.resolve(tools.getTool(name), tools.getAgentContext());
            Assert.assertNotNull("missing tool: " + name, contract);
            Assert.assertNotNull("missing outputSchema: " + name, contract.getOutputSchema());
            Assert.assertFalse("empty outputSchema: " + name, contract.getOutputSchema().isEmpty());
        }
    }

    @Test
    public void representativeSuccessOutputsMatchDeclaredSchemas() {
        ToolCollection tools = coreToolCollection();
        assertMatches(tools, "workspace_read", map(
                "tool", "workspace_read", "ok", true, "type", "text", "filePath", "src/a.txt",
                "startLine", 1, "numLines", 2, "totalLines", 2, "content", "a\nb"));
        assertMatches(tools, "workspace_read", map(
                "tool", "workspace_read", "ok", true, "type", "file_unchanged", "filePath", "src/a.txt"));
        assertMatches(tools, "workspace_read", map(
                "type", "image", "base64", "AAAA", "mimeType", "image/png", "originalSize", 100));
        assertMatches(tools, "workspace_read", map(
                "tool", "workspace_read", "ok", true, "type", "text", "filePath", "src/a.txt",
                "content", "a", "numLines", 1, "startLine", 1, "totalLines", 1,
                "truncated", true, "truncatedByTokenCap", true, "partialViewNotice", "notice"));

        assertMatches(tools, "workspace_write", map(
                "tool", "workspace_write", "ok", true, "type", "create", "filePath", "src/a.txt",
                "content", "hello", "structuredPatch", List.of(), "originalFile", null, "userModified", false));
        assertMatches(tools, "workspace_edit", map(
                "tool", "workspace_edit", "ok", true, "filePath", "src/a.txt", "oldString", "a",
                "newString", "b", "originalFile", "a", "structuredPatch", List.of(map(
                        "oldStart", 1, "oldLines", 1, "newStart", 1, "newLines", 1,
                        "lines", List.of("-a", "+b"))),
                "userModified", false, "replaceAll", false, "matchStrategy", "exact",
                "matchCandidateCount", 1));
        assertMatches(tools, "workspace_list", map(
                "tool", "workspace_list", "ok", true, "path", "src",
                "entries", List.of(map("type", "file", "path", "a.txt", "bytes", 12))));
        assertMatches(tools, "workspace_glob", map(
                "tool", "workspace_glob", "ok", true, "durationMs", 1, "numFiles", 1,
                "filenames", List.of("src/a.txt"), "truncated", false));
        assertMatches(tools, "workspace_grep", map(
                "tool", "workspace_grep", "ok", true, "mode", "files_with_matches", "durationMs", 1,
                "numFiles", 1, "filenames", List.of("src/a.txt"), "numMatches", 1, "truncated", false));

        assertMatches(tools, "exec_command", map(
                "tool", "exec_command", "ok", false, "status", "running",
                "command_status", "running", "session_id", "sh_1", "command_id", "cmd_1",
                "output", "hi", "cursor", 2, "truncated", false, "timed_out", false,
                "backend", "e2b-pipe", "pty", false, "cwd", "."));
        assertMatches(tools, "write_stdin", map(
                "tool", "write_stdin", "ok", true, "status", "exited",
                "command_status", "done", "session_id", "sh_1", "command_id", "cmd_1",
                "output", "done", "cursor", 4, "exit_code", 0,
                "truncated", false, "timed_out", false, "backend", "e2b-pipe",
                "pty", false, "cwd", "."));
        assertMatches(tools, "web_search", map(
                "tool", "web_search", "ok", true, "query", "q", "provider", "exa", "durationSec", 0.5,
                "hits", List.of(map("title", "t", "url", "https://example.com", "snippet", "s")),
                "reminder", "Cite sources"));
        assertMatches(tools, "web_fetch", map(
                "tool", "web_fetch", "ok", true, "url", "https://example.com", "status", 200,
                "bytes", 100, "durationMs", 10, "prompt", "p", "fromCache", false,
                "contentFormat", "markdown", "contentSource", "direct", "wordCount", 20,
                "content", "hello", "degraded", false));

        assertMatches(tools, "todo_write", map(
                "tool", "todo_write", "ok", true, "message", "ok", "oldCount", 0, "newCount", 1,
                "tasks", List.of(map("id", "1", "subject", "s", "status", "pending",
                        "description", "d", "activeForm", "doing"))));
        assertMatches(tools, "agent", map(
                "status", "completed", "agentId", "a1", "agentType", "general-purpose",
                "description", "d", "prompt", "p", "content", List.of(map("type", "text", "text", "done")),
                "totalToolUseCount", 2, "totalDurationMs", 100, "totalTokens", 50));
        assertMatches(tools, "agent", map(
                "status", "async_launched", "isAsync", true, "agentId", "a1", "agentType", "general-purpose",
                "description", "d", "prompt", "p", "childSessionId", "sub_a1", "backgroundTaskId", "a1"));
        assertMatches(tools, "agent_list", map(
                "tool", "agent_list", "ok", true, "callerAgentId", "main", "count", 1, "truncated", false,
                "agents", List.of(map("agentId", "a1", "status", "running", "childSessionId", "sub_a1",
                        "startedAtMs", 1, "canMessage", true, "canResume", false)),
                "message", "list"));
        assertMatches(tools, "task_stop", map(
                "message", "stopped", "agentId", "a1", "task_type", "local_agent"));
        assertMatches(tools, "send_message", map(
                "status", "success", "messageId", "m1", "agentId", "a1", "delivery", "delivered",
                "message", "hello"));
        assertMatches(tools, "ask_user_question", map(
                "questions", List.of(map("question", "q?", "header", "h",
                        "options", List.of(map("label", "l1", "description", "d1"),
                                map("label", "l2", "description", "d2"))))));
        assertMatches(tools, "skill_view", map(
                "tool", "skill_view", "ok", true, "name", "sql-analysis", "id", "sql-analysis",
                "description", "d", "skillDir", "skills/sql-analysis",
                "linkedFiles", List.of(map("path", "references/a.md", "kind", "reference")),
                "availableScripts", List.of("python skills/sql-analysis/scripts/run.py"),
                "content", "# skill"));
        assertMatches(tools, "skill_view", map(
                "tool", "skill_view", "ok", true, "name", "sql-analysis", "file", "references/a.md",
                "content", "text", "truncated", true));
        assertMatches(tools, "skills_search", map(
                "tool", "skills_search", "ok", true, "total", 1,
                "items", List.of(map("id", "sql-analysis", "name", "sql-analysis", "description", "d",
                        "category", "data", "tags", List.of("sql"), "score", 1.5)),
                "hint", "Use skill_view"));
    }

    @Test
    public void validatorRejectsMissingRequiredFieldAndWrongType() {
        Map<String, Object> schema = map(
                "type", "object",
                "properties", map("path", map("type", "string"), "count", map("type", "integer")),
                "required", List.of("path", "count"));

        Assert.assertTrue(ToolOutputSchemaValidator.validate(schema, map("path", "a", "count", 1)).valid());

        ToolOutputSchemaValidator.Result missing = ToolOutputSchemaValidator.validate(schema, map("path", "a"));
        Assert.assertFalse(missing.valid());
        Assert.assertTrue(missing.error().contains("count"));

        ToolOutputSchemaValidator.Result wrongType = ToolOutputSchemaValidator.validate(
                schema, map("path", "a", "count", "one"));
        Assert.assertFalse(wrongType.valid());
        Assert.assertTrue(wrongType.error().contains("$.count"));
    }

    @Test
    public void validatorSupportsOneOfAndAnyOf() {
        Map<String, Object> a = map("type", "object", "properties", map("kind", map("type", "string", "enum", List.of("a"))),
                "required", List.of("kind"));
        Map<String, Object> b = map("type", "object", "properties", map("kind", map("type", "string", "enum", List.of("b"))),
                "required", List.of("kind"));
        Map<String, Object> exclusive = map("oneOf", List.of(a, b));

        Assert.assertTrue(ToolOutputSchemaValidator.validate(exclusive, map("kind", "a")).valid());
        Assert.assertFalse(ToolOutputSchemaValidator.validate(exclusive, map("kind", "c")).valid());

        Map<String, Object> any = map("anyOf", List.of(a, b));
        Assert.assertTrue(ToolOutputSchemaValidator.validate(any, map("kind", "b")).valid());
    }

    @Test
    public void validatorRejectsUnknownBusinessFieldsButAllowsTransportFields() {
        Map<String, Object> schema = ToolOutputSchemas.workspaceRead();
        Assert.assertTrue(ToolOutputSchemaValidator.validate(schema, map(
                "tool", "workspace_read", "ok", true, "type", "image",
                "base64", "AAAA", "mimeType", "image/png", "originalSize", 100)).valid());

        ToolOutputSchemaValidator.Result unknown = ToolOutputSchemaValidator.validate(schema, map(
                "tool", "workspace_read", "ok", true, "type", "image",
                "base64", "AAAA", "mimeType", "image/png", "originalSize", 100,
                "filePath", "legacy-extra-field.png"));
        Assert.assertFalse(unknown.valid());
        Assert.assertNotNull(unknown.error());

        ToolOutputSchemaValidator.Result businessUnknown = ToolOutputSchemaValidator.validate(
                ToolOutputSchemas.workspaceGlob(),
                map("tool", "workspace_glob", "ok", true, "durationMs", 1, "numFiles", 0,
                        "filenames", List.of(), "truncated", false, "unexpected", true));
        Assert.assertFalse(businessUnknown.valid());
        Assert.assertTrue(businessUnknown.error().contains("unexpected field 'unexpected'"));
    }

    @Test
    public void realWorkspaceToolOutputsMatchDeclaredSchemas() throws Exception {
        Path root = folder.newFolder("ws").toPath();
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(root.toString())
                .build();
        DefaultSkillRegistry registry = new DefaultSkillRegistry(
                skillOptions, new SkillMarkdownParser(),
                new SkillScriptDiscoverer(new SkillPathGuard()), new SkillPathGuard());
        WorkspaceService service = new WorkspaceService(
                options, new WorkspacePathGuard(), registry, new SkillVirtualPaths(skillOptions));
        service.setHomeFileClient(homeClientStub());
        AgentContext context = AgentContext.builder()
                .requestId("req-workspace-schema")
                .sessionId("session-workspace-schema")
                .userId("1").workspaceRoot("home:1")
                .build();

        ToolCollection tools = new ToolCollection();
        tools.addTool(new WorkspaceReadTool(service, options));
        tools.addTool(new WorkspaceWriteTool(service, options));
        tools.addTool(new WorkspaceEditTool(service, options));
        tools.addTool(new WorkspaceListTool(service, options));
        tools.addTool(new WorkspaceGlobTool(service, options));
        tools.addTool(new WorkspaceGrepTool(service, options));
        context.setToolCollection(tools);

        assertSuccessMatches(tools, context, "workspace_write",
                tools.getTool("workspace_write").execute(
                        map("file_path", "demo.txt", "content", "alpha\nbeta\ngamma\n"), context));
        assertSuccessMatches(tools, context, "workspace_read",
                tools.getTool("workspace_read").execute(map("file_path", "demo.txt"), context));
        assertSuccessMatches(tools, context, "workspace_edit",
                tools.getTool("workspace_edit").execute(
                        map("file_path", "demo.txt", "old_string", "beta", "new_string", "BETA"), context));
        assertSuccessMatches(tools, context, "workspace_list",
                tools.getTool("workspace_list").execute(map("path", "."), context));
        assertSuccessMatches(tools, context, "workspace_glob",
                tools.getTool("workspace_glob").execute(map("path", ".", "pattern", "*.txt"), context));
        assertSuccessMatches(tools, context, "workspace_grep",
                tools.getTool("workspace_grep").execute(map("path", ".", "pattern", "BETA"), context));
    }

    /** Home 服务替身： canned 成功结果，只验输出 schema 形状。 */
    private static org.wwz.ai.domain.agent.adapter.port.HomeFileClient homeClientStub() {
        var client = org.mockito.Mockito.mock(
                org.wwz.ai.domain.agent.adapter.port.HomeFileClient.class);
        var api = org.wwz.ai.domain.agent.adapter.port.HomeFileClient.class;
        org.mockito.Mockito.when(client.isAvailable()).thenReturn(true);
        org.mockito.Mockito.when(client.write(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeWrite(
                        "create", "workspace/demo.txt", "alpha\nbeta\ngamma\n", null,
                        List.of(), false, 1L, null, 1L, 17L, 1L, "utf-8", "lf", false, false));
        org.mockito.Mockito.when(client.stat(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeStat(
                                "1", "workspace/demo.txt", false, "file", false, null, null,
                                null, null, false, 1L),
                        new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeStat(
                                "1", "workspace/demo.txt", true, "file", false, 17L, 1L,
                                null, 1L, false, 1L));
        org.mockito.Mockito.when(client.read(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeRead(
                        "1", "workspace/demo.txt", true, false, 1L, 17L, 1L, null, 1L,
                        "alpha\nbeta\ngamma\n", null, "utf-8", null, 17L, false, null,
                        1, 3, 3, null));
        org.mockito.Mockito.when(client.edit(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeEdit(
                        "workspace/demo.txt", "beta", "BETA", "alpha\nbeta\ngamma\n",
                        List.of(), false, false, "exact", 1, 2L, null, 2L, 17L, 1L,
                        "utf-8", "lf", false, 1, false, false));
        org.mockito.Mockito.when(client.tree(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeTree(
                        "1", "workspace", false,
                        List.of(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.Entry(
                                "demo.txt", "workspace/demo.txt", "file", false, 17L, 1L,
                                null, null, null, false, 1)),
                        false, 1L));
        org.mockito.Mockito.when(client.glob(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeGlob(
                        1, 1, List.of("workspace/demo.txt"), false, "*.txt", "workspace", 1L));
        org.mockito.Mockito.when(client.grep(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.HomeGrep(
                        "files_with_matches", 1, 1, List.of("workspace/demo.txt"),
                        List.of(new org.wwz.ai.domain.agent.adapter.port.HomeFileClient.GrepEntry(
                                "workspace/demo.txt", 2, "BETA", null, null)),
                        null, null, 1, false, null, null, "fallback", 1L));
        return client;
    }

    private static ToolCollection coreToolCollection() {
        ToolCollection tools = MaximalToolCollectionFixture.build();
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().build();
        tools.addTool(new ExecCommandTool(options, new SkillVirtualPaths(options)));
        tools.addTool(new WriteStdinTool(options));
        tools.addTool(new SkillViewTool(null, null, null, null, options));
        tools.addTool(new SkillsSearchTool(null));
        return tools;
    }

    private static void assertMatches(ToolCollection tools, String toolName, Map<String, Object> sample) {
        ToolContract contract = ToolContractRegistry.resolve(tools.getTool(toolName), tools.getAgentContext());
        Assert.assertNotNull("missing tool: " + toolName, contract);
        ToolOutputSchemaValidator.Result result =
                ToolOutputSchemaValidator.validate(contract.getOutputSchema(), sample);
        Assert.assertTrue(toolName + " output mismatch: " + result.error(), result.valid());
    }

    private static void assertSuccessMatches(ToolCollection tools,
                                             AgentContext context,
                                             String toolName,
                                             Object rawPayload) {
        Assert.assertTrue("expected ToolResultPayload for " + toolName, rawPayload instanceof ToolResultPayload);
        ToolResultPayload payload = (ToolResultPayload) rawPayload;
        Assert.assertFalse("tool failed: " + toolName + " -> " + payload.getErrorMsg(),
                Boolean.TRUE.equals(payload.getFailed()));
        ToolContract contract = ToolContractRegistry.resolve(tools.getTool(toolName), context);
        ToolOutputSchemaValidator.Result result =
                ToolOutputSchemaValidator.validate(contract.getOutputSchema(), payload.getLlmData());
        Assert.assertTrue(toolName + " real output mismatch: " + result.error(), result.valid());
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            result.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return result;
    }
}
