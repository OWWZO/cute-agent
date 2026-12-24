package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.GrayVerdict;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 两篇报道的关系判断（AIHOT group-pair）：同一发生、同一故事后续、无关、汇总稿。
 * 提示词与输入格式和 AIHOT 的 pairUser / describeReport 保持一致，供关系评测与独立来源回声去重共用。
 */
@Service
public class HotspotRelationJudge {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BEIJING_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(BEIJING);
    private static final DateTimeFormatter BEIJING_TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(BEIJING);
    private static final int TITLE_LIMIT = 240;
    private static final int SUMMARY_LIMIT = 300;
    private static final int CONDITIONS_LIMIT = 240;
    private static final int BODY_LIMIT = 10_000;
    private static final int FIELD_LIMIT = 400;

    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotRelationJudge(HotspotModelPort modelPort, HotspotIndustryPack industry) {
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public Verdict judgePair(String subject, ReportView a, ReportView b) {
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

    public static String pairUser(ReportView a, ReportView b) {
        return describeReport(a, "报道 A") + "\n\n" + describeReport(b, "报道 B")
                + "\n\n这两篇报道是什么关系？";
    }

    private static String describeReport(ReportView report, String label) {
        List<String> lines = new ArrayList<>();
        lines.add("【" + label + "】");
        lines.add("标题：" + slice(report.title(), TITLE_LIMIT));
        lines.add("来源：" + report.source() + (report.firstParty() ? "（当事方/官方）" : "")
                + "｜发布时间：" + describePublicationTime(report.at(), report.publicationTime()));
        String summary = slice(report.summary(), SUMMARY_LIMIT);
        lines.add("摘要：" + (summary.isEmpty() ? "（无）" : summary));
        if (report.conditions() != null && !report.conditions().isEmpty()) {
            lines.add("适用条件：" + slice(report.conditions(), CONDITIONS_LIMIT));
        }
        if (report.scope() != null && !report.scope().equals("unknown")) {
            lines.add("资料范围：" + ("composite".equals(report.scope())
                    ? "多个独立发生的综合稿" : "单一具体发生或议题"));
        }
        Frame frame = report.frame();
        if (frame != null && (present(frame.subject()) || present(frame.action()) || present(frame.object()))) {
            lines.add("事实要素：主体=" + orQuestion(frame.subject())
                    + "；动作=" + orQuestion(frame.action())
                    + "；对象=" + orQuestion(frame.object())
                    + "；日期=" + (present(frame.occurredAt()) ? frame.occurredAt() : "未知"));
        }
        if (report.sourceText() != null && !report.sourceText().isEmpty()) {
            lines.add("【原文证据】\n" + slice(report.sourceText(), BODY_LIMIT) + "\n【原文证据结束】");
        }
        return String.join("\n", lines);
    }

    private static String describePublicationTime(Instant at, String source) {
        if (at == null) {
            return "未知";
        }
        if (source == null || source.isEmpty()) {
            return BEIJING_DATE.format(at) + " " + BEIJING_TIME.format(at) + "（历史记录，原始精度未知）";
        }
        if (source.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return source + "（原文仅有日期，时刻未知）";
        }
        return BEIJING_DATE.format(at) + " " + BEIJING_TIME.format(at) + "（北京时间）";
    }

    private static String slice(String text, int maxUnits) {
        if (text == null || maxUnits <= 0 || text.isEmpty()) {
            return "";
        }
        if (text.length() <= maxUnits) {
            return text;
        }
        int end = maxUnits;
        char last = text.charAt(end - 1);
        if (last >= 0xd800 && last <= 0xdbff) {
            end -= 1;
        }
        return text.substring(0, end);
    }

    private static String capped(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > FIELD_LIMIT ? "" : value;
    }

    private static boolean present(String value) {
        return value != null && !value.isEmpty();
    }

    private static String orQuestion(String value) {
        return present(value) ? value : "?";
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

    public record ReportView(String title, String source, boolean firstParty, Instant at,
                             String publicationTime, String summary, String scope,
                             String conditions, Frame frame, String sourceText) {
    }

    public record Frame(String subject, String action, String object, String occurredAt) {
    }

    public record Verdict(String a, String b, GrayVerdict relation, String difference, double confidence) {
    }
}
