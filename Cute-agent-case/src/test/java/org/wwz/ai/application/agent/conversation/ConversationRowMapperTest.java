package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.display.ToolDisplay;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;
import org.wwz.ai.domain.agent.runtime.agent.ReactFinalAnswerResolver;
import org.wwz.ai.domain.agent.runtime.stream.ToolResultStreamPayload;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ConversationRowMapperTest {

    @Test
    public void mapsAssistantTextFromDelta() {
        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("llm:42", "ASSISTANT_MESSAGE", "COMPLETED",
                        resultMap("agent_stream", "final answer"), "final answer"))
        );

        Assert.assertEquals(1, rows.size());
        ConversationRow row = rows.get(0);
        Assert.assertEquals(ConversationRowKind.ASSISTANT_TEXT, row.getKind());
        Assert.assertEquals("final answer", row.getPayload().get("text"));
        Assert.assertEquals("turn-1", row.getTurnId());
        Assert.assertEquals("request-1", row.getRunId());
    }

    @Test
    public void runFinalRowDropsLeakedTemplateTags() {
        // 旧账本的 final_summary_text 可能带 Hy 模板闭合标记；行映射是展示前
        // 最后一道入口，必须清洗，否则结论区的 $$$ 文件卡整段解析失败。
        DialogueRunView run = run(ExecutionLedgerConstants.STATUS_SUCCESS,
                "报告已完成。\n$$$\nresearch/a.md</arg_value:6124c78e></tool_call:6124c78e>",
                "request-1");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run,
                List.of(item("run:request-1:final", "ASSISTANT_MESSAGE", "COMPLETED",
                        new LinkedHashMap<>(), null))
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals(
                "报告已完成。\n$$$\nresearch/a.md",
                rows.get(0).getPayload().get("text")
        );
    }

    @Test
    public void terminalRunForcesLeftoverRunningRowToTerminal() {
        Map<String, Object> task = resultMap("tool_result", "boom");
        task.put("toolName", "Bash");
        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_FAILED),
                List.of(item("tool:call-1", "TOOL_CALL", "RUNNING",
                        task, null))
        );

        Assert.assertEquals(ConversationRowStatus.FAILED, rows.get(0).getStatus());
    }

    @Test
    public void rowTimestampUsesSameZoneAsTurnHeader() {
        DialogueRunView run = run(ExecutionLedgerConstants.STATUS_SUCCESS);

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run,
                List.of(item("llm:42", "ASSISTANT_MESSAGE", "COMPLETED",
                        resultMap("agent_stream", "final answer"), "final answer"))
        ).get(0);

        String expected = run.getFinishedAt()
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toString();
        Assert.assertEquals(expected, row.getCreatedAt());
    }

    @Test
    public void liveToolResultObjectStillCarriesToolIdentity() {
        ToolResultStreamPayload payload = ToolResultStreamPayload.builder()
                .toolName("WebSearch")
                .toolCallId("call-live")
                .toolParam(Map.of("query", "腾讯混元"))
                .toolResult("{\"ok\":true}")
                .build();
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("messageType", "tool_result");
        eventData.put("toolResult", payload);
        Map<String, Object> itemPayload = new LinkedHashMap<>();
        itemPayload.put("eventData", eventData);
        TimelineItemView item = TimelineItemView.builder()
                .itemId("tool:call-live")
                .kind("TOOL_CALL")
                .status("COMPLETED")
                .orderKey(1L)
                .payload(itemPayload)
                .build();

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1", run(ExecutionLedgerConstants.STATUS_SUCCESS), List.of(item)).get(0);

        Assert.assertEquals("WebSearch", row.getPayload().get("toolName"));
        Assert.assertEquals("call-live", row.getPayload().get("toolCallId"));
        Assert.assertEquals(Map.of("query", "腾讯混元"), row.getPayload().get("input"));
        Assert.assertEquals("", outputText(row));
    }

    @Test
    public void toolRowWithoutNameIsNotRenderedAsToolShell() {
        Map<String, Object> task = resultMap("tool_result", "ok");
        task.put("toolCallId", "call-unknown");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-unknown", "TOOL_CALL", "COMPLETED", task, null))
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void subagentRowCarriesStructuredIdentity() {
        Map<String, Object> payload = resultMap("subagent_start", null);
        payload.put("childSessionId", "sub_child");
        payload.put("childRequestId", "sub:req");
        payload.put("subAgentDescription", "扫描项目结构");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item("subagent:sub_child", "SUBAGENT", "RUNNING", payload, null))
        );

        ConversationRow row = rows.get(0);
        Assert.assertEquals(ConversationRowKind.SUBAGENT, row.getKind());
        Assert.assertEquals("sub_child", row.getPayload().get("childSessionId"));
        Assert.assertEquals("sub:req", row.getPayload().get("childRequestId"));
        Assert.assertEquals("扫描项目结构", row.getPayload().get("description"));
    }

    @Test
    public void backgroundAsyncAckReplaysAsRunningSubagentCard() {
        Map<String, Object> toolResult = new LinkedHashMap<>();
        toolResult.put("toolName", "Agent");
        toolResult.put("toolParam", Map.of(
                "description", "后台扫描",
                "prompt", "scan ui",
                "subagent_type", "general-purpose",
                "run_in_background", true));
        toolResult.put("toolResult",
                "{\"status\":\"async_launched\",\"isAsync\":true,\"agentId\":\"agent-bg\","
                        + "\"backgroundTaskId\":\"agent-bg\",\"childSessionId\":\"sub_agent-bg\"}");
        toolResult.put("childSessionId", "sub_agent-bg");
        toolResult.put("childRequestId", "sub:agent-bg");
        toolResult.put("subAgentType", "general-purpose");
        toolResult.put("subAgentDescription", "后台扫描");

        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("messageType", "tool_result");
        eventData.put("status", "success");
        eventData.put("isFinal", true);
        eventData.put("toolCallId", "call-bg");
        eventData.put("toolName", "Agent");
        eventData.put("childSessionId", "sub_agent-bg");
        eventData.put("toolResult", toolResult);

        TimelineItemView item = item("tool:call-bg", "TOOL_CALL", "COMPLETED",
                eventData, null);
        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item)).get(0);

        Assert.assertEquals(ConversationRowKind.SUBAGENT, row.getKind());
        Assert.assertEquals("async_launched ACK 不是子 Agent 终态",
                ConversationRowStatus.RUNNING, row.getStatus());
        Assert.assertEquals("async_launched", row.getPayload().get("subAgentPhase"));
        Assert.assertEquals("agent-bg", row.getPayload().get("agentId"));
        Assert.assertEquals("agent-bg", row.getPayload().get("backgroundTaskId"));
        Assert.assertFalse(row.getPayload().containsKey("outputFile"));
    }

    @Test
    public void subagentProgressIsNotRenderedAsRow() {
        Map<String, Object> payload = resultMap("subagent_progress", null);
        payload.put("kind", "heartbeat");
        payload.put("phase", "working");
        payload.put("agentId", "agent-1");
        payload.put("description", "正在扫描项目");
        payload.put("status", "running");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item("subagent:subagent_progress", "SUBAGENT", "RUNNING", payload, null))
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void subagentRowWithoutDispatchIdentityIsNotRendered() {
        Map<String, Object> payload = resultMap("subagent_start", null);
        payload.put("subAgentType", "Explore");
        payload.put("description", "没有子会话身份的损坏行");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item("subagent:broken", "SUBAGENT", "RUNNING", payload, null))
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void transportNoiseIsNotRenderedAsRows() {
        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(
                        item("item:heartbeat", "SYSTEM_NOTICE", "RUNNING",
                                resultMap("heartbeat", null), null),
                        item("item:follow", "SYSTEM_NOTICE", "RUNNING",
                                resultMap("follow_idle", null), null)
                )
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void readsTopLevelToolResultEnvelope() {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("toolName", "workspace_write");
        envelope.put("toolParam", Map.of("path", "notes/a.md"));
        envelope.put("toolResult", "written");
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("messageType", "tool_result");
        eventData.put("toolResult", envelope);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        TimelineItemView item = TimelineItemView.builder()
                .itemId("tool:call-9")
                .kind("TOOL_CALL")
                .status("COMPLETED")
                .orderKey(1L)
                .payload(payload)
                .build();

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1", run(ExecutionLedgerConstants.STATUS_SUCCESS), List.of(item)).get(0);

        Assert.assertEquals("workspace_write", row.getPayload().get("toolName"));
        Assert.assertEquals("written", outputText(row));
        Assert.assertEquals(Map.of("path", "notes/a.md"), row.getPayload().get("input"));
        Assert.assertNull(row.getPayload().get("resultMap"));
    }

    @Test
    public void deepSearchRowCarriesCardTypeAndStagePayload() {
        Map<String, Object> stage = resultMap("search", null);
        stage.put("toolName", "deep_search");
        stage.put("toolCallId", "call-ds");
        stage.put("searchResult", Map.of("query", List.of("新能源汽车")));

        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("messageType", "deep_search");
        eventData.put("toolName", "deep_search");
        eventData.put("toolCallId", "call-ds");
        eventData.put("stage", stage);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        TimelineItemView item = TimelineItemView.builder()
                .itemId("tool:call-ds")
                .kind("TOOL_CALL")
                .status("COMPLETED")
                .orderKey(1L)
                .payload(payload)
                .build();

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1", run(ExecutionLedgerConstants.STATUS_SUCCESS), List.of(item)).get(0);

        Assert.assertEquals(ConversationRowKind.TOOL_CALL, row.getKind());
        Assert.assertEquals("deep_search", displayKind(row));
        Assert.assertNull(row.getPayload().get("resultMap"));
    }

    @Test
    public void sessionTasksNoticeCarriesTodoSnapshot() {
        Map<String, Object> snapshot = resultMap("session_tasks", null);
        snapshot.put("total", 1);
        snapshot.put("completed", 1);
        snapshot.put("inProgress", 0);
        snapshot.put("tasks", List.of(Map.of(
                "id", "task-1",
                "subject", "写报告",
                "status", "completed"
        )));

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("item:todo-1", "SYSTEM_NOTICE", "COMPLETED", snapshot, null))
        ).get(0);

        Assert.assertEquals(ConversationRowKind.SYSTEM_NOTICE, row.getKind());
        Assert.assertEquals("session_tasks", row.getPayload().get("messageType"));
        @SuppressWarnings("unchecked")
        Map<String, Object> inner = (Map<String, Object>) row.getPayload().get("stage");
        Assert.assertEquals(List.of(Map.of(
                "id", "task-1",
                "subject", "写报告",
                "status", "completed"
        )), inner.get("tasks"));
        Assert.assertNull(row.getPayload().get("resultMap"));
    }

    @Test
    public void dispatchToolRowBecomesSubagentRowWhenIdentityPresent() {
        Map<String, Object> task = resultMap("tool_result", null);
        task.put("toolName", "Agent");
        task.put("toolCallId", "call-7");
        task.put("childSessionId", "sub_child");
        task.put("childRequestId", "sub:req");
        task.put("subAgentDescription", "扫描项目结构");

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-7", "TOOL_CALL", "COMPLETED", task, null))
        ).get(0);

        Assert.assertEquals(ConversationRowKind.SUBAGENT, row.getKind());
        Assert.assertEquals("sub_child", row.getPayload().get("childSessionId"));
        Assert.assertEquals("sub:req", row.getPayload().get("childRequestId"));
        Assert.assertEquals("扫描项目结构", row.getPayload().get("description"));
    }

    @Test
    public void subagentRowUsesItsOwnToolCallIdNotParentDispatchId() {
        Map<String, Object> task = resultMap("tool_result", null);
        task.put("toolName", "Agent");
        task.put("toolCallId", "call-child");
        task.put("parentToolUseId", "call-parent");
        task.put("childSessionId", "sub_grandchild");
        task.put("childRequestId", "sub:grandchild:req");
        task.put("subAgentDescription", "派发孙 Agent");

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-child", "TOOL_CALL", "COMPLETED", task, null))
        ).get(0);

        Assert.assertEquals(ConversationRowKind.SUBAGENT, row.getKind());
        Assert.assertEquals("call-child", row.getPayload().get("toolCallId"));
        Assert.assertEquals("sub_grandchild", row.getPayload().get("childSessionId"));
    }

    @Test
    public void toolRowWithoutChildIdentityStaysToolCall() {
        Map<String, Object> task = resultMap("tool_result", null);
        task.put("toolName", "workspace_read");

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-8", "TOOL_CALL", "COMPLETED", task, null))
        ).get(0);

        Assert.assertEquals(ConversationRowKind.TOOL_CALL, row.getKind());
    }

    @Test
    public void agentListQueryRendersListToolCard() {
        Map<String, Object> task = resultMap("tool_result", null);
        task.put("toolName", "AgentList");
        task.put("toolCallId", "call-agent-list");
        task.put("toolParam", Map.of());
        task.put("toolResult",
                "{\"tool\":\"AgentList\",\"ok\":true,\"callerAgentId\":\"agent-main\","
                        + "\"count\":0,\"truncated\":false,\"agents\":[],"
                        + "\"message\":\"只列出当前 Agent 直接派发的子 Agent；唤醒用 SendMessage，停止用 TaskStop。\"}");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-agent-list", "TOOL_CALL", "COMPLETED", task, null))
        );

        Assert.assertEquals(1, rows.size());
        ConversationRow row = rows.get(0);
        Assert.assertEquals(ConversationRowKind.TOOL_CALL, row.getKind());
        // agent_list 已有专属 list 展示卡（ToolDisplayProjector.AGENT_LIST_TOOLS），
        // 不再是通用 text 卡；旧名 AgentList 经别名归一后同样命中。
        Assert.assertEquals("list", displayKind(row));
        Assert.assertNull(row.getPayload().get("childSessionId"));
    }

    @Test
    public void sendMessageProjectsMessageCardForQueuedAndResumed() {
        Map<String, Object> queued = resultMap("tool_result", null);
        queued.put("toolName", "SendMessage");
        queued.put("toolCallId", "call-sm-queued");
        queued.put("toolParam", Map.of("to", "agent-1", "summary", "指导", "message", "继续"));
        queued.put("toolResult",
                "{\"status\":\"success\",\"messageId\":\"m-1\",\"agentId\":\"agent-1\","
                        + "\"delivery\":\"queued\",\"message\":\"Message queued\"}");

        Map<String, Object> resumed = resultMap("tool_result", null);
        resumed.put("toolName", "SendMessage");
        resumed.put("toolCallId", "call-sm-resumed");
        resumed.put("toolParam", Map.of("to", "agent-1", "summary", "续跑", "message", "继续"));
        resumed.put("toolResult",
                "{\"status\":\"success\",\"messageId\":\"m-2\",\"agentId\":\"agent-1\","
                        + "\"delivery\":\"resumed_background\",\"message\":\"resumed\","
                        + "\"taskId\":\"agent-1\"}");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(
                        item("tool:call-sm-queued", "TOOL_CALL", "COMPLETED", queued, null),
                        item("tool:call-sm-resumed", "TOOL_CALL", "COMPLETED", resumed, null)
                )
        );

        Assert.assertEquals("message", displayKind(rows.get(0)));
        Assert.assertEquals("message", displayKind(rows.get(1)));
        ToolDisplay.Message queuedDisplay = (ToolDisplay.Message) display(rows.get(0));
        ToolDisplay.Message resumedDisplay = (ToolDisplay.Message) display(rows.get(1));
        Assert.assertEquals("queued", queuedDisplay.status());
        Assert.assertEquals("resumed_background", resumedDisplay.status());
        Assert.assertEquals("agent-1", resumedDisplay.to());
    }

    @Test
    public void hitlRowCarriesSelfContainedPlanApprovalPayload() {
        Map<String, Object> task = resultMap("plan_approval", null);
        task.put("approvalId", "pa-1");
        task.put("toolCallId", "call-plan-1");
        task.put("planContent", "## Plan");
        task.put("editedPlanContent", "## Plan edited");
        task.put("planFilePath", "/tmp/plan.md");
        task.put("status", "pending");

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_WAITING_INPUT),
                List.of(item("hitl:call-plan", "HITL", "WAITING_INPUT", task, null))
        ).get(0);

        Assert.assertEquals(ConversationRowKind.HITL, row.getKind());
        Assert.assertEquals("plan_approval", row.getPayload().get("interactionType"));
        Assert.assertEquals("pa-1", row.getPayload().get("approvalId"));
        Assert.assertEquals("call-plan-1", row.getPayload().get("toolCallId"));
        Assert.assertEquals("## Plan", row.getPayload().get("planContent"));
        Assert.assertEquals("## Plan edited", row.getPayload().get("editedPlanContent"));
        Assert.assertEquals("/tmp/plan.md", row.getPayload().get("planFilePath"));
        Assert.assertEquals("pending", row.getPayload().get("hitlStatus"));
        Assert.assertEquals(false, row.getPayload().get("resolved"));
    }

    @Test
    public void hitlRowCarriesAskAndDesktopPayload() {
        Map<String, Object> ask = resultMap("ask_user_question", null);
        ask.put("questionId", "q-1");
        ask.put("questions", List.of(Map.of("question", "要继续吗？")));
        ask.put("status", "answered");

        Map<String, Object> desktop = resultMap("desktop_control", null);
        desktop.put("controlId", "ctrl-1");
        desktop.put("reason", "需要人工接管");
        desktop.put("streamUrl", "http://localhost/stream");
        desktop.put("sessionId", "session-1");
        desktop.put("status", "pending");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_WAITING_INPUT),
                List.of(
                        item("hitl:call-ask", "HITL", "COMPLETED", ask, null),
                        item("hitl:call-desktop", "HITL", "WAITING_INPUT", desktop, null)
                )
        );

        ConversationRow askRow = rows.get(0);
        Assert.assertEquals("q-1", askRow.getPayload().get("questionId"));
        Assert.assertEquals("answered", askRow.getPayload().get("hitlStatus"));
        Assert.assertEquals(true, askRow.getPayload().get("resolved"));

        ConversationRow desktopRow = rows.get(1);
        Assert.assertEquals("ctrl-1", desktopRow.getPayload().get("controlId"));
        Assert.assertEquals("需要人工接管", desktopRow.getPayload().get("reason"));
        Assert.assertEquals("http://localhost/stream", desktopRow.getPayload().get("streamUrl"));
        Assert.assertEquals("session-1", desktopRow.getPayload().get("sessionId"));
        Assert.assertEquals(false, desktopRow.getPayload().get("resolved"));
    }

    @Test
    public void toolRowReadsIdentityAndPayloadThroughNestedToolResultEnvelope() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("toolName", "WebSearch");
        view.put("toolCallId", "call-9");
        view.put("toolParam", Map.of("query", "腾讯混元"));
        view.put("toolResult", "{\"ok\":true}");
        Map<String, Object> envelope = resultMap("tool_result", null);
        envelope.put("toolResult", view);

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-9", "TOOL_CALL", "COMPLETED", envelope, null))
        );

        Assert.assertEquals(1, rows.size());
        ConversationRow row = rows.get(0);
        Assert.assertEquals("WebSearch", row.getPayload().get("toolName"));
        Assert.assertEquals("call-9", row.getPayload().get("toolCallId"));
        Assert.assertEquals(Map.of("query", "腾讯混元"), row.getPayload().get("input"));
        Assert.assertEquals("", outputText(row));
    }

    @Test
    public void streamingArgumentPreviewDoesNotBecomeAToolRow() {
        Map<String, Object> delta = resultMap("tool_call_delta", null);
        delta.put("toolName", "WebSearch");
        delta.put("argumentsRaw", "{\"query\":\"腾讯");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item("item:stream:1", "TOOL_CALL", "RUNNING", delta, null))
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void streamingArgumentCountsAndTruncationReachRowPayload() {
        Map<String, Object> delta = resultMap("tool_call_delta", null);
        delta.put("toolName", "workspace_write");
        delta.put("toolCallId", "call-big");
        delta.put("streamToolKey", "stream:call-big");
        delta.put("argumentsRaw", "{\"file_path\":\"big.ts\",\"content\":\"same line\\n...[truncated]same line\\n");
        delta.put("argsStreaming", true);
        delta.put("truncated", true);
        delta.put("argumentsLength", 24038);
        delta.put("argumentsBodyLength", 20000);
        delta.put("argumentsLineCount", 2000);

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item("tool:call-big", "TOOL_CALL", "RUNNING", delta, null))
        ).get(0);

        Assert.assertEquals("inputStreaming", row.getPayload().get("status"));
        Assert.assertEquals(Boolean.TRUE, row.getPayload().get("inputTruncated"));
        Assert.assertEquals(24038, row.getPayload().get("inputLength"));
        Assert.assertEquals(20000, row.getPayload().get("inputBodyLength"));
        Assert.assertEquals(2000, row.getPayload().get("inputLineCount"));
    }

    @Test
    public void outputTruncationDoesNotBecomeInputTruncation() {
        Map<String, Object> result = resultMap("tool_result", null);
        result.put("toolName", "workspace_read");
        result.put("toolCallId", "call-read");
        result.put("truncated", true);

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-read", "TOOL_CALL", "COMPLETED", result, null))
        ).get(0);

        Assert.assertFalse(row.getPayload().containsKey("inputTruncated"));
        Assert.assertFalse(row.getPayload().containsKey("inputLength"));
    }

    @Test
    public void runningDeepSearchToolRowCarriesExtendStage() {
        Map<String, Object> task = resultMap("tool_call", null);
        task.put("toolName", "deep_search");
        task.put("toolCallId", "call-ds");
        task.put("toolParam", Map.of("query", "React 19 的主要新特性"));

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item("tool:call-ds", "TOOL_CALL", "RUNNING", task, null))
        ).get(0);

        Assert.assertEquals("deep_search", displayKind(row));
    }

    @Test
    public void completedDeepSearchToolRowCarriesReportStage() {
        Map<String, Object> task = resultMap("tool_result", "报告正文");
        task.put("toolName", "deep_search");
        task.put("toolCallId", "call-ds");
        task.put("toolParam", Map.of("query", "React 19 的主要新特性"));

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-ds", "TOOL_CALL", "COMPLETED", task, null))
        ).get(0);

        Assert.assertEquals("deep_search", displayKind(row));
    }

    @Test
    public void fileListOnlyArtifactRowIsNotRenderedInTimeline() {
        Map<String, Object> file = resultMap("file", null);
        file.put("fileListOnly", true);
        file.put("fileName", "素材收集.md");
        file.put("relativePath", "docs/素材收集.md");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("artifact:1", "ARTIFACT", "COMPLETED", file, null))
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void browserFileEventWithoutFileListOnlyIsNotRenderedInTimeline() {
        Map<String, Object> file = resultMap("file", null);
        file.put("toolName", "code_mode.browser");
        file.put("fileName", "hw8-detail.png");
        file.put("relativePath", "hw8-detail.png");
        file.put("fileInfo", List.of(Map.of(
                "fileName", "hw8-detail.png",
                "relativePath", "hw8-detail.png",
                "domainUrl", "https://files.example.com/hw8-detail.png",
                "ossUrl", "https://oss.example.com/hw8-detail.png",
                "fileSize", 43305
        )));

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("artifact:browser-shot", "ARTIFACT", "COMPLETED", file, null))
        );

        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void imageGenerationFileEventIsNotRenderedAsLiveArtifactRow() {
        Map<String, Object> file = resultMap("file", null);
        file.put("toolName", "image_generation_tool");
        file.put("toolCallId", "call-image");
        file.put("fileName", "cat_test.png");
        file.put("relativePath", "tooltest/cat_test.png");
        file.put("fileInfo", List.of(Map.of(
                "fileName", "cat_test.png",
                "relativePath", "tooltest/cat_test.png",
                "domainUrl", "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
                "fileSize", 1828321
        )));

        TimelineItemView item = TimelineItemView.builder()
                .itemId("artifact:live-image")
                .kind("ARTIFACT")
                .status("COMPLETED")
                .orderKey(2L)
                .payload(Map.of("eventData", file))
                .build();

        ConversationRow row = ConversationRowMapper.mapItem(
                "turn-1",
                "request-1",
                "session-1",
                ConversationRowStatus.COMPLETED,
                1L,
                "2026-12-20T10:00:00Z",
                item
        );

        Assert.assertNull(row);
    }

    @Test
    public void imageGenerationDirectoryArtifactIsNotRenderedInTimeline() {
        Map<String, Object> tool = resultMap("tool_result", null);
        tool.put("toolName", "image_generation_tool");
        tool.put("toolCallId", "call-image");
        tool.put("toolResult",
                "{\"tool\":\"image_generation\",\"ok\":true,\"summary\":\"图片生成完成\"}");

        Map<String, Object> artifact = resultMap("file", null);
        artifact.put("fileName", "cat_test.png");
        artifact.put("relativePath", "tooltest/cat_test.png");
        TimelineItemView artifactItem = TimelineItemView.builder()
                .itemId("artifact:6143")
                .parentItemId("tool:call-image")
                .kind("ARTIFACT")
                .status("COMPLETED")
                .phase("INTERMEDIATE")
                .orderKey(2L)
                .payload(Map.of("eventData", Map.of("resultMap", artifact)))
                .build();

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(
                        item("tool:call-image", "TOOL_CALL", "COMPLETED", tool, null),
                        artifactItem
                )
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals(ConversationRowKind.TOOL_CALL, rows.get(0).getKind());
    }

    @Test
    public void imageGenerationReplayToolResultCarriesArtifactRefsToArtifactsDisplay() {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("messageType", "tool_result");
        tool.put("toolName", "image_generation_tool");
        tool.put("toolCallId", "call-image");
        Map<String, Object> toolResult = new LinkedHashMap<>();
        toolResult.put("toolName", "image_generation_tool");
        toolResult.put("toolParam", Map.of("prompt", "cat"));
        toolResult.put("toolResult", "图片生成完成，共生成 1 个图片文件：cat_test.png");
        tool.put("toolResult", toolResult);
        tool.put("artifactRefs", List.of(Map.of(
                "fileName", "cat_test.png",
                "relativePath", "tooltest/cat_test.png",
                "previewUrl", "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
                "downloadUrl", "http://127.0.0.1:1601/v1/file_tool/download/session/cat_test.png"
        )));

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("tool:call-image", "TOOL_CALL", "COMPLETED", tool, null))
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("artifacts", displayKind(rows.get(0)));
        ToolDisplay.Artifacts display = (ToolDisplay.Artifacts) display(rows.get(0));
        Assert.assertEquals(1, display.files().size());
        Assert.assertEquals("cat_test.png", display.files().get(0).name());
        Assert.assertEquals(
                "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
                display.files().get(0).url());
    }

    @Test
    public void documentArtifactRowCarriesFileInfoPreviewUrls() {
        Map<String, Object> file = resultMap("file", null);
        file.put("toolName", "document_generate");
        file.put("fileName", "报告.pdf");
        file.put("relativePath", "reports/报告.pdf");
        file.put("fileInfo", List.of(Map.of(
                "fileName", "报告.pdf",
                "relativePath", "reports/报告.pdf",
                "domainUrl", "https://files.example.com/reports/report.pdf",
                "ossUrl", "https://oss.example.com/reports/report.pdf",
                "fileSize", 2048
        )));

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("artifact:doc-1", "ARTIFACT", "COMPLETED", file, null))
        );

        Assert.assertEquals(1, rows.size());
        ConversationRow row = rows.get(0);
        Assert.assertEquals(ConversationRowKind.ARTIFACT, row.getKind());
        Assert.assertEquals("reports/报告.pdf", row.getPayload().get("path"));
        Assert.assertEquals("报告.pdf", row.getPayload().get("title"));
        Assert.assertEquals("https://files.example.com/reports/report.pdf",
                row.getPayload().get("previewUrl"));
        Assert.assertEquals("https://oss.example.com/reports/report.pdf",
                row.getPayload().get("downloadUrl"));
        Assert.assertEquals(2048, row.getPayload().get("size"));
    }

    @Test
    public void directoryArtifactUnderWorkspaceWriteIsNotRenderedInTimeline() {
        Map<String, Object> write = resultMap("tool_result", null);
        write.put("toolName", "workspace_write");
        write.put("toolCallId", "call-write");

        Map<String, Object> artifact = resultMap("file", null);
        artifact.put("fileName", "素材收集.md");
        artifact.put("relativePath", "docs/素材收集.md");
        TimelineItemView artifactItem = TimelineItemView.builder()
                .itemId("artifact:5640")
                .parentItemId("tool:call-write")
                .kind("ARTIFACT")
                .status("COMPLETED")
                .phase("INTERMEDIATE")
                .orderKey(2L)
                .payload(Map.of("eventData", Map.of("resultMap", artifact)))
                .build();

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(
                        item("tool:call-write", "TOOL_CALL", "COMPLETED", write, null),
                        artifactItem
                )
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals(ConversationRowKind.TOOL_CALL, rows.get(0).getKind());
    }

    @Test
    public void directoryArtifactUnderRunSqlIsNotRenderedInTimeline() {
        Map<String, Object> write = resultMap("tool_result", null);
        write.put("toolName", "run_sql");
        write.put("toolCallId", "call-sql");

        Map<String, Object> artifact = resultMap("file", null);
        artifact.put("fileName", "test_category_sales.csv");
        artifact.put("relativePath", "data/test_category_sales.csv");
        TimelineItemView artifactItem = TimelineItemView.builder()
                .itemId("artifact:5641")
                .parentItemId("tool:call-sql")
                .kind("ARTIFACT")
                .status("COMPLETED")
                .phase("INTERMEDIATE")
                .orderKey(2L)
                .payload(Map.of("eventData", Map.of("resultMap", artifact)))
                .build();

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(
                        item("tool:call-sql", "TOOL_CALL", "COMPLETED", write, null),
                        artifactItem
                )
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals(ConversationRowKind.TOOL_CALL, rows.get(0).getKind());
    }

    /**
     * 防复发锁：产物是否成卡由“同轮是否存在父工具卡”决定，与工具名无关。
     * 以后新增工具不需要再维护名单。
     */
    @Test
    public void artifactUnderAnyToolCallIsDroppedWithoutToolNameAllowlist() {
        for (String toolName : List.of(
                "deep_search",
                "image_ocr",
                "multimodalagent_tool",
                "code_execution",
                "brand_new_tool_2027")) {
            String toolCallId = "call-" + toolName;
            Map<String, Object> tool = resultMap("tool_result", null);
            tool.put("toolName", toolName);
            tool.put("toolCallId", toolCallId);

            Map<String, Object> artifact = resultMap("file", null);
            artifact.put("fileName", "output.txt");
            artifact.put("relativePath", "out/output.txt");
            TimelineItemView artifactItem = TimelineItemView.builder()
                    .itemId("artifact:" + toolName)
                    .parentItemId("tool:" + toolCallId)
                    .kind("ARTIFACT")
                    .status("COMPLETED")
                    .phase("INTERMEDIATE")
                    .orderKey(2L)
                    .payload(Map.of("eventData", Map.of("resultMap", artifact)))
                    .build();

            List<ConversationRow> rows = ConversationRowMapper.mapRun(
                    "turn-1",
                    run(ExecutionLedgerConstants.STATUS_SUCCESS),
                    List.of(
                            item("tool:" + toolCallId, "TOOL_CALL", "COMPLETED", tool, null),
                            artifactItem
                    )
            );

            Assert.assertEquals(toolName + " 的产物不应单独成卡", 1, rows.size());
            Assert.assertEquals(ConversationRowKind.TOOL_CALL, rows.get(0).getKind());
        }
    }

    @Test
    public void artifactPayloadToolCallIdIsAlsoTreatedAsIndexOnly() {
        Map<String, Object> tool = resultMap("tool_result", null);
        tool.put("toolName", "image_ocr");
        tool.put("toolCallId", "call-ocr");

        Map<String, Object> artifact = resultMap("file", null);
        artifact.put("toolCallId", "call-ocr");
        artifact.put("fileName", "ocr.txt");
        artifact.put("relativePath", "out/ocr.txt");

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(
                        item("tool:call-ocr", "TOOL_CALL", "COMPLETED", tool, null),
                        item("artifact:ocr", "ARTIFACT", "COMPLETED", artifact, null)
                )
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals(ConversationRowKind.TOOL_CALL, rows.get(0).getKind());
    }

    @Test
    public void standaloneArtifactWithoutParentToolCallStillRenders() {
        Map<String, Object> artifact = resultMap("file", null);
        artifact.put("fileName", "用户上传.csv");
        artifact.put("relativePath", "uploads/用户上传.csv");
        artifact.put("fileInfo", List.of(Map.of(
                "fileName", "用户上传.csv",
                "relativePath", "uploads/用户上传.csv",
                "domainUrl", "https://files.example.com/uploads/用户上传.csv"
        )));

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("artifact:upload", "ARTIFACT", "COMPLETED", artifact, null))
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals(ConversationRowKind.ARTIFACT, rows.get(0).getKind());
    }

    @Test
    public void hitlPayloadReadsThroughLiveProjectorNesting() {
        Map<String, Object> cardPayload = new LinkedHashMap<>();
        cardPayload.put("messageType", "ask_user_question");
        cardPayload.put("questionId", "uq_live");
        cardPayload.put("questions", List.of(Map.of("question", "要继续吗？")));
        cardPayload.put("status", "pending");

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_WAITING_INPUT),
                List.of(item("hitl:uq_live", "HITL", "WAITING_INPUT", cardPayload, null))
        ).get(0);

        Assert.assertEquals("ask_user_question", row.getPayload().get("interactionType"));
        Assert.assertEquals("uq_live", row.getPayload().get("questionId"));
        Assert.assertTrue(row.getPayload().get("questions") instanceof List);
        Assert.assertEquals("pending", row.getPayload().get("hitlStatus"));
    }

    @Test
    public void unknownDirectoryItemDoesNotKillOtherRows() {
        TimelineItemView directoryOnly = TimelineItemView.builder()
                .itemId("artifact:1")
                .kind("ARTIFACT")
                .status("COMPLETED")
                .phase("INTERMEDIATE")
                .orderKey(1L)
                .payload(Map.of("artifactId", 1L, "toolInvocationId", 2L))
                .build();

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(
                        directoryOnly,
                        item("llm:42", "ASSISTANT_MESSAGE", "COMPLETED",
                                resultMap("agent_stream", "还能正常显示"), null)
                )
        );

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("还能正常显示", rows.get(0).getPayload().get("text"));
    }

    @Test
    public void runFinalDirectoryRowFallsBackToRunSummary() {
        TimelineItemView finalDirectory = TimelineItemView.builder()
                .itemId("run:request-1:final")
                .kind("ASSISTANT_MESSAGE")
                .status("CANCELLED")
                .phase("FINAL")
                .orderKey(9L)
                .payload(Map.of("artifactId", 1L, "toolInvocationId", 2L))
                .build();

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_STOPPED, "最终答复"),
                List.of(finalDirectory)
        );

        Assert.assertEquals(1, rows.size());
        ConversationRow row = rows.get(0);
        Assert.assertEquals(ConversationRowKind.ASSISTANT_TEXT, row.getKind());
        Assert.assertEquals("final", row.getPayload().get("phase"));
        Assert.assertEquals("最终答复", row.getPayload().get("text"));
    }

    @Test
    public void stoppedRunFinalDirectoryRowUsesCanonicalSummaryWhenLedgerSummaryBlank() {
        TimelineItemView finalDirectory = TimelineItemView.builder()
                .itemId("run:request-1:final")
                .kind("ASSISTANT_MESSAGE")
                .status("CANCELLED")
                .phase("FINAL")
                .orderKey(9L)
                .payload(Map.of("artifactId", 1L, "toolInvocationId", 2L))
                .build();

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_STOPPED),
                List.of(finalDirectory)
        ).get(0);

        Assert.assertEquals(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY,
                row.getPayload().get("text"));
    }

    @Test
    public void stoppedRunReplacesMissingAnswerSummaryWithCanonicalStopText() {
        TimelineItemView finalDirectory = TimelineItemView.builder()
                .itemId("run:request-1:final")
                .kind("ASSISTANT_MESSAGE")
                .status("CANCELLED")
                .phase("FINAL")
                .orderKey(9L)
                .payload(Map.of("artifactId", 1L, "toolInvocationId", 2L))
                .build();

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_STOPPED,
                        ReactFinalAnswerResolver.MISSING_USER_FACING_ANSWER),
                List.of(finalDirectory)
        ).get(0);

        Assert.assertEquals(ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY,
                row.getPayload().get("text"));
    }

    @Test
    public void flatRealtimeEnvelopeRendersRunningToolWithStreamingArguments() {
        Map<String, Object> stage = new LinkedHashMap<>();
        stage.put("messageType", "tool_call_delta");
        stage.put("streamToolKey", "stream:abc");
        stage.put("toolName", "Bash");
        stage.put("argumentsRaw", "{\"command\":\"ls");
        stage.put("argsStreaming", true);

        Map<String, Object> eventData = new LinkedHashMap<>(stage);
        eventData.put("agentType", "main");

        TimelineItemView item = TimelineItemView.builder()
                .itemId("tool:stream:abc")
                .kind("TOOL_CALL")
                .status("RUNNING")
                .orderKey(1L)
                .payload(Map.of("eventData", eventData))
                .build();

        List<ConversationRow> rows = ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_RUNNING),
                List.of(item)
        );

        Assert.assertEquals(1, rows.size());
        ConversationRow row = rows.get(0);
        Assert.assertEquals(ConversationRowKind.TOOL_CALL, row.getKind());
        Assert.assertEquals("Bash", row.getPayload().get("toolName"));
        Assert.assertEquals("stream:abc", row.getPayload().get("streamToolKey"));
        Assert.assertEquals("{\"command\":\"ls", row.getPayload().get("inputText"));
        Assert.assertEquals("inputStreaming", row.getPayload().get("status"));
    }

    @Test
    public void demotesEarlierRunFinalWhenTurnContinues() {
        List<ConversationRow> rows = new java.util.ArrayList<>();
        rows.addAll(ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS, "第一段结论", "request-1"),
                List.of(item("run:request-1:final", "ASSISTANT_MESSAGE", "COMPLETED",
                        resultMap("result", "第一段结论"), "第一段结论"))
        ));
        rows.addAll(ConversationRowMapper.mapRun(
                "turn-1",
                run(ExecutionLedgerConstants.STATUS_SUCCESS, "第二段结论", "request-2"),
                List.of(item("run:request-2:final", "ASSISTANT_MESSAGE", "COMPLETED",
                        resultMap("result", "第二段结论"), "第二段结论"))
        ));

        String conclusionRowId = ConversationRowMapper.resolveTurnConclusionRowId(
                rows, "request-2");
        int demoted = ConversationRowMapper.demoteNonConclusionFinals(
                rows, conclusionRowId);

        Assert.assertEquals("run:request-2:final", conclusionRowId);
        Assert.assertEquals(1, demoted);
        Assert.assertEquals("intermediate", rows.get(0).getPayload().get("phase"));
        Assert.assertEquals("final", rows.get(1).getPayload().get("phase"));
    }

    @Test
    public void planRowKeepsStagesAndStepStatus() {
        Map<String, Object> task = resultMap("plan", null);
        task.put("title", "执行计划");
        task.put("stages", List.of("调研", "实现", "验证"));
        task.put("steps", List.of("看代码", "改投影", "跑测试"));
        task.put("stepStatus", List.of("completed", "in_progress", "not_started"));

        ConversationRow row = ConversationRowMapper.mapRun(
                "turn-1", run(ExecutionLedgerConstants.STATUS_SUCCESS),
                List.of(item("plan:1", "PLAN", "RUNNING", task, null))).get(0);

        Assert.assertEquals(List.of("调研", "实现", "验证"),
                row.getPayload().get("stages"));
        Assert.assertEquals(List.of("completed", "in_progress", "not_started"),
                row.getPayload().get("stepStatus"));
    }

    private DialogueRunView run(int status) {
        return run(status, null);
    }

    @SuppressWarnings("unchecked")
    private String outputText(ConversationRow row) {
        Map<String, Object> output = (Map<String, Object>) row.getPayload().get("output");
        return output == null ? null : (String) output.get("text");
    }

    @SuppressWarnings("unchecked")
    private Object display(ConversationRow row) {
        Map<String, Object> output = (Map<String, Object>) row.getPayload().get("output");
        return output == null ? null : output.get("display");
    }

    private String displayKind(ConversationRow row) {
        Object display = display(row);
        if (display instanceof ToolDisplay toolDisplay) {
            return toolDisplay.kind();
        }
        if (display instanceof Map<?, ?> map) {
            Object kind = map.get("kind");
            return kind == null ? null : String.valueOf(kind);
        }
        return display == null ? null : display.getClass().getSimpleName();
    }

    private DialogueRunView run(int status, String finalSummaryText) {
        return run(status, finalSummaryText, "request-1");
    }

    private DialogueRunView run(int status, String finalSummaryText, String requestId) {
        return DialogueRunView.builder()
                .id(7L)
                .requestId(requestId)
                .sessionId("session-1")
                .status(status)
                .finalSummaryText(finalSummaryText)
                .startedAt(LocalDateTime.of(2026, 12, 1, 10, 0))
                .finishedAt(LocalDateTime.of(2026, 12, 1, 10, 1))
                .build();
    }

    private TimelineItemView item(String itemId,
                                  String kind,
                                  String status,
                                  Map<String, Object> task,
                                  String delta) {
        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.putAll(task);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventData", eventData);
        return TimelineItemView.builder()
                .itemId(itemId)
                .kind(kind)
                .status(status)
                .phase("FINAL")
                .orderKey(1L)
                .delta(delta)
                .payload(payload)
                .build();
    }

    private Map<String, Object> resultMap(String messageType, String result) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("messageType", messageType);
        if (result != null) {
            task.put("result", result);
        }
        return task;
    }
}
