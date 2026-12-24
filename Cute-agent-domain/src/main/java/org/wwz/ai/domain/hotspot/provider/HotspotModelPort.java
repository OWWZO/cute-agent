package org.wwz.ai.domain.hotspot.provider;

import lombok.Builder;
import lombok.Value;

public interface HotspotModelPort {

    ModelCompletion complete(ModelRequest request);

    @Value
    @Builder
    class ModelRequest {
        String logicalKey;
        String purpose;
        String subject;
        String promptVersion;
        String systemPrompt;
        String userPrompt;
        Double temperature;
    }

    @Value
    @Builder
    class ModelCompletion {
        Long receiptId;
        String model;
        String content;
        String finishReason;
        Object usage;
    }
}
