package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.BashTool;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;
import org.wwz.ai.types.agent.config.WebSearchProperties;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.test.domain.support.CuteRuntimeTestSupport;

import com.alibaba.fastjson.JSON;

import java.util.ArrayList;
import java.util.Map;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;

/**
 * WebSearch 回归。
 */
public class ShellAndWebSearchToolTest {

    @Test
    public void bashShouldKeepProducedFilesWithoutUrlsOrSkillBookkeeping() {
        RemoteHttpPort httpPort = request -> """
                {
                  "exitCode": 0,
                  "stdout": "ok",
                  "stderr": "",
                  "truncated": false,
                  "timedOut": false,
                  "durationMs": 12,
                  "skillsMaterialized": ["demo"],
                  "skillsSyncedBack": ["demo"],
                  "fileInfo": [
                    {
                      "fileName": "plot.png",
                      "domainUrl": "https://file.example.com/plot.png",
                      "fileSize": 42
                    }
                  ]
                }
                """;
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        Printer printer = org.mockito.Mockito.mock(Printer.class);
        AgentContext context = AgentContext.builder()
                .requestId("req-bash-output")
                .sessionId("session-bash-output")
                .userId("user-bash-output")
                .printer(printer)
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();

        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        BashTool tool = new BashTool(skillOptions, new SkillVirtualPaths(skillOptions));

        ToolArtifactSource artifactSource = ToolArtifactSource.builder()
                .sessionId(context.getSessionId())
                .requestId(context.getRequestId())
                .toolCallId("call-bash-output")
                .toolName("bash")
                .build();
        ToolResultPayload payload;
        context.bindCurrentToolArtifactSource(artifactSource);
        try {
            payload = (ToolResultPayload) tool.execute(Map.of("command", "echo ok"), context);
        } finally {
            context.clearCurrentToolArtifactSource();
        }
        String data = JSON.toJSONString(payload.getLlmData());

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(data.contains("produced_files"));
        Assert.assertTrue(data.contains("plot.png"));
        Assert.assertTrue(data.contains("file_size"));
        Assert.assertFalse(data.contains("file.example.com"));
        Assert.assertFalse(data.contains("skills_materialized"));
        Assert.assertFalse(data.contains("skills_synced_back"));
        Assert.assertEquals("plot.png", context.getVisibleArtifactFiles().get(0).getFileName());
        Assert.assertEquals("https://file.example.com/plot.png",
                context.getVisibleArtifactFiles().get(0).getDomainUrl());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(printer).send(eq("file"), eventCaptor.capture(), isNull(String.class));
        Map<?, ?> event = (Map<?, ?>) eventCaptor.getValue();
        Assert.assertEquals("session-bash-output", event.get("sessionId"));
        Assert.assertEquals("https://file.example.com/plot.png",
                ((Map<?, ?>) ((java.util.List<?>) event.get("fileInfo")).get(0)).get("domainUrl"));
    }

    @Test
    public void bashShouldPreserveAbsolutePathsInOutput() {
        String windowsPath = "C:\\Users\\WWZ\\AppData\\Local\\Temp\\output.csv";
        String unixPath = "/home/agent/workspace/error.log";
        RemoteHttpPort httpPort = request -> JSON.toJSONString(Map.of(
                "exitCode", 0,
                "stdout", windowsPath,
                "stderr", unixPath,
                "truncated", false,
                "timedOut", false,
                "durationMs", 1));
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-bash-paths")
                .sessionId("session-bash-paths")
                .userId("user-bash-paths")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        BashTool tool = new BashTool(skillOptions, new SkillVirtualPaths(skillOptions));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("command", "run"), context);
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();

        Assert.assertEquals(windowsPath, data.get("stdout"));
        Assert.assertEquals(unixPath, data.get("stderr"));
    }

    @Test
    public void bashShouldSendAgentContextWorkspaceRootToSandbox() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"exitCode":0,"stdout":"ok","stderr":"","truncated":false,"timedOut":false,"durationMs":1}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        String workspaceRoot = java.nio.file.Path.of(
                        System.getProperty("java.io.tmpdir"), "cute-ws-align", "session-bash-align")
                .toAbsolutePath()
                .normalize()
                .toString();
        AgentContext context = AgentContext.builder()
                .requestId("req-bash-align")
                .sessionId("session-bash-align")
                .userId("user-bash-align")
                .workspaceRoot(workspaceRoot)
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        BashTool tool = new BashTool(skillOptions, new SkillVirtualPaths(skillOptions));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("command", "echo ok"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        com.alibaba.fastjson.JSONObject request = JSON.parseObject(capturedBody.get());
        Assert.assertEquals(workspaceRoot, request.getString("workspaceRoot"));
        Assert.assertEquals("session-bash-align", request.getString("sessionId"));
        Assert.assertEquals("user:user-bash-align", request.getString("ownerKey"));
    }

    @Test
    public void bashShouldSendUserOwnerKey() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return """
                    {"exitCode":0,"stdout":"ok","stderr":"","truncated":false,"timedOut":false,"durationMs":1}
                    """;
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        AgentContext context = AgentContext.builder()
                .requestId("req-bash-owner")
                .sessionId("session-bash-owner")
                .userId("v1")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        BashTool tool = new BashTool(skillOptions, new SkillVirtualPaths(skillOptions));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("command", "echo ok"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertEquals("user:v1", JSON.parseObject(capturedBody.get()).getString("ownerKey"));
    }

    @Test
    public void bashShouldResolveOwnerKeyFromUserOrLtmOwner() {
        java.util.concurrent.atomic.AtomicReference<String> capturedBody = new java.util.concurrent.atomic.AtomicReference<>();
        RemoteHttpPort httpPort = request -> {
            capturedBody.set(request.getBody());
            return "{\"exitCode\":0,\"stdout\":\"ok\",\"stderr\":\"\",\"truncated\":false,\"timedOut\":false,\"durationMs\":1}";
        };
        CuteConfig config = new CuteConfig();
        ReflectionTestUtils.setField(config, "codeInterpreterUrl", "http://cute-tool");
        WebSearchProperties webSearch = webSearchProperties(b -> b);
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        BashTool tool = new BashTool(skillOptions, new SkillVirtualPaths(skillOptions));

        AgentContext userContext = AgentContext.builder()
                .requestId("req-bash-user")
                .sessionId("session-bash-user")
                .userId("v1")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort))
                .build();
        tool.execute(Map.of("command", "echo ok"), userContext);
        Assert.assertEquals("user:v1", JSON.parseObject(capturedBody.get()).getString("ownerKey"));

        AgentContext ltmOwnerContext = AgentContext.builder()
                .requestId("req-bash-user")
                .sessionId("session-bash-user")
                .ltmOwner(LtmOwner.user("erp-1"))
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        tool.execute(Map.of("command", "echo ok"), ltmOwnerContext);
        Assert.assertEquals("user:erp-1", JSON.parseObject(capturedBody.get()).getString("ownerKey"));
    }

    @Test
    public void webSearchShouldFailWhenNoApiKey() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .keylessFallbackEnabled(false)
                .grokApiKey("")
                .grokBaseUrl("")
                .grokModel("")
                .exaApiKey("")
                .tavilyApiKey("")
                .tavilyKeylessEnabled(false)
                .braveApiKey(""));

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-001")
                .sessionId("session-ws-001")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, webSearch, (org.wwz.ai.types.agent.config.ImageGenerationProperties) null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("query", "Spring AI"), context);
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(payload.getErrorMsg().contains("未配置")
                || payload.getModelContent().text().contains("未配置"));
    }

    @Test
    public void webSearchShouldPreferGrokThenParseCitations() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("grok")
                .grokApiKey("grok-key")
                .grokBaseUrl("https://api.x.ai")
                .grokModel("grok-4")
                .grokInterfaceUrl("/v1/chat/completions")
                .tavilyApiKey("tavily-should-not-use")
                .braveApiKey(""));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertTrue(request.getUrl().contains("api.x.ai"));
            Assert.assertTrue(request.getBody().contains("web_search")
                    || request.getBody().contains("search_parameters"));
            return """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "Grok found [Example Title](https://example.com) about Spring."
                          }
                        }
                      ],
                      "citations": [
                        {"title": "Example Title", "url": "https://example.com", "snippet": "snippet"}
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-grok")
                .sessionId("session-ws-grok")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("query", "Spring AI"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("grok"));
        Assert.assertTrue(data.contains("https://example.com"));
        Assert.assertTrue(data.contains("Example Title"));
    }

    @Test
    public void webSearchShouldFallbackToTavilyWhenEarlierProviderFails() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("auto")
                .exaApiKey("exa-key")
                .grokApiKey("grok-key")
                .grokBaseUrl("https://api.x.ai")
                .grokModel("grok-4")
                .tavilyApiKey("tavily-key")
                .keylessFallbackEnabled(false)
                .braveApiKey(""));

        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        RemoteHttpPort httpPort = request -> {
            int n = calls.incrementAndGet();
            if (request.getUrl().contains("api.exa.ai")) {
                throw new RuntimeException("exa down");
            }
            Assert.assertTrue(request.getUrl().contains("tavily.com"));
            return """
                    {
                      "results": [
                        {"title": "Tavily Hit", "url": "https://tavily.example", "content": "ok"}
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-fallback")
                .sessionId("session-ws-fallback")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("query", "example search"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("tavily"));
        Assert.assertTrue(data.contains("Tavily Hit"));
        Assert.assertTrue(calls.get() >= 2);
    }

    @Test
    public void webSearchShouldContinueWhenProviderReturnsNoHits() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("auto")
                .exaApiKey("exa-key")
                .tavilyApiKey("tavily-key")
                .tavilyKeylessEnabled(false)
                .keylessFallbackEnabled(false)
                .braveApiKey(""));

        RemoteHttpPort httpPort = request -> {
            if (request.getUrl().contains("api.exa.ai")) {
                return "{\"results\":[]}";
            }
            Assert.assertTrue(request.getUrl().contains("tavily.com"));
            return """
                    {
                      "results": [
                        {"title": "Tavily Hit", "url": "https://tavily.example", "content": "ok"}
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-empty-fallback")
                .sessionId("session-ws-empty-fallback")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();

        ToolResultPayload payload = (ToolResultPayload) new WebSearchTool()
                .execute(Map.of("query", "empty first provider"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("tavily"));
        Assert.assertTrue(data.contains("Tavily Hit"));
    }

    @Test
    public void webSearchShouldParseTavilyResponse() throws Exception {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("tavily")
                .tavilyApiKey("test-key")
                .braveApiKey(""));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertTrue(request.getUrl().contains("tavily.com"));
            return """
                    {
                      "results": [
                        {"title": "Example Title", "url": "https://example.com", "content": "snippet here"}
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-002")
                .sessionId("session-ws-002")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("query", "example search"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("Example Title"));
        Assert.assertTrue(data.contains("https://example.com"));
        Assert.assertTrue(data.contains("tavily"));
    }

    @Test
    public void webSearchShouldUseTavilyKeylessHeaderWithoutApiKey() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("tavily-keyless")
                .tavilyApiKey("")
                .tavilyKeylessEnabled(true)
                .tavilySearchUrl("https://api.tavily.com/search"));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertEquals("keyless", request.getHeaders().get("X-Tavily-Access-Mode"));
            Assert.assertNull(request.getHeaders().get("Authorization"));
            return """
                    {"results":[{"title":"Tavily Keyless Hit","url":"https://tavily.example/keyless","content":"ok"}]}
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-tavily-keyless")
                .sessionId("session-ws-tavily-keyless")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();

        ToolResultPayload payload = (ToolResultPayload) new WebSearchTool()
                .execute(Map.of("query", "Tavily keyless"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("tavily-keyless"));
        Assert.assertTrue(data.contains("Tavily Keyless Hit"));
    }

    @Test
    public void webSearchShouldUseGptResponsesApiAndParseCitations() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("gpt")
                .gptApiKey("openai-test-key")
                .gptBaseUrl("https://api.openai.com/v1")
                .gptModel("gpt-4.1")
                .gptInterfaceUrl("/responses"));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertEquals("https://api.openai.com/v1/responses", request.getUrl());
            Assert.assertEquals("Bearer openai-test-key", request.getHeaders().get("Authorization"));
            Assert.assertTrue(request.getBody().contains("web_search_preview"));
            Assert.assertTrue(request.getBody().contains("gpt-4.1"));
            return """
                    {
                      "output_text": "OpenAI found [Example](https://example.com).",
                      "output": [
                        {
                          "type": "message",
                          "content": [
                            {
                              "type": "output_text",
                              "text": "OpenAI found Example.",
                              "annotations": [
                                {"type": "url_citation", "url": "https://example.com", "title": "Example"}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-gpt")
                .sessionId("session-ws-gpt")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of(
                "query", "latest Spring AI docs",
                "allowed_domains", java.util.List.of("spring.io")
        ), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("gpt"));
        Assert.assertTrue(data.contains("https://example.com"));
        Assert.assertTrue(data.contains("Example"));
    }

    @Test
    public void webSearchShouldParseExaResponse() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("exa")
                .exaApiKey("exa-test-key")
                .exaSearchUrl("https://api.exa.ai/search"));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertTrue(request.getUrl().contains("api.exa.ai/search"));
            Assert.assertEquals("exa-test-key", request.getHeaders().get("x-api-key"));
            Assert.assertTrue(request.getBody().contains("numResults"));
            return """
                    {
                      "results": [
                        {
                          "title": "Exa Hit",
                          "url": "https://exa.example/doc",
                          "text": "semantic search snippet"
                        }
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-exa")
                .sessionId("session-ws-exa")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("query", "exa semantic search"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("exa"));
        Assert.assertTrue(data.contains("Exa Hit"));
        Assert.assertTrue(data.contains("https://exa.example/doc"));
    }

    @Test
    public void webSearchShouldParseAnySearchResponse() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("anysearch")
                .anysearchApiKey("anysearch-test-key")
                .anysearchSearchUrl("https://api.anysearch.com/v1/search"));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertTrue(request.getUrl().contains("api.anysearch.com/v1/search"));
            Assert.assertEquals("Bearer anysearch-test-key", request.getHeaders().get("Authorization"));
            Assert.assertTrue(request.getBody().contains("max_results"));
            return """
                    {
                      "code": 0,
                      "data": {
                        "results": [
                          {
                            "title": "AnySearch Hit",
                            "url": "https://anysearch.example/doc",
                            "snippet": "unified search snippet"
                          }
                        ]
                      }
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-anysearch")
                .sessionId("session-ws-anysearch")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        WebSearchTool tool = new WebSearchTool();

        ToolResultPayload payload = (ToolResultPayload) tool.execute(Map.of("query", "AnySearch API"), context);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("anysearch"));
        Assert.assertTrue(data.contains("AnySearch Hit"));
        Assert.assertTrue(data.contains("https://anysearch.example/doc"));
    }

    @Test
    public void webSearchAutoShouldPreferExaBeforeGrokAndGpt() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("auto")
                .exaApiKey("exa-test-key")
                .grokApiKey("grok-test-key")
                .grokBaseUrl("https://api.x.ai")
                .grokModel("grok-4")
                .gptApiKey("gpt-test-key")
                .gptBaseUrl("https://api.openai.com/v1")
                .gptModel("gpt-4.1"));

        RemoteHttpPort httpPort = request -> {
            Assert.assertTrue(request.getUrl().contains("api.exa.ai/search"));
            return """
                    {"results":[{"title":"Exa priority hit","url":"https://exa.example/priority","text":"ok"}]}
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-order")
                .sessionId("session-ws-order")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();

        ToolResultPayload payload = (ToolResultPayload) new WebSearchTool()
                .execute(Map.of("query", "provider order"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(JSON.toJSONString(payload.getLlmData()).contains("Exa priority hit"));
    }

    @Test
    public void webSearchShouldParseFirecrawlResponse() {
        CuteConfig config = new CuteConfig();
        WebSearchProperties webSearch = webSearchProperties(b -> b
                .mode("firecrawl")
                .firecrawlApiKey("firecrawl-test-key")
                .firecrawlSearchUrl("https://api.firecrawl.dev/v2/search"));

        RemoteHttpPort httpPort = request -> {
            Assert.assertEquals("POST", request.getMethod());
            Assert.assertTrue(request.getUrl().contains("api.firecrawl.dev/v2/search"));
            Assert.assertEquals("Bearer firecrawl-test-key", request.getHeaders().get("Authorization"));
            Assert.assertTrue(request.getBody().contains("limit"));
            return """
                    {
                      "success": true,
                      "data": [
                        {
                          "title": "Firecrawl Hit",
                          "url": "https://firecrawl.example/doc",
                          "description": "search and extraction snippet"
                        }
                      ]
                    }
                    """;
        };

        AgentContext context = AgentContext.builder()
                .requestId("req-ws-firecrawl")
                .sessionId("session-ws-firecrawl")
                .runtimeDependencies(CuteRuntimeTestSupport.runtimeDependencies(config, httpPort, webSearch, null))
                .build();
        ToolResultPayload payload = (ToolResultPayload) new WebSearchTool()
                .execute(Map.of("query", "Firecrawl API"), context);

        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        String data = JSON.toJSONString(payload.getLlmData());
        Assert.assertTrue(data.contains("firecrawl"));
        Assert.assertTrue(data.contains("Firecrawl Hit"));
        Assert.assertTrue(data.contains("https://firecrawl.example/doc"));
    }

    /** 测试夹具：按 builder 转换函数构造 WebSearchProperties。 */
    private static WebSearchProperties webSearchProperties(
            java.util.function.UnaryOperator<WebSearchProperties.WebSearchPropertiesBuilder> customizer) {
        return customizer.apply(WebSearchProperties.builder()).build();
    }
}
