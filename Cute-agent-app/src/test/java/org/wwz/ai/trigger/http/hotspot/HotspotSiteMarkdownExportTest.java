package org.wwz.ai.trigger.http.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.publication.HotspotSearchService;
import org.wwz.ai.application.hotspot.publication.HotspotSiteQueryService;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public class HotspotSiteMarkdownExportTest {

    @Test
    public void exportsStructuredBodyWithCoverAndPublishedDay() {
        PublicOutletTestFixture fixture = new PublicOutletTestFixture();
        PublicItem item = PublicItem.builder()
                .articleId("item-1")
                .title("标题")
                .originalTitle("Original")
                .summary("摘要内容")
                .reason("推荐理由")
                .sourceName("示例来源")
                .url("https://source.test/item-1")
                .visibility("public")
                .participationMode("editorial")
                .channel("news")
                .bodyMode("full")
                .selected(true)
                .seat(true)
                .language("zh")
                .articleRevision(1)
                .publishedAt(Instant.parse("2026-12-22T00:00:00Z"))
                .publicationTime("2026-12-22")
                .publishedDay("2026-12-22")
                .discoveredAt(Instant.parse("2026-12-23T00:00:00Z"))
                .bodyText("正文标题 Hello world")
                .bodyHtml("""
                        <h2>正文标题</h2>
                        <p>Hello <strong>world</strong></p>
                        """)
                .strippedImages(List.of("https://img.test/strip.png"))
                .cover(Map.of(
                        "url", "https://img.test/cover.png",
                        "width", 800,
                        "height", 450,
                        "alt", "封面"))
                .build();
        fixture.addItem(item);
        HotspotSiteQueryService service = new HotspotSiteQueryService(
                fixture, new HotspotSearchService(), fixture.properties(),
                fixture.industry(), HotspotTopicCatalog.empty(), null);

        HotspotSiteQueryService.MarkdownExport export =
                service.itemMarkdown("item-1").orElseThrow();

        Assert.assertEquals("aihot-item-1.md", export.filename());
        Assert.assertEquals("""
                # 标题

                > 原标题：Original

                - 来源：示例来源
                - 发布时间：2026-12-22
                - AI热点：https://hotspot.test/hotspot/items/item-1
                - 原文：https://source.test/item-1

                ## 摘要

                摘要内容

                ## 推荐理由

                推荐理由

                ## 正文

                ![封面](https://img.test/cover.png)

                ## 正文标题

                Hello **world**""" + "\n", export.body());
    }
}
