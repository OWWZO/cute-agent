package org.wwz.ai.application.hotspot.operations;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService.DiscoveryEntry;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.operations.HotspotDiscoveryPushStateRepository;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 搜索引擎主动推送：IndexNow 指纹水位与百度每日配额增量提交，状态保存在 user_preferences（discovery_push 域）。
 */
@Service
public class HotspotDiscoveryPushService {

    public static final String INDEXNOW_KEY = "indexnow.watermark";
    public static final String BAIDU_KEY = "baidu-push.state";
    public static final String INDEXNOW_ENABLED_KEY = "discovery.push.indexNowEnabled";
    public static final String BAIDU_ENABLED_KEY = "discovery.push.baiduPushEnabled";
    public static final int INDEXNOW_MAX_URLS = 10_000;
    public static final int BAIDU_MAX_URLS = 2_000;
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    private final HotspotDiscoveryService discoveryService;
    private final HotspotProperties properties;
    private final HotspotDiscoveryPushStateRepository stateRepository;
    private final HotspotAdminPort adminPort;

    public HotspotDiscoveryPushService(HotspotDiscoveryService discoveryService,
                                       HotspotProperties properties,
                                       HotspotDiscoveryPushStateRepository stateRepository,
                                       HotspotAdminPort adminPort) {
        this.discoveryService = discoveryService;
        this.properties = properties;
        this.stateRepository = stateRepository;
        this.adminPort = adminPort;
    }

    public PushResult submitIndexNow(Instant now) {
        JSONObject state = state(INDEXNOW_KEY);
        JSONObject fingerprints = state == null ? null : state.getJSONObject("fingerprints");
        Map<String, String> acknowledged = new LinkedHashMap<>();
        if (fingerprints != null) {
            for (String key : fingerprints.keySet()) {
                acknowledged.put(key, fingerprints.getString(key));
            }
        }
        Map<String, String> current = new LinkedHashMap<>();
        for (DiscoveryEntry entry : discoveryService.discoveryEntries(now)) {
            current.put(entry.loc(), fingerprint(entry));
        }
        Set<String> all = new LinkedHashSet<>(acknowledged.keySet());
        all.addAll(current.keySet());
        List<String> changes = all.stream()
                .filter(loc -> !java.util.Objects.equals(acknowledged.get(loc), current.get(loc)))
                .sorted()
                .toList();
        List<String> sent = changes.subList(0, Math.min(changes.size(), INDEXNOW_MAX_URLS));
        List<String> urls = sent.stream().map(this::siteUrl).toList();
        boolean more = changes.size() > sent.size();
        if (urls.isEmpty()) {
            return new PushResult("empty", null, 0, false, List.of());
        }
        HotspotProperties.DiscoveryPush config = properties.getDiscoveryPush();
        String key = config.getIndexNowKey();
        if (!indexNowEnabled() || key == null || key.isBlank()) {
            return new PushResult("disabled", null, urls.size(), more, sample(urls));
        }
        JSONObject body = new JSONObject();
        body.put("host", URI.create(siteUrl("/")).getHost());
        body.put("key", key.trim());
        body.put("keyLocation", siteUrl("/" + key.trim() + ".txt"));
        body.put("urlList", urls);
        HttpResult response = postJson(config.getIndexNowEndpoint(), body.toJSONString());
        String status = response.status() >= 200 && response.status() < 300 ? "sent" : "failed";
        if ("sent".equals(status)) {
            JSONObject next = new JSONObject();
            JSONObject nextFingerprints = new JSONObject();
            nextFingerprints.putAll(acknowledged);
            for (String loc : sent) {
                if (current.containsKey(loc)) {
                    nextFingerprints.put(loc, current.get(loc));
                } else {
                    nextFingerprints.remove(loc);
                }
            }
            next.put("fingerprints", nextFingerprints);
            next.put("acceptedAt", now.toString());
            stateRepository.save(INDEXNOW_KEY, next);
        }
        return new PushResult(status, response.status(), urls.size(), more, sample(urls));
    }

    public PushResult submitBaiduPush(Instant now) {
        List<DiscoveryEntry> entries = discoveryService.discoveryEntries(now).stream()
                .filter(entry -> entry.loc().startsWith("/hotspot"))
                .toList();
        JSONObject state = state(BAIDU_KEY);
        if (state == null) {
            JSONObject baseline = new JSONObject();
            JSONArray known = new JSONArray();
            for (DiscoveryEntry entry : entries) {
                known.add(entry.loc());
            }
            baseline.put("known", known);
            baseline.put("day", "");
            baseline.put("remain", null);
            stateRepository.save(BAIDU_KEY, baseline);
            return new PushResult("baseline", null, 0, false, List.of());
        }
        Set<String> known = new LinkedHashSet<>();
        JSONArray knownArray = state.getJSONArray("known");
        if (knownArray != null) {
            for (Object item : knownArray) {
                if (item != null) {
                    known.add(String.valueOf(item));
                }
            }
        }
        List<DiscoveryEntry> fresh = entries.stream()
                .filter(entry -> !known.contains(entry.loc()))
                .sorted(Comparator.comparingInt((DiscoveryEntry entry) -> rank(entry.loc()))
                        .thenComparing(Comparator.comparingLong(
                                (DiscoveryEntry entry) -> time(entry)).reversed()))
                .toList();
        if (fresh.isEmpty()) {
            return new PushResult("empty", null, 0, false, List.of());
        }
        HotspotProperties.DiscoveryPush config = properties.getDiscoveryPush();
        String token = config.getBaiduPushToken();
        if (!baiduPushEnabled() || token == null || token.isBlank()) {
            return new PushResult("disabled", null, 0, true, List.of());
        }
        String today = now.atZone(BEIJING).toLocalDate().toString();
        String stateDay = state.getString("day");
        Integer remain = today.equals(stateDay) && state.containsKey("remain")
                ? state.getInteger("remain") : null;
        Set<String> current = new LinkedHashSet<>();
        for (DiscoveryEntry entry : entries) {
            current.add(entry.loc());
        }
        List<String> kept = known.stream().filter(current::contains).toList();
        List<String> accepted = new ArrayList<>();
        int httpStatus = 0;
        while (accepted.size() < fresh.size() && (remain == null || remain > 0)) {
            int size = remain == null ? 1 : Math.min(Math.max(remain, 1), BAIDU_MAX_URLS);
            List<DiscoveryEntry> batch = fresh.subList(accepted.size(),
                    Math.min(fresh.size(), accepted.size() + size));
            List<String> batchUrls = batch.stream().map(entry -> siteUrl(entry.loc())).toList();
            String endpoint = config.getBaiduEndpoint()
                    + (config.getBaiduEndpoint().contains("?") ? "&" : "?")
                    + "site=" + encode(siteUrl("/"))
                    + "&token=" + encode(token.trim());
            HttpResult response = postText(endpoint, String.join("\n", batchUrls));
            httpStatus = response.status();
            JSONObject reply = parseObject(response.body());
            Integer nextRemain = reply == null ? null : reply.getInteger("remain");
            String message = reply == null ? null : reply.getString("message");
            if (response.status() >= 200 && response.status() < 300 && nextRemain != null) {
                for (DiscoveryEntry entry : batch) {
                    accepted.add(entry.loc());
                }
                remain = nextRemain;
                saveBaiduState(kept, accepted, today, remain);
            } else if (response.status() == 400 && "over quota".equalsIgnoreCase(message)) {
                remain = 0;
                saveBaiduState(kept, accepted, today, remain);
                break;
            } else {
                throw new IllegalStateException("Baidu push failed: " + response.status()
                        + " " + (message == null ? "" : message));
            }
        }
        List<String> urls = accepted.stream().map(this::siteUrl).toList();
        return new PushResult(accepted.isEmpty() ? "quota" : "sent", httpStatus,
                accepted.size(), fresh.size() > accepted.size(), sample(urls));
    }

    private void saveBaiduState(List<String> kept, List<String> accepted, String day,
                                Integer remain) {
        JSONObject next = new JSONObject();
        JSONArray known = new JSONArray();
        known.addAll(kept);
        known.addAll(accepted);
        next.put("known", known);
        next.put("day", day);
        next.put("remain", remain);
        stateRepository.save(BAIDU_KEY, next);
    }

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indexNowEnabled", indexNowEnabled());
        out.put("baiduPushEnabled", baiduPushEnabled());
        out.put("indexNowState", stateRepository.find(INDEXNOW_KEY).orElse(null));
        out.put("baiduState", stateRepository.find(BAIDU_KEY).orElse(null));
        return out;
    }

    private boolean indexNowEnabled() {
        return boolSetting(INDEXNOW_ENABLED_KEY,
                properties.getDiscoveryPush().isIndexNowEnabled());
    }

    private boolean baiduPushEnabled() {
        return boolSetting(BAIDU_ENABLED_KEY,
                properties.getDiscoveryPush().isBaiduPushEnabled());
    }

    private boolean boolSetting(String key, boolean fallback) {
        return adminPort.findSetting(key)
                .map(value -> value instanceof Boolean flag ? flag
                        : Boolean.parseBoolean(String.valueOf(value)))
                .orElse(fallback);
    }

    private JSONObject state(String key) {
        Optional<Object> raw = stateRepository.find(key);
        if (raw.isEmpty() || raw.get() == null) {
            return null;
        }
        Object value = raw.get();
        if (value instanceof JSONObject json) {
            return json;
        }
        if (value instanceof Map<?, ?> map) {
            JSONObject json = new JSONObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    json.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return json;
        }
        if (value instanceof String text && !text.isBlank()) {
            return parseObject(text);
        }
        return null;
    }

    private String siteUrl(String loc) {
        String base = properties.getSiteUrl() == null ? "" : properties.getSiteUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + (loc.startsWith("/") ? loc : "/" + loc);
    }

    private static String fingerprint(DiscoveryEntry entry) {
        String raw = (entry.revision() == null ? "" : entry.revision()) + "|"
                + (entry.lastmod() == null ? "" : entry.lastmod().toString());
        return sha256(raw);
    }

    private static int rank(String loc) {
        if (loc.matches("^/hotspot/(daily|weekly|monthly)(/.*)?$")) {
            return 0;
        }
        if (loc.startsWith("/hotspot/topics")) {
            return 1;
        }
        if (loc.startsWith("/hotspot/story/")) {
            return 2;
        }
        if (loc.startsWith("/hotspot/items/")) {
            return 3;
        }
        return 4;
    }

    private static long time(DiscoveryEntry entry) {
        return entry.lastmod() == null ? 0L : entry.lastmod().toEpochMilli();
    }

    private static List<String> sample(List<String> urls) {
        return urls.subList(0, Math.min(3, urls.size()));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static HttpResult postJson(String url, String body) {
        return post(url, body, "application/json; charset=utf-8");
    }

    private static HttpResult postText(String url, String body) {
        return post(url, body, "text/plain; charset=utf-8");
    }

    private static HttpResult post(String url, String body, String contentType) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", contentType)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = CLIENT.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpResult(response.statusCode(), response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("push request interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("push request failed: " + e.getMessage(), e);
        }
    }

    private static JSONObject parseObject(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(text);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record PushResult(String status, Integer httpStatus, int urls, boolean more,
                             List<String> sample) {
    }

    private record HttpResult(int status, String body) {
    }
}
