package org.wwz.ai.application.hotspot.reports;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack.SectionDef;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository.ItemClassification;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 人工改分类或标签后，把已发布报告里的同一条目移到新栏目并写报告修订，不重新生成报告。
 */
@Service
public class HotspotReportClassificationCorrector {

    private final HotspotReportRepository reports;
    private final HotspotPublicationRepository publications;
    private final HotspotIndustryPack industry;

    public HotspotReportClassificationCorrector(HotspotReportRepository reports,
                                                HotspotPublicationRepository publications,
                                                HotspotIndustryPack industry) {
        this.reports = reports;
        this.publications = publications;
        this.industry = industry;
    }

    public boolean correct(String articleId, String reason) {
        if (articleId == null || articleId.isBlank()) {
            return false;
        }
        Publication publication = publications.findPublication(articleId).orElse(null);
        if (publication == null || publication.getCategory() == null
                || publication.getCategory().isBlank()) {
            return false;
        }
        List<Report> affected = reports.listContainingItem(articleId);
        if (affected.isEmpty()) {
            return false;
        }
        String targetKey = industry.sectionKeyOf(publication.getCategory());
        String targetLabel = industry.sectionLabelOf(publication.getCategory());
        boolean changed = false;
        for (Report report : affected) {
            JSONObject original = HotspotJson.payload(report.getContent());
            JSONObject content = HotspotJson.parseObject(original.toJSONString());
            boolean daily = report.getKind() == ReportKind.DAILY;
            JSONArray groups = content.getJSONArray(daily ? "sections" : "themes");
            if (groups == null || groups.isEmpty()) {
                continue;
            }
            String entriesKey = daily ? "items" : "storyRefs";
            String labelKey = daily ? "label" : "heading";
            JSONObject from = findGroupContaining(groups, entriesKey, articleId);
            String fromKey = from == null ? null : groupSectionKey(from, labelKey);
            if (from == null || fromKey == null) {
                continue;
            }
            removeReleaseFlag(groups, entriesKey, articleId);
            if (!fromKey.equals(targetKey)) {
                JSONArray moving = new JSONArray();
                JSONArray remaining = new JSONArray();
                JSONArray entries = from.getJSONArray(entriesKey);
                for (int i = 0; i < entries.size(); i++) {
                    JSONObject entry = entries.getJSONObject(i);
                    if (entry != null && articleId.equals(entry.getString("itemId"))) {
                        moving.add(entry);
                    } else if (entry != null) {
                        remaining.add(entry);
                    }
                }
                from.put(entriesKey, remaining);
                JSONObject target = findGroupBySection(groups, labelKey, targetKey);
                if (target == null) {
                    target = new JSONObject();
                    target.put("key", targetKey);
                    target.put(labelKey, targetLabel);
                    target.put(entriesKey, new JSONArray());
                    groups.add(target);
                }
                JSONArray targetEntries = target.getJSONArray(entriesKey);
                if (targetEntries == null) {
                    targetEntries = new JSONArray();
                    target.put(entriesKey, targetEntries);
                }
                targetEntries.addAll(moving);
                if (!daily) {
                    from.put("summary", null);
                    if (!target.containsKey("summary")) {
                        target.put("summary", null);
                    }
                }
            }
            JSONArray arranged = arrange(groups, entriesKey, labelKey);
            if (daily) {
                content.put("sections", arranged);
                recomputeModelsReleased(content, arranged, articleId);
            } else {
                content.put("themes", arranged);
            }
            if (HotspotJson.stableJson(content).equals(HotspotJson.stableJson(original))) {
                continue;
            }
            reports.updateContent(report, content, "classification " + articleId + ": " + reason);
            changed = true;
        }
        return changed;
    }

    private void recomputeModelsReleased(JSONObject content, JSONArray sections, String articleId) {
        String releaseCategory = industry.releaseCategory();
        String releaseTag = industry.releaseTag();
        if (releaseCategory == null || releaseTag == null) {
            return;
        }
        List<JSONObject> entries = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < sections.size(); i++) {
            JSONObject section = sections.getJSONObject(i);
            JSONArray items = section == null ? null : section.getJSONArray("items");
            if (items == null) {
                continue;
            }
            for (int j = 0; j < items.size(); j++) {
                JSONObject entry = items.getJSONObject(j);
                if (entry == null || entry.getString("itemId") == null) {
                    continue;
                }
                entries.add(entry);
                ids.add(entry.getString("itemId"));
            }
        }
        Map<String, ItemClassification> byId = new LinkedHashMap<>();
        for (ItemClassification row : reports.listClassifications(new ArrayList<>(ids))) {
            byId.put(row.articleId(), row);
        }
        int released = 0;
        for (JSONObject entry : entries) {
            String itemId = entry.getString("itemId");
            ItemClassification classification = byId.get(itemId);
            boolean isRelease = classification != null
                    && industry.isRelease(classification.category(), classification.tags());
            boolean official = entry.containsKey("official")
                    ? entry.getBooleanValue("official")
                    : entry.getBooleanValue("firstParty")
                    || "官方".equals(entry.getString("role"))
                    || "X·官方".equals(entry.getString("role"));
            if ((entry.getBooleanValue("release") || isRelease)
                    && !entry.containsKey("followUp") && official) {
                released++;
            }
        }
        JSONObject metrics = content.getJSONObject("metrics");
        if (metrics == null) {
            metrics = new JSONObject();
            content.put("metrics", metrics);
        }
        metrics.put("modelsReleased", released);
    }

    private static JSONObject findGroupContaining(JSONArray groups, String entriesKey,
                                                  String articleId) {
        for (int i = 0; i < groups.size(); i++) {
            JSONObject group = groups.getJSONObject(i);
            JSONArray entries = group == null ? null : group.getJSONArray(entriesKey);
            if (entries == null) {
                continue;
            }
            for (int j = 0; j < entries.size(); j++) {
                JSONObject entry = entries.getJSONObject(j);
                if (entry != null && articleId.equals(entry.getString("itemId"))) {
                    return group;
                }
            }
        }
        return null;
    }

    private void removeReleaseFlag(JSONArray groups, String entriesKey, String articleId) {
        for (int i = 0; i < groups.size(); i++) {
            JSONObject group = groups.getJSONObject(i);
            JSONArray entries = group == null ? null : group.getJSONArray(entriesKey);
            if (entries == null) {
                continue;
            }
            for (int j = 0; j < entries.size(); j++) {
                JSONObject entry = entries.getJSONObject(j);
                if (entry != null && articleId.equals(entry.getString("itemId"))) {
                    entry.remove("release");
                }
            }
        }
    }

    private String groupSectionKey(JSONObject group, String labelKey) {
        String key = group.getString("key");
        if (key != null && sectionOrder(key) >= 0) {
            return key;
        }
        String label = group.getString(labelKey);
        if (label == null) {
            return null;
        }
        for (SectionDef section : industry.sections()) {
            if (section.label().equals(label)) {
                return section.key();
            }
        }
        return null;
    }

    private JSONObject findGroupBySection(JSONArray groups, String labelKey, String targetKey) {
        for (int i = 0; i < groups.size(); i++) {
            JSONObject group = groups.getJSONObject(i);
            if (group != null && targetKey.equals(groupSectionKey(group, labelKey))) {
                return group;
            }
        }
        return null;
    }

    private JSONArray arrange(JSONArray groups, String entriesKey, String labelKey) {
        List<JSONObject> kept = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            JSONObject group = groups.getJSONObject(i);
            JSONArray entries = group == null ? null : group.getJSONArray(entriesKey);
            if (group != null && entries != null && !entries.isEmpty()) {
                kept.add(group);
            }
        }
        kept.sort(Comparator.comparingInt(group -> {
            String key = groupSectionKey(group, labelKey);
            int order = key == null ? -1 : sectionOrder(key);
            return order < 0 ? Integer.MAX_VALUE : order;
        }));
        return new JSONArray(new ArrayList<>(kept));
    }

    private int sectionOrder(String key) {
        List<SectionDef> sections = industry.sections();
        for (int i = 0; i < sections.size(); i++) {
            if (sections.get(i).key().equals(key)) {
                return i;
            }
        }
        return -1;
    }
}
