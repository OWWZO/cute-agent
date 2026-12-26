package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotPublicText;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StoryDigestRecord;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.StoryOrigin;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 事件综述：从当前有效报道中选 Top-12，输入 hash 不变不重写；证据更正或缺失时从当前内容重写。
 */
@Service
public class HotspotDigestService {

    public static final int DIGEST_MAX_REPORTS = 12;
    public static final int DIGEST_MIN_SOURCES = 2;
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(BEIJING);
    private static final DateTimeFormatter ISO_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final HotspotEventRepository events;
    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotDigestService(HotspotEventRepository events,
                                HotspotModelPort modelPort,
                                HotspotIndustryPack industry) {
        this.events = events;
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public DigestResult process(long storyId, boolean rewrite) {
        Story story = events.findStoryById(storyId).orElse(null);
        if (story == null || story.getMergedInto() != null) {
            return new DigestResult(false, null, 0);
        }
        List<HotspotReportItem> allReports = validReports(storyId);
        if (allReports.isEmpty()) {
            if (story.getDigest() == null) {
                return new DigestResult(false, null, 0);
            }
            events.updateStory(copyStory(story)
                    .digest(null)
                    .digestUpdatedAt(null)
                    .digestVersion(0)
                    .version(story.getVersion() + 1)
                    .updatedAt(Instant.now())
                    .build());
            return new DigestResult(true, null, 0);
        }
        Set<String> distinctSources = new LinkedHashSet<>();
        for (HotspotReportItem report : allReports) {
            if (report.getSourceId() != null) {
                distinctSources.add(report.getSourceId());
            }
        }
        if (story.getDigest() == null && distinctSources.size() < DIGEST_MIN_SOURCES && !rewrite) {
            return new DigestResult(false, null, 0);
        }
        List<HotspotReportItem> reports = selectTopDigestReports(allReports, DIGEST_MAX_REPORTS);
        List<String> sortedIds = reports.stream().map(HotspotReportItem::getArticleId)
                .sorted().toList();
        String inputsHash = inputsHash(reports);
        StoryDigestRecord latest = events.findLatestStoryDigest(storyId).orElse(null);
        boolean sameReports = latest != null && sortedIds.equals(
                HotspotJson.stringList(latest.articleIds()).stream().sorted().toList());
        boolean sameInputs = latest != null && inputsHash.equals(latest.inputsHash());
        if (!rewrite && story.getDigest() != null && sameReports && sameInputs) {
            return new DigestResult(false, story.getDigestVersion(), reports.size());
        }
        Set<String> known = latest == null ? Set.of()
                : new LinkedHashSet<>(HotspotJson.stringList(latest.articleIds()));
        boolean dropped = latest != null && HotspotJson.stringList(latest.articleIds()).stream()
                .anyMatch(id -> !sortedIds.contains(id));
        boolean corrected = rewrite || sameReports || dropped;
        String user = buildUserPrompt(story, reports, corrected, known);
        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("story-digest:" + storyId + ":" + inputsHash.substring(0, 16)
                                + (corrected ? ":corrected" : ""))
                        .purpose("story_digest")
                        .subject("story:" + storyId + "@" + sortedIds.size())
                        .promptVersion(industry.promptVersion("story-digest"))
                        .systemPrompt(industry.renderPrompt("story-digest", Map.of()))
                        .userPrompt(user)
                        .temperature(0.3)
                        .build());
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        String nextTitle = HotspotJson.collapse(parsed.getString("title"));
        String nextDigest = parsed.getString("digest");
        if (nextDigest == null || nextDigest.trim().length() < 10) {
            nextDigest = fallbackDigest(reports);
        }
        nextDigest = HotspotJson.truncate(nextDigest.trim(), 2000);
        int version = story.getVersion() + 1;
        Instant now = Instant.now();
        events.insertStoryDigest(new StoryDigestRecord(storyId, version, nextDigest,
                completion.getReceiptId(), sortedIds, inputsHash, now));
        events.updateStory(copyStory(story)
                .title(story.getOrigin() == StoryOrigin.MANUAL || nextTitle.isEmpty()
                        ? story.getTitle() : HotspotJson.truncate(nextTitle, 120))
                .digest(nextDigest)
                .digestUpdatedAt(now)
                .digestVersion(version)
                .version(version)
                .updatedAt(now)
                .build());
        return new DigestResult(true, version, reports.size());
    }

    public static List<HotspotReportItem> selectTopDigestReports(List<HotspotReportItem> reports,
                                                                 int limit) {
        if (reports == null || reports.isEmpty()) {
            return List.of();
        }
        List<HotspotReportItem> valid = reports.stream()
                .filter(item -> item.getFactRole() != FactRole.MENTION)
                .toList();
        if (valid.size() <= limit) {
            return valid.stream().sorted(Comparator
                    .comparing(HotspotDigestService::timeOf)
                    .thenComparing(HotspotReportItem::getArticleId)).toList();
        }
        Map<String, List<HotspotReportItem>> byFact = new LinkedHashMap<>();
        for (HotspotReportItem report : valid) {
            String key = report.getFactId() == null
                    ? "a:" + report.getArticleId() : "f:" + report.getFactId();
            byFact.computeIfAbsent(key, ignored -> new ArrayList<>()).add(report);
        }
        for (List<HotspotReportItem> list : byFact.values()) {
            list.sort(HotspotDigestService::compareDigestPriority);
        }
        List<FactGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<HotspotReportItem>> entry : byFact.entrySet()) {
            List<HotspotReportItem> list = entry.getValue();
            long earliest = list.stream().mapToLong(item -> timeOf(item).toEpochMilli()).min().orElse(0L);
            long latest = list.stream().mapToLong(item -> timeOf(item).toEpochMilli()).max().orElse(0L);
            groups.add(new FactGroup(entry.getKey(), list, earliest, latest));
        }
        FactGroup origin = groups.stream()
                .min(Comparator.comparingLong(FactGroup::earliest)
                        .thenComparing(FactGroup::key))
                .orElseThrow();
        List<FactGroup> ordered = new ArrayList<>();
        ordered.add(origin);
        groups.stream()
                .filter(group -> !group.key().equals(origin.key()))
                .sorted(Comparator.comparingLong(FactGroup::latest).reversed()
                        .thenComparing(FactGroup::key))
                .forEach(ordered::add);
        List<HotspotReportItem> picked = new ArrayList<>();
        Set<String> pickedIds = new LinkedHashSet<>();
        Set<String> pickedSources = new LinkedHashSet<>();
        for (FactGroup group : ordered) {
            if (picked.size() >= limit) {
                break;
            }
            HotspotReportItem rep = group.reports().get(0);
            picked.add(rep);
            pickedIds.add(rep.getArticleId());
            if (rep.getSourceId() != null) {
                pickedSources.add(rep.getSourceId());
            }
        }
        if (picked.size() < limit) {
            List<HotspotReportItem> remaining = valid.stream()
                    .filter(item -> !pickedIds.contains(item.getArticleId()))
                    .sorted(HotspotDigestService::compareDigestPriority)
                    .toList();
            for (HotspotReportItem report : remaining) {
                if (picked.size() >= limit) {
                    break;
                }
                if (report.getSourceId() != null && pickedSources.contains(report.getSourceId())) {
                    continue;
                }
                picked.add(report);
                pickedIds.add(report.getArticleId());
                if (report.getSourceId() != null) {
                    pickedSources.add(report.getSourceId());
                }
            }
            for (HotspotReportItem report : remaining) {
                if (picked.size() >= limit) {
                    break;
                }
                if (pickedIds.add(report.getArticleId())) {
                    picked.add(report);
                }
            }
        }
        return picked.stream().sorted(Comparator
                .comparing(HotspotDigestService::timeOf)
                .thenComparing(HotspotReportItem::getArticleId)).toList();
    }

    public static String inputsHash(List<HotspotReportItem> reports) {
        List<List<Object>> rows = reports.stream()
                .sorted(Comparator.comparing(HotspotReportItem::getArticleId))
                .map(report -> {
                    List<Object> row = new ArrayList<>();
                    row.add(report.getArticleId());
                    row.add(report.getFactId());
                    row.add(report.getTitle());
                    row.add(report.getSummary() == null ? "" : report.getSummary());
                    row.add(report.getSourceId());
                    row.add(HotspotPublicText.publicSourceName(report.getSourceName()));
                    row.add(report.isFirstParty());
                    row.add(ISO_UTC.format(timeOf(report)));
                    row.add(digestFactEvidence(report));
                    return row;
                })
                .toList();
        return HotspotJson.sha256(HotspotJson.stableJson(rows));
    }

    private List<HotspotReportItem> validReports(long storyId) {
        return events.listStoryReports(storyId).stream()
                .filter(item -> item.getFactRole() != FactRole.MENTION)
                .toList();
    }

    private String buildUserPrompt(Story story, List<HotspotReportItem> reports,
                                   boolean corrected, Set<String> known) {
        List<String> lines = new ArrayList<>();
        int from = Math.max(0, reports.size() - 40);
        for (HotspotReportItem report : reports.subList(from, reports.size())) {
            String marker = corrected || known.contains(report.getArticleId()) ? "" : "【新】";
            lines.add(marker + "报道 " + report.getArticleId()
                    + "｜事实 " + (report.getFactId() == null ? "" : report.getFactId())
                    + "｜" + TIME.format(timeOf(report))
                    + "｜" + HotspotPublicText.publicSourceName(report.getSourceName())
                    + (report.isFirstParty() ? "（一手）" : "")
                    + "｜" + report.getTitle()
                    + "｜" + (report.getSummary() == null ? "" : report.getSummary())
                    + "\n事实条件与来源证据：" + evidence(report));
        }
        if (corrected) {
            return "事件当前标题：" + story.getTitle()
                    + "\n\n报道内容或事实证据经过更正。请只依据下面这些报道的当前内容重写综述，不要沿用以前版本的说法。"
                    + "\n报道（按时间）：\n" + String.join("\n", lines);
        }
        return "事件当前标题：" + story.getTitle()
                + (story.getDigest() == null ? "" : "\n上一版综述：" + story.getDigest() + "\n")
                + "\n报道（按时间，标【新】的是上一版之后的新报道）：\n"
                + String.join("\n", lines);
    }

    private static String evidence(HotspotReportItem report) {
        return JSON.toJSONString(digestFactEvidence(report), SerializerFeature.WriteMapNullValue);
    }

    private static Map<String, Object> digestFactEvidence(HotspotReportItem report) {
        JSONObject fact = HotspotJson.object(report.getStructuredFact());
        List<Map<String, Object>> extractedConditions = new ArrayList<>();
        Object rawConditions = fact == null ? null : fact.get("conditions");
        if (rawConditions instanceof Iterable<?> conditions) {
            for (Object raw : conditions) {
                JSONObject condition = HotspotJson.object(raw);
                if (condition == null) {
                    continue;
                }
                Object text = condition.get("text");
                Object quote = condition.get("quote");
                if (text instanceof String && quote instanceof String) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("text", text);
                    row.put("quote", quote);
                    extractedConditions.add(row);
                }
            }
        }
        Object rawEvidence = fact == null ? null : fact.get("evidence");
        String extractedEvidence = rawEvidence instanceof String text ? text : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subject", report.getFactSubject());
        out.put("action", report.getFactAction());
        out.put("object", report.getFactObject());
        out.put("conditions", report.getFactConditions());
        out.put("evidence", report.getEvidence());
        out.put("extractedConditions", extractedConditions);
        out.put("extractedEvidence", extractedEvidence);
        return out;
    }

    private static String fallbackDigest(List<HotspotReportItem> reports) {
        List<String> parts = new ArrayList<>();
        for (HotspotReportItem report : reports.subList(Math.max(0, reports.size() - 5), reports.size())) {
            String text = report.getSummary() == null || report.getSummary().isBlank()
                    ? report.getTitle() : report.getSummary();
            if (text != null && !text.isBlank()) {
                parts.add(text.trim());
            }
        }
        return HotspotJson.truncate(String.join(" ", parts), 2000);
    }

    private static int compareDigestPriority(HotspotReportItem left, HotspotReportItem right) {
        if (left.isFirstParty() != right.isFirstParty()) {
            return left.isFirstParty() ? -1 : 1;
        }
        boolean leftEvidence = hasGroundedEvidence(left);
        boolean rightEvidence = hasGroundedEvidence(right);
        if (leftEvidence != rightEvidence) {
            return leftEvidence ? -1 : 1;
        }
        int time = Long.compare(timeOf(right).toEpochMilli(), timeOf(left).toEpochMilli());
        if (time != 0) {
            return time;
        }
        return left.getArticleId().compareTo(right.getArticleId());
    }

    private static Instant timeOf(HotspotReportItem report) {
        if (report.getPublishedAt() != null) {
            return report.getPublishedAt();
        }
        if (report.getDiscoveredAt() != null) {
            return report.getDiscoveredAt();
        }
        if (report.getTimelineAt() != null) {
            return report.getTimelineAt();
        }
        return Instant.EPOCH;
    }

    private static boolean hasGroundedEvidence(HotspotReportItem report) {
        if (truthy(report.getFactConditions()) || truthy(report.getEvidence())) {
            return true;
        }
        JSONObject fact = HotspotJson.object(report.getStructuredFact());
        if (fact == null) {
            return false;
        }
        Object evidence = fact.get("evidence");
        if (evidence instanceof String text && !text.isBlank()) {
            return true;
        }
        Object conditions = fact.get("conditions");
        return conditions instanceof Iterable<?> iterable && iterable.iterator().hasNext();
    }

    private static boolean truthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof String text) {
            return !text.isBlank();
        }
        return true;
    }

    private static Story.StoryBuilder copyStory(Story story) {
        return Story.builder()
                .id(story.getId())
                .publicId(story.getPublicId())
                .title(story.getTitle())
                .firstReportAt(story.getFirstReportAt())
                .latestAt(story.getLatestAt())
                .digest(story.getDigest())
                .digestUpdatedAt(story.getDigestUpdatedAt())
                .digestVersion(story.getDigestVersion())
                .summary(story.getSummary())
                .mergedInto(story.getMergedInto())
                .version(story.getVersion())
                .origin(story.getOrigin())
                .createdAt(story.getCreatedAt())
                .updatedAt(story.getUpdatedAt());
    }

    private record FactGroup(String key, List<HotspotReportItem> reports,
                             long earliest, long latest) {
    }

    public record DigestResult(boolean updated, Integer version, int reportCount) {
    }
}
