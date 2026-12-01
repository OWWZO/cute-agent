package org.wwz.ai.infrastructure.llm.springai;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassification;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassifier;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmSanitizedProviderException;

import java.net.http.HttpTimeoutException;

public class SpringAiProtocolRouterRedactionTest {

    @Test
    public void protocolResolutionFailureKeepsClassificationWithoutRawCause() {
        IllegalStateException origin = new IllegalStateException("sk-1234567890abcdef");
        SpringAiProtocolRouter router = new SpringAiProtocolRouter(
                new RedactingFailingAdapter(origin),
                new RedactingFailingAdapter(origin));
        LlmRequest request = LlmRequest.builder()
                .settings(LLMSettings.builder()
                        .apiMode(ApiMode.RESPONSES.value())
                        .apiKey("sk-secret")
                        .build())
                .build();

        IllegalStateException failure = Assert.assertThrows(
                IllegalStateException.class,
                () -> router.complete(request));

        Assert.assertTrue(failure instanceof LlmSanitizedProviderException);
        Assert.assertFalse(failure.getMessage().contains("sk-1234567890abcdef"));
        Assert.assertNull(failure.getCause());
    }

    @Test
    public void rateLimitedFailureStaysRetryableAfterRedaction() {
        IllegalStateException origin = new IllegalStateException(
                "429 Too Many Requests", new HttpTimeoutException("timeout"));
        SpringAiProtocolRouter router = new SpringAiProtocolRouter(
                new RedactingFailingAdapter(origin),
                new RedactingFailingAdapter(origin));
        LlmRequest request = LlmRequest.builder()
                .settings(LLMSettings.builder()
                        .apiMode(ApiMode.RESPONSES.value())
                        .apiKey("sk-secret")
                        .build())
                .build();

        IllegalStateException failure = Assert.assertThrows(
                IllegalStateException.class,
                () -> router.complete(request));
        LlmFailureClassification classification = LlmFailureClassifier.classify(failure);

        Assert.assertTrue(classification.retryable());
    }

    private static final class RedactingFailingAdapter
            implements SpringAiProtocolRouter.ProtocolAdapter {

        private final RuntimeException origin;

        private RedactingFailingAdapter(RuntimeException origin) {
            this.origin = origin;
        }

        @Override
        public LlmResponse complete(LlmRequest request) {
            throw origin;
        }

        @Override
        public LlmCompletionPort.StreamCall stream(LlmRequest request) {
            throw origin;
        }

        @Override
        public void invalidateAll() {
        }
    }
}
