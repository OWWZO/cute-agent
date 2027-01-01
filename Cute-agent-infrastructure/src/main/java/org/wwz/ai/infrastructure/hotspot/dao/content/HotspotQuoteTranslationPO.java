package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_content_variants")
public class HotspotQuoteTranslationPO {
    private String sourceKind;
    private String sourceKey;
    private String locale;
    private String variantKind = "quote_translation";
    private String variantText;
    @TableId
    private String tweetId;
    private String textHash;
    private String textZh;
    private String origin;
    private LocalDateTime createdAt;
}
