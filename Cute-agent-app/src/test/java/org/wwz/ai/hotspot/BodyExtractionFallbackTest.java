package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.domain.hotspot.content.ExtractedContent;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.content.XArticleFetchPort;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.infrastructure.hotspot.content.BodyExtractor;
import org.wwz.ai.infrastructure.hotspot.content.XArticleParser;
import org.wwz.ai.infrastructure.hotspot.source.HotspotHttpClient;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class BodyExtractionFallbackTest {

    private static final String PROSE = "OpenAI 发布了新的模型与工具链，面向开发者提供更长的上下文窗口、"
            + "更稳定的工具调用能力和更完整的安全说明。官方表示该版本已经在接口中开放，"
            + "并给出了迁移建议与兼容性说明，现有应用无需修改调用方式即可升级使用。";

    private HttpServer server;
    private int port;

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void rscFallbackExtractsNextJsFlightProse() throws IOException {
        String flight = "0:T" + Integer.toHexString(PROSE.getBytes(StandardCharsets.UTF_8).length)
                + "," + PROSE + "\n"
                + "1:{\"type\":\"meta\"}\n";
        String html = "<html><head><title>RSC 标题</title></head><body>"
                + "<div id=\"__next\"></div>"
                + "<script>self.__next_f.push([1," + JSON.toJSONString(flight) + "])</script>"
                + "</body></html>";
        serve("/rsc", "text/html; charset=utf-8", html);

        BodyExtractor extractor = extractor();
        ExtractedContent content = extractor.fetch(url("/rsc"), sourceConfig());

        Assert.assertTrue(content.isOk());
        Assert.assertEquals("RSC 标题", content.getTitle());
        Assert.assertTrue(content.getBodyText().contains("OpenAI 发布了新的模型"));
        Assert.assertFalse(content.getBodyText().contains("__next_f"));
    }

    @Test
    public void jinaFallbackReadsMarkdownWhenDirectPageIsEmpty() throws IOException {
        serve("/empty", "text/html; charset=utf-8",
                "<html><head><title>空壳页面</title></head><body><div id=\"app\"></div></body></html>");
        String jinaBody = "Title: Jina 标题\nURL Source: " + url("/empty")
                + "\n\nMarkdown Content:\n# 正文标题\n\n" + PROSE;
        serve("/http://127.0.0.1:" + port + "/empty", "text/plain; charset=utf-8", jinaBody);
        String previousKey = System.getProperty("jina.api.key");
        String previousBase = System.getProperty("jina.base.url");
        System.setProperty("jina.api.key", "test-key");
        System.setProperty("jina.base.url", "http://127.0.0.1:" + port);
        try {
            BodyExtractor extractor = extractor();
            ExtractedContent content = extractor.fetch(url("/empty"), sourceConfig());
            Assert.assertTrue(content.isOk());
            Assert.assertEquals("Jina 标题", content.getTitle());
            Assert.assertTrue(content.getBodyText().contains("OpenAI 发布了新的模型"));
            Assert.assertTrue(content.getBodyHtml().contains("<h1>正文标题</h1>"));
        } finally {
            restore("jina.api.key", previousKey);
            restore("jina.base.url", previousBase);
        }
    }

    @Test
    public void xArticleParserBuildsReadableTextAndHtml() {
        JSONObject article = JSON.parseObject("""
                {
                  "title": "长文标题",
                  "cover_url": "https://pbs.twimg.com/cover.jpg",
                  "media_entities": [{"media_id": "m1", "media_info": {
                    "original_img_url": "https://pbs.twimg.com/a.jpg",
                    "original_img_width": 800, "original_img_height": 600}}],
                  "content_state": {
                    "blocks": [
                      {"type": "header-one", "text": "一级标题"},
                      {"type": "unstyled", "text": "这是正文第一段，包含强调与链接。",
                       "inlineStyleRanges": [{"style": "Bold", "offset": 0, "length": 4}],
                       "entityRanges": [{"key": 0, "offset": 9, "length": 2}]},
                      {"type": "blockquote", "text": "引用一句"},
                      {"type": "unordered-list-item", "text": "要点一"},
                      {"type": "unordered-list-item", "text": "要点二"},
                      {"type": "atomic", "text": "", "entityRanges": [{"key": 1, "offset": 0, "length": 1}]}
                    ],
                    "entityMap": [
                      {"key": "0", "value": {"type": "LINK", "data": {"url": "https://example.com"}}},
                      {"key": "1", "value": {"type": "MEDIA", "data": {"mediaItems": [{"mediaId": "m1"}]}}}
                    ]
                  }
                }
                """);
        var parsed = XArticleParser.parse(article);
        Assert.assertTrue(parsed.isPresent());
        Assert.assertEquals("长文标题", parsed.get().title());
        Assert.assertTrue(parsed.get().text().startsWith("# 一级标题"));
        Assert.assertTrue(parsed.get().text().contains("- 要点一"));
        Assert.assertTrue(parsed.get().html().contains("<h2>一级标题</h2>"));
        Assert.assertTrue(parsed.get().html().contains("<strong>这是正文</strong>"));
        Assert.assertTrue(parsed.get().html().contains("<a href=\"https://example.com\">"));
        Assert.assertTrue(parsed.get().html().contains("<blockquote>"));
        Assert.assertTrue(parsed.get().html().contains("<img src=\"https://pbs.twimg.com/a.jpg\""));
    }

    @Test
    public void xArticleExtractionRevisesBodyAndTitle() {
        HotspotContentRepository content = Mockito.mock(HotspotContentRepository.class);
        HotspotSourceRepository sources = Mockito.mock(HotspotSourceRepository.class);
        HotspotJobQueuePort queue = Mockito.mock(HotspotJobQueuePort.class);
        JSONObject xPost = new JSONObject();
        xPost.put("tweetId", "123");
        xPost.put("text", "https://x.com/i/article/999");
        Article article = Article.builder()
                .id("a1").sourceId("s1").url("https://x.com/i/status/123")
                .title("https://x.com/i/article/999")
                .bodyText("https://x.com/i/article/999")
                .bodyStatus(BodyStatus.PENDING)
                .xPost(xPost)
                .revision(1)
                .contentHash("old-hash")
                .build();
        Mockito.when(content.findArticleById("a1")).thenReturn(Optional.of(article));
        Mockito.when(sources.findById("s1")).thenReturn(Optional.of(Source.builder()
                .id("s1").kind(SourceKind.X_SEARCH).tier(Tier.T1)
                .participationMode(org.wwz.ai.types.hotspot.enums.ParticipationMode.EDITORIAL)
                .build()));
        XArticleFetchPort xArticle = (tweetId, articleId) -> Optional.of(
                new XArticleFetchPort.XArticle("长文标题", "长文正文内容。", "<p>长文正文内容。</p>"));
        HotspotArticleUpsertService service = new HotspotArticleUpsertService(
                content, sources, queue, (url, config) -> null, xArticle);

        service.extractBody("a1");

        ArgumentCaptor<Article> captor = ArgumentCaptor.forClass(Article.class);
        Mockito.verify(content).updateArticle(captor.capture());
        Article updated = captor.getValue();
        Assert.assertEquals("长文标题", updated.getTitle());
        Assert.assertEquals(BodyStatus.OK, updated.getBodyStatus());
        Assert.assertEquals(2, updated.getRevision());
        Assert.assertTrue(updated.getBodyText().contains("# 长文标题"));
        Assert.assertNotNull(updated.getXArticle());
        Mockito.verify(content).insertArticleRevision(
                Mockito.eq("a1"), Mockito.eq(2), Mockito.anyString(),
                Mockito.eq("长文标题"), Mockito.anyString(), Mockito.any());
        Mockito.verify(queue).enqueue(Mockito.anyString(), Mockito.anyString(),
                Mockito.any(), Mockito.anyInt(), Mockito.anyInt(), Mockito.any());
    }

    @Test
    public void xArticleMissingMarksBodyUnconfirmed() {
        HotspotContentRepository content = Mockito.mock(HotspotContentRepository.class);
        HotspotSourceRepository sources = Mockito.mock(HotspotSourceRepository.class);
        HotspotJobQueuePort queue = Mockito.mock(HotspotJobQueuePort.class);
        JSONObject xPost = new JSONObject();
        xPost.put("tweetId", "123");
        Article article = Article.builder()
                .id("a1").sourceId("s1").url("https://x.com/i/status/123")
                .title("post").bodyText("post").bodyStatus(BodyStatus.PENDING)
                .xPost(xPost).revision(1).contentHash("hash")
                .build();
        Mockito.when(content.findArticleById("a1")).thenReturn(Optional.of(article));
        Mockito.when(sources.findById("s1")).thenReturn(Optional.of(Source.builder()
                .id("s1").kind(SourceKind.X_SEARCH).tier(Tier.T1)
                .participationMode(org.wwz.ai.types.hotspot.enums.ParticipationMode.EDITORIAL)
                .build()));
        HotspotArticleUpsertService service = new HotspotArticleUpsertService(
                content, sources, queue, (url, config) -> null, (tweetId, articleId) -> Optional.empty());

        service.extractBody("a1");

        ArgumentCaptor<Article> captor = ArgumentCaptor.forClass(Article.class);
        Mockito.verify(content).updateArticle(captor.capture());
        Assert.assertEquals(BodyStatus.UNCONFIRMED, captor.getValue().getBodyStatus());
    }

    private BodyExtractor extractor() {
        HotspotProperties properties = new HotspotProperties();
        properties.getFetch().setPrivateHosts(new ArrayList<>(List.of("127.0.0.1")));
        return new BodyExtractor(new HotspotHttpClient(properties));
    }

    private Object sourceConfig() {
        return Map.of("_aihot", Map.of("privateHosts", List.of("127.0.0.1")));
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private void serve(String path, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext(path, exchange -> {
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
