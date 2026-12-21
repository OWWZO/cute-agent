package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;

/**
 * 供应商模板标记泄漏到可见正文的回归测试。
 *
 * <p>用例文本取自 2026-12-15 真实会话 session-1797324062591-7132：
 * Hy 模型以 finish_reason=STOP、tool_call_count=0 返回了尾部
 * {@code </arg_value:6124c78e></tool_call:6124c78e></tool_calls:6124c78e>}，
 * 导致 $$$ 文件段整段判非法，附件卡不渲染。</p>
 */
public class LlmControlTagSanitizerTest {

    private static final String REAL_TAIL = """
            research/harness-00-final-synthesis.md、research/harness-01-anthropic-claude-code.md、research/harness-02-openai-codex.md、research/harness-03-open-source-coding-agents.md、research/harness-04-benchmarks-evidence.md、research/harness-05-frameworks-sdk.md</arg_value:6124c78e></tool_call:6124c78e></tool_calls:6124c78e>""";

    @Test
    public void stripsLeakedToolCallClosersFromFinalAnswer() {
        String cleaned = LlmControlTagSanitizer.sanitize(REAL_TAIL);

        Assert.assertTrue(cleaned.endsWith("research/harness-05-frameworks-sdk.md"));
        Assert.assertFalse(cleaned.contains("<"));
    }

    @Test
    public void keepsArtifactSectionParseableAfterCleanup() {
        String raw = "5 份报告已完成。\n\n$$$\n" + REAL_TAIL;

        String cleaned = LlmControlTagSanitizer.sanitize(raw);

        Assert.assertTrue(cleaned.endsWith(
                "research/harness-05-frameworks-sdk.md"));
        Assert.assertTrue(cleaned.contains("$$$"));
    }

    @Test
    public void dropsWholeToolCallEnvelopeIncludingArguments() {
        String raw = """
                正文保留。
                <tool_calls:6124c78e>
                <tool_call:6124c78e>deep_search<tool_sep:6124c78e>
                <arg_key:6124c78e>query</arg_key:6124c78e>
                <arg_value:6124c78e>harness</arg_value:6124c78e>
                </tool_call:6124c78e>
                </tool_calls:6124c78e>
                尾部正文。""";

        Assert.assertEquals("正文保留。\n\n尾部正文。",
                LlmControlTagSanitizer.sanitize(raw).replaceAll("\\n{3,}", "\n\n").trim());
    }

    @Test
    public void dropsUnclosedToolCallEnvelopeAtStreamEnd() {
        String raw = "正文。\n<tool_calls:6124c78e>\n<tool_call:6124c78e>deep_search";

        Assert.assertEquals("正文。", LlmControlTagSanitizer.sanitize(raw).trim());
    }

    @Test
    public void streamingFilterHoldsTagSplitAcrossChunks() {
        LlmControlTagSanitizer.StreamingFilter filter = new LlmControlTagSanitizer.StreamingFilter();
        StringBuilder visible = new StringBuilder();

        visible.append(filter.append("报告已生成。$$$ a.md</arg_val"));
        visible.append(filter.append("ue:6124c78e></tool_call:6124c78e>"));
        visible.append(filter.finish());

        Assert.assertEquals("报告已生成。$$$ a.md", visible.toString());
    }

    @Test
    public void streamingFilterDoesNotEmitPartialTagToClient() {
        LlmControlTagSanitizer.StreamingFilter filter = new LlmControlTagSanitizer.StreamingFilter();

        String first = filter.append("正文 <tool");
        Assert.assertEquals("正文 ", first);

        String second = filter.append("_calls:6124c78e>payload");
        Assert.assertEquals("", second);
    }

    @Test
    public void plainTextWithAngleBracketsIsPreserved() {
        String raw = "比较 a < b 与 x > y，保留正文。";

        Assert.assertEquals(raw, LlmControlTagSanitizer.sanitize(raw));
    }

    @Test
    public void standaloneThinkTagIsStrippedButBodyKept() {
        // think 正文由 ReasoningContentExtractor 分流；这里只清孤立标签，
        // 不能把思考内容整段吞掉。
        Assert.assertEquals("内部推理",
                LlmControlTagSanitizer.sanitize("<think:6124c78e>内部推理</think:6124c78e>"));
    }

    @Test
    public void markdownCodeWithGenericTagsIsPreserved() {
        String raw = "示例：<div class=\"x\">hi</div>";

        Assert.assertEquals(raw, LlmControlTagSanitizer.sanitize(raw));
    }

    @Test
    public void proseMentioningProtocolTagsIsPreserved() {
        // 用户问“harness 支持什么协议”时，正文会正常讨论 <tool_call> 写法。
        String raw = "Hy 的模板使用 <tool_call> 和 <arg_value> 这类标记。";

        Assert.assertEquals(raw, LlmControlTagSanitizer.sanitize(raw));
    }

    @Test
    public void streamingFilterReleasesBodyWhenUnclosedBlockGrowsPastLimit() {
        LlmControlTagSanitizer.StreamingFilter filter = new LlmControlTagSanitizer.StreamingFilter();
        StringBuilder visible = new StringBuilder();

        visible.append(filter.append("<tool_calls:6124c78e>"));
        for (int index = 0; index < 400; index++) {
            visible.append(filter.append("正文".repeat(100)));
        }

        // 模型一直不闭合：正文必须被放出来，不能永远停在缓冲区。
        Assert.assertTrue(visible.length() > 0);
        Assert.assertFalse(visible.toString().contains("<tool_calls"));

        // 未闭合块整体丢弃，不能把参数垃圾当正文。
        visible.append(filter.finish());
        Assert.assertFalse(visible.toString().contains("<tool_calls"));
    }

    @Test
    public void streamingFilterHandlesManySmallChunksWithoutQuadraticGrowth() {
        LlmControlTagSanitizer.StreamingFilter filter = new LlmControlTagSanitizer.StreamingFilter();
        String chunk = "普通正文，没有控制标记。";
        StringBuilder visible = new StringBuilder();
        long startedAt = System.nanoTime();

        for (int index = 0; index < 20_000; index++) {
            visible.append(filter.append(chunk));
        }
        visible.append(filter.finish());

        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
        Assert.assertEquals(chunk.repeat(20_000), visible.toString());
        Assert.assertTrue("长输出流式清洗不应退化成 O(n^2)，实际耗时 " + elapsedMs + "ms",
                elapsedMs < 5_000L);
    }
}
