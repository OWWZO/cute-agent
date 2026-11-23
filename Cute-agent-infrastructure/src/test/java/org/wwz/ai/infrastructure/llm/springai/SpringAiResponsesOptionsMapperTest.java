package org.wwz.ai.infrastructure.llm.springai;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;

import java.util.List;
import java.util.Map;

public class SpringAiResponsesOptionsMapperTest {

    @Test
    public void mapsResponsesSpecificOptionsWithoutLeakingExtParams() {
        LLMSettings settings = LLMSettings.builder()
                .maxTokens(256)
                .temperature(0.2)
                .reasoningEffort("medium")
                .extParams(Map.of(
                        "parallel_tool_calls", true,
                        "include", List.of("reasoning.encrypted_content"),
                        "service_tier", "flex",
                        "custom_flag", "kept")
                )
                .build();
        LlmRequest request = LlmRequest.builder()
                .model("gpt-responses-test")
                .settings(settings)
                .temperature(0.7)
                .tools(List.of())
                .build();

        OpenAiResponsesChatOptions options = new SpringAiResponsesOptionsMapper(
                new SpringAiToolCallbackProvider()).map(request);

        Assert.assertEquals("gpt-responses-test", options.getModel());
        Assert.assertEquals(Integer.valueOf(256), options.getMaxOutputTokens());
        Assert.assertEquals(Double.valueOf(0.7), options.getTemperature());
        Assert.assertEquals("medium", options.getReasoningEffort());
        Assert.assertEquals(Boolean.TRUE, options.getParallelToolCalls());
        Assert.assertEquals(List.of("reasoning.encrypted_content"), options.getInclude());
        Assert.assertEquals("flex", options.getServiceTier());
        Assert.assertEquals("kept", options.getExtraBody().get("custom_flag"));
        Assert.assertFalse(options.getExtraBody().containsKey("parallel_tool_calls"));
        Assert.assertFalse(options.getExtraBody().containsKey("include"));
    }
}
