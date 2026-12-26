package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.BridgeDecisionRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.model.Story;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 关联事件：近期灰区判定里至少两篇报道把两个事件中的事实连在一起，才建立 related 双向关系；
 * 证据不足时清除旧关系，保证关联事件不会因一次误判长期残留。
 */
@Service
public class HotspotRelatedStoryService {

    public static final int MIN_REPORTS = 2;
    public static final double MIN_CONFIDENCE = 0.8;
    private static final Duration WINDOW = Duration.ofDays(60);
    private static final Set<String> BRIDGE_VERDICTS = Set.of(
            "same-fact", "same-card", "same-url", "new-fact-in-story", "new-story");

    private final HotspotEventRepository events;

    public HotspotRelatedStoryService(HotspotEventRepository events) {
        this.events = events;
    }

    public ReconcileResult reconcile(Instant now) {
        List<BridgeDecisionRecord> decisions = events.listBridgeDecisions(now.minus(WINDOW));
        Map<String, BridgeDecisionRecord> latestByArticle = new LinkedHashMap<>();
        for (BridgeDecisionRecord decision : decisions) {
            latestByArticle.put(decision.articleId(), decision);
        }
        Set<Long> roundupStories = new LinkedHashSet<>(events.listRoundupStartedStoryIds());
        Map<Long, Story> stories = new HashMap<>();
        Map<Long, FactRecord> facts = new HashMap<>();
        Map<String, Set<String>> pairs = new LinkedHashMap<>();
        for (BridgeDecisionRecord decision : latestByArticle.values()) {
            if (!BRIDGE_VERDICTS.contains(decision.verdict())
                    || !events.groupingEvidenceValid(decision.articleId())) {
                continue;
            }
            JSONArray candidates = arrayOf(decision.candidates());
            if (candidates == null || candidates.isEmpty()) {
                continue;
            }
            List<FactArticleRecord> memberships = events.listFactArticlesByArticle(decision.articleId())
                    .stream()
                    .filter(row -> isEvidenceRole(row.role()))
                    .toList();
            for (FactArticleRecord membership : memberships) {
                FactRecord ownFact = facts.computeIfAbsent(membership.factId(),
                        id -> events.findFact(id).orElse(null));
                if (ownFact == null || ownFact.storyId() == null) {
                    continue;
                }
                Story ownStory = liveStory(stories, ownFact.storyId());
                if (ownStory == null) {
                    continue;
                }
                for (Object raw : candidates) {
                    if (!(raw instanceof JSONObject candidate)) {
                        continue;
                    }
                    String relation = candidate.getString("relation");
                    if (!"SAME_OCCURRENCE".equalsIgnoreCase(relation)
                            && !"SAME_STORY".equalsIgnoreCase(relation)) {
                        continue;
                    }
                    double confidence = candidate.getDoubleValue("confidence");
                    if (confidence < MIN_CONFIDENCE) {
                        continue;
                    }
                    Long otherFactId = longValue(candidate.get("id"));
                    if (otherFactId == null || otherFactId.equals(ownFact.id())) {
                        continue;
                    }
                    FactRecord otherFact = facts.computeIfAbsent(otherFactId,
                            id -> events.findFact(id).orElse(null));
                    if (otherFact == null || otherFact.storyId() == null) {
                        continue;
                    }
                    Story otherStory = liveStory(stories, otherFact.storyId());
                    if (otherStory == null || otherStory.getId().equals(ownStory.getId())) {
                        continue;
                    }
                    long left = Math.min(ownStory.getId(), otherStory.getId());
                    long right = Math.max(ownStory.getId(), otherStory.getId());
                    if (roundupStories.contains(left) || roundupStories.contains(right)) {
                        continue;
                    }
                    pairs.computeIfAbsent(left + ":" + right, ignored -> new LinkedHashSet<>())
                            .add(decision.articleId());
                }
            }
        }
        events.clearStoryLinks("related");
        int created = 0;
        for (Map.Entry<String, Set<String>> entry : pairs.entrySet()) {
            if (entry.getValue().size() < MIN_REPORTS) {
                continue;
            }
            String[] parts = entry.getKey().split(":");
            long left = Long.parseLong(parts[0]);
            long right = Long.parseLong(parts[1]);
            events.saveStoryLink(left, right, "related");
            events.saveStoryLink(right, left, "related");
            created++;
        }
        return new ReconcileResult(created, pairs.size());
    }

    private Story liveStory(Map<Long, Story> cache, long storyId) {
        if (!cache.containsKey(storyId)) {
            cache.put(storyId, events.findStoryById(storyId).orElse(null));
        }
        Story story = cache.get(storyId);
        return story == null || story.getMergedInto() != null ? null : story;
    }

    private static JSONArray arrayOf(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return JSON.parseArray(JSON.toJSONString(list));
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return JSON.parseArray(text);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean isEvidenceRole(String role) {
        return "primary".equalsIgnoreCase(role) || "report".equalsIgnoreCase(role);
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public record ReconcileResult(int linkedPairs, int candidatePairs) {
    }
}
