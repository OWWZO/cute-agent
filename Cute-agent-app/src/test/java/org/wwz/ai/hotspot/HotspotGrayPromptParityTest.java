package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.events.HotspotReportFormat;
import org.wwz.ai.application.hotspot.events.HotspotReportFormat.GrayCandidate;
import org.wwz.ai.application.hotspot.events.HotspotReportView;

import java.time.Instant;
import java.util.List;

public class HotspotGrayPromptParityTest {

    @Test
    public void grayJudgePromptMatchesAiHotReportFormat() {
        HotspotReportView query = new HotspotReportView(
                "新报道标题", "OpenAI 官方", true,
                Instant.parse("2026-12-26T00:00:00Z"),
                "2026-12-26T08:00:00+08:00",
                "新报道摘要", "single", "仅限企业客户",
                new HotspotReportView.Frame("OpenAI", "发布", "GPT-5.4", "2026-12-26"),
                null);
        HotspotReportView candidate = new HotspotReportView(
                "候选报道标题", "路透社", false,
                Instant.parse("2026-12-25T16:00:00Z"),
                "2026-12-26T00:00:00+08:00",
                "候选摘要", null, "候选适用条件",
                new HotspotReportView.Frame("OpenAI", "发布", "GPT-5.4", "2026-12-25"),
                null);

        String user = HotspotReportFormat.grayJudgeUser(
                query, List.of(new GrayCandidate("OpenAI 发布 GPT-5.4", 2, candidate)), false);

        Assert.assertEquals(
                "【候选 C1】（已有 2 篇报道；事实：OpenAI 发布 GPT-5.4）\n"
                        + "标题：候选报道标题\n"
                        + "来源：路透社｜发布时间：2026-12-26 00:00（北京时间）\n"
                        + "摘要：候选摘要\n"
                        + "适用条件：候选适用条件\n"
                        + "事实要素：主体=OpenAI；动作=发布；对象=GPT-5.4；日期=2026-12-25\n"
                        + "\n"
                        + "【新报道】\n"
                        + "标题：新报道标题\n"
                        + "来源：OpenAI 官方（当事方/官方）｜发布时间：2026-12-26 08:00（北京时间）\n"
                        + "摘要：新报道摘要\n"
                        + "适用条件：仅限企业客户\n"
                        + "资料范围：单一具体发生或议题\n"
                        + "事实要素：主体=OpenAI；动作=发布；对象=GPT-5.4；日期=2026-12-26\n"
                        + "\n"
                        + "判断新报道与每个候选的关系（四选一），按紧凑 JSON 输出。",
                user);
    }

    @Test
    public void storyGrayPromptUsesCoreAnchorLabel() {
        HotspotReportView query = new HotspotReportView(
                "新报道", "来源", false, null, null, null, "unknown", null, null, null);
        HotspotReportView candidate = new HotspotReportView(
                "候选报道", "来源", false, null, null, null, null, null, null, null);

        String user = HotspotReportFormat.grayJudgeUser(
                query, List.of(new GrayCandidate("核心事实", 1, candidate)), true);

        Assert.assertTrue(user.startsWith("【候选 C1】（事件核心锚点；事实：核心事实）"));
    }
}
