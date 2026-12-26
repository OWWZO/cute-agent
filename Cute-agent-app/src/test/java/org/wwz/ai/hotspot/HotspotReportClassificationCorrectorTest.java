package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.reports.HotspotReportClassificationCorrector;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository.ItemClassification;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;

public class HotspotReportClassificationCorrectorTest {

    @Test
    public void movesDailyEntryToNewSectionAndRecomputesReleaseMetrics() {
        HotspotReportRepository reports = Mockito.mock(HotspotReportRepository.class);
        HotspotPublicationRepository publications = Mockito.mock(HotspotPublicationRepository.class);
        HotspotIndustryPack industry = industry();
        Report report = dailyReport();
        Mockito.when(publications.findPublication("a-1")).thenReturn(Optional.of(
                Publication.builder()
                        .articleId("a-1")
                        .category("ai-models")
                        .tags(List.of("模型发布"))
                        .build()));
        Mockito.when(reports.listContainingItem("a-1")).thenReturn(List.of(report));
        Mockito.when(reports.listClassifications(anyList())).thenReturn(List.of(
                new ItemClassification("a-1", "ai-models", List.of("模型发布")),
                new ItemClassification("a-2", "industry", List.of("融资"))));
        Mockito.when(reports.updateContent(eq(report), any(), any())).thenReturn(report);

        HotspotReportClassificationCorrector corrector =
                new HotspotReportClassificationCorrector(reports, publications, industry);

        Assert.assertTrue(corrector.correct("a-1", "归类修正"));

        ArgumentCaptor<Object> content = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        Mockito.verify(reports).updateContent(eq(report), content.capture(), reason.capture());
        Assert.assertEquals("classification a-1: 归类修正", reason.getValue());
        JSONObject updated = JSONObject.parseObject(JSONObject.toJSONString(content.getValue()));
        JSONArray sections = updated.getJSONArray("sections");
        Assert.assertEquals(2, sections.size());
        Assert.assertEquals("ai-models", sections.getJSONObject(0).getString("key"));
        Assert.assertEquals("模型发布/更新", sections.getJSONObject(0).getString("label"));
        Assert.assertEquals("a-1", sections.getJSONObject(0).getJSONArray("items")
                .getJSONObject(0).getString("itemId"));
        Assert.assertFalse(sections.getJSONObject(0).getJSONArray("items")
                .getJSONObject(0).containsKey("release"));
        Assert.assertEquals("industry", sections.getJSONObject(1).getString("key"));
        Assert.assertEquals(1, updated.getJSONObject("metrics").getIntValue("modelsReleased"));
    }

    @Test
    public void clearsThemeSummaryAndDropsEmptyGroupWhenMovingWeeklyEntry() {
        HotspotReportRepository reports = Mockito.mock(HotspotReportRepository.class);
        HotspotPublicationRepository publications = Mockito.mock(HotspotPublicationRepository.class);
        HotspotIndustryPack industry = industry();
        Report report = weeklyReport();
        Mockito.when(publications.findPublication("a-1")).thenReturn(Optional.of(
                Publication.builder()
                        .articleId("a-1")
                        .category("ai-models")
                        .tags(List.of())
                        .build()));
        Mockito.when(reports.listContainingItem("a-1")).thenReturn(List.of(report));
        Mockito.when(reports.updateContent(eq(report), any(), any())).thenReturn(report);

        HotspotReportClassificationCorrector corrector =
                new HotspotReportClassificationCorrector(reports, publications, industry);

        Assert.assertTrue(corrector.correct("a-1", "归类修正"));

        ArgumentCaptor<Object> content = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(reports).updateContent(eq(report), content.capture(), any());
        JSONObject updated = JSONObject.parseObject(JSONObject.toJSONString(content.getValue()));
        JSONArray themes = updated.getJSONArray("themes");
        Assert.assertEquals(1, themes.size());
        Assert.assertEquals("ai-models", themes.getJSONObject(0).getString("key"));
        Assert.assertEquals("模型发布/更新", themes.getJSONObject(0).getString("heading"));
        Assert.assertNull(themes.getJSONObject(0).get("summary"));
        Assert.assertEquals("a-1", themes.getJSONObject(0).getJSONArray("storyRefs")
                .getJSONObject(0).getString("itemId"));
    }

    private static HotspotIndustryPack industry() {
        return HotspotIndustryPack.builder()
                .categories(List.of(
                        HotspotIndustryPack.Category.builder()
                                .key("ai-models").label("大模型")
                                .section("模型发布/更新").build(),
                        HotspotIndustryPack.Category.builder()
                                .key("ai-products").label("AI 产品")
                                .section("产品发布/更新").build(),
                        HotspotIndustryPack.Category.builder()
                                .key("industry").label("行业")
                                .section("行业动态").build()))
                .raw(Map.of("release", Map.of(
                        "category", "ai-models",
                        "tag", "模型发布",
                        "leadCategory", "ai-products")))
                .build();
    }

    private static Report dailyReport() {
        JSONObject entry = new JSONObject();
        entry.put("itemId", "a-1");
        entry.put("title", "新模型发布");
        entry.put("official", true);
        entry.put("release", true);
        JSONObject other = new JSONObject();
        other.put("itemId", "a-2");
        other.put("title", "融资消息");
        other.put("official", true);
        JSONObject oldSection = new JSONObject();
        oldSection.put("key", "industry");
        oldSection.put("label", "行业动态");
        oldSection.put("items", List.of(entry, other));
        JSONObject content = new JSONObject();
        content.put("date", "2026-12-25");
        content.put("sections", List.of(oldSection));
        content.put("metrics", Map.of("modelsReleased", 1));
        return Report.builder()
                .id(1L)
                .kind(ReportKind.DAILY)
                .key("2026-12-25")
                .content(content)
                .generatedAt(Instant.now())
                .revision(1)
                .build();
    }

    private static Report weeklyReport() {
        JSONObject entry = new JSONObject();
        entry.put("itemId", "a-1");
        entry.put("title", "新模型发布");
        JSONObject oldTheme = new JSONObject();
        oldTheme.put("key", "industry");
        oldTheme.put("heading", "行业动态");
        oldTheme.put("summary", "本周行业综述");
        oldTheme.put("storyRefs", List.of(entry));
        JSONObject content = new JSONObject();
        content.put("themes", List.of(oldTheme));
        return Report.builder()
                .id(2L)
                .kind(ReportKind.WEEKLY)
                .key("2026-W52")
                .content(content)
                .generatedAt(Instant.now())
                .revision(1)
                .build();
    }
}
