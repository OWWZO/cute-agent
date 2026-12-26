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
import org.wwz.ai.application.hotspot.publication.HotspotReportQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotStoryQueryService;
import org.wwz.ai.application.hotspot.publication.HotspotTopicService;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryParticipantFace;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.trigger.http.hotspot.site.HotspotSiteController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

public class HotspotSiteContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private PublicOutletTestFixture fixture;
    private MockMvc mockMvc;
    private HotspotProperties properties;
    private HotspotTopicCatalog catalog;
    private HotspotSiteContent content;

    @Before
    public void setUp() {
        fixture = new PublicOutletTestFixture();
        properties = fixture.properties();
        Instant now = Instant.now();
        PublicItem first = fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "public",
                now.minus(Duration.ofHours(1)));
        PublicItem second = fixture.item("item-2", "Anthropic 更新模型", true, "public",
                now.minus(Duration.ofHours(2)));
        PublicItem third = fixture.item("item-3", "仅摘要条目", false, "summary-only",
                now.minus(Duration.ofHours(3)));
        PublicItem gone = fixture.item("item-4", "已撤回条目", false, "withdrawn",
                now.minus(Duration.ofHours(4)));
        fixture.addItem(first);
        fixture.addItem(second);
        fixture.addItem(third);
        fixture.addItem(gone);
        fixture.addDaily("2026-12-22", "今日头条", now);
        fixture.addPeriod(org.wwz.ai.types.hotspot.enums.ReportKind.WEEKLY, "2026-W52",
                "本周头条", now);
        var mainStory = fixture.addStory("story-1", "OpenAI 发布 GPT-5.2", List.of(first, second), "AI 综述");
        fixture.participantFaces.add(new StoryParticipantFace(mainStory.getId(), "source-1",
                "示例来源（编辑注）", "https://avatar.test/a.png"));
        var oldStory = fixture.addStory("story-2", "旧事件", List.of(third), "旧综述");
        fixture.mergeStory(oldStory.getId(), fixture.stories.values().stream()
                .filter(story -> "story-1".equals(story.getPublicId())).findFirst()
                .orElseThrow().getId());
        JSONObject entry = new JSONObject();
        entry.put("representativeItemId", "item-1");
        entry.put("storyPublicId", "story-1");
        entry.put("title", "OpenAI 发布 GPT-5.2");
        entry.put("heat", 88.6);
        entry.put("trend", "up");
        entry.put("trendPct", 12.5);
        entry.put("badges", List.of("rising"));
        entry.put("sourceCount", 2);
        entry.put("participantCount", 3);
        entry.put("sourceNames", List.of("示例来源", "第二来源"));
        entry.put("participants", List.of(JSONObject.parseObject(
                "{\"sourceId\":\"source-1\",\"name\":\"示例来源\",\"kind\":\"editorial\"}")));
        fixture.ranking = new HotRankingRecord(1, now, "rule-v1", List.of(entry), new JSONObject());

        catalog = new HotspotTopicCatalog(
                List.of(HotspotTopicCatalog.Group.builder()
                        .key("company").name("公司与模型").blurb("公司").build()),
                List.of(HotspotTopicCatalog.Topic.builder()
                        .slug("openai").name("OpenAI / ChatGPT").group("company")
                        .entityId("openai").definition("OpenAI 动态").build()));
        content = HotspotSiteContent.builder()
                .changelogVersion("2026-12-23T00:00")
                .releases(List.of(HotspotSiteContent.ChangelogRelease.builder()
                        .id("r1").date("2026-12-23").time("00:00").kind("公告")
                        .title("AI热点上线").body(List.of("公开阅读页上线")).build()))
                .build();
        mockMvc = buildMvc(new HotspotSearchService());
    }

    private MockMvc buildMvc(HotspotSearchService search) {
        HotspotSiteQueryService site = new HotspotSiteQueryService(
                fixture, search, properties, fixture.industry(), catalog, content);
        HotspotStoryQueryService stories = new HotspotStoryQueryService(
                fixture, properties, catalog);
        HotspotReportQueryService reports = new HotspotReportQueryService(fixture, properties, catalog);
        HotspotTopicService topics = new HotspotTopicService(fixture, catalog, properties);
        HotspotResponseCachePort cache = new PublicOutletTestFixture.InMemoryResponseCache();
        HotspotPublicResponder responder = new HotspotPublicResponder(cache, mapper);
        return MockMvcBuilders.standaloneSetup(new HotspotSiteController(
                site, stories, reports, topics, responder, properties)).build();
    }

    @Test
    public void metaTimelinePoolAndConditionalRequests() throws Exception {
        MockHttpServletResponse meta = get("/api/hotspot/site/meta");
        Assert.assertEquals(200, meta.getStatus());
        Assert.assertEquals("2026-12-23T00:00", json(meta).path("changelogVersion").asText());
        Assert.assertTrue(meta.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=60"));
        String etag = meta.getHeader(HttpHeaders.ETAG);
        Assert.assertTrue(etag.startsWith("W/\"site-meta-"));
        Assert.assertEquals("Accept-Encoding", meta.getHeader(HttpHeaders.VARY));
        MvcResult notModified = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/site/meta")
                        .header(HttpHeaders.IF_NONE_MATCH, etag)).andReturn();
        Assert.assertEquals(304, notModified.getResponse().getStatus());

        MockHttpServletResponse timeline = get("/api/hotspot/site/timeline?limit=10");
        Assert.assertEquals(200, timeline.getStatus());
        JsonNode timelineBody = json(timeline);
        Assert.assertEquals("all", timelineBody.path("filters").path("channel").asText());
        Assert.assertTrue(timelineBody.path("cards").size() >= 2);
        // AIHOT 首页热门条要求至少 3 条，夹具只有 1 条热点榜记录时不展示。
        Assert.assertEquals(0, timelineBody.path("hot").size());
        Assert.assertTrue(timelineBody.path("dayCounts").size() > 0);

        MockHttpServletResponse pool = get("/api/hotspot/site/pool?q=OpenAI&tab=relevance");
        JsonNode poolBody = json(pool);
        Assert.assertEquals("OpenAI", poolBody.path("filters").path("q").asText());
        Assert.assertEquals("relevance", poolBody.path("filters").path("tab").asText());
        Assert.assertEquals("item-1", poolBody.path("items").get(0).path("id").asText());

        MockHttpServletResponse ignored = get("/api/hotspot/site/pool?unknown=1");
        Assert.assertEquals(200, ignored.getStatus());

        // 分类（渠道）筛选必须真过滤：夹具条目全是 news，channel=x 应为 0 条。
        JsonNode allPool = json(get("/api/hotspot/site/pool"));
        JsonNode newsPool = json(get("/api/hotspot/site/pool?channel=news"));
        JsonNode xPool = json(get("/api/hotspot/site/pool?channel=x"));
        Assert.assertEquals("news", newsPool.path("filters").path("channel").asText());
        Assert.assertEquals(allPool.path("total").asInt(), newsPool.path("total").asInt());
        Assert.assertEquals(0, xPool.path("total").asInt());
        Assert.assertEquals(0, xPool.path("items").size());

        // 页面刷新按钮带 refresh=1：绕开服务端缓存，响应 no-store。
        MockHttpServletResponse refreshed = get("/api/hotspot/site/pool?channel=news&refresh=1");
        Assert.assertEquals(200, refreshed.getStatus());
        Assert.assertTrue(refreshed.getHeader(HttpHeaders.CACHE_CONTROL).contains("no-store"));
    }

    @Test
    public void hotStripsSourceNamesAndRendersParticipantFaces() throws Exception {
        JsonNode hot = json(get("/api/hotspot/site/hot"));
        JsonNode entry = hot.path("entries").get(0);
        Assert.assertEquals("示例来源", entry.path("sourceNames").get(0).asText());
        JsonNode participant = entry.path("participants").get(0);
        Assert.assertTrue(participant.path("iconUrl").asText()
                .contains("/api/hotspot/img-proxy"));
        Assert.assertTrue(participant.path("iconSrcSet").asText().contains(" 96w"));
    }

    @Test
    public void itemDetailMarkdownAndErrors() throws Exception {
        MockHttpServletResponse detail = get("/api/hotspot/site/items/item-1");
        Assert.assertEquals(200, detail.getStatus());
        JsonNode body = json(detail);
        Assert.assertEquals("item-1", body.path("id").asText());
        Assert.assertEquals("full", body.path("readingMode").asText());
        Assert.assertTrue(body.path("markdownAvailable").asBoolean());
        Assert.assertTrue(body.path("body").path("zh").asText().contains("正文"));
        Assert.assertEquals("2026-12-22", body.path("daily").path("key").asText());

        MockHttpServletResponse original = get("/api/hotspot/site/items/item-1/original");
        Assert.assertTrue(json(original).path("body").path("original").asText().contains("正文"));

        MockHttpServletResponse markdown = get("/api/hotspot/site/items/item-1/markdown");
        Assert.assertEquals(200, markdown.getStatus());
        Assert.assertTrue(markdown.getContentType().startsWith("text/markdown"));
        Assert.assertTrue(markdown.getHeader(HttpHeaders.CONTENT_DISPOSITION).startsWith("attachment;"));
        Assert.assertEquals("noindex", markdown.getHeader("X-Robots-Tag"));
        Assert.assertTrue(markdown.getContentAsString(StandardCharsets.UTF_8).startsWith("# "));

        Assert.assertEquals(404, get("/api/hotspot/site/items/no-such").getStatus());
        Assert.assertEquals(404, get("/api/hotspot/site/items/%20invalid").getStatus());
        MockHttpServletResponse gone = get("/api/hotspot/site/items/item-4");
        Assert.assertEquals(410, gone.getStatus());
        Assert.assertEquals("withdrawn", json(gone).path("code").asText());
        Assert.assertTrue(gone.getHeader(HttpHeaders.CACHE_CONTROL).contains("s-maxage=3600"));
        Assert.assertEquals(404, get("/api/hotspot/site/items/item-3/markdown").getStatus());
    }

    @Test
    public void storiesTopicsReportsAndNoStoreRoutes() throws Exception {
        MockHttpServletResponse stories = get("/api/hotspot/site/stories");
        Assert.assertEquals(200, stories.getStatus());
        Assert.assertEquals(1, json(stories).path("total").asInt());
        Assert.assertEquals(30, json(stories).path("pageSize").asInt());

        MockHttpServletResponse story = get("/api/hotspot/site/stories/story-1");
        Assert.assertEquals(200, story.getStatus());
        Assert.assertEquals("active", json(story).path("status").asText());
        Assert.assertTrue(json(story).path("timeline").size() >= 2);

        MockHttpServletResponse merged = get("/api/hotspot/site/stories/story-2");
        Assert.assertEquals(308, merged.getStatus());
        Assert.assertEquals("/api/hotspot/site/stories/story-1",
                merged.getHeader(HttpHeaders.LOCATION));

        MockHttpServletResponse followups = get("/api/hotspot/site/stories/story-1/followups");
        Assert.assertEquals("no-store", followups.getHeader(HttpHeaders.CACHE_CONTROL));

        MockHttpServletResponse topics = get("/api/hotspot/site/topics");
        Assert.assertEquals(200, topics.getStatus());
        Assert.assertEquals("openai", json(topics).path("topics").get(0).path("slug").asText());

        MockHttpServletResponse topic = get("/api/hotspot/site/topics/openai");
        Assert.assertEquals(200, topic.getStatus());
        Assert.assertEquals("公司与模型", json(topic).path("topic").path("groupName").asText());

        MockHttpServletResponse suggestions = get("/api/hotspot/site/search/suggestions");
        Assert.assertTrue(json(suggestions).path("hot").size() >= 1);

        MockHttpServletResponse index = get("/api/hotspot/site/reports/daily");
        Assert.assertEquals(200, index.getStatus());
        Assert.assertEquals("2026-12-22", json(index).path("items").get(0).path("key").asText());

        MockHttpServletResponse latest = get("/api/hotspot/site/reports/daily/latest-page");
        Assert.assertEquals(200, latest.getStatus());
        Assert.assertEquals("2026-12-22", json(latest).path("report").path("key").asText());

        MockHttpServletResponse report = get("/api/hotspot/site/reports/daily/2026-12-22");
        Assert.assertEquals(200, report.getStatus());
        Assert.assertTrue(json(report).path("sections").size() >= 1);
        Assert.assertTrue(json(report).path("highlights").get(0).path("available").asBoolean());

        Assert.assertEquals(404, get("/api/hotspot/site/reports/daily/2026-99-99").getStatus());
        Assert.assertEquals(404, get("/api/hotspot/site/reports/weekly/bad").getStatus());
    }

    @Test
    public void queryValidationMethodSemanticsAndAvailability() throws Exception {
        MockHttpServletResponse nul = get("/api/hotspot/site/pool?q=a%00b");
        Assert.assertEquals(400, nul.getStatus());
        Assert.assertEquals("invalid_request", json(nul).path("code").asText());
        Assert.assertTrue(nul.getContentType().startsWith("application/problem+json"));

        MvcResult options = mockMvc.perform(
                MockMvcRequestBuilders.options("/api/hotspot/site/pool")).andReturn();
        Assert.assertEquals(204, options.getResponse().getStatus());
        MvcResult post = mockMvc.perform(
                MockMvcRequestBuilders.post("/api/hotspot/site/pool")).andReturn();
        Assert.assertEquals(405, post.getResponse().getStatus());

        MockHttpServletResponse availability = get(
                "/api/hotspot/site/items/availability?ids=item-1,item-3,item-4,missing");
        Assert.assertEquals("no-store", availability.getHeader(HttpHeaders.CACHE_CONTROL));
        JsonNode body = json(availability);
        Assert.assertEquals("public", body.path("item-1").path("status").asText());
        Assert.assertEquals("summary-only", body.path("item-3").path("status").asText());
        Assert.assertEquals("unavailable", body.path("item-4").path("status").asText());
        Assert.assertEquals("unavailable", body.path("missing").path("status").asText());
    }

    @Test
    public void searchOverloadReturns503WhileBrowsingStaysAvailable() throws Exception {
        HotspotSearchService busy = new HotspotSearchService() {
            @Override
            public <T> T execute(Supplier<T> action) {
                throw new HotspotPublicException(HotspotPublicException.Code.SEARCH_BUSY,
                        "Search is busy; retry later.", 5);
            }
        };
        MockMvc busyMvc = buildMvc(busy);

        MockHttpServletResponse search = busyMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/site/pool?q=OpenAI&tab=relevance"))
                .andReturn().getResponse();
        Assert.assertEquals(503, search.getStatus());
        Assert.assertEquals("5", search.getHeader(HttpHeaders.RETRY_AFTER));
        Assert.assertEquals("no-store", search.getHeader(HttpHeaders.CACHE_CONTROL));
        Assert.assertEquals("temporarily_unavailable",
                mapper.readTree(search.getContentAsByteArray()).path("code").asText());

        MockHttpServletResponse browse = busyMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/site/pool?page=1"))
                .andReturn().getResponse();
        Assert.assertEquals(200, browse.getStatus());
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        return mapper.readTree(response.getContentAsByteArray());
    }
}
