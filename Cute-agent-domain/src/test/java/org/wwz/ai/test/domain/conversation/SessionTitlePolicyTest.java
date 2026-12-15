package org.wwz.ai.test.domain.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.SessionTitlePolicy;

/**
 * 会话标题收口规则：占位标题判定与 Unicode code point 截断。
 */
public class SessionTitlePolicyTest {

    @Test
    public void firstInputTitleTrimsAndFallsBackToDefaultPlaceholder() {
        Assert.assertEquals(ExecutionLedgerConstants.DEFAULT_SESSION_TITLE,
                SessionTitlePolicy.firstInputTitle(" 新对话 "));
        Assert.assertEquals(ExecutionLedgerConstants.DEFAULT_SESSION_TITLE,
                SessionTitlePolicy.firstInputTitle("   "));
        Assert.assertEquals("首轮问题",
                SessionTitlePolicy.firstInputTitle("  首轮问题  "));
    }

    @Test
    public void isMeaningfulRejectsTrimmedPlaceholders() {
        Assert.assertFalse(SessionTitlePolicy.isMeaningful(" 新对话 "));
        Assert.assertFalse(SessionTitlePolicy.isMeaningful("   "));
        Assert.assertTrue(SessionTitlePolicy.isMeaningful("有效标题"));
    }

    @Test
    public void truncateKeepsWholeCodePoints() {
        String value = "😀".repeat(35);
        String truncated = SessionTitlePolicy.truncate(value, 30);

        Assert.assertEquals(30, truncated.codePointCount(0, truncated.length()));
        Assert.assertEquals("😀".repeat(30), truncated);
    }

    @Test
    public void truncateWithEllipsisNeverSplitsEmoji() {
        String truncated = SessionTitlePolicy.truncateWithEllipsis("😀".repeat(20), 10);

        Assert.assertEquals(10, truncated.codePointCount(0, truncated.length()));
        Assert.assertEquals("😀".repeat(9) + "…", truncated);
    }
}
