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
import java.util.Collection;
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
    private static final int RUNNING_LOAD_LIMIT = 100;
    private static final int BATCH_METADATA_LIMIT = 500;
    private static final int UNBOUND_ENDED_LIMIT = 200;
    private static final int DEFAULT_ENDED_LIMIT = 20;
    private static final int MAX_ENDED_LIMIT = 100;

    private final ExecutionLedgerQueryService executionLedgerQueryService;

    @Autowired(required = false)
    private TasklistPersistencePort tasklistPersistencePort;

    private final Map<String, RevisionState> revisions = new ConcurrentHashMap<>();
    private final Map<String, Loaded> lastKnown = new ConcurrentHashMap<>();

    public Snapshot loadSnapshot(String sessionId) {
        return loadProjectionSnapshot(sessionId, List.of());
    }

    /**
     * 主会话投影只需要运行中名册和当前可见行涉及的子会话条目。
     *
     * <p>不再为每次快照加载全部已结束子会话、后台任务和派发记录。</p>
     */
    public Snapshot loadProjectionSnapshot(String sessionId,
                                           Collection<String> relevantChildSessionIds) {
        if (StringUtils.isBlank(sessionId)) {
            return emptyLoaded(false).toSnapshot();
        }
        try {
            List<String> childIds = safeStrings(
                    executionLedgerQueryService.queryDirectSubagentIds(
                            sessionId, SOURCE_LOAD_LIMIT));
            RunningRaw running = loadRunningRaw(sessionId);
            Set<String> relevantIds = normalizeIds(relevantChildSessionIds);
            Set<String> extraIds = new LinkedHashSet<>(relevantIds);
            extraIds.removeAll(running.childIds());

            List<DialogueSessionView> relevantChildren = extraIds.isEmpty()
                    ? List.of()
                    : safeList(executionLedgerQueryService.querySessionsByIds(
                            new ArrayList<>(extraIds))).stream()
                    .filter(child -> child != null
                            && StringUtils.equals(sessionId, child.getParentSessionId()))
                    .toList();
            List<RuntimeBackgroundTask> relevantTasks = extraIds.isEmpty()
                    || tasklistPersistencePort == null
                    ? List.of()
                    : safeList(tasklistPersistencePort
                            .findBackgroundTasksByParentSessionIdAndChildSessionIds(
                                    sessionId, new ArrayList<>(extraIds), BATCH_METADATA_LIMIT));
            List<SubagentDispatchView> relevantDispatches = extraIds.isEmpty()
                    ? List.of()
                    : safeList(executionLedgerQueryService
                            .queryDirectSubagentDispatchesByChildSessionIds(
                                    sessionId, new ArrayList<>(extraIds)));

            Loaded loaded = buildLoaded(
                    sessionId,
                    childIds,
                    concat(running.children, relevantChildren),
                    concat(running.tasks, relevantTasks),
                    concat(running.dispatches, relevantDispatches),
                    countEndedTotal(sessionId),
                    false);
            lastKnown.put(sessionId, loaded);
            return loaded.toSnapshot();
        } catch (RuntimeException e) {
            log.warn("子 Agent 名册查询失败，保留上次已知状态: sessionId={}", sessionId, e);
            Loaded previous = lastKnown.get(sessionId);
            if (previous != null) {
                return previous.withDegraded(true).toSnapshot();
            }
            return emptyLoaded(true).toSnapshot();
        }
    }

    public SubagentDirectoryPage queryDirectory(String sessionId,
                                                String endedCursor,
                                                Integer endedLimit) {
        SubagentDirectoryCursor cursor = SubagentDirectoryCursor.decode(endedCursor);
        int limit = normalizeEndedLimit(endedLimit);
        if (StringUtils.isBlank(sessionId)) {
            return SubagentDirectoryPage.builder()
                    .revision(0)
                    .childSessionIds(List.of())
                    .running(List.of())
                    .endedTotal(0)
                    .ended(List.of())
                    .hasMore(false)
                    .degraded(false)
                    .build();
        }

        boolean degraded = false;
        List<SubagentDirectoryEntry> running;
        try {
            RunningRaw runningRaw = loadRunningRaw(sessionId);
            running = buildEntries(
                    runningRaw.children, runningRaw.tasks, runningRaw.dispatches).stream()
                    .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                    .filter(entry -> !isTerminal(entry.getStatus()))
                    .sorted(RUNNING_ORDER)
                    .toList();
        } catch (RuntimeException e) {
            degraded = true;
            log.warn("子 Agent 运行中名册查询失败，保留上次已知状态: sessionId={}", sessionId, e);
            Loaded previous = lastKnown.get(sessionId);
            running = previous == null
                    ? List.of()
                    : previous.entries.stream()
                    .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                    .filter(entry -> !isTerminal(entry.getStatus()))
                    .sorted(RUNNING_ORDER)
                    .toList();
        }

        List<DialogueSessionView> pageRows =
                safeList(executionLedgerQueryService.queryDirectSubagentPage(
                        sessionId, true, cursor, limit + 1));
        boolean hasMore = pageRows.size() > limit;
        List<DialogueSessionView> visibleRows = hasMore
                ? pageRows.subList(0, limit)
                : pageRows;
        List<String> visibleChildIds = visibleRows.stream()
                .filter(session -> session != null)
                .map(DialogueSessionView::getSessionId)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .toList();

        List<RuntimeBackgroundTask> pageTasks = visibleChildIds.isEmpty()
                || tasklistPersistencePort == null
                ? List.of()
                : safeList(tasklistPersistencePort
                        .findBackgroundTasksByParentSessionIdAndChildSessionIds(
                                sessionId, visibleChildIds, BATCH_METADATA_LIMIT));
        List<SubagentDispatchView> pageDispatches = visibleChildIds.isEmpty()
                ? List.of()
                : safeList(executionLedgerQueryService
                        .queryDirectSubagentDispatchesByChildSessionIds(
                                sessionId, visibleChildIds));
        Map<String, SubagentDirectoryEntry> mergedByChild = new LinkedHashMap<>();
        for (SubagentDirectoryEntry entry : buildEntries(
                visibleRows, pageTasks, pageDispatches)) {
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

        if (cursor == null && tasklistPersistencePort != null) {
            List<SubagentDirectoryEntry> childlessEnded = buildEntries(
                    List.of(),
                    safeList(tasklistPersistencePort
                            .findTerminalUnboundBackgroundTasksByParentSessionId(
                                    sessionId, UNBOUND_ENDED_LIMIT)),
                    List.of()).stream()
                    .filter(entry -> StringUtils.isBlank(entry.getChildSessionId()))
                    .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                    .filter(entry -> isTerminal(entry.getStatus()))
                    .sorted(ENDED_ORDER)
                    .toList();
            if (!childlessEnded.isEmpty()) {
                Set<String> present = new LinkedHashSet<>();
                for (SubagentDirectoryEntry entry : ended) {
                    present.add(stableKey(entry));
                }
                List<SubagentDirectoryEntry> mergedEnded = new ArrayList<>(ended);
                for (SubagentDirectoryEntry entry : childlessEnded) {
                    if (present.add(stableKey(entry))) {
                        mergedEnded.add(entry);
                    }
                }
                ended = mergedEnded;
            }
        }

        List<String> childIds = safeStrings(
                executionLedgerQueryService.queryDirectSubagentIds(
                        sessionId, SOURCE_LOAD_LIMIT));
        int endedTotal = countEndedTotal(sessionId);
        ConversationSessionState.Subagents roster = rosterFor(
                sessionId, childIds, running, endedTotal, degraded);
        return SubagentDirectoryPage.builder()
                .revision(roster.getRevision())
                .childSessionIds(roster.getChildSessionIds())
                .running(running)
                .endedTotal(endedTotal)
                .ended(ended)
                .nextCursor(nextCursor)
                .hasMore(hasMore)
                .degraded(degraded)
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

    private RunningRaw loadRunningRaw(String sessionId) {
        List<DialogueSessionView> activeChildren = safeList(
                executionLedgerQueryService.queryDirectSubagentPage(
                        sessionId, false, null, RUNNING_LOAD_LIMIT));
        List<RuntimeBackgroundTask> activeTasks = tasklistPersistencePort == null
                ? List.of()
                : safeList(tasklistPersistencePort
                        .findActiveBackgroundTasksByParentSessionId(
                                sessionId, RUNNING_LOAD_LIMIT));

        Set<String> knownChildIds = new LinkedHashSet<>();
        for (DialogueSessionView child : activeChildren) {
            if (child != null && StringUtils.isNotBlank(child.getSessionId())) {
                knownChildIds.add(child.getSessionId());
            }
        }
        Set<String> missingTaskChildIds = new LinkedHashSet<>();
        for (RuntimeBackgroundTask task : activeTasks) {
            if (task != null
                    && StringUtils.isNotBlank(task.getChildSessionId())
                    && !knownChildIds.contains(task.getChildSessionId())) {
                missingTaskChildIds.add(task.getChildSessionId());
            }
        }
        List<DialogueSessionView> taskChildren = missingTaskChildIds.isEmpty()
                ? List.of()
                : safeList(executionLedgerQueryService.querySessionsByIds(
                        new ArrayList<>(missingTaskChildIds)));
        List<DialogueSessionView> children = concat(activeChildren, taskChildren);

        Set<String> dispatchChildIds = new LinkedHashSet<>();
        for (DialogueSessionView child : children) {
            if (child != null && StringUtils.isNotBlank(child.getSessionId())) {
                dispatchChildIds.add(child.getSessionId());
            }
        }
        for (RuntimeBackgroundTask task : activeTasks) {
            if (task != null && StringUtils.isNotBlank(task.getChildSessionId())) {
                dispatchChildIds.add(task.getChildSessionId());
            }
        }
        List<SubagentDispatchView> dispatches = dispatchChildIds.isEmpty()
                ? List.of()
                : safeList(executionLedgerQueryService
                        .queryDirectSubagentDispatchesByChildSessionIds(
                                sessionId, new ArrayList<>(dispatchChildIds)));
        return new RunningRaw(children, activeTasks, dispatches);
    }

    private Loaded buildLoaded(String sessionId,
                               List<String> childSessionIds,
                               List<DialogueSessionView> children,
                               List<RuntimeBackgroundTask> tasks,
                               List<SubagentDispatchView> dispatches,
                               int endedTotal,
                               boolean degraded) {
        List<SubagentDirectoryEntry> entries = buildEntries(children, tasks, dispatches);
        List<String> childIds = childSessionIds == null
                ? deriveChildIds(entries)
                : childSessionIds;
        List<SubagentDirectoryEntry> runningEntries = entries.stream()
                .filter(SubagentDirectoryApplicationService::hasStableIdentity)
                .filter(entry -> !isTerminal(entry.getStatus()))
                .sorted(RUNNING_ORDER)
                .toList();
        ConversationSessionState.Subagents roster = rosterFor(
                sessionId, childIds, runningEntries, endedTotal, degraded);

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

    private ConversationSessionState.Subagents rosterFor(
            String sessionId,
            List<String> childIds,
            List<SubagentDirectoryEntry> runningEntries,
            int endedTotal,
            boolean degraded) {
        List<ConversationSessionState.RunningSubagent> running = new ArrayList<>();
        for (SubagentDirectoryEntry entry : runningEntries) {
            if (StringUtils.isBlank(entry.getChildSessionId())
                    || isTerminal(entry.getStatus())) {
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

        List<String> resolvedChildIds = childIds == null ? List.of() : List.copyOf(childIds);
        ConversationSessionState.Subagents roster =
                ConversationSessionState.Subagents.builder()
                        .revision(0)
                        .childSessionIds(resolvedChildIds)
                        .running(List.copyOf(running))
                        .endedTotal(endedTotal)
                        .degraded(degraded)
                        .build();
        int revision = revisionFor(sessionId, resolvedChildIds, roster);
        roster.setRevision(revision);
        return roster;
    }

    private List<SubagentDirectoryEntry> buildEntries(
            List<DialogueSessionView> children,
            List<RuntimeBackgroundTask> tasks,
            List<SubagentDispatchView> dispatches) {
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
        return merge.entries();
    }

    private int countEndedTotal(String sessionId) {
        int total = executionLedgerQueryService.countDirectSubagents(sessionId, true);
        if (tasklistPersistencePort != null) {
            total += tasklistPersistencePort
                    .countTerminalUnboundBackgroundTasksByParentSessionId(sessionId);
        }
        return Math.max(0, total);
    }

    private static <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static <T> List<T> concat(List<T> left, List<T> right) {
        if (left == null || left.isEmpty()) {
            return safeList(right);
        }
        if (right == null || right.isEmpty()) {
            return left;
        }
        List<T> merged = new ArrayList<>(left.size() + right.size());
        merged.addAll(left);
        merged.addAll(right);
        return merged;
    }

    private static List<String> safeStrings(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .map(StringUtils::trimToNull)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .toList();
    }

    private static Set<String> normalizeIds(Collection<String> values) {
        Set<String> result = new LinkedHashSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            String normalized = StringUtils.trimToNull(value);
            if (normalized != null) {
                result.add(normalized);
            }
        }
        return result;
    }

    private static List<String> deriveChildIds(List<SubagentDirectoryEntry> entries) {
        Set<String> childIds = new LinkedHashSet<>();
        if (entries != null) {
            for (SubagentDirectoryEntry entry : entries) {
                if (entry != null && StringUtils.isNotBlank(entry.getChildSessionId())) {
                    childIds.add(entry.getChildSessionId());
                }
            }
        }
        return List.copyOf(childIds);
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
        private Snapshot toSnapshot() {
            return new Snapshot(subagents, backgroundWorks, degraded, entries);
        }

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

    private record RunningRaw(
            List<DialogueSessionView> children,
            List<RuntimeBackgroundTask> tasks,
            List<SubagentDispatchView> dispatches
    ) {
        private Set<String> childIds() {
            Set<String> ids = new LinkedHashSet<>();
            for (DialogueSessionView child : children) {
                if (child != null && StringUtils.isNotBlank(child.getSessionId())) {
                    ids.add(child.getSessionId());
                }
            }
            for (RuntimeBackgroundTask task : tasks) {
                if (task != null && StringUtils.isNotBlank(task.getChildSessionId())) {
                    ids.add(task.getChildSessionId());
                }
            }
            return ids;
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
