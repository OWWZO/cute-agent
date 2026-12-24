package org.wwz.ai.application.hotspot.events;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.hotspot.events.HotspotSelectionRecallPort;
import org.wwz.ai.domain.hotspot.events.HotspotSelectionRecallPort.SelectedReport;
import org.wwz.ai.domain.hotspot.events.Int8VectorCodec;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.Relevance;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 精选新增信息判断：空池不付费、同新闻候选替换、历史归档与深度原文触发。
 */
public class HotspotSelectionValueServiceTest {

    private static final Instant NOW = Instant.now();
    private static final HotspotIndustryPack INDUSTRY = HotspotIndustryPack.builder()
            .prompts(Map.of("selection-value", "SYSTEM"))
            .build();

    private HotspotSelectionRecallPort recall;
    private HotspotModelPort model;
    private HotspotEmbeddingPort embedding;
    private HotspotSelectionValueService service;

    @Before
    public void setUp() {
        recall = mock(HotspotSelectionRecallPort.class);
        model = mock(HotspotModelPort.class);
        embedding = mock(HotspotEmbeddingPort.class);
        when(embedding.embed(anyString(), any())).thenReturn(onesBatch());
        when(recall.factHasCard(anyLong(), anyString(), any())).thenReturn(false);
        when(recall.selectedReports(any(), any(), anyString())).thenReturn(List.of());
        when(recall.reportsAround(any(), any(), anyString(), any(), any())).thenReturn(List.of());
        service = new HotspotSelectionValueService(recall, model, embedding, INDUSTRY);
    }

    @Test
    public void emptyPoolConcludesWithoutModelOrEmbedding() {
        HotspotSelectionValueService.Selection selection = service.evaluate(
                article("a-1", "OpenAI 发布 GPT-5.4", false), analysis(true), source(), null, 7L);

        Assert.assertTrue(selection.addsValue());
        Assert.assertEquals(HotspotSelectionValueService.NO_COVERAGE_REASON, selection.reason());
        verify(model, never()).complete(any());
        verify(embedding, never()).embed(anyString(), any());
    }

    @Test
    public void similarCoverageRejectedByModelKeepsReportOutOfSelection() {
        when(recall.selectedReports(any(), any(), anyString()))
                .thenReturn(List.of(candidate("c-1", 9L, "OpenAI 发布 GPT-5.4", partialVector(127))));
        when(model.complete(any())).thenReturn(completion(
                "{\"addsValue\":false,\"reason\":\"只是重复介绍已披露的能力\"}"));

        HotspotSelectionValueService.Selection selection = service.evaluate(
                article("a-2", "GPT-5.4 正式发布：上下文 512K", false), analysis(true), source(),
                null, 2L);

        Assert.assertFalse(selection.addsValue());
        Assert.assertEquals("只是重复介绍已披露的能力", selection.reason());
        Assert.assertEquals(Long.valueOf(11L), selection.receiptId());

        ArgumentCaptor<HotspotModelPort.ModelRequest> captor =
                ArgumentCaptor.forClass(HotspotModelPort.ModelRequest.class);
        verify(model).complete(captor.capture());
        HotspotModelPort.ModelRequest request = captor.getValue();
        Assert.assertEquals("selection_value", request.getPurpose());
        Assert.assertEquals("SYSTEM", request.getSystemPrompt());
        Assert.assertEquals(0.0d, request.getTemperature(), 0.0d);
        Assert.assertTrue(request.getPromptVersion().startsWith("selection-value@"));
        Assert.assertTrue(request.getUserPrompt().contains("【已公开精选参考 R1】（读者已看过的内容）"));
        Assert.assertFalse(request.getUserPrompt().contains("【原文证据】"));
    }

    @Test
    public void factAlreadyOnCardSkipsRecallAndModel() {
        when(recall.factHasCard(eq(8L), eq("a-3"), any())).thenReturn(true);

        HotspotSelectionValueService.Selection selection = service.evaluate(
                article("a-3", "OpenAI 发布 GPT-5.4", false), analysis(true), source(), null, 8L);

        Assert.assertTrue(selection.addsValue());
        Assert.assertEquals(HotspotSelectionValueService.SAME_NEWS_REASON, selection.reason());
        verify(recall, never()).selectedReports(any(), any(), anyString());
        verify(model, never()).complete(any());
    }

    @Test
    public void historicalItemWithoutCoverageIsArchivedByOriginalTime() {
        HotspotSelectionValueService.Selection selection = service.evaluate(
                article("h-1", "旧文回顾：GPT-5.4 发布", true), analysis(true), source(), null, null);

        Assert.assertTrue(selection.addsValue());
        Assert.assertEquals(HotspotSelectionValueService.HISTORICAL_REASON, selection.reason());
        verify(recall).reportsAround(any(), any(), anyString(), any(), any());
        verify(model, never()).complete(any());
    }

    @Test
    public void revisitCueAttachesFocusedBodyExcerpt() {
        when(recall.selectedReports(any(), any(), anyString()))
                .thenReturn(List.of(candidate("c-2", 10L, "OpenAI 发布 GPT-5.4", onesVector())));
        when(model.complete(any())).thenReturn(completion(
                "{\"addsValue\":true,\"reason\":\"给出了新的实测结果\"}"));

        HotspotSelectionValueService.Selection selection = service.evaluate(
                article("a-5", "上周发布的 GPT-5.4 深度解析", false), analysis(true), source(),
                null, 3L);

        Assert.assertTrue(selection.addsValue());
        ArgumentCaptor<HotspotModelPort.ModelRequest> captor =
                ArgumentCaptor.forClass(HotspotModelPort.ModelRequest.class);
        verify(model).complete(captor.capture());
        Assert.assertTrue(captor.getValue().getUserPrompt().contains("【原文证据】"));
        Assert.assertTrue(captor.getValue().getUserPrompt().contains("原文正文：支持更长上下文。"));
    }

    @Test
    public void nonSelectedMaterialIsNotJudged() {
        Assert.assertNull(service.evaluate(
                article("a-6", "OpenAI 发布 GPT-5.4", false), analysis(false), source(),
                null, null));
        verify(model, never()).complete(any());
    }

    private static Article article(String id, String title, boolean backfill) {
        Instant published = backfill ? NOW.minus(Duration.ofDays(10)) : NOW.minus(Duration.ofMinutes(30));
        return Article.builder()
                .id(id)
                .sourceId("s-1")
                .title(title)
                .publishedAt(published)
                .discoveredAt(NOW.minus(Duration.ofMinutes(10)))
                .timelineAt(published)
                .backfill(backfill)
                .bodyText("原文正文：支持更长上下文。")
                .build();
    }

    private static Analysis analysis(boolean selected) {
        return Analysis.builder()
                .articleId("a-1")
                .selected(selected)
                .relevance(Relevance.PASS)
                .titleZh("OpenAI 发布 GPT-5.4")
                .summaryZh("GPT-5.4 发布，上下文 512K。")
                .output(Map.of("scope", "single", "fact", Map.of(
                        "subject", "OpenAI", "action", "LAUNCH", "object", "GPT-5.4")))
                .build();
    }

    private static Source source() {
        return Source.builder()
                .id("s-1")
                .name("开放 AI 官方博客")
                .participationMode(ParticipationMode.EDITORIAL)
                .build();
    }

    private static SelectedReport candidate(String articleId, Long factId, String title, byte[] vector) {
        return new SelectedReport(articleId, factId, title, title,
                "GPT-5.4 发布，上下文 512K。", "TechDaily", false,
                NOW.minus(Duration.ofDays(2)), null, "single", null, "参考原文正文。", vector);
    }

    private static HotspotModelPort.ModelCompletion completion(String content) {
        return HotspotModelPort.ModelCompletion.builder()
                .receiptId(11L)
                .model("test-model")
                .content(content)
                .build();
    }

    private static HotspotEmbeddingPort.EmbeddingBatch onesBatch() {
        return HotspotEmbeddingPort.EmbeddingBatch.builder()
                .model("default")
                .available(true)
                .vectors(List.of(Collections.nCopies(256, 1.0f)))
                .build();
    }

    private static byte[] onesVector() {
        float[] values = new float[256];
        Arrays.fill(values, 1f);
        return Int8VectorCodec.encode(values);
    }

    /** 余弦落在 0.62~0.85 之间：算召回命中，但不足以触发深度原文比对。 */
    private static byte[] partialVector(int ones) {
        float[] values = new float[256];
        Arrays.fill(values, 0, ones, 1f);
        return Int8VectorCodec.encode(values);
    }

}
