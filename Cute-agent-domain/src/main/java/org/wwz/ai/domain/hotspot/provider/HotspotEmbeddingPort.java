package org.wwz.ai.domain.hotspot.provider;

import lombok.Builder;
import lombok.Value;

import java.util.List;

public interface HotspotEmbeddingPort {

    EmbeddingBatch embed(String model, List<String> texts);

    @Value
    @Builder
    class EmbeddingBatch {
        String model;
        boolean available;
        List<List<Float>> vectors;
    }
}
