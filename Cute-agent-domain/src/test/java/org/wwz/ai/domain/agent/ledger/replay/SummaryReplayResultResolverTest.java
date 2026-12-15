package org.wwz.ai.domain.agent.ledger.replay;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/**
 * 旧账本里已写入的模板标记必须在回放读取时被清掉，
 * 否则刷新会话后附件卡仍会整段解析失败。
 */
public class SummaryReplayResultResolverTest {

    private static final String DIRTY_SUMMARY = """
            5 份分报告已完成交叉核对，另写了总报告。

            $$$
            research/harness-00-final-synthesis.md、research/harness-01-anthropic-claude-code.md、research/harness-02-openai-codex.md、research/harness-03-open-source-coding-agents.md、research/harness-04-benchmarks-evidence.md、research/harness-05-frameworks-sdk.md</arg_value:6124c78e></tool_call:6124c78e></tool_calls:6124c78e>""";

    @Test
    public void legacyDirtySummaryYieldsArtifactKeysOnReplay() {
        SummaryReplayResultResolver.ResolvedSummary resolved =
                SummaryReplayResultResolver.resolve(DIRTY_SUMMARY);

        Assert.assertEquals(
                List.of(
                        "research/harness-00-final-synthesis.md",
                        "research/harness-01-anthropic-claude-code.md",
                        "research/harness-02-openai-codex.md",
                        "research/harness-03-open-source-coding-agents.md",
                        "research/harness-04-benchmarks-evidence.md",
                        "research/harness-05-frameworks-sdk.md"
                ),
                resolved.getArtifactKeys()
        );
        Assert.assertFalse(resolved.getSummaryText().contains("<"));
    }

    @Test
    public void cleanSummaryIsUnchanged() {
        String clean = "页面已生成。\n$$$\nsite/index.html";

        SummaryReplayResultResolver.ResolvedSummary resolved =
                SummaryReplayResultResolver.resolve(clean);

        Assert.assertEquals(clean, resolved.getSummaryText());
        Assert.assertEquals(List.of("site/index.html"), resolved.getArtifactKeys());
    }
}
