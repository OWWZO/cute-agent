package org.wwz.ai.application.agent.conversation;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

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
    private final ConversationRowStatus status;
    private final String latestRequestId;
    private final String oldestCursor;

    private long nextOrderKey;
    private long seq;

    private SessionProjection(String sessionId,
                              List<ConversationRow> rows,
                              boolean hasOlder,
                              ConversationRowStatus status,
                              String latestRequestId,
                              String oldestCursor) {
        this.sessionId = sessionId;
        this.logEpoch = UUID.randomUUID().toString();
        this.rowsById = new LinkedHashMap<>();
        long maxOrderKey = 0L;
        for (ConversationRow row : ConversationRowNormalizer.normalize(rows)) {
            rowsById.put(row.getRowId(), row);
            maxOrderKey = Math.max(maxOrderKey, row.getOrderKey());
        }
        this.nextOrderKey = maxOrderKey + 1;
        this.seq = rowsById.size();
        this.hasOlder = hasOlder;
        this.status = status;
        this.latestRequestId = latestRequestId;
        this.oldestCursor = oldestCursor;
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
                sessionId, rows, hasOlder, status, latestRequestId, oldestCursor);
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

    /** 每条增量一个连续水位；客户端只接受 {@code seq == 本地 seq + 1}。 */
    public synchronized long nextSeq() {
        return ++seq;
    }

    public synchronized ConversationRowStatus status() {
        return status;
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
                .watermark(seq)
                .status(status)
                .rows(sortedRows())
                .hasOlder(hasOlder)
                .oldestCursor(oldestCursor)
                .latestRequestId(latestRequestId)
                .build();
    }

    /** 为即将产生的行预留排序位；实时行按到达顺序单调递增。 */
    public synchronized long reserveOrderKey() {
        return nextOrderKey++;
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
        nextOrderKey = Math.max(nextOrderKey, merged.getOrderKey() + 1);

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

    public synchronized List<ConversationDelta> removeRow(String rowId) {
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
        if (existing.getStatus().terminal() && status == ConversationRowStatus.RUNNING) {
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
        return ConversationRow.builder()
                .protocolVersion(incoming.getProtocolVersion())
                .rowId(existing.getRowId())
                .entityId(existing.getEntityId())
                .sessionId(incoming.getSessionId())
                .runId(incoming.getRunId())
                .turnId(incoming.getTurnId())
                .assistantResponseId(StringUtils.defaultIfBlank(
                        incoming.getAssistantResponseId(), existing.getAssistantResponseId()))
                .kind(mergeKind(existing.getKind(), incoming.getKind()))
                .status(mergeStatus(existing.getStatus(), incoming.getStatus()))
                .orderKey(existing.getOrderKey() > 0 ? existing.getOrderKey() : incoming.getOrderKey())
                .parentRowId(StringUtils.defaultIfBlank(
                        incoming.getParentRowId(), existing.getParentRowId()))
                .createdAt(StringUtils.defaultIfBlank(existing.getCreatedAt(), incoming.getCreatedAt()))
                .updatedAt(StringUtils.defaultIfBlank(incoming.getUpdatedAt(), existing.getUpdatedAt()))
                .payload(payload)
                .build();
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
            if (isMeaningful(value) || !merged.containsKey(key)) {
                merged.put(key, value);
            }
        });
        return merged;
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
