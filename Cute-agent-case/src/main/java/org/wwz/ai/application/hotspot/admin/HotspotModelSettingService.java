package org.wwz.ai.application.hotspot.admin;

import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;

import java.util.List;
import java.util.Optional;

/**
 * 模型能力到 user_preferences 的映射；只影响新任务，后台切换后下一次调用即生效。
 */
@Service
public class HotspotModelSettingService {

    public static final List<String> CAPABILITIES = List.of(
            "analysis", "writing", "translate", "grouping", "digest", "reports", "embedding");

    private final HotspotAdminPort adminPort;

    public HotspotModelSettingService(HotspotAdminPort adminPort) {
        this.adminPort = adminPort;
    }

    public Optional<String> override(String capability) {
        return adminPort.findSetting(settingKey(capability))
                .map(value -> value instanceof String text ? text : String.valueOf(value))
                .map(String::trim)
                .filter(value -> !value.isEmpty() && !"null".equalsIgnoreCase(value));
    }

    public String resolveModelRef(String capability) {
        return override(capability).orElse("default");
    }

    public static String settingKey(String capability) {
        return "model." + capability;
    }

    public static String capabilityOfPurpose(String purpose) {
        if (purpose == null) {
            return "analysis";
        }
        String value = purpose.toLowerCase();
        if (value.startsWith("translate")) {
            return "translate";
        }
        if (value.startsWith("group")) {
            return "grouping";
        }
        if (value.startsWith("selection_value")) {
            return "grouping";
        }
        if (value.startsWith("story_digest")) {
            return "digest";
        }
        if (value.startsWith("report_")) {
            return "reports";
        }
        if (value.contains("wording") || value.startsWith("structure_summarize")) {
            return "writing";
        }
        if (value.startsWith("embedding")) {
            return "embedding";
        }
        return "analysis";
    }
}
