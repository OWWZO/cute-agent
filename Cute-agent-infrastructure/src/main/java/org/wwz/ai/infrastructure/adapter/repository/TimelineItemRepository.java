package org.wwz.ai.infrastructure.adapter.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.ledger.timeline.ITimelineItemRepository;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineEventProjector;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItem;
import org.wwz.ai.infrastructure.dao.cute.ITimelineItemDao;
import org.wwz.ai.infrastructure.dao.cute.po.TimelineEventRow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * timeline 目录仓储实现（spec 034 第 5 批）：写入追加 runtime_events，
 * 读取按 event_seq 折叠投影重建，旧目录表已删除。
 */
@Repository
@RequiredArgsConstructor
public class TimelineItemRepository implements ITimelineItemRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ITimelineItemDao timelineItemDao;

    @Override
    public int upsert(TimelineItem item) {
        if (item == null) {
            return 0;
        }
        return timelineItemDao.insertEvent(
                item.getSessionId(), item.getRunId(), eventKind(item),
                idempotencyKey(item), payloadJson(item));
    }

    @Override
    public int upsertBatch(List<TimelineItem> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int affected = 0;
        for (TimelineItem item : items) {
            affected += upsert(item);
        }
        return affected;
    }

    @Override
    public TimelineItem queryBySessionAndItemId(String sessionId, String itemId) {
        if (sessionId == null || sessionId.isBlank()
                || itemId == null || itemId.isBlank()) {
            return null;
        }
        List<TimelineItem> folded = TimelineEventProjector.fold(
                toItems(timelineItemDao.queryEventsBySession(sessionId)));
        return folded.stream()
                .filter(item -> itemId.equals(item.getItemId()))
                .findFirst()
                .orElse(null);
    }

    @Override
    public List<TimelineItem> queryByRunIds(List<String> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return List.of();
        }
        return TimelineEventProjector.fold(
                toItems(timelineItemDao.queryEventsByRunIds(runIds)));
    }

    @Override
    public long maxEventSeq(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return 0L;
        }
        Long seq = timelineItemDao.queryMaxEventSeq(sessionId);
        return seq == null ? 0L : seq;
    }

    private List<TimelineItem> toItems(List<TimelineEventRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<TimelineItem> items = new ArrayList<>(rows.size());
        for (TimelineEventRow row : rows) {
            TimelineItem item = parse(row);
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    private TimelineItem parse(TimelineEventRow row) {
        if (row == null || row.getPayloadJson() == null) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(row.getPayloadJson());
            if ("timeline_item_deleted".equals(row.getEventName())) {
                return TimelineItem.builder()
                        .id(row.getEventSeq())
                        .sessionId(row.getSessionId())
                        .runId(text(node, "deletedRunId", row.getRunId()))
                        .kind(TimelineEventProjector.DELETED_KIND)
                        .updatedSeq(row.getEventSeq())
                        .createTime(row.getCreatedAt())
                        .updateTime(row.getCreatedAt())
                        .build();
            }
            return TimelineItem.builder()
                    .id(row.getEventSeq())
                    .sessionId(text(node, "sessionId", row.getSessionId()))
                    .runId(text(node, "runId", row.getRunId()))
                    .itemId(text(node, "itemId", null))
                    .parentItemId(text(node, "parentItemId", null))
                    .agentId(text(node, "agentId", null))
                    .kind(text(node, "kind", null))
                    .phase(text(node, "phase", null))
                    .status(text(node, "status", null))
                    .orderKey(longValue(node, "orderKey"))
                    .subOrder(intValue(node, "subOrder"))
                    .updatedSeq(row.getEventSeq())
                    .sourceType(text(node, "sourceType", null))
                    .llmInvocationId(longValue(node, "llmInvocationId"))
                    .toolInvocationId(longValue(node, "toolInvocationId"))
                    .artifactId(longValue(node, "artifactId"))
                    .createTime(row.getCreatedAt())
                    .updateTime(row.getCreatedAt())
                    .deleted(0)
                    .build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("timeline event payload parse failed, eventSeq="
                    + row.getEventSeq(), e);
        }
    }

    private String payloadJson(TimelineItem item) {
        ObjectNode node = MAPPER.createObjectNode();
        putText(node, "sessionId", item.getSessionId());
        putText(node, "runId", item.getRunId());
        putText(node, "itemId", item.getItemId());
        putText(node, "parentItemId", item.getParentItemId());
        putText(node, "agentId", item.getAgentId());
        putText(node, "kind", item.getKind());
        putText(node, "phase", item.getPhase());
        putText(node, "status", item.getStatus());
        if (item.getOrderKey() != null) {
            node.put("orderKey", item.getOrderKey());
        }
        if (item.getSubOrder() != null) {
            node.put("subOrder", item.getSubOrder());
        }
        putText(node, "sourceType", item.getSourceType());
        if (item.getLlmInvocationId() != null) {
            node.put("llmInvocationId", item.getLlmInvocationId());
        }
        if (item.getToolInvocationId() != null) {
            node.put("toolInvocationId", item.getToolInvocationId());
        }
        if (item.getArtifactId() != null) {
            node.put("artifactId", item.getArtifactId());
        }
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("timeline event payload write failed", e);
        }
    }

    private static void putText(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    private static String text(JsonNode node, String field, String fallback) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? fallback : value.asText();
    }

    private static Long longValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asLong();
    }

    private static Integer intValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asInt();
    }

    private static String eventKind(TimelineItem item) {
        String source = item.getSourceType();
        if ("LLM".equals(source)) {
            return "llm";
        }
        if ("TOOL".equals(source) || "ARTIFACT".equals(source)) {
            return "tool";
        }
        return "system";
    }

    private static String idempotencyKey(TimelineItem item) {
        String raw = item.getSessionId() + ":" + item.getItemId() + ":"
                + item.getPhase() + ":" + item.getStatus() + ":"
                + item.getOrderKey() + ":" + item.getSubOrder();
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return "tl:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }
}
