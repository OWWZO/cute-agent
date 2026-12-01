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

public class WebSearchProviderFallbackTest {

    @Test
    public void shouldContinueToNextProviderWhenFirstReturnsNoHits() {
        WebSearchProperties webSearch = WebSearchProperties.builder()
                .mode("auto")
                .exaApiKey("exa-key")
                .tavilyApiKey("tavily-key")
                .tavilyKeylessEnabled(false)
                .keylessFallbackEnabled(false)
                .build();

        RemoteHttpPort http = request -> {
            if (request.getUrl().contains("api.exa.ai")) {
                return "{\"results\":[]}";
            }
            Assert.assertTrue(request.getUrl().contains("tavily.com"));
            return """
                    {"results":[{"title":"Tavily Hit","url":"https://tavily.example","content":"ok"}]}
                    """;
        };

        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .remoteHttpPort(http)
                .webSearchProperties(webSearch)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-ws-empty-fallback")
                .sessionId("session-ws-empty-fallback")
                .runtimeDependencies(dependencies)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new WebSearchTool()
                .execute(Map.of("query", "empty first provider"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("tavily"));
        Assert.assertTrue(data.contains("Tavily Hit"));
    }

}
