package org.wwz.ai.infrastructure.hotspot.provider;

import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingRequest;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingResult;
import org.wwz.ai.domain.agent.rag.port.TextEmbeddingPort;

import java.util.List;

/**
 * 复用 Cute-agent 文本 embedding 端口；向量编码为 256 维 int8 在领域编解码器中完成。
 */
@Component
public class HotspotEmbeddingGateway {

    private final TextEmbeddingPort embeddingPort;

    public HotspotEmbeddingGateway(TextEmbeddingPort embeddingPort) {
        this.embeddingPort = embeddingPort;
    }

    public EmbeddingResult embed(String model, List<String> texts) {
        TextEmbeddingResult result = embeddingPort.embed(new TextEmbeddingRequest(texts, true));
        if (result == null || !result.isAvailable()) {
            return EmbeddingResult.builder()
                    .model(model)
                    .available(false)
                    .vectors(List.of())
                    .build();
        }
        return EmbeddingResult.builder()
                .model(model)
                .available(true)
                .vectors(result.getVectors())
                .build();
    }

    @Value
    @Builder
    public static class EmbeddingResult {
        String model;
        boolean available;
        List<List<Float>> vectors;
    }
}
