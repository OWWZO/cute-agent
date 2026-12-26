package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.application.hotspot.reports.HotspotDailyReportService;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotDailyReportServiceTest {

    @Test
    public void selectedCandidatesComeFromPeriodReportsAndPicksFromListedItems() {
        HotspotReportRepository reports = mock(HotspotReportRepository.class);
        HotspotEventRepository events = mock(HotspotEventRepository.class);
        HotspotIndustryPack industry = mock(HotspotIndustryPack.class);
        HotspotDailyReportService service =
                new HotspotDailyReportService(reports, events, industry);
        Instant timeline = Instant.parse("2026-12-25T05:00:00Z");
        HotspotReportItem selected = HotspotReportItem.builder()
                .articleId("a-1")
                .title("迟到精选")
                .summary("摘要")
                .url("https://source.test/a-1")
                .category("ai-models")
                .tags(List.of("openai"))
                .score(new BigDecimal("86.3"))
                .selected(true)
                .eligible(true)
                .timelineAt(timeline)
                .publishedAt(timeline)
                .sourceId("s-1")
                .sourceName("来源")
                .sourceKind(SourceKind.RSS)
                .sourceTier(Tier.T1)
                .bodyMode("full")
                .firstParty(true)
                .storyId(10L)
                .build();
        HotspotIndustryPack.Category category = HotspotIndustryPack.Category.builder()
                .key("ai-models")
                .label("大模型")
                .section("行业动态")
                .build();

        when(reports.find(eq(ReportKind.DAILY), anyString())).thenReturn(Optional.empty());
        when(reports.listKeys(ReportKind.DAILY)).thenReturn(List.of());
        when(reports.listDailies(anyString(), anyString())).thenReturn(List.of());
        when(reports.listedItems(any(), any())).thenReturn(List.of());
        when(reports.periodReports(any(), any())).thenReturn(List.of(selected));
        when(reports.save(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(events.listStoryRefsByArticles(any())).thenReturn(List.of());
        when(industry.getSelection())
                .thenReturn(org.wwz.ai.domain.hotspot.selection.SelectionConfig.builder().build());
        when(industry.getCategories()).thenReturn(List.of(category));
        when(industry.category("ai-models")).thenReturn(category);

        HotspotDailyReportService.DailyResult result = service.compose("2026-12-26", "test");

        Assert.assertEquals(1, result.getEntries());
        verify(reports).periodReports(any(), any());
        verify(reports).listedItems(any(), any());
        ArgumentCaptor<Report> saved = ArgumentCaptor.forClass(Report.class);
        verify(reports).save(saved.capture(), eq("test"));
        JSONObject content = JSONObject.parseObject(JSONObject.toJSONString(saved.getValue().getContent()));
        Assert.assertEquals(1, content.getJSONObject("metrics").getIntValue("totalEvents"));
        Assert.assertTrue(content.getJSONArray("sections").toJSONString().contains("a-1"));
    }

    @Test
    public void releaseEvidenceAlignsLeadCategoryIntoReleaseSectionAndCountsRelease() {
        HotspotReportRepository reports = mock(HotspotReportRepository.class);
        HotspotEventRepository events = mock(HotspotEventRepository.class);
        HotspotIndustryPack industry = mock(HotspotIndustryPack.class);
        HotspotDailyReportService service =
                new HotspotDailyReportService(reports, events, industry);
        Instant timeline = Instant.parse("2026-12-25T05:00:00Z");
        HotspotReportItem lead = HotspotReportItem.builder()
                .articleId("a-1")
                .title("OpenAI 推出新模型")
                .summary("摘要")
                .url("https://source.test/a-1")
                .category("ai-products")
                .tags(List.of("openai"))
                .score(new BigDecimal("88.0"))
                .selected(true)
                .eligible(true)
                .timelineAt(timeline)
                .publishedAt(timeline)
                .sourceId("s-1")
                .sourceName("媒体")
                .sourceKind(SourceKind.RSS)
                .sourceTier(Tier.T1)
                .bodyMode("full")
                .firstParty(true)
                .storyId(10L)
                .build();
        HotspotReportItem release = HotspotReportItem.builder()
                .articleId("a-2")
                .title("官方发布 GPT-5.4")
                .summary("官方摘要")
                .url("https://official.test/a-2")
                .category("ai-models")
                .tags(List.of("模型发布"))
                .score(new BigDecimal("90.0"))
                .selected(true)
                .eligible(true)
                .timelineAt(timeline)
                .publishedAt(timeline)
                .sourceId("s-2")
                .sourceName("OpenAI")
                .sourceKind(SourceKind.RSS)
                .sourceTier(Tier.T2)
                .bodyMode("full")
                .storyId(10L)
                .build();
        HotspotIndustryPack.Category products = HotspotIndustryPack.Category.builder()
                .key("ai-products").label("AI 产品").section("产品发布/更新").build();
        HotspotIndustryPack.Category models = HotspotIndustryPack.Category.builder()
                .key("ai-models").label("大模型").section("模型发布/更新").build();

        when(reports.find(eq(ReportKind.DAILY), anyString())).thenReturn(Optional.empty());
        when(reports.listKeys(ReportKind.DAILY)).thenReturn(List.of());
        when(reports.listDailies(anyString(), anyString())).thenReturn(List.of());
        when(reports.listedItems(any(), any())).thenReturn(List.of());
        when(reports.periodReports(any(), any())).thenReturn(List.of(lead, release));
        when(reports.save(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(events.listStoryRefsByArticles(any())).thenReturn(List.of());
        when(industry.getSelection())
                .thenReturn(org.wwz.ai.domain.hotspot.selection.SelectionConfig.builder().build());
        when(industry.getCategories()).thenReturn(List.of(products, models));
        when(industry.sections()).thenReturn(List.of(
                new HotspotIndustryPack.SectionDef("ai-models", "模型发布/更新"),
                new HotspotIndustryPack.SectionDef("ai-products", "产品发布/更新")));
        when(industry.sectionKeyOf("ai-models")).thenReturn("ai-models");
        when(industry.sectionKeyOf("ai-products")).thenReturn("ai-products");
        when(industry.releaseCategory()).thenReturn("ai-models");
        when(industry.releaseTag()).thenReturn("模型发布");
        when(industry.releaseLeadCategory()).thenReturn("ai-products");
        when(industry.isRelease(any(), any())).thenAnswer(inv -> {
            Object tags = inv.getArgument(1);
            return "ai-models".equals(inv.getArgument(0)) && String.valueOf(tags).contains("模型发布");
        });

        service.compose("2026-12-26", "test");

        ArgumentCaptor<Report> saved = ArgumentCaptor.forClass(Report.class);
        verify(reports).save(saved.capture(), eq("test"));
        JSONObject content = JSONObject.parseObject(JSONObject.toJSONString(saved.getValue().getContent()));
        Assert.assertEquals(1, content.getJSONObject("metrics").getIntValue("modelsReleased"));
        String sections = content.getJSONArray("sections").toJSONString();
        Assert.assertTrue(sections.contains("\"release\":true"));
        Assert.assertTrue(sections.contains("模型发布/更新"));
    }
}

