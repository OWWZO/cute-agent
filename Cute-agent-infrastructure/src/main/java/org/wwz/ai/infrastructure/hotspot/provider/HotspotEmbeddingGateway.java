package org.wwz.ai.infrastructure.hotspot.provider;

import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingRequest;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingResult;
import org.wwz.ai.domain.agent.rag.port.TextEmbeddingPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.util.List;

/**
 * 复用 Cute-agent 文本 embedding 端口；请求固定模型与维度（默认 text-embedding-v4 / 256），
 * 维度不符按不可用处理，由归组退回中英文文字签名。
 */
@Component
public class HotspotEmbeddingGateway {

    private final TextEmbeddingPort embeddingPort;
    private final HotspotProperties properties;

    public HotspotEmbeddingGateway(TextEmbeddingPort embeddingPort, HotspotProperties properties) {
        this.embeddingPort = embeddingPort;
        this.properties = properties;
    }

    public EmbeddingResult embed(String model, List<String> texts) {
        HotspotProperties.Embedding config = properties.getEmbedding();
        int expectedDimensions = config.getDimensions();
        String resolvedModel = resolveModel(model);
        Integer requestedDimensions = expectedDimensions > 0 ? expectedDimensions : null;
        TextEmbeddingResult result = embeddingPort.embed(
                new TextEmbeddingRequest(texts, true, resolvedModel, requestedDimensions));
        if (result == null || !result.isAvailable()
                || result.getVectors().size() != texts.size()
                || result.getVectors().stream().anyMatch(vector ->
                        vector == null || vector.isEmpty()
                                || (expectedDimensions > 0 && vector.size() != expectedDimensions))) {
            return EmbeddingResult.builder()
                    .model(resolvedModel)
                    .available(false)
                    .vectors(List.of())
                    .build();
        }
        return EmbeddingResult.builder()
                .model(resolvedModel)
                .available(true)
                .vectors(result.getVectors())
                .build();
    }

    public String resolveModel(String model) {
        if (model == null || model.isBlank() || "default".equalsIgnoreCase(model.trim())) {
            return properties.getEmbedding().getModel();
        }
        return model.trim();
    }

    @Value
    @Builder
    public static class EmbeddingResult {
        String model;
        boolean available;
        List<List<Float>> vectors;
    }
}
