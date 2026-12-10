package org.wwz.ai.test.domain.handler;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.replay.ReplayProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.ToolInvocationProjectorRegistry;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.DefaultToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.handler.BaseAgentStreamEventHandler;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamEvent;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamResult;
import org.wwz.ai.domain.agent.runtime.stream.ToolResultStreamPayload;

import java.util.List;
import java.util.Map;

import static org.wwz.ai.domain.agent.cute.model.constant.Constants.RUNNING;
import static org.wwz.ai.domain.agent.cute.model.constant.Constants.SUCCESS;

/**
 * {@code finish} 是可空 Boolean：没有 finish 的帧必须按“未结束”处理，不能自动拆箱 NPE。
 */
public class BaseAgentStreamEventHandlerFinishTest {

    private final TestableHandler handler = new TestableHandler();

    @Test
    public void treatsMissingFinishAsRunningInsteadOfThrowing() {
        AgentStreamResult result = handler.build("req-no-finish", null);

        Assert.assertFalse(result.isComplete());
        Assert.assertEquals(RUNNING, result.getStatus());
    }

    @Test
    public void keepsExplicitFinishTrue() {
        AgentStreamResult result = handler.build("req-finish", Boolean.TRUE);

        Assert.assertTrue(result.isComplete());
        Assert.assertEquals(SUCCESS, result.getStatus());
    }

    @Test
    public void stoppedResultKeepsStoppedStatusInsteadOfSuccess() {
        AgentStreamResult result = handler.buildEvent("req-stop", AgentStreamEvent.builder()
                .requestId("req-stop")
                .messageType("result")
                .resultMap(Map.of("runStatus", "stopped"))
                .finish(Boolean.TRUE)
                .isFinal(Boolean.TRUE)
                .build());

        Assert.assertTrue(result.isComplete());
        Assert.assertEquals("stopped", result.getStatus());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void toolResultObjectIsProjectedAsWireMap() {
        AgentStreamResult result = handler.buildEvent("req-tool", AgentStreamEvent.builder()
                .requestId("req-tool")
                .messageType("tool_result")
                .toolResult(ToolResultStreamPayload.builder()
                        .toolName("WebSearch")
                        .toolCallId("call-1")
                        .toolParam(Map.of("q", "cute-agent"))
                        .toolResult("{\"ok\":true}")
                        .build())
                .finish(Boolean.TRUE)
                .build());

        Map<String, Object> eventData =
                (Map<String, Object>) result.getEventData().get("eventData");
        Map<String, Object> resultMap =
                (Map<String, Object>) eventData.get("resultMap");
        Object toolResult = resultMap.get("toolResult");

        Assert.assertTrue("实时帧里的 toolResult 必须是 Map，行投影才能读到工具身份",
                toolResult instanceof Map);
        Assert.assertEquals("WebSearch", ((Map<String, Object>) toolResult).get("toolName"));
        Assert.assertEquals("call-1", ((Map<String, Object>) toolResult).get("toolCallId"));
        Assert.assertEquals(Map.of("q", "cute-agent"),
                ((Map<String, Object>) toolResult).get("toolParam"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void toolCallEmitsFlatIdentityAlongsideLegacyEnvelope() {
        AgentStreamResult result = handler.buildEvent("req-tool-call", AgentStreamEvent.builder()
                .requestId("req-tool-call")
                .messageId("stream:abc")
                .messageType("tool_call")
                .resultMap(Map.of(
                        "agentType", "main",
                        "messageType", "tool_call",
                        "resultMap", Map.of(
                                "messageType", "tool_call",
                                "toolCallId", "call-1",
                                "toolName", "Bash",
                                "streamToolKey", "stream:abc",
                                "status", "running"
                        )
                ))
                .build());

        Map<String, Object> eventData =
                (Map<String, Object>) result.getEventData().get("eventData");
        Map<String, Object> payload = (Map<String, Object>) eventData.get("resultMap");

        Assert.assertEquals("call-1", payload.get("toolCallId"));
        Assert.assertEquals("Bash", payload.get("toolName"));
        Assert.assertEquals("stream:abc", payload.get("streamToolKey"));
        Assert.assertTrue("旧信封仍需保留给历史/专用卡读取",
                payload.get("resultMap") instanceof Map);
    }

    private static final class TestableHandler extends BaseAgentStreamEventHandler {

        private TestableHandler() {
            super(new ReplayProjector(new ToolInvocationProjectorRegistry(
                    List.of(), new DefaultToolInvocationProjector())));
        }

        private AgentStreamResult build(String requestId, Boolean finish) {
            return buildCanonicalIncrResult(
                    AgentExecutionCommand.builder().requestId(requestId).build(),
                    new AgentStreamAccumulator(),
                    AgentStreamEvent.builder()
                            .requestId(requestId)
                            .messageType("unknown_event")
                            .finish(finish)
                            .build());
        }

        private AgentStreamResult buildEvent(String requestId, AgentStreamEvent event) {
            return buildCanonicalIncrResult(
                    AgentExecutionCommand.builder().requestId(requestId).build(),
                    new AgentStreamAccumulator(),
                    event);
        }
    }
}
