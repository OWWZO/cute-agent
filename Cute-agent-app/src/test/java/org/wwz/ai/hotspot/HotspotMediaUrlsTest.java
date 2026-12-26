package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.publication.HotspotMediaUrls;
import org.wwz.ai.domain.hotspot.model.Article;

import java.util.List;
import java.util.Map;

public class HotspotMediaUrlsTest {

    @Test
    public void extractsArticleMediaAndSkipsTrackingImages() {
        String html = """
                <p>x</p>
                <img src="https://img.test/a.png">
                <img src="https://ids4.ad.gt/pixel.gif" width="1" height="1">
                <img src="https://img.test/tiny.png" width="1" height="1">
                <video poster="https://img.test/poster.jpg" src="https://video.twimg.com/tweet_video/1.mp4"></video>
                <video src="https://example.org/other.mp4"></video>
                """;

        List<String> urls = HotspotMediaUrls.extractRawMediaUrls(html);

        Assert.assertEquals(List.of(
                "https://img.test/a.png",
                "https://img.test/poster.jpg",
                "https://video.twimg.com/tweet_video/1.mp4"), urls);
    }

    @Test
    public void fullTextArticleIncludesCoverUnlessBodyHasPicture() {
        Article withPicture = Article.builder()
                .id("a-1")
                .revision(1)
                .bodyHtml("<p>x</p><img src=\"https://img.test/body.png\">")
                .cover(Map.of("url", "https://img.test/cover.png"))
                .xPost(Map.of("media", List.of(Map.of("url", "https://img.test/post.png"))))
                .build();

        List<String> urls = HotspotMediaUrls.articleRawMediaUrls(
                withPicture, List.of("<img src=\"https://img.test/zh.png\">"), false);

        Assert.assertTrue(urls.contains("https://img.test/body.png"));
        Assert.assertTrue(urls.contains("https://img.test/zh.png"));
        Assert.assertTrue(urls.contains("https://img.test/post.png"));
        Assert.assertFalse(urls.contains("https://img.test/cover.png"));
    }

    @Test
    public void summaryPostUsesOnlyPostMedia() {
        Article article = Article.builder()
                .id("a-1")
                .revision(1)
                .bodyHtml("<img src=\"https://img.test/body.png\">")
                .cover(Map.of("url", "https://img.test/cover.png"))
                .xPost(Map.of("media", List.of(Map.of("url", "https://img.test/post.png"))))
                .build();

        Assert.assertEquals(List.of("https://img.test/post.png"),
                HotspotMediaUrls.postRawMediaUrls(article));
    }
}
