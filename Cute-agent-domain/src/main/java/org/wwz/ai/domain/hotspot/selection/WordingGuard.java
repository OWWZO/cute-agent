package org.wwz.ai.domain.hotspot.selection;

import org.wwz.ai.domain.hotspot.industry.TaxonomyEntity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 读者措辞与反幻觉护栏：只减少问题、不增数字、不引入输入里没有的主体。
 */
public final class WordingGuard {

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?%?");

    private WordingGuard() {
    }

    public static List<String> problems(String titleZh, String summaryZh, String reasonZh,
                                        List<WordingRule> rules) {
        List<String> out = new ArrayList<>();
        if (rules == null || rules.isEmpty()) {
            return out;
        }
        checkField("标题", titleZh, rules, out);
        checkField("摘要", summaryZh, rules, out);
        checkField("推荐理由", reasonZh, rules, out);
        return out;
    }

    private static void checkField(String label, String text, List<WordingRule> rules, List<String> out) {
        if (text == null || text.isBlank()) {
            return;
        }
        for (WordingRule rule : rules) {
            if (rule.getPattern() == null) {
                continue;
            }
            Matcher matcher = rule.getPattern().matcher(text);
            while (matcher.find()) {
                out.add(label + "用了“" + matcher.group() + "”：" + rule.getReplacement());
            }
        }
    }

    public static boolean numbersPreserved(String before, String after) {
        return extractNumbers(before).equals(extractNumbers(after));
    }

    public static List<String> extractNumbers(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            out.add(matcher.group());
        }
        return out;
    }

    public static boolean rewriteAccepted(String beforeTitle, String beforeSummary,
                                          String afterTitle, String afterSummary,
                                          int beforeProblems, int afterProblems) {
        return afterTitle != null && !afterTitle.isBlank()
                && afterSummary != null && !afterSummary.isBlank()
                && afterProblems < beforeProblems
                && numbersPreserved(beforeTitle + " " + beforeSummary,
                afterTitle + " " + afterSummary);
    }

    public static String guardTitle(String candidate, String fallback, String corpus,
                                    List<TaxonomyEntity> entities) {
        if (candidate == null || candidate.isBlank()) {
            return fallback;
        }
        return unsupportedEntities(candidate, corpus, entities).isEmpty() ? candidate.trim() : fallback;
    }

    public static String guardSummary(String candidate, String corpus,
                                      List<TaxonomyEntity> entities) {
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        return unsupportedEntities(candidate, corpus, entities).isEmpty() ? candidate.trim() : null;
    }

    public static List<String> unsupportedEntities(String text, String corpus,
                                                   List<TaxonomyEntity> entities) {
        if (text == null || text.isBlank() || entities == null || entities.isEmpty()) {
            return List.of();
        }
        String lowerCorpus = corpus == null ? "" : corpus.toLowerCase(Locale.ROOT);
        Set<String> out = new LinkedHashSet<>();
        for (TaxonomyEntity entity : entities) {
            boolean inText = false;
            boolean inCorpus = false;
            for (Pattern pattern : entity.getPatterns()) {
                if (pattern.matcher(text).find()) {
                    inText = true;
                }
                if (pattern.matcher(lowerCorpus).find()) {
                    inCorpus = true;
                }
            }
            if (inText && !inCorpus
                    && !lowerCorpus.contains(entity.getName().toLowerCase(Locale.ROOT))) {
                out.add(entity.getName());
            }
        }
        return List.copyOf(out);
    }
}
