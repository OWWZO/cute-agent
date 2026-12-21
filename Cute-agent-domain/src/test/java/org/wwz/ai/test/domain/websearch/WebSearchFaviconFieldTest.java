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

import java.util.Map;

public class WebSearchFaviconFieldTest {

    @Test
    public void tavilyRequestsAndParsesFavicon() {
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("tavily")
                .tavilyApiKey("tavily-key")
                .keylessFallbackEnabled(false)
                .build();
        RemoteHttpPort http = request -> {
            Assert.assertTrue(request.getBody().contains("\"include_favicon\":true"));
            return """
                    {"results":[
                      {"title":"Tavily Hit","url":"https://tavily.example/a","content":"ok",
                       "favicon":"https://cdn.tavily.example/icon.png"},
                      {"title":"Bad Icon","url":"https://tavily.example/b","content":"ok",
                       "favicon":"javascript:alert(1)"}
                    ]}
                    """;
        };

        ToolResultPayload payload = execute("tavily favicon", config, http);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"faviconUrl\":\"https://cdn.tavily.example/icon.png\""));
        Assert.assertFalse(data.contains("javascript:"));
    }

    @Test
    public void exaParsesFavicon() {
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("exa")
                .exaApiKey("exa-key")
                .keylessFallbackEnabled(false)
                .build();
        RemoteHttpPort http = request -> """
                {"results":[{"title":"Exa Hit","url":"https://exa.example","text":"ok",
                  "favicon":"https://exa.example/favicon.png"}]}
                """;

        ToolResultPayload payload = execute("exa favicon", config, http);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"faviconUrl\":\"https://exa.example/favicon.png\""));
    }

    @Test
    public void braveParsesMetaUrlFavicon() {
        WebSearchProperties config = WebSearchProperties.builder()
                .mode("brave")
                .braveApiKey("brave-key")
                .keylessFallbackEnabled(false)
                .build();
        RemoteHttpPort http = request -> """
                {"web":{"results":[{"title":"Brave Hit","url":"https://brave.example","description":"ok",
                  "meta_url":{"favicon":"https://brave.example/fav.png"}}]}}
                """;

        ToolResultPayload payload = execute("brave favicon", config, http);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("\"faviconUrl\":\"https://brave.example/fav.png\""));
    }

    private static ToolResultPayload execute(String query,
                                             WebSearchProperties config,
                                             RemoteHttpPort http) {
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .remoteHttpPort(http)
                .webSearchProperties(config)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-favicon")
                .sessionId("session-favicon")
                .runtimeDependencies(dependencies)
                .build();
        return (ToolResultPayload) new WebSearchTool().execute(Map.of("query", query), context);
    }
}
