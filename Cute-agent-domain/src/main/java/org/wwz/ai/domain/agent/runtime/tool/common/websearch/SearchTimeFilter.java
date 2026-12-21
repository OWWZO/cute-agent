package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 时间筛选最终是否真正生效，由实际产出结果的 provider 决定。
 */
public record SearchTimeFilter(String startDate,
                               String endDate,
                               boolean applied,
                               String mode,
                               String reason) {

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(startDate)) {
            map.put("startDate", startDate);
        }
        if (StringUtils.isNotBlank(endDate)) {
            map.put("endDate", endDate);
        }
        map.put("applied", applied);
        map.put("mode", mode);
        if (StringUtils.isNotBlank(reason)) {
            map.put("reason", reason);
        }
        return map;
    }
}
