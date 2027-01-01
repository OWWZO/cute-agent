package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("feed_content_variants")
public class HotspotTranslationPO {
    private String sourceKind;
    private String sourceKey;
    private String locale;
    private String variantKind = "translation";
    private String variantText;
    private String articleId;
    private String lang;
    private Integer revision;
    private String title;
    private String bodyHtml;
    private String bodyText;
    private Boolean complete;
    private String origin;
}
