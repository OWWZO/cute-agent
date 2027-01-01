package org.wwz.ai.infrastructure.hotspot.dao.feedback;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_interaction_restrictions")
public class HotspotFeedbackBanPO {
    @TableId
    private String sourceHash;
    private String reason;
    private String createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime expiresAt;
}
