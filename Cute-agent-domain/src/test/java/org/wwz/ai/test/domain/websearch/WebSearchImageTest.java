package org.wwz.ai.test.domain.websearch;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;
import org.wwz.ai.types.agent.config.WebSearchProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class WebSearchImageTest {

    @Test
    public void imagesAreDisabledByDefault() {
        AtomicReference<String> body = new AtomicReference<>();
        RemoteHttpPort http = request -> {
            body.set(request.getBody());
            return """
                    {"results":[{"title":"T","url":"https://t.example","content":"ok"}]}
                    """;
        };
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("tavily")
                .tavilyApiKey("tvly-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload payload = execute(config, http, Map.of("query", "plain search"));

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(body.get().contains("\"include_images\":false"));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"requested\":false"));
        Assert.assertTrue(data.contains("\"mode\":\"disabled\""));
    }

    @Test
    public void tavilyParsesResultAndSharedImagesUpToLimit() {
        RemoteHttpPort http = request -> {
            Assert.assertTrue(request.getBody().contains("\"include_images\":true"));
            return """
                    {"results":[
                      {"title":"T","url":"https://t.example","content":"ok",
                       "images":["https://t.example/a.png",{"url":"https://t.example/b.png"}]}
                    ]}
                    """;
        };
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("tavily")
                .tavilyApiKey("tvly-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload payload = execute(config, http, Map.of(
                "query", "image search",
                "include_images", true
        ));

        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"imageUrl\":\"https://t.example/a.png\""));
        Assert.assertTrue(data.contains("\"imageUrl\":\"https://t.example/b.png\""));
        Assert.assertTrue(data.contains("\"applied\":true"));
    }

    @Test
    public void unsupportedProviderReportsImagesNotApplied() {
        RemoteHttpPort http = request -> """
                {"web":{"results":[{"title":"B","url":"https://b.example","description":"ok"}]}}
                """;
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("brave")
                .braveApiKey("brave-test")
                .keylessFallbackEnabled(false)
                .build();

        ToolResultPayload payload = execute(config, http, Map.of(
                "query", "image search",
                "include_images", true
        ));

        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"requested\":true"));
        Assert.assertTrue(data.contains("\"applied\":false"));
        Assert.assertTrue(data.contains("provider does not support image URLs"));
    }

    private static ToolResultPayload execute(WebSearchProperties config,
                                             RemoteHttpPort http,
                                             Map<String, Object> input) {
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .remoteHttpPort(http)
                .webSearchProperties(config)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-image")
                .sessionId("session-image")
                .runtimeDependencies(dependencies)
                .build();
        return (ToolResultPayload) new WebSearchTool()
                .execute(new LinkedHashMap<>(input), context);
    }
}
