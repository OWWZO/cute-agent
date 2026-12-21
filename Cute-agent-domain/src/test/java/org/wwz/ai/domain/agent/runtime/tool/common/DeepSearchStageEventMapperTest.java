package org.wwz.ai.domain.agent.runtime.tool.common;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchChapter;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchDoc;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchIteration;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchQueryResult;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchStage;
import org.wwz.ai.domain.agent.runtime.dto.DeepSearchResponse;

import java.util.List;
import java.util.Map;

public class DeepSearchStageEventMapperTest {

    @Test
    public void chapterStageCarriesStreamingAndProcessStateIntoResponseAndMap() {
        DeepSearchStage stage = DeepSearchStage.chapterSummary(
                "C1",
                "章节一",
                "正文",
                1,
                "章节总结",
                List.of("query-1"),
                List.of(DeepSearchQueryResult.of(
                        "query-1",
                        List.of(DeepSearchDoc.of("标题", "https://example.com", "摘要", "web")))
                )
        );
        stage.setChapterStreaming(true);
        DeepSearchChapter chapter = DeepSearchChapter.of(
                "C1", "章节一", "正文", 1, List.of("query-1"),
                List.of(), "章节总结", "completed");

        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(chapter), stage);
        Map<String, Object> resultMap = DeepSearchStageEventMapper.toResultMap(response);

        Assert.assertFalse(response.getIsFinal());
        Assert.assertTrue(response.getSearchFinish());
        Assert.assertTrue(response.getChapterStreaming());
        Assert.assertEquals(Boolean.FALSE, resultMap.get("isFinal"));
        Assert.assertEquals(Boolean.TRUE, resultMap.get("chapterStreaming"));
        Assert.assertEquals("章节总结", resultMap.get("answer"));
    }

    @Test
    public void reportStageIsTheOnlyFinalStage() {
        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(), DeepSearchStage.report("完整报告"));

        Assert.assertTrue(response.getIsFinal());
        Assert.assertTrue(response.getSearchFinish());
        Assert.assertEquals("完整报告", response.getAnswer());
    }

    @Test
    public void reportStageCarriesChaptersWithoutQueryResults() {
        DeepSearchChapter chapter = DeepSearchChapter.of(
                "C1", "章节一", "正文", 1, List.of("query-1"),
                List.of(), "章节总结", "completed");

        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(chapter), DeepSearchStage.report("完整报告"));

        Assert.assertNotNull(response.getSearchResult());
        Assert.assertEquals(1, response.getSearchResult().getChapters().size());
        Map<String, Object> resultMap = DeepSearchStageEventMapper.toResultMap(response);
        Map<?, ?> searchResult = (Map<?, ?>) resultMap.get("searchResult");
        Assert.assertEquals(1, ((List<?>) searchResult.get("chapters")).size());
    }

    @Test
    public void reportFileInfoUsesTheSameResultMapShapeAsHistory() {
        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(), DeepSearchStage.report("完整报告"));
        response.setFileInfo(List.of(Map.of(
                "fileName", "研究报告.md",
                "ossUrl", "https://files.example.com/report.md",
                "domainUrl", "https://preview.example.com/report.md"
        )));

        Map<String, Object> resultMap = DeepSearchStageEventMapper.toResultMap(response);

        Assert.assertTrue(resultMap.get("fileInfo") instanceof List<?>);
        Assert.assertEquals(
                "研究报告.md",
                ((Map<?, ?>) ((List<?>) resultMap.get("fileInfo")).get(0)).get("fileName")
        );
    }

    @Test
    public void searchStageKeepsCompletedChapterSummary() {
        DeepSearchChapter chapter = DeepSearchChapter.of(
                "C1", "章节一", "正文", 1, List.of("query-1"),
                List.of(), "章节总结", "completed");
        DeepSearchStage searchStage = DeepSearchStage.search(List.of(
                DeepSearchQueryResult.of("query-1", List.of(
                        DeepSearchDoc.of("标题", "https://example.com", "摘要", "web")))));

        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(chapter), searchStage);

        Assert.assertEquals(
                "章节总结",
                response.getSearchResult().getChapters().get(0).getChapterSummary()
        );
        Map<String, Object> resultMap = DeepSearchStageEventMapper.toResultMap(response);
        Map<?, ?> result = (Map<?, ?>) resultMap.get("searchResult");
        Map<?, ?> mapped = (Map<?, ?>) ((List<?>) result.get("chapters")).get(0);
        Assert.assertEquals("章节总结", mapped.get("chapterSummary"));
    }

    @Test
    public void chapterSummaryStageCarriesExistingChapters() {
        DeepSearchChapter first = DeepSearchChapter.of(
                "C1", "章节一", "正文一", 1, List.of("query-1"),
                List.of(), "总结一", "completed");
        DeepSearchChapter second = DeepSearchChapter.of(
                "C2", "章节二", "正文二", 2, List.of("query-2"),
                List.of(), "总结二", "completed");
        DeepSearchStage stage = DeepSearchStage.chapterSummary(
                "C2", "章节二", "正文二", 2, "总结二",
                List.of("query-2"), List.of());

        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(first, second), stage);

        Assert.assertEquals(2, response.getSearchResult().getChapters().size());
        Assert.assertEquals(
                "总结一",
                response.getSearchResult().getChapters().get(0).getChapterSummary()
        );
        Assert.assertEquals(
                "总结二",
                response.getSearchResult().getChapters().get(1).getChapterSummary()
        );
    }

    @Test
    public void iterationTraceSurvivesResponseAndResultMapRoundTrip() {
        DeepSearchStage stage = DeepSearchStage.chapterSummary(
                "C1",
                "章节一",
                "正文",
                1,
                "总结",
                List.of("query-1"),
                List.of()
        );
        stage.setIterations(List.of(DeepSearchIteration.builder()
                .round(1)
                .review(DeepSearchIteration.Review.builder()
                        .sufficient(false)
                        .gaps(List.of("缺少 2025 年数据"))
                        .build())
                .search(DeepSearchIteration.Search.builder()
                        .queries(List.of("2025 数据"))
                        .addedSources(List.of(DeepSearchIteration.Source.builder()
                                .id("R1-S1")
                                .title("来源")
                                .url("https://example.com")
                                .build()))
                        .droppedSourceIds(List.of("R1-S2"))
                        .build())
                .edit(DeepSearchIteration.Edit.builder()
                        .applied(true)
                        .baseVersion(0)
                        .summaryVersion(1)
                        .ops(List.of(DeepSearchIteration.Op.builder()
                                .action("replace")
                                .reason("补充数据")
                                .before("旧")
                                .after("新")
                                .build()))
                        .build())
                .build()));
        stage.setStopReason("SUFFICIENT");
        stage.setSummaryVersion(1);
        DeepSearchChapter chapter = DeepSearchChapter.of(
                "C1", "章节一", "正文", 1, List.of("query-1"),
                List.of(), "总结", "completed");
        chapter.setIterations(stage.getIterations());
        chapter.setStopReason("SUFFICIENT");
        chapter.setSummaryVersion(1);

        DeepSearchResponse response = DeepSearchStageEventMapper.toResponse(
                "总问题", List.of(chapter), stage);
        Map<String, Object> resultMap = DeepSearchStageEventMapper.toResultMap(response);

        Assert.assertEquals(1, response.getIterations().size());
        Assert.assertEquals("SUFFICIENT", response.getStopReason());
        Assert.assertEquals(Integer.valueOf(1), response.getSummaryVersion());
        Assert.assertTrue(resultMap.get("iterations") instanceof List<?>);
        Map<?, ?> searchResult = (Map<?, ?>) resultMap.get("searchResult");
        Map<?, ?> mappedChapter = (Map<?, ?>) ((List<?>) searchResult.get("chapters")).get(0);
        Assert.assertTrue(mappedChapter.get("iterations") instanceof List<?>);
        Assert.assertEquals("SUFFICIENT", mappedChapter.get("stopReason"));
    }
}
