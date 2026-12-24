package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("hotspot_selected_state")
public class HotspotSelectedStatePO {
    @TableId
    private String articleId;
    private Boolean inSet;
    private String payloadHash;
    private Long lastSeq;
}
