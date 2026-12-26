package org.wwz.ai.application.hotspot.operations;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.ArticleWeekSummary;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.ModuleSource;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.SourceChange;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository.SourceHealthSummary;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 每周一 09:00 信源周报：本周收录、精选、信源健康、模块信源与本周信源变更。
 */
@Service
public class HotspotSourceHealthReportService {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    private final HotspotOperationsRepository repository;
    private final HotspotDeliveryService deliveryService;

    public HotspotSourceHealthReportService(HotspotOperationsRepository repository,
                                            HotspotDeliveryService deliveryService) {
        this.repository = repository;
        this.deliveryService = deliveryService;
    }

    public ReportResult run(Instant now) {
        Instant since = now.minus(Duration.ofDays(7));
        Instant before = now.minus(Duration.ofDays(14));
        SourceHealthSummary counts = repository.sourceHealthSummary(since);
        ArticleWeekSummary items = repository.articleWeekSummary(since, before);
        List<String> lines = new ArrayList<>();
        lines.add("本周收录 " + number(items.week()) + " 条（上周 " + number(items.prev())
                + "，" + pct(items.week(), items.prev()) + "），其中精选 "
                + number(items.selected()) + " 条");
        lines.add("在用信源 " + counts.enabled() + " 个，本周新增 " + counts.added()
                + " 个；抓取失败 " + counts.failing() + " 个，不太稳定 "
                + counts.degraded() + " 个");
        if (!counts.moduleSources().isEmpty()) {
            Map<String, Integer> perUse = new LinkedHashMap<>();
            int failing = 0;
            for (ModuleSource module : counts.moduleSources()) {
                if (module.failing()) {
                    failing++;
                }
                for (String use : module.uses()) {
                    perUse.merge(use, 1, Integer::sum);
                }
            }
            List<String> each = new ArrayList<>();
            perUse.forEach((use, count) -> each.add(use + " " + count));
            lines.add("另有只给模块用的信源 " + counts.moduleSources().size() + " 个（"
                    + String.join("、", each) + "），抓取失败 " + failing + " 个");
        }
        List<String> changes = sourceChanges(repository.sourceChangesSince(since));
        if (!changes.isEmpty()) {
            lines.add("");
            lines.addAll(changes);
        }
        String date = LocalDate.ofInstant(now, BEIJING).toString();
        String text = "📊 信源周报\n" + String.join("\n", lines);
        List<HotspotDeliveryService.DeliveryResult> results = deliveryService.deliver(
                "alert", "source-health", "week:" + date, "source-health:" + date, text);
        boolean sent = results.stream().anyMatch(result -> "sent".equals(result.status()));
        return new ReportResult(counts.failing(), sent);
    }

    private static List<String> sourceChanges(List<SourceChange> rows) {
        Map<String, String> paused = new LinkedHashMap<>();
        List<String> fenced = new ArrayList<>();
        Set<String> fencedIds = new LinkedHashSet<>();
        for (SourceChange row : rows) {
            JSONObject before = parse(row.beforeJson());
            JSONObject after = parse(row.afterJson());
            String who = by(row.actor()) + "，" + LocalDate.ofInstant(row.at(), BEIJING)
                    + (row.moduleOnly() ? "，只给" + String.join("、", row.uses()) + "用" : "");
            boolean beforeEnabled = before != null && Boolean.FALSE.equals(before.getBoolean("enabled"));
            boolean afterDisabled = after != null && Boolean.FALSE.equals(after.getBoolean("enabled"));
            if (afterDisabled && !beforeEnabled && !row.enabled()) {
                paused.put(row.sourceId(), "· " + row.name() + "（" + who + "）："
                        + brief(row.reason()));
            }
            List<String> added = excluded(after).stream()
                    .filter(rule -> !excluded(before).contains(rule))
                    .toList();
            if (!added.isEmpty()) {
                fenced.add("· " + row.name() + "（" + who + "，排除 "
                        + String.join("、", added) + "）：" + brief(row.reason()));
                fencedIds.add(row.sourceId());
            }
        }
        List<String> out = new ArrayList<>();
        if (!paused.isEmpty()) {
            out.add("本周停用、现在仍停着的信源 " + paused.size() + " 个：");
            out.addAll(paused.values());
        }
        if (!fenced.isEmpty()) {
            out.add("本周排除了部分入口的信源 " + fencedIds.size() + " 个：");
            out.addAll(fenced);
        }
        return out;
    }

    private static List<String> excluded(JSONObject row) {
        if (row == null) {
            return List.of();
        }
        JSONObject config = row.getJSONObject("config");
        if (config == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String key : List.of("denyUrlPrefixes", "denyCategories")) {
            JSONArray array = config.getJSONArray(key);
            if (array != null) {
                for (Object value : array) {
                    if (value != null) {
                        out.add(String.valueOf(value));
                    }
                }
            }
        }
        return out;
    }

    private static JSONObject parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(raw);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String by(String actor) {
        if (actor == null) {
            return "";
        }
        if (actor.startsWith("admin:")) {
            return "后台";
        }
        return actor.startsWith("ops-script") || actor.startsWith("codex") ? "AI" : actor;
    }

    private static String brief(String reason) {
        if (reason == null || reason.isBlank()) {
            return "没写原因";
        }
        int length = reason.codePointCount(0, reason.length());
        if (length <= 60) {
            return reason;
        }
        return reason.substring(0, reason.offsetByCodePoints(0, 60)) + "…";
    }

    private static String pct(long current, long previous) {
        if (previous == 0) {
            return "—";
        }
        double delta = ((current - previous) * 100.0) / previous;
        return (delta >= 0 ? "+" : "") + String.format(Locale.ROOT, "%.0f%%", delta);
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    public record ReportResult(long failing, boolean sent) {
    }
}
