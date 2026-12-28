package org.wwz.ai.application.agent.conversation;

import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 单订阅投递档位过滤：continuous 原样透传；replayable 只流正文
 * appendText 与状态级更新。
 *
 * <p>replayable 不变量：被过滤的流式内容（工具 progress upsert、
 * 推理 appendText 等）必须由终态 upsert 整行收口——终态 upsert
 * 本身下发；只有终态 updateStatus 时，用当前投影整行合成 upsert
 * 替代。过滤掉的序号不产生空洞：下发帧的 {@code fromSeq} 重写为
 * 上一已下发序号，区间 {@code (fromSeq, toSeq]} 覆盖被过滤帧。</p>
 *
 * <p>非线程安全，调用方（Sink）持自身锁串行调用。</p>
 */
final class ConversationDeliveryFilter {

    private final ConversationDelivery delivery;
    private final boolean summary;
    private final Function<String, ConversationRow> rowLookup;
    private final Map<String, ConversationRowKind> kinds = new HashMap<>();
    private final Set<String> dirtyRowIds = new HashSet<>();
    /** 上一已下发增量序号；-1 表示尚未建立基线。 */
    private long lastDeliveredSeq = -1L;

    ConversationDeliveryFilter(ConversationDelivery delivery,
                               boolean summary,
                               Function<String, ConversationRow> rowLookup) {
        this.delivery = delivery == null ? ConversationDelivery.CONTINUOUS : delivery;
        this.summary = summary;
        this.rowLookup = rowLookup;
    }

    boolean isReplayable() {
        return delivery == ConversationDelivery.REPLAYABLE;
    }

    /** 变换一批待下发帧（一个订阅端合并窗或初始帧序列）。 */
    List<ConversationFrame> transform(List<ConversationFrame> frames) {
        if (!isReplayable()) {
            for (ConversationFrame frame : frames) {
                observe(frame);
            }
            return frames;
        }
        List<ConversationFrame> out = new ArrayList<>();
        int lastStateIndex = lastUpdateStateIndex(frames);
        for (int i = 0; i < frames.size(); i++) {
            ConversationFrame frame = frames.get(i);
            if (!ConversationFrame.FRAME_DELTA.equals(frame.getFrameType())
                    || !(frame.getPayload() instanceof ConversationFramePayload.Delta payload)) {
                observe(frame);
                out.add(frame);
                continue;
            }
            if (lastDeliveredSeq < 0) {
                lastDeliveredSeq = frame.getFromSeq() != null
                        ? frame.getFromSeq() : frame.getSeq() - 1;
            }
            ConversationDelta delta = payload.delta();
            if (ConversationDelta.OP_UPDATE_STATE.equals(delta.getOp())
                    && i != lastStateIndex) {
                continue;
            }
            ConversationDelta delivered = filterDelta(delta);
            if (delivered == null) {
                continue;
            }
            appendDelivered(out, frame, delivered);
        }
        return out;
    }

    private int lastUpdateStateIndex(List<ConversationFrame> frames) {
        int last = -1;
        for (int i = 0; i < frames.size(); i++) {
            ConversationFrame frame = frames.get(i);
            if (frame.getPayload() instanceof ConversationFramePayload.Delta payload
                    && ConversationDelta.OP_UPDATE_STATE.equals(payload.delta().getOp())) {
                last = i;
            }
        }
        return last;
    }

    /** @return 实际下发的增量，null 表示本帧被过滤（序号由后续帧区间覆盖）。 */
    private ConversationDelta filterDelta(ConversationDelta delta) {
        return switch (delta.getOp()) {
            case ConversationDelta.OP_APPEND_TEXT -> {
                if (ConversationDelta.FIELD_INPUT_TEXT.equals(delta.getField())) {
                    // replayable 只给状态级：入参增量全滤，终态 upsert 收口。
                    dirtyRowIds.add(delta.getRowId());
                    yield null;
                }
                ConversationRowKind kind = kinds.get(delta.getRowId());
                if (kind == null || kind == ConversationRowKind.ASSISTANT_TEXT) {
                    yield delta;
                }
                dirtyRowIds.add(delta.getRowId());
                yield null;
            }
            case ConversationDelta.OP_UPSERT_ROW -> filterUpsert(delta);
            case ConversationDelta.OP_UPDATE_STATUS -> filterStatus(delta);
            case ConversationDelta.OP_REMOVE_ROW -> {
                kinds.remove(delta.getRowId());
                dirtyRowIds.remove(delta.getRowId());
                yield delta;
            }
            default -> delta;
        };
    }

    private ConversationDelta filterUpsert(ConversationDelta delta) {
        ConversationRow row = delta.getRow();
        if (row == null) {
            return delta;
        }
        boolean known = kinds.containsKey(row.getRowId());
        kinds.put(row.getRowId(), row.getKind());
        boolean terminal = row.getStatus() != null
                && (row.getStatus().terminal()
                || row.getStatus() == ConversationRowStatus.WAITING_INPUT);
        if (terminal) {
            dirtyRowIds.remove(row.getRowId());
            return delta;
        }
        boolean streamingKind = row.getKind() == ConversationRowKind.TOOL_CALL
                || row.getKind() == ConversationRowKind.REASONING
                || row.getKind() == ConversationRowKind.SUBAGENT;
        if (known && streamingKind) {
            dirtyRowIds.add(row.getRowId());
            return null;
        }
        return delta;
    }

    private ConversationDelta filterStatus(ConversationDelta delta) {
        boolean terminal = delta.getStatus() != null
                && (delta.getStatus().terminal()
                || delta.getStatus() == ConversationRowStatus.WAITING_INPUT);
        if (terminal && dirtyRowIds.remove(delta.getRowId()) && !summary
                && rowLookup != null) {
            ConversationRow row = rowLookup.apply(delta.getRowId());
            if (row != null) {
                kinds.put(row.getRowId(), row.getKind());
                return ConversationDelta.builder()
                        .op(ConversationDelta.OP_UPSERT_ROW)
                        .row(row)
                        .build();
            }
        }
        return delta;
    }

    /** 下发一帧：相邻同行 appendText 再拼接，区间重写为连续覆盖。 */
    private void appendDelivered(List<ConversationFrame> out,
                                 ConversationFrame frame,
                                 ConversationDelta delta) {
        if (ConversationDelta.OP_APPEND_TEXT.equals(delta.getOp()) && !out.isEmpty()) {
            ConversationFrame prior = out.get(out.size() - 1);
            if (prior.getPayload() instanceof ConversationFramePayload.Delta priorPayload
                    && ConversationDelta.OP_APPEND_TEXT.equals(priorPayload.delta().getOp())
                    && delta.getRowId() != null
                    && delta.getRowId().equals(priorPayload.delta().getRowId())
                    && ConversationDeltaCoalescer.fieldOf(delta)
                            .equals(ConversationDeltaCoalescer.fieldOf(
                                    priorPayload.delta()))) {
                ConversationDelta priorDelta = priorPayload.delta();
                ConversationDelta merged = ConversationDelta.builder()
                        .op(ConversationDelta.OP_APPEND_TEXT)
                        .rowId(delta.getRowId())
                        .field(priorDelta.getField())
                        .text(nullToEmpty(priorDelta.getText())
                                + nullToEmpty(delta.getText()))
                        .inputTruncated(delta.getInputTruncated() != null
                                ? delta.getInputTruncated() : priorDelta.getInputTruncated())
                        .inputLength(delta.getInputLength() != null
                                ? delta.getInputLength() : priorDelta.getInputLength())
                        .inputBodyLength(delta.getInputBodyLength() != null
                                ? delta.getInputBodyLength() : priorDelta.getInputBodyLength())
                        .inputLineCount(delta.getInputLineCount() != null
                                ? delta.getInputLineCount() : priorDelta.getInputLineCount())
                        .build();
                out.set(out.size() - 1, copyFrame(frame, merged, prior.getFromSeq()));
                lastDeliveredSeq = frame.getSeq();
                return;
            }
        }
        out.add(copyFrame(frame, delta, lastDeliveredSeq));
        lastDeliveredSeq = frame.getSeq();
    }

    private ConversationFrame copyFrame(ConversationFrame frame,
                                        ConversationDelta delta,
                                        Long fromSeq) {
        return ConversationFrame.builder()
                .protocolVersion(frame.getProtocolVersion())
                .frameType(frame.getFrameType())
                .topic(frame.getTopic())
                .sessionId(frame.getSessionId())
                .logEpoch(frame.getLogEpoch())
                .seq(frame.getSeq())
                .fromSeq(fromSeq)
                .toSeq(frame.getSeq())
                .sentAt(frame.getSentAt())
                .payload(new ConversationFramePayload.Delta(delta))
                .build();
    }

    /** 快照/初始帧建立行 kind 与水位基线，脏标记随快照清零。 */
    private void observe(ConversationFrame frame) {
        if (ConversationFrame.FRAME_SNAPSHOT.equals(frame.getFrameType())
                && frame.getPayload() instanceof ConversationFramePayload.Snapshot payload
                && payload.snapshot() != null) {
            kinds.clear();
            dirtyRowIds.clear();
            if (payload.snapshot().getRows() != null) {
                for (ConversationRow row : payload.snapshot().getRows()) {
                    if (row != null) {
                        kinds.put(row.getRowId(), row.getKind());
                    }
                }
            }
            lastDeliveredSeq = frame.getSeq();
        }
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }
}
