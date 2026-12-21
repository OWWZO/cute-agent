package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import org.apache.commons.lang3.StringUtils;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * 日期范围到查询短语、相对窗口的统一映射。
 */
public final class SearchDateSupport {

    private SearchDateSupport() {
    }

    public static String relativeWindow(SearchDateRange range) {
        if (range == null || range.startDate() == null || range.endDate() == null) {
            return null;
        }
        LocalDate start = range.startDate();
        LocalDate end = range.endDate();
        if (start.equals(end)) {
            return "day";
        }
        if (ChronoUnit.DAYS.between(start, end) == 6) {
            return "week";
        }
        if (end.equals(start.plusMonths(1).minusDays(1))) {
            return "month";
        }
        if (end.equals(start.plusYears(1).minusDays(1))) {
            return "year";
        }
        return null;
    }

    public static String appendQueryHint(String query, SearchDateRange range) {
        if (range == null || range.isEmpty()) {
            return query;
        }
        String phrase;
        if (range.startDate() != null && range.endDate() != null) {
            phrase = "(published from " + range.startDate() + " to " + range.endDate() + ")";
        } else if (range.startDate() != null) {
            phrase = "(published on or after " + range.startDate() + ")";
        } else {
            phrase = "(published on or before " + range.endDate() + ")";
        }
        return StringUtils.defaultString(query).trim() + " " + phrase;
    }

    public static SearchTimeFilter providerFilter(SearchDateRange range, String reason) {
        return filter(range, true, SearchProviderCapabilities.MODE_PROVIDER, reason);
    }

    public static SearchTimeFilter queryFilter(SearchDateRange range, String reason) {
        return filter(range, true, SearchProviderCapabilities.MODE_QUERY, reason);
    }

    public static SearchTimeFilter unsupportedFilter(SearchDateRange range, String reason) {
        return filter(range, false, SearchProviderCapabilities.MODE_UNSUPPORTED, reason);
    }

    public static SearchTimeFilter fromCapabilities(SearchProviderCapabilities capabilities,
                                                    SearchDateRange range,
                                                    String reason) {
        if (range == null || range.isEmpty()) {
            return null;
        }
        String mode = capabilities.timeFilterMode(range);
        return filter(range, !SearchProviderCapabilities.MODE_UNSUPPORTED.equals(mode), mode, reason);
    }

    public static SearchImageResult imageUnsupported(boolean requested) {
        if (!requested) {
            return new SearchImageResult(false, false, SearchProviderCapabilities.IMAGE_DISABLED, null);
        }
        return new SearchImageResult(true, false, SearchProviderCapabilities.MODE_UNSUPPORTED,
                "provider does not support image URLs");
    }

    public static SearchImageResult imageApplied(boolean requested) {
        if (!requested) {
            return new SearchImageResult(false, false, SearchProviderCapabilities.IMAGE_DISABLED, null);
        }
        return new SearchImageResult(true, true, SearchProviderCapabilities.MODE_PROVIDER, null);
    }

    private static SearchTimeFilter filter(SearchDateRange range,
                                           boolean applied,
                                           String mode,
                                           String reason) {
        if (range == null || range.isEmpty()) {
            return null;
        }
        return new SearchTimeFilter(
                range.startDate() == null ? null : range.startDate().toString(),
                range.endDate() == null ? null : range.endDate().toString(),
                applied,
                mode,
                reason);
    }

    public static String normalizeProviderName(String providerName) {
        return providerName == null ? "" : providerName.trim().toLowerCase(Locale.ROOT);
    }
}
