package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("feed_surface_state")
public class HotspotSelectedStatePO {
    private String surfaceKey = "hotspot_selected";
    private String itemKey;
    @TableId
    private String articleId;

    public void setArticleId(String articleId) {
        this.articleId = articleId;
        this.itemKey = articleId;
    }
    private Boolean inSet;
    private String payloadHash;
    private Long lastSeq;
}
