package org.wwz.ai.infrastructure.hotspot.content;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.content.XArticleFetchPort;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;
import org.wwz.ai.infrastructure.hotspot.source.HotspotHttpClient;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

/**
 * 通过 SocialData 读取 X 帖子附带的长文，调用先走热点回执与预算。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class SocialDataXArticleAdapter implements XArticleFetchPort {

    private final HotspotHttpClient httpClient;
    private final HotspotPaidCallPort paidCallPort;

    public SocialDataXArticleAdapter(HotspotHttpClient httpClient,
                                     HotspotPaidCallPort paidCallPort) {
        this.httpClient = httpClient;
        this.paidCallPort = paidCallPort;
    }

    @Override
    public Optional<XArticle> fetch(String tweetId, String articleId) {
        if (tweetId == null || tweetId.isBlank()) {
            return Optional.empty();
        }
        String apiKey = firstNonBlank(System.getenv("SOCIALDATA_API_KEY"),
                System.getProperty("socialdata.api.key"));
        if (apiKey == null) {
            throw new IllegalStateException("SOCIALDATA_API_KEY 未配置");
        }
        String base = firstNonBlank(System.getenv("SOCIALDATA_BASE_URL"),
                System.getProperty("socialdata.base.url"), "https://api.socialdata.tools")
                .replaceAll("/+$", "");
        String url = base + "/twitter/article/" + tweetId;
        HotspotPaidCallPort.PaidCallResult paid = paidCallPort.execute(
                HotspotPaidCallPort.PaidCallRequest.builder()
                        .logicalKey("x-article:" + tweetId)
                        .service("socialdata")
                        .model(null)
                        .purpose("x_article")
                        .subject("article:" + articleId)
                        .request(Map.of("article", tweetId))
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
        if (root == null || "error".equals(root.getString("status"))) {
            return Optional.empty();
        }
        JSONObject article = root.getJSONObject("article");
        if (article == null) {
            return Optional.empty();
        }
        article.put("postTweetId", tweetId);
        return XArticleParser.parse(article);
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
