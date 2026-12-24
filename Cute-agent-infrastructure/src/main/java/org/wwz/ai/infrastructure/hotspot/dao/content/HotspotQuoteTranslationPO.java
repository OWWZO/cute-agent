package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_quote_translation")
public class HotspotQuoteTranslationPO {
    @TableId
    private String tweetId;
    private String textHash;
    private String textZh;
    private String origin;
    private LocalDateTime createdAt;
}
