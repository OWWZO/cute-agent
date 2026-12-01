package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassifier;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureReason;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmProviderStreamException;

import java.util.Map;

public class LlmProviderStreamExceptionTest {

    @Test
    public void wrapsProviderStatusCodeRequestIdAndBody() {
        ProviderStreamError error = new ProviderStreamError(502, "Upstream 502",
                Map.of("x-request-id", "req-provider-1"), "{\"error\":\"upstream reset\"}");

        LlmProviderStreamException wrapped = (LlmProviderStreamException)
                LlmProviderStreamException.wrap(error);

        Assert.assertEquals(Integer.valueOf(502), wrapped.getStatusCode());
        Assert.assertEquals("req-provider-1", wrapped.getProviderRequestId());
        Assert.assertEquals("{\"error\":\"upstream reset\"}", wrapped.getResponseBody());
        Assert.assertEquals(LlmFailureReason.SERVER_ERROR,
                LlmFailureClassifier.classify(wrapped).reason());
        Assert.assertTrue(LlmFailureClassifier.classify(wrapped).isRetryable());
    }

    @Test
    public void sanitizesMessageRequestBodyAndRequestId() {
        ProviderStreamError error = new ProviderStreamError(
                502,
                "Authorization: Bearer sk-live-abcdefgh12345678 "
                        + "POST https://provider.internal/v1/chat failed",
                Map.of("x-request-id", "https://provider.internal/request/1"),
                "{\"error\":\"api_key=sk-live-abcdefgh12345678\"}");

        LlmProviderStreamException wrapped = (LlmProviderStreamException)
                LlmProviderStreamException.wrap(error);

        Assert.assertFalse(wrapped.getMessage().contains("sk-live-abcdefgh12345678"));
        Assert.assertFalse(wrapped.getMessage().contains("https://provider.internal"));
        Assert.assertFalse(wrapped.getResponseBody().contains("sk-live-abcdefgh12345678"));
        Assert.assertNull(wrapped.getProviderRequestId());
        Assert.assertNull("原始 provider 异常不能作为 cause 泄漏", wrapped.getCause());
    }

    private static final class ProviderStreamError extends RuntimeException {
        private final int statusCode;
        private final Map<String, String> headers;
        private final String body;

        private ProviderStreamError(int statusCode, String message,
                                    Map<String, String> headers, String body) {
            super(message);
            this.statusCode = statusCode;
            this.headers = headers;
            this.body = body;
        }

        public Integer getStatusCode() {
            return statusCode;
        }

        public Map<String, String> getResponseHeaders() {
            return headers;
        }

        public String getResponseBodyAsString() {
            return body;
        }
    }
}
