package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("hotspot_translation")
public class HotspotTranslationPO {
    private String articleId;
    private String lang;
    private Integer revision;
    private String title;
    private String bodyHtml;
    private String bodyText;
    private Boolean complete;
    private String origin;
}
