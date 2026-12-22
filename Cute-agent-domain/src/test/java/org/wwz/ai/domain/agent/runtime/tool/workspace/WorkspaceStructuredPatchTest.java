package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Map;

/**
 * 结构化 diff 的边界语义：3 行上下文、真实行号、插入/删除、多 hunk 与 no-newline 标记。
 */
public class WorkspaceStructuredPatchTest {

    @Test
    public void emitsThreeContextLinesWithRealLineNumbers() {
        StringBuilder content = new StringBuilder();
        for (int line = 1; line <= 50; line++) {
            content.append("line-").append(line).append('\n');
        }
        String oldText = content.toString();
        String newText = oldText.replace("line-47\nline-48\n", "line-47-new\nline-48-new\n");

        List<Map<String, Object>> hunks = WorkspaceStructuredPatch.create(oldText, newText);

        Assert.assertEquals(1, hunks.size());
        Map<String, Object> hunk = hunks.get(0);
        Assert.assertEquals(44, hunk.get("oldStart"));
        Assert.assertEquals(44, hunk.get("newStart"));
        Assert.assertEquals(7, hunk.get("oldLines"));
        Assert.assertEquals(7, hunk.get("newLines"));
        Assert.assertEquals(List.of(
                " line-44", " line-45", " line-46",
                "-line-47", "-line-48", "+line-47-new", "+line-48-new",
                " line-49", " line-50"
        ), hunk.get("lines"));
        String unified = WorkspaceStructuredPatch.toUnifiedDiff("demo.txt", hunks);
        Assert.assertTrue(unified.startsWith("--- a/demo.txt\n+++ b/demo.txt\n"));
        Assert.assertTrue(unified.contains("@@ -44,7 +44,7 @@"));
    }

    @Test
    public void clampsContextAtFileHeadAndTail() {
        String oldText = "a\nb\nc\n";
        List<Map<String, Object>> head = WorkspaceStructuredPatch.create(oldText, "A\nb\nc\n");
        Assert.assertEquals(1, head.get(0).get("oldStart"));
        Assert.assertEquals(List.of("-a", "+A", " b", " c"), head.get(0).get("lines"));

        List<Map<String, Object>> tail = WorkspaceStructuredPatch.create(oldText, "a\nb\nC\n");
        Assert.assertEquals(1, tail.get(0).get("oldStart"));
        Assert.assertEquals(List.of(" a", " b", "-c", "+C"), tail.get(0).get("lines"));
    }

    @Test
    public void handlesInsertionAndDeletion() {
        List<Map<String, Object>> insertion = WorkspaceStructuredPatch.create("a\nb\n", "a\nx\nb\n");
        Assert.assertEquals(1, insertion.size());
        Assert.assertTrue(((List<?>) insertion.get(0).get("lines")).containsAll(List.of(" a", "+x", " b")));
        Assert.assertEquals(2, insertion.get(0).get("oldLines"));
        Assert.assertEquals(3, insertion.get(0).get("newLines"));

        List<Map<String, Object>> deletion = WorkspaceStructuredPatch.create("a\nx\nb\n", "a\nb\n");
        Assert.assertEquals(1, deletion.size());
        Assert.assertTrue(((List<?>) deletion.get(0).get("lines")).containsAll(List.of(" a", "-x", " b")));
        Assert.assertEquals(3, deletion.get(0).get("oldLines"));
        Assert.assertEquals(2, deletion.get(0).get("newLines"));
    }

    @Test
    public void marksMissingTrailingNewlineWhoseSideChanged() {
        List<Map<String, Object>> hunks = WorkspaceStructuredPatch.create("a\nb", "a\nB");
        Assert.assertEquals(1, hunks.size());
        List<?> lines = (List<?>) hunks.get(0).get("lines");
        Assert.assertTrue(lines.contains("\\ No newline at end of file"));
    }

    @Test
    public void splitsSeparatedChangesIntoMultipleHunks() {
        StringBuilder content = new StringBuilder();
        for (int line = 1; line <= 40; line++) {
            content.append(line == 5 || line == 30 ? "TOKEN" : "L" + line).append('\n');
        }
        String oldText = content.toString();
        String newText = oldText.replace("TOKEN", "TOKEN-A\nTOKEN-B");

        List<Map<String, Object>> hunks = WorkspaceStructuredPatch.create(oldText, newText);

        Assert.assertEquals(2, hunks.size());
        Assert.assertEquals(2, hunks.get(0).get("oldStart"));
        Assert.assertEquals(27, hunks.get(1).get("oldStart"));
        Assert.assertEquals(28, hunks.get(1).get("newStart"));
    }

    @Test
    public void returnsEmptyForNoChangeAndOversizedInput() {
        Assert.assertTrue(WorkspaceStructuredPatch.create("a\n", "a\n").isEmpty());
        Assert.assertTrue(WorkspaceStructuredPatch.create("", "").isEmpty());
        String hugeOld = "a".repeat(5_000_001);
        String hugeNew = "b".repeat(5_000_001);
        Assert.assertTrue(WorkspaceStructuredPatch.create(hugeOld, hugeNew).isEmpty());
    }

    @Test
    public void abortsInsideDiffAlgorithmWhenDeadlineExpires() {
        StringBuilder oldContent = new StringBuilder();
        StringBuilder newContent = new StringBuilder();
        for (int line = 0; line < 4_000; line++) {
            oldContent.append("old-").append(line).append('\n');
            newContent.append("new-").append(3_999 - line).append('\n');
        }
        long startedAt = System.nanoTime();
        List<Map<String, Object>> hunks = WorkspaceStructuredPatch.create(
                oldContent.toString(), newContent.toString(), 0L);
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;

        Assert.assertTrue(hunks.isEmpty());
        Assert.assertTrue("diff timeout should abort before full computation, elapsed=" + elapsedMs,
                elapsedMs < 2_000L);
    }

    @Test
    public void splitLinesMatchesDiffLineModel() {
        Assert.assertEquals(List.of("a", "b"), WorkspaceStructuredPatch.splitLines("a\nb"));
        Assert.assertEquals(List.of("a", ""), WorkspaceStructuredPatch.splitLines("a\n\n"));
        Assert.assertTrue(WorkspaceStructuredPatch.splitLines("").isEmpty());
    }
}
