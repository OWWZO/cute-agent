package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_publication", autoResultMap = true)
public class HotspotPublicationPO {
    @TableId
    private String articleId;
    private Long analysisId;
    private Integer revision;
    private String visibility;
    private Boolean eligible;
    private Boolean selected;
    private Boolean seat;
    private Boolean selectionCandidate;
    private String title;
    private String originalTitle;
    private String summary;
    private String reason;
    private String category;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object tags;
    private BigDecimal score;
    private String sourceId;
    private String channel;
    private Boolean firstParty;
    private String url;
    private LocalDateTime publishedAt;
    private LocalDateTime discoveredAt;
    private LocalDateTime timelineAt;
    private LocalDateTime sortAt;
    private Boolean backfill;
    private LocalDateTime selectedReadyAt;
    private LocalDateTime visibleAfter;
    private String bodyMode;
    private Boolean suppressOriginal;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object strippedImages;
    private Boolean syndicate;
    private Boolean indexable;
    private LocalDateTime seoIndexedAt;
    private LocalDateTime seoExcludedAt;
    private Long storyId;
    private Long factId;
    private String searchText;
    private LocalDateTime updatedAt;
}
