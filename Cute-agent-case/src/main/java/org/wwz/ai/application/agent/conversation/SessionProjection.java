package org.wwz.ai.application.agent.conversation;

import com.alibaba.fastjson.JSON;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.display.ToolDisplay;
import org.wwz.ai.domain.agent.conversation.display.ToolDisplayProjector;
import org.wwz.ai.domain.agent.ledger.model.SubagentDirectoryEntry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 单个会话的展示投影。
 *
 * <p>投影是可丢弃、可重建的派生结果；Execution Ledger 仍是唯一业务事实源。
 * 冷回放与实时增量都写入同一份行集合，保证“运行中看到的”和“刷新后看到的”
 * 是同一套行身份与状态。</p>
 */
public final class SessionProjection {

    private final String sessionId;
    private final String logEpoch;
    private final LinkedHashMap<String, ConversationRow> rowsById;
    private final boolean hasOlder;
    private volatile ConversationRowStatus status;
    private volatile String latestRequestId;
    private final String oldestCursor;

    /** 已入仓行的最大 orderKey，用于临时号段兜底时跳到下一号段。 */
    private long maxOrderKey;
    /** 每个 run 已分配到的最大 orderKey；新行在 run 号段内递增。 */
    private final java.util.Map<String, Long> maxOrderKeyByRun =
            new java.util.HashMap<>();
    private long seq;
    /** 单一 SSE 坐标发号器（SessionEventClock）；未绑定时本地递增（测试/冷路径）。 */
    private java.util.function.LongSupplier seqAllocator;
    /** 本纪元内已广播增量的有界日志；纪元随投影重建而换，日志不跨纪元。 */
    private final ConversationDeltaLog deltaLog = new ConversationDeltaLog();
    /**
     * 工具行已发增量的稳定前缀长度（rowId -> 长度），不进快照：
     * 快照行 inputText 存头尾窗口、计数存未截断值，seq 之后的新增
     * 片段按此坐标续拼，客户端把片段接在窗口尾部即可，不重复。
     * 整行 upsert / remove 后失效，下一帧增量先整行回退再重建坐标。
     */
    private final java.util.Map<String, Long> inputStableLengthByRowId =
            new java.util.HashMap<>();
    private ConversationSessionState lastState;
    private List<ConversationSessionState.QueueItem> queue;
    private ConversationSessionState.ContextUsage contextUsage;
    private ConversationSessionState.Subagents subagents;
    private List<ConversationSessionState.BackgroundWork> backgroundWorks;

    private SessionProjection(String sessionId,
                              List<ConversationRow> rows,
                              boolean hasOlder,
                              ConversationRowStatus status,
                              String latestRequestId,
                              String oldestCursor,
                              List<ConversationSessionState.QueueItem> queue,
                              ConversationSessionState.ContextUsage contextUsage,
                              ConversationSessionState.Subagents subagents,
                              List<ConversationSessionState.BackgroundWork> backgroundWorks) {
        this.sessionId = sessionId;
        this.logEpoch = UUID.randomUUID().toString();
        this.rowsById = new LinkedHashMap<>();
        long maxOrderKey = 0L;
        for (ConversationRow row : ConversationRowNormalizer.normalize(rows)) {
            rowsById.put(row.getRowId(), row);
            maxOrderKey = Math.max(maxOrderKey, row.getOrderKey());
        }
        this.maxOrderKey = maxOrderKey;
        this.seq = rowsById.size();
        this.hasOlder = hasOlder;
        this.status = status;
        this.latestRequestId = latestRequestId;
        this.oldestCursor = oldestCursor;
        this.queue = queue == null ? List.of() : List.copyOf(queue);
        this.contextUsage = contextUsage;
        this.subagents = subagents == null
                ? ConversationSessionState.Subagents.empty()
                : subagents;
        this.backgroundWorks = backgroundWorks == null
                ? List.of()
                : List.copyOf(backgroundWorks);
        this.lastState = ConversationSessionState.fromRows(
                sortedRows(), status, this.queue, this.contextUsage,
                this.subagents, this.backgroundWorks);
    }

    public static SessionProjection rebuild(String sessionId,
                                            List<ConversationRow> rows,
                                            boolean hasOlder,
                                            ConversationRowStatus status,
                                            String latestRequestId) {
        return rebuild(sessionId, rows, hasOlder, status, latestRequestId, null);
    }

    public static SessionProjection rebuild(String sessionId,
                                            List<ConversationRow> rows,
                                            boolean hasOlder,
                                            ConversationRowStatus status,
                                            String latestRequestId,
                                            String oldestCursor) {
        return new SessionProjection(
                sessionId, rows, hasOlder, status, latestRequestId, oldestCursor,
                List.of(), null, null, null);
    }

    public static SessionProjection rebuild(String sessionId,
                                            List<ConversationRow> rows,
                                            boolean hasOlder,
                                            ConversationRowStatus status,
                                            String latestRequestId,
                                            String oldestCursor,
                                            List<ConversationSessionState.QueueItem> queue) {
        return new SessionProjection(
                sessionId, rows, hasOlder, status, latestRequestId, oldestCursor,
                queue, null, null, null);
    }

    public static SessionProjection rebuild(String sessionId,
                                            List<ConversationRow> rows,
                                            boolean hasOlder,
                                            ConversationRowStatus status,
                                            String latestRequestId,
                                            String oldestCursor,
                                            List<ConversationSessionState.QueueItem> queue,
                                            ConversationSessionState.ContextUsage contextUsage) {
        return rebuild(sessionId, rows, hasOlder, status, latestRequestId, oldestCursor,
                queue, contextUsage, null, null);
    }

    public static SessionProjection rebuild(String sessionId,
                                            List<ConversationRow> rows,
                                            boolean hasOlder,
                                            ConversationRowStatus status,
                                            String latestRequestId,
                                            String oldestCursor,
                                            List<ConversationSessionState.QueueItem> queue,
                                            ConversationSessionState.ContextUsage contextUsage,
                                            ConversationSessionState.Subagents subagents,
                                            List<ConversationSessionState.BackgroundWork> backgroundWorks) {
        return new SessionProjection(
                sessionId, rows, hasOlder, status, latestRequestId, oldestCursor,
                queue, contextUsage, subagents, backgroundWorks);
    }

    public String sessionId() {
        return sessionId;
    }

    public synchronized String logEpoch() {
        return logEpoch;
    }

    public synchronized long seq() {
        return seq;
    }

    /**
     * 绑定会话单一 SSE 时钟：增量 seq 与流帧 eventSeq 同源发号，
     * 种子取落库水位与本地水位较大者，重启/重建不重号。
     */
    public synchronized void bindSeqAllocator(long seed,
                                              java.util.function.LongSupplier allocator) {
        if (allocator == null) {
            return;
        }
        this.seqAllocator = allocator;
        if (seed > seq) {
            seq = seed;
            deltaLog.markEvictedUpTo(seq);
        }
    }

    /** 每条增量一个水位（与流帧共用时钟，序号可有缺口，区间帧衔接）。 */
    public synchronized long nextSeq() {
        seq = seqAllocator == null ? seq + 1 : Math.max(seq + 1, seqAllocator.getAsLong());
        return seq;
    }

    /** 一条已发号并入日志的增量；{@code delta} 为深拷贝，可安全补发。 */
    public record SequencedDelta(long seq, String sentAt, ConversationDelta delta) {
    }

    /**
     * 给增量发号并记入有界日志。广播路径必须走这里而不是 {@link #nextSeq()}，
     * 否则序号推进了却没进日志，断线续传会在这个位置留下缺口。
     */
    public synchronized SequencedDelta recordDelta(ConversationDelta delta, String sentAt) {
        long assigned = nextSeq();
        ConversationDeltaLog.Entry entry = deltaLog.append(assigned, sentAt, delta);
        return new SequencedDelta(assigned, sentAt, entry.delta());
    }

    /** 增量日志里最旧一条的序号；日志为空时为当前水位 + 1。 */
    public synchronized long deltaLogEarliestSeq() {
        return deltaLog.earliestSeq(seq);
    }

    public synchronized int deltaLogSize() {
        return deltaLog.size();
    }

    public synchronized long deltaLogEstimatedBytes() {
        return deltaLog.estimatedBytes();
    }

    /** 一次续传补发：补到 {@code currentSeq} 为止的全部增量。 */
    public record DeltaReplay(long currentSeq, List<SequencedDelta> deltas) {
    }

    /**
     * 取水位之后的增量补发包。
     *
     * @return 日志能连续覆盖 {@code (baseSeq, 当前水位]} 时返回补发包
     *         （水位已最新时增量为空）；超窗或有缺口时返回 {@code null}，
     *         调用方回落完整快照
     */
    public synchronized DeltaReplay replayAfter(long baseSeq) {
        List<ConversationDeltaLog.Entry> entries = deltaLog.replayAfter(baseSeq, seq);
        if (entries == null) {
            return null;
        }
        List<SequencedDelta> deltas = new ArrayList<>(entries.size());
        for (ConversationDeltaLog.Entry entry : entries) {
            deltas.add(new SequencedDelta(entry.seq(), entry.sentAt(), entry.delta()));
        }
        return new DeltaReplay(seq, deltas);
    }

    public synchronized ConversationRowStatus status() {
        return status;
    }

    /**
     * 实时帧推进会话级状态。
     *
     * <p>活投影创建时会把当时的 {@code status/latestRequestId} 固定下来；之后新 run
     * 启动、收口只更新行，不会重建投影。若不在这里同步，界面会一直停在创建时的
     * “已暂停/上一轮”。状态变化同时补一条 {@code updateState}，保证观察连接一致。</p>
     */
    public synchronized List<ConversationDelta> advanceRun(String requestId,
                                                           ConversationRowStatus nextStatus) {
        boolean changed = false;
        boolean sameRun = StringUtils.isNotBlank(requestId)
                && StringUtils.equals(requestId, latestRequestId);
        if (StringUtils.isNotBlank(requestId) && !sameRun) {
            latestRequestId = requestId;
            changed = true;
        }
        // 同一 run 已真正收口（轮头 closed）后，迟到的 RUNNING 帧不能把
        // 会话状态重新打开（假活计时）；新 run 的 RUNNING 是正常续跑/新一轮。
        // 冷快照的会话状态可能滞后为终态但轮头未 closed，此时实时 RUNNING 仍要放行。
        if (sameRun && status != null && status.terminal()
                && nextStatus == ConversationRowStatus.RUNNING
                && hasClosedTurnHeader(requestId)) {
            nextStatus = status;
        }
        if (nextStatus != null && nextStatus != status) {
            status = nextStatus;
            changed = true;
        }
        if (!changed) {
            return List.of();
        }
        ConversationSessionState next =
                ConversationSessionState.fromRows(
                        sortedRows(), status, queue, contextUsage,
                        subagents, backgroundWorks);
        if (next.equals(lastState)) {
            return List.of();
        }
        lastState = next;
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE)
                .state(next)
                .build());
    }

    private boolean hasClosedTurnHeader(String requestId) {
        for (ConversationRow row : rowsById.values()) {
            if (row.getKind() != ConversationRowKind.TURN_HEADER
                    || row.getPayload() == null
                    || !Boolean.TRUE.equals(row.getPayload().get("closed"))) {
                continue;
            }
            if (StringUtils.equals(requestId, row.getRunId())) {
                return true;
            }
            Object runIds = row.getPayload().get("runIds");
            if (runIds instanceof List<?> ids) {
                for (Object id : ids) {
                    if (StringUtils.equals(requestId, String.valueOf(id))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public synchronized List<ConversationRow> rows() {
        return sortedRows();
    }

    public synchronized ConversationRow row(String rowId) {
        return rowId == null ? null : rowsById.get(rowId);
    }

    /**
     * HITL 结算后原地刷新同一行。
     *
     * <p>HITL 行是派发瞬间的快照，后续 answer/approve/complete 只写业务表，
     * 不会再有新的事件帧；如果等下一次冷回放，运行中的界面就会一直停在
     * “等待确认”。这里按业务身份找回同一行补终态，行身份和顺序都不变。</p>
     */
    public synchronized List<ConversationDelta> settleHitl(String identity,
                                                           Map<String, Object> patch) {
        ConversationRow row = findHitlRow(identity);
        if (row == null) {
            return List.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>(
                row.getPayload() == null ? Map.of() : row.getPayload());
        if (patch != null) {
            payload.putAll(patch);
        }
        payload.put("resolved", true);
        row.setPayload(payload);
        row.setStatus(ConversationRowStatus.COMPLETED);
        row.setUpdatedAt(java.time.Instant.now().toString());
        return List.of(delta(ConversationDelta.OP_UPSERT_ROW, row, null, null));
    }

    private ConversationRow findHitlRow(String identity) {
        if (StringUtils.isBlank(identity)) {
            return null;
        }
        String key = identity.trim();
        String rowId = "hitl:" + key;
        for (ConversationRow row : rowsById.values()) {
            if (row.getKind() != ConversationRowKind.HITL) {
                continue;
            }
            if (StringUtils.equals(rowId, row.getRowId())) {
                return row;
            }
            if (StringUtils.equals(key, payloadText(row, "questionId"))
                    || StringUtils.equals(key, payloadText(row, "approvalId"))
                    || StringUtils.equals(key, payloadText(row, "controlId"))
                    || StringUtils.equals(key, payloadText(row, "toolCallId"))) {
                return row;
            }
        }
        return null;
    }

    public synchronized ConversationSnapshot snapshot() {
        return ConversationSnapshot.builder()
                .sessionId(sessionId)
                .logEpoch(logEpoch)
                .seq(seq)
                .eventSeq(seq)
                .watermark(seq)
                .status(status)
                .state(ConversationSessionState.fromRows(
                        sortedRows(), status, queue, contextUsage,
                        subagents, backgroundWorks))
                .rows(sortedRows())
                .hasOlder(hasOlder)
                .oldestCursor(oldestCursor)
                .latestRequestId(latestRequestId)
                .build();
    }

    /**
     * 在行增量应用后补一条 {@code updateState}。
     *
     * <p>只有可能影响 state 的增量（轮次头、HITL、子 Agent、计划）才触发
     * 重新归约；普通正文追加不扫全量行，避免流式 token 把状态归约变成热点。</p>
     */
    public synchronized List<ConversationDelta> syncState(
            List<ConversationDelta> applied) {
        if (!affectsState(applied)) {
            return List.of();
        }
        ConversationSessionState next =
                ConversationSessionState.fromRows(
                        sortedRows(), status, queue, contextUsage,
                        subagents, backgroundWorks);
        if (next.equals(lastState)) {
            return List.of();
        }
        lastState = next;
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE)
                .state(next)
                .build());
    }

    /**
     * 队列变化只更新会话 state，不新增/删除行，也不绕开行水位。
     */
    public synchronized List<ConversationDelta> setQueue(
            List<ConversationSessionState.QueueItem> items) {
        List<ConversationSessionState.QueueItem> nextQueue =
                items == null ? List.of() : List.copyOf(items);
        if (nextQueue.equals(queue)) {
            return List.of();
        }
        queue = nextQueue;
        ConversationSessionState next =
                ConversationSessionState.fromRows(
                        sortedRows(), status, queue, contextUsage,
                        subagents, backgroundWorks);
        lastState = next;
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE)
                .state(next)
                .build());
    }

    /**
     * 上下文占用变化只更新会话 state，不新增行。
     */
    public synchronized List<ConversationDelta> setContextUsage(
            ConversationSessionState.ContextUsage usage) {
        if (java.util.Objects.equals(usage, contextUsage)) {
            return List.of();
        }
        contextUsage = usage;
        ConversationSessionState next =
                ConversationSessionState.fromRows(
                        sortedRows(), status, queue, contextUsage,
                        subagents, backgroundWorks);
        lastState = next;
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE)
                .state(next)
                .build());
    }

    /** 冷回放重建时静默写入，不产生增量。 */
    public synchronized void applyContextUsage(
            ConversationSessionState.ContextUsage usage) {
        contextUsage = usage;
        lastState = ConversationSessionState.fromRows(
                sortedRows(), status, queue, contextUsage,
                subagents, backgroundWorks);
    }

    /**
     * 更新会话级权威名册。与行无关；只有语义变化时才发 updateState。
     */
    public synchronized List<ConversationDelta> setSubagents(
            ConversationSessionState.Subagents nextSubagents) {
        ConversationSessionState.Subagents next = nextSubagents == null
                ? ConversationSessionState.Subagents.empty()
                : nextSubagents;
        if (next.equals(subagents)) {
            return List.of();
        }
        subagents = next;
        ConversationSessionState state = ConversationSessionState.fromRows(
                sortedRows(), status, queue, contextUsage,
                subagents, backgroundWorks);
        if (state.equals(lastState)) {
            return List.of();
        }
        lastState = state;
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE)
                .state(state)
                .build());
    }

    /**
     * 用会话级子 Agent 名册校准时间线卡状态。
     *
     * <p>后台 Agent 的父工具调用以 {@code async_launched} ACK 完成，终态事实在
     * 子会话/后台任务名册里，不在父工具行里。冷回放和缓存命中都必须用名册把
     * 仍运行或已终态的子 Agent 卡纠正回来。</p>
     */
    public synchronized List<ConversationDelta> reconcileSubagentDirectory(
            List<SubagentDirectoryEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        SubagentDirectoryIndex index = SubagentDirectoryIndex.of(entries);
        List<ConversationDelta> deltas = new ArrayList<>();
        for (ConversationRow row : rowsById.values()) {
            SubagentDirectoryEntry entry = index.find(row);
            if (entry != null && applyDirectoryEntry(row, entry)) {
                deltas.add(delta(ConversationDelta.OP_UPSERT_ROW, row, null, null));
            }
        }
        return deltas;
    }

    /** 冷回放重建前，用同一套规则校准尚未进入投影的行。 */
    public static void reconcileSubagentRows(List<ConversationRow> rows,
                                             List<SubagentDirectoryEntry> entries) {
        if (rows == null || rows.isEmpty() || entries == null || entries.isEmpty()) {
            return;
        }
        SubagentDirectoryIndex index = SubagentDirectoryIndex.of(entries);
        for (ConversationRow row : rows) {
            if (row == null) {
                continue;
            }
            SubagentDirectoryEntry entry = index.find(row);
            if (entry != null) {
                applyDirectoryEntry(row, entry);
            }
        }
    }

    private static boolean applyDirectoryEntry(ConversationRow row,
                                               SubagentDirectoryEntry entry) {
        if (row == null
                || row.getKind() != ConversationRowKind.SUBAGENT
                || row.getPayload() == null
                || entry == null) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>(row.getPayload());
        boolean changed = copyIfBlank(payload, "childSessionId", entry.getChildSessionId());
        changed |= copyIfBlank(payload, "childRequestId", entry.getChildRequestId());
        changed |= copyIfBlank(payload, "agentId", entry.getAgentId());
        changed |= copyIfBlank(payload, "backgroundTaskId", entry.getBackgroundTaskId());
        changed |= copyIfBlank(payload, "toolCallId", entry.getToolCallId());
        changed |= copyIfBlank(payload, "agentName", entry.getSubagentType());
        changed |= copyIfBlank(payload, "description", entry.getTitle());
        changed |= copyIfBlank(payload, "summary", entry.getSummary());

        String directoryStatus = StringUtils.lowerCase(
                StringUtils.trimToEmpty(entry.getStatus()));
        String currentPhase = StringUtils.lowerCase(StringUtils.trimToEmpty(
                payload.get("subAgentPhase") == null
                        ? null
                        : String.valueOf(payload.get("subAgentPhase"))));
        if (isTerminalDirectoryStatus(directoryStatus)) {
            ConversationRowStatus targetStatus = directoryRowStatus(directoryStatus);
            String targetPhase = directoryPhase(directoryStatus);
            if (row.getStatus() != targetStatus) {
                row.setStatus(targetStatus);
                changed = true;
            }
            if (!targetPhase.equals(currentPhase)) {
                payload.put("subAgentPhase", targetPhase);
                payload.put("state", targetPhase);
                changed = true;
            }
        } else if (!isTerminalPhase(currentPhase)) {
            if (row.getStatus() != ConversationRowStatus.RUNNING) {
                row.setStatus(ConversationRowStatus.RUNNING);
                changed = true;
            }
            if (StringUtils.isBlank(currentPhase)) {
                payload.put("subAgentPhase", "running");
                payload.put("state", "running");
                changed = true;
            }
        }
        if (changed) {
            row.setPayload(payload);
            row.setUpdatedAt(java.time.Instant.now().toString());
        }
        return changed;
    }

    private static boolean copyIfBlank(Map<String, Object> target,
                                       String key,
                                       String value) {
        if (StringUtils.isNotBlank(value)
                && StringUtils.isBlank(target.get(key) == null
                ? null : String.valueOf(target.get(key)))) {
            target.put(key, value);
            return true;
        }
        return false;
    }

    private static ConversationRowStatus directoryRowStatus(String status) {
        return switch (StringUtils.defaultString(status)) {
            case "success" -> ConversationRowStatus.COMPLETED;
            case "failed", "lost" -> ConversationRowStatus.FAILED;
            case "cancelled" -> ConversationRowStatus.CANCELLED;
            default -> ConversationRowStatus.RUNNING;
        };
    }

    private static String directoryPhase(String status) {
        return switch (StringUtils.defaultString(status)) {
            case "success" -> "completed";
            case "failed", "lost" -> "failed";
            case "cancelled" -> "cancelled";
            default -> "running";
        };
    }

    private static boolean isTerminalDirectoryStatus(String status) {
        return "success".equals(status)
                || "failed".equals(status)
                || "cancelled".equals(status)
                || "lost".equals(status);
    }

    private static boolean isTerminalPhase(String phase) {
        return "completed".equals(phase)
                || "complete".equals(phase)
                || "success".equals(phase)
                || "succeeded".equals(phase)
                || "done".equals(phase)
                || "answered".equals(phase)
                || "failed".equals(phase)
                || "failure".equals(phase)
                || "error".equals(phase)
                || "rejected".equals(phase)
                || "cancelled".equals(phase)
                || "canceled".equals(phase)
                || "stopped".equals(phase)
                || "terminated".equals(phase)
                || "suspended".equals(phase);
    }

    private static final class SubagentDirectoryIndex {
        private final Map<String, SubagentDirectoryEntry> byChild = new LinkedHashMap<>();
        private final Map<String, SubagentDirectoryEntry> byTool = new LinkedHashMap<>();
        private final Map<String, SubagentDirectoryEntry> byAgent = new LinkedHashMap<>();
        private final Map<String, SubagentDirectoryEntry> byTask = new LinkedHashMap<>();

        private static SubagentDirectoryIndex of(List<SubagentDirectoryEntry> entries) {
            SubagentDirectoryIndex index = new SubagentDirectoryIndex();
            for (SubagentDirectoryEntry entry : entries) {
                if (entry == null) {
                    continue;
                }
                index.put(index.byChild, entry.getChildSessionId(), entry);
                index.put(index.byTool, entry.getToolCallId(), entry);
                index.put(index.byAgent, entry.getAgentId(), entry);
                index.put(index.byTask, entry.getBackgroundTaskId(), entry);
            }
            return index;
        }

        private void put(Map<String, SubagentDirectoryEntry> target,
                         String key,
                         SubagentDirectoryEntry entry) {
            if (StringUtils.isNotBlank(key)) {
                target.putIfAbsent(key, entry);
            }
        }

        private SubagentDirectoryEntry find(ConversationRow row) {
            if (row == null || row.getKind() != ConversationRowKind.SUBAGENT
                    || row.getPayload() == null) {
                return null;
            }
            Map<String, Object> payload = row.getPayload();
            SubagentDirectoryEntry found = lookup(byChild, payload.get("childSessionId"));
            if (found != null) {
                return found;
            }
            found = lookup(byTool, payload.get("toolCallId"));
            if (found != null) {
                return found;
            }
            found = lookup(byAgent, payload.get("agentId"));
            if (found != null) {
                return found;
            }
            return lookup(byTask, payload.get("backgroundTaskId"));
        }

        private static SubagentDirectoryEntry lookup(Map<String, SubagentDirectoryEntry> map,
                                                       Object rawKey) {
            String key = rawKey == null ? null : String.valueOf(rawKey);
            return StringUtils.isBlank(key) ? null : map.get(key);
        }
    }

    public synchronized List<ConversationDelta> setBackgroundWorks(
            List<ConversationSessionState.BackgroundWork> nextWorks) {
        List<ConversationSessionState.BackgroundWork> next = nextWorks == null
                ? List.of()
                : List.copyOf(nextWorks);
        if (next.equals(backgroundWorks)) {
            return List.of();
        }
        backgroundWorks = next;
        ConversationSessionState state = ConversationSessionState.fromRows(
                sortedRows(), status, queue, contextUsage,
                subagents, backgroundWorks);
        if (state.equals(lastState)) {
            return List.of();
        }
        lastState = state;
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATE)
                .state(state)
                .build());
    }

    private boolean affectsState(List<ConversationDelta> deltas) {
        if (deltas == null || deltas.isEmpty()) {
            return false;
        }
        for (ConversationDelta delta : deltas) {
            if (delta == null || delta.getOp() == null
                    || ConversationDelta.OP_UPDATE_STATE.equals(delta.getOp())) {
                continue;
            }
            if (ConversationDelta.OP_UPSERT_ROW.equals(delta.getOp())) {
                if (delta.getRow() != null && isStateKind(delta.getRow().getKind())) {
                    return true;
                }
            } else if (ConversationDelta.OP_UPDATE_STATUS.equals(delta.getOp())
                    || ConversationDelta.OP_REMOVE_ROW.equals(delta.getOp())) {
                if (isStateRowId(delta.getRowId())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isStateKind(ConversationRowKind kind) {
        return kind == ConversationRowKind.TURN_HEADER
                || kind == ConversationRowKind.HITL
                || kind == ConversationRowKind.SUBAGENT
                || kind == ConversationRowKind.PLAN;
    }

    private boolean isStateRowId(String rowId) {
        String value = StringUtils.defaultString(rowId);
        return value.startsWith("hitl:")
                || value.startsWith("subagent:")
                || value.startsWith("plan:")
                || (value.startsWith("turn:") && value.endsWith(":header"));
    }

    /**
     * 为 run 的新行预留排序位：与冷回放同一号段
     * （{@code orderBase + run 内位置}），位置从该 run 已入仓行的
     * 最大号之后递增。mid-run 连接时冷行已占的位置不会被复用，
     * 新行永远排在已有行之后、下一 run 号段之前。
     */
    public synchronized long reserveOrderKey(String runId, long orderBase) {
        long existingMax = maxOrderKeyByRun.computeIfAbsent(
                StringUtils.defaultString(runId), key -> {
                    long max = 0L;
                    for (ConversationRow row : rowsById.values()) {
                        if (StringUtils.equals(row.getRunId(), runId)) {
                            max = Math.max(max, row.getOrderKey());
                        }
                    }
                    return max;
                });
        long candidate = Math.max(existingMax + 1, orderBase + 1);
        maxOrderKeyByRun.put(StringUtils.defaultString(runId), candidate);
        maxOrderKey = Math.max(maxOrderKey, candidate);
        return candidate;
    }

    /**
     * 账本里还查不到 run 数据库 id 时的临时号段：跳到现有最大值
     * 所在的下一号段，保证新轮不排到旧轮上面。查到真实基址后由
     * {@link #rekeyRunRows} 整轮平移纠正。
     */
    public synchronized long provisionalOrderBase() {
        return (maxOrderKey / ConversationRowMapper.ORDER_KEY_RUN_WIDTH + 1)
                * ConversationRowMapper.ORDER_KEY_RUN_WIDTH;
    }

    /**
     * 把临时号段的 run 行整轮平移到账本号段，返回需要广播的
     * upsert 增量。轮头/用户输入（base-2/base-1）一并平移。
     */
    public synchronized List<ConversationDelta> rekeyRunRows(
            String runId, long fromBase, long toBase) {
        if (fromBase == toBase || StringUtils.isBlank(runId)) {
            return List.of();
        }
        long shift = toBase - fromBase;
        List<ConversationDelta> deltas = new ArrayList<>();
        for (Map.Entry<String, ConversationRow> entry
                : new ArrayList<>(rowsById.entrySet())) {
            ConversationRow row = entry.getValue();
            if (!StringUtils.equals(row.getRunId(), runId)
                    || row.getOrderKey() < fromBase - 2
                    || row.getOrderKey() >= fromBase
                            + ConversationRowMapper.ORDER_KEY_RUN_WIDTH) {
                continue;
            }
            ConversationRow shifted = row.toBuilder()
                    .orderKey(row.getOrderKey() + shift)
                    .build();
            rowsById.put(entry.getKey(), shifted);
            maxOrderKey = Math.max(maxOrderKey, shifted.getOrderKey());
            maxOrderKeyByRun.merge(runId, shifted.getOrderKey(), Math::max);
            deltas.add(delta(ConversationDelta.OP_UPSERT_ROW, shifted, null, null));
        }
        return deltas;
    }

    /**
     * 新增或整行替换。
     *
     * <p>终态单向：已终态的行不接受运行态回写；正文为空时不覆盖已有正文。
     * 同轮终答与最后一条普通回复同文时，删除普通回复，只保留终答行。</p>
     */
    public synchronized List<ConversationDelta> upsert(ConversationRow incoming) {
        if (incoming == null || StringUtils.isBlank(incoming.getRowId())) {
            return List.of();
        }
        // 整行替换后客户端 inputText 回到窗口口径，旧增量坐标作废。
        inputStableLengthByRowId.remove(incoming.getRowId());
        List<ConversationDelta> draftDeltas = new ArrayList<>();
        incoming = absorbToolStreamDraft(incoming, draftDeltas);
        // 已存在规范 subagent 行时，派发行只贡献身份，不再单独成行。
        ConversationRow canonical = canonicalSubagentFor(incoming);
        if (canonical != null && !StringUtils.equals(canonical.getRowId(), incoming.getRowId())) {
            return absorbIntoCanonical(canonical, incoming);
        }
        // 同一个 subagent 可能先有进度行、后有 :final；终态行优先，
        // 进度行迟到时也只贡献身份，不能重新长出第二张卡。
        if (isCanonicalSubagentRow(incoming) && !isFinalSubagentRow(incoming)) {
            ConversationRow finalRow = finalSubagentFor(incoming);
            if (finalRow != null) {
                return absorbIntoCanonical(finalRow, incoming);
            }
        }
        if (isCanonicalSubagentRow(incoming)) {
            absorbDispatchIdentity(incoming);
        }
        ConversationRow existing = rowsById.get(incoming.getRowId());
        ConversationRow merged = existing == null ? incoming : merge(existing, incoming);
        rowsById.put(merged.getRowId(), merged);
        // 同一 run 已经有规范助手终答时，迟到的 run:*:final 别名不能再占一行。
        ConversationRow canonicalFinal = canonicalFinalForRun(merged.getRunId());
        if (canonicalFinal != null
                && !StringUtils.equals(canonicalFinal.getRowId(), merged.getRowId())
                && isExplicitFinal(merged)
                && StringUtils.equals(text(canonicalFinal), text(merged))) {
            rowsById.remove(merged.getRowId());
            return existing == null
                    ? List.of()
                    : List.of(delta(ConversationDelta.OP_REMOVE_ROW, null,
                            merged.getRowId(), null));
        }
        maxOrderKey = Math.max(maxOrderKey, merged.getOrderKey());
        if (StringUtils.isNotBlank(merged.getRunId())) {
            maxOrderKeyByRun.merge(
                    merged.getRunId(), merged.getOrderKey(), Math::max);
        }

        List<ConversationDelta> deltas = new ArrayList<>(2);
        deltas.addAll(draftDeltas);
        deltas.add(delta(ConversationDelta.OP_UPSERT_ROW, merged, null, null));
        deltas.addAll(removeDuplicatedFinalAnswer(merged));
        deltas.addAll(removeShadowedDispatchRows(merged));
        return deltas;
    }

    /**
     * 首个 delta 可能还没有 toolCallId，只能先落成 {@code tool:<streamToolKey>} 临时行。
     * 后续帧带 id 时把临时行的身份/参数并进规范行，再删掉临时行，保证整轮只有一张卡。
     */
    private ConversationRow absorbToolStreamDraft(ConversationRow incoming,
                                                  List<ConversationDelta> deltas) {
        if (incoming.getKind() != ConversationRowKind.TOOL_CALL) {
            return incoming;
        }
        String toolCallId = payloadText(incoming, "toolCallId");
        String streamToolKey = payloadText(incoming, "streamToolKey");
        if (StringUtils.isBlank(toolCallId) || StringUtils.isBlank(streamToolKey)) {
            return incoming;
        }
        String draftRowId = "tool:" + streamToolKey;
        if (StringUtils.equals(draftRowId, incoming.getRowId())) {
            // streamToolKey 回退成 toolCallId 时，临时行就是规范行本身。
            return incoming;
        }
        ConversationRow draft = rowsById.get(draftRowId);
        if (draft == null
                || draft.getKind() != ConversationRowKind.TOOL_CALL
                || (draft.getPayload() != null
                && StringUtils.isNotBlank(payloadText(draft, "toolCallId"))
                && !StringUtils.equals(toolCallId, payloadText(draft, "toolCallId")))) {
            return incoming;
        }
        incoming.setPayload(mergePayload(draft, incoming));
        incoming.setOrderKey(draft.getOrderKey());
        incoming.setCreatedAt(StringUtils.defaultIfBlank(
                draft.getCreatedAt(), incoming.getCreatedAt()));
        if (draft.getStatus() != null
                && draft.getStatus().terminal()
                && (incoming.getStatus() == null || !incoming.getStatus().terminal())) {
            // run 收口先把临时行收敛成终态后，迟到的规范行不能把它重新打开。
            incoming.setStatus(draft.getStatus());
        }
        rowsById.remove(draftRowId);
        inputStableLengthByRowId.remove(draftRowId);
        deltas.add(delta(ConversationDelta.OP_REMOVE_ROW, null, draftRowId, null));
        return incoming;
    }

    /** 向正文行追加增量；目标行不存在或已终态时返回空。 */
    public synchronized List<ConversationDelta> appendText(String rowId, String text) {
        if (StringUtils.isBlank(rowId) || text == null || text.isEmpty()) {
            return List.of();
        }
        ConversationRow existing = rowsById.get(rowId);
        if (existing == null
                || existing.getStatus().terminal()
                || (existing.getKind() != ConversationRowKind.ASSISTANT_TEXT
                && existing.getKind() != ConversationRowKind.REASONING)) {
            return List.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>(
                existing.getPayload() == null ? Map.of() : existing.getPayload());
        payload.put("text", StringUtils.defaultString(text(existing)) + text);
        existing.setPayload(payload);
        existing.setUpdatedAt(java.time.Instant.now().toString());
        return List.of(delta(ConversationDelta.OP_APPEND_TEXT, null, rowId, text));
    }

    /**
     * 工具入参增量：坐标连续才发 appendText(inputText)，否则返回空
     * 让调用方整行 upsert 回退。投影行 payload 仍更新为窗口+计数
     * （快照口径），增量帧只带新增片段与未截断计数。
     * 片段可为空（敏感值生长被脱敏扣住时计数仍要跳动）。
     */
    public synchronized List<ConversationDelta> appendToolInput(
            ConversationRow incoming, String fragment, long fromStableLength) {
        if (incoming == null || fragment == null
                || incoming.getKind() != ConversationRowKind.TOOL_CALL) {
            return List.of();
        }
        ConversationRow existing = rowsById.get(incoming.getRowId());
        Long stable = inputStableLengthByRowId.get(incoming.getRowId());
        if (existing == null || stable == null
                || stable.longValue() != fromStableLength
                || existing.getKind() != ConversationRowKind.TOOL_CALL
                || (existing.getStatus() != null && existing.getStatus().terminal())
                || !sameIdentity(existing, incoming)) {
            return List.of();
        }
        existing.setPayload(mergePayload(existing, incoming));
        existing.setUpdatedAt(StringUtils.defaultIfBlank(
                incoming.getUpdatedAt(), java.time.Instant.now().toString()));
        inputStableLengthByRowId.put(incoming.getRowId(),
                fromStableLength + fragment.length());
        Map<String, Object> payload = incoming.getPayload() == null
                ? Map.of() : incoming.getPayload();
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_APPEND_TEXT)
                .rowId(incoming.getRowId())
                .field(ConversationDelta.FIELD_INPUT_TEXT)
                .text(fragment)
                .inputTruncated(booleanValue(payload.get("inputTruncated")))
                .inputLength(intValue(payload.get("inputLength")))
                .inputBodyLength(intValue(payload.get("inputBodyLength")))
                .inputLineCount(intValue(payload.get("inputLineCount")))
                .build());
    }

    /** 整行 upsert 工具入参流后登记坐标，后续片段从此续拼。 */
    public synchronized void noteToolInputStable(String rowId, long stableLength) {
        ConversationRow existing = rowId == null ? null : rowsById.get(rowId);
        if (existing != null
                && existing.getKind() == ConversationRowKind.TOOL_CALL
                && (existing.getStatus() == null
                        || !existing.getStatus().terminal())) {
            inputStableLengthByRowId.put(rowId, stableLength);
        }
    }

    private boolean sameIdentity(ConversationRow existing, ConversationRow incoming) {
        if (existing.getStatus() != incoming.getStatus()) {
            return false;
        }
        for (String key : List.of("toolName", "toolCallId", "streamToolKey")) {
            String incomingValue = payloadText(incoming, key);
            if (StringUtils.isNotBlank(incomingValue)
                    && !StringUtils.equals(incomingValue, payloadText(existing, key))) {
                return false;
            }
        }
        return true;
    }

    private static Boolean booleanValue(Object value) {
        return value instanceof Boolean bool ? bool : null;
    }

    private static Integer intValue(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    public synchronized List<ConversationDelta> removeRow(String rowId) {
        inputStableLengthByRowId.remove(rowId);
        if (StringUtils.isBlank(rowId) || rowsById.remove(rowId) == null) {
            return List.of();
        }
        return List.of(delta(ConversationDelta.OP_REMOVE_ROW, null, rowId, null));
    }

    public synchronized List<ConversationDelta> updateStatus(String rowId,
                                                             ConversationRowStatus status) {
        ConversationRow existing = rowId == null ? null : rowsById.get(rowId);
        if (existing == null || status == null || existing.getStatus() == status) {
            return List.of();
        }
        // 轮次头是“当前轮状态”的载体：续跑 run 开始时它需要从上一段终态
        // 重新回到 RUNNING；普通行仍然终态单向，不能被迟到帧重新打开。
        if (existing.getStatus().terminal()
                && status == ConversationRowStatus.RUNNING
                && existing.getKind() != ConversationRowKind.TURN_HEADER) {
            return List.of();
        }
        existing.setStatus(status);
        existing.setUpdatedAt(java.time.Instant.now().toString());
        return List.of(ConversationDelta.builder()
                .op(ConversationDelta.OP_UPDATE_STATUS)
                .rowId(rowId)
                .status(status)
                .build());
    }

    /**
     * 字段级合并 payload 并整行下发。
     *
     * <p>轮次头的 state / endedAt / activeMs / workSegments 是服务端派生事实，
     * 实时收口时需要和状态一起更新；这里只补字段，不清掉其他身份字段。</p>
     */
    public synchronized List<ConversationDelta> updatePayload(
            String rowId, Map<String, Object> patch) {
        ConversationRow existing = rowId == null ? null : rowsById.get(rowId);
        if (existing == null || patch == null || patch.isEmpty()) {
            return List.of();
        }
        Map<String, Object> effectivePatch = patch;
        if (isStaleRunningHeader(existing, patch)) {
            effectivePatch = new LinkedHashMap<>(patch);
            for (String key : TERMINAL_HEADER_KEYS) {
                effectivePatch.remove(key);
            }
            if (effectivePatch.isEmpty()) {
                return List.of();
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>(
                existing.getPayload() == null ? Map.of() : existing.getPayload());
        payload.putAll(effectivePatch);
        existing.setPayload(payload);
        existing.setUpdatedAt(java.time.Instant.now().toString());
        return List.of(delta(ConversationDelta.OP_UPSERT_ROW, existing, null, null));
    }

    /**
     * 子 Agent 进度是已有派发行的运行态补丁，不是一条独立事实。
     *
     * <p>ZCode 的 v4 协议把 subagent 行限制为 spawned/stopped 生命周期，
     * progress 只更新运行态。这里保持同一语义：找不到派发行就丢弃，
     * 绝不允许 progress 自己长出一张没有 childSessionId 的卡片。</p>
     */
    public synchronized List<ConversationDelta> applySubAgentProgress(
            Map<String, Object> eventData) {
        if (eventData == null || eventData.isEmpty()) {
            return List.of();
        }
        String parentToolCallId = firstEventText(
                eventData, "parentToolUseId", "parentToolCallId");
        String childSessionId = firstEventText(eventData, "childSessionId");
        ConversationRow target = findDispatchRow(parentToolCallId, childSessionId);
        if (target == null) {
            return List.of();
        }

        Map<String, Object> patch = new LinkedHashMap<>();
        String phase = firstEventText(eventData, "phase", "status");
        if (StringUtils.isNotBlank(phase)) {
            patch.put("subAgentPhase", phase);
        }
        Object elapsed = eventData.get("elapsedMs");
        if (!(elapsed instanceof Number)) {
            elapsed = eventData.get("durationMs");
        }
        if (elapsed instanceof Number number) {
            patch.put("subAgentElapsedMs", number.longValue());
        }
        String progressKind = firstEventText(eventData, "kind");
        String body = firstEventText(eventData, "text", "message", "summary");
        if ("text".equals(progressKind) && StringUtils.isNotBlank(body)) {
            patch.put("subAgentLiveText", body);
        }
        if ("line".equals(progressKind) && StringUtils.isNotBlank(body)) {
            List<String> lines = new ArrayList<>();
            Object raw = target.getPayload() == null
                    ? null
                    : target.getPayload().get("subAgentProgressLines");
            if (raw instanceof List<?> existing) {
                for (Object item : existing) {
                    if (item != null && StringUtils.isNotBlank(String.valueOf(item))) {
                        lines.add(String.valueOf(item));
                    }
                }
            }
            lines.add(body);
            patch.put("subAgentProgressLines", lines);
        }
        if (patch.isEmpty()) {
            return List.of();
        }
        return updatePayload(target.getRowId(), patch);
    }

    private ConversationRow findDispatchRow(String parentToolCallId,
                                            String childSessionId) {
        ConversationRow toolRow = null;
        for (ConversationRow row : rowsById.values()) {
            if (row.getKind() != ConversationRowKind.SUBAGENT
                    && row.getKind() != ConversationRowKind.TOOL_CALL) {
                continue;
            }
            boolean sameTool = StringUtils.isNotBlank(parentToolCallId)
                    && StringUtils.equals(parentToolCallId,
                    payloadText(row, "toolCallId"));
            boolean sameChild = StringUtils.isNotBlank(childSessionId)
                    && StringUtils.equals(childSessionId,
                    payloadText(row, "childSessionId"));
            if (row.getKind() == ConversationRowKind.SUBAGENT
                    && (sameTool || sameChild)) {
                return row;
            }
            if (row.getKind() == ConversationRowKind.TOOL_CALL && sameTool) {
                toolRow = row;
            }
        }
        return toolRow;
    }

    private static String firstEventText(Map<String, Object> eventData,
                                         String... keys) {
        for (String key : keys) {
            Object value = eventData.get(key);
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    /**
     * run 收口时把它名下所有仍为 RUNNING 的行一起收敛。
     *
     * <p>实时流里的思考/正文行只会在自己的末帧升级；如果末帧被合并进终答、
     * 或在断线/重连时没有到达，这些行会永久停在 RUNNING，前端就会继续显示
     * “工作中”和完成态扫光。run 的终态是比单行迟到状态更高一级的事实。</p>
     */
    public synchronized List<ConversationDelta> finishRun(String runId,
                                                           ConversationRowStatus status) {
        if (StringUtils.isBlank(runId) || status == null || !status.terminal()) {
            return List.of();
        }
        List<ConversationDelta> deltas = new ArrayList<>();
        for (ConversationRow row : rowsById.values()) {
            if (!StringUtils.equals(runId, row.getRunId())
                    || row.getStatus() != ConversationRowStatus.RUNNING) {
                continue;
            }
            row.setStatus(status);
            row.setUpdatedAt(java.time.Instant.now().toString());
            deltas.add(ConversationDelta.builder()
                    .op(ConversationDelta.OP_UPDATE_STATUS)
                    .rowId(row.getRowId())
                    .status(status)
                    .build());
        }
        return deltas;
    }

    private ConversationDelta delta(String op,
                                    ConversationRow row,
                                    String rowId,
                                    String text) {
        return ConversationDelta.builder()
                .op(op)
                .row(row)
                .rowId(rowId)
                .text(text)
                .build();
    }

    private ConversationRow merge(ConversationRow existing, ConversationRow incoming) {
        Map<String, Object> payload = mergePayload(existing, incoming);
        if (isStaleRunningHeader(existing, incoming.getPayload())) {
            // 行状态有终态锁，但 payload.state 是前端计时/标题的真相源：
            // 迟到的 RUNNING 轮头（同 run 快照/重放）不能把已终态轮头重新打开。
            payload = restoreTerminalHeaderPayload(existing, payload);
        }
        ConversationRowKind kind = mergeKind(existing.getKind(), incoming.getKind());
        ConversationRowStatus status = mergeStatus(existing.getStatus(), incoming.getStatus());
        payload = reprojectMcpDisplay(payload, status);
        return ConversationRow.builder()
                .protocolVersion(incoming.getProtocolVersion())
                .rowId(existing.getRowId())
                .entityId(existing.getEntityId())
                .sessionId(incoming.getSessionId())
                .runId(incoming.getRunId())
                .turnId(incoming.getTurnId())
                .assistantResponseId(StringUtils.defaultIfBlank(
                        incoming.getAssistantResponseId(), existing.getAssistantResponseId()))
                .kind(kind)
                .status(status)
                .orderKey(existing.getOrderKey() > 0 ? existing.getOrderKey() : incoming.getOrderKey())
                .parentRowId(StringUtils.defaultIfBlank(
                        incoming.getParentRowId(), existing.getParentRowId()))
                .createdAt(StringUtils.defaultIfBlank(existing.getCreatedAt(), incoming.getCreatedAt()))
                .updatedAt(StringUtils.defaultIfBlank(incoming.getUpdatedAt(), existing.getUpdatedAt()))
                .payload(payload)
                .build();
    }

    /**
     * MCP 工具行由多帧拼成（ToolCall 包装帧 + 解包后的真实工具帧），
     * 每帧各自算出的 display 只对当帧事实成立。合并后按合并事实重投影一次，
     * 否则卡片会停在“先到的那一帧”上，服务名退化成归一化片段。
     */
    private Map<String, Object> reprojectMcpDisplay(Map<String, Object> payload,
                                                    ConversationRowStatus status) {
        if (payload == null) {
            return payload;
        }
        String toolName = String.valueOf(payload.get("toolName"));
        if (StringUtils.isBlank(toolName) || !toolName.startsWith("mcp__")) {
            return payload;
        }
        Object outputRaw = payload.get("output");
        Map<String, Object> output = new LinkedHashMap<>();
        if (outputRaw instanceof Map<?, ?> map) {
            map.forEach((key, value) -> output.put(String.valueOf(key), value));
        }
        String text = StringUtils.defaultString(String.valueOf(output.get("text")));
        if ("null".equals(text)) {
            text = "";
        }
        ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                toolName,
                payload.get("input"),
                text,
                null,
                Map.of(),
                status == ConversationRowStatus.RUNNING,
                status == ConversationRowStatus.FAILED
        );
        output.put("text", StringUtils.defaultString(projection.text()));
        output.put("display", projection.display());
        if (projection.truncated()) {
            output.put("truncated", true);
        } else {
            output.remove("truncated");
        }
        Map<String, Object> updated = new LinkedHashMap<>(payload);
        updated.put("output", output);
        return updated;
    }

    /**
     * 工具行是逐帧长出来的：delta 可能只带参数，tool_result 可能只带输出。
     * 后到的帧只能补齐/覆盖自己携带的字段，不能拿空值抹掉已经确定的身份。
     */
    private Map<String, Object> mergePayload(ConversationRow existing,
                                             ConversationRow incoming) {
        Map<String, Object> incomingPayload = incoming.getPayload();
        if (!hasContent(incomingPayload)) {
            return existing.getPayload();
        }
        if (!hasContent(existing.getPayload())) {
            return incomingPayload;
        }
        Map<String, Object> merged = new LinkedHashMap<>(existing.getPayload());
        incomingPayload.forEach((key, value) -> {
            if ("output".equals(key)) {
                merged.put(key, mergeToolOutput(existing.getPayload().get("output"), value));
                return;
            }
            if (isMeaningful(value) || !merged.containsKey(key)) {
                merged.put(key, value);
            }
        });
        preserveToolDisplayMetadata(existing.getPayload(), merged);
        return merged;
    }

    /**
     * deep_search 的展示由多帧阶段快照累计而成；tool_result 只负责收口状态，
     * 它携带的兜底 display 不含章节和报告正文，不能用空壳覆盖已到达的完整阶段。
     */
    private Object mergeToolOutput(Object existingOutput, Object incomingOutput) {
        if (incomingOutput == null) {
            return existingOutput;
        }
        Map<String, Object> existingMap = asMetadataMap(existingOutput);
        Map<String, Object> incomingMap = asMetadataMap(incomingOutput);
        if (existingMap == null || incomingMap == null
                || !isDeepSearchDisplay(existingMap.get("display"))
                || !isDeepSearchDisplay(incomingMap.get("display"))) {
            return incomingOutput;
        }
        Map<String, Object> merged = new LinkedHashMap<>(existingMap);
        incomingMap.forEach((key, value) -> {
            if ("display".equals(key)) {
                merged.put(key, mergeDeepSearchDisplay(existingMap.get("display"), value));
                return;
            }
            if (isMeaningful(value) || !merged.containsKey(key)) {
                merged.put(key, value);
            }
        });
        return merged;
    }

    /**
     * deep_search 的阶段帧是累计快照，但 tool_result 收口帧只带最小兜底 display。
     * 因此按字段合并：后到的帧缺正文、章节、来源或查询时保留之前已经到达的内容，
     * 后到的非空字段则覆盖旧值（例如最终报告替换流式增量）。
     */
    private Object mergeDeepSearchDisplay(Object existingDisplay, Object incomingDisplay) {
        if (existingDisplay instanceof ToolDisplay.DeepSearch existing
                && incomingDisplay instanceof ToolDisplay.DeepSearch incoming) {
            return new ToolDisplay.DeepSearch(
                    firstNonBlank(incoming.query(), existing.query()),
                    firstNonBlank(incoming.stage(), existing.stage()),
                    hasItems(incoming.queries()) ? incoming.queries() : existing.queries(),
                    hasItems(incoming.chapters()) ? incoming.chapters() : existing.chapters(),
                    hasItems(incoming.sources()) ? incoming.sources() : existing.sources(),
                    firstNonBlank(incoming.answer(), existing.answer()),
                    incoming.chapterStreaming(),
                    firstNonBlank(incoming.stopReason(), existing.stopReason())
            );
        }
        Map<String, Object> existingMap = asMetadataMap(existingDisplay);
        Map<String, Object> incomingMap = asMetadataMap(incomingDisplay);
        if (existingMap == null || incomingMap == null) {
            return incomingDisplay;
        }
        Map<String, Object> merged = new LinkedHashMap<>(existingMap);
        incomingMap.forEach((key, value) -> {
            if (isMeaningful(value) || !merged.containsKey(key)) {
                merged.put(key, value);
            }
        });
        merged.remove("chapterStreaming");
        if (incomingMap.containsKey("chapterStreaming")) {
            merged.put("chapterStreaming", incomingMap.get("chapterStreaming"));
        }
        return merged;
    }

    private boolean isDeepSearchDisplay(Object display) {
        if (display instanceof ToolDisplay.DeepSearch) {
            return true;
        }
        Map<String, Object> map = asMetadataMap(display);
        return map != null && "deep_search".equals(map.get("kind"));
    }

    private String firstNonBlank(String primary, String fallback) {
        return StringUtils.isNotBlank(primary) ? primary : fallback;
    }

    private boolean hasItems(java.util.Collection<?> items) {
        return items != null && !items.isEmpty();
    }

    /**
     * 展示元数据是行级事实：首帧注入后，后续只带原始参数的帧不能把它覆盖掉，
     * 否则实时卡片会在终态从“高德地图”退回归一化片段。
     */
    private void preserveToolDisplayMetadata(Map<String, Object> existingPayload,
                                             Map<String, Object> merged) {
        // 只处理结构化 input；inputText 必须保持原始字符串，卡片摘要依赖它。
        Map<String, Object> source = asMetadataMap(existingPayload.get("input"));
        if (source == null || source.isEmpty()) {
            return;
        }
        Map<String, Object> target = asMetadataMap(merged.get("input"));
        if (target == null) {
            return;
        }
        source.forEach(target::putIfAbsent);
        merged.put("input", target);
    }

    private Map<String, Object> asMetadataMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), item));
            return copy;
        }
        if (!(value instanceof String text) || StringUtils.isBlank(text)) {
            return null;
        }
        try {
            Map<?, ?> parsed = JSON.parseObject(text, Map.class);
            if (parsed == null) {
                return null;
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            parsed.forEach((key, item) -> copy.put(String.valueOf(key), item));
            return copy;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isMeaningful(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof String text) {
            return StringUtils.isNotBlank(text);
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        if (value instanceof java.util.Collection<?> collection) {
            return !collection.isEmpty();
        }
        return true;
    }

    private static final List<String> TERMINAL_HEADER_KEYS = List.of(
            "state", "status", "runOutcome", "closed", "endedAt",
            "activeMs", "durationMs", "conclusionRowId", "workSegments");

    /**
     * 已终态轮头收到 RUNNING 载荷时，区分「续跑重开」与「迟到覆盖」：
     * 续跑的 workSegments 末段是新 runId（不在已有 runIds 里），放行；
     * 末段仍是已有 run（或没有新段）的是迟到快照/重放，不能覆盖终态。
     */
    private boolean isStaleRunningHeader(ConversationRow existing,
                                         Map<String, Object> incomingPayload) {
        if (existing == null
                || existing.getKind() != ConversationRowKind.TURN_HEADER
                || existing.getStatus() == null
                || !existing.getStatus().terminal()
                || incomingPayload == null) {
            return false;
        }
        boolean running = "RUNNING".equalsIgnoreCase(
                String.valueOf(incomingPayload.get("state")))
                || "RUNNING".equalsIgnoreCase(
                        String.valueOf(incomingPayload.get("status")));
        if (!running) {
            return false;
        }
        String latestSegmentRunId = null;
        if (incomingPayload.get("workSegments") instanceof List<?> segments
                && !segments.isEmpty()
                && segments.get(segments.size() - 1) instanceof Map<?, ?> last) {
            Object runId = last.get("runId");
            latestSegmentRunId = runId == null ? null : String.valueOf(runId);
        }
        if (StringUtils.isBlank(latestSegmentRunId)) {
            return true;
        }
        if (StringUtils.equals(latestSegmentRunId, existing.getRunId())) {
            return true;
        }
        Object runIds = existing.getPayload() == null
                ? null : existing.getPayload().get("runIds");
        if (runIds instanceof List<?> ids) {
            for (Object id : ids) {
                if (StringUtils.equals(latestSegmentRunId, String.valueOf(id))) {
                    return true;
                }
            }
        }
        return false;
    }

    private Map<String, Object> restoreTerminalHeaderPayload(
            ConversationRow existing, Map<String, Object> merged) {
        Map<String, Object> payload = new LinkedHashMap<>(
                merged == null ? Map.of() : merged);
        Map<String, Object> existingPayload = existing.getPayload() == null
                ? Map.of() : existing.getPayload();
        for (String key : TERMINAL_HEADER_KEYS) {
            if (existingPayload.containsKey(key)) {
                payload.put(key, existingPayload.get(key));
            } else {
                payload.remove(key);
            }
        }
        if (Boolean.TRUE.equals(existingPayload.get("hasToolFailure"))) {
            payload.put("hasToolFailure", true);
        }
        return payload;
    }

    private ConversationRowStatus mergeStatus(ConversationRowStatus current,
                                              ConversationRowStatus incoming) {
        if (current == null) {
            return incoming;
        }
        if (incoming == null) {
            return current;
        }
        return current.terminal() ? current : incoming;
    }

    /**
     * 派发工具行在 {@code tool_call} 时还没有子会话身份，{@code tool_result} 才补上。
     * 同一 rowId 的类型必须允许 {@code toolCall → subagent} 升级，否则卡片永远停在工具态。
     */
    private ConversationRowKind mergeKind(ConversationRowKind current,
                                          ConversationRowKind incoming) {
        if (current == ConversationRowKind.TOOL_CALL && incoming == ConversationRowKind.SUBAGENT) {
            return ConversationRowKind.SUBAGENT;
        }
        return current;
    }

    /**
     * 账本目录里的 {@code subagent:*} 行是规范身份；由派发工具行提升来的行
     * 只在没有规范行时保留。
     */
    private ConversationRow canonicalSubagentFor(ConversationRow incoming) {
        if (incoming.getKind() != ConversationRowKind.TOOL_CALL
                && incoming.getKind() != ConversationRowKind.SUBAGENT) {
            return null;
        }
        if (isCanonicalSubagentRow(incoming)) {
            return null;
        }
        String toolCallId = payloadText(incoming, "toolCallId");
        if (StringUtils.isNotBlank(toolCallId)) {
            for (ConversationRow row : rowsById.values()) {
                if (isCanonicalSubagentRow(row)
                        && StringUtils.equals(toolCallId, payloadText(row, "toolCallId"))) {
                    return row;
                }
            }
        }
        String childSessionId = payloadText(incoming, "childSessionId");
        if (StringUtils.isBlank(childSessionId)) {
            return null;
        }
        for (ConversationRow row : rowsById.values()) {
            if (isCanonicalSubagentRow(row)
                    && StringUtils.equals(childSessionId, payloadText(row, "childSessionId"))) {
                return row;
            }
        }
        return null;
    }

    private List<ConversationDelta> removeShadowedDispatchRows(ConversationRow canonical) {
        if (!isCanonicalSubagentRow(canonical)) {
            return List.of();
        }
        String toolCallId = payloadText(canonical, "toolCallId");
        String childSessionId = payloadText(canonical, "childSessionId");
        if (StringUtils.isBlank(toolCallId) && StringUtils.isBlank(childSessionId)) {
            return List.of();
        }
        List<String> shadowed = rowsById.values().stream()
                .filter(row -> !StringUtils.equals(row.getRowId(), canonical.getRowId()))
                .filter(row -> sameDispatch(row, toolCallId, childSessionId))
                .map(ConversationRow::getRowId)
                .toList();
        return removeAll(shadowed);
    }

    /**
     * 规范行收口：把派发行上的子会话身份补到规范行，并移除派发行。
     */
    private List<ConversationDelta> absorbIntoCanonical(ConversationRow canonical,
                                                        ConversationRow incoming) {
        List<ConversationDelta> deltas = new ArrayList<>(2);
        if (mergeSubAgentIdentity(canonical, incoming)) {
            deltas.add(delta(ConversationDelta.OP_UPSERT_ROW, canonical, null, null));
        }
        if (rowsById.remove(incoming.getRowId()) != null) {
            deltas.add(delta(ConversationDelta.OP_REMOVE_ROW, null, incoming.getRowId(), null));
        }
        return deltas;
    }

    /**
     * 规范行到达时，从同 run 的派发行/进度行吸收身份与展示名。
     */
    private void absorbDispatchIdentity(ConversationRow canonical) {
        String toolCallId = payloadText(canonical, "toolCallId");
        String childSessionId = payloadText(canonical, "childSessionId");
        for (ConversationRow row : rowsById.values()) {
            if (StringUtils.equals(row.getRowId(), canonical.getRowId())
                    || isCanonicalSubagentRow(row)
                    || (row.getKind() != ConversationRowKind.TOOL_CALL
                    && row.getKind() != ConversationRowKind.SUBAGENT)) {
                continue;
            }
            boolean sameToolCall = StringUtils.isNotBlank(toolCallId)
                    && StringUtils.equals(toolCallId, payloadText(row, "toolCallId"));
            boolean sameChild = StringUtils.isNotBlank(childSessionId)
                    && StringUtils.equals(childSessionId, payloadText(row, "childSessionId"));
            if (sameToolCall || sameChild) {
                mergeSubAgentIdentity(canonical, row);
            }
        }
    }

    private ConversationRow finalSubagentFor(ConversationRow incoming) {
        String toolCallId = payloadText(incoming, "toolCallId");
        if (StringUtils.isBlank(toolCallId)) {
            return null;
        }
        for (ConversationRow row : rowsById.values()) {
            if (isFinalSubagentRow(row)
                    && StringUtils.equals(toolCallId, payloadText(row, "toolCallId"))) {
                return row;
            }
        }
        return null;
    }

    private boolean mergeSubAgentIdentity(ConversationRow target, ConversationRow source) {
        if (target == null || source == null) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>(
                target.getPayload() == null ? Map.of() : target.getPayload());
        boolean changed = false;
        changed |= copyIfBlank(payload, source, "childSessionId");
        changed |= copyIfBlank(payload, source, "childRequestId");
        changed |= copyIfBlank(payload, source, "agentName");
        changed |= copyIfBlank(payload, source, "description");
        changed |= copyIfBlank(payload, source, "toolCallId");
        if (changed) {
            target.setPayload(payload);
        }
        return changed;
    }

    private boolean copyIfBlank(Map<String, Object> target,
                                ConversationRow source,
                                String field) {
        if (StringUtils.isNotBlank(payloadTextValue(target.get(field)))) {
            return false;
        }
        String value = payloadText(source, field);
        if (StringUtils.isBlank(value)) {
            return false;
        }
        target.put(field, value);
        return true;
    }

    private boolean sameDispatch(ConversationRow row,
                                 String toolCallId,
                                 String childSessionId) {
        if (StringUtils.isNotBlank(toolCallId)
                && StringUtils.equals(toolCallId, payloadText(row, "toolCallId"))) {
            return true;
        }
        return StringUtils.isNotBlank(childSessionId)
                && StringUtils.equals(childSessionId, payloadText(row, "childSessionId"));
    }

    private boolean isCanonicalSubagentRow(ConversationRow row) {
        return row != null
                && row.getKind() == ConversationRowKind.SUBAGENT
                && StringUtils.startsWith(StringUtils.defaultString(row.getRowId()), "subagent:");
    }

    private boolean isFinalSubagentRow(ConversationRow row) {
        return isCanonicalSubagentRow(row)
                && StringUtils.endsWith(StringUtils.defaultString(row.getRowId()), ":final");
    }

    private static String payloadTextValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private List<ConversationDelta> removeDuplicatedFinalAnswer(ConversationRow finalRow) {
        if (finalRow.getKind() != ConversationRowKind.ASSISTANT_TEXT
                || !isExplicitFinal(finalRow)
                || StringUtils.isBlank(payloadText(finalRow, "text"))) {
            return List.of();
        }
        ConversationRow canonical = canonicalFinalForRun(finalRow.getRunId());
        if (canonical == null) {
            return List.of();
        }
        String text = payloadText(finalRow, "text");
        List<String> duplicated = rowsById.values().stream()
                .filter(row -> row.getKind() == ConversationRowKind.ASSISTANT_TEXT)
                .filter(row -> !StringUtils.equals(row.getRowId(), canonical.getRowId()))
                .filter(row -> StringUtils.equals(StringUtils.defaultString(row.getRunId()),
                        StringUtils.defaultString(finalRow.getRunId())))
                .filter(row -> StringUtils.equals(text, payloadText(row, "text")))
                .map(ConversationRow::getRowId)
                .toList();
        return removeAll(duplicated);
    }

    private ConversationRow canonicalFinalForRun(String runId) {
        ConversationRow best = null;
        for (ConversationRow row : rowsById.values()) {
            if (row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || StringUtils.isBlank(payloadText(row, "text"))
                    || !isExplicitFinal(row)
                    || !StringUtils.equals(
                            StringUtils.defaultString(row.getRunId()),
                            StringUtils.defaultString(runId))) {
                continue;
            }
            if (best == null || preferCanonicalFinal(row, best)) {
                best = row;
            }
        }
        return best;
    }

    private static boolean isExplicitFinal(ConversationRow row) {
        return isRunFinal(row.getRowId())
                || "final".equalsIgnoreCase(payloadText(row, "phase"));
    }

    private static boolean preferCanonicalFinal(ConversationRow candidate,
                                                ConversationRow existing) {
        boolean candidateSynthetic = isRunFinal(candidate.getRowId());
        boolean existingSynthetic = isRunFinal(existing.getRowId());
        if (candidateSynthetic != existingSynthetic) {
            return !candidateSynthetic;
        }
        return candidate.getOrderKey() > existing.getOrderKey();
    }

    private List<ConversationDelta> removeAll(List<String> rowIds) {
        if (rowIds.isEmpty()) {
            return List.of();
        }
        List<ConversationDelta> deltas = new ArrayList<>(rowIds.size());
        for (String rowId : rowIds) {
            rowsById.remove(rowId);
            deltas.add(delta(ConversationDelta.OP_REMOVE_ROW, null, rowId, null));
        }
        return deltas;
    }

    private List<ConversationRow> sortedRows() {
        List<ConversationRow> rows = new ArrayList<>(rowsById.values());
        rows.sort(java.util.Comparator
                .comparingLong(ConversationRow::getOrderKey)
                .thenComparing(row -> StringUtils.defaultString(row.getRowId())));
        return List.copyOf(rows);
    }

    private static boolean isRunFinal(String rowId) {
        String value = StringUtils.defaultString(rowId);
        return value.startsWith("run:") && value.endsWith(":final");
    }

    private static String text(ConversationRow row) {
        return payloadText(row, "text");
    }

    private static String payloadText(ConversationRow row, String field) {
        if (row == null || row.getPayload() == null) {
            return null;
        }
        Object value = row.getPayload().get(field);
        return value == null ? null : String.valueOf(value);
    }

    private static boolean hasContent(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return false;
        }
        return payload.values().stream().anyMatch(value ->
                value != null && StringUtils.isNotBlank(String.valueOf(value)));
    }
}
