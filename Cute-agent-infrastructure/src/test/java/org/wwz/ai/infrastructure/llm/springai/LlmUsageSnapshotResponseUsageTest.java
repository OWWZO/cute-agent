package org.wwz.ai.infrastructure.llm.springai;

import com.openai.models.responses.ResponseUsage;
import com.openai.core.JsonValue;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.LlmUsageSnapshot;

import java.util.Map;

import static org.junit.Assert.assertEquals;

public class LlmUsageSnapshotResponseUsageTest {

    @Test
    public void readsKotlinResponseUsageAccessors() {
        ResponseUsage usage = JsonValue.from(Map.of(
                        "input_tokens", 120,
                        "input_tokens_details", Map.of(
                                "cached_tokens", 40,
                                "cache_write_tokens", 0),
                        "output_tokens", 30,
                        "output_tokens_details", Map.of("reasoning_tokens", 12),
                        "total_tokens", 150))
                .convert(ResponseUsage.class);

        LlmUsageSnapshot snapshot = LlmUsageSnapshot.fromObject(usage);

        assertEquals(Integer.valueOf(120), snapshot.getPromptTokens());
        assertEquals(Integer.valueOf(30), snapshot.getCompletionTokens());
        assertEquals(Integer.valueOf(150), snapshot.getTotalTokens());
        assertEquals(Integer.valueOf(40), snapshot.getCachedPromptTokens());
        assertEquals("上游明确返回 0 必须保留为 0", Integer.valueOf(0), snapshot.getCacheWritePromptTokens());
        assertEquals(Integer.valueOf(12), snapshot.getReasoningTokens());
    }
}
