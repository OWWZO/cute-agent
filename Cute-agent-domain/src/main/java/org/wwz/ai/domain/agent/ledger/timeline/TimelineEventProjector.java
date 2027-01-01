package org.wwz.ai.domain.agent.ledger.timeline;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * timeline 投影器（spec 034 第 5 批）：runtime_events 中的 timeline_item
 * 事件按 event_seq 升序折叠重建目录，撤销墓碑整 run 剔除。
 *
 * <p>折叠语义复刻旧目录表 upsert：终态 status 粘性、phase FINAL 粘性、
 * orderKey/subOrder 首次非零不变、parent 新非空覆盖、agent 首次非空不变、
 * llm/tool/artifact id 新非空覆盖、kind/source 首次不变。</p>
 */
public final class TimelineEventProjector {

    /** 墓碑标记 kind，仓储把 timeline_item_deleted 事件转成此 kind。 */
    public static final String DELETED_KIND = "__deleted__";

    private static final Set<String> TERMINAL_STATUS =
            Set.of("COMPLETED", "CANCELLED", "FAILED");

    private TimelineEventProjector() {
    }

    public static List<TimelineItem> fold(List<TimelineItem> events) {
        if (events == null || events.isEmpty()) {
            return List.of();
        }
        List<TimelineItem> sorted = new ArrayList<>(events);
        sorted.sort(Comparator.comparing(
                TimelineItem::getUpdatedSeq,
                Comparator.nullsLast(Comparator.naturalOrder())));

        Set<String> deletedRuns = new HashSet<>();
        for (TimelineItem event : sorted) {
            if (DELETED_KIND.equals(event.getKind()) && event.getRunId() != null) {
                deletedRuns.add(event.getRunId());
            }
        }

        Map<String, TimelineItem> byKey = new LinkedHashMap<>();
        for (TimelineItem event : sorted) {
            if (DELETED_KIND.equals(event.getKind())
                    || event.getSessionId() == null || event.getItemId() == null
                    || deletedRuns.contains(event.getRunId())) {
                continue;
            }
            String key = event.getSessionId() + "\n" + event.getItemId();
            TimelineItem current = byKey.get(key);
            if (current == null) {
                byKey.put(key, copy(event));
            } else {
                merge(current, event);
            }
        }

        List<TimelineItem> result = new ArrayList<>(byKey.values());
        result.sort(Comparator
                .comparing(TimelineItem::getRunId,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(item -> item.getOrderKey() == null || item.getOrderKey() == 0L)
                .thenComparing(TimelineItem::getOrderKey,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TimelineItem::getSubOrder,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TimelineItem::getId,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        return result;
    }

    private static void merge(TimelineItem current, TimelineItem event) {
        if (event.getParentItemId() != null && !event.getParentItemId().isBlank()) {
            current.setParentItemId(event.getParentItemId());
        }
        if ((current.getAgentId() == null || current.getAgentId().isBlank())
                && event.getAgentId() != null) {
            current.setAgentId(event.getAgentId());
        }
        if (!"FINAL".equals(current.getPhase()) && event.getPhase() != null) {
            current.setPhase(event.getPhase());
        }
        current.setStatus(mergeStatus(current.getStatus(), event.getStatus()));
        if ((current.getOrderKey() == null || current.getOrderKey() == 0L)
                && event.getOrderKey() != null && event.getOrderKey() != 0L) {
            current.setOrderKey(event.getOrderKey());
        }
        if ((current.getSubOrder() == null || current.getSubOrder() == 0)
                && event.getSubOrder() != null && event.getSubOrder() != 0) {
            current.setSubOrder(event.getSubOrder());
        }
        if (event.getLlmInvocationId() != null) {
            current.setLlmInvocationId(event.getLlmInvocationId());
        }
        if (event.getToolInvocationId() != null) {
            current.setToolInvocationId(event.getToolInvocationId());
        }
        if (event.getArtifactId() != null) {
            current.setArtifactId(event.getArtifactId());
        }
        if (event.getRunId() != null) {
            current.setRunId(event.getRunId());
        }
        current.setUpdatedSeq(event.getUpdatedSeq());
        current.setUpdateTime(event.getUpdateTime());
    }

    private static String mergeStatus(String current, String next) {
        if (current != null && TERMINAL_STATUS.contains(current)) {
            return current;
        }
        return next != null ? next : current;
    }

    private static TimelineItem copy(TimelineItem item) {
        return TimelineItem.builder()
                .id(item.getId())
                .sessionId(item.getSessionId())
                .runId(item.getRunId())
                .itemId(item.getItemId())
                .parentItemId(item.getParentItemId())
                .agentId(item.getAgentId())
                .kind(item.getKind())
                .phase(item.getPhase())
                .status(item.getStatus())
                .orderKey(item.getOrderKey())
                .subOrder(item.getSubOrder())
                .updatedSeq(item.getUpdatedSeq())
                .sourceType(item.getSourceType())
                .llmInvocationId(item.getLlmInvocationId())
                .toolInvocationId(item.getToolInvocationId())
                .artifactId(item.getArtifactId())
                .createTime(item.getCreateTime())
                .updateTime(item.getUpdateTime())
                .deleted(0)
                .build();
    }
}
