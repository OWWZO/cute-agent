package org.wwz.ai.infrastructure.hotspot.notify;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.core.env.Environment;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class WebhookNotifierTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastQuery = new AtomicReference<>();

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/feishu-ok", exchange -> respond(exchange, 200, "{\"code\":0}"));
        server.createContext("/feishu-bad", exchange -> respond(exchange, 200, "{\"code\":19001,\"msg\":\"bad\"}"));
        server.createContext("/ding-ok", exchange -> respond(exchange, 200, "{\"errcode\":0,\"errmsg\":\"ok\"}"));
        server.createContext("/ding-bad", exchange -> respond(exchange, 200, "{\"errcode\":310000}"));
        server.createContext("/http400", exchange -> respond(exchange, 400, "{}"));
        server.createContext("/http500", exchange -> respond(exchange, 500, "{}"));
        server.createContext("/html", exchange -> respond(exchange, 200, "<html>proxy</html>"));
        server.start();
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void feishuWrapsCardsAndClassifiesAcknowledgements() {
        HotspotProperties properties = new HotspotProperties();
        properties.getNotify().setFeishuEnabled(true);
        Environment environment = Mockito.mock(Environment.class);
        Mockito.when(environment.getProperty("FEISHU_URL")).thenReturn(baseUrl + "/feishu-ok");
        Mockito.when(environment.getProperty("FEISHU_BAD_URL")).thenReturn(baseUrl + "/feishu-bad");
        Mockito.when(environment.getProperty("HTTP400_URL")).thenReturn(baseUrl + "/http400");
        Mockito.when(environment.getProperty("HTTP500_URL")).thenReturn(baseUrl + "/http500");
        Mockito.when(environment.getProperty("HTML_URL")).thenReturn(baseUrl + "/html");
        FeishuNotifier notifier = new FeishuNotifier(properties, environment);

        Assert.assertTrue(notifier.enabled());
        HotspotNotifier.Result ok = notifier.send("FEISHU_URL", "feishu",
                Map.of("header", Map.of("title", "标题")));
        Assert.assertEquals(HotspotNotifier.Status.SENT, ok.status());
        JSONObject sent = JSON.parseObject(lastBody.get());
        Assert.assertEquals("interactive", sent.getString("msg_type"));
        Assert.assertTrue(sent.containsKey("card"));

        Assert.assertEquals(HotspotNotifier.Status.FAILED,
                notifier.send("FEISHU_BAD_URL", "feishu", "文本").status());
        JSONObject text = JSON.parseObject(lastBody.get());
        Assert.assertEquals("text", text.getString("msg_type"));
        Assert.assertEquals("文本", text.getJSONObject("content").getString("text"));

        Assert.assertEquals(HotspotNotifier.Status.FAILED,
                notifier.send("HTTP400_URL", "feishu", "文本").status());
        Assert.assertEquals(HotspotNotifier.Status.UNKNOWN,
                notifier.send("HTTP500_URL", "feishu", "文本").status());
        Assert.assertEquals(HotspotNotifier.Status.UNKNOWN,
                notifier.send("HTML_URL", "feishu", "文本").status());
        Assert.assertEquals(HotspotNotifier.Status.FAILED,
                notifier.send("MISSING_URL", "feishu", "文本").status());
    }

    @Test
    public void dingtalkSignsWebhookAndUsesErrcode() {
        HotspotProperties properties = new HotspotProperties();
        properties.getNotify().setDingtalkEnabled(true);
        properties.getNotify().setDingtalkSecret("SECtest");
        Environment environment = Mockito.mock(Environment.class);
        Mockito.when(environment.getProperty("DING_URL")).thenReturn(baseUrl + "/ding-ok");
        Mockito.when(environment.getProperty("DING_BAD_URL")).thenReturn(baseUrl + "/ding-bad");
        DingTalkNotifier notifier = new DingTalkNotifier(properties, environment);

        Assert.assertTrue(notifier.enabled());
        HotspotNotifier.Result ok = notifier.send("DING_URL", "dingtalk",
                Map.of("title", "标题", "text", "正文"));
        Assert.assertEquals(HotspotNotifier.Status.SENT, ok.status());
        JSONObject sent = JSON.parseObject(lastBody.get());
        Assert.assertEquals("markdown", sent.getString("msgtype"));
        Assert.assertTrue(sent.getJSONObject("markdown").containsKey("text"));
        String query = lastQuery.get();
        Assert.assertTrue(query.contains("timestamp="));
        Assert.assertTrue(query.contains("sign="));
        Assert.assertFalse(query.contains("SECtest"));

        Assert.assertEquals(HotspotNotifier.Status.FAILED,
                notifier.send("DING_BAD_URL", "dingtalk", Map.of("title", "标题")).status());
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        lastQuery.set(exchange.getRequestURI().getQuery());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
