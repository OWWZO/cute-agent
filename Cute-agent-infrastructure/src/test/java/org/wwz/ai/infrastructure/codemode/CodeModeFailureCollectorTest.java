package org.wwz.ai.infrastructure.codemode;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeFailure;

import java.util.List;
import java.util.Map;

public class CodeModeFailureCollectorTest {

    @Test
    public void recordsOnlyFailedCommands() {
        CodeModeFailureCollector collector = new CodeModeFailureCollector();

        collector.recordIfFailed("browser", List.of("--session", "xhs", "tab", "list"),
                Map.of("ok", Boolean.TRUE));
        Assert.assertEquals(0, collector.count());

        collector.recordIfFailed("browser", List.of("--session", "xhs", "tab", "list"),
                Map.of("ok", Boolean.FALSE, "error", "opencli_execution_failed"));

        Assert.assertEquals(1, collector.count());
        CodeModeFailure failure = collector.snapshot().get(0);
        Assert.assertEquals("browser", failure.getCapability());
        Assert.assertEquals("--session xhs tab list", failure.getArgs());
        Assert.assertEquals("opencli_execution_failed", failure.getError());
    }

    @Test
    public void fallsBackToStderrOrMessage() {
        CodeModeFailureCollector collector = new CodeModeFailureCollector();

        collector.recordIfFailed("host", "jq .", Map.of("ok", Boolean.FALSE, "stderr", "parse error"));
        collector.recordIfFailed("workspace", "readText", Map.of("ok", Boolean.FALSE));

        Assert.assertEquals("parse error", collector.snapshot().get(0).getError());
        Assert.assertEquals("command failed", collector.snapshot().get(1).getError());
    }

    @Test
    public void truncatesLongArgsAndError() {
        CodeModeFailureCollector collector = new CodeModeFailureCollector();

        collector.record("browser", "x".repeat(500), "y".repeat(900));

        CodeModeFailure failure = collector.snapshot().get(0);
        Assert.assertTrue(failure.getArgs().endsWith("...(truncated)"));
        Assert.assertTrue(failure.getArgs().length() < 500);
        Assert.assertTrue(failure.getError().endsWith("...(truncated)"));
        Assert.assertTrue(failure.getError().length() < 900);
    }

    @Test
    public void capsAtTwentyFailures() {
        CodeModeFailureCollector collector = new CodeModeFailureCollector();

        for (int i = 0; i < 30; i++) {
            collector.record("browser", List.of("cmd", String.valueOf(i)), "failed " + i);
        }

        // 列表最多保留 20 条，但总数必须如实反映 30 条失败。
        Assert.assertEquals(30, collector.count());
        Assert.assertEquals(20, collector.snapshot().size());
        Assert.assertTrue(collector.isTruncated());
        Assert.assertEquals("cmd 0", collector.snapshot().get(0).getArgs());
        Assert.assertEquals("failed 19", collector.snapshot().get(19).getError());
    }

    @Test
    public void countsAllFailuresBeyondTheSnapshotLimit() {
        CodeModeFailureCollector collector = new CodeModeFailureCollector();
        for (int i = 0; i < 25; i++) {
            collector.record("browser", List.of("cmd", String.valueOf(i)), "failed " + i);
        }

        Assert.assertEquals(25, collector.count());
        Assert.assertEquals(20, collector.snapshot().size());
        Assert.assertTrue(collector.isTruncated());
    }
}
