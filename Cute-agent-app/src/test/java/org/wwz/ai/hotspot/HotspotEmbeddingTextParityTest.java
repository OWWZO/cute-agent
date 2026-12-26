package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.events.HotspotReportFormat;

public class HotspotEmbeddingTextParityTest {

    @Test
    public void editorialEmbeddingTextMatchesReportFormat() {
        Assert.assertEquals(
                "OpenAI launches GPT-5.4 | GPT-5.4 正式发布。摘要",
                HotspotReportFormat.reportText(
                        "GPT-5.4 正式发布", "摘要", "OpenAI launches GPT-5.4"));
        Assert.assertEquals(
                "GPT-5.4 正式发布。",
                HotspotReportFormat.reportText(
                        "GPT-5.4 正式发布", null, "GPT-5.4 正式发布"));
    }

    @Test
    public void signalEmbeddingTextMatchesTitleAndBodyFormat() {
        Assert.assertEquals(
                "OpenAI 发布 GPT-5.4。正文内容",
                HotspotReportFormat.signalText("OpenAI 发布 GPT-5.4", "正文内容"));
    }

    @Test
    public void embeddingTextTruncatesWithoutSplittingSurrogatePairs() {
        String prefix = "a".repeat(219);
        String title = prefix + "😀" + "tail";
        Assert.assertEquals(prefix, HotspotReportFormat.slice(title, 220));
    }
}
