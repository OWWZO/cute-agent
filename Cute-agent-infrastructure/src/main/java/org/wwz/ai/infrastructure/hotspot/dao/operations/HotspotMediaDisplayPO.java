package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("media_items")
public class HotspotMediaDisplayPO {
    private String urlHash;
    private String articleId;
    private String url;
}
