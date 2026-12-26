package org.wwz.ai.infrastructure.hotspot.source;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.HotspotTweetLookupPort;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class SocialDataTweetLookupAdapter implements HotspotTweetLookupPort {

    private static final String ENDPOINT = "https://api.socialdata.tools/twitter/tweets/";

    private final HotspotHttpClient httpClient;
    private final HotspotPaidCallPort paidCallPort;

    public SocialDataTweetLookupAdapter(HotspotHttpClient httpClient,
                                        HotspotPaidCallPort paidCallPort) {
        this.httpClient = httpClient;
        this.paidCallPort = paidCallPort;
    }

    @Override
    public Optional<TweetAuthor> lookupTweet(String tweetId, String purpose, String subject,
                                             String window) {
        if (tweetId == null || tweetId.isBlank()) {
            return Optional.empty();
        }
        String apiKey = firstNonBlank(System.getenv("SOCIALDATA_API_KEY"),
                System.getProperty("socialdata.api.key"));
        if (apiKey == null) {
            throw new IllegalStateException("SOCIALDATA_API_KEY 未配置");
        }
        String url = ENDPOINT + tweetId;
        HotspotPaidCallPort.PaidCallResult paid = paidCallPort.execute(
                HotspotPaidCallPort.PaidCallRequest.builder()
                        .logicalKey("x-tweet-lookup:" + tweetId + ":" + (window == null ? "" : window))
                        .service("socialdata")
                        .model(null)
                        .purpose(purpose)
                        .subject(subject)
                        .request(Map.of("tweet", tweetId, "window", window == null ? "" : window))
                        .build(),
                () -> {
                    try {
                        HotspotHttpClient.HttpResult result = httpClient.get(url,
                                Map.of("Authorization", "Bearer " + apiKey,
                                        "Accept", "application/json"),
                                java.util.Set.of());
                        if (result.status() == 404) {
                            return "{}";
                        }
                        if (result.status() != 200) {
                            throw new IllegalStateException("SocialData HTTP " + result.status());
                        }
                        return result.text();
                    } catch (IOException e) {
                        throw new IllegalStateException("SocialData 请求失败: " + e.getMessage(), e);
                    }
                });
        JSONObject root = JSON.parseObject(paid.getContent());
        JSONObject user = root == null ? null : root.getJSONObject("user");
        if (user == null) {
            return Optional.empty();
        }
        String screenName = user.getString("screen_name");
        if (screenName == null || screenName.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new TweetAuthor(screenName,
                firstNonBlank(user.getString("id_str"), user.getString("id"))));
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
