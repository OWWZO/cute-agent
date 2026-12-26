package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.content.MediaItem;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;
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
import java.util.regex.Pattern;

/**
 * X 搜索/账号采集；SocialData 付费请求先走回执与预算，再落内容。
 */
@Component
public class XSearchSourceAdapter implements HotspotSourceAdapter {

    private static final String SEARCH_ENDPOINT = "https://api.socialdata.tools/twitter/search";
    private static final Pattern X_ARTICLE_LINK = Pattern.compile(
            "https?://(?:www\\.)?(?:x|twitter)\\.com/i/article/\\d+", Pattern.CASE_INSENSITIVE);

    private final HotspotHttpClient httpClient;
    private final HotspotPaidCallPort paidCallPort;

    public XSearchSourceAdapter(HotspotHttpClient httpClient, HotspotPaidCallPort paidCallPort) {
        this.httpClient = httpClient;
        this.paidCallPort = paidCallPort;
    }

    @Override
    public SourceKind kind() {
        return SourceKind.X_SEARCH;
    }

    @Override
    public SourceFetchResult fetch(Source source, boolean force) {
        JSONObject config = SourceAdapterSupport.config(source);
        String query = config.getString("query");
        if (query == null || query.isBlank()) {
            String userId = config.getString("xUserId");
            query = userId == null || userId.isBlank() ? "" : "from:" + userId;
        }
        if (query.isBlank()) {
            throw new IllegalArgumentException("X search query missing");
        }
        String apiKey = firstNonBlank(System.getenv("SOCIALDATA_API_KEY"),
                System.getProperty("socialdata.api.key"));
        if (apiKey == null) {
            throw new IllegalStateException("SOCIALDATA_API_KEY 未配置");
        }
        JSONObject cursor = SourceAdapterSupport.cursor(source);
        String sinceId = cursor.getString("sinceId");
        String searchType = firstNonBlank(config.getString("searchType"), "Latest");
        String requestUrl = SEARCH_ENDPOINT + "?query="
                + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&type=" + URLEncoder.encode(searchType, StandardCharsets.UTF_8)
                + (sinceId == null || sinceId.isBlank() ? "" : "&since_id="
                + URLEncoder.encode(sinceId, StandardCharsets.UTF_8));
        String finalApiKey = apiKey;
        String logicalKey = "x-search:" + source.getId() + ":" + Integer.toHexString(query.hashCode())
                + ":" + (sinceId == null ? "initial" : sinceId);
        HotspotPaidCallPort.PaidCallResult paid = paidCallPort.execute(
                HotspotPaidCallPort.PaidCallRequest.builder()
                        .logicalKey(logicalKey)
                        .service("socialdata")
                        .model(null)
                        .purpose("source_fetch")
                        .subject("source:" + source.getId())
                        .request(Map.of("query", query, "searchType", searchType, "sinceId", sinceId == null ? "" : sinceId))
                        .build(),
                () -> {
                    try {
                        HotspotHttpClient.HttpResult result = httpClient.get(requestUrl,
                                Map.of("Authorization", "Bearer " + finalApiKey,
                                        "Accept", "application/json"),
                                SourceConfigValidator.privateHosts(source.getConfig()));
                        if (result.status() != 200) {
                            throw new IllegalStateException("SocialData HTTP " + result.status());
                        }
                        return result.text();
                    } catch (IOException e) {
                        throw new IllegalStateException("SocialData 请求失败: " + e.getMessage(), e);
                    }
                });
        JSONObject root = JSON.parseObject(paid.getContent());
        JSONArray tweets = root == null ? null : firstArray(root, "tweets", "data", "results");
        List<SourceCandidate> out = new ArrayList<>();
        String maxId = sinceId;
        if (tweets != null) {
            for (Object raw : tweets) {
                JSONObject tweet = (JSONObject) raw;
                String id = firstNonBlank(tweet.getString("id_str"), tweet.getString("id"));
                String text = firstNonBlank(tweet.getString("full_text"), tweet.getString("text"));
                if (id == null || text == null) {
                    continue;
                }
                JSONObject user = tweet.getJSONObject("user");
                String handle = user == null ? "" : firstNonBlank(user.getString("screen_name"), "i");
                String authorName = user == null ? handle : firstNonBlank(user.getString("name"), handle);
                String authorUserId = user == null ? null
                        : firstNonBlank(user.getString("id_str"), user.getString("id"));
                String replyTo = firstNonBlank(tweet.getString("in_reply_to_status_id_str"),
                        tweet.getString("in_reply_to_status_id"));
                Instant createdAt = SourceAdapterSupport.parseDate(tweet.getString("created_at"), "+00:00");
                String url = "https://x.com/" + handle + "/status/" + id;
                JSONObject xPost = new JSONObject();
                xPost.put("tweetId", id);
                xPost.put("text", text);
                xPost.put("handle", handle);
                xPost.put("authorName", authorName);
                if (authorUserId != null) {
                    xPost.put("authorUserId", authorUserId);
                }
                if (replyTo != null) {
                    xPost.put("replyTo", replyTo);
                }
                JSONObject quoted = quoted(tweet);
                if (quoted != null) {
                    xPost.put("quotedTweetId", quoted.getString("tweetId"));
                    xPost.put("quoted", quoted);
                }
                List<MediaItem> media = media(tweet);
                String firstLine = text.split("\\R", 2)[0];
                String title = firstLine.length() > 140
                        ? firstLine.substring(0, 137) + "..." : firstLine;
                String bodyText = quoted == null ? text
                        : text + "\n\n【引用 @" + quoted.getString("handle") + "】"
                        + quoted.getString("text");
                out.add(SourceCandidate.builder()
                        .url(url)
                        .title(firstNonBlank(title, text))
                        .identityKey("x:" + id)
                        .author(authorName + " (@" + handle + ")")
                        .language(tweet.getString("lang"))
                        .publishedAt(createdAt)
                        .publicationTime(createdAt == null ? null : createdAt.toString())
                        .excerpt(SourceAdapterSupport.truncate(text, 2000))
                        .bodyText(bodyText)
                        .bodyStatus(linksXArticle(text) ? BodyStatus.PENDING : BodyStatus.OK)
                        .media(media)
                        .xPost(xPost)
                        .raw(tweet)
                        .build());
                if (maxId == null || id.length() > maxId.length()
                        || id.length() == maxId.length() && id.compareTo(maxId) > 0) {
                    maxId = id;
                }
            }
        }
        JSONObject nextCursor = new JSONObject(cursor);
        if (maxId != null) {
            nextCursor.put("sinceId", maxId);
        }
        return SourceFetchResult.builder()
                .candidates(out)
                .cursor(nextCursor)
                .build();
    }

    private static JSONArray firstArray(JSONObject root, String... keys) {
        for (String key : keys) {
            JSONArray array = root.getJSONArray(key);
            if (array != null) {
                return array;
            }
        }
        return null;
    }

    private static JSONObject quoted(JSONObject tweet) {
        JSONObject quoted = tweet.getJSONObject("quoted_status_result");
        if (quoted != null && quoted.getJSONObject("result") != null) {
            quoted = quoted.getJSONObject("result");
        }
        if (quoted == null) {
            quoted = tweet.getJSONObject("quoted_status");
        }
        if (quoted == null) {
            return null;
        }
        String id = firstNonBlank(quoted.getString("id_str"), quoted.getString("id"));
        String text = firstNonBlank(quoted.getString("full_text"), quoted.getString("text"));
        if (id == null && text == null) {
            return null;
        }
        JSONObject user = quoted.getJSONObject("user");
        String handle = user == null ? "" : firstNonBlank(user.getString("screen_name"), "");
        String authorUserId = user == null ? null
                : firstNonBlank(user.getString("id_str"), user.getString("id"));
        JSONObject out = new JSONObject();
        out.put("tweetId", id);
        out.put("text", text == null ? "" : text);
        out.put("handle", handle);
        out.put("authorName", user == null ? handle : firstNonBlank(user.getString("name"), handle));
        if (authorUserId != null) {
            out.put("authorUserId", authorUserId);
        }
        out.put("url", id == null ? null : "https://x.com/" + handle + "/status/" + id);
        return out;
    }

    private static List<MediaItem> media(JSONObject tweet) {
        List<MediaItem> out = new ArrayList<>();
        JSONObject entities = tweet.getJSONObject("extended_entities");
        if (entities == null) {
            entities = tweet.getJSONObject("entities");
        }
        JSONArray media = entities == null ? null : entities.getJSONArray("media");
        if (media == null) {
            return out;
        }
        for (Object raw : media) {
            JSONObject item = (JSONObject) raw;
            String type = item.getString("type");
            String url = firstNonBlank(item.getString("media_url_https"), item.getString("media_url"));
            if (url == null) {
                continue;
            }
            out.add(MediaItem.builder()
                    .kind("video".equalsIgnoreCase(type) ? "video" : "image")
                    .url(url)
                    .alt(item.getString("ext_alt_text"))
                    .build());
        }
        return List.copyOf(out);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    static boolean linksXArticle(String text) {
        return text != null && X_ARTICLE_LINK.matcher(text).find();
    }
}
