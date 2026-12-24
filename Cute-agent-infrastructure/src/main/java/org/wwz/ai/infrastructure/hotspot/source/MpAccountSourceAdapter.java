package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.jsoup.Jsoup;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceConfigValidator;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class MpAccountSourceAdapter implements HotspotSourceAdapter {

    private static final String DEFAULT_BASE_URL = "https://mp.weixin.qq.com";

    private final HotspotHttpClient httpClient;
    private final String baseUrl;

    @Autowired
    public MpAccountSourceAdapter(HotspotHttpClient httpClient) {
        this(httpClient, DEFAULT_BASE_URL);
    }

    MpAccountSourceAdapter(HotspotHttpClient httpClient, String baseUrl) {
        this.httpClient = httpClient;
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl;
    }

    @Override
    public SourceKind kind() {
        return SourceKind.MP_ACCOUNT;
    }

    @Override
    public SourceFetchResult fetch(Source source, boolean force) {
        JSONObject config = SourceAdapterSupport.config(source);
        String biz = firstNonBlank(config.getString("wxid"), config.getString("ghid"));
        if (biz == null) {
            throw new IllegalArgumentException("mp_account wxid/ghid required");
        }
        String url = baseUrl + "/mp/profile_ext?action=home&__biz="
                + URLEncoder.encode(biz, StandardCharsets.UTF_8) + "#wechat_redirect";
        try {
            HotspotHttpClient.HttpResult result = httpClient.get(url,
                    Map.of("Accept", "text/html,application/xhtml+xml",
                            "Accept-Language", "zh-CN,zh;q=0.9",
                            "User-Agent", "Mozilla/5.0 (compatible; AIHot/1.0)"),
                    SourceConfigValidator.privateHosts(source.getConfig()));
            if (result.status() != 200) {
                throw new IOException("MP HTTP " + result.status());
            }
            List<SourceCandidate> out = new ArrayList<>();
            parseMsgList(result.text(), config.getString("nickname"), out);
            if (out.isEmpty()) {
                Matcher matcher = Pattern.compile("href=[\"'](/s/[^\"']+)[\"']").matcher(result.text());
                while (matcher.find()) {
                    String link = SourceAdapterSupport.absoluteUrl(matcher.group(1), baseUrl);
                    if (link != null) {
                        out.add(SourceCandidate.builder()
                                .url(link)
                                .title(firstNonBlank(config.getString("nickname"), "微信公众号文章"))
                                .bodyStatus(BodyStatus.PENDING)
                                .build());
                    }
                    if (out.size() >= 20) {
                        break;
                    }
                }
            }
            return SourceFetchResult.builder().candidates(out)
                    .cursor(SourceAdapterSupport.nextCursor(source, "mp", result)).build();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("微信公众号抓取失败: " + e.getMessage(), e);
        }
    }

    private static void parseMsgList(String html, String nickname, List<SourceCandidate> out) {
        Matcher matcher = Pattern.compile("var\\s+msgList\\s*=\\s*'([^']+)'").matcher(html);
        if (!matcher.find()) {
            return;
        }
        String raw = matcher.group(1).replace("&amp;", "&")
                .replace("\\x26", "&").replace("\\/", "/").replace("\\'", "'");
        JSONObject root;
        try {
            root = JSON.parseObject(raw);
        } catch (RuntimeException e) {
            return;
        }
        JSONArray list = root == null ? null : root.getJSONArray("list");
        if (list == null) {
            return;
        }
        for (Object entry : list) {
            JSONObject json = (JSONObject) entry;
            JSONObject info = json.getJSONObject("comm_msg_info");
            JSONObject app = json.getJSONObject("app_msg_ext_info");
            if (app == null) {
                continue;
            }
            long datetime = info == null ? 0L : info.getLongValue("datetime");
            Instant at = datetime > 0 ? Instant.ofEpochSecond(datetime) : null;
            add(app, nickname, at, out);
            JSONArray multi = app.getJSONArray("multi_app_msg_item_list");
            if (multi != null) {
                for (Object item : multi) {
                    add((JSONObject) item, nickname, at, out);
                }
            }
        }
    }

    private static void add(JSONObject item, String nickname, Instant at, List<SourceCandidate> out) {
        String url = item.getString("content_url");
        String title = item.getString("title");
        if (url == null || url.isBlank() || title == null || title.isBlank()) {
            return;
        }
        String absolute = SourceAdapterSupport.absoluteUrl(url.replace("&amp;", "&"),
                "https://mp.weixin.qq.com");
        if (absolute == null) {
            return;
        }
        out.add(SourceCandidate.builder()
                .url(absolute)
                .title(Jsoup.parse(title).text())
                .author(firstNonBlank(nickname, item.getString("author")))
                .publishedAt(at)
                .publicationTime(at == null ? null : at.toString())
                .excerpt(SourceAdapterSupport.truncate(
                        Jsoup.parse(firstNonBlank(item.getString("digest"), "")).text(), 2000))
                .bodyStatus(BodyStatus.PENDING)
                .build());
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}
