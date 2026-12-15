package org.wwz.ai.application.agent.conversation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryCursor;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryEntry;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryPage;
import org.wwz.ai.domain.agent.ledger.model.SubagentDispatchView;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话级直接子 Agent 名册与后台任务状态。
 *
 * <p>三路事实按稳定身份合并：childSessionId → agentId/backgroundTaskId → toolCallId。
 * 不按 spawn 顺序配对，也不从当前时间线窗口推导。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubagentDirectoryApplicationService {

    private static final int SOURCE_LOAD_LIMIT = 500;
    private static final int DEFAULT_ENDED_LIMIT = 20;
    private static final int MAX_ENDED_LIMIT = 100;

    private final ExecutionLedgerQueryService executionLedgerQueryService;

    @Autowired(required = false)
    private TasklistPersistencePort tasklistPersistencePort;

    private final Map<String, RevisionState> revisions = new ConcurrentHashMap<>();
    private final Map<String, Loaded> lastKnown = new ConcurrentHashMap<>();

    public Snapshot loadSnapshot(String sessionId) {
        Loaded loaded = load(sessionId);
        return new Snapshot(
                loaded.subagents,
                loaded.backgroundWorks,
                loaded.degraded,
                loaded.entries
        );
    }

    public SubagentDirectoryPage queryDirectory(String sessionId,
                                                String endedCursor,
                                                Integer endedLimit) {
        SubagentDirectoryCursor cursor = SubagentDirectoryCursor.decode(endedCursor);
        int limit = normalizeEndedLimit(endedLimit);
        Loaded loaded = load(sessionId);

        List<DialogueSessionView> pageRows =
                executionLedgerQueryService.queryDirectSubagentPage(
                        sessionId, true, cursor, limit + 1);
        if (pageRows == null) {
            pageRows = List.of();
        }
        boolean hasMore = pageRows.size() > limit;
        List<DialogueSessionView> visibleRows = hasMore
                ? pageRows.subList(0, limit)
                : pageRows;
        Map<String, SubagentDirectoryEntry> mergedByChild = new LinkedHashMap<>();
        for (SubagentDirectoryEntry entry : loaded.entries) {
            if (StringUtils.isNotBlank(entry.getChildSessionId())) {
                mergedByChild.put(entry.getChildSessionId(), entry);
            }
        }
        List<SubagentDirectoryEntry> ended = new ArrayList<>(visibleRows.size());
        for (DialogueSessionView session : visibleRows) {
            if (session == null || StringUtils.isBlank(session.getSessionId())) {
                continue;
            }
            SubagentDirectoryEntry existing = mergedByChild.get(session.getSessionId());
            ended.add(existing == null ? fromChildSession(session) : existing);
        }
        String nextCursor = null;
        if (hasMore && !visibleRows.isEmpty()) {
            // 游标必须严格使用 SQL 的排序键（session 行），不能用合并后的展示
            // endedAt，否则三层来源合并后可能跳过或重复已结束条目。
            DialogueSessionView lastRow = visibleRows.get(visibleRows.size() - 1);
            LocalDateTime endedAt = firstNonNull(
                    lastRow.getLastActiveAt(),
                    lastRow.getStartedAt(),
                    lastRow.getCreateTime());
            SubagentDirectoryCursor next = SubagentDirectoryCursor.of(
                    endedAt, lastRow.getSessionId());
            nextCursor = next == null ? null : next.encode();
        }
        int sqlEndedTotal = executionLedgerQueryService.countDirectSubagents(sessionId, true);
        long mergedEndedTotal = loaded.entries.stream()
                .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                .filter(entry -> isTerminal(entry.getStatus()))
                .count();
        long childlessEndedTotal = loaded.entries.stream()
                .filter(entry -> StringUtils.isBlank(entry.getChildSessionId()))
                .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                .filter(entry -> isTerminal(entry.getStatus()))
                .count();
        int endedTotal = Math.max(
                sqlEndedTotal + (int) childlessEndedTotal,
                (int) mergedEndedTotal);

        List<SubagentDirectoryEntry> running = loaded.entries.stream()
                .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                .filter(entry -> !isTerminal(entry.getStatus()))
                .sorted(RUNNING_ORDER)
                .toList();
        if (cursor == null) {
            Set<String> present = new LinkedHashSet<>();
            for (SubagentDirectoryEntry entry : ended) {
                present.add(stableKey(entry));
            }
            List<SubagentDirectoryEntry> childlessEnded = loaded.entries.stream()
                    .filter(entry -> StringUtils.isBlank(entry.getChildSessionId()))
                    .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                    .filter(entry -> isTerminal(entry.getStatus()))
                    .filter(entry -> present.add(stableKey(entry)))
                    .sorted(ENDED_ORDER)
                    .toList();
            if (!childlessEnded.isEmpty()) {
                List<SubagentDirectoryEntry> mergedEnded = new ArrayList<>(ended);
                mergedEnded.addAll(childlessEnded);
                ended = mergedEnded;
            }
        }
        return SubagentDirectoryPage.builder()
                .revision(loaded.subagents.getRevision())
                .childSessionIds(loaded.subagents.getChildSessionIds())
                .running(running)
                .endedTotal(endedTotal)
                .ended(ended)
                .nextCursor(nextCursor)
                .hasMore(hasMore)
                .degraded(loaded.degraded)
                .build();
    }

    private static boolean hasStableIdentity(SubagentDirectoryEntry entry) {
        return entry != null
                && (StringUtils.isNotBlank(entry.getChildSessionId())
                || StringUtils.isNotBlank(entry.getBackgroundTaskId())
                || StringUtils.isNotBlank(entry.getAgentId())
                || StringUtils.isNotBlank(entry.getToolCallId()));
    }

    private static String stableKey(SubagentDirectoryEntry entry) {
        if (entry == null) {
            return "";
        }
        return StringUtils.defaultIfBlank(
                entry.getChildSessionId(),
                StringUtils.defaultIfBlank(
                        entry.getBackgroundTaskId(),
                        StringUtils.defaultIfBlank(
                                entry.getToolCallId(),
                                StringUtils.defaultString(entry.getAgentId()))));
    }

    private Loaded load(String sessionId) {
        if (StringUtils.isBlank(sessionId)) {
            return emptyLoaded(false);
        }
        try {
            List<DialogueSessionView> children =
                    executionLedgerQueryService.queryDirectSubagents(
                            sessionId, SOURCE_LOAD_LIMIT);
            List<RuntimeBackgroundTask> tasks = tasklistPersistencePort == null
                    ? List.of()
                    : tasklistPersistencePort.findBackgroundTasksByParentSessionId(
                            sessionId, SOURCE_LOAD_LIMIT);
            List<SubagentDispatchView> dispatches =
                    executionLedgerQueryService.queryDirectSubagentDispatches(
                            sessionId, SOURCE_LOAD_LIMIT);
            Loaded loaded = buildLoaded(sessionId, children, tasks, dispatches, false);
            lastKnown.put(sessionId, loaded);
            return loaded;
        } catch (RuntimeException e) {
            log.warn("子 Agent 名册查询失败，保留上次已知状态: sessionId={}", sessionId, e);
            Loaded previous = lastKnown.get(sessionId);
            if (previous != null) {
                return previous.withDegraded(true);
            }
            return emptyLoaded(true);
        }
    }

    private Loaded buildLoaded(String sessionId,
                               List<DialogueSessionView> children,
                               List<RuntimeBackgroundTask> tasks,
                               List<SubagentDispatchView> dispatches,
                               boolean degraded) {
        MergeResult merge = new MergeResult();
        if (children != null) {
            for (DialogueSessionView child : children) {
                if (child != null) {
                    merge.applyChild(child);
                }
            }
        }
        if (tasks != null) {
            for (RuntimeBackgroundTask task : tasks) {
                if (task != null) {
                    merge.applyTask(task);
                }
            }
        }
        if (dispatches != null) {
            for (SubagentDispatchView dispatch : dispatches) {
                if (dispatch != null) {
                    merge.applyDispatch(dispatch);
                }
            }
        }

        List<SubagentDirectoryEntry> entries = merge.entries();
        Set<String> childIds = new LinkedHashSet<>();
        for (SubagentDirectoryEntry entry : entries) {
            if (StringUtils.isNotBlank(entry.getChildSessionId())) {
                childIds.add(entry.getChildSessionId());
            }
        }

        List<ConversationSessionState.RunningSubagent> running = new ArrayList<>();
        int endedTotal = 0;
        for (SubagentDirectoryEntry entry : entries) {
            if (isTerminal(entry.getStatus())
                    && hasStableIdentity(entry)) {
                endedTotal++;
            }
            if (StringUtils.isBlank(entry.getChildSessionId())) {
                continue;
            }
            if (isTerminal(entry.getStatus())) {
                continue;
            }
            running.add(ConversationSessionState.RunningSubagent.builder()
                    .childSessionId(entry.getChildSessionId())
                    .agentId(entry.getAgentId())
                    .toolCallId(entry.getToolCallId())
                    .subagentType(StringUtils.defaultIfBlank(
                            entry.getSubagentType(), "general-purpose"))
                    .title(displayTitle(entry))
                    .summary(entry.getSummary())
                    .status(nonTerminalStatus(entry.getStatus()))
                    .startedAt(iso(entry.getStartedAt()))
                    .build());
        }
        running.sort(Comparator
                .comparing((ConversationSessionState.RunningSubagent item) ->
                        StringUtils.defaultString(item.getStartedAt()))
                .thenComparing(item -> StringUtils.defaultString(item.getChildSessionId()))
                .reversed());

        List<String> childSessionIds = List.copyOf(childIds);
        ConversationSessionState.Subagents roster =
                ConversationSessionState.Subagents.builder()
                        .revision(0)
                        .childSessionIds(childSessionIds)
                        .running(List.copyOf(running))
                        .endedTotal(endedTotal)
                        .degraded(degraded)
                        .build();
        int revision = revisionFor(sessionId, childSessionIds, roster);
        roster.setRevision(revision);

        List<ConversationSessionState.BackgroundWork> works = new ArrayList<>();
        if (tasks != null) {
            for (RuntimeBackgroundTask task : tasks) {
                ConversationSessionState.BackgroundWork work = toBackgroundWork(task);
                if (work != null) {
                    works.add(work);
                }
            }
        }
        works.sort(Comparator
                .comparing((ConversationSessionState.BackgroundWork item) ->
                        StringUtils.defaultString(item.getStartedAt()))
                .thenComparing(item -> StringUtils.defaultString(item.getWorkId()))
                .reversed());

        return new Loaded(
                roster,
                List.copyOf(works),
                List.copyOf(entries),
                degraded
        );
    }

    private int revisionFor(String sessionId,
                            List<String> childIds,
                            ConversationSessionState.Subagents roster) {
        String signature = signature(childIds, roster);
        int defaultRevision = childIds.isEmpty()
                && roster.getRunning().isEmpty()
                && roster.getEndedTotal() == 0 ? 0 : 1;
        RevisionState next = revisions.compute(
                sessionId,
                (key, previous) -> previous != null
                        && previous.signature.equals(signature)
                        ? previous
                        : previous != null
                        ? new RevisionState(signature, previous.revision + 1)
                        : new RevisionState(signature, defaultRevision));
        return next.revision;
    }

    private static String signature(List<String> childIds,
                                    ConversationSessionState.Subagents roster) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", childIds)).append('|');
        sb.append(roster.getEndedTotal()).append('|');
        for (ConversationSessionState.RunningSubagent item : roster.getRunning()) {
            sb.append(item.getChildSessionId()).append(':')
                    .append(item.getStatus()).append(':')
                    .append(StringUtils.defaultString(item.getTitle())).append(':')
                    .append(StringUtils.defaultString(item.getSubagentType())).append(';');
        }
        return sb.toString();
    }

    private static Loaded emptyLoaded(boolean degraded) {
        ConversationSessionState.Subagents roster =
                ConversationSessionState.Subagents.builder()
                        .revision(0)
                        .childSessionIds(List.of())
                        .running(List.of())
                        .endedTotal(0)
                        .degraded(degraded)
                        .build();
        return new Loaded(roster, List.of(), List.of(), degraded);
    }

    private static ConversationSessionState.BackgroundWork toBackgroundWork(
            RuntimeBackgroundTask task) {
        if (task == null || StringUtils.isBlank(task.getId())) {
            return null;
        }
        String status = workStatus(task);
        if (status == null) {
            return null;
        }
        return ConversationSessionState.BackgroundWork.builder()
                .workId(task.getId())
                .kind(workKind(task.getType()))
                .title(StringUtils.defaultIfBlank(
                        task.getDescription(),
                        StringUtils.defaultIfBlank(task.getAgentId(), task.getId())))
                .status(status)
                .startedAt(isoMillis(task.getStartedAtMs()))
                .endedAt(isoMillis(task.getEndedAtMs()))
                .cancellable(RuntimeBackgroundTask.STATUS_RUNNING.equals(task.getStatus()))
                .blocked(RuntimeBackgroundTask.PHASE_WAITING_BACKGROUND.equals(task.getPhase()))
                .anchorRowId(StringUtils.isNotBlank(task.getParentToolUseId())
                        ? "tool:" + task.getParentToolUseId()
                        : null)
                .childSessionId(StringUtils.isNotBlank(task.getChildSessionId())
                        ? task.getChildSessionId()
                        : null)
                .build();
    }

    private static String workStatus(RuntimeBackgroundTask task) {
        String status = StringUtils.lowerCase(StringUtils.defaultString(task.getStatus()));
        return switch (status) {
            case RuntimeBackgroundTask.STATUS_RUNNING -> "running";
            case RuntimeBackgroundTask.STATUS_COMPLETED ->
                    Boolean.TRUE.equals(task.getNotified()) ? null : "resultPending";
            case RuntimeBackgroundTask.STATUS_STOPPED -> "cancelled";
            case RuntimeBackgroundTask.STATUS_FAILED,
                 RuntimeBackgroundTask.STATUS_LOST -> "failed";
            default -> null;
        };
    }

    private static String workKind(String type) {
        if (RuntimeBackgroundTask.TYPE_LOCAL_AGENT.equalsIgnoreCase(type)) {
            return "subagent";
        }
        if (RuntimeBackgroundTask.TYPE_LOCAL_SHELL.equalsIgnoreCase(type)) {
            return "bash";
        }
        return "generic";
    }

    private static SubagentDirectoryEntry fromChildSession(DialogueSessionView session) {
        SubagentDirectoryEntry entry = SubagentDirectoryEntry.builder()
                .childSessionId(session.getSessionId())
                .childRequestId(session.getLatestRequestId())
                .subagentType(StringUtils.defaultIfBlank(
                        session.getSubAgentType(), "general-purpose"))
                .title(StringUtils.defaultIfBlank(session.getTitle(), "子 Agent"))
                .summary(session.getLatestSummaryText())
                .status(sessionStatus(session.getStatus()))
                .startedAt(firstNonNull(session.getStartedAt(), session.getLastActiveAt(),
                        session.getCreateTime()))
                .endedAt(firstNonNull(session.getLastActiveAt(), session.getStartedAt(),
                        session.getCreateTime()))
                .createTime(session.getCreateTime())
                .build();
        return entry;
    }

    private static String sessionStatus(Integer status) {
        if (status == null) {
            return "running";
        }
        return switch (status) {
            case ExecutionLedgerConstants.STATUS_RUNNING -> "running";
            case ExecutionLedgerConstants.STATUS_WAITING_INPUT -> "waiting";
            case ExecutionLedgerConstants.STATUS_SUCCESS -> "success";
            case ExecutionLedgerConstants.STATUS_FAILED,
                 ExecutionLedgerConstants.STATUS_TIMEOUT -> "failed";
            case ExecutionLedgerConstants.STATUS_STOPPED -> "cancelled";
            default -> "running";
        };
    }

    private static String dispatchStatus(Integer status) {
        if (status == null) {
            return "running";
        }
        return switch (status) {
            case ExecutionLedgerConstants.STATUS_RUNNING -> "running";
            case ExecutionLedgerConstants.STATUS_WAITING_INPUT -> "waiting";
            case ExecutionLedgerConstants.STATUS_SUCCESS -> "success";
            case ExecutionLedgerConstants.STATUS_FAILED,
                 ExecutionLedgerConstants.STATUS_TIMEOUT -> "failed";
            case ExecutionLedgerConstants.STATUS_STOPPED -> "cancelled";
            default -> "running";
        };
    }

    private static String taskStatus(RuntimeBackgroundTask task) {
        String status = StringUtils.lowerCase(StringUtils.defaultString(task.getStatus()));
        if (RuntimeBackgroundTask.STATUS_RUNNING.equals(status)
                && RuntimeBackgroundTask.PHASE_WAITING_BACKGROUND.equals(task.getPhase())) {
            return "blocked";
        }
        return switch (status) {
            case RuntimeBackgroundTask.STATUS_RUNNING -> "running";
            case RuntimeBackgroundTask.STATUS_COMPLETED -> "success";
            case RuntimeBackgroundTask.STATUS_STOPPED -> "cancelled";
            case RuntimeBackgroundTask.STATUS_FAILED,
                 RuntimeBackgroundTask.STATUS_LOST -> "failed";
            default -> "running";
        };
    }

    private static boolean isTerminal(String status) {
        return "success".equals(status)
                || "failed".equals(status)
                || "cancelled".equals(status)
                || "lost".equals(status);
    }

    private static String nonTerminalStatus(String status) {
        if ("waiting".equals(status) || "blocked".equals(status)) {
            return status;
        }
        return "running";
    }

    private static int statusRank(String status) {
        return switch (StringUtils.defaultString(status)) {
            case "running" -> 0;
            case "waiting" -> 1;
            case "blocked" -> 2;
            default -> 3;
        };
    }

    private static String displayTitle(SubagentDirectoryEntry entry) {
        return StringUtils.defaultIfBlank(
                entry.getTitle(),
                StringUtils.defaultIfBlank(
                        entry.getAgentId(),
                        StringUtils.defaultIfBlank(entry.getChildSessionId(), "子 Agent")));
    }

    private static int normalizeEndedLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_ENDED_LIMIT;
        }
        return Math.min(limit, MAX_ENDED_LIMIT);
    }

    private static LocalDateTime firstNonNull(LocalDateTime... values) {
        for (LocalDateTime value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String iso(LocalDateTime time) {
        return ConversationRowWireTime.iso(time);
    }

    private static String isoMillis(Long millis) {
        return millis == null || millis <= 0
                ? null
                : Instant.ofEpochMilli(millis).toString();
    }

    private static final Comparator<SubagentDirectoryEntry> RUNNING_ORDER =
            Comparator.comparing((SubagentDirectoryEntry entry) ->
                            StringUtils.defaultString(iso(entry.getStartedAt())))
                    .thenComparing(SubagentDirectoryApplicationService::stableKey)
                    .reversed();

    private static final Comparator<SubagentDirectoryEntry> ENDED_ORDER =
            Comparator.comparing((SubagentDirectoryEntry entry) ->
                            StringUtils.defaultString(iso(firstNonNull(
                                    entry.getEndedAt(), entry.getStartedAt(),
                                    entry.getCreateTime()))))
                    .thenComparing(SubagentDirectoryApplicationService::stableKey)
                    .reversed();

    public record Snapshot(
            ConversationSessionState.Subagents subagents,
            List<ConversationSessionState.BackgroundWork> backgroundWorks,
            boolean degraded,
            List<SubagentDirectoryEntry> entries
    ) {

        public Snapshot(ConversationSessionState.Subagents subagents,
                        List<ConversationSessionState.BackgroundWork> backgroundWorks,
                        boolean degraded) {
            this(subagents, backgroundWorks, degraded, List.of());
        }

        public Snapshot {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    private record Loaded(
            ConversationSessionState.Subagents subagents,
            List<ConversationSessionState.BackgroundWork> backgroundWorks,
            List<SubagentDirectoryEntry> entries,
            boolean degraded
    ) {
        private Loaded withDegraded(boolean nextDegraded) {
            ConversationSessionState.Subagents copy =
                    ConversationSessionState.Subagents.builder()
                            .revision(subagents.getRevision())
                            .childSessionIds(subagents.getChildSessionIds())
                            .running(subagents.getRunning())
                            .endedTotal(subagents.getEndedTotal())
                            .degraded(nextDegraded)
                            .build();
            return new Loaded(copy, backgroundWorks, entries, nextDegraded);
        }
    }

    private record RevisionState(String signature, int revision) {
    }

    private static final class MutableEntry {
        private String childSessionId;
        private String childRequestId;
        private String agentId;
        private String toolCallId;
        private String backgroundTaskId;
        private String subagentType;
        private String title;
        private String summary;
        private String status = "running";
        private LocalDateTime startedAt;
        private LocalDateTime endedAt;
        private LocalDateTime createTime;

        private SubagentDirectoryEntry snapshot() {
            return SubagentDirectoryEntry.builder()
                    .childSessionId(childSessionId)
                    .childRequestId(childRequestId)
                    .agentId(agentId)
                    .toolCallId(toolCallId)
                    .backgroundTaskId(backgroundTaskId)
                    .subagentType(StringUtils.defaultIfBlank(
                            subagentType, "general-purpose"))
                    .title(StringUtils.defaultIfBlank(
                            title,
                            StringUtils.defaultIfBlank(
                                    backgroundTaskId,
                                    StringUtils.defaultIfBlank(agentId, childSessionId))))
                    .summary(summary)
                    .status(status)
                    .startedAt(startedAt)
                    .endedAt(endedAt)
                    .createTime(createTime)
                    .build();
        }

        private void applyStatus(String next) {
            if (StringUtils.isBlank(next)) {
                return;
            }
            if (StringUtils.isBlank(status) || statusRank(next) >= statusRank(status)) {
                status = next;
            }
        }
    }

    private static final class MergeResult {
        private final Map<String, MutableEntry> entriesByKey = new LinkedHashMap<>();
        private final Map<String, MutableEntry> byChild = new LinkedHashMap<>();
        private final Map<String, MutableEntry> byAgent = new LinkedHashMap<>();
        private final Map<String, MutableEntry> byTool = new LinkedHashMap<>();

        private void applyChild(DialogueSessionView child) {
            MutableEntry entry = find(
                    child.getSessionId(), null, null);
            if (entry == null) {
                entry = create("child:" + child.getSessionId());
            }
            entry.childSessionId = firstText(entry.childSessionId, child.getSessionId());
            entry.childRequestId = firstText(entry.childRequestId, child.getLatestRequestId());
            entry.subagentType = firstText(entry.subagentType, child.getSubAgentType());
            entry.title = firstText(entry.title, child.getTitle());
            entry.summary = firstText(entry.summary, child.getLatestSummaryText());
            entry.applyStatus(sessionStatus(child.getStatus()));
            entry.startedAt = earlier(entry.startedAt,
                    firstNonNull(child.getStartedAt(), child.getLastActiveAt(),
                            child.getCreateTime()));
            entry.createTime = earlier(entry.createTime, child.getCreateTime());
            if (isTerminal(sessionStatus(child.getStatus()))) {
                entry.endedAt = later(entry.endedAt,
                        firstNonNull(child.getLastActiveAt(), child.getStartedAt(),
                                child.getCreateTime()));
            }
            index(entry);
        }

        private void applyTask(RuntimeBackgroundTask task) {
            MutableEntry entry = find(task.getChildSessionId(), task.getAgentId(), null);
            if (entry == null) {
                entry = create("task:" + task.getId());
            }
            entry.backgroundTaskId = firstText(entry.backgroundTaskId, task.getId());
            entry.childSessionId = firstText(entry.childSessionId, task.getChildSessionId());
            entry.childRequestId = firstText(entry.childRequestId, task.getChildRequestId());
            entry.agentId = firstText(entry.agentId, task.getAgentId());
            entry.toolCallId = firstText(entry.toolCallId, task.getParentToolUseId());
            entry.subagentType = firstText(entry.subagentType, task.getAgentType());
            entry.title = firstText(entry.title, task.getDescription());
            entry.applyStatus(taskStatus(task));
            LocalDateTime started = fromMillis(task.getStartedAtMs());
            LocalDateTime ended = fromMillis(task.getEndedAtMs());
            entry.startedAt = earlier(entry.startedAt, started);
            entry.createTime = earlier(entry.createTime, started);
            if (isTerminal(taskStatus(task))) {
                entry.endedAt = later(entry.endedAt, ended != null ? ended : started);
            }
            index(entry);
        }

        private void applyDispatch(SubagentDispatchView dispatch) {
            MutableEntry entry = find(
                    dispatch.getChildSessionId(),
                    dispatch.getSubAgentId(),
                    firstText(dispatch.getToolCallId(), dispatch.getParentToolCallId()));
            if (entry == null) {
                entry = create("dispatch:" + StringUtils.defaultIfBlank(
                        dispatch.getToolCallId(),
                        StringUtils.defaultIfBlank(dispatch.getSubAgentId(),
                                String.valueOf(dispatch.getId()))));
            }
            entry.childSessionId = firstText(entry.childSessionId, dispatch.getChildSessionId());
            entry.childRequestId = firstText(entry.childRequestId, dispatch.getChildRequestId());
            entry.agentId = firstText(entry.agentId, dispatch.getSubAgentId());
            entry.toolCallId = firstText(entry.toolCallId, firstText(
                    dispatch.getToolCallId(), dispatch.getParentToolCallId()));
            entry.subagentType = firstText(entry.subagentType, dispatch.getSubAgentType());
            entry.title = firstText(entry.title, dispatch.getSubAgentDescription());
            entry.applyStatus(dispatchStatus(dispatch.getStatus()));
            entry.startedAt = earlier(entry.startedAt, dispatch.getStartedAt());
            entry.createTime = earlier(entry.createTime, dispatch.getCreateTime());
            if (isTerminal(dispatchStatus(dispatch.getStatus()))) {
                entry.endedAt = later(entry.endedAt, dispatch.getFinishedAt());
            }
            index(entry);
        }

        private MutableEntry create(String key) {
            MutableEntry entry = new MutableEntry();
            entriesByKey.put(key, entry);
            return entry;
        }

        private MutableEntry find(String childSessionId, String agentId, String toolCallId) {
            if (StringUtils.isNotBlank(childSessionId)) {
                MutableEntry hit = byChild.get(childSessionId);
                if (hit != null) {
                    return hit;
                }
            }
            if (StringUtils.isNotBlank(agentId)) {
                MutableEntry hit = byAgent.get(agentId);
                if (hit != null) {
                    return hit;
                }
            }
            if (StringUtils.isNotBlank(toolCallId)) {
                return byTool.get(toolCallId);
            }
            return null;
        }

        private void index(MutableEntry entry) {
            if (StringUtils.isNotBlank(entry.childSessionId)) {
                byChild.put(entry.childSessionId, entry);
            }
            if (StringUtils.isNotBlank(entry.agentId)) {
                byAgent.put(entry.agentId, entry);
            }
            if (StringUtils.isNotBlank(entry.toolCallId)) {
                byTool.put(entry.toolCallId, entry);
            }
        }

        private List<SubagentDirectoryEntry> entries() {
            List<SubagentDirectoryEntry> result = new ArrayList<>();
            for (MutableEntry entry : entriesByKey.values()) {
                SubagentDirectoryEntry snapshot = entry.snapshot();
                if (StringUtils.isNotBlank(snapshot.getChildSessionId())
                        || StringUtils.isNotBlank(snapshot.getBackgroundTaskId())
                        || StringUtils.isNotBlank(snapshot.getAgentId())
                        || StringUtils.isNotBlank(snapshot.getToolCallId())) {
                    result.add(snapshot);
                }
            }
            return result;
        }
    }

    private static String firstText(String current, String incoming) {
        return StringUtils.isNotBlank(current)
                ? current
                : StringUtils.trimToNull(incoming);
    }

    private static LocalDateTime earlier(LocalDateTime current, LocalDateTime incoming) {
        if (current == null) {
            return incoming;
        }
        if (incoming == null) {
            return current;
        }
        return incoming.isBefore(current) ? incoming : current;
    }

    private static LocalDateTime later(LocalDateTime current, LocalDateTime incoming) {
        if (current == null) {
            return incoming;
        }
        if (incoming == null) {
            return current;
        }
        return incoming.isAfter(current) ? incoming : current;
    }

    private static LocalDateTime fromMillis(Long millis) {
        if (millis == null || millis <= 0) {
            return null;
        }
        return LocalDateTime.ofInstant(
                Instant.ofEpochMilli(millis), ZoneId.systemDefault());
    }
}
