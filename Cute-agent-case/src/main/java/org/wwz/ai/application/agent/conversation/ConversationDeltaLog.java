package org.wwz.ai.application.agent.conversation;

import org.wwz.ai.domain.agent.conversation.ConversationRow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个会话投影的有界增量日志，支撑断线后按水位补增量。
 *
 * <p>双限：最多保留 {@link #MAX_ENTRIES} 条，且估算字节数不超过
 * {@link #MAX_ESTIMATED_BYTES}；超限从最旧一端淘汰。单条增量本身超过
 * 字节上限时不入日志，日志里会留下一个序号缺口，后续按水位续传会因
 * 不连续被裁决为回落快照，而不是把缺口猜过去。</p>
 *
 * <p>入日志的是增量的深拷贝：投影行会被后续帧原地改写（正文追加、
 * 状态收口），存引用会让补发的旧增量带上新状态，再叠加后续
 * {@code appendText} 就重复正文。</p>
 *
 * <p>本类不做同步，调用方（{@link SessionProjection}）在自己的锁内使用。</p>
 */
final class ConversationDeltaLog {

    static final int MAX_ENTRIES = 2_000;
    static final long MAX_ESTIMATED_BYTES = 8L * 1024 * 1024;

    /** 一条已发号的增量；{@code delta} 是入日志时的深拷贝，不再被改写。 */
    record Entry(long seq, String sentAt, ConversationDelta delta, long estimatedBytes) {
    }

    private final int maxEntries;
    private final long maxEstimatedBytes;
    private final Deque<Entry> entries = new ArrayDeque<>();
    private long estimatedBytes;

    ConversationDeltaLog() {
        this(MAX_ENTRIES, MAX_ESTIMATED_BYTES);
    }

    ConversationDeltaLog(int maxEntries, long maxEstimatedBytes) {
        this.maxEntries = Math.max(1, maxEntries);
        this.maxEstimatedBytes = Math.max(1, maxEstimatedBytes);
    }

    /** 深拷贝并入日志，返回日志里保存的那份拷贝供实时帧共用。 */
    Entry append(long seq, String sentAt, ConversationDelta delta) {
        ConversationDelta copy = copyDelta(delta);
        Entry entry = new Entry(seq, sentAt, copy, estimateDelta(copy));
        entries.addLast(entry);
        estimatedBytes += entry.estimatedBytes();
        while (entries.size() > maxEntries || estimatedBytes > maxEstimatedBytes) {
            Entry evicted = entries.pollFirst();
            if (evicted == null) {
                break;
            }
            estimatedBytes -= evicted.estimatedBytes();
        }
        return entry;
    }

    int size() {
        return entries.size();
    }

    long estimatedBytes() {
        return estimatedBytes;
    }

    /** 日志里最旧一条的序号；日志为空时返回 {@code currentSeq + 1}。 */
    long earliestSeq(long currentSeq) {
        Entry first = entries.peekFirst();
        return first == null ? currentSeq + 1 : first.seq();
    }

    /**
     * 取 {@code (baseSeq, currentSeq]} 的全部增量。
     *
     * @return 连续覆盖到 {@code currentSeq} 时返回增量列表（水位已最新时为空表）；
     *         水位超窗、来自未来或日志中间有缺口时返回 {@code null}，
     *         调用方必须回落快照
     */
    List<Entry> replayAfter(long baseSeq, long currentSeq) {
        if (baseSeq < 0 || baseSeq > currentSeq) {
            return null;
        }
        if (baseSeq == currentSeq) {
            return List.of();
        }
        List<Entry> replay = new ArrayList<>();
        long expected = baseSeq + 1;
        for (Entry entry : entries) {
            if (entry.seq() < expected) {
                continue;
            }
            if (entry.seq() != expected) {
                return null;
            }
            replay.add(entry);
            expected += 1;
        }
        return expected == currentSeq + 1 ? replay : null;
    }

    static ConversationDelta copyDelta(ConversationDelta delta) {
        if (delta == null) {
            return ConversationDelta.builder().build();
        }
        return ConversationDelta.builder()
                .op(delta.getOp())
                .row(copyRow(delta.getRow()))
                .rowId(delta.getRowId())
                .text(delta.getText())
                .field(delta.getField())
                .inputTruncated(delta.getInputTruncated())
                .inputLength(delta.getInputLength())
                .inputBodyLength(delta.getInputBodyLength())
                .inputLineCount(delta.getInputLineCount())
                .status(delta.getStatus())
                // state 每次归约都是新对象、内部列表为不可变拷贝，不会被
                // 后续帧原地改写，共享引用即可。
                .state(delta.getState())
                .build();
    }

    private static ConversationRow copyRow(ConversationRow row) {
        if (row == null) {
            return null;
        }
        return row.toBuilder()
                .payload(copyMap(row.getPayload()))
                .build();
    }

    private static Map<String, Object> copyMap(Map<String, Object> source) {
        if (source == null) {
            return null;
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, copyValue(value, 0)));
        return copy;
    }

    private static Object copyValue(Object value, int depth) {
        if (value == null || depth > 32) {
            return value;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) ->
                    copy.put(String.valueOf(key), copyValue(item, depth + 1)));
            return copy;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            for (Object item : collection) {
                copy.add(copyValue(item, depth + 1));
            }
            return copy;
        }
        if (value instanceof Object[] array) {
            List<Object> copy = new ArrayList<>(array.length);
            for (Object item : array) {
                copy.add(copyValue(item, depth + 1));
            }
            return copy;
        }
        // String / Number / Boolean 等不可变值直接共享。
        return value;
    }

    /**
     * 估算增量占用的字节数，只用于日志上限裁决，不要求与 wire 字节数一致。
     * 遍历带深度与总量上限，超大 payload 不会把广播路径拖慢。
     */
    static long estimateDelta(ConversationDelta delta) {
        if (delta == null) {
            return 64;
        }
        long total = 128
                + estimateString(delta.getOp())
                + estimateString(delta.getRowId())
                + estimateString(delta.getText());
        ConversationRow row = delta.getRow();
        if (row != null) {
            total += 256
                    + estimateString(row.getRowId())
                    + estimateString(row.getRunId())
                    + estimateString(row.getTurnId())
                    + estimateValue(row.getPayload(), 0);
        }
        if (delta.getState() != null) {
            // state 是字段级整体替换，体积随待确认/队列/名册增长；
            // 用固定估算即可，上限裁决不依赖精确值。
            total += 2_048;
            ConversationSessionState state = delta.getState();
            if (state.getPendingInteractions() != null) {
                total += 512L * state.getPendingInteractions().size();
            }
            if (state.getBackgroundWorks() != null) {
                total += 512L * state.getBackgroundWorks().size();
            }
        }
        return total;
    }

    private static long estimateValue(Object value, int depth) {
        if (value == null || depth > 32) {
            return 8;
        }
        if (value instanceof String text) {
            return estimateString(text);
        }
        if (value instanceof Map<?, ?> map) {
            long total = 64;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                total += estimateString(String.valueOf(entry.getKey()))
                        + estimateValue(entry.getValue(), depth + 1);
                if (total > MAX_ESTIMATED_BYTES) {
                    return total;
                }
            }
            return total;
        }
        if (value instanceof Collection<?> collection) {
            long total = 64;
            for (Object item : collection) {
                total += estimateValue(item, depth + 1);
                if (total > MAX_ESTIMATED_BYTES) {
                    return total;
                }
            }
            return total;
        }
        return 32;
    }

    /** 按 UTF-8 近似估算：ASCII 1 字节、其余按 2~3 字节。 */
    private static long estimateString(String text) {
        if (text == null) {
            return 8;
        }
        long total = 24;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            total += c < 0x80 ? 1 : (c < 0x800 ? 2 : 3);
        }
        return total;
    }
}
