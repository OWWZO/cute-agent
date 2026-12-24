package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_translation_attempt")
public class HotspotTranslationAttemptPO {
    @TableId
    private String articleId;
    private Integer revision;
    private Integer attempts;
    private String outcome;
    private String reason;
    private LocalDateTime updatedAt;
}
