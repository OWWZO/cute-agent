package org.wwz.ai.application.agent.conversation;

import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * 出帧前增量合并（coalesce）封闭规则。
 *
 * <p>只合并同一合并窗内尚未下发的增量，规则写死、不做启发式：</p>
 * <ol>
 *   <li>同行 {@code appendText} 文本增量按序拼接；</li>
 *   <li>{@code updateState} 按顶层字段浅合并，后者非空字段覆盖前者
 *       （本系统 state 为全量规约，null 表示该字段本次未携带）；</li>
 *   <li>{@code upsertRow} 吞掉同行先行未发的 appendText / updateStatus /
 *       upsertRow，整行以 upsert 为准；</li>
 *   <li>{@code removeRow} 是屏障：不跨越它合并任何增量，它本身不吞先行增量；</li>
 *   <li>终态 / 审批 / 错误类增量立即 flush（见 {@link #isImmediate}），
 *       且不跨越它合并同行文本。</li>
 * </ol>
 *
 * <p>合并结果就是实际下发并写入增量日志的帧，续传补发与实时下发一致；
 * 水位只按合并后的帧推进。</p>
 */
final class ConversationDeltaCoalescer {

    private ConversationDeltaCoalescer() {
    }

    /**
     * 是否必须立即下发、不进合并窗等待：终态、等待审批（HITL 行 /
     * WAITING_INPUT / state 带 pendingInteractions）、remove 屏障。
     * 错误行以 FAILED 终态 upsert / updateStatus 呈现，同样在此列。
     */
    static boolean isImmediate(ConversationDelta delta) {
        if (delta == null || delta.getOp() == null) {
            return true;
        }
        return switch (delta.getOp()) {
            case ConversationDelta.OP_REMOVE_ROW -> true;
            case ConversationDelta.OP_UPDATE_STATUS -> isTerminalOrWaiting(delta.getStatus());
            case ConversationDelta.OP_UPSERT_ROW -> {
                ConversationRow row = delta.getRow();
                yield row == null
                        || row.getKind() == ConversationRowKind.HITL
                        || isTerminalOrWaiting(row.getStatus());
            }
            case ConversationDelta.OP_UPDATE_STATE -> {
                ConversationSessionState state = delta.getState();
                yield state != null
                        && state.getPendingInteractions() != null
                        && !state.getPendingInteractions().isEmpty();
            }
            case ConversationDelta.OP_APPEND_TEXT -> false;
            default -> true;
        };
    }

    private static boolean isTerminalOrWaiting(ConversationRowStatus status) {
        return status != null
                && (status.terminal() || status == ConversationRowStatus.WAITING_INPUT);
    }

    /** 合并一个窗内的增量，保序输出实际下发序列。 */
    static List<ConversationDelta> coalesce(List<ConversationDelta> input) {
        List<ConversationDelta> out = new ArrayList<>();
        if (input == null || input.isEmpty()) {
            return out;
        }
        List<ConversationDelta> segment = new ArrayList<>();
        for (ConversationDelta delta : input) {
            if (delta == null) {
                continue;
            }
            if (isImmediate(delta)) {
                // 屏障 / 终态：先收口此前片段，再原样下发本条，之后另起片段。
                coalesceSegment(segment, out);
                segment.clear();
                out.add(delta);
            } else {
                segment.add(delta);
            }
        }
        coalesceSegment(segment, out);
        return out;
    }

    private static void coalesceSegment(List<ConversationDelta> segment,
                                        List<ConversationDelta> out) {
        List<ConversationDelta> merged = new ArrayList<>();
        for (ConversationDelta delta : segment) {
            switch (delta.getOp()) {
                case ConversationDelta.OP_APPEND_TEXT -> mergeAppendText(merged, delta);
                case ConversationDelta.OP_UPSERT_ROW -> {
                    String rowId = delta.getRow() == null ? null : delta.getRow().getRowId();
                    merged.removeIf(prior -> rowId != null && rowId.equals(rowIdOf(prior)));
                    merged.add(delta);
                }
                case ConversationDelta.OP_UPDATE_STATUS -> {
                    merged.removeIf(prior -> ConversationDelta.OP_UPDATE_STATUS.equals(prior.getOp())
                            && delta.getRowId() != null
                            && delta.getRowId().equals(prior.getRowId()));
                    merged.add(delta);
                }
                case ConversationDelta.OP_UPDATE_STATE -> mergeState(merged, delta);
                default -> merged.add(delta);
            }
        }
        out.addAll(merged);
    }

    private static void mergeAppendText(List<ConversationDelta> merged,
                                        ConversationDelta delta) {
        for (int i = 0; i < merged.size(); i++) {
            ConversationDelta prior = merged.get(i);
            if (ConversationDelta.OP_APPEND_TEXT.equals(prior.getOp())
                    && delta.getRowId() != null
                    && delta.getRowId().equals(prior.getRowId())
                    && fieldOf(delta).equals(fieldOf(prior))) {
                merged.set(i, ConversationDelta.builder()
                        .op(ConversationDelta.OP_APPEND_TEXT)
                        .rowId(prior.getRowId())
                        .field(prior.getField())
                        .text(nullToEmpty(prior.getText()) + nullToEmpty(delta.getText()))
                        .inputTruncated(delta.getInputTruncated() != null
                                ? delta.getInputTruncated() : prior.getInputTruncated())
                        .inputLength(delta.getInputLength() != null
                                ? delta.getInputLength() : prior.getInputLength())
                        .inputBodyLength(delta.getInputBodyLength() != null
                                ? delta.getInputBodyLength() : prior.getInputBodyLength())
                        .inputLineCount(delta.getInputLineCount() != null
                                ? delta.getInputLineCount() : prior.getInputLineCount())
                        .build());
                return;
            }
        }
        merged.add(delta);
    }

    private static void mergeState(List<ConversationDelta> merged,
                                   ConversationDelta delta) {
        for (int i = 0; i < merged.size(); i++) {
            ConversationDelta prior = merged.get(i);
            if (ConversationDelta.OP_UPDATE_STATE.equals(prior.getOp())) {
                merged.set(i, ConversationDelta.builder()
                        .op(ConversationDelta.OP_UPDATE_STATE)
                        .state(shallowMerge(prior.getState(), delta.getState()))
                        .build());
                return;
            }
        }
        merged.add(delta);
    }

    /** state 顶层字段浅合并：后者非空字段覆盖前者，空字段视为未携带。 */
    static ConversationSessionState shallowMerge(ConversationSessionState earlier,
                                                 ConversationSessionState later) {
        if (earlier == null) {
            return later;
        }
        if (later == null) {
            return earlier;
        }
        return ConversationSessionState.builder()
                .control(later.getControl() != null ? later.getControl() : earlier.getControl())
                .queue(later.getQueue() != null ? later.getQueue() : earlier.getQueue())
                .inputRouting(later.getInputRouting() != null
                        ? later.getInputRouting() : earlier.getInputRouting())
                .pendingInteractions(later.getPendingInteractions() != null
                        ? later.getPendingInteractions() : earlier.getPendingInteractions())
                .subagents(later.getSubagents() != null
                        ? later.getSubagents() : earlier.getSubagents())
                .backgroundWorks(later.getBackgroundWorks() != null
                        ? later.getBackgroundWorks() : earlier.getBackgroundWorks())
                .plan(later.getPlan() != null ? later.getPlan() : earlier.getPlan())
                .contextUsage(later.getContextUsage() != null
                        ? later.getContextUsage() : earlier.getContextUsage())
                .build();
    }

    private static String rowIdOf(ConversationDelta delta) {
        if (ConversationDelta.OP_UPSERT_ROW.equals(delta.getOp())) {
            return delta.getRow() == null ? null : delta.getRow().getRowId();
        }
        return delta.getRowId();
    }

    /** 缺省 field 等价 text，合并键按归一字段算。 */
    static String fieldOf(ConversationDelta delta) {
        return delta.getField() == null
                ? ConversationDelta.FIELD_TEXT : delta.getField();
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }
}
