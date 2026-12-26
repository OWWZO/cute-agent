package org.wwz.ai.application.hotspot.events;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 报道提示词的统一格式：关系判断与精选新增信息判断共用，避免两边文案漂移。
 */
public final class HotspotReportFormat {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BEIJING_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(BEIJING);
    private static final DateTimeFormatter BEIJING_TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(BEIJING);
    private static final int TITLE_LIMIT = 240;
    private static final int CONDITIONS_LIMIT = 240;

    private HotspotReportFormat() {
    }

    public static String describe(HotspotReportView report, String label, String extra,
                                  int summaryLimit, int bodyLimit) {
        List<String> lines = new ArrayList<>();
        lines.add("【" + label + "】" + extra);
        lines.add("标题：" + slice(report.title(), TITLE_LIMIT));
        lines.add("来源：" + report.source() + (report.firstParty() ? "（当事方/官方）" : "")
                + "｜发布时间：" + describePublicationTime(report.at(), report.publicationTime()));
        String summary = slice(report.summary(), summaryLimit);
        lines.add("摘要：" + (summary.isEmpty() ? "（无）" : summary));
        if (report.conditions() != null && !report.conditions().isEmpty()) {
            lines.add("适用条件：" + slice(report.conditions(), CONDITIONS_LIMIT));
        }
        if (report.scope() != null && !report.scope().equals("unknown")) {
            lines.add("资料范围：" + ("composite".equals(report.scope())
                    ? "多个独立发生的综合稿" : "单一具体发生或议题"));
        }
        HotspotReportView.Frame frame = report.frame();
        if (frame != null && (present(frame.subject()) || present(frame.action()) || present(frame.object()))) {
            lines.add("事实要素：主体=" + orQuestion(frame.subject())
                    + "；动作=" + orQuestion(frame.action())
                    + "；对象=" + orQuestion(frame.object())
                    + "；日期=" + (present(frame.occurredAt()) ? frame.occurredAt() : "未知"));
        }
        if (bodyLimit > 0 && report.sourceText() != null && !report.sourceText().isEmpty()) {
            lines.add("【原文证据】\n" + slice(report.sourceText(), bodyLimit) + "\n【原文证据结束】");
        }
        return String.join("\n", lines);
    }

    public static String selectionValueUser(HotspotReportView query, List<HotspotReportView> references,
                                            boolean includeFocusedBody) {
        int bodyLimit = includeFocusedBody ? 3_500 : 0;
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < references.size(); i++) {
            parts.add(describe(references.get(i), "已公开精选参考 R" + (i + 1),
                    "（读者已看过的内容）", 1_200, bodyLimit));
        }
        parts.add(describe(query, "待评估新报道", "", 1_200, bodyLimit));
        return String.join("\n\n", parts)
                + "\n\n对比上述已公开精选参考，这篇待评估新报道是否提供值得单独推送给读者的具体新增信息？";
    }

    public static String grayJudgeUser(HotspotReportView query, List<GrayCandidate> candidates,
                                       boolean storyMode) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            GrayCandidate candidate = candidates.get(i);
            String extra = "（" + (storyMode ? "事件核心锚点" : "已有 " + candidate.members() + " 篇报道")
                    + "；事实：" + slice(candidate.factTitle(), 120) + "）";
            parts.add(describe(candidate.report(), "候选 C" + (i + 1), extra, 220, 0));
        }
        parts.add(describe(query, "新报道", "", 260, 0));
        return String.join("\n\n", parts)
                + "\n\n判断新报道与每个候选的关系（四选一），按紧凑 JSON 输出。";
    }

    public record GrayCandidate(String factTitle, int members, HotspotReportView report) {
    }

    /**
     * 与原文一致的向量召回文本：英文原标题有区分时保留，再接中文标题和摘要。
     */
    public static String reportText(String title, String summary, String originalTitle) {
        String prefix = originalTitle != null && !originalTitle.isBlank()
                && !originalTitle.trim().equals(title == null ? "" : title.trim())
                ? slice(originalTitle.trim(), 180) + " | " : "";
        return prefix + slice(title, 220) + "。" + slice(summary, 260);
    }

    /**
     * 讨论帖向量文本：标题 + 正文前 300 字符，与报道格式共用标题/正文截断口径。
     */
    public static String signalText(String title, String bodyText) {
        return reportText(title, bodyText == null || bodyText.isEmpty() ? null : slice(bodyText, 300), null);
    }

    /**
     * 没有向量时的字符二元组相似度兜底。
     */
    public static double lexicalSimilarity(String a, String b) {
        Set<String> left = bigrams(a);
        Set<String> right = bigrams(b);
        if (left.isEmpty() || right.isEmpty()) {
            return 0d;
        }
        int intersection = 0;
        for (String gram : left) {
            if (right.contains(gram)) {
                intersection++;
            }
        }
        return (double) intersection / Math.min(left.size(), right.size());
    }

    public static String slice(String text, int maxUnits) {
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

    private static Set<String> bigrams(String value) {
        if (value == null) {
            return Set.of();
        }
        String compact = value.replaceAll("\\s+", "");
        int[] codePoints = compact.codePoints().toArray();
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 1 < codePoints.length; i++) {
            grams.add(new String(codePoints, i, 2));
        }
        return grams;
    }

    public static String describePublicationTime(Instant at, String source) {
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

    private static boolean present(String value) {
        return value != null && !value.isEmpty();
    }

    private static String orQuestion(String value) {
        return present(value) ? value : "?";
    }

}
