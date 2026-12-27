package org.wwz.ai.application.agent.conversation;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 展示行收敛规则。
 *
 * <p>这里只做“同一事实只出现一次”的收敛，不新增事实：
 * 行身份来自账本实体，内容来自账本回放。</p>
 */
public final class ConversationRowNormalizer {

    private ConversationRowNormalizer() {
    }

    public static List<ConversationRow> normalize(List<ConversationRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<ConversationRow> merged = mergeByRowId(rows);
        merged = dropBlankAssistantText(merged);
        merged = collapseDuplicatedFinalAnswer(merged);
        merged = dropToolRowsReplacedBySubagent(merged);
        merged.sort(Comparator
                .comparingLong(ConversationRow::getOrderKey)
                .thenComparing(row -> StringUtils.defaultString(row.getRowId())));
        return List.copyOf(merged);
    }

    /**
     * 同一 rowId 只保留一行：身份取第一次出现的值，内容取最后一次非空值。
     * 快照与增量共用这条规则，避免刷新后把已经收敛的重复行带回来。
     */
    private static List<ConversationRow> mergeByRowId(List<ConversationRow> rows) {
        Map<String, ConversationRow> byId = new LinkedHashMap<>();
        for (ConversationRow row : rows) {
            if (row == null || StringUtils.isBlank(row.getRowId())) {
                continue;
            }
            ConversationRow existing = byId.get(row.getRowId());
            if (existing == null) {
                byId.put(row.getRowId(), row);
                continue;
            }
            Map<String, Object> payload = hasContent(row.getPayload())
                    ? row.getPayload()
                    : existing.getPayload();
            existing.setPayload(payload);
            existing.setStatus(mergeStatus(existing.getStatus(), row.getStatus()));
            existing.setUpdatedAt(StringUtils.defaultIfBlank(row.getUpdatedAt(), existing.getUpdatedAt()));
            existing.setOrderKey(existing.getOrderKey() > 0 ? existing.getOrderKey() : row.getOrderKey());
        }
        return new ArrayList<>(byId.values());
    }

    /**
     * 状态单向收敛：一旦终态，迟到帧不能再把它改回 RUNNING。
     */
    private static ConversationRowStatus mergeStatus(ConversationRowStatus current,
                                                     ConversationRowStatus incoming) {
        if (current == null) {
            return incoming;
        }
        if (incoming == null) {
            return current;
        }
        if (current.terminal()) {
            return current;
        }
        return incoming;
    }

    private static List<ConversationRow> dropBlankAssistantText(List<ConversationRow> rows) {
        List<ConversationRow> kept = new ArrayList<>(rows.size());
        for (ConversationRow row : rows) {
            if (row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                    && StringUtils.isBlank(text(row))) {
                continue;
            }
            kept.add(row);
        }
        return kept;
    }

    /**
     * 同一 run 的终答只保留一条规范行。
     *
     * <p>优先保留真正的助手 response 行（`llm:*` + `phase=final`）；
     * `run:*:final` 只是旧数据兼容别名，正文相同时不能反过来顶掉 response 行。
     * 不按正文去重跨 run 比较。</p>
     */
    private static List<ConversationRow> collapseDuplicatedFinalAnswer(List<ConversationRow> rows) {
        Map<String, ConversationRow> finalByRun = new LinkedHashMap<>();
        for (ConversationRow row : rows) {
            if (row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                    && isExplicitFinal(row)
                    && StringUtils.isNotBlank(text(row))) {
                ConversationRow existing = finalByRun.get(key(row.getRunId()));
                if (existing == null || preferCanonicalFinal(row, existing)) {
                    finalByRun.put(key(row.getRunId()), row);
                }
            }
        }
        if (finalByRun.isEmpty()) {
            return rows;
        }
        for (ConversationRow finalRow : finalByRun.values()) {
            inheritAssistantResponseId(rows, finalRow);
        }
        List<ConversationRow> kept = new ArrayList<>(rows.size());
        for (ConversationRow row : rows) {
            ConversationRow finalRow = finalByRun.get(key(row.getRunId()));
            if (finalRow != null
                    && row != finalRow
                    && row.getKind() == ConversationRowKind.ASSISTANT_TEXT
                    && StringUtils.equals(text(row), text(finalRow))) {
                continue;
            }
            kept.add(row);
        }
        return kept;
    }

    /**
     * 合成终答替换同文流式响应行时，保留原 response 的稳定身份；
     * 否则界面修复意图、沙箱状态和重放查询会在 run 收口时换成另一把 key。
     */
    private static void inheritAssistantResponseId(List<ConversationRow> rows,
                                                   ConversationRow finalRow) {
        if (!isRunFinal(finalRow)) {
            return;
        }
        ConversationRow response = null;
        for (ConversationRow row : rows) {
            if (row == finalRow
                    || row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || !StringUtils.equals(row.getRunId(), finalRow.getRunId())
                    || !StringUtils.startsWith(StringUtils.defaultString(row.getRowId()), "llm:")
                    || !StringUtils.equals(text(row), text(finalRow))
                    || StringUtils.isBlank(row.getAssistantResponseId())) {
                continue;
            }
            if (response == null || row.getOrderKey() > response.getOrderKey()) {
                response = row;
            }
        }
        if (response != null) {
            finalRow.setAssistantResponseId(response.getAssistantResponseId());
        }
    }

    private static boolean isExplicitFinal(ConversationRow row) {
        return isRunFinal(row)
                || "final".equalsIgnoreCase(payloadText(row, "phase"));
    }

    private static boolean preferCanonicalFinal(ConversationRow candidate,
                                                ConversationRow existing) {
        boolean candidateSynthetic = isRunFinal(candidate);
        boolean existingSynthetic = isRunFinal(existing);
        if (candidateSynthetic != existingSynthetic) {
            return !candidateSynthetic;
        }
        return candidate.getOrderKey() > existing.getOrderKey();
    }

    /**
     * 父会话只保留子 Agent 摘要行。派发卡的正文由子会话承载，
     * 两行同时存在会让同一棵子树在父会话里画两遍。
     *
     * <p>同一派发可能以两种形态出现：派发工具行（带 childSessionId）和账本
     * {@code subagent:*:final} 摘要行（带 toolCallId，但不一定带 childSessionId）。
     * 因此去重键必须优先用 toolCallId；只有旧数据没有 toolCallId 时才退回
     * childSessionId。规范行胜出前，先把身份补到它身上，避免面板丢失子会话入口。</p>
     */
    private static List<ConversationRow> dropToolRowsReplacedBySubagent(List<ConversationRow> rows) {
        Map<String, ConversationRow> canonicalByTool = new LinkedHashMap<>();
        Map<String, String> canonicalByChild = new LinkedHashMap<>();
        Map<String, String> childByTool = new LinkedHashMap<>();
        Map<String, String> requestByTool = new LinkedHashMap<>();
        for (ConversationRow row : rows) {
            if (row.getKind() != ConversationRowKind.SUBAGENT) {
                continue;
            }
            String childSessionId = payloadText(row, "childSessionId");
            String childRequestId = payloadText(row, "childRequestId");
            String toolCallId = payloadText(row, "toolCallId");
            boolean canonical = isCanonicalSubagentRow(row);
            if (StringUtils.isNotBlank(childSessionId)) {
                if (StringUtils.isNotBlank(toolCallId)) {
                    childByTool.putIfAbsent(toolCallId, childSessionId);
                }
                if (canonical) {
                    canonicalByChild.putIfAbsent(childSessionId, row.getRowId());
                }
            }
            if (StringUtils.isNotBlank(toolCallId)) {
                if (StringUtils.isNotBlank(childRequestId)) {
                    requestByTool.putIfAbsent(toolCallId, childRequestId);
                }
                if (canonical) {
                    ConversationRow existing = canonicalByTool.get(toolCallId);
                    if (existing == null || preferCanonical(row, existing)) {
                        canonicalByTool.put(toolCallId, row);
                    }
                }
            }
        }

        // 规范行本身可能只有 summary；把派发行上的子会话身份补过来，
        // 这样“父会话只留摘要卡”不会变成“摘要卡点不开”。
        for (ConversationRow canonical : canonicalByTool.values()) {
            String toolCallId = payloadText(canonical, "toolCallId");
            Map<String, Object> payload = new LinkedHashMap<>(
                    canonical.getPayload() == null ? Map.of() : canonical.getPayload());
            boolean changed = false;
            if (StringUtils.isBlank(payloadTextValue(payload.get("childSessionId")))
                    && childByTool.containsKey(toolCallId)) {
                payload.put("childSessionId", childByTool.get(toolCallId));
                changed = true;
            }
            if (StringUtils.isBlank(payloadTextValue(payload.get("childRequestId")))
                    && requestByTool.containsKey(toolCallId)) {
                payload.put("childRequestId", requestByTool.get(toolCallId));
                changed = true;
            }
            if (changed) {
                canonical.setPayload(payload);
            }
        }

        if (canonicalByTool.isEmpty() && canonicalByChild.isEmpty()) {
            return rows;
        }
        List<ConversationRow> kept = new ArrayList<>(rows.size());
        for (ConversationRow row : rows) {
            if (row.getKind() == ConversationRowKind.TOOL_CALL
                    || row.getKind() == ConversationRowKind.SUBAGENT) {
                String toolCallId = payloadText(row, "toolCallId");
                String canonicalRowId = null;
                if (StringUtils.isNotBlank(toolCallId)) {
                    ConversationRow canonical = canonicalByTool.get(toolCallId);
                    canonicalRowId = canonical == null ? null : canonical.getRowId();
                }
                String childSessionId = payloadText(row, "childSessionId");
                if (canonicalRowId == null && childSessionId != null) {
                    canonicalRowId = canonicalByChild.get(childSessionId);
                }
                if (canonicalRowId != null && !canonicalRowId.equals(row.getRowId())) {
                    continue;
                }
            }
            kept.add(row);
        }
        return kept;
    }

    private static boolean isCanonicalSubagentRow(ConversationRow row) {
        return row.getKind() == ConversationRowKind.SUBAGENT
                && StringUtils.startsWith(StringUtils.defaultString(row.getRowId()), "subagent:");
    }

    /**
     * 同一派发有多个规范候选时，优先保留带 summary / `:final` 的那条；
     * 它才是收口后用户应该看到的唯一摘要。
     */
    private static boolean preferCanonical(ConversationRow candidate,
                                           ConversationRow existing) {
        if (StringUtils.endsWith(StringUtils.defaultString(candidate.getRowId()), ":final")
                && !StringUtils.endsWith(StringUtils.defaultString(existing.getRowId()), ":final")) {
            return true;
        }
        return StringUtils.isNotBlank(payloadText(candidate, "summary"))
                && StringUtils.isBlank(payloadText(existing, "summary"));
    }

    private static String payloadTextValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean isRunFinal(ConversationRow row) {
        String rowId = StringUtils.defaultString(row.getRowId());
        return rowId.startsWith("run:") && rowId.endsWith(":final");
    }

    private static String text(ConversationRow row) {
        return payloadText(row, "text");
    }

    private static String payloadText(ConversationRow row, String field) {
        if (row.getPayload() == null) {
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

    private static String key(String value) {
        return StringUtils.defaultString(value);
    }
}
