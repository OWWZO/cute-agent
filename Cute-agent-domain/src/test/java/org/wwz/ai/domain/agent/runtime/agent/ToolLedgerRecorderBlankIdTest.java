package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.model.AgentRunState;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 直接调用 preRegister 时可能混入空白 toolCallId；这类命令没有计时条目，
 * 必须在进入 timing 解引用之前被过滤。
 */
public class ToolLedgerRecorderBlankIdTest {

    @Test
    public void blankToolCallIdShouldBeSkippedInsteadOfNpe() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(10L).build();
        runState.bindCurrentLlmInvocationId(20L);
        AgentContext context = AgentContext.builder()
                .requestId("req-1")
                .agentRunState(runState)
                .executionRecorder(recorder)
                .build();
        TestAgent agent = new TestAgent();
        agent.setName("tester");
        agent.setContext(context);
        when(recorder.createToolInvocations(any())).thenReturn(Map.of("call-1", 1L));

        ToolLedgerRecorder ledger = new ToolLedgerRecorder(agent, new ToolTimingTracker());
        Map<String, Long> created = ledger.preRegister(
                List.of(toolCall(" "), toolCall("call-1")),
                Map.of());

        Assert.assertEquals(Map.of("call-1", 1L), created);
        ArgumentCaptor<ToolInvocationBatchStartRecord> captor =
                ArgumentCaptor.forClass(ToolInvocationBatchStartRecord.class);
        verify(recorder).createToolInvocations(captor.capture());
        Assert.assertEquals(1, captor.getValue().getItems().size());
        Assert.assertEquals("call-1", captor.getValue().getItems().get(0).getToolCallId());
    }

    @Test
    public void mcpToolDescriptionIsPersistedInInputMetadata() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(10L).build();
        runState.bindCurrentLlmInvocationId(20L);
        AgentContext context = AgentContext.builder()
                .requestId("req-1")
                .agentRunState(runState)
                .executionRecorder(recorder)
                .build();
        TestAgent agent = new TestAgent();
        agent.setName("tester");
        agent.setContext(context);
        ToolCollection tools = new ToolCollection();
        tools.addMcpTool(McpToolInfo.builder()
                .name("mcp__filesystem__read_file")
                .desc("读取工作区文件内容")
                .build());
        agent.availableTools = tools;
        when(recorder.createToolInvocations(any())).thenReturn(Map.of("call-1", 1L));

        ToolLedgerRecorder ledger = new ToolLedgerRecorder(agent, new ToolTimingTracker());
        ledger.preRegister(
                List.of(ToolCall.builder()
                        .id("call-1")
                        .function(ToolCall.Function.builder()
                                .name("mcp__filesystem__read_file")
                                .arguments("{\"path\":\"a.ts\"}")
                                .build())
                        .build()),
                Map.of());

        ArgumentCaptor<ToolInvocationBatchStartRecord> captor =
                ArgumentCaptor.forClass(ToolInvocationBatchStartRecord.class);
        verify(recorder).createToolInvocations(captor.capture());
        String inputJson = captor.getValue().getItems().get(0).getInputJson();
        Assert.assertTrue(inputJson.contains("\"path\":\"a.ts\""));
        Assert.assertTrue(inputJson.contains("\"__toolDescription\":\"读取工作区文件内容\""));
    }

    @Test
    public void mcpServerNameIsPersistedInInputMetadata() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(10L).build();
        runState.bindCurrentLlmInvocationId(20L);
        AgentContext context = AgentContext.builder()
                .requestId("req-1")
                .agentRunState(runState)
                .executionRecorder(recorder)
                .build();
        TestAgent agent = new TestAgent();
        agent.setName("tester");
        agent.setContext(context);
        ToolCollection tools = new ToolCollection();
        tools.addMcpTool(McpToolInfo.builder()
                .name("mcp__s1a2b3c__maps_weather")
                .serverName("高德地图")
                .build());
        agent.availableTools = tools;
        when(recorder.createToolInvocations(any())).thenReturn(Map.of("call-1", 1L));

        ToolLedgerRecorder ledger = new ToolLedgerRecorder(agent, new ToolTimingTracker());
        ledger.preRegister(
                List.of(ToolCall.builder()
                        .id("call-1")
                        .function(ToolCall.Function.builder()
                                .name("mcp__s1a2b3c__maps_weather")
                                .arguments("{\"city\":\"杭州\"}")
                                .build())
                        .build()),
                Map.of());

        ArgumentCaptor<ToolInvocationBatchStartRecord> captor =
                ArgumentCaptor.forClass(ToolInvocationBatchStartRecord.class);
        verify(recorder).createToolInvocations(captor.capture());
        String inputJson = captor.getValue().getItems().get(0).getInputJson();
        Assert.assertTrue(inputJson.contains("\"city\":\"杭州\""));
        Assert.assertTrue(inputJson.contains("\"__mcpServerName\":\"高德地图\""));
    }

    /**
     * 终态帧到达时工具可能已从注册表移除；展示元数据必须按工具名缓存，
     * 否则同一行会从可读服务名退化成归一化片段。
     */
    @Test
    public void mcpDisplayMetadataSurvivesToolRemoval() {
        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(10L).build();
        runState.bindCurrentLlmInvocationId(20L);
        AgentContext context = AgentContext.builder()
                .requestId("req-1")
                .agentRunState(runState)
                .executionRecorder(recorder)
                .build();
        TestAgent agent = new TestAgent();
        agent.setName("tester");
        agent.setContext(context);
        ToolCollection tools = new ToolCollection();
        tools.addMcpTool(McpToolInfo.builder()
                .name("mcp__s1a2b3c__maps_weather")
                .serverName("高德地图")
                .build());
        agent.availableTools = tools;
        when(recorder.createToolInvocations(any())).thenReturn(Map.of("call-1", 1L));

        ToolLedgerRecorder ledger = new ToolLedgerRecorder(agent, new ToolTimingTracker());
        ledger.preRegister(List.of(mcpCall()), Map.of());

        agent.availableTools = new ToolCollection();
        String inputJson = ledger.enrichInput("mcp__s1a2b3c__maps_weather", "{}");

        Assert.assertTrue(inputJson.contains("\"__mcpServerName\":\"高德地图\""));
    }

    private ToolCall mcpCall() {
        return ToolCall.builder()
                .id("call-1")
                .function(ToolCall.Function.builder()
                        .name("mcp__s1a2b3c__maps_weather")
                        .arguments("{}")
                        .build())
                .build();
    }

    private ToolCall toolCall(String id) {
        return ToolCall.builder()
                .id(id)
                .function(ToolCall.Function.builder().name("tool").arguments("{}").build())
                .build();
    }

    private static final class TestAgent extends BaseAgent {

        @Override
        public String step() {
            return "";
        }
    }
}
