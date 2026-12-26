package org.wwz.ai.trigger.http.hotspot;

import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.application.hotspot.publication.HotspotV1QueryService;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.trigger.http.hotspot.publicapi.HotspotV1Controller;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public class HotspotPublicApiContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private PublicOutletTestFixture fixture;
    private MockMvc mockMvc;
    private HotspotSelectedSyncService selected;

    @Before
    public void setUp() {
        fixture = new PublicOutletTestFixture();
        Instant now = Instant.now();
        PublicItem first = fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "public",
                now.minus(Duration.ofHours(1)));
        PublicItem second = fixture.item("item-2", "Anthropic 更新模型", true, "public",
                now.minus(Duration.ofHours(2)));
        PublicItem third = fixture.item("item-3", "论文新进展", false, "summary-only",
                now.minus(Duration.ofHours(3)));
        fixture.addItem(first);
        fixture.addItem(second);
        fixture.addItem(third);
        fixture.addDaily("2026-12-22", "今日头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.WEEKLY, "2026-W52",
                "本周头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.MONTHLY, "2026-12",
                "本月头条", now);
        fixture.addStory("story-1", "OpenAI 发布 GPT-5.2", List.of(first, second), "AI 综述");
        var oldStory = fixture.addStory("story-2", "旧事件", List.of(third), "旧综述");
        fixture.mergeStory(oldStory.getId(), fixture.stories.values().stream()
                .filter(story -> "story-1".equals(story.getPublicId())).findFirst()
                .orElseThrow().getId());
        JSONObject entry = new JSONObject();
        entry.put("representativeItemId", "item-1");
        entry.put("storyPublicId", "story-1");
        entry.put("sourceCount", 2);
        entry.put("signalCount", 1);
        entry.put("participantCount", 3);
        entry.put("sourceNames", List.of("示例来源（编辑注）", "第二来源"));
        fixture.ranking = new HotRankingRecord(1, now, "rule-v1", List.of(entry), new JSONObject());

        selected = new HotspotSelectedSyncService(fixture,
                fixture.properties());
        selected.sync("item-1");
        selected.sync("item-2");

        HotspotV1QueryService query = new HotspotV1QueryService(fixture,
                new HotspotSearchService(), fixture.properties(), fixture.industry());
        HotspotResponseCachePort cache = new PublicOutletTestFixture.InMemoryResponseCache();
        HotspotPublicResponder responder = new HotspotPublicResponder(cache, mapper);
        HotspotV1Controller controller = new HotspotV1Controller(query, selected, responder);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    public void itemsReturnContractFieldsSortingAndCursor() throws Exception {
        MockHttpServletResponse first = get("/api/hotspot/v1/items?limit=1");
        Assert.assertEquals(200, first.getStatus());
        Assert.assertTrue(first.getHeader(HttpHeaders.ETAG).startsWith("W/\"v1-items-"));
        Assert.assertTrue(first.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=60"));
        Assert.assertTrue(first.getHeader(HttpHeaders.CACHE_CONTROL).contains("must-revalidate"));
        Assert.assertEquals("*", first.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        Assert.assertEquals("Accept-Encoding", first.getHeader(HttpHeaders.VARY));
        JsonNode body = json(first);
        Assert.assertEquals(1, body.path("schemaVersion").asInt());
        Assert.assertEquals("selected", body.path("query").path("mode").asText());
        Assert.assertEquals("7d", body.path("query").path("window").asText());
        Assert.assertEquals("timelineDesc", body.path("query").path("ordering").asText());
        Assert.assertEquals(1, body.path("items").size());
        JsonNode item = body.path("items").get(0);
        Assert.assertEquals("item-1", item.path("id").asText());
        Assert.assertEquals("https://hotspot.test/hotspot/items/item-1",
                item.path("links").path("aihot").asText());
        Assert.assertTrue(item.path("selected").asBoolean());
        Assert.assertTrue(body.path("page").path("hasMore").asBoolean());
        String cursor = body.path("page").path("nextCursor").asText();
        Assert.assertFalse(cursor.isBlank());

        MockHttpServletResponse second = get("/api/hotspot/v1/items?limit=1&cursor=" + cursor);
        Assert.assertEquals("item-2", json(second).path("items").get(0).path("id").asText());

        MockHttpServletResponse badCursor = get("/api/hotspot/v1/items?limit=1&cursor=bad");
        Assert.assertEquals(400, badCursor.getStatus());
        Assert.assertEquals("invalid_cursor", json(badCursor).path("code").asText());
        Assert.assertTrue(badCursor.getContentType().startsWith("application/problem+json"));

        MockHttpServletResponse unknown = get("/api/hotspot/v1/items?unknown=1");
        Assert.assertEquals(400, unknown.getStatus());
        Assert.assertEquals("invalid_request", json(unknown).path("code").asText());

        MockHttpServletResponse shortQuery = get("/api/hotspot/v1/items?q=x");
        Assert.assertEquals(400, shortQuery.getStatus());
        Assert.assertEquals("invalid_request", json(shortQuery).path("code").asText());
    }

    @Test
    public void conditionalRequestsAndMethodSemantics() throws Exception {
        MockHttpServletResponse first = get("/api/hotspot/v1/items");
        String etag = first.getHeader(HttpHeaders.ETAG);
        MvcResult conditional = mockMvc.perform(MockMvcRequestBuilders.get("/api/hotspot/v1/items")
                .header(HttpHeaders.IF_NONE_MATCH, etag)).andReturn();
        Assert.assertEquals(304, conditional.getResponse().getStatus());
        Assert.assertEquals("", conditional.getResponse().getContentAsString());
        Assert.assertEquals(etag, conditional.getResponse().getHeader(HttpHeaders.ETAG));

        MvcResult options = mockMvc.perform(MockMvcRequestBuilders.options("/api/hotspot/v1/items"))
                .andReturn();
        Assert.assertEquals(204, options.getResponse().getStatus());
        Assert.assertTrue(options.getResponse().getHeader(HttpHeaders.ALLOW)
                .contains("GET, HEAD, OPTIONS"));
        Assert.assertTrue(options.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)
                .contains("max-age=86400"));

        MvcResult post = mockMvc.perform(MockMvcRequestBuilders.post("/api/hotspot/v1/items"))
                .andReturn();
        Assert.assertEquals(405, post.getResponse().getStatus());
        JsonNode problem = mapper.readTree(post.getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        Assert.assertEquals("method_not_allowed", problem.path("code").asText());
        Assert.assertEquals("GET, HEAD, OPTIONS",
                post.getResponse().getHeader(HttpHeaders.ALLOW));

        MvcResult head = mockMvc.perform(MockMvcRequestBuilders.head("/api/hotspot/v1/items"))
                .andReturn();
        Assert.assertEquals(200, head.getResponse().getStatus());
        Assert.assertEquals("", head.getResponse().getContentAsString());
    }

    @Test
    public void hotTopicsStoriesAndReports() throws Exception {
        JsonNode hot = json(get("/api/hotspot/v1/hot-topics"));
        Assert.assertEquals(1, hot.path("count").asInt());
        JsonNode topic = hot.path("items").get(0);
        Assert.assertEquals(1, topic.path("rank").asInt());
        Assert.assertEquals("story-1", topic.path("storyPublicId").asText());
        Assert.assertEquals("示例来源（编辑注）",
                topic.path("sourceNames").get(0).asText());
        Assert.assertFalse(topic.has("heat"));

        JsonNode story = json(get("/api/hotspot/v1/stories/story-1"));
        Assert.assertEquals("story-1", story.path("story").path("publicId").asText());
        Assert.assertEquals(2, story.path("story").path("reports").size());
        Assert.assertEquals("AI 综述", story.path("story").path("digest").asText());

        MockHttpServletResponse merged = get("/api/hotspot/v1/stories/story-2");
        Assert.assertEquals(308, merged.getStatus());
        Assert.assertEquals("/api/hotspot/v1/stories/story-1",
                merged.getHeader(HttpHeaders.LOCATION));

        Assert.assertEquals(404, get("/api/hotspot/v1/stories/nope").getStatus());

        JsonNode dailies = json(get("/api/hotspot/v1/dailies"));
        Assert.assertEquals(1, dailies.path("count").asInt());
        JsonNode latestDaily = json(get("/api/hotspot/v1/dailies/latest"));
        Assert.assertEquals("2026-12-22", latestDaily.path("report").path("date").asText());
        Assert.assertEquals(404, get("/api/hotspot/v1/dailies/2026-12-21").getStatus());
        Assert.assertEquals(400, get("/api/hotspot/v1/dailies/not-a-date").getStatus());

        JsonNode weekly = json(get("/api/hotspot/v1/weeklies/latest"));
        Assert.assertEquals("2026-W52", weekly.path("report").path("week").asText());
        JsonNode monthly = json(get("/api/hotspot/v1/monthlies/latest"));
        Assert.assertEquals("2026-12", monthly.path("report").path("month").asText());
    }

    @Test
    public void dailyHighlightsExcludeLeadAndLimitToThree() throws Exception {
        Instant now = Instant.now();
        for (int index = 4; index <= 6; index++) {
            fixture.addItem(fixture.item("item-" + index, "补充条目 " + index, true, "public",
                    now.minus(Duration.ofHours(index))));
        }
        JSONObject content = new JSONObject();
        content.put("date", "2026-12-23");
        JSONObject lead = new JSONObject();
        lead.put("title", "今日头条");
        lead.put("leadParagraph", "导语");
        content.put("lead", lead);
        content.put("leadItemId", "item-1");
        JSONObject section = new JSONObject();
        section.put("label", "模型与产品");
        List<JSONObject> entries = new java.util.ArrayList<>();
        for (int index : List.of(1, 2, 4, 5, 6)) {
            JSONObject entry = new JSONObject();
            entry.put("itemId", "item-" + index);
            entry.put("title", "条目 " + index);
            entries.add(entry);
        }
        section.put("items", entries);
        content.put("sections", List.of(section));
        content.put("highlights", List.of("item-1", "item-2", "item-4", "item-5", "item-6"));
        content.put("flashes", List.of());
        fixture.reports.add(Report.builder()
                .id(99L)
                .kind(ReportKind.DAILY)
                .key("2026-12-23")
                .content(content)
                .generatedAt(now)
                .revision(1)
                .build());

        JsonNode daily = json(get("/api/hotspot/v1/dailies/2026-12-23"));
        JsonNode highlights = daily.path("report").path("highlights");
        Assert.assertEquals(3, highlights.size());
        Assert.assertEquals("item-2", highlights.get(0).path("id").asText());
        Assert.assertEquals("item-5", highlights.get(2).path("id").asText());
    }

    @Test
    public void selectedSnapshotAndChanges() throws Exception {
        JsonNode snapshot = json(get("/api/hotspot/v1/selected/snapshot"));
        Assert.assertEquals(2, snapshot.path("count").asInt());
        Assert.assertEquals("default", snapshot.path("fields").asText());
        String cursor = snapshot.path("cursor").asText();
        Assert.assertFalse(cursor.isBlank());
        Assert.assertTrue(snapshot.has("asOf"));

        PublicItem fourth = fixture.item("item-4", "新入选的精选", true, "public",
                Instant.now().minusSeconds(30));
        fixture.addItem(fourth);
        selected.sync("item-4");

        MockHttpServletResponse missing = get("/api/hotspot/v1/selected/changes");
        Assert.assertEquals(409, missing.getStatus());
        Assert.assertEquals("snapshot_required", json(missing).path("code").asText());

        JsonNode changes = json(get("/api/hotspot/v1/selected/changes?cursor="
                + java.net.URLEncoder.encode(cursor, StandardCharsets.UTF_8) + "&limit=100"));
        Assert.assertEquals(1, changes.path("count").asInt());
        Assert.assertEquals("upsert", changes.path("changes").get(0).path("op").asText());
        Assert.assertEquals("item-4",
                changes.path("changes").get(0).path("item").path("id").asText());

        Assert.assertEquals(409,
                get("/api/hotspot/v1/selected/snapshot?page=bad").getStatus());
        Assert.assertEquals(400,
                get("/api/hotspot/v1/selected/snapshot?fields=bad").getStatus());
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        return mapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
