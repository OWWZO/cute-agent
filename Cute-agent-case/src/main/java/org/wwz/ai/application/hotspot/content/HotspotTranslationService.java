package org.wwz.ai.application.hotspot.content;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.content.ArticleIdentity;
import org.wwz.ai.domain.hotspot.content.HotspotTranslationRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.types.hotspot.enums.TranslationOrigin;
import org.wwz.ai.types.hotspot.enums.TranslationOutcome;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 翻译与修订绑定，最多尝试 3 次；引用帖按 tweetId + 文本 hash 共享译文。
 */
@Service
public class HotspotTranslationService {

    public static final int MAX_ATTEMPTS = 3;
    private static final Set<String> UNKNOWN_LANGUAGES = Set.of("und", "unknown", "other", "zxx");
    private static final List<String> BLOCK_TAGS = List.of(
            "p", "h2", "h3", "h4", "h5", "li", "blockquote", "figcaption", "td", "th", "dt", "dd", "caption");

    private final HotspotTranslationRepository repository;
    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotTranslationService(HotspotTranslationRepository repository,
                                     HotspotModelPort modelPort,
                                     HotspotIndustryPack industry) {
        this.repository = repository;
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public Result translate(Article article) {
        int revision = article.getRevision();
        var existing = repository.find(article.getId(), "zh", revision);
        if (existing.isPresent() && existing.get().complete()) {
            return new Result(existing.get().title(), existing.get().bodyHtml(), existing.get().bodyText(),
                    TranslationOutcome.TRANSLATED, revision, 0);
        }
        if (isChinese(article.getTitle() + " " + (article.getBodyText() == null ? "" : article.getBodyText()),
                article.getLanguage())) {
            repository.save(new HotspotTranslationRepository.TranslationRecord(
                    article.getId(), "zh", revision, article.getTitle(), article.getBodyHtml(),
                    article.getBodyText(), true, TranslationOrigin.SOURCE.value()));
            saveAttempt(article.getId(), revision, 0, TranslationOutcome.SKIPPED, "already-chinese");
            return new Result(article.getTitle(), article.getBodyHtml(), article.getBodyText(),
                    TranslationOutcome.SKIPPED, revision, 0);
        }
        var attemptRecord = repository.findAttempt(article.getId()).orElse(null);
        int attempts = attemptRecord != null && attemptRecord.revision() == revision
                ? attemptRecord.attempts() : 0;
        if (attempts >= MAX_ATTEMPTS) {
            return new Result(null, null, null, TranslationOutcome.FAILED, revision, attempts);
        }
        String bodyText = article.getBodyText() == null ? "" : article.getBodyText().trim();
        String bodyHtml = article.getBodyHtml();
        if (bodyText.isBlank() && (bodyHtml == null || bodyHtml.isBlank())) {
            saveAttempt(article.getId(), revision, attempts, TranslationOutcome.SKIPPED, "empty-body");
            return new Result(article.getTitle(), article.getBodyHtml(), null,
                    TranslationOutcome.SKIPPED, revision, attempts);
        }
        List<String> segments = new ArrayList<>();
        segments.add(article.getTitle() == null ? "" : article.getTitle());
        List<Element> blocks = new ArrayList<>();
        Document document = bodyHtml == null || bodyHtml.isBlank()
                ? null : Jsoup.parseBodyFragment(bodyHtml);
        if (document != null) {
            for (Element element : document.select(String.join(",", BLOCK_TAGS))) {
                boolean nestedBlock = element.children().stream()
                        .anyMatch(child -> BLOCK_TAGS.contains(child.tagName().toLowerCase()));
                if (nestedBlock) {
                    continue;
                }
                String text = element.text().trim();
                if (!text.isEmpty()) {
                    blocks.add(element);
                    segments.add(text);
                    if (segments.size() >= 40) {
                        break;
                    }
                }
            }
        }
        if (segments.size() == 1) {
            for (String paragraph : bodyText.split("\\n\\s*\\n|\\R")) {
                if (!paragraph.isBlank()) {
                    segments.add(paragraph.trim());
                    if (segments.size() >= 40) {
                        break;
                    }
                }
            }
        }
        attempts++;
        try {
            JSONObject input = new JSONObject();
            input.put("segments", segments);
            String promptName = attempts > 1 ? "translate-body-retry" : "translate-body";
            String promptVersion = industry.promptVersion(promptName);
            HotspotModelPort.ModelCompletion completion = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("translate:" + article.getId() + ":" + revision + ":" + attempts)
                            .purpose("translate_body")
                            .subject("article:" + article.getId() + "@" + revision)
                            .promptVersion(promptVersion)
                            .systemPrompt(industry.renderPrompt(promptName, Map.of()))
                            .userPrompt(input.toJSONString())
                            .temperature(0.2)
                            .build());
            JSONObject parsed = HotspotJson.parseObject(completion.getContent());
            JSONArray translated = parsed == null ? null : parsed.getJSONArray("t");
            if (translated == null || translated.size() != segments.size()) {
                throw new IllegalStateException("translation segment count mismatch");
            }
            String titleZh = translated.getString(0);
            String translatedBodyText;
            String translatedBodyHtml;
            if (!blocks.isEmpty() && document != null) {
                for (int i = 0; i < blocks.size(); i++) {
                    blocks.get(i).text(translated.getString(i + 1));
                }
                translatedBodyHtml = document.body().html();
                translatedBodyText = Jsoup.parse(translatedBodyHtml).text();
            } else {
                List<String> parts = new ArrayList<>();
                for (int i = 1; i < translated.size(); i++) {
                    parts.add(translated.getString(i));
                }
                translatedBodyText = String.join("\n\n", parts);
                translatedBodyHtml = "<p>" + org.jsoup.nodes.Entities.escape(translatedBodyText)
                        .replace("\n\n", "</p><p>") + "</p>";
            }
            boolean complete = segments.size() < 40;
            repository.save(new HotspotTranslationRepository.TranslationRecord(
                    article.getId(), "zh", revision, titleZh, translatedBodyHtml, translatedBodyText,
                    complete, TranslationOrigin.MODEL.value()));
            saveAttempt(article.getId(), revision, attempts,
                    complete ? TranslationOutcome.TRANSLATED : TranslationOutcome.PARTIAL,
                    complete ? null : "truncated");
            return new Result(titleZh, translatedBodyHtml, translatedBodyText,
                    complete ? TranslationOutcome.TRANSLATED : TranslationOutcome.PARTIAL,
                    revision, attempts);
        } catch (RuntimeException e) {
            saveAttempt(article.getId(), revision, attempts, TranslationOutcome.FAILED,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return new Result(null, null, null, TranslationOutcome.FAILED, revision, attempts);
        }
    }

    public String translateQuote(String tweetId, String text) {
        if (tweetId == null || tweetId.isBlank() || text == null || text.isBlank()
                || isChinese(text, null)) {
            return text;
        }
        String hash = ArticleIdentity.contentHash(text, "", "");
        var existing = repository.findQuote(tweetId);
        if (existing.isPresent() && hash.equals(existing.get().textHash())) {
            return existing.get().textZh();
        }
        String zh = translateQuoteText(tweetId, text, hash);
        if (zh == null) {
            return text;
        }
        repository.saveQuote(new HotspotTranslationRepository.QuoteTranslationRecord(
                tweetId, hash, zh, TranslationOrigin.MODEL.value()));
        return zh;
    }

    /**
     * 翻译最近精选 X 帖子引用的原帖：原帖本身已翻译时直接复用，否则调用模型。
     */
    public int translatePendingQuotes(Instant now, int limit) {
        List<HotspotTranslationRepository.QuotedPost> rows = repository.listQuotesNeedingTranslation(
                now.minus(Duration.ofDays(3)), limit);
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        int stored = 0;
        for (HotspotTranslationRepository.QuotedPost row : rows) {
            if (stored >= limit) {
                break;
            }
            String text = row.text();
            if (!quoteTranslatable(text)) {
                continue;
            }
            String hash = ArticleIdentity.contentHash(text, "", "");
            if (hash.equals(row.textHash())) {
                continue;
            }
            String zh = row.ownZh();
            String origin = "reused";
            if (zh == null || zh.isBlank()) {
                origin = TranslationOrigin.MODEL.value();
                zh = translateQuoteText(row.tweetId(), text, hash);
            }
            if (zh == null || zh.isBlank()) {
                continue;
            }
            repository.saveQuote(new HotspotTranslationRepository.QuoteTranslationRecord(
                    row.tweetId(), hash, zh.trim(), origin));
            stored++;
        }
        return stored;
    }

    private String translateQuoteText(String tweetId, String text, String hash) {
        try {
            HotspotModelPort.ModelCompletion completion = modelPort.complete(
                    HotspotModelPort.ModelRequest.builder()
                            .logicalKey("quote-translate:" + tweetId + ":" + hash.substring(0, 16))
                            .purpose("translate_post")
                            .subject("tweet:" + tweetId)
                            .promptVersion(industry.promptVersion("translate-post"))
                            .systemPrompt(industry.renderPrompt("translate-post", Map.of()))
                            .userPrompt(text)
                            .temperature(0.2)
                            .build());
            JSONObject parsed = HotspotJson.parseObject(completion.getContent());
            JSONArray array = parsed == null ? null : parsed.getJSONArray("t");
            if (array == null || array.isEmpty()) {
                return null;
            }
            String zh = array.getString(0);
            return zh == null || zh.isBlank() ? null : zh.trim();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean quoteTranslatable(String text) {
        if (text == null) {
            return false;
        }
        String words = text.replaceAll("https?://\\S+", " ").replaceAll("\\s+", " ").trim();
        if (words.length() < 10) {
            return false;
        }
        int letters = 0;
        for (int offset = 0; offset < words.length(); ) {
            int cp = words.codePointAt(offset);
            offset += Character.charCount(cp);
            if (Character.isLetter(cp)) {
                letters++;
            }
        }
        return letters >= 2 && !isChinese(words, null);
    }

    private void saveAttempt(String articleId, int revision, int attempts,
                             TranslationOutcome outcome, String reason) {
        repository.saveAttempt(new HotspotTranslationRepository.AttemptRecord(
                articleId, revision, attempts, outcome.value(), reason, Instant.now()));
    }

    private static boolean isChinese(String text, String language) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String declared = language == null ? null : language.trim().toLowerCase(Locale.ROOT)
                .split("[-_]")[0];
        if ("zh".equals(declared)) {
            return true;
        }
        if (declared != null && !declared.isBlank() && !UNKNOWN_LANGUAGES.contains(declared)) {
            return false;
        }
        int letters = 0;
        int han = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) {
                return false;
            }
            if (Character.isLetter(codePoint)) {
                letters++;
            }
            if (script == Character.UnicodeScript.HAN) {
                han++;
            }
        }
        return han > 0 && (letters < 200 || (double) han / letters >= 0.1d);
    }

    public record Result(String titleZh, String bodyHtml, String bodyText,
                         TranslationOutcome outcome, int revision, int attempts) {
    }
}
