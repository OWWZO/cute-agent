package org.wwz.ai.infrastructure.hotspot.provider;

import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LlmUsage;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.util.ArrayList;
import java.util.List;

/**
 * 复用 Cute-agent 现有模型配置与 LlmCompletionPort，输出绑定模型、提示词版本、token 用量和回执 ID。
 */
@Component
public class HotspotModelGateway {

    private final LlmModelCatalog modelCatalog;
    private final LlmCompletionPort completionPort;

    public HotspotModelGateway(LlmModelCatalog modelCatalog, LlmCompletionPort completionPort) {
        this.modelCatalog = modelCatalog;
        this.completionPort = completionPort;
    }

    public ModelResult complete(String receiptId, String modelRef, String promptVersion,
                                String systemPrompt, String userPrompt, Double temperature) {
        LLMSettings settings = modelCatalog.resolve(modelRef)
                .orElseThrow(() -> new HotspotException(
                        HotspotErrorCode.UPSTREAM_UNAVAILABLE, "no usable model: " + modelRef));
        List<LlmMessage> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(LlmMessage.builder().role(RoleType.SYSTEM).content(systemPrompt).build());
        }
        messages.add(LlmMessage.builder().role(RoleType.USER).content(userPrompt).build());
        LlmRequest request = LlmRequest.builder()
                .model(settings.getModel())
                .settings(settings)
                .messages(messages)
                .temperature(temperature)
                .build();
        LlmResponse response = completionPort.complete(request);
        if (response == null) {
            throw new HotspotException(HotspotErrorCode.UPSTREAM_UNAVAILABLE, "empty model response");
        }
        return ModelResult.builder()
                .receiptId(receiptId)
                .model(settings.getModel())
                .promptVersion(promptVersion)
                .content(response.getContent())
                .finishReason(response.getFinishReason())
                .usage(response.getUsage() == null ? LlmUsage.empty() : response.getUsage())
                .build();
    }

    public String resolveModelName(String modelRef) {
        return modelCatalog.resolve(modelRef)
                .map(LLMSettings::getModel)
                .orElse(modelRef == null || modelRef.isBlank() ? "default" : modelRef);
    }

    @Value
    @Builder
    public static class ModelResult {
        String receiptId;
        String model;
        String promptVersion;
        String content;
        String finishReason;
        LlmUsage usage;
    }
}
