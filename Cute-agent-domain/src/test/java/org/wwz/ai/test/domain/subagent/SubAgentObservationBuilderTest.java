package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentObservationBuilder;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 内部任务/UI 载荷只服务 Cute 内部状态，不再承载模型可见的 provider 协议字段。
 */
public class SubAgentObservationBuilderTest {

    @Test
    public void internalPayloadCarriesIdentityUsageAndTerminalFields() {
        Map<String, Object> body = SubAgentObservationBuilder.buildInternal(result());

        Assert.assertEquals(SubAgentResult.STATUS_COMPLETED, body.get("status"));
        Assert.assertEquals("agent-1", body.get("agentId"));
        Assert.assertEquals("Explore", body.get("agentType"));
        Assert.assertEquals("sub_agent-1", body.get("childSessionId"));
        Assert.assertEquals("sub:req-1", body.get("childRequestId"));
        Assert.assertEquals("探索代码库", body.get("description"));
        Assert.assertEquals("找到了入口", body.get("content"));
        Assert.assertEquals(3, body.get("totalToolUseCount"));
        Assert.assertEquals(1500L, body.get("totalDurationMs"));
        Assert.assertEquals(240, body.get("totalTokens"));
        Assert.assertEquals("warning", body.get("errorMsg"));
    }

    @Test
    public void optionalFieldsAreOmittedWhenUnknownOrBlank() {
        Map<String, Object> body = SubAgentObservationBuilder.buildInternal(
                SubAgentResult.builder()
                        .status(SubAgentResult.STATUS_COMPLETED)
                        .agentId("  ")
                        .childSessionId("   ")
                        .content("")
                        .build());

        Assert.assertFalse(body.containsKey("agentId"));
        Assert.assertFalse(body.containsKey("agentType"));
        Assert.assertFalse(body.containsKey("childSessionId"));
        Assert.assertFalse(body.containsKey("childRequestId"));
        Assert.assertFalse(body.containsKey("description"));
        Assert.assertFalse(body.containsKey("totalTokens"));
        Assert.assertFalse(body.containsKey("errorMsg"));
    }

    @Test
    public void legacyModelProtocolFieldsAreNotProduced() {
        Map<String, Object> body = SubAgentObservationBuilder.buildInternal(result());

        for (String legacy : List.of("tool", "ok", "agentCreated", "resumable", "retryable",
                "run_in_background", "memoryPersisted", "outputFile", "output_file")) {
            Assert.assertFalse("内部载荷不得包含旧模型协议字段: " + legacy,
                    body.containsKey(legacy));
        }
    }

    @Test
    public void fieldOrderIsStableForPayloadConsumers() {
        Map<String, Object> body = SubAgentObservationBuilder.buildInternal(result());
        Assert.assertEquals(
                List.of("status", "agentId", "agentType", "childSessionId", "childRequestId",
                        "description", "content", "totalToolUseCount", "totalDurationMs",
                        "totalTokens", "errorMsg"),
                new ArrayList<>(body.keySet()));
    }

    @Test
    public void nullResultReturnsEmptyPayload() {
        Assert.assertTrue(SubAgentObservationBuilder.buildInternal(null).isEmpty());
    }

    private static SubAgentResult result() {
        return SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-1")
                .agentType("Explore")
                .description("探索代码库")
                .childSessionId("sub_agent-1")
                .childRequestId("sub:req-1")
                .content("找到了入口")
                .totalToolUseCount(3)
                .totalDurationMs(1500L)
                .totalTokens(240)
                .errorMsg("warning")
                .build();
    }
}
