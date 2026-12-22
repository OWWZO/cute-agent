package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.wwz.ai.domain.agent.runtime.agent.AgentContext;

/**
 * Write/Edit 共用的“先读后写 + stale”判定，对齐 ZCode read-file-state 语义。
 */
final class WorkspaceReadFreshness {

    static final String NOT_READ_MESSAGE =
            "File has not been read yet. Read it first before writing to it.";
    static final String STALE_MESSAGE =
            "File has been modified since read, either by the user or by a linter. "
                    + "Read it again before attempting to write it.";

    record Failure(String errorCode, String message) {
    }

    private WorkspaceReadFreshness() {
    }

    static String revisionId(long mtimeMs, long sizeBytes) {
        return "mtime:" + (long) Math.floor(mtimeMs) + ":size:" + sizeBytes;
    }

    static Failure checkEditableFresh(AgentContext context, String absolutePath,
                                      String currentContent, long currentMtimeMs, long currentSizeBytes) {
        WorkspaceFileReadState lastRead = context == null
                ? null : context.findLatestWorkspaceFileReadState(absolutePath);
        if (lastRead == null || lastRead.isPartialView()) {
            return new Failure("file_not_read", NOT_READ_MESSAGE);
        }
        String currentRevisionId = revisionId(currentMtimeMs, currentSizeBytes);
        if (lastRead.getRevisionId() != null
                && !lastRead.getRevisionId().equals(currentRevisionId)) {
            if (isStrictFullRead(lastRead)
                    && lastRead.getContentHash() != null
                    && lastRead.getContentHash().equals(WorkspaceReadStateStore.sha256Hex(currentContent))) {
                return null;
            }
            return new Failure("file_stale", STALE_MESSAGE);
        }
        long currentMtimeFloor = (long) Math.floor(currentMtimeMs);
        long lastMtimeFloor = (long) Math.floor(lastRead.getMtimeMs());
        boolean mtimeAdvanced = currentMtimeFloor > lastMtimeFloor;
        if (mtimeAdvanced || lastRead.getSizeBytes() != currentSizeBytes) {
            if (isStrictFullRead(lastRead)
                    && lastRead.getContentHash() != null
                    && lastRead.getContentHash().equals(WorkspaceReadStateStore.sha256Hex(currentContent))) {
                return null;
            }
            return new Failure("file_stale", STALE_MESSAGE);
        }
        if (isStrictFullRead(lastRead) && lastRead.getContentHash() != null
                && !lastRead.getContentHash().equals(WorkspaceReadStateStore.sha256Hex(currentContent))) {
            return new Failure("file_stale", STALE_MESSAGE);
        }
        return null;
    }

    static boolean isStrictFullRead(WorkspaceFileReadState state) {
        if (state == null || state.isPartialView()) {
            return false;
        }
        Long offset = state.getOffset();
        return (offset == null || offset <= 1) && state.getLimit() == null;
    }

    static void updateAfterWrite(AgentContext context, String absolutePath, String content,
                                 long mtimeMs, long sizeBytes, String sourceTool) {
        if (context == null) {
            return;
        }
        context.markWorkspaceFileRead(WorkspaceFileReadState.builder()
                .absolutePath(absolutePath)
                .offset(null)
                .limit(null)
                .mtimeMs((long) Math.floor(mtimeMs))
                .sizeBytes(sizeBytes)
                .revisionId(revisionId(mtimeMs, sizeBytes))
                .contentHash(WorkspaceReadStateStore.sha256Hex(content))
                .partialView(false)
                .truncatedByTokenCap(false)
                .sourceTool(sourceTool)
                .readAt(System.currentTimeMillis())
                .build());
    }
}
