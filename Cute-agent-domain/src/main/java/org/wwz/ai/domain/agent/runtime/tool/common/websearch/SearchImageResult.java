package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 整次搜索的图片能力状态，不表示图片数量。
 */
public record SearchImageResult(boolean requested,
                                boolean applied,
                                String mode,
                                String reason) {

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("requested", requested);
        map.put("applied", applied);
        map.put("mode", mode);
        if (StringUtils.isNotBlank(reason)) {
            map.put("reason", reason);
        }
        return map;
    }
}
