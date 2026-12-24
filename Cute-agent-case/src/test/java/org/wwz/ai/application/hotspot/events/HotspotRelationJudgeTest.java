package org.wwz.ai.application.hotspot.events;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayVerdict;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;

import java.time.Instant;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotRelationJudgeTest {

    private static final HotspotIndustryPack INDUSTRY = HotspotIndustryPack.builder()
            .prompts(Map.of("group-pair", "SYSTEM"))
            .build();

    @Test
    public void pairUserMatchesReferenceFormat() {
        HotspotRelationJudge.ReportView a = new HotspotRelationJudge.ReportView(
                "OpenAI 发布 GPT-5.4，API 降价 40%",
                "OpenAI 官方博客",
                true,
                Instant.parse("2026-12-01T01:00:00Z"),
                null,
                "GPT-5.4 发布，上下文 512K，输入价格下调 40%。",
                null,
                null,
                null,
                null);
        HotspotRelationJudge.ReportView b = new HotspotRelationJudge.ReportView(
                "GPT-5.4 正式发布：上下文 512K，API 降价四成",
                "TechDaily",
                false,
                Instant.parse("2026-12-01T02:20:00Z"),
                null,
                "GPT-5.4 发布，上下文 512K，输入价格下调 40%。",
                null,
                null,
                null,
                null);

        String expected = """
                【报道 A】
                标题：OpenAI 发布 GPT-5.4，API 降价 40%
                来源：OpenAI 官方博客（当事方/官方）｜发布时间：2026-12-01 09:00（历史记录，原始精度未知）
                摘要：GPT-5.4 发布，上下文 512K，输入价格下调 40%。

                【报道 B】
                标题：GPT-5.4 正式发布：上下文 512K，API 降价四成
                来源：TechDaily｜发布时间：2026-12-01 10:20（历史记录，原始精度未知）
                摘要：GPT-5.4 发布，上下文 512K，输入价格下调 40%。

                这两篇报道是什么关系？""";

        Assert.assertEquals(expected, HotspotRelationJudge.pairUser(a, b));
    }

    @Test
    public void pairUserIncludesFrameAndDateOnlyTime() {
        HotspotRelationJudge.ReportView a = new HotspotRelationJudge.ReportView(
                "标题",
                "来源",
                false,
                Instant.parse("2026-12-01T01:00:00Z"),
                "2026-12-01",
                null,
                "single",
                null,
                new HotspotRelationJudge.Frame("OpenAI", "发布", "GPT-5.4", "2026-12-01"),
                null);

        String user = HotspotRelationJudge.pairUser(a, a);

        Assert.assertTrue(user.contains("发布时间：2026-12-01（原文仅有日期，时刻未知）"));
        Assert.assertTrue(user.contains("摘要：（无）"));
        Assert.assertTrue(user.contains("资料范围：单一具体发生或议题"));
        Assert.assertTrue(user.contains("事实要素：主体=OpenAI；动作=发布；对象=GPT-5.4；日期=2026-12-01"));
    }

    @Test
    public void judgePairSendsPairPromptAndParsesVerdict() {
        HotspotModelPort port = mock(HotspotModelPort.class);
        when(port.complete(any())).thenReturn(HotspotModelPort.ModelCompletion.builder()
                .content("{\"a\":\"A\",\"b\":\"B\",\"relation\":\"SAME_STORY\","
                        + "\"difference\":\"后续进展\",\"confidence\":0.86}")
                .build());
        HotspotRelationJudge judge = new HotspotRelationJudge(port, INDUSTRY);
        HotspotRelationJudge.ReportView report = new HotspotRelationJudge.ReportView(
                "标题", "来源", false, Instant.parse("2026-12-01T01:00:00Z"), null,
                "摘要", null, null, null, null);

        HotspotRelationJudge.Verdict verdict = judge.judgePair("relation-gold:rel-001", report, report);

        ArgumentCaptor<HotspotModelPort.ModelRequest> captor =
                ArgumentCaptor.forClass(HotspotModelPort.ModelRequest.class);
        verify(port).complete(captor.capture());
        HotspotModelPort.ModelRequest request = captor.getValue();
        Assert.assertEquals("group_pair", request.getPurpose());
        Assert.assertEquals("group-pair@", request.getPromptVersion().substring(0, 11));
        Assert.assertEquals("SYSTEM", request.getSystemPrompt());
        Assert.assertEquals(HotspotRelationJudge.pairUser(report, report), request.getUserPrompt());
        Assert.assertEquals(0.0d, request.getTemperature(), 0.0d);
        Assert.assertEquals(GrayVerdict.SAME_STORY, verdict.relation());
        Assert.assertEquals(0.86d, verdict.confidence(), 0.0d);
        Assert.assertEquals("后续进展", verdict.difference());
    }

    @Test
    public void judgePairRejectsInvalidRelation() {
        HotspotModelPort port = mock(HotspotModelPort.class);
        when(port.complete(any())).thenReturn(HotspotModelPort.ModelCompletion.builder()
                .content("{\"relation\":\"MAYBE\",\"confidence\":0.5}")
                .build());
        HotspotRelationJudge judge = new HotspotRelationJudge(port, INDUSTRY);
        HotspotRelationJudge.ReportView report = new HotspotRelationJudge.ReportView(
                "标题", "来源", false, null, null, null, null, null, null, null);

        Assert.assertThrows(IllegalStateException.class,
                () -> judge.judgePair("relation-gold:rel-001", report, report));
    }
}
