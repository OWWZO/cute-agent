package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_publication", autoResultMap = true)
public class HotspotPublicationPO {
    @TableId
    private String articleId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long analysisId;
    private Integer revision;
    private String visibility;
    private Boolean eligible;
    private Boolean selected;
    private Boolean seat;
    private Boolean selectionCandidate;
    private String title;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String originalTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String summary;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String reason;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String category;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object tags;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal score;
    private String sourceId;
    private String channel;
    private Boolean firstParty;
    private String url;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime publishedAt;
    private LocalDateTime discoveredAt;
    private LocalDateTime timelineAt;
    private LocalDateTime sortAt;
    private Boolean backfill;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime selectedReadyAt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime visibleAfter;
    private String bodyMode;
    private Boolean suppressOriginal;
    @TableField(typeHandler = JsonValueTypeHandler.class, updateStrategy = FieldStrategy.ALWAYS)
    private Object strippedImages;
    private Boolean syndicate;
    private Boolean indexable;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime seoIndexedAt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime seoExcludedAt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long storyId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long factId;
    private String searchText;
    private LocalDateTime updatedAt;
}
