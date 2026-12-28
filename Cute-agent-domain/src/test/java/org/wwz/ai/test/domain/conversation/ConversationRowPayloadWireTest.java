package org.wwz.ai.test.domain.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.display.ToolDisplay;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * wire payload 只允许 schema 字段：未知键必须在序列化边界丢弃。
 */
public class ConversationRowPayloadWireTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void turnHeaderDropsUnknownKeys() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", "hi");
        payload.put("origin", "backgroundResult");
        payload.put("originMeta", Map.of(
                "backgroundSource", "subagent",
                "workId", "task-1",
                "title", "子 Agent 完成",
                "legacyNested", "drop-me"
        ));
        payload.put("closed", true);
        payload.put("conclusionRowId", "assistant:llm:7");
        payload.put("runIds", List.of("run-1", "run-2"));
        payload.put("toolCount", 3);
        payload.put("hasTrajectory", true);
        payload.put("workSegments", List.of(Map.of(
                "runId", "run-1",
                "state", "RUNNING",
                "startedAt", "2026-12-11T00:00:00Z",
                "legacyField", "drop-me"
        )));
        payload.put("legacyEventData", Map.of("secret", "drop-me"));

        Map<?, ?> wire = wirePayload(ConversationRowKind.TURN_HEADER, payload);

        Assert.assertEquals("hi", wire.get("title"));
        Assert.assertEquals("backgroundResult", wire.get("origin"));
        Assert.assertEquals(Boolean.TRUE, wire.get("closed"));
        Assert.assertEquals("assistant:llm:7", wire.get("conclusionRowId"));
        Map<?, ?> originMeta = (Map<?, ?>) wire.get("originMeta");
        Assert.assertEquals("subagent", originMeta.get("backgroundSource"));
        Assert.assertEquals("task-1", originMeta.get("workId"));
        Assert.assertEquals("子 Agent 完成", originMeta.get("title"));
        Assert.assertFalse(originMeta.containsKey("legacyNested"));
        Assert.assertEquals(List.of("run-1", "run-2"), wire.get("runIds"));
        Assert.assertEquals(3, ((Number) wire.get("toolCount")).intValue());
        Assert.assertEquals(Boolean.TRUE, wire.get("hasTrajectory"));
        Assert.assertFalse(wire.containsKey("legacyEventData"));
        Map<?, ?> segment = (Map<?, ?>) ((List<?>) wire.get("workSegments")).get(0);
        Assert.assertFalse(segment.containsKey("legacyField"));
    }

    @Test
    public void toolCallKeepsIdentityAndDisplayOnly() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", "call-1");
        payload.put("streamToolKey", 17);
        payload.put("toolName", "read_file");
        payload.put("status", "inputStreaming");
        payload.put("inputText", "{\"path\":\"a.txt\"");
        payload.put("inputTruncated", true);
        payload.put("inputLength", 24038);
        payload.put("inputBodyLength", 20000);
        payload.put("inputLineCount", 2000);
        payload.put("input", Map.of("path", "a.txt"));
        payload.put("output", Map.of(
                "text", "done",
                "display", Map.of("kind", "text", "summary", "done")
        ));
        payload.put("error", Map.of("message", "legacy-alias"));
        payload.put("messageType", "tool_call");
        payload.put("stage", Map.of("messageType", "deep_search"));
        payload.put("argumentsText", "legacy");
        payload.put("argsStreaming", true);
        payload.put("errorMsg", "legacy-alias");

        Map<?, ?> wire = wirePayload(ConversationRowKind.TOOL_CALL, payload);

        Assert.assertEquals("call-1", wire.get("toolCallId"));
        Assert.assertEquals("17", wire.get("streamToolKey"));
        Assert.assertEquals("read_file", wire.get("toolName"));
        Assert.assertEquals("inputStreaming", wire.get("status"));
        Assert.assertEquals("{\"path\":\"a.txt\"", wire.get("inputText"));
        Assert.assertEquals(Boolean.TRUE, wire.get("inputTruncated"));
        Assert.assertEquals(24038, ((Number) wire.get("inputLength")).intValue());
        Assert.assertEquals(20000, ((Number) wire.get("inputBodyLength")).intValue());
        Assert.assertEquals(2000, ((Number) wire.get("inputLineCount")).intValue());
        Assert.assertFalse(wire.containsKey("messageType"));
        Assert.assertFalse(wire.containsKey("stage"));
        Assert.assertFalse(wire.containsKey("argumentsText"));
        Assert.assertFalse(wire.containsKey("argsStreaming"));
        Assert.assertFalse(wire.containsKey("errorMsg"));
        Assert.assertTrue(wire.get("input") instanceof Map);
        Assert.assertTrue(wire.get("output") instanceof Map);
        Assert.assertTrue(wire.get("error") instanceof Map);
    }

    @Test
    public void hitlKeepsDecisionFields() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("interactionType", "plan_approval");
        payload.put("approvalId", "approval-1");
        payload.put("planContent", "# plan");
        payload.put("approved", true);
        payload.put("feedback", "ok");
        payload.put("hitlStatus", "completed");
        payload.put("resolved", true);
        payload.put("editedPlanContent", "legacy");

        Map<?, ?> wire = wirePayload(ConversationRowKind.HITL, payload);

        Assert.assertEquals("approval-1", wire.get("approvalId"));
        Assert.assertEquals("# plan", wire.get("planContent"));
        Assert.assertEquals(Boolean.TRUE, wire.get("approved"));
        Assert.assertEquals(Boolean.TRUE, wire.get("resolved"));
        Assert.assertFalse(wire.containsKey("editedPlanContent"));
    }

    @Test
    public void toolDisplaySerialisesItsKindAndBoundedFields() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", "call-1");
        payload.put("toolName", "workspace_read");
        payload.put("status", "success");
        payload.put("output", Map.of(
                "text", "",
                "display", new ToolDisplay.Read("src/app.ts", "const a = 1;", null)
        ));

        Map<?, ?> wire = wirePayload(ConversationRowKind.TOOL_CALL, payload);

        Map<?, ?> output = (Map<?, ?>) wire.get("output");
        Map<?, ?> display = (Map<?, ?>) output.get("display");
        Assert.assertEquals("read", display.get("kind"));
        Assert.assertEquals("src/app.ts", display.get("path"));
        Assert.assertEquals("const a = 1;", display.get("snippet"));
        Assert.assertFalse(display.containsKey("url"));
    }

    @Test
    public void execCommandDisplayDoesNotLeakEnvelopeOrProducedFiles() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", "call-exec");
        payload.put("toolName", "exec_command");
        payload.put("status", "success");
        payload.put("output", Map.of(
                "text", "",
                "display", new ToolDisplay.ExecCommand(
                        "echo hi",
                        "hi",
                        "sess-1",
                        "exited",
                        0,
                        ".",
                        null,
               null,
                        null
                )
        ));

        Map<?, ?> wire = wirePayload(ConversationRowKind.TOOL_CALL, payload);
        Map<?, ?> display = (Map<?, ?>) ((Map<?, ?>) wire.get("output")).get("display");
        Assert.assertEquals("exec_command", display.get("kind"));
        Assert.assertEquals("echo hi", display.get("command"));
        Assert.assertEquals("hi", display.get("output"));
        Assert.assertEquals("sess-1", display.get("sessionId"));
        Assert.assertEquals(0, display.get("exitCode"));
        Assert.assertFalse(display.containsKey("produced_files"));
        Assert.assertFalse(display.containsKey("url"));
    }

    @Test
    public void mcpDisplayCarriesParametersAndResultOnly() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", "call-mcp");
        payload.put("toolName", "mcp__filesystem__read_file");
        payload.put("status", "success");
        payload.put("output", Map.of(
                "text", "",
                "display", new ToolDisplay.Mcp(
                        "filesystem",
                        "read_file",
                        "读取文件",
                        Map.of("path", "a.ts"),
                        "contents",
                        null,
                        null,
                        null
                )
        ));

        Map<?, ?> wire = wirePayload(ConversationRowKind.TOOL_CALL, payload);
        Map<?, ?> display = (Map<?, ?>) ((Map<?, ?>) wire.get("output")).get("display");
        Assert.assertEquals("mcp", display.get("kind"));
        Assert.assertEquals("filesystem", display.get("serverName"));
        Assert.assertEquals("read_file", display.get("toolName"));
        Assert.assertEquals("读取文件", display.get("description"));
        Assert.assertEquals("contents", display.get("result"));
        Assert.assertEquals(Map.of("path", "a.ts"), display.get("parameters"));
    }

    @Test
    public void artifactPayloadKeepsSourceToolName() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("path", "report.md");
        payload.put("title", "report.md");
        payload.put("toolName", "deep_search");

        Map<?, ?> wire = wirePayload(ConversationRowKind.ARTIFACT, payload);

        Assert.assertEquals("report.md", wire.get("path"));
        Assert.assertEquals("deep_search", wire.get("toolName"));
    }

    @Test
    public void everyKindSerialisesAnObjectPayload() throws Exception {
        Set<String> allowed = Set.of(
                "title", "startedAt", "state", "status", "runOutcome", "runKind",
                "origin", "originMeta", "closed", "conclusionRowId",
                "runIds", "toolCount", "stepCount", "hasTrajectory", "workSegments",
                "endedAt", "activeMs", "durationMs", "text", "attachments", "accepted",
                "phase", "format", "messageType", "stage", "toolCallId", "streamToolKey",
                "toolName", "inputText", "input", "output", "error", "artifacts",
                "childSessionId", "childRequestId", "agentId", "backgroundTaskId",
                "totalTokens", "errorMsg", "agentName", "description", "summary",
                "subAgentPhase", "subAgentElapsedMs", "subAgentLiveText",
                "subAgentProgressLines", "path", "mime", "previewUrl", "downloadUrl",
                "size", "resourceKey", "fileListOnly", "interactionType", "prompt",
                "options", "questionId", "questions", "answers", "controlId", "reason",
                "streamUrl", "sessionId", "approvalId", "planContent", "planFilePath",
                "approved", "feedback", "hitlStatus", "resolved", "steps", "level",
                "message", "code"
        );
        for (ConversationRowKind kind : ConversationRowKind.values()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("unknownLegacyKey", "drop-me");
            Map<?, ?> wire = wirePayload(kind, payload);
            for (Object key : wire.keySet()) {
                Assert.assertTrue("unexpected key for " + kind + ": " + key,
                        allowed.contains(String.valueOf(key)));
            }
        }
    }

    private Map<?, ?> wirePayload(ConversationRowKind kind,
                                  Map<String, Object> payload) throws Exception {
        ConversationRow row = ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId("row-1")
                .entityId("row-1")
                .sessionId("session-1")
                .runId("run-1")
                .turnId("turn-1")
                .kind(kind)
                .status(ConversationRowStatus.RUNNING)
                .orderKey(1L)
                .createdAt("2026-12-11T00:00:00Z")
                .updatedAt("2026-12-11T00:00:00Z")
                .payload(payload)
                .build();
        Map<?, ?> json = mapper.readValue(mapper.writeValueAsString(row), Map.class);
        Assert.assertTrue(json.get("payload") instanceof Map);
        return (Map<?, ?>) json.get("payload");
    }
}
