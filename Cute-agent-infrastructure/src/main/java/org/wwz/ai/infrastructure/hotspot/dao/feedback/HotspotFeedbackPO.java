package org.wwz.ai.infrastructure.hotspot.dao.feedback;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_interactions")
public class HotspotFeedbackPO {
    @TableId
    private Long id;
    private String content;
    private String email;
    private String pageUrl;
    private String surfaceId;
    private String kind;
    private String idea;
    private String screenshotKey;
    private String sourceHash;
    private String status;
    private String note;
    private LocalDateTime forwardedAt;
    private String forwardError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String interactionKind;
    private String targetKey;
}
