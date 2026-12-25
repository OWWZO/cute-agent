package org.wwz.ai.infrastructure.hotspot.provider;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingRequest;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingResult;
import org.wwz.ai.domain.agent.rag.port.TextEmbeddingPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class HotspotEmbeddingGatewayTest {

    @Test
    public void requestsConfiguredModelAndDimensions() {
        HotspotProperties properties = new HotspotProperties();
        AtomicReference<TextEmbeddingRequest> captured = new AtomicReference<>();
        TextEmbeddingPort port = request -> {
            captured.set(request);
            return TextEmbeddingResult.available(List.of(vector(256)));
        };
        HotspotEmbeddingGateway gateway = new HotspotEmbeddingGateway(port, properties);

        HotspotEmbeddingGateway.EmbeddingResult result = gateway.embed("default", List.of("text"));

        Assert.assertTrue(result.isAvailable());
        Assert.assertEquals("text-embedding-v4", result.getModel());
        Assert.assertEquals("text-embedding-v4", captured.get().getModel());
        Assert.assertEquals(Integer.valueOf(256), captured.get().getDimensions());
    }

    @Test
    public void rejectsVectorsWhoseDimensionDiffersFromConfigured() {
        HotspotProperties properties = new HotspotProperties();
        TextEmbeddingPort port = request -> TextEmbeddingResult.available(List.of(vector(1024)));
        HotspotEmbeddingGateway gateway = new HotspotEmbeddingGateway(port, properties);

        HotspotEmbeddingGateway.EmbeddingResult result = gateway.embed("default", List.of("text"));

        Assert.assertFalse(result.isAvailable());
        Assert.assertTrue(result.getVectors().isEmpty());
    }

    @Test
    public void explicitModelOverrideWins() {
        HotspotProperties properties = new HotspotProperties();
        List<String> models = new ArrayList<>();
        TextEmbeddingPort port = request -> {
            models.add(request.getModel());
            return TextEmbeddingResult.available(List.of(vector(256)));
        };
        HotspotEmbeddingGateway gateway = new HotspotEmbeddingGateway(port, properties);

        HotspotEmbeddingGateway.EmbeddingResult result = gateway.embed("custom-embedding", List.of("text"));

        Assert.assertEquals("custom-embedding", result.getModel());
        Assert.assertEquals(List.of("custom-embedding"), models);
    }

    @Test
    public void zeroDimensionsOmitsDimensionAndAcceptsModelDefault() {
        HotspotProperties properties = new HotspotProperties();
        properties.getEmbedding().setDimensions(0);
        AtomicReference<TextEmbeddingRequest> captured = new AtomicReference<>();
        TextEmbeddingPort port = request -> {
            captured.set(request);
            return TextEmbeddingResult.available(List.of(vector(1024)));
        };
        HotspotEmbeddingGateway gateway = new HotspotEmbeddingGateway(port, properties);

        HotspotEmbeddingGateway.EmbeddingResult result = gateway.embed("default", List.of("text"));

        Assert.assertTrue(result.isAvailable());
        Assert.assertNull(captured.get().getDimensions());
        Assert.assertEquals(1024, result.getVectors().get(0).size());
    }

    private static List<Float> vector(int dimension) {
        List<Float> values = new ArrayList<>(dimension);
        for (int i = 0; i < dimension; i++) {
            values.add(0f);
        }
        return values;
    }
}
