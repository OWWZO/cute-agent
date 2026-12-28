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
        Assert.assertTrue(truncated.contains(ToolArgumentPreviewSanitizer.TRUNCATED));
        Assert.assertTrue(truncated.length() <= 30);
    }

    @Test
    public void previewKeepsHeadAndTailWithinBound() {
        StringBuilder raw = new StringBuilder("{\"file_path\":\"big.ts\",\"content\":\"");
        for (int i = 1; i <= 2000; i++) {
            raw.append("line-").append(i).append("\\n");
        }
        raw.append("\"}");

        ToolArgumentPreviewSanitizer.Preview preview =
                ToolArgumentPreviewSanitizer.preview("workspace_write", raw.toString());

        Assert.assertTrue(preview.truncated());
        Assert.assertEquals(raw.length(), preview.argumentsLength());
        Assert.assertTrue(preview.text().length()
                <= ToolArgumentPreviewSanitizer.DEFAULT_MAX_LENGTH);
        // 头部保住 path，尾部是最新内容，中间明示截断。
        Assert.assertTrue(preview.text().startsWith("{\"file_path\":\"big.ts\""));
        Assert.assertTrue(preview.text().contains(ToolArgumentPreviewSanitizer.TRUNCATED));
        Assert.assertTrue(preview.text().contains("line-2000"));
        Assert.assertFalse(preview.text().contains("line-1000"));
        Assert.assertEquals(2000, preview.bodyLineCount());
    }

    @Test
    public void previewCountsGrowMonotonicallyFor2000LineWrite() {
        StringBuilder raw = new StringBuilder("{\"file_path\":\"big.ts\",\"content\":\"");
        int previousLength = 0;
        int previousLines = 0;
        String previousText = null;
        boolean sawIdenticalWindowText = false;
        for (int chunk = 1; chunk <= 20; chunk++) {
            for (int i = 0; i < 100; i++) {
                // 相同行内容：尾部窗口文本会完全不变，计数必须靠总长/行数继续长。
                raw.append("same line\\n");
            }
            ToolArgumentPreviewSanitizer.Preview preview =
                    ToolArgumentPreviewSanitizer.preview("write", raw.toString());
            Assert.assertTrue(preview.text().length()
                    <= ToolArgumentPreviewSanitizer.DEFAULT_MAX_LENGTH);
            Assert.assertTrue(preview.argumentsLength() > previousLength);
            Assert.assertEquals(chunk * 100, preview.bodyLineCount());
            Assert.assertTrue(preview.bodyLineCount() > previousLines);
            if (preview.text().equals(previousText)) {
                sawIdenticalWindowText = true;
            }
            previousLength = preview.argumentsLength();
            previousLines = preview.bodyLineCount();
            previousText = preview.text();
        }
        Assert.assertEquals(2000, previousLines);
        Assert.assertTrue("相同内容时窗口文本应出现不变帧，证明不能只靠文本去重",
                sawIdenticalWindowText);
    }

    @Test
    public void previewRedactsSecretsInTailWindow() {
        String padding = "x".repeat(6000);
        // 已闭合敏感值落在尾部窗口里。
        String closed = "{\"content\":\"" + padding
                + "\",\"api_key\":\"tail-secret-value\"}";
        ToolArgumentPreviewSanitizer.Preview closedPreview =
                ToolArgumentPreviewSanitizer.preview("write", closed);
        Assert.assertFalse(closedPreview.text().contains("tail-secret-value"));
        Assert.assertTrue(closedPreview.text().contains("[REDACTED]"));

        // 未闭合敏感值（正在生成）：整段脱敏，尾巴不能露出。
        String unclosed = "{\"content\":\"" + padding
                + "\",\"password\":\"still-typing-secret";
        ToolArgumentPreviewSanitizer.Preview unclosedPreview =
                ToolArgumentPreviewSanitizer.preview("write", unclosed);
        Assert.assertFalse(unclosedPreview.text().contains("still-typing-secret"));

        // 超长敏感值：键在被省略的中间段，窗口里也不能剩值片段。
        String huge = "{\"password\":\"" + "p".repeat(6000) + "end-marker";
        ToolArgumentPreviewSanitizer.Preview hugePreview =
                ToolArgumentPreviewSanitizer.preview("write", huge);
        Assert.assertFalse(hugePreview.text().contains("end-marker"));
        Assert.assertFalse(hugePreview.text().contains("pppp"));

        // 密钥形态文本落在尾部窗口里同样脱敏。
        String secretLike = "{\"content\":\"" + padding + " sk-1234567890abcdef";
        ToolArgumentPreviewSanitizer.Preview secretPreview =
                ToolArgumentPreviewSanitizer.preview("write", secretLike);
        Assert.assertFalse(secretPreview.text().contains("sk-1234567890abcdef"));
    }

    @Test
    public void stableTextIsMonotonicAndNeverLeaksSplitSecrets() {
        String[] cumulative = {
                "{\"content\":\"hello sk-",
                "{\"content\":\"hello sk-abc",
                "{\"content\":\"hello sk-abcdefghij rest\",\"password\":\"sec",
                "{\"content\":\"hello sk-abcdefghij rest\",\"password\":\"secret-value\",\"note\":\"Bear",
                "{\"content\":\"hello sk-abcdefghij rest\",\"password\":\"secret-value\",\"note\":\"Bearer abc",
                "{\"content\":\"hello sk-abcdefghij rest\",\"password\":\"secret-value\",\"note\":\"Bearer abcdefghij end\"",
        };
        String previous = "";
        for (String raw : cumulative) {
            String stable = ToolArgumentPreviewSanitizer
                    .preview("write", raw).stableText();
            Assert.assertTrue("stable must extend previous: " + stable,
                    stable.startsWith(previous));
            Assert.assertFalse(stable.contains("sk-abc"));
            Assert.assertFalse(stable.contains("secret-value"));
            Assert.assertFalse(stable.contains("Bearer abc"));
            previous = stable;
        }
        Assert.assertTrue(previous.contains("[REDACTED]"));
    }

    @Test
    public void stableTextHoldsBackPartialSecretTail() {
        String stable = ToolArgumentPreviewSanitizer.preview("write",
                "{\"content\":\"x sk-ab").stableText();
        Assert.assertFalse(stable.contains("sk-ab"));
        Assert.assertTrue(stable.endsWith("x "));
    }

    @Test
    public void unclosedBroadAndEscapedSensitiveKeysAreRedacted() {
        String broad = ToolArgumentPreviewSanitizer.sanitize(
                "{\"myPassword\":\"hunter2-value");
        Assert.assertFalse(broad.contains("hunter2-value"));
        String escaped = ToolArgumentPreviewSanitizer.sanitize(
                "{\"pass\\u0077ord\":\"hunter2-value");
        Assert.assertFalse(escaped.contains("hunter2-value"));
    }
}
