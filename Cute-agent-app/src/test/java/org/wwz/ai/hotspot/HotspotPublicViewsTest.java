package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.publication.HotspotPublicViews;
import org.wwz.ai.application.hotspot.publication.HotspotMediaUrls;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public class HotspotPublicViewsTest {

    @Test
    public void showsPostOnlyWhenFullAndNotSuppressed() {
        PublicItem full = item().channel("x").bodyMode("full").suppressOriginal(false).build();
        PublicItem suppressed = item().channel("x").bodyMode("full").suppressOriginal(true).build();
        PublicItem summary = item().channel("x").bodyMode("summary").suppressOriginal(false).build();
        PublicItem news = item().channel("news").bodyMode("full").suppressOriginal(false).build();

        Assert.assertTrue(HotspotPublicViews.showsPost(full));
        Assert.assertFalse(HotspotPublicViews.showsPost(suppressed));
        Assert.assertFalse(HotspotPublicViews.showsPost(summary));
        Assert.assertFalse(HotspotPublicViews.showsPost(news));
    }

    @Test
    public void markdownAvailableRequiresPublicSummaryOrBody() {
        Assert.assertFalse(HotspotPublicViews.markdownAvailable(
                item().visibility("summary-only").participationMode("editorial")
                        .summary("摘要").build()));
        Assert.assertFalse(HotspotPublicViews.markdownAvailable(
                item().visibility("public").participationMode("hot_signal").build()));
        Assert.assertTrue(HotspotPublicViews.markdownAvailable(
                item().visibility("public").participationMode("editorial")
                        .summary("摘要").build()));
        Assert.assertTrue(HotspotPublicViews.markdownAvailable(
                item().visibility("public").participationMode("editorial")
                        .bodyMode("full").bodyHtml("<p>正文</p>").build()));
        Assert.assertFalse(HotspotPublicViews.markdownAvailable(
                item().visibility("public").participationMode("editorial")
                        .bodyMode("summary").bodyHtml("<p>正文</p>").build()));
        Assert.assertTrue(HotspotPublicViews.markdownAvailable(
                item().visibility("public").participationMode("editorial")
                        .channel("x").bodyMode("full").suppressOriginal(false)
                        .xPost(Map.of("text", "OpenAI ships a model")).build()));
    }

    @Test
    public void stripStrippedImagesRemovesImgAndVideoPoster() {
        String html = """
                <p>正文</p>
                <img src="https://img.test/keep.png">
                <img src="https://img.test/strip.png">
                <video poster="https://img.test/poster.png"><source src="https://v.test/a.mp4"></video>
                """;
        String cleaned = HotspotPublicViews.stripStrippedImages(html,
                List.of("https://img.test/strip.png", "https://img.test/poster.png"));

        Assert.assertTrue(cleaned.contains("https://img.test/keep.png"));
        Assert.assertFalse(cleaned.contains("https://img.test/strip.png"));
        Assert.assertFalse(cleaned.contains("poster="));
        Assert.assertTrue(cleaned.contains("https://v.test/a.mp4"));
    }

    @Test
    public void stripStrippedImagesCleansEmptyPictureLinkAndFigure() {
        String html = """
                <p>正文</p>
                <figure><img src="https://img.test/strip.png"><figcaption></figcaption></figure>
                <a href="https://example.com"><img src="https://img.test/strip.png"></a>
                """;
        String cleaned = HotspotPublicViews.stripStrippedImages(html,
                List.of("https://img.test/strip.png"));

        Assert.assertEquals("<p>正文</p>", cleaned);
    }

    @Test
    public void coverUsesStructuredCoverAndHonorsStrippedImages() {
        PublicItem item = item().bodyHtml("<p>正文</p>").cover(Map.of(
                "url", "https://img.test/cover.png",
                "width", 800,
                "height", 450,
                "alt", "封面")).build();
        Object cover = HotspotMediaUrls.filterCover(item.getCover(), List.of());
        String html = HotspotMediaUrls.withCover(item.getBodyHtml(), cover,
                HotspotMediaUrls.hasPicture(item.getBodyHtml()));

        Assert.assertEquals("<figure><img src=\"https://img.test/cover.png\" alt=\"封面\""
                + " width=\"800\" height=\"450\"></figure><p>正文</p>", html);
        Assert.assertNull(HotspotMediaUrls.filterCover(item.getCover(),
                List.of("https://img.test/cover.png")));
    }

    @Test
    public void textToHtmlEscapesAndSplitsParagraphs() {
        String html = HotspotPublicViews.textToHtml("a < b\n\n第二行 & 更多");

        Assert.assertEquals("<p>a &lt; b</p><p>第二行 &amp; 更多</p>", html);
        Assert.assertNull(HotspotPublicViews.textToHtml("  \n "));
    }

    @Test
    public void textToHtmlParsesMarkdownSubset() {
        String html = HotspotPublicViews.textToHtml(
                "# 标题\n\n- one\n- two\n\n> quote\n\n**bold** [link](https://x.test/a) https://y.test");

        Assert.assertEquals("<h2>标题</h2><ul><li>one</li><li>two</li></ul>"
                + "<blockquote><p>quote</p></blockquote>"
                + "<p><strong>bold</strong> "
                + "<a href=\"https://x.test/a\" target=\"_blank\" rel=\"noopener noreferrer nofollow\">link</a> "
                + "<a href=\"https://y.test\" target=\"_blank\" rel=\"noopener noreferrer nofollow\">https://y.test</a>"
                + "</p>", html);
    }

    @Test
    public void isChineseTextPrefersDeclaredLanguageThenScriptRatio() {
        Assert.assertTrue(HotspotPublicViews.isChineseText("OpenAI 发布新模型", "zh-CN"));
        Assert.assertFalse(HotspotPublicViews.isChineseText("OpenAI 发布新模型", "en"));
        Assert.assertTrue(HotspotPublicViews.isChineseText("OpenAI 发布新模型", null));
        Assert.assertFalse(HotspotPublicViews.isChineseText("OpenAI releases model", null));
        Assert.assertFalse(HotspotPublicViews.isChineseText("OpenAI の発表", null));
    }

    @Test
    public void xViewCompactKeepsAvatarSrcSetAndUsesCardForMultipleImages() {
        Map<String, Object> view = HotspotPublicViews.xView(postWithMedia(), null, null,
                properties(), Instant.parse("2026-12-25T00:00:00Z"), true, true);

        Assert.assertNotNull(view);
        Assert.assertTrue(String.valueOf(view.get("avatarSrcSet")).contains("mode=avatar"));
        List<Map<String, Object>> media = media(view);
        Assert.assertEquals(2, media.size());
        Assert.assertTrue(String.valueOf(media.get(0).get("url")).contains("mode=card"));
        Assert.assertTrue(String.valueOf(media.get(0).get("fullUrl")).contains("mode=full"));
        Assert.assertTrue(String.valueOf(media.get(0).get("srcSet")).contains("mode=card"));
        Assert.assertNull(media.get(0).get("poster"));
    }

    @Test
    public void xViewDetailUsesReadingModeWithoutSrcSet() {
        Map<String, Object> view = HotspotPublicViews.xView(postWithMedia(), null, null,
                properties(), Instant.parse("2026-12-25T00:00:00Z"), false, true);

        List<Map<String, Object>> media = media(view);
        Assert.assertTrue(String.valueOf(media.get(0).get("url")).contains("mode=reading"));
        Assert.assertTrue(String.valueOf(media.get(0).get("fullUrl")).contains("mode=full"));
        Assert.assertNull(media.get(0).get("srcSet"));
    }

    @Test
    public void xViewMarkdownIsNotResponsiveAndDropsStrippedMedia() {
        PublicItem item = item()
                .channel("x")
                .bodyMode("full")
                .suppressOriginal(false)
                .strippedImages(List.of("https://img.test/b.png", "https://img.test/poster.png"))
                .xPost(Map.of(
                        "authorName", "OpenAI",
                        "handle", "OpenAI",
                        "avatarUrl", "https://img.test/avatar.png",
                        "text", "Post text",
                        "media", List.of(
                                Map.of("kind", "image", "url", "https://img.test/a.png"),
                                Map.of("kind", "image", "url", "https://img.test/b.png"),
                                Map.of("kind", "video", "url", "https://img.test/v.mp4",
                                        "poster", "https://img.test/poster.png"))))
                .build();
        Map<String, Object> view = HotspotPublicViews.xView(item, null, null,
                properties(), Instant.parse("2026-12-25T00:00:00Z"), false, false);

        Assert.assertNull(view.get("avatarSrcSet"));
        List<Map<String, Object>> media = media(view);
        Assert.assertEquals(2, media.size());
        Assert.assertTrue(String.valueOf(media.get(0).get("url")).contains("mode=thumb"));
        Assert.assertNull(media.get(0).get("fullUrl"));
        Assert.assertNull(media.get(0).get("srcSet"));
        Assert.assertEquals("video", media.get(1).get("kind"));
        Assert.assertNull(media.get(1).get("poster"));
    }

    @Test
    public void xViewPrefersSourceAuthorAvatar() {
        PublicItem item = item()
                .channel("x")
                .bodyMode("full")
                .suppressOriginal(false)
                .authorAvatarUrl("https://img.test/source-avatar.png")
                .xPost(Map.of(
                        "handle", "OpenAI",
                        "avatarUrl", "https://img.test/post-avatar.png",
                        "text", "Post text"))
                .build();
        Map<String, Object> view = HotspotPublicViews.xView(item, null, null,
                properties(), Instant.parse("2026-12-25T00:00:00Z"), true, true);

        Assert.assertTrue(String.valueOf(view.get("avatarUrl")).contains("source-avatar.png"));
        Assert.assertTrue(String.valueOf(view.get("avatarSrcSet")).contains("source-avatar.png"));
    }

    private static PublicItem postWithMedia() {
        return item()
                .channel("x")
                .bodyMode("full")
                .suppressOriginal(false)
                .xPost(Map.of(
                        "authorName", "OpenAI",
                        "handle", "OpenAI",
                        "avatarUrl", "https://img.test/avatar.png",
                        "text", "Post text",
                        "media", List.of(
                                Map.of("kind", "image", "url", "https://img.test/a.png",
                                        "width", 800, "height", 600),
                                Map.of("kind", "image", "url", "https://img.test/b.png"))))
                .build();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> media(Map<String, Object> view) {
        return (List<Map<String, Object>>) view.get("media");
    }

    private static HotspotProperties properties() {
        HotspotProperties properties = new HotspotProperties();
        properties.getMedia().setSignSecret("test-secret");
        return properties;
    }

    private static PublicItem.PublicItemBuilder item() {
        return PublicItem.builder()
                .articleId("a-1")
                .title("标题")
                .visibility("public")
                .participationMode("editorial")
                .channel("news")
                .bodyMode("summary");
    }
}
