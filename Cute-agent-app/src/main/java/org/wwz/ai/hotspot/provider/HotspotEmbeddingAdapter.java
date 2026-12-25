package org.wwz.ai.hotspot.provider;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.admin.HotspotModelSettingService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Receipt;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotEmbeddingGateway;
import org.wwz.ai.infrastructure.hotspot.provider.ProviderFailureClassifier;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotFailureKind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 热点向量调用：同样经过回执与预算；不可用时返回 available=false，让归组退回文字签名。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotEmbeddingAdapter implements HotspotEmbeddingPort {

    private final HotspotEmbeddingGateway gateway;
    private final HotspotReceiptService receipts;
    private final HotspotModelSettingService modelSettings;
    private final HotspotProperties properties;

    @Autowired
    public HotspotEmbeddingAdapter(HotspotEmbeddingGateway gateway, HotspotReceiptService receipts,
                                   HotspotModelSettingService modelSettings, HotspotProperties properties) {
        this.gateway = gateway;
        this.receipts = receipts;
        this.modelSettings = modelSettings;
        this.properties = properties;
    }

    @Override
    public EmbeddingBatch embed(String model, List<String> texts) {
        String configured = modelSettings == null ? null
                : modelSettings.override("embedding").orElse(null);
        String modelName = configured != null ? configured : gateway.resolveModel(model);
        if (texts == null || texts.isEmpty()) {
            return EmbeddingBatch.builder().model(modelName).available(false).vectors(List.of()).build();
        }
        int expectedDimensions = properties.getEmbedding().getDimensions();
        String logicalKey = "embedding:" + modelName + ":" + expectedDimensions + ":"
                + HotspotJson.sha256(String.join("\n", texts));
        HotspotReceiptService.AttemptHandle handle = receipts.begin(
                HotspotReceiptService.ReceiptRequest.builder()
                        .logicalKey(logicalKey)
                        .service("embedding")
                        .model(modelName)
                        .purpose("embedding")
                        .subject("embedding:" + texts.size())
                        .request(Map.of("model", modelName, "count", texts.size()))
                        .build());
        if (handle.isReplayed()) {
            EmbeddingBatch replayed = batchOf(handle.getReceipt());
            if (!validBatch(replayed.getVectors(), texts.size(), expectedDimensions)) {
                return EmbeddingBatch.builder().model(modelName).available(false).vectors(List.of()).build();
            }
            if (handle.getReceipt().getStatus() == ReceiptStatus.RECEIVED) {
                receipts.markCompleted(handle.getReceipt());
            }
            return replayed;
        }
        try {
            HotspotEmbeddingGateway.EmbeddingResult result = gateway.embed(modelName, texts);
            if (result == null || !result.isAvailable() || result.getVectors() == null
                    || !validBatch(result.getVectors(), texts.size(), expectedDimensions)) {
                receipts.fail(handle, "embedding unavailable");
                return EmbeddingBatch.builder().model(modelName).available(false).vectors(List.of()).build();
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("vectors", result.getVectors());
            Receipt received = receipts.markReceived(handle, response, null, null, null, null);
            receipts.markCompleted(received);
            return EmbeddingBatch.builder()
                    .model(modelName)
                    .available(true)
                    .vectors(result.getVectors())
                    .build();
        } catch (RuntimeException e) {
            HotspotFailureKind kind = ProviderFailureClassifier.classify("embedding", e);
            if (kind == HotspotFailureKind.UNKNOWN) {
                receipts.markUnknown(handle, HotspotPaidCallAdapter.truncate(e));
            } else {
                receipts.fail(handle, HotspotPaidCallAdapter.truncate(e), kind);
            }
            log.warn("Hotspot embedding unavailable, falling back to text signature: {}", e.getMessage());
            return EmbeddingBatch.builder().model(modelName).available(false).vectors(List.of()).build();
        }
    }

    private static EmbeddingBatch batchOf(Receipt receipt) {
        Map<?, ?> response = receipt.getResponse() instanceof Map<?, ?> map ? map : Map.of();
        Object raw = response.get("vectors");
        List<List<Float>> vectors = new ArrayList<>();
        if (raw instanceof List<?> outer) {
            for (Object row : outer) {
                List<Float> vector = new ArrayList<>();
                if (row instanceof List<?> values) {
                    for (Object value : values) {
                        if (value instanceof Number number) {
                            vector.add(number.floatValue());
                        }
                    }
                }
                vectors.add(List.copyOf(vector));
            }
        }
        return EmbeddingBatch.builder()
                .model(receipt.getModel())
                .available(!vectors.isEmpty())
                .vectors(List.copyOf(vectors))
                .build();
    }

    private static boolean validBatch(List<List<Float>> vectors, int expectedCount, int expectedDimensions) {
        if (vectors == null || vectors.size() != expectedCount) {
            return false;
        }
        for (List<Float> vector : vectors) {
            if (vector == null || vector.isEmpty()) {
                return false;
            }
            if (expectedDimensions > 0 && vector.size() != expectedDimensions) {
                return false;
            }
        }
        return true;
    }
}
