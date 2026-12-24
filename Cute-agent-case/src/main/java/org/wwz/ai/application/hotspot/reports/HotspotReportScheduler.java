package org.wwz.ai.application.hotspot.reports;

import lombok.Builder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.policy.ReportCalendar;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 报告出刊调度：北京时间自然日 08:00 日报、周一 10:00 周报、每月 1 日 10:30 月报；
 * 停机期间错过的期次按顺序补齐，空期跳过，一轮最多生成 limit 期。
 */
@Slf4j
@Service
public class HotspotReportScheduler {

    public static final int DEFAULT_LIMIT = 8;
    private static final LocalTime DAILY_TIME = LocalTime.of(8, 0);
    private static final LocalTime WEEKLY_TIME = LocalTime.of(10, 0);
    private static final LocalTime MONTHLY_TIME = LocalTime.of(10, 30);

    private final HotspotReportRepository reports;
    private final HotspotDailyReportService dailyService;
    private final HotspotPeriodReportService periodService;

    public HotspotReportScheduler(HotspotReportRepository reports,
                                  HotspotDailyReportService dailyService,
                                  HotspotPeriodReportService periodService) {
        this.reports = reports;
        this.dailyService = dailyService;
        this.periodService = periodService;
    }

    public DueResult composeDueReports(Instant now, int limit) {
        List<String> generated = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        int max = limit <= 0 ? DEFAULT_LIMIT : limit;
        List<String> dailyKeys = reports.listKeys(ReportKind.DAILY);
        String firstDaily = dailyKeys == null ? null : dailyKeys.stream()
                .min(Comparator.naturalOrder()).orElse(null);
        List<KindSpec> kinds = List.of(
                new KindSpec(ReportKind.DAILY, dueDaily(now),
                        key -> LocalDate.parse(key).plusDays(1).toString(),
                        key -> key,
                        key -> {
                            HotspotDailyReportService.DailyResult result = dailyService.compose(key, null);
                            return result == null ? null : new PeriodResult(key, result.getEntries());
                        }),
                new KindSpec(ReportKind.WEEKLY, dueWeekly(now),
                        ReportCalendar::nextWeek,
                        key -> ReportCalendar.isoWeekRange(key).end(),
                        key -> toPeriod(periodService.composeWeekly(key, null))),
                new KindSpec(ReportKind.MONTHLY, dueMonthly(now),
                        ReportCalendar::nextMonth,
                        key -> ReportCalendar.monthRange(key).end(),
                        key -> toPeriod(periodService.composeMonthly(key, null)))
        );
        outer:
        for (KindSpec spec : kinds) {
            List<String> keys = reports.listKeys(spec.kind());
            Set<String> have = new LinkedHashSet<>(keys == null ? List.of() : keys);
            String first = have.stream().min(Comparator.naturalOrder()).orElse(spec.due());
            for (String key = first; key.compareTo(spec.due()) <= 0; key = spec.next().apply(key)) {
                if (have.contains(key)) {
                    continue;
                }
                if (spec.kind() != ReportKind.DAILY
                        && (firstDaily == null || spec.end().apply(key).compareTo(firstDaily) < 0)) {
                    continue;
                }
                if (generated.size() >= max) {
                    break outer;
                }
                try {
                    PeriodResult result = spec.compose().apply(key);
                    if (result != null) {
                        generated.add(spec.kind().value() + ":" + key);
                    }
                } catch (RuntimeException e) {
                    failed.add(spec.kind().value() + ":" + key);
                    log.error("Hotspot report {}:{} failed: {}", spec.kind().value(), key, e.getMessage(), e);
                }
            }
        }
        return new DueResult(List.copyOf(generated), List.copyOf(failed));
    }

    public DueResult runScheduled(Instant now) {
        return composeDueReports(now, DEFAULT_LIMIT);
    }

    public String dueDaily(Instant now) {
        var time = now.atZone(ReportCalendar.BEIJING);
        return time.toLocalTime().compareTo(DAILY_TIME) >= 0
                ? time.toLocalDate().toString()
                : time.toLocalDate().minusDays(1).toString();
    }

    public String dueWeekly(Instant now) {
        var time = now.atZone(ReportCalendar.BEIJING);
        int dow = time.getDayOfWeek().getValue() - DayOfWeek.MONDAY.getValue();
        boolean due = dow > 0 || time.toLocalTime().compareTo(WEEKLY_TIME) >= 0;
        LocalDate target = time.toLocalDate().minusDays(dow + (due ? 7 : 14));
        return ReportCalendar.isoWeekLabel(target);
    }

    public String dueMonthly(Instant now) {
        var time = now.atZone(ReportCalendar.BEIJING);
        boolean due = time.getDayOfMonth() > 1 || time.toLocalTime().compareTo(MONTHLY_TIME) >= 0;
        int back = due ? 1 : 2;
        return YearMonth.from(time.toLocalDate()).minusMonths(back).toString();
    }

    private static PeriodResult toPeriod(HotspotPeriodReportService.PeriodResult result) {
        return result == null ? null : new PeriodResult(result.getKey(), result.getEntries());
    }

    private record KindSpec(ReportKind kind, String due,
                            java.util.function.UnaryOperator<String> next,
                            java.util.function.UnaryOperator<String> end,
                            java.util.function.Function<String, PeriodResult> compose) {
    }

    @Value
    @Builder
    public static class PeriodResult {
        String key;
        int entries;
    }

    @Value
    @Builder
    public static class DueResult {
        List<String> generated;
        List<String> failed;
    }
}
