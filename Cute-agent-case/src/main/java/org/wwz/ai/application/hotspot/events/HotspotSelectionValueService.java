package org.wwz.ai.application.hotspot.events;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.events.HotspotSelectionRecallPort;
import org.wwz.ai.domain.hotspot.events.HotspotSelectionRecallPort.SelectedReport;
import org.wwz.ai.domain.hotspot.events.Int8Vector;
import org.wwz.ai.domain.hotspot.events.Int8VectorCodec;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 精选新增信息判断：同一新闻已选过时，换措辞或重复介绍的报道不再进入精选。
 */
@Service
public class HotspotSelectionValueService {

    public static final String SAME_NEWS_REASON = "同一新闻的代表报道候选";
    public static final String NO_COVERAGE_REASON = "没有已公开精选的相关报道";
    public static final String HISTORICAL_REASON = "历史资料按原文时间归档";
    public static final String MANUAL_REASON = "人工确认的归属";

    public static final Selection MANUAL_SELECTION = new Selection(true, MANUAL_REASON, null);

    private static final String DEFAULT_EMBEDDING_MODEL = "default";
    private static final int READING_DAYS = 60;
    private static final int CARD_DAYS = 7;
    private static final int TOP_REFERENCES = 3;
    private static final double SELECTION_MIN_COS = 0.62;
    private static final double SELECTION_DEEP_BODY_COS = 0.850;
    private static final double LEXICAL_MIN = 0.25;
    private static final int REASON_LIMIT = 400;
    private static final Duration STALE_ON_DISCOVERY = Duration.ofHours(48);

    private static final Pattern REVISIT_CUE = Pattern.compile(
            "at\\s+devday|previously\\s+(?:announced|introduced|launched|released)|last\\s+(?:week|month)"
                    + "|earlier\\s+this|此前(?:已|已经)?(?:发布|推出|宣布|公布)|上周|上月|回顾|再次介绍|详解|深度解析|实测|复盘",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final HotspotSelectionRecallPort recall;
    private final HotspotModelPort modelPort;
    private final HotspotEmbeddingPort embeddingPort;
    private final HotspotIndustryPack industry;

    public HotspotSelectionValueService(HotspotSelectionRecallPort recall,
                                        HotspotModelPort modelPort,
                                        HotspotEmbeddingPort embeddingPort,
                                        HotspotIndustryPack industry) {
        this.recall = recall;
        this.modelPort = modelPort;
        this.embeddingPort = embeddingPort;
        this.industry = industry;
    }

    /**
     * 只对精选候选中已经在读者面前公开的报道下判断；其他资料直接返回 null。
     */
    public Selection evaluate(Article article, Analysis analysis, Source source,
                              EditorialOverride override, Long ownFactId) {
        if (!isReader(analysis, source, override)) {
            return null;
        }
        Instant now = Instant.now();
        boolean historical = isHistorical(article);
        if (!historical && ownFactId != null
                && recall.factHasCard(ownFactId, article.getId(), now)) {
            return new Selection(true, SAME_NEWS_REASON, null);
        }

        HotspotReportView queryView = view(article, analysis, source, null);
        String matchText = HotspotReportFormat.reportText(
                queryView.title(), queryView.summary(), article.getTitle());
        List<SelectedReport> candidates = recall.selectedReports(
                now.minus(Duration.ofDays(READING_DAYS)), now, article.getId());
        // 历史资料没有 60 天内的精选覆盖时，改为看它自己时间点前后一周的精选卡。
        if (candidates.isEmpty() && historical && article.getTimelineAt() != null) {
            candidates = recall.reportsAround(
                    article.getTimelineAt().minus(Duration.ofDays(CARD_DAYS)),
                    article.getTimelineAt().plus(Duration.ofDays(CARD_DAYS)),
                    article.getId(), null, now);
        }
        // 精选池为空时直接下结论，不采购向量也不调模型。
        if (candidates.isEmpty()) {
            return new Selection(true, historical ? HISTORICAL_REASON : NO_COVERAGE_REASON, null);
        }
        List<Recalled> references = rank(candidates, matchText, embed(matchText));
        if (references.isEmpty()) {
            return new Selection(true, historical ? HISTORICAL_REASON : NO_COVERAGE_REASON, null);
        }

        boolean includeFocusedBody = references.stream()
                .anyMatch(ref -> ref.score() >= SELECTION_DEEP_BODY_COS)
                || REVISIT_CUE.matcher(nvl(queryView.title()) + " " + nvl(queryView.summary())).find()
                || "composite".equals(queryView.scope())
                || references.stream().anyMatch(ref -> "composite".equals(ref.report().scope()));

        List<HotspotReportView> contexts = new ArrayList<>();
        for (Recalled reference : references) {
            contexts.add(view(reference.report(), reference.bodyText()));
        }
        HotspotReportView promptQuery = includeFocusedBody
                ? view(article, analysis, source, article.getBodyText()) : queryView;
        String user = HotspotReportFormat.selectionValueUser(promptQuery, contexts, includeFocusedBody);

        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("selection-value:" + article.getId())
                        .purpose("selection_value")
                        .subject("article:" + article.getId())
                        .promptVersion(industry.promptVersion("selection-value"))
                        .systemPrompt(industry.renderPrompt("selection-value", Map.of()))
                        .userPrompt(user)
                        .temperature(0.0)
                        .build());
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        Object rawAddsValue = parsed.get("addsValue");
        if (!(rawAddsValue instanceof Boolean addsValue)) {
            throw new IllegalStateException("selection-value returned missing addsValue");
        }
        String reason = parsed.getString("reason");
        if (reason == null || reason.isBlank() || reason.length() > REASON_LIMIT) {
            throw new IllegalStateException("selection-value returned invalid reason");
        }
        if (historical && addsValue) {
            return new Selection(true, HISTORICAL_REASON, completion.getReceiptId());
        }
        return new Selection(addsValue, reason.trim(), completion.getReceiptId());
    }

    public static boolean isHistorical(Article article) {
        if (!article.isBackfill()) {
            return false;
        }
        if (article.getPublishedAt() == null) {
            return true;
        }
        return article.getDiscoveredAt() != null
                && article.getDiscoveredAt().isAfter(article.getPublishedAt().plus(STALE_ON_DISCOVERY));
    }

    private List<Recalled> rank(List<SelectedReport> candidates, String matchText,
                                Int8Vector queryVector) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        double threshold = queryVector == null ? LEXICAL_MIN : SELECTION_MIN_COS;
        Map<Long, Recalled> bestPerFact = new LinkedHashMap<>();
        List<Recalled> ungrouped = new ArrayList<>();
        for (SelectedReport candidate : candidates) {
            double score = score(candidate, matchText, queryVector);
            if (score < threshold) {
                continue;
            }
            Recalled recalled = new Recalled(candidate, score,
                    candidate.bodyText() == null ? null
                            : HotspotReportFormat.slice(candidate.bodyText(), 10_000));
            if (candidate.factId() == null) {
                ungrouped.add(recalled);
            } else {
                Recalled previous = bestPerFact.get(candidate.factId());
                if (previous == null || score > previous.score()) {
                    bestPerFact.put(candidate.factId(), recalled);
                }
            }
        }
        List<Recalled> ranked = new ArrayList<>(bestPerFact.values());
        ranked.addAll(ungrouped);
        ranked.sort(Comparator.comparingDouble(Recalled::score).reversed());
        return ranked.stream().limit(TOP_REFERENCES).toList();
    }

    private static double score(SelectedReport candidate, String matchText, Int8Vector queryVector) {
        Int8Vector candidateVector = Int8VectorCodec.decode(candidate.vector());
        if (queryVector != null && candidateVector != null) {
            return Int8VectorCodec.dot(queryVector, candidateVector);
        }
        return HotspotReportFormat.lexicalSimilarity(matchText,
                HotspotReportFormat.reportText(candidate.title(), candidate.summary(),
                        candidate.originalTitle()));
    }

    private Int8Vector embed(String text) {
        HotspotEmbeddingPort.EmbeddingBatch batch = embeddingPort.embed(
                DEFAULT_EMBEDDING_MODEL, List.of(text));
        if (batch == null || !batch.isAvailable() || batch.getVectors() == null
                || batch.getVectors().isEmpty() || batch.getVectors().get(0) == null) {
            return null;
        }
        return Int8VectorCodec.decode(Int8VectorCodec.encode(batch.getVectors().get(0)));
    }

    private static boolean isReader(Analysis analysis, Source source, EditorialOverride override) {
        if (source == null || source.getParticipationMode() != ParticipationMode.EDITORIAL) {
            return false;
        }
        if (analysis == null || !Boolean.TRUE.equals(analysis.getSelected())) {
            return false;
        }
        if (override != null && override.getVisibility() != null
                && override.getVisibility() != Visibility.PUBLIC) {
            return false;
        }
        JSONObject fields = HotspotJson.object(override == null ? null : override.getFields());
        if (fields != null && fields.containsKey("selected")
                && !"true".equalsIgnoreCase(String.valueOf(fields.get("selected")))) {
            return false;
        }
        return true;
    }

    private static HotspotReportView view(Article article, Analysis analysis, Source source,
                                          String sourceText) {
        JSONObject output = analysis == null ? null : HotspotJson.payload(analysis.getOutput());
        JSONObject fact = output == null ? null : output.getJSONObject("fact");
        String title = firstNonBlank(analysis == null ? null : analysis.getTitleZh(), article.getTitle());
        String scope = output == null || output.getString("scope") == null
                ? "unknown" : output.getString("scope");
        HotspotReportView.Frame frame = fact == null ? null : new HotspotReportView.Frame(
                fact.getString("subject"), fact.getString("action"), fact.getString("object"),
                fact.getString("occurredAt"));
        return new HotspotReportView(
                title,
                source == null ? "" : source.getName(),
                source != null && source.getTier() == Tier.T1,
                article.getPublishedAt(),
                article.getPublicationTime() == null ? null : article.getPublicationTime().toString(),
                analysis == null ? null : analysis.getSummaryZh(),
                scope,
                conditions(fact),
                frame,
                sourceText);
    }

    /**
     * 已公开精选卡只带读者可见字段，没有事实要素，也只在深度比对时才附原文。
     */
    private static HotspotReportView view(SelectedReport report, String sourceText) {
        return new HotspotReportView(
                report.title(),
                report.source(),
                report.firstParty(),
                report.publishedAt(),
                report.publicationTime() == null ? null : report.publicationTime().toString(),
                report.summary(),
                report.scope(),
                report.conditions(),
                null,
                sourceText);
    }

    private static String conditions(JSONObject fact) {
        if (fact == null) {
            return null;
        }
        Object raw = fact.get("conditions");
        if (raw instanceof JSONArray array) {
            List<String> parts = new ArrayList<>();
            for (Object item : array) {
                if (item instanceof JSONObject row) {
                    String text = row.getString("text");
                    if (text != null && !text.isBlank()) {
                        parts.add(text.trim());
                    }
                } else if (item != null && !String.valueOf(item).isBlank()) {
                    parts.add(String.valueOf(item).trim());
                }
            }
            return parts.isEmpty() ? null : String.join("；", parts);
        }
        return raw == null ? null : String.valueOf(raw);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    public record Selection(boolean addsValue, String reason, Long receiptId) {
    }

    private record Recalled(SelectedReport report, double score, String bodyText) {
    }
}
