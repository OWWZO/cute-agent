package org.wwz.ai.domain.agent.runtime.tool.common;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchDoc;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchStage;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchToolOutput;
import org.wwz.ai.domain.agent.runtime.dto.DeepSearchResponse;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;

import java.util.List;
import java.util.Map;

public class DeepSearchMetadataTest {

    @Test
    public void searchEventMetadataFlowsIntoOutputMapperAndObservationSources() {
        DeepSearchStructuredResultBuilder builder =
                new DeepSearchStructuredResultBuilder("问题");
        DeepSearchResponse.SearchDoc raw = DeepSearchResponse.SearchDoc.builder()
                .docType("web_page")
                .title("官方博客")
                .link("https://official.example/blog")
                .content("正文")
                .data(Map.of(
                        "publishedDate", "2026-12-18",
                        "faviconUrl", "https://official.example/favicon.ico",
                        "author", "Alice"
                ))
                .build();
        DeepSearchResponse response = DeepSearchResponse.builder()
                .messageType(DeepSearchResponse.MESSAGE_TYPE_SEARCH)
                .searchResult(DeepSearchResponse.SearchResult.builder()
                        .query(List.of("官方博客"))
                        .docs(List.of(List.of(raw)))
                        .build())
                .build();

        DeepSearchStage stage = builder.recordEvent(response);
        Assert.assertNotNull(stage);

        DeepSearchToolOutput output = builder.buildSnapshot("", false);
        DeepSearchDoc doc = output.getStages().stream()
                .filter(item -> DeepSearchStage.STAGE_SEARCH.equals(item.getStage()))
                .findFirst()
                .orElseThrow()
                .getResults().get(0).getDocs().get(0);
        Assert.assertEquals("2026-12-18", doc.getPublishedDate());
        Assert.assertEquals("https://official.example/favicon.ico", doc.getFaviconUrl());
        Assert.assertEquals("Alice", doc.getAuthor());

        DeepSearchResponse canonical = DeepSearchStageEventMapper.toResponse(
                "问题", List.of(), stage);
        DeepSearchResponse.SearchDoc mapped = canonical.getSearchResult()
                .getDocs().get(0).get(0);
        Assert.assertEquals("2026-12-18", mapped.getPublishedDate());
        Assert.assertEquals("https://official.example/favicon.ico", mapped.getFaviconUrl());
        Assert.assertEquals("Alice", mapped.getAuthor());

        Map<String, Object> resultMap = DeepSearchStageEventMapper.toResultMap(canonical);
        String serialized = JSON.toJSONString(resultMap);
        Assert.assertTrue(serialized.contains("\"publishedDate\":\"2026-12-18\""));
        Assert.assertTrue(serialized.contains("\"faviconUrl\":\"https://official.example/favicon.ico\""));
        Assert.assertTrue(serialized.contains("\"author\":\"Alice\""));
    }

    @Test
    public void observationProjectsSourceYearOnlyWhenDateIsKnown() {
        DeepSearchStructuredResultBuilder builder =
                new DeepSearchStructuredResultBuilder("问题");
        builder.recordEvent(DeepSearchResponse.builder()
                .messageType(DeepSearchResponse.MESSAGE_TYPE_SEARCH)
                .searchResult(DeepSearchResponse.SearchResult.builder()
                        .query(List.of("查询"))
                        .docs(List.of(List.of(
                                DeepSearchResponse.SearchDoc.builder()
                                        .title("Known")
                                        .link("https://known.example")
                                        .content("body")
                                        .publishedDate("2026-12-18")
                                        .build(),
                                DeepSearchResponse.SearchDoc.builder()
                                        .title("Unknown")
                                        .link("https://unknown.example")
                                        .content("body")
                                        .publishedDate("unknown")
                                        .build()
                        )))
                        .build())
                .build());
        builder.recordFinalAnswer("问题", "报告");
        Object observation = builder.buildPayload("").getLlmData();
        Map<?, ?> data = JSON.parseObject(JSON.toJSONString(observation), Map.class);

        String projected = ToolObservationFormatter.format("deep_search", data);

        Assert.assertTrue(projected.contains("Known (2026) — https://known.example"));
        Assert.assertTrue(projected.contains("Unknown — https://unknown.example"));
        Assert.assertFalse(projected.contains("Unknown ("));
    }
}
