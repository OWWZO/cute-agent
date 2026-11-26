package org.wwz.ai.test.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.LlmUsageSnapshot;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 优先解析接口 usage 明细。
 */
public class LlmUsageSnapshotTest {

    @Test
    public void test_fromObjectParsesResponseApiUsageShape() {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", 103);
        usage.put("completion_tokens", 48);
        usage.put("total_tokens", 151);

        Map<String, Object> promptDetails = new LinkedHashMap<>();
        promptDetails.put("cached_tokens", 12);
        promptDetails.put("cache_write_tokens", 0);
        promptDetails.put("text_tokens", 100);
        promptDetails.put("audio_tokens", 0);
        promptDetails.put("image_tokens", 3);
        usage.put("prompt_tokens_details", promptDetails);

        Map<String, Object> completionDetails = new LinkedHashMap<>();
        completionDetails.put("text_tokens", 40);
        completionDetails.put("audio_tokens", 0);
        completionDetails.put("reasoning_tokens", 8);
        usage.put("completion_tokens_details", completionDetails);

        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromObject(usage);
        Assert.assertEquals(Integer.valueOf(103), snapshot.getPromptTokens());
        Assert.assertEquals(Integer.valueOf(48), snapshot.getCompletionTokens());
        Assert.assertEquals(Integer.valueOf(151), snapshot.getTotalTokens());
        Assert.assertEquals(Integer.valueOf(12), snapshot.getCachedPromptTokens());
        Assert.assertEquals("Map 中显式 0 要保留", Integer.valueOf(0), snapshot.getCacheWritePromptTokens());
        Assert.assertEquals(Integer.valueOf(100), snapshot.getPromptTextTokens());
        Assert.assertEquals(Integer.valueOf(0), snapshot.getPromptAudioTokens());
        Assert.assertEquals(Integer.valueOf(3), snapshot.getPromptImageTokens());
        Assert.assertEquals(Integer.valueOf(40), snapshot.getCompletionTextTokens());
        Assert.assertEquals(Integer.valueOf(0), snapshot.getCompletionAudioTokens());
        Assert.assertEquals(Integer.valueOf(8), snapshot.getReasoningTokens());
    }

    @Test
    public void test_fromJsonNodeParsesSameShape() throws Exception {
        String json = """
                {
                  "prompt_tokens": 50,
                  "completion_tokens": 10,
                  "total_tokens": 60,
                  "prompt_tokens_details": {
                    "cached_tokens": 20,
                    "cache_write_tokens": 6,
                    "text_tokens": 50,
                    "audio_tokens": 0,
                    "image_tokens": 0
                  },
                  "completion_tokens_details": {
                    "text_tokens": 6,
                    "audio_tokens": 0,
                    "reasoning_tokens": 4
                  }
                }
                """;
        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromJsonNode(new ObjectMapper().readTree(json));
        Assert.assertEquals(Integer.valueOf(50), snapshot.getPromptTokens());
        Assert.assertEquals(Integer.valueOf(20), snapshot.getCachedPromptTokens());
        Assert.assertEquals(Integer.valueOf(6), snapshot.getCacheWritePromptTokens());
        Assert.assertEquals(Integer.valueOf(4), snapshot.getReasoningTokens());
        Assert.assertEquals(Integer.valueOf(6), snapshot.getCompletionTextTokens());
    }

    @Test
    public void test_mapPayloadWithJacksonNodesKeepsDetailTokens() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", mapper.getNodeFactory().numberNode(100));
        usage.put("prompt_tokens_details", mapper.readTree("{\"cached_tokens\":7,\"text_tokens\":90}"));
        usage.put("completion_tokens_details", mapper.readTree("{\"reasoning_tokens\":5}"));

        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromObject(usage);

        Assert.assertEquals("顶层 JsonNode 数值也必须可读", Integer.valueOf(100), snapshot.getPromptTokens());
        Assert.assertEquals(Integer.valueOf(7), snapshot.getCachedPromptTokens());
        Assert.assertEquals(Integer.valueOf(90), snapshot.getPromptTextTokens());
        Assert.assertEquals(Integer.valueOf(5), snapshot.getReasoningTokens());
    }

    @Test
    public void test_mergeLatestPrefersIncomingNonNull() {
        LlmUsageSnapshot base = LlmUsageSnapshot.builder()
                .promptTokens(1)
                .totalTokens(3)
                .build();
        LlmUsageSnapshot incoming = LlmUsageSnapshot.builder()
                .promptTokens(10)
                .completionTokens(20)
                .cachedPromptTokens(5)
                .cacheWritePromptTokens(2)
                .build();
        LlmUsageSnapshot merged = base.mergeLatest(incoming);
        Assert.assertEquals(Integer.valueOf(10), merged.getPromptTokens());
        Assert.assertEquals(Integer.valueOf(20), merged.getCompletionTokens());
        Assert.assertEquals(Integer.valueOf(30), merged.getTotalTokens());
        Assert.assertEquals(Integer.valueOf(5), merged.getCachedPromptTokens());
        Assert.assertEquals(Integer.valueOf(2), merged.getCacheWritePromptTokens());
    }

    @Test
    public void test_cacheWriteTokensAcceptsTopLevelAliases() {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", 10);
        usage.put("cache_creation_input_tokens", 4);
        Assert.assertEquals(Integer.valueOf(4),
                LlmUsageSnapshot.fromObject(usage).getCacheWritePromptTokens());

        Map<String, Object> camelCase = new LinkedHashMap<>();
        camelCase.put("prompt_tokens", 10);
        camelCase.put("cacheWriteInputTokens", 3);
        Assert.assertEquals(Integer.valueOf(3),
                LlmUsageSnapshot.fromObject(camelCase).getCacheWritePromptTokens());
    }

    @Test
    public void test_cacheWriteTokensMissingStaysNull() throws Exception {
        LlmUsageSnapshot fromMap = LlmUsageSnapshot.fromObject(Map.of("prompt_tokens", 10));
        LlmUsageSnapshot fromJson = LlmUsageSnapshot.fromJsonNode(
                new ObjectMapper().readTree("{\"prompt_tokens\":10}"));

        Assert.assertNull(fromMap.getCacheWritePromptTokens());
        Assert.assertNull(fromJson.getCacheWritePromptTokens());
    }

    @Test
    public void test_fromObjectParsesRecordUsageShape() {
        UsageRecord usage = new UsageRecord(
                22,
                80,
                102,
                new PromptTokensDetails(0, 18),
                new CompletionTokenDetails(17, null, 0, null)
        );

        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromObject(usage);
        Assert.assertEquals(Integer.valueOf(80), snapshot.getPromptTokens());
        Assert.assertEquals(Integer.valueOf(22), snapshot.getCompletionTokens());
        Assert.assertEquals(Integer.valueOf(102), snapshot.getTotalTokens());
        Assert.assertEquals(Integer.valueOf(18), snapshot.getCachedPromptTokens());
        Assert.assertEquals(Integer.valueOf(0), snapshot.getPromptAudioTokens());
        Assert.assertEquals(Integer.valueOf(17), snapshot.getReasoningTokens());
        Assert.assertEquals(Integer.valueOf(0), snapshot.getCompletionAudioTokens());
    }

    @Test
    public void test_fromObjectParsesRawJsonString() {
        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromObject(
                "{\"prompt_tokens\":12,\"completion_tokens\":3,\"total_tokens\":15}");

        Assert.assertEquals(Integer.valueOf(12), snapshot.getPromptTokens());
        Assert.assertEquals(Integer.valueOf(3), snapshot.getCompletionTokens());
        Assert.assertEquals(Integer.valueOf(15), snapshot.getTotalTokens());
    }

    @Test
    public void test_nullAliasDoesNotMaskLaterAliasInJsonNode() throws Exception {
        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromJsonNode(
                new ObjectMapper().readTree("{\"prompt_tokens\":null,\"input_tokens\":7}"));

        Assert.assertEquals(Integer.valueOf(7), snapshot.getPromptTokens());
    }

    @Test
    public void test_nullAliasDoesNotMaskLaterAliasInMap() {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", null);
        usage.put("input_tokens", 42);

        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromObject(usage);

        Assert.assertEquals(Integer.valueOf(42), snapshot.getPromptTokens());
    }

    public record UsageRecord(
            Integer completionTokens,
            Integer promptTokens,
            Integer totalTokens,
            PromptTokensDetails promptTokensDetails,
            CompletionTokenDetails completionTokenDetails) {
    }

    public record PromptTokensDetails(Integer audioTokens, Integer cachedTokens) {
    }

    public record CompletionTokenDetails(
            Integer reasoningTokens,
            Integer acceptedPredictionTokens,
            Integer audioTokens,
            Integer rejectedPredictionTokens) {
    }
}
