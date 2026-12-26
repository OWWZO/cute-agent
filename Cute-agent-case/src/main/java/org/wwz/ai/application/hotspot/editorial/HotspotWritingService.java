package org.wwz.ai.application.hotspot.editorial;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.selection.WordingGuard;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 分类结构化、中文标题摘要、推荐理由和措辞/反幻觉护栏。
 */
@Service
public class HotspotWritingService {

    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotWritingService(HotspotModelPort modelPort, HotspotIndustryPack industry) {
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public WritingResult write(Article article, boolean selected, int displayScore) {
        String material = material(article);
        List<Long> receipts = new ArrayList<>();
        List<String> promptVersions = new ArrayList<>();
        JSONObject structure;
        JSONObject copy;
        String model;
        if (selected || displayScore >= industry.getSelection().getUnderstandFloor()) {
            HotspotModelPort.ModelCompletion structureResult = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("structure:" + article.getId() + ":" + article.getRevision())
                            .purpose("structure_article")
                            .subject("article:" + article.getId() + "@" + article.getRevision())
                            .promptVersion(industry.promptVersion("structure"))
                            .systemPrompt(industry.renderPrompt("structure",
                                    industry.getStructurePromptVariables()))
                            .userPrompt(material)
                            .temperature(0.2)
                            .build());
            structure = HotspotJson.parseObject(structureResult.getContent());
            collect(receipts, structureResult.getReceiptId());
            promptVersions.add(industry.promptVersion("structure"));
            HotspotModelPort.ModelCompletion understandResult = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("understand:" + article.getId() + ":" + article.getRevision())
                            .purpose("understand_article")
                            .subject("article:" + article.getId() + "@" + article.getRevision())
                            .promptVersion(industry.promptVersion("understand"))
                            .systemPrompt(industry.renderPrompt("understand", Map.of()))
                            .userPrompt(material)
                            .temperature(0.2)
                            .build());
            copy = HotspotJson.parseObject(understandResult.getContent());
            collect(receipts, understandResult.getReceiptId());
            promptVersions.add(industry.promptVersion("understand"));
            model = understandResult.getModel();
        } else {
            HotspotModelPort.ModelCompletion result = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("summarize:" + article.getId() + ":" + article.getRevision())
                            .purpose("structure_summarize_article")
                            .subject("article:" + article.getId() + "@" + article.getRevision())
                            .promptVersion(industry.promptVersion("structure-summarize"))
                            .systemPrompt(industry.renderPrompt("structure-summarize",
                                    industry.getStructurePromptVariables()))
                            .userPrompt(material)
                            .temperature(0.2)
                            .build());
            copy = HotspotJson.parseObject(result.getContent());
            structure = copy;
            collect(receipts, result.getReceiptId());
            promptVersions.add(industry.promptVersion("structure-summarize"));
            model = result.getModel();
        }

        String fallbackTitle = article.getTitle() == null ? "" : article.getTitle();
        String titleZh = firstNonBlank(copy.getString("titleZh"), fallbackTitle);
        String fallbackSummary = firstNonBlank(article.getExcerpt(),
                HotspotJson.truncate(article.getBodyText(), 400));
        String summaryZh = firstNonBlank(copy.getString("summaryZh"), fallbackSummary);
        String reasonZh = blankToNull(copy.getString("editorialJudgment"));
        String corpus = firstNonBlank(article.getTitle(), "") + " "
                + firstNonBlank(article.getExcerpt(), "") + " "
                + firstNonBlank(article.getBodyText(), "");

        int beforeProblems = WordingGuard.problems(titleZh, summaryZh, reasonZh,
                industry.getWordingRules()).size();
        if (beforeProblems > 0) {
            String label = reasonZh == null ? "推荐理由" : "推荐理由";
            JSONObject payload = new JSONObject();
            payload.put("titleZh", titleZh);
            payload.put("summaryZh", summaryZh);
            payload.put("reasonZh", reasonZh);
            payload.put("problems", WordingGuard.problems(titleZh, summaryZh, reasonZh,
                    industry.getWordingRules()));
            HotspotModelPort.ModelCompletion mend = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("wording:" + article.getId() + ":" + article.getRevision())
                            .purpose("mend_wording")
                            .subject("article:" + article.getId() + "@" + article.getRevision())
                            .promptVersion(industry.promptVersion("mend-wording"))
                            .systemPrompt(industry.renderPrompt("mend-wording", Map.of("reasonLabel", label)))
                            .userPrompt(payload.toJSONString())
                            .temperature(0.1)
                            .build());
            collect(receipts, mend.getReceiptId());
            promptVersions.add(industry.promptVersion("mend-wording"));
            JSONObject rewritten = HotspotJson.parseObject(mend.getContent());
            String nextTitle = rewritten.getString("titleZh");
            String nextSummary = rewritten.getString("summaryZh");
            String nextReason = blankToNull(rewritten.getString("reasonZh"));
            int afterProblems = WordingGuard.problems(nextTitle, nextSummary, nextReason,
                    industry.getWordingRules()).size();
            if (WordingGuard.rewriteAccepted(titleZh, summaryZh, nextTitle, nextSummary,
                    beforeProblems, afterProblems)
                    && WordingGuard.numbersPreserved(titleZh + " " + summaryZh + " " + (reasonZh == null ? "" : reasonZh),
                    nextTitle + " " + nextSummary + " " + (nextReason == null ? "" : nextReason))) {
                titleZh = nextTitle.trim();
                summaryZh = nextSummary.trim();
                reasonZh = nextReason;
            }
        }
        titleZh = WordingGuard.guardTitle(titleZh, fallbackTitle, corpus, industry.getEntities());
        String guardedSummary = WordingGuard.guardSummary(summaryZh, corpus, industry.getEntities());
        summaryZh = guardedSummary != null ? guardedSummary : fallbackSummary;

        return WritingResult.builder()
                .category(blankToNull(structure.getString("category")))
                .tags(tags(structure.get("tags")))
                .subjects(subjects(structure.get("subjects")))
                .scope(blankToNull(structure.getString("scope")))
                .fact(structure.get("fact"))
                .titleZh(titleZh)
                .summaryZh(summaryZh)
                .reasonZh(reasonZh)
                .model(model)
                .promptVersion(String.join("+", promptVersions))
                .receiptIds(receipts)
                .output(copy)
                .build();
    }

    private static String material(Article article) {
        StringBuilder out = new StringBuilder();
        out.append("【标题】\n").append(firstNonBlank(article.getTitle(), ""));
        JSONObject post = article.getXPost() == null ? null : HotspotJson.payload(article.getXPost());
        if (post != null) {
            out.append("\n\n【正文】\n").append(firstNonBlank(post.getString("text"), ""));
            JSONObject quoted = post.getJSONObject("quoted");
            if (quoted != null && quoted.getString("text") != null) {
                out.append("\n\n【引用】\n").append(quoted.getString("text"));
            }
        } else {
            String body = firstNonBlank(article.getBodyText(), article.getExcerpt());
            if (body != null && !body.isBlank()) {
                out.append("\n\n【正文】\n").append(HotspotJson.truncate(body, 20_000));
            }
        }
        return out.toString();
    }

    private static List<String> tags(Object raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (raw instanceof JSONArray array) {
            for (Object value : array) {
                if (value != null && !String.valueOf(value).isBlank()) {
                    out.add(String.valueOf(value).trim());
                }
                if (out.size() >= 12) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    private static List<String> subjects(Object raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (raw instanceof JSONArray array) {
            for (Object value : array) {
                if (value != null && !String.valueOf(value).isBlank()) {
                    out.add(String.valueOf(value).trim().toLowerCase());
                }
                if (out.size() >= 6) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    private static void collect(List<Long> receipts, Long receiptId) {
        if (receiptId != null) {
            receipts.add(receiptId);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Value
    @Builder
    public static class WritingResult {
        String category;
        List<String> tags;
        List<String> subjects;
        String scope;
        Object fact;
        String titleZh;
        String summaryZh;
        String reasonZh;
        String model;
        String promptVersion;
        List<Long> receiptIds;
        Object output;
    }
}
