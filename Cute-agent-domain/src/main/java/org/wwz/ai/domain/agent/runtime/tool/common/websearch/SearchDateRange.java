package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import java.time.LocalDate;

/**
 * Web 搜索的精确发布日期范围，边界均包含。
 */
public record SearchDateRange(LocalDate startDate, LocalDate endDate) {

    public SearchDateRange {
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new IllegalArgumentException("start_date 不能晚于 end_date");
        }
    }

    public boolean isEmpty() {
        return startDate == null && endDate == null;
    }

    public boolean contains(LocalDate date) {
        if (date == null) {
            return false;
        }
        return (startDate == null || !date.isBefore(startDate))
                && (endDate == null || !date.isAfter(endDate));
    }
}
