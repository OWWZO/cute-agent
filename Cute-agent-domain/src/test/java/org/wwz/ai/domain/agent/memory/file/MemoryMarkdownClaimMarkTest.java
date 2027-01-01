package org.wwz.ai.domain.agent.memory.file;

import org.junit.Assert;
import org.junit.Test;

/** 034 审计第3阶段：quote/speaker/supersedes 标记真解析，不硬编码说话者。 */
public class MemoryMarkdownClaimMarkTest {

    @Test
    public void explicitMarksParsedAndStripped() {
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse("MEMORY.md",
                "# 核心\n\n- **称呼**: 叫王 quote:\"以后叫我王\" speaker:user kind:preference\n");
        Assert.assertEquals(1, parsed.claims().size());
        MemoryMarkdown.Claim claim = parsed.claims().get(0);
        Assert.assertEquals("以后叫我王", claim.quote());
        Assert.assertEquals("user", claim.speaker());
        Assert.assertEquals("preference", claim.kind());
        Assert.assertFalse(claim.text().contains("quote:"));
        Assert.assertFalse(claim.text().contains("speaker:"));
    }

    @Test
    public void distillLabelsGiveSpeakerAndQuote() {
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse("memory/2027-01-01.md",
                "# 每日笔记\n\n## 会话 s1\n\n- **用户**: 我喜欢喝茶\n- **结论**: 已记录偏好\n");
        Assert.assertEquals(2, parsed.claims().size());
        Assert.assertEquals("user", parsed.claims().get(0).speaker());
        Assert.assertEquals("我喜欢喝茶", parsed.claims().get(0).quote());
        Assert.assertEquals("assistant", parsed.claims().get(1).speaker());
    }

    @Test
    public void unmarkedClaimSpeakerStaysNullNotHardcodedUser() {
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse("memory/topics/x.md",
                "# 主题\n\n- **项目**: cute-agent 是开源项目\n");
        Assert.assertNull(parsed.claims().get(0).speaker());
        Assert.assertNull(parsed.claims().get(0).quote());
    }

    @Test
    public void supersedesRefParsed() {
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse("MEMORY.md",
                "# 核心\n\n- **地址**: 新地址 supersedes:旧主题\n");
        Assert.assertEquals("旧主题", parsed.claims().get(0).supersedesRef());
        Assert.assertFalse(parsed.claims().get(0).text().contains("supersedes:"));
    }
}
