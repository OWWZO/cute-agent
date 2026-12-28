package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public class SourceAdaptersTest {

    private HttpServer server;
    private int port;

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/feed.xml", exchange -> {
            if ("\"v1\"".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                exchange.getResponseHeaders().add("ETag", "\"v1\"");
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            String xml = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <rss version="2.0"><channel><title>Test</title>
                    <item>
                      <title>OpenAI 发布新模型</title>
                      <link>http://127.0.0.1:%d/article/1</link>
                      <pubDate>Sun, 20 Dec 2026 08:00:00 GMT</pubDate>
                      <description>模型摘要</description>
                    </item>
                    </channel></rss>
                    """.formatted(port);
            respond(exchange, 200, "application/rss+xml", xml, "\"v1\"");
        });
        server.createContext("/list.html", exchange -> {
            String html = """
                    <html><body>
                    <div class="item">
                      <a href="/article/2">产品更新发布</a>
                      <time datetime="2026-12-20T08:00:00Z">2026-12-20</time>
                    </div>
                    <a href="/page/2">下一页</a>
                    </body></html>
                    """;
            respond(exchange, 200, "text/html", html, null);
        });
        server.createContext("/api.json", exchange -> {
            String json = """
                    {"data":{"items":[{"id":"x1","title":"论文发布","url":"http://127.0.0.1:%d/article/3",
                    "summary":"论文摘要内容","published_at":"2026-12-20T08:00:00Z"}]}}
                    """.formatted(port);
            respond(exchange, 200, "application/json", json, null);
        });
        server.createContext("/mp", exchange -> {
            String html = """
                    <html><script>
                    var msgList = '{"list":[{"comm_msg_info":{"datetime":1766217600},
                    "app_msg_ext_info":{"title":"公众号文章标题","content_url":"https://mp.weixin.qq.com/s/abc",
                    "digest":"公众号摘要"}}]}';
                    </script></html>
                    """;
            respond(exchange, 200, "text/html", html, null);
        });
        server.start();
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void rssAdapterParsesFeedAndHonorsConditionalRequest() {
        HotspotHttpClient client = clientWithWhitelist();
        Source source = source("rss-1", SourceKind.RSS, config(
                "feedUrl", url("/feed.xml"),
                "_aihot", config("privateHosts", new JSONArray(List.of("127.0.0.1")))));
        RssSourceAdapter adapter = new RssSourceAdapter(client);
        SourceFetchResult result = adapter.fetch(source, false);
        Assert.assertEquals(1, result.getCandidates().size());
        Assert.assertEquals("OpenAI 发布新模型", result.getCandidates().get(0).getTitle());
        Assert.assertTrue(result.getCandidates().get(0).getUrl().endsWith("/article/1"));
        Assert.assertNotNull(result.getCursor());

        Source withCursor = source("rss-1", SourceKind.RSS, config(
                "feedUrl", url("/feed.xml"),
                "_aihot", config("privateHosts", new JSONArray(List.of("127.0.0.1")))));
        withCursor = copy(withCursor).cursor(result.getCursor()).build();
        SourceFetchResult cached = adapter.fetch(withCursor, false);
        Assert.assertTrue(cached.isNotModified());
        Assert.assertTrue(cached.getCandidates().isEmpty());
    }

    @Test
    public void webListAdapterExtractsItemsAndSkipsNavigation() {
        WebListSourceAdapter adapter = new WebListSourceAdapter(clientWithWhitelist());
        Source source = source("web-1", SourceKind.WEB_LIST, config(
                "url", url("/list.html"),
                "itemSelector", "div.item",
                "linkSelector", "a[href]",
                "titleSelector", "a",
                "publishedAtSelector", "time"));
        SourceFetchResult result = adapter.fetch(source, false);
        Assert.assertEquals(1, result.getCandidates().size());
        Assert.assertEquals("产品更新发布", result.getCandidates().get(0).getTitle());
        Assert.assertTrue(result.getCandidates().get(0).getUrl().endsWith("/article/2"));
        Assert.assertNotNull(result.getCandidates().get(0).getPublishedAt());
    }

    @Test
    public void jsonListAdapterShapesFieldsAndBody() {
        JsonListSourceAdapter adapter = new JsonListSourceAdapter(clientWithWhitelist());
        Source source = source("json-1", SourceKind.JSON_LIST, config(
                "url", url("/api.json"),
                "itemsPath", "data.items",
                "publishedAtPath", "published_at",
                "summaryIsBody", true));
        SourceFetchResult result = adapter.fetch(source, false);
        Assert.assertEquals(1, result.getCandidates().size());
        Assert.assertEquals("论文发布", result.getCandidates().get(0).getTitle());
        Assert.assertEquals("论文摘要内容", result.getCandidates().get(0).getBodyText());
    }

    @Test
    public void mpAccountAdapterParsesMessageList() {
        MpAccountSourceAdapter adapter = new MpAccountSourceAdapter(
                clientWithWhitelist(), url(""));
        Source source = source("mp-1", SourceKind.MP_ACCOUNT, config("wxid", "MzA1MjM0"));
        SourceFetchResult result = adapter.fetch(source, false);
        Assert.assertEquals(1, result.getCandidates().size());
        Assert.assertEquals("公众号文章标题", result.getCandidates().get(0).getTitle());
    }

    @Test
    public void xSearchAdapterGoesThroughPaidCallPort() {
        String previous = System.getProperty("socialdata.api.key");
        System.setProperty("socialdata.api.key", "unit-test-key");
        try {
            AtomicReference<HotspotPaidCallPort.PaidCallRequest> captured = new AtomicReference<>();
            HotspotPaidCallPort paid = (request, call) -> {
                captured.set(request);
                return HotspotPaidCallPort.PaidCallResult.builder()
                        .content("""
                                {"tweets":[{"id_str":"123","full_text":"OpenAI 发布新模型",
                                "in_reply_to_status_id_str":"122",
                                "created_at":"Sun Dec 20 08:00:00 +0000 2026",
                                "user":{"id_str":"42","screen_name":"openai","name":"OpenAI"},
                                "quoted_status":{"id_str":"120","full_text":"引用内容",
                                "user":{"id_str":"43","screen_name":"other","name":"Other"}}}]}
                                """)
                        .receiptId(7L)
                        .replayed(false)
                        .build();
            };
            XSearchSourceAdapter adapter = new XSearchSourceAdapter(clientWithWhitelist(), paid);
            Source source = source("x-1", SourceKind.X_SEARCH, config("query", "OpenAI"));
            SourceFetchResult result = adapter.fetch(source, false);
            Assert.assertEquals(1, result.getCandidates().size());
            Assert.assertEquals("x:123", result.getCandidates().get(0).getIdentityKey());
            Assert.assertTrue(result.getCandidates().get(0).getUrl().contains("/openai/status/123"));
            Assert.assertEquals("socialdata", captured.get().getService());
            Assert.assertEquals("source_fetch", captured.get().getPurpose());
            Assert.assertNotNull(result.getCandidates().get(0).getXPost());
            JSONObject post = (JSONObject) result.getCandidates().get(0).getXPost();
            Assert.assertEquals("42", post.getString("authorUserId"));
            Assert.assertEquals("122", post.getString("replyTo"));
            JSONObject quoted = post.getJSONObject("quoted");
            Assert.assertNotNull(quoted);
            Assert.assertEquals("120", quoted.getString("tweetId"));
            Assert.assertEquals("43", quoted.getString("authorUserId"));
        } finally {
            if (previous == null) {
                System.clearProperty("socialdata.api.key");
            } else {
                System.setProperty("socialdata.api.key", previous);
            }
        }
    }

    @Test
    public void externalIngestAdapterReturnsEmpty() {
        SourceFetchResult result = new ExternalIngestSourceAdapter().fetch(
                source("ext-1", SourceKind.EXTERNAL, config("publisherRole", "organization")), false);
        Assert.assertTrue(result.getCandidates().isEmpty());
    }

    @Test
    public void xSearchPostLinkingArticleIsQueuedForBodyExtraction() {
        String previous = System.getProperty("socialdata.api.key");
        System.setProperty("socialdata.api.key", "unit-test-key");
        try {
            HotspotPaidCallPort paid = (request, call) -> HotspotPaidCallPort.PaidCallResult.builder()
                    .content("""
                            {"tweets":[{"id_str":"321","full_text":"看看这篇长文 https://x.com/i/article/999",
                            "created_at":"Sun Dec 20 08:00:00 +0000 2026",
                            "user":{"id_str":"42","screen_name":"openai","name":"OpenAI"},
                            "quoted_status":{"id_str":"120","full_text":"引用内容",
                            "user":{"id_str":"43","screen_name":"other","name":"Other"}}}]}
                            """)
                    .receiptId(8L)
                    .replayed(false)
                    .build();
            XSearchSourceAdapter adapter = new XSearchSourceAdapter(clientWithWhitelist(), paid);
            SourceFetchResult result = adapter.fetch(
                    source("x-2", SourceKind.X_SEARCH, config("query", "OpenAI")), false);
            var candidate = result.getCandidates().get(0);
            Assert.assertEquals(BodyStatus.PENDING, candidate.getBodyStatus());
            Assert.assertTrue(candidate.getBodyText().contains("【引用 @other】引用内容"));
        } finally {
            if (previous == null) {
                System.clearProperty("socialdata.api.key");
            } else {
                System.setProperty("socialdata.api.key", previous);
            }
        }
    }

    @Test
    public void ssrfBlocksPrivateHostsUnlessWhitelisted() {
        OutboundUrlGuard guard = new OutboundUrlGuard();
        try {
            guard.resolve("http://127.0.0.1:" + port + "/feed.xml", Set.of());
            Assert.fail("loopback must be blocked by default");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("127.0.0.1")
                    || expected.getMessage().toLowerCase().contains("private")
                    || expected.getMessage().contains("内网"));
        }
        Assert.assertTrue(new OutboundUrlGuard(Set.of("*.internal"))
                .allowsPrivate("api.internal", Set.of()));
        Assert.assertFalse(guard.allowsPrivate("127.0.0.1", Set.of()));
        Assert.assertTrue(guard.allowsPrivate("127.0.0.1", Set.of("127.0.0.1")));

        HotspotHttpClient blockedClient = new HotspotHttpClient(new HotspotProperties());
        Source source = source("rss-blocked", SourceKind.RSS, config("feedUrl", url("/feed.xml")));
        try {
            new RssSourceAdapter(blockedClient).fetch(source, false);
            Assert.fail("private URL without whitelist must fail");
        } catch (RuntimeException expected) {
            Assert.assertTrue(expected.getMessage().contains("抓取失败"));
        }
    }

    @Test
    public void deadProxyFallsBackToDirect() throws IOException {
        HotspotProperties properties = new HotspotProperties();
        properties.getFetch().setPrivateHosts(new ArrayList<>(List.of("127.0.0.1")));
        properties.getFetch().setProxyUrl("http://127.0.0.1:1");
        HotspotHttpClient client = new HotspotHttpClient(properties);

        HotspotHttpClient.HttpResult result = client.get(url("/feed.xml"), Map.of(), Set.of());

        Assert.assertEquals(200, result.status());
    }

    private HotspotHttpClient clientWithWhitelist() {
        HotspotProperties properties = new HotspotProperties();
        properties.getFetch().setPrivateHosts(new ArrayList<>(List.of("127.0.0.1")));
        return new HotspotHttpClient(properties);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private static void respond(HttpExchange exchange, int status, String contentType,
                                String body, String etag) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        if (etag != null) {
            exchange.getResponseHeaders().add("ETag", etag);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static JSONObject config(Object... pairs) {
        JSONObject json = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) {
            json.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return json;
    }

    private static Source source(String id, SourceKind kind, JSONObject config) {
        return Source.builder()
                .id(id)
                .name(id)
                .kind(kind)
                .config(config)
                .enabled(true)
                .build();
    }

    private static Source.SourceBuilder copy(Source source) {
        return Source.builder()
                .id(source.getId())
                .name(source.getName())
                .kind(source.getKind())
                .config(source.getConfig())
                .enabled(source.isEnabled());
    }
}
