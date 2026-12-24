package org.wwz.ai.application.hotspot.editorial;

import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.selection.PrefilterPolicy;
import org.wwz.ai.domain.hotspot.selection.ScoringPolicy;
import org.wwz.ai.types.hotspot.enums.Relevance;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 预筛与两次独立评分；只有第一次落在门槛 ±12 时才执行第二票。
 */
@Service
public class HotspotScoringService {

    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotScoringService(HotspotModelPort modelPort, HotspotIndustryPack industry) {
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public PrefilterResult prefilter(Article article) {
        String user = material(article);
        HotspotModelPort.ModelCompletion completion = modelPort.complete(
                HotspotModelPort.ModelRequest.builder()
                        .logicalKey("prefilter:" + article.getId() + ":" + article.getRevision())
                        .purpose("prefilter_article")
                        .subject("article:" + article.getId() + "@" + article.getRevision())
                        .promptVersion(industry.promptVersion("prefilter"))
                        .systemPrompt(industry.renderPrompt("prefilter", Map.of()))
                        .userPrompt(user)
                        .temperature(0.0)
                        .build());
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        Relevance proposed = parseRelevance(parsed.getString("label"));
        boolean originalPost = article.getXPost() != null;
        boolean hasMaterial = PrefilterPolicy.hasMaterial(article);
        PrefilterPolicy.Decision decision = PrefilterPolicy.interpret(proposed, originalPost, hasMaterial);
        return PrefilterResult.builder()
                .relevance(decision.relevance())
                .reason(decision.reason())
                .model(completion.getModel())
                .receiptId(completion.getReceiptId())
                .build();
    }

    public ScoreResult score(Article article, Source source, Relevance relevance) {
        Integer threshold = ScoringPolicy.threshold(source, industry.getSelection());
        if (threshold == null) {
            return null;
        }
        String input = scoreInput(article);
        String systemPrompt = industry.renderPrompt("selection-score", Map.of());
        String promptVersion = industry.promptVersion("selection-score");
        List<Integer> values = new ArrayList<>();
        List<Long> receipts = new ArrayList<>();
        String model = null;
        for (int vote = 1; vote <= ScoringPolicy.SCORE_CALLS; vote++) {
            HotspotModelPort.ModelCompletion completion = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("score:" + article.getId() + ":" + article.getRevision() + ":" + vote)
                            .purpose("score_article")
                            .subject("article:" + article.getId() + "@" + article.getRevision())
                            .promptVersion(promptVersion)
                            .systemPrompt(systemPrompt)
                            .userPrompt(input)
                            .temperature(0.2)
                            .build());
            model = completion.getModel();
            if (completion.getReceiptId() != null) {
                receipts.add(completion.getReceiptId());
            }
            values.add(scoreOf(completion.getContent()));
            if (vote == 1 && !ScoringPolicy.needsSecondVote(values.get(0), threshold)) {
                break;
            }
        }
        int first = values.get(0);
        Integer second = values.size() > 1 ? values.get(1) : null;
        int display = ScoringPolicy.displayScore(first, second);
        boolean selected = ScoringPolicy.selected(first, second, threshold, relevance);
        return ScoreResult.builder()
                .model(model)
                .threshold(threshold)
                .firstScore(first)
                .secondScore(second)
                .displayScore(display)
                .selected(selected)
                .receiptIds(receipts)
                .build();
    }

    private static String material(Article article) {
        StringBuilder out = new StringBuilder();
        out.append("【标题】\n").append(article.getTitle() == null ? "" : article.getTitle());
        JSONObject post = article.getXPost() == null ? null : HotspotJson.payload(article.getXPost());
        if (post != null) {
            out.append("\n\n【正文】\n").append(post.getString("text"));
            JSONObject quoted = post.getJSONObject("quoted");
            if (quoted != null && quoted.getString("text") != null) {
                out.append("\n\n【引用】\n").append(quoted.getString("text"));
            }
        } else {
            String body = article.getBodyText() != null && !article.getBodyText().isBlank()
                    ? article.getBodyText() : article.getExcerpt();
            if (body != null && !body.isBlank()) {
                out.append("\n\n【正文】\n").append(HotspotJson.truncate(body, 20_000));
            }
        }
        return out.toString();
    }

    private static String scoreInput(Article article) {
        return material(article) + "\n\n请按系统规则评分，只输出 attentionScore。";
    }

    private static Relevance parseRelevance(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toUpperCase()) {
            case "PASS" -> Relevance.PASS;
            case "BLOCK" -> Relevance.BLOCK;
            default -> Relevance.UNKNOWN;
        };
    }

    private static int scoreOf(String content) {
        JSONObject parsed = HotspotJson.parseObject(content);
        Object value = parsed == null ? null : parsed.get("attentionScore");
        if (value instanceof Number number) {
            return Math.max(0, Math.min(100, number.intValue()));
        }
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(String.valueOf(value))));
        } catch (RuntimeException e) {
            throw new IllegalStateException("invalid attentionScore: " + value);
        }
    }

    @Value
    @Builder
    public static class PrefilterResult {
        Relevance relevance;
        String reason;
        String model;
        Long receiptId;
    }

    @Value
    @Builder
    public static class ScoreResult {
        String model;
        Integer threshold;
        int firstScore;
        Integer secondScore;
        int displayScore;
        boolean selected;
        List<Long> receiptIds;
    }
}
