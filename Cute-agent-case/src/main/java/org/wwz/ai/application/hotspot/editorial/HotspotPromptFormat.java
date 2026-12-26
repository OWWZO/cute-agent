package org.wwz.ai.application.hotspot.editorial;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.industry.TaxonomyEntity;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 与 AIHOT 对齐的分析/写作输入格式，避免提示词输入差异导致模型判断漂移。
 */
public final class HotspotPromptFormat {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BEIJING_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(BEIJING);
    private static final DateTimeFormatter BEIJING_TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(BEIJING);
    private static final DateTimeFormatter SCORE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final Pattern X_ARTICLE_LINK = Pattern.compile(
            "https?://(?:www\\.)?(?:x|twitter)\\.com/i/article/\\d+", Pattern.CASE_INSENSITIVE);
    private static final int MAX_BODY_CHARS = 12_000;
    private static final int MAX_BODY_HEAD_CHARS = 9_000;
    private static final int MAX_BODY_TAIL_CHARS = 3_000;

    private HotspotPromptFormat() {
    }

    public static String prefilterUser(Article article, Source source) {
        return JSON.toJSONString(renderContext(article, source, false));
    }

    public static String buildScoreInput(Article article) {
        String title = trim(article.getTitle());
        String body;
        JSONObject post = HotspotJson.object(article.getXPost());
        if (post != null) {
            StringBuilder postText = new StringBuilder(trim(post.getString("text")));
            JSONObject quoted = HotspotJson.object(post.get("quoted"));
            if (quoted != null && present(quoted.getString("text"))) {
                String handle = trim(quoted.getString("handle"));
                postText.append("\n\n[引用 ")
                        .append(handle.isEmpty() ? "原推文" : "@" + handle)
                        .append("]：")
                        .append(quoted.getString("text"));
            }
            body = postText.toString().trim();
        } else {
            body = present(article.getBodyText()) ? article.getBodyText().trim()
                    : present(article.getExcerpt()) ? article.getExcerpt().trim() : "";
        }
        if (body.isEmpty()) {
            body = title;
        }
        String published = article.getPublishedAt() == null
                ? "未知（收录时间不代表发布时间）"
                : article.getPublicationTime() == null || article.getPublicationTime().contains("T")
                ? scoreInputTime(article.getPublishedAt())
                : describePublicationTime(article.getPublishedAt(), article.getPublicationTime());
        return "请按系统规则评估以下单篇材料所代表的事件。只输出 attentionScore。\n\n"
                + "【发布时间（北京时间）】\n" + published + "\n\n"
                + "【标题】\n" + title + "\n\n"
                + "【完整正文】\n" + truncateBodyHeadTail(body);
    }

    public static String buildMaterial(Article article, Source source) {
        List<String> lines = new ArrayList<>();
        lines.add("<source>");
        lines.add("名称：" + (source == null ? "（未注明）" : nvl(source.getName())));
        lines.add("类型：" + kindLabel(source) + "；分级：" + tierLabel(source)
                + "；一手来源：" + (source != null && source.getOwnerEntityId() != null ? "是" : "否"));
        lines.add("</source>");
        lines.add("<material>");
        if (article.getPublishedAt() != null) {
            lines.add("发布时间：" + describePublicationTime(article.getPublishedAt(), article.getPublicationTime()));
        }
        if (present(article.getAuthor())) {
            lines.add("作者：" + article.getAuthor());
        }
        JSONObject post = HotspotJson.object(article.getXPost());
        if (post != null) {
            lines.add("作者：" + nvl(post.getString("authorName")) + " (@" + nvl(post.getString("handle")) + ")");
            lines.add("帖子：\n" + truncateBodyHeadTail(firstPresent(post.getString("text"), article.getTitle())));
            JSONObject quoted = HotspotJson.object(post.get("quoted"));
            if (quoted != null && present(quoted.getString("text"))) {
                lines.add("引用的帖子（@" + nvl(quoted.getString("handle")) + "）：\n"
                        + truncateBodyHeadTail(quoted.getString("text")));
            }
        } else {
            lines.add("标题：" + HotspotJson.collapse(article.getTitle()));
            String original = firstPresent(article.getBodyText(), article.getExcerpt(), "");
            lines.add(original.isEmpty() ? "正文：（无）" : "正文：\n" + truncateBodyHeadTail(original));
        }
        lines.add("原文链接：" + nvl(article.getUrl()));
        lines.add("</material>");
        return String.join("\n", lines);
    }

    public static String understandUser(Article article, Source source) {
        return "请按系统规则理解以下单篇材料，一次返回全部六个字段。\n\n"
                + renderContext(article, source, true);
    }

    public static String buildWritingDirectives(Article article, Source source,
                                                HotspotIndustryPack industry) {
        boolean isX = article.getXPost() != null
                || (source != null && source.getKind() == SourceKind.X_SEARCH);
        String main = isX ? firstNonBlank(xPostText(article), article.getTitle()) : "";
        String mode = !isX ? "article" : isShortTweet(main) ? "short_post" : "long_post";
        List<String> lines = new ArrayList<>();
        lines.add("<writing>");
        lines.add("【文案模式】" + mode);
        if ("article".equals(mode)) {
            String publishedDate = article.getPublicationTime() != null
                    && article.getPublicationTime().length() == 10
                    ? article.getPublicationTime() : beijingDate(article.getPublishedAt());
            String discoveredDate = article.getDiscoveredAt() == null
                    ? null : beijingDate(article.getDiscoveredAt());
            lines.add("【时间锚点】原文发布日期：" + publishedDate
                    + (discoveredDate == null ? "" : "；收录日期：" + discoveredDate)
                    + "（仅供理解时序，不要把相对时间换算成年份写进摘要）");
        }
        lines.add(identityPrompt(article, source, industry));
        lines.add("</writing>");
        return String.join("\n", lines);
    }

    public static String renderContext(Article article, Source source, boolean annotateQuoted) {
        List<String> lines = new ArrayList<>();
        lines.add("【来源】" + (source == null ? "（未注明）" : nvl(source.getName()))
                + "（" + kindValue(source) + "，tier=" + tierLabel(source) + "）");
        List<String> tags = source == null ? List.of() : HotspotJson.stringList(source.getTags());
        if (!tags.isEmpty()) {
            lines.add("【来源标签】" + String.join(", ", tags));
        }
        JSONObject post = HotspotJson.object(article.getXPost());
        String name = post == null ? article.getAuthor() : firstNonBlank(post.getString("authorName"), article.getAuthor());
        String handle = post == null ? null : post.getString("handle");
        if (present(name) || present(handle)) {
            List<String> author = new ArrayList<>();
            if (present(name)) {
                author.add(name);
            }
            if (present(handle)) {
                author.add("@" + handle);
            }
            lines.add("【作者】" + String.join(" · ", author));
        }
        if (article.getPublishedAt() != null) {
            lines.add("【发布时间】" + describePublicationTime(article.getPublishedAt(), article.getPublicationTime()));
        }
        int images = 0;
        int videos = 0;
        JSONArray media = media(post, article.getMedia());
        for (int i = 0; i < media.size(); i++) {
            JSONObject item = media.getJSONObject(i);
            if (item == null) {
                continue;
            }
            if ("image".equalsIgnoreCase(item.getString("kind"))) {
                images++;
            } else if ("video".equalsIgnoreCase(item.getString("kind"))) {
                videos++;
            }
        }
        List<String> mediaParts = new ArrayList<>();
        if (images > 0) {
            mediaParts.add(images + " 张图");
        }
        if (videos > 0) {
            mediaParts.add(videos + " 个视频");
        }
        if (post != null && article.getBodyStatus() != BodyStatus.OK
                && onlyXArticleLink(post.getString("text"))) {
            mediaParts.add("含 X 长文链接（正文未抓到）");
        }
        if (!mediaParts.isEmpty()) {
            lines.add("【媒体】" + String.join(" · ", mediaParts));
        }
        lines.add("【原文链接】" + nvl(article.getUrl()));
        lines.add("【标题】" + nvl(article.getTitle()));
        JSONObject quoted = post == null ? null : HotspotJson.object(post.get("quoted"));
        if (quoted != null && present(quoted.getString("text"))) {
            String label = present(quoted.getString("handle")) ? "@" + quoted.getString("handle") : "原推";
            String quotedBody = truncateBodyHeadTail(quoted.getString("text"));
            if (annotateQuoted) {
                lines.add("【引用 " + label + "】（以下是作者转发/引用的**他人**内容，不是作者本人的产出）");
                lines.add(quotedBody);
            } else {
                lines.add("【引用 " + label + "】" + quotedBody);
            }
        }
        lines.add("");
        lines.add(annotateQuoted && quoted != null && present(quoted.getString("text"))
                ? "【正文（作者自己的内容）】" : "【正文】");
        String body = post == null
                ? firstPresent(article.getBodyText(), article.getExcerpt(), "(无正文)")
                : firstPresent(post.getString("text"), article.getTitle(), "");
        lines.add(truncateBodyHeadTail(body));
        lines.add("");
        lines.add("【材料质量】" + materialQuality(article, source, post));
        return String.join("\n", lines);
    }

    private static String materialQuality(Article article, Source source, JSONObject post) {
        if (post != null) {
            return "完整正文（来自 RSS / API 自带的 content 字段）";
        }
        if (present(article.getBodyText())) {
            return sourceFetchesBody(source)
                    ? "完整正文（抓自原始网页）" : "完整正文（来自 RSS / API 自带的 content 字段）";
        }
        if (present(article.getExcerpt())) {
            return "仅摘要（feed 未提供完整正文）";
        }
        if (article.getBodyStatus() == BodyStatus.UNCONFIRMED) {
            return "抓取失败，仅标题可用";
        }
        return "无有效文本";
    }

    private static boolean sourceFetchesBody(Source source) {
        if (source == null) {
            return false;
        }
        JSONObject config = HotspotJson.object(source.getConfig());
        return config != null && (Boolean.TRUE.equals(config.get("fetchPublicContent"))
                || truthy(config.get("detail")) || source.getKind() == SourceKind.WEB_LIST);
    }

    private static boolean truthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text) {
            return !text.isBlank();
        }
        if (value instanceof java.util.Collection<?> collection) {
            return !collection.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return true;
    }

    private static String identityPrompt(Article article, Source source, HotspotIndustryPack industry) {
        List<String> facts = new ArrayList<>();
        String publisher = publisherEntity(article.getUrl(), industry);
        String owner = entityName(source == null ? null : source.getOwnerEntityId(), industry);
        if (publisher != null) {
            facts.add("文档发布域主体=" + publisher);
        }
        if (owner != null) {
            facts.add("来源账号主体=" + owner);
        }
        String value = facts.isEmpty() ? "未识别到明确发布主体" : String.join("；", facts);
        return industry == null ? "" : industry.renderPrompt("identity-context", Map.of("facts", value));
    }

    private static String publisherEntity(String url, HotspotIndustryPack industry) {
        if (industry == null || url == null || url.isBlank()) {
            return null;
        }
        try {
            String host = java.net.URI.create(url).getHost();
            if (host == null) {
                return null;
            }
            String lower = host.toLowerCase();
            for (TaxonomyEntity entity : industry.getEntities()) {
                String id = entity.getId() == null ? "" : entity.getId().toLowerCase();
                String name = entity.getName() == null ? "" : entity.getName().toLowerCase().replaceAll("\\s+", "");
                if ((!id.isEmpty() && (lower.equals(id + ".com") || lower.endsWith("." + id + ".com")))
                        || (!name.isEmpty() && (lower.equals(name + ".com") || lower.endsWith("." + name + ".com")))) {
                    return entity.getName() == null ? entity.getId() : entity.getName();
                }
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static String entityName(String id, HotspotIndustryPack industry) {
        if (industry == null || id == null || id.isBlank()) {
            return null;
        }
        for (TaxonomyEntity entity : industry.getEntities()) {
            if (id.equalsIgnoreCase(entity.getId())) {
                return entity.getName() == null ? entity.getId() : entity.getName();
            }
        }
        return id;
    }

    private static JSONArray media(JSONObject post, Object raw) {
        Object value = post != null && post.get("media") != null ? post.get("media") : raw;
        if (value == null) {
            return new JSONArray();
        }
        if (value instanceof JSONArray array) {
            return array;
        }
        try {
            JSONArray array = JSON.parseArray(JSON.toJSONString(value));
            return array == null ? new JSONArray() : array;
        } catch (RuntimeException ignored) {
            return new JSONArray();
        }
    }

    private static boolean onlyXArticleLink(String text) {
        if (text == null) {
            return false;
        }
        if (!X_ARTICLE_LINK.matcher(text).find()) {
            return false;
        }
        String remaining = X_ARTICLE_LINK.matcher(text).replaceAll("").trim();
        return remaining.length() < 30;
    }

    private static boolean isShortTweet(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        long cjk = text.codePoints().filter(cp -> cp >= 0x4e00 && cp <= 0x9fff).count();
        return text.length() < (cjk > text.length() * 0.3 ? 100 : 500);
    }

    private static String xPostText(Article article) {
        JSONObject post = HotspotJson.object(article.getXPost());
        return post == null ? null : post.getString("text");
    }

    private static String scoreInputTime(Instant at) {
        ZonedDateTime bj = at.atZone(BEIJING);
        String base = bj.format(SCORE_TIME);
        int millis = bj.getNano() / 1_000_000;
        return base + (millis == 0 ? "" : String.format(".%03d", millis)) + "+08:00";
    }

    private static String truncateBodyHeadTail(String value) {
        if (value == null) {
            return "";
        }
        if (value.length() <= MAX_BODY_CHARS) {
            return value;
        }
        int[] cps = value.codePoints().toArray();
        if (cps.length <= MAX_BODY_CHARS) {
            return value;
        }
        int head = Math.min(MAX_BODY_HEAD_CHARS, MAX_BODY_CHARS);
        int tail = Math.min(MAX_BODY_TAIL_CHARS, MAX_BODY_CHARS - head);
        int omitted = cps.length - head - tail;
        String headText = new String(cps, 0, head);
        if (tail == 0) {
            return headText + "\n【原文共 " + cps.length + " 字符，后文省略 " + omitted + " 字符】";
        }
        String tailText = new String(cps, cps.length - tail, tail);
        return headText + "\n\n【原文共 " + cps.length + " 字符，此处省略中段 " + omitted
                + " 字符，以下为文末摘录】\n\n" + tailText;
    }

    private static String describePublicationTime(Instant at, String source) {
        if (at == null) {
            return "未知";
        }
        if (!present(source)) {
            return BEIJING_DATE.format(at) + " " + BEIJING_TIME.format(at) + "（历史记录，原始精度未知）";
        }
        if (source.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return source + "（原文仅有日期，时刻未知）";
        }
        return BEIJING_DATE.format(at) + " " + BEIJING_TIME.format(at) + "（北京时间）";
    }

    private static String beijingDate(Instant at) {
        return at == null ? "未注明" : BEIJING_DATE.format(at);
    }

    private static String kindLabel(Source source) {
        if (source == null || source.getKind() == null) {
            return "未注明";
        }
        return switch (source.getKind()) {
            case RSS -> "RSS";
            case WEB_LIST -> "网页";
            case JSON_LIST -> "网页接口";
            case X_SEARCH -> "X 帖子";
            case MP_ACCOUNT -> "微信公众号";
            case EXTERNAL -> "外部上报";
        };
    }

    private static String kindValue(Source source) {
        return source == null || source.getKind() == null ? "未注明" : source.getKind().value();
    }

    private static String tierLabel(Source source) {
        return source == null || source.getTier() == null ? "未分级" : source.getTier().value();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (present(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private static String firstPresent(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return "";
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
