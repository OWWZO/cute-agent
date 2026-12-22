package org.wwz.ai.domain.agent.runtime.tool.workspace;

import com.github.difflib.DiffUtils;
import com.github.difflib.algorithm.DiffAlgorithmListener;
import com.github.difflib.patch.AbstractDelta;
import com.github.difflib.patch.Patch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对齐 ZCode createStructuredPatch：基于 java-diff-utils 生成 DiffHunk 列表，
 * 固定 3 行上下文，超时或过大时返回空数组。
 */
public final class WorkspaceStructuredPatch {

    private static final int CONTEXT_LINES = 3;
    private static final long DIFF_TIMEOUT_MS = 5_000;
    private static final int MAX_DIFF_CHARS = 10_000_000;

    private WorkspaceStructuredPatch() {
    }

    public static List<Map<String, Object>> create(String oldContent, String newContent) {
        return create(oldContent, newContent, DIFF_TIMEOUT_MS);
    }

    static List<Map<String, Object>> create(String oldContent, String newContent, long timeoutMs) {
        String oldText = oldContent == null ? "" : oldContent;
        String newText = newContent == null ? "" : newContent;
        if (oldText.equals(newText)) {
            return List.of();
        }
        if ((long) oldText.length() + newText.length() > MAX_DIFF_CHARS) {
            return List.of();
        }
        long deadlineNanos = System.nanoTime() + Math.max(0L, timeoutMs) * 1_000_000L;
        List<String> oldLines = splitLines(oldText);
        List<String> newLines = splitLines(newText);
        Patch<String> patch;
        try {
            patch = DiffUtils.diff(oldLines, newLines, new DiffAlgorithmListener() {
                @Override
                public void diffStart() {
                }

                @Override
                public void diffStep(int i, int j) {
                    abortIfExpired(deadlineNanos);
                }

                @Override
                public void diffEnd() {
                }
            });
        } catch (DiffAborted e) {
            return List.of();
        } catch (RuntimeException e) {
            return List.of();
        }
        List<AbstractDelta<String>> deltas = patch.getDeltas();
        if (deltas == null || deltas.isEmpty()) {
            return List.of();
        }

        boolean oldHasTrailingNewline = oldText.endsWith("\n");
        boolean newHasTrailingNewline = newText.endsWith("\n");
        List<Edit> edits = new ArrayList<>();
        for (AbstractDelta<String> delta : deltas) {
            int oldStart = delta.getSource().getPosition();
            int oldSize = delta.getSource().size();
            int newStart = delta.getTarget().getPosition();
            int newSize = delta.getTarget().size();
            edits.add(new Edit(oldStart, oldSize, newStart, newSize));
        }

        List<int[]> groups = new ArrayList<>();
        for (Edit edit : edits) {
            int start = Math.max(0, edit.oldStart - CONTEXT_LINES);
            int end = Math.min(oldLines.size(), edit.oldStart + edit.oldSize + CONTEXT_LINES);
            if (!groups.isEmpty()) {
                int[] previous = groups.get(groups.size() - 1);
                if (start <= previous[1]) {
                    previous[1] = Math.max(previous[1], end);
                    continue;
                }
            }
            groups.add(new int[]{start, end});
        }

        List<Map<String, Object>> hunks = new ArrayList<>();
        for (int[] group : groups) {
            if (isExpired(deadlineNanos)) {
                return List.of();
            }
            int oldStartIndex = group[0];
            int oldEndIndex = group[1];
            int deltaBefore = 0;
            for (Edit edit : edits) {
                if (edit.oldStart + edit.oldSize <= oldStartIndex) {
                    deltaBefore += edit.newSize - edit.oldSize;
                } else {
                    break;
                }
            }
            int newStartIndex = oldStartIndex + deltaBefore;

            List<String> lines = new ArrayList<>();
            int oldLinesCount = 0;
            int newLinesCount = 0;
            int cursor = oldStartIndex;
            int editCursor = 0;
            while (editCursor < edits.size() && edits.get(editCursor).oldStart < oldStartIndex) {
                editCursor++;
            }
            while (cursor < oldEndIndex) {
                Edit active = null;
                if (editCursor < edits.size()) {
                    Edit candidate = edits.get(editCursor);
                    if (candidate.oldSize == 0 && candidate.oldStart == cursor) {
                        active = candidate;
                    } else if (candidate.oldStart == cursor && candidate.oldSize > 0) {
                        active = candidate;
                    }
                }
                if (active != null) {
                    int deleteEnd = active.oldStart + active.oldSize;
                    for (int index = active.oldStart; index < deleteEnd; index++) {
                        lines.add("-" + oldLines.get(index));
                        oldLinesCount++;
                    }
                    if (active.oldSize > 0 && !oldHasTrailingNewline) {
                        int lastOldLineIndex = deleteEnd - 1;
                        if (lastOldLineIndex == oldLines.size() - 1) {
                            lines.add("\\ No newline at end of file");
                        }
                    }
                    int insertEnd = active.newStart + active.newSize;
                    for (int index = active.newStart; index < insertEnd; index++) {
                        lines.add("+" + newLines.get(index));
                        newLinesCount++;
                    }
                    if (active.newSize > 0 && !newHasTrailingNewline) {
                        int lastNewLineIndex = insertEnd - 1;
                        if (lastNewLineIndex == newLines.size() - 1) {
                            lines.add("\\ No newline at end of file");
                        }
                    }
                    cursor = active.oldSize == 0 ? cursor : deleteEnd;
                    editCursor++;
                    continue;
                }
                lines.add(" " + oldLines.get(cursor));
                oldLinesCount++;
                newLinesCount++;
                cursor++;
            }
            while (editCursor < edits.size() && edits.get(editCursor).oldStart <= oldEndIndex) {
                Edit active = edits.get(editCursor);
                if (active.oldStart != oldEndIndex || active.oldSize != 0) {
                    break;
                }
                int insertEnd = active.newStart + active.newSize;
                for (int index = active.newStart; index < insertEnd; index++) {
                    lines.add("+" + newLines.get(index));
                    newLinesCount++;
                }
                if (active.newSize > 0 && !newHasTrailingNewline
                        && insertEnd - 1 == newLines.size() - 1) {
                    lines.add("\\ No newline at end of file");
                }
                editCursor++;
            }

            Map<String, Object> hunk = new LinkedHashMap<>();
            hunk.put("oldStart", oldStartIndex + 1);
            hunk.put("oldLines", oldLinesCount);
            hunk.put("newStart", newStartIndex + 1);
            hunk.put("newLines", newLinesCount);
            hunk.put("lines", lines);
            hunks.add(hunk);
        }
        return hunks;
    }

    private static void abortIfExpired(long deadlineNanos) {
        if (isExpired(deadlineNanos)) {
            throw new DiffAborted();
        }
    }

    private static boolean isExpired(long deadlineNanos) {
        return Thread.currentThread().isInterrupted() || System.nanoTime() >= deadlineNanos;
    }

    /**
     * 把 structuredPatch 转成 unified diff 文本，供前端/展示投影使用。
     */
    public static String toUnifiedDiff(String filePath, List<?> hunks) {
        if (hunks == null || hunks.isEmpty()) {
            return "";
        }
        String normalizedPath = filePath == null ? "file" : filePath.replace('\\', '/');
        StringBuilder out = new StringBuilder();
        out.append("--- a/").append(normalizedPath).append('\n');
        out.append("+++ b/").append(normalizedPath).append('\n');
        for (Object raw : hunks) {
            if (!(raw instanceof Map<?, ?> hunk)) {
                continue;
            }
            out.append("@@ -").append(number(hunk.get("oldStart")))
                    .append(',').append(number(hunk.get("oldLines")))
                    .append(" +").append(number(hunk.get("newStart")))
                    .append(',').append(number(hunk.get("newLines")))
                    .append(" @@\n");
            Object lines = hunk.get("lines");
            if (lines instanceof List<?> list) {
                for (Object line : list) {
                    out.append(String.valueOf(line)).append('\n');
                }
            }
        }
        return out.toString();
    }

    private static String number(Object value) {
        return value instanceof Number number ? String.valueOf(number.longValue()) : "0";
    }

    /**
     * 与 ZCode/ripgrep 一致的行切分：末尾换行不是额外空行，但中间的连续换行保留空行。
     */
    static List<String> splitLines(String content) {
        List<String> lines = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return lines;
        }
        String text = content;
        if (text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        int start = 0;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                lines.add(text.substring(start, index));
                start = index + 1;
            }
        }
        lines.add(text.substring(start));
        return lines;
    }

    private record Edit(int oldStart, int oldSize, int newStart, int newSize) {
    }

    private static final class DiffAborted extends RuntimeException {
        private DiffAborted() {
            super(null, null, false, false);
        }
    }
}
