package org.wwz.ai.infrastructure.dataquery.embedding;

import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingRequest;
import org.wwz.ai.domain.agent.rag.model.embedding.TextEmbeddingResult;
import org.wwz.ai.domain.agent.rag.port.TextEmbeddingPort;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 共享文本 embedding HTTP 代理适配器。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HttpTextEmbeddingAdapter implements TextEmbeddingPort {

    private final DataQueryEmbeddingProperties properties;
    private final RemoteHttpPort remoteHttpPort;

    @Override
    public TextEmbeddingResult embed(TextEmbeddingRequest request) {
        String embeddingUrl = null;
        try {
            embeddingUrl = resolveEmbeddingUrl();
            return requestEmbedding(embeddingUrl, request);
        } catch (Exception e) {
            log.warn("embedding proxy request failed url={}: {}", embeddingUrl, e.toString());
            return TextEmbeddingResult.unavailable();
        }
    }

    @Override
    public void probe() throws Exception {
        String embeddingUrl = resolveEmbeddingUrl();
        if (StringUtils.isBlank(embeddingUrl)) {
            throw new IllegalStateException("embedding url is not configured");
        }
        TextEmbeddingResult result = requestEmbedding(
                embeddingUrl,
                new TextEmbeddingRequest(List.of("health_check"), true));
        if (result == null || !result.isAvailable()
                || result.getVectors().isEmpty()
                || result.getVectors().get(0).isEmpty()) {
            throw new IllegalStateException("embedding health check returned unavailable");
        }
    }

    private TextEmbeddingResult requestEmbedding(
            String embeddingUrl, TextEmbeddingRequest request) throws Exception {
        if (StringUtils.isBlank(embeddingUrl) || request == null || request.getTexts() == null) {
            return TextEmbeddingResult.unavailable();
        }
        JSONObject body = new JSONObject();
        body.put("inputs", request.getTexts());
        body.put("normalize", request.isNormalize());
        if (request.getModel() != null) {
            body.put("model", request.getModel());
        }
        if (request.getDimensions() != null) {
            body.put("dimensions", request.getDimensions());
        }
        String response = remoteHttpPort.execute(RemoteHttpRequest.builder()
                .method("POST")
                .url(embeddingUrl)
                .headers(Map.of("Content-Type", "application/json"))
                .body(body.toJSONString())
                .build());
        List<List<Float>> vectors = parseEmbeddingResponse(response);
        return vectors == null ? TextEmbeddingResult.unavailable() : TextEmbeddingResult.available(vectors);
    }

    private String resolveEmbeddingUrl() {
        if (properties.getQdrantConfig() != null
                && StringUtils.isNotBlank(properties.getQdrantConfig().getEmbeddingUrl())) {
            return properties.getQdrantConfig().getEmbeddingUrl();
        }
        if (StringUtils.isBlank(properties.getAgentUrl())) {
            return null;
        }
        return StringUtils.removeEnd(properties.getAgentUrl(), "/") + "/v1/tool/embedding/text";
    }

    private List<List<Float>> parseEmbeddingResponse(String response) {
        if (StringUtils.isBlank(response)) {
            return null;
        }
        String normalized = response.trim();
        if (normalized.startsWith("[")) {
            return JSONObject.parseObject(normalized, new TypeReference<>() {
            });
        }
        Map<String, Object> body = JSONObject.parseObject(normalized, new TypeReference<>() {
        });
        Object vectors = body.get("vectors");
        if (vectors == null) {
            return null;
        }
        if (vectors instanceof com.alibaba.fastjson.JSONArray vectorArray) {
            List<List<Float>> converted = convertVectorRows(vectorArray);
            return converted == null ? castVectorRows(vectors) : converted;
        }
        return castVectorRows(vectors);
    }

    private List<List<Float>> convertVectorRows(com.alibaba.fastjson.JSONArray vectorArray) {
        List<List<Float>> result = new ArrayList<>(vectorArray.size());
        for (Object rawVector : vectorArray) {
            if (!(rawVector instanceof com.alibaba.fastjson.JSONArray values)) {
                return null;
            }
            List<Float> vector = new ArrayList<>(values.size());
            for (Object rawValue : values) {
                if (rawValue == null) {
                    vector.add(null);
                } else if (rawValue instanceof Number number) {
                    vector.add(number.floatValue());
                } else {
                    return null;
                }
            }
            result.add(vector);
        }
        return result;
    }

    private List<List<Float>> castVectorRows(Object vectors) {
        return JSONObject.parseObject(JSONObject.toJSONString(vectors), new TypeReference<>() {
        });
    }
}
