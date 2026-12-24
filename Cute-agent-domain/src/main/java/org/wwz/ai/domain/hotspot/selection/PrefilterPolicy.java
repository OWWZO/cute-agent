package org.wwz.ai.domain.hotspot.selection;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.types.hotspot.enums.Relevance;

/**
 * 预筛只做宽召回相关性判断：只有明确 BLOCK 才阻止；缺正文的原帖 BLOCK 降为 UNKNOWN。
 */
public final class PrefilterPolicy {

    public record Decision(Relevance relevance, String reason) {
    }

    private PrefilterPolicy() {
    }

    public static boolean hasMaterial(Article article) {
        if (article == null) {
            return false;
        }
        if (notBlank(article.getBodyText()) || notBlank(article.getExcerpt())) {
            return true;
        }
        return xPostHasText(article.getXPost());
    }

    public static boolean xPostHasText(Object xPost) {
        if (xPost == null) {
            return false;
        }
        JSONObject post = xPost instanceof JSONObject json ? json
                : JSON.parseObject(JSON.toJSONString(xPost));
        if (post == null) {
            return false;
        }
        if (notBlank(post.getString("text"))) {
            return true;
        }
        JSONObject quoted = post.getJSONObject("quoted");
        return quoted != null && notBlank(quoted.getString("text"));
    }

    public static Decision interpret(Relevance proposed, boolean originalPost, boolean hasMaterial) {
        if (proposed == null) {
            return new Decision(Relevance.UNKNOWN, "missing_label");
        }
        if (proposed == Relevance.BLOCK && originalPost && !hasMaterial) {
            return new Decision(Relevance.UNKNOWN, "original_post_without_body");
        }
        return new Decision(proposed, switch (proposed) {
            case PASS -> "relevant";
            case BLOCK -> "excluded";
            case UNKNOWN -> "needs_material";
        });
    }

    public static boolean blocks(Decision decision) {
        return decision != null && decision.relevance() == Relevance.BLOCK;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
