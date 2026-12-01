package org.wwz.ai.infrastructure.llm.springai;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LlmUserFacingError;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassification;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmFailureClassifier;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmSanitizedProviderException;

/**
 * 按 API 连接显式协议选择 Chat Completions 或 Responses 适配器。
 *
 * <p>不根据模型名称、URL 或请求内容猜测协议，也不在协议失败时隐式切换。</p>
 */
@Component
@Slf4j
public class SpringAiProtocolRouter {

    private final ProtocolAdapter chatAdapter;
    private final ProtocolAdapter responsesAdapter;

    public SpringAiProtocolRouter(
            @Qualifier("springAiChatCompletionAdapter") ProtocolAdapter chatAdapter,
            @Qualifier("springAiResponsesAdapter") ProtocolAdapter responsesAdapter) {
        this.chatAdapter = chatAdapter;
        this.responsesAdapter = responsesAdapter;
    }

    public LlmResponse complete(LlmRequest request) {
        try {
            return resolve(request).complete(request);
        } catch (RuntimeException e) {
            throw redact(request, e);
        }
    }

    public LlmCompletionPort.StreamCall stream(LlmRequest request) {
        try {
            return resolve(request).stream(request);
        } catch (RuntimeException e) {
            throw redact(request, e);
        }
    }

    public void invalidateAll() {
        chatAdapter.invalidateAll();
        responsesAdapter.invalidateAll();
    }

    private ProtocolAdapter resolve(LlmRequest request) {
        if (request == null || request.getSettings() == null) {
            throw new IllegalArgumentException("LLM request settings must not be null");
        }
        ApiMode mode = ApiMode.fromValue(request.getSettings().getApiMode());
        return mode == ApiMode.RESPONSES ? responsesAdapter : chatAdapter;
    }

    private RuntimeException redact(LlmRequest request, RuntimeException failure) {
        String protocol = request == null || request.getSettings() == null
                ? "unknown"
                : StringUtils.defaultIfBlank(request.getSettings().getApiMode(), "responses");
        LlmFailureClassification classification = LlmFailureClassifier.classify(failure)
                .withMessage(LlmUserFacingError.toUserMessage(failure));
        log.error("LLM protocol request failed: protocol={}, toolChoice={}, reason={}, type={}",
                protocol,
                StringUtils.trimToNull(request == null ? null : request.getToolChoice()),
                classification.message(),
                classification.code());
        return new LlmSanitizedProviderException(classification);
    }

    public interface ProtocolAdapter {
        LlmResponse complete(LlmRequest request);

        LlmCompletionPort.StreamCall stream(LlmRequest request);

        void invalidateAll();
    }
}
