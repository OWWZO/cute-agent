package org.wwz.ai.domain.hotspot.policy;

import org.wwz.ai.types.hotspot.enums.ReportKind;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报告周期统一按北京时间计算。
 */
public final class ReportCalendar {

    public static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final Pattern WEEK_LABEL = Pattern.compile("^(\\d{4})-W(\\d{2})$");
    private static final Pattern MONTH_LABEL = Pattern.compile("^(\\d{4})-(0[1-9]|1[0-2])$");

    private ReportCalendar() {
    }

    public static LocalDate beijingDate(Instant instant) {
        return instant.atZone(BEIJING).toLocalDate();
    }

    public static String key(ReportKind kind, Instant instant) {
        ZonedDateTime time = instant.atZone(BEIJING);
        return switch (kind) {
            case DAILY -> time.toLocalDate().toString();
            case WEEKLY -> String.format("%d-W%02d",
                    time.get(IsoFields.WEEK_BASED_YEAR), time.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            case MONTHLY -> String.format("%d-%02d", time.getYear(), time.getMonthValue());
        };
    }

    public static Instant windowStart(ReportKind kind, Instant instant) {
        ZonedDateTime time = instant.atZone(BEIJING);
        ZonedDateTime start = switch (kind) {
            case DAILY -> time.toLocalDate().atStartOfDay(BEIJING);
            case WEEKLY -> time.toLocalDate()
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    .atStartOfDay(BEIJING);
            case MONTHLY -> time.toLocalDate().withDayOfMonth(1).atStartOfDay(BEIJING);
        };
        return start.toInstant();
    }

    public static Instant windowEnd(ReportKind kind, Instant instant) {
        ZonedDateTime start = windowStart(kind, instant).atZone(BEIJING);
        ZonedDateTime end = switch (kind) {
            case DAILY -> start.plusDays(1);
            case WEEKLY -> start.plusWeeks(1);
            case MONTHLY -> start.plusMonths(1);
        };
        return end.toInstant();
    }

    public static Instant beijingAt(String date, int hour, int minute) {
        return LocalDate.parse(date).atTime(hour, minute).atZone(BEIJING).toInstant();
    }

    public static String isoWeekLabel(LocalDate date) {
        return String.format("%d-W%02d", date.get(IsoFields.WEEK_BASED_YEAR),
                date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    public static DateRange isoWeekRange(String label) {
        Matcher matcher = WEEK_LABEL.matcher(label == null ? "" : label.trim());
        if (!matcher.matches()) {
            return null;
        }
        int year = Integer.parseInt(matcher.group(1));
        int week = Integer.parseInt(matcher.group(2));
        if (week < 1 || week > 53) {
            return null;
        }
        LocalDate jan4 = LocalDate.of(year, 1, 4);
        LocalDate mondayWeek1 = jan4.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate start = mondayWeek1.plusWeeks(week - 1L);
        if (!label.trim().equals(isoWeekLabel(start))) {
            return null;
        }
        return new DateRange(start.toString(), start.plusDays(6).toString());
    }

    public static DateRange monthRange(String label) {
        Matcher matcher = MONTH_LABEL.matcher(label == null ? "" : label.trim());
        if (!matcher.matches()) {
            return null;
        }
        YearMonth month = YearMonth.of(Integer.parseInt(matcher.group(1)),
                Integer.parseInt(matcher.group(2)));
        return new DateRange(month.atDay(1).toString(), month.atEndOfMonth().toString());
    }

    public static String nextWeek(String label) {
        DateRange range = isoWeekRange(label);
        if (range == null) {
            throw new IllegalArgumentException("bad week label " + label);
        }
        return isoWeekLabel(LocalDate.parse(range.start()).plusWeeks(1));
    }

    public static String nextMonth(String label) {
        DateRange range = monthRange(label);
        if (range == null) {
            throw new IllegalArgumentException("bad month label " + label);
        }
        return YearMonth.from(LocalDate.parse(range.start())).plusMonths(1).toString();
    }

    public record DateRange(String start, String end) {
        public String start() {
            return start;
        }

        public String end() {
            return end;
        }
    }
}
