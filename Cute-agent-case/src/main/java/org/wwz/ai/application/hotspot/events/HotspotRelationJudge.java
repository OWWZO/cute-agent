package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayVerdict;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;

import java.util.Map;

/**
 * 两篇报道的关系判断：同一发生、同一故事后续、无关、汇总稿。
 * 关系评测与独立来源回声去重共用同一套提示词格式，避免两边文案漂移。
 */
@Service
public class HotspotRelationJudge {

    private static final int FIELD_LIMIT = 400;

    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotRelationJudge(HotspotModelPort modelPort, HotspotIndustryPack industry) {
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public Verdict judgePair(String subject, HotspotReportView a, HotspotReportView b) {
        String user = pairUser(a, b);
        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("group-pair:" + subject + ":" + HotspotJson.sha256(user))
                        .purpose("group_pair")
                        .subject(subject)
                        .promptVersion(industry.promptVersion("group-pair"))
                        .systemPrompt(industry.renderPrompt("group-pair", Map.of()))
                        .userPrompt(user)
                        .temperature(0.0)
                        .build());
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        GrayVerdict relation = relation(parsed.getString("relation"));
        if (relation == null) {
            throw new IllegalStateException("group-pair returned invalid relation: " + parsed.getString("relation"));
        }
        Object rawConfidence = parsed.get("confidence");
        if (!(rawConfidence instanceof Number number)) {
            throw new IllegalStateException("group-pair returned missing confidence");
        }
        double confidence = number.doubleValue();
        if (confidence < 0d || confidence > 1d) {
            throw new IllegalStateException("group-pair returned out-of-range confidence: " + confidence);
        }
        return new Verdict(
                capped(parsed.getString("a")),
                capped(parsed.getString("b")),
                relation,
                capped(parsed.getString("difference")),
                confidence);
    }

    public static String pairUser(HotspotReportView a, HotspotReportView b) {
        return HotspotReportFormat.describe(a, "报道 A", "", 300, 10_000)
                + "\n\n" + HotspotReportFormat.describe(b, "报道 B", "", 300, 10_000)
                + "\n\n这两篇报道是什么关系？";
    }

    private static String capped(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > FIELD_LIMIT ? "" : value;
    }

    private static GrayVerdict relation(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toUpperCase()) {
            case "SAME_OCCURRENCE" -> GrayVerdict.SAME_OCCURRENCE;
            case "SAME_STORY" -> GrayVerdict.SAME_STORY;
            case "UNRELATED" -> GrayVerdict.UNRELATED;
            case "ROUNDUP" -> GrayVerdict.ROUNDUP;
            default -> null;
        };
    }

    public record Verdict(String a, String b, GrayVerdict relation, String difference, double confidence) {
    }
}
