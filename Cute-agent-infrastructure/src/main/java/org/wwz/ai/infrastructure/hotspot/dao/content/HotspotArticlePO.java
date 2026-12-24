package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_article", autoResultMap = true)
public class HotspotArticlePO {
    @TableId
    private String id;
    private String sourceId;
    private String identityKey;
    private String url;
    private String title;
    private String author;
    private String language;
    private LocalDateTime publishedAt;
    private LocalDateTime publishedAtClaim;
    private LocalDateTime publicationTime;
    private LocalDateTime discoveredAt;
    private LocalDateTime sourceUpdatedAt;
    private LocalDateTime timelineAt;
    private Boolean backfill;
    private String backfillReason;
    private Integer revision;
    private String contentHash;
    private String excerpt;
    private String bodyText;
    private String bodyHtml;
    private String bodyStatus;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object media;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object xPost;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object xArticle;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object raw;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object cover;
    private LocalDateTime groupedAt;
    private String processingState;
    private String processingError;
    private LocalDateTime processingQueuedAt;
    private Integer processingAttempts;
    private LocalDateTime processingRetryAt;
    private String processingAttemptTag;
    private String groupingStatus;
    private Long groupingReceiptId;
    private String groupingError;
    private Boolean selectionAddsValue;
    private String selectionValueReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
