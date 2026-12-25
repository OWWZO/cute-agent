package org.wwz.ai.domain.agent.rag.model.embedding;

import lombok.EqualsAndHashCode;
import lombok.ToString;

import java.util.List;

/**
 * 文本向量化请求。
 *
 * <p>只描述 RAG 需要的输入语义，不携带远端 embedding 服务的请求 DTO。</p>
 */
@EqualsAndHashCode
@ToString
public final class TextEmbeddingRequest {

    private final List<String> texts;
    private final boolean normalize;
    private final String model;
    private final Integer dimensions;

    public TextEmbeddingRequest(List<String> texts, boolean normalize) {
        this(texts, normalize, null, null);
    }

    public TextEmbeddingRequest(List<String> texts, boolean normalize, String model, Integer dimensions) {
        this.texts = List.copyOf(texts == null ? List.of() : texts);
        this.normalize = normalize;
        this.model = model == null || model.isBlank() ? null : model.trim();
        this.dimensions = dimensions;
    }

    public List<String> getTexts() {
        return texts;
    }

    public boolean isNormalize() {
        return normalize;
    }

    public String getModel() {
        return model;
    }

    public Integer getDimensions() {
        return dimensions;
    }
}
