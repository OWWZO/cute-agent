package org.wwz.ai.test.domain.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.GeneratedTitleParser;

import java.util.Optional;

/**
 * 模型输出清洗：只接受可展示的短标题，其余一律回落到 empty。
 */
public class GeneratedTitleParserTest {

    @Test
    public void parsesPlainJson() {
        Assert.assertEquals(Optional.of("订单接口超时排查"),
                GeneratedTitleParser.parse("{\"title\":\"订单接口超时排查\"}", 40));
    }

    @Test
    public void parsesFencedJson() {
        String raw = "```json\n{\"title\": \"订单接口超时排查\"}\n```";
        Assert.assertEquals(Optional.of("订单接口超时排查"),
                GeneratedTitleParser.parse(raw, 40));
    }

    @Test
    public void stripsThinkBlock() {
        String raw = "<think>先想想怎么总结</think>\n{\"title\":\"订单接口超时排查\"}";
        Assert.assertEquals(Optional.of("订单接口超时排查"),
                GeneratedTitleParser.parse(raw, 40));
    }

    @Test
    public void fallsBackToFirstNonBlankLine() {
        Assert.assertEquals(Optional.of("订单接口超时排查"),
                GeneratedTitleParser.parse("\n订单接口超时排查\n因为它连接超时", 40));
    }

    @Test
    public void stripsQuotesAndTrailingPunctuation() {
        Assert.assertEquals(Optional.of("订单接口超时排查"),
                GeneratedTitleParser.parse("“订单接口超时排查。”", 40));
    }

    @Test
    public void rejectsEmptyAndPunctuationOnlyOutput() {
        Assert.assertTrue(GeneratedTitleParser.parse("", 40).isEmpty());
        Assert.assertTrue(GeneratedTitleParser.parse("   \n ", 40).isEmpty());
        Assert.assertTrue(GeneratedTitleParser.parse("？？？", 40).isEmpty());
    }

    @Test
    public void rejectsGenericTitles() {
        Assert.assertTrue(GeneratedTitleParser.parse("{\"title\":\"新会话\"}", 40).isEmpty());
        Assert.assertTrue(GeneratedTitleParser.parse("{\"title\":\"用户请求\"}", 40).isEmpty());
    }

    @Test
    public void truncatesWithEllipsis() {
        Optional<String> parsed = GeneratedTitleParser.parse(
                "{\"title\":\"这是一个非常非常长的会话标题需要被截断\"}", 10);
        Assert.assertTrue(parsed.isPresent());
        Assert.assertEquals(10, parsed.get().length());
        Assert.assertTrue(parsed.get().endsWith("…"));
    }

    @Test
    public void truncatesEmojiWithoutSplittingSurrogatePair() {
        String title = "😀".repeat(5) + "a" + "😀".repeat(10);
        Optional<String> parsed = GeneratedTitleParser.parse("{\"title\":\"" + title + "\"}", 10);
        Assert.assertTrue(parsed.isPresent());
        String value = parsed.get();
        Assert.assertEquals(10, value.codePointCount(0, value.length()));
        Assert.assertTrue(value.endsWith("…"));
        for (int i = 0; i < value.length(); i++) {
            if (Character.isHighSurrogate(value.charAt(i))) {
                Assert.assertTrue(i + 1 < value.length()
                        && Character.isLowSurrogate(value.charAt(i + 1)));
            }
        }
    }

    @Test
    public void treatsAutoTypeFieldAsPlainJsonText() {
        Optional<String> parsed = GeneratedTitleParser.parse(
                "{\"@type\":\"java.lang.Runtime\",\"title\":\"安全解析测试\"}", 40);
        Assert.assertEquals(Optional.of("安全解析测试"), parsed);
    }

    @Test
    public void rejectsOversizedModelOutput() {
        String oversized = "{\"title\":\"" + "长".repeat(5000) + "\"}";
        Assert.assertTrue(GeneratedTitleParser.parse(oversized, 40).isEmpty());
    }
}
