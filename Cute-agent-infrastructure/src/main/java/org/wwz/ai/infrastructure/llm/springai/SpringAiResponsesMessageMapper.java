package org.wwz.ai.infrastructure.llm.springai;

import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;

import java.util.List;

/**
 * Responses 当前复用统一的供应商无关消息转换；保留独立类型以隔离未来
 * provider-specific item 的转换边界。
 */
@Component
public class SpringAiResponsesMessageMapper {

    private final SpringAiMessageMapper delegate;

    public SpringAiResponsesMessageMapper(SpringAiMessageMapper delegate) {
        this.delegate = delegate;
    }

    public List<Message> convert(List<LlmMessage> messages, LLMSettings settings) {
        return delegate.convert(messages, settings);
    }
}
