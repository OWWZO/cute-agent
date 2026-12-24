package org.wwz.ai.application.hotspot.job;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Job;

import java.util.Map;

final class HotspotJobPayload {

    private HotspotJobPayload() {
    }

    static JSONObject of(Job job) {
        Object payload = job == null ? null : job.getPayload();
        if (payload instanceof JSONObject json) {
            return json;
        }
        if (payload instanceof Map<?, ?> map) {
            return new JSONObject((Map<String, Object>) map);
        }
        if (payload instanceof String text) {
            if (text.isBlank()) {
                return new JSONObject();
            }
            try {
                JSONObject parsed = JSON.parseObject(text);
                return parsed == null ? new JSONObject() : parsed;
            } catch (RuntimeException e) {
                return new JSONObject();
            }
        }
        return HotspotJson.payload(payload);
    }

    static String string(Job job, String key) {
        return of(job).getString(key);
    }

    static boolean bool(Job job, String key) {
        return of(job).getBooleanValue(key);
    }

    static Long longValue(Job job, String key) {
        Object value = of(job).get(key);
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
}
