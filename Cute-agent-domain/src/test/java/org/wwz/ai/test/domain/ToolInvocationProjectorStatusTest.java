package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.CanvasPublishToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DataAnalysisToolOutput;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.BrowserToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.CanvasPublishToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.DataAnalysisToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.DefaultToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.FileToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;

import java.util.List;
import java.util.Map;

/**
 * 专用投影器必须按调用状态分流：失败调用不能回放成成功卡片。
 */
public class ToolInvocationProjectorStatusTest {

    @Test
    public void failedCanvasPublishIsReplayedAsToolResultWithError() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-canvas-fail")
                .toolName("canvas_publish")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("html_path not found")
                .structuredOutput(CanvasPublishToolOutput.builder()
                        .title("Canvas")
                        .mode("html")
                        .build())
                .build();

        List<ProjectedReplayEvent> events = new CanvasPublishToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("tool_result", envelope.get("messageType"));
        Map<String, Object> toolResult = castMap(envelope.get("toolResult"));
        Assert.assertEquals("html_path not found", toolResult.get("toolResult"));
    }

    @Test
    public void successfulCanvasPublishStillProjectsHtmlEvent() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-canvas-ok")
                .toolName("canvas_publish")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_SUCCESS)
                .structuredOutput(CanvasPublishToolOutput.builder()
                        .title("页面")
                        .mode("html")
                        .build())
                .build();

        List<ProjectedReplayEvent> events = new CanvasPublishToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("html", envelope.get("messageType"));
        Assert.assertEquals("发布画布", envelope.get("command"));
    }

    @Test
    public void failedDataAnalysisIsReplayedAsToolResultWithError() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-data-fail")
                .toolName("data_analysis")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("ERR-DATA-500")
                .structuredOutput(DataAnalysisToolOutput.builder()
                        .content("")
                        .summary("data_analysis 执行失败：远端超时")
                        .build())
                .build();

        List<ProjectedReplayEvent> events = new DataAnalysisToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("tool_result", envelope.get("messageType"));
        Assert.assertEquals("ERR-DATA-500", castMap(envelope.get("toolResult")).get("toolResult"));
    }

    @Test
    public void successfulDataAnalysisStillProjectsAnalysisEvent() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-data-ok")
                .toolName("data_analysis")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_SUCCESS)
                .structuredOutput(DataAnalysisToolOutput.builder()
                        .content("销售额同比上升 12%")
                        .build())
                .build();

        List<ProjectedReplayEvent> events = new DataAnalysisToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("data_analysis", envelope.get("messageType"));
        Assert.assertEquals("销售额同比上升 12%", envelope.get("data"));
    }

    @Test
    public void legacyFileToolWithoutStructuredOutputFallsBackToToolResultText() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-file-legacy")
                .toolName("file_tool")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_SUCCESS)
                .modelContentJson(ModelContent.text("已写入 report.md").toJson())
                .build();

        List<ProjectedReplayEvent> events = new FileToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("tool_result", envelope.get("messageType"));
        Assert.assertEquals("已写入 report.md", castMap(envelope.get("toolResult")).get("toolResult"));
    }

    /**
     * 回归：失败调用的回放信封必须带 status=failed 与 errorMsg。
     * <p>旧实现只写 running，前端读不到 failed 会兜底成 ok，
     * 表现为「写入失败」的卡片刷新后变成成功但内容为空。</p>
     */
    @Test
    public void failedInvocationEnvelopeCarriesFailedStatusAndError() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-write-fail")
                .toolName("workspace_write")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("path is required")
                .build();

        List<ProjectedReplayEvent> events = new DefaultToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("failed", envelope.get("status"));
        Assert.assertEquals("path is required", envelope.get("errorMsg"));
        Assert.assertEquals(
                "path is required",
                castMap(envelope.get("toolResult")).get("toolResult"));
    }

    /**
     * 回归：browser 失败时 errorMsg 只是通用错误码，
     * 回放必须保留带 detail.stderr 的结构化 tool_result，前端才能展示具体失败原因。
     */
    @Test
    public void failedBrowserReplayKeepsStructuredErrorDetail() {
        String structured = "{\"tool_ok\":false,\"error\":\"opencli_execution_failed\","
                + "\"detail\":{\"ok\":false,\"exit_code\":2,"
                + "\"stderr\":\"{\\\"error\\\":{\\\"message\\\":\\\"tab list requires --session <name>\\\"}}\"}}";
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-browser-fail")
                .toolName("browser")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("opencli_execution_failed")
                .toolResult(structured)
                .build();

        List<ProjectedReplayEvent> events = new BrowserToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("failed", envelope.get("status"));
        Assert.assertEquals(
                structured,
                castMap(envelope.get("toolResult")).get("toolResult"));
    }

    @Test
    public void failedBrowserWithoutStructuredResultFallsBackToErrorCode() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-browser-fail-plain")
                .toolName("browser")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_FAILED)
                .errorMsg("opencli_execution_failed")
                .toolResult("Error: cli crashed")
                .build();

        List<ProjectedReplayEvent> events = new BrowserToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals(
                "opencli_execution_failed",
                castMap(envelope.get("toolResult")).get("toolResult"));
    }

    @Test
    public void timeoutInvocationMapsToFailedStatus() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-timeout")
                .toolName("workspace_read")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_TIMEOUT)
                .errorMsg("read timed out")
                .build();

        List<ProjectedReplayEvent> events = new DefaultToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals("failed", castMap(events.get(0).getResultMap()).get("status"));
    }

    @Test
    public void stoppedInvocationMapsToCancelledStatus() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-stopped")
                .toolName("bash")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_STOPPED)
                .build();

        List<ProjectedReplayEvent> events = new DefaultToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals("cancelled", castMap(events.get(0).getResultMap()).get("status"));
    }

    @Test
    public void successfulInvocationEnvelopeCarriesSuccessStatus() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-write-ok")
                .toolName("workspace_write")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_SUCCESS)
                .build();

        List<ProjectedReplayEvent> events = new DefaultToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> envelope = castMap(events.get(0).getResultMap());
        Assert.assertEquals("success", envelope.get("status"));
        Assert.assertNull(envelope.get("errorMsg"));
    }

    /** WAITING_INPUT 不映射，交给 HITL 专用 projector，避免误改提问卡状态。 */
    @Test
    public void waitingInputIsNotMappedInGenericEnvelope() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("call-waiting")
                .toolName("ask_user_question")
                .status(org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants.STATUS_WAITING_INPUT)
                .build();

        List<ProjectedReplayEvent> events = new DefaultToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertNull(castMap(events.get(0).getResultMap()).get("status"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }
}
