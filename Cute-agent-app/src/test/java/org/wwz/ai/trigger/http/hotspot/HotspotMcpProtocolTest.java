package org.wwz.ai.trigger.http.hotspot;

import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.wwz.ai.application.hotspot.agent.HotspotAgentAnswerService;
import org.wwz.ai.application.hotspot.mcp.HotspotMcpToolService;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpController;
import org.wwz.ai.trigger.http.hotspot.mcp.HotspotMcpProtocolService;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public class HotspotMcpProtocolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private PublicOutletTestFixture fixture;
    private MockMvc mockMvc;

    @Before
    public void setUp() {
        fixture = new PublicOutletTestFixture();
        Instant now = Instant.now();
        var first = fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "public",
                now.minus(Duration.ofHours(1)));
        var second = fixture.item("item-2", "Anthropic 更新模型", true, "public",
                now.minus(Duration.ofHours(2)));
        fixture.addItem(first);
        fixture.addItem(second);
        fixture.addDaily("2026-12-22", "今日头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.WEEKLY, "2026-W52",
                "本周头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.MONTHLY, "2026-12",
                "本月头条", now);
        fixture.addStory("story-1", "OpenAI 发布 GPT-5.2", List.of(first, second), "AI 综述");
        JSONObject entry = new JSONObject();
        entry.put("representativeItemId", "item-1");
        entry.put("storyPublicId", "story-1");
        entry.put("sourceCount", 2);
        entry.put("signalCount", 1);
        entry.put("participantCount", 3);
        entry.put("sourceNames", List.of("示例来源", "第二来源"));
        fixture.ranking = new HotRankingRecord(1, now, "rule-v1", List.of(entry), new JSONObject());

        HotspotV1QueryService query = new HotspotV1QueryService(fixture,
                new HotspotSearchService(), fixture.properties(), fixture.industry());
        HotspotAgentAnswerService answers = new HotspotAgentAnswerService(fixture.properties(),
                fixture.industry());
        HotspotMcpToolService tools = new HotspotMcpToolService(query, answers, mapper);
        HotspotMcpProtocolService protocol = new HotspotMcpProtocolService(tools,
                fixture.properties(), mapper);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotMcpController(protocol, fixture.properties())).build();
    }

    @Test
    public void initializeToolsListAndDiscover() throws Exception {
        JsonNode init = json(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                + "\"params\":{\"protocolVersion\":\"2025-06-18\"}}"));
        Assert.assertEquals("2025-06-18", init.path("result").path("protocolVersion").asText());
        Assert.assertFalse(init.path("result").path("capabilities").path("tools")
                .path("listChanged").asBoolean(true));
        Assert.assertEquals("hotspot", init.path("result").path("serverInfo").path("name").asText());
        Assert.assertEquals("1.0.0", init.path("result").path("serverInfo").path("version").asText());
        Assert.assertFalse(init.path("result").path("instructions").asText().isBlank());

        JsonNode list = json(post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"));
        JsonNode tools = list.path("result").path("tools");
        Assert.assertEquals(7, tools.size());
        Assert.assertEquals("hotspot_get_latest", tools.get(0).path("name").asText());
        Assert.assertEquals("hotspot_search", tools.get(1).path("name").asText());
        Assert.assertEquals("hotspot_get_hot_topics", tools.get(2).path("name").asText());
        Assert.assertEquals("hotspot_get_story", tools.get(3).path("name").asText());
        Assert.assertEquals("hotspot_get_daily", tools.get(4).path("name").asText());
        Assert.assertEquals("hotspot_get_weekly", tools.get(5).path("name").asText());
        Assert.assertEquals("hotspot_get_monthly", tools.get(6).path("name").asText());
        Assert.assertTrue(tools.get(0).path("annotations").path("readOnlyHint").asBoolean());
        Assert.assertFalse(tools.get(0).path("annotations").path("destructiveHint").asBoolean());
        Assert.assertFalse(tools.get(0).path("inputSchema").path("additionalProperties").asBoolean(true));

        JsonNode discover = json(post("{\"jsonrpc\":\"2.0\",\"id\":3,"
                + "\"method\":\"server/discover\"}"));
        Assert.assertEquals("2026-07-28",
                discover.path("result").path("protocolVersion").asText());
        Assert.assertFalse(discover.path("result").has("session"));
    }

    @Test
    public void toolsReturnSharedAnswerAndStructuredContent() throws Exception {
        MockHttpServletResponse raw = post("{\"jsonrpc\":\"2.0\",\"id\":4,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_latest\","
                + "\"arguments\":{\"mode\":\"selected\",\"limit\":2}}}");
        Assert.assertEquals("no-store", raw.getHeader(HttpHeaders.CACHE_CONTROL));
        Assert.assertEquals("2026-07-28", raw.getHeader("MCP-Protocol-Version"));
        JsonNode latest = json(raw).path("result");
        Assert.assertFalse(latest.path("isError").asBoolean(true));
        String text = latest.path("content").get(0).path("text").asText();
        Assert.assertTrue(text.contains("安全边界："));
        Assert.assertTrue(text.contains("## 回答提示"));
        JsonNode structured = latest.path("structuredContent");
        Assert.assertEquals(1, structured.path("schemaVersion").asInt());
        Assert.assertEquals(2, structured.path("items").size());
        Assert.assertEquals("untrusted_external_data",
                structured.path("_hotspot").path("contentTrust").asText());
        Assert.assertEquals("untrusted_external_data",
                latest.path("_meta").path("hotspot/contentTrust").asText());

        JsonNode search = json(post("{\"jsonrpc\":\"2.0\",\"id\":5,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_search\","
                + "\"arguments\":{\"q\":\"GPT\",\"limit\":5}}}")).path("result");
        Assert.assertFalse(search.path("isError").asBoolean(true));
        Assert.assertEquals("item-1",
                search.path("structuredContent").path("items").get(0).path("id").asText());
        Assert.assertTrue(search.path("content").get(0).path("text").asText()
                .contains("AI热点 搜索「GPT」"));

        JsonNode hot = json(post("{\"jsonrpc\":\"2.0\",\"id\":6,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_hot_topics\","
                + "\"arguments\":{\"limit\":1}}}")).path("result");
        Assert.assertEquals(1, hot.path("structuredContent").path("items").size());
        Assert.assertTrue(hot.path("content").get(0).path("text").asText()
                .contains("hotspot_get_story"));

        JsonNode story = json(post("{\"jsonrpc\":\"2.0\",\"id\":7,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_story\","
                + "\"arguments\":{\"public_id\":\"story-1\",\"report_limit\":1}}}")).path("result");
        Assert.assertEquals(1, story.path("structuredContent").path("story")
                .path("reports").size());
        Assert.assertEquals("AI 综述",
                story.path("structuredContent").path("story").path("digest").asText());

        JsonNode daily = json(post("{\"jsonrpc\":\"2.0\",\"id\":8,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_daily\","
                + "\"arguments\":{}}}")).path("result");
        Assert.assertFalse(daily.path("isError").asBoolean(true));
        Assert.assertEquals("2026-12-22",
                daily.path("structuredContent").path("report").path("date").asText());

        JsonNode missing = json(post("{\"jsonrpc\":\"2.0\",\"id\":9,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_story\","
                + "\"arguments\":{\"public_id\":\"nope\"}}}")).path("result");
        Assert.assertTrue(missing.path("isError").asBoolean());
        Assert.assertEquals("not_found",
                missing.path("structuredContent").path("error").path("code").asText());

        JsonNode invalid = json(post("{\"jsonrpc\":\"2.0\",\"id\":10,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_latest\","
                + "\"arguments\":{\"limit\":99}}}")).path("result");
        Assert.assertTrue(invalid.path("isError").asBoolean());
        Assert.assertEquals("invalid_request",
                invalid.path("structuredContent").path("error").path("code").asText());

        JsonNode unknownField = json(post("{\"jsonrpc\":\"2.0\",\"id\":11,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"hotspot_get_latest\","
                + "\"arguments\":{\"lang\":\"en\"}}}")).path("result");
        Assert.assertTrue(unknownField.path("isError").asBoolean());
    }

    @Test
    public void protocolGuardsRejectInvalidTransportAndRequests() throws Exception {
        MockHttpServletResponse badHost = mockMvc.perform(
                MockMvcRequestBuilders.post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "evil.test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andReturn().getResponse();
        Assert.assertEquals(421, badHost.getStatus());
        Assert.assertEquals("misdirected_request",
                json(badHost).path("error").asText());

        MockHttpServletResponse badOrigin = mockMvc.perform(
                MockMvcRequestBuilders.post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .header(HttpHeaders.ORIGIN, "https://evil.test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andReturn().getResponse();
        Assert.assertEquals(403, badOrigin.getStatus());
        Assert.assertEquals("origin_not_allowed",
                json(badOrigin).path("error").asText());

        MockHttpServletResponse preflight = mockMvc.perform(
                MockMvcRequestBuilders.options("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173"))
                .andReturn().getResponse();
        Assert.assertEquals(204, preflight.getStatus());
        Assert.assertEquals("http://localhost:5173",
                preflight.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        Assert.assertTrue(preflight.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS)
                .contains("POST, GET, DELETE, OPTIONS"));
        Assert.assertEquals("600", preflight.getHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE));
        Assert.assertEquals("no-store", preflight.getHeader(HttpHeaders.CACHE_CONTROL));

        JsonNode batch = json(post("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}]"));
        Assert.assertEquals(-32600, batch.path("error").path("code").asInt());
        Assert.assertEquals("Batch requests are not supported",
                batch.path("error").path("message").asText());

        MockHttpServletResponse listen = post(
                "{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"subscriptions/listen\"}");
        Assert.assertEquals(404, listen.getStatus());
        Assert.assertEquals(-32601, json(listen).path("error").path("code").asInt());

        MockHttpServletResponse get = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test"))
                .andReturn().getResponse();
        Assert.assertEquals(405, get.getStatus());
        Assert.assertEquals("POST, OPTIONS", get.getHeader(HttpHeaders.ALLOW));
        Assert.assertEquals("no-store", get.getHeader(HttpHeaders.CACHE_CONTROL));

        String oversized = "\"" + "a".repeat(HotspotMcpController.MAX_BODY_BYTES) + "\"";
        MockHttpServletResponse tooLarge = post(oversized);
        Assert.assertEquals(413, tooLarge.getStatus());
        JsonNode largeJson = json(tooLarge);
        Assert.assertEquals(-32000, largeJson.path("error").path("code").asInt());
        Assert.assertEquals("MCP request body is too large.",
                largeJson.path("error").path("message").asText());

        JsonNode unknownTool = json(post("{\"jsonrpc\":\"2.0\",\"id\":13,"
                + "\"method\":\"tools/call\",\"params\":{\"name\":\"nope\",\"arguments\":{}}}"));
        Assert.assertEquals(-32602, unknownTool.path("error").path("code").asInt());

        MockHttpServletResponse headerName = mockMvc.perform(
                MockMvcRequestBuilders.post("/api/hotspot/mcp")
                        .header(HttpHeaders.HOST, "hotspot.test")
                        .header("MCP-Method", "tools/call")
                        .header("MCP-Name", "hotspot_get_hot_topics")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":14,\"method\":\"tools/call\","
                                + "\"params\":{\"arguments\":{\"limit\":1}}}"))
                .andReturn().getResponse();
        Assert.assertEquals(200, headerName.getStatus());
        Assert.assertFalse(json(headerName).path("result").path("isError").asBoolean(true));
    }

    private MockHttpServletResponse post(String body) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/api/hotspot/mcp")
                .header(HttpHeaders.HOST, "hotspot.test")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        return mapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
