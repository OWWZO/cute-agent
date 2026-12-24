package org.wwz.ai.application.hotspot.operations;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService.DiscoveryEntry;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.operations.HotspotDiscoveryPushStateRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class HotspotDiscoveryPushServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T04:00:00Z");

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> indexNowBody = new AtomicReference<>();
    private final AtomicReference<String> baiduBody = new AtomicReference<>();
    private final AtomicReference<String> baiduQuery = new AtomicReference<>();
    private final AtomicInteger baiduCalls = new AtomicInteger();
    private HotspotDiscoveryService discoveryService;
    private InMemoryStateRepository stateRepository;
    private InMemoryAdminPort adminPort;
    private HotspotProperties properties;
    private HotspotDiscoveryPushService service;

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/indexnow", exchange -> {
            indexNowBody.set(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            respond(exchange, 200, "");
        });
        server.createContext("/baidu", exchange -> {
            baiduBody.set(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            baiduQuery.set(exchange.getRequestURI().getQuery());
            int call = baiduCalls.incrementAndGet();
            if (call == 1) {
                respond(exchange, 200, "{\"remain\":1,\"success\":1}");
            } else if (call == 2) {
                respond(exchange, 200, "{\"remain\":1,\"success\":1}");
            } else {
                respond(exchange, 400, "{\"message\":\"over quota\"}");
            }
        });
        server.start();

        discoveryService = Mockito.mock(HotspotDiscoveryService.class);
        stateRepository = new InMemoryStateRepository();
        adminPort = new InMemoryAdminPort();
        properties = new HotspotProperties();
        properties.setSiteUrl("https://hotspot.test");
        properties.getDiscoveryPush().setIndexNowEnabled(true);
        properties.getDiscoveryPush().setIndexNowKey("abcdef0123456789abcdef0123456789");
        properties.getDiscoveryPush().setIndexNowEndpoint(baseUrl + "/indexnow");
        properties.getDiscoveryPush().setBaiduPushEnabled(true);
        properties.getDiscoveryPush().setBaiduPushToken("token-1");
        properties.getDiscoveryPush().setBaiduEndpoint(baseUrl + "/baidu");
        service = new HotspotDiscoveryPushService(discoveryService, properties,
                stateRepository, adminPort);
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void indexNowSubmitsOnlyChangedUrlsAndPersistsAcceptedFingerprints() {
        List<DiscoveryEntry> entries = new ArrayList<>(List.of(
                new DiscoveryEntry("/hotspot", null, null),
                new DiscoveryEntry("/hotspot/items/a1", "1", NOW.minusSeconds(3600))));
        Mockito.when(discoveryService.discoveryEntries(NOW)).thenReturn(entries);

        properties.getDiscoveryPush().setIndexNowEnabled(false);
        HotspotDiscoveryPushService.PushResult disabled = service.submitIndexNow(NOW);
        Assert.assertEquals("disabled", disabled.status());
        Assert.assertEquals(2, disabled.urls());
        Assert.assertNull(stateRepository.values.get(HotspotDiscoveryPushService.INDEXNOW_KEY));

        properties.getDiscoveryPush().setIndexNowEnabled(true);
        HotspotDiscoveryPushService.PushResult sent = service.submitIndexNow(NOW);
        Assert.assertEquals("sent", sent.status());
        Assert.assertEquals(2, sent.urls());
        JSONObject body = JSON.parseObject(indexNowBody.get());
        Assert.assertEquals("hotspot.test", body.getString("host"));
        Assert.assertEquals("https://hotspot.test/abcdef0123456789abcdef0123456789.txt",
                body.getString("keyLocation"));
        Assert.assertEquals(2, body.getJSONArray("urlList").size());
        JSONObject saved = (JSONObject) stateRepository.values.get(
                HotspotDiscoveryPushService.INDEXNOW_KEY);
        Assert.assertEquals(2, saved.getJSONObject("fingerprints").size());

        Assert.assertEquals("empty", service.submitIndexNow(NOW).status());

        List<DiscoveryEntry> changed = new ArrayList<>(entries);
        changed.set(1, new DiscoveryEntry("/hotspot/items/a1", "2", NOW));
        Mockito.when(discoveryService.discoveryEntries(NOW)).thenReturn(changed);
        HotspotDiscoveryPushService.PushResult delta = service.submitIndexNow(NOW);
        Assert.assertEquals("sent", delta.status());
        Assert.assertEquals(1, delta.urls());
        Assert.assertTrue(delta.sample().get(0).endsWith("/hotspot/items/a1"));
    }

    @Test
    public void baiduPushBaselinesThenHonorsDailyRemainingQuota() {
        List<DiscoveryEntry> entries = new ArrayList<>(List.of(
                new DiscoveryEntry("/hotspot/items/a1", "1", NOW),
                new DiscoveryEntry("/hotspot/story/s1", null, NOW)));
        Mockito.when(discoveryService.discoveryEntries(NOW)).thenReturn(entries);

        HotspotDiscoveryPushService.PushResult baseline = service.submitBaiduPush(NOW);
        Assert.assertEquals("baseline", baseline.status());
        Assert.assertEquals(0, baiduCalls.get());
        JSONObject state = (JSONObject) stateRepository.values.get(
                HotspotDiscoveryPushService.BAIDU_KEY);
        Assert.assertEquals(2, state.getJSONArray("known").size());

        entries.add(new DiscoveryEntry("/hotspot/items/a2", "1", NOW));
        Mockito.when(discoveryService.discoveryEntries(NOW)).thenReturn(entries);
        HotspotDiscoveryPushService.PushResult sent = service.submitBaiduPush(NOW);
        Assert.assertEquals("sent", sent.status());
        Assert.assertEquals(1, sent.urls());
        Assert.assertTrue(baiduQuery.get().contains("token=token-1"));
        Assert.assertTrue(baiduBody.get().contains("https://hotspot.test/hotspot/items/a2"));

        entries.add(new DiscoveryEntry("/hotspot/items/a3", "1", NOW));
        entries.add(new DiscoveryEntry("/hotspot/items/a4", "1", NOW));
        Mockito.when(discoveryService.discoveryEntries(NOW)).thenReturn(entries);
        HotspotDiscoveryPushService.PushResult partial = service.submitBaiduPush(NOW);
        Assert.assertEquals("sent", partial.status());
        Assert.assertEquals(1, partial.urls());
        Assert.assertTrue(partial.more());
        JSONObject quotaState = (JSONObject) stateRepository.values.get(
                HotspotDiscoveryPushService.BAIDU_KEY);
        Assert.assertEquals(0, quotaState.getIntValue("remain"));

        entries.add(new DiscoveryEntry("/hotspot/items/a5", "1", NOW));
        Mockito.when(discoveryService.discoveryEntries(NOW)).thenReturn(entries);
        Assert.assertEquals("quota", service.submitBaiduPush(NOW).status());
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status,
                                String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static final class InMemoryStateRepository
            implements HotspotDiscoveryPushStateRepository {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public Optional<Object> find(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public void save(String key, Object value) {
            values.put(key, JSON.parseObject(JSON.toJSONString(value)));
        }
    }

    private static final class InMemoryAdminPort implements HotspotAdminPort {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public void saveAudit(String actor, String action, String subject, String reason,
                              Object before, Object after, String requestId) {
        }

        @Override
        public Optional<Object> findSetting(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public void saveSetting(String key, Object value, String updatedBy) {
            values.put(key, value);
        }
    }
}
