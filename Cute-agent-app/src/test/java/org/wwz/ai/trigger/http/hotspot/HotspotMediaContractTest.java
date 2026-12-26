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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.wwz.ai.application.hotspot.support.HotspotTime;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.HotRankingRecord;
import org.wwz.ai.infrastructure.hotspot.media.ImageProxyService;
import org.wwz.ai.infrastructure.hotspot.media.OgImageRenderer;
import org.wwz.ai.trigger.http.hotspot.media.HotspotImageProxyController;
import org.wwz.ai.trigger.http.hotspot.media.HotspotOgController;
import org.wwz.ai.trigger.http.hotspot.support.HotspotPublicResponder;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class HotspotMediaContractTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private PublicOutletTestFixture fixture;
    private MockMvc mockMvc;
    private Set<String> revoked;
    private byte[] png;
    private String secret;

    @Before
    public void setUp() throws Exception {
        System.setProperty("java.awt.headless", "true");
        fixture = new PublicOutletTestFixture();
        Instant now = Instant.now();
        fixture.addItem(fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "public",
                now.minus(Duration.ofHours(1))));
        fixture.addItem(fixture.item("item-2", "Anthropic 更新模型", true, "public",
                now.minus(Duration.ofHours(2))));
        fixture.addDaily("2026-12-22", "今日头条", now);
        fixture.addStory("story-1", "OpenAI 发布 GPT-5.2",
                List.copyOf(fixture.items), "AI 综述");
        var oldStory = fixture.addStory("story-2", "旧事件", List.of(fixture.items.get(0)), "旧综述");
        fixture.mergeStory(oldStory.getId(), fixture.stories.values().stream()
                .filter(story -> "story-1".equals(story.getPublicId())).findFirst()
                .orElseThrow().getId());

        var props = fixture.properties();
        Path cacheDir = Path.of("target", "hotspot-media-test-" + UUID.randomUUID());
        props.getMedia().setCacheDir(cacheDir.toString());
        props.getMedia().setSignSecret("media-test-secret");
        secret = "media-test-secret";
        revoked = ConcurrentHashMap.newKeySet();
        png = png(800, 600);

        ImageProxyService.UpstreamFetcher fetcher = url -> {
            if (url.contains("/broken")) {
                throw new java.io.IOException("upstream down");
            }
            if (url.contains("/text")) {
                return new ImageProxyService.FetchedMedia("not an image".getBytes(StandardCharsets.UTF_8),
                        "text/plain");
            }
            return new ImageProxyService.FetchedMedia(png, "image/png");
        };
        HotspotMediaRepository mediaRepository = (hash, at) -> revoked.contains(hash);
        ImageProxyService imageProxy = new ImageProxyService(props, mediaRepository, fetcher);
        OgImageRenderer ogRenderer = new OgImageRenderer(props);
        HotspotPublicResponder responder = new HotspotPublicResponder(null, mapper);

        mockMvc = MockMvcBuilders.standaloneSetup(
                new HotspotImageProxyController(imageProxy, responder),
                new HotspotOgController(fixture, ogRenderer, props, fixture.industry())).build();
    }

    @Test
    public void signedImageProxyValidatesRevocationAndRange() throws Exception {
        String url = "https://img.test/photo.png";
        long exp = Instant.now().plus(Duration.ofHours(1)).getEpochSecond();
        String fullSig = ImageProxyService.sign(secret, url, "thumb", String.valueOf(exp));
        String sig = fullSig.substring(0, 16);
        String query = "/api/hotspot/img-proxy?u=" + url + "&mode=thumb&exp=" + exp + "&sig=" + sig;

        MockHttpServletResponse ok = get(query);
        Assert.assertEquals(200, ok.getStatus());
        Assert.assertEquals("image/png", ok.getContentType());
        Assert.assertEquals("valid", ok.getHeader("X-Img-Proxy-Sig"));
        Assert.assertEquals("nosniff", ok.getHeader("X-Content-Type-Options"));
        Assert.assertTrue(ok.getHeader("Content-Security-Policy").contains("default-src 'none'"));
        Assert.assertTrue(ok.getHeader(HttpHeaders.CACHE_CONTROL).contains("public, max-age="));
        Assert.assertNotNull(ok.getHeader(HttpHeaders.ETAG));
        BufferedImage scaled = ImageIO.read(new ByteArrayInputStream(ok.getContentAsByteArray()));
        Assert.assertEquals(720, scaled.getWidth());

        org.springframework.test.web.servlet.MvcResult cached = mockMvc.perform(
                MockMvcRequestBuilders.get(query)
                        .header(HttpHeaders.IF_NONE_MATCH, ok.getHeader(HttpHeaders.ETAG)))
                .andReturn();
        Assert.assertEquals(304, cached.getResponse().getStatus());
        Assert.assertEquals("", cached.getResponse().getContentAsString());

        MockHttpServletResponse range = mockMvc.perform(MockMvcRequestBuilders.get(query)
                .header(HttpHeaders.RANGE, "bytes=0-3")).andReturn().getResponse();
        Assert.assertEquals(206, range.getStatus());
        Assert.assertEquals("bytes", range.getHeader(HttpHeaders.ACCEPT_RANGES));
        Assert.assertTrue(range.getHeader(HttpHeaders.CONTENT_RANGE).startsWith("bytes 0-3/"));
        Assert.assertEquals(4, range.getContentAsByteArray().length);

        MockHttpServletResponse duplicate = get(query + "&u=" + url);
        Assert.assertEquals(400, duplicate.getStatus());
        Assert.assertEquals("invalid", duplicate.getHeader("X-Img-Proxy-Sig"));

        MockHttpServletResponse badSig = get("/api/hotspot/img-proxy?u="
                + url
                + "&mode=thumb&exp=" + exp + "&sig=0000000000000000");
        Assert.assertEquals(403, badSig.getStatus());
        Assert.assertEquals("invalid", badSig.getHeader("X-Img-Proxy-Sig"));

        long past = Instant.now().minusSeconds(1).getEpochSecond();
        String pastSig = ImageProxyService.sign(secret, url, "thumb", String.valueOf(past))
                .substring(0, 16);
        MockHttpServletResponse expired = get("/api/hotspot/img-proxy?u="
                + url
                + "&mode=thumb&exp=" + past + "&sig=" + pastSig);
        Assert.assertEquals(403, expired.getStatus());
        Assert.assertEquals("expired", expired.getHeader("X-Img-Proxy-Sig"));
        Assert.assertTrue(expired.getHeader(HttpHeaders.CACHE_CONTROL).contains("max-age=300"));

        String hash = ImageProxyService.mediaHash(url);
        revoked.add(hash);
        MockHttpServletResponse gone = get(query);
        Assert.assertEquals(410, gone.getStatus());
        Assert.assertEquals("revoked", gone.getHeader("X-Img-Proxy-Sig"));
        Assert.assertEquals("no-store", gone.getHeader(HttpHeaders.CACHE_CONTROL));
    }

    @Test
    public void imageProxyRejectsUnsupportedOrBrokenUpstream() throws Exception {
        long exp = Instant.now().plus(Duration.ofHours(1)).getEpochSecond();
        String textUrl = "https://img.test/text";
        String textSig = ImageProxyService.sign(secret, textUrl, "thumb", String.valueOf(exp))
                .substring(0, 16);
        MockHttpServletResponse unsupported = get("/api/hotspot/img-proxy?u="
                + textUrl
                + "&mode=thumb&exp=" + exp + "&sig=" + textSig);
        Assert.assertEquals(415, unsupported.getStatus());

        String brokenUrl = "https://img.test/broken";
        String brokenSig = ImageProxyService.sign(secret, brokenUrl, "thumb", String.valueOf(exp))
                .substring(0, 16);
        MockHttpServletResponse broken = get("/api/hotspot/img-proxy?u="
                + brokenUrl
                + "&mode=thumb&exp=" + exp + "&sig=" + brokenSig);
        Assert.assertEquals(502, broken.getStatus());
        Assert.assertEquals("valid", broken.getHeader("X-Img-Proxy-Sig"));
    }

    @Test
    public void ogRendersPublicContentWithStrongEtagAndCache() throws Exception {
        MockHttpServletResponse item = get("/api/hotspot/og/items/item-1.png");
        Assert.assertEquals(200, item.getStatus());
        Assert.assertEquals("image/png", item.getContentType());
        Assert.assertTrue(item.getHeader(HttpHeaders.ETAG).startsWith("\""));
        Assert.assertEquals("public, max-age=300, s-maxage=3600, must-revalidate",
                item.getHeader(HttpHeaders.CACHE_CONTROL));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(item.getContentAsByteArray()));
        Assert.assertEquals(1200, decoded.getWidth());
        Assert.assertEquals(630, decoded.getHeight());

        org.springframework.test.web.servlet.MvcResult cached = mockMvc.perform(
                MockMvcRequestBuilders.get("/api/hotspot/og/items/item-1.png")
                        .header(HttpHeaders.IF_NONE_MATCH, item.getHeader(HttpHeaders.ETAG)))
                .andReturn();
        Assert.assertEquals(304, cached.getResponse().getStatus());

        MockHttpServletResponse poster = get("/api/hotspot/og/posters/item-1.png");
        Assert.assertEquals(200, poster.getStatus());
        BufferedImage posterImage = ImageIO.read(new ByteArrayInputStream(
                poster.getContentAsByteArray()));
        Assert.assertEquals(1080, posterImage.getWidth());
        Assert.assertEquals(1440, posterImage.getHeight());

        MockHttpServletResponse site = get("/api/hotspot/og/site.png");
        Assert.assertEquals("public, max-age=86400",
                site.getHeader(HttpHeaders.CACHE_CONTROL));

        MockHttpServletResponse report = get("/api/hotspot/og/reports/daily/2026-12-22.png");
        Assert.assertEquals(200, report.getStatus());
        MockHttpServletResponse topic = get("/api/hotspot/og/topics/ai-models.png");
        Assert.assertEquals(200, topic.getStatus());
        Assert.assertEquals(404, get("/api/hotspot/og/topics/unknown.png").getStatus());

        MockHttpServletResponse story = get("/api/hotspot/og/stories/story-1.png");
        Assert.assertEquals(200, story.getStatus());
        MockHttpServletResponse merged = get("/api/hotspot/og/stories/story-2.png");
        Assert.assertEquals(308, merged.getStatus());
        Assert.assertEquals("/api/hotspot/og/stories/story-1.png",
                merged.getHeader(HttpHeaders.LOCATION));

        MockHttpServletResponse missing = get("/api/hotspot/og/items/nope.png");
        Assert.assertEquals(404, missing.getStatus());
        Assert.assertEquals("public, max-age=300",
                missing.getHeader(HttpHeaders.CACHE_CONTROL));

        fixture.addItem(fixture.item("item-1", "OpenAI 发布 GPT-5.2", true, "withdrawn",
                Instant.now().minus(Duration.ofHours(1))));
        fixture.items.removeIf(row -> row.getArticleId().equals("item-1")
                && "public".equals(row.getVisibility()));
        Assert.assertEquals(404, get("/api/hotspot/og/items/item-1.png").getStatus());
    }

    private MockHttpServletResponse get(String url) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.get(url)).andReturn().getResponse();
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.BLUE);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
