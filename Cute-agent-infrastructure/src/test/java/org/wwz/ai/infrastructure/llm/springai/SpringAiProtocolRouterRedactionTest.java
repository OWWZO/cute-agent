package org.wwz.ai.infrastructure.llm.springai;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;

import java.util.List;

public class SpringAiProtocolRouterRedactionTest {

    @Test
    public void protocolResolutionFailureIsRedactedAndKeepsCause() {
        SpringAiProtocolRouter router = new SpringAiProtocolRouter(
                new RedactingFailingAdapter("sk-1234567890abcdef"),
                new RedactingFailingAdapter("Bearer 1234567890abcdef"));
        LlmRequest request = LlmRequest.builder()
                .settings(LLMSettings.builder()
                        .apiMode(ApiMode.RESPONSES.value())
                        .apiKey("sk-secret")
                        .build())
                .build();

        IllegalStateException failure = Assert.assertThrows(
                IllegalStateException.class,
                () -> router.complete(request));

        Assert.assertEquals("[REDACTED]", failure.getMessage());
        Assert.assertNull(failure.getCause());
    }

    private static final class RedactingFailingAdapter
            implements SpringAiProtocolRouter.ProtocolAdapter {

        private final String message;

        private RedactingFailingAdapter(String message) {
            this.message = message;
        }

        @Override
        public LlmResponse complete(LlmRequest request) {
            throw new IllegalStateException(message);
        }

        @Override
        public LlmCompletionPort.StreamCall stream(LlmRequest request) {
            throw new IllegalStateException(message);
        }

        @Override
        public void invalidateAll() {
        }
    }
}
