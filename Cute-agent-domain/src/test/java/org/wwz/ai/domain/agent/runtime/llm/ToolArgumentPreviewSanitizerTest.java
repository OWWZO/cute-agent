package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;

import java.util.Map;

public class ToolArgumentPreviewSanitizerTest {

    @Test
    public void redactsSecretLikeTextWithoutJsonStructure() {
        Assert.assertEquals("[REDACTED]",
                ToolArgumentPreviewSanitizer.sanitize("sk-1234567890abcdef"));
        Assert.assertEquals("[REDACTED]",
                ToolArgumentPreviewSanitizer.sanitize("Bearer 1234567890abcdef"));
    }

    @Test
    public void redactsSensitiveMapKeys() {
        Map<String, Object> result = ToolArgumentPreviewSanitizer.sanitizeMap(Map.of(
                "apiKey", "sk-1234567890abcdef",
                "safe", "hello"));

        Assert.assertEquals("[REDACTED]", result.get("apiKey"));
        Assert.assertEquals("hello", result.get("safe"));
    }

    @Test
    public void redactsSecretLikeValuesUnderNonSensitiveKeys() {
        Map<String, Object> result = ToolArgumentPreviewSanitizer.sanitizeMap(Map.of(
                "note", "sk-1234567890abcdef",
                "header", "Bearer 1234567890abcdef"));

        Assert.assertEquals("[REDACTED]", result.get("note"));
        Assert.assertEquals("[REDACTED]", result.get("header"));
    }

    @Test
    public void redactsSensitiveKeysInIncompleteJsonAndTruncatesPreview() {
        String partial = ToolArgumentPreviewSanitizer.sanitize(
                "{\"api_key\":\"super-secret\",\"path\":\"notes.md\"",
                200);
        Assert.assertTrue(partial.contains("[REDACTED]"));
        Assert.assertFalse(partial.contains("super-secret"));

        String longText = "a".repeat(80);
        String truncated = ToolArgumentPreviewSanitizer.sanitize(longText, 30);
        Assert.assertTrue(truncated.endsWith(ToolArgumentPreviewSanitizer.TRUNCATED));
        Assert.assertTrue(truncated.length() <= 30);
    }
}
