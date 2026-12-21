package org.wwz.ai.domain.agent.runtime.tool.common;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchStage;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchToolOutput;
import org.wwz.ai.domain.agent.runtime.dto.DeepSearchResponse;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.List;

/**
 * 运行中快照不能把流式报告提前标成终态，否则刷新后会出现“已完成”与
 * 后续实时帧互相覆盖的视觉回退。
 */
public class DeepSearchStructuredResultBuilderSnapshotTest {

    @Test
    public void streamingSnapshotKeepsReportNonFinal() {
        DeepSearchStructuredResultBuilder builder =
                new DeepSearchStructuredResultBuilder("总问题");
        builder.recordFinalAnswer("总问题", "第一段报告");

        DeepSearchToolOutput snapshot = builder.buildSnapshot("", false);
        DeepSearchStage report = lastReport(snapshot);

        Assert.assertFalse(report.getIsFinal());
        Assert.assertEquals("第一段报告", report.getAnswer());
    }

    @Test
    public void terminalSnapshotMarksReportFinal() {
        DeepSearchStructuredResultBuilder builder =
                new DeepSearchStructuredResultBuilder("总问题");
        builder.recordFinalAnswer("总问题", "完整报告");

        DeepSearchToolOutput snapshot = builder.buildSnapshot("", true);

        Assert.assertTrue(lastReport(snapshot).getIsFinal());
    }

    @Test
    public void payloadCarriesReportFileMetadata() {
        DeepSearchStructuredResultBuilder builder =
                new DeepSearchStructuredResultBuilder("总问题");
        builder.setReportFileName("e2e-ds-ui.md");
        builder.setReportSaved(true);
        builder.recordFinalAnswer("总问题", "完整报告");

        ToolResultPayload payload = builder.buildPayload("");
        DeepSearchStructuredResultBuilder.DeepSearchObservationOutput observation =
                (DeepSearchStructuredResultBuilder.DeepSearchObservationOutput) payload.getLlmData();

        Assert.assertEquals("e2e-ds-ui.md", observation.getReportFileName());
        Assert.assertTrue(observation.isReportSaved());
    }

    @Test
    public void liveStagesAccumulateQueriesAndResults() {
        DeepSearchStructuredResultBuilder builder =
                new DeepSearchStructuredResultBuilder("总问题");

        DeepSearchStage firstExtend = builder.recordEvent(DeepSearchResponse.builder()
                .messageType(DeepSearchResponse.MESSAGE_TYPE_EXTEND)
                .query("总问题")
                .searchResult(DeepSearchResponse.SearchResult.builder()
                        .query(List.of("方向A"))
                        .build())
                .build());
        Assert.assertEquals(List.of("方向A"), firstExtend.getQueries());

        DeepSearchStage secondExtend = builder.recordEvent(DeepSearchResponse.builder()
                .messageType(DeepSearchResponse.MESSAGE_TYPE_EXTEND)
                .query("总问题")
                .searchResult(DeepSearchResponse.SearchResult.builder()
                        .query(List.of("方向B"))
                        .build())
                .build());
        Assert.assertEquals(List.of("方向A", "方向B"), secondExtend.getQueries());

        builder.recordEvent(DeepSearchResponse.builder()
                .messageType(DeepSearchResponse.MESSAGE_TYPE_SEARCH)
                .query("总问题")
                .searchResult(DeepSearchResponse.SearchResult.builder()
                        .query(List.of("方向A"))
                        .docs(List.of(List.of(doc("A 来源"))))
                        .build())
                .build());
        DeepSearchStage secondSearch = builder.recordEvent(DeepSearchResponse.builder()
                .messageType(DeepSearchResponse.MESSAGE_TYPE_SEARCH)
                .query("总问题")
                .searchResult(DeepSearchResponse.SearchResult.builder()
                        .query(List.of("方向B"))
                        .docs(List.of(List.of(doc("B 来源"))))
                        .build())
                .build());

        Assert.assertEquals(2, secondSearch.getResults().size());
        Assert.assertEquals("方向A", secondSearch.getResults().get(0).getQuery());
        Assert.assertEquals("A 来源", secondSearch.getResults().get(0).getDocs().get(0).getTitle());
        Assert.assertEquals("方向B", secondSearch.getResults().get(1).getQuery());
        Assert.assertEquals("B 来源", secondSearch.getResults().get(1).getDocs().get(0).getTitle());
    }

    private static DeepSearchResponse.SearchDoc doc(String title) {
        return DeepSearchResponse.SearchDoc.builder()
                .title(title)
                .link("https://example.com/" + title)
                .content(title + " 摘要")
                .build();
    }

    private static DeepSearchStage lastReport(DeepSearchToolOutput output) {
        return output.getStages().stream()
                .filter(stage -> DeepSearchStage.STAGE_REPORT.equals(stage.getStage()))
                .reduce((left, right) -> right)
                .orElseThrow(() -> new AssertionError("report stage missing"));
    }
}
